package com.athanas.blescope.ble

import java.util.Locale

object Hex {

    fun format(bytes: ByteArray): String = bytes.joinToString(" ") { byte(it) }

    fun compact(bytes: ByteArray): String = bytes.joinToString("") { byte(it) }

    fun byte(value: Byte): String = String.format(Locale.US, "%02X", value.toInt() and 0xFF)

    fun parse(text: String): ByteArray? {
        val clean = text.replace(Regex("[^0-9a-fA-F]"), "")
        if (clean.isEmpty() || clean.length % 2 != 0) return null
        return ByteArray(clean.length / 2) {
            clean.substring(it * 2, it * 2 + 2).toInt(16).toByte()
        }
    }
}
