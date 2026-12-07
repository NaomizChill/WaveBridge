package com.ilya.tvstream.shared.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder

object OpusCsdBuilder {
    private val MAGIC = "OpusHead".encodeToByteArray()

    /**
     * Builds an RFC 7845 19-byte OpusHead Identification Header (CSD-0 for Android c2.android.opus.decoder).
     */
    fun buildOpusHead(
        sampleRateHz: Int = 48_000,
        channels: Int = 2,
        preSkip: Int = 0
    ): ByteArray {
        require(channels in 1..2) { "Unsupported Opus mapping family 0 channels: $channels" }
        require(preSkip >= 0) { "Negative preSkip: $preSkip" }
        val buf = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(MAGIC)
        buf.put(1) // Version 1
        buf.put(channels.toByte())
        buf.putShort(preSkip.toShort())
        buf.putInt(sampleRateHz)
        buf.putShort(0) // Output gain 0 dB
        buf.put(0) // Channel mapping family 0 (mono/stereo)
        return buf.array()
    }

    fun buildLongLe(value: Long): ByteArray =
        ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array()

    fun preSkipToCodecDelayNs(preSkipSamples: Int, sampleRateHz: Int = 48_000): Long {
        require(preSkipSamples >= 0) { "Negative preSkipSamples: $preSkipSamples" }
        require(sampleRateHz > 0) { "Invalid sampleRateHz: $sampleRateHz" }
        return (preSkipSamples.toLong() * 1_000_000_000L) / sampleRateHz.toLong()
    }
}
