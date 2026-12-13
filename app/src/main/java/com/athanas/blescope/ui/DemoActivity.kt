package com.athanas.blescope.ui

import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.athanas.blescope.databinding.ActivityDemoBinding
import com.athanas.blescope.log.EventLog
import com.athanas.blescope.settings.Prefs
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Демонстрационный экран: визуализирует ход атаки и реакцию детектора.
 * Передатчик не используется — это безопасная симуляция для лекции.
 */
class DemoActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDemoBinding
    private var job: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!Prefs.aggressionUnlocked) {
            finish()
            return
        }
        binding = ActivityDemoBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.demoSeconds.setText(Prefs.demoSeconds.toString())
        binding.demoStart.setOnClickListener { confirmAndStart() }
        binding.demoStop.setOnClickListener { stop("остановлено вручную") }
    }

    private fun confirmAndStart() {
        val seconds = binding.demoSeconds.text.toString().toIntOrNull()?.coerceIn(1, 60) ?: 30
        binding.demoSeconds.setText(seconds.toString())
        AlertDialog.Builder(this)
            .setTitle("Запустить демонстрацию?")
            .setMessage(
                "Это симуляция: приложение не передаёт ничего в эфир и не воздействует на чужие устройства. " +
                    "Длительность — $seconds с, затем остановится автоматически."
            )
            .setPositiveButton("Запустить") { _, _ -> start(seconds) }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun start(seconds: Int) {
        if (job?.isActive == true) return
        Prefs.demoSeconds = seconds
        binding.demoLog.text = ""
        binding.demoStart.isEnabled = false
        binding.demoStop.isEnabled = true
        EventLog.info("DEMO", "старт симуляции атаки на $seconds с (без эфира)")

        job = lifecycleScope.launch {
            val totalTicks = seconds * 2
            try {
                for (tick in 1..totalTicks) {
                    if (!isActive) break
                    delay(500)
                    val elapsed = tick / 2.0
                    val remaining = (seconds - elapsed).coerceAtLeast(0.0)
                    binding.demoStatus.text = String.format(Locale.US, "осталось %.0f с", remaining)
                    appendLine(tick, seconds)
                }
                append("ИТОГ: атака видна по трём признакам — новые адреса, общий payload, темп")
                append("Симуляция завершена: радио не использовалось")
                EventLog.info("DEMO", "симуляция завершена")
            } finally {
                binding.demoStart.isEnabled = true
                binding.demoStop.isEnabled = false
                binding.demoStatus.text = "готово"
            }
        }
    }

    private fun appendLine(tick: Int, seconds: Int) {
        val fragment = when {
            tick <= 2 -> "SCAN  найдено 14 устройств, эфир спокойный"
            tick <= 6 -> "DETECT  новые адреса: ${tick * 4} за ${tick * 2} с — растёт SPAM"
            tick <= 10 -> "DETECT  один payload с ${tick} адресов → SPOOFING"
            tick <= 14 -> "DETECT  адрес AA:BB:CC… ${tick * 6} пакетов за 10 с → FLOOD"
            else -> "DEFENSE  журнал фиксирует аномалию; автопроверка GATT не затронута"
        }
        append(fragment)
    }

    private fun append(line: String) {
        binding.demoLog.append(line + "\n\n")
    }

    private fun stop(reason: String) {
        job?.cancel()
        job = null
        binding.demoStart.isEnabled = true
        binding.demoStop.isEnabled = false
        binding.demoStatus.text = reason
        EventLog.info("DEMO", "симуляция остановлена: $reason")
    }

    override fun onDestroy() {
        job?.cancel()
        super.onDestroy()
    }
}
