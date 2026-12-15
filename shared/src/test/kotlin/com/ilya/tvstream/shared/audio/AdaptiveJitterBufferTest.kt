package com.ilya.tvstream.shared.audio

import com.ilya.tvstream.shared.protocol.AudioFrameFlags
import com.ilya.tvstream.shared.protocol.LatencyProfile
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveJitterBufferTest {

    private fun filledFrame(samplesPerChannel: Int, value: Short): ShortArray =
        ShortArray(samplesPerChannel * 2) { value }

    @Test
    fun startupGateWaitsForProfileTargetDepth() {
        // VIDEO LAN (10ms frames -> target 40ms)
        val lanVideoBuf = AdaptiveJitterBuffer().apply {
            configure(LatencyProfile.VIDEO, isLanTransport = true)
        }
        repeat(3) { seq ->
            lanVideoBuf.pushDecodedFrame(seq.toLong(), filledFrame(480, (1000 + seq).toShort()), 10, AudioFrameFlags.RAW_PCM_10MS)
            assertNull("Should wait until 40ms primed", lanVideoBuf.pollFrame())
        }
        lanVideoBuf.pushDecodedFrame(3L, filledFrame(480, 1003), 10, AudioFrameFlags.RAW_PCM_10MS)
        val first = lanVideoBuf.pollFrame()
        assertNotNull("Should start playout once 40ms reached", first)

        // MUSIC BT (20ms frames -> target 160ms = 8 frames)
        val musicBuf = AdaptiveJitterBuffer().apply {
            configure(LatencyProfile.MUSIC, isLanTransport = false)
        }
        repeat(7) { seq ->
            musicBuf.pushDecodedFrame(seq.toLong(), filledFrame(960, 500), 20, 0)
            assertNull("Music should wait for 160ms priming", musicBuf.pollFrame())
        }
        musicBuf.pushDecodedFrame(7L, filledFrame(960, 500), 20, 0)
        assertNotNull(musicBuf.pollFrame())
        assertEquals(160, musicBuf.stats().targetMs)
    }

    @Test
    fun reordersOutOfOrderAndDropsDuplicateSeqDuringHandover() {
        val buf = AdaptiveJitterBuffer().apply {
            configure(LatencyProfile.VIDEO, isLanTransport = false) // 60ms = 3x20ms frames
        }
        buf.pushDecodedFrame(0L, filledFrame(960, 100), 20, AudioFrameFlags.DISCONTINUITY)
        buf.pushDecodedFrame(1L, filledFrame(960, 200), 20, 0)
        buf.pushDecodedFrame(3L, filledFrame(960, 400), 20, 0) // out of order
        buf.pushDecodedFrame(2L, filledFrame(960, 300), 20, 0)
        buf.pushDecodedFrame(2L, filledFrame(960, 9999), 20, 0) // duplicate handover packet

        val out0 = buf.pollFrame()!!
        val out1 = buf.pollFrame()!!
        val out2 = buf.pollFrame()!!
        val out3 = buf.pollFrame()!!

        // End of out0 has passed fade-in (240 stereo pairs = 480 shorts), should match 100
        assertEquals(100.toShort(), out0.last())
        assertEquals(200.toShort(), out1.last())
        assertEquals(300.toShort(), out2.last())
        assertEquals(400.toShort(), out3.last())
    }

    @Test
    fun expandsOnLossBurstAndDecaysAfterCleanWindow() {
        val buf = AdaptiveJitterBuffer().apply {
            configure(LatencyProfile.VIDEO, isLanTransport = false) // starts at 60ms, cap 120ms
        }
        buf.pushDecodedFrame(0L, filledFrame(960, 500), 20, 0)
        buf.pushDecodedFrame(1L, filledFrame(960, 500), 20, 0)
        buf.pushDecodedFrame(2L, filledFrame(960, 500), 20, 0)
        assertNotNull(buf.pollFrame()) // seq 0

        // Drop seq 3 -> jump to seq 4
        buf.pushDecodedFrame(4L, filledFrame(960, 500), 20, 0)
        buf.pollFrame() // seq 1
        buf.pollFrame() // seq 2
        // Polling seq 3 triggers concealment + target expansion (60 -> 80ms)
        buf.pollFrame()

        val afterBurst = buf.stats()
        assertTrue("Expected concealedFrames > 0", afterBurst.concealedFrames > 0)
        assertEquals(80, afterBurst.targetMs)

        // Consume seq 4 before clean run
        buf.pollFrame()

        // Feed 900 clean 20ms frames (18 seconds > 15s decay window)
        var seq = 5L
        repeat(900) {
            buf.pushDecodedFrame(seq++, filledFrame(960, 300), 20, 0)
            buf.pollFrame()
        }
        assertEquals(60, buf.stats().targetMs)
    }

    @Test
    fun silenceDtxAdvancesWithoutIncrementingDropsOrConcealment() {
        val buf = AdaptiveJitterBuffer().apply {
            configure(LatencyProfile.VIDEO, isLanTransport = true) // 40ms = 4x10ms
        }
        repeat(5) { seq ->
            buf.pushDecodedFrame(seq.toLong(), ShortArray(0), 10, AudioFrameFlags.SILENCE_DTX)
        }
        val frame = buf.pollFrame()
        assertNotNull(frame)
        assertEquals(480 * 2, frame!!.size)
        assertTrue(frame.all { it == 0.toShort() })
        assertEquals(0L, buf.stats().concealedFrames)
        assertEquals(0L, buf.stats().lateDrops)
        assertEquals(0L, buf.stats().underruns)
    }

    @Test
    fun underrunConcealmentFadesRetainedTailAndDiscontinuityFadesIn() {
        val buf = AdaptiveJitterBuffer().apply {
            configure(LatencyProfile.VIDEO, isLanTransport = true) // 40ms = 4x10ms
        }
        buf.pushDecodedFrame(0L, filledFrame(480, 12_000), 10, AudioFrameFlags.DISCONTINUITY)
        buf.pushDecodedFrame(1L, filledFrame(480, 12_000), 10, 0)
        buf.pushDecodedFrame(2L, filledFrame(480, 12_000), 10, 0)
        buf.pushDecodedFrame(3L, filledFrame(480, 12_000), 10, 0)

        val f0 = buf.pollFrame()!!
        // 5ms fade-in on seq 0 DISCONTINUITY -> starts near 0 and reaches 12_000 by end
        assertTrue("Fade-in first sample should be near 0, got ${f0[0]}", abs(f0[0].toInt()) < 500)
        assertEquals(12_000.toShort(), f0.last())

        // Drain rest -> hit unexpected underrun on seq 4
        buf.pollFrame() // 1
        buf.pollFrame() // 2
        buf.pollFrame() // 3
        val underrunFrame = buf.pollFrame()!!
        assertTrue("Retained tail should start non-zero, got ${underrunFrame[0]}", abs(underrunFrame[0].toInt()) > 5_000)
        assertEquals("Underrun tail must taper to zero", 0.toShort(), underrunFrame.last())
        assertEquals(1L, buf.stats().underruns)
    }

    @Test
    fun compensatesSustainedClockDriftWithoutUnboundedGrowth() {
        val buf = AdaptiveJitterBuffer().apply {
            configure(LatencyProfile.VIDEO, isLanTransport = false) // target 60ms = 3x20ms
        }
        var seq = 0L
        // Prime 60ms
        repeat(3) { buf.pushDecodedFrame(seq++, filledFrame(960, 200), 20, 0) }
        // Push 2.5% faster (1 extra frame every 40 steps = 800ms) over 600 steps (12s)
        var prevAdjustments = 0L
        var lastAdjustmentStep = -1000
        repeat(600) { step ->
            buf.pushDecodedFrame(seq++, filledFrame(960, 200), 20, 0)
            if (step % 40 == 0) {
                buf.pushDecodedFrame(seq++, filledFrame(960, 200), 20, 0)
            }
            buf.pollFrame()
            val curAdj = buf.stats().driftAdjustments
            if (curAdj > prevAdjustments) {
                val gapMs = (step - lastAdjustmentStep) * 20
                assertTrue("Drift adjustments must never be consecutive (gap=${gapMs}ms)", lastAdjustmentStep < 0 || gapMs >= 500)
                lastAdjustmentStep = step
                prevAdjustments = curAdj
            }
        }
        val stats = buf.stats()
        assertTrue("Expected clock drift compensation adjustments > 0", stats.driftAdjustments > 0)
        assertTrue("Buffer fill should stay bounded (< 200ms), got ${stats.currentFillMs}", stats.currentFillMs < 200)
        assertEquals("Rate-limited drift trim must not cause underruns", 0L, stats.underruns)
    }

    @Test
    fun highFillBurstAndTargetDecayNeverTriggers2xFastForwardOrStarvation() {
        val buf = AdaptiveJitterBuffer().apply {
            configure(LatencyProfile.VIDEO, isLanTransport = true) // target 40ms (10ms frames)
        }
        var seq = 0L
        // Prime 40ms
        repeat(4) { buf.pushDecodedFrame(seq++, filledFrame(480, 1_500), 10, AudioFrameFlags.RAW_PCM_10MS) }
        buf.pollFrame()

        // Push a large 120ms excess burst (simulating TCP/Wi-Fi bunching) and sustain high fill for 5s
        repeat(12) { buf.pushDecodedFrame(seq++, filledFrame(480, 1_500), 10, AudioFrameFlags.RAW_PCM_10MS) }
        var prevAdj = 0L
        var lastAdjPoll = -1000
        repeat(500) { step ->
            buf.pushDecodedFrame(seq++, filledFrame(480, 1_500), 10, AudioFrameFlags.RAW_PCM_10MS)
            val polled = buf.pollFrame()
            assertNotNull("Must never starve into null frame during drift trim at step $step", polled)
            val curAdj = buf.stats().driftAdjustments
            if (curAdj > prevAdj) {
                val gapMs = (step - lastAdjPoll) * 10
                assertTrue("Consecutive/fast drift drop detected at step $step (gap=${gapMs}ms)!", lastAdjPoll < 0 || gapMs >= 500)
                lastAdjPoll = step
                prevAdj = curAdj
            }
        }
        val stats = buf.stats()
        assertTrue("Must leave safety headroom above targetMs=40, got ${stats.currentFillMs}", stats.currentFillMs >= 40)
        assertEquals(0L, stats.underruns)
    }

    @Test
    fun steadyStateZeroDriftDoesNotTriggerFalseDriftAdjustments() {
        val buf = AdaptiveJitterBuffer().apply {
            configure(LatencyProfile.VIDEO, isLanTransport = true) // 40ms target (10ms frames)
        }
        var seq = 0L
        repeat(4) { buf.pushDecodedFrame(seq++, filledFrame(480, 700), 10, AudioFrameFlags.RAW_PCM_10MS) }
        // Exact 1:1 push/poll cadence for 10s (1000 x 10ms)
        repeat(1_000) {
            assertNotNull(buf.pollFrame())
            buf.pushDecodedFrame(seq++, filledFrame(480, 700), 10, AudioFrameFlags.RAW_PCM_10MS)
        }
        assertEquals("Steady 1:1 zero-drift playout must never drift-adjust", 0L, buf.stats().driftAdjustments)
        assertEquals(0L, buf.stats().underruns)
    }

    @Test
    fun pollFrameIntoScratchReusesBufferSafelyAndZeroesStaleTail() {
        val buf = AdaptiveJitterBuffer().apply {
            configure(LatencyProfile.VIDEO, isLanTransport = true) // 40ms (10ms frames = 960 shorts)
        }
        val scratch = ShortArray(960) { 9_999 }
        buf.pushDecodedFrame(0L, filledFrame(480, 3_000), 10, AudioFrameFlags.DISCONTINUITY)
        buf.pushDecodedFrame(1L, filledFrame(480, 3_000), 10, 0)
        buf.pushDecodedFrame(2L, filledFrame(480, 3_000), 10, 0)
        buf.pushDecodedFrame(3L, filledFrame(480, 3_000), 10, 0)

        val f0 = buf.pollFrame(scratch)
        assertTrue("Expected exact scratch reuse", f0 === scratch)
        assertEquals(3_000.toShort(), scratch.last())

        // Drain to underrun and verify DTX silence zeroes stale scratch completely
        buf.pollFrame(scratch)
        buf.pollFrame(scratch)
        buf.pollFrame(scratch)
        val underrun = buf.pollFrame(scratch)
        assertTrue(underrun === scratch)
        assertEquals(0.toShort(), scratch.last())

        buf.reset()
        scratch.fill(7_777)
        buf.pushDecodedFrame(0L, ShortArray(0), 10, AudioFrameFlags.SILENCE_DTX)
        buf.pushDecodedFrame(1L, ShortArray(0), 10, AudioFrameFlags.SILENCE_DTX)
        buf.pushDecodedFrame(2L, ShortArray(0), 10, AudioFrameFlags.SILENCE_DTX)
        buf.pushDecodedFrame(3L, ShortArray(0), 10, AudioFrameFlags.SILENCE_DTX)
        val dtx = buf.pollFrame(scratch)!!
        assertTrue(dtx === scratch)
        assertTrue("DTX silence must zero all stale samples in scratch", dtx.all { it == 0.toShort() })
    }

    @Test
    fun silenceDtx200MsCadenceDoesNotTriggerUnderrunsOrInflateTargetAndDropsStaleDtxOnResume() {
        val buf = AdaptiveJitterBuffer().apply {
            configure(LatencyProfile.VIDEO, isLanTransport = false) // target 60ms
        }
        // Start with normal audio
        var seq = 0L
        repeat(4) { buf.pushDecodedFrame(seq++, filledFrame(960, 2_000), 20, 0) }
        repeat(4) { buf.pollFrame() }

        // Simulate 200ms Silence DTX cadence (1 packet every 10x 20ms polls) over 2 seconds (100 polls)
        repeat(10) {
            buf.pushDecodedFrame(seq++, ShortArray(0), 20, AudioFrameFlags.SILENCE_DTX)
            repeat(10) {
                buf.pollFrame()
            }
        }
        val dtxStats = buf.stats()
        assertEquals("DTX cadence must not count fake underruns", 0L, dtxStats.underruns)
        assertEquals("DTX cadence must not inflate concealedFrames", 0L, dtxStats.concealedFrames)
        assertEquals("DTX cadence must keep base targetMs intact", 60, dtxStats.targetMs)

        // Resume real audio with no inflated priming delay beyond base 60ms
        repeat(3) { buf.pushDecodedFrame(seq++, filledFrame(960, 3_000), 20, 0) }
        val resumed = buf.pollFrame()
        assertNotNull("Resumed real audio should start after base target 60ms", resumed)
    }

    @Test
    fun compensatesSlowSenderLowFillDriftByInsertingHoldFrameWithoutUnderrun() {
        val buf = AdaptiveJitterBuffer().apply {
            configure(LatencyProfile.VIDEO, isLanTransport = false) // target 60ms = 3x20ms
        }
        var seq = 0L
        // Prime 60ms (3 frames), then drain 2 frames so fill sits at 20ms (1 frame <= target - 2*frameMs)
        repeat(3) { buf.pushDecodedFrame(seq++, filledFrame(960, 500), 20, 0) }
        buf.pollFrame() // 40ms left
        buf.pollFrame() // 20ms left

        // Keep fill sitting at 20ms (1 frame): must NOT falsely fire in 3.4s burst window,
        // and DOES trigger cleanly once sustained > 24s drift threshold
        repeat(170) {
            buf.pushDecodedFrame(seq++, filledFrame(960, 500), 20, 0)
            buf.pollFrame()
        }
        assertEquals("Short 3.4s low-fill dip must not trigger crystal drift", 0L, buf.stats().driftAdjustments)

        repeat(1_100) {
            buf.pushDecodedFrame(seq++, filledFrame(960, 500), 20, 0)
            buf.pollFrame()
        }
        val stats = buf.stats()
        assertTrue("Expected low-fill drift stretch adjustment > 0 after >24s sustained drift, got ${stats.driftAdjustments}", stats.driftAdjustments > 0)
        assertEquals("Should prevent underrun via stretch", 0L, stats.underruns)
        assertTrue("Buffer fill should recover >= 40ms after stretch, got ${stats.currentFillMs}", stats.currentFillMs >= 40)
    }

    @Test
    fun discontinuityFlagResetsNonEmptyQueueAndAcceptsSequenceRestart() {
        val buf = AdaptiveJitterBuffer().apply {
            configure(LatencyProfile.VIDEO, isLanTransport = false) // target 60ms = 3x20ms
        }
        buf.pushDecodedFrame(10L, filledFrame(960, 100), 20, AudioFrameFlags.DISCONTINUITY)
        buf.pushDecodedFrame(11L, filledFrame(960, 200), 20, 0)
        buf.pushDecodedFrame(12L, filledFrame(960, 300), 20, 0)
        assertNotNull(buf.pollFrame()) // seq 10 consumed -> seq 11,12 (40ms) remain in queue

        // Encoder restarts sequence from 0 with DISCONTINUITY while queue still has seq 11,12
        buf.pushDecodedFrame(0L, filledFrame(960, 777), 20, AudioFrameFlags.DISCONTINUITY)
        buf.pushDecodedFrame(1L, filledFrame(960, 778), 20, 0)
        buf.pushDecodedFrame(2L, filledFrame(960, 779), 20, 0)

        val restarted = buf.pollFrame()
        assertNotNull("Restarted sequence with DISCONTINUITY must reset non-empty queue", restarted)
        assertEquals(777.toShort(), restarted!!.last())
        assertEquals("Restarted seq=0 must not be dropped as late", 0L, buf.stats().lateDrops)
    }

    @Test
    fun lowFillDriftStretchUpdatesRetainedTailAndTracksPlayback() {
        val fillBuf = AdaptiveJitterBuffer().apply {
            configure(LatencyProfile.VIDEO, isLanTransport = false) // target 60ms = 3x20ms
        }
        var s2 = 0L
        repeat(3) { fillBuf.pushDecodedFrame(s2++, filledFrame(960, 1_000), 20, 0) }
        fillBuf.pollFrame() // seq 0 -> 40ms remaining
        fillBuf.pollFrame() // seq 1 -> 20ms remaining -> lowFillElapsedMs = 20ms

        // Keep fill constant at 20ms (<= 60-40) across steps 2..1198, switching amplitude to 15_000 before step 1199
        repeat(1_197) {
            fillBuf.pushDecodedFrame(s2++, filledFrame(960, 1_000), 20, 0)
            fillBuf.pollFrame() // steps 2..1198 (23960ms)
        }
        fillBuf.pushDecodedFrame(s2++, filledFrame(960, 15_000), 20, 0)
        fillBuf.pollFrame() // step 1199 (23980ms), next seq (15_000) stays in queue
        // Step 1200: push 15_000, poll 15_000 -> lowFillElapsedMs == 24000ms -> stretches frame 15_000!
        fillBuf.pushDecodedFrame(s2++, filledFrame(960, 15_000), 20, 0)
        val stretched = fillBuf.pollFrame()!!
        assertEquals(15_000.toShort(), stretched.last())
        assertTrue(fillBuf.stats().driftAdjustments > 0)
        // Consume held duplicate and one remaining frame, then underrun -> retainedTail must reflect 15_000!
        fillBuf.pollFrame()
        fillBuf.pollFrame()
        val concealed = fillBuf.pollFrame()!!
        assertTrue("Retained tail after drift stretch must preserve 15_000 amplitude, got ${concealed[0]}", abs(concealed[0].toInt()) > 10_000)
        assertEquals(1L, fillBuf.stats().underruns)
    }

    @Test
    fun handlesResetLateDropsDtxPurgeEmptyTailAndTinyFrames() {
        val buf = AdaptiveJitterBuffer().apply {
            configure(LatencyProfile.VIDEO, isLanTransport = true) // target 40ms (10ms)
        }
        // Poll when unprimed with no tail -> returns null; trigger underrun after priming with tiny frame
        assertNull(buf.pollFrame())
        buf.pushDecodedFrame(0L, ShortArray(2) { 500 }, 10, 0) // <= 1 stereo frame guard
        buf.pushDecodedFrame(1L, ShortArray(2) { 600 }, 10, 0)
        buf.pushDecodedFrame(2L, ShortArray(2) { 700 }, 10, 0)
        buf.pushDecodedFrame(3L, ShortArray(2) { 800 }, 10, 0)
        assertNotNull(buf.pollFrame()) // seq 0
        // Stale seq < nextExpectedSeq increments lateDrops
        buf.pushDecodedFrame(0L, filledFrame(480, 100), 10, 0)
        assertEquals(1L, buf.stats().lateDrops)

        buf.reset()
        assertEquals(0L, buf.stats().lateDrops)
        assertEquals(0, buf.stats().currentFillMs)

        // DTX non-empty purge when active audio arrives
        buf.pushDecodedFrame(0L, ShortArray(0), 20, AudioFrameFlags.DISCONTINUITY or AudioFrameFlags.SILENCE_DTX)
        buf.pushDecodedFrame(1L, ShortArray(0), 20, AudioFrameFlags.SILENCE_DTX)
        assertNull(buf.pollFrame()) // unprimed DTX drain consumes seq 0
        buf.pushDecodedFrame(2L, filledFrame(960, 420), 20, 0)
        assertNull(buf.pollFrame()) // queue cleared when exiting DTX, needs full target
        buf.pushDecodedFrame(3L, filledFrame(960, 421), 20, 0)
        assertNotNull(buf.pollFrame())
    }

    @Test
    fun briefEmptyMissRecoversImmediatelyWithoutFullReprimeAndProlongedMissReprimes() {
        val buf = AdaptiveJitterBuffer().apply {
            configure(LatencyProfile.MUSIC, isLanTransport = true) // target 160ms = 8x20ms
        }
        var seq = 0L
        repeat(8) { buf.pushDecodedFrame(seq++, filledFrame(960, 2_000), 20, 0) }
        repeat(8) { assertNotNull(buf.pollFrame()) } // drains queue to empty

        // Miss #1: emits tapered tail safely but stays primed so a delayed frame plays immediately
        val miss1 = buf.pollFrame()
        assertNotNull("First brief empty miss should conceal smoothly", miss1)

        // Packet arrives 10ms late (queue has only 20ms < 160ms target) -> must play right away without 160ms stall!
        buf.pushDecodedFrame(seq++, filledFrame(960, 2_500), 20, 0)
        val recovered = buf.pollFrame()
        assertNotNull("Delayed packet after brief miss must resume without re-prime stall", recovered)
        assertEquals(2_500.toShort(), recovered!!.last())

        // Prolonged starvation (>= 4 consecutive empty polls = 80ms) must drop primed=false and require re-prime
        repeat(4) { buf.pollFrame() }
        buf.pushDecodedFrame(seq++, filledFrame(960, 3_000), 20, 0)
        assertNull("After prolonged starvation, buffer must wait for priming depth again", buf.pollFrame())
    }

    @Test
    fun lowFillDriftRepeatCrossfadesJoinForSmoothSineWaveform() {
        val fillBuf = AdaptiveJitterBuffer().apply {
            configure(LatencyProfile.VIDEO, isLanTransport = false) // target 60ms = 3x20ms
        }
        fun continuousSineFrame(frameIdx: Long): ShortArray {
            val framesPerPacket = 480
            val out = ShortArray(framesPerPacket * 2)
            for (i in 0 until framesPerPacket) {
                val sampleIdx = frameIdx * framesPerPacket + i
                val t = sampleIdx.toDouble() / 48_000.0
                val v = (0.60 * kotlin.math.sin(2.0 * kotlin.math.PI * 137.5 * t) * 32767.0)
                    .toInt()
                    .coerceIn(-32767, 32767)
                    .toShort()
                out[i * 2] = v
                out[i * 2 + 1] = v
            }
            return out
        }

        var seq = 0L
        repeat(3) {
            fillBuf.pushDecodedFrame(seq, continuousSineFrame(seq), 20, 0)
            seq++
        }
        fillBuf.pollFrame() // 0
        fillBuf.pollFrame() // 1 -> lowFillElapsedMs = 20ms

        var play1: ShortArray? = null
        while (fillBuf.stats().driftAdjustments == 0L) {
            fillBuf.pushDecodedFrame(seq, continuousSineFrame(seq), 20, 0)
            seq++
            play1 = fillBuf.pollFrame()
        }
        assertNotNull(play1)
        val play2 = fillBuf.pollFrame()!!
        fillBuf.pushDecodedFrame(seq, continuousSineFrame(seq), 20, 0)
        val play3 = fillBuf.pollFrame()!!

        val joinStepL12 = abs(play2[0].toInt() - play1!![play1.size - 2].toInt())
        val joinStepR12 = abs(play2[1].toInt() - play1[play1.size - 1].toInt())
        val joinStepL23 = abs(play3[0].toInt() - play2[play2.size - 2].toInt())

        assertTrue("Requeued drift frame start must join smoothly with previous tail on L (jump=$joinStepL12)", joinStepL12 <= 800)
        assertTrue("Requeued drift frame start must join smoothly with previous tail on R (jump=$joinStepR12)", joinStepR12 <= 800)
        assertTrue("Following frame after drift hold must join smoothly on L (jump=$joinStepL23)", joinStepL23 <= 800)
    }

    @Test
    fun throttledDiagCallbackLogsIncidentsWithoutFloodingPlayoutLoop() {
        var nowMs = 1_000L
        val events = mutableListOf<String>()
        val buf = AdaptiveJitterBuffer(
            sampleRateHz = 48_000,
            channels = 2,
            clockElapsedMs = { nowMs },
            onDiagEvent = { events += it }
        ).apply {
            configure(LatencyProfile.MUSIC, isLanTransport = true)
        }

        var seq = 0L
        repeat(8) { buf.pushDecodedFrame(seq++, filledFrame(960, 1_500), 20, 0) }
        repeat(8) { assertNotNull(buf.pollFrame()) }
        assertTrue(events.isEmpty())

        nowMs += 20L
        buf.pollFrame() // underrun #1
        nowMs += 20L
        buf.pollFrame() // target expansion + conceal
        nowMs += 20L
        buf.pushDecodedFrame(0L, filledFrame(960, 1_500), 20, 0) // lateDrop
        assertEquals("Expected 1 throttled diag event within 60ms window, got $events", 1, events.size)

        nowMs += 2_600L
        repeat(2) { buf.pollFrame() }
        assertEquals("Expected second throttled diag event after 2.6s cooldown, got $events", 2, events.size)
        assertTrue(events.last().contains("underruns=") && events.last().contains("targetMs="))
    }

    @Test
    fun trimsExcessQueueImmediatelyAtHardCapInsteadOfAccumulatingSecondsOfLatency() {
        val buf = AdaptiveJitterBuffer().apply {
            configure(LatencyProfile.MUSIC, isLanTransport = true) // target 160ms -> hard cap 480ms
        }
        // Push 1.2s (60 x 20ms frames) without polling
        var seq = 0L
        repeat(60) {
            buf.pushDecodedFrame(seq++, filledFrame(960, (1000 + it).toShort()), 20, 0)
        }
        val stats = buf.stats()
        assertTrue(
            "Expected queue fill capped <= targetMs*3 (480ms), got ${stats.currentFillMs}ms",
            stats.currentFillMs <= stats.targetMs * 3
        )
        assertTrue("Expected immediate trim adjustments > 0, got ${stats.driftAdjustments}", stats.driftAdjustments > 0)
        // Next polled frame must still produce valid audio from surviving queue tail
        assertNotNull(buf.pollFrame())
    }

    @Test
    fun exitsSilenceDtxModeUsingShortFastResumeThresholdInMusicProfile() {
        val buf = AdaptiveJitterBuffer().apply {
            configure(LatencyProfile.MUSIC, isLanTransport = true) // target 160ms (8 frames)
        }
        var seq = 0L
        repeat(8) { buf.pushDecodedFrame(seq++, filledFrame(960, 1_000), 20, 0) }
        repeat(8) { assertNotNull(buf.pollFrame()) }

        // Enter DTX silence mode
        buf.pushDecodedFrame(seq++, ShortArray(0), 20, AudioFrameFlags.SILENCE_DTX)
        assertNotNull(buf.pollFrame())

        // First active 20ms frame exits DTX; 2 frames (40ms) must already resume without waiting 160ms
        buf.pushDecodedFrame(seq++, filledFrame(960, 2_000), 20, 0)
        assertNull("20ms still below fast-resume 40ms threshold", buf.pollFrame())
        buf.pushDecodedFrame(seq++, filledFrame(960, 2_100), 20, 0)
        val resumed = buf.pollFrame()
        assertNotNull("Expected MUSIC fast-resume from DTX within 40ms instead of 160ms", resumed)
    }

    @Test
    fun videoProfileAppliesClampedManualSyncOffsetAndEnforces20MsSafetyFloor() {
        val buf = AdaptiveJitterBuffer()

        buf.configure(LatencyProfile.VIDEO, isLanTransport = true, videoSyncOffsetMs = 0)
        assertEquals(40, buf.stats().targetMs)

        buf.configure(LatencyProfile.VIDEO, isLanTransport = true, videoSyncOffsetMs = -20)
        assertEquals(20, buf.stats().targetMs)

        buf.configure(LatencyProfile.VIDEO, isLanTransport = true, videoSyncOffsetMs = -90)
        assertEquals(20, buf.stats().targetMs)

        buf.configure(LatencyProfile.VIDEO, isLanTransport = true, videoSyncOffsetMs = 160)
        assertEquals(200, buf.stats().targetMs)

        // Verify 200ms target primes and doesn't immediately hard-cap discard frames
        var seq = 0L
        repeat(9) { buf.pushDecodedFrame(seq++, filledFrame(960, 500), 20, 0) }
        assertNull("180ms < 200ms target must still prime", buf.pollFrame())
        buf.pushDecodedFrame(seq++, filledFrame(960, 500), 20, 0)
        assertNotNull("200ms target must prime at 10th 20ms frame", buf.pollFrame())

        buf.configure(LatencyProfile.VIDEO, isLanTransport = true, videoSyncOffsetMs = 400)
        assertEquals(200, buf.stats().targetMs)

        buf.configure(LatencyProfile.VIDEO, isLanTransport = false, videoSyncOffsetMs = -20)
        assertEquals(40, buf.stats().targetMs)

        buf.configure(LatencyProfile.VIDEO, isLanTransport = false, videoSyncOffsetMs = 160)
        assertEquals(220, buf.stats().targetMs)

        // MUSIC profile must ignore manual video sync offset
        buf.configure(LatencyProfile.MUSIC, isLanTransport = true, videoSyncOffsetMs = 160)
        assertEquals(160, buf.stats().targetMs)
    }

    @Test
    fun musicWiFiBurstsNeverTriggerFalseDriftAndSustainExpandedHeadroomAcrossLongDecayWindow() {
        val buf = AdaptiveJitterBuffer().apply {
            configure(LatencyProfile.MUSIC, isLanTransport = true) // 160ms base
        }
        var seq = 0L
        repeat(8) { buf.pushDecodedFrame(seq++, filledFrame(960, 900), 20, 0) }
        repeat(8) { assertNotNull(buf.pollFrame()) }

        // Simulate repeated 8-packet (160ms) TCP bursts separated by brief gaps over 15s (750 x 20ms steps).
        // Under old 3s window + 60ms threshold this falsely fired dozens of drift trims/repeats.
        for (cycle in 0 until 15) {
            repeat(8) {
                buf.pollFrame() // brief burst pause
            }
            repeat(8) {
                buf.pushDecodedFrame(seq++, filledFrame(960, 900), 20, 0)
            }
            repeat(42) {
                buf.pushDecodedFrame(seq++, filledFrame(960, 900), 20, 0)
                buf.pollFrame()
            }
        }

        val burstStats = buf.stats()
        assertEquals("Bursty Wi-Fi TCP traffic must not falsely trigger crystal drift", 0L, burstStats.driftAdjustments)
        assertTrue(
            "MUSIC target must adapt upward smoothly on repeated pauses, expanded target=${burstStats.targetMs}",
            burstStats.targetMs in 180..400
        )

        // Drive even higher burst starvation until MUSIC ceiling reaches >= 340ms
        while (buf.stats().targetMs < 340 && seq < 5_000L) {
            while (buf.stats().currentFillMs > 0) {
                buf.pollFrame()
            }
            repeat(4) { buf.pollFrame() }
            repeat(buf.stats().targetMs / 20 + 2) {
                buf.pushDecodedFrame(seq++, filledFrame(960, 900), 20, 0)
            }
            buf.pollFrame()
        }
        val peakTarget = buf.stats().targetMs
        assertTrue("Expected MUSIC maxTargetMs >= 340ms, got $peakTarget", peakTarget >= 340)

        // Clean playback for 40s (< 60s..90s decay window) must NOT collapse back down to 160ms yet
        repeat(2_000) { // 40s of 20ms steady frames
            buf.pushDecodedFrame(seq++, filledFrame(960, 900), 20, 0)
            assertNotNull(buf.pollFrame())
        }
        assertTrue(
            "Expected MUSIC expanded target ($peakTarget) to hold beyond 20s-40s clean playback, was ${buf.stats().targetMs}",
            buf.stats().targetMs >= peakTarget - 20 && buf.stats().targetMs > 240
        )

        // Prolonged clean playback (>= 90s more) decays gently toward base 160ms
        repeat(5_000) { // 100s
            buf.pushDecodedFrame(seq++, filledFrame(960, 900), 20, 0)
            assertNotNull(buf.pollFrame())
        }
        assertTrue("Expected targetMs to decay after >= 60-90s clean window, got ${buf.stats().targetMs}", buf.stats().targetMs < peakTarget)
        assertEquals("Clean steady stream must not drift-adjust on bursts < 20s", 0L, buf.stats().driftAdjustments)
    }

    @Test
    fun shortNetworkMicroLagRecoversViaFastResumeWithoutFull160msSilentReprime() {
        val buf = AdaptiveJitterBuffer().apply {
            configure(LatencyProfile.MUSIC, isLanTransport = true) // 160ms = 8x20ms
        }
        var seq = 0L
        repeat(8) { buf.pushDecodedFrame(seq++, filledFrame(960, 1_500), 20, 0) }
        repeat(8) { assertNotNull(buf.pollFrame()) }

        // Simulate a single ~100ms Wi-Fi lag (5 empty polls -> crosses MAX_EMPTY_GRACE_MISSES -> starvationReprime)
        repeat(5) { buf.pollFrame() }

        // Packets begin arriving again: 1st frame alone (20ms) is below 40ms fast-resume floor,
        // 2nd frame (40ms) MUST resume immediately instead of silently blocking for 160-200ms!
        buf.pushDecodedFrame(seq++, filledFrame(960, 2_000), 20, 0)
        buf.pollFrame()
        buf.pushDecodedFrame(seq++, filledFrame(960, 2_000), 20, 0)
        val resumed = buf.pollFrame()
        assertNotNull("Expected micro-lag recovery within ~40ms instead of 160-200ms silent reprime", resumed)
    }
}
