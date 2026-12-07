package com.ilya.tvstream.sender

import com.ilya.tvstream.sender.metadata.MediaKindDetector
import com.ilya.tvstream.shared.protocol.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Test

class MediaKindAndArtworkTest {

    @Test
    fun detectsVideoPodcastAndMusicAcrossPackagesAspectRatiosAndDuration() {
        assertEquals(
            MediaKind.VIDEO,
            MediaKindDetector.detect("com.google.android.youtube", 480, 480, 180_000L)
        )
        assertEquals(
            MediaKind.VIDEO,
            MediaKindDetector.detect("app.revanced.android.youtube", 144, 108, 420_000L)
        )
        assertEquals(
            MediaKind.VIDEO,
            MediaKindDetector.detect("org.schabi.newpipe", 600, 600, 300_000L)
        )
        assertEquals(
            MediaKind.VIDEO,
            MediaKindDetector.detect("unknown.browser.app", 1280, 720, 120_000L)
        )
        assertEquals(
            MediaKind.PODCAST,
            MediaKindDetector.detect("com.bambuna.podcastaddict", 600, 600, 900_000L)
        )
        assertEquals(
            MediaKind.PODCAST,
            MediaKindDetector.detect("com.unknown.player", 600, 600, 25 * 60_000L)
        )
        assertEquals(
            MediaKind.MUSIC,
            MediaKindDetector.detect("com.spotify.music", 1000, 1000, 210_000L)
        )
    }

    @Test
    fun fitsArtworkInside512BoxPreservingAspectRatioWithoutUpscaling() {
        assertEquals(512 to 288, MediaKindDetector.fitInsideBox(1920, 1080, 512))
        assertEquals(512 to 512, MediaKindDetector.fitInsideBox(1000, 1000, 512))
        assertEquals(300 to 300, MediaKindDetector.fitInsideBox(300, 300, 512))
        assertEquals(256 to 512, MediaKindDetector.fitInsideBox(500, 1000, 512))
    }
}
