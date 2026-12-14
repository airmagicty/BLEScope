package com.athanas.blescope.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceKindTest {

    private fun kind(name: String, companyId: Int? = null, classOfDevice: Int? = null, appearance: Int? = null) =
        Knowledge.deviceKind(name, null, emptyList(), companyId, classOfDevice, appearance)

    @Test
    fun jblTuneIsHeadphonesButFlipAndChargeAreSpeakers() {
        assertEquals(Knowledge.DeviceKind.HEADPHONES, kind("JBL Tune 770NC-LE"))
        assertEquals(Knowledge.DeviceKind.SPEAKER, kind("JBL Flip 6"))
        assertEquals(Knowledge.DeviceKind.SPEAKER, kind("JBL Charge 5"))
        assertEquals(Knowledge.DeviceKind.SPEAKER, kind("JBL Go 3"))
        assertEquals(Knowledge.DeviceKind.SPEAKER, kind("JBL PartyBox 310"))
    }

    @Test
    fun knownHeadphonesAndSpeakers() {
        assertEquals(Knowledge.DeviceKind.HEADPHONES, kind("EDIFIER W820NB Plus"))
        assertEquals(Knowledge.DeviceKind.HEADPHONES, kind("Sony WH-1000XM4"))
        assertEquals(Knowledge.DeviceKind.SPEAKER, kind("Sony SRS-XB13"))
        assertEquals(Knowledge.DeviceKind.SPEAKER, kind("Marshall Emberton"))
        assertEquals(Knowledge.DeviceKind.HEADPHONES, kind("Marshall Major IV"))
        assertEquals(Knowledge.DeviceKind.HEADPHONES, kind("Bose QuietComfort Ultra"))
        assertEquals(Knowledge.DeviceKind.SPEAKER, kind("Bose SoundLink Flex"))
    }

    @Test
    fun hidDevices() {
        assertEquals(Knowledge.DeviceKind.HID, kind("Keychron K2"))
        assertEquals(Knowledge.DeviceKind.HID, kind("Logitech MX Master 3"))
        assertEquals(Knowledge.DeviceKind.HID, kind("Razer Basilisk"))
        assertEquals(Knowledge.DeviceKind.HID, kind("Xbox Wireless Controller"))
        assertEquals(Knowledge.DeviceKind.HID, kind("Unknown", appearance = 0x03C0))
    }

    @Test
    fun computersAndWindows() {
        assertEquals(Knowledge.DeviceKind.COMPUTER, kind("DESKTOP-ABC123"))
        assertTrue(Knowledge.isWindows(null, "DESKTOP-ABC123"))
        assertTrue(Knowledge.isWindows(0x0006, "Unknown"))
        assertEquals(Knowledge.DeviceKind.COMPUTER, kind("LAPTOP-7F2Q"))
        assertEquals(Knowledge.DeviceKind.COMPUTER, kind("MacBook Pro"))
        assertTrue(Knowledge.isApple(0x004C, "Unknown"))
        assertTrue(Knowledge.isApple(null, "MacBook Pro"))
        assertFalse(Knowledge.isApple(null, "JBL Flip 6"))
        assertEquals(Knowledge.DeviceKind.COMPUTER, kind("Unknown", classOfDevice = 0x0100))
    }

    @Test
    fun appleDevicesAndPhones() {
        assertEquals(Knowledge.DeviceKind.HEADPHONES, kind("AirPods Pro"))
        assertTrue(Knowledge.isApple(0x004C, null))
        assertEquals(Knowledge.DeviceKind.PHONE, kind("iPhone 15"))
        assertEquals(Knowledge.DeviceKind.PHONE, kind("Galaxy S24"))
        assertEquals(Knowledge.DeviceKind.WATCH, kind("Galaxy Watch6"))
        assertEquals(Knowledge.DeviceKind.WATCH, kind("Mi Band 8"))
        assertEquals(Knowledge.DeviceKind.TRACKER, kind("AirTag"))
        assertEquals(Knowledge.DeviceKind.PHONE, kind("Unknown", classOfDevice = 0x0200))
    }

    @Test
    fun classicAudioClassFallback() {
        // Generic name, Audio/Video major class, Headphones minor (0x18).
        assertEquals(Knowledge.DeviceKind.HEADPHONES, kind("Unknown", classOfDevice = 0x240418))
        // Loudspeaker minor (0x14).
        assertEquals(Knowledge.DeviceKind.SPEAKER, kind("Unknown", classOfDevice = 0x240414))
        // Peripheral major class.
        assertEquals(Knowledge.DeviceKind.HID, kind("Unknown", classOfDevice = 0x0500))
    }

    @Test
    fun unknownStaysOther() {
        assertEquals(Knowledge.DeviceKind.OTHER, kind("BT-1234"))
    }
}
