package com.ilya.tvstream.sender.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.widget.Toast
import androidx.core.net.toUri
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Velocity
import java.util.Locale
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.AddToHomeScreen
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Analytics
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ilya.tvstream.sender.R
import com.ilya.tvstream.sender.capture.AudioAppFilterMode
import com.ilya.tvstream.sender.capture.SelectableAudioApp
import com.ilya.tvstream.sender.lyrics.LrclibSearchCandidate
import com.ilya.tvstream.sender.lyrics.LrclibSearchResult
import com.ilya.tvstream.sender.ota.PhoneOtaUiState
import com.ilya.tvstream.sender.service.CaptureModePreference
import com.ilya.tvstream.sender.service.PairedTvTarget
import com.ilya.tvstream.sender.service.PhoneDiagnosticsUi
import com.ilya.tvstream.sender.service.PhoneSenderUiState
import com.ilya.tvstream.sender.service.TransportPreference
import com.ilya.tvstream.shared.lyrics.LrcParser
import com.ilya.tvstream.shared.protocol.AudioQualityPolicy
import com.ilya.tvstream.shared.protocol.CustomEqSpec
import com.ilya.tvstream.shared.protocol.EqPreset
import com.ilya.tvstream.shared.protocol.LatencyProfile
import com.ilya.tvstream.shared.protocol.LyricsPayload
import com.ilya.tvstream.shared.protocol.LyricsStatus
import com.ilya.tvstream.shared.protocol.MediaKind
import com.ilya.tvstream.shared.protocol.NowPlayingPayload
import com.ilya.tvstream.shared.protocol.StereoBalancePolicy
import com.ilya.tvstream.shared.protocol.TvVolumeMode
import com.ilya.tvstream.shared.protocol.VideoSyncPolicy
import com.ilya.tvstream.shared.ui.WaveProgressMath
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SenderHomeScreen(
    state: PhoneSenderUiState,
    onStartStreaming: () -> Unit,
    onReturnToPhone: () -> Unit,
    onToggleMediaPlayback: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSelectTarget: (Int) -> Unit,
    onManualLanChanged: (String) -> Unit,
    onCaptureModeChanged: (CaptureModePreference) -> Unit,
    onRequestShizukuPermission: () -> Unit,
    onReacquireShizukuAudio: () -> Unit = {},
    onTransportPrefChanged: (TransportPreference) -> Unit,
    onLatencyProfileChanged: (LatencyProfile) -> Unit,
    onBitrateChanged: (Int) -> Unit,
    onSelectEqPreset: (EqPreset) -> Unit,
    onNightDrcChanged: (Boolean) -> Unit,
    onLoudnessChanged: (Boolean) -> Unit,
    onPauseOnCallChanged: (Boolean) -> Unit,
    onAutoDndChanged: (Boolean) -> Unit = {},
    onOpenDndPolicySettings: () -> Unit = {},
    onLyricsAutoFetchChanged: (Boolean) -> Unit = {},
    onRetryLyricsLookup: () -> Unit = {},
    onAdjustLyricsOffsetMs: (Long) -> Unit = {},
    onResetLyricsOffsetMs: () -> Unit = {},
    onVolumeModeChanged: (TvVolumeMode) -> Unit = {},
    onVolumePercentChanged: (Int) -> Unit = {},
    onVolumeMuteToggled: () -> Unit = {},
    onBgVolumeKeysChanged: (Boolean) -> Unit = {},
    onOpenAccessibilitySettings: () -> Unit = {},
    onOpenPermissionsSheet: () -> Unit,
    onOpenDiagnosticsSheet: () -> Unit,
    onSeekTo: (Long) -> Unit = {},
    realtimeClockMs: () -> Long = { SystemClock.elapsedRealtime() },
    onSelectCustomEq: () -> Unit = {},
    onCustomEqBandChanged: (Int, Float) -> Unit = { _, _ -> },
    onResetCustomEq: () -> Unit = {},
    onVideoSyncOffsetChanged: (Int) -> Unit = {},
    onSetTvSleepTimer: (Int) -> Unit = {},
    onToggleTvAmbientClock: () -> Unit = {},
    onResetTvPairing: () -> Unit = {},
    onSearchLyricsCandidates: (suspend (String?) -> LrclibSearchResult)? = null,
    onSelectLyricsCandidate: (String, LrclibSearchCandidate) -> Unit = { _, _ -> },
    otaState: PhoneOtaUiState = PhoneOtaUiState(),
    onCheckUpdates: () -> Unit = {},
    onDownloadAndInstallUpdate: () -> Unit = {},
    onCancelUpdateDownload: () -> Unit = {},
    onToggleOtaAutoCheck: (Boolean) -> Unit = {},
    onToggleOtaBeta: (Boolean) -> Unit = {},
    onOpenOtaUnknownSources: () -> Unit = {},
    onOpenOtaReleases: () -> Unit = {},
    onDismissOtaBanner: () -> Unit = {},
    onGrantAllViaShizuku: () -> Unit = {},
    onDismissShizukuPermReport: () -> Unit = {},
    onLoadSelectableAudioApps: () -> List<SelectableAudioApp> = { emptyList() },
    onSetAudioAppFilter: (AudioAppFilterMode, Set<String>) -> Unit = { _, _ -> },
    onMonoChanged: (Boolean) -> Unit = {},
    onBalanceChanged: (Float, Boolean) -> Unit = { _, _ -> },
    onAutoLevelerChanged: (Boolean) -> Unit = {},
    onOpenQrScanner: () -> Unit = {},
    onPinTvShortcut: (PairedTvTarget) -> Unit = {}
) {
    val context = LocalContext.current
    val readinessKey = SenderUiFormatter.readinessKey(state)
    val readiness = remember(readinessKey, context) { SenderUiFormatter.evaluateReadiness(readinessKey, context) }
    val scroll = rememberScrollState()
    var showSupportDialog by rememberSaveable { mutableStateOf(false) }
    var showResetPairingDialog by rememberSaveable { mutableStateOf(false) }
    var showOtaDialog by rememberSaveable { mutableStateOf(false) }
    var showAppFilterDialog by rememberSaveable { mutableStateOf(false) }
    var lyricsPickerTrackKey by rememberSaveable { mutableStateOf<String?>(null) }

    val topBarBlock: @Composable () -> Unit = {
        // Top App Bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.ExtraBold,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = if (state.isStreaming && !state.connectedReceiverName.isNullOrBlank()) {
                        stringResource(R.string.phone_subtitle_connected, state.connectedReceiverName)
                    } else {
                        stringResource(R.string.phone_subtitle_ready)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                IconButton(onClick = onOpenDiagnosticsSheet) {
                    Icon(Icons.Rounded.Analytics, contentDescription = stringResource(R.string.phone_chip_diagnostics))
                }
                Box {
                    IconButton(onClick = onOpenPermissionsSheet) {
                        Icon(Icons.Rounded.Checklist, contentDescription = stringResource(R.string.phone_chip_permissions, 0))
                    }
                    if (!readiness.isReadyToStream || readiness.recommendedSteps.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(8.dp)
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(
                                    if (!readiness.isReadyToStream) MaterialTheme.colorScheme.error
                                    else Color(0xFFF59E0B)
                                )
                        )
                    }
                }
            }
        }
    }

    val otaBannerBlock: @Composable () -> Unit = {
        val availableRelease = otaState.availableRelease
        if (availableRelease != null && !otaState.bannerDismissed) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("phone_ota_banner")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SystemUpdate,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = stringResource(R.string.phone_ota_banner_title, availableRelease.tagName),
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    TextButton(onClick = { showOtaDialog = true }) {
                        Text(stringResource(R.string.phone_ota_banner_action), fontWeight = FontWeight.Bold)
                    }
                    IconButton(
                        onClick = onDismissOtaBanner,
                        modifier = Modifier
                            .size(28.dp)
                            .testTag("phone_ota_banner_dismiss")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.phone_action_close),
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }

    val heroCardBlock: @Composable () -> Unit = {
        // Hero Connection Card
        val heroContainer = if (state.isStreaming) {
            Color(0xFF172723)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        }
        val heroBorder = if (state.isStreaming) {
            Color(0xFF6FB3A0).copy(alpha = 0.45f)
        } else {
            MaterialTheme.colorScheme.outlineVariant
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(heroContainer)
                .border(1.dp, heroBorder, RoundedCornerShape(24.dp))
                .padding(20.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val badgeText = when {
                        state.isReconnecting -> stringResource(R.string.phone_badge_reconnecting)
                        state.isStreaming -> stringResource(
                            R.string.phone_badge_live_transport,
                            phoneTransportDisplayLabel(state.diagnostics.transportName)
                        )
                        else -> stringResource(R.string.phone_badge_ready)
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (state.isStreaming) Color(0xFF6FB3A0) else MaterialTheme.colorScheme.primaryContainer)
                            .padding(horizontal = 12.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = badgeText,
                            color = if (state.isStreaming) Color(0xFF0A1C17) else MaterialTheme.colorScheme.onPrimaryContainer,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    if (state.isStreaming) {
                        val heroCodec = when {
                            state.diagnostics.codecName == "PCM 20ms" ||
                                state.diagnostics.codecName == "PCM 10ms" -> "PCM Lossless"
                            AudioQualityPolicy.isLosslessSelected(state.bitrateKbps) &&
                                state.diagnostics.transportName == "BT RFCOMM" ->
                                "Opus ${state.diagnostics.bitrateKbps}k (BT)"
                            else -> state.diagnostics.codecName
                        }
                        Text(
                            text = stringResource(R.string.phone_hero_codec_rtt, heroCodec, state.diagnostics.rttMs),
                            color = Color(0xFFBCE6DA),
                            fontSize = 12.sp,
                            style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                        )
                    }
                }

                val selectedTarget = state.targets.getOrNull(state.selectedTargetIndex)
                val heroTitle = when {
                    state.isStreaming && !state.connectedReceiverName.isNullOrBlank() -> state.connectedReceiverName
                    state.manualLanIp.isNotBlank() -> state.manualLanIp
                    else -> selectedTarget?.name ?: stringResource(R.string.phone_section_target_tv)
                }
                Text(
                    text = heroTitle,
                    color = if (state.isStreaming) Color(0xFFEDEFEA) else MaterialTheme.colorScheme.onSurface,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = state.statusBanner.ifBlank { stringResource(R.string.phone_status_ready) },
                    color = if (state.isStreaming) Color(0xFFBCE6DA) else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp
                )

                state.diagnostics.lastError?.let { err ->
                    Text(
                        text = err,
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                if (!state.isStreaming) {
                    if (state.targets.isNotEmpty()) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            itemsIndexed(
                                items = state.targets,
                                key = { idx, target -> target.btAddress ?: target.lastLanIp ?: "target_$idx" },
                                contentType = { _, _ -> "paired_tv_chip" }
                            ) { idx, target ->
                                FilterChip(
                                    selected = idx == state.selectedTargetIndex,
                                    onClick = { onSelectTarget(idx) },
                                    label = { Text(target.name) }
                                )
                            }
                        }
                    }

                    OutlinedTextField(
                        value = state.manualLanIp,
                        onValueChange = onManualLanChanged,
                        label = { Text(stringResource(R.string.phone_label_lan_ipv4)) },
                        placeholder = { Text(stringResource(R.string.phone_placeholder_lan_ipv4)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    val pinnableTarget = remember(selectedTarget, state.manualLanIp, state.manualLanPort) {
                        val manualParsed = com.ilya.tvstream.shared.protocol.WaveBridgeConnectUri.parseLanHostAndPort(
                            state.manualLanIp,
                            state.manualLanPort
                        )
                        when {
                            selectedTarget != null -> {
                                if (manualParsed != null) {
                                    selectedTarget.copy(lastLanIp = manualParsed.first, lanPort = manualParsed.second)
                                } else {
                                    selectedTarget
                                }
                            }
                            manualParsed != null -> {
                                PairedTvTarget(
                                    name = manualParsed.first,
                                    btAddress = null,
                                    lastLanIp = manualParsed.first,
                                    lanPort = manualParsed.second
                                )
                            }
                            else -> null
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onOpenQrScanner,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("phone_scan_qr_button")
                        ) {
                            Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.phone_action_scan_qr),
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (pinnableTarget != null) {
                            OutlinedButton(
                                onClick = { onPinTvShortcut(pinnableTarget) },
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("phone_pin_shortcut_button")
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.AddToHomeScreen, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.phone_action_pin_shortcut),
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    Button(
                        onClick = {
                            if (readiness.isReadyToStream) onStartStreaming() else onOpenPermissionsSheet()
                        },
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                    ) {
                        Icon(Icons.Rounded.Cast, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(
                                if (readiness.isReadyToStream) R.string.phone_action_start_stream
                                else R.string.phone_action_setup_permissions
                            ),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = onReturnToPhone,
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF28433C),
                                contentColor = Color(0xFFEDEFEA)
                            ),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.phone_action_return_phone), fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = onToggleMediaPlayback,
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFEDEFEA))
                        ) {
                            val isPlaying = state.nowPlaying?.isPlaying ?: true
                            Icon(
                                imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = null
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(stringResource(if (isPlaying) R.string.phone_action_pause else R.string.phone_action_play))
                        }
                    }
                }
            }
        }
    }

    val nowPlayingBlock: @Composable () -> Unit = {
        // Now Playing Mirror Card
        state.nowPlaying?.let { np ->
            val isLanTransport = state.diagnostics.transportName == "LAN TCP" ||
                state.transportPreference == TransportPreference.LAN_ONLY
            val effectiveJitterMs = when {
                state.diagnostics.receiverBufferMs > 0 -> state.diagnostics.receiverBufferMs
                state.latencyProfile == LatencyProfile.VIDEO -> {
                    VideoSyncPolicy.effectiveVideoTargetMs(
                        isLanTransport = isLanTransport,
                        offsetMs = state.videoSyncOffsetMs
                    )
                }
                else -> 160
            }
            val lyricsAudioDelayMs = if (state.isStreaming) {
                LrcParser.computeAudioOutputDelayMs(
                    jitterBufferMs = effectiveJitterMs,
                    audioTrackLatencyMs = state.diagnostics.audioTrackLatencyMs,
                    rttMs = state.diagnostics.rttMs
                )
            } else {
                0L
            }
            NowPlayingMirrorCard(
                nowPlaying = np,
                artworkBytes = state.artworkBytes,
                lyrics = state.lyrics,
                lyricsAutoFetchEnabled = state.lyricsAutoFetchEnabled,
                lyricsOffsetMs = state.lyricsOffsetMs,
                audioDelayMs = lyricsAudioDelayMs,
                onSkipPrevious = onSkipPrevious,
                onToggleMediaPlayback = onToggleMediaPlayback,
                onSkipNext = onSkipNext,
                onSeekTo = onSeekTo,
                onLyricsAutoFetchChanged = onLyricsAutoFetchChanged,
                onRetryLyricsLookup = onRetryLyricsLookup,
                onAdjustLyricsOffsetMs = onAdjustLyricsOffsetMs,
                onResetLyricsOffsetMs = onResetLyricsOffsetMs,
                onOpenLyricsPicker = if (onSearchLyricsCandidates != null) {
                    { lyricsPickerTrackKey = LrcParser.trackIdentityKey(np) }
                } else {
                    null
                },
                realtimeClockMs = realtimeClockMs
            )
        }
    }

    val tvControlsBlock: @Composable () -> Unit = {
        if (state.isStreaming) {
            SenderTvScreenAndSleepCard(
                tvAmbientClockActive = state.tvAmbientClockActive,
                tvSleepTimerMinutes = state.tvSleepTimerMinutes,
                tvSleepRemainingSec = state.tvSleepRemainingSec,
                onToggleTvAmbientClock = onToggleTvAmbientClock,
                onSetTvSleepTimer = onSetTvSleepTimer
            )
        }
    }

    val settingsAndFooterBlock: @Composable () -> Unit = {
        // Dual-Mode TV Output Volume Card
        SenderTvVolumeCard(
            state = state,
            onVolumeModeChanged = onVolumeModeChanged,
            onVolumePercentChanged = onVolumePercentChanged,
            onVolumeMuteToggled = onVolumeMuteToggled,
            onBgVolumeKeysChanged = onBgVolumeKeysChanged,
            onOpenAccessibilitySettings = onOpenAccessibilitySettings
        )

        // Capture Mode Card (MediaProjection vs Shizuku Silent Phone)
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.AutoMirrored.Rounded.VolumeOff, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text(stringResource(R.string.phone_shizuku_card_title), fontWeight = FontWeight.Bold)
                        }
                        Text(
                            text = if (state.shizukuRunning) {
                                if (state.shizukuPermissionGranted) stringResource(R.string.phone_shizuku_desc_granted)
                                else stringResource(R.string.phone_shizuku_desc_need_perm)
                            } else {
                                stringResource(R.string.phone_shizuku_desc_optional)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = state.captureModePreference == CaptureModePreference.SHIZUKU_SILENT,
                        onCheckedChange = { wantShizuku ->
                            onCaptureModeChanged(
                                if (wantShizuku) CaptureModePreference.SHIZUKU_SILENT
                                else CaptureModePreference.MEDIA_PROJECTION
                            )
                        }
                    )
                }
                if (state.captureModePreference == CaptureModePreference.SHIZUKU_SILENT && state.shizukuRunning && !state.shizukuPermissionGranted) {
                    OutlinedButton(onClick = onRequestShizukuPermission) {
                        Text(stringResource(R.string.phone_shizuku_grant_action))
                    }
                }
                val hasAnyGrantableMissing =
                    !state.hasRecordAudio ||
                        !state.hasBluetoothConnect ||
                        !state.hasPostNotifications ||
                        !state.hasNotificationListenerAccess ||
                        !state.hasBatteryExemption ||
                        !state.hasAccessibilityVolumeAccess
                if (state.shizukuRunning && state.shizukuPermissionGranted && hasAnyGrantableMissing) {
                    Button(
                        onClick = onGrantAllViaShizuku,
                        enabled = !state.isGrantingShizukuPermissions,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("phone_home_shizuku_grant_all")
                    ) {
                        Text(
                            text = stringResource(
                                if (state.isGrantingShizukuPermissions) {
                                    R.string.phone_shizuku_granting
                                } else {
                                    R.string.phone_shizuku_grant_all
                                }
                            ),
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                state.shizukuPermReport?.let { report ->
                    ShizukuGrantReportCard(
                        report = report,
                        onDismiss = onDismissShizukuPermReport
                    )
                }

                // Per-app audio capture filter selector
                val appFilterSummary = remember(
                    state.audioAppFilterMode,
                    state.audioAppFilterPackages,
                    context
                ) {
                    formatAudioAppFilterSummary(
                        context = context,
                        mode = state.audioAppFilterMode,
                        packages = state.audioAppFilterPackages
                    )
                }
                Surface(
                    onClick = { showAppFilterDialog = true },
                    shape = RoundedCornerShape(14.dp),
                    color = if (state.audioAppFilterMode != AudioAppFilterMode.ALL_MEDIA) {
                        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.8f)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("phone_app_filter_row")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Apps,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = stringResource(R.string.phone_app_filter_title),
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp
                            )
                            Text(
                                text = appFilterSummary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            text = stringResource(R.string.phone_action_open_arrow),
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                    }
                }

                if (state.shizukuMmapSilenceHint) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.72f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.phone_shizuku_mmap_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.testTag("shizuku_mmap_hint")
                            )
                            Button(
                                onClick = onReacquireShizukuAudio,
                                enabled = !state.isReacquiringShizukuAudio,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("shizuku_mmap_reacquire_btn")
                            ) {
                                Text(
                                    text = stringResource(
                                        if (state.isReacquiringShizukuAudio) {
                                            R.string.phone_shizuku_mmap_reacquiring
                                        } else {
                                            R.string.phone_shizuku_mmap_reacquire
                                        }
                                    ),
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }
        }

        // Audio, Latency & Transport Card
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.phone_section_latency_profile), fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = state.latencyProfile == LatencyProfile.MUSIC,
                        onClick = { onLatencyProfileChanged(LatencyProfile.MUSIC) },
                        label = { Text(stringResource(R.string.phone_profile_music)) }
                    )
                    FilterChip(
                        selected = state.latencyProfile == LatencyProfile.VIDEO,
                        onClick = { onLatencyProfileChanged(LatencyProfile.VIDEO) },
                        label = { Text(stringResource(R.string.phone_profile_video)) }
                    )
                }

                if (state.latencyProfile == LatencyProfile.VIDEO) {
                    VideoSyncOffsetSection(
                        state = state,
                        onOffsetChanged = onVideoSyncOffsetChanged
                    )
                }

                Text(stringResource(R.string.phone_section_transport_mode), fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = state.transportPreference == TransportPreference.AUTO_LAN_FIRST,
                        onClick = { onTransportPrefChanged(TransportPreference.AUTO_LAN_FIRST) },
                        label = { Text(stringResource(R.string.phone_transport_auto)) }
                    )
                    FilterChip(
                        selected = state.transportPreference == TransportPreference.BLUETOOTH_ONLY,
                        onClick = { onTransportPrefChanged(TransportPreference.BLUETOOTH_ONLY) },
                        label = { Text(stringResource(R.string.phone_transport_bt)) }
                    )
                    FilterChip(
                        selected = state.transportPreference == TransportPreference.LAN_ONLY,
                        onClick = { onTransportPrefChanged(TransportPreference.LAN_ONLY) },
                        label = { Text(stringResource(R.string.phone_transport_lan)) }
                    )
                }

                val isLosslessSelected = AudioQualityPolicy.isLosslessSelected(state.bitrateKbps)
                val isBtFallback = isLosslessSelected &&
                    state.isStreaming &&
                    state.diagnostics.transportName == "BT RFCOMM"
                val bitrateLabel = when {
                    isBtFallback -> stringResource(R.string.phone_label_lossless_bt_fallback, state.diagnostics.bitrateKbps)
                    isLosslessSelected -> stringResource(R.string.phone_label_lossless_bitrate)
                    else -> stringResource(R.string.phone_label_opus_bitrate, state.bitrateKbps)
                }
                Text(bitrateLabel, fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AudioQualityPolicy.SUPPORTED_BITRATES_KBPS.forEach { kbps ->
                        val chipText = if (AudioQualityPolicy.isLosslessSelected(kbps)) {
                            stringResource(R.string.phone_bitrate_lossless)
                        } else {
                            "$kbps kbps"
                        }
                        FilterChip(
                            selected = state.bitrateKbps == kbps,
                            onClick = { onBitrateChanged(kbps) },
                            label = { Text(chipText) }
                        )
                    }
                }

                Text(stringResource(R.string.phone_section_eq_night), fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        EqPreset.ORIGINAL to stringResource(R.string.phone_eq_original),
                        EqPreset.WARM_BASS to stringResource(R.string.phone_eq_warm_bass),
                        EqPreset.CLEAR_SPEECH to stringResource(R.string.phone_eq_voice),
                        EqPreset.NIGHT_EQ to stringResource(R.string.phone_eq_night)
                    ).forEach { (preset, label) ->
                        FilterChip(
                            selected = !state.customEqEnabled && state.eqPreset == preset,
                            onClick = { onSelectEqPreset(preset) },
                            label = { Text(label) }
                        )
                    }
                    FilterChip(
                        selected = state.customEqEnabled,
                        onClick = onSelectCustomEq,
                        label = { Text(stringResource(R.string.phone_eq_custom)) },
                        modifier = Modifier.testTag("phone_eq_custom")
                    )
                }

                if (state.customEqEnabled) {
                    CustomEqBandsPanel(
                        bandsDb = state.customEqBandsDb,
                        onBandChanged = onCustomEqBandChanged,
                        onResetBands = onResetCustomEq
                    )
                }

                SwitchSettingRow(
                    title = stringResource(R.string.phone_switch_night_drc),
                    checked = state.nightModeDrcEnabled,
                    onCheckedChange = onNightDrcChanged
                )
                SwitchSettingRow(
                    title = stringResource(R.string.phone_switch_loudness),
                    checked = state.loudnessEnabled,
                    onCheckedChange = onLoudnessChanged
                )
                SwitchSettingRow(
                    title = stringResource(R.string.phone_switch_mono),
                    checked = state.monoEnabled,
                    onCheckedChange = onMonoChanged,
                    switchModifier = Modifier.testTag("phone_switch_mono")
                )
                SwitchSettingRow(
                    title = stringResource(R.string.phone_switch_auto_leveler),
                    checked = state.autoLevelerEnabled,
                    onCheckedChange = onAutoLevelerChanged,
                    switchModifier = Modifier.testTag("phone_switch_auto_leveler")
                )
                StereoBalanceSection(
                    balance = state.balance,
                    onBalanceChanged = onBalanceChanged
                )
                SwitchSettingRow(
                    title = stringResource(R.string.phone_switch_pause_call),
                    checked = state.pauseOnCallEnabled,
                    onCheckedChange = onPauseOnCallChanged
                )
                SwitchSettingRow(
                    title = stringResource(R.string.phone_switch_auto_dnd),
                    checked = state.autoDndEnabled,
                    onCheckedChange = onAutoDndChanged
                )
                if (state.autoDndEnabled && !state.hasDndPolicyAccess) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.phone_auto_dnd_grant_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onOpenDndPolicySettings) {
                            Text(stringResource(R.string.phone_action_grant))
                        }
                    }
                }
            }
        }

        // Permissions Shortcut Card
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onOpenPermissionsSheet() }
        ) {
            Row(
                modifier = Modifier.padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.phone_perm_checklist_title), fontWeight = FontWeight.SemiBold)
                    Text(
                        text = if (readiness.isReadyToStream) {
                            stringResource(R.string.phone_perm_checklist_ready, readiness.recommendedSteps.size)
                        } else {
                            stringResource(R.string.phone_perm_checklist_missing, readiness.missingCoreSteps.size)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(stringResource(R.string.phone_action_open_arrow), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
            }
        }

        // App Updates Row
        Card(
            onClick = { showOtaDialog = true },
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("phone_ota_row")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.SystemUpdate,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.phone_ota_row_title, otaState.currentVersionName),
                        fontWeight = FontWeight.SemiBold
                    )
                    val rel = otaState.availableRelease
                    Text(
                        text = when {
                            rel != null -> stringResource(R.string.phone_ota_banner_title, rel.tagName)
                            otaState.upToDateConfirmed -> stringResource(R.string.phone_ota_up_to_date, otaState.currentVersionName)
                            else -> stringResource(R.string.phone_ota_check_now)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (rel != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(stringResource(R.string.phone_action_open_arrow), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
            }
        }

        // Reset Trusted TV LAN Pairing
        Card(
            onClick = { showResetPairingDialog = true },
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("phone_reset_pairing_button")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.LinkOff,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = stringResource(R.string.phone_reset_pairing_title),
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                Text(stringResource(R.string.phone_action_open_arrow), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
            }
        }

        // Voluntary Project Support Card
        Card(
            onClick = { showSupportDialog = true },
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("phone_support_button")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.FavoriteBorder,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.phone_support_title), fontWeight = FontWeight.SemiBold)
                    Text(
                        text = stringResource(R.string.phone_support_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.TopCenter
    ) {
        val isWide = maxWidth >= 640.dp
        if (isWide) {
            val leftScroll = rememberScrollState()
            val rightScroll = rememberScrollState()
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 1040.dp)
                    .padding(horizontal = 24.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(leftScroll)
                        .testTag("phone_wide_left_pane"),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    topBarBlock()
                    otaBannerBlock()
                    heroCardBlock()
                    nowPlayingBlock()
                    tvControlsBlock()
                    Spacer(modifier = Modifier.height(12.dp))
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rightScroll)
                        .testTag("phone_wide_right_pane"),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    settingsAndFooterBlock()
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scroll)
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                topBarBlock()
                otaBannerBlock()
                heroCardBlock()
                nowPlayingBlock()
                tvControlsBlock()
                settingsAndFooterBlock()
            }
        }
    }

    if (showSupportDialog) {
        SupportProjectDialog(onDismiss = { showSupportDialog = false })
    }
    if (showResetPairingDialog) {
        ResetPairingConfirmDialog(
            onConfirm = onResetTvPairing,
            onDismiss = { showResetPairingDialog = false }
        )
    }
    if (showOtaDialog) {
        PhoneOtaDialog(
            otaState = otaState,
            onCheckUpdates = onCheckUpdates,
            onDownloadAndInstall = onDownloadAndInstallUpdate,
            onCancelDownload = onCancelUpdateDownload,
            onToggleAutoCheck = onToggleOtaAutoCheck,
            onToggleBeta = onToggleOtaBeta,
            onOpenUnknownSources = onOpenOtaUnknownSources,
            onOpenReleases = onOpenOtaReleases,
            onDismiss = { showOtaDialog = false }
        )
    }
    val pickerTrackKey = lyricsPickerTrackKey
    val pickerNowPlaying = state.nowPlaying
    val searchFn = onSearchLyricsCandidates
    if (pickerTrackKey != null && pickerNowPlaying != null && searchFn != null) {
        LyricsCandidatePickerDialog(
            nowPlaying = pickerNowPlaying,
            trackKey = pickerTrackKey,
            onSearch = searchFn,
            onSelectCandidate = onSelectLyricsCandidate,
            onDismiss = { lyricsPickerTrackKey = null }
        )
    }
    if (showAppFilterDialog) {
        AudioAppFilterDialog(
            initialMode = state.audioAppFilterMode,
            initialSelectedPackages = state.audioAppFilterPackages,
            onLoadApps = onLoadSelectableAudioApps,
            onApply = onSetAudioAppFilter,
            onDismiss = { showAppFilterDialog = false }
        )
    }
}

private fun formatAudioAppFilterSummary(
    context: Context,
    mode: AudioAppFilterMode,
    packages: Set<String>
): String {
    if (mode == AudioAppFilterMode.ALL_MEDIA) {
        return context.getString(R.string.phone_app_filter_summary_all)
    }
    if (packages.isEmpty()) {
        return context.getString(R.string.phone_app_filter_summary_none_selected)
    }
    val pm = context.packageManager
    val resolvedNames = packages.map { pkg ->
        runCatching {
            val ai = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(ai).toString().trim()
        }.getOrNull()?.takeIf { it.isNotEmpty() } ?: pkg
    }
    val preview = if (resolvedNames.size <= 2) {
        resolvedNames.joinToString(", ")
    } else {
        "${resolvedNames.take(2).joinToString(", ")} +${resolvedNames.size - 2}"
    }
    return when (mode) {
        AudioAppFilterMode.ALL_MEDIA -> context.getString(R.string.phone_app_filter_summary_all)
        AudioAppFilterMode.INCLUDE_SELECTED -> context.getString(R.string.phone_app_filter_summary_include_names, preview)
        AudioAppFilterMode.EXCLUDE_SELECTED -> context.getString(R.string.phone_app_filter_summary_exclude_names, preview)
    }
}

@Composable
private fun CustomEqBandsPanel(
    bandsDb: List<Float>,
    onBandChanged: (Int, Float) -> Unit,
    onResetBands: () -> Unit
) {
    val sanitized = remember(bandsDb) { CustomEqSpec.normalizeUiBands(bandsDb) }
    var localGains by remember { mutableStateOf(sanitized) }
    var activeSliderIdx by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(sanitized) {
        if (activeSliderIdx == null) {
            localGains = sanitized
        }
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("phone_eq_custom_panel")
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.phone_eq_custom_active_summary),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                )
                TextButton(
                    onClick = {
                        localGains = CustomEqSpec.ZERO_BANDS_DB
                        onResetBands()
                    },
                    modifier = Modifier.testTag("phone_eq_custom_reset")
                ) {
                    Text(stringResource(R.string.phone_eq_custom_reset), fontSize = 12.sp)
                }
            }

            CustomEqSpec.BAND_FREQUENCIES_HZ.forEachIndexed { idx, freqHz ->
                val valueDb = localGains.getOrElse(idx) { 0f }
                val dbText = if (valueDb == 0f) "0.0" else String.format(Locale.US, "%+.1f", valueDb)
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(R.string.phone_eq_custom_band_freq, freqHz.toString()),
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
                        )
                        Text(
                            text = stringResource(R.string.phone_eq_custom_band_db, dbText),
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
                        )
                    }
                    Slider(
                        value = valueDb,
                        onValueChange = { raw ->
                            activeSliderIdx = idx
                            val q = CustomEqSpec.quantizeStepDb(raw)
                            localGains = localGains.toMutableList().also { it[idx] = q }
                            onBandChanged(idx, q)
                        },
                        onValueChangeFinished = {
                            val finalQ = CustomEqSpec.quantizeStepDb(localGains.getOrElse(idx) { 0f })
                            activeSliderIdx = null
                            onBandChanged(idx, finalQ)
                        },
                        valueRange = CustomEqSpec.MIN_BAND_DB..CustomEqSpec.MAX_BAND_DB,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("phone_eq_band_slider_$idx")
                    )
                }
            }
        }
    }
}

@Composable
private fun VideoSyncOffsetSection(
    state: PhoneSenderUiState,
    onOffsetChanged: (Int) -> Unit
) {
    var dragOffset by remember { mutableFloatStateOf(state.videoSyncOffsetMs.toFloat()) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(state.videoSyncOffsetMs) {
        if (!dragging) {
            dragOffset = state.videoSyncOffsetMs.toFloat()
        }
    }
    val displayOffset = (if (dragging) dragOffset.roundToInt() else state.videoSyncOffsetMs)
        .coerceIn(VideoSyncPolicy.MIN_OFFSET_MS, VideoSyncPolicy.MAX_OFFSET_MS)
    val signedMs = if (displayOffset == 0) "0" else String.format(Locale.US, "%+d", displayOffset)
    val isLan = state.diagnostics.transportName == "LAN TCP" ||
        state.transportPreference == TransportPreference.LAN_ONLY
    val targetMs = if (state.diagnostics.receiverBufferMs > 0 && !dragging) {
        state.diagnostics.receiverBufferMs
    } else {
        VideoSyncPolicy.effectiveVideoTargetMs(isLanTransport = isLan, offsetMs = displayOffset)
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.phone_video_sync_label, signedMs),
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
                )
                TextButton(
                    onClick = {
                        dragOffset = 0f
                        onOffsetChanged(0)
                    },
                    modifier = Modifier.testTag("phone_video_sync_reset")
                ) {
                    Text(stringResource(R.string.phone_video_sync_reset), fontSize = 12.sp)
                }
            }
            Slider(
                value = dragOffset,
                onValueChange = { raw ->
                    dragging = true
                    dragOffset = raw
                    val snapped = VideoSyncPolicy.clampOffsetMs(raw.roundToInt())
                    if (snapped != state.videoSyncOffsetMs) {
                        onOffsetChanged(snapped)
                    }
                },
                onValueChangeFinished = {
                    val finalOffset = VideoSyncPolicy.clampOffsetMs(dragOffset.roundToInt())
                    dragging = false
                    onOffsetChanged(finalOffset)
                },
                valueRange = VideoSyncPolicy.MIN_OFFSET_MS.toFloat()..VideoSyncPolicy.MAX_OFFSET_MS.toFloat(),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("phone_video_sync_slider")
            )
            Text(
                text = stringResource(R.string.phone_video_sync_target_hint, targetMs),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SenderTvScreenAndSleepCard(
    tvAmbientClockActive: Boolean,
    tvSleepTimerMinutes: Int,
    tvSleepRemainingSec: Int,
    onToggleTvAmbientClock: () -> Unit,
    onSetTvSleepTimer: (Int) -> Unit
) {
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("phone_tv_controls_card")
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.phone_section_tv_controls), fontWeight = FontWeight.Bold)
                if (tvSleepRemainingSec > 0) {
                    val mins = tvSleepRemainingSec / 60
                    val secs = tvSleepRemainingSec % 60
                    val formatted = String.format(Locale.US, "%d:%02d", mins, secs)
                    Text(
                        text = stringResource(R.string.phone_tv_sleep_remaining, formatted),
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 12.sp,
                        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                    )
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = tvAmbientClockActive,
                    onClick = onToggleTvAmbientClock,
                    label = {
                        Text(
                            stringResource(
                                if (tvAmbientClockActive) R.string.phone_tv_oled_wake
                                else R.string.phone_tv_oled_enable
                            )
                        )
                    },
                    modifier = Modifier.testTag("phone_tv_oled_chip")
                )
                listOf(
                    0 to R.string.phone_tv_sleep_off,
                    15 to R.string.phone_tv_sleep_15,
                    30 to R.string.phone_tv_sleep_30,
                    60 to R.string.phone_tv_sleep_60
                ).forEach { (mins, resId) ->
                    FilterChip(
                        selected = tvSleepTimerMinutes == mins,
                        onClick = { onSetTvSleepTimer(mins) },
                        label = { Text(stringResource(resId)) },
                        modifier = Modifier.testTag("phone_tv_sleep_$mins")
                    )
                }
            }
        }
    }
}

@Composable
internal fun phoneTransportDisplayLabel(rawTransport: String): String = when {
    rawTransport.isBlank() -> stringResource(R.string.phone_diag_not_connected)
    rawTransport.equals("LAN TCP", ignoreCase = true) -> stringResource(R.string.phone_transport_wifi_lan)
    else -> rawTransport
}

private const val SUPPORT_DONATE_URL = "https://boosty.to/naomizchill/donate"

internal fun openSupportDonationUrl(context: Context, url: String = SUPPORT_DONATE_URL): Boolean {
    val intent = Intent(Intent.ACTION_VIEW, url.toUri()).apply {
        if (context !is Activity) {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
    return try {
        context.startActivity(intent)
        true
    } catch (e: RuntimeException) {
        if (e is ActivityNotFoundException || e is SecurityException) {
            Toast.makeText(
                context,
                context.getString(R.string.phone_support_no_browser),
                Toast.LENGTH_SHORT
            ).show()
            false
        } else {
            throw e
        }
    }
}

@Composable
private fun SenderTvVolumeCard(
    state: PhoneSenderUiState,
    onVolumeModeChanged: (TvVolumeMode) -> Unit,
    onVolumePercentChanged: (Int) -> Unit,
    onVolumeMuteToggled: () -> Unit,
    onBgVolumeKeysChanged: (Boolean) -> Unit,
    onOpenAccessibilitySettings: () -> Unit
) {
    var dragPercent by remember { mutableFloatStateOf(state.volumePercent.toFloat()) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(state.volumePercent) {
        if (!dragging) {
            dragPercent = state.volumePercent.toFloat()
        }
    }
    val displayPercent = if (dragging) dragPercent.roundToInt() else state.volumePercent

    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f), RoundedCornerShape(20.dp))
            .testTag("phone_volume_card")
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.phone_volume_section_title),
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = if (state.volumeMuted) stringResource(R.string.phone_volume_muted) else "$displayPercent%",
                    color = if (state.volumeMuted) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                    style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = state.volumeMode == TvVolumeMode.STREAM_GAIN,
                    onClick = { onVolumeModeChanged(TvVolumeMode.STREAM_GAIN) },
                    label = { Text(stringResource(R.string.phone_volume_mode_stream)) }
                )
                FilterChip(
                    selected = state.volumeMode == TvVolumeMode.SYSTEM,
                    onClick = { onVolumeModeChanged(TvVolumeMode.SYSTEM) },
                    label = { Text(stringResource(R.string.phone_volume_mode_system)) }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IconButton(
                    onClick = onVolumeMuteToggled,
                    modifier = Modifier.testTag("phone_volume_mute")
                ) {
                    Icon(
                        imageVector = if (state.volumeMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                        contentDescription = stringResource(R.string.phone_cd_mute_toggle)
                    )
                }
                Slider(
                    value = dragPercent,
                    onValueChange = { raw ->
                        dragging = true
                        val rounded = raw.roundToInt().coerceIn(0, 100)
                        dragPercent = raw
                        if (rounded != state.volumePercent) {
                            onVolumePercentChanged(rounded)
                        }
                    },
                    onValueChangeFinished = {
                        val finalPct = dragPercent.roundToInt().coerceIn(0, 100)
                        dragging = false
                        onVolumePercentChanged(finalPct)
                    },
                    valueRange = 0f..100f,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("phone_volume_slider")
                )
            }

            if (state.systemVolumeFixed && state.volumeMode == TvVolumeMode.SYSTEM) {
                Text(
                    text = stringResource(R.string.phone_volume_fixed_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.phone_volume_bg_keys_label),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = state.bgVolumeKeysEnabled,
                    onCheckedChange = onBgVolumeKeysChanged,
                    modifier = Modifier.testTag("bg_volume_keys_switch")
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (state.hasAccessibilityVolumeAccess) {
                        stringResource(R.string.phone_volume_a11y_status_on)
                    } else {
                        stringResource(R.string.phone_volume_a11y_status_off)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state.hasAccessibilityVolumeAccess) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(
                    onClick = onOpenAccessibilitySettings,
                    modifier = Modifier.testTag("phone_volume_a11y_action")
                ) {
                    Text(stringResource(R.string.phone_volume_a11y_settings), maxLines = 1)
                }
            }
            if (state.bgVolumeKeysEnabled && state.captureModePreference == CaptureModePreference.MEDIA_PROJECTION) {
                Text(
                    text = stringResource(R.string.phone_volume_mp_limitation_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun StereoBalanceSection(
    balance: Float,
    onBalanceChanged: (Float, Boolean) -> Unit
) {
    var dragBalance by remember { mutableFloatStateOf(StereoBalancePolicy.clamp(balance)) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(balance) {
        if (!dragging) {
            dragBalance = StereoBalancePolicy.clamp(balance)
        }
    }
    val displayBalance = StereoBalancePolicy.clamp(if (dragging) dragBalance else balance)
    val balPct = (abs(displayBalance) * 100f).roundToInt()
    val balText = when {
        abs(displayBalance) < 0.01f -> stringResource(R.string.phone_balance_center)
        displayBalance < 0f -> stringResource(R.string.phone_balance_left_pct, balPct)
        else -> stringResource(R.string.phone_balance_right_pct, balPct)
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("phone_balance_section")
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.phone_balance_label, balText),
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
                )
                TextButton(
                    onClick = {
                        dragBalance = 0f
                        onBalanceChanged(0f, true)
                    },
                    modifier = Modifier.testTag("phone_balance_reset")
                ) {
                    Text(stringResource(R.string.phone_balance_reset), fontSize = 12.sp)
                }
            }
            Slider(
                value = displayBalance,
                onValueChange = { raw ->
                    dragging = true
                    val snapped = ((raw / 0.05f).roundToInt() * 0.05f).coerceIn(
                        StereoBalancePolicy.MIN_BALANCE,
                        StereoBalancePolicy.MAX_BALANCE
                    )
                    dragBalance = StereoBalancePolicy.clamp(snapped)
                    onBalanceChanged(dragBalance, false)
                },
                onValueChangeFinished = {
                    val finalBal = StereoBalancePolicy.clamp(dragBalance)
                    dragging = false
                    onBalanceChanged(finalBal, true)
                },
                valueRange = StereoBalancePolicy.MIN_BALANCE..StereoBalancePolicy.MAX_BALANCE,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("phone_balance_slider")
            )
        }
    }
}

@Composable
private fun SwitchSettingRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    switchModifier: Modifier = Modifier
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            modifier = Modifier.weight(1f)
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = switchModifier
        )
    }
}

@Composable
private fun NowPlayingMirrorCard(
    nowPlaying: NowPlayingPayload,
    artworkBytes: ByteArray?,
    lyrics: LyricsPayload?,
    lyricsAutoFetchEnabled: Boolean,
    lyricsOffsetMs: Long,
    audioDelayMs: Long,
    onSkipPrevious: () -> Unit,
    onToggleMediaPlayback: () -> Unit,
    onSkipNext: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onLyricsAutoFetchChanged: (Boolean) -> Unit,
    onRetryLyricsLookup: () -> Unit,
    onAdjustLyricsOffsetMs: (Long) -> Unit,
    onResetLyricsOffsetMs: () -> Unit,
    onOpenLyricsPicker: (() -> Unit)? = null,
    realtimeClockMs: () -> Long
) {
    var lyricsExpanded by rememberSaveable { mutableStateOf(false) }
    val artState by produceState<Pair<ImageBitmap?, Color?>>(initialValue = null to null, key1 = artworkBytes) {
        val bytes = artworkBytes
        if (bytes == null || bytes.isEmpty()) {
            value = null to null
        } else {
            val bmp = SenderUiFormatter.decodeArtworkBitmap(bytes)
            val accent = bmp?.let { img ->
                withContext(Dispatchers.Default) {
                    runCatching { SenderCoverAccent.extractSoftAccent(img.asAndroidBitmap()) }.getOrNull()
                }
            }
            value = bmp to accent
        }
    }
    val artBmp = artState.first
    val targetAccent = artState.second ?: MaterialTheme.colorScheme.primary
    val mirrorAccent by animateColorAsState(targetAccent, animationSpec = tween(400), label = "mirrorAccent")

    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (artState.second != null) {
                    Modifier.border(
                        width = 1.dp,
                        color = mirrorAccent.copy(alpha = 0.28f),
                        shape = RoundedCornerShape(24.dp)
                    )
                } else {
                    Modifier
                }
            )
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.secondaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    if (artBmp != null) {
                        Image(artBmp, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    } else {
                        Icon(Icons.Rounded.MusicNote, contentDescription = null)
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = nowPlaying.title.ifBlank { stringResource(R.string.phone_active_stream_fallback) },
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = listOf(nowPlaying.artist, nowPlaying.appLabel).filter { it.isNotBlank() }.joinToString(" • "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row {
                    IconButton(onClick = onSkipPrevious) { Icon(Icons.Rounded.SkipPrevious, null) }
                    IconButton(onClick = onToggleMediaPlayback) {
                        Icon(if (nowPlaying.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null)
                    }
                    IconButton(onClick = onSkipNext) { Icon(Icons.Rounded.SkipNext, null) }
                }
            }
            NowPlayingTimeline(
                nowPlaying = nowPlaying,
                accentColor = mirrorAccent,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                onSeekTo = onSeekTo,
                realtimeClockMs = realtimeClockMs,
                modifier = Modifier.fillMaxWidth()
            )
            PhoneLyricsSection(
                nowPlaying = nowPlaying,
                lyrics = lyrics,
                lyricsAutoFetchEnabled = lyricsAutoFetchEnabled,
                lyricsOffsetMs = lyricsOffsetMs,
                audioDelayMs = audioDelayMs,
                expanded = lyricsExpanded,
                onToggleExpanded = { lyricsExpanded = !lyricsExpanded },
                onLyricsAutoFetchChanged = onLyricsAutoFetchChanged,
                onRetryLyricsLookup = onRetryLyricsLookup,
                onAdjustLyricsOffsetMs = onAdjustLyricsOffsetMs,
                onResetLyricsOffsetMs = onResetLyricsOffsetMs,
                onOpenLyricsPicker = onOpenLyricsPicker,
                onSeekTo = onSeekTo,
                realtimeClockMs = realtimeClockMs
            )
        }
    }
}

@Composable
private fun PhoneLyricsSection(
    nowPlaying: NowPlayingPayload,
    lyrics: LyricsPayload?,
    lyricsAutoFetchEnabled: Boolean,
    lyricsOffsetMs: Long,
    audioDelayMs: Long,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onLyricsAutoFetchChanged: (Boolean) -> Unit,
    onRetryLyricsLookup: () -> Unit,
    onAdjustLyricsOffsetMs: (Long) -> Unit,
    onResetLyricsOffsetMs: () -> Unit,
    onOpenLyricsPicker: (() -> Unit)? = null,
    onSeekTo: (Long) -> Unit,
    realtimeClockMs: () -> Long
) {
    val statusBadge = when (lyrics?.status) {
        LyricsStatus.SYNCED -> stringResource(R.string.phone_lyrics_status_sync)
        LyricsStatus.PLAIN -> stringResource(R.string.phone_lyrics_status_plain)
        LyricsStatus.LOADING -> stringResource(R.string.phone_lyrics_status_loading)
        LyricsStatus.NOT_FOUND -> stringResource(R.string.phone_lyrics_status_not_found)
        LyricsStatus.ERROR -> stringResource(R.string.phone_lyrics_status_error)
        LyricsStatus.EMPTY, null -> stringResource(if (lyricsAutoFetchEnabled) R.string.phone_lyrics_status_ready else R.string.phone_lyrics_status_off)
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(
                onClick = onToggleExpanded,
                modifier = Modifier.testTag("phone_lyrics_toggle")
            ) {
                Icon(Icons.Rounded.Lyrics, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.phone_lyrics_toggle, statusBadge), fontWeight = FontWeight.SemiBold)
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = stringResource(R.string.phone_lyrics_autofetch),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Switch(
                    checked = lyricsAutoFetchEnabled,
                    onCheckedChange = onLyricsAutoFetchChanged,
                    modifier = Modifier.testTag("lyrics_autofetch_switch")
                )
            }
        }

        if (expanded) {
            if (onOpenLyricsPicker != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(
                        onClick = onOpenLyricsPicker,
                        modifier = Modifier.testTag("phone_lyrics_pick_other")
                    ) {
                        Text(stringResource(R.string.phone_lyrics_pick_other), fontSize = 12.sp)
                    }
                }
            }
            PhoneExpandedLyricsBody(
                nowPlaying = nowPlaying,
                lyrics = lyrics,
                lyricsAutoFetchEnabled = lyricsAutoFetchEnabled,
                lyricsOffsetMs = lyricsOffsetMs,
                audioDelayMs = audioDelayMs,
                onAdjustLyricsOffsetMs = onAdjustLyricsOffsetMs,
                onResetLyricsOffsetMs = onResetLyricsOffsetMs,
                onRetryLyricsLookup = onRetryLyricsLookup,
                onSeekTo = onSeekTo,
                realtimeClockMs = realtimeClockMs
            )
        }
    }
}

@Composable
internal fun PhoneExpandedLyricsBody(
    nowPlaying: NowPlayingPayload,
    lyrics: LyricsPayload?,
    lyricsAutoFetchEnabled: Boolean,
    lyricsOffsetMs: Long = 0L,
    audioDelayMs: Long = 0L,
    onAdjustLyricsOffsetMs: (Long) -> Unit = {},
    onResetLyricsOffsetMs: () -> Unit = {},
    onRetryLyricsLookup: () -> Unit = {},
    onSeekTo: (Long) -> Unit,
    realtimeClockMs: () -> Long
) {
    val canSeek = nowPlaying.supportsSeek && nowPlaying.durationMs > 0L
    val syncedLines = if (lyrics?.status == LyricsStatus.SYNCED) lyrics.lines else emptyList()
    val trackKey = LrcParser.trackIdentityKey(nowPlaying)
    var nowRealtimeMs by remember(trackKey, nowPlaying.positionMs, nowPlaying.updatedAtRealtimeMs) {
        mutableLongStateOf(realtimeClockMs())
    }
    LaunchedEffect(
        syncedLines.size,
        nowPlaying.isPlaying,
        nowPlaying.positionMs,
        nowPlaying.updatedAtRealtimeMs,
        nowPlaying.durationMs,
        nowPlaying.playbackSpeed
    ) {
        nowRealtimeMs = realtimeClockMs()
        if (syncedLines.isNotEmpty() && nowPlaying.isPlaying && nowPlaying.durationMs > 0L) {
            while (true) {
                delay(100L)
                nowRealtimeMs = realtimeClockMs()
            }
        }
    }
    val latestNowPlaying = rememberUpdatedState(nowPlaying)
    val latestAudioDelay = rememberUpdatedState(audioDelayMs)
    val latestOffsetMs = rememberUpdatedState(lyricsOffsetMs)
    val activeIdx by remember(syncedLines) {
        derivedStateOf {
            if (syncedLines.isEmpty()) {
                -1
            } else {
                val np = latestNowPlaying.value
                val pos = SenderUiFormatter.computeInterpolatedPositionMs(
                    positionMs = np.positionMs,
                    durationMs = np.durationMs,
                    playbackSpeed = np.playbackSpeed,
                    isPlaying = np.isPlaying,
                    updatedAtRealtimeMs = np.updatedAtRealtimeMs,
                    nowRealtimeMs = nowRealtimeMs
                )
                LrcParser.findActiveLineIndex(
                    lines = syncedLines,
                    positionMs = pos,
                    audioDelayMs = latestAudioDelay.value,
                    manualOffsetMs = latestOffsetMs.value
                )
            }
        }
    }

    val listState = rememberLazyListState()
    var isProgrammaticScroll by remember(trackKey) { mutableStateOf(false) }
    var manualPauseUntilMs by remember(trackKey) { mutableLongStateOf(0L) }
    LaunchedEffect(listState, trackKey) {
        snapshotFlow { listState.isScrollInProgress }
            .collect { scrolling ->
                if (!isProgrammaticScroll) {
                    if (scrolling || manualPauseUntilMs > 0L) {
                        manualPauseUntilMs = realtimeClockMs() + 4_500L
                    }
                }
            }
    }
    LaunchedEffect(syncedLines.size, trackKey) {
        snapshotFlow { activeIdx }
            .collect { idx ->
                if (idx >= 0 && !listState.isScrollInProgress && realtimeClockMs() >= manualPauseUntilMs) {
                    isProgrammaticScroll = true
                    try {
                        listState.animateScrollToItem((idx - 1).coerceAtLeast(0))
                    } finally {
                        isProgrammaticScroll = false
                    }
                }
            }
    }
    LaunchedEffect(manualPauseUntilMs) {
        val rem = manualPauseUntilMs - realtimeClockMs()
        if (rem > 0L) {
            delay(rem)
            if (!listState.isScrollInProgress && activeIdx >= 0 && realtimeClockMs() >= manualPauseUntilMs) {
                isProgrammaticScroll = true
                try {
                    listState.animateScrollToItem((activeIdx - 1).coerceAtLeast(0))
                } finally {
                    isProgrammaticScroll = false
                }
            }
        }
    }

    val lyricsNestedScroll = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset = Offset(0f, available.y)

            override suspend fun onPostFling(
                consumed: Velocity,
                available: Velocity
            ): Velocity = Velocity(0f, available.y)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp, max = 260.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (lyrics?.status == LyricsStatus.SYNCED) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = false,
                    onClick = { onAdjustLyricsOffsetMs(-500L) },
                    label = { Text(stringResource(R.string.phone_lyrics_offset_minus), fontSize = 11.sp) },
                    modifier = Modifier.testTag("phone_lyrics_offset_minus")
                )
                val formattedOffset = if (lyricsOffsetMs == 0L) "0.0" else "%+.1f".format(Locale.US, lyricsOffsetMs / 1000.0)
                FilterChip(
                    selected = lyricsOffsetMs != 0L,
                    onClick = onResetLyricsOffsetMs,
                    label = { Text(stringResource(R.string.phone_lyrics_offset_value, formattedOffset), fontSize = 11.sp) },
                    modifier = Modifier.testTag("phone_lyrics_offset_reset")
                )
                FilterChip(
                    selected = false,
                    onClick = { onAdjustLyricsOffsetMs(500L) },
                    label = { Text(stringResource(R.string.phone_lyrics_offset_plus), fontSize = 11.sp) },
                    modifier = Modifier.testTag("phone_lyrics_offset_plus")
                )
            }
        }

        Box(modifier = Modifier.fillMaxWidth().weight(1f, fill = false)) {
            when (lyrics?.status) {
                LyricsStatus.SYNCED -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 176.dp)
                            .testTag("phone_lyrics_list")
                            .nestedScroll(lyricsNestedScroll),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        itemsIndexed(
                            items = syncedLines,
                            key = { idx, line -> "${idx}_${line.startTimeMs}" },
                            contentType = { _, _ -> "phone_synced_line" }
                        ) { idx, line ->
                            PhoneSyncedLyricRow(
                                lineIndex = idx,
                                text = line.text,
                                activeIndexProvider = { activeIdx },
                                canSeek = canSeek,
                                onClick = {
                                    manualPauseUntilMs = 0L
                                    onSeekTo(line.startTimeMs)
                                }
                            )
                        }
                    }
                }
                LyricsStatus.PLAIN -> {
                    val plainLines = remember(lyrics.plainText) {
                        lyrics.plainText.orEmpty().lines().filter { it.isNotBlank() }
                    }
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 192.dp)
                            .testTag("phone_lyrics_list")
                            .nestedScroll(lyricsNestedScroll),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        itemsIndexed(
                            items = plainLines,
                            key = { idx, _ -> idx },
                            contentType = { _, _ -> "phone_plain_line" }
                        ) { _, line ->
                            Text(
                                text = line,
                                color = MaterialTheme.colorScheme.onSurface,
                                fontSize = 13.sp,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
                LyricsStatus.LOADING -> Text(
                    text = stringResource(R.string.phone_lyrics_loading_body),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp
                )
                LyricsStatus.NOT_FOUND -> Text(
                    text = stringResource(R.string.phone_lyrics_not_found_body),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp
                )
                LyricsStatus.ERROR -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.phone_lyrics_error_body),
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 13.sp
                    )
                    OutlinedButton(
                        onClick = onRetryLyricsLookup,
                        modifier = Modifier.testTag("phone_lyrics_retry")
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.phone_lyrics_retry))
                    }
                }
                LyricsStatus.EMPTY, null -> Text(
                    text = stringResource(if (lyricsAutoFetchEnabled) R.string.phone_lyrics_waiting_on else R.string.phone_lyrics_waiting_off),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp
                )
            }
        }
    }
}

@Composable
private fun PhoneSyncedLyricRow(
    lineIndex: Int,
    text: String,
    activeIndexProvider: () -> Int,
    canSeek: Boolean,
    onClick: () -> Unit
) {
    val active by remember(lineIndex, activeIndexProvider) {
        derivedStateOf { activeIndexProvider() == lineIndex }
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("phone_lyrics_row_$lineIndex")
            .semantics { selected = active }
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = canSeek, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 4.dp)
    ) {
        Text(
            text = text,
            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
            fontSize = if (active) 15.sp else 13.sp,
            modifier = if (active) Modifier.testTag("phone_lyrics_active_$lineIndex") else Modifier
        )
    }
}

@Composable
fun NowPlayingTimeline(
    nowPlaying: NowPlayingPayload,
    accentColor: Color,
    trackColor: Color,
    modifier: Modifier = Modifier,
    onSeekTo: (Long) -> Unit = {},
    realtimeClockMs: () -> Long = { SystemClock.elapsedRealtime() }
) {
    val trackKey = LrcParser.trackIdentityKey(nowPlaying)
    val canSeek = nowPlaying.durationMs > 0L && nowPlaying.supportsSeek
    var nowRealtimeMs by remember(
        trackKey,
        nowPlaying.positionMs,
        nowPlaying.updatedAtRealtimeMs
    ) {
        mutableLongStateOf(realtimeClockMs())
    }
    var dragFractionPreview by remember(trackKey) { mutableStateOf<Float?>(null) }
    var optimisticSeekPosMs by remember(trackKey) { mutableStateOf<Long?>(null) }
    var optimisticBaselinePosMs by remember(trackKey) { mutableStateOf<Long?>(null) }
    var optimisticBaselineUpdatedMs by remember(trackKey) { mutableStateOf<Long?>(null) }

    LaunchedEffect(canSeek) {
        if (!canSeek) {
            dragFractionPreview = null
            optimisticSeekPosMs = null
        }
    }

    LaunchedEffect(trackKey, nowPlaying.positionMs, nowPlaying.updatedAtRealtimeMs) {
        if (optimisticSeekPosMs != null &&
            (nowPlaying.positionMs != optimisticBaselinePosMs ||
                nowPlaying.updatedAtRealtimeMs != optimisticBaselineUpdatedMs)
        ) {
            optimisticSeekPosMs = null
        }
    }

    LaunchedEffect(optimisticSeekPosMs) {
        if (optimisticSeekPosMs != null) {
            delay(1_200L)
            optimisticSeekPosMs = null
        }
    }

    LaunchedEffect(
        trackKey,
        nowPlaying.positionMs,
        nowPlaying.updatedAtRealtimeMs,
        nowPlaying.isPlaying,
        nowPlaying.durationMs,
        nowPlaying.playbackSpeed
    ) {
        if (nowPlaying.isPlaying && nowPlaying.durationMs > 0L) {
            while (true) {
                delay(500L)
                nowRealtimeMs = realtimeClockMs()
            }
        }
    }

    val livePositionMs = SenderUiFormatter.computeInterpolatedPositionMs(
        positionMs = nowPlaying.positionMs,
        durationMs = nowPlaying.durationMs,
        playbackSpeed = nowPlaying.playbackSpeed,
        isPlaying = nowPlaying.isPlaying,
        updatedAtRealtimeMs = nowPlaying.updatedAtRealtimeMs,
        nowRealtimeMs = nowRealtimeMs
    )
    val effectiveBaseMs = optimisticSeekPosMs ?: livePositionMs
    val displayedPositionMs = dragFractionPreview?.let { frac ->
        WaveProgressMath.positionFromFraction(frac, nowPlaying.durationMs)
    } ?: effectiveBaseMs
    val progress = dragFractionPreview
        ?: SenderUiFormatter.computeProgressFraction(effectiveBaseMs, nowPlaying.durationMs)
    val latestProgress = rememberUpdatedState(progress)
    val stableProgressProvider = remember { { latestProgress.value } }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SenderWavyProgressBar(
            progressProvider = stableProgressProvider,
            isPlaying = nowPlaying.isPlaying,
            hasDuration = nowPlaying.durationMs > 0L,
            color = accentColor,
            trackColor = trackColor,
            canSeek = canSeek,
            onSeekFractionPreview = { frac -> dragFractionPreview = frac },
            onSeekFraction = { frac ->
                val targetMs = WaveProgressMath.positionFromFraction(frac, nowPlaying.durationMs)
                dragFractionPreview = null
                optimisticBaselinePosMs = nowPlaying.positionMs
                optimisticBaselineUpdatedMs = nowPlaying.updatedAtRealtimeMs
                optimisticSeekPosMs = targetMs
                onSeekTo(targetMs)
            },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("now_playing_progress")
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = SenderUiFormatter.formatTimestampMs(displayedPositionMs),
                fontSize = 11.sp,
                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
            )
            Text(
                text = if (nowPlaying.durationMs > 0L) {
                    SenderUiFormatter.formatTimestampMs(nowPlaying.durationMs)
                } else {
                    stringResource(R.string.phone_timeline_live)
                },
                fontSize = 11.sp,
                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
            )
        }
    }
}

@Composable
private fun SenderPreviewWrapper(state: PhoneSenderUiState) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color(0xFF6FB3A0),
            onPrimary = Color(0xFF0A1C17),
            primaryContainer = Color(0xFF1F3530),
            onPrimaryContainer = Color(0xFFBCE6DA),
            background = Color(0xFF121417),
            surface = Color(0xFF181B1F),
            surfaceContainer = Color(0xFF1D2025),
            surfaceContainerLow = Color(0xFF16191D),
            outlineVariant = Color(0xFF2B313A)
        )
    ) {
        Surface(color = MaterialTheme.colorScheme.background) {
            SenderHomeScreen(
                state = state,
                onStartStreaming = {},
                onReturnToPhone = {},
                onToggleMediaPlayback = {},
                onSkipNext = {},
                onSkipPrevious = {},
                onSelectTarget = {},
                onManualLanChanged = {},
                onCaptureModeChanged = {},
                onRequestShizukuPermission = {},
                onTransportPrefChanged = {},
                onLatencyProfileChanged = {},
                onBitrateChanged = {},
                onSelectEqPreset = {},
                onNightDrcChanged = {},
                onLoudnessChanged = {},
                onPauseOnCallChanged = {},
                onVolumeModeChanged = {},
                onVolumePercentChanged = {},
                onVolumeMuteToggled = {},
                onBgVolumeKeysChanged = {},
                onOpenPermissionsSheet = {},
                onOpenDiagnosticsSheet = {}
            )
        }
    }
}

@Preview(showBackground = true, widthDp = 412, heightDp = 915, name = "Idle Ready")
@Composable
internal fun SenderHomeIdlePreview() {
    SenderPreviewWrapper(
        PhoneSenderUiState(
            isStreaming = false,
            statusBanner = "",
            targets = listOf(
                PairedTvTarget("Living Room TV", "AA:BB:CC:11:22:33", "192.168.1.25"),
                PairedTvTarget("Studio Monitor TV", "AA:BB:CC:44:55:66", null)
            ),
            selectedTargetIndex = 0,
            manualLanIp = "192.168.1.25",
            hasRecordAudio = true,
            hasBluetoothConnect = true,
            hasPostNotifications = true,
            hasNotificationListenerAccess = true,
            hasBatteryExemption = true
        )
    )
}

@Preview(showBackground = true, widthDp = 412, heightDp = 915, name = "Streaming + Now Playing")
@Composable
internal fun SenderHomeStreamingPreview() {
    SenderPreviewWrapper(
        PhoneSenderUiState(
            isStreaming = true,
            statusBanner = "Connected to Living Room TV",
            connectedReceiverName = "Living Room TV",
            latencyProfile = LatencyProfile.VIDEO,
            transportPreference = TransportPreference.AUTO_LAN_FIRST,
            eqPreset = EqPreset.WARM_BASS,
            hasRecordAudio = true,
            hasBluetoothConnect = true,
            hasPostNotifications = true,
            hasNotificationListenerAccess = true,
            hasBatteryExemption = true,
            nowPlaying = NowPlayingPayload(
                title = "Midnight City",
                artist = "M83",
                appLabel = "YouTube Music",
                mediaKind = MediaKind.MUSIC,
                isPlaying = true,
                positionMs = 84_000L,
                durationMs = 243_000L
            ),
            diagnostics = PhoneDiagnosticsUi(
                transportName = "LAN TCP",
                codecName = "PCM 10ms",
                bitrateKbps = 192,
                rttMs = 12L
            )
        )
    )
}

@Preview(showBackground = true, widthDp = 412, heightDp = 915, name = "Permissions Required")
@Composable
internal fun SenderHomePermissionsRequiredPreview() {
    SenderPreviewWrapper(
        PhoneSenderUiState(
            isStreaming = false,
            statusBanner = "Permissions required",
            captureModePreference = CaptureModePreference.SHIZUKU_SILENT,
            shizukuRunning = true,
            shizukuPermissionGranted = false,
            hasRecordAudio = false,
            hasBluetoothConnect = false
        )
    )
}

@Preview(showBackground = true, widthDp = 840, heightDp = 600, name = "Adaptive Wide + Custom EQ")
@Composable
internal fun SenderHomeWideCustomEqPreview() {
    SenderPreviewWrapper(
        PhoneSenderUiState(
            isStreaming = true,
            statusBanner = "Connected to Living Room TV",
            connectedReceiverName = "Living Room TV",
            latencyProfile = LatencyProfile.VIDEO,
            videoSyncOffsetMs = 30,
            customEqEnabled = true,
            customEqBandsDb = listOf(4.5f, 1.5f, -2.0f, 3.0f, 5.5f),
            tvSleepTimerMinutes = 30,
            tvSleepRemainingSec = 1750,
            hasRecordAudio = true,
            hasBluetoothConnect = true,
            hasPostNotifications = true,
            hasNotificationListenerAccess = true,
            hasBatteryExemption = true,
            nowPlaying = NowPlayingPayload(
                title = "Midnight City",
                artist = "M83",
                appLabel = "YouTube Music",
                mediaKind = MediaKind.MUSIC,
                isPlaying = true,
                positionMs = 84_000L,
                durationMs = 243_000L,
                supportsSeek = true
            ),
            diagnostics = PhoneDiagnosticsUi(
                transportName = "LAN TCP",
                codecName = "PCM 10ms",
                receiverBufferMs = 70,
                rttMs = 9L
            )
        )
    )
}

@Preview(showBackground = true, widthDp = 412, heightDp = 680, name = "Support Project Dialog")
@Composable
internal fun SupportProjectDialogPreview() {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color(0xFF6FB3A0),
            onPrimary = Color(0xFF0A1C17),
            background = Color(0xFF121417),
            surface = Color(0xFF181B1F),
            surfaceContainerLow = Color(0xFF16191D)
        )
    ) {
        SupportProjectDialog(onDismiss = {})
    }
}

@Preview(showBackground = true, widthDp = 412, heightDp = 480, name = "Custom EQ 5-Band Panel")
@Composable
internal fun CustomEqPanelPreview() {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color(0xFF6FB3A0),
            onPrimary = Color(0xFF0A1C17),
            background = Color(0xFF121417),
            surface = Color(0xFF181B1F),
            surfaceContainerLow = Color(0xFF16191D)
        )
    ) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Box(modifier = Modifier.padding(16.dp)) {
                CustomEqBandsPanel(
                    bandsDb = listOf(4.5f, 1.5f, -2.0f, 3.0f, 5.5f),
                    onBandChanged = { _, _ -> },
                    onResetBands = {}
                )
            }
        }
    }
}
