package com.athanas.blescope.settings

import android.content.Context
import android.content.SharedPreferences

/** Настройки приложения: тема, поведение сканера, калибровка дальности. */
object Prefs {

    private const val FILE = "blescope_settings"
    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        if (!::prefs.isInitialized) {
            prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        }
    }

    /** 0 — как в системе, 1 — светлая, 2 — тёмная. */
    var theme: Int
        get() = prefs.getInt("theme", 0)
        set(value) = prefs.edit().putInt("theme", value).apply()

    var autoScan: Boolean
        get() = prefs.getBoolean("auto_scan", true)
        set(value) = prefs.edit().putBoolean("auto_scan", value).apply()

    var namedOnlyDefault: Boolean
        get() = prefs.getBoolean("named_only", true)
        set(value) = prefs.edit().putBoolean("named_only", value).apply()

    /** Опорный RSSI на 1 метре для вашего телефона (калибровка). */
    var txPower: Int
        get() = prefs.getInt("tx_power", -59)
        set(value) = prefs.edit().putInt("tx_power", value.coerceIn(-100, -20)).apply()
}
