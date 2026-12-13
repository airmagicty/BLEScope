package com.athanas.blescope.ble

import java.util.Locale

/**
 * Разбор рекламного пакета BLE (AD structures, Core Specification Supplement).
 * Каждый элемент: [длина][тип][значение]. Длина считает тип и значение.
 */
object AdParser {

    data class Entry(
        val type: Int,
        val name: String,
        val value: ByteArray,
        val decoded: String
    )

    data class ServiceDataRecord(val uuid: String, val dataHex: String)

    private val SERVICE_NAMES = mapOf(
        0x1800 to "Generic Access",
        0x1801 to "Generic Attribute",
        0x1809 to "Health Thermometer",
        0x180A to "Device Information",
        0x180D to "Heart Rate",
        0x180F to "Battery Service",
        0x1811 to "Alert Notification",
        0x1812 to "Human Interface Device",
        0x181A to "Environmental Sensing",
        0x181C to "User Data",
        0x1826 to "Fitness Machine",
        0xFD6F to "Exposure Notification",
        0xFE59 to "Nordic Secure DFU",
        0xFEAA to "Eddystone"
    )

    private val COMPANY_NAMES = mapOf(
        0x0006 to "Microsoft",
        0x000D to "Texas Instruments",
        0x004C to "Apple",
        0x0059 to "Nordic Semiconductor",
        0x0075 to "Samsung",
        0x00E0 to "Google"
    )

    private val APPLE_SUBTYPES = mapOf(
        0x01 to "iBeacon (legacy)",
        0x02 to "iBeacon",
        0x03 to "AirPrint",
        0x05 to "AirDrop",
        0x06 to "HomeKit",
        0x07 to "Proximity Pairing (AirPods)",
        0x08 to "Hey Siri",
        0x09 to "AirPlay Target",
        0x0A to "AirPlay Source",
        0x0C to "Handoff",
        0x0D to "Tethering Target",
        0x0E to "Tethering Source",
        0x0F to "Nearby Action",
        0x10 to "Nearby Info",
        0x12 to "Find My"
    )

    private val APPEARANCES = mapOf(
        0x0040 to "Generic Phone",
        0x0080 to "Generic Computer",
        0x0180 to "Generic Watch",
        0x03C1 to "Keyboard",
        0x03C2 to "Mouse",
        0x03C4 to "Joystick",
        0x0C40 to "Generic Sensor"
    )

    private val EDDYSTONE_SCHEMES =
        arrayOf("http://www.", "https://www.", "http://", "https://")

    private val EDDYSTONE_EXPANSIONS = arrayOf(
        ".com/", ".org/", ".edu/", ".net/", ".info/", ".biz/", ".gov/",
        ".com", ".org", ".edu", ".net", ".info", ".biz", ".gov"
    )

    fun parse(raw: ByteArray?): List<Entry> {
        if (raw == null || raw.size < 2) return emptyList()
        val out = ArrayList<Entry>(8)
        var i = 0
        while (i + 1 < raw.size) {
            val len = raw[i].toInt() and 0xFF
            if (len == 0) break
            if (i + len >= raw.size) break
            val type = raw[i + 1].toInt() and 0xFF
            val value = raw.copyOfRange(i + 2, i + 1 + len)
            val decoded = runCatching { decode(type, value) }.getOrDefault("")
            out.add(Entry(type, typeName(type), value, decoded))
            i += len + 1
        }
        return out
    }

    fun typeName(type: Int): String = when (type) {
        0x01 -> "Flags"
        0x02 -> "16-bit UUIDs (incomplete)"
        0x03 -> "16-bit UUIDs (complete)"
        0x04 -> "32-bit UUIDs (incomplete)"
        0x05 -> "32-bit UUIDs (complete)"
        0x06 -> "128-bit UUIDs (incomplete)"
        0x07 -> "128-bit UUIDs (complete)"
        0x08 -> "Shortened Local Name"
        0x09 -> "Complete Local Name"
        0x0A -> "TX Power Level"
        0x0D -> "Class of Device"
        0x12 -> "Conn Interval Range"
        0x16 -> "Service Data 16-bit"
        0x19 -> "Appearance"
        0x1A -> "Advertising Interval"
        0x1B -> "LE Device Address"
        0x1C -> "LE Role"
        0x20 -> "Service Data 32-bit"
        0x21 -> "Service Data 128-bit"
        0x24 -> "URI"
        0x27 -> "LE Supported Features"
        0x30 -> "Broadcast Name"
        0xFF -> "Manufacturer Data"
        else -> String.format(Locale.US, "AD type 0x%02X", type)
    }

    /** Сервисные UUID из рекламного пакета в текстовом виде (для профиля клона). */
    fun serviceUuids(entries: List<Entry>): List<String> {
        val result = ArrayList<String>(4)
        entries.forEach { entry ->
            when (entry.type) {
                0x02, 0x03 -> {
                    for (i in 0 until entry.value.size / 2) {
                        result += String.format(Locale.US, "%04X", u16(entry.value, i * 2))
                    }
                }
                0x06, 0x07 -> {
                    for (i in 0 until entry.value.size / 16) {
                        result += uuid128(entry.value, i * 16)
                    }
                }
            }
        }
        return result.distinct()
    }

    /** Service Data (0x16/0x21) в виде, пригодном для клонирования. */
    fun serviceData(entries: List<Entry>): List<ServiceDataRecord> {
        val result = ArrayList<ServiceDataRecord>(4)
        entries.forEach { entry ->
            when (entry.type) {
                0x16 -> if (entry.value.size >= 2) {
                    val id = u16(entry.value, 0)
                    result += ServiceDataRecord(
                        String.format(Locale.US, "%04X", id),
                        Hex.format(entry.value.copyOfRange(2, entry.value.size))
                    )
                }
                0x21 -> if (entry.value.size >= 16) {
                    result += ServiceDataRecord(
                        uuid128(entry.value, 0),
                        Hex.format(entry.value.copyOfRange(16, entry.value.size))
                    )
                }
            }
        }
        return result
    }

    fun companyId(entries: List<Entry>): Int? =
        entries.firstOrNull { it.type == 0xFF && it.value.size >= 2 }?.let { u16(it.value, 0) }

    fun fastPairModel(entries: List<Entry>): Int? {
        entries.forEach { entry ->
            if (entry.type != 0x16 || entry.value.size < 5) return@forEach
            if (u16(entry.value, 0) != 0xFE2C) return@forEach
            return ((entry.value[2].toInt() and 0xFF) shl 16) or
                ((entry.value[3].toInt() and 0xFF) shl 8) or
                (entry.value[4].toInt() and 0xFF)
        }
        return null
    }

    fun decode(type: Int, value: ByteArray): String {
        if (value.isEmpty()) return ""
        return when (type) {
            0x01 -> decodeFlags(value)
            0x02, 0x03 -> decodeUuids16(value)
            0x04, 0x05 -> decodeUuids32(value)
            0x06, 0x07 -> decodeUuids128(value)
            0x08, 0x09 -> decodeName(value)
            0x0A -> "${value[0].toInt()} dBm"
            0x0D -> String.format(Locale.US, "0x%04X", u16(value, 0))
            0x16 -> decodeServiceData16(value)
            0x19 -> decodeAppearance(value)
            0x1A -> String.format(Locale.US, "%.2f мс", u16(value, 0) * 0.625)
            0x1B -> decodeLeAddress(value)
            0x1C -> when (value[0].toInt()) {
                0 -> "Peripheral only"
                1 -> "Central only"
                2 -> "Both roles"
                else -> "0x%02X".format(value[0])
            }
            0x20 -> decodeServiceData32(value)
            0x21 -> decodeServiceData128(value)
            0x24 -> value.toString(Charsets.UTF_8)
            0xFF -> decodeManufacturer(value)
            else -> ""
        }
    }

    // --- flags / uuids -----------------------------------------------------

    private fun decodeFlags(v: ByteArray): String {
        val f = v[0].toInt() and 0xFF
        val parts = ArrayList<String>(5)
        if (f and 0x01 != 0) parts += "LE limited discoverable"
        if (f and 0x02 != 0) parts += "LE general discoverable"
        parts += if (f and 0x04 != 0) "BR/EDR not supported" else "BR/EDR supported"
        if (f and 0x08 != 0) parts += "LE+BR/EDR controller"
        if (f and 0x10 != 0) parts += "LE+BR/EDR host"
        return parts.joinToString(", ")
    }

    private fun decodeUuids16(v: ByteArray): String =
        (0 until v.size / 2).joinToString(", ") { index ->
            val id = u16(v, index * 2)
            String.format(Locale.US, "0x%04X", id) +
                SERVICE_NAMES[id]?.let { " ($it)" }.orEmpty()
        }

    private fun decodeUuids32(v: ByteArray): String =
        (0 until v.size / 4).joinToString(", ") { index ->
            String.format(Locale.US, "0x%08X", u32(v, index * 4))
        }

    private fun decodeUuids128(v: ByteArray): String =
        (0 until v.size / 16).joinToString(", ") { index ->
            uuid128(v, index * 16)
        }

    private fun decodeServiceData16(v: ByteArray): String {
        if (v.size < 2) return ""
        val id = u16(v, 0)
        val payload = v.copyOfRange(2, v.size)
        if (id == 0xFEAA) return eddystone(payload)
        if (id == 0xFE2C) return fastPair(payload)
        val name = SERVICE_NAMES[id]?.let { " ($it)" }.orEmpty()
        return String.format(Locale.US, "0x%04X", id) + name + " → " + Hex.format(payload)
    }

    private fun decodeName(v: ByteArray): String =
        v.toString(Charsets.UTF_8)
            .trimEnd('\u0000')
            .filter { it == '\t' || it >= ' ' }
            .trim()

    private fun fastPair(p: ByteArray): String {
        if (p.size < 3) return "Fast Pair: " + Hex.format(p)
        val model = ((p[0].toInt() and 0xFF) shl 16) or
            ((p[1].toInt() and 0xFF) shl 8) or
            (p[2].toInt() and 0xFF)
        val name = Knowledge.fastPairName(model)
        val tail = if (p.size > 3) " · " + Hex.format(p.copyOfRange(3, p.size)) else ""
        val label = String.format(Locale.US, "Fast Pair 0x%06X", model) +
            (name?.let { " ($it)" } ?: "")
        return label + tail
    }

    private fun decodeServiceData32(v: ByteArray): String {
        if (v.size < 4) return ""
        return String.format(Locale.US, "0x%08X", u32(v, 0)) + " → " + Hex.format(v.copyOfRange(4, v.size))
    }

    private fun decodeServiceData128(v: ByteArray): String {
        if (v.size < 16) return ""
        return uuid128(v, 0) + " → " + Hex.format(v.copyOfRange(16, v.size))
    }

    // --- manufacturer ------------------------------------------------------

    private fun decodeManufacturer(v: ByteArray): String {
        if (v.size < 2) return ""
        val companyId = u16(v, 0)
        val payload = v.copyOfRange(2, v.size)
        val vendor = Knowledge.company(companyId)
            ?: COMPANY_NAMES[companyId]
            ?: String.format(Locale.US, "company 0x%04X", companyId)
        val extra = when (companyId) {
            0x004C -> apple(payload)
            0x0075 -> samsung(payload)
            0x0006 -> "Swift Pair / Bluetooth SIG (Microsoft)"
            else -> ""
        }
        return if (extra.isBlank()) vendor else "$vendor · $extra"
    }

    private fun apple(payload: ByteArray): String {
        if (payload.isEmpty()) return ""
        val subtype = payload[0].toInt() and 0xFF
        if (subtype == 0x02 && payload.size >= 23 && (payload[1].toInt() and 0xFF) == 0x15) {
            val uuid = uuidRaw(payload, 2)
            val major = u16be(payload, 18)
            val minor = u16be(payload, 20)
            val tx = payload[22].toInt()
            return "iBeacon $uuid major=$major minor=$minor tx=${tx}dBm"
        }
        val name = APPLE_SUBTYPES[subtype]
            ?: String.format(Locale.US, "subtype 0x%02X", subtype)
        val model = if (payload.size >= 4) u16(payload, 2) else 0
        val detail = if (model != 0) String.format(Locale.US, ", model 0x%04X", model) else ""
        return "$name$detail: " + Hex.format(payload)
    }

    private fun samsung(payload: ByteArray): String {
        if (payload.isEmpty()) return ""
        val kind = when (payload[0].toInt() and 0xFF) {
            0x01 -> "SmartThings"
            0x02 -> "Buds"
            else -> String.format(Locale.US, "subtype 0x%02X", payload[0])
        }
        return "$kind: " + Hex.format(payload)
    }

    // --- misc --------------------------------------------------------------

    private fun decodeAppearance(v: ByteArray): String {
        val code = u16(v, 0)
        val name = APPEARANCES[code]
        return (name?.let { "$it " } ?: "") + String.format(Locale.US, "(0x%04X)", code)
    }

    private fun decodeLeAddress(v: ByteArray): String {
        if (v.size < 6) return Hex.format(v)
        return (5 downTo 0).joinToString(":") { String.format(Locale.US, "%02X", v[it].toInt() and 0xFF) }
    }

    private fun eddystone(p: ByteArray): String {
        if (p.isEmpty()) return "Eddystone"
        return when (p[0].toInt() and 0xFF) {
            0x00 -> if (p.size >= 17) {
                "Eddystone-UID ns=" + Hex.compact(p.copyOfRange(1, 11)) +
                    " inst=" + Hex.compact(p.copyOfRange(11, 17))
            } else "Eddystone-UID"
            0x10 -> if (p.size >= 2) "Eddystone-URL " + eddystoneUrl(p) else "Eddystone-URL"
            0x20 -> if (p.size >= 3) {
                String.format(Locale.US, "Eddystone-TLM bat=%d mV", u16(p, 1))
            } else "Eddystone-TLM"
            0x30 -> "Eddystone-EID"
            else -> String.format(Locale.US, "Eddystone frame 0x%02X", p[0].toInt() and 0xFF)
        }
    }

    private fun eddystoneUrl(p: ByteArray): String {
        val scheme = p[1].toInt() and 0xFF
        val sb = StringBuilder(if (scheme < EDDYSTONE_SCHEMES.size) EDDYSTONE_SCHEMES[scheme] else "")
        for (i in 2 until p.size) {
            val b = p[i].toInt() and 0xFF
            if (b < EDDYSTONE_EXPANSIONS.size) sb.append(EDDYSTONE_EXPANSIONS[b])
            else if (b in 0x20..0x7E) sb.append(b.toChar())
        }
        return sb.toString()
    }

    // --- byte helpers ------------------------------------------------------

    private fun u16(v: ByteArray, off: Int): Int =
        if (off + 1 < v.size) {
            ((v[off + 1].toInt() and 0xFF) shl 8) or (v[off].toInt() and 0xFF)
        } else 0

    private fun u16be(v: ByteArray, off: Int): Int =
        if (off + 1 < v.size) {
            ((v[off].toInt() and 0xFF) shl 8) or (v[off + 1].toInt() and 0xFF)
        } else 0

    private fun u32(v: ByteArray, off: Int): Int =
        if (off + 3 < v.size) {
            ((v[off + 3].toInt() and 0xFF) shl 24) or
                ((v[off + 2].toInt() and 0xFF) shl 16) or
                ((v[off + 1].toInt() and 0xFF) shl 8) or
                (v[off].toInt() and 0xFF)
        } else 0

    private fun uuid128(v: ByteArray, off: Int): String {
        val b = ByteArray(16) { v[off + 15 - it] }
        return uuidRaw(b, 0)
    }

    private fun uuidRaw(b: ByteArray, off: Int): String {
        val hex = StringBuilder(32)
        for (i in 0 until 16) hex.append(Hex.byte(b[off + i]))
        val s = hex.toString()
        return "${s.substring(0, 8)}-${s.substring(8, 12)}-${s.substring(12, 16)}-" +
            "${s.substring(16, 20)}-${s.substring(20)}"
    }
}
