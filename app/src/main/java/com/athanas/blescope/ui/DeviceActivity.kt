package com.athanas.blescope.ui

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.text.InputType
import android.graphics.Typeface
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.KeyEvent
import android.view.View
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.athanas.blescope.R
import com.athanas.blescope.ble.AdParser
import com.athanas.blescope.ble.AdProfile
import com.athanas.blescope.ble.BleUuids
import com.athanas.blescope.ble.CloneServer
import com.athanas.blescope.ble.GattClient
import com.athanas.blescope.ble.GattStatus
import com.athanas.blescope.ble.Hex
import com.athanas.blescope.ble.Knowledge
import com.athanas.blescope.ble.ProfileStore
import com.athanas.blescope.ble.Script
import com.athanas.blescope.ble.ScriptRunner
import com.athanas.blescope.ble.Scripts
import com.athanas.blescope.ble.ScanCache
import com.athanas.blescope.ble.VulnScanner
import com.athanas.blescope.databinding.ActivityDeviceBinding
import com.athanas.blescope.databinding.DialogWriteBinding
import com.athanas.blescope.databinding.DialogMediaBinding
import com.athanas.blescope.databinding.DialogCloneModeBinding
import com.athanas.blescope.log.EventLog
import com.athanas.blescope.settings.AppControl
import com.athanas.blescope.settings.DeviceBook
import com.athanas.blescope.settings.Prefs
import com.athanas.blescope.settings.ThemeManager
import com.athanas.blescope.settings.TrackingStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.json.JSONObject
import org.json.JSONArray

@SuppressLint("MissingPermission")
class DeviceActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ADDRESS = "extra_address"
        const val EXTRA_NAME = "extra_name"
        const val EXTRA_RAW = "extra_raw"
        const val EXTRA_AUTO_CONNECT = "extra_auto_connect"
        private const val DEFAULT_SCRIPT =
            "[{\"op\":\"read\",\"uuid\":\"2A19\"},{\"op\":\"delay\",\"ms\":1000},{\"op\":\"read_all\"}]"
        private val VCS_SERVICE: UUID = UUID.fromString("00001844-0000-1000-8000-00805f9b34fb")
        private val VCS_CONTROL_POINT: UUID =
            UUID.fromString("00002b7e-0000-1000-8000-00805f9b34fb")
        private val MCS_SERVICE: UUID = UUID.fromString("00001848-0000-1000-8000-00805f9b34fb")
        private val MCS_CONTROL_POINT: UUID =
            UUID.fromString("00002ba4-0000-1000-8000-00805f9b34fb")
        private val BATTERY_LEVEL: UUID =
            UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")
    }

    private lateinit var binding: ActivityDeviceBinding
    private val adapter = DeviceAdapter { showCharacteristic(it) }

    private lateinit var device: BluetoothDevice
    private var client: GattClient? = null
    private var services: List<BluetoothGattService> = emptyList()
    private val subscribed = mutableSetOf<String>()
    private var connected = false
    private var raw: ByteArray? = null
    private var entries: List<AdParser.Entry> = emptyList()
    private val findings = ArrayList<VulnScanner.Finding>()
    private var mediaUi: DialogMediaBinding? = null
    private val backupValues = LinkedHashMap<String, ByteArray>()
    private var lastAuditReport: LinkedHashMap<String, String>? = null
    private var lastReadSnapshot: LinkedHashMap<String, ByteArray>? = null
    private val replaySteps = java.util.concurrent.CopyOnWriteArrayList<ReplayStep>()
    @Volatile private var suppressWriteRecording = false
    private data class ReplayStep(
        val uuid: UUID,
        val value: ByteArray,
        val withResponse: Boolean
    )
    private var lastPairingVariant: Int? = null
    private val bondReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val target = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                ?: return
            if (target.address != device.address) return
            when (intent.action) {
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    val state = intent.getIntExtra(
                        BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE
                    )
                    val previous = intent.getIntExtra(
                        BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, -1
                    )
                    val text = "bond ${bondStateLabel(previous)} -> ${bondStateLabel(state)}"
                    EventLog.info("BOND", text)
                    binding.devStatus.text = text
                }
                BluetoothDevice.ACTION_PAIRING_REQUEST -> {
                    val variant = intent.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, -1)
                    lastPairingVariant = variant
                    EventLog.info("BOND", "pairing request variant=$variant")
                }
            }
        }
    }
    private var vulnJob: Job? = null
    private var scriptJob: Job? = null
    private var cloneServer: CloneServer? = null
    private var pendingCloneMode = 0
    private var deviceName: String? = null

    private val connectPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) toggleConnection() else toast(getString(R.string.ui_bluetooth_connect_permission_required))
    }

    private val advertisePermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startCloneNow(pendingCloneMode) else toast(getString(R.string.ui_bluetooth_advertise_permission_required))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeManager.applyActivityTheme(this)
        super.onCreate(savedInstanceState)
        binding = ActivityDeviceBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ContextCompat.registerReceiver(
            this,
            bondReceiver,
            IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
                addAction(BluetoothDevice.ACTION_PAIRING_REQUEST)
            },
            ContextCompat.RECEIVER_EXPORTED
        )
        setSupportActionBar(binding.toolbar)
        binding.toolbar.setNavigationOnClickListener { finish() }

        val address = intent.getStringExtra(EXTRA_ADDRESS)
        if (address == null) {
            finish()
            return
        }
        val manager = getSystemService(BluetoothManager::class.java)
        val remote = runCatching { manager?.adapter?.getRemoteDevice(address) }.getOrNull()
        if (remote == null) {
            finish()
            return
        }
        device = remote

        deviceName = cleanName(intent.getStringExtra(EXTRA_NAME))
            ?: DeviceBook.entry(address)?.name
            ?: ScanCache.name(address)
        raw = (intent.getStringExtra(EXTRA_RAW)
            ?: DeviceBook.entry(address)?.rawHex
            ?: ScanCache.raw(address)?.let { Hex.compact(it) })
            ?.let { Hex.parse(it) }
        entries = AdParser.parse(raw)

        binding.devName.text = deviceName?.takeIf { it.isNotBlank() } ?: getString(R.string.ui_unnamed)
        binding.devAddress.text = address
        binding.devKind.text = Knowledge.identify(
            deviceName,
            AdParser.companyId(entries),
            AdParser.serviceUuids(entries).mapNotNull { BleUuids.parse(it) },
            AdParser.fastPairModel(entries),
            runCatching { device.bluetoothClass?.deviceClass }.getOrNull(),
            entries.firstOrNull { it.type == 0x19 && it.value.size >= 2 }?.let {
                (it.value[0].toInt() and 0xFF) or ((it.value[1].toInt() and 0xFF) shl 8)
            }
        )
        binding.devStatus.text = getString(R.string.ui_disconnected)

        binding.contentList.layoutManager = LinearLayoutManager(this)
        binding.contentList.adapter = adapter
        adapter.rows = buildRows()

        binding.connectButton.setOnClickListener { requestToggle() }
        binding.autoScanButton.setOnClickListener { startVulnScan() }
        binding.scriptsButton.setOnClickListener { showScripts() }
        binding.saveProfileButton.setOnClickListener { saveProfile() }
        binding.cloneButton.setOnClickListener { toggleClone() }
        binding.cloneButton.setOnLongClickListener {
            showCloneModeDialog()
            true
        }
        binding.batteryButton.setOnClickListener { readBattery() }
        binding.mediaButton.setOnClickListener { showMediaDialog() }
        binding.writeCharButton.setOnClickListener { chooseWritableCharacteristic() }
        binding.writeAllButton.setOnClickListener { showWriteAllDialog() }
        binding.probeButton.setOnClickListener { probeFeatures(true) }
        binding.batteryButton.isEnabled = false
        binding.mediaButton.isEnabled = false
        binding.writeCharButton.isEnabled = false
        binding.writeAllButton.isEnabled = false
        binding.probeButton.isEnabled = false
        binding.scriptsButton.isEnabled = false
        AppControl.register("device") {
            scriptJob?.cancel()
            scriptJob = null
            stopClone()
            disconnect()
        }

        EventLog.info("DEVICE", getString(R.string.ui_opened, address, deviceName.orEmpty()))

        if (intent.getBooleanExtra(EXTRA_AUTO_CONNECT, false)) {
            binding.connectButton.post { requestToggle() }
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_device, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val item = menu.findItem(R.id.action_favorite)
        val favorite = DeviceBook.isFavorite(device.address)
        item?.setIcon(if (favorite) R.drawable.ic_star else R.drawable.ic_star_border)
        item?.title = if (favorite) getString(R.string.ui_remove_from_favourites) else getString(R.string.ui_add_to_favourites)
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_favorite) {
            val favorite = DeviceBook.toggleFavorite(
                device.address,
                deviceName ?: device.address,
                raw?.let { Hex.compact(it) }
            )
            toast(if (favorite) getString(R.string.ui_added_to_favourites) else getString(R.string.ui_removed_from_favourites))
            EventLog.info("BOOK", getString(R.string.ui_favourite, device.address, favorite))
            invalidateOptionsMenu()
            return true
        }
        if (item.itemId == R.id.action_audit) {
            showAuditMenu()
            return true
        }
        if (item.itemId == R.id.action_clone_mode) {
            showCloneModeDialog()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun readBattery() {
        if (!connected) {
            toast(getString(R.string.ui_connect_first))
            return
        }
        val characteristic = services.flatMap { it.characteristics }
            .firstOrNull { it.uuid == BATTERY_LEVEL }
        if (characteristic == null) {
            EventLog.warn(
                "BATTERY",
                getString(R.string.ui_battery_level_2a19_not_found),
                details = getString(R.string.ui_battery_service_count, services.size)
            )
            showBatteryInfo(
                getString(R.string.ui_battery_unavailable),
                getString(R.string.ui_battery_unavailable_hint) +
                    getString(R.string.ui_battery_companion_hint)
            )
            return
        }
        val gatt = client ?: run {
            toast(getString(R.string.ui_no_connection))
            return
        }
        lifecycleScope.launch {
            val result = gatt.read(characteristic)
            val value = result.value
            if (result.ok && value != null && value.isNotEmpty()) {
                val level = value[0].toInt() and 0xFF
                EventLog.info("BATTERY", getString(R.string.ui_charge, level), details = getString(R.string.ui_2a19_bytes, value.size))
                showBatteryInfo(getString(R.string.ui_battery_title, level), getString(R.string.ui_read_from_battery_level_2a19))
            } else {
                val reason = if (result.ok) getString(R.string.ui_empty_response) else GattStatus.describe(result.status)
                EventLog.warn("BATTERY", getString(R.string.ui_battery_read_failed, reason))
                showBatteryInfo(getString(R.string.ui_battery_error_title), reason)
            }
        }
    }

    private fun showBatteryInfo(title: String, message: String) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(getString(R.string.ui_ok), null)
            .show()
    }

    private fun showMediaDialog() {
        val ui = DialogMediaBinding.inflate(layoutInflater)
        mediaUi = ui
        val dialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.ui_media_and_commands))
            .setView(ui.root)
            .setNegativeButton(getString(R.string.ui_close), null)
            .create()
        ui.btnVcsDown.setOnClickListener { writeVcs(0x00, "down") }
        ui.btnVcsUp.setOnClickListener { writeVcs(0x01, "up") }
        ui.btnMcsPlay.setOnClickListener { writeMcs(0x01, "play") }
        ui.btnMcsPause.setOnClickListener { writeMcs(0x02, "pause") }
        ui.btnMcsNext.setOnClickListener { writeMcs(0x04, "next") }
        ui.btnWriteText.setOnClickListener { writeTextToCharacteristic() }
        ui.localMediaGroup.visibility = View.GONE
        ui.localMediaSwitch.setOnCheckedChangeListener { _, checked ->
            ui.localMediaGroup.visibility = if (checked) View.VISIBLE else View.GONE
        }
        ui.btnPrev.setOnClickListener { sendMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS, "prev") }
        ui.btnPlayPause.setOnClickListener {
            sendMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, "play/pause")
        }
        ui.btnNext.setOnClickListener { sendMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT, "next") }
        ui.btnVolDown.setOnClickListener { adjustVolume(AudioManager.ADJUST_LOWER, "vol-") }
        ui.btnVolUp.setOnClickListener { adjustVolume(AudioManager.ADJUST_RAISE, "vol+") }
        ui.btnMute.setOnClickListener { adjustVolume(AudioManager.ADJUST_MUTE, "mute") }
        dialog.setOnDismissListener { mediaUi = null }
        dialog.show()
    }

    private fun sendMediaKey(keyCode: Int, label: String) {
        val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        mediaStatus(getString(R.string.ui_media_key_sent_avrcp_active_player, label))
    }

    private fun adjustVolume(direction: Int, label: String) {
        val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
        mediaStatus(getString(R.string.ui_volume, label))
    }

    private fun writeVcs(opcode: Int, label: String) {
        val characteristic = services.firstOrNull { it.uuid == VCS_SERVICE }
            ?.getCharacteristic(VCS_CONTROL_POINT)
        if (characteristic == null) {
            mediaStatus(getString(R.string.ui_volume_control_service_unavailable))
            return
        }
        val gatt = client ?: run {
            mediaStatus(getString(R.string.ui_disconnected_short))
            return
        }
        lifecycleScope.launch {
            val result = gatt.write(characteristic, byteArrayOf(opcode.toByte()), true)
            mediaStatus("VCS $label: ${GattStatus.describe(result.status)}")
        }
    }

    private fun writeMcs(opcode: Int, label: String) {
        val characteristic = services.firstOrNull { it.uuid == MCS_SERVICE }
            ?.getCharacteristic(MCS_CONTROL_POINT)
        if (characteristic == null) {
            mediaStatus(getString(R.string.ui_media_control_service_unavailable))
            return
        }
        val gatt = client ?: run {
            mediaStatus(getString(R.string.ui_disconnected_short))
            return
        }
        lifecycleScope.launch {
            val result = gatt.write(characteristic, byteArrayOf(opcode.toByte()), true)
            mediaStatus("MCS $label: ${GattStatus.describe(result.status)}")
        }
    }

    private fun writeTextToCharacteristic() {
        val text = mediaUi?.mediaText?.text?.toString().orEmpty()
        if (text.isEmpty()) {
            toast(getString(R.string.ui_enter_text))
            return
        }
        val writable = services.flatMap { it.characteristics }.filter {
            it.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or
                BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
        }
        if (writable.isEmpty()) {
            mediaStatus(getString(R.string.ui_no_writable_characteristics))
            return
        }
        val labels = writable.map { Knowledge.characteristicLabel(it.uuid) }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.ui_select_a_characteristic))
            .setItems(labels) { _, which ->
                val gatt = client ?: return@setItems
                lifecycleScope.launch {
                    val result = gatt.write(writable[which], text.toByteArray(), true)
                    mediaStatus(
                        "TEXT → ${BleUuids.short(writable[which].uuid)}: " +
                            GattStatus.describe(result.status)
                    )
                }
            }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

    private fun mediaStatus(text: String) {
        mediaUi?.mediaStatus?.text = text
        EventLog.info("MEDIA", text)
    }

    private fun requestToggle() {
        val needsPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) !=
            PackageManager.PERMISSION_GRANTED
        if (needsPermission) {
            connectPermission.launch(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            toggleConnection()
        }
    }

    private fun toggleConnection() {
        if (connected) {
            disconnect()
            return
        }
        if (client != null) return
        val gatt = GattClient(applicationContext)
        gatt.onNotification = { ch, value ->
            runOnUiThread {
                onNotify(ch, value)
                cloneServer?.forwardNotification(ch.uuid, value)
            }
        }
        gatt.onWrite = { ch, value, withResponse ->
            if (!suppressWriteRecording) {
                replaySteps += ReplayStep(ch.uuid, value.copyOf(), withResponse)
                if (replaySteps.size > 50) replaySteps.removeAt(0)
            }
        }
        gatt.onDisconnected = {
            runOnUiThread {
                if (!isFinishing && !isDestroyed) handleDisconnected()
            }
        }
        client = gatt
        binding.connectButton.isEnabled = false
        binding.devStatus.text = getString(R.string.ui_connecting)

        lifecycleScope.launch {
            val startedAt = System.currentTimeMillis()
            val ok = gatt.connect(device)
            if (!ok) {
                binding.devStatus.text = getString(R.string.ui_connection_failed)
                EventLog.error(
                    "GATT",
                    getString(R.string.ui_connection_to_failed, device.address),
                    details = getString(R.string.ui_connection_hint)
                )
                binding.connectButton.isEnabled = true
                client = null
                gatt.close()
                return@launch
            }
            binding.devStatus.text = getString(R.string.ui_discovering_services)
            val found = gatt.discoverServices()
            binding.connectButton.isEnabled = true
            if (found == null) {
                binding.devStatus.text = getString(R.string.ui_no_services_found)
                return@launch
            }
            connected = true
            EventLog.info(
                "GATT",
                getString(R.string.ui_connected_to, device.address),
                details = getString(R.string.ui_services_in_ms, found.size, System.currentTimeMillis() - startedAt)
            )
            services = found
            DeviceBook.touch(
                device.address,
                deviceName ?: device.address,
                raw?.let { Hex.compact(it) }
            )
            binding.connectButton.text = getString(R.string.ui_disconnect)
            binding.autoScanButton.isEnabled = true
            binding.cloneButton.isEnabled = true
            binding.scriptsButton.isEnabled = true
            binding.devStatus.text = getString(R.string.ui_connected_services, found.size)
            adapter.rows = buildRows()
            probeFeatures(false)
        }
    }

    private fun disconnect() {
        client?.let {
            it.onDisconnected = null
            it.close()
        }
        client = null
        handleDisconnected()
    }

    private fun probeFeatures(showDialog: Boolean) {
        if (!connected) {
            toast(getString(R.string.ui_connect_first))
            return
        }
        val chars = services.flatMap { it.characteristics }
        val battery = chars.any {
            it.uuid == BATTERY_LEVEL &&
                it.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0
        }
        val vcs = services.firstOrNull { it.uuid == VCS_SERVICE }
            ?.getCharacteristic(VCS_CONTROL_POINT) != null
        val mcs = services.firstOrNull { it.uuid == MCS_SERVICE }
            ?.getCharacteristic(MCS_CONTROL_POINT) != null
        val writable = chars.count { hasWrite(it) }
        val readable = chars.count {
            it.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0
        }

        binding.batteryButton.isEnabled = battery
        binding.mediaButton.isEnabled = vcs || mcs
        binding.writeCharButton.isEnabled = writable > 0
        binding.writeAllButton.isEnabled = writable > 0
        binding.probeButton.isEnabled = true

        val text = buildString {
            appendLine(getString(R.string.ui_probe_battery_available, yesNo(battery)))
            appendLine(getString(R.string.ui_probe_media_available, yesNo(vcs || mcs)))
            appendLine(getString(R.string.ui_probe_read_count, readable))
            append(getString(R.string.ui_probe_write_count, writable))
            if (!vcs && !mcs) {
                appendLine()
                append(getString(R.string.ui_probe_no_media_hint))
            }
        }
        EventLog.info("PROBE", text.replace("\n", "; "))
        if (showDialog) {
            showBatteryInfo(getString(R.string.ui_probe_results), text)
        } else {
            binding.devStatus.text = getString(R.string.ui_probe_battery_available, yesNo(battery))
        }
    }

    private fun yesNo(value: Boolean): String =
        getString(if (value) R.string.ui_yes else R.string.ui_no)

    private fun handleDisconnected() {
        connected = false
        suppressWriteRecording = false
        subscribed.clear()
        services = emptyList()
        stopClone()
        scriptJob?.cancel()
        scriptJob = null
        binding.scriptsButton.text = getString(R.string.ui_scripts)
        binding.connectButton.isEnabled = true
        binding.connectButton.text = getString(R.string.ui_connect)
        binding.autoScanButton.isEnabled = false
        binding.cloneButton.isEnabled = false
        binding.scriptsButton.isEnabled = false
        binding.batteryButton.isEnabled = false
        binding.mediaButton.isEnabled = false
        binding.writeCharButton.isEnabled = false
        binding.writeAllButton.isEnabled = false
        binding.probeButton.isEnabled = false
        binding.devStatus.text = getString(R.string.ui_disconnected)
        adapter.rows = buildRows()
    }

    private fun buildProfile(): AdProfile? {
        val manufacturer = entries.firstOrNull { it.type == 0xFF }?.let { Hex.format(it.value) }
        val uuids = AdParser.serviceUuids(entries)
        val address = device.address
        val name = deviceName ?: address
        return AdProfile(
            id = ProfileStore.profileIdFor(address),
            name = name,
            manufacturerHex = manufacturer,
            serviceUuids = uuids,
            connectable = true,
            source = address,
            serviceData = AdParser.serviceData(entries)
        )
    }

    private fun saveProfile() {
        val profile = buildProfile()
        if (profile == null) {
            toast(getString(R.string.ui_could_not_create_device_profile))
            return
        }
        val added = ProfileStore.add(profile)
        toast(
            when {
                added && !profile.hasPayload() -> getString(R.string.ui_saved_by_address_no_advertising_data)
                added -> getString(R.string.ui_profile_saved, profile.name)
                else -> getString(R.string.ui_profile_already_saved)
            }
        )
    }

    private fun toggleClone() {
        if (cloneServer != null) {
            stopClone()
            return
        }
        if (!connected) {
            toast(getString(R.string.ui_connect_to_the_device_first))
            return
        }
        showCloneModeDialog()
    }

    private fun showCloneModeDialog() {
        if (!connected) {
            toast(getString(R.string.ui_connect_to_the_device_first))
            return
        }
        val ui = DialogCloneModeBinding.inflate(layoutInflater)
        val labels = arrayOf(
            getString(R.string.ui_clone_mode_empty),
            getString(R.string.ui_clone_mode_snapshot),
            getString(R.string.ui_clone_mode_relay)
        )
        ui.cloneCurrentMode.text = getString(R.string.ui_clone_mode_current, labels[Prefs.cloneMode])
        val dialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.ui_clone_mode_title))
            .setView(ui.root)
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .create()
        fun pick(mode: Int) {
            Prefs.cloneMode = mode
            dialog.dismiss()
            requestClone(mode)
        }
        ui.btnCloneEmpty.setOnClickListener { pick(0) }
        ui.btnCloneSnapshot.setOnClickListener { pick(1) }
        ui.btnCloneRelay.setOnClickListener { pick(2) }
        dialog.show()
    }

    private fun requestClone(mode: Int) {
        pendingCloneMode = mode
        val needsPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_ADVERTISE) !=
            PackageManager.PERMISSION_GRANTED
        if (needsPermission) {
            advertisePermission.launch(Manifest.permission.BLUETOOTH_ADVERTISE)
        } else {
            startCloneNow(mode)
        }
    }

    private fun startCloneNow(mode: Int) {
        val profile = buildProfile()
        if (profile == null) {
            toast(getString(R.string.ui_no_advertising_data))
            return
        }
        if (!profile.hasPayload()) {
            toast(getString(R.string.ui_no_advertising_data_available))
            return
        }
        val specs = services.map { service ->
            CloneServer.ServiceSpec(
                service.uuid,
                service.characteristics.map { CloneServer.CharSpec(it.uuid, it.properties) }
            )
        }
        if (specs.isEmpty()) {
            toast(getString(R.string.ui_no_services_available))
            return
        }
        if (mode == 2 && client == null) {
            toast(getString(R.string.ui_connect_to_the_device_first))
            return
        }
        val server = CloneServer(applicationContext)
        server.modeLabel = when (mode) {
            1 -> getString(R.string.ui_clone_mode_snapshot)
            2 -> getString(R.string.ui_clone_mode_relay)
            else -> getString(R.string.ui_clone_mode_empty)
        }
        server.onState = { state ->
            runOnUiThread {
                if (!isFinishing && !isDestroyed) binding.devStatus.text = state
            }
        }
        cloneServer = server
        binding.cloneButton.isEnabled = false
        lifecycleScope.launch {
            var ok = false
            var error: String? = null
            try {
                if (mode == 1) {
                    binding.devStatus.text = getString(R.string.ui_clone_snapshot_reading)
                    val snapshot = LinkedHashMap<UUID, ByteArray>()
                    val gatt = client
                    if (gatt != null) {
                        for (ch in services.flatMap { it.characteristics }) {
                            if (ch.properties and BluetoothGattCharacteristic.PROPERTY_READ == 0) continue
                            val result = gatt.read(ch)
                            if (result.ok) result.value?.let { snapshot[ch.uuid] = it.copyOf() }
                        }
                    }
                    server.snapshot.putAll(snapshot)
                    EventLog.info("CLONE", "снимок значений: ${snapshot.size}")
                }
                if (mode == 2) {
                    server.bridge = client
                }
                ok = server.start(profile, specs)
            } catch (e: Exception) {
                error = e.message
                EventLog.error("CLONE", "ошибка запуска клона", throwable = e)
            } finally {
                binding.cloneButton.isEnabled = true
            }
            if (ok) {
                binding.cloneButton.text = getString(R.string.ui_stop_clone)
                EventLog.info("CLONE", getString(R.string.ui_clone_started))
            } else {
                cloneServer = null
                binding.cloneButton.isEnabled = true
                toast(
                    if (!error.isNullOrBlank()) error
                    else getString(R.string.ui_clone_failed)
                )
            }
        }
    }

    private fun stopClone() {
        cloneServer?.stop()
        cloneServer = null
        if (::binding.isInitialized) binding.cloneButton.text = getString(R.string.ui_clone)
    }

    private fun startVulnScan() {
        if (!connected) {
            toast(getString(R.string.ui_connect_first))
            return
        }
        val gatt = client ?: return
        if (vulnJob?.isActive == true) return
        binding.autoScanButton.isEnabled = false
        EventLog.info("VULN", getString(R.string.ui_check_started), details = device.address)
        vulnJob = lifecycleScope.launch {
            try {
                val scanner = VulnScanner(gatt, device)
                val result = scanner.scan(services) { progress ->
                    binding.devStatus.text = progress
                }
                findings.clear()
                findings.addAll(result)
                adapter.rows = buildRows()
                binding.devStatus.text = getString(R.string.ui_check_findings, result.size)
                EventLog.info(
                    "VULN",
                    getString(R.string.ui_check_complete),
                    details = result.joinToString("; ") { "${it.severity}/${it.title}" }
                )
                toast(getString(R.string.ui_findings_see_list_and_journal, result.size))
            } catch (e: CancellationException) {
                EventLog.info("VULN", getString(R.string.ui_check_interrupted))
                throw e
            } catch (e: Exception) {
                EventLog.error("VULN", getString(R.string.ui_check_failed), throwable = e)
                binding.devStatus.text = getString(R.string.ui_check_error, e.message)
                toast(getString(R.string.ui_error, e.message))
            } finally {
                binding.autoScanButton.isEnabled = connected
            }
        }
    }

    private fun buildRows(): List<DeviceRow> {
        val rows = ArrayList<DeviceRow>()
        val rawText = raw?.let { Hex.format(it) } ?: getString(R.string.ui_no_data)
        rows += DeviceRow.Section(getString(R.string.ui_advertising_packet, rawText))
        entries.forEach { rows += DeviceRow.Adv(it) }
        rows += DeviceRow.Section(getString(R.string.ui_gatt_services, services.size))
        services.forEach { service ->
            rows += DeviceRow.Service(service)
            service.characteristics.forEach { ch ->
                rows += DeviceRow.Characteristic(ch, key(ch) in subscribed)
            }
        }
        if (findings.isNotEmpty()) {
            rows += DeviceRow.Section(getString(R.string.ui_findings_title, findings.size))
            findings.forEach { rows += DeviceRow.Finding(it.severity, it.title, it.detail) }
        }
        return rows
    }

    private fun key(ch: BluetoothGattCharacteristic): String =
        "${ch.service.uuid}:${ch.uuid}"

    private fun showCharacteristic(ch: BluetoothGattCharacteristic) {
        val p = ch.properties
        val actions = ArrayList<Pair<String, () -> Unit>>()
        if (p and BluetoothGattCharacteristic.PROPERTY_READ != 0) {
            actions += getString(R.string.ui_read) to { readCharacteristic(ch) }
        }
        if (p and (BluetoothGattCharacteristic.PROPERTY_WRITE or
                BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
            actions += getString(R.string.ui_write) to { showWriteDialog(ch) }
        }
        if (p and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or
                BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0) {
            val subscribedNow = key(ch) in subscribed
            actions += (if (subscribedNow) getString(R.string.ui_unsubscribe) else getString(R.string.ui_subscribe)) to {
                toggleNotifications(ch)
            }
        }
        if (ch.descriptors.isNotEmpty()) {
            actions += getString(R.string.ui_descriptors, ch.descriptors.size) to { showDescriptors(ch) }
        }
        if (actions.isEmpty()) actions += getString(R.string.ui_no_actions_available) to {}

        val builder = AlertDialog.Builder(this)
            .setTitle(Knowledge.characteristicLabel(ch.uuid))
        builder.setMessage(
            Knowledge.effect(ch.uuid)
                ?: getString(R.string.ui_supported_properties_read_write_notify) +
                    getString(R.string.ui_see_journal_for_read_or_write_errors)
        )
        builder
            .setItems(actions.map { it.first }.toTypedArray()) { _, which ->
                actions[which].second()
            }
            .setNegativeButton(getString(R.string.ui_close), null)
            .show()
    }

    private fun readCharacteristic(ch: BluetoothGattCharacteristic) {
        val gatt = client ?: return
        lifecycleScope.launch {
            val result = gatt.read(ch)
            val value = result.value ?: ByteArray(0)
            if (result.ok) {
                val text = Hex.format(value)
                binding.devStatus.text = "READ: $text"
                EventLog.info("READ", "${ch.uuid} → $text")
                toast(getString(R.string.ui_read_value, text))
            } else {
                binding.devStatus.text = getString(R.string.ui_read_failed_status, result.status)
                EventLog.warn(
                    "READ",
                    "${ch.uuid}: ${GattStatus.describe(result.status)}"
                )
            }
        }
    }

    private fun showAuditMenu() {
        val items = arrayOf(
            getString(R.string.ui_audit_run),
            getString(R.string.ui_audit_bond),
            getString(R.string.ui_audit_link),
            getString(R.string.ui_audit_tracking),
            getString(R.string.ui_audit_cve),
            getString(R.string.ui_audit_snapshot),
            getString(R.string.ui_audit_replay_lab),
            getString(R.string.ui_audit_fuzzer),
            getString(R.string.ui_audit_export)
        )
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.ui_audit))
            .setItems(items) { _, which ->
                when (which) {
                    0 -> confirmAudit()
                    1 -> showBondInfo()
                    2 -> showLinkOptions()
                    3 -> showTrackingInfo()
                    4 -> showCveInfo()
                    5 -> captureSnapshot()
                    6 -> showReplayLab()
                    7 -> showFuzzerCharPicker()
                    8 -> showLastAudit()
                }
            }
            .setNegativeButton(getString(R.string.ui_close), null)
            .show()
    }

    private fun confirmAudit() {
        if (!connected || client == null) {
            toast(getString(R.string.ui_connect_first))
            return
        }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.ui_audit_run))
            .setMessage(getString(R.string.ui_audit_confirm))
            .setPositiveButton(getString(R.string.ui_continue)) { _, _ ->
                client?.let { performAudit(it) }
            }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

    private fun showReplayLab() {
        if (!connected || client == null) {
            toast(getString(R.string.ui_connect_first))
            return
        }
        val count = replaySteps.size
        val items = arrayOf(
            getString(R.string.ui_replay_last),
            getString(R.string.ui_replay_all, count),
            getString(R.string.ui_replay_export),
            getString(R.string.ui_replay_clear)
        )
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.ui_replay_title))
            .setMessage(getString(R.string.ui_replay_hint, count))
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        val last = replaySteps.lastOrNull()
                        if (last == null) toast(getString(R.string.ui_replay_empty))
                        else confirmReplay(listOf(last))
                    }
                    1 -> if (replaySteps.isEmpty()) {
                        toast(getString(R.string.ui_replay_empty))
                    } else {
                        confirmReplay(replaySteps.toList())
                    }
                    2 -> exportReplay()
                    3 -> {
                        replaySteps.clear()
                        toast(getString(R.string.ui_replay_cleared))
                    }
                }
            }
            .setNegativeButton(getString(R.string.ui_close), null)
            .show()
    }

    private fun confirmReplay(steps: List<ReplayStep>) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.ui_replay_title))
            .setMessage(getString(R.string.ui_replay_confirm, steps.size))
            .setPositiveButton(getString(R.string.ui_continue)) { _, _ -> performReplay(steps) }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

    private fun performReplay(steps: List<ReplayStep>) {
        val gatt = client ?: run {
            toast(getString(R.string.ui_connect_first))
            return
        }
        lifecycleScope.launch {
            binding.devStatus.text = getString(R.string.ui_replay_running)
            suppressWriteRecording = true
            var ok = 0
            var failed = 0
            for (step in steps) {
                val ch = services.flatMap { it.characteristics }.firstOrNull { it.uuid == step.uuid }
                if (ch == null) {
                    failed++
                    EventLog.warn("REPLAY", "${step.uuid}: характеристика не найдена")
                    continue
                }
                val result = gatt.write(ch, step.value, step.withResponse)
                if (result.ok) {
                    ok++
                    EventLog.info("REPLAY", "${BleUuids.short(ch.uuid)}: ${Hex.format(step.value)}")
                } else {
                    failed++
                    EventLog.warn("REPLAY", "${BleUuids.short(ch.uuid)}: ${GattStatus.describe(result.status)}")
                }
                delay(250)
            }
            suppressWriteRecording = false
            binding.devStatus.text = getString(R.string.ui_replay_done, ok, failed)
            showBatteryInfo(
                getString(R.string.ui_replay_title),
                getString(R.string.ui_replay_done, ok, failed)
            )
        }
    }

    private fun exportReplay() {
        if (replaySteps.isEmpty()) {
            toast(getString(R.string.ui_replay_empty))
            return
        }
        val array = JSONArray()
        replaySteps.forEach { step ->
            array.put(JSONObject().apply {
                put("op", "write")
                put("uuid", step.uuid.toString())
                put("hex", Hex.format(step.value))
                put("withResponse", step.withResponse)
            })
            array.put(JSONObject().apply {
                put("op", "delay")
                put("ms", 250)
            })
        }
        val json = array.toString(2)
        prefs.edit().putString("last_replay_json", json).apply()
        val dir = File(getExternalFilesDir(null), "replay").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val file = File(dir, "replay-$stamp.json")
        runCatching { file.writeText(json) }
        runCatching {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("BLEScope replay", json))
        }
        EventLog.info("REPLAY", "экспорт ${replaySteps.size} команд: ${file.absolutePath}")
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.ui_replay_title))
            .setMessage(getString(R.string.ui_replay_exported, file.absolutePath))
            .setPositiveButton(getString(R.string.ui_ok), null)
            .show()
    }

    private fun showFuzzerCharPicker() {
        if (!connected || client == null) {
            toast(getString(R.string.ui_connect_first))
            return
        }
        val writable = services.flatMap { it.characteristics }.filter { hasWrite(it) }
        if (writable.isEmpty()) {
            toast(getString(R.string.ui_fuzzer_no_write))
            return
        }
        val labels = writable.map { Knowledge.characteristicLabel(it.uuid) }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.ui_fuzzer_select_char))
            .setItems(labels) { _, which -> showFuzzerValues(writable[which]) }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

    private fun showFuzzerValues(ch: BluetoothGattCharacteristic) {
        val readable = ch.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0
        val warning = getString(R.string.ui_fuzzer_warning) +
            if (!readable) "\n\n" + getString(R.string.ui_fuzzer_no_backup) else ""
        val input = EditText(this).apply {
            hint = getString(R.string.ui_fuzzer_values_hint)
            setText("00, 01, 02, FF, 0000, 0001, 0100, FFFF")
            inputType = InputType.TYPE_CLASS_TEXT
            typeface = Typeface.MONOSPACE
        }
        AlertDialog.Builder(this)
            .setTitle(
                getString(R.string.ui_fuzzer_title) + "\n" +
                    Knowledge.characteristicLabel(ch.uuid)
            )
            .setMessage(warning)
            .setView(input)
            .setPositiveButton(getString(R.string.ui_fuzzer_start)) { _, _ ->
                startFuzzer(ch, input.text.toString())
            }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

    private fun startFuzzer(ch: BluetoothGattCharacteristic, raw: String) {
        val candidates = raw.split(Regex("[,\\s]+"))
            .filter { it.isNotBlank() }
            .mapNotNull { Hex.parse(it) }
            .filter { it.size in 1..32 }
            .take(16)
        if (candidates.isEmpty()) {
            toast(getString(R.string.ui_fuzzer_invalid))
            return
        }
        val gatt = client ?: run {
            toast(getString(R.string.ui_connect_first))
            return
        }
        val readable = ch.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0
        val withResponse = ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0
        lifecycleScope.launch {
            suppressWriteRecording = true
            try {
                binding.devStatus.text = getString(R.string.ui_fuzzer_running)
                var backup: ByteArray? = null
                if (readable) {
                    val result = gatt.read(ch)
                    if (result.ok) backup = result.value?.copyOf()
                }
                val lines = ArrayList<String>()
                lines += getString(
                    R.string.ui_fuzzer_backup,
                    backup?.let { Hex.format(it) } ?: "—"
                )
                for (candidate in candidates) {
                    val write = gatt.write(ch, candidate, withResponse)
                    var readback = "—"
                    if (write.ok && readable) {
                        val read = gatt.read(ch)
                        readback = if (read.ok) {
                            val value = read.value ?: ByteArray(0)
                            Hex.format(value) + if (value.contentEquals(candidate)) " ==" else " !="
                        } else {
                            "err ${read.status}"
                        }
                    }
                    lines += getString(
                        R.string.ui_fuzzer_line,
                        Hex.format(candidate),
                        if (write.ok) "OK" else "err ${write.status}",
                        readback
                    )
                    EventLog.info(
                        "FUZZ",
                        "${BleUuids.short(ch.uuid)} <- ${Hex.format(candidate)}: " +
                            (if (write.ok) "write OK" else GattStatus.describe(write.status)) +
                            "; readback=$readback"
                    )
                    delay(200)
                }
                if (backup != null) {
                    val restore = gatt.write(ch, backup, withResponse)
                    var verify = ""
                    if (restore.ok && readable) {
                        val read = gatt.read(ch)
                        verify = if (read.ok) {
                            if (read.value?.contentEquals(backup) == true) " (verified)" else " (diff)"
                        } else {
                            " (read err)"
                        }
                    }
                    lines += getString(
                        R.string.ui_fuzzer_restore,
                        if (restore.ok) "OK" else "err ${restore.status}",
                        verify
                    )
                } else {
                    lines += getString(R.string.ui_fuzzer_no_backup)
                }
                val report = lines.joinToString("\n")
                EventLog.info("FUZZ", report.replace("\n", "; "))
                binding.devStatus.text = getString(R.string.ui_fuzzer_done, candidates.size)
                showBatteryInfo(getString(R.string.ui_fuzzer_title), report)
            } finally {
                suppressWriteRecording = false
            }
        }
    }

    private fun showLastAudit() {
        val report = lastAuditReport
        if (report == null) {
            toast(getString(R.string.ui_audit_nothing))
            return
        }
        showAuditReport(report)
    }

    private fun captureSnapshot() {
        if (!connected || client == null) {
            toast(getString(R.string.ui_connect_first))
            return
        }
        val gatt = client ?: return
        lifecycleScope.launch {
            binding.devStatus.text = getString(R.string.ui_snapshot_reading)
            val readable = services.flatMap { it.characteristics }.filter {
                it.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0
            }
            val current = LinkedHashMap<String, ByteArray>()
            for (ch in readable.take(80)) {
                val result = gatt.read(ch)
                if (result.ok) {
                    current[backupKey(ch)] = result.value?.copyOf() ?: ByteArray(0)
                }
            }
            val previous = lastReadSnapshot
            lastReadSnapshot = current
            val text = if (previous == null) {
                getString(R.string.ui_snapshot_first, current.size)
            } else {
                val lines = ArrayList<String>()
                current.forEach { (key, value) ->
                    val old = previous[key]
                    when {
                        old == null -> lines += getString(
                            R.string.ui_snapshot_added, snapshotLabel(key), Hex.format(value)
                        )
                        !old.contentEquals(value) -> {
                            val count = maxOf(old.size, value.size)
                            val positions = (0 until count).filter { i ->
                                (old.getOrNull(i) ?: 0) != (value.getOrNull(i) ?: 0)
                            }.take(32).joinToString(",")
                            lines += getString(
                                R.string.ui_snapshot_changed_line,
                                snapshotLabel(key),
                                Hex.format(old),
                                Hex.format(value),
                                positions.ifEmpty { "—" }
                            )
                        }
                    }
                }
                previous.keys.filter { it !in current }.forEach {
                    lines += getString(R.string.ui_snapshot_removed, snapshotLabel(it))
                }
                if (lines.isEmpty()) {
                    getString(R.string.ui_snapshot_same)
                } else {
                    getString(R.string.ui_snapshot_changed, lines.size) + "\n\n" +
                        lines.joinToString("\n")
                }
            }
            EventLog.info("SNAP", text.replace("\n", "; "))
            if (!isFinishing && !isDestroyed) {
                binding.devStatus.text = getString(R.string.ui_snapshot_done, current.size)
                showBatteryInfo(getString(R.string.ui_snapshot_title), text)
            }
        }
    }

    private fun snapshotLabel(key: String): String {
        val uuid = key.substringAfterLast(':')
        return runCatching { BleUuids.short(UUID.fromString(uuid)) }.getOrElse { uuid }
    }

    private fun showAuditReport(report: Map<String, String>) {
        val text = report.entries.joinToString("\n") { "${it.key}: ${it.value}" }
        showBatteryInfo(getString(R.string.ui_audit), text)
    }

    private fun bondStateLabel(state: Int): String = getString(
        when (state) {
            BluetoothDevice.BOND_BONDED -> R.string.ui_bond_bonded
            BluetoothDevice.BOND_BONDING -> R.string.ui_bond_bonding
            else -> R.string.ui_bond_none
        }
    )

    private fun showBondInfo() {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.ui_audit_bond))
            .setMessage(
                getString(R.string.ui_bond_state, bondStateLabel(device.bondState)) +
                    "\n\n" + getString(R.string.ui_bond_hint)
            )
            .setPositiveButton(getString(R.string.ui_pair)) { _, _ ->
                val ok = runCatching { device.createBond() }.getOrDefault(false)
                toast(
                    if (ok) getString(R.string.ui_pairing_requested)
                    else getString(R.string.ui_pairing_request_failed)
                )
                EventLog.info("BOND", "createBond=$ok, state=${bondStateLabel(device.bondState)}")
            }
            .setNegativeButton(getString(R.string.ui_close), null)
            .show()
    }

    private fun showLinkOptions() {
        val items = arrayOf(
            getString(R.string.ui_link_mtu),
            getString(R.string.ui_link_phy),
            getString(R.string.ui_link_priority)
        )
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.ui_link_title))
            .setItems(items) { _, which ->
                val gatt = client ?: return@setItems
                when (which) {
                    0 -> lifecycleScope.launch {
                        val mtu = gatt.requestMtu(247)
                        val text = if (mtu != null && mtu > 0) {
                            getString(R.string.ui_mtu_result, mtu)
                        } else {
                            getString(R.string.ui_link_unsupported)
                        }
                        toast(text)
                        EventLog.info("LINK", text)
                        binding.devStatus.text = text
                    }
                    1 -> {
                        val ok = gatt.setPreferredPhy(
                            BluetoothDevice.PHY_LE_2M_MASK,
                            BluetoothDevice.PHY_LE_2M_MASK,
                            BluetoothDevice.PHY_OPTION_NO_PREFERRED
                        )
                        val text = getString(
                            R.string.ui_phy_result,
                            if (ok) "2M" else getString(R.string.ui_link_unsupported)
                        )
                        toast(text)
                        EventLog.info("LINK", text)
                    }
                    2 -> {
                        val ok = gatt.requestConnectionPriority(
                            android.bluetooth.BluetoothGatt.CONNECTION_PRIORITY_HIGH
                        )
                        val text = if (ok) getString(R.string.ui_priority_result)
                        else getString(R.string.ui_link_unsupported)
                        toast(text)
                        EventLog.info("LINK", text)
                    }
                }
            }
            .setNegativeButton(getString(R.string.ui_close), null)
            .show()
    }

    private fun showTrackingInfo() {
        val tracks = TrackingStore.trackingTracks()
        val body = if (tracks.isEmpty()) {
            getString(R.string.ui_tracking_none)
        } else {
            tracks.take(8).joinToString("\n\n") { track ->
                getString(
                    R.string.ui_tracking_found,
                    track.addresses.size,
                    track.addresses.joinToString(", ")
                ) + "\n" + track.rawHex.take(64)
            }
        }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.ui_tracking_title))
            .setMessage(body + "\n\n" + getString(R.string.ui_tracking_hint))
            .setPositiveButton(getString(R.string.ui_close), null)
            .show()
    }

    private fun showCveInfo() {
        val patch = Build.VERSION.SECURITY_PATCH.ifBlank { "?" }
        val status = if (patch != "?" && patch >= "2023-12-05") {
            getString(R.string.ui_cve_ok)
        } else {
            getString(R.string.ui_cve_old)
        }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.ui_cve_title))
            .setMessage(
                getString(R.string.ui_cve_patch, patch) +
                    "\n\n" + status + "\n\n" + getString(R.string.ui_cve_note)
            )
            .setPositiveButton(getString(R.string.ui_close), null)
            .show()
    }

    private fun performAudit(gatt: GattClient) {
        lifecycleScope.launch {
            binding.devStatus.text = getString(R.string.ui_audit_running)
            suppressWriteRecording = true
            val report = LinkedHashMap<String, String>()
            val chars = services.flatMap { it.characteristics }
            val readable = chars.filter {
                it.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0
            }
            val writable = chars.filter { hasWrite(it) }
            val notifyCount = chars.count {
                it.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or
                    BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
            }
            val patch = Build.VERSION.SECURITY_PATCH.ifBlank { "?" }
            report[getString(R.string.ui_audit_bond_label)] = bondStateLabel(device.bondState)
            lastPairingVariant?.let {
                report[getString(R.string.ui_audit_pairing_label)] =
                    getString(R.string.ui_pairing_variant, it)
            }
            report[getString(R.string.ui_audit_patch_label)] = patch
            report[getString(R.string.ui_audit_counts_label)] = getString(
                R.string.ui_audit_counts_value, chars.size, readable.size, writable.size, notifyCount
            )

            val backup = LinkedHashMap<String, ByteArray>()
            var readOk = 0
            var readFail = 0
            for (ch in readable.take(80)) {
                val result = gatt.read(ch)
                if (result.ok) {
                    readOk++
                    result.value?.let {
                        backup[backupKey(ch)] = it.copyOf()
                        backupValues[backupKey(ch)] = it.copyOf()
                    }
                } else {
                    readFail++
                }
            }
            report[getString(R.string.ui_audit_read_label)] =
                getString(R.string.ui_audit_read_value, readOk, readFail)

            var writeOk = 0
            var writeFail = 0
            var readbackOk = 0
            var readbackDiff = 0
            for (ch in writable.take(40)) {
                val write = gatt.write(ch, ByteArray(0), true)
                if (write.ok) {
                    writeOk++
                    if (ch.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0) {
                        val read = gatt.read(ch)
                        if (read.ok && read.value?.isEmpty() == true) readbackOk++ else readbackDiff++
                    }
                } else {
                    writeFail++
                }
            }
            report[getString(R.string.ui_audit_write_label)] =
                getString(R.string.ui_audit_write_value, writeOk, writeFail)
            report[getString(R.string.ui_audit_readback_label)] =
                getString(R.string.ui_audit_readback_value, readbackOk, readbackDiff)

            var restoreOk = 0
            var restoreFail = 0
            var verifyOk = 0
            var verifyFail = 0
            for ((key, value) in backup) {
                val ch = chars.firstOrNull { backupKey(it) == key } ?: continue
                if (!hasWrite(ch)) continue
                val write = gatt.write(ch, value, true)
                if (write.ok) {
                    restoreOk++
                    if (ch.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0) {
                        val read = gatt.read(ch)
                        if (read.ok && read.value?.contentEquals(value) == true) verifyOk++ else verifyFail++
                    }
                } else {
                    restoreFail++
                }
            }
            report[getString(R.string.ui_audit_restore_label)] =
                getString(R.string.ui_audit_restore_value, restoreOk, restoreFail)
            report[getString(R.string.ui_audit_verify_label)] =
                getString(R.string.ui_audit_verify_value, verifyOk, verifyFail)

            val replayKey = backup.keys.firstOrNull { key ->
                chars.any { backupKey(it) == key && hasWrite(it) }
            }
            if (replayKey != null) {
                val ch = chars.first { backupKey(it) == replayKey }
                val value = backup.getValue(replayKey)
                var accepted = 0
                repeat(2) { if (gatt.write(ch, value, true).ok) accepted++ }
                report[getString(R.string.ui_audit_replay_label)] =
                    getString(R.string.ui_audit_replay_value, accepted)
            }

            val track = TrackingStore.trackFor(device.address)
            report[getString(R.string.ui_audit_tracking_label)] = if (track != null) {
                getString(R.string.ui_audit_tracking_value, track.addresses.size)
            } else {
                "—"
            }
            report[getString(R.string.ui_audit_cve_label)] =
                if (patch != "?" && patch >= "2023-12-05") getString(R.string.ui_cve_ok)
                else getString(R.string.ui_cve_old)
            report[getString(R.string.ui_audit_report_label)] = exportAudit(report)
            lastAuditReport = report
            EventLog.info(
                "AUDIT",
                report.entries.joinToString("; ") { "${it.key}=${it.value}" }
            )
            suppressWriteRecording = false
            if (!isFinishing && !isDestroyed) {
                binding.devStatus.text = getString(R.string.ui_audit_done)
                adapter.rows = buildRows()
                showAuditReport(report)
            }
        }
    }

    private fun exportAudit(report: Map<String, String>): String {
        val dir = File(getExternalFilesDir(null), "audit").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val base = "audit-${device.address.replace(':', '-')}-$stamp"
        val csv = File(dir, "$base.csv")
        csv.writeText(buildString {
            appendLine("field,value")
            report.forEach { (key, value) ->
                appendLine(
                    "\"${key.replace("\"", "\"\"")}\",\"${value.replace("\"", "\"\"")}\""
                )
            }
        })
        val json = File(dir, "$base.json")
        val obj = JSONObject()
        report.forEach { (key, value) -> obj.put(key, value) }
        json.writeText(obj.toString(2))
        return "${csv.absolutePath}; ${json.absolutePath}"
    }

    private fun chooseWritableCharacteristic() {
        if (!connected) {
            toast(getString(R.string.ui_connect_first))
            return
        }
        val writable = services.flatMap { it.characteristics }.filter { hasWrite(it) }
        if (writable.isEmpty()) {
            toast(getString(R.string.ui_no_writable_characteristics))
            return
        }
        val labels = writable.map { Knowledge.characteristicLabel(it.uuid) }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.ui_select_a_characteristic))
            .setItems(labels) { _, which -> showWriteDialog(writable[which]) }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

    private fun showWriteAllDialog() {
        if (!connected) {
            toast(getString(R.string.ui_connect_first))
            return
        }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.ui_write_all_title))
            .setMessage(getString(R.string.ui_write_all_message))
            .setPositiveButton(getString(R.string.ui_write_all_clear)) { _, _ -> confirmClearAll() }
            .setNeutralButton(getString(R.string.ui_write_all_restore)) { _, _ -> restoreBackup() }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

    private fun confirmClearAll() {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.ui_write_confirm_title))
            .setMessage(getString(R.string.ui_write_confirm))
            .setPositiveButton(getString(R.string.ui_continue)) { _, _ -> clearAllWritable() }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .show()
    }

    private fun clearAllWritable() {
        val gatt = client ?: return
        val writable = services.flatMap { it.characteristics }.filter { hasWrite(it) }
        if (writable.isEmpty()) {
            toast(getString(R.string.ui_no_writable_characteristics))
            return
        }
        lifecycleScope.launch {
            binding.devStatus.text = getString(R.string.ui_reading_all)
            suppressWriteRecording = true
            var read = 0
            var backedUp = 0
            for (ch in services.flatMap { it.characteristics }) {
                if (ch.properties and BluetoothGattCharacteristic.PROPERTY_READ == 0) continue
                if (read >= 80) break
                read++
                val result = gatt.read(ch)
                if (result.ok) {
                    result.value?.let {
                        backupValues[backupKey(ch)] = it.copyOf()
                        backedUp++
                    }
                }
            }
            EventLog.info("WRITE", getString(R.string.ui_backup_saved, backedUp))

            var ok = 0
            var failed = 0
            for (ch in writable) {
                val result = gatt.write(ch, ByteArray(0), true)
                if (result.ok) {
                    ok++
                } else {
                    failed++
                    EventLog.warn(
                        "WRITE",
                        "${ch.uuid}: ${GattStatus.describe(result.status)}"
                    )
                }
            }
            suppressWriteRecording = false
            if (!isFinishing && !isDestroyed) {
                binding.devStatus.text = getString(R.string.ui_write_all_done, ok, failed)
                showBatteryInfo(
                    getString(R.string.ui_write_all_title),
                    getString(R.string.ui_write_all_done, ok, failed)
                )
            }
        }
    }

    private fun restoreBackup() {
        if (backupValues.isEmpty()) {
            toast(getString(R.string.ui_restore_nothing))
            return
        }
        val gatt = client ?: run {
            toast(getString(R.string.ui_connect_first))
            return
        }
        lifecycleScope.launch {
            suppressWriteRecording = true
            val all = services.flatMap { it.characteristics }
            var ok = 0
            var failed = 0
            backupValues.forEach { (key, value) ->
                val ch = all.firstOrNull { backupKey(it) == key } ?: return@forEach
                val result = gatt.write(ch, value, true)
                if (result.ok) {
                    ok++
                } else {
                    failed++
                    EventLog.warn(
                        "WRITE",
                        "${ch.uuid}: ${GattStatus.describe(result.status)}"
                    )
                }
            }
            suppressWriteRecording = false
            if (!isFinishing && !isDestroyed) {
                binding.devStatus.text = getString(R.string.ui_restore_done, ok, failed)
                showBatteryInfo(
                    getString(R.string.ui_write_all_title),
                    getString(R.string.ui_restore_done, ok, failed)
                )
            }
        }
    }

    private fun hasWrite(ch: BluetoothGattCharacteristic): Boolean =
        ch.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or
            BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0

    private fun backupKey(ch: BluetoothGattCharacteristic): String =
        "${ch.service.uuid}:${ch.uuid}"

    private suspend fun backupCharacteristic(ch: BluetoothGattCharacteristic) {
        if (ch.properties and BluetoothGattCharacteristic.PROPERTY_READ == 0) return
        val gatt = client ?: return
        val result = gatt.read(ch)
        if (result.ok) {
            result.value?.let { backupValues[backupKey(ch)] = it.copyOf() }
        }
    }

    private fun showWriteDialog(ch: BluetoothGattCharacteristic) {
        val dialogBinding = DialogWriteBinding.inflate(layoutInflater)
        val dialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.ui_write_to, BleUuids.short(ch.uuid)))
            .setView(dialogBinding.root)
            .setPositiveButton(getString(R.string.ui_send), null)
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val text = dialogBinding.writeValue.text.toString()
                val bytes = if (dialogBinding.writeHex.isChecked) Hex.parse(text) else text.toByteArray()
                when {
                    bytes == null -> toast(getString(R.string.ui_hex_requires_an_even_number_of_digits))
                    bytes.isEmpty() -> toast(getString(R.string.ui_empty_value))
                    else -> {
                        dialog.dismiss()
                        writeCharacteristic(ch, bytes, !dialogBinding.writeNoResponse.isChecked)
                    }
                }
            }
        }
        dialog.show()
    }

    private fun writeCharacteristic(
        ch: BluetoothGattCharacteristic,
        value: ByteArray,
        withResponse: Boolean
    ) {
        val gatt = client ?: return
        lifecycleScope.launch {
            backupCharacteristic(ch)
            val result = gatt.write(ch, value, withResponse)
            if (result.ok) {
                binding.devStatus.text = "WRITE: ${Hex.format(value)}"
                EventLog.info("WRITE", "${ch.uuid} ← ${Hex.format(value)}")
                toast(getString(R.string.ui_written))
            } else {
                binding.devStatus.text = getString(R.string.ui_write_failed_status, result.status)
                EventLog.warn(
                    "WRITE",
                    "${ch.uuid}: ${GattStatus.describe(result.status)}"
                )
            }
        }
    }

    private fun toggleNotifications(ch: BluetoothGattCharacteristic) {
        val gatt = client ?: return
        lifecycleScope.launch {
            val enable = key(ch) !in subscribed
            val ok = gatt.setNotifications(ch, enable)
            if (ok) {
                if (enable) subscribed += key(ch) else subscribed -= key(ch)
                binding.devStatus.text = if (enable) getString(R.string.ui_subscribed) else getString(R.string.ui_unsubscribed)
                EventLog.info("NOTIFY", "${ch.uuid} ${if (enable) "on" else "off"}")
                adapter.rows = buildRows()
            } else {
                binding.devStatus.text = getString(R.string.ui_could_not_change_subscription)
                EventLog.warn("NOTIFY", getString(R.string.ui_subscription_rejected, ch.uuid))
            }
        }
    }

    private fun showDescriptors(ch: BluetoothGattCharacteristic) {
        val descriptors = ch.descriptors
        val labels = descriptors.map { BleUuids.short(it.uuid) }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.ui_descriptor_title, BleUuids.short(ch.uuid)))
            .setItems(labels) { _, which -> readDescriptor(descriptors[which]) }
            .setNegativeButton(getString(R.string.ui_close), null)
            .show()
    }

    private fun readDescriptor(descriptor: BluetoothGattDescriptor) {
        val gatt = client ?: return
        lifecycleScope.launch {
            val result = gatt.readDescriptor(descriptor)
            if (result.ok) {
                val text = Hex.format(result.value ?: ByteArray(0))
                binding.devStatus.text = "DESC: $text"
                EventLog.info("DESC", "${descriptor.uuid} → $text")
                toast(getString(R.string.ui_descriptor, text))
            } else {
                binding.devStatus.text = getString(R.string.ui_descriptor_read_failed)
                EventLog.warn("DESC", "${descriptor.uuid}: ${GattStatus.describe(result.status)}")
            }
        }
    }

    private fun onNotify(ch: BluetoothGattCharacteristic, value: ByteArray) {
        val text = Hex.format(value)
        EventLog.info("NOTIFY", "${ch.uuid} ← $text")
        if (isFinishing || isDestroyed) return
        binding.devStatus.text = "NOTIFY: $text"
    }

    private fun scriptHeader(title: String) = android.widget.TextView(this).apply {
        val padding = (20 * resources.displayMetrics.density).toInt()
        setPadding(padding, padding, padding, padding)
        text = title
        textSize = 19f
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        if (com.athanas.blescope.settings.Prefs.theme == 3) {
            setBackgroundResource(R.drawable.cyber_header)
            setTextColor(context.getColor(R.color.cyber_secondary))
        }
    }

    private fun showScripts() {
        if (!connected) {
            toast(getString(R.string.ui_connect_to_the_device_first))
            return
        }
        if (scriptJob?.isActive == true) {
            scriptJob?.cancel()
            scriptJob = null
            binding.devStatus.text = getString(R.string.ui_script_stopped)
            return
        }
        val names = Scripts.builtIn.map { it.name }.toTypedArray()
        AlertDialog.Builder(this)
            .setCustomTitle(scriptHeader(getString(R.string.ui_device_scripts)))
            .setItems(names) { _, which -> startScript(Scripts.builtIn[which]) }
            .setNeutralButton(getString(R.string.ui_custom_json)) { _, _ -> showCustomScript() }
            .setNegativeButton(getString(R.string.ui_close), null)
            .show()
    }

    private fun showCustomScript() {
        val input = EditText(this).apply {
            if (com.athanas.blescope.settings.Prefs.theme == 3) {
                setBackgroundResource(R.drawable.cyber_panel)
                val inset = (16 * resources.displayMetrics.density).toInt()
                setPadding(inset, inset, inset, inset)
                typeface = android.graphics.Typeface.MONOSPACE
            }
            hint = DEFAULT_SCRIPT
            setText(prefs.getString("custom_script", DEFAULT_SCRIPT))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 5
            maxLines = 12
            typeface = Typeface.MONOSPACE
            setPadding(24, 16, 24, 16)
        }
        val dialog = AlertDialog.Builder(this)
            .setCustomTitle(scriptHeader(getString(R.string.ui_custom_json_script)))
            .setView(input)
            .setPositiveButton(getString(R.string.ui_run)) { _, _ ->
                val steps = Scripts.parse(input.text.toString())
                if (steps == null) {
                    toast(getString(R.string.ui_invalid_json_step_array))
                } else {
                    prefs.edit().putString("custom_script", input.text.toString()).apply()
                    startScript(Script("custom", getString(R.string.ui_custom_script), "", steps))
                }
            }
            .setNegativeButton(getString(R.string.ui_cancel), null)
            .setNeutralButton(getString(R.string.ui_load_replay_json), null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                val saved = prefs.getString("last_replay_json", null)
                val clip = runCatching {
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
                }.getOrNull()
                val text = saved?.takeIf { it.isNotBlank() }
                    ?: clip?.takeIf { it.isNotBlank() }
                if (text == null) {
                    toast(getString(R.string.ui_replay_json_none))
                } else {
                    input.setText(text)
                    toast(getString(R.string.ui_replay_json_loaded))
                }
            }
        }
        dialog.show()
    }

    private fun startScript(script: Script) {
        val gatt = client ?: return
        scriptJob?.cancel()
        binding.devStatus.text = getString(R.string.ui_script, script.name)
        binding.scriptsButton.text = getString(R.string.ui_stop_script)
        EventLog.info("SCRIPT", getString(R.string.ui_started, script.name), details = getString(R.string.ui_steps, script.steps.size))
        scriptJob = lifecycleScope.launch {
            try {
                val result = ScriptRunner(gatt, services).run(script.steps) { line ->
                    binding.devStatus.text = line
                    EventLog.info("SCRIPT", line)
                }
                binding.devStatus.text = getString(R.string.ui_script_complete_steps, result.executed)
                EventLog.info("SCRIPT", getString(R.string.ui_completed), details = getString(R.string.ui_steps, result.executed))
                toast(getString(R.string.ui_script_complete))
                showScriptResult(getString(R.string.ui_script_complete), getString(R.string.ui_script_result, result.executed))
            } catch (e: CancellationException) {
                EventLog.info("SCRIPT", getString(R.string.ui_script_cancel_log))
                throw e
            } catch (e: Exception) {
                EventLog.error("SCRIPT", getString(R.string.ui_script_failed), throwable = e)
                binding.devStatus.text = getString(R.string.ui_script_error, e.message)
                showScriptResult(getString(R.string.ui_script_interrupted), e.message ?: getString(R.string.ui_unknown_error))
            } finally {
                binding.scriptsButton.text = getString(R.string.ui_scripts)
            }
        }
    }

    private fun showScriptResult(title: String, message: String) {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(getString(R.string.ui_ok), null)
            .show()
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    private val prefs by lazy { getSharedPreferences("blescope_ui", MODE_PRIVATE) }

    private fun cleanName(raw: String?): String? =
        raw?.replace(Regex("[\\u0000-\\u001F\\u007F]"), "")?.trim()?.takeIf { it.isNotEmpty() }

    override fun onDestroy() {
        AppControl.unregister("device")
        runCatching { unregisterReceiver(bondReceiver) }
        stopClone()
        vulnJob?.cancel()
        scriptJob?.cancel()
        client?.let {
            it.onDisconnected = null
            it.close()
        }
        client = null
        super.onDestroy()
    }
}
