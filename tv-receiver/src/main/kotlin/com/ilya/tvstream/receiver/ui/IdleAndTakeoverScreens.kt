package com.ilya.tvstream.receiver.ui

import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SystemUpdate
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
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ilya.tvstream.receiver.R
import com.ilya.tvstream.receiver.service.TvPromptKind
import com.ilya.tvstream.receiver.service.TakeoverPromptUi
import com.ilya.tvstream.receiver.service.TvReceiverUiState
import com.ilya.tvstream.shared.protocol.WaveBridgeConnectUri

@Composable
fun IdleReadyScreen(
    state: TvReceiverUiState,
    onRequestPermissions: () -> Unit,
    onMakeBtDiscoverable: () -> Unit,
    onOpenSettings: () -> Unit,
    shouldRequestFocus: Boolean = false,
    otaUpdateAvailableTag: String? = null,
    onOpenUpdates: () -> Unit = {},
    onOpenSupport: () -> Unit = {},
    onOpenQrConnect: (String) -> Unit = {},
    primaryFocusRequester: FocusRequester = remember { FocusRequester() }
) {
    LaunchedEffect(shouldRequestFocus) {
        if (shouldRequestFocus) {
            runCatching { primaryFocusRequester.requestFocus() }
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
            .padding(horizontal = 56.dp, vertical = 28.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.88f)
                .clip(RoundedCornerShape(28.dp))
                .background(Color(0xFF1A1D21))
                .border(1.dp, Color(0xFF2B313A), RoundedCornerShape(28.dp))
                .padding(horizontal = 32.dp, vertical = 26.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(modifier = Modifier.fillMaxWidth().testTag("tv_idle_header_col")) {
                    Text(
                        text = stringResource(R.string.app_name),
                        color = Color(0xFF6FB3A0),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = stringResource(R.string.tv_idle_title),
                        color = Color(0xFFEDEFEA),
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ExpressiveFocusButton(
                        onClick = onOpenUpdates,
                        isPrimary = otaUpdateAvailableTag != null,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                        modifier = Modifier.testTag("tv_idle_ota_button")
                    ) {
                        Icon(Icons.Rounded.SystemUpdate, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = otaUpdateAvailableTag?.let {
                                stringResource(R.string.tv_ota_badge_available, it)
                            } ?: stringResource(R.string.tv_ota_check_button),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    ExpressiveFocusButton(
                        onClick = onMakeBtDiscoverable,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)
                    ) {
                        Icon(Icons.Rounded.Bluetooth, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.tv_action_bt_discoverable), fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                    }

                    ExpressiveFocusButton(
                        onClick = onOpenSettings,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                        modifier = Modifier.focusRequester(primaryFocusRequester)
                    ) {
                        Icon(Icons.Rounded.Tune, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.tv_action_settings), fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                    }

                    ExpressiveFocusButton(
                        onClick = onOpenSupport,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                        modifier = Modifier.testTag("tv_idle_support_button")
                    ) {
                        Icon(Icons.Rounded.Favorite, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.tv_action_support),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }

            val connectQrUri = remember(state.lanIpAddress, state.lanPort, state.btAdapterName) {
                state.lanIpAddress?.let { ip ->
                    WaveBridgeConnectUri.buildUri(host = ip, port = state.lanPort, name = state.btAdapterName)
                }
            }
            val connectQrBitmap = remember(connectQrUri) {
                connectQrUri?.let { encodeQrImageBitmap(it, sizePx = 200) }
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
                    modifier = Modifier.weight(0.92f)
                )
                LanEndpointInfoBox(
                    title = stringResource(R.string.tv_idle_lan_ip),
                    value = state.lanIpAddress?.let { "$it:${state.lanPort}" } ?: stringResource(R.string.tv_idle_none_paired),
                    subtitle = stringResource(R.string.tv_idle_lan_subtitle, state.lanPort),
                    qrUri = connectQrUri,
                    qrBitmap = connectQrBitmap,
                    onOpenQrConnect = onOpenQrConnect,
                    modifier = Modifier.weight(1.18f)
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.tv_idle_hint, decoderStatus),
                    color = Color(0xFF9AA2AB),
                    fontSize = 14.sp,
                    modifier = Modifier.weight(1f)
                )
                if (state.hasBluetoothConnectPermission) {
                    Spacer(modifier = Modifier.width(12.dp))
                    ExpressiveFocusButton(
                        onClick = onRequestPermissions,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        modifier = Modifier.testTag("tv_idle_permissions_button")
                    ) {
                        Icon(Icons.Rounded.Security, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.tv_action_permissions),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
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
private fun LanEndpointInfoBox(
    title: String,
    value: String,
    subtitle: String,
    qrUri: String?,
    qrBitmap: androidx.compose.ui.graphics.ImageBitmap?,
    onOpenQrConnect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .background(Color(0xFF20242A))
            .border(1.dp, Color(0xFF2C323B), RoundedCornerShape(20.dp))
            .padding(20.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.Lan, contentDescription = null, tint = Color(0xFF6FB3A0), modifier = Modifier.size(20.dp))
                Text(title, color = Color(0xFF6FB3A0), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
            Text(value, color = Color(0xFFEDEFEA), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(subtitle, color = Color(0xFF9AA2AB), fontSize = 13.sp, lineHeight = 18.sp)
        }

        if (qrUri != null && qrBitmap != null) {
            ExpressiveFocusButton(
                onClick = { onOpenQrConnect(qrUri) },
                cornerRadius = 14.dp,
                contentPadding = PaddingValues(6.dp),
                modifier = Modifier.testTag("tv_idle_qr_card")
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(74.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.White)
                            .padding(3.dp)
                    ) {
                        Image(
                            bitmap = qrBitmap,
                            contentDescription = stringResource(R.string.tv_qr_cd),
                            filterQuality = FilterQuality.None,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    Text(
                        text = stringResource(R.string.tv_qr_card_label),
                        color = Color(0xFF6FB3A0),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
fun TakeoverBanner(
    prompt: TakeoverPromptUi,
    palette: TvExpressivePalette,
    onAccept: () -> Unit,
    onReject: () -> Unit,
    backEnabled: Boolean = true
) {
    val acceptFocus = remember { FocusRequester() }
    LaunchedEffect(prompt.pendingDeviceName, prompt.kind, backEnabled) {
        if (backEnabled) {
            runCatching { acceptFocus.requestFocus() }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.56f))
            .overlayBackModifier(enabled = backEnabled, onDismiss = onReject)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 340.dp, max = 460.dp)
                .testTag("tv_takeover_card")
                .focusGroup()
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xFF1A1D21))
                .border(2.dp, palette.accent, RoundedCornerShape(24.dp))
                .padding(24.dp),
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
