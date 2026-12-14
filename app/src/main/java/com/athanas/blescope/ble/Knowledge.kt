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

    enum class DeviceKind { HEADPHONES, SPEAKER, WATCH, TRACKER, HID, COMPUTER, PHONE, OTHER }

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
        fastPairModel: Int?,
        bluetoothClass: Int? = null,
        appearance: Int? = null
    ): String {
        val vendor = companyId?.let { vendorShort(it) }
        val fpName = fastPairModel?.let { fastPairName(it) }
        val kind = deviceKind(name, fpName, serviceUuids, companyId, bluetoothClass, appearance)
        val kindLabel = when (kind) {
            DeviceKind.HEADPHONES -> "наушники/гарнитура"
            DeviceKind.SPEAKER -> "колонка/динамик"
            DeviceKind.WATCH -> "часы/браслет"
            DeviceKind.TRACKER -> "трекер"
            DeviceKind.HID -> "клавиатура/мышь (HID)"
            DeviceKind.COMPUTER -> "ПК/ноутбук"
            DeviceKind.PHONE -> "телефон"
            DeviceKind.OTHER -> null
        }
        val vendorLabel = when {
            isApple(companyId, name) -> "Apple"
            isWindows(companyId, name, bluetoothClass) -> "Windows"
            else -> vendor
        }
        val prefix = fpName?.let { "Fast Pair: $it" }
        return when {
            prefix != null && vendorLabel != null -> "$prefix · $vendorLabel"
            prefix != null -> prefix
            kindLabel != null && vendorLabel != null -> "$kindLabel · $vendorLabel"
            kindLabel != null -> kindLabel
            vendorLabel != null -> vendorLabel
            else -> "тип не определён"
        }
    }

    fun isApple(companyId: Int?, name: String?): Boolean {
        if (companyId == 0x004C) return true
        val text = name.orEmpty().lowercase(Locale.ROOT)
        return text.containsAny("airpods", "iphone", "ipad", "macbook", "imac", "apple", "beats")
    }

    fun isWindows(companyId: Int?, name: String?, bluetoothClass: Int? = null): Boolean {
        if (companyId == 0x0006) return true
        val text = name.orEmpty().lowercase(Locale.ROOT)
        if (text.containsAny("desktop-", "laptop-", "windows", "win-", "surface", "thinkpad")) {
            return true
        }
        return bluetoothClass != null &&
            bluetoothClass.and(0x1F00) == 0x0100 &&
            text.containsAny("desktop", "laptop", "pc")
    }

    fun deviceKind(
        name: String?,
        fastPairName: String?,
        serviceUuids: List<UUID>,
        companyId: Int? = null,
        bluetoothClass: Int? = null,
        appearance: Int? = null
    ): DeviceKind {
        val text = (name.orEmpty() + " " + fastPairName.orEmpty()).lowercase(Locale.ROOT)
        val services = serviceUuids.map { shortValue(it) }
        val major = bluetoothClass?.and(0x1F00) ?: 0
        val minor = bluetoothClass?.and(0x3F) ?: 0

        val hidWords = arrayOf(
            "keyboard", "mouse", "keychron", "logitech", "mx keys", "mx master", "razer",
            "g915", "k380", "k400", "magic keyboard", "magic mouse", "trackpad",
            "gamepad", "controller", "dualsense", "xbox", "8bitdo", "hid",
            "клавиатур", "мыш", "геймпад", "джойстик", "пульт", "remote"
        )
        val trackerWords = arrayOf(
            "tracker", "airtag", "smarttag", "chipolo", "tile", "locator", "find my", "метк"
        )
        val watchWords = arrayOf(
            "watch", "band", "amazfit", "garmin", "fitbit", "mi band", "galaxy watch",
            "apple watch", "часы", "браслет"
        )
        val speakerWords = arrayOf(
            "speaker", "soundbar", "srs-", "flip", "charge", "boombox", "partybox",
            "xtreme", "jbl go", "jbl clip", "jbl pulse", "jbl bar", "clip", "emberton",
            "woburn", "stanmore", "acton", "soundlink", "motion", "flare", "boom",
            "rave", "megaboom", "marshall emberton", "marshall woburn", "marshall stanmore",
            "marshall acton", "homepod", "yandex station", "колонк", "динамик",
            "аудиосистем", "portable audio", "speakerphone", "uxbridge", "kilburn", "tufton",
            "stockwell", "middleton", "r1280", "s1000", "m230", "s880", "s360"
        )
        val headWords = arrayOf(
            "headphone", "headset", "earbud", "airpods", "buds", "wh-", "wf-", "wi-",
            "tws", "earphone", "tune", "enco", "freebuds", "liberty", "quietcomfort",
            "qc35", "qc45", "soundcore life", "soundcore space", "marshall major",
            "marshall minor", "marshall mid", "sennheiser", "momentum", "hd 4", "pxc",
            "jabra", "plantronics", "w820", "w830", "w800", "wh950", "w600",
            "jbl live", "jbl tour", "jbl quantum", "jbl wave", "jbl endurance", "jbl reflect",
            "ult wear", "гарнитур", "наушник"
        )
        val computerWords = arrayOf(
            "desktop-", "desktop", "laptop", "macbook", "imac", "thinkpad", "windows",
            "win-", "pc-", "computer", "surface", "xps", "latitude", "inspiron",
            "ноутбук", "компьютер", "пк"
        )
        val phoneWords = arrayOf(
            "iphone", "ipad", "galaxy", "pixel", "redmi", "xiaomi", "oneplus", "huawei",
            "phone", "смартфон", "телефон"
        )

        return when {
            text.containsAny(*hidWords) || 0x1812 in services || appearance == 0x03C0 ->
                DeviceKind.HID
            text.containsAny(*trackerWords) -> DeviceKind.TRACKER
            text.containsAny(*watchWords) || appearance == 0x00C0 || major == 0x0700 ->
                DeviceKind.WATCH
            text.containsAny(*speakerWords) && !text.containsAny(*headWords) ->
                DeviceKind.SPEAKER
            text.containsAny(*headWords) -> DeviceKind.HEADPHONES
            text.containsAny("jbl") && !text.containsAny("tune", "live", "tour", "quantum") ->
                DeviceKind.SPEAKER
            text.containsAny(*computerWords) || major == 0x0100 || appearance == 0x0080 ->
                DeviceKind.COMPUTER
            text.containsAny(*phoneWords) || major == 0x0200 || appearance == 0x0040 ->
                DeviceKind.PHONE
            major == 0x0400 ->
                if (minor in setOf(0x04, 0x08, 0x10, 0x18)) DeviceKind.HEADPHONES
                else DeviceKind.SPEAKER
            major == 0x0500 -> DeviceKind.HID
            appearance in setOf(0x0840, 0x0880, 0x08C0) -> DeviceKind.SPEAKER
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
