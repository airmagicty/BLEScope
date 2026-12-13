package com.athanas.blescope.ble

import org.json.JSONArray
import org.json.JSONObject

data class ScriptStep(
    val op: String,
    val uuid: String? = null,
    val hex: String? = null,
    val ms: Long = 0,
    val withResponse: Boolean = true
)

data class Script(
    val id: String,
    val name: String,
    val description: String,
    val steps: List<ScriptStep>
)

/**
 * Готовые сценарии работы с подключённым устройством и разбор
 * пользовательского JSON-сценария.
 */
object Scripts {

    val builtIn: List<Script> = listOf(
        Script(
            id = "read-all",
            name = "Чтение всех характеристик",
            description = "Читает всё, что устройство отдаёт без сопряжения, и пишет значения в журнал.",
            steps = listOf(ScriptStep("read_all"))
        ),
        Script(
            id = "subscribe-all",
            name = "Подписка на Notify (60 с)",
            description = "Включает уведомления на всех характеристиках, слушает минуту и отписывается.",
            steps = listOf(
                ScriptStep("subscribe_all"),
                ScriptStep("delay", ms = 60_000),
                ScriptStep("unsubscribe_all")
            )
        ),
        Script(
            id = "battery",
            name = "Опрос батареи ×5",
            description = "Читает Battery Level (2A19) каждые 2 секунды.",
            steps = buildList {
                repeat(5) {
                    add(ScriptStep("read", uuid = "2A19"))
                    add(ScriptStep("delay", ms = 2000))
                }
            }
        ),
        Script(
            id = "alert",
            name = "Звуковой алерт (2A06)",
            description = "Пишет Alert Level=High, ждёт 2 с и возвращает No Alert. Не все устройства поддерживают запись.",
            steps = listOf(
                ScriptStep("write", uuid = "2A06", hex = "02"),
                ScriptStep("delay", ms = 2000),
                ScriptStep("write", uuid = "2A06", hex = "00")
            )
        ),
        Script(
            id = "notify-loop",
            name = "Нагрузка на CCCD ×3",
            description = "Трижды включает и выключает уведомления — проверка устойчивости подписки.",
            steps = buildList {
                repeat(3) {
                    add(ScriptStep("subscribe_all"))
                    add(ScriptStep("delay", ms = 1000))
                    add(ScriptStep("unsubscribe_all"))
                    add(ScriptStep("delay", ms = 500))
                }
            }
        ),
        Script(
            id = "disconnect",
            name = "Разорвать соединение",
            description = "Принудительный disconnect — проверка поведения устройства при потере связи.",
            steps = listOf(ScriptStep("disconnect"))
        )
    )

    fun encode(steps: List<ScriptStep>): String {
        val array = JSONArray()
        steps.forEach { step ->
            val item = JSONObject()
            item.put("op", step.op)
            step.uuid?.let { item.put("uuid", it) }
            step.hex?.let { item.put("hex", it) }
            if (step.ms > 0) item.put("ms", step.ms)
            if (!step.withResponse) item.put("withResponse", false)
            array.put(item)
        }
        return array.toString(2)
    }

    fun parse(json: String): List<ScriptStep>? {
        val steps = ArrayList<ScriptStep>()
        val parsed = runCatching {
            val array = JSONArray(json)
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val op = item.optString("op").lowercase()
                if (op.isBlank()) continue
                val step = ScriptStep(
                    op = op,
                    uuid = item.optString("uuid").takeIf { it.isNotBlank() },
                    hex = item.optString("hex").takeIf { it.isNotBlank() },
                    ms = item.optLong("ms", 0),
                    withResponse = item.optBoolean("withResponse", true)
                )
                if (!valid(step)) return null
                steps += step
            }
            steps
        }.getOrNull() ?: return null
        return if (parsed.isEmpty()) null else parsed
    }

    private fun valid(step: ScriptStep): Boolean {
        val known = setOf(
            "read", "write", "read_all", "subscribe_all", "unsubscribe_all",
            "notify_on", "notify_off", "delay", "disconnect"
        )
        if (step.op !in known) return false
        if (step.op in setOf("read", "notify_on", "notify_off", "write") && step.uuid.isNullOrBlank()) {
            return false
        }
        if (step.op == "write" && Hex.parse(step.hex ?: "") == null) return false
        return true
    }
}
