package com.athanas.blescope.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import com.athanas.blescope.log.EventLog
import java.util.UUID

/**
 * GATT-сервер с Nordic UART Service (NUS): принимает запись в RX,
 * отдаёт Notify из TX. Удобно, чтобы проверить собственный клиент
 * или воспроизвести поведение периферии в лаборатории.
 */
class NusServer(private val context: Context) : BluetoothGattServerCallback() {

    companion object {
        val SERVICE: UUID = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e")
        val RX: UUID = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e")
        val TX: UUID = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e")
    }

    var onState: ((String) -> Unit)? = null
    var onWrite: ((String) -> Unit)? = null

    private var server: BluetoothGattServer? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var advCallback: AdvertiseCallback? = null
    private var tx: BluetoothGattCharacteristic? = null
    private val clients = mutableSetOf<BluetoothDevice>()

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        stop()
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = manager?.adapter ?: return false
        if (!adapter.isEnabled) return false
        if (!AdvCoordinator.claim(this, 0, onPreempt = { stop() })) {
            onState?.invoke("Уже идёт другое вещание — остановите спам/клон/ротацию")
            return false
        }
        val gattServer = manager.openGattServer(context, this) ?: run {
            AdvCoordinator.release(this)
            return false
        }

        val service = BluetoothGattService(SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val rx = BluetoothGattCharacteristic(
            RX,
            BluetoothGattCharacteristic.PROPERTY_WRITE or
                BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE
        )
        val txChar = BluetoothGattCharacteristic(
            TX,
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ
        )
        txChar.addDescriptor(
            BluetoothGattDescriptor(
                BleUuids.CCCD,
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE
            )
        )
        service.addCharacteristic(rx)
        service.addCharacteristic(txChar)

        if (!gattServer.addService(service)) {
            gattServer.close()
            AdvCoordinator.release(this)
            onState?.invoke("Не удалось добавить GATT-сервис")
            return false
        }
        server = gattServer
        tx = txChar
        startAdvertising(adapter)
        EventLog.add("NUS", "GATT-сервер запущен")
        return true
    }

    @SuppressLint("MissingPermission")
    private fun startAdvertising(adapter: android.bluetooth.BluetoothAdapter) {
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(true)
            .addServiceUuid(ParcelUuid(SERVICE))
            .build()
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setConnectable(true)
            .build()
        val cb = object : AdvertiseCallback() {
            override fun onStartFailure(errorCode: Int) {
                onState?.invoke("Реклама NUS: ошибка $errorCode")
            }
        }
        runCatching {
            adapter.bluetoothLeAdvertiser?.startAdvertising(settings, data, cb)
        }
        advertiser = adapter.bluetoothLeAdvertiser
        advCallback = cb
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        AdvCoordinator.release(this)
        runCatching { advertiser?.stopAdvertising(advCallback) }
        advertiser = null
        advCallback = null
        clients.clear()
        val s = server
        server = null
        tx = null
        runCatching { s?.close() }
    }

    @SuppressLint("MissingPermission")
    fun notifyAll(text: String): Boolean {
        val s = server ?: return false
        val ch = tx ?: return false
        val payload = text.toByteArray()
        var sent = false
        for (device in clients.toList()) {
            val ok = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    s.notifyCharacteristicChanged(device, ch, false, payload) ==
                        BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    run {
                        ch.value = payload
                        s.notifyCharacteristicChanged(device, ch, false)
                    }
                }
            }.getOrDefault(false)
            if (ok) sent = true
        }
        EventLog.add("NUS", "TX ← \"$text\" (клиентов: ${clients.size}, доставлено: $sent)")
        return sent
    }

    // --- callbacks ---------------------------------------------------------

    @SuppressLint("MissingPermission")
    override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
        if (newState == android.bluetooth.BluetoothProfile.STATE_CONNECTED) {
            clients += device
            EventLog.add("NUS", "клиент подключён: ${device.address}")
        } else if (newState == android.bluetooth.BluetoothProfile.STATE_DISCONNECTED) {
            clients -= device
            EventLog.add("NUS", "клиент отключён: ${device.address}")
        }
    }

    @SuppressLint("MissingPermission")
    override fun onCharacteristicWriteRequest(
        device: BluetoothDevice,
        requestId: Int,
        characteristic: BluetoothGattCharacteristic,
        preparedWrite: Boolean,
        responseNeeded: Boolean,
        offset: Int,
        value: ByteArray
    ) {
        if (characteristic.uuid == RX) {
            val text = String(value, Charsets.UTF_8)
            EventLog.add("NUS", "RX ← ${Hex.format(value)}")
            onWrite?.invoke(text)
        }
        if (responseNeeded) {
            runCatching { server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, null) }
        }
    }

    @SuppressLint("MissingPermission")
    override fun onDescriptorWriteRequest(
        device: BluetoothDevice,
        requestId: Int,
        descriptor: BluetoothGattDescriptor,
        preparedWrite: Boolean,
        responseNeeded: Boolean,
        offset: Int,
        value: ByteArray
    ) {
        if (responseNeeded) {
            runCatching { server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, null) }
        }
    }

    override fun onServiceAdded(status: Int, service: BluetoothGattService) {
        EventLog.add("NUS", "сервис добавлен: status=$status")
    }
}
