package com.ilya.tvstream.receiver.ui

import android.util.LruCache
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Podcasts
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.ilya.tvstream.receiver.R
import com.ilya.tvstream.receiver.service.HistoryEntry
import com.ilya.tvstream.shared.protocol.MediaKind
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val HISTORY_THUMB_CACHE_MAX = 24
private val HistoryCardShape = RoundedCornerShape(28.dp)
private val HistoryRowShape = RoundedCornerShape(16.dp)
private val HistoryIconShape = RoundedCornerShape(12.dp)
private val HistorySourceShape = RoundedCornerShape(8.dp)

@Stable
private class HistoryThumbnailCache(maxEntries: Int) {
    val lru = LruCache<String, ImageBitmap>(maxEntries)
}

private data class KeyedHistoryEntry(
    val key: String,
    val entry: HistoryEntry
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HistoryOverlay(
    history: List<HistoryEntry>,
    palette: TvExpressivePalette,
    onClose: () -> Unit,
    backEnabled: Boolean = true,
    onClearHistory: (() -> Unit)? = null,
    thumbnailLoader: (suspend (String) -> ImageBitmap?)? = null
) {
    val closeFocus = remember { FocusRequester() }
    val clearFocus = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val thumbnailCache = remember { HistoryThumbnailCache(HISTORY_THUMB_CACHE_MAX) }
    val canClear = onClearHistory != null && history.isNotEmpty()
    LaunchedEffect(backEnabled) {
        if (backEnabled) {
            runCatching { closeFocus.requestFocus() }
        }
    }
    LaunchedEffect(canClear, backEnabled) {
        if (!canClear && backEnabled) {
            runCatching { closeFocus.requestFocus() }
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            thumbnailCache.lru.evictAll()
        }
    }
    val fmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val keyedEntries = remember(history) {
        val counts = HashMap<String, Int>(history.size)
        history.map { entry ->
            val base = "${entry.recordedAtMs}_${entry.mediaKind.name}_${entry.title}_${entry.artist}_${entry.appLabel}"
            val seq = (counts[base] ?: 0) + 1
            counts[base] = seq
            val uniqueKey = if (seq == 1) base else "${base}#$seq"
            KeyedHistoryEntry(key = uniqueKey, entry = entry)
        }
    }
    val tvBringIntoViewSpec = remember(listState) {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(
                offset: Float,
                size: Float,
                containerSize: Float
            ): Float {
                val maxEdgeMargin = ((containerSize - size) * 0.45f).coerceAtLeast(0f)
                val edgeBuffer = (containerSize * 0.10f).coerceAtMost(maxEdgeMargin)
                val trailingEdge = offset + size
                return when {
                    offset < 0f -> offset - edgeBuffer
                    trailingEdge > containerSize -> trailingEdge - containerSize + edgeBuffer
                    offset < edgeBuffer && listState.canScrollBackward -> offset - edgeBuffer
                    trailingEdge > containerSize - edgeBuffer && listState.canScrollForward ->
                        trailingEdge - (containerSize - edgeBuffer)
                    else -> 0f
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .overlayBackModifier(enabled = backEnabled, onDismiss = onClose)
            .background(Color.Black.copy(alpha = 0.74f))
            .padding(horizontal = 84.dp, vertical = 48.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .focusGroup()
                .clip(HistoryCardShape)
                .background(Color(0xFF171A1E))
                .border(1.dp, Color(0xFF2B313A), HistoryCardShape)
                .padding(28.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${stringResource(R.string.tv_history_title)} (${history.size})",
                    color = Color(0xFFEDEFEA),
                    style = TvThemeTokens.Typography.headlineSmall,
                    modifier = Modifier.weight(1f)
                )
                if (canClear) {
                    ExpressiveFocusButton(
                        onClick = {
                            thumbnailCache.lru.evictAll()
                            runCatching { closeFocus.requestFocus() }
                            onClearHistory?.invoke()
                        },
                        accent = palette.accent,
                        onAccent = palette.onAccent,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                        modifier = Modifier
                            .testTag("tv_history_clear")
                            .focusRequester(clearFocus)
                            .focusProperties { right = closeFocus }
                    ) {
                        Text(
                            stringResource(R.string.tv_history_clear),
                            style = TvThemeTokens.Typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                        )
                    }
                }
                ExpressiveFocusButton(
                    onClick = onClose,
                    isPrimary = true,
                    accent = palette.accent,
                    onAccent = palette.onAccent,
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                    modifier = Modifier
                        .focusRequester(closeFocus)
                        .focusProperties {
                            if (canClear) {
                                left = clearFocus
                            }
                        }
                ) {
                    Text(
                        stringResource(R.string.tv_history_back),
                        style = TvThemeTokens.Typography.bodyMedium.copy(fontWeight = FontWeight.Bold)
                    )
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            if (history.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(R.string.tv_history_empty),
                        color = Color(0xFF9AA2AB),
                        style = TvThemeTokens.Typography.bodyLarge
                    )
                }
            } else {
                CompositionLocalProvider(LocalBringIntoViewSpec provides tvBringIntoViewSpec) {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(
                            items = keyedEntries,
                            key = { it.key },
                            contentType = { it.entry.mediaKind }
                        ) { keyed ->
                            val item = keyed.entry
                            val formattedTime = remember(item.recordedAtMs, fmt) {
                                fmt.format(Date(item.recordedAtMs))
                            }
                            HistoryEntryRow(
                                item = item,
                                formattedTime = formattedTime,
                                accent = palette.accent,
                                thumbnailCache = thumbnailCache,
                                thumbnailLoader = thumbnailLoader
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryEntryRow(
    item: HistoryEntry,
    formattedTime: String,
    accent: Color,
    thumbnailCache: HistoryThumbnailCache,
    thumbnailLoader: (suspend (String) -> ImageBitmap?)?
) {
    var isFocused by remember { mutableStateOf(false) }
    val artworkHash = item.artworkHash
    var thumbnailBitmap by remember(artworkHash) {
        mutableStateOf(artworkHash?.let { thumbnailCache.lru.get(it) })
    }
    LaunchedEffect(artworkHash, thumbnailLoader) {
        if (artworkHash.isNullOrBlank() || thumbnailBitmap != null || thumbnailLoader == null) {
            return@LaunchedEffect
        }
        val cached = thumbnailCache.lru.get(artworkHash)
        if (cached != null) {
            thumbnailBitmap = cached
            return@LaunchedEffect
        }
        val loaded = withContext(Dispatchers.IO) {
            runCatching { thumbnailLoader(artworkHash) }.getOrNull()
        }
        if (loaded != null) {
            thumbnailCache.lru.put(artworkHash, loaded)
            thumbnailBitmap = loaded
        }
    }
    val mediaIcon = when (item.mediaKind) {
        MediaKind.VIDEO -> Icons.Rounded.Movie
        MediaKind.PODCAST -> Icons.Rounded.Podcasts
        MediaKind.MUSIC -> Icons.Rounded.MusicNote
    }
    val mediaLabel = when (item.mediaKind) {
        MediaKind.VIDEO -> stringResource(R.string.tv_kind_video)
        MediaKind.PODCAST -> stringResource(R.string.tv_kind_podcast)
        MediaKind.MUSIC -> stringResource(R.string.tv_kind_music)
    }
    val sourceText = item.appLabel.takeIf { it.isNotBlank() } ?: stringResource(R.string.tv_system_audio)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                val scale = if (isFocused) 1.015f else 1.0f
                scaleX = scale
                scaleY = scale
            }
            .clip(HistoryRowShape)
            .background(if (isFocused) accent.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.06f))
            .border(
                width = if (isFocused) 2.5.dp else 1.dp,
                color = if (isFocused) Color.White else Color.White.copy(alpha = 0.08f),
                shape = HistoryRowShape
            )
            .semantics(mergeDescendants = true) {}
            .onFocusChanged { isFocused = it.isFocused }
            .focusable()
            .padding(horizontal = 18.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(HistoryIconShape)
                .background(if (isFocused) accent.copy(alpha = 0.30f) else accent.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            val loaded = thumbnailBitmap
            if (loaded != null) {
                Image(
                    bitmap = loaded,
                    contentDescription = mediaLabel,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = mediaIcon,
                    contentDescription = mediaLabel,
                    tint = if (isFocused) Color.White else accent,
                    modifier = Modifier.size(22.dp)
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = item.title,
                color = Color.White,
                style = TvThemeTokens.Typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (item.artist.isNotBlank()) {
                    Text(
                        text = item.artist,
                        color = Color(0xFFD4C5D0),
                        style = TvThemeTokens.Typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(HistorySourceShape)
                        .background(Color.White.copy(alpha = if (isFocused) 0.18f else 0.10f))
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = "$mediaLabel • $sourceText",
                        color = if (isFocused) Color.White else Color(0xFFE7DAE4),
                        style = TvThemeTokens.Typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Text(
            text = formattedTime,
            color = if (isFocused) Color.White else accent,
            style = LocalTextStyle.current.merge(
                TvThemeTokens.Typography.bodyMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum"
                )
            )
        )
    }
}

@Preview(name = "HistoryOverlay Populated", widthDp = 960, heightDp = 540, showBackground = true)
@Composable
private fun HistoryOverlayPopulatedPreview() {
    HistoryOverlay(
        history = listOf(
            HistoryEntry("Starlight", "Muse", "Spotify", MediaKind.MUSIC, 1_700_000_000_000L),
            HistoryEntry("Live Session at Montreux", "Soundstage", "YouTube", MediaKind.VIDEO, 1_700_000_120_000L),
            HistoryEntry("Episode 142: Future Audio", "Tech Podcast", "Pocket Casts", MediaKind.PODCAST, 1_700_000_240_000L)
        ),
        palette = TvExpressivePalette.Default,
        onClose = {}
    )
}

@Preview(name = "HistoryOverlay Empty", widthDp = 960, heightDp = 540, showBackground = true)
@Composable
private fun HistoryOverlayEmptyPreview() {
    HistoryOverlay(
        history = emptyList(),
        palette = TvExpressivePalette.Default,
        onClose = {}
    )
}
