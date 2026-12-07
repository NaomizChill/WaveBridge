package com.ilya.tvstream.shared.lyrics

import com.ilya.tvstream.shared.protocol.LyricsLine
import com.ilya.tvstream.shared.protocol.LyricsPayload
import com.ilya.tvstream.shared.protocol.LyricsStatus
import com.ilya.tvstream.shared.protocol.NowPlayingPayload

/**
 * LRC parser and timeline active-line lookup (O(log N) binary search).
 */
object LrcParser {

    private val BRACKET_TAG_REGEX = Regex("""\[([^\[\]\r\n]+)]""")
    private val TIMESTAMP_REGEX = Regex("""^(\d{1,3}):([0-5]\d)(?:\.(\d{1,3}))?$""")
    private val HHMMSS_DOT_REGEX = Regex("""^(\d{1,2}):([0-5]\d):([0-5]\d)\.(\d{1,3})$""")
    private val OFFSET_TAG_REGEX = Regex("""^offset\s*:\s*([+-]?\d+)$""", RegexOption.IGNORE_CASE)

    fun trackIdentityKey(nowPlaying: NowPlayingPayload): String =
        "${nowPlaying.packageName}|${nowPlaying.title}|${nowPlaying.artist}|${nowPlaying.album}|${nowPlaying.durationMs}"

    fun canonicalTrackKey(nowPlaying: NowPlayingPayload): String =
        "${nowPlaying.packageName}|${nowPlaying.title.trim()}|${nowPlaying.artist.trim()}"

    fun canonicalTrackKey(trackKey: String): String {
        val parts = trackKey.split('|', limit = 5)
        if (parts.size < 3) return trackKey.trim()
        return "${parts[0]}|${parts[1].trim()}|${parts[2].trim()}"
    }

    fun isTrackMatch(trackKey: String, nowPlaying: NowPlayingPayload): Boolean {
        if (trackKey == trackIdentityKey(nowPlaying)) return true
        if (nowPlaying.title.isBlank()) return false
        if (canonicalTrackKey(trackKey) != canonicalTrackKey(nowPlaying)) return false
        val parts = trackKey.split('|', limit = 5)
        val keyAlbum = parts.getOrNull(3).orEmpty().trim()
        val nowAlbum = nowPlaying.album.trim()
        val albumCompatible = keyAlbum.isEmpty() || nowAlbum.isEmpty() || keyAlbum == nowAlbum
        val keyDuration = parts.getOrNull(4)?.toLongOrNull() ?: 0L
        val durationCompatible = keyDuration == 0L || nowPlaying.durationMs == 0L ||
            kotlin.math.abs(keyDuration - nowPlaying.durationMs) <= 2_500L
        return albumCompatible && durationCompatible
    }

    fun computeAudioOutputDelayMs(
        jitterBufferMs: Int,
        audioTrackLatencyMs: Int,
        rttMs: Long
    ): Long {
        val jb = jitterBufferMs.coerceAtLeast(0).toLong()
        val sink = audioTrackLatencyMs.coerceAtLeast(0).toLong()
        val oneWayRtt = if (rttMs > 0L) (rttMs / 2L).coerceAtMost(2_500L) else 0L
        return (jb + sink + oneWayRtt).coerceIn(0L, 4_000L)
    }

    fun parse(
        trackKey: String,
        syncedLrc: String?,
        plainLyrics: String? = null,
        source: String? = null
    ): LyricsPayload {
        val rawSynced = syncedLrc?.trim().orEmpty()
        var offsetMs = 0L
        val parsedEntries = mutableListOf<LyricsLine>()

        if (rawSynced.isNotEmpty()) {
            val rawLines = rawSynced.lineSequence()
            for (rawLine in rawLines) {
                val matches = BRACKET_TAG_REGEX.findAll(rawLine).toList()
                if (matches.isEmpty()) continue

                val timestampsMs = mutableListOf<Long>()
                for (m in matches) {
                    val inside = m.groupValues[1].trim()
                    val offMatch = OFFSET_TAG_REGEX.matchEntire(inside)
                    if (offMatch != null) {
                        offsetMs = offMatch.groupValues[1].toLongOrNull() ?: 0L
                        continue
                    }
                    parseTimestampMs(inside)?.let { timestampsMs += it }
                }
                if (timestampsMs.isEmpty()) continue

                val lyricText = rawLine.substring(matches.last().range.last + 1).trim()
                if (lyricText.isEmpty()) continue
                for (ts in timestampsMs) {
                    parsedEntries += LyricsLine(startTimeMs = ts, text = lyricText)
                }
            }
        }

        if (parsedEntries.isNotEmpty()) {
            val adjusted = parsedEntries
                .map { line ->
                    line.copy(startTimeMs = (line.startTimeMs - offsetMs).coerceAtLeast(0L))
                }
                .sortedBy { it.startTimeMs }
            return LyricsPayload(
                trackKey = trackKey,
                status = LyricsStatus.SYNCED,
                source = source,
                plainText = adjusted.joinToString("\n") { it.text },
                lines = adjusted
            )
        }

        val fallbackPlain = normalizePlainText(plainLyrics) ?: extractUntaggedLines(rawSynced)
        return if (fallbackPlain != null) {
            LyricsPayload(
                trackKey = trackKey,
                status = LyricsStatus.PLAIN,
                source = source,
                plainText = fallbackPlain,
                lines = emptyList()
            )
        } else {
            LyricsPayload(
                trackKey = trackKey,
                status = LyricsStatus.NOT_FOUND,
                source = source
            )
        }
    }

    /**
     * Returns index of the active lyric line for [positionMs], or -1 if [positionMs] precedes line 0.
     * Assumes [lines] are sorted by [LyricsLine.startTimeMs] ascending.
     */
    fun findActiveLineIndex(
        lines: List<LyricsLine>,
        positionMs: Long,
        audioDelayMs: Long = 0L,
        manualOffsetMs: Long = 0L
    ): Int {
        if (lines.isEmpty()) return -1
        val effectivePosMs = (positionMs - audioDelayMs.coerceAtLeast(0L) + manualOffsetMs).coerceAtLeast(0L)
        if (effectivePosMs < lines[0].startTimeMs) return -1
        var lo = 0
        var hi = lines.lastIndex
        var best = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (lines[mid].startTimeMs <= effectivePosMs) {
                best = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return best
    }

    private fun parseTimestampMs(token: String): Long? {
        HHMMSS_DOT_REGEX.matchEntire(token)?.let { m ->
            val h = m.groupValues[1].toLong()
            val min = m.groupValues[2].toLong()
            val sec = m.groupValues[3].toLong()
            val millis = parseFractionToMs(m.groupValues[4])
            return ((h * 3600L) + (min * 60L) + sec) * 1000L + millis
        }
        TIMESTAMP_REGEX.matchEntire(token)?.let { m ->
            val min = m.groupValues[1].toLong()
            val sec = m.groupValues[2].toLong()
            val fracStr = m.groupValues[3]
            val millis = if (fracStr.isEmpty()) 0L else parseFractionToMs(fracStr)
            return (min * 60L + sec) * 1000L + millis
        }
        return null
    }

    private fun parseFractionToMs(fraction: String): Long = when (fraction.length) {
        1 -> fraction.toLong() * 100L
        2 -> fraction.toLong() * 10L
        else -> fraction.take(3).toLong()
    }

    private fun normalizePlainText(raw: String?): String? {
        val text = raw
            ?.lineSequence()
            ?.map { it.trimEnd() }
            ?.joinToString("\n")
            ?.trim()
            .orEmpty()
        return text.takeIf { it.isNotEmpty() }
    }

    private fun extractUntaggedLines(raw: String): String? {
        if (raw.isEmpty()) return null
        val cleaned = raw.lineSequence()
            .map { BRACKET_TAG_REGEX.replace(it, "").trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
            .trim()
        return cleaned.takeIf { it.isNotEmpty() }
    }
}
