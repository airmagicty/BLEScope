package com.athanas.blescope.ble

import org.junit.Assert.assertTrue
import org.junit.Test

class GattStatusTest {

    @Test
    fun successIsHumanReadable() {
        assertTrue(GattStatus.describe(0).contains("успех"))
    }

    @Test
    fun error133ExplainsDisconnect() {
        val text = GattStatus.describe(133)
        assertTrue(text.contains("133"))
        assertTrue(text.contains("разорвало связь"))
    }
}
