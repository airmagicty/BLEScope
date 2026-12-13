package com.athanas.blescope.settings

import androidx.appcompat.app.AppCompatDelegate

object ThemeManager {

    fun mode(): Int = when (Prefs.theme) {
        1 -> AppCompatDelegate.MODE_NIGHT_NO
        2 -> AppCompatDelegate.MODE_NIGHT_YES
        else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
    }

    fun apply() {
        AppCompatDelegate.setDefaultNightMode(mode())
    }
}
