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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ilya.tvstream.receiver.R
import com.ilya.tvstream.receiver.service.TvPromptKind
import com.ilya.tvstream.receiver.service.TakeoverPromptUi
import com.ilya.tvstream.receiver.service.TvReceiverUiState

@Composable
fun IdleReadyScreen(
    state: TvReceiverUiState,
    onRequestPermissions: () -> Unit,
    onMakeBtDiscoverable: () -> Unit,
    onOpenSettings: () -> Unit,
    shouldRequestFocus: Boolean = false
) {
    val settingsFocus = remember { FocusRequester() }
    LaunchedEffect(shouldRequestFocus) {
        if (shouldRequestFocus) {
            runCatching { settingsFocus.requestFocus() }
        }
    }
    val bg = if (state.pureOledBackground) {
        Brush.verticalGradient(listOf(Color.Black, Color.Black))
    } else {
        Brush.verticalGradient(listOf(Color(0xFF141619), Color(0xFF0E1013)))
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bg)
            .padding(horizontal = 56.dp, vertical = 40.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.78f)
                .clip(RoundedCornerShape(28.dp))
                .background(Color(0xFF1A1D21))
                .border(1.dp, Color(0xFF2B313A), RoundedCornerShape(28.dp))
                .padding(36.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 20.dp)) {
                    Text(
                        text = stringResource(R.string.app_name),
                        color = Color(0xFF6FB3A0),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = stringResource(R.string.tv_idle_title),
                        color = Color(0xFFEDEFEA),
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ExpressiveFocusButton(
                        onClick = onMakeBtDiscoverable,
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp)
                    ) {
                        Icon(Icons.Rounded.Bluetooth, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.tv_action_bt_discoverable), fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                    }

                    ExpressiveFocusButton(
                        onClick = onOpenSettings,
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                        modifier = Modifier.focusRequester(settingsFocus)
                    ) {
                        Icon(Icons.Rounded.Tune, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.tv_action_settings), fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                InfoBox(
                    icon = Icons.Rounded.Bluetooth,
                    title = stringResource(R.string.tv_idle_bt_name),
                    value = state.btAdapterName,
                    subtitle = if (state.pairedPhones.isNotEmpty()) {
                        stringResource(R.string.tv_idle_paired, state.pairedPhones.joinToString(", "))
                    } else {
                        stringResource(R.string.tv_idle_bt_subtitle)
                    },
                    modifier = Modifier.weight(1f)
                )
                InfoBox(
                    icon = Icons.Rounded.Lan,
                    title = stringResource(R.string.tv_idle_lan_ip),
                    value = state.lanIpAddress?.let { "$it:${state.lanPort}" } ?: stringResource(R.string.tv_idle_none_paired),
                    subtitle = stringResource(R.string.tv_idle_lan_subtitle, state.lanPort),
                    modifier = Modifier.weight(1f)
                )
            }

            if (!state.hasBluetoothConnectPermission) {
                ExpressiveFocusButton(
                    onClick = onRequestPermissions,
                    isPrimary = true,
                    accent = Color(0xFF6FB3A0),
                    onAccent = Color(0xFF0A1C17)
                ) {
                    Text(stringResource(R.string.tv_action_grant_bt), fontWeight = FontWeight.Bold, fontSize = 16.sp)
                }
            }

            val decoderStatus = state.diagnostics.opusDecoderStatus.ifBlank {
                stringResource(R.string.tv_diag_checking)
            }
            Text(
                text = stringResource(R.string.tv_idle_hint, decoderStatus),
                color = Color(0xFF9AA2AB),
                fontSize = 14.sp
            )
        }
    }
}

@Composable
private fun InfoBox(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    value: String,
    subtitle: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .background(Color(0xFF20242A))
            .border(1.dp, Color(0xFF2C323B), RoundedCornerShape(20.dp))
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(icon, contentDescription = null, tint = Color(0xFF6FB3A0), modifier = Modifier.size(20.dp))
            Text(title, color = Color(0xFF6FB3A0), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
        Text(value, color = Color(0xFFEDEFEA), fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text(subtitle, color = Color(0xFF9AA2AB), fontSize = 13.sp, lineHeight = 18.sp)
    }
}

@Composable
fun TakeoverBanner(
    prompt: TakeoverPromptUi,
    palette: TvExpressivePalette,
    onAccept: () -> Unit,
    onReject: () -> Unit
) {
    val acceptFocus = remember { FocusRequester() }
    LaunchedEffect(prompt.pendingDeviceName, prompt.kind) {
        runCatching { acceptFocus.requestFocus() }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .overlayBackModifier(onDismiss = onReject)
            .padding(top = 36.dp, end = 52.dp),
        contentAlignment = Alignment.TopEnd
    ) {
        Column(
            modifier = Modifier
                .focusGroup()
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xFF1A1D21))
                .border(2.dp, palette.accent, RoundedCornerShape(24.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val isTrustPrompt = prompt.kind == TvPromptKind.TRUST_NEW_LAN_DEVICE
            Text(
                text = if (isTrustPrompt) {
                    stringResource(R.string.tv_trust_incoming, prompt.pendingDeviceName)
                } else {
                    stringResource(R.string.tv_takeover_incoming, prompt.pendingDeviceName)
                },
                color = Color(0xFFEDEFEA),
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = if (isTrustPrompt) {
                    stringResource(R.string.tv_trust_prompt, prompt.remainingSec)
                } else {
                    stringResource(R.string.tv_takeover_prompt, prompt.remainingSec)
                },
                color = Color(0xFF9AA2AB),
                fontSize = 14.sp
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ExpressiveFocusButton(
                    onClick = onAccept,
                    isPrimary = true,
                    accent = palette.accent,
                    onAccent = palette.onAccent,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    modifier = Modifier.focusRequester(acceptFocus)
                ) {
                    Text(
                        if (isTrustPrompt) stringResource(R.string.tv_trust_accept) else stringResource(R.string.tv_takeover_accept),
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                ExpressiveFocusButton(
                    onClick = onReject,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    Text(
                        if (isTrustPrompt) stringResource(R.string.tv_trust_reject) else stringResource(R.string.tv_takeover_reject),
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}
