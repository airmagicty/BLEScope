package com.athanas.blescope.ui

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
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
import android.view.View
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
import com.athanas.blescope.ble.BleScanner
import com.athanas.blescope.ble.Distance
import com.athanas.blescope.ble.Hex
import com.athanas.blescope.databinding.FragmentSearchBinding
import com.athanas.blescope.log.EventLog
import com.athanas.blescope.settings.AppControl
import com.athanas.blescope.settings.Prefs
import com.athanas.blescope.ble.Knowledge
import kotlinx.coroutines.Job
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
        if (result.values.all { it }) startScan() else toast("Нужны разрешения Bluetooth")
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
                        classic = true
                    )
                    rebuild()
                }
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                    classicActive = false
                    _binding?.let {
                        it.searchStatus.text = "Поиск Classic завершён · устройств: ${known.size}"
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
            arrayOf("Все типы", "Наушники", "Часы/браслеты", "Трекеры")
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
        binding.radarView.onBlipTap = { address ->
            known[address]?.let { openDevice(it) }
        }

        AppControl.register("search") { stopScan() }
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
            binding.searchStatus.text = "Готово к сканированию — нажмите «Старт»"
        }
    }

    private fun showMap(map: Boolean) {
        binding.deviceList.visibility = if (map) View.GONE else View.VISIBLE
        binding.radarView.visibility = if (map) View.VISIBLE else View.GONE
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
            binding.searchStatus.text = "BLE не поддерживается"
            return
        }
        if (scanner.adapter?.isEnabled != true) {
            binding.searchStatus.text = "Bluetooth выключен"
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
        binding.searchStatus.text = "Сканирование…"
        binding.scanStart.isEnabled = false
        binding.scanStop.isEnabled = true
        binding.radarView.startSweep()
        scanStartedAt = System.currentTimeMillis()
        EventLog.info(
            "SCAN",
            "старт поиска",
            details = "RSSI ≥ ${minRssi()} dBm, «с именем»=${binding.namedOnly.isChecked}, " +
                "тип=${binding.typeFilter.selectedItemPosition}, фильтр='${binding.filterName.text}'"
        )

        scanJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                scanner.scan()
                    .catch { error ->
                        binding.searchStatus.text = error.message ?: "Ошибка сканирования"
                        EventLog.warn("SCAN", "ошибка: ${error.message}")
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
            "поиск остановлен",
            details = "устройств: ${known.size}, за ${elapsed} мс"
        )
        if (_binding != null) {
            binding.scanStart.isEnabled = true
            binding.scanStop.isEnabled = false
            binding.radarView.stopSweep()
            binding.searchStatus.text = "Остановлено · устройств: ${known.size}"
        }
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
            val expected = when (type) {
                1 -> Knowledge.DeviceKind.HEADPHONES
                2 -> Knowledge.DeviceKind.WATCH
                3 -> Knowledge.DeviceKind.TRACKER
                else -> Knowledge.DeviceKind.OTHER
            }
            if (device.kind != expected) return false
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
        binding.searchStatus.text = "Показано: ${visible.size} из ${known.size} · дальность по RSSI"
        detectSpam()
    }

    private fun detectSpam() {
        val now = System.currentTimeMillis()
        while (newArrivals.isNotEmpty() && now - newArrivals.first() > 60_000) {
            newArrivals.removeFirst()
        }
        if (newArrivals.size >= 20) {
            binding.searchStatus.text =
                "⚠ ${newArrivals.size} новых адресов за минуту — похоже на BLE-спам"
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
            toast("Bluetooth недоступен")
            return
        }
        val started = runCatching { btAdapter.startDiscovery() }.getOrDefault(false)
        classicActive = started
        binding.searchStatus.text = if (started) {
            "Поиск Classic (BR/EDR)… обычно 10–12 секунд"
        } else {
            "Не удалось запустить поиск Classic"
        }
        EventLog.info("SCAN", "classic discovery: $started")
    }

    private fun showClassicDialog(device: DeviceUi) {
        val remote = runCatching {
            val manager = requireContext().getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
            manager.adapter.getRemoteDevice(device.address)
        }.getOrNull()
        AlertDialog.Builder(requireContext())
            .setTitle(device.label)
            .setMessage(
                "Классическое устройство (BR/EDR): ${device.address}.\n" +
                    "Это не BLE: GATT и характеристики к нему не применяются. " +
                    "Можно отправить запрос сопряжения или открыть системные настройки Bluetooth."
            )
            .setPositiveButton("Сопряжение") { _, _ ->
                val ok = runCatching { remote?.createBond() }.getOrNull() == true
                toast(if (ok) "Запрос сопряжения отправлен" else "Не удалось отправить запрос")
            }
            .setNeutralButton("Настройки") { _, _ ->
                startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun startCalibration() {
        val list = known.values.sortedBy { it.distance }
        if (list.isEmpty()) {
            toast("Сначала включите сканирование и дождитесь устройств")
            return
        }
        val names = list.map { "${it.label} · ${it.address}" }.toTypedArray()
        AlertDialog.Builder(requireContext())
            .setTitle("Калибровка: телефон в 1 метре от устройства")
            .setItems(names) { _, which ->
                calibratingAddress = list[which].address
                calibrationSamples.clear()
                calibrationEndsAt = System.currentTimeMillis() + 10_000
                binding.searchStatus.text = "Калибровка: держите 1 м, 10 секунд…"
                viewLifecycleOwner.lifecycleScope.launch {
                    delay(10_000)
                    if (calibratingAddress != null) finishCalibration()
                }
            }
            .setNegativeButton("Отмена", null)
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
            binding.searchStatus.text = "Калибровка не удалась: нет пакетов"
            return
        }
        val median = samples[samples.size / 2]
        Prefs.txPower = median
        EventLog.info("SCAN", "калибровка txPower: $median dBm", details = "пакетов: ${samples.size}")
        binding.searchStatus.text = "Калибровка: опорный уровень $median dBm"
        toast("Сохранено: $median dBm на 1 м")
    }

    private fun exportPng() {
        if (binding.radarView.visibility != View.VISIBLE) {
            toast("Переключитесь на «Карта», чтобы сохранить картинку")
            return
        }
        val view = binding.radarView
        if (view.width <= 0 || view.height <= 0) {
            toast("Карта ещё не готова")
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
            EventLog.error("SCAN", "не удалось сохранить PNG", throwable = e)
            toast("Ошибка сохранения")
            return
        }
        val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "Экспорт карты"))
        EventLog.info("SCAN", "карта сохранена: ${file.name}")
    }

    private fun toast(text: String) {
        Toast.makeText(requireContext(), text, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroyView() {
        AppControl.unregister("search")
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
