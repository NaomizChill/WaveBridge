package com.ilya.tvstream.sender.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.ilya.tvstream.sender.R
import com.ilya.tvstream.sender.capture.AudioAppFilterMode
import com.ilya.tvstream.sender.capture.SelectableAudioApp
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun AudioAppFilterDialog(
    initialMode: AudioAppFilterMode,
    initialSelectedPackages: Set<String>,
    onLoadApps: () -> List<SelectableAudioApp>,
    onApply: (AudioAppFilterMode, Set<String>) -> Unit,
    onDismiss: () -> Unit,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    var draftMode by rememberSaveable { mutableStateOf(initialMode) }
    var draftPackages by rememberSaveable { mutableStateOf(initialSelectedPackages.toList()) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var loadedApps by remember { mutableStateOf<List<SelectableAudioApp>?>(null) }
    var appIcons by remember { mutableStateOf<Map<String, ImageBitmap>>(emptyMap()) }
    val context = LocalContext.current
    val currentLoadApps by rememberUpdatedState(onLoadApps)

    LaunchedEffect(Unit) {
        val (apps, icons) = withContext(ioDispatcher) {
            val loaded = currentLoadApps()
            val pm = context.packageManager
            val resolvedIcons = HashMap<String, ImageBitmap>(loaded.size)
            for (app in loaded) {
                loadPackageIconBitmap(pm, app.packageName)?.let { bmp ->
                    resolvedIcons[app.packageName] = bmp
                }
            }
            loaded to resolvedIcons
        }
        loadedApps = apps
        appIcons = icons
    }

    val draftSet = remember(draftPackages) { draftPackages.toSet() }
    val filteredApps = remember(loadedApps, searchQuery, draftSet) {
        val list = loadedApps ?: return@remember emptyList()
        val q = searchQuery.trim()
        val base = if (q.isEmpty()) {
            list
        } else {
            list.filter {
                it.label.contains(q, ignoreCase = true) ||
                    it.packageName.contains(q, ignoreCase = true)
            }
        }
        // Keep active players first, then already-checked apps when searching isn't narrowing everything
        base.sortedWith(
            compareByDescending<SelectableAudioApp> { it.isCurrentlyPlaying }
                .thenByDescending { it.isActiveMediaSession }
                .thenByDescending { it.packageName in draftSet }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.label }
        )
    }

    val canApply = draftMode != AudioAppFilterMode.INCLUDE_SELECTED || draftSet.isNotEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier
            .padding(horizontal = 24.dp)
            .fillMaxWidth()
            .widthIn(max = 460.dp)
            .testTag("audio_app_filter_dialog"),
        title = { Text(stringResource(R.string.phone_app_filter_title)) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ModeOptionChip(
                        label = stringResource(R.string.phone_app_filter_mode_all),
                        selected = draftMode == AudioAppFilterMode.ALL_MEDIA,
                        onClick = { draftMode = AudioAppFilterMode.ALL_MEDIA },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("app_filter_mode_all")
                    )
                    ModeOptionChip(
                        label = stringResource(R.string.phone_app_filter_mode_include),
                        selected = draftMode == AudioAppFilterMode.INCLUDE_SELECTED,
                        onClick = { draftMode = AudioAppFilterMode.INCLUDE_SELECTED },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("app_filter_mode_include")
                    )
                    ModeOptionChip(
                        label = stringResource(R.string.phone_app_filter_mode_exclude),
                        selected = draftMode == AudioAppFilterMode.EXCLUDE_SELECTED,
                        onClick = { draftMode = AudioAppFilterMode.EXCLUDE_SELECTED },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("app_filter_mode_exclude")
                    )
                }

                if (draftMode == AudioAppFilterMode.ALL_MEDIA) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(R.string.phone_app_filter_all_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                } else {
                    Row(modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            singleLine = true,
                            placeholder = { Text(stringResource(R.string.phone_app_filter_search_hint), fontSize = 13.sp) },
                            trailingIcon = if (searchQuery.isNotEmpty()) {
                                {
                                    IconButton(onClick = { searchQuery = "" }) {
                                        Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.phone_action_close))
                                    }
                                }
                            } else {
                                null
                            },
                            modifier = Modifier
                                .weight(1f)
                                .widthIn(min = 0.dp)
                                .testTag("app_filter_search_input")
                        )
                    }

                    if (draftMode == AudioAppFilterMode.INCLUDE_SELECTED && draftSet.isEmpty()) {
                        Text(
                            text = stringResource(R.string.phone_app_filter_summary_none_selected),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                    }

                    if (loadedApps != null && filteredApps.isEmpty()) {
                        Text(
                            text = stringResource(R.string.phone_app_filter_no_apps),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 12.dp)
                        )
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 240.dp)
                                .verticalScroll(rememberScrollState())
                                .testTag("app_filter_list"),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            for (app in filteredApps) {
                                val isChecked = app.packageName in draftSet
                                SelectableAppRow(
                                    app = app,
                                    iconBitmap = appIcons[app.packageName],
                                    checked = isChecked,
                                    onToggle = {
                                        draftPackages = if (isChecked) {
                                            draftPackages.filterNot { it == app.packageName }
                                        } else {
                                            draftPackages + app.packageName
                                        }
                                    }
                                )
                            }
                        }
                    }

                    if (draftSet.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(onClick = { draftPackages = emptyList() }) {
                                Text(stringResource(R.string.phone_app_filter_clear), fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.phone_action_cancel))
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onApply(draftMode, draftSet)
                    onDismiss()
                },
                enabled = canApply,
                modifier = Modifier.testTag("app_filter_apply_btn")
            ) {
                Text(stringResource(R.string.phone_action_done))
            }
        }
    )
}

@Composable
private fun ModeOptionChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        modifier = modifier
            .border(
                width = 1.dp,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                shape = RoundedCornerShape(12.dp)
            )
            .semantics { this.selected = selected }
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 9.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                fontSize = 11.sp,
                lineHeight = 13.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SelectableAppRow(
    app: SelectableAudioApp,
    iconBitmap: ImageBitmap?,
    checked: Boolean,
    onToggle: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (checked) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.48f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.72f)
        },
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Checkbox, onClick = onToggle)
            .testTag("app_filter_item_${app.packageName}")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AppPackageIcon(iconBitmap = iconBitmap)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = app.label,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (app.isCurrentlyPlaying) {
                        AppFilterBadge(
                            text = stringResource(R.string.phone_app_filter_badge_playing),
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    } else if (app.isActiveMediaSession) {
                        AppFilterBadge(
                            text = stringResource(R.string.phone_app_filter_badge_active),
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
                Text(
                    text = app.packageName,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                imageVector = if (checked) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                contentDescription = null,
                tint = if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

@Composable
private fun AppFilterBadge(
    text: String,
    containerColor: androidx.compose.ui.graphics.Color,
    contentColor: androidx.compose.ui.graphics.Color
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = containerColor
    ) {
        Text(
            text = text,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = contentColor,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun AppPackageIcon(iconBitmap: ImageBitmap?) {
    if (iconBitmap != null) {
        Image(
            bitmap = iconBitmap,
            contentDescription = null,
            modifier = Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(8.dp))
        )
    } else {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.MusicNote,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun loadPackageIconBitmap(
    packageManager: android.content.pm.PackageManager,
    packageName: String
): ImageBitmap? = runCatching {
    val drawable = packageManager.getApplicationIcon(packageName)
    val sizePx = 72
    val bmp = if (drawable is BitmapDrawable && drawable.bitmap != null) {
        Bitmap.createScaledBitmap(drawable.bitmap, sizePx, sizePx, true)
    } else {
        Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888).also { canvasBmp ->
            val canvas = Canvas(canvasBmp)
            drawable.setBounds(0, 0, sizePx, sizePx)
            drawable.draw(canvas)
        }
    }
    bmp.asImageBitmap()
}.getOrNull()
