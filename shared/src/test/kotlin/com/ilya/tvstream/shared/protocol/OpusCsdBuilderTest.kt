package com.ilya.tvstream.shared.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class OpusCsdBuilderTest {

    @Test
    fun buildsCompliantRfc7845OpusHeadFor48kStereo() {
        val head = OpusCsdBuilder.buildOpusHead(sampleRateHz = 48_000, channels = 2, preSkip = 0)
        assertEquals(19, head.size)
        assertEquals("OpusHead", head.decodeToString(0, 8))
        assertEquals(1.toByte(), head[8]) // Version
        assertEquals(2.toByte(), head[9]) // Channels
        // Pre-skip LE = 0
        assertEquals(0.toByte(), head[10])
        assertEquals(0.toByte(), head[11])
        // Sample rate 48000 = 0x0000BB80 LE -> 80, BB, 00, 00
        assertEquals(0x80.toByte(), head[12])
        assertEquals(0xBB.toByte(), head[13])
        assertEquals(0x00.toByte(), head[14])
        assertEquals(0x00.toByte(), head[15])
        // Gain LE = 0, Mapping = 0
        assertEquals(0.toByte(), head[16])
        assertEquals(0.toByte(), head[17])
        assertEquals(0.toByte(), head[18])
    }

    @Test
    fun encodesCustomPreSkipAndPreRollLittleEndian() {
        val head = OpusCsdBuilder.buildOpusHead(sampleRateHz = 48_000, channels = 1, preSkip = 312)
        assertEquals(1.toByte(), head[9])
        assertEquals((312 and 0xFF).toByte(), head[10])
        assertEquals(((312 shr 8) and 0xFF).toByte(), head[11])

        val seekPreRollNs = OpusCsdBuilder.buildLongLe(80_000_000L)
        assertArrayEquals(
            byteArrayOf(0x00, 0xB4.toByte(), 0xC4.toByte(), 0x04, 0x00, 0x00, 0x00, 0x00),
            seekPreRollNs
        )
    }

    @Test
    fun rejectsInvalidChannelCountsAndNegativePreSkip() {
        assertThrows(IllegalArgumentException::class.java) {
            OpusCsdBuilder.buildOpusHead(channels = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            OpusCsdBuilder.buildOpusHead(channels = 3)
        }
        assertThrows(IllegalArgumentException::class.java) {
            OpusCsdBuilder.buildOpusHead(preSkip = -1)
        }
    }
}
