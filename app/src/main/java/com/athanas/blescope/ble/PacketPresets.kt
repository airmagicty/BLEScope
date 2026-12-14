package com.athanas.blescope.ble

/**
 * Готовые типы рекламных пакетов для вкладки «Эмуляция».
 */
data class PacketPreset(
    val name: String,
    val description: String,
    val manufacturerHex: String? = null,
    val serviceUuids: List<String> = emptyList(),
    val serviceData: List<AdParser.ServiceDataRecord> = emptyList(),
    val connectable: Boolean = false,
    val popup: Boolean = false
) {
    fun toProfile(): AdProfile = AdProfile(
        id = "preset-" + name,
        name = name,
        manufacturerHex = manufacturerHex,
        serviceUuids = serviceUuids,
        serviceData = serviceData,
        connectable = connectable,
        source = "preset"
    )
}

object PacketPresets {

    val all: List<PacketPreset> = listOf(
        PacketPreset(
            name = "iBeacon (демо)",
            description = "Apple iBeacon: UUID, major/minor и tx power. Классический пример рекламного пакета.",
            manufacturerHex = "4C 00 02 15 E2 C5 6D B5 DF FB 48 D2 B0 60 D0 F5 A7 10 96 E0 00 01 00 02 C5"
        ),
        PacketPreset(
            name = "Proximity (AirPods-like)",
            description = "Apple Continuity subtype 0x07 — шаблон всплывающего сопряжения.",
            manufacturerHex = "4C 00 07 19 01 02 03 04 05 06 07 08 09 0A 0B 0C",
            connectable = true,
            popup = true
        ),
        PacketPreset(
            name = "Samsung Buds (демо)",
            description = "Samsung 0x0075, упрощённый пакет наушников.",
            manufacturerHex = "75 00 01 00 00 00 00 00"
        ),
        PacketPreset(
            name = "Fast Pair: WH-1000XM4",
            description = "Google Fast Pair, model 0xCC438E — «наушники Sony» в списке поблизости.",
            serviceData = listOf(AdParser.ServiceDataRecord("FE2C", "CC 43 8E")),
            connectable = true,
            popup = true
        ),
        PacketPreset(
            name = "Fast Pair: Pixel Buds",
            description = "Google Fast Pair, model 0x0582FD.",
            serviceData = listOf(AdParser.ServiceDataRecord("FE2C", "05 82 FD")),
            connectable = true,
            popup = true
        ),
        PacketPreset(
            name = "Swift Pair (Windows)",
            description = "Microsoft Swift Pair — окно быстрого сопряжения на Windows 10/11.",
            manufacturerHex = "06 00 03 00 80",
            connectable = true,
            popup = true
        ),
        PacketPreset(
            name = "Eddystone-UID",
            description = "Google Eddystone UID: маяк с идентификатором.",
            serviceData = listOf(AdParser.ServiceDataRecord("FEAA", "00 01 02 03 04 05 06 07 08 09 0A 0B 0C 0D 0E 0F"))
        ),
        PacketPreset(
            name = "NUS-сервис",
            description = "Nordic UART: только Service UUID, без данных.",
            serviceUuids = listOf("6E400001-B5A3-F393-E0A9-E50E24DCCA9E"),
            connectable = true
        )
    )
}
