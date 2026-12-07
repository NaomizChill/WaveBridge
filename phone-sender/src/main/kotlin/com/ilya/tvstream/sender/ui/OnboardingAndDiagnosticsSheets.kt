package com.ilya.tvstream.sender.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ilya.tvstream.sender.R
import com.ilya.tvstream.sender.service.PhoneSenderUiState

@Composable
fun PermissionsOnboardingDialog(
    state: PhoneSenderUiState,
    onRequestRuntimePermissions: () -> Unit,
    onOpenNotificationAccess: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit = {},
    onRequestBatteryExemption: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onRequestShizukuPermission: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.phone_perm_sheet_header)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                PermRow(stringResource(R.string.phone_perm_row_mic), state.hasRecordAudio, onRequestRuntimePermissions)
                PermRow(stringResource(R.string.phone_perm_row_bt), state.hasBluetoothConnect, onRequestRuntimePermissions)
                PermRow(stringResource(R.string.phone_perm_row_notif), state.hasPostNotifications, onRequestRuntimePermissions)
                HorizontalDivider()
                PermRow(stringResource(R.string.phone_perm_row_nl), state.hasNotificationListenerAccess, onOpenNotificationAccess)
                PermRow(
                    label = stringResource(R.string.phone_perm_row_a11y_volume),
                    granted = state.hasAccessibilityVolumeAccess,
                    onAction = onOpenAccessibilitySettings,
                    buttonTag = "phone_perm_a11y_grant"
                )
                PermRow(stringResource(R.string.phone_perm_row_shizuku), state.shizukuPermissionGranted, onRequestShizukuPermission)

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = SenderUiFormatter.restrictedSettingsGuideText(context),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedButton(onClick = onOpenAppSettings, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.phone_perm_open_app_info))
                        }
                    }
                }

                HorizontalDivider()
                PermRow(stringResource(R.string.phone_perm_row_battery), state.hasBatteryExemption, onRequestBatteryExemption)
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.phone_action_done)) }
        }
    )
}

@Composable
private fun PermRow(
    label: String,
    granted: Boolean,
    onAction: () -> Unit,
    buttonTag: String? = null
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "${if (granted) "✓" else "•"} $label",
            fontSize = 13.sp,
            fontWeight = if (granted) FontWeight.Normal else FontWeight.SemiBold,
            modifier = Modifier.weight(1f)
        )
        if (!granted) {
            Button(
                onClick = onAction,
                modifier = if (buttonTag != null) Modifier.testTag(buttonTag) else Modifier
            ) {
                Text(stringResource(R.string.phone_action_grant), fontSize = 12.sp)
            }
        } else {
            Text(stringResource(R.string.phone_badge_ok), color = MaterialTheme.colorScheme.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun DiagnosticsDialog(
    state: PhoneSenderUiState,
    onDismiss: () -> Unit
) {
    val d = state.diagnostics
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.phone_diag_sheet_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DiagRow(stringResource(R.string.phone_diag_transport), d.transportName.ifBlank { stringResource(R.string.phone_diag_not_connected) })
                DiagRow(stringResource(R.string.phone_diag_codec), d.codecName)
                DiagRow(stringResource(R.string.phone_diag_bitrate), "${d.bitrateKbps} kbps")
                DiagRow(stringResource(R.string.phone_diag_capture), d.captureActiveLabel.ifBlank { stringResource(R.string.phone_diag_idle) })
                DiagRow(stringResource(R.string.phone_diag_shizuku), d.shizukuStatus.ifBlank { stringResource(R.string.phone_diag_unchecked) })
                DiagRow(stringResource(R.string.phone_diag_buffer), stringResource(R.string.phone_diag_value_ms, d.receiverBufferMs))
                DiagRow(stringResource(R.string.phone_diag_drops), d.lateDrops.toString())
                DiagRow(stringResource(R.string.phone_diag_rtt), stringResource(R.string.phone_diag_value_ms, d.rttMs))
                d.lastError?.let {
                    Text(stringResource(R.string.phone_diag_last_error, it), color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.phone_action_close)) }
        }
    )
}

@Composable
private fun DiagRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 13.sp,
            modifier = Modifier.weight(0.42f)
        )
        Text(
            text = value,
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(0.58f)
        )
    }
}
