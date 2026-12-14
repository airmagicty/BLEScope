package com.athanas.blescope.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import com.athanas.blescope.log.EventLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Минимальный GATT-клиент: подключение, обнаружение сервисов,
 * чтение/запись характеристик и дескрипторов, подписка на Notify/Indicate.
 * Все операции сериализуются мьютексом, потому что стек BLE допускает
 * только одну незавершённую операцию на соединение.
 */
class GattClient(private val context: Context) : BluetoothGattCallback() {

    data class OpResult(val status: Int, val value: ByteArray?) {
        val ok: Boolean get() = status == BluetoothGatt.GATT_SUCCESS
    }

    var onNotification: ((BluetoothGattCharacteristic, ByteArray) -> Unit)? = null
    var onDisconnected: (() -> Unit)? = null
    /** Успешная запись (для replay-лаборатории и журнала). */
    var onWrite: ((BluetoothGattCharacteristic, ByteArray, Boolean) -> Unit)? = null

    private var gatt: BluetoothGatt? = null
    private val opLock = Mutex()

    @Volatile private var connectWaiter: CompletableDeferred<Boolean>? = null
    @Volatile private var discoverWaiter: CompletableDeferred<Boolean>? = null
    @Volatile private var opWaiter: CompletableDeferred<OpResult>? = null
    @Volatile private var mtuWaiter: CompletableDeferred<Int>? = null

    val services: List<BluetoothGattService>
        get() = gatt?.services.orEmpty()

    @SuppressLint("MissingPermission")
    suspend fun connect(device: BluetoothDevice, timeoutMs: Long = 20_000): Boolean {
        close()
        val waiter = CompletableDeferred<Boolean>()
        connectWaiter = waiter
        val created = runCatching {
            device.connectGatt(context, false, this, BluetoothDevice.TRANSPORT_LE)
        }.getOrNull()
        if (created == null) {
            connectWaiter = null
            return false
        }
        gatt = created
        EventLog.add("GATT", "подключение к ${device.address}")
        val ok = withTimeoutOrNull(timeoutMs) { waiter.await() } ?: false
        connectWaiter = null
        if (!ok) close()
        return ok
    }

    @SuppressLint("MissingPermission")
    suspend fun discoverServices(timeoutMs: Long = 20_000): List<BluetoothGattService>? {
        val g = gatt ?: return null
        val waiter = CompletableDeferred<Boolean>()
        discoverWaiter = waiter
        if (!runCatching { g.discoverServices() }.getOrDefault(false)) {
            discoverWaiter = null
            return null
        }
        val ok = withTimeoutOrNull(timeoutMs) { waiter.await() } ?: false
        discoverWaiter = null
        return if (ok) g.services else null
    }

    /** Запрос MTU (Android 14+ возвращает код через callback). */
    @SuppressLint("MissingPermission")
    suspend fun requestMtu(mtu: Int, timeoutMs: Long = 5000): Int? {
        val g = gatt ?: return null
        val waiter = CompletableDeferred<Int>()
        mtuWaiter = waiter
        if (!runCatching { g.requestMtu(mtu) }.getOrDefault(false)) {
            mtuWaiter = null
            return null
        }
        return withTimeoutOrNull(timeoutMs) { waiter.await() }.also { mtuWaiter = null }
    }

    @SuppressLint("MissingPermission")
    fun requestConnectionPriority(priority: Int): Boolean {
        val g = gatt ?: return false
        return runCatching { g.requestConnectionPriority(priority) }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    fun setPreferredPhy(txPhy: Int, rxPhy: Int, options: Int): Boolean {
        val g = gatt ?: return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        return runCatching {
            g.setPreferredPhy(txPhy, rxPhy, options)
            true
        }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    suspend fun read(ch: BluetoothGattCharacteristic): OpResult = opLock.withLock {
        val g = gatt ?: return@withLock OpResult(BluetoothGatt.GATT_FAILURE, null)
        val waiter = CompletableDeferred<OpResult>()
        opWaiter = waiter
        val started = runCatching { g.readCharacteristic(ch) }.getOrDefault(false)
        if (!started) {
            opWaiter = null
            return@withLock OpResult(BluetoothGatt.GATT_FAILURE, null)
        }
        withTimeoutOrNull(10_000) { waiter.await() } ?: OpResult(-1, null)
    }

    @SuppressLint("MissingPermission")
    suspend fun readDescriptor(descriptor: BluetoothGattDescriptor): OpResult = opLock.withLock {
        val g = gatt ?: return@withLock OpResult(BluetoothGatt.GATT_FAILURE, null)
        val waiter = CompletableDeferred<OpResult>()
        opWaiter = waiter
        val started = runCatching { g.readDescriptor(descriptor) }.getOrDefault(false)
        if (!started) {
            opWaiter = null
            return@withLock OpResult(BluetoothGatt.GATT_FAILURE, null)
        }
        withTimeoutOrNull(10_000) { waiter.await() } ?: OpResult(-1, null)
    }

    @SuppressLint("MissingPermission")
    suspend fun write(
        ch: BluetoothGattCharacteristic,
        value: ByteArray,
        withResponse: Boolean
    ): OpResult = opLock.withLock {
        val g = gatt ?: return@withLock OpResult(BluetoothGatt.GATT_FAILURE, null)
        val writeType = if (withResponse) {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }
        val waiter = CompletableDeferred<OpResult>()
        opWaiter = waiter
        val started = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeCharacteristic(ch, value, writeType) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                run {
                    ch.writeType = writeType
                    ch.value = value
                }
                g.writeCharacteristic(ch)
            }
        }.getOrDefault(false)
        if (!started) {
            opWaiter = null
            return@withLock OpResult(BluetoothGatt.GATT_FAILURE, null)
        }
        // Для Write Without Response стек может не прислать callback — не ждём его.
        val result = if (writeType == BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) {
            OpResult(BluetoothGatt.GATT_SUCCESS, value)
        } else {
            withTimeoutOrNull(10_000) { waiter.await() } ?: OpResult(-1, null)
        }
        if (result.ok) onWrite?.invoke(ch, value.copyOf(), withResponse)
        result
    }

    @SuppressLint("MissingPermission")
    suspend fun setNotifications(ch: BluetoothGattCharacteristic, enable: Boolean): Boolean {
        val g = gatt ?: return false
        return opLock.withLock {
            val notified = runCatching { g.setCharacteristicNotification(ch, enable) }.getOrDefault(false)
            if (!notified) return@withLock false
            val cccd = ch.getDescriptor(BleUuids.CCCD) ?: return@withLock enable
            val value = when {
                !enable -> BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
                ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0 ->
                    BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                ch.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0 ->
                    BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                else -> return@withLock false
            }
            val waiter = CompletableDeferred<OpResult>()
            opWaiter = waiter
            val written = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    g.writeDescriptor(cccd, value) == BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    run {
                        cccd.value = value
                        g.writeDescriptor(cccd)
                    }
                }
            }.getOrDefault(false)
            if (!written) {
                opWaiter = null
                return@withLock false
            }
            withTimeoutOrNull(10_000) { waiter.await() }?.ok ?: false
        }
    }

    @SuppressLint("MissingPermission")
    fun close() {
        val g = gatt
        gatt = null
        runCatching { g?.disconnect() }
        runCatching { g?.close() }
        connectWaiter?.complete(false)
        discoverWaiter?.complete(false)
        opWaiter?.complete(OpResult(BluetoothGatt.GATT_FAILURE, null))
    }

    // --- callbacks ---------------------------------------------------------

    override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
        EventLog.info(
            "GATT",
            "состояние=$newState (${if (newState == BluetoothProfile.STATE_CONNECTED) "подключено" else if (newState == BluetoothProfile.STATE_DISCONNECTED) "отключено" else "переход"}), ${GattStatus.describe(status)}"
        )
        when {
            newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS ->
                connectWaiter?.complete(true)

            newState == BluetoothProfile.STATE_DISCONNECTED -> {
                connectWaiter?.complete(false)
                discoverWaiter?.complete(false)
                opWaiter?.complete(OpResult(BluetoothGatt.GATT_FAILURE, null))
                onDisconnected?.invoke()
            }
        }
    }

    override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
        EventLog.info(
            "GATT",
            "обнаружение сервисов: ${GattStatus.describe(status)}, найдено ${g.services.size}"
        )
        discoverWaiter?.complete(status == BluetoothGatt.GATT_SUCCESS)
    }

    override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
        super.onMtuChanged(g, mtu, status)
        if (status == BluetoothGatt.GATT_SUCCESS) {
            mtuWaiter?.complete(mtu)
        } else {
            mtuWaiter?.complete(-1)
        }
    }

    @Deprecated("API level 33 replaced this callback")
    override fun onCharacteristicRead(
        g: BluetoothGatt,
        ch: BluetoothGattCharacteristic,
        status: Int
    ) {
        @Suppress("DEPRECATION")
        opWaiter?.complete(OpResult(status, ch.value))
    }

    override fun onCharacteristicRead(
        g: BluetoothGatt,
        ch: BluetoothGattCharacteristic,
        value: ByteArray,
        status: Int
    ) {
        opWaiter?.complete(OpResult(status, value))
    }

    override fun onCharacteristicWrite(
        g: BluetoothGatt,
        ch: BluetoothGattCharacteristic,
        status: Int
    ) {
        @Suppress("DEPRECATION")
        opWaiter?.complete(OpResult(status, ch.value))
    }

    @Deprecated("API level 33 replaced this callback")
    override fun onDescriptorRead(
        g: BluetoothGatt,
        descriptor: BluetoothGattDescriptor,
        status: Int
    ) {
        @Suppress("DEPRECATION")
        opWaiter?.complete(OpResult(status, descriptor.value))
    }

    override fun onDescriptorRead(
        g: BluetoothGatt,
        descriptor: BluetoothGattDescriptor,
        status: Int,
        value: ByteArray
    ) {
        opWaiter?.complete(OpResult(status, value))
    }

    override fun onDescriptorWrite(
        g: BluetoothGatt,
        descriptor: BluetoothGattDescriptor,
        status: Int
    ) {
        opWaiter?.complete(OpResult(status, ByteArray(0)))
    }

    @Deprecated("API level 33 replaced this callback")
    override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
        @Suppress("DEPRECATION")
        onNotification?.invoke(ch, ch.value)
    }

    override fun onCharacteristicChanged(
        g: BluetoothGatt,
        ch: BluetoothGattCharacteristic,
        value: ByteArray
    ) {
        onNotification?.invoke(ch, value)
    }
}
