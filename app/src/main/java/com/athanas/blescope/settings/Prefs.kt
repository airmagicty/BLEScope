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
        get() = when (val value = prefs.getInt("theme", 0)) {
            1, 2 -> 0
            else -> value
        }
        set(value) = prefs.edit().putInt("theme", value).apply()

    var autoScan: Boolean
        get() = prefs.getBoolean("auto_scan", false)
        set(value) = prefs.edit().putBoolean("auto_scan", value).apply()

    var namedOnlyDefault: Boolean
        get() = prefs.getBoolean("named_only", true)
        set(value) = prefs.edit().putBoolean("named_only", value).apply()

    /** Опорный RSSI на 1 метре для вашего телефона (калибровка). */
    var txPower: Int
        get() = prefs.getInt("tx_power", -59)
        set(value) = prefs.edit().putInt("tx_power", value.coerceIn(-100, -20)).apply()

    var disclaimerAccepted: Boolean
        get() = prefs.getBoolean("disclaimer_accepted", false)
        set(value) = prefs.edit().putBoolean("disclaimer_accepted", value).apply()

    /** Последний выбранный вид экрана «Поиск»: false — список, true — карта. */
    var searchMapMode: Boolean
        get() = prefs.getBoolean("search_map_mode", false)
        set(value) = prefs.edit().putBoolean("search_map_mode", value).apply()

    /** Сохранять журнал между запусками и подгружать его при старте. */
    var keepLogs: Boolean
        get() = prefs.getBoolean("keep_logs", false)
        set(value) = prefs.edit().putBoolean("keep_logs", value).apply()

    /** Темп ротации шаблонов в «Эмуляции», мс. */
    var rotationDwell: Int
        get() = prefs.getInt("rotation_dwell", 800)
        set(value) = prefs.edit().putInt("rotation_dwell", value.coerceIn(120, 5000)).apply()

    /** 0 — системный, 1 — English, 2 — русский. */
    var language: Int
        get() = prefs.getInt("language", 0)
        set(value) = prefs.edit().putInt("language", value).apply()

    /** Экспериментальная трилатерация по 2–3 точкам (отдельная функция). */
    var trilaterationEnabled: Boolean
        get() = prefs.getBoolean("trilateration_enabled", false)
        set(value) = prefs.edit().putBoolean("trilateration_enabled", value).apply()

    /** Режим клона по умолчанию: 0 — пустой, 1 — снимок, 2 — релей. */
    var cloneMode: Int
        get() = prefs.getInt("clone_mode", 0).coerceIn(0, 2)
        set(value) = prefs.edit().putInt("clone_mode", value.coerceIn(0, 2)).apply()
}
