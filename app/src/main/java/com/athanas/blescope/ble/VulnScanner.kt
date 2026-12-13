package com.athanas.blescope.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattService
import com.athanas.blescope.log.EventLog
import java.util.Locale

/**
 * Автопроверка подключённого устройства по GATT.
 *
 * Идея: исследователь уже подключился без сопряжения (bond state = none),
 * поэтому любая успешная операция означает, что данные/управление доступны
 * без аутентификации. Проверки не разрушающие: только чтение и подписка,
 * запись не выполняется.
 */
class VulnScanner(
    private val client: GattClient,
    private val device: BluetoothDevice
) {

    enum class Severity { INFO, LOW, MEDIUM, HIGH, CRITICAL }

    data class Finding(val severity: Severity, val title: String, val detail: String)

    @SuppressLint("MissingPermission")
    suspend fun scan(
        services: List<BluetoothGattService>,
        onProgress: (String) -> Unit = {}
    ): List<Finding> {
        val findings = ArrayList<Finding>()
        val bondedAtStart = device.bondState == BluetoothDevice.BOND_BONDED
        var readable = 0
        var readableOk = 0
        var notifyOk = 0
        val sensitive = ArrayList<String>(5)

        findings += Finding(
            Severity.INFO,
            "Сопряжение",
            if (bondedAtStart) "устройство сопряжено — проверка идёт в доверенном режиме"
            else "устройство не сопряжено: успешные операции = доступ без аутентификации"
        )

        services.forEach { service ->
            val known = knownService(service.uuid)
            if (known != null) findings += known
        }

        for (service in services) {
            onProgress("Проверка ${BleUuids.short(service.uuid)}")
            for (ch in service.characteristics) {
                val properties = ch.properties
                if (properties and BluetoothGattCharacteristic.PROPERTY_READ != 0 && readable < 60) {
                    readable++
                    val result = client.read(ch)
                    if (result.ok) {
                        readableOk++
                        val value = result.value ?: ByteArray(0)
                        EventLog.debug(
                            "VULN",
                            "READ ${BleUuids.short(ch.uuid)}",
                            details = Hex.format(value)
                        )
                        analyze(ch, value)?.let { findings += it }
                    }
                }
                if (properties and
                    (BluetoothGattCharacteristic.PROPERTY_NOTIFY or
                        BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                ) {
                    if (client.setNotifications(ch, true)) {
                        notifyOk++
                        client.setNotifications(ch, false)
                    }
                }
            }
        }

        if (readable > 0) {
            findings += Finding(
                if (readableOk == readable && readable > 0) Severity.HIGH else Severity.LOW,
                "Доступность чтения",
                "$readableOk из $readable характеристик читаются без сопряжения"
            )
        }
        if (notifyOk > 0) {
            findings += Finding(
                Severity.MEDIUM,
                "Уведомления без сопряжения",
                "подписка разрешена на $notifyOk характеристиках — возможна утечка телеметрии"
            )
        }
        if (sensitive.isNotEmpty()) {
            findings += Finding(
                Severity.MEDIUM,
                "Похоже на чувствительные данные",
                sensitive.joinToString("; ").take(300)
            )
        }
        EventLog.debug("VULN", "итог", details = findings.joinToString("; ") { "${it.severity}:${it.title}" })
        return findings
    }

    private fun knownService(uuid: java.util.UUID): Finding? {
        val short = BleUuids.short(uuid)
        return when {
            uuid == java.util.UUID.fromString("00001812-0000-1000-8000-00805f9b34fb") ->
                Finding(Severity.MEDIUM, "HID over GATT", "устройство притворяется HID — возможно управление хостом")
            uuid == java.util.UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e") ->
                Finding(Severity.INFO, "Nordic UART", "последовательный порт поверх BLE (NUS) обнаружен")
            short == "0xFE59" || uuid.toString().startsWith("0000fe59") ->
                Finding(Severity.HIGH, "DFU-сервис", "сервис обновления прошивки доступен")
            else -> null
        }
    }

    private fun analyze(ch: BluetoothGattCharacteristic, value: ByteArray): Finding? {
        if (value.isEmpty()) return null
        val text = String(value, Charsets.UTF_8)
        val printable = text.count { it.isLetterOrDigit() || it in TEXT_PUNCTUATION }
        val ratio = printable.toDouble() / text.length
        val uuid = BleUuids.short(ch.uuid)
        when {
            value.size >= 4 && ratio > 0.85 && (text.trim().startsWith("{") || text.trim().startsWith("[")) ->
                return Finding(
                    Severity.HIGH,
                    "JSON/структура в $uuid",
                    text.trim().take(120)
                )
            value.size >= 4 && ratio > 0.85 ->
                return Finding(
                    Severity.MEDIUM,
                    "Текстовые данные в $uuid",
                    text.trim().take(80)
                )
            Regex("[0-9a-fA-F]{16,}").containsMatchIn(Hex.compact(value)) ->
                return Finding(
                    Severity.LOW,
                    "HEX-строка в $uuid",
                    String.format(Locale.US, "%d байт", value.size)
                )
        }
        return null
    }

    companion object {
        private const val TEXT_PUNCTUATION = " .,:;_-/@=+()[]{}<>\"'%!?#*&|\\"
    }
}
