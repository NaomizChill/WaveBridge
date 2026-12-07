package com.ilya.tvstream.shared.audio

import com.ilya.tvstream.shared.protocol.EqPreset
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.tanh

data class DspConfig(
    val eqPreset: EqPreset = EqPreset.ORIGINAL,
    val nightModeDrcEnabled: Boolean = false,
    val loudnessEnabled: Boolean = false,
    val gainDb: Float = 0f
)

/**
 * Stereo PCM DSP chain:
 * Master Gain -> Independent L/R Biquad EQ + Loudness -> Stereo-Linked Night DRC -> Soft Limiter -> Spectrum Tap.
 */
class PcmDspPipeline(
    val sampleRateHz: Int = 48_000
) {
    private var config = DspConfig()
    private var gainLinear = 1.0f

    // 2 EQ stages + 2 loudness stages per channel, separate L/R filter instances
    private val eqL1 = BiquadFilter()
    private val eqL2 = BiquadFilter()
    private val eqR1 = BiquadFilter()
    private val eqR2 = BiquadFilter()

    private val loudL1 = BiquadFilter()
    private val loudL2 = BiquadFilter()
    private val loudR1 = BiquadFilter()
    private val loudR2 = BiquadFilter()

    private val spectrum = SpectrumAnalyzer(sampleRateHz = sampleRateHz, bandCount = 12)
    private val cachedBands = FloatArray(12)

    private var drcEnvelope = 0.0
    private val attackCoeff = exp(-1.0 / (0.004 * sampleRateHz))
    private val releaseCoeff = exp(-1.0 / (0.140 * sampleRateHz))
    private val drcThresholdLinear = 10.0.pow(-18.0 / 20.0) // -18 dBFS
    private val drcMakeupGain = 10.0.pow(2.5 / 20.0) // +2.5 dB

    @Synchronized
    fun updateConfig(newConfig: DspConfig) {
        val prev = this.config
        this.config = newConfig
        val clampedGainDb = newConfig.gainDb.coerceIn(-18f, 24f)
        val eqBoostDb = when (newConfig.eqPreset) {
            EqPreset.ORIGINAL -> 0f
            EqPreset.WARM_BASS -> 3.5f
            EqPreset.CLEAR_SPEECH -> 3.8f
            EqPreset.NIGHT_EQ -> 1.8f
        }
        val loudBoostDb = if (newConfig.loudnessEnabled) 3.8f else 0f
        val drcBoostDb = if (newConfig.nightModeDrcEnabled) 2.5f else 0f
        val stackedBoostDb = eqBoostDb + loudBoostDb + drcBoostDb
        val activeStages = (if (eqBoostDb > 0f) 1 else 0) +
            (if (loudBoostDb > 0f) 1 else 0) +
            (if (drcBoostDb > 0f) 1 else 0)
        val targetCeilingDb = if (activeStages >= 2) MAX_STACKED_BOOST_HEADROOM_DB else MAX_SINGLE_BOOST_HEADROOM_DB
        val autoHeadroomDb = if (stackedBoostDb > targetCeilingDb) {
            -(stackedBoostDb - targetCeilingDb).coerceAtMost(MAX_AUTO_HEADROOM_DB)
        } else {
            0f
        }
        this.gainLinear = 10.0.pow((clampedGainDb + autoHeadroomDb) / 20.0).toFloat()

        if (prev.eqPreset != newConfig.eqPreset) {
            configureEqFilters(newConfig.eqPreset)
        }
        if (prev.loudnessEnabled != newConfig.loudnessEnabled) {
            configureLoudnessFilters(newConfig.loudnessEnabled)
        }
        if (!newConfig.nightModeDrcEnabled) {
            drcEnvelope = 0.0
        }
    }

    @Synchronized
    fun processInterleaved(
        input: ShortArray,
        output: ShortArray = ShortArray(input.size),
        computeSpectrum: Boolean = true
    ): FloatArray {
        val frames = min(input.size, output.size) / 2
        val bypassEq = config.eqPreset == EqPreset.ORIGINAL
        val useLoudness = config.loudnessEnabled
        val useDrc = config.nightModeDrcEnabled

        if (bypassEq && !useLoudness && !useDrc && abs(config.gainDb) < 1e-4f) {
            val sampleCount = frames * 2
            if (output !== input && sampleCount > 0) {
                input.copyInto(output, destinationOffset = 0, startIndex = 0, endIndex = sampleCount)
            }
            for (i in 0 until frames) {
                val mono = (input[i * 2].toFloat() + input[i * 2 + 1].toFloat()) * (0.5f / 32768f)
                spectrum.feedMonoFloat(mono)
            }
            return if (computeSpectrum) {
                spectrum.computeBands().also { it.copyInto(cachedBands) }
            } else {
                cachedBands
            }
        }

        for (i in 0 until frames) {
            var l = (input[i * 2].toFloat() / 32768f) * gainLinear
            var r = (input[i * 2 + 1].toFloat() / 32768f) * gainLinear

            if (!bypassEq) {
                l = eqL2.process(eqL1.process(l))
                r = eqR2.process(eqR1.process(r))
            }
            if (useLoudness) {
                l = loudL2.process(loudL1.process(l))
                r = loudR2.process(loudR1.process(r))
            }
            if (useDrc) {
                val peak = max(abs(l.toDouble()), abs(r.toDouble()))
                val coeff = if (peak > drcEnvelope) attackCoeff else releaseCoeff
                drcEnvelope = coeff * drcEnvelope + (1.0 - coeff) * peak
                val gain = if (drcEnvelope > drcThresholdLinear) {
                    val overDb = 20.0 * log10(drcEnvelope / drcThresholdLinear)
                    val reducedDb = overDb * (1.0 - 1.0 / 3.0) // 3:1 compression
                    10.0.pow(-reducedDb / 20.0) * drcMakeupGain
                } else {
                    drcMakeupGain
                }.toFloat()
                l *= gain
                r *= gain
            }

            // Linear up to -0.45 dBFS (0.95), soft-knee saturation capped <= 0.98
            val safeL = softLimit(l)
            val safeR = softLimit(r)

            spectrum.feedMonoFloat((safeL + safeR) * 0.5f)
            output[i * 2] = (safeL * 32767f).roundToInt().coerceIn(-32767, 32767).toShort()
            output[i * 2 + 1] = (safeR * 32767f).roundToInt().coerceIn(-32767, 32767).toShort()
        }
        return if (computeSpectrum) {
            val computed = spectrum.computeBands()
            computed.copyInto(cachedBands)
            computed
        } else {
            cachedBands
        }
    }

    private fun softLimit(x: Float): Float {
        val threshold = 0.95f
        val headroom = 0.03f // 0.95 + 0.03 = 0.98 max
        val mag = abs(x)
        if (mag <= threshold) return x
        val sign = if (x >= 0f) 1f else -1f
        val limited = threshold + headroom * tanh(((mag - threshold) / headroom).toDouble()).toFloat()
        return (sign * limited).coerceIn(-0.98f, 0.98f)
    }

    private companion object {
        private const val MAX_SINGLE_BOOST_HEADROOM_DB = 3.0f
        private const val MAX_STACKED_BOOST_HEADROOM_DB = 2.4f
        private const val MAX_AUTO_HEADROOM_DB = 9.0f
    }

    private fun configureEqFilters(preset: EqPreset) {
        when (preset) {
            EqPreset.ORIGINAL -> {
                eqL1.setBypass(); eqL2.setBypass()
                eqR1.setBypass(); eqR2.setBypass()
            }
            EqPreset.CLEAR_SPEECH -> {
                eqL1.configureHighPass(sampleRateHz, 95.0)
                eqL2.configurePeaking(sampleRateHz, 2200.0, 1.0, 3.8)
                eqR1.configureHighPass(sampleRateHz, 95.0)
                eqR2.configurePeaking(sampleRateHz, 2200.0, 1.0, 3.8)
            }
            EqPreset.WARM_BASS -> {
                eqL1.configureLowShelf(sampleRateHz, 110.0, 0.9, 3.5)
                eqL2.configurePeaking(sampleRateHz, 3500.0, 0.9, -1.5)
                eqR1.configureLowShelf(sampleRateHz, 110.0, 0.9, 3.5)
                eqR2.configurePeaking(sampleRateHz, 3500.0, 0.9, -1.5)
            }
            EqPreset.NIGHT_EQ -> {
                eqL1.configureHighPass(sampleRateHz, 60.0)
                eqL2.configurePeaking(sampleRateHz, 1800.0, 0.8, 1.8)
                eqR1.configureHighPass(sampleRateHz, 60.0)
                eqR2.configurePeaking(sampleRateHz, 1800.0, 0.8, 1.8)
            }
        }
        eqL1.resetState(); eqL2.resetState()
        eqR1.resetState(); eqR2.resetState()
    }

    private fun configureLoudnessFilters(enabled: Boolean) {
        if (enabled) {
            loudL1.configureLowShelf(sampleRateHz, 110.0, 0.9, 3.8)
            loudL2.configureHighShelf(sampleRateHz, 9000.0, 0.9, 2.2)
            loudR1.configureLowShelf(sampleRateHz, 110.0, 0.9, 3.8)
            loudR2.configureHighShelf(sampleRateHz, 9000.0, 0.9, 2.2)
        } else {
            loudL1.setBypass(); loudL2.setBypass()
            loudR1.setBypass(); loudR2.setBypass()
        }
        loudL1.resetState(); loudL2.resetState()
        loudR1.resetState(); loudR2.resetState()
    }
}
