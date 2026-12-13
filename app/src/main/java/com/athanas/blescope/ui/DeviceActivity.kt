package com.athanas.blescope.ui

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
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
import com.athanas.blescope.ble.Hex
import com.athanas.blescope.ble.ProfileStore
import com.athanas.blescope.ble.VulnScanner
import com.athanas.blescope.databinding.ActivityDeviceBinding
import com.athanas.blescope.databinding.DialogWriteBinding
import com.athanas.blescope.log.EventLog
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class DeviceActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ADDRESS = "extra_address"
        const val EXTRA_NAME = "extra_name"
        const val EXTRA_RAW = "extra_raw"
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
    private var vulnJob: Job? = null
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
        super.onCreate(savedInstanceState)
        binding = ActivityDeviceBinding.inflate(layoutInflater)
        setContentView(binding.root)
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

        deviceName = intent.getStringExtra(EXTRA_NAME)
        raw = intent.getStringExtra(EXTRA_RAW)?.let { Hex.parse(it) }
        entries = AdParser.parse(raw)

        binding.devName.text = deviceName?.takeIf { it.isNotBlank() } ?: "(без имени)"
        binding.devAddress.text = address
        binding.devStatus.text = "Не подключено"

        binding.contentList.layoutManager = LinearLayoutManager(this)
        binding.contentList.adapter = adapter
        adapter.rows = buildRows()

        binding.connectButton.setOnClickListener { requestToggle() }
        binding.autoScanButton.setOnClickListener { startVulnScan() }
        binding.saveProfileButton.setOnClickListener { saveProfile() }
        binding.cloneButton.setOnClickListener { toggleClone() }

        EventLog.info("DEVICE", "открыто $address ${deviceName.orEmpty()}")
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
            val ok = gatt.connect(device)
            if (!ok) {
                binding.devStatus.text = "Не удалось подключиться"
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
            services = found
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
        if (manufacturer == null && uuids.isEmpty()) return null
        val address = device.address
        val name = deviceName?.takeIf { it.isNotBlank() } ?: address
        return AdProfile(
            id = ProfileStore.profileIdFor(address),
            name = name,
            manufacturerHex = manufacturer,
            serviceUuids = uuids,
            connectable = true,
            source = address
        )
    }

    private fun saveProfile() {
        val profile = buildProfile()
        if (profile == null) {
            toast("В пакете нет Manufacturer Data или Service UUID")
            return
        }
        val added = ProfileStore.add(profile)
        toast(if (added) "Профиль сохранён: ${profile.name}" else "Профиль уже сохранён")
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

        AlertDialog.Builder(this)
            .setTitle(BleUuids.short(ch.uuid))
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
                EventLog.warn("READ", "${ch.uuid} ошибка status=${result.status}")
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
                EventLog.warn("WRITE", "${ch.uuid} ошибка status=${result.status}")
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
                EventLog.warn("DESC", "${descriptor.uuid} ошибка status=${result.status}")
            }
        }
    }

    private fun onNotify(ch: BluetoothGattCharacteristic, value: ByteArray) {
        val text = Hex.format(value)
        EventLog.info("NOTIFY", "${ch.uuid} ← $text")
        if (isFinishing || isDestroyed) return
        binding.devStatus.text = "NOTIFY: $text"
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        stopClone()
        vulnJob?.cancel()
        client?.let {
            it.onDisconnected = null
            it.close()
        }
        client = null
        super.onDestroy()
    }
}
