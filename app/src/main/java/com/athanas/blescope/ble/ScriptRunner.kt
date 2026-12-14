package com.athanas.blescope.ble

import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattService
import kotlinx.coroutines.delay
import java.util.UUID

/**
 * Выполняет сценарии поверх уже установленного соединения.
 * Все шаги пишутся в журнал (тег SCRIPT), поэтому после прогона видно,
 * на каком шаге и с каким статусом всё остановилось.
 */
class ScriptRunner(
    private val client: GattClient,
    private val services: List<BluetoothGattService>
) {

    data class Result(val ok: Boolean, val executed: Int, val error: String?)

    suspend fun run(steps: List<ScriptStep>, log: (String) -> Unit): Result {
        var executed = 0
        for ((index, step) in steps.withIndex()) {
            log("шаг ${index + 1}/${steps.size}: ${step.op}" + (step.uuid?.let { " $it" } ?: ""))
            when (step.op) {
                "delay" -> delay(step.ms.coerceIn(0, 120_000))
                "read_all" -> readAll(log)
                "subscribe_all" -> toggleAll(true, log)
                "unsubscribe_all" -> toggleAll(false, log)
                "read" -> {
                    val ch = find(step.uuid)
                    if (ch == null) {
                        log(
                            if (step.uuid.equals("2A19", ignoreCase = true)) {
                                "Battery Level (2A19) не найден: устройство не отдаёт заряд по GATT"
                            } else {
                                "характеристика ${step.uuid} не найдена"
                            }
                        )
                    } else {
                        val result = client.read(ch)
                        val value = result.value ?: ByteArray(0)
                        log(
                            "READ ${Knowledge.characteristicLabel(ch.uuid)} = " + Hex.format(value) +
                                if (result.ok) "" else " (${GattStatus.describe(result.status)})"
                        )
                    }
                }
                "write" -> {
                    val ch = find(step.uuid)
                    val bytes = Hex.parse(step.hex ?: "")
                    if (ch == null) {
                        log("характеристика ${step.uuid} не найдена")
                    } else if (bytes == null) {
                        log("некорректный HEX")
                    } else {
                        val result = client.write(ch, bytes, step.withResponse)
                        log(
                            "WRITE ${Knowledge.characteristicLabel(ch.uuid)} ← " + Hex.format(bytes) +
                                if (result.ok) "" else " (${GattStatus.describe(result.status)})"
                        )
                    }
                }
                "notify_on", "notify_off" -> {
                    val ch = find(step.uuid)
                    if (ch == null) {
                        log("характеристика ${step.uuid} не найдена")
                    } else {
                        val enable = step.op == "notify_on"
                        val ok = client.setNotifications(ch, enable)
                        log("NOTIFY ${Knowledge.characteristicLabel(ch.uuid)} " +
                            (if (enable) "on" else "off") + if (ok) "" else " (отказ)")
                    }
                }
                "disconnect" -> {
                    client.close()
                    log("соединение разорвано по сценарию")
                    return Result(true, executed + 1, null)
                }
                else -> log("неизвестная операция ${step.op}")
            }
            executed++
        }
        return Result(true, executed, null)
    }

    private suspend fun readAll(log: (String) -> Unit) {
        var count = 0
        for (service in services) {
            for (ch in service.characteristics) {
                if (ch.properties and BluetoothGattCharacteristic.PROPERTY_READ == 0) continue
                if (count >= 60) return
                val result = client.read(ch)
                val value = result.value ?: ByteArray(0)
                log(
                    "READ ${Knowledge.characteristicLabel(ch.uuid)} = " + Hex.format(value) +
                        if (result.ok) "" else " (ошибка ${result.status})"
                )
                count++
            }
        }
        log("прочитано характеристик: $count")
    }

    private suspend fun toggleAll(enable: Boolean, log: (String) -> Unit) {
        var count = 0
        for (service in services) {
            for (ch in service.characteristics) {
                val supports = ch.properties and
                    (BluetoothGattCharacteristic.PROPERTY_NOTIFY or
                        BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                if (!supports) continue
                val ok = client.setNotifications(ch, enable)
                if (ok) count++
            }
        }
        log(if (enable) "подписок включено: $count" else "подписок выключено: $count")
    }

    private fun find(uuidText: String?): BluetoothGattCharacteristic? {
        val target = uuidText?.let { BleUuids.parse(it) } ?: return null
        return findChar(target)
    }

    private fun findChar(target: UUID): BluetoothGattCharacteristic? {
        for (service in services) {
            service.characteristics.firstOrNull { it.uuid == target }?.let { return it }
        }
        return null
    }
}
