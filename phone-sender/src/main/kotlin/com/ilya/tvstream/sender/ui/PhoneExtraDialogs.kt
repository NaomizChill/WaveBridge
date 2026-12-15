package com.ilya.tvstream.sender.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ilya.tvstream.sender.R
import com.ilya.tvstream.sender.lyrics.LrclibSearchCandidate
import com.ilya.tvstream.sender.lyrics.LrclibSearchResult
import com.ilya.tvstream.sender.ota.PhoneOtaUiState
import com.ilya.tvstream.shared.protocol.NowPlayingPayload
import java.util.Locale
import kotlinx.coroutines.launch

private const val WALLET_USDT_TON = "UQAyh3wO7iAn1MkhcXERYfufDBTmdss7FQ5csYd5eaLbsLo8"
private const val WALLET_USDT_TRC20 = "TDdLtWSE21d9GDFJxrbos5vo1cLZdHSZYi"
private const val WALLET_EVM_MULTI = "0xFe6107503800e2CdCa2f3f4353AF7B326E415A70"

@Composable
internal fun SupportProjectDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val copiedMessage = stringResource(R.string.phone_support_copied)
    fun copyWallet(label: String, address: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText(label, address))
        Toast.makeText(context, copiedMessage, Toast.LENGTH_SHORT).show()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("phone_support_dialog"),
        title = { Text(stringResource(R.string.phone_support_dialog_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = stringResource(R.string.phone_support_dialog_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Button(
                    onClick = { openSupportDonationUrl(context) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("phone_support_boosty")
                ) {
                    Text(
                        text = stringResource(R.string.phone_support_boosty_btn),
                        modifier = Modifier.weight(1f)
                    )
                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                }

                HorizontalDivider()

                CryptoWalletRow(
                    label = stringResource(R.string.phone_support_crypto_ton),
                    address = WALLET_USDT_TON,
                    copyTag = "phone_support_copy_ton",
                    onCopy = { copyWallet("USDT (TON)", WALLET_USDT_TON) }
                )
                CryptoWalletRow(
                    label = stringResource(R.string.phone_support_crypto_trc20),
                    address = WALLET_USDT_TRC20,
                    copyTag = "phone_support_copy_trc20",
                    onCopy = { copyWallet("USDT (TRC-20)", WALLET_USDT_TRC20) }
                )
                CryptoWalletRow(
                    label = stringResource(R.string.phone_support_crypto_evm),
                    address = WALLET_EVM_MULTI,
                    copyTag = "phone_support_copy_evm",
                    onCopy = { copyWallet("EVM USDT/USDC/ETH", WALLET_EVM_MULTI) }
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.phone_action_close))
            }
        }
    )
}

@Composable
private fun CryptoWalletRow(
    label: String,
    address: String,
    copyTag: String,
    onCopy: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onCopy)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Text(
                    text = address,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = onCopy,
                modifier = Modifier.testTag(copyTag)
            ) {
                Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = stringResource(R.string.phone_support_copy_cd),
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
internal fun ResetPairingConfirmDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("phone_reset_pairing_dialog"),
        title = { Text(stringResource(R.string.phone_reset_pairing_confirm_title)) },
        text = { Text(stringResource(R.string.phone_reset_pairing_confirm_body)) },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm()
                    onDismiss()
                },
                modifier = Modifier.testTag("phone_reset_pairing_confirm")
            ) {
                Text(stringResource(R.string.phone_action_reset), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.phone_action_cancel))
            }
        }
    )
}

@Composable
internal fun LyricsCandidatePickerDialog(
    nowPlaying: NowPlayingPayload,
    trackKey: String,
    onSearch: suspend (String?) -> LrclibSearchResult,
    onSelectCandidate: (String, LrclibSearchCandidate) -> Unit,
    onDismiss: () -> Unit
) {
    val defaultQuery = remember(trackKey) {
        listOf(nowPlaying.artist, nowPlaying.title).filter { it.isNotBlank() }.joinToString(" ")
    }
    var query by rememberSaveable(trackKey) { mutableStateOf(defaultQuery) }
    var searching by remember { mutableStateOf(true) }
    var candidates by remember { mutableStateOf<List<LrclibSearchCandidate>>(emptyList()) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    suspend fun runSearch(overrideQuery: String?) {
        searching = true
        errorMsg = null
        when (val res = onSearch(overrideQuery?.takeIf { it.isNotBlank() })) {
            is LrclibSearchResult.Candidates -> {
                candidates = res.items
                searching = false
            }
            is LrclibSearchResult.NetworkError -> {
                candidates = emptyList()
                errorMsg = res.message
                searching = false
            }
        }
    }

    LaunchedEffect(trackKey) {
        runSearch(null)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("phone_lyrics_picker_dialog"),
        title = { Text(stringResource(R.string.phone_lyrics_picker_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text(stringResource(R.string.phone_lyrics_picker_query_hint)) },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .widthIn(min = 0.dp)
                            .testTag("phone_lyrics_picker_query")
                    )
                    Button(
                        onClick = { scope.launch { runSearch(query.trim()) } },
                        enabled = !searching,
                        modifier = Modifier.testTag("phone_lyrics_picker_search")
                    ) {
                        Icon(Icons.Rounded.Search, contentDescription = stringResource(R.string.phone_lyrics_picker_search), modifier = Modifier.size(18.dp))
                    }
                }

                when {
                    searching -> Text(
                        text = stringResource(R.string.phone_lyrics_picker_searching),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    errorMsg != null -> Text(
                        text = errorMsg.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    candidates.isEmpty() -> Text(
                        text = stringResource(R.string.phone_lyrics_picker_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    else -> Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        candidates.forEach { cand ->
                            val durLabel = cand.durationSec?.takeIf { it > 0L }?.let { sec ->
                                SenderUiFormatter.formatTimestampMs(sec * 1000L)
                            }
                            Card(
                                onClick = {
                                    onSelectCandidate(trackKey, cand)
                                    onDismiss()
                                },
                                shape = RoundedCornerShape(12.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(cand.trackName, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        val meta = listOfNotNull(
                                            cand.artistName.takeIf { it.isNotBlank() },
                                            cand.albumName?.takeIf { it.isNotBlank() },
                                            durLabel
                                        ).joinToString(" • ")
                                        if (meta.isNotBlank()) {
                                            Text(
                                                text = meta,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    Text(
                                        text = stringResource(if (cand.hasSynced) R.string.phone_lyrics_tag_synced else R.string.phone_lyrics_tag_plain),
                                        color = if (cand.hasSynced) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 11.sp
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.phone_action_close))
            }
        }
    )
}

@Composable
internal fun PhoneOtaDialog(
    otaState: PhoneOtaUiState,
    onCheckUpdates: () -> Unit,
    onDownloadAndInstall: () -> Unit,
    onCancelDownload: () -> Unit,
    onToggleAutoCheck: (Boolean) -> Unit,
    onToggleBeta: (Boolean) -> Unit,
    onOpenUnknownSources: () -> Unit,
    onOpenReleases: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("phone_ota_dialog"),
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.SystemUpdate, contentDescription = null, modifier = Modifier.size(22.dp))
                Text(stringResource(R.string.phone_ota_row_title, otaState.currentVersionName))
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                val release = otaState.availableRelease
                if (release != null) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            val sizeMb = if (release.apkSizeBytes > 0L) {
                                String.format(Locale.US, "%.1f MB", release.apkSizeBytes / (1024.0 * 1024.0))
                            } else {
                                ""
                            }
                            Text(
                                text = listOf(release.tagName, sizeMb).filter { it.isNotBlank() }.joinToString(" • "),
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Text(
                                text = release.notes.trim().ifBlank { stringResource(R.string.phone_ota_release_notes_empty) },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                maxLines = 6,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                if (otaState.installViaShizukuAvailable) {
                    Text(
                        text = stringResource(R.string.phone_ota_shizuku_ready),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                when {
                    otaState.downloading -> {
                        val total = otaState.totalBytes.coerceAtLeast(1L)
                        val frac = (otaState.downloadedBytes.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                        val pct = (frac * 100f).toInt()
                        Text(stringResource(R.string.phone_ota_downloading, pct), style = MaterialTheme.typography.bodySmall)
                        LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
                        OutlinedButton(onClick = onCancelDownload, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.phone_action_cancel))
                        }
                    }
                    otaState.installing -> {
                        Text(stringResource(R.string.phone_ota_installing), style = MaterialTheme.typography.bodySmall)
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    otaState.needsUnknownSourcesPermission -> {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.tertiaryContainer
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(stringResource(R.string.phone_ota_unknown_sources_title), fontWeight = FontWeight.SemiBold)
                                Text(stringResource(R.string.phone_ota_unknown_sources_body), style = MaterialTheme.typography.bodySmall)
                                Button(onClick = onOpenUnknownSources, modifier = Modifier.fillMaxWidth()) {
                                    Text(stringResource(R.string.phone_ota_open_settings))
                                }
                            }
                        }
                    }
                    release != null -> {
                        Button(
                            onClick = onDownloadAndInstall,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("phone_ota_install_btn")
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.phone_ota_download_install))
                        }
                    }
                }

                when {
                    otaState.checking -> Text(
                        text = stringResource(R.string.phone_ota_checking),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    otaState.errorMessage != null -> Text(
                        text = otaState.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    otaState.upToDateConfirmed && release == null -> Text(
                        text = stringResource(R.string.phone_ota_up_to_date, otaState.currentVersionName),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                HorizontalDivider()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(stringResource(R.string.phone_ota_auto_check), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    Switch(checked = otaState.autoCheckEnabled, onCheckedChange = onToggleAutoCheck)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(stringResource(R.string.phone_ota_include_beta), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    Switch(
                        checked = otaState.includePreReleases,
                        onCheckedChange = onToggleBeta,
                        modifier = Modifier.testTag("phone_ota_beta_switch")
                    )
                }

                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedButton(
                        onClick = onCheckUpdates,
                        enabled = !otaState.checking && !otaState.downloading && !otaState.installing,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("phone_ota_check_btn")
                    ) {
                        Text(stringResource(R.string.phone_ota_check_now), maxLines = 2)
                    }
                    TextButton(
                        onClick = onOpenReleases,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.phone_ota_open_github), maxLines = 2)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.phone_action_close))
            }
        }
    )
}
