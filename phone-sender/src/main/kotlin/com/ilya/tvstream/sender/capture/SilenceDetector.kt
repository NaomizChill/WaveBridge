package com.ilya.tvstream.sender.capture

import kotlin.math.sqrt

enum class SilenceDecision {
    SEND_AUDIO,
    SEND_SILENCE_DTX,
    SKIP
}

/**
 * -66 dBFS silence detector with 400ms holdover and 200ms DTX heartbeat cadence.
 */
class SilenceDetector(
    private val silenceThresholdRms: Double = 16.5, // ~ -66 dBFS in 16-bit PCM
    private val holdoverMs: Long = 400L,
    private val dtxIntervalMs: Long = 200L
) {
    private var silenceStartMs: Long = 0L
    private var lastDtxSentMs: Long = 0L

    fun reset() {
        silenceStartMs = 0L
        lastDtxSentMs = 0L
    }

    fun evaluate(
        pcm: ShortArray,
        durationMs: Int,
        nowMs: Long,
        holdoverOverrideMs: Long? = null
    ): SilenceDecision {
        val effectiveHoldoverMs = holdoverOverrideMs ?: holdoverMs
        if (pcm.isEmpty()) return evaluateSilentTimestamp(nowMs, effectiveHoldoverMs)
        var sumSq = 0.0
        for (s in pcm) {
            val d = s.toDouble()
            sumSq += d * d
        }
        val rms = sqrt(sumSq / pcm.size.toDouble())
        return if (rms > silenceThresholdRms) {
            silenceStartMs = 0L
            lastDtxSentMs = 0L
            SilenceDecision.SEND_AUDIO
        } else {
            evaluateSilentTimestamp(nowMs, effectiveHoldoverMs)
        }
    }

    private fun evaluateSilentTimestamp(nowMs: Long, effectiveHoldoverMs: Long): SilenceDecision {
        if (silenceStartMs == 0L) {
            silenceStartMs = nowMs
            return SilenceDecision.SEND_AUDIO
        }
        if (nowMs - silenceStartMs < effectiveHoldoverMs) {
            return SilenceDecision.SEND_AUDIO
        }
        return if (lastDtxSentMs == 0L || nowMs - lastDtxSentMs >= dtxIntervalMs) {
            lastDtxSentMs = nowMs
            SilenceDecision.SEND_SILENCE_DTX
        } else {
            SilenceDecision.SKIP
        }
    }
}
