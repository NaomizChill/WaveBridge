package com.ilya.tvstream.shared.ui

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
