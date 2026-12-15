package com.ilya.tvstream.shared.ui

import kotlin.math.abs

/**
 * Shared HSL thresholds and dark-theme normalization bounds for album cover accents
 * and deep atmospheric background washes across both TV and phone UIs.
 */
object CoverAccentMath {
    const val MIN_ACCENT_SATURATION = 0.22f
    const val MIN_NORM_ACCENT_SATURATION = 0.45f
    const val MAX_NORM_ACCENT_SATURATION = 0.72f
    const val MIN_NORM_ACCENT_LIGHTNESS = 0.62f
    const val MAX_NORM_ACCENT_LIGHTNESS = 0.74f

    const val MIN_AMBIENT_SATURATION = 0.16f
    const val MAX_AMBIENT_SATURATION = 0.44f
    const val MIN_AMBIENT_LIGHTNESS = 0.08f
    const val MAX_AMBIENT_LIGHTNESS = 0.22f
    const val MIN_CONTRASTING_HUE_DELTA_DEG = 45f
    const val MIN_CONTRASTING_CHROMA = 0.075f
    const val CONTRASTING_HUE_CLUSTER_DEG = 25f

    fun hueDistanceDeg(h1: Float, h2: Float): Float {
        val diff = abs(h1 - h2) % 360f
        return minOf(diff, 360f - diff)
    }

    fun hslChroma(hsl: FloatArray): Float {
        val s = hsl[1].coerceIn(0f, 1f)
        val l = hsl[2].coerceIn(0f, 1f)
        return 2f * s * minOf(l, 1f - l)
    }

    fun isEligibleContrastingAmbient(
        hsl: FloatArray,
        hsvSaturation: Float,
        accentHue: Float
    ): Boolean = hsl[1] >= MIN_ACCENT_SATURATION &&
        hsvSaturation >= 0.20f &&
        hsl[2] in 0.06f..0.88f &&
        hslChroma(hsl) >= MIN_CONTRASTING_CHROMA &&
        hueDistanceDeg(accentHue, hsl[0]) >= MIN_CONTRASTING_HUE_DELTA_DEG

    fun scoreContrastingAmbientCandidate(
        populationFraction: Float,
        hsl: FloatArray,
        accentHue: Float
    ): Float {
        if (populationFraction <= 0f) return 0f
        val hueSep = hueDistanceDeg(accentHue, hsl[0])
        val hueFactor = 0.70f + 0.30f * (hueSep / 180f)
        val satFactor = 0.50f + 0.50f * hsl[1].coerceIn(0f, 1f)
        val darkAmbientBonus = if (hsl[2] <= 0.45f) 1.25f else 1.0f
        return populationFraction * hueFactor * satFactor * darkAmbientBonus
    }

    fun isEligibleAccentHsl(hsl: FloatArray): Boolean =
        hsl[1] >= MIN_ACCENT_SATURATION && hsl[2] in 0.05f..0.96f

    fun normalizeAccentHsl(hsl: FloatArray) {
        hsl[1] = hsl[1].coerceIn(MIN_NORM_ACCENT_SATURATION, MAX_NORM_ACCENT_SATURATION)
        hsl[2] = hsl[2].coerceIn(MIN_NORM_ACCENT_LIGHTNESS, MAX_NORM_ACCENT_LIGHTNESS)
    }

    fun normalizeAmbientPrimaryHsl(hsl: FloatArray) {
        hsl[1] = hsl[1].coerceIn(MIN_AMBIENT_SATURATION, MAX_AMBIENT_SATURATION)
        hsl[2] = hsl[2].coerceIn(MIN_AMBIENT_LIGHTNESS, MAX_AMBIENT_LIGHTNESS)
    }

    fun normalizeAmbientSecondaryHsl(hsl: FloatArray) {
        hsl[1] = (hsl[1] * 0.72f).coerceIn(0.10f, 0.30f)
        hsl[2] = (hsl[2] * 0.70f).coerceIn(0.06f, MIN_AMBIENT_LIGHTNESS)
    }
}
