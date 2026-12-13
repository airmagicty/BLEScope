package com.athanas.blescope.ble

import java.util.UUID

object BleUuids {
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    fun parse(text: String): UUID? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        return runCatching {
            if (trimmed.length == 4) {
                UUID.fromString("0000$trimmed-0000-1000-8000-00805f9b34fb")
            } else {
                UUID.fromString(trimmed)
            }
        }.getOrNull()
    }

    /** Короткая форма для 16-битных UUID из базового диапазона Bluetooth SIG. */
    fun short(uuid: UUID): String {
        val text = uuid.toString()
        return if (text.endsWith("-0000-1000-8000-00805f9b34fb")) {
            "0x" + text.substring(4, 8).uppercase()
        } else {
            text.uppercase()
        }
    }
}
