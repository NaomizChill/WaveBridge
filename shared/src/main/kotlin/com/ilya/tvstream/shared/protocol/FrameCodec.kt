package com.ilya.tvstream.shared.protocol

import java.io.EOFException
import java.io.InputStream

data class RawFrame(
    val type: MsgType,
    val payload: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RawFrame) return false
        return type == other.type && payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int = 31 * type.hashCode() + payload.contentHashCode()
}

object FrameCodec {
    const val MAGIC_0: Byte = 0x57 // 'W'
    const val MAGIC_1: Byte = 0x42 // 'B'
    const val PROTOCOL_VERSION: Byte = 0x01
    const val HEADER_BYTES: Int = 8
    const val MAX_PAYLOAD_BYTES: Int = 524_288

    fun encodedSize(payloadSize: Int): Int = HEADER_BYTES + payloadSize

    fun encode(type: MsgType, payload: ByteArray): ByteArray {
        if (payload.size > MAX_PAYLOAD_BYTES) {
            throw ProtocolException("Payload size ${payload.size} exceeds max $MAX_PAYLOAD_BYTES")
        }
        val out = ByteArray(HEADER_BYTES + payload.size)
        encodeInto(type, payload, out)
        return out
    }

    /**
     * Writes one framed control/generic message directly into [dst] without allocating a [ByteBuffer].
     * Returns the total encoded frame byte count.
     */
    fun encodeInto(type: MsgType, payload: ByteArray, dst: ByteArray): Int {
        if (payload.size > MAX_PAYLOAD_BYTES) {
            throw ProtocolException("Payload size ${payload.size} exceeds max $MAX_PAYLOAD_BYTES")
        }
        val totalSize = HEADER_BYTES + payload.size
        require(dst.size >= totalSize) { "Destination buffer ${dst.size} < required $totalSize" }
        writeHeaderInto(dst, type.code, payload.size)
        payload.copyInto(dst, destinationOffset = HEADER_BYTES)
        return totalSize
    }

    /**
     * Writes a framed [AudioFramePacket] directly into [dst] in a single pass,
     * eliminating intermediate [ByteBuffer] and [ByteArray] copies on the hot audio path.
     */
    fun encodeAudioPacketInto(packet: AudioFramePacket, dst: ByteArray): Int {
        val bodySize = AudioFramePacket.HEADER_SIZE + packet.payload.size
        if (bodySize > MAX_PAYLOAD_BYTES) {
            throw ProtocolException("Payload size $bodySize exceeds max $MAX_PAYLOAD_BYTES")
        }
        val totalSize = HEADER_BYTES + bodySize
        require(dst.size >= totalSize) { "Destination buffer ${dst.size} < required $totalSize" }
        writeHeaderInto(dst, MsgType.AUDIO_FRAME.code, bodySize)
        val seq = (packet.seq and 0xFFFF_FFFFL).toInt()
        writeIntBe(dst, HEADER_BYTES, seq)
        writeLongBe(dst, HEADER_BYTES + 4, packet.captureTimestampUs)
        dst[HEADER_BYTES + 12] = ((packet.durationMs ushr 8) and 0xFF).toByte()
        dst[HEADER_BYTES + 13] = (packet.durationMs and 0xFF).toByte()
        dst[HEADER_BYTES + 14] = (packet.flags and 0xFF).toByte()
        packet.payload.copyInto(dst, destinationOffset = HEADER_BYTES + AudioFramePacket.HEADER_SIZE)
        return totalSize
    }

    private fun writeHeaderInto(dst: ByteArray, typeCode: Byte, payloadSize: Int) {
        dst[0] = MAGIC_0
        dst[1] = MAGIC_1
        dst[2] = PROTOCOL_VERSION
        dst[3] = typeCode
        writeIntBe(dst, 4, payloadSize)
    }

    private fun writeIntBe(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = ((value ushr 24) and 0xFF).toByte()
        dst[offset + 1] = ((value ushr 16) and 0xFF).toByte()
        dst[offset + 2] = ((value ushr 8) and 0xFF).toByte()
        dst[offset + 3] = (value and 0xFF).toByte()
    }

    private fun writeLongBe(dst: ByteArray, offset: Int, value: Long) {
        dst[offset] = ((value ushr 56) and 0xFF).toByte()
        dst[offset + 1] = ((value ushr 48) and 0xFF).toByte()
        dst[offset + 2] = ((value ushr 40) and 0xFF).toByte()
        dst[offset + 3] = ((value ushr 32) and 0xFF).toByte()
        dst[offset + 4] = ((value ushr 24) and 0xFF).toByte()
        dst[offset + 5] = ((value ushr 16) and 0xFF).toByte()
        dst[offset + 6] = ((value ushr 8) and 0xFF).toByte()
        dst[offset + 7] = (value and 0xFF).toByte()
    }

    /**
     * Reads one framed message from [input].
     * Returns null only when [input] reaches clean EOF before reading any byte of the next frame.
     * Resyncs byte-by-byte across corrupt prefixes until `'WB' 0x01 <validType>`.
     */
    class ReadScratch {
        internal val window = ByteArray(4)
        internal val lenBytes = ByteArray(4)
        internal var payloadScratch = ByteArray(DEFAULT_SCRATCH_PAYLOAD_BYTES)
        @PublishedApi
        internal var lastMsgType: MsgType = MsgType.AUDIO_FRAME
    }

    private const val DEFAULT_SCRATCH_PAYLOAD_BYTES: Int = 4096
    private const val MAX_REUSABLE_SCRATCH_BYTES: Int = 16_384
    @PublishedApi
    internal val EMPTY_BYTES = ByteArray(0)
    @PublishedApi
    internal val threadLocalReadScratch: ThreadLocal<ReadScratch> = ThreadLocal.withInitial { ReadScratch() }

    /**
     * Reads one framed packet from [input]. Scans forward to resync on ['W','B',1,<type>] if corrupted.
     * Reuses a thread-local header scratch buffer to avoid per-packet small allocations.
     * Returns null on clean EOF before the start of a frame.
     */
    fun readFrame(input: InputStream): RawFrame? = readFrame(input, threadLocalReadScratch.get()!!)

    fun readFrame(input: InputStream, scratch: ReadScratch): RawFrame? {
        val length = readNextHeader(input, scratch)
        if (length < 0) return null
        val payload = if (length == 0) EMPTY_BYTES else readExact(input, length)
        return RawFrame(scratch.lastMsgType, payload)
    }

    /**
     * Reads the next frame into [scratch]'s reusable payload buffer (for payloads <= 16 KB) and invokes [onFrame]
     * inline without allocating a [RawFrame] or intermediate header/payload [ByteArray] on the hot audio path.
     * Note: `payloadBuffer` is valid only for the duration of [onFrame].
     * Returns `false` on clean EOF before the next frame header.
     */
    inline fun readNextFrame(
        input: InputStream,
        onFrame: (type: MsgType, payloadBuffer: ByteArray, length: Int) -> Unit
    ): Boolean = readNextFrame(input, threadLocalReadScratch.get()!!, onFrame)

    inline fun readNextFrame(
        input: InputStream,
        scratch: ReadScratch,
        onFrame: (type: MsgType, payloadBuffer: ByteArray, length: Int) -> Unit
    ): Boolean {
        val length = readNextHeader(input, scratch)
        if (length < 0) return false
        val buffer = if (length == 0) {
            EMPTY_BYTES
        } else {
            acquireAndReadPayload(input, scratch, length)
        }
        onFrame(scratch.lastMsgType, buffer, length)
        return true
    }

    @PublishedApi
    internal fun readNextHeader(input: InputStream, scratch: ReadScratch): Int {
        val window = scratch.window
        val lenBytes = scratch.lenBytes
        var filled = 0

        while (true) {
            while (filled < 4) {
                val b = input.read()
                if (b == -1) {
                    if (filled == 0) return -1
                    throw EOFException("Unexpected EOF while searching frame header")
                }
                window[filled++] = b.toByte()
            }

            val msgType = if (window[0] == MAGIC_0 && window[1] == MAGIC_1 && window[2] == PROTOCOL_VERSION) {
                MsgType.fromCode(window[3])
            } else {
                null
            }

            if (msgType != null) {
                readExactInto(input, lenBytes, 4)
                val length = ((lenBytes[0].toInt() and 0xFF) shl 24) or
                    ((lenBytes[1].toInt() and 0xFF) shl 16) or
                    ((lenBytes[2].toInt() and 0xFF) shl 8) or
                    (lenBytes[3].toInt() and 0xFF)
                if (length < 0 || length > MAX_PAYLOAD_BYTES) {
                    throw ProtocolException("Invalid frame payload length: $length")
                }
                scratch.lastMsgType = msgType
                return length
            }

            // Slide window left by 1 byte to resync over corrupt data
            window[0] = window[1]
            window[1] = window[2]
            window[2] = window[3]
            filled = 3
        }
    }

    @PublishedApi
    internal fun acquireAndReadPayload(input: InputStream, scratch: ReadScratch, length: Int): ByteArray {
        val target = if (length <= MAX_REUSABLE_SCRATCH_BYTES) {
            if (scratch.payloadScratch.size < length) {
                scratch.payloadScratch = ByteArray(length)
            }
            scratch.payloadScratch
        } else {
            ByteArray(length)
        }
        readExactInto(input, target, length)
        return target
    }

    private fun readExactInto(input: InputStream, out: ByteArray, count: Int) {
        var offset = 0
        while (offset < count) {
            val read = input.read(out, offset, count - offset)
            if (read == -1) {
                throw EOFException("Unexpected EOF reading $count bytes (got $offset)")
            }
            offset += read
        }
    }

    private fun readExact(input: InputStream, count: Int): ByteArray {
        val out = ByteArray(count)
        readExactInto(input, out, count)
        return out
    }
}
