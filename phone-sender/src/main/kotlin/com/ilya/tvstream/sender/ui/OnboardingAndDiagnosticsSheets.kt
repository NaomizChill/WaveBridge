package com.ilya.tvstream.sender.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import com.ilya.tvstream.sender.shizuku.ShizukuPermissionGrantReport

@Composable
fun PermissionsOnboardingDialog(
    state: PhoneSenderUiState,
    onRequestRuntimePermissions: () -> Unit,
    onOpenNotificationAccess: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit = {},
    onRequestBatteryExemption: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onRequestShizukuPermission: () -> Unit = {},
    onGrantAllViaShizuku: () -> Unit = {},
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
                if (state.shizukuRunning && state.shizukuPermissionGranted) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = onGrantAllViaShizuku,
                                enabled = !state.isGrantingShizukuPermissions,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("phone_perm_shizuku_grant_all")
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
                            state.shizukuPermReport?.let { report ->
                                ShizukuGrantReportCard(report = report)
                            }
                        }
                    }
                } else if (state.shizukuPermReport != null) {
                    ShizukuGrantReportCard(report = state.shizukuPermReport)
                }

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
                DiagRow(stringResource(R.string.phone_diag_transport), phoneTransportDisplayLabel(d.transportName))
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

@Composable
internal fun ShizukuGrantReportCard(
    report: ShizukuPermissionGrantReport,
    onDismiss: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (!report.authorized) {
            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.72f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        modifier = modifier
            .fillMaxWidth()
            .testTag("shizuku_grant_report_card")
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = when {
                        !report.authorized -> stringResource(
                            R.string.phone_shizuku_result_error,
                            report.errorMessage.orEmpty().ifBlank { "Unauthorized" }
                        )
                        report.allGranted() -> stringResource(R.string.phone_shizuku_result_all_ok)
                        else -> stringResource(R.string.phone_shizuku_result_partial)
                    },
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (!report.authorized) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                if (onDismiss != null) {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.phone_action_close), fontSize = 11.sp)
                    }
                }
            }
            if (report.authorized) {
                ShizukuGrantReportDetails(report = report)
            }
        }
    }
}

@Composable
private fun ShizukuGrantReportDetails(report: ShizukuPermissionGrantReport) {
    val runtimeAll = report.recordAudioGranted && report.bluetoothConnectGranted && report.postNotificationsGranted
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        ReportLine(
            ok = runtimeAll,
            text = stringResource(R.string.phone_shizuku_result_item_runtime)
        )
        ReportLine(
            ok = report.restrictedSettingsAllowed,
            text = stringResource(R.string.phone_shizuku_result_item_restricted)
        )
        ReportLine(
            ok = report.notificationListenerAllowed,
            text = stringResource(R.string.phone_shizuku_result_item_listener)
        )
        ReportLine(
            ok = report.batteryOptimizationIgnored,
            text = stringResource(R.string.phone_shizuku_result_item_battery)
        )
        ReportLine(
            ok = report.accessibilityEnabled,
            warn = report.accessibilityBlockedByFirmware && !report.accessibilityEnabled,
            text = if (report.accessibilityEnabled) {
                stringResource(R.string.phone_shizuku_result_item_a11y)
            } else {
                stringResource(R.string.phone_shizuku_result_a11y_manual)
            }
        )
    }
}

@Composable
private fun ReportLine(ok: Boolean, warn: Boolean = false, text: String) {
    val prefix = when {
        ok -> "✓"
        warn -> "⚠"
        else -> "•"
    }
    val tint = when {
        ok -> MaterialTheme.colorScheme.primary
        warn -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(
        text = "$prefix $text",
        fontSize = 11.sp,
        lineHeight = 14.sp,
        color = tint
    )
}
