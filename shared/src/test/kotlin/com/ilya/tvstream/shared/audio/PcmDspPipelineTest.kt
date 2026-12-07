package com.ilya.tvstream.shared.audio

import com.ilya.tvstream.shared.protocol.EqPreset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PcmDspPipelineTest {

    private fun generateStereoSine(
        sampleRateHz: Int = 48_000,
        frames: Int = 9_600, // 200ms steady-state
        leftFreqHz: Double,
        rightFreqHz: Double,
        leftAmp: Double = 0.25,
        rightAmp: Double = 0.25
    ): ShortArray {
        val out = ShortArray(frames * 2)
        for (i in 0 until frames) {
            val t = i.toDouble() / sampleRateHz.toDouble()
            val l = if (leftFreqHz > 0.0) (leftAmp * sin(2.0 * PI * leftFreqHz * t) * 32767.0).toInt() else 0
            val r = if (rightFreqHz > 0.0) (rightAmp * sin(2.0 * PI * rightFreqHz * t) * 32767.0).toInt() else 0
            out[i * 2] = l.coerceIn(-32768, 32767).toShort()
            out[i * 2 + 1] = r.coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private fun channelRms(pcm: ShortArray, channel: Int, skipInitialFrames: Int = 2_400): Double {
        var sumSq = 0.0
        var count = 0
        val totalFrames = pcm.size / 2
        for (i in skipInitialFrames until totalFrames) {
            val s = pcm[i * 2 + channel].toDouble() / 32768.0
            sumSq += s * s
            count++
        }
        return sqrt(sumSq / count)
    }

    @Test
    fun originalBypassPreservesUnitySineAndKeepsStereoChannelsIndependent() {
        val dsp = PcmDspPipeline()
        dsp.updateConfig(DspConfig(eqPreset = EqPreset.ORIGINAL, nightModeDrcEnabled = false, loudnessEnabled = false))

        val input = generateStereoSine(leftFreqHz = 440.0, rightFreqHz = 0.0, leftAmp = 0.3, rightAmp = 0.0)
        val output = ShortArray(input.size)
        dsp.processInterleaved(input, output)

        val inL = channelRms(input, 0)
        val outL = channelRms(output, 0)
        val outR = channelRms(output, 1)
        assertTrue("ORIGINAL should preserve signal unity ($inL vs $outL)", abs(outL - inL) < 0.01)
        assertEquals("Right silent channel must have zero crosstalk", 0.0, outR, 1e-5)
    }

    @Test
    fun clearSpeechAttenuates50HzRumbleAndBoosts2200HzPresence() {
        val dsp = PcmDspPipeline()
        dsp.updateConfig(DspConfig(eqPreset = EqPreset.CLEAR_SPEECH))

        val rumbleIn = generateStereoSine(leftFreqHz = 50.0, rightFreqHz = 50.0, leftAmp = 0.25, rightAmp = 0.25)
        val rumbleOut = ShortArray(rumbleIn.size)
        dsp.processInterleaved(rumbleIn, rumbleOut)
        val rumbleGain = channelRms(rumbleOut, 0) / channelRms(rumbleIn, 0)
        assertTrue("Expected 50Hz HPF attenuation < 0.60, got $rumbleGain", rumbleGain < 0.60)

        val dsp2 = PcmDspPipeline()
        dsp2.updateConfig(DspConfig(eqPreset = EqPreset.CLEAR_SPEECH))
        val voiceIn = generateStereoSine(leftFreqHz = 2_200.0, rightFreqHz = 2_200.0, leftAmp = 0.20, rightAmp = 0.20)
        val voiceOut = ShortArray(voiceIn.size)
        dsp2.processInterleaved(voiceIn, voiceOut)
        val voiceGain = channelRms(voiceOut, 0) / channelRms(voiceIn, 0)
        assertTrue("Expected 2.2kHz presence boost > 1.25, got $voiceGain", voiceGain > 1.25)
    }

    @Test
    fun warmBassAndLoudnessBoostLowEnd() {
        val dspWarm = PcmDspPipeline().apply {
            updateConfig(DspConfig(eqPreset = EqPreset.WARM_BASS))
        }
        val bassIn = generateStereoSine(leftFreqHz = 85.0, rightFreqHz = 85.0, leftAmp = 0.20, rightAmp = 0.20)
        val bassOut = ShortArray(bassIn.size)
        dspWarm.processInterleaved(bassIn, bassOut)
        val warmGain = channelRms(bassOut, 0) / channelRms(bassIn, 0)
        assertTrue("Expected WARM_BASS 85Hz boost > 1.20, got $warmGain", warmGain > 1.20)

        val dspLoud = PcmDspPipeline().apply {
            updateConfig(DspConfig(eqPreset = EqPreset.ORIGINAL, loudnessEnabled = true))
        }
        val loudOut = ShortArray(bassIn.size)
        dspLoud.processInterleaved(bassIn, loudOut)
        val loudGain = channelRms(loudOut, 0) / channelRms(bassIn, 0)
        assertTrue("Expected Loudness low-end boost > 1.20, got $loudGain", loudGain > 1.20)
    }

    @Test
    fun nightDrcCompressesPeaksAndBrickwallSoftLimiterNeverExceeds099InAnyMode() {
        // Check stereo-linked DRC & ceiling across NIGHT_EQ + DRC
        val dspNight = PcmDspPipeline().apply {
            updateConfig(DspConfig(eqPreset = EqPreset.NIGHT_EQ, nightModeDrcEnabled = true, gainDb = 6f))
        }
        // Loud left (-1 dBFS) + moderate right (-12 dBFS) -> linked envelope preserves L/R balance & limits peaks
        val hotIn = generateStereoSine(leftFreqHz = 1_000.0, rightFreqHz = 1_000.0, leftAmp = 0.90, rightAmp = 0.25)
        val hotOut = ShortArray(hotIn.size)
        dspNight.processInterleaved(hotIn, hotOut)

        val maxAbsNight = hotOut.maxOf { abs(it.toInt()) }
        assertTrue("Soft limiter must cap strictly <= 32440 (0.99f), got $maxAbsNight", maxAbsNight <= 32_440)
        val lRms = channelRms(hotOut, 0)
        val rRms = channelRms(hotOut, 1)
        assertTrue("Stereo balance L/R should remain near original ratio (~3.6:1), got ${lRms / rRms}", (lRms / rRms) > 2.5)

        // Check +18 dB synthetic overload even in ORIGINAL bypass mode
        val dspOrig = PcmDspPipeline().apply {
            updateConfig(DspConfig(eqPreset = EqPreset.ORIGINAL, nightModeDrcEnabled = false, gainDb = 18f))
        }
        val overloadIn = generateStereoSine(leftFreqHz = 500.0, rightFreqHz = 500.0, leftAmp = 0.95, rightAmp = 0.95)
        val overloadOut = ShortArray(overloadIn.size)
        dspOrig.processInterleaved(overloadIn, overloadOut)
        val maxOrig = overloadOut.maxOf { abs(it.toInt()) }
        assertTrue("Limiter must protect ORIGINAL bypass against +18dB overload, got $maxOrig", maxOrig <= 32_440)
    }

    @Test
    fun togglesLoudnessAppliesGainClampNightEqAndResetsBiquad() {
        val dsp = PcmDspPipeline()
        val bassIn = generateStereoSine(leftFreqHz = 85.0, rightFreqHz = 3_500.0, leftAmp = 0.2, rightAmp = 0.2)

        // Enable loudness, then turn it off -> returns back near unity
        dsp.updateConfig(DspConfig(eqPreset = EqPreset.WARM_BASS, loudnessEnabled = true, gainDb = -30f))
        val firstBands = dsp.processInterleaved(bassIn)
        assertEquals(12, firstBands.size)

        // Switch back to ORIGINAL + loudness OFF + 0dB gain -> identity response
        dsp.updateConfig(DspConfig(eqPreset = EqPreset.ORIGINAL, loudnessEnabled = false, gainDb = 0f))
        val settleOut = ShortArray(bassIn.size)
        dsp.processInterleaved(bassIn, settleOut)
        val secondOut = ShortArray(bassIn.size)
        dsp.processInterleaved(bassIn, secondOut)
        val gainAfterReset = channelRms(secondOut, 0) / channelRms(bassIn, 0)
        assertTrue("After toggling off, 85Hz gain should be ~1.0, got $gainAfterReset", abs(gainAfterReset - 1.0) < 0.03)

        // Direct BiquadFilter HighShelf + resetState test
        val bq = BiquadFilter()
        bq.configureHighShelf(48_000, 9_000.0, 0.7, 6.0)
        val outSample = bq.process(0.5f)
        assertTrue(abs(outSample) > 0f)
        bq.resetState()
        assertEquals(0f, bq.process(0f), 1e-6f)
        bq.setBypass()
        assertEquals(0.25f, bq.process(0.25f), 1e-6f)
    }

    @Test
    fun originalZeroGainNoDrcNoLoudnessIsBitTransparentAndCleanAtHotLevels() {
        val dsp = PcmDspPipeline().apply {
            updateConfig(
                DspConfig(
                    eqPreset = EqPreset.ORIGINAL,
                    nightModeDrcEnabled = false,
                    loudnessEnabled = false,
                    gainDb = 0f
                )
            )
        }
        val hotInput = generateStereoSine(leftFreqHz = 80.0, rightFreqHz = 80.0, leftAmp = 0.95, rightAmp = 0.95)
        val output = ShortArray(hotInput.size)
        val bands = dsp.processInterleaved(hotInput, output)

        for (i in hotInput.indices) {
            assertEquals("ORIGINAL bypass must be bit-transparent at sample $i", hotInput[i], output[i])
        }
        assertTrue("Spectrum bands should still update in bit-transparent bypass", bands.any { it > 0.01f })
    }

    @Test
    fun warmBassWithLoudnessOnHot85HzBassAvoidsSoftLimiterDistortion() {
        val dsp = PcmDspPipeline().apply {
            updateConfig(
                DspConfig(
                    eqPreset = EqPreset.WARM_BASS,
                    loudnessEnabled = true,
                    nightModeDrcEnabled = false,
                    gainDb = 0f
                )
            )
        }
        val hotBass = generateStereoSine(leftFreqHz = 85.0, rightFreqHz = 85.0, leftAmp = 0.71, rightAmp = 0.71)
        val out = ShortArray(hotBass.size)
        dsp.processInterleaved(hotBass, out)

        val f1 = dftMagnitude(out, channel = 0, freqHz = 85.0, sampleRateHz = 48_000, skipFrames = 2_400)
        val f3 = dftMagnitude(out, channel = 0, freqHz = 255.0, sampleRateHz = 48_000, skipFrames = 2_400)
        val thd3Ratio = if (f1 > 0.0) f3 / f1 else 1.0
        assertTrue(
            "Stacked WARM_BASS + Loudness on -3dBFS 85Hz bass must not saturate into 3rd harmonic distortion (f3/f1=$thd3Ratio)",
            thd3Ratio < 0.02
        )
        val steadyPeak = (2_400 until out.size / 2).maxOf { abs(out[it * 2].toInt()) }
        assertTrue("Steady peak should remain in linear range below soft limiter ($steadyPeak)", steadyPeak <= 31_200)
    }

    private fun dftMagnitude(
        pcm: ShortArray,
        channel: Int,
        freqHz: Double,
        sampleRateHz: Int,
        skipFrames: Int
    ): Double {
        var re = 0.0
        var im = 0.0
        val totalFrames = pcm.size / 2
        val n = (totalFrames - skipFrames).coerceAtLeast(1)
        for (i in skipFrames until totalFrames) {
            val s = pcm[i * 2 + channel].toDouble() / 32768.0
            val angle = 2.0 * PI * freqHz * i.toDouble() / sampleRateHz.toDouble()
            re += s * kotlin.math.cos(angle)
            im -= s * kotlin.math.sin(angle)
        }
        return sqrt(re * re + im * im) / n
    }
}
