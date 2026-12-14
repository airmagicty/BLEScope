package com.athanas.blescope.ui

import com.athanas.blescope.R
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
            ThemeManager.apply()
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
                if (checked) getString(R.string.ui_retention_enabled)
                else getString(R.string.ui_retention_disabled)
            )
        }

        binding.trilaterationSwitch.isChecked = Prefs.trilaterationEnabled
        binding.openTrilaterationButton.visibility =
            if (Prefs.trilaterationEnabled) android.view.View.VISIBLE else android.view.View.GONE
        binding.trilaterationSwitch.setOnCheckedChangeListener { _, checked ->
            Prefs.trilaterationEnabled = checked
            binding.openTrilaterationButton.visibility =
                if (checked) android.view.View.VISIBLE else android.view.View.GONE
        }
        binding.openTrilaterationButton.setOnClickListener {
            startActivity(android.content.Intent(this, TrilaterationActivity::class.java))
        }

        val language = if (android.os.Build.VERSION.SDK_INT >= 33) {
            when (AppCompatDelegate.getApplicationLocales()[0]?.language) {
                "ru" -> 2
                "en" -> 1
                else -> 0
            }
        } else Prefs.language
        when (language) {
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
            EventLog.warn("PANIC", getString(R.string.ui_stopped_all_app_operations))
            toast(getString(R.string.ui_emergency_done))
        }
        binding.appInfo.text = buildString {
            appendLine("BLEScope ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine(getString(R.string.ui_developer_airmagicty))
            appendLine("Kotlin · Android SDK 34 · minSdk 26")
            append(getString(R.string.ui_for_educational_purposes_only))
        }
    }

    private fun updateTxLabel() {
        binding.txPowerValue.text = getString(R.string.ui_reference_level_dbm_at_1_metre, Prefs.txPower)
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }
}
