package com.athanas.blescope.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DistanceTest {

    @Test
    fun oneMeterAtReferenceRssi() {
        assertEquals(1.0, Distance.meters(-59), 0.01)
    }

    @Test
    fun distanceGrowsTenTimesPerTwentyDb() {
        assertEquals(3.16, Distance.meters(-69), 0.05)
        assertEquals(10.0, Distance.meters(-79), 0.15)
    }

    @Test
    fun labelsAndZones() {
        assertEquals("≈2.0 м", Distance.label(2.0))
        assertEquals("рядом", Distance.zone(1.0))
        assertEquals("близко", Distance.zone(3.0))
        assertEquals("средне", Distance.zone(8.0))
        assertEquals("далеко", Distance.zone(20.0))
    }

    @Test
    fun veryWeakSignalIsClamped() {
        assertTrue(Distance.meters(-140) <= 100.0)
    }
}
