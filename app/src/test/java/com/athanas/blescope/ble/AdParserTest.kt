package com.athanas.blescope.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdParserTest {

    @Test
    fun parsesFlagsAndCompleteName() {
        val raw = byteArrayOf(
            0x02, 0x01, 0x06,
            0x09, 0x09, 'B'.code.toByte(), 'L'.code.toByte(), 'E'.code.toByte(),
            'S'.code.toByte(), 'c'.code.toByte(), 'o'.code.toByte(), 'p'.code.toByte(),
            'e'.code.toByte()
        )
        val entries = AdParser.parse(raw)
        assertEquals(2, entries.size)
        assertTrue(entries[0].decoded.contains("LE general discoverable"))
        assertTrue(entries[0].decoded.contains("BR/EDR not supported"))
        assertEquals("BLEScope", entries[1].decoded)
    }

    @Test
    fun decodesBatteryServiceUuid() {
        val entries = AdParser.parse(byteArrayOf(0x03, 0x03, 0x0F, 0x18))
        assertEquals(1, entries.size)
        assertTrue(entries[0].decoded.contains("0x180F"))
        assertTrue(entries[0].decoded.contains("Battery"))
    }

    @Test
    fun decodesIBeaconManufacturerData() {
        val uuid = byteArrayOf(
            0xE2.toByte(), 0xC5.toByte(), 0x6D, 0xB5.toByte(), 0xDF.toByte(), 0xFB.toByte(),
            0x48, 0xD2.toByte(), 0xB0.toByte(), 0x60, 0xD0.toByte(), 0xF5.toByte(),
            0xA7.toByte(), 0x10, 0x96.toByte(), 0xE0.toByte()
        )
        val raw = ArrayList<Byte>()
        raw.add(0x1A)
        raw.add(0xFF.toByte())
        raw.add(0x4C)
        raw.add(0x00)
        raw.add(0x02)
        raw.add(0x15)
        uuid.forEach { raw.add(it) }
        raw.add(0x00)
        raw.add(0x01)
        raw.add(0x00)
        raw.add(0x02)
        raw.add(0xC5.toByte())

        val entries = AdParser.parse(raw.toByteArray())
        assertEquals(1, entries.size)
        val decoded = entries[0].decoded
        assertTrue(decoded, decoded.contains("iBeacon"))
        assertTrue(decoded, decoded.contains("major=1"))
        assertTrue(decoded, decoded.contains("minor=2"))
        assertTrue(decoded, decoded.contains("tx=-59dBm"))
        assertTrue(decoded, decoded.contains("E2C56DB5-DFFB-48D2-B060-D0F5A71096E0"))
    }

    @Test
    fun ignoresTruncatedTail() {
        val entries = AdParser.parse(byteArrayOf(0x02, 0x01, 0x06, 0x09, 0x09, 0x41))
        assertEquals(1, entries.size)
    }

    @Test
    fun hexRoundTrip() {
        val value = byteArrayOf(0x00, 0x0F, 0x7F, 0xFF.toByte())
        assertEquals("00 0F 7F FF", Hex.format(value))
        assertNotNull(Hex.parse("000f7fff"))
        assertNotNull(Hex.parse("00 0F 7F FF"))
        assertTrue(Hex.parse("0 1 2") == null || Hex.parse("0 1 2")!!.isNotEmpty())
    }

    @Test
    fun extractsServiceUuidsForProfile() {
        val entries = AdParser.parse(byteArrayOf(0x03, 0x03, 0x0F, 0x18))
        assertEquals(listOf("180F"), AdParser.serviceUuids(entries))
    }

    @Test
    fun decodesFastPairServiceData() {
        val payload = byteArrayOf(
            0x00, 0x40, 0x88.toByte(), 0x20, 0x88.toByte(), 0x18, 0x11, 0xA9.toByte()
        )
        val raw = ByteArray(12)
        raw[0] = 0x0B
        raw[1] = 0x16
        raw[2] = 0x2C
        raw[3] = 0xFE.toByte()
        payload.copyInto(raw, 4)
        val entries = AdParser.parse(raw)
        assertEquals(0x004088, AdParser.fastPairModel(entries))
        val data = AdParser.serviceData(entries)
        assertEquals(1, data.size)
        assertEquals("FE2C", data[0].uuid)
        assertEquals("00 40 88 20 88 18 11 A9", data[0].dataHex)
        assertTrue(entries[0].decoded.contains("Fast Pair"))
    }

    @Test
    fun extractsCompanyIdForProfile() {
        val raw = byteArrayOf(0x06, 0xFF.toByte(), 0x2D, 0x01, 0x04, 0x00, 0x01)
        assertEquals(0x012D, AdParser.companyId(AdParser.parse(raw)))
    }

    @Test
    fun stripsControlCharactersFromName() {
        val raw = byteArrayOf(
            0x0B, 0x09, 'A'.code.toByte(), 0x00, 'B'.code.toByte(), 0x20, 0x00,
            0x00, 0x00, 0x00, 0x00, 0x00
        )
        val entries = AdParser.parse(raw)
        assertEquals("AB", entries[0].decoded)
    }
}
