package com.ilya.tvstream.receiver

import com.ilya.tvstream.receiver.audio.AudioTrackSink
import com.ilya.tvstream.receiver.audio.PcmOutputEngine
import com.ilya.tvstream.shared.audio.DspConfig
import com.ilya.tvstream.shared.audio.JitterBufferStats
import com.ilya.tvstream.shared.protocol.AudioFrameFlags
import com.ilya.tvstream.shared.protocol.EqPreset
import com.ilya.tvstream.shared.protocol.LatencyProfile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PcmOutputEngineTest {

    private class FakeAudioSink(val profile: LatencyProfile) : AudioTrackSink {
        var playCalls = 0
        var pauseCalls = 0
        var writes = 0
        var released = false
        var lastVolumeGain: Float = 1f
        val volumeCalls = mutableListOf<Float>()
        val writtenSizes = mutableListOf<Int>()
        val writtenPeaks = mutableListOf<Int>()

        override fun play() {
            playCalls++
        }

        override fun pause() {
            pauseCalls++
        }

        override fun write(pcm: ShortArray, length: Int) {
            writes++
            writtenSizes += length
            var maxAbs = 0
            for (i in 0 until length) {
                val v = kotlin.math.abs(pcm[i].toInt())
                if (v > maxAbs) maxAbs = v
            }
            writtenPeaks += maxAbs
        }

        override fun setVolume(gain: Float) {
            lastVolumeGain = gain
            volumeCalls += gain
        }

        override fun stopAndRelease() {
            released = true
        }
    }

    private fun shortsToLeBytes(shorts: ShortArray): ByteArray {
        val out = ByteArray(shorts.size * 2)
        ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(shorts)
        return out
    }

    @Test
    fun dtxPauseGateSuppressesSinkWakeupDuringSilenceUntilToslinkWarmOrAudibleResumes() {
        var nowMs = 1_000L
        val sinks = mutableListOf<FakeAudioSink>()
        val telemetries = mutableListOf<JitterBufferStats>()
        val engine = PcmOutputEngine(
            sampleRateHz = 48_000,
            channels = 2,
            clockElapsedMs = { nowMs },
            sinkFactory = { _, _, prof -> FakeAudioSink(prof).also { sinks += it } },
            onTelemetry = { stats, _, _ -> telemetries += stats }
        )
        engine.initializeSinkForTest(LatencyProfile.VIDEO)
        engine.configureProfile(LatencyProfile.VIDEO, isLanTransport = true, DspConfig(EqPreset.ORIGINAL))
        val sink = sinks.single()

        // 1) Initial SILENCE_DTX before any audible audio ever -> must NOT play() or write() to AudioTrackSink
        repeat(6) { idx ->
            engine.onIncomingAudioFrame(idx.toLong(), idx * 10_000L, 10, AudioFrameFlags.SILENCE_DTX, ByteArray(0))
            val sleep = engine.stepPlayoutIteration(nowMs)
            assertEquals(10L, sleep)
            nowMs += 10L
        }
        assertEquals(0, sink.playCalls)
        assertEquals(0, sink.writes)
        assertTrue(engine.isTrackPausedForTest())
        assertFalse(engine.isRecentlyAudible(nowMs))
        assertTrue(telemetries.isNotEmpty())

        // 2) Send 4 audible 10ms RAW_PCM_10MS frames to build jitter buffer & trigger playback
        val loud10ms = ShortArray(960) { 6_000 }
        val loudBytes = shortsToLeBytes(loud10ms)
        for (i in 6 until 10) {
            engine.onIncomingAudioFrame(
                seq = i.toLong(),
                ptsUs = i * 10_000L,
                durationMs = 10,
                flags = AudioFrameFlags.RAW_PCM_10MS,
                payload = loudBytes
            )
            nowMs += 10L
        }
        val playSleep = engine.stepPlayoutIteration(nowMs)
        assertEquals(0L, playSleep)
        assertEquals(1, sink.playCalls)
        assertFalse(engine.isTrackPausedForTest())
        assertTrue(engine.isRecentlyAudible(nowMs))

        // 3) Empty buffer while within TOSLINK 45s warm window -> keeps feeding zero PCM without pausing track
        while (engine.jitterBuffer.pollFrame() != null) { /* drain remaining */ }
        val warmSleep = engine.stepPlayoutIteration(nowMs + 5_000L)
        assertEquals(0L, warmSleep)
        assertFalse(engine.isTrackPausedForTest())
        assertEquals(0, sink.pauseCalls)

        // 4) Past 45s TOSLINK warm window (or when TOSLINK disabled) -> pauses track
        engine.toslinkKeepAliveEnabled = false
        val expiredSleep = engine.stepPlayoutIteration(nowMs + 50_000L)
        assertEquals(10L, expiredSleep)
        assertTrue(engine.isTrackPausedForTest())
        assertEquals(1, sink.pauseCalls)

        // 5) Even while paused, quiet zeros in queue don't falsely re-wake sink once warm window expired
        val silent10ms = ShortArray(960) { 2 }
        engine.jitterBuffer.pushDecodedFrame(99L, silent10ms, 10, AudioFrameFlags.RAW_PCM_10MS)
        val quietGateSleep = engine.stepPlayoutIteration(nowMs + 50_020L)
        assertEquals(10L, quietGateSleep)
        assertEquals(1, sink.playCalls)
    }

    @Test
    fun sleepFadeReducesGainAndRestoreFullGainRecoversImmediatelyAndModeRebuildSwapsSink() {
        var nowMs = 5_000L
        val sinks = mutableListOf<FakeAudioSink>()
        val engine = PcmOutputEngine(
            sampleRateHz = 48_000,
            channels = 2,
            clockElapsedMs = { nowMs },
            sinkFactory = { _, _, prof -> FakeAudioSink(prof).also { sinks += it } },
            onTelemetry = { _, _, _ -> }
        )
        engine.start()
        engine.configureProfile(LatencyProfile.MUSIC, isLanTransport = true, DspConfig())

        val loud10ms = ShortArray(960) { 10_000 }
        val loudBytes = shortsToLeBytes(loud10ms)

        // Prime audible playback
        for (i in 0 until 6) {
            engine.onIncomingAudioFrame(i.toLong(), i * 10_000L, 10, AudioFrameFlags.RAW_PCM_10MS, loudBytes)
        }
        engine.stepPlayoutIteration(nowMs)
        assertFalse(engine.isTrackPausedForTest())

        // Fade out step by step
        engine.fadeOutForSleepTimer()
        repeat(10) {
            engine.onIncomingAudioFrame((10 + it).toLong(), (10 + it) * 10_000L, 10, AudioFrameFlags.RAW_PCM_10MS, loudBytes)
            engine.stepPlayoutIteration(nowMs)
        }
        assertTrue(engine.currentFadeMultiplierForTest() < 0.6f)

        // Restore full gain
        engine.restoreFullGain()
        assertEquals(1f, engine.currentFadeMultiplierForTest(), 0.001f)

        // Mode switch while running -> fades out old sink then rebuilds with new profile
        engine.configureProfile(LatencyProfile.VIDEO, isLanTransport = true, DspConfig(EqPreset.WARM_BASS))
        engine.stepPlayoutIteration(nowMs)
        assertEquals(2, sinks.size)
        assertTrue(sinks[0].released)
        assertEquals(LatencyProfile.VIDEO, sinks[1].profile)

        engine.resetBufferForStreamEnd()
        assertFalse(engine.isRecentlyAudible(nowMs))
        engine.stop()
        assertTrue(sinks[1].released)
    }

    @Test
    fun activePlaybackReusesAudioBuffersThrottlesTelemetryAndHoldsShortDialoguePauses() {
        var nowMs = 2_000L
        val sinks = mutableListOf<FakeAudioSink>()
        val writtenRefs = mutableListOf<ShortArray>()
        val telemetries = mutableListOf<Long>()
        val captureSinkFactory: (Int, Int, LatencyProfile) -> AudioTrackSink = { _, _, prof ->
            object : AudioTrackSink {
                val delegate = FakeAudioSink(prof).also { sinks += it }
                override fun play() = delegate.play()
                override fun pause() = delegate.pause()
                override fun write(pcm: ShortArray, length: Int) {
                    writtenRefs += pcm
                    delegate.write(pcm, length)
                }
                override fun setVolume(gain: Float) = delegate.setVolume(gain)
                override fun stopAndRelease() = delegate.stopAndRelease()
            }
        }
        val engine = PcmOutputEngine(
            sampleRateHz = 48_000,
            channels = 2,
            clockElapsedMs = { nowMs },
            sinkFactory = captureSinkFactory,
            onTelemetry = { _, _, _ -> telemetries += nowMs }
        )
        engine.initializeSinkForTest(LatencyProfile.VIDEO)
        engine.configureProfile(LatencyProfile.VIDEO, isLanTransport = true, DspConfig(EqPreset.ORIGINAL))
        val sink = sinks.single()

        // Verify Android VIDEO sink buffer target gives >= 3x 20ms frame headroom
        val videoBytes = PcmOutputEngine.computeTargetSinkBufferBytes(
            minBufBytes = 3_840,
            sampleRateHz = 48_000,
            channels = 2,
            profile = LatencyProfile.VIDEO
        )
        assertTrue("Expected VIDEO sink buffer >= 11520 bytes (60ms), got $videoBytes", videoBytes >= 11_520)

        val loud10ms = ShortArray(960) { 6_000 }
        val loudBytes = shortsToLeBytes(loud10ms)

        // Feed 30 frames (300ms) at 10ms cadence -> should reuse a single scratch output array & throttle telemetry (~100ms)
        var seq = 0L
        repeat(4) {
            engine.onIncomingAudioFrame(seq, seq * 10_000L, 10, AudioFrameFlags.RAW_PCM_10MS, loudBytes)
            seq++
        }
        repeat(30) {
            nowMs += 10L
            engine.onIncomingAudioFrame(seq, seq * 10_000L, 10, AudioFrameFlags.RAW_PCM_10MS, loudBytes)
            seq++
            engine.stepPlayoutIteration(nowMs)
        }
        val distinctBuffers = writtenRefs.map { System.identityHashCode(it) }.toSet()
        assertEquals("Urgent audio playout must reuse scratch ShortArray without per-frame allocations", 1, distinctBuffers.size)
        assertTrue("Telemetry should be throttled (<= 5 calls in 300ms), got ${telemetries.size}", telemetries.size <= 5)

        // Short dialogue pause (< 1.5s) with TOSLINK disabled must keep sink running smoothly (no pause() stutter)
        engine.toslinkKeepAliveEnabled = false
        while (engine.jitterBuffer.pollFrame() != null) { /* drain queue */ }
        val writesBeforePause = sink.writes
        nowMs += 300L
        val shortPauseSleep = engine.stepPlayoutIteration(nowMs)
        assertEquals(0L, shortPauseSleep)
        assertEquals(0, sink.pauseCalls)
        assertFalse(engine.isTrackPausedForTest())
        assertEquals(writesBeforePause + 1, sink.writes)
        assertEquals(0, sink.writtenPeaks.last())

        // Long idle past short-pause hold (> 2s) pauses AudioTrack
        nowMs += 2_500L
        val longIdleSleep = engine.stepPlayoutIteration(nowMs)
        assertEquals(10L, longIdleSleep)
        assertEquals(1, sink.pauseCalls)
        assertTrue(engine.isTrackPausedForTest())
    }

    @Test
    fun setOutputGainUpdatesActiveSinkAndPreservesAcrossRebuild() {
        val sinks = mutableListOf<FakeAudioSink>()
        val engine = PcmOutputEngine(
            sampleRateHz = 48_000,
            channels = 2,
            sinkFactory = { _, _, prof -> FakeAudioSink(prof).also { sinks += it } },
            onTelemetry = { _, _, _ -> }
        )
        engine.initializeSinkForTest(LatencyProfile.MUSIC)
        engine.setOutputGain(0.25f)
        assertEquals(0.25f, sinks[0].lastVolumeGain, 0.0001f)

        engine.initializeSinkForTest(LatencyProfile.VIDEO)
        assertEquals(0.25f, sinks[1].lastVolumeGain, 0.0001f)
    }

    @Test
    fun losslessPcm20msRunsBitTransparentInMusicBufferWithoutInvokingOpusDecoder() {
        var nowMs = 3_000L
        val sinks = mutableListOf<FakeAudioSink>()
        val engine = PcmOutputEngine(
            sampleRateHz = 48_000,
            channels = 2,
            clockElapsedMs = { nowMs },
            sinkFactory = { _, _, prof -> FakeAudioSink(prof).also { sinks += it } },
            onTelemetry = { _, _, _ -> }
        )
        engine.initializeSinkForTest(LatencyProfile.MUSIC)
        engine.configureProfile(LatencyProfile.MUSIC, isLanTransport = true, DspConfig(EqPreset.ORIGINAL))

        val hot20ms = ShortArray(1920) { Short.MAX_VALUE }
        val payload = shortsToLeBytes(hot20ms)

        // Prime 8x 20ms = 160ms full Music jitter buffer with lossless PCM_20MS frames
        for (seq in 0L until 8L) {
            engine.onIncomingAudioFrame(
                seq = seq,
                ptsUs = seq * 20_000L,
                durationMs = 20,
                flags = AudioFrameFlags.RAW_PCM_20MS,
                payload = payload
            )
        }
        assertEquals(160, engine.jitterBuffer.stats().targetMs)
        assertEquals(160, engine.jitterBuffer.stats().currentFillMs)
        assertEquals(0L, engine.stepPlayoutIteration(nowMs))
        assertEquals(1, sinks.single().writes)
        assertEquals(1920, sinks.single().writtenSizes.single())
        assertEquals(Short.MAX_VALUE.toInt(), sinks.single().writtenPeaks.single())
    }

    @Test
    fun pushDecodedFrameWithExplicitSampleCountSupportsScratchSliceReuse() {
        val buf = com.ilya.tvstream.shared.audio.AdaptiveJitterBuffer().apply {
            configure(LatencyProfile.MUSIC, isLanTransport = true)
        }
        val scratch = ShortArray(4096) { 9_999 }
        for (i in 0 until 1920) {
            scratch[i] = 1_234
        }
        for (seq in 0L until 8L) {
            buf.pushDecodedFrame(seq, scratch, 20, 0, sampleCount = 1920)
        }
        val polled = buf.pollFrame()
        assertNotNull(polled)
        assertEquals(1920, polled!!.size)
        assertTrue("Tail must contain valid decoded sample not overwritten sentinel", polled[1919] == 1_234.toShort())
    }
}
