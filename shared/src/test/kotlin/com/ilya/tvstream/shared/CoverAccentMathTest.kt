package com.ilya.tvstream.shared

import com.ilya.tvstream.shared.protocol.HeartbeatPayload
import com.ilya.tvstream.shared.protocol.ProtocolPayloadCodec
import com.ilya.tvstream.shared.ui.CoverAccentMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverAccentMathTest {
    @Test
    fun enforcesSaturationThresholdAndDarkUiNormalizationBounds() {
        assertFalse(CoverAccentMath.isEligibleAccentHsl(floatArrayOf(120f, 0.21f, 0.50f)))
        assertTrue(CoverAccentMath.isEligibleAccentHsl(floatArrayOf(120f, 0.22f, 0.50f)))
        assertFalse(CoverAccentMath.isEligibleAccentHsl(floatArrayOf(120f, 0.60f, 0.02f)))

        val washedPastel = floatArrayOf(30f, 0.24f, 0.88f)
        CoverAccentMath.normalizeAccentHsl(washedPastel)
        assertEquals(0.45f, washedPastel[1], 0.001f)
        assertEquals(0.74f, washedPastel[2], 0.001f)

        val neonDark = floatArrayOf(350f, 0.98f, 0.14f)
        CoverAccentMath.normalizeAccentHsl(neonDark)
        assertEquals(0.72f, neonDark[1], 0.001f)
        assertEquals(0.62f, neonDark[2], 0.001f)

        val ambient = floatArrayOf(210f, 0.90f, 0.80f)
        CoverAccentMath.normalizeAmbientPrimaryHsl(ambient)
        assertTrue(ambient[1] <= CoverAccentMath.MAX_AMBIENT_SATURATION + 0.001f)
        assertTrue(ambient[2] <= CoverAccentMath.MAX_AMBIENT_LIGHTNESS + 0.001f)
    }

    @Test
    fun heartbeatPayloadRoundTripsMeasuredRttMsWithBackwardCompatibleDefault() {
        val legacy = ProtocolPayloadCodec.decodeHeartbeat("""{"clientTimeMs":12345}""".encodeToByteArray())
        assertEquals(-1L, legacy.measuredRttMs)

        val encoded = ProtocolPayloadCodec.encodeHeartbeat(
            HeartbeatPayload(clientTimeMs = 12345L, transportName = "LAN TCP", measuredRttMs = 14L)
        )
        val decoded = ProtocolPayloadCodec.decodeHeartbeat(encoded)
        assertEquals(14L, decoded.measuredRttMs)
        assertEquals("LAN TCP", decoded.transportName)
    }
}
