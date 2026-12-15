package com.ilya.tvstream.shared.audio

import com.ilya.tvstream.shared.protocol.AudioFrameFlags
import com.ilya.tvstream.shared.protocol.LatencyProfile
import com.ilya.tvstream.shared.protocol.VideoSyncPolicy
import java.util.TreeMap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class JitterBufferStats(
    val currentFillMs: Int,
    val targetMs: Int,
    val lateDrops: Long,
    val concealedFrames: Long,
    val underruns: Long,
    val driftAdjustments: Long
)

private data class BufferedFrame(
    val seq: Long,
    val pcm: ShortArray,
    val durationMs: Int,
    val flags: Int
)

/**
 * Ordered adaptive jitter buffer with:
 * - profile-based priming targets (MUSIC 160ms, VIDEO LAN 40ms, VIDEO BT 60ms)
 * - dynamic burst expansion & clean-window decay
 * - duplicate handover seq suppression
 * - sustained crystal clock-skew trim/stretch compensation
 * - 5ms anti-click fade-in and 10ms retained-tail underrun fade-out
 */
class AdaptiveJitterBuffer(
    val sampleRateHz: Int = 48_000,
    val channels: Int = 2,
    private val clockElapsedMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val onDiagEvent: ((String) -> Unit)? = null
) {
    private val queue = TreeMap<Long, BufferedFrame>()

    private var profile: LatencyProfile = LatencyProfile.MUSIC
    private var isLanTransport: Boolean = false
    private var videoSyncOffsetMs: Int = 0
    private var baseTargetMs: Int = 160
    private var maxTargetMs: Int = 240
    private var decayWindowMs: Long = 20_000L
    private var targetMs: Int = 160

    private var primed: Boolean = false
    private var nextExpectedSeq: Long = 0L
    private var bufferedDurationMs: Int = 0
    private var lastFrameDurationMs: Int = 20

    private var lateDrops: Long = 0L
    private var concealedFrames: Long = 0L
    private var underruns: Long = 0L
    private var driftAdjustments: Long = 0L

    private var cleanElapsedMs: Long = 0L
    private var highFillElapsedMs: Long = 0L
    private var isDriftTrimming: Boolean = false
    private var lowFillElapsedMs: Long = 0L
    private var driftCooldownRemainingMs: Long = 0L
    private var needsFadeIn: Boolean = true
    private var inSilenceDtxMode: Boolean = false
    private var consecutiveEmptyMisses: Int = 0
    private var resumePrimeThresholdMs: Int? = null
    private var lastDiagLogElapsedMs: Long = Long.MIN_VALUE / 2

    private val fadeSamplesPerCh: Int = (sampleRateHz * 5) / 1000 // 5ms = 240 samples @ 48kHz
    private val tailSamplesCapacity: Int = ((sampleRateHz * 10) / 1000) * channels // 10ms stereo tail
    private var retainedTail: ShortArray = ShortArray(tailSamplesCapacity)
    private var hasRetainedTail: Boolean = false
    private val pcmPool = ArrayDeque<ShortArray>(MAX_POOL_SIZE)

    @Synchronized
    fun configure(profile: LatencyProfile, isLanTransport: Boolean, videoSyncOffsetMs: Int = 0) {
        this.profile = profile
        this.isLanTransport = isLanTransport
        this.videoSyncOffsetMs = VideoSyncPolicy.clampOffsetMs(videoSyncOffsetMs)
        when (profile) {
            LatencyProfile.MUSIC -> {
                baseTargetMs = 160
                maxTargetMs = 380
                decayWindowMs = 75_000L
            }
            LatencyProfile.VIDEO -> {
                baseTargetMs = VideoSyncPolicy.effectiveVideoTargetMs(isLanTransport, this.videoSyncOffsetMs)
                val defaultMax = if (isLanTransport) 90 else 120
                val burstHeadroom = if (isLanTransport) 50 else 60
                maxTargetMs = max(defaultMax, baseTargetMs + burstHeadroom)
                decayWindowMs = 15_000L
            }
        }
        targetMs = baseTargetMs
        cleanElapsedMs = 0L
        highFillElapsedMs = 0L
        isDriftTrimming = false
        lowFillElapsedMs = 0L
        driftCooldownRemainingMs = 0L
    }

    @Synchronized
    fun updateVideoSyncOffset(offsetMs: Int) {
        configure(profile, isLanTransport, offsetMs)
    }

    @Synchronized
    fun reset() {
        clearQueueReturningToPool()
        primed = false
        nextExpectedSeq = 0L
        bufferedDurationMs = 0
        lateDrops = 0L
        concealedFrames = 0L
        underruns = 0L
        driftAdjustments = 0L
        cleanElapsedMs = 0L
        highFillElapsedMs = 0L
        isDriftTrimming = false
        lowFillElapsedMs = 0L
        driftCooldownRemainingMs = 0L
        needsFadeIn = true
        inSilenceDtxMode = false
        resumePrimeThresholdMs = null
        consecutiveEmptyMisses = 0
        lastDiagLogElapsedMs = Long.MIN_VALUE / 2
        hasRetainedTail = false
        retainedTail.fill(0)
        targetMs = baseTargetMs
    }

    @Synchronized
    fun pushDecodedFrame(
        seq: Long,
        pcm: ShortArray,
        durationMs: Int,
        flags: Int,
        sampleCount: Int = pcm.size
    ) {
        val validCount = sampleCount.coerceIn(0, pcm.size)
        val clampedDur = durationMs.coerceIn(1, 60)
        val isSilenceFrame = (flags and AudioFrameFlags.SILENCE_DTX) != 0 || validCount == 0

        if (!isSilenceFrame && inSilenceDtxMode) {
            // Transitioning out of DTX silence: discard stale queued silence & prime quickly from active audio
            inSilenceDtxMode = false
            clearQueueReturningToPool()
            bufferedDurationMs = 0
            primed = false
            needsFadeIn = true
            resumePrimeThresholdMs = min(targetMs, FAST_RESUME_PRIME_MS)
        }

        if ((flags and AudioFrameFlags.DISCONTINUITY) != 0) {
            clearQueueReturningToPool()
            primed = false
            needsFadeIn = true
            bufferedDurationMs = 0
            inSilenceDtxMode = isSilenceFrame
            resumePrimeThresholdMs = null
            isDriftTrimming = false
            highFillElapsedMs = 0L
            lowFillElapsedMs = 0L
            driftCooldownRemainingMs = 0L
        }

        if (primed && seq < nextExpectedSeq) {
            if (!isSilenceFrame) {
                lateDrops++
                maybeEmitDiagEvent("lateDrop")
            }
            return
        }
        if (queue.containsKey(seq)) {
            return
        }
        val storedPcm = if (validCount == 0) {
            EMPTY_SHORTS
        } else {
            borrowPcm(validCount).also { pcm.copyInto(it, startIndex = 0, endIndex = validCount) }
        }
        queue[seq] = BufferedFrame(seq, storedPcm, clampedDur, flags)
        bufferedDurationMs += clampedDur
        trimOverflowAtHardCap(maxQueueMs = max(targetMs * HARD_QUEUE_CAP_MULTIPLIER, MIN_HARD_QUEUE_CAP_MS))
    }

    private fun trimOverflowAtHardCap(maxQueueMs: Int) {
        while (bufferedDurationMs > maxQueueMs && queue.size > 1) {
            val firstEntry = queue.entries.iterator().next()
            val first = firstEntry.value
            queue.remove(first.seq)
            bufferedDurationMs = max(0, bufferedDurationMs - first.durationMs)
            if (first.pcm.isEmpty() || queue.size < 2) {
                recyclePcm(first.pcm)
                nextExpectedSeq = queue.keys.first()
                driftAdjustments++
                continue
            }
            var lastTrimmed: BufferedFrame? = null
            while (bufferedDurationMs + first.durationMs > maxQueueMs && queue.size > 1) {
                val nextEntry = queue.entries.iterator().next().value
                if (nextEntry.pcm.isEmpty()) break
                queue.remove(nextEntry.seq)
                bufferedDurationMs = max(0, bufferedDurationMs - nextEntry.durationMs)
                lastTrimmed?.let { recyclePcm(it.pcm) }
                lastTrimmed = nextEntry
            }
            val bridgeTarget = lastTrimmed
            if (bridgeTarget != null) {
                crossfadeDropJoinInPlace(first.pcm, bridgeTarget.pcm)
                recyclePcm(bridgeTarget.pcm)
                queue[bridgeTarget.seq] = BufferedFrame(
                    seq = bridgeTarget.seq,
                    pcm = first.pcm,
                    durationMs = bridgeTarget.durationMs,
                    flags = first.flags and AudioFrameFlags.DISCONTINUITY.inv()
                )
                bufferedDurationMs += bridgeTarget.durationMs
                nextExpectedSeq = bridgeTarget.seq
            } else {
                recyclePcm(first.pcm)
                nextExpectedSeq = queue.keys.first()
            }
            driftAdjustments++
        }
    }

    @Synchronized
    fun pollFrame(): ShortArray? = pollFrameInternal(null)

    @Synchronized
    fun pollFrame(outBuffer: ShortArray?): ShortArray? = pollFrameInternal(outBuffer)

    private fun pollFrameInternal(outBuffer: ShortArray?): ShortArray? {
        if (!primed) {
            if (inSilenceDtxMode) {
                val first = queue.entries.firstOrNull()?.value
                if (first != null && ((first.flags and AudioFrameFlags.SILENCE_DTX) != 0 || first.pcm.isEmpty())) {
                    queue.remove(first.seq)
                    bufferedDurationMs = max(0, bufferedDurationMs - first.durationMs)
                    nextExpectedSeq = first.seq + 1
                    trackCleanPlayback(first.durationMs)
                    recyclePcm(first.pcm)
                }
                return null
            }
            val primeGoalMs = resumePrimeThresholdMs ?: targetMs
            if (bufferedDurationMs < primeGoalMs || queue.isEmpty()) {
                return null
            }
            primed = true
            resumePrimeThresholdMs = null
            consecutiveEmptyMisses = 0
            nextExpectedSeq = queue.firstKey()
            needsFadeIn = true
        }

        val frame = queue.remove(nextExpectedSeq)
        if (frame != null) {
            consecutiveEmptyMisses = 0
            bufferedDurationMs -= frame.durationMs
            lastFrameDurationMs = frame.durationMs
            nextExpectedSeq++

            if ((frame.flags and AudioFrameFlags.SILENCE_DTX) != 0 || frame.pcm.isEmpty()) {
                inSilenceDtxMode = true
                isDriftTrimming = false
                highFillElapsedMs = 0L
                lowFillElapsedMs = 0L
                driftCooldownRemainingMs = 0L
                hasRetainedTail = false
                retainedTail.fill(0)
                needsFadeIn = false
                trackCleanPlayback(frame.durationMs)
                val silenceOut = acquireOutBuffer(samplesCount(frame.durationMs), outBuffer)
                silenceOut.fill(0)
                recyclePcm(frame.pcm)
                return silenceOut
            }

            inSilenceDtxMode = false
            if (driftCooldownRemainingMs > 0L) {
                driftCooldownRemainingMs = max(0L, driftCooldownRemainingMs - frame.durationMs)
            }

            // Sustained crystal clock skew compensation with hysteresis and rate-limited cooldown.
            // Never drops consecutive frames; exits trimming while preserving safety headroom above targetMs.
            val trimTriggerThresholdMs = targetMs + max(120, frame.durationMs * 6)
            val trimStopThresholdMs = targetMs + max(20, frame.durationMs)
            val lowFillThresholdMs = max(0, targetMs - frame.durationMs * 2)

            var skippedFrame: BufferedFrame? = null
            var requeuedFrame = false

            if (bufferedDurationMs > trimTriggerThresholdMs || (isDriftTrimming && bufferedDurationMs > trimStopThresholdMs)) {
                highFillElapsedMs += frame.durationMs
                lowFillElapsedMs = 0L
                if (!isDriftTrimming && highFillElapsedMs >= DRIFT_TRIGGER_WINDOW_MS) {
                    isDriftTrimming = true
                }
                if (isDriftTrimming && driftCooldownRemainingMs <= 0L) {
                    val candidate = queue[nextExpectedSeq]
                    if (candidate != null && (candidate.flags and AudioFrameFlags.SILENCE_DTX) == 0 && candidate.pcm.isNotEmpty()) {
                        queue.remove(nextExpectedSeq)
                        bufferedDurationMs -= candidate.durationMs
                        nextExpectedSeq++
                        driftAdjustments++
                        driftCooldownRemainingMs = DRIFT_COOLDOWN_MS
                        skippedFrame = candidate
                    }
                }
            } else if (bufferedDurationMs <= lowFillThresholdMs) {
                isDriftTrimming = false
                highFillElapsedMs = 0L
                lowFillElapsedMs += frame.durationMs
                // Slow-sender drift compensation: re-hold one frame gently with cooldown to avoid underrun
                if (lowFillElapsedMs >= DRIFT_TRIGGER_WINDOW_MS && driftCooldownRemainingMs <= 0L) {
                    lowFillElapsedMs = 0L
                    driftCooldownRemainingMs = DRIFT_COOLDOWN_MS
                    driftAdjustments++
                    nextExpectedSeq = frame.seq
                    queue[frame.seq] = frame.copy(flags = frame.flags and AudioFrameFlags.DISCONTINUITY.inv())
                    bufferedDurationMs += frame.durationMs
                    requeuedFrame = true
                }
            } else {
                isDriftTrimming = false
                highFillElapsedMs = 0L
                lowFillElapsedMs = 0L
            }

            val out = acquireOutBuffer(frame.pcm.size, outBuffer)
            frame.pcm.copyInto(out)
            if (skippedFrame != null) {
                crossfadeDropJoinInPlace(out, skippedFrame.pcm)
                recyclePcm(skippedFrame.pcm)
            }
            if (requeuedFrame) {
                crossfadeRepeatJoinInPlace(frame.pcm)
            }
            if (needsFadeIn || (frame.flags and AudioFrameFlags.DISCONTINUITY) != 0) {
                applyFadeIn(out)
                needsFadeIn = false
            }
            captureRetainedTail(out)
            trackCleanPlayback(frame.durationMs)
            if (!requeuedFrame) {
                recyclePcm(frame.pcm)
            }
            return out
        }

        // Queue empty during DTX silence; return null without raising loss counters or target buffer
        if (inSilenceDtxMode && queue.isEmpty()) {
            return null
        }

        // Frame missing at nextExpectedSeq
        cleanElapsedMs = 0L
        highFillElapsedMs = 0L
        lowFillElapsedMs = 0L
        isDriftTrimming = false

        if (queue.isNotEmpty() && queue.firstKey() > nextExpectedSeq) {
            // Burst gap with future frames present: conceal one frame and expand target
            consecutiveEmptyMisses = 0
            concealedFrames++
            expandTarget()
            maybeEmitDiagEvent("gapConceal")
            nextExpectedSeq++
            needsFadeIn = true
            return emitTaperedTail(lastFrameDurationMs, outBuffer)
        }

        // Queue empty: conceal up to MAX_EMPTY_GRACE_MISSES without dropping primed=true
        // so brief Wi-Fi jitter packets resume immediately without a 160-240ms re-prime stall.
        consecutiveEmptyMisses++
        if (consecutiveEmptyMisses <= MAX_EMPTY_GRACE_MISSES) {
            if (consecutiveEmptyMisses == 1) {
                underruns++
            }
            concealedFrames++
            if (consecutiveEmptyMisses >= 2) {
                expandTarget()
            }
            maybeEmitDiagEvent(if (consecutiveEmptyMisses == 1) "underrun" else "emptyConceal")
            needsFadeIn = true
            return emitTaperedTail(lastFrameDurationMs, outBuffer)
        }
        expandTarget()
        maybeEmitDiagEvent("starvationReprime")
        needsFadeIn = true
        primed = false
        resumePrimeThresholdMs = min(targetMs, FAST_RESUME_PRIME_MS)
        return null
    }

    @Synchronized
    fun stats(): JitterBufferStats = JitterBufferStats(
        currentFillMs = bufferedDurationMs,
        targetMs = targetMs,
        lateDrops = lateDrops,
        concealedFrames = concealedFrames,
        underruns = underruns,
        driftAdjustments = driftAdjustments
    )

    private fun trackCleanPlayback(durationMs: Int) {
        cleanElapsedMs += durationMs
        if (cleanElapsedMs >= decayWindowMs && targetMs > baseTargetMs) {
            targetMs = max(baseTargetMs, targetMs - 20)
            cleanElapsedMs = 0L
        }
    }

    private fun expandTarget() {
        targetMs = min(maxTargetMs, targetMs + 20)
    }

    private fun maybeEmitDiagEvent(event: String) {
        val cb = onDiagEvent ?: return
        val now = clockElapsedMs()
        if ((now - lastDiagLogElapsedMs) < DIAG_LOG_THROTTLE_MS) return
        lastDiagLogElapsedMs = now
        cb(
            "event=$event fillMs=$bufferedDurationMs targetMs=$targetMs underruns=$underruns " +
                "concealed=$concealedFrames lateDrops=$lateDrops drift=$driftAdjustments"
        )
    }

    private fun samplesCount(durationMs: Int): Int = ((sampleRateHz * durationMs) / 1000) * channels

    private fun applyFadeIn(pcm: ShortArray) {
        val frames = min(fadeSamplesPerCh, pcm.size / channels)
        if (frames <= 1) return
        for (i in 0 until frames) {
            val gain = i.toFloat() / frames.toFloat()
            val base = i * channels
            for (ch in 0 until channels) {
                pcm[base + ch] = (pcm[base + ch] * gain).roundToInt().toShort()
            }
        }
    }

    private fun captureRetainedTail(pcm: ShortArray) {
        val copyLen = min(tailSamplesCapacity, pcm.size)
        if (copyLen == 0) return
        val start = pcm.size - copyLen
        pcm.copyInto(retainedTail, destinationOffset = 0, startIndex = start, endIndex = pcm.size)
        if (copyLen < tailSamplesCapacity) {
            retainedTail.fill(0, fromIndex = copyLen, toIndex = tailSamplesCapacity)
        }
        hasRetainedTail = true
    }

    private fun borrowPcm(size: Int): ShortArray {
        val it = pcmPool.iterator()
        while (it.hasNext()) {
            val candidate = it.next()
            if (candidate.size == size) {
                it.remove()
                return candidate
            }
        }
        return ShortArray(size)
    }

    private fun recyclePcm(arr: ShortArray) {
        if (arr.isNotEmpty() && pcmPool.size < MAX_POOL_SIZE) {
            pcmPool.addLast(arr)
        }
    }

    private fun clearQueueReturningToPool() {
        for (frame in queue.values) {
            recyclePcm(frame.pcm)
        }
        queue.clear()
    }

    private fun acquireOutBuffer(neededSize: Int, reuseBuffer: ShortArray?): ShortArray =
        if (reuseBuffer != null && reuseBuffer.size == neededSize) reuseBuffer else ShortArray(neededSize)

    private fun emitTaperedTail(durationMs: Int, reuseBuffer: ShortArray?): ShortArray {
        val needed = samplesCount(durationMs)
        val out = acquireOutBuffer(needed, reuseBuffer)
        if (!hasRetainedTail) {
            out.fill(0)
            return out
        }
        val totalFrames = out.size / channels
        val tailFrames = min(totalFrames, tailSamplesCapacity / channels)
        if (tailFrames <= 1) {
            out.fill(0)
            return out
        }
        for (i in 0 until tailFrames) {
            // Smooth linear decay from ~1.0 to 0.0 at final sample
            val gain = 1.0f - (i.toFloat() / (tailFrames - 1).toFloat())
            val base = i * channels
            for (ch in 0 until channels) {
                out[base + ch] = (retainedTail[base + ch] * gain).roundToInt().toShort()
            }
        }
        val writtenSamples = tailFrames * channels
        if (writtenSamples < out.size) {
            out.fill(0, fromIndex = writtenSamples, toIndex = out.size)
        }
        hasRetainedTail = false
        retainedTail.fill(0)
        return out
    }

    private fun crossfadeDropJoinInPlace(out: ShortArray, skippedPcm: ShortArray) {
        // Blend final 5ms of skipped into tail of out so sample join has no step transient
        val fadeFrames = min(fadeSamplesPerCh, min(out.size, skippedPcm.size) / channels)
        if (fadeFrames <= 1) return
        val mergeStart = out.size - fadeFrames * channels
        val skipStart = skippedPcm.size - fadeFrames * channels
        for (i in 0 until fadeFrames) {
            val alpha = i.toFloat() / fadeFrames.toFloat()
            for (ch in 0 until channels) {
                val a = out[mergeStart + i * channels + ch].toFloat()
                val b = skippedPcm[skipStart + i * channels + ch].toFloat()
                out[mergeStart + i * channels + ch] = (a * (1f - alpha) + b * alpha).roundToInt().toShort()
            }
        }
    }

    private fun crossfadeRepeatJoinInPlace(pcm: ShortArray) {
        // Blend leading 5ms of the requeued duplicate from the previous tail so both joins are step-free
        val totalFrames = pcm.size / channels
        val fadeFrames = min(fadeSamplesPerCh, totalFrames / 2)
        if (fadeFrames <= 1) return
        val lastFrame = totalFrames - 1
        for (i in 0 until fadeFrames) {
            val alpha = 0.5f * (1f - kotlin.math.cos(kotlin.math.PI * i.toDouble() / fadeFrames.toDouble()).toFloat())
            val headIdx = i * channels
            // Walk backward from lastFrame so play2[0] (alpha=0) matches play1[lastFrame] with zero step jump.
            val tailIdx = (lastFrame - i) * channels
            for (ch in 0 until channels) {
                val prevTail = pcm[tailIdx + ch].toFloat()
                val head = pcm[headIdx + ch].toFloat()
                pcm[headIdx + ch] = (prevTail * (1f - alpha) + head * alpha).roundToInt().toShort()
            }
        }
    }

    companion object {
        private const val FAST_RESUME_PRIME_MS = 40
        private const val HARD_QUEUE_CAP_MULTIPLIER = 3
        private const val MIN_HARD_QUEUE_CAP_MS = 120
        private const val DRIFT_TRIGGER_WINDOW_MS = 24_000L
        private const val DRIFT_COOLDOWN_MS = 2_400L
        private const val MAX_EMPTY_GRACE_MISSES = 3
        private const val MAX_POOL_SIZE = 24
        private const val DIAG_LOG_THROTTLE_MS = 2_500L
        private val EMPTY_SHORTS = ShortArray(0)
    }
}
