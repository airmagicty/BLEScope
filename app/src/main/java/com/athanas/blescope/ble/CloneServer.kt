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
import android.bluetooth.BluetoothProfile
import android.content.Context
import com.athanas.blescope.log.EventLog
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Клон устройства: та же реклама + GATT-дерево с теми же UUID,
 * свойствами и CCCD. Значения характеристик пустые — это структурный клон
 * для проверки, как центральный узел реагирует на знакомое устройство.
 */
class CloneServer(private val context: Context) : BluetoothGattServerCallback() {

    data class CharSpec(val uuid: UUID, val properties: Int)
    data class ServiceSpec(val uuid: UUID, val characteristics: List<CharSpec>)

    var onState: ((String) -> Unit)? = null

    private val engine = AdvEngine(context)
    private var server: BluetoothGattServer? = null
    private val clients = ConcurrentHashMap.newKeySet<BluetoothDevice>()

    @SuppressLint("MissingPermission")
    suspend fun start(profile: AdProfile, specs: List<ServiceSpec>): Boolean {
        stop()
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = manager?.adapter
        if (manager == null || adapter == null || !adapter.isEnabled) {
            onState?.invoke("Bluetooth выключен")
            return false
        }
        val gattServer = manager.openGattServer(context, this)
        if (gattServer == null) {
            onState?.invoke("Не удалось открыть GATT-сервер")
            return false
        }

        specs.forEach { spec ->
            val service = BluetoothGattService(spec.uuid, BluetoothGattService.SERVICE_TYPE_PRIMARY)
            spec.characteristics.forEach { charSpec ->
                val characteristic = BluetoothGattCharacteristic(
                    charSpec.uuid,
                    charSpec.properties,
                    BluetoothGattCharacteristic.PERMISSION_READ or
                        BluetoothGattCharacteristic.PERMISSION_WRITE
                )
                val supportsNotify = charSpec.properties and
                    (BluetoothGattCharacteristic.PROPERTY_NOTIFY or
                        BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                if (supportsNotify) {
                    characteristic.addDescriptor(
                        BluetoothGattDescriptor(
                            BleUuids.CCCD,
                            BluetoothGattDescriptor.PERMISSION_READ or
                                BluetoothGattDescriptor.PERMISSION_WRITE
                        )
                    )
                }
                service.addCharacteristic(characteristic)
            }
            if (!gattServer.addService(service)) {
                EventLog.warn("CLONE", "сервис не добавлен: ${spec.uuid}")
            }
        }
        server = gattServer

        val advertised = engine.start(profile, connectable = true)
        if (!advertised.ok) {
            stop()
            onState?.invoke(advertised.message)
            return false
        }
        EventLog.info(
            "CLONE",
            "клон запущен: ${profile.name}",
            details = "сервисов: ${specs.size}, характеристик: ${specs.sumOf { it.characteristics.size }}"
        )
        onState?.invoke("Клон активен: ${profile.name}")
        return true
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        engine.stopAll()
        val s = server
        server = null
        clients.clear()
        runCatching { s?.close() }
    }

    // --- callbacks ---------------------------------------------------------

    @SuppressLint("MissingPermission")
    override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
        if (newState == BluetoothProfile.STATE_CONNECTED) {
            clients += device
            EventLog.info("CLONE", "центральный узел подключился: ${device.address}")
        } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
            clients -= device
            EventLog.info("CLONE", "центральный узел отключился: ${device.address}")
        }
    }

    @SuppressLint("MissingPermission")
    override fun onCharacteristicReadRequest(
        device: BluetoothDevice,
        requestId: Int,
        offset: Int,
        characteristic: BluetoothGattCharacteristic
    ) {
        EventLog.info("CLONE", "READ ${characteristic.uuid} от ${device.address}")
        runCatching {
            server?.sendResponse(
                device,
                requestId,
                BluetoothGatt.GATT_SUCCESS,
                offset,
                ByteArray(0)
            )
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
        EventLog.info(
            "CLONE",
            "WRITE ${characteristic.uuid} от ${device.address}",
            details = Hex.format(value)
        )
        if (responseNeeded) {
            runCatching {
                server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, null)
            }
        }
    }

    @SuppressLint("MissingPermission")
    override fun onDescriptorReadRequest(
        device: BluetoothDevice,
        requestId: Int,
        offset: Int,
        descriptor: BluetoothGattDescriptor
    ) {
        runCatching {
            server?.sendResponse(
                device,
                requestId,
                BluetoothGatt.GATT_SUCCESS,
                offset,
                ByteArray(2)
            )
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
        EventLog.info(
            "CLONE",
            "подписка ${descriptor.uuid} от ${device.address}",
            details = Hex.format(value)
        )
        if (responseNeeded) {
            runCatching {
                server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, null)
            }
        }
    }
}
