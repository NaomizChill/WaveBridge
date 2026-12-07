package com.ilya.tvstream.shared.protocol

import java.io.IOException
import kotlinx.serialization.Serializable

@Serializable
enum class MsgType(val code: Byte) {
    HELLO(0x01),
    HELLO_ACK(0x02),
    AUDIO_FRAME(0x03),
    NOW_PLAYING(0x04),
    ALBUM_ART(0x05),
    REMOTE_COMMAND(0x06),
    PROFILE_UPDATE(0x07),
    HEARTBEAT_PING(0x08),
    HEARTBEAT_PONG(0x09),
    SESSION_CONTROL(0x0A),
    ARTWORK_REQUEST(0x0B),
    LYRICS_UPDATE(0x0C),
    VOLUME_CONTROL(0x0D);

    companion object {
        private val byCode = entries.associateBy { it.code }
        fun fromCode(code: Byte): MsgType? = byCode[code]
    }
}

@Serializable
enum class LatencyProfile {
    MUSIC,
    VIDEO
}

@Serializable
enum class AudioCodecMode {
    OPUS_20MS,
    PCM_10MS,
    PCM_20MS
}

@Serializable
enum class EqPreset {
    ORIGINAL,
    CLEAR_SPEECH,
    WARM_BASS,
    NIGHT_EQ
}

@Serializable
enum class MediaKind {
    MUSIC,
    VIDEO,
    PODCAST
}

@Serializable
enum class ArbitrationState {
    ACTIVE,
    STANDBY_BUSY,
    HANDOVER_OK
}

@Serializable
enum class RemoteAction {
    PLAY,
    PAUSE,
    TOGGLE,
    NEXT,
    PREVIOUS,
    SEEK_TO
}

@Serializable
enum class ProfileOrigin {
    SENDER,
    RECEIVER
}

@Serializable
enum class SessionControlAction {
    BYE,
    TAKEOVER_REQUEST,
    TAKEOVER_GRANTED,
    TAKEOVER_DENIED,
    PREEMPTED_BY_OTHER,
    PREEMPT_TIMEOUT
}

@Serializable
enum class LyricsStatus {
    EMPTY,
    LOADING,
    SYNCED,
    PLAIN,
    NOT_FOUND,
    ERROR
}

@Serializable
enum class TvVolumeMode {
    STREAM_GAIN,
    SYSTEM
}

object AudioFrameFlags {
    const val SILENCE_DTX: Int = 0x01
    const val VIDEO_LOW_LATENCY: Int = 0x02
    const val DISCONTINUITY: Int = 0x04
    const val RAW_PCM_10MS: Int = 0x08
    const val RAW_PCM_20MS: Int = 0x10
}

object AudioQualityPolicy {
    const val LOSSLESS_PCM_BITRATE_KBPS: Int = 1536
    const val BT_LOSSLESS_FALLBACK_OPUS_KBPS: Int = 256
    val SUPPORTED_BITRATES_KBPS: List<Int> = listOf(128, 192, 256, LOSSLESS_PCM_BITRATE_KBPS)

    fun normalizeBitrateSelection(bitrateKbps: Int): Int = when (bitrateKbps) {
        128, 192, 256, LOSSLESS_PCM_BITRATE_KBPS -> bitrateKbps
        else -> 192
    }

    fun isLosslessSelected(bitrateKbps: Int): Boolean =
        bitrateKbps == LOSSLESS_PCM_BITRATE_KBPS

    fun resolveCodec(
        isLan: Boolean,
        profile: LatencyProfile,
        requestedBitrateKbps: Int
    ): AudioCodecMode = when {
        isLan && profile == LatencyProfile.VIDEO -> AudioCodecMode.PCM_10MS
        isLan && profile == LatencyProfile.MUSIC && requestedBitrateKbps == LOSSLESS_PCM_BITRATE_KBPS ->
            AudioCodecMode.PCM_20MS
        else -> AudioCodecMode.OPUS_20MS
    }

    fun effectiveBitrateKbps(
        codec: AudioCodecMode,
        requestedBitrateKbps: Int
    ): Int = when (codec) {
        AudioCodecMode.PCM_10MS, AudioCodecMode.PCM_20MS -> LOSSLESS_PCM_BITRATE_KBPS
        AudioCodecMode.OPUS_20MS ->
            if (requestedBitrateKbps == LOSSLESS_PCM_BITRATE_KBPS) BT_LOSSLESS_FALLBACK_OPUS_KBPS
            else requestedBitrateKbps.coerceIn(64, 320)
    }

    fun formatCodecLabel(codec: AudioCodecMode): String = when (codec) {
        AudioCodecMode.PCM_10MS -> "PCM 10ms"
        AudioCodecMode.PCM_20MS -> "PCM 20ms"
        AudioCodecMode.OPUS_20MS -> "Opus 20ms"
    }
}

class ProtocolException(message: String, cause: Throwable? = null) : IOException(message, cause)
