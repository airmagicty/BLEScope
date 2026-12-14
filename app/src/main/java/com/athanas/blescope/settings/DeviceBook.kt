package com.athanas.blescope.settings

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

data class BookEntry(
    val address: String,
    val name: String,
    val favorite: Boolean,
    val updatedAt: Long,
    val rawHex: String? = null
)

/**
 * Быстрый доступ: избранные и недавние устройства.
 * Хранится в SharedPreferences, открывается из шапки приложения.
 */
object DeviceBook {

    private const val FILE = "blescope_book"
    private const val MAX_RECENTS = 8
    private lateinit var prefs: SharedPreferences
    private val entries = LinkedHashMap<String, BookEntry>()

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        load()
        prune()
        persist()
    }

    fun list(): List<BookEntry> = entries.values.sortedWith(
        compareByDescending<BookEntry> { it.favorite }.thenByDescending { it.updatedAt }
    )

    fun entry(address: String): BookEntry? = entries[address]

    fun touch(address: String, name: String, rawHex: String? = null) {
        val old = entries[address]
        entries[address] = BookEntry(
            address = address,
            name = name.ifBlank { old?.name ?: address },
            favorite = old?.favorite ?: false,
            updatedAt = System.currentTimeMillis(),
            rawHex = rawHex?.takeIf { it.isNotBlank() } ?: old?.rawHex
        )
        prune()
        persist()
    }

    fun toggleFavorite(address: String, name: String, rawHex: String? = null): Boolean {
        val old = entries[address]
        val favorite = !(old?.favorite ?: false)
        if (!favorite) {
            // Снятие избранного убирает запись из быстрого доступа, а не оставляет
            // её навсегда в «недавних».
            entries.remove(address)
        } else {
            entries[address] = BookEntry(
                address = address,
                name = name.ifBlank { old?.name ?: address },
                favorite = true,
                updatedAt = System.currentTimeMillis(),
                rawHex = rawHex?.takeIf { it.isNotBlank() } ?: old?.rawHex
            )
        }
        prune()
        persist()
        return favorite
    }

    fun isFavorite(address: String): Boolean = entries[address]?.favorite == true

    /** Держим все избранные и только последние MAX_RECENTS недавних. */
    private fun prune() {
        val recents = entries.values.filter { !it.favorite }.sortedByDescending { it.updatedAt }
        if (recents.size <= MAX_RECENTS) return
        val drop = recents.drop(MAX_RECENTS).map { it.address }.toSet()
        entries.keys.removeAll(drop)
    }

    private fun load() {
        val raw = prefs.getString("entries", null) ?: return
        runCatching {
            val array = JSONArray(raw)
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val address = item.optString("address")
                if (address.isBlank()) continue
                entries[address] = BookEntry(
                    address = address,
                    name = item.optString("name").ifBlank { address },
                    favorite = item.optBoolean("favorite", false),
                    updatedAt = item.optLong("updatedAt", 0L),
                    rawHex = item.optString("rawHex").takeIf { it.isNotBlank() }
                )
            }
        }
    }

    private fun persist() {
        if (!::prefs.isInitialized) return
        val array = JSONArray()
        entries.values.forEach { entry ->
            array.put(JSONObject().apply {
                put("address", entry.address)
                put("name", entry.name)
                put("favorite", entry.favorite)
                put("updatedAt", entry.updatedAt)
                entry.rawHex?.let { put("rawHex", it) }
            })
        }
        prefs.edit().putString("entries", array.toString()).apply()
    }
}
