package com.ilya.tvstream.receiver.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.ilya.tvstream.shared.audio.AdaptiveJitterBuffer
import com.ilya.tvstream.shared.audio.DspConfig
import com.ilya.tvstream.shared.audio.JitterBufferStats
import com.ilya.tvstream.shared.audio.PcmDspPipeline
import com.ilya.tvstream.shared.protocol.AudioFrameFlags
import com.ilya.tvstream.shared.protocol.LatencyProfile
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

interface AudioTrackSink {
    fun play()
    fun pause()
    fun write(pcm: ShortArray, length: Int)
    fun setVolume(gain: Float)
    fun stopAndRelease()
    fun bufferLatencyMs(): Int = 0
}

private class AndroidAudioTrackSink(
    sampleRateHz: Int,
    channels: Int,
    profile: LatencyProfile
) : AudioTrackSink {
    private val track: AudioTrack
    private val sinkBufferMs: Int

    init {
        val channelMask = if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minBuf = AudioTrack.getMinBufferSize(sampleRateHz, channelMask, encoding).coerceAtLeast(3840)
        val targetBytes = PcmOutputEngine.computeTargetSinkBufferBytes(minBuf, sampleRateHz, channels, profile)

        val builder = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRateHz)
                    .setChannelMask(channelMask)
                    .setEncoding(encoding)
                    .build()
            )
            .setBufferSizeInBytes(targetBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)

        val perfMode = if (profile == LatencyProfile.VIDEO) {
            AudioTrack.PERFORMANCE_MODE_LOW_LATENCY
        } else {
            AudioTrack.PERFORMANCE_MODE_NONE
        }
        builder.setPerformanceMode(perfMode)
        track = builder.build().apply {
            runCatching { setVolume(1.0f) }
        }
        sinkBufferMs = runCatching {
            if (track.state == AudioTrack.STATE_INITIALIZED && sampleRateHz > 0) {
                ((track.bufferSizeInFrames.toLong() * 1_000L) / sampleRateHz.toLong()).toInt()
            } else {
                0
            }
        }.getOrDefault(0).let { actual ->
            if (actual > 0) actual
            else ((targetBytes.toLong() * 1_000L) / (sampleRateHz.toLong() * channels * 2L).coerceAtLeast(1L)).toInt()
        }
    }

    override fun bufferLatencyMs(): Int = sinkBufferMs

    override fun play() {
        if (track.state == AudioTrack.STATE_INITIALIZED) {
            runCatching { track.play() }
        }
    }

    override fun pause() {
        if (track.state == AudioTrack.STATE_INITIALIZED) {
            runCatching { track.pause() }
        }
    }

    override fun write(pcm: ShortArray, length: Int) {
        if (track.state == AudioTrack.STATE_INITIALIZED) {
            track.write(pcm, 0, length, AudioTrack.WRITE_BLOCKING)
        }
    }

    override fun setVolume(gain: Float) {
        runCatching { track.setVolume(gain.coerceIn(0f, 1f)) }
    }

    override fun stopAndRelease() {
        runCatching {
            track.pause()
            track.flush()
            track.release()
        }
    }
}

/**
 * Coordinates Opus decoding, RAW_PCM_10MS bypass, AdaptiveJitterBuffer, PCM DSP,
 * AudioTrack output (via [AudioTrackSink]), DTX pause/wake gate,
 * mode-rebuild fade-out, gradual sleep fade, and 45 s TOSLINK keep-alive silence for external AV receivers.
 */
class PcmOutputEngine(
    private val sampleRateHz: Int = 48_000,
    private val channels: Int = 2,
    private val clockElapsedMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val sinkFactory: (Int, Int, LatencyProfile) -> AudioTrackSink = { sr, ch, prof ->
        AndroidAudioTrackSink(sr, ch, prof)
    },
    private val opusDecoder: OpusDecoderEngine = OpusDecoderEngine(sampleRateHz = sampleRateHz, channels = channels),
    private val onTelemetry: (stats: JitterBufferStats, spectrumBars: FloatArray, decoderStatus: String) -> Unit
) {
    val jitterBuffer = AdaptiveJitterBuffer(
        sampleRateHz = sampleRateHz,
        channels = channels,
        clockElapsedMs = clockElapsedMs,
        onDiagEvent = { msg -> runCatching { Log.w(TAG, "Jitter: $msg") } }
    )
    private val dsp = PcmDspPipeline(sampleRateHz = sampleRateHz)
    private val trackLock = Any()

    @Volatile var toslinkKeepAliveEnabled: Boolean = true
    @Volatile private var currentLatencyProfile: LatencyProfile = LatencyProfile.MUSIC
    @Volatile private var pendingRebuildProfile: LatencyProfile? = null
    @Volatile private var currentFrameDurationMs: Int = 20
    @Volatile private var hasReceivedAudioEver: Boolean = false
    @Volatile private var lastAudibleAudioElapsedMs: Long = 0L
    @Volatile private var trackPaused: Boolean = true
    @Volatile private var fadeGainMultiplier: Float = 1f
    @Volatile private var targetFadeGain: Float = 1f
    @Volatile private var outputGain: Float = 1f

    private val running = AtomicBoolean(false)
    private var playbackThread: Thread? = null
    @Volatile private var audioSink: AudioTrackSink? = null
    private var lastTelemetryElapsedMs: Long = Long.MIN_VALUE / 2
    private val emptyShorts = ShortArray(0)
    private val emptySpectrumBars = FloatArray(12)
    private val silentFrame10ms = ShortArray((sampleRateHz / 100) * channels)
    private val silentFrame20ms = ShortArray((sampleRateHz / 50) * channels)
    private val fadeOutTail = ShortArray((sampleRateHz * 5 / 1000) * channels)
    private val pollScratch10ms = ShortArray((sampleRateHz / 100) * channels)
    private val pollScratch20ms = ShortArray((sampleRateHz / 50) * channels)
    private val dspScratch10ms = ShortArray((sampleRateHz / 100) * channels)
    private val dspScratch20ms = ShortArray((sampleRateHz / 50) * channels)
    private val rawDecodeScratch10ms = ShortArray((sampleRateHz / 100) * channels)
    private val rawDecodeScratch20ms = ShortArray((sampleRateHz / 50) * channels)
    private val opusDecodeSlice = OpusDecoderEngine.DecodedPcmSlice(initialCapacity = (sampleRateHz / 50) * channels * 2)

    fun start() {
        if (!running.compareAndSet(false, true)) return
        opusDecoder.ensureStarted()
        synchronized(trackLock) {
            rebuildAudioTrackLocked(currentLatencyProfile)
        }
        playbackThread = thread(name = "WaveBridgeAudioOut", priority = Thread.MAX_PRIORITY) {
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
            runPlayoutLoop()
        }
    }

    fun probeOpusDecoder(): String {
        opusDecoder.ensureStarted()
        return opusDecoder.lastStatus
    }

    fun currentSinkLatencyMs(): Int = audioSink?.bufferLatencyMs() ?: 0

    fun stop() {
        running.set(false)
        playbackThread?.interrupt()
        runCatching { audioSink?.stopAndRelease() }
        runCatching { playbackThread?.join(600) }
        playbackThread = null
        synchronized(trackLock) {
            runCatching { audioSink?.stopAndRelease() }
            audioSink = null
            trackPaused = true
        }
        opusDecoder.release()
    }

    fun configureProfile(
        profile: LatencyProfile,
        isLanTransport: Boolean,
        dspConfig: DspConfig,
        videoSyncOffsetMs: Int = 0
    ) {
        dsp.updateConfig(dspConfig)
        jitterBuffer.configure(profile, isLanTransport, videoSyncOffsetMs)
        if (profile != currentLatencyProfile && running.get()) {
            pendingRebuildProfile = profile
        } else {
            currentLatencyProfile = profile
        }
    }

    fun updateDsp(dspConfig: DspConfig) {
        dsp.updateConfig(dspConfig)
    }

    fun onIncomingAudioFrame(seq: Long, ptsUs: Long, durationMs: Int, flags: Int, payload: ByteArray) {
        currentFrameDurationMs = durationMs.coerceIn(10, 20)
        if ((flags and AudioFrameFlags.SILENCE_DTX) != 0) {
            jitterBuffer.pushDecodedFrame(seq, emptyShorts, durationMs, flags)
            return
        }

        val isRawPcm = (flags and (AudioFrameFlags.RAW_PCM_10MS or AudioFrameFlags.RAW_PCM_20MS)) != 0
        val flushDecoder = (flags and AudioFrameFlags.DISCONTINUITY) != 0
        val decoded: ShortArray
        val decodedCount: Int
        if (isRawPcm) {
            decoded = bytesToShortArrayLe(payload)
            decodedCount = payload.size / 2
        } else {
            decodedCount = opusDecoder.decodeInto(payload, ptsUs, flushFirst = flushDecoder, out = opusDecodeSlice)
            decoded = opusDecodeSlice.samples
        }

        if (decodedCount > 0) {
            if (hasAudibleSignal(decoded, decodedCount)) {
                hasReceivedAudioEver = true
                lastAudibleAudioElapsedMs = clockElapsedMs()
            }
            jitterBuffer.pushDecodedFrame(seq, decoded, durationMs, flags, sampleCount = decodedCount)
        }
    }

    fun resetBufferForStreamEnd() {
        jitterBuffer.reset()
        hasReceivedAudioEver = false
        lastAudibleAudioElapsedMs = 0L
    }

    fun fadeOutForSleepTimer() {
        targetFadeGain = 0f
    }

    fun restoreFullGain() {
        targetFadeGain = 1f
        fadeGainMultiplier = 1f
    }

    fun setOutputGain(gain: Float) {
        outputGain = gain.coerceIn(0f, 1f)
        synchronized(trackLock) {
            audioSink?.setVolume(outputGain)
        }
    }

    fun isRecentlyAudible(nowMs: Long = clockElapsedMs(), idleWindowMs: Long = 15_000L): Boolean =
        hasReceivedAudioEver && (nowMs - lastAudibleAudioElapsedMs) < idleWindowMs

    internal fun initializeSinkForTest(profile: LatencyProfile = LatencyProfile.MUSIC) {
        synchronized(trackLock) {
            rebuildAudioTrackLocked(profile)
        }
    }

    private fun rebuildAudioTrackLocked(profile: LatencyProfile) {
        runCatching { audioSink?.stopAndRelease() }
        audioSink = sinkFactory(sampleRateHz, channels, profile).apply {
            setVolume(outputGain)
        }
        trackPaused = true
        currentLatencyProfile = profile
    }

    private fun runPlayoutLoop() {
        while (running.get()) {
            val sleepMs = stepPlayoutIteration(clockElapsedMs())
            if (sleepMs > 0L) {
                runCatching { Thread.sleep(sleepMs) }
            }
        }
    }

    /**
     * Executes a single playout step. Returns sleep duration in ms when idle/paused, or 0L if blocking audio write occurred.
     */
    internal fun stepPlayoutIteration(nowElapsedMs: Long = clockElapsedMs()): Long {
        val rebuildProfile = pendingRebuildProfile
        if (rebuildProfile != null) {
            pendingRebuildProfile = null
            if (!trackPaused) {
                writePcmToTrack(fadeOutTail)
            }
            synchronized(trackLock) {
                rebuildAudioTrackLocked(rebuildProfile)
            }
        }

        if (fadeGainMultiplier != targetFadeGain) {
            val step = if (targetFadeGain < fadeGainMultiplier) -0.05f else 0.05f
            fadeGainMultiplier = (fadeGainMultiplier + step).coerceIn(0f, 1f)
        }

        val cadenceMs = currentFrameDurationMs.coerceIn(10, 20)
        val pollScratch = if (cadenceMs <= 10) pollScratch10ms else pollScratch20ms
        val frame = jitterBuffer.pollFrame(pollScratch)
        val elapsedSinceAudible = nowElapsedMs - lastAudibleAudioElapsedMs
        val withinToslinkWarmWindow = toslinkKeepAliveEnabled &&
            hasReceivedAudioEver &&
            elapsedSinceAudible < TOSLINK_WARM_WINDOW_MS
        val withinShortPauseHold = hasReceivedAudioEver &&
            elapsedSinceAudible < SHORT_PAUSE_HOLD_MS

        if (frame != null) {
            val audible = hasAudibleSignal(frame)
            if (audible) {
                hasReceivedAudioEver = true
                lastAudibleAudioElapsedMs = nowElapsedMs
            }
            if (trackPaused && !withinToslinkWarmWindow && !audible) {
                maybeEmitTelemetry(nowElapsedMs, TELEMETRY_IDLE_INTERVAL_MS, emptySpectrumBars)
                return cadenceMs.toLong()
            }
            val processed = when (frame.size) {
                dspScratch10ms.size -> dspScratch10ms
                dspScratch20ms.size -> dspScratch20ms
                else -> ShortArray(frame.size)
            }
            val emitTelemetryNow = (nowElapsedMs - lastTelemetryElapsedMs) >= TELEMETRY_ACTIVE_INTERVAL_MS
            val bands = dsp.processInterleaved(frame, processed, computeSpectrum = emitTelemetryNow)
            if (fadeGainMultiplier < 0.999f) {
                val g = fadeGainMultiplier
                for (i in 0 until frame.size) {
                    processed[i] = (processed[i] * g).roundToInt().toShort()
                }
            }
            writePcmToTrack(processed, frame.size)

            if (emitTelemetryNow) {
                lastTelemetryElapsedMs = nowElapsedMs
                onTelemetry(jitterBuffer.stats(), bands, opusDecoder.lastStatus)
            }
            return 0L
        } else {
            if (withinToslinkWarmWindow || withinShortPauseHold) {
                val silence = if (cadenceMs <= 10) silentFrame10ms else silentFrame20ms
                writePcmToTrack(silence, silence.size)
                maybeEmitTelemetry(nowElapsedMs, TELEMETRY_IDLE_INTERVAL_MS, emptySpectrumBars)
                return 0L
            }
            pauseTrackIfPlaying()
            maybeEmitTelemetry(nowElapsedMs, TELEMETRY_IDLE_INTERVAL_MS, emptySpectrumBars)
            return cadenceMs.toLong()
        }
    }

    private fun maybeEmitTelemetry(nowElapsedMs: Long, intervalMs: Long, bands: FloatArray) {
        if ((nowElapsedMs - lastTelemetryElapsedMs) >= intervalMs) {
            lastTelemetryElapsedMs = nowElapsedMs
            onTelemetry(jitterBuffer.stats(), bands, opusDecoder.lastStatus)
        }
    }

    private fun hasAudibleSignal(pcm: ShortArray, count: Int = pcm.size): Boolean {
        for (i in 0 until count) {
            if (abs(pcm[i].toInt()) > 8) return true
        }
        return false
    }

    private fun writePcmToTrack(pcm: ShortArray, length: Int = pcm.size) {
        synchronized(trackLock) {
            val sink = audioSink ?: return
            if (trackPaused) {
                sink.play()
                trackPaused = false
            }
            sink.write(pcm, length)
        }
    }

    private fun pauseTrackIfPlaying() {
        synchronized(trackLock) {
            val sink = audioSink ?: return
            if (!trackPaused) {
                sink.pause()
                trackPaused = true
            }
        }
    }

    internal fun isTrackPausedForTest(): Boolean = trackPaused
    internal fun currentFadeMultiplierForTest(): Float = fadeGainMultiplier

    private fun bytesToShortArrayLe(bytes: ByteArray): ShortArray {
        val sampleCount = bytes.size / 2
        val shorts = when (sampleCount) {
            rawDecodeScratch10ms.size -> rawDecodeScratch10ms
            rawDecodeScratch20ms.size -> rawDecodeScratch20ms
            else -> ShortArray(sampleCount)
        }
        for (i in 0 until sampleCount) {
            val lo = bytes[i * 2].toInt() and 0xFF
            val hi = bytes[i * 2 + 1].toInt()
            shorts[i] = ((hi shl 8) or lo).toShort()
        }
        return shorts
    }

    companion object {
        private const val TAG = "WaveBridgeAudioOut"
        const val TOSLINK_WARM_WINDOW_MS: Long = 45_000L
        const val SHORT_PAUSE_HOLD_MS: Long = 1_800L
        const val TELEMETRY_ACTIVE_INTERVAL_MS: Long = 100L
        const val TELEMETRY_IDLE_INTERVAL_MS: Long = 250L

        internal fun computeTargetSinkBufferBytes(
            minBufBytes: Int,
            sampleRateHz: Int,
            channels: Int,
            profile: LatencyProfile
        ): Int {
            val frameBytes20ms = (sampleRateHz / 50) * channels * 2
            val desiredMin = if (profile == LatencyProfile.VIDEO) {
                frameBytes20ms * 3
            } else {
                frameBytes20ms * 4
            }
            return max(minBufBytes, desiredMin)
        }
    }
}
