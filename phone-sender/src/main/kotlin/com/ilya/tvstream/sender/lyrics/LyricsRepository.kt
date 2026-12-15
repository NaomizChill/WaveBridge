package com.ilya.tvstream.sender.lyrics

import android.os.SystemClock
import com.ilya.tvstream.shared.lyrics.LrcParser
import com.ilya.tvstream.shared.protocol.LyricsPayload
import com.ilya.tvstream.shared.protocol.LyricsStatus
import com.ilya.tvstream.shared.protocol.NowPlayingPayload
import com.ilya.tvstream.shared.protocol.ProtocolPayloadCodec
import java.io.File
import java.security.MessageDigest
import java.util.Collections
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Resolves track lyrics from local media metadata first and falls back to LRCLIB
 * when [autoFetchEnabled] is true (enabled by default). Caches found lyrics in memory
 * and on disk, cancels stale lookups on track change, runs disk I/O on [ioDispatcher],
 * and invokes [onLyricsChanged] outside [lock].
 */
class LyricsRepository(
    private val scope: CoroutineScope,
    private val lrclibClient: LrclibClient = LrclibClient(),
    private val cacheDir: File? = null,
    private val autoRetryDelayMs: Long = DEFAULT_AUTO_RETRY_DELAY_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val notFoundTtlMs: Long = DEFAULT_NOT_FOUND_TTL_MS,
    private val clockElapsedMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val onLyricsChanged: (LyricsPayload?) -> Unit
) {
    private val lock = Any()
    private val memCache: MutableMap<String, LyricsPayload> = Collections.synchronizedMap(
        object : LinkedHashMap<String, LyricsPayload>(MAX_MEMORY_ENTRIES, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LyricsPayload>?): Boolean =
                size > MAX_MEMORY_ENTRIES
        }
    )
    private val notFoundCachedAtMs = HashMap<String, Long>()

    @Volatile
    var autoFetchEnabled: Boolean = true
        private set

    private var currentNowPlaying: NowPlayingPayload? = null
    private var currentMetadataLyrics: LyricsPayload? = null
    private var currentTrackKey: String? = null
    private var currentEmitted: LyricsPayload? = null
    private var fetchJob: Job? = null
    private var diskLookupJob: Job? = null
    private var autoRetriedTrackKey: String? = null

    fun setAutoFetchEnabled(enabled: Boolean) {
        val np: NowPlayingPayload?
        val metaLyrics: LyricsPayload?
        synchronized(lock) {
            if (autoFetchEnabled == enabled) return
            autoFetchEnabled = enabled
            np = currentNowPlaying
            metaLyrics = currentMetadataLyrics
            diskLookupJob?.cancel()
            diskLookupJob = null
            if (!enabled) {
                fetchJob?.cancel()
                fetchJob = null
            }
        }
        resolveForTrack(np, metaLyrics)
    }

    fun onTrackChanged(nowPlaying: NowPlayingPayload?, metadataLyrics: LyricsPayload?) {
        resolveForTrack(nowPlaying, metadataLyrics)
    }

    fun retryLyricsLookup() {
        var staged: Pair<Boolean, LyricsPayload?> = false to null
        synchronized(lock) {
            if (!autoFetchEnabled) return
            val np = currentNowPlaying ?: return
            val trackKey = currentTrackKey ?: return
            if (currentMetadataLyrics != null) return
            autoRetriedTrackKey = null
            staged = launchFetchLocked(np, trackKey, skipDiskCache = true)
        }
        dispatchEmission(staged)
    }

    suspend fun searchCandidates(queryOverride: String? = null): LrclibSearchResult {
        val np = synchronized(lock) { currentNowPlaying }
        if (np == null && queryOverride.isNullOrBlank()) {
            return LrclibSearchResult.Candidates(emptyList())
        }
        return lrclibClient.searchCandidates(
            title = np?.title.orEmpty(),
            artist = np?.artist.orEmpty(),
            queryOverride = queryOverride,
            durationMs = np?.durationMs ?: 0L
        )
    }

    fun applyManualCandidate(trackKey: String, candidate: LrclibSearchCandidate) {
        if (trackKey.isBlank()) return
        val payload = LrcParser.parse(
            trackKey = trackKey,
            syncedLrc = candidate.syncedLyrics,
            plainLyrics = candidate.plainLyrics,
            source = "LRCLIB"
        )
        if (payload.status != LyricsStatus.SYNCED && payload.status != LyricsStatus.PLAIN) {
            return
        }
        val emission = synchronized(lock) {
            memCache[trackKey] = payload
            notFoundCachedAtMs.remove(trackKey)
            if (currentTrackKey == trackKey) {
                fetchJob?.cancel()
                fetchJob = null
                diskLookupJob?.cancel()
                diskLookupJob = null
                stageEmissionLocked(payload)
            } else {
                false to null
            }
        }
        dispatchEmission(emission)
        if (cacheDir != null) {
            scope.launch(ioDispatcher) {
                writeDiskCache(trackKey, payload)
            }
        }
    }

    private fun resolveForTrack(nowPlaying: NowPlayingPayload?, metadataLyrics: LyricsPayload?) {
        if (nowPlaying == null) {
            val emission = synchronized(lock) {
                fetchJob?.cancel()
                fetchJob = null
                diskLookupJob?.cancel()
                diskLookupJob = null
                currentNowPlaying = null
                currentMetadataLyrics = null
                currentTrackKey = null
                stageEmissionLocked(null)
            }
            dispatchEmission(emission)
            return
        }

        val trackKey = LrcParser.trackIdentityKey(nowPlaying)
        val validMetaLyrics = metadataLyrics
            ?.takeIf { it.status == LyricsStatus.SYNCED || it.status == LyricsStatus.PLAIN }
            ?.copy(trackKey = trackKey)

        var pendingWrite: LyricsPayload? = null
        var immediateEmission: Pair<Boolean, LyricsPayload?> = false to null

        synchronized(lock) {
            val trackChanged = trackKey != currentTrackKey
            currentNowPlaying = nowPlaying
            currentMetadataLyrics = validMetaLyrics
            currentTrackKey = trackKey

            if (trackChanged) {
                fetchJob?.cancel()
                fetchJob = null
                diskLookupJob?.cancel()
                diskLookupJob = null
                autoRetriedTrackKey = null
            }

            if (validMetaLyrics != null) {
                memCache[trackKey] = validMetaLyrics
                notFoundCachedAtMs.remove(trackKey)
                immediateEmission = stageEmissionLocked(validMetaLyrics)
                pendingWrite = validMetaLyrics
            } else {
                val cached = validMemCacheLocked(trackKey)
                when {
                    cached != null && (cached.status == LyricsStatus.SYNCED || cached.status == LyricsStatus.PLAIN) -> {
                        immediateEmission = stageEmissionLocked(cached)
                    }
                    !autoFetchEnabled -> {
                        if (cacheDir == null) {
                            immediateEmission = stageEmissionLocked(LyricsPayload(trackKey = trackKey, status = LyricsStatus.EMPTY))
                        } else if (diskLookupJob?.isActive != true || trackChanged) {
                            diskLookupJob?.cancel()
                            diskLookupJob = scope.launch {
                                val diskHit = withContext(ioDispatcher) { readDiskCache(trackKey) }
                                if (!isActive) return@launch
                                val emission = synchronized(lock) {
                                    if (currentTrackKey != trackKey || autoFetchEnabled || currentMetadataLyrics != null) {
                                        return@synchronized false to null
                                    }
                                    if (diskHit != null) {
                                        memCache[trackKey] = diskHit
                                        stageEmissionLocked(diskHit)
                                    } else {
                                        stageEmissionLocked(LyricsPayload(trackKey = trackKey, status = LyricsStatus.EMPTY))
                                    }
                                }
                                dispatchEmission(emission)
                            }
                        }
                    }
                    cached != null && cached.status == LyricsStatus.NOT_FOUND -> {
                        immediateEmission = stageEmissionLocked(cached)
                    }
                    fetchJob?.isActive == true && !trackChanged -> Unit
                    else -> {
                        immediateEmission = launchFetchLocked(nowPlaying, trackKey, skipDiskCache = false)
                    }
                }
            }
        }

        dispatchEmission(immediateEmission)
        pendingWrite?.let { payload ->
            scope.launch(ioDispatcher) { writeDiskCache(trackKey, payload) }
        }
    }

    private fun validMemCacheLocked(trackKey: String): LyricsPayload? {
        val cached = memCache[trackKey] ?: return null
        if (cached.status == LyricsStatus.NOT_FOUND) {
            val cachedAt = notFoundCachedAtMs[trackKey] ?: 0L
            if (clockElapsedMs() - cachedAt >= notFoundTtlMs) {
                memCache.remove(trackKey)
                notFoundCachedAtMs.remove(trackKey)
                return null
            }
        }
        return cached
    }

    private fun launchFetchLocked(
        nowPlaying: NowPlayingPayload,
        trackKey: String,
        skipDiskCache: Boolean
    ): Pair<Boolean, LyricsPayload?> {
        diskLookupJob?.cancel()
        diskLookupJob = null
        val loadingEmission = stageEmissionLocked(LyricsPayload(trackKey = trackKey, status = LyricsStatus.LOADING))
        fetchJob?.cancel()
        fetchJob = scope.launch {
            if (!skipDiskCache && cacheDir != null) {
                val diskHit = withContext(ioDispatcher) { readDiskCache(trackKey) }
                if (!isActive) return@launch
                if (diskHit != null) {
                    val cachedEmission = synchronized(lock) {
                        memCache[trackKey] = diskHit
                        if (currentTrackKey != trackKey || currentMetadataLyrics != null) {
                            return@synchronized false to null
                        }
                        stageEmissionLocked(diskHit)
                    }
                    dispatchEmission(cachedEmission)
                    return@launch
                }
            }

            val payload = executeFetchAndStore(nowPlaying, trackKey) ?: return@launch
            if (!isActive) return@launch
            var payloadEmission: Pair<Boolean, LyricsPayload?> = false to null
            val shouldScheduleRetry = synchronized(lock) {
                if (currentTrackKey != trackKey) return@launch
                payloadEmission = stageEmissionLocked(payload)
                val retry = payload.status == LyricsStatus.ERROR &&
                    autoFetchEnabled &&
                    currentMetadataLyrics == null &&
                    autoRetriedTrackKey != trackKey &&
                    autoRetryDelayMs >= 0L
                if (retry) autoRetriedTrackKey = trackKey
                retry
            }
            dispatchEmission(payloadEmission)
            if (!shouldScheduleRetry) return@launch

            delay(autoRetryDelayMs)
            if (!isActive) return@launch
            val retryLoadingEmission = synchronized(lock) {
                if (currentTrackKey != trackKey || !autoFetchEnabled || currentMetadataLyrics != null) {
                    return@launch
                }
                stageEmissionLocked(LyricsPayload(trackKey = trackKey, status = LyricsStatus.LOADING))
            }
            dispatchEmission(retryLoadingEmission)

            val retryPayload = executeFetchAndStore(nowPlaying, trackKey) ?: return@launch
            if (!isActive) return@launch
            val retryResultEmission = synchronized(lock) {
                if (currentTrackKey != trackKey) return@launch
                stageEmissionLocked(retryPayload)
            }
            dispatchEmission(retryResultEmission)
        }
        return loadingEmission
    }

    private suspend fun executeFetchAndStore(nowPlaying: NowPlayingPayload, trackKey: String): LyricsPayload? {
        val res = lrclibClient.fetchLyrics(
            title = nowPlaying.title,
            artist = nowPlaying.artist,
            album = nowPlaying.album,
            durationMs = nowPlaying.durationMs
        )
        val payload = when (res) {
            is LrclibFetchResult.Found -> LrcParser.parse(
                trackKey = trackKey,
                syncedLrc = res.syncedLyrics,
                plainLyrics = res.plainLyrics,
                source = "LRCLIB"
            )
            LrclibFetchResult.NotFound -> LyricsPayload(
                trackKey = trackKey,
                status = LyricsStatus.NOT_FOUND,
                source = "LRCLIB"
            )
            is LrclibFetchResult.NetworkError -> LyricsPayload(
                trackKey = trackKey,
                status = LyricsStatus.ERROR,
                source = "LRCLIB"
            )
        }
        val shouldPersistToDisk = synchronized(lock) {
            if (currentTrackKey != trackKey) return null
            if (payload.status == LyricsStatus.SYNCED || payload.status == LyricsStatus.PLAIN) {
                memCache[trackKey] = payload
                notFoundCachedAtMs.remove(trackKey)
                true
            } else if (payload.status == LyricsStatus.NOT_FOUND) {
                memCache[trackKey] = payload
                notFoundCachedAtMs[trackKey] = clockElapsedMs()
                false
            } else {
                false
            }
        }
        if (shouldPersistToDisk && cacheDir != null) {
            withContext(ioDispatcher) { writeDiskCache(trackKey, payload) }
        }
        return payload
    }

    private fun stageEmissionLocked(payload: LyricsPayload?): Pair<Boolean, LyricsPayload?> {
        if (currentEmitted == payload) return false to null
        currentEmitted = payload
        return true to payload
    }

    private fun dispatchEmission(staged: Pair<Boolean, LyricsPayload?>) {
        if (staged.first) {
            onLyricsChanged(staged.second)
        }
    }

    private fun readDiskCache(trackKey: String): LyricsPayload? {
        val dir = cacheDir ?: return null
        val file = File(dir, "${hashKey(trackKey)}.json")
        if (!file.isFile) return null
        return runCatching {
            val decoded = ProtocolPayloadCodec.decodeLyricsUpdate(file.readBytes())
            if (decoded.trackKey == trackKey &&
                (decoded.status == LyricsStatus.SYNCED || decoded.status == LyricsStatus.PLAIN)
            ) {
                decoded
            } else {
                null
            }
        }.getOrNull()
    }

    private fun writeDiskCache(trackKey: String, payload: LyricsPayload) {
        val dir = cacheDir ?: return
        runCatching {
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, "${hashKey(trackKey)}.json")
            file.writeBytes(ProtocolPayloadCodec.encodeLyricsUpdate(payload))
            pruneDiskCache(dir)
        }
    }

    private fun pruneDiskCache(dir: File) {
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return
        if (files.size <= MAX_DISK_ENTRIES) return
        files.sortedBy { it.lastModified() }
            .take(files.size - MAX_DISK_ENTRIES)
            .forEach { it.delete() }
    }

    private fun hashKey(key: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(key.encodeToByteArray())
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    companion object {
        private const val MAX_MEMORY_ENTRIES = 32
        private const val MAX_DISK_ENTRIES = 48
        private const val DEFAULT_AUTO_RETRY_DELAY_MS = 3_500L
        private const val DEFAULT_NOT_FOUND_TTL_MS = 60_000L
    }
}
