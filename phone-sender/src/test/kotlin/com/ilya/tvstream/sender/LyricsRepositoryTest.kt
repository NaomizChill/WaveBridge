package com.ilya.tvstream.sender

import android.app.Application
import android.media.MediaMetadata
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import com.ilya.tvstream.sender.lyrics.HttpResponse
import com.ilya.tvstream.sender.lyrics.LrclibClient
import com.ilya.tvstream.sender.lyrics.LrclibFetchResult
import com.ilya.tvstream.sender.lyrics.LrclibSearchResult
import com.ilya.tvstream.sender.lyrics.LyricsMetadataExtractor
import com.ilya.tvstream.sender.lyrics.LyricsRepository
import com.ilya.tvstream.shared.lyrics.LrcParser
import com.ilya.tvstream.shared.protocol.LyricsPayload
import com.ilya.tvstream.shared.protocol.LyricsStatus
import com.ilya.tvstream.shared.protocol.NowPlayingPayload
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LyricsRepositoryTest {

    @Test
    fun extractsSyncedAndPlainLyricsFromMetadataAndBundle() {
        val meta = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, "Burning")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "Hitsujibungaku")
            .putString("android.media.metadata.LYRICS", "[00:05.00]Lying line\n[00:10.00]Second")
            .build()
        val synced = LyricsMetadataExtractor.extract("k1", meta, null)
        assertEquals(LyricsStatus.SYNCED, synced?.status)
        assertEquals("METADATA", synced?.source)
        assertEquals(2, synced?.lines?.size)

        val bundle = Bundle().apply {
            putString("lyrics", "Plain line 1\nPlain line 2")
        }
        val plain = LyricsMetadataExtractor.extract("k2", null, bundle)
        assertEquals(LyricsStatus.PLAIN, plain?.status)
        assertTrue(plain?.plainText?.contains("Plain line 1") == true)
        assertNull(LyricsMetadataExtractor.extract("k3", null, null))
    }

    @Test
    fun lrclibClientParsesGetAndFallsBackToSearchWithDurationMatch() = kotlinx.coroutines.runBlocking {
        val requests = mutableListOf<String>()
        val client = LrclibClient { url ->
            requests += url
            if (url.contains("/api/get")) {
                HttpResponse(404, "{}")
            } else {
                HttpResponse(
                    200,
                    """
                    [
                      {"id":1,"trackName":"Burning","artistName":"Other","duration":400.0,"syncedLyrics":"[00:01.00]Wrong duration"},
                      {"id":2,"trackName":"Burning","artistName":"Hitsujibungaku","duration":235.0,"syncedLyrics":"[00:12.00]Matched line","plainLyrics":"Matched line"}
                    ]
                    """.trimIndent()
                )
            }
        }
        val res = client.fetchLyrics("Burning", "Hitsujibungaku", album = null, durationMs = 235_000L)
        assertTrue(res is LrclibFetchResult.Found)
        val found = res as LrclibFetchResult.Found
        assertEquals("[00:12.00]Matched line", found.syncedLyrics)
        assertEquals(2, requests.size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun repositoryStartsEnabledByDefaultCanBeDisabledPersistsCacheAndCancelsStaleInFlightFetch() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val tempDir = File(app.cacheDir, "lyrics_test_${System.nanoTime()}").apply { mkdirs() }
        try {
            val netCalls = AtomicInteger(0)
            val blockTrack1 = CountDownLatch(1)
            val enteredTrack1 = CountDownLatch(1)

            val client = LrclibClient { url ->
                val count = netCalls.incrementAndGet()
                if (url.contains("Burning")) {
                    enteredTrack1.countDown()
                    blockTrack1.await(2, TimeUnit.SECONDS)
                    HttpResponse(200, """{"syncedLyrics":"[00:01.00]Stale Burning"}""")
                } else {
                    HttpResponse(200, """{"syncedLyrics":"[00:02.00]Current Track Two ($count)"}""")
                }
            }

            val emissions = mutableListOf<LyricsPayload?>()
            val dispatcher = StandardTestDispatcher(testScheduler)
            val repo = LyricsRepository(
                scope = CoroutineScope(SupervisorJob() + dispatcher),
                lrclibClient = client,
                cacheDir = tempDir,
                ioDispatcher = dispatcher
            ) { payload ->
                emissions += payload
            }

            assertTrue("Lyrics auto-fetch must be enabled by default", repo.autoFetchEnabled)

            val np1 = NowPlayingPayload(
                title = "Burning",
                artist = "Hitsujibungaku",
                packageName = "com.skiy.lane",
                durationMs = 235_000L
            )
            // 1) Auto-fetch is ON by default -> Burning lookup starts & blocks
            repo.onTrackChanged(np1, metadataLyrics = null)
            runCurrent()
            assertEquals(LyricsStatus.LOADING, emissions.last()?.status)
            assertTrue(enteredTrack1.await(2, TimeUnit.SECONDS))

            // 2) Track changes rapidly to Song B -> Burning request canceled/superseded, Song B resolves
            val np2 = np1.copy(title = "Song B", durationMs = 180_000L)
            repo.onTrackChanged(np2, metadataLyrics = null)
            runCurrent()
            blockTrack1.countDown()
            val deadline = System.currentTimeMillis() + 2_000L
            while (emissions.lastOrNull()?.status == LyricsStatus.LOADING && System.currentTimeMillis() < deadline) {
                Thread.sleep(10L)
                runCurrent()
            }

            val expectedKey2 = LrcParser.trackIdentityKey(np2)
            assertEquals(expectedKey2, emissions.last()?.trackKey)
            assertEquals(LyricsStatus.SYNCED, emissions.last()?.status)
            assertTrue(emissions.none { it?.lines?.any { line -> line.text.contains("Stale Burning") } == true })

            // 3) Disabling auto-fetch stops HTTP lookups for uncached tracks
            val offCalls = AtomicInteger(0)
            val offEmissions = mutableListOf<LyricsPayload?>()
            val repoOff = LyricsRepository(
                scope = CoroutineScope(SupervisorJob() + dispatcher),
                lrclibClient = LrclibClient {
                    offCalls.incrementAndGet()
                    HttpResponse(200, """{"plainLyrics":"Should not fetch"}""")
                },
                cacheDir = tempDir,
                ioDispatcher = dispatcher
            ) { offEmissions += it }
            repoOff.setAutoFetchEnabled(false)
            repoOff.onTrackChanged(np1.copy(title = "Uncached Song C"), metadataLyrics = null)
            runCurrent()
            assertEquals(0, offCalls.get())
            assertEquals(LyricsStatus.EMPTY, offEmissions.last()?.status)

            // 4) New repository reading same disk cache serves Song B offline with 0 HTTP calls
            val netCalls2 = AtomicInteger(0)
            val emissions2 = mutableListOf<LyricsPayload?>()
            val repo2 = LyricsRepository(
                scope = CoroutineScope(SupervisorJob() + dispatcher),
                lrclibClient = LrclibClient {
                    netCalls2.incrementAndGet()
                    HttpResponse(500, "")
                },
                cacheDir = tempDir,
                ioDispatcher = dispatcher
            ) { emissions2 += it }
            repo2.onTrackChanged(np2, metadataLyrics = null)
            runCurrent()
            assertEquals(0, netCalls2.get())
            assertEquals(LyricsStatus.SYNCED, emissions2.last()?.status)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun lrclibClientRetriesTransientErrorsAndFallsBackFromGetErrorToSearch() = kotlinx.coroutines.runBlocking {
        var getCalls = 0
        var searchCalls = 0
        val client = LrclibClient(
            retryDelaysMs = listOf(1L, 1L)
        ) { url ->
            if (url.contains("/api/get")) {
                getCalls++
                if (getCalls == 1) throw IOException("TLS reset")
                HttpResponse(503, "Service Unavailable")
            } else {
                searchCalls++
                if (searchCalls == 1) {
                    HttpResponse(429, "Rate limited")
                } else {
                    HttpResponse(
                        200,
                        """[{"id":9,"trackName":"Recovery Song","artistName":"Artist","duration":190.0,"syncedLyrics":"[00:04.00]Recovered via retry"}]"""
                    )
                }
            }
        }

        val res = client.fetchLyrics("Recovery Song", "Artist", album = null, durationMs = 190_000L)
        assertTrue(res is LrclibFetchResult.Found)
        assertEquals("[00:04.00]Recovered via retry", (res as LrclibFetchResult.Found).syncedLyrics)
        assertEquals(3, getCalls) // initial + 2 retries on /api/get
        assertEquals(2, searchCalls) // /api/search retried after 429 -> 200
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun lyricsRepositorySchedulesAutoRetryOnNetworkErrorAndSupportsManualRetry() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val tempDir = File(app.cacheDir, "lyrics_retry_test_${System.nanoTime()}").apply { mkdirs() }
        try {
            val attempts = AtomicInteger(0)
            val emissions = mutableListOf<LyricsPayload?>()
            val dispatcher = StandardTestDispatcher(testScheduler)
            val client = LrclibClient(
                ioDispatcher = dispatcher,
                retryDelaysMs = emptyList()
            ) {
                when (attempts.incrementAndGet()) {
                    1, 2 -> HttpResponse(502, "Bad Gateway")
                    else -> HttpResponse(200, """{"syncedLyrics":"[00:05.00]Recovered line"}""")
                }
            }
            val repo = LyricsRepository(
                scope = CoroutineScope(SupervisorJob() + dispatcher),
                lrclibClient = client,
                cacheDir = tempDir,
                autoRetryDelayMs = 3_500L,
                ioDispatcher = dispatcher
            ) { emissions += it }
            repo.setAutoFetchEnabled(true)

            val np = NowPlayingPayload(
                title = "Flaky Song",
                artist = "Band",
                packageName = "com.skiy.lane",
                durationMs = 200_000L
            )
            repo.onTrackChanged(np, metadataLyrics = null)
            runCurrent()
            // First attempt failed (/api/get + /api/search = 2 HTTP calls) -> ERROR emitted
            assertEquals(LyricsStatus.ERROR, emissions.last()?.status)

            // Wait for 1 scheduled delayed auto-retry -> succeeds!
            advanceTimeBy(3_600L)
            runCurrent()
            assertEquals(LyricsStatus.SYNCED, emissions.last()?.status)
            assertEquals("Recovered line", emissions.last()?.lines?.firstOrNull()?.text)

            // Manual retry still works on ERROR for another failing track
            val attempts2 = AtomicInteger(0)
            val client2 = LrclibClient(
                ioDispatcher = dispatcher,
                retryDelaysMs = emptyList()
            ) {
                when (attempts2.incrementAndGet()) {
                    1, 2, 3, 4 -> HttpResponse(503, "")
                    else -> HttpResponse(200, """{"plainLyrics":"Manual retry ok"}""")
                }
            }
            val emissions2 = mutableListOf<LyricsPayload?>()
            val repo2 = LyricsRepository(
                scope = CoroutineScope(SupervisorJob() + dispatcher),
                lrclibClient = client2,
                cacheDir = tempDir,
                autoRetryDelayMs = 3_500L,
                ioDispatcher = dispatcher
            ) { emissions2 += it }
            repo2.setAutoFetchEnabled(true)
            repo2.onTrackChanged(np.copy(title = "Manual Song"), metadataLyrics = null)
            runCurrent()
            advanceTimeBy(3_600L)
            runCurrent()
            assertEquals(LyricsStatus.ERROR, emissions2.last()?.status)

            repo2.retryLyricsLookup()
            runCurrent()
            assertEquals(LyricsStatus.PLAIN, emissions2.last()?.status)
            assertEquals("Manual retry ok", emissions2.last()?.plainText)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun lrclibSearchFallsBackToClosestDurationWhenNoneWithinFourSeconds() = kotlinx.coroutines.runBlocking {
        val client = LrclibClient { url ->
            if (url.contains("/api/get")) {
                HttpResponse(404, "{}")
            } else {
                HttpResponse(
                    200,
                    """
                    [
                      {"id":1,"trackName":"Long Cut","artistName":"Artist","duration":310.0,"syncedLyrics":"[00:05.00]Far match"},
                      {"id":2,"trackName":"Close Cut","artistName":"Artist","duration":244.0,"syncedLyrics":"[00:05.00]Closest match"}
                    ]
                    """.trimIndent()
                )
            }
        }
        // Target 235s: both > ±4s away, closest match (244.0s, delta=9s) must win
        val res = client.fetchLyrics("Song", "Artist", album = null, durationMs = 235_000L)
        assertTrue("Expected closest-duration fallback match outside ±4s window, got $res", res is LrclibFetchResult.Found)
        assertEquals("[00:05.00]Closest match", (res as LrclibFetchResult.Found).syncedLyrics)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun lyricsRepositoryRunsDiskIoOffCallingThreadFiresCallbackOutsideLockAndExpiresNotFoundTtl() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val tempDir = File(app.cacheDir, "lyrics_io_ttl_${System.nanoTime()}").apply { mkdirs() }
        val ioExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "TestLyricsIo")
        }
        try {
            val ioDispatcher = ioExecutor.asCoroutineDispatcher()
            val callerDispatcher = StandardTestDispatcher(testScheduler)
            var nowMs = 1_000L
            val netCalls = AtomicInteger(0)
            val emissions = mutableListOf<LyricsPayload?>()
            val client = LrclibClient(ioDispatcher = ioDispatcher, retryDelaysMs = emptyList()) {
                if (netCalls.incrementAndGet() <= 2) {
                    HttpResponse(404, "{}")
                } else {
                    HttpResponse(200, """{"plainLyrics":"Later added lyrics"}""")
                }
            }

            lateinit var repo: LyricsRepository
            val reentrantCalled = java.util.concurrent.atomic.AtomicBoolean(false)
            repo = LyricsRepository(
                scope = CoroutineScope(SupervisorJob() + callerDispatcher),
                lrclibClient = client,
                cacheDir = tempDir,
                ioDispatcher = ioDispatcher,
                notFoundTtlMs = 30_000L,
                clockElapsedMs = { nowMs }
            ) { payload ->
                emissions += payload
                // Callback must run outside lock (re-entrant read does not deadlock)
                if (payload?.status == LyricsStatus.NOT_FOUND) {
                    reentrantCalled.set(repo.autoFetchEnabled)
                }
            }
            repo.setAutoFetchEnabled(true)

            val np = NowPlayingPayload(title = "Rare Track", artist = "Band", packageName = "com.skiy.lane", durationMs = 180_000L)
            repo.onTrackChanged(np, metadataLyrics = null)
            runCurrent()
            val deadline1 = System.currentTimeMillis() + 2_000L
            while (emissions.lastOrNull()?.status != LyricsStatus.NOT_FOUND && System.currentTimeMillis() < deadline1) {
                Thread.sleep(10L)
                runCurrent()
            }
            assertEquals(LyricsStatus.NOT_FOUND, emissions.lastOrNull()?.status)
            assertTrue(reentrantCalled.get())
            val callsAfterNotFound = netCalls.get()

            // Before TTL expires (t + 10s), cached NOT_FOUND is reused with 0 new network calls
            nowMs += 10_000L
            repo.onTrackChanged(np.copy(positionMs = 5_000L), metadataLyrics = null)
            runCurrent()
            assertEquals(callsAfterNotFound, netCalls.get())

            // After TTL expires (t + 35s), track switch away and back refetches & succeeds
            nowMs += 25_000L
            repo.onTrackChanged(null, null)
            runCurrent()
            repo.onTrackChanged(np, metadataLyrics = null)
            runCurrent()
            val deadline2 = System.currentTimeMillis() + 2_000L
            while (emissions.lastOrNull()?.status != LyricsStatus.PLAIN && System.currentTimeMillis() < deadline2) {
                Thread.sleep(10L)
                runCurrent()
            }
            assertEquals(LyricsStatus.PLAIN, emissions.lastOrNull()?.status)
            assertEquals("Later added lyrics", emissions.lastOrNull()?.plainText)
        } finally {
            ioExecutor.shutdownNow()
            tempDir.deleteRecursively()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun lrclibHonorsBoundedRetryAfterOn429And503AndSendsUpdatedUserAgentHeader() = runTest {
        val observedDelayMs = mutableListOf<Long>()
        var attempts = 0
        val client = LrclibClient(
            ioDispatcher = StandardTestDispatcher(testScheduler),
            retryDelaysMs = listOf(100L, 200L),
            jitterMsProvider = { 50L },
            delayOverrideMs = { ms -> observedDelayMs += ms },
            httpGet = { _ ->
                attempts++
                when (attempts) {
                    1 -> HttpResponse(429, "{}", retryAfterHeader = "3") // 3000ms + 50ms jitter
                    2 -> HttpResponse(503, "{}", retryAfterHeader = "9999") // capped to 12_000ms + 50ms
                    else -> HttpResponse(200, """{"plainLyrics":"After retry"}""")
                }
            }
        )

        val res = client.fetchLyrics("Track", "Artist", album = null, durationMs = 120_000L)
        assertTrue(res is LrclibFetchResult.Found)
        assertEquals(listOf(3_050L, 12_050L), observedDelayMs)

        // Verify real HTTP User-Agent contains WaveBridge/1.1.0 and GitHub link over loopback
        val server = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        var seenUa = ""
        val serverThread = Thread {
            server.accept().use { sock ->
                val reader = sock.getInputStream().bufferedReader()
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    if (line.startsWith("User-Agent:", ignoreCase = true)) {
                        seenUa = line.substringAfter(':').trim()
                    }
                }
                val resp = "HTTP/1.1 404 Not Found\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}"
                sock.getOutputStream().write(resp.toByteArray())
            }
        }.apply { start() }
        try {
            val resp = LrclibClient.defaultHttpGet("http://127.0.0.1:${server.localPort}/api/get")
            assertEquals(404, resp.code)
            serverThread.join(1_500L)
            assertEquals("WaveBridge/1.1.0 (https://github.com/NaomizChill/WaveBridge)", seenUa)
        } finally {
            server.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun lrclibSearchCandidatesSortsSyncedClosestAndAppliesManualChoiceIntoRepositoryCache() = runTest {
        val searchBody = """
            [
              {"id":1,"trackName":"My Song","artistName":"Band","albumName":"Live","duration":210.0,"plainLyrics":"Plain acoustic"},
              {"id":2,"trackName":"My Song","artistName":"Band","albumName":"Studio","duration":181.0,"syncedLyrics":"[00:05.00]Synced line 1\n[00:10.00]Synced line 2"},
              {"id":3,"trackName":"My Song","artistName":"Band","albumName":"Demo","duration":180.0,"instrumental":true}
            ]
        """.trimIndent()
        val client = LrclibClient(
            ioDispatcher = StandardTestDispatcher(testScheduler),
            retryDelaysMs = emptyList(),
            httpGet = { url ->
                if (url.contains("/api/search")) HttpResponse(200, searchBody) else HttpResponse(404, "{}")
            }
        )

        val searchRes = client.searchCandidates(title = "My Song", artist = "Band", durationMs = 180_000L)
        assertTrue(searchRes is LrclibSearchResult.Candidates)
        val candidates = (searchRes as LrclibSearchResult.Candidates).items
        assertEquals(2, candidates.size) // instrumental filtered out
        assertTrue(candidates[0].hasSynced)
        assertEquals("Studio", candidates[0].albumName)
        assertFalse(candidates[1].hasSynced)

        val app = ApplicationProvider.getApplicationContext<Application>()
        val cacheDir = File(app.cacheDir, "lyrics_manual_${System.nanoTime()}").apply { mkdirs() }
        try {
            val emissions = mutableListOf<LyricsPayload?>()
            val repo = LyricsRepository(
                scope = this,
                lrclibClient = client,
                cacheDir = cacheDir,
                ioDispatcher = StandardTestDispatcher(testScheduler)
            ) { emissions += it }

            val np = NowPlayingPayload(title = "My Song", artist = "Band", packageName = "com.skiy.lane", durationMs = 180_000L)
            val key = LrcParser.trackIdentityKey(np)
            repo.setAutoFetchEnabled(false)
            repo.onTrackChanged(np, metadataLyrics = null)
            runCurrent()

            repo.applyManualCandidate(key, candidates[0])
            runCurrent()
            val emitted = emissions.lastOrNull()
            assertEquals(LyricsStatus.SYNCED, emitted?.status)
            assertEquals("Synced line 1", emitted?.lines?.firstOrNull()?.text)

            // Switching away and returning hits cached manual selection immediately
            repo.onTrackChanged(null, null)
            runCurrent()
            repo.onTrackChanged(np, metadataLyrics = null)
            runCurrent()
            assertEquals(LyricsStatus.SYNCED, emissions.lastOrNull()?.status)
            assertEquals("Synced line 1", emissions.lastOrNull()?.lines?.firstOrNull()?.text)
        } finally {
            cacheDir.deleteRecursively()
        }
    }
}
