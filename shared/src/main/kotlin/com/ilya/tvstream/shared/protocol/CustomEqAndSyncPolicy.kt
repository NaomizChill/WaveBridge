package com.ilya.tvstream.shared.protocol

import kotlin.math.roundToInt

/**
 * Fixed 5-band parametric/shelving specification for WaveBridge Custom EQ.
 */
object CustomEqSpec {
    const val BAND_COUNT: Int = 5
    const val MIN_BAND_DB: Float = -12f
    const val MAX_BAND_DB: Float = 12f
    const val STEP_DB: Float = 0.5f
    const val PEAKING_Q: Double = 1.414
    const val SHELF_SLOPE: Double = 0.9

    val BAND_FREQUENCIES_HZ: List<Int> = listOf(60, 230, 910, 3_600, 10_000)
    val ZERO_BANDS_DB: List<Float> = listOf(0f, 0f, 0f, 0f, 0f)

    fun clampBandDb(value: Float): Float =
        if (value.isFinite()) value.coerceIn(MIN_BAND_DB, MAX_BAND_DB) else 0f

    fun quantizeStepDb(value: Float): Float {
        val clamped = clampBandDb(value)
        return ((clamped / STEP_DB).roundToInt() * STEP_DB).coerceIn(MIN_BAND_DB, MAX_BAND_DB)
    }

    fun normalizeBands(raw: List<Float>): List<Float> =
        List(BAND_COUNT) { idx -> clampBandDb(raw.getOrNull(idx) ?: 0f) }

    fun normalizeUiBands(raw: List<Float>): List<Float> =
        List(BAND_COUNT) { idx -> quantizeStepDb(raw.getOrNull(idx) ?: 0f) }
}

/**
 * Shared bounds & baseline math for manual Video A/V sync jitter buffer target offset.
 */
object VideoSyncPolicy {
    const val MIN_OFFSET_MS: Int = -20
    const val MAX_OFFSET_MS: Int = 160
    const val MIN_SAFE_VIDEO_TARGET_MS: Int = 20
    const val DEFAULT_LAN_VIDEO_TARGET_MS: Int = 40
    const val DEFAULT_BT_VIDEO_TARGET_MS: Int = 60

    fun clampOffsetMs(offsetMs: Int): Int = offsetMs.coerceIn(MIN_OFFSET_MS, MAX_OFFSET_MS)

    fun effectiveVideoTargetMs(isLanTransport: Boolean, offsetMs: Int): Int {
        val baseline = if (isLanTransport) DEFAULT_LAN_VIDEO_TARGET_MS else DEFAULT_BT_VIDEO_TARGET_MS
        return (baseline + clampOffsetMs(offsetMs)).coerceAtLeast(MIN_SAFE_VIDEO_TARGET_MS)
    }
}

/**
 * Shared bounds & step snapping for stereo L-R balance (-1.0 full left .. +1.0 full right).
 */
object StereoBalancePolicy {
    const val MIN_BALANCE: Float = -1.0f
    const val MAX_BALANCE: Float = 1.0f
    const val STEP_BALANCE: Float = 0.25f

    fun clamp(raw: Float): Float {
        if (!raw.isFinite()) return 0f
        val coerced = raw.coerceIn(MIN_BALANCE, MAX_BALANCE)
        return if (kotlin.math.abs(coerced) < 0.01f) 0f else coerced
    }

    fun step(current: Float, delta: Float): Float {
        val raw = clamp(current) + delta
        val snapped = (raw / STEP_BALANCE).roundToInt() * STEP_BALANCE
        return clamp(snapped)
    }
}
