package com.ilya.tvstream.shared.lyrics

import com.ilya.tvstream.shared.protocol.FrameCodec
import com.ilya.tvstream.shared.protocol.LyricsLine
import com.ilya.tvstream.shared.protocol.LyricsPayload
import com.ilya.tvstream.shared.protocol.LyricsStatus
import com.ilya.tvstream.shared.protocol.MsgType
import com.ilya.tvstream.shared.protocol.NowPlayingPayload
import com.ilya.tvstream.shared.protocol.ProtocolPayloadCodec
import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LrcParserAndProtocolTest {

    @Test
    fun parsesSyncedLrcWithMultiTimestampsOffsetAndMetadataTags() {
        val rawLrc = """
            [ar:Hitsujibungaku]
            [ti:Burning]
            [offset:500]
            [00:10.50]Lying 完璧な舞台の裏で
            [00:15.000][01:20.25]ねえ 答えて 涙が
            [00:12.00]
            [02:01:10]Final line
        """.trimIndent()

        val parsed = LrcParser.parse(
            trackKey = "k1",
            syncedLrc = rawLrc,
            plainLyrics = "fallback plain",
            source = "LRCLIB"
        )

        assertEquals(LyricsStatus.SYNCED, parsed.status)
        assertEquals("LRCLIB", parsed.source)
        assertEquals(3, parsed.lines.size)
        // 10_500 - 500 = 10_000; 15_000 - 500 = 14_500; 80_250 - 500 = 79_750
        assertEquals(10_000L, parsed.lines[0].startTimeMs)
        assertEquals("Lying 完璧な舞台の裏で", parsed.lines[0].text)
        assertEquals(14_500L, parsed.lines[1].startTimeMs)
        assertEquals("ねえ 答えて 涙が", parsed.lines[1].text)
        assertEquals(79_750L, parsed.lines[2].startTimeMs)
        assertEquals("ねえ 答えて 涙が", parsed.lines[2].text)

        assertEquals(-1, LrcParser.findActiveLineIndex(parsed.lines, 9_999L))
        assertEquals(0, LrcParser.findActiveLineIndex(parsed.lines, 10_000L))
        assertEquals(0, LrcParser.findActiveLineIndex(parsed.lines, 14_499L))
        assertEquals(1, LrcParser.findActiveLineIndex(parsed.lines, 14_500L))
        assertEquals(2, LrcParser.findActiveLineIndex(parsed.lines, 90_000L))
    }

    @Test
    fun fallsBackToPlainTextWhenNoValidLrcTimestampsExist() {
        val plain = LrcParser.parse(
            trackKey = "k2",
            syncedLrc = "[ar:Artist]\nNo timestamps here",
            plainLyrics = "Line 1\nLine 2",
            source = "METADATA"
        )
        assertEquals(LyricsStatus.PLAIN, plain.status)
        assertTrue(plain.lines.isEmpty())
        assertEquals("Line 1\nLine 2", plain.plainText)

        val empty = LrcParser.parse(trackKey = "k3", syncedLrc = "   ", plainLyrics = null)
        assertEquals(LyricsStatus.NOT_FOUND, empty.status)
    }

    @Test
    fun roundTripsLyricsUpdateThroughProtocolCodecAndFrameCodec() {
        val payload = LyricsPayload(
            trackKey = "com.skiy.lane|Burning|Hitsujibungaku||235000",
            status = LyricsStatus.SYNCED,
            source = "LRCLIB",
            plainText = "Line 1\nLine 2",
            lines = listOf(
                LyricsLine(1_200L, "Line 1"),
                LyricsLine(5_400L, "Line 2")
            )
        )
        val encodedJson = ProtocolPayloadCodec.encodeLyricsUpdate(payload)
        val wire = FrameCodec.encode(MsgType.LYRICS_UPDATE, encodedJson)
        val frame = FrameCodec.readFrame(ByteArrayInputStream(wire))!!

        assertEquals(MsgType.LYRICS_UPDATE, frame.type)
        assertEquals(MsgType.fromCode(0x0C), MsgType.LYRICS_UPDATE)
        val decoded = ProtocolPayloadCodec.decodeLyricsUpdate(frame.payload)
        assertEquals(payload, decoded)
    }

    @Test
    fun trackMatchToleratesLateDurationAndAlbumUpdatesWithoutCrossTrackLeak() {
        val earlyMeta = NowPlayingPayload(
            packageName = "com.skiy.lane",
            title = "Burning",
            artist = "Hitsujibungaku",
            album = "",
            durationMs = 0L
        )
        val fullMeta = earlyMeta.copy(album = "12 hugs (like butterflies)", durationMs = 235_000L)
        val earlyKey = LrcParser.trackIdentityKey(earlyMeta)
        val fullKey = LrcParser.trackIdentityKey(fullMeta)

        assertTrue(LrcParser.isTrackMatch(earlyKey, fullMeta))
        assertTrue(LrcParser.isTrackMatch(fullKey, earlyMeta))
        assertTrue(LrcParser.isTrackMatch(fullKey, fullMeta.copy(durationMs = 236_200L)))

        val differentTrack = fullMeta.copy(title = "more than words")
        val differentDuration = fullMeta.copy(durationMs = 310_000L)
        val blankTitle = earlyMeta.copy(title = "")
        assertTrue(!LrcParser.isTrackMatch(fullKey, differentTrack))
        assertTrue(!LrcParser.isTrackMatch(fullKey, differentDuration))
        assertTrue(!LrcParser.isTrackMatch(fullKey, blankTitle))
    }

    @Test
    fun audioOutputDelayCompensationAndOffsetAdjustActiveLineTiming() {
        val delayMs = LrcParser.computeAudioOutputDelayMs(
            jitterBufferMs = 160,
            audioTrackLatencyMs = 80,
            rttMs = 40L
        )
        assertEquals(260L, delayMs)

        val lines = listOf(
            LyricsLine(5_000L, "Line 1"),
            LyricsLine(10_000L, "Line 2")
        )
        // Player clock says 10_100 ms, speakers are still at 10_100 - 260 = 9_840 ms -> still Line 1!
        assertEquals(0, LrcParser.findActiveLineIndex(lines, positionMs = 10_100L, audioDelayMs = delayMs))
        // Once speakers catch up at 10_260 ms -> Line 2 activates
        assertEquals(1, LrcParser.findActiveLineIndex(lines, positionMs = 10_260L, audioDelayMs = delayMs))
        // +500 ms manual advance moves Line 2 activation earlier
        assertEquals(1, LrcParser.findActiveLineIndex(lines, positionMs = 9_800L, audioDelayMs = delayMs, manualOffsetMs = 500L))
        // -500 ms manual delay holds Line 1 longer
        assertEquals(0, LrcParser.findActiveLineIndex(lines, positionMs = 10_500L, audioDelayMs = delayMs, manualOffsetMs = -500L))
    }
}
