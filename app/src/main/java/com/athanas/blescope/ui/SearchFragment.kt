package com.athanas.blescope.ui

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanResult
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import android.widget.AdapterView
import android.widget.ArrayAdapter
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.widget.doOnTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.athanas.blescope.R
import com.athanas.blescope.ble.AttackClassifier
import com.athanas.blescope.ble.AdParser
import com.athanas.blescope.ble.AdProfile
import com.athanas.blescope.ble.AdvCoordinator
import com.athanas.blescope.ble.BleScanner
import com.athanas.blescope.ble.Distance
import com.athanas.blescope.ble.GattClient
import com.athanas.blescope.ble.Hex
import com.athanas.blescope.ble.BleUuids
import com.athanas.blescope.ble.ProfileStore
import com.athanas.blescope.ble.ScanCache
import com.athanas.blescope.databinding.FragmentSearchBinding
import com.athanas.blescope.log.EventLog
import com.athanas.blescope.settings.AppControl
import com.athanas.blescope.settings.Prefs
import com.athanas.blescope.settings.DeviceBook
import com.athanas.blescope.settings.TrackingStore
import com.athanas.blescope.ble.Knowledge
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

@SuppressLint("MissingPermission")
class SearchFragment : Fragment(R.layout.fragment_search) {

    private var _binding: FragmentSearchBinding? = null
    private val binding get() = _binding!!

    private val adapter = ScanAdapter { openDevice(it) }
    private val scanner by lazy { BleScanner(requireContext()) }
    private val known = LinkedHashMap<String, DeviceUi>()
    private val newArrivals = ArrayDeque<Long>()
    private val classifier = AttackClassifier()

    private var scanJob: Job? = null
    private var autoJob: Job? = null
    private var classicActive = false
    private val uiHandler = Handler(Looper.getMainLooper())
    private var uiScheduled = false
    private var calibratingAddress: String? = null
    private var scanStartedAt = 0L
    private var calibrationEndsAt = 0L
    private val calibrationSamples = ArrayList<Int>()

    private val permissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.all { it }) startScan() else toast(getString(R.string.ui_bluetooth_permissions_required))
    }

    private val classicReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothDevice.ACTION_FOUND -> {
                    val device = intent.getParcelableExtra<BluetoothDevice>(
                        BluetoothDevice.EXTRA_DEVICE
                    ) ?: return
                    val rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, 0).toInt()
                    val name = runCatching { device.name }.getOrNull()
                    known[device.address] = DeviceUi(
                        address = device.address,
                        name = name,
                        rssi = rssi,
                        lastSeen = System.currentTimeMillis(),
                        count = 1,
                        raw = null,
                        entries = emptyList(),
                        classic = true,
                        bluetoothClass = runCatching {
                            device.bluetoothClass?.deviceClass
                        }.getOrNull()
                    )
                    rebuild()
                }
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                    classicActive = false
                    _binding?.let {
                        it.searchStatus.text = getString(R.string.ui_classic_discovery_finished_devices, known.size)
                    }
                }
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        _binding = FragmentSearchBinding.bind(view)
        binding.deviceList.layoutManager = LinearLayoutManager(requireContext())
        binding.deviceList.adapter = adapter
        binding.radarView.showLabels = true
        binding.namedOnly.isChecked = Prefs.namedOnlyDefault
        binding.rssiValue.text = "${minRssi()} dBm"

        binding.typeFilter.adapter = ArrayAdapter(
            requireContext(),
            android.R.layout.simple_spinner_dropdown_item,
            arrayOf(
                getString(R.string.ui_all_types),
                getString(R.string.ui_headphones),
                getString(R.string.ui_speakers),
                getString(R.string.ui_watches_bands),
                getString(R.string.ui_trackers),
                getString(R.string.ui_hid_devices),
                getString(R.string.ui_computers),
                getString(R.string.ui_phones),
                getString(R.string.ui_apple),
                getString(R.string.ui_windows),
                getString(R.string.ui_other)
            )
        )
        binding.typeFilter.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                rebuild()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        binding.viewToggle.check(R.id.modeList)
        binding.viewToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) {
                val map = checkedId == R.id.modeMap
                Prefs.searchMapMode = map
                showMap(map)
            }
        }
        binding.rssiSeek.setOnSeekBarChangeListener(object :
            android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                binding.rssiValue.text = "${minRssi()} dBm"
                rebuild()
            }

            override fun onStartTrackingTouch(seekBar: android.widget.SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: android.widget.SeekBar?) = Unit
        })
        binding.filterName.doOnTextChanged { _, _, _, _ -> rebuild() }
        binding.namedOnly.setOnCheckedChangeListener { _, checked ->
            Prefs.namedOnlyDefault = checked
            rebuild()
        }
        binding.scanStart.setOnClickListener { requestStart() }
        binding.scanStop.setOnClickListener { stopScan() }
        binding.calibrateButton.setOnClickListener { startCalibration() }
        binding.exportButton.setOnClickListener { exportPng() }
        binding.classicButton.setOnClickListener { startClassicDiscovery() }
        binding.autoAnalyzeButton.setOnClickListener { toggleAutoAnalyze() }
        binding.trilaterationButton.visibility =
            if (Prefs.trilaterationEnabled) View.VISIBLE else View.GONE
        binding.trilaterationButton.setOnClickListener {
            startActivity(Intent(requireContext(), TrilaterationActivity::class.java))
        }
        binding.radarView.onBlipTap = { address ->
            known[address]?.let { openDevice(it) }
        }

        AppControl.register("search") {
            stopScan()
            autoJob?.cancel()
            autoJob = null
        }
        ContextCompat.registerReceiver(
            requireContext(),
            classicReceiver,
            IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_FOUND)
                addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        val mapMode = Prefs.searchMapMode
        binding.viewToggle.check(if (mapMode) R.id.modeMap else R.id.modeList)
        showMap(mapMode)
        if (savedInstanceState == null && Prefs.autoScan) requestStart() else {
            binding.searchStatus.text = getString(R.string.ui_ready_to_scan_tap_start)
        }
    }

    private fun showMap(map: Boolean) {
        binding.deviceList.visibility = if (map) View.GONE else View.VISIBLE
        binding.radarView.visibility = if (map) View.VISIBLE else View.GONE
    }

    override fun onResume() {
        super.onResume()
        _binding?.let {
            it.trilaterationButton.visibility =
                if (Prefs.trilaterationEnabled) View.VISIBLE else View.GONE
        }
    }

    private fun minRssi(): Int = -100 + binding.rssiSeek.progress

    private fun requiredPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    private fun requestStart() {
        if (scanner.isSupported.not()) {
            binding.searchStatus.text = getString(R.string.ui_ble_unsupported)
            return
        }
        if (scanner.adapter?.isEnabled != true) {
            binding.searchStatus.text = getString(R.string.ui_bluetooth_is_off)
            return
        }
        val missing = requiredPermissions().filter {
            ContextCompat.checkSelfPermission(requireContext(), it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) startScan() else permissions.launch(missing.toTypedArray())
    }

    private fun startScan() {
        if (scanJob?.isActive == true) return
        runCatching { scanner.adapter?.cancelDiscovery() }
        classicActive = false
        known.clear()
        newArrivals.clear()
        classifier.reset()
        adapter.clear()
        binding.radarView.submit(emptyList())
        binding.searchStatus.text = getString(R.string.ui_scanning)
        binding.scanStart.isEnabled = false
        binding.scanStop.isEnabled = true
        binding.radarView.startSweep()
        scanStartedAt = System.currentTimeMillis()
        EventLog.info(
            "SCAN",
            getString(R.string.ui_scan_started),
            details = getString(R.string.ui_rssi_dbm_named_only, minRssi(), binding.namedOnly.isChecked) +
                getString(R.string.ui_type_filter, binding.typeFilter.selectedItemPosition, binding.filterName.text)
        )

        scanJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                scanner.scan()
                    .catch { error ->
                        binding.searchStatus.text = error.message ?: getString(R.string.ui_scan_failed)
                        EventLog.warn("SCAN", getString(R.string.ui_scan_error, error.message))
                    }
                    .collect { result -> onResult(result) }
            } finally {
                _binding?.let {
                    it.scanStart.isEnabled = true
                    it.scanStop.isEnabled = false
                    it.radarView.stopSweep()
                }
            }
        }
    }

    private fun stopScan() {
        runCatching { scanner.adapter?.cancelDiscovery() }
        classicActive = false
        scanJob?.cancel()
        scanJob = null
        val elapsed = if (scanStartedAt == 0L) 0 else System.currentTimeMillis() - scanStartedAt
        EventLog.info(
            "SCAN",
            getString(R.string.ui_scan_stopped),
            details = getString(R.string.ui_devices_in_ms, known.size, elapsed)
        )
        if (_binding != null) {
            binding.scanStart.isEnabled = true
            binding.scanStop.isEnabled = false
            binding.radarView.stopSweep()
            binding.searchStatus.text = getString(R.string.ui_stopped_devices, known.size)
        }
    }

    private fun toggleAutoAnalyze() {
        if (autoJob?.isActive == true) {
            autoJob?.cancel()
            autoJob = null
            binding.autoAnalyzeButton.setText(R.string.ui_auto_analyze)
            binding.searchStatus.text = getString(R.string.ui_auto_analyze)
            return
        }
        showAutoScanDialog()
    }

    private fun showAutoScanDialog() {
        val density = resources.displayMetrics.density
        val pad = (16 * density).toInt()
        val container = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val duration = EditText(requireContext()).apply {
            hint = getString(R.string.ui_auto_duration_s)
            setText("10")
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        val maxDevices = EditText(requireContext()).apply {
            hint = getString(R.string.ui_auto_max_devices)
            setText("8")
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        val analyze = CheckBox(requireContext()).apply {
            text = getString(R.string.ui_auto_connect_analyze)
            isChecked = true
        }
        val useFilters = CheckBox(requireContext()).apply {
            text = getString(R.string.ui_auto_use_filters)
            isChecked = true
        }
        container.addView(duration)
        container.addView(maxDevices)
        container.addView(analyze)
        container.addView(useFilters)
        AlertDialog.Builder(requireContext())
            .setTitle(getString(R.string.ui_auto_scan_title))
            .setView(container)
            .setPositiveButton(getString(R.string.ui_auto_analyze)) { _, _ ->
                val seconds = duration.text.toString().toIntOrNull()?.coerceIn(1, 120) ?: 10
                val limit = maxDevices.text.toString().toIntOrNull()?.coerceIn(1, 30) ?: 8
                startAutoScan(seconds, limit, analyze.isChecked, useFilters.isChecked)
            }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

    private fun startAutoScan(
        seconds: Int,
        maxDevices: Int,
        analyze: Boolean,
        useFilters: Boolean
    ) {
        autoJob = viewLifecycleOwner.lifecycleScope.launch {
            binding.autoAnalyzeButton.setText(R.string.ui_stop)
            try {
                if (scanJob?.isActive == true) stopScan()
                binding.searchStatus.text = getString(R.string.ui_auto_scanning, seconds)
                startScan()
                delay(seconds * 1000L)
                stopScan()
                val targets = known.values
                    .filter { !it.classic && (!useFilters || matches(it)) }
                    .sortedByDescending { it.rssi }
                    .take(maxDevices)
                binding.searchStatus.text = getString(R.string.ui_auto_scan_found, targets.size)
                if (analyze && targets.isNotEmpty()) {
                    if (AdvCoordinator.isActive()) {
                        binding.searchStatus.text = getString(R.string.ui_auto_blocked_by_adv)
                        EventLog.info("AUTO", "анализ пропущен: активно другое вещание")
                    } else {
                        analyzeTargets(targets)
                    }
                }
                showAutoScanResult(targets)
            } catch (e: CancellationException) {
                EventLog.info("AUTO", "автоскан остановлен")
                throw e
            } finally {
                _binding?.let {
                    it.autoAnalyzeButton.setText(R.string.ui_auto_analyze)
                }
                autoJob = null
            }
        }
    }

    private suspend fun analyzeTargets(targets: List<DeviceUi>) {
        val deviceAdapter = scanner.adapter
        for ((index, target) in targets.withIndex()) {
            if (!target.connectable) {
                target.analysis = getString(R.string.ui_auto_not_connectable)
                continue
            }
            binding.searchStatus.text = getString(
                R.string.ui_auto_analyzing, index + 1, targets.size, target.label
            )
            val remote = runCatching {
                deviceAdapter?.getRemoteDevice(target.address)
            }.getOrNull()
            if (remote == null) {
                target.analysis = getString(R.string.ui_auto_failed)
                continue
            }
            val client = GattClient(requireContext())
            val connected = client.connect(remote, 6000)
            if (!connected) {
                target.analysis = getString(R.string.ui_auto_not_connected)
            } else {
                val found = client.discoverServices(8000)
                if (found == null) {
                    target.analysis = getString(R.string.ui_auto_no_services)
                } else {
                    val chars = found.flatMap { it.characteristics }
                    val readable = chars.count {
                        it.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0
                    }
                    val writable = chars.count {
                        it.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or
                            BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                    }
                    target.analysis = getString(
                        R.string.ui_auto_analysis_result,
                        found.size, chars.size, readable, writable
                    )
                    DeviceBook.touch(
                        target.address,
                        target.label,
                        target.raw?.let { Hex.compact(it) }
                    )
                }
            }
            client.close()
            EventLog.info("AUTO", "${target.label}: ${target.analysis}")
            rebuild()
            delay(300)
        }
    }

    private fun profileFrom(device: DeviceUi): AdProfile = AdProfile(
        id = ProfileStore.profileIdFor(device.address),
        name = device.label,
        manufacturerHex = device.entries.firstOrNull { it.type == 0xFF }?.let { Hex.format(it.value) },
        serviceUuids = AdParser.serviceUuids(device.entries),
        connectable = device.connectable,
        source = "scan",
        serviceData = AdParser.serviceData(device.entries)
    )

    private fun showAutoScanResult(targets: List<DeviceUi>) {
        val profiles = targets.map { profileFrom(it) }.filter { it.hasPayload() }
        val skipped = targets.size - profiles.size
        AlertDialog.Builder(requireContext())
            .setTitle(getString(R.string.ui_auto_scan_title))
            .setMessage(
                getString(R.string.ui_auto_scan_result, targets.size, profiles.size, skipped)
            )
            .setPositiveButton(getString(R.string.ui_save_profiles)) { _, _ ->
                val saved = ProfileStore.addAll(profiles)
                toast(getString(R.string.ui_auto_profiles_saved, saved))
                EventLog.info("AUTO", "сохранено профилей: $saved")
            }
            .setNeutralButton(getString(R.string.ui_delete_all_profiles)) { _, _ ->
                confirmDeleteAllProfiles()
            }
            .setNegativeButton(getString(R.string.ui_close), null)
            .show()
    }

    private fun confirmDeleteAllProfiles() {
        AlertDialog.Builder(requireContext())
            .setTitle(getString(R.string.ui_delete_all_profiles))
            .setMessage(getString(R.string.ui_delete_all_profiles_confirm))
            .setPositiveButton(getString(R.string.ui_delete_all_profiles)) { _, _ ->
                val removed = ProfileStore.removeAll()
                toast(getString(R.string.ui_profiles_deleted, removed))
            }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

    private fun onResult(result: ScanResult) {
        val address = result.device.address
        val existing = known[address]
        val fresh = DeviceUi.from(result)
        val target = existing ?: fresh
        if (existing == null) {
            known[address] = fresh
            newArrivals.addLast(System.currentTimeMillis())
        } else {
            existing.mergeFrom(fresh)
        }
        target.trackingCount = TrackingStore.observe(
            address, fresh.raw ?: target.raw, fresh.label
        )
        ScanCache.update(address, target.label, fresh.raw ?: target.raw)
        val instant = Distance.meters(target.rssi, Prefs.txPower)
        target.distance = if (target.distance <= 0.0) instant else target.distance * 0.7 + instant * 0.3
        target.trend = instant - target.distance

        handleCalibration(address, target.rssi, System.currentTimeMillis())
        classifier.onObservation(address, signature(target), System.currentTimeMillis())
            .forEach { alert ->
                binding.searchStatus.text = "⚠ ${alert.type}: ${alert.detail}"
                EventLog.warn("DETECT", "${alert.type}: ${alert.detail}")
            }
        scheduleUi()
    }

    private fun signature(device: DeviceUi): String {
        val mfg = device.entries.firstOrNull { it.type == 0xFF }?.let { Hex.compact(it.value) }.orEmpty()
        val uuids = device.entries.filter { it.type in 0x02..0x07 }
            .joinToString(",") { Hex.compact(it.value) }
        val serviceData = device.entries.firstOrNull { it.type == 0x16 }
            ?.let { Hex.compact(it.value) }.orEmpty()
        val joined = "$mfg|$uuids|$serviceData"
        return if (joined == "||") "none" else joined
    }

    private fun matches(device: DeviceUi): Boolean {
        if (device.rssi < minRssi()) return false
        if (binding.namedOnly.isChecked && device.name.isNullOrBlank()) return false
        val type = binding.typeFilter.selectedItemPosition
        if (type > 0) {
            val matched = when (type) {
                1 -> device.kind == Knowledge.DeviceKind.HEADPHONES
                2 -> device.kind == Knowledge.DeviceKind.SPEAKER
                3 -> device.kind == Knowledge.DeviceKind.WATCH
                4 -> device.kind == Knowledge.DeviceKind.TRACKER
                5 -> device.kind == Knowledge.DeviceKind.HID
                6 -> device.kind == Knowledge.DeviceKind.COMPUTER
                7 -> device.kind == Knowledge.DeviceKind.PHONE
                8 -> device.isApple
                9 -> device.isWindows
                10 -> device.kind == Knowledge.DeviceKind.OTHER
                else -> true
            }
            if (!matched) return false
        }
        val query = binding.filterName.text?.toString()?.trim().orEmpty()
        if (query.isEmpty()) return true
        return device.label.contains(query, ignoreCase = true) ||
            device.address.contains(query, ignoreCase = true)
    }

    private fun rebuild() {
        val visible = known.values.filter { matches(it) }.sortedBy { it.distance }
        adapter.submitAll(visible)
        binding.radarView.submit(
            visible.filterNot { it.classic }
                .map { RadarView.Blip(it.address, it.label, it.distance, it.trend, it.kind) }
        )
        binding.searchStatus.text = getString(R.string.ui_showing_of_distance_based_on_rssi, visible.size, known.size)
        detectSpam()
    }

    private fun detectSpam() {
        val now = System.currentTimeMillis()
        while (newArrivals.isNotEmpty() && now - newArrivals.first() > 60_000) {
            newArrivals.removeFirst()
        }
        if (newArrivals.size >= 20) {
            binding.searchStatus.text =
                getString(R.string.ui_address_warning, newArrivals.size)
        }
    }

    private fun scheduleUi() {
        if (uiScheduled) return
        uiScheduled = true
        uiHandler.postDelayed({
            uiScheduled = false
            if (_binding != null) rebuild()
        }, 350)
    }

    private fun openDevice(device: DeviceUi) {
        if (device.classic) {
            showClassicDialog(device)
            return
        }
        val intent = Intent(requireContext(), DeviceActivity::class.java)
            .putExtra(DeviceActivity.EXTRA_ADDRESS, device.address)
            .putExtra(DeviceActivity.EXTRA_NAME, device.label)
            .putExtra(DeviceActivity.EXTRA_RAW, device.raw?.let { Hex.compact(it) })
        startActivity(intent)
    }

    private fun startClassicDiscovery() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.BLUETOOTH_SCAN) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            permissions.launch(requiredPermissions())
            return
        }
        stopScan()
        known.clear()
        adapter.clear()
        binding.radarView.submit(emptyList())
        val btAdapter = scanner.adapter
        if (btAdapter == null) {
            toast(getString(R.string.ui_bluetooth_unavailable))
            return
        }
        val started = runCatching { btAdapter.startDiscovery() }.getOrDefault(false)
        classicActive = started
        binding.searchStatus.text = if (started) {
            getString(R.string.ui_classic_progress)
        } else {
            getString(R.string.ui_could_not_start_classic_discovery)
        }
        EventLog.info("SCAN", "classic discovery: $started")
    }

    private fun showClassicDialog(device: DeviceUi) {
        val remote = runCatching {
            val manager = requireContext().getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
            manager.adapter.getRemoteDevice(device.address)
        }.getOrNull()
        val message = getString(R.string.ui_classic_device_br_edr_n, device.address) +
            getString(R.string.ui_classic_gatt_hint) +
            getString(R.string.ui_classic_pairing_hint) +
            (device.analysis?.let { "\n$it" } ?: "")
        val options = arrayOf(
            getString(R.string.ui_pair),
            getString(R.string.ui_sdp_services),
            getString(R.string.ui_settings),
            getString(R.string.ui_close)
        )
        AlertDialog.Builder(requireContext())
            .setTitle(device.label)
            .setMessage(message)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        val ok = runCatching { remote?.createBond() }.getOrNull() == true
                        toast(
                            if (ok) getString(R.string.ui_pairing_requested)
                            else getString(R.string.ui_pairing_request_failed)
                        )
                    }
                    1 -> querySdp(device, remote)
                    2 -> startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                    else -> Unit
                }
            }
            .show()
    }

    private fun querySdp(device: DeviceUi, remote: BluetoothDevice?) {
        if (remote == null) {
            toast(getString(R.string.ui_pairing_request_failed))
            return
        }
        val started = runCatching { remote.fetchUuidsWithSdp() }.getOrDefault(false)
        if (!started) {
            toast(getString(R.string.ui_sdp_failed))
            return
        }
        toast(getString(R.string.ui_sdp_querying))
        EventLog.info("SDP", "запрос SDP для ${device.address}")
        uiHandler.postDelayed({
            val uuids = runCatching { remote.uuids }.getOrNull()
            val text = if (uuids.isNullOrEmpty()) {
                getString(R.string.ui_sdp_none)
            } else {
                "SDP: " + uuids.joinToString(", ") { BleUuids.short(it.uuid) }
            }
            known[device.address]?.analysis = text
            EventLog.info("SDP", "${device.label}: $text")
            rebuild()
            toast(text)
        }, 2500)
    }

    private fun startCalibration() {
        val list = known.values.sortedBy { it.distance }
        if (list.isEmpty()) {
            toast(getString(R.string.ui_start_scanning_and_wait_for_devices))
            return
        }
        val names = list.map { "${it.label} · ${it.address}" }.toTypedArray()
        AlertDialog.Builder(requireContext())
            .setTitle(getString(R.string.ui_calibration_hold_the_phone_1_metre_away))
            .setItems(names) { _, which ->
                calibratingAddress = list[which].address
                calibrationSamples.clear()
                calibrationEndsAt = System.currentTimeMillis() + 10_000
                binding.searchStatus.text = getString(R.string.ui_hold_at_1_metre_for_10_seconds)
                viewLifecycleOwner.lifecycleScope.launch {
                    delay(10_000)
                    if (calibratingAddress != null) finishCalibration()
                }
            }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

    private fun handleCalibration(address: String, rssi: Int, now: Long) {
        if (address != calibratingAddress) return
        if (now >= calibrationEndsAt) {
            finishCalibration()
            return
        }
        calibrationSamples += rssi
    }

    private fun finishCalibration() {
        val samples = calibrationSamples.sorted()
        calibratingAddress = null
        if (samples.isEmpty()) {
            binding.searchStatus.text = getString(R.string.ui_calibration_failed_no_packets)
            return
        }
        val median = samples[samples.size / 2]
        Prefs.txPower = median
        EventLog.info("SCAN", getString(R.string.ui_calibrated_txpower_dbm, median), details = getString(R.string.ui_packets, samples.size))
        binding.searchStatus.text = getString(R.string.ui_reference_level_dbm, median)
        toast(getString(R.string.ui_saved_dbm_at_1_metre, median))
    }

    private fun exportPng() {
        if (binding.radarView.visibility != View.VISIBLE) {
            toast(getString(R.string.ui_switch_to_map_to_save_an_image))
            return
        }
        val view = binding.radarView
        if (view.width <= 0 || view.height <= 0) {
            toast(getString(R.string.ui_map_is_not_ready_yet))
            return
        }
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val context = requireContext()
        val dir = context.getExternalFilesDir("exports") ?: context.cacheDir
        dir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val file = File(dir, "search-map-$stamp.png")
        try {
            FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } catch (e: Exception) {
            EventLog.error("SCAN", getString(R.string.ui_could_not_save_png), throwable = e)
            toast(getString(R.string.ui_save_failed))
            return
        }
        val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, getString(R.string.ui_export_map)))
        EventLog.info("SCAN", getString(R.string.ui_map_saved, file.name))
    }

    private fun toast(text: String) {
        Toast.makeText(requireContext(), text, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroyView() {
        AppControl.unregister("search")
        autoJob?.cancel()
        autoJob = null
        uiHandler.removeCallbacksAndMessages(null)
        uiScheduled = false
        runCatching { requireContext().unregisterReceiver(classicReceiver) }
        runCatching { scanner.adapter?.cancelDiscovery() }
        classicActive = false
        scanJob?.cancel()
        scanJob = null
        _binding = null
        super.onDestroyView()
    }
}
