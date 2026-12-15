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

        assertEquals(0f, CoverAccentMath.hueDistanceDeg(15f, 15f), 0.01f)
        assertEquals(20f, CoverAccentMath.hueDistanceDeg(350f, 10f), 0.01f)
        assertEquals(180f, CoverAccentMath.hueDistanceDeg(20f, 200f), 0.01f)
        assertEquals(135f, CoverAccentMath.hueDistanceDeg(330f, 195f), 0.01f)

        // Rejects washed-out pale off-white/cream (high HSL S near L=0.92, tiny HSV saturation) and same-hue shades
        assertFalse(CoverAccentMath.isEligibleContrastingAmbient(floatArrayOf(40f, 0.24f, 0.93f), hsvSaturation = 0.04f, accentHue = 330f))
        assertFalse(CoverAccentMath.isEligibleContrastingAmbient(floatArrayOf(354f, 0.70f, 0.26f), hsvSaturation = 0.82f, accentHue = 358f))
        // Rejects near-black shadow tint (#0E1A0E -> rgb(14,26,14), L=0.078, S_hsl=0.30, hsvSat=0.46, chroma=0.047)
        assertFalse(CoverAccentMath.isEligibleContrastingAmbient(floatArrayOf(120f, 0.30f, 0.078f), hsvSaturation = 0.46f, accentHue = 350f))
        // Accepts genuine dark navy (#141C2A -> rgb(20,28,42), L=0.122, S_hsl=0.355, hsvSat=0.524, chroma=0.086) and slate blue
        assertTrue(CoverAccentMath.isEligibleContrastingAmbient(floatArrayOf(218f, 0.355f, 0.122f), hsvSaturation = 0.524f, accentHue = 350f))
        assertTrue(CoverAccentMath.isEligibleContrastingAmbient(floatArrayOf(200f, 0.31f, 0.38f), hsvSaturation = 0.47f, accentHue = 358f))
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
