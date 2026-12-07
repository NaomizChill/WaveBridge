package com.ilya.tvstream.receiver

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import com.ilya.tvstream.receiver.service.TvReceiverUiState
import com.ilya.tvstream.receiver.ui.TvExpressivePalette
import com.ilya.tvstream.receiver.ui.TvPlaybackFormatter
import com.ilya.tvstream.receiver.ui.TvThemeExtractor
import com.ilya.tvstream.shared.protocol.MediaKind
import com.ilya.tvstream.shared.ui.CoverAccentMath
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TvThemeAndFormatterTest {

    @Test
    fun interpolatesPositionWhenPlayingAndFreezesWhenPaused() {
        val playing = TvPlaybackFormatter.interpolatedPositionMs(
            positionMs = 30_000L,
            durationMs = 120_000L,
            playbackSpeed = 1.0f,
            isPlaying = true,
            elapsedDeltaMs = 4_500L
        )
        assertEquals(34_500L, playing)

        val clamped = TvPlaybackFormatter.interpolatedPositionMs(
            positionMs = 118_000L,
            durationMs = 120_000L,
            playbackSpeed = 1.0f,
            isPlaying = true,
            elapsedDeltaMs = 10_000L
        )
        assertEquals(120_000L, clamped)

        val paused = TvPlaybackFormatter.interpolatedPositionMs(
            positionMs = 30_000L,
            durationMs = 120_000L,
            playbackSpeed = 1.0f,
            isPlaying = false,
            elapsedDeltaMs = 5_000L
        )
        assertEquals(30_000L, paused)
    }

    @Test
    fun formatsMinutesAndHoursTimestampsAndCoverAspectRatio() {
        assertEquals("02:14", TvPlaybackFormatter.formatTimestampMs(134_000L))
        assertEquals("1:05:09", TvPlaybackFormatter.formatTimestampMs(3_909_000L))
        assertEquals("00:00", TvPlaybackFormatter.formatTimestampMs(-500L))

        assertEquals(16f / 9f, TvPlaybackFormatter.coverAspectRatio(MediaKind.VIDEO), 0.01f)
        assertEquals(1f, TvPlaybackFormatter.coverAspectRatio(MediaKind.MUSIC), 0.01f)
        assertEquals(1f, TvPlaybackFormatter.coverAspectRatio(MediaKind.PODCAST), 0.01f)
    }

    @Test
    fun snapsTimelineImmediatelyOnTrackChangeOrBackwardJump() {
        assertTrue(
            TvPlaybackFormatter.shouldSnapTimeline(
                previousTrackKey = "Song A|Artist|pkg",
                currentTrackKey = "Song B|Artist|pkg",
                displayedProgress = 0.25f,
                targetProgress = 0.30f
            )
        )
        assertTrue(
            TvPlaybackFormatter.shouldSnapTimeline(
                previousTrackKey = "Song A|Artist|pkg",
                currentTrackKey = "Song A|Artist|pkg",
                displayedProgress = 0.45f,
                targetProgress = 0.0f
            )
        )
        assertFalse(
            TvPlaybackFormatter.shouldSnapTimeline(
                previousTrackKey = "Song A|Artist|pkg",
                currentTrackKey = "Song A|Artist|pkg",
                displayedProgress = 0.45f,
                targetProgress = 0.455f
            )
        )
        assertTrue(
            TvPlaybackFormatter.shouldSnapTimeline(
                previousTrackKey = "Song A|Artist|pkg",
                currentTrackKey = "Song A|Artist|pkg",
                displayedProgress = 0.10f,
                targetProgress = 0.60f
            )
        )
    }

    @Test
    fun rebasesIncomingPhoneTimestampOntoTvElapsedClock() {
        val phonePayload = com.ilya.tvstream.shared.protocol.NowPlayingPayload(
            title = "Track",
            artist = "Artist",
            updatedAtRealtimeMs = 9_999_999L
        )
        val rebased = com.ilya.tvstream.receiver.service.TvNowPlayingRebaser.rebaseToTvClock(phonePayload, tvElapsedNowMs = 42_000L)
        assertEquals(42_000L, rebased.updatedAtRealtimeMs)
    }

    @Test
    fun extractsPaletteFromValidBitmapAndHandlesNullCorruptOrBrightArt() = runBlocking {
        val (nullBmp, nullPal) = TvThemeExtractor.extractPaletteAndBitmap(null)
        assertNull(nullBmp)
        assertEquals(TvExpressivePalette.Default, nullPal)

        val (emptyBmp, emptyPal) = TvThemeExtractor.extractPaletteAndBitmap(ByteArray(0))
        assertNull(emptyBmp)
        assertEquals(TvExpressivePalette.Default, emptyPal)

        val (corruptBmp, corruptPal) = TvThemeExtractor.extractPaletteAndBitmap(byteArrayOf(1, 2, 3)) { null }
        assertNull(corruptBmp)
        assertEquals(TvExpressivePalette.Default, corruptPal)

        val (throwingBmp, throwingPal) = TvThemeExtractor.extractPaletteAndBitmap(byteArrayOf(1, 2, 3)) {
            error("corrupt decoder")
        }
        assertNull(throwingBmp)
        assertEquals(TvExpressivePalette.Default, throwingPal)

        val bright = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        Canvas(bright).drawColor(AndroidColor.rgb(255, 240, 120))
        val baos = ByteArrayOutputStream()
        bright.compress(Bitmap.CompressFormat.PNG, 100, baos)
        val (validBmp, validPal) = TvThemeExtractor.extractPaletteAndBitmap(baos.toByteArray())
        assertNotNull(validBmp)
        assertNotNull(validPal.accent)

        val dark = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        Canvas(dark).drawColor(AndroidColor.rgb(20, 28, 70))
        val darkBaos = ByteArrayOutputStream()
        dark.compress(Bitmap.CompressFormat.PNG, 100, darkBaos)
        val (darkBmp, darkPal) = TvThemeExtractor.extractPaletteAndBitmap(darkBaos.toByteArray())
        assertNotNull(darkBmp)
        assertNotNull(darkPal.onAccent)

        // Structural ByteArray equality check for TvReceiverUiState
        val s1 = TvReceiverUiState(artworkBytes = byteArrayOf(1, 2, 3))
        val s2 = TvReceiverUiState(artworkBytes = byteArrayOf(1, 2, 3))
        val s3 = TvReceiverUiState(artworkBytes = byteArrayOf(9, 8, 7))
        assertEquals(s1, s2)
        assertEquals(s1.hashCode(), s2.hashCode())
        org.junit.Assert.assertNotEquals(s1, s3)
    }

    private fun encodeTestBitmap(width: Int = 64, height: Int = 64, draw: (Bitmap) -> Unit): ByteArray {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        draw(bmp)
        return ByteArrayOutputStream().use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        }
    }

    private fun assertNormalizedDarkUiPalette(palette: TvExpressivePalette) {
        val accentHsl = FloatArray(3)
        ColorUtils.colorToHSL(palette.accent.toArgb(), accentHsl)
        assertTrue("Expected normalized saturation 0.45..0.72 but was ${accentHsl[1]}",
            accentHsl[1] in (CoverAccentMath.MIN_NORM_ACCENT_SATURATION - 0.02f)..(CoverAccentMath.MAX_NORM_ACCENT_SATURATION + 0.02f))
        assertTrue("Expected normalized lightness 0.62..0.74 but was ${accentHsl[2]}",
            accentHsl[2] in (CoverAccentMath.MIN_NORM_ACCENT_LIGHTNESS - 0.02f)..(CoverAccentMath.MAX_NORM_ACCENT_LIGHTNESS + 0.02f))

        val glowHsl = FloatArray(3)
        ColorUtils.colorToHSL(palette.glowPrimary.toArgb(), glowHsl)
        assertTrue("Expected deep ambient glow L <= 0.22 but was ${glowHsl[2]}",
            glowHsl[2] <= CoverAccentMath.MAX_AMBIENT_LIGHTNESS + 0.01f)

        val contrast = ColorUtils.calculateContrast(palette.onAccent.toArgb(), palette.accent.toArgb())
        assertTrue("Expected accessible contrast >= 4.5 but was $contrast", contrast >= 4.5)
    }

    @Test
    fun extractsVibrantRedOverPaleLightMutedBeigeInMixedCover() = runBlocking {
        // 65% pale beige/cream (LightMuted candidate), 20% dark charcoal, 15% vivid crimson subject
        val bytes = encodeTestBitmap { bmp ->
            for (y in 0 until bmp.height) {
                for (x in 0 until bmp.width) {
                    val color = when {
                        y < 10 -> AndroidColor.rgb(220, 32, 64)   // ~15.6% vivid crimson
                        y > 50 -> AndroidColor.rgb(24, 24, 28)    // ~20% dark neutral
                        else -> AndroidColor.rgb(212, 204, 192)   // ~64% pale beige (low sat)
                    }
                    bmp.setPixel(x, y, color)
                }
            }
        }
        val (_, palette) = TvThemeExtractor.extractPaletteAndBitmap(bytes)
        assertNormalizedDarkUiPalette(palette)
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(palette.accent.toArgb(), hsl)
        // Hue should come from the crimson accent (~345..360 or 0..15 deg), not warm beige (~36 deg olive)
        assertTrue("Expected red-family hue but got ${hsl[0]}", hsl[0] >= 330f || hsl[0] <= 20f)
    }

    @Test
    fun normalizesPastelCoverIntoBalancedCorridorWithDeepAmbient() = runBlocking {
        // Pastel teal-mint + soft lavender
        val bytes = encodeTestBitmap { bmp ->
            for (y in 0 until bmp.height) {
                for (x in 0 until bmp.width) {
                    val color = if (y < 32) AndroidColor.rgb(165, 228, 210) else AndroidColor.rgb(198, 182, 232)
                    bmp.setPixel(x, y, color)
                }
            }
        }
        val (_, palette) = TvThemeExtractor.extractPaletteAndBitmap(bytes)
        assertNormalizedDarkUiPalette(palette)
    }

    @Test
    fun returnsPureDefaultForMonochromeOrDullCoverEvenWithTinyChromaticDot() = runBlocking {
        // Pure monochrome grayscale cover + tiny <1% chromatic pixel noise
        val bytes = encodeTestBitmap { bmp ->
            for (y in 0 until bmp.height) {
                for (x in 0 until bmp.width) {
                    val g = (30 + (x * 180) / bmp.width).coerceIn(0, 255)
                    bmp.setPixel(x, y, AndroidColor.rgb(g, g, g))
                }
            }
            // < 1% (16 out of 4096 pixels) neon green corner speckle
            for (y in 0 until 4) {
                for (x in 0 until 4) {
                    bmp.setPixel(x, y, AndroidColor.rgb(0, 255, 80))
                }
            }
        }
        val (_, monoPalette) = TvThemeExtractor.extractPaletteAndBitmap(bytes)
        assertEquals(TvExpressivePalette.Default, monoPalette)

        // Dull desaturated taupe/brownish gray (HSL S < 0.22)
        val dullBytes = encodeTestBitmap { bmp ->
            for (y in 0 until bmp.height) {
                for (x in 0 until bmp.width) {
                    bmp.setPixel(x, y, AndroidColor.rgb(138, 128, 120))
                }
            }
        }
        val (_, dullPalette) = TvThemeExtractor.extractPaletteAndBitmap(dullBytes)
        assertEquals(TvExpressivePalette.Default, dullPalette)
    }

    @Test
    fun liftsVeryDarkMoodyCoverAccentWhileKeepingBackgroundDeepAndContrastHigh() = runBlocking {
        // Very dark burgundy + deep midnight blue
        val bytes = encodeTestBitmap { bmp ->
            for (y in 0 until bmp.height) {
                for (x in 0 until bmp.width) {
                    val color = if (x < 40) AndroidColor.rgb(62, 14, 24) else AndroidColor.rgb(18, 26, 68)
                    bmp.setPixel(x, y, color)
                }
            }
        }
        val (_, darkMoody) = TvThemeExtractor.extractPaletteAndBitmap(bytes)
        assertNormalizedDarkUiPalette(darkMoody)
    }

    @Test
    fun verticalAmplitudeMatrixScalesWaveAroundCenterYWithoutStrokeDistortion() {
        val cy = 14f
        val ampFrac = 0.5f
        val matrix = androidx.compose.ui.graphics.Matrix()
        matrix.values[androidx.compose.ui.graphics.Matrix.ScaleY] = ampFrac
        matrix.values[androidx.compose.ui.graphics.Matrix.TranslateY] = cy * (1f - ampFrac)

        val crest = matrix.map(androidx.compose.ui.geometry.Offset(10f, cy + 4f))
        val trough = matrix.map(androidx.compose.ui.geometry.Offset(10f, cy - 4f))
        val mid = matrix.map(androidx.compose.ui.geometry.Offset(10f, cy))
        assertEquals(10f, crest.x, 0.01f)
        assertEquals(cy + 2f, crest.y, 0.01f)
        assertEquals(cy - 2f, trough.y, 0.01f)
        assertEquals(cy, mid.y, 0.01f)
    }

    @Test
    fun expressiveWavyBarDefaultsFitComfortablyInsideNormalAndFocusedThumb() {
        val normalFits = com.ilya.tvstream.shared.ui.WaveProgressMath.doesWaveFitInsideThumb(
            amplitudeDp = com.ilya.tvstream.receiver.ui.TvWavyProgressDefaults.Amplitude.value,
            strokeWidthDp = com.ilya.tvstream.receiver.ui.TvWavyProgressDefaults.StrokeWidth.value,
            thumbRadiusDp = com.ilya.tvstream.receiver.ui.TvWavyProgressDefaults.ThumbNormal.value
        )
        val focusedFits = com.ilya.tvstream.shared.ui.WaveProgressMath.doesWaveFitInsideThumb(
            amplitudeDp = com.ilya.tvstream.receiver.ui.TvWavyProgressDefaults.Amplitude.value,
            strokeWidthDp = com.ilya.tvstream.receiver.ui.TvWavyProgressDefaults.StrokeWidth.value,
            thumbRadiusDp = com.ilya.tvstream.receiver.ui.TvWavyProgressDefaults.ThumbFocused.value
        )
        assertTrue(normalFits)
        assertTrue(focusedFits)
        assertEquals(7f, com.ilya.tvstream.receiver.ui.TvWavyProgressDefaults.ThumbNormal.value, 0.001f)
        assertEquals(9f, com.ilya.tvstream.receiver.ui.TvWavyProgressDefaults.ThumbFocused.value, 0.001f)
        assertEquals(3f, com.ilya.tvstream.receiver.ui.TvWavyProgressDefaults.Amplitude.value, 0.001f)
        assertEquals(4f, com.ilya.tvstream.receiver.ui.TvWavyProgressDefaults.StrokeWidth.value, 0.001f)
    }

    @Test
    fun downsamplesOversizedArtworkToUiBoundsBeforePaletteExtraction() = runBlocking {
        val hugeBytes = encodeTestBitmap(width = 1600, height = 1200) { bmp ->
            bmp.eraseColor(AndroidColor.rgb(220, 48, 84))
        }
        val (scaledBitmap, palette) = TvThemeExtractor.extractPaletteAndBitmap(hugeBytes)
        assertNotNull(scaledBitmap)
        assertTrue("Expected downscaled width <= 512, was ${scaledBitmap!!.width}", scaledBitmap.width <= 512)
        assertTrue("Expected downscaled height <= 512, was ${scaledBitmap.height}", scaledBitmap.height <= 512)
        assertNormalizedDarkUiPalette(palette)

        // Custom decoder returning oversized 1024x768 bitmap must also be clamped <= 512px
        val customBmp = Bitmap.createBitmap(1024, 768, Bitmap.Config.ARGB_8888).apply {
            eraseColor(AndroidColor.rgb(42, 148, 220))
        }
        val (customScaled, customPalette) = TvThemeExtractor.extractPaletteAndBitmap(byteArrayOf(1, 2, 3)) {
            customBmp
        }
        assertNotNull(customScaled)
        assertEquals(512, customScaled!!.width)
        assertEquals(384, customScaled.height)
        assertNotNull(customPalette.accent)
    }
}
