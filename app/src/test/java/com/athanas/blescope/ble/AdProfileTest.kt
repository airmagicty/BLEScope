package com.athanas.blescope.ble

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdProfileTest {

    @Test
    fun validWithManufacturerData() {
        assertTrue(AdProfile("a", "n", "4C 00 07 19", emptyList()).isValid())
    }

    @Test
    fun invalidWhenManufacturerTooShort() {
        assertFalse(AdProfile("b", "n", "4C 00", emptyList()).isValid())
    }

    @Test
    fun validWithServiceUuidOnly() {
        assertTrue(AdProfile("c", "n", null, listOf("180F")).isValid())
    }

    @Test
    fun parsesManufacturerHex() {
        val profile = AdProfile("d", "n", "4C 00 02 15", emptyList())
        assertTrue(profile.manufacturer?.size == 4)
    }
}
