package com.athanas.blescope.ui

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.athanas.blescope.databinding.ActivityDemoBinding
import com.athanas.blescope.log.EventLog
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Лекционная симуляция: показывает последовательность событий атаки
 * и реакцию детектора, не передавая ничего в эфир.
 */
class DemoActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDemoBinding
    private var job: Job? = null

    private val scenario = listOf(
        800L to "SCAN  старт: 14 устройств в радиусе",
        800L to "DETECT  появляются новые адреса: 6 за 10 с",
        900L to "DETECT  ⚠ SPAM: 22 новых адреса за минуту (порог 20)",
        900L to "LOG  в журнале: WARN [RADAR] возможен BLE-спам",
        800L to "DETECT  один и тот же payload с 5 адресов → SPOOFING",
        900L to "DETECT  адрес AA:BB:CC… 48 пакетов за 10 с → FLOOD",
        800L to "DEFENSE  автопроверка GATT: 0 находок у своего устройства",
        800L to "ИТОГ  атака видна по трём признакам: новые адреса, общий payload, темп",
        600L to "Симуляция завершена — радио не использовалось"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDemoBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.demoStart.setOnClickListener { start() }
        binding.demoStop.setOnClickListener { stop() }
    }

    private fun start() {
        if (job?.isActive == true) return
        binding.demoLog.text = ""
        binding.demoStart.isEnabled = false
        binding.demoStop.isEnabled = true
        EventLog.info("DEMO", "запущена лекционная симуляция (без эфира)")
        job = lifecycleScope.launch {
            try {
                for ((wait, line) in scenario) {
                    if (!isActive) break
                    delay(wait)
                    append(line)
                }
            } finally {
                binding.demoStart.isEnabled = true
                binding.demoStop.isEnabled = false
                EventLog.info("DEMO", "симуляция завершена")
            }
        }
    }

    private fun append(line: String) {
        binding.demoLog.append(line + "\n\n")
    }

    private fun stop() {
        job?.cancel()
        job = null
        binding.demoStart.isEnabled = true
        binding.demoStop.isEnabled = false
    }

    override fun onDestroy() {
        job?.cancel()
        super.onDestroy()
    }
}
