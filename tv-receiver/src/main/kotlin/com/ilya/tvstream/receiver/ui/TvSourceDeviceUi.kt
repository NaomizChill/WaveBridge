package com.ilya.tvstream.receiver.ui

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.LaptopMac
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.vector.ImageVector
import com.ilya.tvstream.receiver.R
import com.ilya.tvstream.shared.protocol.SourcePlatform
import com.ilya.tvstream.shared.protocol.SourcePlatformKind

@Immutable
data class SourceDevicePresentation(
    val kind: SourcePlatformKind,
    val icon: ImageVector,
    @get:StringRes val fallbackDeviceNameRes: Int,
    @get:StringRes val streamTitleFallbackRes: Int,
    @get:StringRes val ambientTitleFallbackRes: Int,
    @get:StringRes val mediaTitleFallbackRes: Int,
    @get:StringRes val returnAudioCdRes: Int,
    @get:StringRes val drawerReturnAudioRes: Int,
    @get:StringRes val returnedToSourceReasonRes: Int,
    @get:StringRes val lyricsEmptyHintRes: Int
)

object TvSourceDeviceUi {
    private val androidPresentation = SourceDevicePresentation(
        kind = SourcePlatformKind.ANDROID,
        icon = Icons.Rounded.PhoneAndroid,
        fallbackDeviceNameRes = R.string.tv_phone_fallback_name,
        streamTitleFallbackRes = R.string.tv_stream_title_fallback,
        ambientTitleFallbackRes = R.string.tv_ambient_title_fallback,
        mediaTitleFallbackRes = R.string.tv_media_title_fallback,
        returnAudioCdRes = R.string.tv_cd_return_to_phone,
        drawerReturnAudioRes = R.string.tv_drawer_return_audio,
        returnedToSourceReasonRes = R.string.tv_ctrl_returned_to_phone,
        lyricsEmptyHintRes = R.string.tv_lyrics_empty_hint
    )

    private val windowsPresentation = SourceDevicePresentation(
        kind = SourcePlatformKind.WINDOWS,
        icon = Icons.Rounded.DesktopWindows,
        fallbackDeviceNameRes = R.string.tv_windows_fallback_name,
        streamTitleFallbackRes = R.string.tv_stream_title_fallback_windows,
        ambientTitleFallbackRes = R.string.tv_ambient_title_fallback_windows,
        mediaTitleFallbackRes = R.string.tv_media_title_fallback_windows,
        returnAudioCdRes = R.string.tv_cd_return_to_windows,
        drawerReturnAudioRes = R.string.tv_drawer_return_audio_windows,
        returnedToSourceReasonRes = R.string.tv_ctrl_returned_to_windows,
        lyricsEmptyHintRes = R.string.tv_lyrics_empty_hint_windows
    )

    private val steamOsPresentation = SourceDevicePresentation(
        kind = SourcePlatformKind.STEAMOS,
        icon = Icons.Rounded.SportsEsports,
        fallbackDeviceNameRes = R.string.tv_steamos_fallback_name,
        streamTitleFallbackRes = R.string.tv_stream_title_fallback_steamos,
        ambientTitleFallbackRes = R.string.tv_ambient_title_fallback_steamos,
        mediaTitleFallbackRes = R.string.tv_media_title_fallback_steamos,
        returnAudioCdRes = R.string.tv_cd_return_to_steamos,
        drawerReturnAudioRes = R.string.tv_drawer_return_audio_steamos,
        returnedToSourceReasonRes = R.string.tv_ctrl_returned_to_steamos,
        lyricsEmptyHintRes = R.string.tv_lyrics_empty_hint_steamos
    )

    private val linuxPresentation = SourceDevicePresentation(
        kind = SourcePlatformKind.LINUX,
        icon = Icons.Rounded.Computer,
        fallbackDeviceNameRes = R.string.tv_linux_fallback_name,
        streamTitleFallbackRes = R.string.tv_stream_title_fallback_linux,
        ambientTitleFallbackRes = R.string.tv_ambient_title_fallback_linux,
        mediaTitleFallbackRes = R.string.tv_media_title_fallback_linux,
        returnAudioCdRes = R.string.tv_cd_return_to_linux,
        drawerReturnAudioRes = R.string.tv_drawer_return_audio_linux,
        returnedToSourceReasonRes = R.string.tv_ctrl_returned_to_linux,
        lyricsEmptyHintRes = R.string.tv_lyrics_empty_hint_linux
    )

    private val macOsPresentation = SourceDevicePresentation(
        kind = SourcePlatformKind.MACOS,
        icon = Icons.Rounded.LaptopMac,
        fallbackDeviceNameRes = R.string.tv_macos_fallback_name,
        streamTitleFallbackRes = R.string.tv_stream_title_fallback_macos,
        ambientTitleFallbackRes = R.string.tv_ambient_title_fallback_macos,
        mediaTitleFallbackRes = R.string.tv_media_title_fallback_macos,
        returnAudioCdRes = R.string.tv_cd_return_to_macos,
        drawerReturnAudioRes = R.string.tv_drawer_return_audio_macos,
        returnedToSourceReasonRes = R.string.tv_ctrl_returned_to_macos,
        lyricsEmptyHintRes = R.string.tv_lyrics_empty_hint_macos
    )

    private val unknownDevicePresentation = SourceDevicePresentation(
        kind = SourcePlatformKind.UNKNOWN,
        icon = Icons.Rounded.Devices,
        fallbackDeviceNameRes = R.string.tv_device_fallback_name,
        streamTitleFallbackRes = R.string.tv_stream_title_fallback_device,
        ambientTitleFallbackRes = R.string.tv_ambient_title_fallback_device,
        mediaTitleFallbackRes = R.string.tv_media_title_fallback_device,
        returnAudioCdRes = R.string.tv_cd_return_to_device,
        drawerReturnAudioRes = R.string.tv_drawer_return_audio_device,
        returnedToSourceReasonRes = R.string.tv_ctrl_returned_to_device,
        lyricsEmptyHintRes = R.string.tv_lyrics_empty_hint_device
    )

    fun resolve(sourcePlatform: String?): SourceDevicePresentation =
        when (SourcePlatform.resolveKind(sourcePlatform)) {
            SourcePlatformKind.ANDROID -> androidPresentation
            SourcePlatformKind.WINDOWS -> windowsPresentation
            SourcePlatformKind.STEAMOS -> steamOsPresentation
            SourcePlatformKind.LINUX -> linuxPresentation
            SourcePlatformKind.MACOS -> macOsPresentation
            SourcePlatformKind.UNKNOWN -> unknownDevicePresentation
        }
}
