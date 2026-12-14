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
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import com.athanas.blescope.log.EventLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Клон устройства для лабораторной демонстрации.
 *
 * Три режима:
 *  - пустой: те же UUID/свойства, значения пустые (структурный клон);
 *  - снимок: читаемые значения реального устройства прочитаны заранее и отдаются центральному;
 *  - релей: чтение/запись/уведомления пересылаются реальному устройству через [bridge].
 *
 * Только собственные устройства и изолированный стенд.
 */
class CloneServer(private val context: Context) : BluetoothGattServerCallback() {

    data class CharSpec(val uuid: UUID, val properties: Int)
    data class ServiceSpec(val uuid: UUID, val characteristics: List<CharSpec>)

    var onState: ((String) -> Unit)? = null

    /** Живое соединение с реальным устройством для режима «релей». */
    var bridge: GattClient? = null

    /** Заранее прочитанные значения для режима «снимок». */
    val snapshot = ConcurrentHashMap<UUID, ByteArray>()

    /** Подпись режима для журнала и статуса. */
    var modeLabel: String = "структурный"

    private val engine = AdvEngine(context)
    private var server: BluetoothGattServer? = null
    private var scope: CoroutineScope? = null
    private val clients = ConcurrentHashMap.newKeySet<BluetoothDevice>()
    private val subscriptions = ConcurrentHashMap<String, MutableSet<UUID>>()
    private val localChars = ConcurrentHashMap<UUID, BluetoothGattCharacteristic>()

    @SuppressLint("MissingPermission")
    suspend fun start(profile: AdProfile, specs: List<ServiceSpec>): Boolean {
        stop()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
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
                localChars[characteristic.uuid] = characteristic
            }
            if (!gattServer.addService(service)) {
                EventLog.warn("CLONE", "сервис не добавлен: ${spec.uuid}")
            }
        }
        server = gattServer

        // Клон — foreground-действие: он может забрать рекламный слот у фонового
        // спама/ротации/GATT-сервера, иначе кнопка «Клон» молча не работает.
        val advertised = engine.start(profile, connectable = true, preempt = true)
        if (!advertised.ok) {
            stop()
            onState?.invoke(advertised.message)
            return false
        }
        EventLog.info(
            "CLONE",
            "клон запущен: ${profile.name}",
            details = "режим: $modeLabel; сервисов: ${specs.size}, характеристик: " +
                "${specs.sumOf { it.characteristics.size }}"
        )
        onState?.invoke("Клон активен: ${profile.name} ($modeLabel)")
        return true
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        scope?.cancel()
        scope = null
        engine.stopAll()
        val s = server
        server = null
        clients.clear()
        subscriptions.clear()
        localChars.clear()
        runCatching { s?.close() }
    }

    /** Пересылка уведомлений реального устройства подписанным центральным узлам клона. */
    @SuppressLint("MissingPermission")
    fun forwardNotification(charUuid: UUID, value: ByteArray) {
        val characteristic = localChars[charUuid] ?: return
        val targets = clients.filter { subscriptions[it.address]?.contains(charUuid) == true }
        if (targets.isEmpty()) return
        val ok = targets.count { device ->
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    server?.notifyCharacteristicChanged(device, characteristic, false, value) ==
                        BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    characteristic.value = value
                    @Suppress("DEPRECATION")
                    server?.notifyCharacteristicChanged(device, characteristic, false) == true
                }
            }.getOrDefault(false)
        }
        EventLog.info(
            "CLONE",
            "RELAY NOTIFY ${BleUuids.short(charUuid)} → клиентов: $ok/${targets.size}",
            details = Hex.format(value)
        )
    }

    // --- callbacks ---------------------------------------------------------

    @SuppressLint("MissingPermission")
    override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
        if (newState == BluetoothProfile.STATE_CONNECTED) {
            clients += device
            EventLog.info("CLONE", "центральный узел подключился: ${device.address}")
        } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
            clients -= device
            subscriptions.remove(device.address)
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
        EventLog.info("CLONE", "READ ${BleUuids.short(characteristic.uuid)} от ${device.address}")
        val live = bridge
        if (live != null) {
            scope?.launch {
                val real = findRealChar(live, characteristic.uuid)
                if (real == null) {
                    respond(device, requestId, BluetoothGatt.GATT_READ_NOT_PERMITTED, offset, null)
                    EventLog.warn("CLONE", "RELAY READ: нет характеристики ${characteristic.uuid} на реальном устройстве")
                    return@launch
                }
                val result = live.read(real)
                val full = result.value ?: ByteArray(0)
                val data = slice(full, offset)
                respond(
                    device,
                    requestId,
                    if (result.ok) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_READ_NOT_PERMITTED,
                    offset,
                    if (result.ok) data else null
                )
                EventLog.info(
                    "CLONE",
                    "RELAY READ ${BleUuids.short(characteristic.uuid)}: " +
                        if (result.ok) Hex.format(full) else GattStatus.describe(result.status)
                )
            }
            return
        }
        val full = snapshot[characteristic.uuid] ?: ByteArray(0)
        respond(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, slice(full, offset))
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
            "WRITE ${BleUuids.short(characteristic.uuid)} от ${device.address}",
            details = Hex.format(value)
        )
        val live = bridge
        if (live != null) {
            scope?.launch {
                val real = findRealChar(live, characteristic.uuid)
                if (real == null) {
                    if (responseNeeded) {
                        respond(device, requestId, BluetoothGatt.GATT_WRITE_NOT_PERMITTED, offset, null)
                    }
                    return@launch
                }
                val result = live.write(real, value, true)
                if (responseNeeded) {
                    respond(
                        device,
                        requestId,
                        if (result.ok) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_WRITE_NOT_PERMITTED,
                        offset,
                        null
                    )
                }
                EventLog.info(
                    "CLONE",
                    "RELAY WRITE ${BleUuids.short(characteristic.uuid)}: " +
                        if (result.ok) "OK" else GattStatus.describe(result.status)
                )
            }
            return
        }
        snapshot[characteristic.uuid] = value.copyOf()
        if (responseNeeded) {
            respond(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, null)
        }
    }

    @SuppressLint("MissingPermission")
    override fun onDescriptorReadRequest(
        device: BluetoothDevice,
        requestId: Int,
        offset: Int,
        descriptor: BluetoothGattDescriptor
    ) {
        val live = bridge
        if (live != null) {
            scope?.launch {
                val realChar = findRealChar(live, descriptor.characteristic.uuid)
                val realDescriptor = realChar?.getDescriptor(descriptor.uuid)
                if (realDescriptor == null) {
                    respond(device, requestId, BluetoothGatt.GATT_READ_NOT_PERMITTED, offset, null)
                    return@launch
                }
                val result = live.readDescriptor(realDescriptor)
                val value = result.value ?: ByteArray(0)
                respond(
                    device,
                    requestId,
                    if (result.ok) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_READ_NOT_PERMITTED,
                    offset,
                    if (result.ok) slice(value, offset) else null
                )
            }
            return
        }
        respond(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, ByteArray(2))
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
        val charUuid = descriptor.characteristic.uuid
        val enable = value.isNotEmpty() && (value[0].toInt() and 0x03) != 0
        if (descriptor.uuid == BleUuids.CCCD) {
            val set = subscriptions.getOrPut(device.address) { ConcurrentHashMap.newKeySet() }
            if (enable) set += charUuid else set -= charUuid
        }
        EventLog.info(
            "CLONE",
            "подписка ${BleUuids.short(descriptor.uuid)} (${BleUuids.short(charUuid)}) от ${device.address}",
            details = Hex.format(value)
        )
        val live = bridge
        if (live != null && descriptor.uuid == BleUuids.CCCD) {
            scope?.launch {
                val realChar = findRealChar(live, charUuid)
                val ok = realChar != null && live.setNotifications(realChar, enable)
                if (responseNeeded) {
                    respond(
                        device,
                        requestId,
                        if (ok) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_WRITE_NOT_PERMITTED,
                        offset,
                        null
                    )
                }
                EventLog.info("CLONE", "RELAY CCCD ${BleUuids.short(charUuid)}: ${if (ok) "on" else "off"}")
            }
            return
        }
        if (responseNeeded) {
            respond(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, null)
        }
    }

    private fun findRealChar(live: GattClient, uuid: UUID): BluetoothGattCharacteristic? =
        live.services.flatMap { it.characteristics }.firstOrNull { it.uuid == uuid }

    private fun slice(value: ByteArray, offset: Int): ByteArray =
        if (offset in 1 until value.size) value.copyOfRange(offset, value.size) else value

    @SuppressLint("MissingPermission")
    private fun respond(
        device: BluetoothDevice,
        requestId: Int,
        status: Int,
        offset: Int,
        value: ByteArray?
    ) {
        runCatching { server?.sendResponse(device, requestId, status, offset, value) }
    }
}
