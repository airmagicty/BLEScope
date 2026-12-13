package com.athanas.blescope.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.os.ParcelUuid
import com.athanas.blescope.log.EventLog
import java.util.Locale
import java.util.UUID

/**
 * Эмуляция рекламных пакетов: пользователь задаёт Manufacturer Data целиком
 * (company ID + payload), как он выглядит в захваченном пакете.
 * Это воспроизведение собственного/разрешённого пакета для проверки
 * устойчивости приёмников к спуфингу, а не генератор помех.
 */
class Peripheral(private val context: Context) {

    var onState: ((String) -> Unit)? = null

    private var advertiser: BluetoothLeAdvertiser? = null
    private var callback: AdvertiseCallback? = null

    @SuppressLint("MissingPermission")
    fun start(manufacturer: ByteArray, serviceUuid: UUID?): Boolean {
        stop()
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = manager?.adapter
        if (adapter == null || !adapter.isEnabled) {
            onState?.invoke("Bluetooth выключен")
            return false
        }
        val adv = adapter.bluetoothLeAdvertiser
        if (adv == null) {
            onState?.invoke("Устройство не поддерживает BLE-рекламу")
            return false
        }
        if (manufacturer.size < 3) {
            onState?.invoke("Нужно минимум 3 байта: 2 байта company ID + данные")
            return false
        }
        val companyId = ((manufacturer[1].toInt() and 0xFF) shl 8) or
            (manufacturer[0].toInt() and 0xFF)
        val payload = manufacturer.copyOfRange(2, manufacturer.size)

        val data = AdvertiseData.Builder().setIncludeDeviceName(false)
        serviceUuid?.let { data.addServiceUuid(ParcelUuid(it)) }
        val built = try {
            data.addManufacturerData(companyId, payload)
            data.build()
        } catch (e: IllegalArgumentException) {
            onState?.invoke("Пакет не помещается в 31 байт: ${e.message}")
            return false
        }

        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(false)
            .build()

        val cb = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
                onState?.invoke("OK")
            }

            override fun onStartFailure(errorCode: Int) {
                onState?.invoke(failureText(errorCode))
            }
        }
        return try {
            adv.startAdvertising(settings, built, cb)
            advertiser = adv
            callback = cb
            EventLog.add(
                "ADV",
                String.format(
                    Locale.US,
                    "старт рекламы: company=0x%04X, данные=%s",
                    companyId,
                    Hex.format(manufacturer)
                )
            )
            true
        } catch (e: Exception) {
            onState?.invoke("Ошибка запуска: ${e.message}")
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        val adv = advertiser
        val cb = callback
        advertiser = null
        callback = null
        runCatching { adv?.stopAdvertising(cb) }
    }

    private fun failureText(code: Int): String = when (code) {
        AdvertiseCallback.ADVERTISE_FAILED_DATA_TOO_LARGE ->
            "Пакет больше 31 байта — сократите Manufacturer Data"
        AdvertiseCallback.ADVERTISE_FAILED_TOO_MANY_ADVERTISERS ->
            "Слишком много активных advertisers"
        AdvertiseCallback.ADVERTISE_FAILED_ALREADY_STARTED -> "Реклама уже запущена"
        AdvertiseCallback.ADVERTISE_FAILED_INTERNAL_ERROR -> "Внутренняя ошибка стека BLE"
        AdvertiseCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED -> "Реклама не поддерживается"
        else -> "Ошибка рекламы, код $code"
    }

}
