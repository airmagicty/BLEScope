package com.athanas.blescope.ui

import android.annotation.SuppressLint
import android.bluetooth.le.ScanResult
import com.athanas.blescope.ble.AdParser
import com.athanas.blescope.ble.Knowledge
import com.athanas.blescope.ble.BleUuids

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
    val classic: Boolean = false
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

    val kind: Knowledge.DeviceKind
        get() = Knowledge.deviceKind(
            name,
            fastPairLabel,
            AdParser.serviceUuids(entries).mapNotNull { BleUuids.parse(it) }
        )

    val summary: String
        get() {
            val parts = ArrayList<String>(3)
            val services = entries.count { it.type in 0x02..0x07 }
            if (services > 0) parts += "UUID: $services"
            entries.firstOrNull { it.type == 0xFF }?.let { parts += it.decoded.take(64) }
            entries.firstOrNull { it.type == 0x0A }?.let { parts += it.decoded }
            if (parts.isEmpty()) parts += "AD: ${entries.size}"
            return parts.joinToString(" · ")
        }

    fun mergeFrom(fresh: DeviceUi) {
        if (!fresh.name.isNullOrBlank()) name = fresh.name
        rssi = fresh.rssi
        lastSeen = fresh.lastSeen
        count += 1
        raw = fresh.raw
        if (fresh.entries.isNotEmpty()) entries = fresh.entries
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
                entries = entries
            )
        }

        private fun clean(raw: String?): String? =
            raw?.replace(Regex("[\\u0000-\\u001F\\u007F]"), "")?.trim()?.takeIf { it.isNotEmpty() }
    }
}
