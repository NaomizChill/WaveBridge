package com.ilya.tvstream.receiver.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.ilya.tvstream.receiver.R
import com.ilya.tvstream.receiver.service.LyricsFontSize
import com.ilya.tvstream.shared.protocol.AudioQualityPolicy
import com.ilya.tvstream.receiver.service.TvReceiverUiState
import com.ilya.tvstream.shared.protocol.EqPreset
import com.ilya.tvstream.shared.protocol.LatencyProfile
import com.ilya.tvstream.shared.protocol.StereoBalancePolicy
import com.ilya.tvstream.shared.protocol.TvVolumeMode
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * In-tree focus-trapped Bottom Drawer navigable strictly with Android TV D-pad + Back.
 */
@Composable
fun QuickSettingsDrawer(
    state: TvReceiverUiState,
    palette: TvExpressivePalette,
    onSelectEq: (EqPreset) -> Unit,
    onSelectLatency: (LatencyProfile) -> Unit,
    onToggleNightDrc: (Boolean) -> Unit,
    onToggleLoudness: (Boolean) -> Unit,
    onTogglePureOled: () -> Unit,
    onToggleToslinkKeepAlive: () -> Unit,
    onSetSleepTimer: (Int?) -> Unit,
    onEnableAmbient: () -> Unit,
    onClose: () -> Unit,
    backEnabled: Boolean = true,
    onSelectBitrate: (Int) -> Unit = {},
    onToggleAutoAmbient: () -> Unit = {},
    onSelectVolumeMode: (TvVolumeMode) -> Unit = {},
    onAdjustVolume: (Int) -> Unit = {},
    onToggleVolumeMute: () -> Unit = {},
    onReturnAudioToPhone: () -> Unit = {},
    onSelectCustomEq: () -> Unit = {},
    onCycleLyricsFontSize: () -> Unit = {},
    onForgetTrustedPhones: () -> Unit = {},
    onToggleMono: (Boolean) -> Unit = {},
    onStepBalance: (Float, Boolean) -> Unit = { _, _ -> },
    onToggleAutoLeveler: (Boolean) -> Unit = {},
    otaUpdateAvailableTag: String? = null,
    onOpenOtaDialog: () -> Unit = {}
) {
    val firstFocus = remember { FocusRequester() }
    val cancelForgetFocus = remember { FocusRequester() }
    var confirmingForget by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(backEnabled, confirmingForget) {
        if (backEnabled && !confirmingForget) {
            runCatching { firstFocus.requestFocus() }
        } else if (confirmingForget) {
            runCatching { cancelForgetFocus.requestFocus() }
        }
    }

    val onLabel = stringResource(R.string.tv_toggle_on)
    val offLabel = stringResource(R.string.tv_toggle_off)
    val selectedRate = AudioQualityPolicy.normalizeBitrateSelection(state.bitrateKbps)
    val lyricsSizeLabel = when (state.lyricsFontSize) {
        LyricsFontSize.COMPACT -> stringResource(R.string.tv_lyrics_size_compact)
        LyricsFontSize.NORMAL -> stringResource(R.string.tv_lyrics_size_normal)
        LyricsFontSize.LARGE -> stringResource(R.string.tv_lyrics_size_large)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .overlayBackModifier(enabled = backEnabled && !confirmingForget, onDismiss = onClose)
            .background(Color.Black.copy(alpha = 0.72f))
            .padding(horizontal = 36.dp, vertical = 14.dp),
        contentAlignment = Alignment.BottomCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .focusProperties { canFocus = !confirmingForget }
                .focusGroup()
                .testTag("tv_quick_settings_drawer")
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xFF171A1E))
                .border(1.dp, Color(0xFF2B313A), RoundedCornerShape(24.dp))
                .padding(horizontal = 18.dp, vertical = 12.dp)
        ) {
            ProvideTextStyle(TvThemeTokens.Typography.labelLarge) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.tv_drawer_title),
                        color = Color(0xFFEDEFEA),
                        style = TvThemeTokens.Typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(end = 8.dp)
                    )
                    ExpressiveFocusButton(
                        onClick = onOpenOtaDialog,
                        isPrimary = otaUpdateAvailableTag != null,
                        accent = palette.accent,
                        onAccent = palette.onAccent,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
                        modifier = Modifier.testTag("tv_drawer_ota_button")
                    ) {
                        Text(
                            text = otaUpdateAvailableTag?.let {
                                stringResource(R.string.tv_ota_badge_available, it)
                            } ?: stringResource(R.string.tv_ota_check_button),
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    if (state.isConnected) {
                        ExpressiveFocusButton(
                            onClick = {
                                onClose()
                                onReturnAudioToPhone()
                            },
                            accent = palette.accent,
                            onAccent = palette.onAccent,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp),
                            modifier = Modifier.testTag("tv_drawer_return_audio")
                        ) {
                            val sourceUi = remember(state.connectedSourcePlatform) {
                                TvSourceDeviceUi.resolve(state.connectedSourcePlatform)
                            }
                            Text(
                                text = stringResource(sourceUi.drawerReturnAudioRes),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    ExpressiveFocusButton(
                        onClick = onClose,
                        accent = palette.accent,
                        onAccent = palette.onAccent,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp)
                    ) {
                        Text(stringResource(R.string.tv_drawer_close_back), maxLines = 1, softWrap = false)
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // Col 1: EQ & Night Mode
                    DrawerColumn(stringResource(R.string.tv_drawer_section_eq), palette.accent, Modifier.weight(0.76f)) {
                        DrawerChoice(
                            stringResource(R.string.tv_eq_original),
                            !state.customEqEnabled && state.eqPreset == EqPreset.ORIGINAL,
                            palette,
                            Modifier.focusRequester(firstFocus)
                        ) {
                            onSelectEq(EqPreset.ORIGINAL)
                        }
                        DrawerChoice(
                            stringResource(R.string.tv_eq_warm_bass),
                            !state.customEqEnabled && state.eqPreset == EqPreset.WARM_BASS,
                            palette
                        ) {
                            onSelectEq(EqPreset.WARM_BASS)
                        }
                        DrawerChoice(
                            stringResource(R.string.tv_eq_voice),
                            !state.customEqEnabled && state.eqPreset == EqPreset.CLEAR_SPEECH,
                            palette
                        ) {
                            onSelectEq(EqPreset.CLEAR_SPEECH)
                        }
                        DrawerChoice(
                            stringResource(R.string.tv_eq_night),
                            !state.customEqEnabled && state.eqPreset == EqPreset.NIGHT_EQ,
                            palette
                        ) {
                            onSelectEq(EqPreset.NIGHT_EQ)
                        }
                        DrawerChoice(
                            label = stringResource(R.string.tv_eq_custom),
                            selected = state.customEqEnabled,
                            palette = palette,
                            modifier = Modifier.testTag("tv_drawer_eq_custom")
                        ) {
                            onSelectCustomEq()
                        }
                        DrawerChoice(
                            stringResource(R.string.tv_drawer_night_drc, if (state.nightModeDrcEnabled) onLabel else offLabel),
                            state.nightModeDrcEnabled,
                            palette
                        ) {
                            onToggleNightDrc(!state.nightModeDrcEnabled)
                        }
                    }

                    // Col 2: Latency, Opus Bitrate & Audio/Display Flags
                    DrawerColumn(stringResource(R.string.tv_drawer_section_profile), palette.accent, Modifier.weight(1.32f)) {
                        DrawerChoice(stringResource(R.string.tv_profile_music), state.latencyProfile == LatencyProfile.MUSIC, palette) {
                            onSelectLatency(LatencyProfile.MUSIC)
                        }
                        DrawerChoice(stringResource(R.string.tv_profile_video), state.latencyProfile == LatencyProfile.VIDEO, palette) {
                            onSelectLatency(LatencyProfile.VIDEO)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            AudioQualityPolicy.SUPPORTED_BITRATES_KBPS.forEach { kbps ->
                                val isLossless = AudioQualityPolicy.isLosslessSelected(kbps)
                                val chipLabel = if (isLossless) {
                                    stringResource(R.string.tv_bitrate_lossless)
                                } else {
                                    "${kbps}k"
                                }
                                ExpressiveFocusButton(
                                    onClick = { onSelectBitrate(kbps) },
                                    isPrimary = selectedRate == kbps,
                                    accent = palette.accent,
                                    onAccent = palette.onAccent,
                                    cornerRadius = 10.dp,
                                    contentPadding = PaddingValues(horizontal = 2.dp, vertical = 6.dp),
                                    modifier = Modifier.weight(if (isLossless) 1.54f else 0.82f)
                                ) {
                                    Text(
                                        text = chipLabel,
                                        maxLines = 1,
                                        softWrap = false,
                                        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                                    )
                                }
                            }
                        }
                        DrawerChoice(
                            stringResource(R.string.tv_drawer_loudness, if (state.loudnessEnabled) onLabel else offLabel),
                            state.loudnessEnabled,
                            palette
                        ) {
                            onToggleLoudness(!state.loudnessEnabled)
                        }
                        DrawerChoice(
                            stringResource(R.string.tv_drawer_toslink, if (state.toslinkKeepAliveEnabled) onLabel else offLabel),
                            state.toslinkKeepAliveEnabled,
                            palette
                        ) {
                            onToggleToslinkKeepAlive()
                        }
                        DrawerChoice(
                            stringResource(R.string.tv_drawer_oled_bg, if (state.pureOledBackground) onLabel else offLabel),
                            state.pureOledBackground,
                            palette
                        ) {
                            onTogglePureOled()
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            DrawerChoice(
                                label = stringResource(R.string.tv_drawer_mono, if (state.monoEnabled) onLabel else offLabel),
                                selected = state.monoEnabled,
                                palette = palette,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("tv_drawer_mono")
                            ) {
                                onToggleMono(!state.monoEnabled)
                            }
                            DrawerChoice(
                                label = stringResource(R.string.tv_drawer_auto_leveler, if (state.autoLevelerEnabled) onLabel else offLabel),
                                selected = state.autoLevelerEnabled,
                                palette = palette,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("tv_drawer_auto_leveler")
                            ) {
                                onToggleAutoLeveler(!state.autoLevelerEnabled)
                            }
                        }
                    }

                    // Col 3: Auto-OLED, Sleep Timer & Manual Ambient Clock
                    DrawerColumn(stringResource(R.string.tv_drawer_section_effects), palette.accent, Modifier.weight(0.94f)) {
                        DrawerChoice(
                            stringResource(R.string.tv_drawer_auto_ambient, if (state.autoAmbientEnabled) onLabel else offLabel),
                            state.autoAmbientEnabled,
                            palette
                        ) {
                            onToggleAutoAmbient()
                        }
                        val sleepOffLabel = if (state.sleepTimerMinutes != null && state.sleepRemainingSec > 0) {
                            stringResource(
                                R.string.tv_drawer_sleep_active,
                                TvPlaybackFormatter.formatTimestampMs(state.sleepRemainingSec * 1000L)
                            )
                        } else {
                            stringResource(R.string.tv_drawer_sleep_off)
                        }
                        DrawerChoice(sleepOffLabel, state.sleepTimerMinutes == null, palette, tabularNumbers = true) {
                            onSetSleepTimer(null)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(
                                15 to stringResource(R.string.tv_drawer_sleep_15),
                                30 to stringResource(R.string.tv_drawer_sleep_30),
                                60 to stringResource(R.string.tv_drawer_sleep_60)
                            ).forEach { (mins, label) ->
                                val selected = state.sleepTimerMinutes == mins
                                ExpressiveFocusButton(
                                    onClick = { onSetSleepTimer(mins) },
                                    isPrimary = selected,
                                    accent = palette.accent,
                                    onAccent = palette.onAccent,
                                    cornerRadius = 10.dp,
                                    contentPadding = PaddingValues(horizontal = 3.dp, vertical = 7.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(
                                        text = label,
                                        maxLines = 1,
                                        softWrap = false,
                                        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                                    )
                                }
                            }
                        }
                        DrawerChoice(stringResource(R.string.tv_drawer_oled_now), false, palette) {
                            onClose()
                            onEnableAmbient()
                        }
                        DrawerChoice(
                            label = stringResource(R.string.tv_drawer_lyrics_size, lyricsSizeLabel),
                            selected = state.lyricsFontSize != LyricsFontSize.NORMAL,
                            palette = palette,
                            modifier = Modifier.testTag("tv_drawer_lyrics_size")
                        ) {
                            onCycleLyricsFontSize()
                        }
                        DrawerChoice(
                            label = stringResource(R.string.tv_drawer_forget_phones),
                            selected = false,
                            palette = palette,
                            modifier = Modifier.testTag("tv_drawer_forget_phones")
                        ) {
                            confirmingForget = true
                        }
                    }

                    // Col 4: Dual-Mode Output Volume & Telemetry
                    Column(
                        modifier = Modifier.weight(0.98f),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        DrawerColumn(stringResource(R.string.tv_drawer_section_volume), palette.accent, Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                ExpressiveFocusButton(
                                    onClick = { onSelectVolumeMode(TvVolumeMode.STREAM_GAIN) },
                                    isPrimary = state.volumeMode == TvVolumeMode.STREAM_GAIN,
                                    accent = palette.accent,
                                    onAccent = palette.onAccent,
                                    cornerRadius = 10.dp,
                                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 7.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(
                                        stringResource(R.string.tv_drawer_volume_mode_stream),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                ExpressiveFocusButton(
                                    onClick = { onSelectVolumeMode(TvVolumeMode.SYSTEM) },
                                    isPrimary = state.volumeMode == TvVolumeMode.SYSTEM,
                                    accent = palette.accent,
                                    onAccent = palette.onAccent,
                                    cornerRadius = 10.dp,
                                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 7.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(
                                        stringResource(R.string.tv_drawer_volume_mode_system),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                ExpressiveFocusButton(
                                    onClick = { onAdjustVolume(-5) },
                                    cornerRadius = 10.dp,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 7.dp)
                                ) {
                                    Text(
                                        text = stringResource(R.string.tv_drawer_volume_down),
                                        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                                    )
                                }
                                Text(
                                    text = "${state.volumePercent}%",
                                    color = if (state.volumeMuted) Color(0xFF9AA2AB) else Color(0xFFEDEFEA),
                                    textAlign = TextAlign.Center,
                                    style = TvThemeTokens.Typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                                    modifier = Modifier.weight(1f)
                                )
                                ExpressiveFocusButton(
                                    onClick = { onAdjustVolume(5) },
                                    cornerRadius = 10.dp,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 7.dp)
                                ) {
                                    Text(
                                        text = stringResource(R.string.tv_drawer_volume_up),
                                        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                                    )
                                }
                            }
                            DrawerChoice(
                                if (state.volumeMuted) stringResource(R.string.tv_drawer_volume_mute_on)
                                else stringResource(R.string.tv_drawer_volume_mute_off),
                                state.volumeMuted,
                                palette
                            ) {
                                onToggleVolumeMute()
                            }
                            val bal = StereoBalancePolicy.clamp(state.balance)
                            val balPct = (abs(bal) * 100f).roundToInt()
                            val balLabel = when {
                                abs(bal) < 0.01f -> stringResource(R.string.tv_drawer_balance_center)
                                bal < 0f -> stringResource(R.string.tv_drawer_balance_left, balPct)
                                else -> stringResource(R.string.tv_drawer_balance_right, balPct)
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                ExpressiveFocusButton(
                                    onClick = { onStepBalance(-StereoBalancePolicy.STEP_BALANCE, false) },
                                    cornerRadius = 10.dp,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 5.dp),
                                    modifier = Modifier.testTag("tv_drawer_balance_left")
                                ) {
                                    Text("L", maxLines = 1, softWrap = false)
                                }
                                ExpressiveFocusButton(
                                    onClick = { onStepBalance(0f, true) },
                                    isPrimary = abs(bal) >= 0.01f,
                                    accent = palette.accent,
                                    onAccent = palette.onAccent,
                                    cornerRadius = 10.dp,
                                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 5.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("tv_drawer_balance_reset")
                                ) {
                                    Text(
                                        text = balLabel,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                                    )
                                }
                                ExpressiveFocusButton(
                                    onClick = { onStepBalance(StereoBalancePolicy.STEP_BALANCE, false) },
                                    cornerRadius = 10.dp,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 5.dp),
                                    modifier = Modifier.testTag("tv_drawer_balance_right")
                                ) {
                                    Text("R", maxLines = 1, softWrap = false)
                                }
                            }
                            if (state.systemVolumeFixed && state.volumeMode == TvVolumeMode.SYSTEM) {
                                Text(
                                    text = stringResource(R.string.tv_drawer_volume_fixed_badge),
                                    color = palette.accent,
                                    style = LocalTextStyle.current
                                )
                            }
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color(0xFF20242A))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            DiagLine(
                                stringResource(R.string.tv_diag_transport),
                                tvTransportDisplayLabel(state.diagnostics.transportName)
                            )
                            DiagLine(stringResource(R.string.tv_diag_buffer), "${state.diagnostics.jitterBufferMs} / ${state.diagnostics.targetBufferMs} ms")
                            DiagLine(stringResource(R.string.tv_diag_drops), "${state.diagnostics.lateDrops} / ${state.diagnostics.concealedFrames}")
                            DiagLine(stringResource(R.string.tv_diag_underruns), "${state.diagnostics.underruns} / ${state.diagnostics.driftAdjustments}")
                            DiagLine(stringResource(R.string.tv_diag_rtt), "${state.diagnostics.rttMs} ms")
                        }
                    }
                }
            }
        }

        if (confirmingForget) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .overlayBackModifier(enabled = true) { confirmingForget = false }
                    .background(Color.Black.copy(alpha = 0.65f)),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth(0.55f)
                        .focusGroup()
                        .testTag("tv_drawer_forget_dialog")
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0xFF1A1D21))
                        .border(1.5.dp, palette.accent, RoundedCornerShape(20.dp))
                        .padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = stringResource(R.string.tv_drawer_forget_confirm_title),
                        color = Color(0xFFEDEFEA),
                        style = TvThemeTokens.Typography.titleLarge
                    )
                    Text(
                        text = stringResource(R.string.tv_drawer_forget_confirm_body),
                        color = Color(0xFF9AA2AB),
                        style = TvThemeTokens.Typography.labelLarge
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        ExpressiveFocusButton(
                            onClick = { confirmingForget = false },
                            isPrimary = true,
                            accent = palette.accent,
                            onAccent = palette.onAccent,
                            modifier = Modifier
                                .weight(1f)
                                .focusRequester(cancelForgetFocus)
                                .testTag("tv_drawer_forget_cancel")
                        ) {
                            Text(stringResource(R.string.tv_action_cancel), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        ExpressiveFocusButton(
                            onClick = {
                                confirmingForget = false
                                onForgetTrustedPhones()
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("tv_drawer_forget_confirm")
                        ) {
                            Text(
                                stringResource(R.string.tv_action_forget),
                                color = Color(0xFFF87171),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DrawerColumn(
    title: String,
    accent: Color,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF20242A))
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Text(
            text = title,
            color = accent,
            style = TvThemeTokens.Typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        content()
    }
}

@Composable
private fun DrawerChoice(
    label: String,
    selected: Boolean,
    palette: TvExpressivePalette,
    modifier: Modifier = Modifier,
    tabularNumbers: Boolean = false,
    onClick: () -> Unit
) {
    ExpressiveFocusButton(
        onClick = onClick,
        isPrimary = selected,
        accent = palette.accent,
        onAccent = palette.onAccent,
        cornerRadius = 11.dp,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        val baseStyle = LocalTextStyle.current
        Text(
            text = if (selected) "✓ $label" else label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = if (tabularNumbers) baseStyle.copy(fontFeatureSettings = "tnum") else baseStyle,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun DiagLine(k: String, v: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = k, color = Color(0xFFA1A1AA))
        Text(
            text = v,
            color = Color(0xFFEDEFEA),
            textAlign = TextAlign.End,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
            modifier = Modifier.weight(1f)
        )
    }
}

@Preview(name = "QuickSettingsDrawer DE", widthDp = 960, heightDp = 540, locale = "de", showBackground = true)
@Composable
private fun QuickSettingsDrawerGermanPreview() {
    WaveBridgeTvTheme {
        QuickSettingsDrawer(
            state = TvReceiverUiState(
                isConnected = true,
                connectedDeviceName = "Pixel 9 Pro",
                customEqEnabled = true
            ),
            palette = TvExpressivePalette.Default,
            onSelectEq = {},
            onSelectLatency = {},
            onToggleNightDrc = {},
            onToggleLoudness = {},
            onTogglePureOled = {},
            onToggleToslinkKeepAlive = {},
            onSetSleepTimer = {},
            onEnableAmbient = {},
            otaUpdateAvailableTag = "v1.2.0",
            onClose = {}
        )
    }
}

@Preview(name = "QuickSettingsDrawer pt-BR", widthDp = 960, heightDp = 540, locale = "pt-rBR", showBackground = true)
@Composable
private fun QuickSettingsDrawerPtBrPreview() {
    WaveBridgeTvTheme {
        QuickSettingsDrawer(
            state = TvReceiverUiState(
                isConnected = true,
                connectedDeviceName = "Pixel 9 Pro",
                customEqEnabled = true
            ),
            palette = TvExpressivePalette.Default,
            onSelectEq = {},
            onSelectLatency = {},
            onToggleNightDrc = {},
            onToggleLoudness = {},
            onTogglePureOled = {},
            onToggleToslinkKeepAlive = {},
            onSetSleepTimer = {},
            onEnableAmbient = {},
            otaUpdateAvailableTag = "v1.2.0",
            onClose = {}
        )
    }
}
