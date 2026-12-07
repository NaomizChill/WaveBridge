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
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Analytics
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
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
import com.ilya.tvstream.sender.service.CaptureModePreference
import com.ilya.tvstream.sender.service.PairedTvTarget
import com.ilya.tvstream.sender.service.PhoneDiagnosticsUi
import com.ilya.tvstream.sender.service.PhoneSenderUiState
import com.ilya.tvstream.sender.service.TransportPreference
import com.ilya.tvstream.shared.lyrics.LrcParser
import com.ilya.tvstream.shared.protocol.AudioQualityPolicy
import com.ilya.tvstream.shared.protocol.EqPreset
import com.ilya.tvstream.shared.protocol.LatencyProfile
import com.ilya.tvstream.shared.protocol.LyricsPayload
import com.ilya.tvstream.shared.protocol.LyricsStatus
import com.ilya.tvstream.shared.protocol.MediaKind
import com.ilya.tvstream.shared.protocol.NowPlayingPayload
import com.ilya.tvstream.shared.protocol.TvVolumeMode
import com.ilya.tvstream.shared.ui.WaveProgressMath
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
    realtimeClockMs: () -> Long = { SystemClock.elapsedRealtime() }
) {
    val context = LocalContext.current
    val readinessKey = SenderUiFormatter.readinessKey(state)
    val readiness = remember(readinessKey, context) { SenderUiFormatter.evaluateReadiness(readinessKey, context) }
    val scroll = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .verticalScroll(scroll)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Top App Bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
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
                            state.diagnostics.transportName.ifBlank { stringResource(R.string.phone_diag_not_connected) }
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
                                key = { idx, target -> target.btAddress ?: target.lastLanIp ?: idx }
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

        // Now Playing Mirror Card
        state.nowPlaying?.let { np ->
            val lyricsAudioDelayMs = if (state.isStreaming) {
                LrcParser.computeAudioOutputDelayMs(
                    jitterBufferMs = state.diagnostics.receiverBufferMs,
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
                realtimeClockMs = realtimeClockMs
            )
        }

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
                            selected = state.eqPreset == preset,
                            onClick = { onSelectEqPreset(preset) },
                            label = { Text(label) }
                        )
                    }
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

        // Voluntary Project Support Card
        Card(
            onClick = { openSupportDonationUrl(context) },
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
private fun SwitchSettingRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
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
            onCheckedChange = onCheckedChange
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
    realtimeClockMs: () -> Long
) {
    var lyricsExpanded by remember { mutableStateOf(false) }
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
