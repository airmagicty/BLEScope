package com.athanas.blescope.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.os.ParcelUuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Запуск одной рекламы с таймаутом и гарантированной остановкой.
 * Используется и ротацией (спам), и клонированием.
 */
class AdvEngine(private val context: Context) {

    data class Result(val ok: Boolean, val message: String)

    private val active = ArrayList<Pair<BluetoothLeAdvertiser, AdvertiseCallback>>()
    private val lock = Any()

    @SuppressLint("MissingPermission")
    suspend fun start(profile: AdProfile, connectable: Boolean, timeoutMs: Int = 0): Result {
        stopAll()
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = manager?.adapter ?: return Result(false, "Bluetooth недоступен")
        if (!adapter.isEnabled) return Result(false, "Bluetooth выключен")
        val advertiser = adapter.bluetoothLeAdvertiser
            ?: return Result(false, "устройство не поддерживает BLE-рекламу")

        val data: AdvertiseData = try {
            buildData(profile)
        } catch (e: Exception) {
            return Result(false, "пакет не собирается: ${e.message}")
        }

        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(connectable)
            .apply { if (timeoutMs in 1..180_000) setTimeout(timeoutMs) }
            .build()

        val waiter = CompletableDeferred<Result>()
        val callback = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
                waiter.complete(Result(true, "OK"))
            }

            override fun onStartFailure(errorCode: Int) {
                waiter.complete(Result(false, failureText(errorCode)))
            }
        }

        val started = runCatching {
            advertiser.startAdvertising(settings, data, callback)
            true
        }.getOrDefault(false)
        if (!started) return Result(false, "стек отказал в запуске рекламы")
        synchronized(lock) { active += advertiser to callback }

        return withTimeoutOrNull(3000) { waiter.await() } ?: Result(true, "запущено без подтверждения")
    }

    @SuppressLint("MissingPermission")
    fun stopAll() {
        val snapshot = synchronized(lock) {
            active.toList().also { active.clear() }
        }
        snapshot.forEach { (advertiser, callback) ->
            runCatching { advertiser.stopAdvertising(callback) }
        }
    }

    private fun buildData(profile: AdProfile): AdvertiseData {
        val builder = AdvertiseData.Builder().setIncludeDeviceName(false)
        profile.uuids().forEach { builder.addServiceUuid(ParcelUuid(it)) }
        profile.serviceData.forEach { record ->
            val uuid = BleUuids.parse(record.uuid) ?: return@forEach
            val bytes = Hex.parse(record.dataHex) ?: return@forEach
            try {
                builder.addServiceData(ParcelUuid(uuid), bytes)
            } catch (_: IllegalArgumentException) {
                // слишком длинный service data — пропускаем
            }
        }
        profile.manufacturer?.let { bytes ->
            if (bytes.size < 3) throw IllegalArgumentException("Manufacturer Data короче 3 байт")
            val companyId = ((bytes[1].toInt() and 0xFF) shl 8) or (bytes[0].toInt() and 0xFF)
            builder.addManufacturerData(companyId, bytes.copyOfRange(2, bytes.size))
        }
        return builder.build()
    }

    private fun failureText(code: Int): String = when (code) {
        AdvertiseCallback.ADVERTISE_FAILED_DATA_TOO_LARGE -> "данные больше 31 байта"
        AdvertiseCallback.ADVERTISE_FAILED_TOO_MANY_ADVERTISERS -> "слишком много advertisers"
        AdvertiseCallback.ADVERTISE_FAILED_ALREADY_STARTED -> "реклама уже запущена"
        AdvertiseCallback.ADVERTISE_FAILED_INTERNAL_ERROR -> "внутренняя ошибка стека"
        AdvertiseCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED -> "реклама не поддерживается"
        else -> "ошибка рекламы, код $code"
    }
}
