package com.athanas.blescope.ble

import android.content.Context
import java.util.Locale
import java.util.UUID

/**
 * Справочник: компании Bluetooth SIG, имена сервисов/характеристик,
 * Fast Pair model ID. Данные лежат в assets (сгенерированы из официальных
 * списков SIG и публичного списка Fast Pair).
 */
object Knowledge {

    enum class DeviceKind { HEADPHONES, WATCH, TRACKER, OTHER }

    private val companies = HashMap<Int, String>(4096)
    private val services = HashMap<Int, String>(128)
    private val characteristics = HashMap<Int, String>(640)
    private val fastPair = HashMap<Int, String>(640)

    @Volatile
    private var loaded = false

    fun init(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            companies.putAll(load(context, "companies.txt"))
            services.putAll(load(context, "services.txt"))
            characteristics.putAll(load(context, "chars.txt"))
            fastPair.putAll(load(context, "fastpair.txt"))
            loaded = true
        }
    }

    fun company(id: Int): String? = companies[id]
    fun serviceName(uuid: UUID): String? = services[shortValue(uuid)]
    fun characteristicName(uuid: UUID): String? = characteristics[shortValue(uuid)]
    fun isStandardCharacteristic(uuid: UUID): Boolean = characteristics.containsKey(shortValue(uuid))
    fun isStandardService(uuid: UUID): Boolean = services.containsKey(shortValue(uuid))
    fun fastPairName(model: Int): String? = fastPair[model]

    fun companyLabel(id: Int): String =
        companies[id] ?: String.format(Locale.US, "неизвестная компания 0x%04X", id)

    fun vendorShort(id: Int): String? {
        val full = companies[id] ?: return null
        return full.substringBefore(",").substringBefore(" Corporation").trim()
    }

    fun shortValue(uuid: UUID): Int {
        val text = uuid.toString()
        return if (text.startsWith("0000") && text.endsWith("-0000-1000-8000-00805f9b34fb")) {
            text.substring(4, 8).toIntOrNull(16) ?: -1
        } else {
            -1
        }
    }

    fun uuidLabel(uuid: UUID): String {
        val short = shortValue(uuid)
        val name = if (short >= 0) {
            services[short] ?: characteristics[short]
        } else null
        return if (name != null) "$name (${BleUuids.short(uuid)})" else BleUuids.short(uuid)
    }

    fun characteristicLabel(uuid: UUID): String {
        val name = characteristicName(uuid)
        return if (name != null) "$name (${BleUuids.short(uuid)})" else BleUuids.short(uuid)
    }

    /** Подсказка, что даёт запись/чтение этой характеристики. */
    fun effect(uuid: UUID): String? = when (shortValue(uuid)) {
        0x2A00 -> "Имя устройства. Обычно только чтение; если разрешена запись — переименование."
        0x2A01 -> "Категория устройства (наушники, часы, телефон)."
        0x2A04 -> "Предпочитаемые параметры соединения: интервал, латентность, таймаут."
        0x2A05 -> "Service Changed: уведомление об изменении таблицы GATT."
        0x2A06 -> "Alert Level: запись 0x00/0x01/0x02 включает звук или вибрацию (если поддерживается)."
        0x2A07 -> "Tx Power: уровень передачи."
        0x2A19 -> "Заряд батареи в процентах; обычно чтение + Notify."
        0x2A24 -> "Номер модели (строка)."
        0x2A25 -> "Серийный номер."
        0x2A26 -> "Версия прошивки."
        0x2A27 -> "Версия аппаратной части."
        0x2A28 -> "Версия ПО."
        0x2A29 -> "Производитель."
        0x2A37 -> "Пульс: Notify-поток измерений."
        0x2A38 -> "Расположение датчика пульса."
        0x2A39 -> "Heart Rate Control Point: запись 0x01 сбрасывает накопленные калории."
        0x2A50 -> "PnP ID (vendor/product)."
        0x2AA6 -> "Central Address Resolution: поддержка приватных адресов."
        else -> null
    }

    fun identify(
        name: String?,
        companyId: Int?,
        serviceUuids: List<UUID>,
        fastPairModel: Int?
    ): String {
        val vendor = companyId?.let { vendorShort(it) }
        val fpName = fastPairModel?.let { fastPairName(it) }
        val lower = name?.lowercase(Locale.ROOT).orEmpty()
        val kind = when {
            fpName != null -> "Fast Pair: $fpName"
            lower.contains("wh-") || lower.contains("wf-") || lower.contains("headphone") ||
                lower.contains("buds") || lower.contains("earbud") || lower.contains("airpods") ->
                "наушники"
            lower.contains("watch") || lower.contains("band") || lower.contains("mi band") ->
                "часы/браслет"
            lower.contains("speaker") || lower.contains("srs-") || lower.contains("flip ") ->
                "колонка"
            lower.contains("tv") || lower.contains("bravia") -> "телевизор"
            serviceUuids.any { shortValue(it) == 0x1812 } -> "HID-устройство"
            serviceUuids.any { shortValue(it) == 0x180D } -> "пульсометр"
            serviceUuids.any { shortValue(it) == 0x1809 } -> "термометр"
            else -> null
        }
        return when {
            kind != null && vendor != null -> "$kind · $vendor"
            kind != null -> kind
            vendor != null -> vendor
            else -> "тип не определён"
        }
    }

    fun deviceKind(
        name: String?,
        fastPairName: String?,
        serviceUuids: List<UUID>
    ): DeviceKind {
        val text = (name.orEmpty() + " " + fastPairName.orEmpty()).lowercase(Locale.ROOT)
        return when {
            text.containsAny(
                "tracker", "airtag", "smarttag", "chipolo", "tile", "locator", "find my"
            ) -> DeviceKind.TRACKER
            text.containsAny("watch", "band", "amazfit", "garmin", "fitbit") -> DeviceKind.WATCH
            text.containsAny(
                "buds", "headphone", "earbud", "airpods", "wh-", "wf-", "speaker",
                "soundbar", "freebuds", "enco", "tws"
            ) -> DeviceKind.HEADPHONES
            else -> DeviceKind.OTHER
        }
    }

    private fun String.containsAny(vararg needles: String): Boolean =
        needles.any { contains(it, ignoreCase = true) }

    private fun load(context: Context, asset: String): Map<Int, String> {
        val result = HashMap<Int, String>(1024)
        try {
            context.assets.open(asset).bufferedReader().useLines { lines ->
                lines.forEach { rawLine ->
                    val line = rawLine.removePrefix("\uFEFF")
                    if (line.isBlank()) return@forEach
                    val tab = line.indexOf('\t')
                    if (tab <= 0) return@forEach
                    val idText = line.substring(0, tab).removePrefix("0x").removePrefix("0X")
                    val name = line.substring(tab + 1).trim()
                    val id = idText.toIntOrNull(16) ?: return@forEach
                    if (name.isNotEmpty()) result[id] = name
                }
            }
        } catch (_: Exception) {
            // Справочник не критичен для работы.
        }
        return result
    }
}
