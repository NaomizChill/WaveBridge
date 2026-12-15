package com.ilya.tvstream.receiver.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalTextStyle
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ilya.tvstream.receiver.R
import com.ilya.tvstream.receiver.ota.TvOtaUiState
import com.ilya.tvstream.shared.ota.OtaReleaseInfo
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TvOtaDialog(
    otaState: TvOtaUiState,
    palette: TvExpressivePalette,
    onCheckUpdates: () -> Unit,
    onDownloadAndInstall: () -> Unit,
    onCancelDownload: () -> Unit,
    onToggleAutoCheck: (Boolean) -> Unit,
    onToggleBeta: (Boolean) -> Unit,
    onOpenUnknownSources: () -> Unit,
    onOpenReleases: () -> Unit,
    onClose: () -> Unit,
    backEnabled: Boolean = true
) {
    val primaryFocus = remember { FocusRequester() }
    val cancelFocus = remember { FocusRequester() }

    LaunchedEffect(backEnabled, otaState.downloading, otaState.needsUnknownSourcesPermission) {
        if (backEnabled) {
            if (otaState.downloading) {
                runCatching { cancelFocus.requestFocus() }
            } else {
                runCatching { primaryFocus.requestFocus() }
            }
        }
    }

    val onLabel = stringResource(R.string.tv_toggle_on)
    val offLabel = stringResource(R.string.tv_toggle_off)
    val release = otaState.availableRelease

    Box(
        modifier = Modifier
            .fillMaxSize()
            .overlayBackModifier(enabled = backEnabled, onDismiss = onClose)
            .background(Color.Black.copy(alpha = 0.78f))
            .padding(horizontal = 48.dp, vertical = 28.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxWidth()
                .focusGroup()
                .testTag("tv_ota_dialog")
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xFF171A1E))
                .border(1.dp, Color(0xFF2B313A), RoundedCornerShape(24.dp))
                .padding(horizontal = 24.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            ProvideTextStyle(TvThemeTokens.Typography.labelLarge) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.tv_ota_dialog_title, otaState.currentVersionName),
                        color = Color(0xFFEDEFEA),
                        style = TvThemeTokens.Typography.titleLarge,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    ExpressiveFocusButton(
                        onClick = onClose,
                        isPrimary = false,
                        focusedScale = 1.03f,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("tv_ota_close")
                    ) {
                        Text(stringResource(R.string.tv_action_close), maxLines = 1, softWrap = false)
                    }
                }

                when {
                    otaState.downloading -> {
                        val total = otaState.totalBytes.coerceAtLeast(1L)
                        val frac = (otaState.downloadedBytes.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                        val pct = (frac * 100f).toInt()
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color(0xFF20242A))
                                .border(1.dp, Color(0xFF2B313A), RoundedCornerShape(16.dp))
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.tv_ota_downloading, pct),
                                color = Color(0xFFEDEFEA),
                                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                            )
                            LinearProgressIndicator(
                                progress = { frac },
                                color = palette.accent,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                    otaState.needsUnknownSourcesPermission -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color(0xFF29241D))
                                .border(1.dp, Color(0xFF473C2D), RoundedCornerShape(16.dp))
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.tv_ota_unknown_sources_title),
                                color = palette.accent,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = stringResource(R.string.tv_ota_unknown_sources_body),
                                color = Color(0xFFD5DCE4),
                                fontSize = 13.sp,
                                lineHeight = 18.sp
                            )
                        }
                    }
                    release != null -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color(0xFF20242A))
                                .border(1.dp, Color(0xFF2B313A), RoundedCornerShape(16.dp))
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            val sizeMb = if (release.apkSizeBytes > 0L) {
                                String.format(Locale.US, "%.1f MB", release.apkSizeBytes / (1024.0 * 1024.0))
                            } else {
                                ""
                            }
                            Text(
                                text = listOf(release.tagName, sizeMb).filter { it.isNotBlank() }.joinToString(" • "),
                                color = palette.accent,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold
                            )
                            if (release.notes.isNotBlank()) {
                                Text(
                                    text = release.notes.trim(),
                                    color = Color(0xFFD0D5DC),
                                    fontSize = 13.sp,
                                    lineHeight = 18.sp,
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (otaState.checking) {
                                Text(
                                    text = stringResource(R.string.tv_ota_checking),
                                    color = Color(0xFFA1A1AA),
                                    fontSize = 12.5.sp
                                )
                            } else if (otaState.errorMessage != null) {
                                Text(
                                    text = otaState.errorMessage,
                                    color = Color(0xFFF87171),
                                    fontSize = 12.5.sp
                                )
                            }
                        }
                    }
                    otaState.checking || otaState.errorMessage != null || otaState.upToDateConfirmed -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color(0xFF20242A))
                                .border(1.dp, Color(0xFF2B313A), RoundedCornerShape(16.dp))
                                .padding(horizontal = 14.dp, vertical = 12.dp)
                        ) {
                            when {
                                otaState.checking -> Text(
                                    text = stringResource(R.string.tv_ota_checking),
                                    color = Color(0xFFCBD2DA),
                                    fontSize = 13.5.sp
                                )
                                otaState.errorMessage != null -> Text(
                                    text = otaState.errorMessage,
                                    color = Color(0xFFF87171),
                                    fontSize = 13.5.sp
                                )
                                else -> Text(
                                    text = stringResource(R.string.tv_ota_up_to_date, otaState.currentVersionName),
                                    color = palette.accent,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    when {
                        otaState.downloading -> {
                            ExpressiveFocusButton(
                                onClick = onCancelDownload,
                                isPrimary = false,
                                focusedScale = 1.03f,
                                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                                modifier = Modifier.focusRequester(cancelFocus)
                            ) {
                                Text(stringResource(R.string.tv_ota_cancel_download), maxLines = 1, softWrap = false)
                            }
                            ExpressiveFocusButton(
                                onClick = onOpenReleases,
                                isPrimary = false,
                                focusedScale = 1.03f,
                                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                                modifier = Modifier.testTag("tv_ota_github_btn")
                            ) {
                                Text(stringResource(R.string.tv_ota_open_github), maxLines = 1, softWrap = false)
                            }
                        }
                        otaState.needsUnknownSourcesPermission -> {
                            ExpressiveFocusButton(
                                onClick = onOpenUnknownSources,
                                isPrimary = true,
                                accent = palette.accent,
                                onAccent = palette.onAccent,
                                focusedScale = 1.03f,
                                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                                modifier = Modifier
                                    .focusRequester(primaryFocus)
                                    .testTag("tv_ota_unknown_sources_btn")
                            ) {
                                Text(stringResource(R.string.tv_ota_open_settings), fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                            }
                            ExpressiveFocusButton(
                                onClick = onOpenReleases,
                                isPrimary = false,
                                focusedScale = 1.03f,
                                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                                modifier = Modifier.testTag("tv_ota_github_btn")
                            ) {
                                Text(stringResource(R.string.tv_ota_open_github), maxLines = 1, softWrap = false)
                            }
                        }
                        release != null -> {
                            ExpressiveFocusButton(
                                onClick = onDownloadAndInstall,
                                isPrimary = true,
                                accent = palette.accent,
                                onAccent = palette.onAccent,
                                focusedScale = 1.025f,
                                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                                modifier = Modifier
                                    .focusRequester(primaryFocus)
                                    .testTag("tv_ota_download_btn")
                            ) {
                                Text(
                                    text = stringResource(R.string.tv_ota_download_install, release.tagName),
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            ExpressiveFocusButton(
                                onClick = onCheckUpdates,
                                isPrimary = false,
                                focusedScale = 1.03f,
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                                modifier = Modifier.testTag("tv_ota_check_now_btn")
                            ) {
                                Text(
                                    text = stringResource(R.string.tv_ota_check_now),
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            ExpressiveFocusButton(
                                onClick = onOpenReleases,
                                isPrimary = false,
                                focusedScale = 1.03f,
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                                modifier = Modifier.testTag("tv_ota_github_btn")
                            ) {
                                Text(
                                    text = stringResource(R.string.tv_ota_open_github),
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        else -> {
                            ExpressiveFocusButton(
                                onClick = onCheckUpdates,
                                isPrimary = true,
                                accent = palette.accent,
                                onAccent = palette.onAccent,
                                focusedScale = 1.03f,
                                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                                modifier = Modifier
                                    .focusRequester(primaryFocus)
                                    .testTag("tv_ota_check_now_btn")
                            ) {
                                Text(
                                    text = stringResource(if (otaState.checking) R.string.tv_ota_checking else R.string.tv_ota_check_now),
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                            ExpressiveFocusButton(
                                onClick = onOpenReleases,
                                isPrimary = false,
                                focusedScale = 1.03f,
                                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                                modifier = Modifier.testTag("tv_ota_github_btn")
                            ) {
                                Text(stringResource(R.string.tv_ota_open_github), maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OtaToggleChip(
                        text = stringResource(R.string.tv_ota_auto_check, if (otaState.autoCheckEnabled) onLabel else offLabel),
                        enabled = otaState.autoCheckEnabled,
                        accent = palette.accent,
                        onClick = { onToggleAutoCheck(!otaState.autoCheckEnabled) },
                        modifier = Modifier.weight(1f)
                    )
                    OtaToggleChip(
                        text = stringResource(R.string.tv_ota_beta_toggle, if (otaState.includePreReleases) onLabel else offLabel),
                        enabled = otaState.includePreReleases,
                        accent = palette.accent,
                        onClick = { onToggleBeta(!otaState.includePreReleases) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("tv_ota_beta_btn")
                    )
                }

            }
        }
    }
}

@Composable
private fun OtaToggleChip(
    text: String,
    enabled: Boolean,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    ExpressiveFocusButton(
        onClick = onClick,
        isPrimary = false,
        focusedScale = 1.02f,
        unfocusedBorderColor = if (enabled) accent.copy(alpha = 0.65f) else Color(0xFF2D333B),
        cornerRadius = 14.dp,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (enabled) accent else Color(0xFF525B66))
            )
            Text(
                text = text,
                color = Color(0xFFEDEFEA),
                fontSize = 13.sp,
                lineHeight = 17.sp,
                fontWeight = if (enabled) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Preview(name = "TvOtaDialog", widthDp = 960, heightDp = 540, showBackground = true)
@Composable
private fun TvOtaDialogPreview() {
    WaveBridgeTvTheme {
        TvOtaDialog(
            otaState = TvOtaUiState(
                currentVersionName = "1.1.0",
                availableRelease = OtaReleaseInfo(
                    tagName = "v1.2.0",
                    versionName = "1.2.0",
                    isPreRelease = false,
                    notes = "Custom EQ headroom + faster LAN sync",
                    assetName = "tv-receiver-release.apk",
                    apkUrl = "https://github.com/NaomizChill/WaveBridge/releases/download/v1.2.0/tv-receiver-release.apk",
                    apkSizeBytes = 4_800_000L,
                    htmlUrl = "https://github.com/NaomizChill/WaveBridge/releases/tag/v1.2.0",
                    publishedAt = "2026-12-12T00:00:00Z"
                )
            ),
            palette = TvExpressivePalette.Default,
            onCheckUpdates = {},
            onDownloadAndInstall = {},
            onCancelDownload = {},
            onToggleAutoCheck = {},
            onToggleBeta = {},
            onOpenUnknownSources = {},
            onOpenReleases = {},
            onClose = {}
        )
    }
}

@Preview(name = "TvOtaDialogUpToDate", widthDp = 960, heightDp = 540, showBackground = true)
@Composable
private fun TvOtaDialogUpToDatePreview() {
    WaveBridgeTvTheme {
        TvOtaDialog(
            otaState = TvOtaUiState(
                currentVersionName = "1.1.0",
                upToDateConfirmed = true
            ),
            palette = TvExpressivePalette.Default,
            onCheckUpdates = {},
            onDownloadAndInstall = {},
            onCancelDownload = {},
            onToggleAutoCheck = {},
            onToggleBeta = {},
            onOpenUnknownSources = {},
            onOpenReleases = {},
            onClose = {}
        )
    }
}
