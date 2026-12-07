package com.ilya.tvstream.shared.audio

import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Logarithmic-dB volume scaling and integer system-step mapping for TV output volume.
 */
object VolumeGainMath {
    private const val MIN_DB = -48.0

    fun percentToScalarGain(percent: Int, muted: Boolean): Float {
        if (muted || percent <= 0) return 0f
        if (percent >= 100) return 1f
        val fraction = percent / 100.0
        return 10.0.pow((MIN_DB * (1.0 - fraction)) / 20.0).toFloat().coerceIn(0f, 1f)
    }

    fun percentToSystemIndex(percent: Int, minIndex: Int, maxIndex: Int, muted: Boolean): Int {
        val safeMax = maxIndex.coerceAtLeast(minIndex)
        if (muted) return minIndex
        val clamped = percent.coerceIn(0, 100)
        val span = safeMax - minIndex
        if (span <= 0) return minIndex
        return (minIndex + ((clamped / 100.0) * span).roundToInt()).coerceIn(minIndex, safeMax)
    }

    fun systemIndexToPercent(index: Int, minIndex: Int, maxIndex: Int): Int {
        val span = maxIndex - minIndex
        if (span <= 0) return 100
        val clamped = index.coerceIn(minIndex, maxIndex)
        return (((clamped - minIndex).toDouble() / span) * 100.0).roundToInt().coerceIn(0, 100)
    }
}
