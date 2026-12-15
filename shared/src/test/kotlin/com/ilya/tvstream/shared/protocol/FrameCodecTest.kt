package com.ilya.tvstream.shared.protocol

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.FilterInputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameCodecTest {

    @Test
    fun roundTripsAllMessageTypesIncludingEmptyAndLargePayloads() {
        val streamOut = ByteArrayOutputStream()
        val expected = mutableListOf<Pair<MsgType, ByteArray>>()

        MsgType.entries.forEachIndexed { idx, type ->
            val payload = when (idx) {
                0 -> ByteArray(0)
                1 -> ByteArray(64 * 1024) { (it and 0xFF).toByte() }
                else -> "payload-${type.name}-$idx-Привет".encodeToByteArray()
            }
            expected += type to payload
            streamOut.write(FrameCodec.encode(type, payload))
        }

        val input = ByteArrayInputStream(streamOut.toByteArray())
        for ((expectedType, expectedPayload) in expected) {
            val frame = FrameCodec.readFrame(input)
            assertEquals(expectedType, frame?.type)
            assertArrayEquals(expectedPayload, frame?.payload)
        }
        assertNull(FrameCodec.readFrame(input))
    }

    @Test
    fun decodesOneByteAtATimeFragmentedReads() {
        val payload = "fragmented-stream-check".encodeToByteArray()
        val encoded = FrameCodec.encode(MsgType.AUDIO_FRAME, payload)
        val oneByteStream = object : FilterInputStream(ByteArrayInputStream(encoded)) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val single = super.read()
                if (single == -1) return -1
                b[off] = single.toByte()
                return 1
            }
        }

        val frame = FrameCodec.readFrame(oneByteStream)
        assertEquals(MsgType.AUDIO_FRAME, frame?.type)
        assertArrayEquals(payload, frame?.payload)
        assertNull(FrameCodec.readFrame(oneByteStream))
    }

    @Test
    fun resyncsPastCorruptPrefixBeforeValidMagicHeader() {
        val validPayload = "recovered-frame".encodeToByteArray()
        val validFrame = FrameCodec.encode(MsgType.NOW_PLAYING, validPayload)
        val garbage = byteArrayOf(0x00, 0xFF.toByte(), 0x57, 0x00, 0x42, 0x57, 0x42, 0x09)
        val input = ByteArrayInputStream(garbage + validFrame)

        val frame = FrameCodec.readFrame(input)
        assertEquals(MsgType.NOW_PLAYING, frame?.type)
        assertArrayEquals(validPayload, frame?.payload)
    }

    @Test
    fun rejectsOversizedAndNegativeLengthHeaders() {
        val oversized = byteArrayOf(
            0x57, 0x42, 0x01, MsgType.AUDIO_FRAME.code,
            0x00, 0x10, 0x00, 0x00 // 1,048,576 > 524,288
        )
        assertThrows(ProtocolException::class.java) {
            FrameCodec.readFrame(ByteArrayInputStream(oversized))
        }

        val negative = byteArrayOf(
            0x57, 0x42, 0x01, MsgType.AUDIO_FRAME.code,
            0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFC.toByte()
        )
        assertThrows(ProtocolException::class.java) {
            FrameCodec.readFrame(ByteArrayInputStream(negative))
        }
    }

    @Test
    fun throwsEofWhenStreamEndsMidPayload() {
        val truncated = byteArrayOf(
            0x57, 0x42, 0x01, MsgType.HELLO.code,
            0x00, 0x00, 0x00, 0x0A,
            0x01, 0x02, 0x03
        )
        assertThrows(EOFException::class.java) {
            FrameCodec.readFrame(ByteArrayInputStream(truncated))
        }
    }

    @Test
    fun enforcesEncodePayloadLimitHeaderEofAndRawFrameEquality() {
        assertThrows(ProtocolException::class.java) {
            FrameCodec.encode(MsgType.AUDIO_FRAME, ByteArray(FrameCodec.MAX_PAYLOAD_BYTES + 1))
        }
        assertThrows(EOFException::class.java) {
            FrameCodec.readFrame(ByteArrayInputStream(byteArrayOf(0x57, 0x42)))
        }
        assertThrows(EOFException::class.java) {
            FrameCodec.readFrame(ByteArrayInputStream(byteArrayOf(0x57, 0x42, 0x01, MsgType.HELLO.code, 0x00, 0x00)))
        }
        val a = RawFrame(MsgType.HELLO, byteArrayOf(1, 2, 3))
        val b = RawFrame(MsgType.HELLO, byteArrayOf(1, 2, 3))
        val c = RawFrame(MsgType.AUDIO_FRAME, byteArrayOf(1, 2, 3))
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a, c)
    }

    @Test
    fun encodeAudioPacketIntoMatchesTwoStageEncodingAndRoundTrips() {
        val pcmPayload = ByteArray(3840) { ((it * 31) and 0xFF).toByte() }
        val packet = AudioFramePacket(
            seq = 0x89AB_CDEF_0123L and 0xFFFF_FFFFL,
            captureTimestampUs = 9_876_543_210_123L,
            durationMs = 20,
            flags = AudioFrameFlags.RAW_PCM_20MS or AudioFrameFlags.DISCONTINUITY,
            payload = pcmPayload
        )
        val expected = FrameCodec.encode(MsgType.AUDIO_FRAME, packet.toByteArray())
        val scratch = ByteArray(FrameCodec.encodedSize(AudioFramePacket.HEADER_SIZE + pcmPayload.size) + 128)
        val written = FrameCodec.encodeAudioPacketInto(packet, scratch)

        assertEquals(expected.size, written)
        assertArrayEquals(expected, scratch.copyOf(written))

        val decoded = FrameCodec.readFrame(ByteArrayInputStream(scratch, 0, written))
        assertEquals(MsgType.AUDIO_FRAME, decoded?.type)
        assertEquals(packet, AudioFramePacket.fromByteArray(decoded!!.payload))
    }

    @Test
    fun readFrameWithReusedReadScratchResyncsAndDecodesMultipleFrames() {
        val scratch = FrameCodec.ReadScratch()
        val msg1 = FrameCodec.encode(MsgType.HEARTBEAT_PING, ByteArray(0))
        val pkt = AudioFramePacket(12L, 45_000L, 20, AudioFrameFlags.RAW_PCM_20MS, ByteArray(64) { (it + 3).toByte() })
        val msg2 = FrameCodec.encode(MsgType.AUDIO_FRAME, pkt.toByteArray())
        val combined = byteArrayOf(0x00, 0x57, 0x11) + msg1 + msg2
        val input = ByteArrayInputStream(combined)

        val first = FrameCodec.readFrame(input, scratch)
        val second = FrameCodec.readFrame(input, scratch)
        val eof = FrameCodec.readFrame(input, scratch)

        assertEquals(MsgType.HEARTBEAT_PING, first?.type)
        assertEquals(0, first?.payload?.size)
        assertEquals(MsgType.AUDIO_FRAME, second?.type)
        assertEquals(pkt, AudioFramePacket.fromByteArray(second!!.payload))
        assertNull(eof)
    }

    @Test
    fun readNextFrameReusesPayloadScratchForAudioFramesAndHandlesLargeNonAudioPayloads() {
        val scratch = FrameCodec.ReadScratch()
        val initialScratchRef = scratch.payloadScratch
        val smallPkt1 = AudioFramePacket(1L, 1_000L, 20, AudioFrameFlags.RAW_PCM_20MS, ByteArray(128) { it.toByte() })
        val smallPkt2 = AudioFramePacket(2L, 21_000L, 20, AudioFrameFlags.SILENCE_DTX, ByteArray(0))
        val largeArt = ByteArray(20_000) { (it and 0x7F).toByte() }
        val smallPkt3 = AudioFramePacket(3L, 41_000L, 20, 0, ByteArray(320) { (it xor 0x5A).toByte() })

        val bytes = byteArrayOf(0x00, 0x57, 0x99.toByte()) +
            FrameCodec.encode(MsgType.AUDIO_FRAME, smallPkt1.toByteArray()) +
            FrameCodec.encode(MsgType.AUDIO_FRAME, smallPkt2.toByteArray()) +
            FrameCodec.encode(MsgType.ALBUM_ART, largeArt) +
            FrameCodec.encode(MsgType.AUDIO_FRAME, smallPkt3.toByteArray())

        val input = ByteArrayInputStream(bytes)
        val decodedAudio = mutableListOf<AudioFramePacket>()
        val decodedTypes = mutableListOf<MsgType>()
        var artSize = 0

        while (FrameCodec.readNextFrame(input, scratch) { type, payloadBuf, len ->
                decodedTypes += type
                when (type) {
                    MsgType.AUDIO_FRAME -> {
                        // Small frames reuse the exact same scratch array without reallocating
                        assertSame(initialScratchRef, payloadBuf)
                        decodedAudio += AudioFramePacket.fromByteArray(payloadBuf, offset = 0, length = len)
                    }
                    MsgType.ALBUM_ART -> {
                        artSize = len
                        assertArrayEquals(largeArt, payloadBuf.copyOf(len))
                    }
                    else -> Unit
                }
            }
        ) {
            // Drain all frames
        }

        assertEquals(listOf(MsgType.AUDIO_FRAME, MsgType.AUDIO_FRAME, MsgType.ALBUM_ART, MsgType.AUDIO_FRAME), decodedTypes)
        assertEquals(listOf(smallPkt1, smallPkt2, smallPkt3), decodedAudio)
        assertSame(decodedAudio[0].payload.javaClass, decodedAudio[1].payload.javaClass)
        assertEquals(20_000, artSize)
        assertTrue("Oversized payload must not permanently grow ReadScratch beyond 16 KB", scratch.payloadScratch.size <= 16_384)
    }
}
