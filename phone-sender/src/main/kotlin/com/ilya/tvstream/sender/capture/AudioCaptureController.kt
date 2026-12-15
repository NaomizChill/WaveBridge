package com.ilya.tvstream.sender.capture

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import com.ilya.tvstream.sender.R
import com.ilya.tvstream.sender.audio.OpusEncoderEngine
import com.ilya.tvstream.shared.protocol.AudioCodecMode
import com.ilya.tvstream.shared.protocol.AudioFrameFlags
import com.ilya.tvstream.shared.protocol.AudioFramePacket
import com.ilya.tvstream.shared.protocol.AudioQualityPolicy
import java.io.DataInputStream
import java.io.EOFException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

class AudioCaptureController(
    private val sampleRateHz: Int = 48_000,
    private val channels: Int = 2,
    private val encoder: OpusEncoderEngine = OpusEncoderEngine(sampleRateHz, channels),
    private val clockElapsedMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val clockElapsedNanos: () -> Long = { SystemClock.elapsedRealtimeNanos() },
    private val onEncodedPacket: (AudioFramePacket) -> Unit,
    private val onCaptureError: (String) -> Unit,
    private val onShizukuZeroPcmHintChanged: (Boolean) -> Unit = {},
    context: Context? = null
) {
    private val appContext = context?.applicationContext
    private val silenceDetector = SilenceDetector(
        silenceThresholdRms = DIALOGUE_SILENCE_THRESHOLD_RMS,
        holdoverMs = DIALOGUE_DTX_HOLDOVER_MS,
        dtxIntervalMs = 200L
    )
    private val running = AtomicBoolean(false)
    private val seqCounter = AtomicLong(0L)
    private val rawBytes10ms = (sampleRateHz / 100) * channels * 2
    private val rawBytes20ms = (sampleRateHz / 50) * channels * 2
    private val pcmPayloadPool10ms = ConcurrentLinkedQueue<ByteArray>()
    private val pcmPayloadPool20ms = ConcurrentLinkedQueue<ByteArray>()

    @Volatile var codecMode: AudioCodecMode = AudioCodecMode.OPUS_20MS
    @Volatile var bitrateKbps: Int = 192
    @Volatile var forceDiscontinuityNext: Boolean = true
    @Volatile var externalPaused: Boolean = false
    @Volatile var isShizukuCapture: Boolean = false

    private var exactZeroStartMs: Long = 0L
    private var exactZeroHintActive: Boolean = false
    private var captureThread: Thread? = null

    @SuppressLint("MissingPermission")
    fun startMediaProjectionCapture(
        projection: MediaProjection,
        appFilter: ResolvedAudioAppFilter = ResolvedAudioAppFilter.AllMedia
    ) {
        stop()
        isShizukuCapture = false
        if (appFilter is ResolvedAudioAppFilter.InvalidEmptySelection) {
            onCaptureError(
                appContext?.getString(R.string.phone_app_filter_empty_error)
                    ?: "Select at least one installed app for Per-App audio capture"
            )
            return
        }
        val record = try {
            val config = buildPlaybackCaptureConfiguration(projection, appFilter)

            val rawMinBuf = AudioRecord.getMinBufferSize(
                sampleRateHz,
                AudioFormat.CHANNEL_IN_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val minBuf = (rawMinBuf.coerceAtLeast(3840) * 3).coerceAtLeast(3840 * 8)

            AudioRecord.Builder()
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRateHz)
                        .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                        .build()
                )
                .setBufferSizeInBytes(minBuf)
                .setAudioPlaybackCaptureConfig(config)
                .build()
        } catch (t: Throwable) {
            onCaptureError(
                appContext?.getString(R.string.phone_err_capture_unavailable, t.message.orEmpty())
                    ?: "AudioPlaybackCapture unavailable: ${t.message}"
            )
            return
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            onCaptureError(
                appContext?.getString(R.string.phone_err_capture_uninit)
                    ?: "AudioPlaybackCapture not initialized (check RECORD_AUDIO)"
            )
            return
        }

        running.set(true)
        silenceDetector.reset()
        forceDiscontinuityNext = true

        captureThread = thread(name = "WaveBridgeCapture", priority = Thread.MAX_PRIORITY) {
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
            try {
                record.startRecording()
                val read20ms = ShortArray((sampleRateHz / 50) * channels)
                val read10ms = ShortArray((sampleRateHz / 100) * channels)
                while (running.get()) {
                    val buf = if (codecMode == AudioCodecMode.PCM_10MS) read10ms else read20ms
                    val durationMs = if (codecMode == AudioCodecMode.PCM_10MS) 10 else 20
                    var filled = 0
                    var readError = 0
                    while (filled < buf.size && running.get()) {
                        val n = record.read(buf, filled, buf.size - filled)
                        if (n <= 0) {
                            readError = n
                            break
                        }
                        filled += n
                    }
                    if (!running.get()) break
                    if (filled < buf.size) {
                        onCaptureError(
                            appContext?.getString(R.string.phone_err_capture_interrupted, readError)
                                ?: "Audio capture interrupted by OS (code $readError)"
                        )
                        break
                    }
                    processCapturedPcm(buf, durationMs)
                }
            } catch (t: Throwable) {
                if (running.get()) {
                    onCaptureError(
                        appContext?.getString(R.string.phone_err_capture_generic, t.message.orEmpty())
                            ?: "Audio capture error: ${t.message}"
                    )
                }
            } finally {
                runCatching { record.stop() }
                runCatching { record.release() }
                encoder.release()
            }
        }
    }

    fun startShizukuPipeCapture(readFd: ParcelFileDescriptor) {
        stop()
        isShizukuCapture = true
        running.set(true)
        silenceDetector.reset()
        forceDiscontinuityNext = true

        captureThread = thread(name = "WaveBridgeShizukuPipe", priority = Thread.MAX_PRIORITY) {
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
            DataInputStream(ParcelFileDescriptor.AutoCloseInputStream(readFd)).use { input ->
                pumpShizukuPipeLoop(input)
            }
        }
    }

    internal fun pumpShizukuPipeLoop(input: DataInputStream, standaloneForTest: Boolean = false) {
        if (standaloneForTest) {
            running.set(true)
            silenceDetector.reset()
            forceDiscontinuityNext = true
        }
        val frameSamples20ms = (sampleRateHz / 50) * channels
        val frameSamples10ms = (sampleRateHz / 100) * channels
        val accumulator = ShortArray(frameSamples20ms * 2)
        val frameOut10ms = ShortArray(frameSamples10ms)
        val frameOut20ms = ShortArray(frameSamples20ms)
        var rawBuf = ByteArray(4096)
        var shortsBuf = ShortArray(2048)
        var accOffset = 0
        try {
            while (running.get()) {
                val packetByteLen = try {
                    input.readInt()
                } catch (_: EOFException) {
                    if (running.get()) {
                        onCaptureError(appContext?.getString(R.string.phone_err_shizuku_closed) ?: "Shizuku pipe closed")
                    }
                    break
                }
                if (packetByteLen <= 0 || packetByteLen > 65_536) {
                    if (running.get()) {
                        onCaptureError(
                            appContext?.getString(R.string.phone_err_shizuku_bad_packet, packetByteLen)
                                ?: "Invalid Shizuku packet ($packetByteLen)"
                        )
                    }
                    break
                }
                if (packetByteLen > rawBuf.size) {
                    rawBuf = ByteArray(packetByteLen)
                }
                input.readFully(rawBuf, 0, packetByteLen)
                val sampleCount = packetByteLen / 2
                if (sampleCount > shortsBuf.size) {
                    shortsBuf = ShortArray(sampleCount)
                }
                bytesToShortsLeInto(rawBuf, sampleCount, shortsBuf)
                var srcOff = 0
                while ((srcOff < sampleCount || accOffset >= currentTargetSize(frameSamples10ms, frameSamples20ms)) && running.get()) {
                    val targetSize = currentTargetSize(frameSamples10ms, frameSamples20ms)
                    val spaceLeft = (targetSize - accOffset).coerceAtLeast(0)
                    val copyCount = minOf(sampleCount - srcOff, spaceLeft)
                    if (copyCount > 0) {
                        shortsBuf.copyInto(accumulator, destinationOffset = accOffset, startIndex = srcOff, endIndex = srcOff + copyCount)
                        accOffset += copyCount
                        srcOff += copyCount
                    }
                    if (accOffset >= targetSize) {
                        val durationMs = if (targetSize <= frameSamples10ms) 10 else 20
                        val outFrame = if (targetSize == frameSamples10ms) frameOut10ms else frameOut20ms
                        accumulator.copyInto(outFrame, destinationOffset = 0, startIndex = 0, endIndex = targetSize)
                        processCapturedPcm(outFrame, durationMs)
                        val rem = accOffset - targetSize
                        if (rem > 0) {
                            accumulator.copyInto(accumulator, destinationOffset = 0, startIndex = targetSize, endIndex = accOffset)
                        }
                        accOffset = rem
                    }
                }
            }
        } catch (t: Throwable) {
            if (running.get()) {
                onCaptureError(
                    appContext?.getString(R.string.phone_err_shizuku_pipe_error, t.message.orEmpty())
                        ?: "Shizuku pipe closed: ${t.message}"
                )
            }
        } finally {
            encoder.release()
        }
    }

    private fun currentTargetSize(samples10ms: Int, samples20ms: Int): Int =
        if (codecMode == AudioCodecMode.PCM_10MS) samples10ms else samples20ms

    internal fun processCapturedPcm(pcm: ShortArray, durationMs: Int) {
        val nowMs = clockElapsedMs()
        val ptsUs = clockElapsedNanos() / 1000L
        updateExactZeroWindow(pcm, nowMs)

        if (externalPaused) {
            val dec = silenceDetector.evaluate(EMPTY_SHORTS, durationMs, nowMs, holdoverOverrideMs = EXTERNAL_PAUSE_HOLDOVER_MS)
            if (dec == SilenceDecision.SEND_SILENCE_DTX) {
                onEncodedPacket(
                    AudioFramePacket(
                        seq = seqCounter.getAndIncrement(),
                        captureTimestampUs = ptsUs,
                        durationMs = durationMs,
                        flags = AudioFrameFlags.SILENCE_DTX,
                        payload = EMPTY_BYTES
                    )
                )
            }
            return
        }

        val silenceDecision = silenceDetector.evaluate(pcm, durationMs, nowMs)
        when (silenceDecision) {
            SilenceDecision.SKIP -> return
            SilenceDecision.SEND_SILENCE_DTX -> {
                onEncodedPacket(
                    AudioFramePacket(
                        seq = seqCounter.getAndIncrement(),
                        captureTimestampUs = ptsUs,
                        durationMs = durationMs,
                        flags = AudioFrameFlags.SILENCE_DTX,
                        payload = EMPTY_BYTES
                    )
                )
            }
            SilenceDecision.SEND_AUDIO -> {
                val payload = when (codecMode) {
                    AudioCodecMode.PCM_10MS, AudioCodecMode.PCM_20MS -> shortsToBytesLe(pcm)
                    AudioCodecMode.OPUS_20MS -> {
                        val opusKbps = AudioQualityPolicy.effectiveBitrateKbps(AudioCodecMode.OPUS_20MS, bitrateKbps)
                        encoder.encodeFrame20ms(pcm, ptsUs, opusKbps) ?: return
                    }
                }
                var flags = when (codecMode) {
                    AudioCodecMode.PCM_10MS -> AudioFrameFlags.RAW_PCM_10MS or AudioFrameFlags.VIDEO_LOW_LATENCY
                    AudioCodecMode.PCM_20MS -> AudioFrameFlags.RAW_PCM_20MS
                    AudioCodecMode.OPUS_20MS -> 0
                }
                if (forceDiscontinuityNext) {
                    flags = flags or AudioFrameFlags.DISCONTINUITY
                    forceDiscontinuityNext = false
                }
                onEncodedPacket(
                    AudioFramePacket(
                        seq = seqCounter.getAndIncrement(),
                        captureTimestampUs = ptsUs,
                        durationMs = durationMs,
                        flags = flags,
                        payload = payload
                    )
                )
            }
        }
    }

    private fun updateExactZeroWindow(pcm: ShortArray, nowMs: Long) {
        if (!isShizukuCapture || externalPaused) {
            clearExactZeroHint()
            return
        }
        val allZero = pcm.isEmpty() || pcm.all { it == 0.toShort() }
        if (!allZero) {
            clearExactZeroHint()
            return
        }
        if (exactZeroStartMs == 0L) {
            exactZeroStartMs = nowMs
        } else if (!exactZeroHintActive && (nowMs - exactZeroStartMs) >= SHIZUKU_ZERO_PCM_HINT_THRESHOLD_MS) {
            exactZeroHintActive = true
            onShizukuZeroPcmHintChanged(true)
        }
    }

    private fun clearExactZeroHint() {
        exactZeroStartMs = 0L
        if (exactZeroHintActive) {
            exactZeroHintActive = false
            onShizukuZeroPcmHintChanged(false)
        }
    }

    fun beginStop() {
        running.set(false)
        isShizukuCapture = false
        clearExactZeroHint()
        captureThread?.interrupt()
    }

    fun stop() {
        beginStop()
        runCatching { captureThread?.join(400) }
        captureThread = null
        pcmPayloadPool10ms.clear()
        pcmPayloadPool20ms.clear()
        encoder.release()
    }

    internal fun recyclePcmPayload(packet: AudioFramePacket) {
        if ((packet.flags and (AudioFrameFlags.RAW_PCM_10MS or AudioFrameFlags.RAW_PCM_20MS)) == 0) return
        val pool = poolForRawByteLen(packet.payload.size) ?: return
        if (pool.size < MAX_POOLED_PCM_BUFFERS) {
            pool.offer(packet.payload)
        }
    }

    private fun poolForRawByteLen(byteLen: Int): ConcurrentLinkedQueue<ByteArray>? = when (byteLen) {
        rawBytes10ms -> pcmPayloadPool10ms
        rawBytes20ms -> pcmPayloadPool20ms
        else -> null
    }

    private fun bytesToShortsLeInto(bytes: ByteArray, sampleCount: Int, dst: ShortArray) {
        for (i in 0 until sampleCount) {
            val lo = bytes[i * 2].toInt() and 0xFF
            val hi = bytes[i * 2 + 1].toInt()
            dst[i] = ((hi shl 8) or lo).toShort()
        }
    }

    private fun shortsToBytesLe(shorts: ShortArray): ByteArray {
        val byteLen = shorts.size * 2
        val out = poolForRawByteLen(byteLen)?.poll()?.takeIf { it.size == byteLen } ?: ByteArray(byteLen)
        for (i in shorts.indices) {
            val v = shorts[i].toInt()
            out[i * 2] = (v and 0xFF).toByte()
            out[i * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
        }
        return out
    }

    internal fun buildPlaybackCaptureConfiguration(
        projection: MediaProjection,
        appFilter: ResolvedAudioAppFilter
    ): AudioPlaybackCaptureConfiguration {
        val builder = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .addMatchingUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        val (includeUids, excludeUids) = computeMediaProjectionFilterPlan(appFilter)
        for (uid in includeUids) {
            builder.addMatchingUid(uid)
        }
        for (uid in excludeUids) {
            builder.excludeUid(uid)
        }
        return builder.build()
    }

    companion object {
        const val DIALOGUE_SILENCE_THRESHOLD_RMS = 12.0
        const val DIALOGUE_DTX_HOLDOVER_MS = 1_800L
        const val EXTERNAL_PAUSE_HOLDOVER_MS = 400L
        const val SHIZUKU_ZERO_PCM_HINT_THRESHOLD_MS = 2_000L
        private const val MAX_POOLED_PCM_BUFFERS = 16
        private val EMPTY_SHORTS = ShortArray(0)
        private val EMPTY_BYTES = ByteArray(0)

        internal fun computeMediaProjectionFilterPlan(appFilter: ResolvedAudioAppFilter): Pair<IntArray, IntArray> =
            when (appFilter) {
                is ResolvedAudioAppFilter.AllMedia -> IntArray(0) to IntArray(0)
                is ResolvedAudioAppFilter.IncludeUids -> {
                    val distinct = appFilter.uids.filter { it > 0 }.distinct().toIntArray()
                    require(distinct.isNotEmpty()) { "IncludeUids requires at least one valid UID" }
                    distinct to IntArray(0)
                }
                is ResolvedAudioAppFilter.ExcludeUids -> {
                    val distinct = appFilter.uids.filter { it > 0 }.distinct().toIntArray()
                    IntArray(0) to distinct
                }
                is ResolvedAudioAppFilter.InvalidEmptySelection -> IntArray(0) to IntArray(0)
            }
    }
}
