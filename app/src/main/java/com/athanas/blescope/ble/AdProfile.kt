package com.athanas.blescope.ble

import java.util.UUID

/**
 * Сохранённый "образ" устройства: ровно те данные, которые видны в эфире
 * (Manufacturer Data и список Service UUID). Используется для ротации
 * рекламных пакетов и клонирования.
 */
data class AdProfile(
    val id: String,
    val name: String,
    val manufacturerHex: String?,
    val serviceUuids: List<String>,
    val connectable: Boolean = false,
    val source: String? = null,
    val serviceData: List<AdParser.ServiceDataRecord> = emptyList()
) {
    val manufacturer: ByteArray?
        get() = manufacturerHex?.let { Hex.parse(it) }

    fun uuids(): List<UUID> = serviceUuids.mapNotNull { BleUuids.parse(it) }

    fun isValid(): Boolean {
        val mfgOk = manufacturer?.let { it.size >= 3 } == true
        return mfgOk || serviceUuids.isNotEmpty() || serviceData.isNotEmpty()
    }

    fun summary(): String {
        val parts = ArrayList<String>(3)
        manufacturerHex?.let { parts += "MFG " + it.take(29) }
        if (serviceUuids.isNotEmpty()) parts += "UUID: " + serviceUuids.joinToString(",").take(40)
        if (serviceData.isNotEmpty()) parts += "SD: ${serviceData.size}"
        if (parts.isEmpty()) parts += "пусто"
        return parts.joinToString(" · ")
    }
}
