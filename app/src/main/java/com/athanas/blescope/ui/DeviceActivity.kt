package com.athanas.blescope.ui

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.text.InputType
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.KeyEvent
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
import com.athanas.blescope.ble.VulnScanner
import com.athanas.blescope.databinding.ActivityDeviceBinding
import com.athanas.blescope.databinding.DialogWriteBinding
import com.athanas.blescope.databinding.DialogMediaBinding
import com.athanas.blescope.log.EventLog
import com.athanas.blescope.settings.AppControl
import com.athanas.blescope.settings.DeviceBook
import com.athanas.blescope.settings.ThemeManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.UUID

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
    private var vulnJob: Job? = null
    private var scriptJob: Job? = null
    private var cloneServer: CloneServer? = null
    private var deviceName: String? = null

    private val connectPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) toggleConnection() else toast("Нужно разрешение Bluetooth Connect")
    }

    private val advertisePermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startCloneNow() else toast("Нужно разрешение Bluetooth Advertise")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeManager.applyActivityTheme(this)
        super.onCreate(savedInstanceState)
        binding = ActivityDeviceBinding.inflate(layoutInflater)
        setContentView(binding.root)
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
        raw = intent.getStringExtra(EXTRA_RAW)?.let { Hex.parse(it) }
        entries = AdParser.parse(raw)

        binding.devName.text = deviceName?.takeIf { it.isNotBlank() } ?: "(без имени)"
        binding.devAddress.text = address
        binding.devKind.text = Knowledge.identify(
            deviceName,
            AdParser.companyId(entries),
            AdParser.serviceUuids(entries).mapNotNull { BleUuids.parse(it) },
            AdParser.fastPairModel(entries)
        )
        binding.devStatus.text = "Не подключено"

        binding.contentList.layoutManager = LinearLayoutManager(this)
        binding.contentList.adapter = adapter
        adapter.rows = buildRows()

        binding.connectButton.setOnClickListener { requestToggle() }
        binding.autoScanButton.setOnClickListener { startVulnScan() }
        binding.scriptsButton.setOnClickListener { showScripts() }
        binding.saveProfileButton.setOnClickListener { saveProfile() }
        binding.cloneButton.setOnClickListener { toggleClone() }
        AppControl.register("device") {
            scriptJob?.cancel()
            scriptJob = null
            stopClone()
            disconnect()
        }

        EventLog.info("DEVICE", "открыто $address ${deviceName.orEmpty()}")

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
        item?.title = if (favorite) "Убрать из избранного" else "В избранное"
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_battery) {
            readBattery()
            return true
        }
        if (item.itemId == R.id.action_media) {
            showMediaDialog()
            return true
        }
        if (item.itemId == R.id.action_favorite) {
            val favorite = DeviceBook.toggleFavorite(device.address, deviceName ?: device.address)
            toast(if (favorite) "Добавлено в избранное" else "Удалено из избранного")
            EventLog.info("BOOK", "избранное: ${device.address} -> $favorite")
            invalidateOptionsMenu()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun readBattery() {
        if (!connected) {
            toast("Сначала подключитесь")
            return
        }
        val characteristic = services.flatMap { it.characteristics }
            .firstOrNull { it.uuid == BATTERY_LEVEL }
        if (characteristic == null) {
            EventLog.warn(
                "BATTERY",
                "Battery Level (2A19) не найден",
                details = "сервисов: ${services.size}; устройство не публикует заряд по GATT"
            )
            showBatteryInfo(
                "Заряд недоступен",
                "Устройство не публикует Battery Level (2A19) и сервис Battery (180F). " +
                    "Например, Sony показывает заряд только в фирменном приложении. Причина записана в журнал."
            )
            return
        }
        val gatt = client ?: run {
            toast("Нет соединения")
            return
        }
        lifecycleScope.launch {
            val result = gatt.read(characteristic)
            val value = result.value
            if (result.ok && value != null && value.isNotEmpty()) {
                val level = value[0].toInt() and 0xFF
                EventLog.info("BATTERY", "заряд: $level%", details = "2A19, ${value.size} байт")
                showBatteryInfo("Заряд: $level%", "Прочитано из Battery Level (2A19).")
            } else {
                val reason = if (result.ok) "пустой ответ" else GattStatus.describe(result.status)
                EventLog.warn("BATTERY", "заряд не получен: $reason")
                showBatteryInfo("Заряд не получен", reason)
            }
        }
    }

    private fun showBatteryInfo(title: String, message: String) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("ОК", null)
            .show()
    }

    private fun showMediaDialog() {
        val ui = DialogMediaBinding.inflate(layoutInflater)
        mediaUi = ui
        val dialog = AlertDialog.Builder(this)
            .setTitle("Медиа и команды")
            .setView(ui.root)
            .setNegativeButton("Закрыть", null)
            .create()
        ui.btnPrev.setOnClickListener { sendMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS, "prev") }
        ui.btnPlayPause.setOnClickListener {
            sendMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, "play/pause")
        }
        ui.btnNext.setOnClickListener { sendMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT, "next") }
        ui.btnVolDown.setOnClickListener { adjustVolume(AudioManager.ADJUST_LOWER, "vol-") }
        ui.btnVolUp.setOnClickListener { adjustVolume(AudioManager.ADJUST_RAISE, "vol+") }
        ui.btnMute.setOnClickListener { adjustVolume(AudioManager.ADJUST_MUTE, "mute") }
        ui.btnVcsDown.setOnClickListener { writeVcs(0x00, "down") }
        ui.btnVcsUp.setOnClickListener { writeVcs(0x01, "up") }
        ui.btnMcsPlay.setOnClickListener { writeMcs(0x01, "play") }
        ui.btnMcsPause.setOnClickListener { writeMcs(0x02, "pause") }
        ui.btnMcsNext.setOnClickListener { writeMcs(0x04, "next") }
        ui.btnWriteText.setOnClickListener { writeTextToCharacteristic() }
        dialog.setOnDismissListener { mediaUi = null }
        dialog.show()
    }

    private fun sendMediaKey(keyCode: Int, label: String) {
        val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        mediaStatus("медиа-клавиша $label отправлена (AVRCP/активный плеер)")
    }

    private fun adjustVolume(direction: Int, label: String) {
        val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
        mediaStatus("громкость: $label")
    }

    private fun writeVcs(opcode: Int, label: String) {
        val characteristic = services.firstOrNull { it.uuid == VCS_SERVICE }
            ?.getCharacteristic(VCS_CONTROL_POINT)
        if (characteristic == null) {
            mediaStatus("VCS не найден: устройство не отдаёт Volume Control Service")
            return
        }
        val gatt = client ?: run {
            mediaStatus("нет соединения")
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
            mediaStatus("MCS не найден: устройство не отдаёт Media Control Service")
            return
        }
        val gatt = client ?: run {
            mediaStatus("нет соединения")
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
            toast("Введите текст")
            return
        }
        val writable = services.flatMap { it.characteristics }.filter {
            it.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or
                BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
        }
        if (writable.isEmpty()) {
            mediaStatus("нет характеристик с записью — текст отправить некуда")
            return
        }
        val labels = writable.map { Knowledge.characteristicLabel(it.uuid) }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Куда записать текст")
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
            .setNegativeButton("Отмена", null)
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
        gatt.onNotification = { ch, value -> runOnUiThread { onNotify(ch, value) } }
        gatt.onDisconnected = {
            runOnUiThread {
                if (!isFinishing && !isDestroyed) handleDisconnected()
            }
        }
        client = gatt
        binding.connectButton.isEnabled = false
        binding.devStatus.text = "Подключение…"

        lifecycleScope.launch {
            val startedAt = System.currentTimeMillis()
            val ok = gatt.connect(device)
            if (!ok) {
                binding.devStatus.text = "Не удалось подключиться"
                EventLog.error(
                    "GATT",
                    "подключение к ${device.address} не удалось",
                    details = "проверьте: устройство в зоне, не занято другим телефоном, выключено сопряжение; см. status выше"
                )
                binding.connectButton.isEnabled = true
                client = null
                gatt.close()
                return@launch
            }
            binding.devStatus.text = "Обнаружение сервисов…"
            val found = gatt.discoverServices()
            binding.connectButton.isEnabled = true
            if (found == null) {
                binding.devStatus.text = "Сервисы не обнаружены"
                return@launch
            }
            connected = true
            EventLog.info(
                "GATT",
                "подключено к ${device.address}",
                details = "сервисов: ${found.size}, время: ${System.currentTimeMillis() - startedAt} мс"
            )
            services = found
            DeviceBook.touch(device.address, deviceName ?: device.address)
            binding.connectButton.text = "Отключиться"
            binding.autoScanButton.isEnabled = true
            binding.cloneButton.isEnabled = true
            binding.devStatus.text = "Подключено · сервисов: ${found.size}"
            adapter.rows = buildRows()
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

    private fun handleDisconnected() {
        connected = false
        subscribed.clear()
        services = emptyList()
        stopClone()
        binding.connectButton.isEnabled = true
        binding.connectButton.text = "Подключиться"
        binding.autoScanButton.isEnabled = false
        binding.cloneButton.isEnabled = false
        binding.devStatus.text = "Не подключено"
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
            toast("Не удалось собрать профиль устройства")
            return
        }
        val added = ProfileStore.add(profile)
        toast(
            when {
                added && !profile.hasPayload() -> "Сохранено по адресу: у устройства нет рекламных данных"
                added -> "Профиль сохранён: ${profile.name}"
                else -> "Профиль уже сохранён"
            }
        )
    }

    private fun toggleClone() {
        if (cloneServer != null) {
            stopClone()
            return
        }
        if (!connected) {
            toast("Сначала подключитесь к устройству")
            return
        }
        val needsPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_ADVERTISE) !=
            PackageManager.PERMISSION_GRANTED
        if (needsPermission) {
            advertisePermission.launch(Manifest.permission.BLUETOOTH_ADVERTISE)
        } else {
            startCloneNow()
        }
    }

    private fun startCloneNow() {
        val profile = buildProfile()
        if (profile == null) {
            toast("Нет данных рекламы для клона")
            return
        }
        if (!profile.hasPayload()) {
            toast("У устройства нет рекламных данных — клон невозможен")
            return
        }
        val specs = services.map { service ->
            CloneServer.ServiceSpec(
                service.uuid,
                service.characteristics.map { CloneServer.CharSpec(it.uuid, it.properties) }
            )
        }
        if (specs.isEmpty()) {
            toast("Нет сервисов для клона")
            return
        }
        val server = CloneServer(applicationContext)
        server.onState = { state ->
            runOnUiThread {
                if (!isFinishing && !isDestroyed) binding.devStatus.text = state
            }
        }
        cloneServer = server
        binding.cloneButton.isEnabled = false
        lifecycleScope.launch {
            val ok = server.start(profile, specs)
            binding.cloneButton.isEnabled = true
            if (ok) {
                binding.cloneButton.text = "Стоп клон"
                EventLog.info("CLONE", "клон запущен из карточки устройства")
            } else {
                cloneServer = null
                toast("Клон не запустился")
            }
        }
    }

    private fun stopClone() {
        cloneServer?.stop()
        cloneServer = null
        if (::binding.isInitialized) binding.cloneButton.text = "Клон"
    }

    private fun startVulnScan() {
        if (!connected) {
            toast("Сначала подключитесь")
            return
        }
        val gatt = client ?: return
        if (vulnJob?.isActive == true) return
        binding.autoScanButton.isEnabled = false
        EventLog.info("VULN", "старт автопроверки", details = device.address)
        vulnJob = lifecycleScope.launch {
            try {
                val scanner = VulnScanner(gatt, device)
                val result = scanner.scan(services) { progress ->
                    binding.devStatus.text = progress
                }
                findings.clear()
                findings.addAll(result)
                adapter.rows = buildRows()
                binding.devStatus.text = "Автопроверка: находок ${result.size}"
                EventLog.info(
                    "VULN",
                    "автопроверка завершена",
                    details = result.joinToString("; ") { "${it.severity}/${it.title}" }
                )
                toast("Находок: ${result.size} — смотрите список и журнал")
            } catch (e: CancellationException) {
                EventLog.info("VULN", "автопроверка прервана")
                throw e
            } catch (e: Exception) {
                EventLog.error("VULN", "автопроверка упала", throwable = e)
                binding.devStatus.text = "Ошибка автопроверки: ${e.message}"
                toast("Ошибка: ${e.message}")
            } finally {
                binding.autoScanButton.isEnabled = connected
            }
        }
    }

    private fun buildRows(): List<DeviceRow> {
        val rows = ArrayList<DeviceRow>()
        val rawText = raw?.let { Hex.format(it) } ?: "нет данных"
        rows += DeviceRow.Section("Рекламный пакет · $rawText")
        entries.forEach { rows += DeviceRow.Adv(it) }
        rows += DeviceRow.Section("GATT · сервисов: ${services.size}")
        services.forEach { service ->
            rows += DeviceRow.Service(service)
            service.characteristics.forEach { ch ->
                rows += DeviceRow.Characteristic(ch, key(ch) in subscribed)
            }
        }
        if (findings.isNotEmpty()) {
            rows += DeviceRow.Section("Автопроверка уязвимостей · находок: ${findings.size}")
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
            actions += "Прочитать" to { readCharacteristic(ch) }
        }
        if (p and (BluetoothGattCharacteristic.PROPERTY_WRITE or
                BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
            actions += "Записать…" to { showWriteDialog(ch) }
        }
        if (p and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or
                BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0) {
            val subscribedNow = key(ch) in subscribed
            actions += (if (subscribedNow) "Отписаться от уведомлений" else "Подписаться на уведомления") to {
                toggleNotifications(ch)
            }
        }
        if (ch.descriptors.isNotEmpty()) {
            actions += "Дескрипторы (${ch.descriptors.size})" to { showDescriptors(ch) }
        }
        if (actions.isEmpty()) actions += "Нет доступных операций" to {}

        val builder = AlertDialog.Builder(this)
            .setTitle(Knowledge.characteristicLabel(ch.uuid))
        builder.setMessage(
            Knowledge.effect(ch.uuid)
                ?: "Свойства показывают, что разрешает устройство: READ/WRITE/NOTIFY. " +
                    "Причина отказа при чтении или записи — в журнале."
        )
        builder
            .setItems(actions.map { it.first }.toTypedArray()) { _, which ->
                actions[which].second()
            }
            .setNegativeButton("Закрыть", null)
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
                toast("Прочитано: $text")
            } else {
                binding.devStatus.text = "Ошибка чтения, status ${result.status}"
                EventLog.warn(
                    "READ",
                    "${ch.uuid}: ${GattStatus.describe(result.status)}"
                )
            }
        }
    }

    private fun showWriteDialog(ch: BluetoothGattCharacteristic) {
        val dialogBinding = DialogWriteBinding.inflate(layoutInflater)
        val dialog = AlertDialog.Builder(this)
            .setTitle("Запись в ${BleUuids.short(ch.uuid)}")
            .setView(dialogBinding.root)
            .setPositiveButton("Отправить", null)
            .setNegativeButton("Отмена", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val text = dialogBinding.writeValue.text.toString()
                val bytes = if (dialogBinding.writeHex.isChecked) Hex.parse(text) else text.toByteArray()
                when {
                    bytes == null -> toast("HEX: нужно чётное число символов")
                    bytes.isEmpty() -> toast("Пустое значение")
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
            val result = gatt.write(ch, value, withResponse)
            if (result.ok) {
                binding.devStatus.text = "WRITE: ${Hex.format(value)}"
                EventLog.info("WRITE", "${ch.uuid} ← ${Hex.format(value)}")
                toast("Записано")
            } else {
                binding.devStatus.text = "Ошибка записи, status ${result.status}"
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
                binding.devStatus.text = if (enable) "Подписка включена" else "Подписка выключена"
                EventLog.info("NOTIFY", "${ch.uuid} ${if (enable) "on" else "off"}")
                adapter.rows = buildRows()
            } else {
                binding.devStatus.text = "Не удалось изменить подписку"
                EventLog.warn("NOTIFY", "${ch.uuid}: устройство отклонило подписку")
            }
        }
    }

    private fun showDescriptors(ch: BluetoothGattCharacteristic) {
        val descriptors = ch.descriptors
        val labels = descriptors.map { BleUuids.short(it.uuid) }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Дескрипторы ${BleUuids.short(ch.uuid)}")
            .setItems(labels) { _, which -> readDescriptor(descriptors[which]) }
            .setNegativeButton("Закрыть", null)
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
                toast("Дескриптор: $text")
            } else {
                binding.devStatus.text = "Ошибка чтения дескриптора"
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

    private fun showScripts() {
        if (!connected) {
            toast("Сначала подключитесь к устройству")
            return
        }
        if (scriptJob?.isActive == true) {
            scriptJob?.cancel()
            scriptJob = null
            binding.devStatus.text = "Сценарий остановлен"
            return
        }
        val names = Scripts.builtIn.map { it.name }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Сценарии на устройстве")
            .setItems(names) { _, which -> startScript(Scripts.builtIn[which]) }
            .setNeutralButton("Свой JSON…") { _, _ -> showCustomScript() }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun showCustomScript() {
        val input = EditText(this).apply {
            hint = DEFAULT_SCRIPT
            setText(prefs.getString("custom_script", DEFAULT_SCRIPT))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 5
            maxLines = 12
            typeface = Typeface.MONOSPACE
            setPadding(24, 16, 24, 16)
        }
        AlertDialog.Builder(this)
            .setTitle("Свой JSON-сценарий")
            .setView(input)
            .setPositiveButton("Запустить") { _, _ ->
                val steps = Scripts.parse(input.text.toString())
                if (steps == null) {
                    toast("JSON не разобран: нужен массив шагов op/uuid/hex/ms")
                } else {
                    prefs.edit().putString("custom_script", input.text.toString()).apply()
                    startScript(Script("custom", "Свой сценарий", "", steps))
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun startScript(script: Script) {
        val gatt = client ?: return
        scriptJob?.cancel()
        binding.devStatus.text = "Сценарий: ${script.name}"
        binding.scriptsButton.text = "Остановить"
        EventLog.info("SCRIPT", "старт: ${script.name}", details = "шагов: ${script.steps.size}")
        scriptJob = lifecycleScope.launch {
            try {
                val result = ScriptRunner(gatt, services).run(script.steps) { line ->
                    binding.devStatus.text = line
                    EventLog.info("SCRIPT", line)
                }
                binding.devStatus.text = "Сценарий завершён: шагов ${result.executed}"
                EventLog.info("SCRIPT", "завершён", details = "шагов: ${result.executed}")
                toast("Сценарий завершён")
                showScriptResult("Сценарий завершён", "Выполнено шагов: ${result.executed}\nПодробности — в журнале (SCRIPT).")
            } catch (e: CancellationException) {
                EventLog.info("SCRIPT", "сценарий остановлен")
                throw e
            } catch (e: Exception) {
                EventLog.error("SCRIPT", "сбой сценария", throwable = e)
                binding.devStatus.text = "Сбой сценария: ${e.message}"
                showScriptResult("Сценарий прерван", e.message ?: "Неизвестная ошибка")
            } finally {
                binding.scriptsButton.text = "Сценарии"
            }
        }
    }

    private fun showScriptResult(title: String, message: String) {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("ОК", null)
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
