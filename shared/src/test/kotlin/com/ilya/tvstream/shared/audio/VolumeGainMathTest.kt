package com.ilya.tvstream.shared.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VolumeGainMathTest {

    @Test
    fun percentToScalarGainFollowsLogarithmicCurveAndMute() {
        assertEquals(0f, VolumeGainMath.percentToScalarGain(0, muted = false), 0.0001f)
        assertEquals(0f, VolumeGainMath.percentToScalarGain(75, muted = true), 0.0001f)
        assertEquals(1f, VolumeGainMath.percentToScalarGain(100, muted = false), 0.0001f)

        val mid = VolumeGainMath.percentToScalarGain(50, muted = false)
        assertTrue("Expected log gain around -24dB (~0.063), got $mid", mid in 0.04f..0.10f)

        val g25 = VolumeGainMath.percentToScalarGain(25, muted = false)
        val g75 = VolumeGainMath.percentToScalarGain(75, muted = false)
        assertTrue("Monotonic log curve violated: $g25 < $mid < $g75", g25 < mid && mid < g75)
        assertEquals(0f, VolumeGainMath.percentToScalarGain(-10, muted = false), 0.0001f)
        assertEquals(1f, VolumeGainMath.percentToScalarGain(150, muted = false), 0.0001f)
    }

    @Test
    fun systemIndexMappingRoundTrips() {
        assertEquals(0, VolumeGainMath.percentToSystemIndex(0, minIndex = 0, maxIndex = 15, muted = false))
        assertEquals(0, VolumeGainMath.percentToSystemIndex(80, minIndex = 0, maxIndex = 15, muted = true))
        assertEquals(15, VolumeGainMath.percentToSystemIndex(100, minIndex = 0, maxIndex = 15, muted = false))
        assertEquals(8, VolumeGainMath.percentToSystemIndex(53, minIndex = 0, maxIndex = 15, muted = false))
        assertEquals(2, VolumeGainMath.percentToSystemIndex(0, minIndex = 2, maxIndex = 10, muted = false))
        assertEquals(10, VolumeGainMath.percentToSystemIndex(100, minIndex = 2, maxIndex = 10, muted = false))

        assertEquals(0, VolumeGainMath.systemIndexToPercent(0, minIndex = 0, maxIndex = 15))
        assertEquals(100, VolumeGainMath.systemIndexToPercent(15, minIndex = 0, maxIndex = 15))
        assertEquals(53, VolumeGainMath.systemIndexToPercent(8, minIndex = 0, maxIndex = 15))
    }
}
