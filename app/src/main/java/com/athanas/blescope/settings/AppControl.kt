package com.athanas.blescope.settings

import java.util.concurrent.CopyOnWriteArrayList

/**
 * Глобальный «стоп-кран»: экраны регистрируют свои остановки,
 * кнопка в настройках вызывает panic() и гасит рекламу/соединения/сценарии.
 */
object AppControl {

    private val stops = CopyOnWriteArrayList<Pair<String, () -> Unit>>()

    fun register(name: String, stop: () -> Unit) {
        unregister(name)
        stops += name to stop
    }

    fun unregister(name: String) {
        stops.removeAll { it.first == name }
    }

    fun panic() {
        stops.toList().forEach { (_, stop) -> runCatching { stop() } }
    }
}
