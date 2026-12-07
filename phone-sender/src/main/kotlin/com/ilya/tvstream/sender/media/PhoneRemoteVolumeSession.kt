package com.ilya.tvstream.sender.media

import android.content.Context
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import com.ilya.tvstream.shared.protocol.RemoteAction
import com.ilya.tvstream.shared.protocol.RemoteCommandPayload

/**
 * Optional remote-playback MediaSession allowing hardware volume rockers (even with the phone
 * screen off) to steer TV receiver volume without hijacking active player media-button routing.
 */
class PhoneRemoteVolumeSession(
    private val context: Context,
    private val onAdjustVolumeDelta: (Int) -> Unit,
    private val onSetVolumePercent: (Int) -> Unit,
    private val onToggleMute: () -> Unit,
    private val onFallbackMediaCommand: (RemoteCommandPayload) -> Unit = {}
) {
    private var mediaSession: MediaSession? = null
    private var volumeProvider: VolumeProvider? = null
    private var lastTitle: String? = null
    private var lastPlaybackState: PlaybackState? = null
    private var refreshPriorityCount: Int = 0

    fun update(
        enabled: Boolean,
        volumePercent: Int,
        muted: Boolean,
        receiverLabel: String?
    ) {
        if (!enabled) {
            release()
            return
        }
        val effectiveLevel = if (muted) 0 else volumePercent.coerceIn(0, 100)
        val title = receiverLabel?.takeIf { it.isNotBlank() } ?: "WaveBridge TV"

        if (mediaSession == null) {
            val vp = object : VolumeProvider(VOLUME_CONTROL_ABSOLUTE, 100, effectiveLevel) {
                override fun onAdjustVolume(direction: Int) {
                    when (direction) {
                        AudioManager.ADJUST_RAISE -> onAdjustVolumeDelta(VOLUME_STEP_PERCENT)
                        AudioManager.ADJUST_LOWER -> onAdjustVolumeDelta(-VOLUME_STEP_PERCENT)
                        AudioManager.ADJUST_TOGGLE_MUTE,
                        AudioManager.ADJUST_MUTE,
                        AudioManager.ADJUST_UNMUTE -> onToggleMute()
                    }
                }

                override fun onSetVolumeTo(volume: Int) {
                    onSetVolumePercent(volume.coerceIn(0, 100))
                }
            }
            val playingState = PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                .setActions(0L)
                .build()
            val session = MediaSession(context.applicationContext, "WaveBridgeRemoteVolume").apply {
                setFlags(0)
                setPlaybackToRemote(vp)
                setMetadata(
                    MediaMetadata.Builder()
                        .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                        .build()
                )
                setPlaybackState(playingState)
                setCallback(
                    object : MediaSession.Callback() {
                        override fun onPlay() = onFallbackMediaCommand(RemoteCommandPayload(RemoteAction.PLAY))
                        override fun onPause() = onFallbackMediaCommand(RemoteCommandPayload(RemoteAction.PAUSE))
                        override fun onSkipToNext() = onFallbackMediaCommand(RemoteCommandPayload(RemoteAction.NEXT))
                        override fun onSkipToPrevious() = onFallbackMediaCommand(RemoteCommandPayload(RemoteAction.PREVIOUS))
                        override fun onSeekTo(pos: Long) = onFallbackMediaCommand(RemoteCommandPayload(RemoteAction.SEEK_TO, seekPositionMs = pos))
                    }
                )
                isActive = true
            }
            volumeProvider = vp
            mediaSession = session
            lastTitle = title
            lastPlaybackState = playingState
        } else {
            runCatching { volumeProvider?.currentVolume = effectiveLevel }
            if (lastTitle != title) {
                lastTitle = title
                runCatching {
                    mediaSession?.setMetadata(
                        MediaMetadata.Builder()
                            .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                            .build()
                    )
                }
            }
        }
    }

    fun refreshPriority() {
        val session = mediaSession ?: return
        val baseState = lastPlaybackState ?: PlaybackState.Builder()
            .setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
            .setActions(0L)
            .build()
        runCatching {
            val pausedState = PlaybackState.Builder(baseState)
                .setState(PlaybackState.STATE_PAUSED, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 0f)
                .setActions(0L)
                .build()
            val activeState = PlaybackState.Builder(baseState)
                .setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                .setActions(0L)
                .build()
            if (!session.isActive) {
                session.isActive = true
            }
            session.setPlaybackState(pausedState)
            session.setPlaybackState(activeState)
            lastPlaybackState = activeState
            refreshPriorityCount++
        }
    }

    fun release() {
        runCatching { mediaSession?.isActive = false }
        runCatching { mediaSession?.release() }
        mediaSession = null
        volumeProvider = null
        lastTitle = null
        lastPlaybackState = null
    }

    internal fun sessionForTest(): MediaSession? = mediaSession
    internal fun volumeProviderForTest(): VolumeProvider? = volumeProvider
    internal fun refreshPriorityCountForTest(): Int = refreshPriorityCount
    internal fun lastPlaybackStateForTest(): PlaybackState? = lastPlaybackState

    companion object {
        const val VOLUME_STEP_PERCENT: Int = 5
    }
}
