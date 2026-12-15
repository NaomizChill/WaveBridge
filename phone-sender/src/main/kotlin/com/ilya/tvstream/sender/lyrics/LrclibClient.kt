package com.ilya.tvstream.sender.lyrics

import android.util.Log
import com.ilya.tvstream.sender.BuildConfig
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.math.max
import kotlin.random.Random
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

data class HttpResponse(
    val code: Int,
    val body: String,
    val retryAfterHeader: String? = null
)

data class LrclibSearchCandidate(
    val id: Long? = null,
    val trackName: String,
    val artistName: String,
    val albumName: String? = null,
    val durationSec: Long? = null,
    val syncedLyrics: String?,
    val plainLyrics: String?
) {
    val hasSynced: Boolean get() = !syncedLyrics.isNullOrBlank()
}

sealed interface LrclibFetchResult {
    data class Found(val syncedLyrics: String?, val plainLyrics: String?) : LrclibFetchResult
    data object NotFound : LrclibFetchResult
    data class NetworkError(val message: String) : LrclibFetchResult
}

sealed interface LrclibSearchResult {
    data class Candidates(val items: List<LrclibSearchCandidate>) : LrclibSearchResult
    data class NetworkError(val message: String) : LrclibSearchResult
}

@Serializable
private data class LrclibRecordDto(
    val id: Long? = null,
    val trackName: String? = null,
    val artistName: String? = null,
    val albumName: String? = null,
    val duration: Double? = null,
    val instrumental: Boolean = false,
    val syncedLyrics: String? = null,
    val plainLyrics: String? = null
)

class LrclibClient(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val retryDelaysMs: List<Long> = listOf(450L, 1_100L),
    private val wallClockMs: () -> Long = { System.currentTimeMillis() },
    private val jitterMsProvider: () -> Long = { Random.nextLong(0L, MAX_JITTER_MS + 1L) },
    private val delayOverrideMs: (suspend (Long) -> Unit)? = null,
    private val httpGet: (String) -> HttpResponse = ::defaultHttpGet
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun fetchLyrics(
        title: String,
        artist: String,
        album: String?,
        durationMs: Long
    ): LrclibFetchResult {
        val cleanTitle = title.trim()
        val cleanArtist = artist.trim()
        if (cleanTitle.isEmpty() || cleanArtist.isEmpty()) {
            return LrclibFetchResult.NotFound
        }
        val cleanAlbum = album?.trim()?.takeIf { it.isNotEmpty() }
        val durationSec = if (durationMs > 0L) (durationMs / 1000L).coerceAtLeast(1L) else null

        return withContext(ioDispatcher) {
            try {
                val getUrl = buildGetUrl(cleanTitle, cleanArtist, cleanAlbum, durationSec)
                val (getResp, getErr) = executeWithRetry("/api/get", getUrl)
                val getTransientError = getErr != null || (getResp != null && isTransientStatus(getResp.code))
                if (getResp != null && getResp.code in 200..299) {
                    val dto = json.decodeFromString<LrclibRecordDto>(getResp.body)
                    if (!dto.syncedLyrics.isNullOrBlank() || !dto.plainLyrics.isNullOrBlank()) {
                        return@withContext LrclibFetchResult.Found(dto.syncedLyrics, dto.plainLyrics)
                    }
                } else if (getResp != null && getResp.code != 404 && !isTransientStatus(getResp.code)) {
                    logWarn("LRCLIB /api/get HTTP ${getResp.code}; attempting /api/search fallback")
                }

                val searchUrl = buildSearchUrl(cleanTitle, cleanArtist)
                val (searchResp, searchErr) = executeWithRetry("/api/search", searchUrl)
                if (searchErr != null || searchResp == null) {
                    return@withContext LrclibFetchResult.NetworkError(searchErr ?: getErr ?: "LRCLIB request failed")
                }
                if (searchResp.code !in 200..299) {
                    return@withContext if (searchResp.code == 404 && !getTransientError) {
                        LrclibFetchResult.NotFound
                    } else {
                        logWarn("LRCLIB /api/search failed HTTP ${searchResp.code}")
                        LrclibFetchResult.NetworkError("LRCLIB search HTTP ${searchResp.code}")
                    }
                }
                val candidates = json.decodeFromString<List<LrclibRecordDto>>(searchResp.body)
                val best = selectBestSearchCandidate(candidates, cleanTitle, cleanArtist, durationSec)
                if (best != null) {
                    LrclibFetchResult.Found(best.syncedLyrics, best.plainLyrics)
                } else if (getTransientError) {
                    LrclibFetchResult.NetworkError(getErr ?: "LRCLIB /api/get HTTP ${getResp?.code}")
                } else {
                    LrclibFetchResult.NotFound
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                logWarn("LRCLIB unexpected failure: ${t.message ?: t::class.simpleName}")
                LrclibFetchResult.NetworkError(t.message ?: t::class.simpleName.orEmpty())
            }
        }
    }

    suspend fun searchCandidates(
        title: String,
        artist: String,
        queryOverride: String? = null,
        durationMs: Long = 0L
    ): LrclibSearchResult {
        val cleanOverride = queryOverride?.trim().orEmpty()
        val cleanTitle = title.trim()
        val cleanArtist = artist.trim()
        if (cleanOverride.isEmpty() && cleanTitle.isEmpty() && cleanArtist.isEmpty()) {
            return LrclibSearchResult.Candidates(emptyList())
        }
        val durationSec = if (durationMs > 0L) (durationMs / 1000L).coerceAtLeast(1L) else null
        val url = when {
            cleanOverride.isNotEmpty() -> buildFreeTextSearchUrl(cleanOverride)
            cleanTitle.isNotEmpty() && cleanArtist.isNotEmpty() -> buildSearchUrl(cleanTitle, cleanArtist)
            else -> buildFreeTextSearchUrl("$cleanTitle $cleanArtist".trim())
        }

        return withContext(ioDispatcher) {
            try {
                val (resp, err) = executeWithRetry("/api/search", url)
                if (err != null || resp == null) {
                    return@withContext LrclibSearchResult.NetworkError(err ?: "LRCLIB search failed")
                }
                if (resp.code == 404) {
                    return@withContext LrclibSearchResult.Candidates(emptyList())
                }
                if (resp.code !in 200..299) {
                    return@withContext LrclibSearchResult.NetworkError("LRCLIB search HTTP ${resp.code}")
                }
                val raw = json.decodeFromString<List<LrclibRecordDto>>(resp.body)
                val targetSec = durationSec?.toDouble()
                val items = raw
                    .asSequence()
                    .filter { !it.instrumental && (!it.syncedLyrics.isNullOrBlank() || !it.plainLyrics.isNullOrBlank()) }
                    .sortedWith(
                        compareBy<LrclibRecordDto>(
                            { if (it.syncedLyrics.isNullOrBlank()) 1 else 0 },
                            { dto ->
                                if (targetSec != null && dto.duration != null) {
                                    abs(dto.duration - targetSec)
                                } else {
                                    Double.MAX_VALUE
                                }
                            },
                            { dto -> if (dto.trackName?.trim()?.equals(cleanTitle, ignoreCase = true) == true) 0 else 1 },
                            { dto -> if (dto.artistName?.trim()?.equals(cleanArtist, ignoreCase = true) == true) 0 else 1 }
                        )
                    )
                    .take(MAX_SEARCH_CANDIDATES)
                    .map { dto ->
                        LrclibSearchCandidate(
                            id = dto.id,
                            trackName = dto.trackName?.trim().orEmpty().ifBlank { cleanTitle },
                            artistName = dto.artistName?.trim().orEmpty().ifBlank { cleanArtist },
                            albumName = dto.albumName?.trim()?.takeIf { it.isNotEmpty() },
                            durationSec = dto.duration?.toLong()?.takeIf { it > 0L },
                            syncedLyrics = dto.syncedLyrics,
                            plainLyrics = dto.plainLyrics
                        )
                    }
                    .toList()
                LrclibSearchResult.Candidates(items)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                LrclibSearchResult.NetworkError(t.message ?: t::class.simpleName.orEmpty())
            }
        }
    }

    private suspend fun executeWithRetry(endpoint: String, url: String): Pair<HttpResponse?, String?> {
        var lastErr: String? = null
        val totalAttempts = retryDelaysMs.size + 1
        for (attempt in 0 until totalAttempts) {
            var retryAfterDelayMs: Long? = null
            try {
                val resp = httpGet(url)
                if (!isTransientStatus(resp.code)) {
                    return resp to null
                }
                lastErr = "LRCLIB $endpoint HTTP ${resp.code}"
                logWarn("$lastErr (attempt ${attempt + 1}/$totalAttempts)")
                if (resp.code == 429 || resp.code == 503) {
                    retryAfterDelayMs = parseRetryAfterMs(resp.retryAfterHeader, wallClockMs())
                }
                if (attempt >= retryDelaysMs.size) {
                    return resp to lastErr
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                lastErr = t.message ?: t::class.simpleName ?: "Network error"
                logWarn("LRCLIB $endpoint error on attempt ${attempt + 1}/$totalAttempts: $lastErr")
                if (attempt >= retryDelaysMs.size) {
                    return null to lastErr
                }
            }
            val baseDelay = retryDelaysMs[attempt]
            val computedDelay = if (retryAfterDelayMs != null) {
                val jitter = jitterMsProvider().coerceIn(0L, MAX_JITTER_MS)
                max(baseDelay, retryAfterDelayMs) + jitter
            } else {
                baseDelay
            }
            if (computedDelay > 0L) {
                delayOverrideMs?.invoke(computedDelay) ?: delay(computedDelay)
            }
        }
        return null to (lastErr ?: "LRCLIB $endpoint failed")
    }

    private fun isTransientStatus(code: Int): Boolean = code == 429 || code in 500..599

    private fun logWarn(message: String) {
        runCatching { Log.w(TAG, message) }
    }

    private fun selectBestSearchCandidate(
        candidates: List<LrclibRecordDto>,
        title: String,
        artist: String,
        durationSec: Long?
    ): LrclibRecordDto? {
        val withText = candidates.filter {
            !it.instrumental && (!it.syncedLyrics.isNullOrBlank() || !it.plainLyrics.isNullOrBlank())
        }
        if (withText.isEmpty()) return null
        val durationFiltered = if (durationSec != null) {
            val target = durationSec.toDouble()
            withText.filter { dto ->
                val d = dto.duration ?: return@filter false
                abs(d - target) <= 4.0
            }.ifEmpty {
                return withText.minByOrNull { dto ->
                    val delta = dto.duration?.let { abs(it - target) } ?: Double.MAX_VALUE
                    var penalty = 0.0
                    if (dto.syncedLyrics.isNullOrBlank()) penalty += 0.25
                    if (dto.trackName?.trim()?.equals(title, ignoreCase = true) != true) penalty += 0.1
                    if (dto.artistName?.trim()?.equals(artist, ignoreCase = true) != true) penalty += 0.1
                    delta + penalty
                }
            }
        } else {
            withText
        }
        return durationFiltered.maxByOrNull { dto ->
            var score = 0
            if (!dto.syncedLyrics.isNullOrBlank()) score += 4
            if (dto.trackName?.trim()?.equals(title, ignoreCase = true) == true) score += 2
            if (dto.artistName?.trim()?.equals(artist, ignoreCase = true) == true) score += 2
            score
        }
    }

    private fun buildGetUrl(title: String, artist: String, album: String?, durationSec: Long?): String {
        val sb = StringBuilder("https://lrclib.net/api/get?track_name=")
            .append(urlEncode(title))
            .append("&artist_name=").append(urlEncode(artist))
        if (album != null) {
            sb.append("&album_name=").append(urlEncode(album))
        }
        if (durationSec != null) {
            sb.append("&duration=").append(durationSec)
        }
        return sb.toString()
    }

    private fun buildSearchUrl(title: String, artist: String): String =
        "https://lrclib.net/api/search?track_name=${urlEncode(title)}&artist_name=${urlEncode(artist)}"

    private fun buildFreeTextSearchUrl(query: String): String =
        "https://lrclib.net/api/search?q=${urlEncode(query)}"

    private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")

    companion object {
        private const val TAG = "WaveBridgeLrclib"
        private const val MAX_RETRY_AFTER_MS = 12_000L
        private const val MAX_JITTER_MS = 250L
        private const val MAX_SEARCH_CANDIDATES = 25
        private const val USER_AGENT_REPO = "https://github.com/NaomizChill/WaveBridge"

        internal fun parseRetryAfterMs(headerValue: String?, nowWallMs: Long): Long? {
            val raw = headerValue?.trim().orEmpty()
            if (raw.isEmpty()) return null
            raw.toLongOrNull()?.let { seconds ->
                return (seconds.coerceAtLeast(0L) * 1_000L).coerceAtMost(MAX_RETRY_AFTER_MS)
            }
            return runCatching {
                val targetMs = ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toInstant()
                    .toEpochMilli()
                (targetMs - nowWallMs).coerceIn(0L, MAX_RETRY_AFTER_MS)
            }.getOrNull()
        }

        internal fun defaultHttpGet(urlStr: String): HttpResponse {
            var conn: HttpURLConnection? = null
            return try {
                conn = (URI(urlStr).toURL().openConnection() as HttpURLConnection).apply {
                    connectTimeout = 6_000
                    readTimeout = 9_000
                    requestMethod = "GET"
                    setRequestProperty(
                        "User-Agent",
                        "WaveBridge/${BuildConfig.VERSION_NAME} ($USER_AGENT_REPO)"
                    )
                    setRequestProperty("Accept", "application/json")
                }
                val code = conn.responseCode
                val retryAfter = conn.getHeaderField("Retry-After")
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                HttpResponse(code = code, body = body, retryAfterHeader = retryAfter)
            } finally {
                runCatching { conn?.disconnect() }
            }
        }
    }
}
