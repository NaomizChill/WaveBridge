package com.ilya.tvstream.shared.audio

import com.ilya.tvstream.shared.protocol.CustomEqSpec
import com.ilya.tvstream.shared.protocol.EqPreset
import com.ilya.tvstream.shared.protocol.StereoBalancePolicy
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tanh

data class DspConfig(
    val eqPreset: EqPreset = EqPreset.ORIGINAL,
    val nightModeDrcEnabled: Boolean = false,
    val loudnessEnabled: Boolean = false,
    val gainDb: Float = 0f,
    val customEqEnabled: Boolean = false,
    val customEqBandsDb: List<Float> = emptyList(),
    val monoEnabled: Boolean = false,
    val balance: Float = 0f,
    val autoLevelerEnabled: Boolean = false
)

/**
 * Stereo PCM DSP chain:
 * Master Gain -> Independent L/R Biquad EQ (Preset or 5-Band Custom) + Loudness -> Stereo-Linked Night DRC -> Soft Limiter -> Spectrum Tap.
 */
class PcmDspPipeline(
    val sampleRateHz: Int = 48_000
) {
    private var config = DspConfig()
    private var configInitialized = false
    private var hasProcessedSamples = false
    private var targetGainLinear = 1.0f
    private var currentGainLinear = 1.0f
    private val gainSlewCoeff = (1.0 - exp(-1.0 / (0.004 * sampleRateHz))).toFloat()

    // 2 preset EQ stages + 5 custom EQ stages + 2 loudness stages per channel, separate L/R filter instances
    private val eqL1 = BiquadFilter()
    private val eqL2 = BiquadFilter()
    private val eqR1 = BiquadFilter()
    private val eqR2 = BiquadFilter()

    private val customEqL = Array(CustomEqSpec.BAND_COUNT) { BiquadFilter() }
    private val customEqR = Array(CustomEqSpec.BAND_COUNT) { BiquadFilter() }
    private val normalizedCustomBandsDb = FloatArray(CustomEqSpec.BAND_COUNT)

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

    // Gentle program Auto-Leveler state (noise-gated slow RMS follower -> no pumping)
    private var levelerEnvRms = LEVELER_TARGET_RMS
    private var levelerGainCurrent = 1.0f
    private val levelerGainSlew = (1.0 - exp(-1.0 / (0.060 * sampleRateHz))).toFloat()

    @Synchronized
    fun updateConfig(newConfig: DspConfig) {
        val prev = this.config
        if (configInitialized && prev == newConfig) return
        configInitialized = true
        this.config = newConfig
        val clampedGainDb = newConfig.gainDb.coerceIn(-18f, 24f)

        var maxCustomBoostDb = 0f
        for (i in 0 until CustomEqSpec.BAND_COUNT) {
            val raw = newConfig.customEqBandsDb.getOrNull(i) ?: 0f
            val clamped = CustomEqSpec.clampBandDb(raw)
            normalizedCustomBandsDb[i] = clamped
            if (clamped > maxCustomBoostDb) {
                maxCustomBoostDb = clamped
            }
        }

        val eqBoostDb = if (newConfig.customEqEnabled) {
            maxCustomBoostDb * 0.75f
        } else {
            when (newConfig.eqPreset) {
                EqPreset.ORIGINAL -> 0f
                EqPreset.WARM_BASS -> 3.5f
                EqPreset.CLEAR_SPEECH -> 3.8f
                EqPreset.NIGHT_EQ -> 1.8f
            }
        }
        val loudBoostDb = if (newConfig.loudnessEnabled) 3.8f else 0f
        val drcBoostDb = if (newConfig.nightModeDrcEnabled) 2.5f else 0f
        val stackedBoostDb = eqBoostDb + loudBoostDb + drcBoostDb
        val activeStages = (if (eqBoostDb > 0f) 1 else 0) +
            (if (loudBoostDb > 0f) 1 else 0) +
            (if (drcBoostDb > 0f) 1 else 0)
        val targetCeilingDb = if (activeStages >= 2) MAX_STACKED_BOOST_HEADROOM_DB else MAX_SINGLE_BOOST_HEADROOM_DB
        val maxHeadroomAllowed = if (newConfig.customEqEnabled) MAX_CUSTOM_AUTO_HEADROOM_DB else MAX_AUTO_HEADROOM_DB
        val autoHeadroomDb = if (stackedBoostDb > targetCeilingDb) {
            -(stackedBoostDb - targetCeilingDb).coerceAtMost(maxHeadroomAllowed)
        } else {
            0f
        }
        this.targetGainLinear = 10.0.pow((clampedGainDb + autoHeadroomDb) / 20.0).toFloat()
        if (!hasProcessedSamples) {
            this.currentGainLinear = this.targetGainLinear
        }

        if (newConfig.customEqEnabled) {
            val enteringCustomMode = !prev.customEqEnabled
            configureCustomEqFilters(normalizedCustomBandsDb, resetState = enteringCustomMode)
            if (enteringCustomMode || prev.eqPreset != EqPreset.ORIGINAL) {
                eqL1.setBypass(); eqL2.setBypass()
                eqR1.setBypass(); eqR2.setBypass()
                eqL1.resetState(); eqL2.resetState()
                eqR1.resetState(); eqR2.resetState()
            }
        } else {
            if (prev.customEqEnabled) {
                for (i in 0 until CustomEqSpec.BAND_COUNT) {
                    customEqL[i].setBypass()
                    customEqR[i].setBypass()
                    customEqL[i].resetState()
                    customEqR[i].resetState()
                }
            }
            if (prev.customEqEnabled || prev.eqPreset != newConfig.eqPreset) {
                configureEqFilters(newConfig.eqPreset)
            }
        }
        if (prev.loudnessEnabled != newConfig.loudnessEnabled) {
            configureLoudnessFilters(newConfig.loudnessEnabled)
        }
        if (!newConfig.nightModeDrcEnabled) {
            drcEnvelope = 0.0
        }
        if (!newConfig.autoLevelerEnabled) {
            levelerEnvRms = LEVELER_TARGET_RMS
            levelerGainCurrent = 1.0f
        }
    }

    @Synchronized
    fun processInterleaved(
        input: ShortArray,
        output: ShortArray = ShortArray(input.size),
        computeSpectrum: Boolean = true
    ): FloatArray {
        val frames = min(input.size, output.size) / 2
        if (frames > 0) {
            hasProcessedSamples = true
        }
        val usePresetEq = !config.customEqEnabled && config.eqPreset != EqPreset.ORIGINAL
        val useCustomEq = config.customEqEnabled
        val useLoudness = config.loudnessEnabled
        val useDrc = config.nightModeDrcEnabled
        val useMono = config.monoEnabled
        val clampedBalance = StereoBalancePolicy.clamp(config.balance)
        val useBalance = abs(clampedBalance) >= 1e-4f
        val useAutoLeveler = config.autoLevelerEnabled
        val gainIsSettledAtUnity = abs(targetGainLinear - 1.0f) < 1e-4f && abs(currentGainLinear - 1.0f) < 1e-5f

        if (!usePresetEq &&
            !useCustomEq &&
            !useLoudness &&
            !useDrc &&
            !useMono &&
            !useBalance &&
            !useAutoLeveler &&
            abs(config.gainDb) < 1e-4f &&
            gainIsSettledAtUnity
        ) {
            currentGainLinear = 1.0f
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

        val targetGain = targetGainLinear
        var gainCur = currentGainLinear
        val needsGainRamp = abs(targetGain - gainCur) >= 1e-5f
        val slew = gainSlewCoeff
        val balLeftGain = if (clampedBalance > 0f) 1f - clampedBalance else 1f
        val balRightGain = if (clampedBalance < 0f) 1f + clampedBalance else 1f

        val targetLevelGain = if (useAutoLeveler && frames > 0) {
            computeBlockAutoLevelGain(input, frames, targetGain)
        } else {
            1.0f
        }
        var levelerGainCur = levelerGainCurrent
        val levelerSlew = levelerGainSlew

        for (i in 0 until frames) {
            if (needsGainRamp) {
                gainCur += slew * (targetGain - gainCur)
            } else {
                gainCur = targetGain
            }
            var l = (input[i * 2].toFloat() / 32768f) * gainCur
            var r = (input[i * 2 + 1].toFloat() / 32768f) * gainCur

            if (usePresetEq) {
                l = eqL2.process(eqL1.process(l))
                r = eqR2.process(eqR1.process(r))
            } else if (useCustomEq) {
                for (b in 0 until CustomEqSpec.BAND_COUNT) {
                    l = customEqL[b].process(l)
                    r = customEqR[b].process(r)
                }
            }
            if (useMono) {
                val mid = (l + r) * 0.5f
                l = mid
                r = mid
            }
            if (useBalance) {
                l *= balLeftGain
                r *= balRightGain
            }
            if (useAutoLeveler) {
                levelerGainCur += levelerSlew * (targetLevelGain - levelerGainCur)
                l *= levelerGainCur
                r *= levelerGainCur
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
        currentGainLinear = if (abs(targetGain - gainCur) < 1e-5f) targetGain else gainCur
        levelerGainCurrent = if (abs(targetLevelGain - levelerGainCur) < 1e-5f) targetLevelGain else levelerGainCur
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

    private fun computeBlockAutoLevelGain(input: ShortArray, frames: Int, gainScale: Float): Float {
        var energySum = 0.0
        for (i in 0 until frames) {
            val fl = (input[i * 2].toDouble() / 32768.0) * gainScale
            val fr = (input[i * 2 + 1].toDouble() / 32768.0) * gainScale
            energySum += 0.5 * (fl * fl + fr * fr)
        }
        val blockRms = sqrt(energySum / frames).toFloat()
        // Noise/silence gate (-38.4 dBFS): freeze envelope & gain between words/scenes to avoid pumping hiss
        if (blockRms >= LEVELER_NOISE_GATE_RMS) {
            val blockSec = frames.toFloat() / sampleRateHz.toFloat()
            val alpha = if (blockRms > levelerEnvRms) {
                (blockSec / LEVELER_ATTACK_TAU_SEC).coerceIn(0f, 0.25f)
            } else {
                (blockSec / LEVELER_RELEASE_TAU_SEC).coerceIn(0f, 0.15f)
            }
            levelerEnvRms += alpha * (blockRms - levelerEnvRms)
        }
        val safeEnv = levelerEnvRms.coerceAtLeast(LEVELER_NOISE_GATE_RMS)
        return (LEVELER_TARGET_RMS / safeEnv).coerceIn(LEVELER_MIN_GAIN, LEVELER_MAX_GAIN)
    }

    private companion object {
        private const val MAX_SINGLE_BOOST_HEADROOM_DB = 3.0f
        private const val MAX_STACKED_BOOST_HEADROOM_DB = 2.4f
        private const val MAX_AUTO_HEADROOM_DB = 9.0f
        private const val MAX_CUSTOM_AUTO_HEADROOM_DB = 15.0f
        private const val LEVELER_TARGET_RMS = 0.22f
        private const val LEVELER_NOISE_GATE_RMS = 0.012f
        private const val LEVELER_ATTACK_TAU_SEC = 0.28f
        private const val LEVELER_RELEASE_TAU_SEC = 1.60f
        private const val LEVELER_MIN_GAIN = 0.40f
        private const val LEVELER_MAX_GAIN = 2.20f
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

    private fun configureCustomEqFilters(bandsDb: FloatArray, resetState: Boolean) {
        customEqL[0].configureLowShelf(sampleRateHz, 60.0, CustomEqSpec.SHELF_SLOPE, bandsDb[0].toDouble())
        customEqR[0].configureLowShelf(sampleRateHz, 60.0, CustomEqSpec.SHELF_SLOPE, bandsDb[0].toDouble())

        customEqL[1].configurePeaking(sampleRateHz, 230.0, CustomEqSpec.PEAKING_Q, bandsDb[1].toDouble())
        customEqR[1].configurePeaking(sampleRateHz, 230.0, CustomEqSpec.PEAKING_Q, bandsDb[1].toDouble())

        customEqL[2].configurePeaking(sampleRateHz, 910.0, CustomEqSpec.PEAKING_Q, bandsDb[2].toDouble())
        customEqR[2].configurePeaking(sampleRateHz, 910.0, CustomEqSpec.PEAKING_Q, bandsDb[2].toDouble())

        customEqL[3].configurePeaking(sampleRateHz, 3_600.0, CustomEqSpec.PEAKING_Q, bandsDb[3].toDouble())
        customEqR[3].configurePeaking(sampleRateHz, 3_600.0, CustomEqSpec.PEAKING_Q, bandsDb[3].toDouble())

        customEqL[4].configureHighShelf(sampleRateHz, 10_000.0, CustomEqSpec.SHELF_SLOPE, bandsDb[4].toDouble())
        customEqR[4].configureHighShelf(sampleRateHz, 10_000.0, CustomEqSpec.SHELF_SLOPE, bandsDb[4].toDouble())

        if (resetState) {
            for (i in 0 until CustomEqSpec.BAND_COUNT) {
                customEqL[i].resetState()
                customEqR[i].resetState()
            }
        }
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