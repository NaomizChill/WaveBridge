package com.ilya.tvstream.sender.service

import com.ilya.tvstream.sender.capture.AudioAppFilterMode
import com.ilya.tvstream.sender.shizuku.ShizukuPermissionGrantReport
import com.ilya.tvstream.shared.protocol.CustomEqSpec
import com.ilya.tvstream.shared.protocol.EqPreset
import com.ilya.tvstream.shared.protocol.LatencyProfile
import com.ilya.tvstream.shared.protocol.LyricsPayload
import com.ilya.tvstream.shared.protocol.NowPlayingPayload

enum class CaptureModePreference {
    MEDIA_PROJECTION,
    SHIZUKU_SILENT
}

enum class TransportPreference {
    AUTO_LAN_FIRST,
    BLUETOOTH_ONLY,
    LAN_ONLY
}

data class PairedTvTarget(
    val name: String,
    val btAddress: String?,
    val lastLanIp: String?,
    val lanPort: Int = 47820
)

data class PhoneDiagnosticsUi(
    val transportName: String = "",
    val codecName: String = "-",
    val bitrateKbps: Int = 192,
    val receiverBufferMs: Int = 0,
    val lateDrops: Long = 0L,
    val rttMs: Long = 0L,
    val audioTrackLatencyMs: Int = 0,
    val shizukuStatus: String = "",
    val captureActiveLabel: String = "",
    val lastError: String? = null
)

data class PhoneSenderUiState(
    val isStreaming: Boolean = false,
    val isReconnecting: Boolean = false,
    val statusBanner: String = "",
    val connectedReceiverName: String? = null,
    val targets: List<PairedTvTarget> = emptyList(),
    val selectedTargetIndex: Int = 0,
    val manualLanIp: String = "",
    val manualLanPort: Int = 47820,
    val captureModePreference: CaptureModePreference = CaptureModePreference.MEDIA_PROJECTION,
    val shizukuInstalled: Boolean = false,
    val shizukuRunning: Boolean = false,
    val shizukuPermissionGranted: Boolean = false,
    val transportPreference: TransportPreference = TransportPreference.AUTO_LAN_FIRST,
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
    val tvAmbientClockActive: Boolean = false,
    val tvSleepTimerMinutes: Int = 0,
    val tvSleepRemainingSec: Int = 0,
    val pauseOnCallEnabled: Boolean = true,
    val autoDndEnabled: Boolean = false,
    val nowPlaying: NowPlayingPayload? = null,
    val artworkBytes: ByteArray? = null,
    val lyrics: LyricsPayload? = null,
    val lyricsAutoFetchEnabled: Boolean = true,
    val lyricsOffsetMs: Long = 0L,
    val volumeMode: com.ilya.tvstream.shared.protocol.TvVolumeMode = com.ilya.tvstream.shared.protocol.TvVolumeMode.STREAM_GAIN,
    val volumePercent: Int = 100,
    val volumeMuted: Boolean = false,
    val systemVolumeFixed: Boolean = false,
    val bgVolumeKeysEnabled: Boolean = false,
    val hasRecordAudio: Boolean = false,
    val hasBluetoothConnect: Boolean = false,
    val hasPostNotifications: Boolean = false,
    val hasNotificationListenerAccess: Boolean = false,
    val hasBatteryExemption: Boolean = false,
    val hasDndPolicyAccess: Boolean = false,
    val hasAccessibilityVolumeAccess: Boolean = false,
    val shizukuMmapSilenceHint: Boolean = false,
    val isReacquiringShizukuAudio: Boolean = false,
    val shizukuPermReport: ShizukuPermissionGrantReport? = null,
    val isGrantingShizukuPermissions: Boolean = false,
    val audioAppFilterMode: AudioAppFilterMode = AudioAppFilterMode.ALL_MEDIA,
    val audioAppFilterPackages: Set<String> = emptySet(),
    val diagnostics: PhoneDiagnosticsUi = PhoneDiagnosticsUi()
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PhoneSenderUiState) return false
        return isStreaming == other.isStreaming &&
            isReconnecting == other.isReconnecting &&
            statusBanner == other.statusBanner &&
            connectedReceiverName == other.connectedReceiverName &&
            targets == other.targets &&
            selectedTargetIndex == other.selectedTargetIndex &&
            manualLanIp == other.manualLanIp &&
            manualLanPort == other.manualLanPort &&
            captureModePreference == other.captureModePreference &&
            shizukuInstalled == other.shizukuInstalled &&
            shizukuRunning == other.shizukuRunning &&
            shizukuPermissionGranted == other.shizukuPermissionGranted &&
            transportPreference == other.transportPreference &&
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
            tvAmbientClockActive == other.tvAmbientClockActive &&
            tvSleepTimerMinutes == other.tvSleepTimerMinutes &&
            tvSleepRemainingSec == other.tvSleepRemainingSec &&
            pauseOnCallEnabled == other.pauseOnCallEnabled &&
            autoDndEnabled == other.autoDndEnabled &&
            nowPlaying == other.nowPlaying &&
            ((artworkBytes == null && other.artworkBytes == null) ||
                (artworkBytes != null && other.artworkBytes != null && artworkBytes.contentEquals(other.artworkBytes))) &&
            lyrics == other.lyrics &&
            lyricsAutoFetchEnabled == other.lyricsAutoFetchEnabled &&
            lyricsOffsetMs == other.lyricsOffsetMs &&
            volumeMode == other.volumeMode &&
            volumePercent == other.volumePercent &&
            volumeMuted == other.volumeMuted &&
            systemVolumeFixed == other.systemVolumeFixed &&
            bgVolumeKeysEnabled == other.bgVolumeKeysEnabled &&
            hasRecordAudio == other.hasRecordAudio &&
            hasBluetoothConnect == other.hasBluetoothConnect &&
            hasPostNotifications == other.hasPostNotifications &&
            hasNotificationListenerAccess == other.hasNotificationListenerAccess &&
            hasBatteryExemption == other.hasBatteryExemption &&
            hasDndPolicyAccess == other.hasDndPolicyAccess &&
            hasAccessibilityVolumeAccess == other.hasAccessibilityVolumeAccess &&
            shizukuMmapSilenceHint == other.shizukuMmapSilenceHint &&
            isReacquiringShizukuAudio == other.isReacquiringShizukuAudio &&
            shizukuPermReport == other.shizukuPermReport &&
            isGrantingShizukuPermissions == other.isGrantingShizukuPermissions &&
            audioAppFilterMode == other.audioAppFilterMode &&
            audioAppFilterPackages == other.audioAppFilterPackages &&
            diagnostics == other.diagnostics
    }

    override fun hashCode(): Int {
        var result = isStreaming.hashCode()
        result = 31 * result + isReconnecting.hashCode()
        result = 31 * result + statusBanner.hashCode()
        result = 31 * result + (connectedReceiverName?.hashCode() ?: 0)
        result = 31 * result + targets.hashCode()
        result = 31 * result + selectedTargetIndex
        result = 31 * result + manualLanIp.hashCode()
        result = 31 * result + manualLanPort
        result = 31 * result + captureModePreference.hashCode()
        result = 31 * result + shizukuInstalled.hashCode()
        result = 31 * result + shizukuRunning.hashCode()
        result = 31 * result + shizukuPermissionGranted.hashCode()
        result = 31 * result + transportPreference.hashCode()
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
        result = 31 * result + tvAmbientClockActive.hashCode()
        result = 31 * result + tvSleepTimerMinutes
        result = 31 * result + tvSleepRemainingSec
        result = 31 * result + pauseOnCallEnabled.hashCode()
        result = 31 * result + autoDndEnabled.hashCode()
        result = 31 * result + (nowPlaying?.hashCode() ?: 0)
        result = 31 * result + (artworkBytes?.contentHashCode() ?: 0)
        result = 31 * result + (lyrics?.hashCode() ?: 0)
        result = 31 * result + lyricsAutoFetchEnabled.hashCode()
        result = 31 * result + lyricsOffsetMs.hashCode()
        result = 31 * result + volumeMode.hashCode()
        result = 31 * result + volumePercent
        result = 31 * result + volumeMuted.hashCode()
        result = 31 * result + systemVolumeFixed.hashCode()
        result = 31 * result + bgVolumeKeysEnabled.hashCode()
        result = 31 * result + hasRecordAudio.hashCode()
        result = 31 * result + hasBluetoothConnect.hashCode()
        result = 31 * result + hasPostNotifications.hashCode()
        result = 31 * result + hasNotificationListenerAccess.hashCode()
        result = 31 * result + hasBatteryExemption.hashCode()
        result = 31 * result + hasDndPolicyAccess.hashCode()
        result = 31 * result + hasAccessibilityVolumeAccess.hashCode()
        result = 31 * result + shizukuMmapSilenceHint.hashCode()
        result = 31 * result + isReacquiringShizukuAudio.hashCode()
        result = 31 * result + (shizukuPermReport?.hashCode() ?: 0)
        result = 31 * result + isGrantingShizukuPermissions.hashCode()
        result = 31 * result + audioAppFilterMode.hashCode()
        result = 31 * result + audioAppFilterPackages.hashCode()
        result = 31 * result + diagnostics.hashCode()
        return result
    }
}
