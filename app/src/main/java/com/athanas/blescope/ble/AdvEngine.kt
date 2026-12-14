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
 * Единственный владелец BLE-рекламы в приложении.
 * Android-стек плохо переносит одновременную работу спама, клона, ротации
 * шаблонов и GATT-сервера: пакеты теряются, подключения не проходят.
 */
object AdvCoordinator {
    private var owner: Any? = null
    private var until: Long = 0L
    private var preemptAction: (() -> Unit)? = null

    @Synchronized
    fun claim(
        candidate: Any,
        timeoutMs: Int,
        preempt: Boolean = false,
        onPreempt: (() -> Unit)? = null
    ): Boolean {
        val now = System.currentTimeMillis()
        val busy = owner != null && owner !== candidate && (until == 0L || now < until)
        if (busy) {
            if (!preempt) return false
            val old = preemptAction
            owner = candidate
            until = if (timeoutMs > 0) now + timeoutMs + 1500L else 0L
            preemptAction = onPreempt
            runCatching { old?.invoke() }
            return true
        }
        owner = candidate
        until = if (timeoutMs > 0) now + timeoutMs + 1500L else 0L
        preemptAction = onPreempt
        return true
    }

    @Synchronized
    fun release(candidate: Any) {
        if (owner === candidate) {
            owner = null
            until = 0L
            preemptAction = null
        }
    }

    @Synchronized
    fun isActive(): Boolean {
        val current = owner ?: return false
        if (until == 0L) return true
        if (System.currentTimeMillis() < until) return true
        owner = null
        until = 0L
        preemptAction = null
        return false
    }
}

/**
 * Запуск одной рекламы с таймаутом и гарантированной остановкой.
 * Используется и ротацией (спам), и клонированием.
 */
class AdvEngine(private val context: Context) {

    data class Result(val ok: Boolean, val message: String)

    private val active = ArrayList<Pair<BluetoothLeAdvertiser, AdvertiseCallback>>()
    private val lock = Any()
    private val owner = Any()

    @SuppressLint("MissingPermission")
    suspend fun start(
        profile: AdProfile,
        connectable: Boolean,
        timeoutMs: Int = 0,
        preempt: Boolean = false
    ): Result {
        stopActive()
        if (!AdvCoordinator.claim(owner, timeoutMs, preempt, onPreempt = { stopActive() })) {
            return Result(false, "уже идёт другое вещание (спам/клон/поворот/сервер) — остановите его")
        }
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = manager?.adapter ?: run {
            AdvCoordinator.release(owner)
            return Result(false, "Bluetooth недоступен")
        }
        if (!adapter.isEnabled) {
            AdvCoordinator.release(owner)
            return Result(false, "Bluetooth выключен")
        }
        val advertiser = adapter.bluetoothLeAdvertiser
            ?: run {
                AdvCoordinator.release(owner)
                return Result(false, "устройство не поддерживает BLE-рекламу")
            }

        val fitted = fitProfile(profile)
        if (fitted != profile) {
            com.athanas.blescope.log.EventLog.warn(
                "ADV",
                "профиль «${profile.name}» ужат до лимита 31 байт",
                details = fitted.summary()
            )
        }
        val data: AdvertiseData = try {
            buildData(fitted)
        } catch (e: Exception) {
            AdvCoordinator.release(owner)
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
        if (!started) {
            AdvCoordinator.release(owner)
            return Result(false, "стек отказал в запуске рекламы")
        }
        synchronized(lock) { active += advertiser to callback }

        val result = withTimeoutOrNull(3000) { waiter.await() } ?: Result(true, "запущено без подтверждения")
        if (!result.ok) {
            stopActive()
            AdvCoordinator.release(owner)
        }
        return result
    }

    @SuppressLint("MissingPermission")
    private fun stopActive() {
        val snapshot = synchronized(lock) {
            active.toList().also { active.clear() }
        }
        snapshot.forEach { (advertiser, callback) ->
            runCatching { advertiser.stopAdvertising(callback) }
        }
    }

    @SuppressLint("MissingPermission")
    fun stopAll() {
        stopActive()
        AdvCoordinator.release(owner)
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

    /** Приводит пакет к лимиту legacy-рекламы 31 байт: сначала убирает Service Data, затем UUID, затем режет Manufacturer Data. */
    private fun fitProfile(profile: AdProfile): AdProfile {
        var manufacturer = profile.manufacturer?.copyOf()
        val uuids = profile.serviceUuids.toMutableList()
        val serviceData = profile.serviceData.toMutableList()

        fun estimatedSize(): Int {
            var total = 3 // flags
            if (manufacturer != null && manufacturer!!.size >= 3) {
                total += 4 + (manufacturer!!.size - 2)
            }
            uuids.forEach { text ->
                val uuid = BleUuids.parse(text) ?: return@forEach
                total += if (BleUuids.short(uuid).startsWith("0x")) 4 else 18
            }
            serviceData.forEach { record ->
                val uuid = BleUuids.parse(record.uuid) ?: return@forEach
                val bytes = Hex.parse(record.dataHex)?.size ?: 0
                total += 2 + (if (BleUuids.short(uuid).startsWith("0x")) 2 else 16) + bytes
            }
            return total
        }

        while (estimatedSize() > 31 && serviceData.isNotEmpty()) {
            serviceData.removeAt(serviceData.lastIndex)
        }
        while (estimatedSize() > 31 && uuids.isNotEmpty()) {
            uuids.removeAt(uuids.lastIndex)
        }
        while (estimatedSize() > 31 && manufacturer != null && manufacturer!!.size > 3) {
            manufacturer = manufacturer!!.copyOf(manufacturer!!.size - 1)
        }
        return profile.copy(
            manufacturerHex = manufacturer?.let { Hex.format(it) },
            serviceUuids = uuids,
            serviceData = serviceData
        )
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
