package com.ilya.tvstream.sender.lyrics

import android.app.Notification
import android.media.MediaMetadata
import android.os.Bundle
import com.ilya.tvstream.shared.lyrics.LrcParser
import com.ilya.tvstream.shared.protocol.LyricsPayload
import com.ilya.tvstream.shared.protocol.LyricsStatus

/**
 * Extracts embedded and MediaStyle notification lyrics before any network lookup.
 */
object LyricsMetadataExtractor {

    private val METADATA_KEYS = listOf(
        "android.media.metadata.LYRICS",
        "lyrics",
        "SYNCED_LYRICS",
        "LYRIC",
        "com.apple.itunes.lyrics"
    )

    fun extract(
        trackKey: String,
        meta: MediaMetadata?,
        notifExtras: Bundle?
    ): LyricsPayload? {
        val rawCandidate = extractFromMediaMetadata(meta) ?: extractFromNotificationBundle(notifExtras) ?: return null
        val parsed = LrcParser.parse(
            trackKey = trackKey,
            syncedLrc = rawCandidate,
            plainLyrics = rawCandidate,
            source = "METADATA"
        )
        return parsed.takeIf { it.status == LyricsStatus.SYNCED || it.status == LyricsStatus.PLAIN }
    }

    private fun extractFromMediaMetadata(meta: MediaMetadata?): String? {
        if (meta == null) return null
        for (key in METADATA_KEYS) {
            val s = runCatching { meta.getString(key) }.getOrNull()?.trim()
            if (!s.isNullOrBlank()) return s
            val cs = runCatching { meta.getText(key) }.getOrNull()?.toString()?.trim()
            if (!cs.isNullOrBlank()) return cs
        }
        return null
    }

    private fun extractFromNotificationBundle(extras: Bundle?): String? {
        if (extras == null) return null
        for (key in listOf("lyrics", "SYNCED_LYRICS", "LYRIC")) {
            val cs = runCatching { extras.getCharSequence(key) }.getOrNull()?.toString()?.trim()
            if (!cs.isNullOrBlank()) return cs
        }
        val lines = runCatching { extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES) }.getOrNull()
        if (lines != null && lines.size >= 3) {
            val joined = lines.mapNotNull { it?.toString()?.trim()?.takeIf { line -> line.isNotEmpty() } }
                .joinToString("\n")
            if (joined.isNotBlank()) return joined
        }
        return null
    }
}
