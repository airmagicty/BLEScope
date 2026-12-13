package com.athanas.blescope.ble

import java.util.ArrayDeque

/**
 * Простой классификатор аномалий по потоку сканирования:
 * много новых адресов — спам, один payload с разных адресов — спуфинг,
 * высокая частота от одного адреса — флуд.
 */
class AttackClassifier(
    private val windowMs: Long = 60_000,
    private val spamThreshold: Int = 20,
    private val spoofThreshold: Int = 4,
    private val floodThreshold: Int = 40,
    private val alertCooldownMs: Long = 30_000
) {

    enum class Type { SPAM, SPOOFING, FLOOD }

    data class Alert(val type: Type, val detail: String)

    private data class Observation(val address: String, val signature: String, val ts: Long)

    private val observations = ArrayDeque<Observation>()
    private val lastAlertAt = HashMap<Type, Long>()
    private var lastEval = 0L

    fun onObservation(address: String, signature: String, now: Long): List<Alert> {
        observations.addLast(Observation(address, signature, now))
        while (observations.isNotEmpty() && now - observations.first().ts > windowMs) {
            observations.removeFirst()
        }
        while (observations.size > 3000) {
            observations.removeFirst()
        }
        if (now - lastEval < 300) return emptyList()
        lastEval = now

        val alerts = ArrayList<Alert>(3)
        val byAddress = observations.groupBy { it.address }
        if (byAddress.size >= spamThreshold) {
            alerts += Alert(Type.SPAM, "адресов за минуту: ${byAddress.size}")
        }

        val bySignature = observations.groupBy { it.signature }
        bySignature.entries.firstOrNull { (_, list) ->
            list.map { it.address }.distinct().size >= spoofThreshold
        }?.let { (signature, list) ->
            alerts += Alert(
                Type.SPOOFING,
                "payload ${signature.take(18)} с ${list.map { it.address }.distinct().size} адресов"
            )
        }

        val recent = observations.filter { now - it.ts <= 10_000 }.groupBy { it.address }
        recent.entries.firstOrNull { it.value.size >= floodThreshold }?.let { (address, list) ->
            alerts += Alert(Type.FLOOD, "адрес $address: ${list.size} пакетов за 10 с")
        }

        return alerts.filter { alert ->
            val last = lastAlertAt[alert.type]
            if (last != null && now - last < alertCooldownMs) {
                false
            } else {
                lastAlertAt[alert.type] = now
                true
            }
        }
    }

    fun reset() {
        observations.clear()
        lastAlertAt.clear()
        lastEval = 0L
    }
}
