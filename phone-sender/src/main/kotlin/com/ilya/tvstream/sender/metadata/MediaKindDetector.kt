package com.ilya.tvstream.sender.metadata

import com.ilya.tvstream.shared.protocol.MediaKind
import kotlin.math.max
import kotlin.math.roundToInt

object MediaKindDetector {
    private val videoPackageTokens = listOf(
        "youtube", "vlc", "mxtech", "chrome", "firefox", "kiwi", "opera",
        "twitch", "tiktok", "netflix", "kinopoisk", "plex", "kodi", "smarttube", "rutube", "vkvideo",
        "newpipe", "libretube"
    )
    private val podcastPackageTokens = listOf(
        "podcast", "castbox", "pocketcasts", "antennapod", "audible", "storytel"
    )

    fun detect(packageName: String, artWidth: Int, artHeight: Int, durationMs: Long): MediaKind {
        val pkg = packageName.lowercase()
        if (videoPackageTokens.any { pkg.contains(it) }) {
            return MediaKind.VIDEO
        }
        if (artWidth > 0 && artHeight > 0) {
            val aspect = artWidth.toFloat() / artHeight.toFloat()
            if (aspect >= 1.45f) return MediaKind.VIDEO
        }
        if (podcastPackageTokens.any { pkg.contains(it) } || durationMs >= 20L * 60_000L) {
            return MediaKind.PODCAST
        }
        return MediaKind.MUSIC
    }

    fun fitInsideBox(width: Int, height: Int, maxDim: Int = 512): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return maxDim to maxDim
        if (width <= maxDim && height <= maxDim) return width to height
        val scale = maxDim.toFloat() / max(width, height).toFloat()
        return (width * scale).roundToInt().coerceAtLeast(1) to (height * scale).roundToInt().coerceAtLeast(1)
    }
}
