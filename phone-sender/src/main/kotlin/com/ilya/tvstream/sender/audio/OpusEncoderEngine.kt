package com.ilya.tvstream.sender.audio

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaFormat
import com.ilya.tvstream.shared.protocol.AudioCodecMode
import com.ilya.tvstream.shared.protocol.AudioQualityPolicy
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Wraps Android's `c2.android.opus.encoder` (48 kHz stereo, 20 ms frames).
 * Strips `MediaCodec.BUFFER_FLAG_CODEC_CONFIG` (`OpusHead`), applies -1.2 dB input headroom
 * to prevent MDCT clipping on full-scale peaks, drains queued output on busy input,
 * and recreates the encoder when the bitrate changes.
 */
class OpusEncoderEngine(
    private val sampleRateHz: Int = 48_000,
    private val channels: Int = 2,
    private val codecFactory: () -> MediaCodec = {
        MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
    }
) {
    private var codec: MediaCodec? = null
    private val bufferInfo = MediaCodec.BufferInfo()
    private var currentBitrateBps: Int = 192_000
    private var headroomScratch = ShortArray(0)

    @Synchronized
    fun currentBitrateBpsForTest(): Int = currentBitrateBps

    @Synchronized
    fun ensureStarted(bitrateKbps: Int): Boolean {
        val opusBitrate = AudioQualityPolicy.effectiveBitrateKbps(AudioCodecMode.OPUS_20MS, bitrateKbps)
        val targetBps = opusBitrate * 1000
        if (codec != null) {
            if (targetBps != currentBitrateBps) {
                release()
                return startFreshEncoder(targetBps)
            }
            return true
        }
        return startFreshEncoder(targetBps)
    }

    private fun startFreshEncoder(targetBps: Int): Boolean {
        return try {
            currentBitrateBps = targetBps
            val encoder = codecFactory()
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, sampleRateHz, channels).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, targetBps)
                setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 8192)
            }
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            codec = encoder
            true
        } catch (_: Throwable) {
            release()
            false
        }
    }

    @Synchronized
    fun encodeFrame20ms(pcm: ShortArray, ptsUs: Long, bitrateKbps: Int): ByteArray? {
        if (pcm.isEmpty()) return null
        if (!ensureStarted(bitrateKbps)) return null
        val encoder = codec ?: return null

        return try {
            var prefetchedPacket: ByteArray? = null
            var inIdx = encoder.dequeueInputBuffer(5_000L)
            if (inIdx < 0) {
                // Free queued output buffers first, then retry input dequeue so 20ms frame isn't lost
                prefetchedPacket = drainFirstNonConfigPacket(encoder)
                inIdx = encoder.dequeueInputBuffer(8_000L)
            }
            if (inIdx < 0) {
                return prefetchedPacket
            }

            if (headroomScratch.size < pcm.size) {
                headroomScratch = ShortArray(pcm.size)
            }
            applyInputHeadroom(pcm, headroomScratch)

            val inBuf = encoder.getInputBuffer(inIdx) ?: return prefetchedPacket
            inBuf.clear()
            inBuf.order(ByteOrder.LITTLE_ENDIAN)
            inBuf.asShortBuffer().put(headroomScratch, 0, pcm.size)
            encoder.queueInputBuffer(inIdx, 0, pcm.size * 2, ptsUs, 0)
            drainFirstNonConfigPacket(encoder) ?: prefetchedPacket
        } catch (_: Throwable) {
            release()
            null
        }
    }

    private fun drainFirstNonConfigPacket(encoder: MediaCodec): ByteArray? {
        var attempts = 0
        while (attempts < 8) {
            attempts++
            // Retain wait timeout across CODEC_CONFIG / FORMAT_CHANGED so first real Opus packet isn't lost
            val outIdx = encoder.dequeueOutputBuffer(bufferInfo, 8_000L)
            when {
                outIdx >= 0 -> {
                    val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    val outBuf = encoder.getOutputBuffer(outIdx)
                    val packet: ByteArray? = if (!isConfig && outBuf != null && bufferInfo.size > 0) {
                        ByteArray(bufferInfo.size).also { dst ->
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            outBuf.get(dst)
                        }
                    } else {
                        null
                    }
                    encoder.releaseOutputBuffer(outIdx, false)
                    if (isConfig) continue
                    if (packet != null) return packet
                }
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> continue
                else -> return null
            }
        }
        return null
    }

    @Synchronized
    fun release() {
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
    }

    companion object {
        // ~ -1.2 dB headroom avoids MDCT inter-sample overs clipping on hot 0 dBFS signals
        private const val INPUT_HEADROOM_GAIN: Float = 0.87096356f

        internal fun applyInputHeadroom(src: ShortArray, dst: ShortArray) {
            for (i in src.indices) {
                dst[i] = (src[i].toFloat() * INPUT_HEADROOM_GAIN)
                    .roundToInt()
                    .coerceIn(-32767, 32767)
                    .toShort()
            }
        }
    }
}
