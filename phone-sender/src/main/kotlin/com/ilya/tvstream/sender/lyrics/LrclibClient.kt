package com.ilya.tvstream.sender.lyrics

import android.util.Log
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

data class HttpResponse(
    val code: Int,
    val body: String
)

sealed interface LrclibFetchResult {
    data class Found(val syncedLyrics: String?, val plainLyrics: String?) : LrclibFetchResult
    data object NotFound : LrclibFetchResult
    data class NetworkError(val message: String) : LrclibFetchResult
}

@Serializable
private data class LrclibRecordDto(
    val trackName: String? = null,
    val artistName: String? = null,
    val duration: Double? = null,
    val instrumental: Boolean = false,
    val syncedLyrics: String? = null,
    val plainLyrics: String? = null
)

class LrclibClient(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val retryDelaysMs: List<Long> = listOf(450L, 1_100L),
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

    private suspend fun executeWithRetry(endpoint: String, url: String): Pair<HttpResponse?, String?> {
        var lastErr: String? = null
        val totalAttempts = retryDelaysMs.size + 1
        for (attempt in 0 until totalAttempts) {
            try {
                val resp = httpGet(url)
                if (!isTransientStatus(resp.code)) {
                    return resp to null
                }
                lastErr = "LRCLIB $endpoint HTTP ${resp.code}"
                logWarn("$lastErr (attempt ${attempt + 1}/$totalAttempts)")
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
            val delayMs = retryDelaysMs[attempt]
            if (delayMs > 0L) {
                delay(delayMs)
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

    private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")

    companion object {
        private const val TAG = "WaveBridgeLrclib"

        private fun defaultHttpGet(urlStr: String): HttpResponse {
            var conn: HttpURLConnection? = null
            return try {
                conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 6_000
                    readTimeout = 9_000
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", "WaveBridge/1.0.0")
                    setRequestProperty("Accept", "application/json")
                }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                HttpResponse(code = code, body = body)
            } finally {
                runCatching { conn?.disconnect() }
            }
        }
    }
}
