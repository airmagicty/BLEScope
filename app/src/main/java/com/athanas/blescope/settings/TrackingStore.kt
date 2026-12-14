package com.athanas.blescope.settings

import com.athanas.blescope.ble.Hex

/**
 * Отслеживание повторяющейся полезной нагрузки объявлений.
 * Если одинаковый рекламный payload встречается с разными Bluetooth-адресами,
 * это признак смены RPA/адреса при сохранении идентификатора (трекинг).
 * Хранится в памяти сессии; это эвристика, а не доказательство.
 */
object TrackingStore {

    data class Track(
        val addresses: MutableSet<String> = linkedSetOf(),
        var lastSeen: Long = 0L,
        var hits: Int = 0,
        var name: String = "",
        var rawHex: String = ""
    )

    private val byFingerprint = LinkedHashMap<String, Track>()
    private val addressToFingerprint = HashMap<String, String>()

    @Synchronized
    fun observe(address: String, raw: ByteArray?, name: String?): Int {
        if (raw == null || raw.isEmpty()) return 0
        val hex = Hex.compact(raw)
        val track = byFingerprint.getOrPut(hex) { Track(rawHex = hex) }
        track.addresses += address
        track.lastSeen = System.currentTimeMillis()
        track.hits += 1
        if (!name.isNullOrBlank()) track.name = name
        addressToFingerprint[address] = hex
        return track.addresses.size
    }

    @Synchronized
    fun trackFor(address: String): Track? =
        addressToFingerprint[address]?.let { byFingerprint[it] }

    @Synchronized
    fun trackingTracks(): List<Track> =
        byFingerprint.values.filter { it.addresses.size > 1 }.sortedByDescending { it.lastSeen }

    @Synchronized
    fun clear() {
        byFingerprint.clear()
        addressToFingerprint.clear()
    }
}
