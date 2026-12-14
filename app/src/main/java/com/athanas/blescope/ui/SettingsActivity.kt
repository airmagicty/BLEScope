package com.athanas.blescope.ui

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import com.athanas.blescope.BuildConfig
import com.athanas.blescope.databinding.ActivitySettingsBinding
import com.athanas.blescope.log.EventLog
import com.athanas.blescope.settings.AppControl
import com.athanas.blescope.settings.Prefs
import com.athanas.blescope.settings.ThemeManager
import com.athanas.blescope.settings.AppLanguage

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeManager.applyActivityTheme(this)
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.toolbar.setNavigationOnClickListener { finish() }

        when (Prefs.theme) {
            3 -> binding.themeCyber.isChecked = true
            else -> binding.themeSystem.isChecked = true
        }
        binding.themeGroup.setOnCheckedChangeListener { _, checkedId ->
            Prefs.theme = when (checkedId) {
                binding.themeCyber.id -> 3
                else -> 0
            }
            AppCompatDelegate.setDefaultNightMode(
                when (Prefs.theme) {
                    3 -> AppCompatDelegate.MODE_NIGHT_YES
                    else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                }
            )
            recreate()
        }

        binding.autoScanSwitch.isChecked = Prefs.autoScan
        binding.autoScanSwitch.setOnCheckedChangeListener { _, checked -> Prefs.autoScan = checked }

        binding.namedOnlySwitch.isChecked = Prefs.namedOnlyDefault
        binding.namedOnlySwitch.setOnCheckedChangeListener { _, checked ->
            Prefs.namedOnlyDefault = checked
        }

        binding.keepLogsSwitch.isChecked = Prefs.keepLogs
        binding.keepLogsSwitch.setOnCheckedChangeListener { _, checked ->
            Prefs.keepLogs = checked
            toast(
                if (checked) "Журнал сохранится и подгрузится при следующем запуске"
                else "При следующем запуске файл журнала будет очищен"
            )
        }

        when (Prefs.language) {
            2 -> binding.langRu.isChecked = true
            0 -> binding.langSystem.isChecked = true
            else -> binding.langEn.isChecked = true
        }
        binding.langGroup.setOnCheckedChangeListener { _, checkedId ->
            Prefs.language = when (checkedId) {
                binding.langRu.id -> 2
                binding.langSystem.id -> 0
                else -> 1
            }
            AppLanguage.applyFromPrefs()
            recreate()
        }

        binding.txPowerSeek.progress = Prefs.txPower + 100
        updateTxLabel()
        binding.txPowerSeek.setOnSeekBarChangeListener(object :
            android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) Prefs.txPower = progress - 100
                updateTxLabel()
            }

            override fun onStartTrackingTouch(seekBar: android.widget.SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: android.widget.SeekBar?) = Unit
        })
        binding.txReset.setOnClickListener {
            Prefs.txPower = -59
            binding.txPowerSeek.progress = 41
            updateTxLabel()
        }

        binding.panicButton.setOnClickListener {
            AppControl.panic()
            EventLog.warn("PANIC", "остановлены все операции приложения")
            toast("Все атаки, реклама и соединения остановлены")
        }
        binding.appInfo.text = buildString {
            appendLine("BLEScope ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Разработчик: airmagicty")
            appendLine("Kotlin · Android SDK 34 · minSdk 26")
            append("Только учебные и ознакомительные цели.")
        }
    }

    private fun updateTxLabel() {
        binding.txPowerValue.text = "Опорный уровень: ${Prefs.txPower} dBm на 1 м"
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }
}
