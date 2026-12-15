package com.ilya.tvstream.receiver.media

import android.content.Context
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.SystemClock
import com.ilya.tvstream.receiver.R
import com.ilya.tvstream.receiver.ui.TvSourceDeviceUi
import com.ilya.tvstream.receiver.ui.TvThemeExtractor
import com.ilya.tvstream.shared.protocol.NowPlayingPayload
import com.ilya.tvstream.shared.protocol.RemoteAction
import com.ilya.tvstream.shared.protocol.RemoteCommandPayload
import com.ilya.tvstream.shared.protocol.SourcePlatform
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Owns Android TV system MediaSession and AudioFocus so hardware D-pad/media keys work
 * even when OLED Ambient Clock is displayed or TV screen briefly sleeps/backgrounds.
 * Decodes artwork asynchronously off the Main thread with hash-based caching and generation checks.
 */
class TvMediaSessionHost(
    context: Context,
    private val onRemoteCommand: (RemoteCommandPayload) -> Unit,
    private val onAudioFocusLost: () -> Unit,
    private val decodeScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val bitmapDecoder: (ByteArray) -> Bitmap? = {
        TvThemeExtractor.decodeSampledBitmap(it, TvThemeExtractor.MAX_ARTWORK_UI_DIM_PX)
    },
    private val clockElapsedMs: () -> Long = { SystemClock.elapsedRealtime() }
) {
    private val contextCompat: Context = context.applicationContext
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var mediaSession: MediaSession? = null
    private var focusRequest: AudioFocusRequest? = null
    private var hasFocus: Boolean = false

    private data class PublishedMetaSignature(
        val isFallback: Boolean,
        val title: String?,
        val artist: String?,
        val album: String?,
        val durationMs: Long,
        val bitmapId: Long
    )

    private data class PublishedPlaybackSignature(
        val stateCode: Int,
        val actions: Long,
        val positionMs: Long,
        val speed: Float,
        val publishedElapsedMs: Long
    )

    @Volatile internal var lastPublishedMetadataForTest: MediaMetadata? = null
        private set

    @Volatile internal var metadataPublishCountForTest: Int = 0
        private set

    @Volatile internal var playbackStatePublishCountForTest: Int = 0
        private set

    private val metadataLock = Any()
    private var metadataGeneration: Long = 0L
    private var cachedArtBytes: ByteArray? = null
    private var cachedArtBitmap: Bitmap? = null
    private var cachedArtId: Long = 0L
    private var nextArtId: Long = 1L
    private var pendingArtBytes: ByteArray? = null
    private var latestPendingNowPlaying: NowPlayingPayload? = null
    private var latestPendingSourcePlatform: String = SourcePlatform.ANDROID
    private var lastPublishedSignature: PublishedMetaSignature? = null
    private var lastPublishedPlaybackSignature: PublishedPlaybackSignature? = null
    private var artDecodeJob: Job? = null

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                hasFocus = false
                onAudioFocusLost()
            }
        }
    }

    internal fun onAudioFocusChangeForTest(change: Int) {
        focusListener.onAudioFocusChange(change)
    }

    fun start() {
        if (mediaSession != null) return
        val session = MediaSession(contextCompat, "WaveBridgeTvSession")
        session.setCallback(object : MediaSession.Callback() {
            override fun onPlay() = onRemoteCommand(RemoteCommandPayload(RemoteAction.PLAY))
            override fun onPause() = onRemoteCommand(RemoteCommandPayload(RemoteAction.PAUSE))
            override fun onSkipToNext() = onRemoteCommand(RemoteCommandPayload(RemoteAction.NEXT))
            override fun onSkipToPrevious() = onRemoteCommand(RemoteCommandPayload(RemoteAction.PREVIOUS))
            override fun onSeekTo(pos: Long) = onRemoteCommand(RemoteCommandPayload(RemoteAction.SEEK_TO, pos))
            override fun onStop() = onRemoteCommand(RemoteCommandPayload(RemoteAction.PAUSE))
        })
        session.isActive = false
        mediaSession = session
    }

    fun requestFocusIfNeeded() {
        if (hasFocus) return
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setOnAudioFocusChangeListener(focusListener)
            .build()
        val granted = audioManager.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (granted) {
            focusRequest = req
            hasFocus = true
        }
    }

    fun abandonFocus() {
        if (!hasFocus) return
        focusRequest?.let { runCatching { audioManager.abandonAudioFocusRequest(it) } }
        focusRequest = null
        hasFocus = false
    }

    fun updateMetadata(
        nowPlaying: NowPlayingPayload?,
        artworkBytes: ByteArray?,
        active: Boolean,
        deferPendingArtwork: Boolean = false,
        sourcePlatform: String = SourcePlatform.ANDROID
    ) {
        val session = mediaSession ?: return
        if (session.isActive != active) {
            session.isActive = active
        }
        if (!active) {
            synchronized(metadataLock) {
                metadataGeneration++
                artDecodeJob?.cancel()
                artDecodeJob = null
                cachedArtBytes = null
                cachedArtBitmap = null
                cachedArtId = 0L
                pendingArtBytes = null
                latestPendingNowPlaying = null
                latestPendingSourcePlatform = SourcePlatform.ANDROID
                lastPublishedMetadataForTest = null
                lastPublishedSignature = null
                publishPlaybackStateLocked(
                    session = session,
                    stateCode = PlaybackState.STATE_STOPPED,
                    actions = 0L,
                    positionMs = 0L,
                    speed = 1.0f
                )
            }
            return
        }

        if (nowPlaying == null) {
            synchronized(metadataLock) {
                metadataGeneration++
                artDecodeJob?.cancel()
                artDecodeJob = null
                cachedArtBytes = null
                cachedArtBitmap = null
                cachedArtId = 0L
                pendingArtBytes = null
                latestPendingNowPlaying = null
                latestPendingSourcePlatform = SourcePlatform.ANDROID
                publishPlaybackStateLocked(
                    session = session,
                    stateCode = PlaybackState.STATE_PLAYING,
                    actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE,
                    positionMs = PlaybackState.PLAYBACK_POSITION_UNKNOWN,
                    speed = 1.0f
                )
                val fallbackTitle = contextCompat.getString(
                    TvSourceDeviceUi.resolve(sourcePlatform).mediaTitleFallbackRes
                )
                val sig = PublishedMetaSignature(
                    isFallback = true,
                    title = fallbackTitle,
                    artist = null,
                    album = null,
                    durationMs = 0L,
                    bitmapId = 0L
                )
                if (lastPublishedSignature != sig) {
                    val fallbackMeta = MediaMetadata.Builder()
                        .putString(MediaMetadata.METADATA_KEY_TITLE, fallbackTitle)
                        .build()
                    lastPublishedSignature = sig
                    lastPublishedMetadataForTest = fallbackMeta
                    metadataPublishCountForTest++
                    runCatching { session.setMetadata(fallbackMeta) }
                }
            }
            return
        }

        val stateCode = if (nowPlaying.isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
        var actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE
        if (nowPlaying.supportsNext) actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT
        if (nowPlaying.supportsPrevious) actions = actions or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        if (nowPlaying.supportsSeek) actions = actions or PlaybackState.ACTION_SEEK_TO

        synchronized(metadataLock) {
            publishPlaybackStateLocked(
                session = session,
                stateCode = stateCode,
                actions = actions,
                positionMs = nowPlaying.positionMs,
                speed = nowPlaying.playbackSpeed
            )
            if (deferPendingArtwork) {
                metadataGeneration++
                artDecodeJob?.cancel()
                artDecodeJob = null
                pendingArtBytes = null
                latestPendingNowPlaying = null
                latestPendingSourcePlatform = SourcePlatform.ANDROID
                return@synchronized
            }
            var readyBitmap: Bitmap? = null
            var readyBitmapId = 0L
            var deferMetaPublish = false
            when {
                artworkBytes == null || artworkBytes.isEmpty() -> {
                    metadataGeneration++
                    artDecodeJob?.cancel()
                    artDecodeJob = null
                    cachedArtBytes = null
                    cachedArtBitmap = null
                    cachedArtId = 0L
                    pendingArtBytes = null
                    latestPendingNowPlaying = null
                    latestPendingSourcePlatform = SourcePlatform.ANDROID
                }
                bytesMatch(cachedArtBytes, artworkBytes) && cachedArtBitmap != null -> {
                    pendingArtBytes = null
                    latestPendingNowPlaying = null
                    latestPendingSourcePlatform = SourcePlatform.ANDROID
                    readyBitmap = cachedArtBitmap
                    readyBitmapId = cachedArtId
                }
                artDecodeJob?.isActive == true && bytesMatch(pendingArtBytes, artworkBytes) -> {
                    latestPendingNowPlaying = nowPlaying
                    latestPendingSourcePlatform = sourcePlatform
                    deferMetaPublish = true
                }
                else -> {
                    val gen = ++metadataGeneration
                    artDecodeJob?.cancel()
                    val snapshotBytes = artworkBytes.copyOf()
                    pendingArtBytes = snapshotBytes
                    latestPendingNowPlaying = nowPlaying
                    latestPendingSourcePlatform = sourcePlatform
                    deferMetaPublish = true
                    artDecodeJob = decodeScope.launch {
                        val bmp = runCatching { bitmapDecoder(snapshotBytes) }.getOrNull()
                        if (!isActive) return@launch
                        synchronized(metadataLock) {
                            if (!isActive || metadataGeneration != gen) return@synchronized
                            pendingArtBytes = null
                            val targetNowPlaying = latestPendingNowPlaying ?: nowPlaying
                            val targetSourcePlatform = if (latestPendingNowPlaying != null) {
                                latestPendingSourcePlatform
                            } else {
                                sourcePlatform
                            }
                            latestPendingNowPlaying = null
                            latestPendingSourcePlatform = SourcePlatform.ANDROID
                            val activeSession = mediaSession ?: return@synchronized
                            if (bmp == null) {
                                publishMetadataLocked(activeSession, targetNowPlaying, null, 0L, targetSourcePlatform)
                                return@synchronized
                            }
                            val artId = nextArtId++
                            cachedArtBytes = snapshotBytes
                            cachedArtBitmap = bmp
                            cachedArtId = artId
                            publishMetadataLocked(activeSession, targetNowPlaying, bmp, artId, targetSourcePlatform)
                        }
                    }
                }
            }
            if (!deferMetaPublish) {
                publishMetadataLocked(session, nowPlaying, readyBitmap, readyBitmapId, sourcePlatform)
            }
        }
    }

    private fun publishPlaybackStateLocked(
        session: MediaSession,
        stateCode: Int,
        actions: Long,
        positionMs: Long,
        speed: Float
    ) {
        val nowElapsed = clockElapsedMs()
        val prev = lastPublishedPlaybackSignature
        if (prev != null &&
            prev.stateCode == stateCode &&
            prev.actions == actions &&
            prev.speed == speed
        ) {
            if (stateCode != PlaybackState.STATE_PLAYING || prev.positionMs == PlaybackState.PLAYBACK_POSITION_UNKNOWN) {
                if (prev.positionMs == positionMs) return
            } else {
                val elapsedDelta = (nowElapsed - prev.publishedElapsedMs).coerceAtLeast(0L)
                val projected = prev.positionMs + (elapsedDelta * speed.coerceIn(0.25f, 3.0f)).toLong()
                if (abs(positionMs - projected) < PLAYBACK_STATE_POSITION_TOLERANCE_MS) return
            }
        }
        val pb = PlaybackState.Builder()
            .setActions(actions)
            .setState(stateCode, positionMs, speed)
            .build()
        lastPublishedPlaybackSignature = PublishedPlaybackSignature(
            stateCode = stateCode,
            actions = actions,
            positionMs = positionMs,
            speed = speed,
            publishedElapsedMs = nowElapsed
        )
        playbackStatePublishCountForTest++
        runCatching { session.setPlaybackState(pb) }
    }

    private fun bytesMatch(existing: ByteArray?, incoming: ByteArray?): Boolean {
        if (existing === incoming) return true
        if (existing == null || incoming == null) return false
        return existing.size == incoming.size && existing.contentEquals(incoming)
    }

    private fun publishMetadataLocked(
        session: MediaSession,
        nowPlaying: NowPlayingPayload,
        bitmap: Bitmap?,
        bitmapId: Long,
        sourcePlatform: String
    ) {
        val effectiveTitle = nowPlaying.title.takeIf { it.isNotBlank() }
            ?: contextCompat.getString(TvSourceDeviceUi.resolve(sourcePlatform).mediaTitleFallbackRes)
        val sig = PublishedMetaSignature(
            isFallback = false,
            title = effectiveTitle,
            artist = nowPlaying.artist,
            album = nowPlaying.album,
            durationMs = nowPlaying.durationMs,
            bitmapId = if (bitmap != null) bitmapId else 0L
        )
        if (lastPublishedSignature == sig) {
            return
        }
        val metaBuilder = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, effectiveTitle)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, nowPlaying.artist)
            .putString(MediaMetadata.METADATA_KEY_ALBUM, nowPlaying.album)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, nowPlaying.durationMs)
        bitmap?.let { metaBuilder.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) }
        val builtMeta = metaBuilder.build()
        lastPublishedSignature = sig
        lastPublishedMetadataForTest = builtMeta
        metadataPublishCountForTest++
        runCatching { session.setMetadata(builtMeta) }
    }

    fun release() {
        artDecodeJob?.cancel()
        decodeScope.cancel()
        abandonFocus()
        runCatching {
            mediaSession?.isActive = false
            mediaSession?.release()
        }
        mediaSession = null
    }

    private companion object {
        const val PLAYBACK_STATE_POSITION_TOLERANCE_MS = 350L
    }
}
