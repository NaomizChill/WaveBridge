package com.ilya.tvstream.shared.audio

import com.ilya.tvstream.shared.protocol.EqPreset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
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

    @Test
    fun customFiveBandEqShapesTargetFrequenciesAndPreventsClippingWithPlus12DbHeadroom() {
        val probeFreqs = listOf(40.0, 230.0, 910.0, 3_600.0, 14_000.0)
        probeFreqs.forEachIndexed { bandIndex, freq ->
            val boostBands = MutableList(5) { idx -> if (idx == bandIndex) 12f else 0f }
            val dspBoost = PcmDspPipeline().apply {
                updateConfig(DspConfig(customEqEnabled = true, customEqBandsDb = boostBands))
            }
            val input = generateStereoSine(leftFreqHz = freq, rightFreqHz = freq, leftAmp = 0.25, rightAmp = 0.25)
            val boostOut = ShortArray(input.size)
            dspBoost.processInterleaved(input, boostOut)
            val boostGain = channelRms(boostOut, 0) / channelRms(input, 0)
            assertTrue("Expected +12 dB band $bandIndex at $freq Hz to clearly boost (gain=$boostGain)", boostGain > 1.35)

            val cutBands = MutableList(5) { idx -> if (idx == bandIndex) -12f else 0f }
            val dspCut = PcmDspPipeline().apply {
                updateConfig(DspConfig(customEqEnabled = true, customEqBandsDb = cutBands))
            }
            val cutOut = ShortArray(input.size)
            dspCut.processInterleaved(input, cutOut)
            val cutGain = channelRms(cutOut, 0) / channelRms(input, 0)
            assertTrue("Expected -12 dB band $bandIndex at $freq Hz to attenuate < 0.45 (gain=$cutGain)", cutGain < 0.45)
        }

        // Stacked hot +12 dB bass & +12 dB treble with Loudness on -3 dBFS mixed tone must never hard-clip
        val dspHot = PcmDspPipeline().apply {
            updateConfig(
                DspConfig(
                    customEqEnabled = true,
                    customEqBandsDb = listOf(12f, 0f, 0f, 0f, 12f),
                    loudnessEnabled = true,
                    nightModeDrcEnabled = true
                )
            )
        }
        val frames = 9_600
        val mixedHot = ShortArray(frames * 2)
        for (i in 0 until frames) {
            val t = i.toDouble() / 48_000.0
            val s = ((0.35 * sin(2.0 * PI * 60.0 * t) + 0.35 * sin(2.0 * PI * 10_000.0 * t)) * 32767.0).toInt()
                .coerceIn(-32768, 32767).toShort()
            mixedHot[i * 2] = s
            mixedHot[i * 2 + 1] = s
        }
        val hotOut = ShortArray(mixedHot.size)
        dspHot.processInterleaved(mixedHot, hotOut)
        val maxAbs = hotOut.maxOf { abs(it.toInt()) }
        assertTrue("Hot +12dB bass/treble custom EQ must remain limited <= 32440, got $maxAbs", maxAbs <= 32_440)
    }

    @Test
    fun customEqLiveSliderUpdatesDoNotResetBiquadStateOrIntroduceClicksAcrossZeroCrossing() {
        val dsp = PcmDspPipeline().apply {
            updateConfig(
                DspConfig(
                    customEqEnabled = true,
                    customEqBandsDb = listOf(-4f, 2f, 0f, 0f, 0f)
                )
            )
        }
        val blockFrames = 480 // 10ms per block
        val sweepSteps = listOf(-4.0f, -2.5f, -1.0f, 0.0f, 1.5f, 3.0f, 6.0f, 9.0f)
        var sampleCursor = 0
        var prevLastLeft = 0
        var prevDiff = 0
        var worstSpike = 0

        sweepSteps.forEachIndexed { idx, gain ->
            dsp.updateConfig(
                DspConfig(
                    customEqEnabled = true,
                    customEqBandsDb = listOf(gain, 2f, 0f, 0f, 0f)
                )
            )
            val blockIn = ShortArray(blockFrames * 2)
            for (f in 0 until blockFrames) {
                val t = (sampleCursor + f).toDouble() / 48_000.0
                val s = (0.35 * sin(2.0 * PI * 120.0 * t) * 32767.0).toInt().toShort()
                blockIn[f * 2] = s
                blockIn[f * 2 + 1] = s
            }
            sampleCursor += blockFrames
            val blockOut = ShortArray(blockIn.size)
            dsp.processInterleaved(blockIn, blockOut)

            if (idx > 0) {
                val boundaryJump = abs(blockOut[0].toInt() - prevLastLeft)
                val secondDerivative = abs(boundaryJump - prevDiff)
                if (secondDerivative > worstSpike) worstSpike = secondDerivative
            }
            prevDiff = abs(blockOut[blockOut.size - 2].toInt() - blockOut[blockOut.size - 4].toInt())
            prevLastLeft = blockOut[blockOut.size - 2].toInt()
        }

        assertTrue(
            "Live custom EQ slider sweep (including 0 dB crossing) must not reset filter state or click (worstSpike=$worstSpike)",
            worstSpike < 500
        )
    }

    @Test
    fun dspBypassRemainsBitTransparentWithDefaultMonoBalanceAndAutoLeveler() {
        val dsp = PcmDspPipeline(sampleRateHz = 48_000)
        dsp.updateConfig(
            DspConfig(
                eqPreset = EqPreset.ORIGINAL,
                nightModeDrcEnabled = false,
                loudnessEnabled = false,
                monoEnabled = false,
                balance = 0f,
                autoLevelerEnabled = false
            )
        )
        val input = ShortArray(1920) { idx -> ((idx * 173) % 24_000 - 12_000).toShort() }
        val output = ShortArray(1920)
        dsp.processInterleaved(input, output)
        assertArrayEquals(input, output)
    }

    @Test
    fun monoFoldDownSumsStereoToIdenticalBalancedChannelsWithoutClipping() {
        val dsp = PcmDspPipeline(sampleRateHz = 48_000)
        dsp.updateConfig(DspConfig(monoEnabled = true))

        val input = ShortArray(1920)
        for (i in 0 until 960) {
            input[i * 2] = 20_000
            input[i * 2 + 1] = -4_000
        }
        val output = ShortArray(1920)
        dsp.processInterleaved(input, output)

        for (i in 10 until 960) {
            assertEquals("Left and right must match identically in Mono at frame $i", output[i * 2], output[i * 2 + 1])
            assertTrue("Expected ~8000 summed center, got ${output[i * 2]}", output[i * 2] in 7_800..8_200)
        }
    }

    @Test
    fun stereoBalancePansLeftRightAndClampsExtremesSafely() {
        val dsp = PcmDspPipeline(sampleRateHz = 48_000)
        val input = ShortArray(1920)
        for (i in 0 until 960) {
            input[i * 2] = 16_000
            input[i * 2 + 1] = 16_000
        }

        // Pan hard right (+1.0f -> L silent, R full)
        dsp.updateConfig(DspConfig(balance = 2.5f)) // clamps to +1.0f
        val outRight = ShortArray(1920)
        dsp.processInterleaved(input, outRight)
        assertTrue("Hard right pan must silence left channel", abs(outRight[200].toInt()) <= 1)
        assertTrue("Hard right pan keeps right channel intact", outRight[201] > 15_500)

        // Pan 50% left (-0.5f -> L full, R ~8000)
        dsp.updateConfig(DspConfig(balance = -0.5f))
        val outHalfLeft = ShortArray(1920)
        dsp.processInterleaved(input, outHalfLeft)
        assertTrue(outHalfLeft[400] > 15_500)
        assertTrue("50% left pan must halve right channel, got ${outHalfLeft[401]}", outHalfLeft[401] in 7_700..8_300)
    }

    @Test
    fun autoLevelerRaisesQuietAudioTamesLoudPeaksAndHoldsThroughPausesWithoutPumping() {
        val dsp = PcmDspPipeline(sampleRateHz = 48_000)
        dsp.updateConfig(DspConfig(autoLevelerEnabled = true))

        // 1) Feed quiet -26 dBFS sine (~1638 peak) for ~2.5s -> should boost smoothly
        val quietIn = ShortArray(1920)
        for (i in 0 until 960) {
            val s = (0.05 * sin(2.0 * PI * 440.0 * i / 48_000.0) * 32767.0).toInt().toShort()
            quietIn[i * 2] = s
            quietIn[i * 2 + 1] = s
        }
        val blockOut = ShortArray(1920)
        repeat(125) { dsp.processInterleaved(quietIn, blockOut) }
        val quietBoostedPeak = blockOut.maxOf { abs(it.toInt()) }
        assertTrue("Auto-leveler should boost quiet -26 dBFS input > 2600 peak, got $quietBoostedPeak", quietBoostedPeak > 2_600)

        // 2) Short 400ms quiet pause (-46 dBFS noise floor) must NOT pump gain upward wildly
        val pauseNoise = ShortArray(1920) { 60 }
        repeat(20) { dsp.processInterleaved(pauseNoise, blockOut) }
        val pausePeakAfter = blockOut.maxOf { abs(it.toInt()) }
        assertTrue("Pause noise gate must avoid pumping hiss, peak=$pausePeakAfter", pausePeakAfter < 160)

        // 3) Loud -2 dBFS burst (~26000 peak) settles downward below unsafe clipping without abrupt pump
        val loudIn = ShortArray(1920)
        for (i in 0 until 960) {
            val s = (0.80 * sin(2.0 * PI * 440.0 * i / 48_000.0) * 32767.0).toInt().toShort()
            loudIn[i * 2] = s
            loudIn[i * 2 + 1] = s
        }
        repeat(45) { dsp.processInterleaved(loudIn, blockOut) }
        val leveledLoudPeak = blockOut.maxOf { abs(it.toInt()) }
        assertTrue("Auto-leveler should attenuate loud sustained -2 dBFS peak < 19000, got $leveledLoudPeak", leveledLoudPeak < 19_000)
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
