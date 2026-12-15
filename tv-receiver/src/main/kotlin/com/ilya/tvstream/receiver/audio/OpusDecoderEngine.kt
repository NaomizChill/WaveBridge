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
    class DecodedPcmSlice(initialCapacity: Int = 4096) {
        var samples: ShortArray = ShortArray(initialCapacity)
            private set
        var length: Int = 0

        internal fun ensureCapacity(needed: Int): ShortArray {
            if (samples.size < needed) {
                samples = samples.copyOf(maxOf(needed, samples.size * 2))
            }
            return samples
        }
    }

    private var codec: MediaCodec? = null
    private val bufferInfo = MediaCodec.BufferInfo()
    private var activePcmEncoding: Int = AudioFormat.ENCODING_PCM_16BIT
    private var floatScratch = FloatArray(4096)
    private val legacyDecodeSlice = DecodedPcmSlice(4096)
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
    fun decodeInto(opusPacket: ByteArray, ptsUs: Long, flushFirst: Boolean, out: DecodedPcmSlice): Int {
        out.length = 0
        if (opusPacket.isEmpty()) return 0
        if (!ensureStarted()) return 0
        val decoder = codec ?: return 0

        return try {
            if (flushFirst) {
                decoder.flush()
            }
            var inIdx = decoder.dequeueInputBuffer(5_000L)
            if (inIdx < 0) {
                drainOutputInto(decoder, out)
                inIdx = decoder.dequeueInputBuffer(8_000L)
            }
            if (inIdx >= 0) {
                val inBuf = decoder.getInputBuffer(inIdx)
                inBuf?.clear()
                inBuf?.put(opusPacket)
                decoder.queueInputBuffer(inIdx, 0, opusPacket.size, ptsUs, 0)
            }
            drainOutputInto(decoder, out)
            out.length
        } catch (t: Throwable) {
            lastStatus = appContext?.getString(
                R.string.tv_decoder_reset_error,
                t.message.orEmpty()
            ) ?: "Decode error -> reset: ${t.message}"
            release()
            out.length = 0
            0
        }
    }

    @Synchronized
    fun decode(opusPacket: ByteArray, ptsUs: Long, flushFirst: Boolean): ShortArray {
        val count = decodeInto(opusPacket, ptsUs, flushFirst, legacyDecodeSlice)
        return if (count == 0) EMPTY_SHORTS else legacyDecodeSlice.samples.copyOf(count)
    }

    private fun drainOutputInto(decoder: MediaCodec, out: DecodedPcmSlice) {
        var attempts = 0
        while (attempts < 8) {
            attempts++
            val outIdx = decoder.dequeueOutputBuffer(bufferInfo, if (out.length == 0) 8_000L else 0L)
            when {
                outIdx >= 0 -> {
                    val outBuf = decoder.getOutputBuffer(outIdx)
                    if (outBuf != null && bufferInfo.size > 0) {
                        outBuf.position(bufferInfo.offset)
                        outBuf.limit(bufferInfo.offset + bufferInfo.size)
                        if (activePcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                            val floatBuf = outBuf.order(ByteOrder.nativeOrder()).asFloatBuffer()
                            val count = floatBuf.remaining()
                            if (floatScratch.size < count) {
                                floatScratch = FloatArray(count)
                            }
                            floatBuf.get(floatScratch, 0, count)
                            val dst = out.ensureCapacity(out.length + count)
                            floatSamplesToLimitedPcm16Into(floatScratch, count, dst, out.length)
                            out.length += count
                        } else {
                            val shortBuf = outBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            val count = shortBuf.remaining()
                            val dst = out.ensureCapacity(out.length + count)
                            shortBuf.get(dst, out.length, count)
                            out.length += count
                        }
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

        private val EMPTY_SHORTS = ShortArray(0)

        fun shouldPreferFloatPcmOutput(): Boolean = true

        fun floatSamplesToLimitedPcm16Into(
            floats: FloatArray,
            count: Int,
            out: ShortArray,
            outOffset: Int = 0
        ) {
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
                out[outOffset + i] = (limited * 32767.0f).roundToInt().coerceIn(-32767, 32767).toShort()
            }
        }

        fun floatSamplesToLimitedPcm16(floats: FloatArray, count: Int = floats.size): ShortArray {
            if (count <= 0) return EMPTY_SHORTS
            val out = ShortArray(count)
            floatSamplesToLimitedPcm16Into(floats, count, out, 0)
            return out
        }
    }
}
