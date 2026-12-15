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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Icon
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ilya.tvstream.receiver.R
import com.ilya.tvstream.receiver.service.TvReceiverUiState

@Composable
fun TvPermissionsDialog(
    state: TvReceiverUiState,
    palette: TvExpressivePalette = TvExpressivePalette.Default,
    onGrantNeeded: () -> Unit,
    onSkipWifiOnly: () -> Unit,
    onOpenInstallSettings: () -> Unit = {},
    onClose: () -> Unit = onSkipWifiOnly,
    backEnabled: Boolean = true
) {
    val hasBtAll = state.hasBluetoothConnectPermission && state.hasBluetoothAdvertisePermission
    val hasRuntimeMissing = !hasBtAll || !state.hasPostNotificationsPermission
    val primaryFocusRequester = remember { FocusRequester() }
    val skipFocusRequester = remember { FocusRequester() }

    LaunchedEffect(backEnabled, hasRuntimeMissing) {
        if (backEnabled) {
            runCatching {
                if (hasRuntimeMissing) {
                    primaryFocusRequester.requestFocus()
                } else {
                    skipFocusRequester.requestFocus()
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .overlayBackModifier(enabled = backEnabled, onDismiss = onClose)
            .background(Color.Black.copy(alpha = 0.80f))
            .padding(horizontal = 44.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 780.dp)
                .fillMaxWidth()
                .focusGroup()
                .testTag("tv_permissions_dialog")
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xFF171A1E))
                .border(1.dp, Color(0xFF2B313A), RoundedCornerShape(24.dp))
                .padding(horizontal = 22.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ProvideTextStyle(TvThemeTokens.Typography.labelLarge) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.tv_perm_dialog_title),
                        color = Color(0xFFEDEFEA),
                        style = TvThemeTokens.Typography.titleLarge
                    )
                    Text(
                        text = stringResource(R.string.tv_perm_dialog_subtitle),
                        color = Color(0xFF9AA2AB),
                        fontSize = 13.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    TvPermItemRow(
                        icon = Icons.Rounded.Lan,
                        title = stringResource(R.string.tv_perm_wifi_title),
                        description = stringResource(R.string.tv_perm_wifi_desc),
                        statusText = stringResource(R.string.tv_perm_status_ready),
                        isPositive = true,
                        modifier = Modifier.testTag("tv_perm_row_wifi")
                    )
                    TvPermItemRow(
                        icon = Icons.Rounded.Bluetooth,
                        title = stringResource(R.string.tv_perm_bt_title),
                        description = stringResource(R.string.tv_perm_bt_desc),
                        statusText = stringResource(
                            if (hasBtAll) R.string.tv_perm_status_granted else R.string.tv_perm_status_optional
                        ),
                        isPositive = hasBtAll,
                        modifier = Modifier.testTag("tv_perm_row_bt")
                    )
                    TvPermItemRow(
                        icon = Icons.Rounded.Notifications,
                        title = stringResource(R.string.tv_perm_notif_title),
                        description = stringResource(R.string.tv_perm_notif_desc),
                        statusText = stringResource(
                            if (state.hasPostNotificationsPermission) {
                                R.string.tv_perm_status_granted
                            } else {
                                R.string.tv_perm_status_missing
                            }
                        ),
                        isPositive = state.hasPostNotificationsPermission,
                        modifier = Modifier.testTag("tv_perm_row_notifications")
                    )
                    TvPermItemRow(
                        icon = Icons.Rounded.SystemUpdate,
                        title = stringResource(R.string.tv_perm_install_title),
                        description = stringResource(R.string.tv_perm_install_desc),
                        statusText = stringResource(
                            if (state.canInstallUpdatesPermission) {
                                R.string.tv_perm_status_granted
                            } else {
                                R.string.tv_perm_status_later
                            }
                        ),
                        isPositive = state.canInstallUpdatesPermission,
                        actionButton = if (!state.canInstallUpdatesPermission) {
                            {
                                ExpressiveFocusButton(
                                    onClick = onOpenInstallSettings,
                                    accent = palette.accent,
                                    onAccent = palette.onAccent,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    modifier = Modifier.testTag("tv_perm_install_settings_btn")
                                ) {
                                    Text(
                                        text = stringResource(R.string.tv_perm_open_install_settings),
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        } else {
                            null
                        },
                        modifier = Modifier.testTag("tv_perm_row_install")
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ExpressiveFocusButton(
                        onClick = onSkipWifiOnly,
                        accent = palette.accent,
                        onAccent = palette.onAccent,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        modifier = Modifier
                            .focusRequester(skipFocusRequester)
                            .testTag("tv_perm_skip_wifi_btn")
                    ) {
                        Text(
                            text = stringResource(
                                if (hasRuntimeMissing) R.string.tv_perm_skip_wifi_only else R.string.tv_action_close
                            ),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }

                    if (hasRuntimeMissing) {
                        ExpressiveFocusButton(
                            onClick = onGrantNeeded,
                            isPrimary = true,
                            accent = palette.accent,
                            onAccent = palette.onAccent,
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                            modifier = Modifier
                                .focusRequester(primaryFocusRequester)
                                .testTag("tv_perm_grant_needed_btn")
                        ) {
                            Text(
                                text = stringResource(R.string.tv_perm_grant_needed),
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TvPermItemRow(
    icon: ImageVector,
    title: String,
    description: String,
    statusText: String,
    isPositive: Boolean,
    actionButton: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val badgeBg = if (isPositive) Color(0xFF1A3A31) else Color(0xFF282D34)
    val badgeFg = if (isPositive) Color(0xFF83DEC2) else Color(0xFFC5CCD4)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF20242A))
            .padding(horizontal = 14.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (isPositive) Color(0xFF6FB3A0) else Color(0xFF9AA2AB),
            modifier = Modifier.size(22.dp)
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                color = Color(0xFFEDEFEA),
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = description,
                color = Color(0xFF9AA2AB),
                fontSize = 12.sp,
                lineHeight = 15.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            actionButton?.invoke()
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(badgeBg)
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = if (isPositive) "✓ $statusText" else statusText,
                    color = badgeFg,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}
