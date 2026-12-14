package com.athanas.blescope.settings

import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.app.AppCompatActivity
import com.athanas.blescope.R

object ThemeManager {

    fun mode(): Int = when (Prefs.theme) {
        1 -> AppCompatDelegate.MODE_NIGHT_NO
        2, 3 -> AppCompatDelegate.MODE_NIGHT_YES
        else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
    }

    fun apply() {
        AppCompatDelegate.setDefaultNightMode(mode())
    }

    fun applyActivityTheme(activity: AppCompatActivity) {
        if (Prefs.theme == 3) activity.setTheme(R.style.Theme_BLEScope_Cyber)
    }
}
