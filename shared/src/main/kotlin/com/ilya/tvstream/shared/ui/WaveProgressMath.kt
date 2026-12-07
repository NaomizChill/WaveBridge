package com.ilya.tvstream.shared.ui

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sin

/**
 * Shared math for wavy progress indicators and timeline seeking.
 * Enables single periodic Path construction per layout size without per-frame sin() or Path allocations.
 */
object WaveProgressMath {
    const val TWO_PI: Float = (2.0 * PI).toFloat()
    private const val STEP_BASE_MS: Long = 10_000L
    private const val STEP_MEDIUM_MS: Long = 20_000L
    private const val STEP_FAST_MS: Long = 30_000L

    fun shouldAnimateWave(isPlaying: Boolean, durationMs: Long, isAmbient: Boolean = false): Boolean =
        isPlaying && durationMs > 0L && !isAmbient

    fun phaseShiftPx(phaseRad: Float, wavelengthPx: Float): Float {
        if (wavelengthPx <= 0f) return 0f
        var wrapped = (phaseRad / TWO_PI) % 1f
        if (wrapped < 0f) wrapped += 1f
        return wrapped * wavelengthPx
    }

    inline fun forEachPeriodicWavePoint(
        widthPx: Float,
        wavelengthPx: Float,
        amplitudePx: Float,
        centerY: Float,
        samplesPerWave: Int = 16,
        onPoint: (x: Float, y: Float, isFirst: Boolean) -> Unit
    ) {
        if (widthPx <= 0f || wavelengthPx <= 0f || samplesPerWave <= 0) return
        val stepPx = wavelengthPx / samplesPerWave.toFloat()
        val startX = -stepPx
        val endX = widthPx + wavelengthPx + stepPx
        var x = startX
        var idx = 0
        while (x <= endX + 0.001f) {
            val angle = (x / wavelengthPx) * TWO_PI
            val y = centerY + sin(angle.toDouble()).toFloat() * amplitudePx
            onPoint(x, y, idx == 0)
            idx++
            x = startX + idx * stepPx
        }
    }

    fun clampSeekPositionMs(targetMs: Long, durationMs: Long): Long =
        if (durationMs <= 0L) 0L else targetMs.coerceIn(0L, durationMs)

    fun positionFromFraction(fraction: Float, durationMs: Long): Long =
        if (durationMs <= 0L) 0L else (fraction.coerceIn(0f, 1f) * durationMs.toFloat()).toLong().coerceIn(0L, durationMs)

    fun stepSeekPositionMs(
        currentMs: Long,
        durationMs: Long,
        direction: Int,
        consecutiveSteps: Int
    ): Long {
        if (durationMs <= 0L || direction == 0) return clampSeekPositionMs(currentMs, durationMs)
        val rawStep = when {
            consecutiveSteps >= 3 -> STEP_FAST_MS
            consecutiveSteps == 2 -> STEP_MEDIUM_MS
            else -> STEP_BASE_MS
        }
        val stepMs = if (durationMs < 20_000L) {
            minOf(rawStep, (durationMs / 4L).coerceAtLeast(1_000L))
        } else {
            rawStep
        }
        val signedDelta = if (direction > 0) stepMs else -stepMs
        return clampSeekPositionMs(currentMs + signedDelta, durationMs)
    }

    fun smoothWaveMidpoint(p0: Float, p1: Float): Float = (p0 + p1) * 0.5f

    fun isNearZero(value: Float): Boolean = abs(value) < 0.02f

    data class WavyBarGeometry(
        val trackStartPx: Float,
        val trackEndPx: Float,
        val thumbCenterPx: Float,
        val activeStartPx: Float,
        val activeEndPx: Float
    ) {
        val activeWidthPx: Float
            get() = (activeEndPx - activeStartPx).coerceAtLeast(0f)
    }

    fun computeWavyBarGeometry(
        widthPx: Float,
        progress: Float,
        thumbRadiusPx: Float
    ): WavyBarGeometry {
        val safeWidth = widthPx.takeIf { !it.isNaN() }?.coerceAtLeast(0f) ?: 0f
        if (safeWidth <= 0f) {
            return WavyBarGeometry(
                trackStartPx = 0f,
                trackEndPx = 0f,
                thumbCenterPx = 0f,
                activeStartPx = 0f,
                activeEndPx = 0f
            )
        }
        val clamped = progress.takeIf { !it.isNaN() }?.coerceIn(0f, 1f) ?: 0f
        val safeThumbR = thumbRadiusPx.takeIf { !it.isNaN() }?.coerceAtLeast(0f)?.coerceAtMost(safeWidth * 0.5f) ?: 0f
        val trackStart = safeThumbR
        val trackEnd = (safeWidth - safeThumbR).coerceAtLeast(trackStart)
        val thumbX = trackStart + (trackEnd - trackStart) * clamped
        return WavyBarGeometry(
            trackStartPx = trackStart,
            trackEndPx = trackEnd,
            thumbCenterPx = thumbX,
            activeStartPx = trackStart,
            activeEndPx = thumbX
        )
    }

    fun touchFractionForX(
        x: Float,
        widthPx: Float,
        thumbRadiusPx: Float
    ): Float {
        if (widthPx.isNaN() || widthPx <= 0f || x.isNaN()) return 0f
        val safeThumbR = thumbRadiusPx.takeIf { !it.isNaN() }?.coerceAtLeast(0f)?.coerceAtMost(widthPx * 0.5f) ?: 0f
        val trackStart = safeThumbR
        val trackEnd = (widthPx - safeThumbR).coerceAtLeast(trackStart)
        val span = trackEnd - trackStart
        if (span <= 0.001f) {
            return (x / widthPx).coerceIn(0f, 1f)
        }
        return ((x - trackStart) / span).coerceIn(0f, 1f)
    }

    fun doesWaveFitInsideThumb(
        amplitudeDp: Float,
        strokeWidthDp: Float,
        thumbRadiusDp: Float
    ): Boolean = (amplitudeDp + strokeWidthDp * 0.5f) < thumbRadiusDp

    fun shouldDrawActiveTrack(activeWidthPx: Float, thumbRadiusPx: Float): Boolean {
        if (activeWidthPx.isNaN() || thumbRadiusPx.isNaN()) return false
        return activeWidthPx > thumbRadiusPx.coerceAtLeast(0f) + 0.5f
    }

    fun activeWaveAmplitudeScale(
        activeWidthPx: Float,
        thumbRadiusPx: Float,
        wavelengthPx: Float
    ): Float {
        if (activeWidthPx.isNaN() || thumbRadiusPx.isNaN() || wavelengthPx.isNaN()) return 0f
        val safeThumb = thumbRadiusPx.coerceAtLeast(0f)
        val visibleTailPx = (activeWidthPx - safeThumb).coerceAtLeast(0f)
        if (visibleTailPx <= 0.5f) return 0f
        val rampSpanPx = maxOf(wavelengthPx.coerceAtLeast(1f) * 1.15f, safeThumb * 2.5f, 1f)
        val t = (visibleTailPx / rampSpanPx).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    fun extraWaveWidthPx(wavelengthPx: Float): Int =
        ceil(wavelengthPx.coerceAtLeast(1f)).toInt().coerceAtLeast(1)

    fun resolveWaveTranslationXPx(
        ampFraction: Float,
        currentPhaseRad: Float?,
        lastPhaseHolder: FloatArray,
        wavelengthPx: Float
    ): Float {
        if (isNearZero(ampFraction)) return 0f
        val rawPhase = currentPhaseRad?.also { lastPhaseHolder[0] = it } ?: lastPhaseHolder[0]
        return -phaseShiftPx(rawPhase, wavelengthPx.coerceAtLeast(1f))
    }

    fun resolveWaveRenderScale(
        trackWidthPx: Float,
        progress: Float,
        thumbRadiusPx: Float,
        wavelengthPx: Float,
        maxAmplitudePx: Float,
        animFraction: Float
    ): Float {
        if (maxAmplitudePx <= 0f) return 0f
        val geom = computeWavyBarGeometry(
            widthPx = trackWidthPx,
            progress = progress,
            thumbRadiusPx = thumbRadiusPx
        )
        val startScale = activeWaveAmplitudeScale(
            activeWidthPx = geom.activeWidthPx,
            thumbRadiusPx = thumbRadiusPx,
            wavelengthPx = wavelengthPx
        )
        val ampFrac = animFraction.coerceIn(0f, 1f) * startScale
        return when {
            isNearZero(ampFrac) -> 0f
            ampFrac >= 0.99f -> 1f
            else -> ampFrac
        }
    }
}
