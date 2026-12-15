package com.ilya.tvstream.receiver.service

import com.ilya.tvstream.shared.protocol.CustomEqSpec
import com.ilya.tvstream.shared.protocol.EqPreset
import com.ilya.tvstream.shared.protocol.LatencyProfile
import com.ilya.tvstream.shared.protocol.LyricsPayload
import com.ilya.tvstream.shared.protocol.MediaKind
import com.ilya.tvstream.shared.protocol.NowPlayingPayload
import com.ilya.tvstream.shared.protocol.SourcePlatform
import kotlinx.serialization.Serializable

@Serializable
data class HistoryEntry(
    val title: String,
    val artist: String,
    val appLabel: String,
    val mediaKind: MediaKind,
    val recordedAtMs: Long,
    val artworkHash: String? = null
)

enum class TvPromptKind {
    TAKEOVER,
    TRUST_NEW_LAN_DEVICE
}

enum class LyricsFontSize {
    COMPACT,
    NORMAL,
    LARGE
}

data class TakeoverPromptUi(
    val pendingDeviceName: String,
    val remainingSec: Int,
    val kind: TvPromptKind = TvPromptKind.TAKEOVER
)

data class TvDiagnosticsUi(
    val transportName: String = "",
    val codecName: String = "Opus 20ms",
    val bitrateKbps: Int = 192,
    val jitterBufferMs: Int = 0,
    val targetBufferMs: Int = 160,
    val lateDrops: Long = 0L,
    val concealedFrames: Long = 0L,
    val underruns: Long = 0L,
    val driftAdjustments: Long = 0L,
    val rttMs: Long = 0L,
    val audioTrackLatencyMs: Int = 0,
    val opusDecoderStatus: String = ""
)

data class TvReceiverUiState(
    val isConnected: Boolean = false,
    val connectedDeviceName: String? = null,
    val connectedSourcePlatform: String = SourcePlatform.ANDROID,
    val btAdapterName: String = "Android TV",
    val lanIpAddress: String? = null,
    val lanPort: Int = 47820,
    val pairedPhones: List<String> = emptyList(),
    val nowPlaying: NowPlayingPayload? = null,
    val artworkBytes: ByteArray? = null,
    val spectrumBars: List<Float> = List(12) { 0f },
    val latencyProfile: LatencyProfile = LatencyProfile.MUSIC,
    val bitrateKbps: Int = 192,
    val eqPreset: EqPreset = EqPreset.ORIGINAL,
    val customEqEnabled: Boolean = false,
    val customEqBandsDb: List<Float> = CustomEqSpec.ZERO_BANDS_DB,
    val nightModeDrcEnabled: Boolean = false,
    val loudnessEnabled: Boolean = false,
    val videoSyncOffsetMs: Int = 0,
    val monoEnabled: Boolean = false,
    val balance: Float = 0f,
    val autoLevelerEnabled: Boolean = false,
    val pureOledBackground: Boolean = false,
    val toslinkKeepAliveEnabled: Boolean = true,
    val sleepTimerMinutes: Int? = null,
    val sleepRemainingSec: Int = 0,
    val autoAmbientEnabled: Boolean = true,
    val isAmbientClock: Boolean = false,
    val keepScreenOn: Boolean = true,
    val volumeMode: com.ilya.tvstream.shared.protocol.TvVolumeMode = com.ilya.tvstream.shared.protocol.TvVolumeMode.STREAM_GAIN,
    val volumePercent: Int = 100,
    val volumeMuted: Boolean = false,
    val systemVolumeFixed: Boolean = false,
    val history: List<HistoryEntry> = emptyList(),
    val lyrics: LyricsPayload? = null,
    val lyricsOffsetMs: Long = 0L,
    val lyricsFontSize: LyricsFontSize = LyricsFontSize.NORMAL,
    val trustedPhoneCount: Int = 0,
    val takeoverPrompt: TakeoverPromptUi? = null,
    val diagnostics: TvDiagnosticsUi = TvDiagnosticsUi(),
    val hasBluetoothConnectPermission: Boolean = true,
    val hasBluetoothAdvertisePermission: Boolean = true,
    val hasPostNotificationsPermission: Boolean = true,
    val canInstallUpdatesPermission: Boolean = true
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TvReceiverUiState) return false
        return isConnected == other.isConnected &&
            connectedDeviceName == other.connectedDeviceName &&
            connectedSourcePlatform == other.connectedSourcePlatform &&
            btAdapterName == other.btAdapterName &&
            lanIpAddress == other.lanIpAddress &&
            lanPort == other.lanPort &&
            pairedPhones == other.pairedPhones &&
            nowPlaying == other.nowPlaying &&
            ((artworkBytes == null && other.artworkBytes == null) ||
                (artworkBytes != null && other.artworkBytes != null && artworkBytes.contentEquals(other.artworkBytes))) &&
            spectrumBars == other.spectrumBars &&
            latencyProfile == other.latencyProfile &&
            bitrateKbps == other.bitrateKbps &&
            eqPreset == other.eqPreset &&
            customEqEnabled == other.customEqEnabled &&
            customEqBandsDb == other.customEqBandsDb &&
            nightModeDrcEnabled == other.nightModeDrcEnabled &&
            loudnessEnabled == other.loudnessEnabled &&
            videoSyncOffsetMs == other.videoSyncOffsetMs &&
            monoEnabled == other.monoEnabled &&
            balance == other.balance &&
            autoLevelerEnabled == other.autoLevelerEnabled &&
            pureOledBackground == other.pureOledBackground &&
            toslinkKeepAliveEnabled == other.toslinkKeepAliveEnabled &&
            sleepTimerMinutes == other.sleepTimerMinutes &&
            sleepRemainingSec == other.sleepRemainingSec &&
            autoAmbientEnabled == other.autoAmbientEnabled &&
            isAmbientClock == other.isAmbientClock &&
            keepScreenOn == other.keepScreenOn &&
            volumeMode == other.volumeMode &&
            volumePercent == other.volumePercent &&
            volumeMuted == other.volumeMuted &&
            systemVolumeFixed == other.systemVolumeFixed &&
            history == other.history &&
            lyrics == other.lyrics &&
            lyricsOffsetMs == other.lyricsOffsetMs &&
            lyricsFontSize == other.lyricsFontSize &&
            trustedPhoneCount == other.trustedPhoneCount &&
            takeoverPrompt == other.takeoverPrompt &&
            diagnostics == other.diagnostics &&
            hasBluetoothConnectPermission == other.hasBluetoothConnectPermission &&
            hasBluetoothAdvertisePermission == other.hasBluetoothAdvertisePermission &&
            hasPostNotificationsPermission == other.hasPostNotificationsPermission &&
            canInstallUpdatesPermission == other.canInstallUpdatesPermission
    }

    override fun hashCode(): Int {
        var result = isConnected.hashCode()
        result = 31 * result + (connectedDeviceName?.hashCode() ?: 0)
        result = 31 * result + connectedSourcePlatform.hashCode()
        result = 31 * result + btAdapterName.hashCode()
        result = 31 * result + (lanIpAddress?.hashCode() ?: 0)
        result = 31 * result + lanPort
        result = 31 * result + pairedPhones.hashCode()
        result = 31 * result + (nowPlaying?.hashCode() ?: 0)
        result = 31 * result + (artworkBytes?.contentHashCode() ?: 0)
        result = 31 * result + spectrumBars.hashCode()
        result = 31 * result + latencyProfile.hashCode()
        result = 31 * result + bitrateKbps
        result = 31 * result + eqPreset.hashCode()
        result = 31 * result + customEqEnabled.hashCode()
        result = 31 * result + customEqBandsDb.hashCode()
        result = 31 * result + nightModeDrcEnabled.hashCode()
        result = 31 * result + loudnessEnabled.hashCode()
        result = 31 * result + videoSyncOffsetMs
        result = 31 * result + monoEnabled.hashCode()
        result = 31 * result + balance.hashCode()
        result = 31 * result + autoLevelerEnabled.hashCode()
        result = 31 * result + pureOledBackground.hashCode()
        result = 31 * result + toslinkKeepAliveEnabled.hashCode()
        result = 31 * result + (sleepTimerMinutes ?: 0)
        result = 31 * result + sleepRemainingSec
        result = 31 * result + autoAmbientEnabled.hashCode()
        result = 31 * result + isAmbientClock.hashCode()
        result = 31 * result + keepScreenOn.hashCode()
        result = 31 * result + volumeMode.hashCode()
        result = 31 * result + volumePercent
        result = 31 * result + volumeMuted.hashCode()
        result = 31 * result + systemVolumeFixed.hashCode()
        result = 31 * result + history.hashCode()
        result = 31 * result + (lyrics?.hashCode() ?: 0)
        result = 31 * result + lyricsOffsetMs.hashCode()
        result = 31 * result + lyricsFontSize.hashCode()
        result = 31 * result + trustedPhoneCount
        result = 31 * result + (takeoverPrompt?.hashCode() ?: 0)
        result = 31 * result + diagnostics.hashCode()
        result = 31 * result + hasBluetoothConnectPermission.hashCode()
        result = 31 * result + hasBluetoothAdvertisePermission.hashCode()
        result = 31 * result + hasPostNotificationsPermission.hashCode()
        result = 31 * result + canInstallUpdatesPermission.hashCode()
        return result
    }
}
