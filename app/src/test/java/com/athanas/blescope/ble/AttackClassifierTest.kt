package com.athanas.blescope.ble

import org.junit.Assert.assertTrue
import org.junit.Test

class AttackClassifierTest {

    @Test
    fun detectsSpamByManyNewAddresses() {
        val classifier = AttackClassifier(spamThreshold = 5)
        val alerts = ArrayList<AttackClassifier.Alert>()
        repeat(6) { index ->
            alerts += classifier.onObservation("AA:0$index", "sig$index", 1000L + index * 400L)
        }
        assertTrue(alerts.any { it.type == AttackClassifier.Type.SPAM })
    }

    @Test
    fun detectsSpoofingBySharedPayload() {
        val classifier = AttackClassifier(spamThreshold = 100, spoofThreshold = 4)
        val alerts = ArrayList<AttackClassifier.Alert>()
        repeat(4) { index ->
            alerts += classifier.onObservation("BB:0$index", "SAME-PAYLOAD", 1000L + index * 400L)
        }
        assertTrue(alerts.any { it.type == AttackClassifier.Type.SPOOFING })
    }

    @Test
    fun detectsFloodByPacketRate() {
        val classifier = AttackClassifier(floodThreshold = 40)
        val alerts = ArrayList<AttackClassifier.Alert>()
        repeat(40) { index ->
            alerts += classifier.onObservation("CC:00", "one", 1000L + index * 100L)
        }
        assertTrue(alerts.any { it.type == AttackClassifier.Type.FLOOD })
    }

    @Test
    fun quietStreamProducesNoAlerts() {
        val classifier = AttackClassifier()
        val alerts = ArrayList<AttackClassifier.Alert>()
        repeat(5) { index ->
            alerts += classifier.onObservation("DD:0$index", "unique$index", 1000L + index * 300L)
        }
        assertTrue(alerts.isEmpty())
    }
}
