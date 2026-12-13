package com.athanas.blescope.ble

import java.util.Locale
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Оценка дальности по RSSI (log-distance path loss).
 * Точность сильно зависит от препятствий и ориентации: ±50% — норма.
 */
object Distance {

    const val DEFAULT_TX_POWER = -59
    const val DEFAULT_PATH_LOSS = 2.0

    fun meters(
        rssi: Int,
        txPower: Int = DEFAULT_TX_POWER,
        pathLoss: Double = DEFAULT_PATH_LOSS
    ): Double {
        if (rssi == 0) return 100.0
        val exponent = (txPower - rssi) / (10.0 * pathLoss)
        return 10.0.pow(exponent).coerceIn(0.2, 100.0)
    }

    fun label(meters: Double): String = when {
        meters < 1.0 -> String.format(Locale.US, "≈%d см", (meters * 100).roundToInt())
        meters < 10.0 -> String.format(Locale.US, "≈%.1f м", meters)
        else -> String.format(Locale.US, "≈%.0f м", meters)
    }

    fun zone(meters: Double): String = when {
        meters <= 1.5 -> "рядом"
        meters <= 4.0 -> "близко"
        meters <= 10.0 -> "средне"
        else -> "далеко"
    }
}
