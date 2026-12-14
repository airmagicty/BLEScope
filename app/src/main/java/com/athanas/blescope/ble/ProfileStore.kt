package com.athanas.blescope.ble

import android.content.Context
import android.content.SharedPreferences
import com.athanas.blescope.log.EventLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Хранилище профилей рекламы в SharedPreferences (JSON).
 * Профиль создаётся из сохранённого устройства или вручную и переиспользуется
 * в спам-ротации и клонировании.
 */
object ProfileStore {

    private const val PREFS = "blescope_profiles_v1"
    private const val KEY = "profiles"

    private lateinit var prefs: SharedPreferences
    private val _profiles = MutableStateFlow<List<AdProfile>>(emptyList())
    val profiles: StateFlow<List<AdProfile>> = _profiles.asStateFlow()

    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val stored = load()
        val firstRun = !prefs.getBoolean("initialized", false)
        if (firstRun && stored.isEmpty()) {
            _profiles.value = defaults()
            persist()
            EventLog.info("PROFILE", "загружены профили по умолчанию: ${defaults().size}")
        } else {
            _profiles.value = stored
        }
        if (firstRun) prefs.edit().putBoolean("initialized", true).apply()
    }

    fun add(profile: AdProfile): Boolean {
        if (!profile.isValid()) return false
        val existing = _profiles.value.firstOrNull { it.id == profile.id }
        if (existing != null) {
            if (!existing.hasPayload() && profile.hasPayload()) {
                _profiles.update { list -> list.map { if (it.id == profile.id) profile else it } }
                persist()
                EventLog.info("PROFILE", "обновлён профиль ${profile.name}", details = profile.summary())
                return true
            }
            return false
        }
        _profiles.update { it + profile }
        persist()
        EventLog.info("PROFILE", "добавлен профиль ${profile.name}", details = profile.summary())
        return true
    }

    fun remove(id: String) {
        val removed = _profiles.value.firstOrNull { it.id == id } ?: return
        _profiles.update { list -> list.filterNot { it.id == id } }
        persist()
        EventLog.info("PROFILE", "удалён профиль ${removed.name}")
    }

    /** Массовое сохранение профилей (из автоскана). Возвращает число добавленных/обновлённых. */
    fun addAll(profiles: List<AdProfile>): Int {
        if (profiles.isEmpty()) return 0
        val current = _profiles.value.toMutableList()
        var added = 0
        profiles.forEach { profile ->
            if (!profile.isValid()) return@forEach
            val index = current.indexOfFirst { it.id == profile.id }
            if (index >= 0) {
                if (!current[index].hasPayload() && profile.hasPayload()) {
                    current[index] = profile
                    added++
                }
            } else {
                current += profile
                added++
            }
        }
        if (added > 0) {
            _profiles.value = current
            persist()
            EventLog.info("PROFILE", "массово сохранено профилей: $added")
        }
        return added
    }

    /** Удалить все профили. */
    fun removeAll(): Int {
        val count = _profiles.value.size
        if (count == 0) return 0
        _profiles.value = emptyList()
        persist()
        EventLog.warn("PROFILE", "удалены все профили: $count")
        return count
    }

    fun byId(id: String): AdProfile? = _profiles.value.firstOrNull { it.id == id }

    private fun persist() {
        if (!::prefs.isInitialized) return
        prefs.edit().putString(KEY, encode(_profiles.value)).apply()
    }

    private fun encode(list: List<AdProfile>): String {
        val array = JSONArray()
        list.forEach { profile ->
            val objectJson = JSONObject()
            objectJson.put("id", profile.id)
            objectJson.put("name", profile.name)
            objectJson.put("mfg", profile.manufacturerHex ?: JSONObject.NULL)
            objectJson.put("connectable", profile.connectable)
            objectJson.put("source", profile.source ?: JSONObject.NULL)
            val uuids = JSONArray()
            profile.serviceUuids.forEach { uuids.put(it) }
            objectJson.put("uuids", uuids)
            val serviceData = JSONArray()
            profile.serviceData.forEach { record ->
                val item = JSONObject()
                item.put("u", record.uuid)
                item.put("d", record.dataHex)
                serviceData.put(item)
            }
            objectJson.put("sd", serviceData)
            array.put(objectJson)
        }
        return array.toString()
    }

    private fun load(): List<AdProfile> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val objectJson = array.optJSONObject(index) ?: return@mapNotNull null
                val uuids = objectJson.optJSONArray("uuids")
                val list = ArrayList<String>()
                if (uuids != null) {
                    for (i in 0 until uuids.length()) list += uuids.optString(i)
                }
                val serviceDataJson = objectJson.optJSONArray("sd")
                val serviceData = ArrayList<com.athanas.blescope.ble.AdParser.ServiceDataRecord>()
                if (serviceDataJson != null) {
                    for (i in 0 until serviceDataJson.length()) {
                        val item = serviceDataJson.optJSONObject(i) ?: continue
                        val uuid = item.optString("u")
                        val data = item.optString("d")
                        if (uuid.isNotBlank() && data.isNotBlank()) {
                            serviceData += com.athanas.blescope.ble.AdParser.ServiceDataRecord(uuid, data)
                        }
                    }
                }
                AdProfile(
                    id = objectJson.optString("id"),
                    name = objectJson.optString("name")
                        .replace(Regex("[\\u0000-\\u001F\\u007F]"), "")
                        .trim()
                        .ifBlank { "профиль" },
                    manufacturerHex = if (objectJson.isNull("mfg")) null else objectJson.optString("mfg"),
                    serviceUuids = list,
                    connectable = objectJson.optBoolean("connectable", false),
                    source = if (objectJson.isNull("source")) null else objectJson.optString("source"),
                    serviceData = serviceData
                )
            }.filter { it.id.isNotBlank() && it.isValid() }
        }.getOrElse {
            EventLog.warn("PROFILE", "не удалось прочитать профили", throwable = it)
            emptyList()
        }
    }

    private fun defaults(): List<AdProfile> = listOf(
        AdProfile(
            id = "preset-airpods",
            name = "Apple Proximity (шаблон AirPods-like)",
            manufacturerHex = "4C 00 07 19 01 02 03 04 05 06 07 08 09 0A 0B 0C",
            serviceUuids = emptyList(),
            source = "preset"
        ),
        AdProfile(
            id = "preset-ibeacon",
            name = "iBeacon (шаблон)",
            manufacturerHex = "4C 00 02 15 E2 C5 6D B5 DF FB 48 D2 B0 60 D0 F5 A7 10 96 E0 00 01 00 02 C5",
            serviceUuids = emptyList(),
            source = "preset"
        ),
        AdProfile(
            id = "preset-samsung",
            name = "Samsung Buds (шаблон)",
            manufacturerHex = "75 00 01 00 00 00 00 00",
            serviceUuids = emptyList(),
            source = "preset"
        )
    )

    fun profileIdFor(address: String): String = "dev-" + UUID.nameUUIDFromBytes(address.toByteArray()).toString()
}
