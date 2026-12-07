package com.ilya.tvstream.shared.audio

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpectrumAnalyzerTest {

    private fun monoToneAsStereo(freqHz: Double, frames: Int = 2048, amp: Double = 0.5): ShortArray {
        val out = ShortArray(frames * 2)
        for (i in 0 until frames) {
            val s = if (freqHz > 0) (amp * sin(2.0 * PI * freqHz * i / 48_000.0) * 32767.0).toInt().toShort() else 0
            out[i * 2] = s
            out[i * 2 + 1] = s
        }
        return out
    }

    @Test
    fun resolves80HzBassAnd2kHzBandsOn1024WindowAndZeroesOnSilence() {
        val analyzer = SpectrumAnalyzer(sampleRateHz = 48_000, bandCount = 12)

        val bassBands = analyzer.analyzeInterleaved(monoToneAsStereo(80.0))
        val maxBassIdx = bassBands.indices.maxByOrNull { bassBands[it] } ?: -1
        assertTrue("80Hz tone should peak in lower bands (0..2), peaked at $maxBassIdx (${bassBands.toList()})", maxBassIdx in 0..2)
        assertTrue("Peak band should be strong (> 0.35), got ${bassBands[maxBassIdx]}", bassBands[maxBassIdx] > 0.35f)

        val analyzer2 = SpectrumAnalyzer(sampleRateHz = 48_000, bandCount = 12)
        val midBands = analyzer2.analyzeInterleaved(monoToneAsStereo(2_000.0))
        val maxMidIdx = midBands.indices.maxByOrNull { midBands[it] } ?: -1
        assertTrue("2kHz tone should peak in upper-mid bands (6..9), peaked at $maxMidIdx (${midBands.toList()})", maxMidIdx in 6..9)
        assertTrue("2kHz band should outweigh bass band 0", midBands[maxMidIdx] > midBands[0] * 3f)

        val analyzer3 = SpectrumAnalyzer(sampleRateHz = 48_000, bandCount = 12)
        val silentBands = analyzer3.analyzeInterleaved(monoToneAsStereo(0.0))
        assertTrue("Silence must yield near-zero bands", silentBands.all { it < 0.01f })
    }

    @Test
    fun supportsWrapAroundHighFreqAndOddLengthInputs() {
        val analyzer = SpectrumAnalyzer(sampleRateHz = 48_000, bandCount = 16)
        // Multiple full windows (>4096 samples) at 11kHz + odd length ShortArray guard
        val highTone = monoToneAsStereo(11_000.0, frames = 3072, amp = 0.6)
        val bands = analyzer.analyzeInterleaved(highTone)
        assertEquals(16, bands.size)
        val highIdx = bands.indices.maxByOrNull { bands[it] } ?: -1
        assertTrue("11kHz should peak in upper bands (>= 11), got $highIdx", highIdx >= 11)

        val oddInput = analyzer.analyzeInterleaved(shortArrayOf(100))
        assertEquals(16, oddInput.size)
    }
}
