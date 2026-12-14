package com.athanas.blescope.ui

import android.annotation.SuppressLint
import android.bluetooth.le.ScanResult
import com.athanas.blescope.ble.AdParser
import com.athanas.blescope.ble.Knowledge
import com.athanas.blescope.ble.BleUuids
import com.athanas.blescope.ble.Hex

class DeviceUi(
    val address: String,
    var name: String?,
    var rssi: Int,
    var lastSeen: Long,
    var count: Int,
    var raw: ByteArray?,
    var entries: List<AdParser.Entry>,
    var distance: Double = 0.0,
    var trend: Double = 0.0,
    val classic: Boolean = false,
    val connectable: Boolean = true,
    var analysis: String? = null,
    var trackingCount: Int = 0,
    val bluetoothClass: Int? = null
) {
    val displayName: String
        get() = name?.takeIf { it.isNotBlank() } ?: "(без имени)"

    val fastPairLabel: String?
        get() = AdParser.fastPairModel(entries)?.let { Knowledge.fastPairName(it) }

    val vendor: String?
        get() {
            val id = AdParser.companyId(entries) ?: return null
            return Knowledge.vendorShort(id)
        }

    /** Подпись для карты: имя, иначе Fast Pair/вендор, иначе хвост адреса. */
    val label: String
        get() = name ?: fastPairLabel ?: vendor ?: "id ${address.takeLast(5)}"

    val companyId: Int?
        get() = AdParser.companyId(entries)

    val appearance: Int?
        get() = entries.firstOrNull { it.type == 0x19 && it.value.size >= 2 }?.let {
            (it.value[0].toInt() and 0xFF) or ((it.value[1].toInt() and 0xFF) shl 8)
        }

    val isApple: Boolean
        get() = Knowledge.isApple(companyId, name)

    val isWindows: Boolean
        get() = Knowledge.isWindows(companyId, name, bluetoothClass)

    val kind: Knowledge.DeviceKind
        get() = Knowledge.deviceKind(
            name,
            fastPairLabel,
            AdParser.serviceUuids(entries).mapNotNull { BleUuids.parse(it) },
            companyId,
            bluetoothClass,
            appearance
        )

    val summary: String
        get() {
            if (classic) return "Classic (BR/EDR)"
            val parts = ArrayList<String>(4)
            vendor?.let { parts += it.take(28) }
            val services = entries.count { it.type in 0x02..0x07 }
            if (services > 0) parts += "UUID: $services"
            fastPairLabel?.let { parts += "Fast Pair: $it" }
            entries.firstOrNull { it.type == 0x0A }?.let { parts += it.decoded }
            if (!connectable) parts += "no-connect"
            analysis?.let { parts += it }
            if (trackingCount > 1) parts += "track: $trackingCount addr"
            if (parts.isEmpty()) parts += "AD: ${entries.size}"
            return parts.joinToString(" · ")
        }

    /** Накопленные AD-структуры: пакеты разных типов не «перетирают» друг друга. */
    private val entryKeys: MutableSet<String> = entries.map { keyOf(it) }.toHashSet()

    fun mergeFrom(fresh: DeviceUi) {
        if (!fresh.name.isNullOrBlank()) name = fresh.name
        rssi = fresh.rssi
        lastSeen = fresh.lastSeen
        count += 1
        raw = fresh.raw
        val merged = ArrayList(entries)
        var added = false
        fresh.entries.forEach { entry ->
            if (entryKeys.add(keyOf(entry))) {
                merged += entry
                added = true
            }
        }
        if (added) entries = merged
        trackingCount = maxOf(trackingCount, fresh.trackingCount)
    }

    companion object {
        @SuppressLint("MissingPermission")
        fun from(result: ScanResult): DeviceUi {
            val record = result.scanRecord
            val raw = record?.bytes
            val entries = AdParser.parse(raw)
            val advertised = record?.deviceName
                ?: entries.firstOrNull { it.type == 0x09 || it.type == 0x08 }?.decoded
            val systemName = runCatching { result.device.name }.getOrNull()
            return DeviceUi(
                address = result.device.address,
                name = clean(advertised ?: systemName),
                rssi = result.rssi,
                lastSeen = System.currentTimeMillis(),
                count = 1,
                raw = raw,
                entries = entries,
                connectable = result.isConnectable,
                bluetoothClass = runCatching { result.device.bluetoothClass?.deviceClass }.getOrNull()
            )
        }

        private fun clean(raw: String?): String? =
            raw?.replace(Regex("[\\u0000-\\u001F\\u007F]"), "")?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun keyOf(entry: AdParser.Entry): String = "${entry.type}:${Hex.compact(entry.value)}"
}
