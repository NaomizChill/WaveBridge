package com.ilya.tvstream.receiver.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaFormat
import com.ilya.tvstream.receiver.R
import com.ilya.tvstream.shared.protocol.OpusCsdBuilder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.tanh

/**
 * Android platform Opus decoder (`c2.android.opus.decoder`) without native .so libraries.
 * Prefers [AudioFormat.ENCODING_PCM_FLOAT] output with soft-limiting above 0.95f to prevent
 * inter-sample clipping on loud 0 dBFS tracks, falling back to 16-bit PCM when unsupported.
 */
class OpusDecoderEngine(
    private val sampleRateHz: Int = 48_000,
    private val channels: Int = 2,
    context: Context? = null,
    private val codecFactory: () -> MediaCodec = {
        MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
    }
) {
    private val appContext = context?.applicationContext
    private var codec: MediaCodec? = null
    private val bufferInfo = MediaCodec.BufferInfo()
    private var activePcmEncoding: Int = AudioFormat.ENCODING_PCM_16BIT
    private var floatScratch = FloatArray(0)
    var lastStatus: String = appContext?.getString(R.string.tv_decoder_uninitialized) ?: "Not initialized"
        private set

    @Synchronized
    fun ensureStarted(): Boolean {
        if (codec != null) return true
        return startWithPcmEncoding(if (shouldPreferFloatPcmOutput()) AudioFormat.ENCODING_PCM_FLOAT else AudioFormat.ENCODING_PCM_16BIT)
            || startWithPcmEncoding(AudioFormat.ENCODING_PCM_16BIT)
    }

    private fun startWithPcmEncoding(requestedEncoding: Int): Boolean {
        return try {
            val decoder = codecFactory()
            val preSkip = 0
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, sampleRateHz, channels).apply {
                setByteBuffer("csd-0", ByteBuffer.wrap(OpusCsdBuilder.buildOpusHead(sampleRateHz, channels, preSkip)))
                setByteBuffer("csd-1", ByteBuffer.wrap(OpusCsdBuilder.buildLongLe(OpusCsdBuilder.preSkipToCodecDelayNs(preSkip, sampleRateHz))))
                setByteBuffer("csd-2", ByteBuffer.wrap(OpusCsdBuilder.buildLongLe(80_000_000L)))
                setInteger(MediaFormat.KEY_PCM_ENCODING, requestedEncoding)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 4096)
            }
            decoder.configure(format, null, null, 0)
            decoder.start()
            codec = decoder
            activePcmEncoding = readOutputPcmEncoding(decoder, AudioFormat.ENCODING_PCM_16BIT)
            lastStatus = "${decoder.name} OK"
            true
        } catch (t: Throwable) {
            lastStatus = appContext?.getString(
                R.string.tv_decoder_error,
                t.javaClass.simpleName,
                t.message.orEmpty()
            ) ?: "Error: ${t.javaClass.simpleName}: ${t.message}"
            release()
            false
        }
    }

    private fun readOutputPcmEncoding(decoder: MediaCodec, fallbackEncoding: Int): Int =
        runCatching {
            val fmt = decoder.outputFormat
            if (fmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                fmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
            } else {
                fallbackEncoding
            }
        }.getOrDefault(fallbackEncoding)

    @Synchronized
    fun decode(opusPacket: ByteArray, ptsUs: Long, flushFirst: Boolean): ShortArray {
        if (opusPacket.isEmpty()) return ShortArray(0)
        if (!ensureStarted()) return ShortArray(0)
        val decoder = codec ?: return ShortArray(0)

        return try {
            if (flushFirst) {
                decoder.flush()
            }
            var prefetched = ShortArray(0)
            var inIdx = decoder.dequeueInputBuffer(5_000L)
            if (inIdx < 0) {
                prefetched = drainOutput(decoder)
                inIdx = decoder.dequeueInputBuffer(8_000L)
            }
            if (inIdx >= 0) {
                val inBuf = decoder.getInputBuffer(inIdx)
                inBuf?.clear()
                inBuf?.put(opusPacket)
                decoder.queueInputBuffer(inIdx, 0, opusPacket.size, ptsUs, 0)
            }
            val decoded = drainOutput(decoder)
            if (prefetched.isEmpty()) decoded else prefetched + decoded
        } catch (t: Throwable) {
            lastStatus = appContext?.getString(
                R.string.tv_decoder_reset_error,
                t.message.orEmpty()
            ) ?: "Decode error -> reset: ${t.message}"
            release()
            ShortArray(0)
        }
    }

    private fun drainOutput(decoder: MediaCodec): ShortArray {
        var combined = ShortArray(0)
        var attempts = 0
        while (attempts < 8) {
            attempts++
            val outIdx = decoder.dequeueOutputBuffer(bufferInfo, if (combined.isEmpty()) 8_000L else 0L)
            when {
                outIdx >= 0 -> {
                    val outBuf = decoder.getOutputBuffer(outIdx)
                    if (outBuf != null && bufferInfo.size > 0) {
                        outBuf.position(bufferInfo.offset)
                        outBuf.limit(bufferInfo.offset + bufferInfo.size)
                        val chunk = if (activePcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                            val floatBuf = outBuf.order(ByteOrder.nativeOrder()).asFloatBuffer()
                            val count = floatBuf.remaining()
                            if (floatScratch.size < count) {
                                floatScratch = FloatArray(count)
                            }
                            floatBuf.get(floatScratch, 0, count)
                            floatSamplesToLimitedPcm16(floatScratch, count)
                        } else {
                            val shortBuf = outBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            ShortArray(shortBuf.remaining()).also { shortBuf.get(it) }
                        }
                        combined = if (combined.isEmpty()) chunk else combined + chunk
                    }
                    decoder.releaseOutputBuffer(outIdx, false)
                }
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    activePcmEncoding = readOutputPcmEncoding(decoder, AudioFormat.ENCODING_PCM_16BIT)
                    continue
                }
                else -> break
            }
        }
        return combined
    }

    @Synchronized
    fun release() {
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
        activePcmEncoding = AudioFormat.ENCODING_PCM_16BIT
    }

    internal fun activePcmEncodingForTest(): Int = activePcmEncoding

    companion object {
        private const val FLOAT_SOFT_LIMIT_THRESHOLD = 0.95f
        private const val FLOAT_SOFT_LIMIT_HEADROOM = 0.045f

        fun shouldPreferFloatPcmOutput(): Boolean = true

        fun floatSamplesToLimitedPcm16(floats: FloatArray, count: Int = floats.size): ShortArray {
            val out = ShortArray(count)
            for (i in 0 until count) {
                val x = floats[i]
                val limited = if (!x.isFinite()) {
                    0f
                } else {
                    val ax = abs(x)
                    if (ax <= FLOAT_SOFT_LIMIT_THRESHOLD) {
                        x
                    } else {
                        val excess = (ax - FLOAT_SOFT_LIMIT_THRESHOLD) / FLOAT_SOFT_LIMIT_HEADROOM
                        sign(x) * (FLOAT_SOFT_LIMIT_THRESHOLD + FLOAT_SOFT_LIMIT_HEADROOM * tanh(excess.toDouble()).toFloat())
                    }
                }
                out[i] = (limited * 32767.0f).roundToInt().coerceIn(-32767, 32767).toShort()
            }
            return out
        }
    }
}
