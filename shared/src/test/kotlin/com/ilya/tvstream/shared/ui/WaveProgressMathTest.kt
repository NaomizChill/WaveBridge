package com.ilya.tvstream.shared.ui

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WaveProgressMathTest {

    @Test
    fun shouldAnimateWaveOnlyWhenActivelyPlayingKnownDurationOutsideAmbient() {
        assertTrue(WaveProgressMath.shouldAnimateWave(isPlaying = true, durationMs = 120_000L, isAmbient = false))
        assertFalse(WaveProgressMath.shouldAnimateWave(isPlaying = false, durationMs = 120_000L, isAmbient = false))
        assertFalse(WaveProgressMath.shouldAnimateWave(isPlaying = true, durationMs = 0L, isAmbient = false))
        assertFalse(WaveProgressMath.shouldAnimateWave(isPlaying = true, durationMs = -1L, isAmbient = false))
        assertFalse(WaveProgressMath.shouldAnimateWave(isPlaying = true, durationMs = 120_000L, isAmbient = true))
    }

    @Test
    fun phaseShiftWrapsAcrossMultiplePeriods() {
        val wavelength = 40f
        assertEquals(0f, WaveProgressMath.phaseShiftPx(0f, wavelength), 0.01f)
        assertEquals(10f, WaveProgressMath.phaseShiftPx(WaveProgressMath.TWO_PI * 0.25f, wavelength), 0.01f)
        assertEquals(10f, WaveProgressMath.phaseShiftPx(WaveProgressMath.TWO_PI * 2.25f, wavelength), 0.01f)
        assertEquals(30f, WaveProgressMath.phaseShiftPx(-WaveProgressMath.TWO_PI * 0.25f, wavelength), 0.01f)
    }

    @Test
    fun periodicWavePointsCoverWidthPlusWavelengthWithStrictPeriodicity() {
        val width = 200f
        val wavelength = 40f
        val amplitude = 6f
        val centerY = 20f
        val xs = mutableListOf<Float>()
        val ys = mutableListOf<Float>()

        WaveProgressMath.forEachPeriodicWavePoint(
            widthPx = width,
            wavelengthPx = wavelength,
            amplitudePx = amplitude,
            centerY = centerY,
            samplesPerWave = 16
        ) { x, y, _ ->
            xs += x
            ys += y
        }

        assertTrue("Start point should begin slightly before x=0 to avoid open cap artifacts", xs.first() < 0f)
        assertTrue("End point must cover width + wavelength for full-phase shift", xs.last() >= width + wavelength)
        for (y in ys) {
            assertTrue("y=$y out of bounds [$centerY±$amplitude]", y in (centerY - amplitude - 0.01f)..(centerY + amplitude + 0.01f))
        }
        // Strict wavelength periodicity check between sample index i and i + samplesPerWave
        for (i in 0 until xs.size - 16) {
            assertEquals(wavelength, xs[i + 16] - xs[i], 0.01f)
            assertTrue(
                "Wave height not periodic at idx=$i: y=${ys[i]} vs ${ys[i + 16]}",
                abs(ys[i] - ys[i + 16]) < 0.02f
            )
        }
    }

    @Test
    fun seekStepAcceleratesAndClampsSafely() {
        val duration = 300_000L
        assertEquals(70_000L, WaveProgressMath.stepSeekPositionMs(60_000L, duration, direction = 1, consecutiveSteps = 1))
        assertEquals(80_000L, WaveProgressMath.stepSeekPositionMs(60_000L, duration, direction = 1, consecutiveSteps = 2))
        assertEquals(90_000L, WaveProgressMath.stepSeekPositionMs(60_000L, duration, direction = 1, consecutiveSteps = 3))
        assertEquals(50_000L, WaveProgressMath.stepSeekPositionMs(60_000L, duration, direction = -1, consecutiveSteps = 1))

        assertEquals(duration, WaveProgressMath.stepSeekPositionMs(295_000L, duration, direction = 1, consecutiveSteps = 1))
        assertEquals(0L, WaveProgressMath.stepSeekPositionMs(4_000L, duration, direction = -1, consecutiveSteps = 1))

        assertEquals(150_000L, WaveProgressMath.positionFromFraction(0.5f, duration))
        assertEquals(0L, WaveProgressMath.positionFromFraction(-0.2f, duration))
        assertEquals(duration, WaveProgressMath.positionFromFraction(1.4f, duration))
        assertEquals(0L, WaveProgressMath.positionFromFraction(0.5f, 0L))
    }

    @Test
    fun wavyBarGeometryBindsTrackToThumbBoundsWithZeroLeftHornNearStart() {
        val w = 400f
        val r = 18f

        val atStart = WaveProgressMath.computeWavyBarGeometry(widthPx = w, progress = 0f, thumbRadiusPx = r)
        assertEquals(18f, atStart.trackStartPx, 0.01f)
        assertEquals(382f, atStart.trackEndPx, 0.01f)
        assertEquals(18f, atStart.thumbCenterPx, 0.01f)
        assertEquals(18f, atStart.activeStartPx, 0.01f)
        assertEquals(18f, atStart.activeEndPx, 0.01f)
        assertEquals(0f, atStart.activeWidthPx, 0.01f)

        // ~00:02 of a 03:20 track: active wave remains strictly >= trackStartPx and inside opaque thumb footprint
        val nearStart = WaveProgressMath.computeWavyBarGeometry(widthPx = w, progress = 0.01f, thumbRadiusPx = r)
        assertTrue(nearStart.activeStartPx >= r - 0.01f)
        assertTrue(nearStart.activeEndPx <= nearStart.thumbCenterPx + 0.01f)
        assertTrue(nearStart.thumbCenterPx - r <= nearStart.activeStartPx)

        val mid = WaveProgressMath.computeWavyBarGeometry(widthPx = w, progress = 0.5f, thumbRadiusPx = r)
        assertEquals(200f, mid.thumbCenterPx, 0.01f)
        assertEquals(18f, mid.activeStartPx, 0.01f)
        assertEquals(200f, mid.activeEndPx, 0.01f)

        val atEnd = WaveProgressMath.computeWavyBarGeometry(widthPx = w, progress = 1.4f, thumbRadiusPx = r)
        assertEquals(382f, atEnd.thumbCenterPx, 0.01f)
        assertEquals(382f, atEnd.activeEndPx, 0.01f)

        val zeroWidth = WaveProgressMath.computeWavyBarGeometry(widthPx = 0f, progress = 0.5f, thumbRadiusPx = r)
        assertEquals(0f, zeroWidth.thumbCenterPx, 0.01f)
        assertEquals(0f, zeroWidth.activeWidthPx, 0.01f)
    }

    @Test
    fun touchFractionMapsThumbBoundsToZeroAndOneAndChecksWaveClearance() {
        val w = 400f
        val r = 18f
        assertEquals(0f, WaveProgressMath.touchFractionForX(0f, w, r), 0.001f)
        assertEquals(0f, WaveProgressMath.touchFractionForX(r, w, r), 0.001f)
        assertEquals(0.5f, WaveProgressMath.touchFractionForX(200f, w, r), 0.001f)
        assertEquals(1f, WaveProgressMath.touchFractionForX(w - r, w, r), 0.001f)
        assertEquals(1f, WaveProgressMath.touchFractionForX(w, w, r), 0.001f)
        assertEquals(0f, WaveProgressMath.touchFractionForX(50f, 0f, r), 0.001f)

        // TV normal & focused proportions and Phone proportions fit with clearance inside thumb radius
        assertTrue(WaveProgressMath.doesWaveFitInsideThumb(amplitudeDp = 3f, strokeWidthDp = 4f, thumbRadiusDp = 7f))
        assertTrue(WaveProgressMath.doesWaveFitInsideThumb(amplitudeDp = 3f, strokeWidthDp = 4f, thumbRadiusDp = 9f))
        assertTrue(WaveProgressMath.doesWaveFitInsideThumb(amplitudeDp = 2.5f, strokeWidthDp = 3.5f, thumbRadiusDp = 6f))
        // Old oversized proportions fail clearance check
        assertFalse(WaveProgressMath.doesWaveFitInsideThumb(amplitudeDp = 4f, strokeWidthDp = 4.5f, thumbRadiusDp = 6f))
    }

    @Test
    fun activeWaveAmplitudeScaleSuppressesStartHornAndRampsSmoothly() {
        val r = 18f
        val wavelength = 60f
        assertFalse(WaveProgressMath.shouldDrawActiveTrack(activeWidthPx = 0f, thumbRadiusPx = r))
        assertFalse(WaveProgressMath.shouldDrawActiveTrack(activeWidthPx = r, thumbRadiusPx = r))
        assertTrue(WaveProgressMath.shouldDrawActiveTrack(activeWidthPx = r + 2f, thumbRadiusPx = r))

        assertEquals(0f, WaveProgressMath.activeWaveAmplitudeScale(activeWidthPx = 0f, thumbRadiusPx = r, wavelengthPx = wavelength), 0.0001f)
        assertEquals(0f, WaveProgressMath.activeWaveAmplitudeScale(activeWidthPx = r, thumbRadiusPx = r, wavelengthPx = wavelength), 0.0001f)

        val slightEmergence = WaveProgressMath.activeWaveAmplitudeScale(activeWidthPx = r + 4f, thumbRadiusPx = r, wavelengthPx = wavelength)
        assertTrue("Expected near-flat emergence right past thumb radius, got $slightEmergence", slightEmergence in 0f..0.05f)

        val midRamp = WaveProgressMath.activeWaveAmplitudeScale(activeWidthPx = r + 35f, thumbRadiusPx = r, wavelengthPx = wavelength)
        assertTrue("Expected smooth intermediate ramp, got $midRamp", midRamp in 0.15f..0.85f)

        assertEquals(1f, WaveProgressMath.activeWaveAmplitudeScale(activeWidthPx = r + 100f, thumbRadiusPx = r, wavelengthPx = wavelength), 0.0001f)
    }

    @Test
    fun waveRenderHelpersResolveWidthTranslationAndAmplitudeScaleUniformly() {
        assertEquals(1, WaveProgressMath.extraWaveWidthPx(0f))
        assertEquals(41, WaveProgressMath.extraWaveWidthPx(40.2f))

        val held = FloatArray(1)
        assertEquals(
            0f,
            WaveProgressMath.resolveWaveTranslationXPx(0.01f, WaveProgressMath.TWO_PI * 0.25f, held, 40f),
            0.001f
        )
        assertEquals(0f, held[0], 0.001f)
        assertEquals(
            -10f,
            WaveProgressMath.resolveWaveTranslationXPx(1f, WaveProgressMath.TWO_PI * 0.25f, held, 40f),
            0.001f
        )
        assertEquals(WaveProgressMath.TWO_PI * 0.25f, held[0], 0.001f)
        // Null phase retains last held phase smoothly
        assertEquals(
            -10f,
            WaveProgressMath.resolveWaveTranslationXPx(0.5f, null, held, 40f),
            0.001f
        )

        assertEquals(0f, WaveProgressMath.resolveWaveRenderScale(200f, 0.5f, 10f, 40f, 0f, 1f), 0.001f)
        assertEquals(0f, WaveProgressMath.resolveWaveRenderScale(200f, 0.02f, 10f, 40f, 5f, 1f), 0.001f)
        assertEquals(1f, WaveProgressMath.resolveWaveRenderScale(400f, 0.8f, 10f, 40f, 5f, 1f), 0.001f)
        val damped = WaveProgressMath.resolveWaveRenderScale(400f, 0.8f, 10f, 40f, 5f, 0.5f)
        assertEquals(0.5f, damped, 0.001f)
    }
}
