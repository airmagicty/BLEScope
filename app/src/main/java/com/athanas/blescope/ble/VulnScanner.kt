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
 * Исследователь уже подключился без сопряжения, поэтому успешные операции
 * означают доступ без аутентификации. Проверки не разрушающие: чтение,
 * подписка и перечисление; запись выполняется только отдельными сценариями.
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
        var vendorReadableOk = 0
        var notifyOk = 0
        var writable = 0
        val sensitive = ArrayList<String>(5)

        findings += Finding(
            Severity.INFO,
            "Режим проверки",
            if (bondedAtStart) "устройство сопряжено — доверенный режим"
            else "без сопряжения: всё, что отвечает, доступно без аутентификации"
        )

        services.forEach { service ->
            knownService(service.uuid)?.let { findings += it }
        }

        for (service in services) {
            onProgress("Проверка ${Knowledge.serviceName(service.uuid) ?: BleUuids.short(service.uuid)}")
            for (ch in service.characteristics) {
                val properties = ch.properties
                val standard = Knowledge.isStandardCharacteristic(ch.uuid)
                if (properties and BluetoothGattCharacteristic.PROPERTY_READ != 0 && readable < 80) {
                    readable++
                    val result = client.read(ch)
                    if (result.ok) {
                        readableOk++
                        if (!standard) vendorReadableOk++
                        val value = result.value ?: ByteArray(0)
                        EventLog.debug(
                            "VULN",
                            "READ ${Knowledge.characteristicLabel(ch.uuid)}",
                            details = Hex.format(value)
                        )
                        analyze(ch, value, standard)?.let { findings += it }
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
                if (properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or
                        BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
                    writable++
                }
            }
        }

        if (readable > 0) {
            findings += Finding(
                if (readableOk == readable) Severity.LOW else Severity.INFO,
                "Чтение без сопряжения",
                "$readableOk из $readable характеристик отвечают; из них вендорных: $vendorReadableOk"
            )
        }
        if (notifyOk > 0) {
            findings += Finding(
                Severity.MEDIUM,
                "Уведомления без сопряжения",
                "подписка разрешена на $notifyOk характеристиках — возможна утечка телеметрии"
            )
        }
        if (writable > 0) {
            findings += Finding(
                Severity.MEDIUM,
                "Записываемые характеристики: $writable",
                "проверьте авторизацию записи сценарием «Звуковой алерт» или своим JSON"
            )
        }
        if (sensitive.isNotEmpty()) {
            findings += Finding(
                Severity.HIGH,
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
            short == "0xFE59" || uuid.toString().startsWith("0000fe59") ->
                Finding(Severity.HIGH, "DFU-сервис", "сервис обновления прошивки доступен — проверьте аутентификацию образа")
            uuid == java.util.UUID.fromString("00001812-0000-1000-8000-00805f9b34fb") ->
                Finding(Severity.MEDIUM, "HID over GATT", "устройство может управлять хостом как клавиатура/мышь")
            uuid == java.util.UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e") ->
                Finding(Severity.INFO, "Nordic UART", "последовательный порт поверх BLE (NUS)")
            else -> null
        }
    }

    private fun analyze(
        ch: BluetoothGattCharacteristic,
        value: ByteArray,
        standard: Boolean
    ): Finding? {
        if (value.isEmpty()) return null
        val text = String(value, Charsets.UTF_8)
        val printable = text.count { it.isLetterOrDigit() || it in TEXT_PUNCTUATION }
        val ratio = printable.toDouble() / text.length
        val uuid = Knowledge.characteristicLabel(ch.uuid)
        val trimmed = text.trim()
        val structured = trimmed.startsWith("{") || trimmed.startsWith("[")
        if (value.size >= 4 && ratio > 0.85 && structured) {
            return Finding(Severity.HIGH, "JSON/структура в $uuid", trimmed.take(140))
        }
        if (!standard && value.size >= 4 && ratio > 0.85) {
            return Finding(Severity.MEDIUM, "Текстовые данные в $uuid", trimmed.take(80))
        }
        if (!standard && Regex("[0-9a-fA-F]{20,}").containsMatchIn(Hex.compact(value))) {
            return Finding(
                Severity.LOW,
                "Длинная HEX-строка в $uuid",
                String.format(Locale.US, "%d байт", value.size)
            )
        }
        return null
    }

    companion object {
        private const val TEXT_PUNCTUATION = " .,:;_-/@=+()[]{}<>\"'%!?#*&|\\"
    }
}
