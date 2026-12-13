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

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.toolbar.setNavigationOnClickListener { finish() }

        when (Prefs.theme) {
            1 -> binding.themeLight.isChecked = true
            2 -> binding.themeDark.isChecked = true
            else -> binding.themeSystem.isChecked = true
        }
        binding.themeGroup.setOnCheckedChangeListener { _, checkedId ->
            Prefs.theme = when (checkedId) {
                binding.themeLight.id -> 1
                binding.themeDark.id -> 2
                else -> 0
            }
            AppCompatDelegate.setDefaultNightMode(
                when (Prefs.theme) {
                    1 -> AppCompatDelegate.MODE_NIGHT_NO
                    2 -> AppCompatDelegate.MODE_NIGHT_YES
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
        binding.demoUnlockSwitch.isChecked = Prefs.aggressionUnlocked
        binding.openDemoButton.isEnabled = Prefs.aggressionUnlocked
        binding.openDemoButton.visibility =
            if (Prefs.aggressionUnlocked) android.view.View.VISIBLE else android.view.View.GONE
        binding.demoUnlockSwitch.setOnCheckedChangeListener { _, checked ->
            if (checked && !Prefs.aggressionUnlocked) {
                androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle("Экспериментальный режим")
                    .setMessage(
                        "Экран демонстрации — визуальная симуляция атаки без передачи в эфир. " +
                            "Он не глушит и не отключает чужие устройства. " +
                            "Включая его, вы подтверждаете, что понимаете ограничения и используете приложение только в учебных целях."
                    )
                    .setPositiveButton("Принимаю") { _, _ ->
                        Prefs.aggressionUnlocked = true
                        binding.openDemoButton.isEnabled = true
                        binding.openDemoButton.visibility = android.view.View.VISIBLE
                    }
                    .setNegativeButton("Отмена") { _, _ ->
                        binding.demoUnlockSwitch.isChecked = false
                    }
                    .setCancelable(false)
                    .show()
            } else if (!checked) {
                Prefs.aggressionUnlocked = false
                binding.openDemoButton.isEnabled = false
                binding.openDemoButton.visibility = android.view.View.GONE
            }
        }
        binding.openDemoButton.setOnClickListener {
            startActivity(android.content.Intent(this, DemoActivity::class.java))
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
