package com.athanas.blescope.settings

import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat

object AppLanguage {

    fun applyFromPrefs() {
        val tag = when (Prefs.language) {
            1 -> "en"
            2 -> "ru"
            else -> ""
        }
        AppCompatDelegate.setApplicationLocales(
            if (tag.isEmpty()) {
                LocaleListCompat.getEmptyLocaleList()
            } else {
                LocaleListCompat.forLanguageTags(tag)
            }
        )
    }
}
