package com.ilya.tvstream.receiver.ui

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ilya.tvstream.receiver.service.TvDiagnosticsUi
import androidx.compose.ui.res.stringResource
import com.ilya.tvstream.receiver.R
import com.ilya.tvstream.receiver.service.LyricsFontSize
import com.ilya.tvstream.receiver.service.TvReceiverUiState
import com.ilya.tvstream.shared.lyrics.LrcParser
import com.ilya.tvstream.shared.protocol.EqPreset
import com.ilya.tvstream.shared.protocol.LatencyProfile
import com.ilya.tvstream.shared.protocol.LyricsPayload
import com.ilya.tvstream.shared.protocol.LyricsStatus
import com.ilya.tvstream.shared.protocol.MediaKind
import com.ilya.tvstream.shared.protocol.NowPlayingPayload
import com.ilya.tvstream.shared.ui.WaveProgressMath
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private val PillShape = RoundedCornerShape(999.dp)
private val ChipShape = RoundedCornerShape(10.dp)

internal var tvPlayerRecompositionCountForTest: Int = 0
internal var tvCoverRecompositionCountForTest: Int = 0
internal var tvHeaderRecompositionCountForTest: Int = 0
internal var tvTimelineRecompositionCountForTest: Int = 0
internal var tvTransportRecompositionCountForTest: Int = 0
internal var tvStatusChipsRecompositionCountForTest: Int = 0
internal var tvLyricsPanelRecompositionCountForTest: Int = 0
internal var tvLyricsItemScopeRecompositionCountForTest: Int = 0
internal var tvSyncedRowRecompositionCountForTest: Int = 0
internal var tvPlainRowRecompositionCountForTest: Int = 0

@Composable
fun TvPlayerScreen(
    state: TvReceiverUiState,
    palette: TvExpressivePalette,
    artworkBitmap: ImageBitmap?,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenDrawer: () -> Unit,
    onEnableAmbient: () -> Unit,
    onReturnAudioToPhone: () -> Unit = {},
    onSeekTo: (Long) -> Unit = {},
    onAdjustLyricsOffsetMs: (Long) -> Unit = {},
    onResetLyricsOffsetMs: () -> Unit = {},
    lyricsBackEnabled: Boolean = true,
    playFocusRequester: FocusRequester,
    shouldRequestFocus: Boolean,
    spectrumBarsProvider: (() -> List<Float>)? = null,
    audioDelayMsProvider: (() -> Long)? = null,
    elapsedClockMs: () -> Long = SystemClock::elapsedRealtime
) {
    val np = state.nowPlaying
    val isPlaying = np?.isPlaying ?: true
    val mediaKind = np?.mediaKind ?: MediaKind.MUSIC
    val canSeek = (np?.durationMs ?: 0L) > 0L && np?.supportsSeek == true
    var showLyrics by rememberSaveable { mutableStateOf(false) }
    var isLyricsPanelFocused by remember { mutableStateOf(false) }
    LaunchedEffect(showLyrics) {
        if (!showLyrics) isLyricsPanelFocused = false
    }
    val seekFocusRequester = remember { FocusRequester() }
    val previousFocusRequester = remember { FocusRequester() }
    val lyricsFocusRequester = remember { FocusRequester() }
    val lyricsEntryResolverRef = remember { arrayOfNulls<() -> FocusRequester?>(1) }
    val canFocusLyricsList = remember(state.lyrics, np) {
        val candidate = state.lyrics?.takeIf { candidate ->
            np != null && LrcParser.isTrackMatch(candidate.trackKey, np)
        } ?: state.lyrics?.takeIf { np == null }
        when (candidate?.status) {
            LyricsStatus.SYNCED -> candidate.lines.isNotEmpty()
            LyricsStatus.PLAIN -> !candidate.plainText.isNullOrBlank()
            else -> false
        }
    }
    val lyricsEntryTargetProvider: (() -> FocusRequester?)? = remember(showLyrics, canFocusLyricsList) {
        if (showLyrics && canFocusLyricsList) {
            { lyricsEntryResolverRef[0]?.invoke() }
        } else {
            null
        }
    }
    val audioDelayMs = if (audioDelayMsProvider != null) {
        0L
    } else {
        remember(
            state.diagnostics.jitterBufferMs,
            state.diagnostics.audioTrackLatencyMs,
            state.diagnostics.rttMs
        ) {
            LrcParser.computeAudioOutputDelayMs(
                jitterBufferMs = state.diagnostics.jitterBufferMs,
                audioTrackLatencyMs = state.diagnostics.audioTrackLatencyMs,
                rttMs = state.diagnostics.rttMs
            )
        }
    }

    val sourceUi = remember(state.connectedSourcePlatform) {
        TvSourceDeviceUi.resolve(state.connectedSourcePlatform)
    }

    var prevPalette by remember { mutableStateOf(palette) }
    var activePalette by remember { mutableStateOf(palette) }
    val paletteTransition = remember { Animatable(1f) }
    SideEffect { tvPlayerRecompositionCountForTest++ }
    LaunchedEffect(palette) {
        if (palette != activePalette) {
            val t = paletteTransition.value.coerceIn(0f, 1f)
            prevPalette = if (t < 0.999f) {
                TvExpressivePalette(
                    accent = lerp(prevPalette.accent, activePalette.accent, t),
                    onAccent = lerp(prevPalette.onAccent, activePalette.onAccent, t),
                    glowPrimary = lerp(prevPalette.glowPrimary, activePalette.glowPrimary, t),
                    glowSecondary = lerp(prevPalette.glowSecondary, activePalette.glowSecondary, t),
                    surfaceCard = lerp(prevPalette.surfaceCard, activePalette.surfaceCard, t)
                )
            } else {
                activePalette
            }
            activePalette = palette
            paletteTransition.snapTo(0f)
            paletteTransition.animateTo(1f, tween(durationMillis = 600))
        }
    }
    val accentState = remember {
        derivedStateOf {
            lerp(prevPalette.accent, activePalette.accent, paletteTransition.value)
        }
    }
    val onAccentState = remember {
        derivedStateOf {
            lerp(prevPalette.onAccent, activePalette.onAccent, paletteTransition.value)
        }
    }
    val targetRatio by animateFloatAsState(
        targetValue = TvPlaybackFormatter.coverAspectRatio(mediaKind),
        animationSpec = spring(stiffness = Spring.StiffnessLow),
        label = "coverRatio"
    )
    val coverCorner by animateDpAsState(
        targetValue = if (isPlaying) 38.dp else 22.dp,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "coverCorner"
    )
    val playBtnCorner by animateDpAsState(
        targetValue = if (isPlaying) 18.dp else 28.dp,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "playCorner"
    )

    LaunchedEffect(shouldRequestFocus) {
        if (shouldRequestFocus) {
            runCatching { playFocusRequester.requestFocus() }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .overlayBackModifier(enabled = showLyrics && lyricsBackEnabled) {
                val restorePlayFocus = isLyricsPanelFocused
                showLyrics = false
                isLyricsPanelFocused = false
                if (restorePlayFocus) {
                    runCatching { playFocusRequester.requestFocus() }
                }
            }
            .drawWithCache {
                val baseColor = if (state.pureOledBackground) Color.Black else Color(0xFF121417)
                val primaryAlpha = if (state.pureOledBackground) 0.42f else 0.90f
                val secondaryAlpha = if (state.pureOledBackground) 0.16f else 0.46f
                val startOffset = Offset(0f, size.height * 0.06f)
                val endOffset = Offset(size.width * 0.86f, size.height * 0.96f)
                val fromBrush = Brush.linearGradient(
                    colorStops = arrayOf(
                        0.0f to prevPalette.glowPrimary.copy(alpha = primaryAlpha).compositeOver(baseColor),
                        0.42f to prevPalette.glowSecondary.copy(alpha = secondaryAlpha).compositeOver(baseColor),
                        0.88f to baseColor
                    ),
                    start = startOffset,
                    end = endOffset
                )
                val toBrush = Brush.linearGradient(
                    colorStops = arrayOf(
                        0.0f to activePalette.glowPrimary.copy(alpha = primaryAlpha).compositeOver(baseColor),
                        0.42f to activePalette.glowSecondary.copy(alpha = secondaryAlpha).compositeOver(baseColor),
                        0.88f to baseColor
                    ),
                    start = startOffset,
                    end = endOffset
                )
                val samePalette = prevPalette == activePalette
                // Pre-bake gradient onto a low-res 320x180 texture so 60fps frames sample 1 textured quad
                // instead of evaluating a 3-stop sRGB gradient shader over 2M pixels on Mali-G31.
                fun bakeBackdrop(
                    primaryGlow: Color,
                    secondaryGlow: Color
                ): ImageBitmap? = runCatching {
                    val gw = 320
                    val gh = 180
                    val scaledBrush = Brush.linearGradient(
                        colorStops = arrayOf(
                            0.0f to primaryGlow.copy(alpha = primaryAlpha).compositeOver(baseColor),
                            0.42f to secondaryGlow.copy(alpha = secondaryAlpha).compositeOver(baseColor),
                            0.88f to baseColor
                        ),
                        start = Offset(0f, gh * 0.06f),
                        end = Offset(gw * 0.86f, gh * 0.96f)
                    )
                    ImageBitmap(gw, gh, ImageBitmapConfig.Argb8888).also { bmp ->
                        val canvas = Canvas(bmp)
                        val paint = Paint()
                        scaledBrush.applyTo(Size(gw.toFloat(), gh.toFloat()), paint, 1f)
                        canvas.drawRect(0f, 0f, gw.toFloat(), gh.toFloat(), paint)
                    }
                }.getOrNull()
                val toBackdrop = bakeBackdrop(activePalette.glowPrimary, activePalette.glowSecondary)
                val fromBackdrop = if (samePalette) toBackdrop else bakeBackdrop(prevPalette.glowPrimary, prevPalette.glowSecondary)
                val dstW = ceil(size.width).toInt().coerceAtLeast(1)
                val dstH = ceil(size.height).toInt().coerceAtLeast(1)
                val dstSize = IntSize(dstW, dstH)
                onDrawBehind {
                    val t = paletteTransition.value.coerceIn(0f, 1f)
                    if (toBackdrop != null && fromBackdrop != null) {
                        when {
                            samePalette || t >= 0.999f -> drawImage(
                                image = toBackdrop,
                                dstSize = dstSize,
                                filterQuality = FilterQuality.Medium
                            )
                            t <= 0.001f -> drawImage(
                                image = fromBackdrop,
                                dstSize = dstSize,
                                filterQuality = FilterQuality.Medium
                            )
                            else -> {
                                drawImage(
                                    image = fromBackdrop,
                                    dstSize = dstSize,
                                    filterQuality = FilterQuality.Medium
                                )
                                drawImage(
                                    image = toBackdrop,
                                    dstSize = dstSize,
                                    alpha = t,
                                    filterQuality = FilterQuality.Medium
                                )
                            }
                        }
                    } else {
                        when {
                            samePalette || t >= 0.999f -> drawRect(toBrush)
                            t <= 0.001f -> drawRect(fromBrush)
                            else -> {
                                drawRect(fromBrush)
                                drawRect(brush = toBrush, alpha = t)
                            }
                        }
                    }
                }
            }
            .padding(horizontal = 44.dp, vertical = 32.dp) // 5% overscan safe margin
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            if (showLyrics) {
                TvLyricsPanel(
                    lyrics = state.lyrics,
                    nowPlaying = np,
                    isPlaying = isPlaying,
                    canSeek = canSeek,
                    isAmbient = state.isAmbientClock,
                    audioDelayMs = audioDelayMs,
                    audioDelayProvider = audioDelayMsProvider,
                    lyricsOffsetMs = state.lyricsOffsetMs,
                    lyricsFontSize = state.lyricsFontSize,
                    accentState = accentState,
                    onSeekTo = onSeekTo,
                    onAdjustOffsetMs = onAdjustLyricsOffsetMs,
                    onResetOffsetMs = onResetLyricsOffsetMs,
                    elapsedClockMs = elapsedClockMs,
                    entryRequesterRef = lyricsEntryResolverRef,
                    previousFocusRequester = previousFocusRequester,
                    sourceUi = sourceUi,
                    modifier = Modifier
                        .weight(0.365f)
                        .fillMaxHeight()
                        .onFocusChanged { isLyricsPanelFocused = it.hasFocus }
                )
            } else {
                CoverArtworkPanel(
                    mediaKind = mediaKind,
                    targetRatio = targetRatio,
                    coverCorner = coverCorner,
                    fromAccent = prevPalette.accent,
                    toAccent = activePalette.accent,
                    transitionProgress = { paletteTransition.value },
                    artworkBitmap = artworkBitmap,
                    connectedDeviceName = state.connectedDeviceName,
                    appLabel = np?.appLabel,
                    sourceUi = sourceUi,
                    modifier = Modifier
                        .weight(0.36f)
                        .fillMaxHeight()
                )
            }

            Column(
                modifier = Modifier
                    .weight(0.64f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.Center
            ) {
                TvHeaderStatusRow(
                    transportName = state.diagnostics.transportName,
                    codecName = state.diagnostics.codecName,
                    bitrateKbps = state.diagnostics.bitrateKbps,
                    sleepTimerMinutes = state.sleepTimerMinutes,
                    sleepRemainingSec = state.sleepRemainingSec,
                    accentState = accentState
                )

                Spacer(modifier = Modifier.height(18.dp))

                TrackMetadataPanel(
                    title = np?.title,
                    artist = np?.artist,
                    album = np?.album,
                    sourceUi = sourceUi
                )

                Spacer(modifier = Modifier.height(22.dp))

                SpectrumVisualizerCanvas(
                    barsProvider = spectrumBarsProvider ?: { state.spectrumBars },
                    isPlaying = isPlaying,
                    accentProvider = { accentState.value }
                )

                Spacer(modifier = Modifier.height(18.dp))

                TvPlaybackTimelineSection(
                    nowPlaying = np,
                    accentState = accentState,
                    isAmbientClock = state.isAmbientClock,
                    shouldRequestFocus = shouldRequestFocus,
                    seekFocusRequester = seekFocusRequester,
                    playFocusRequester = playFocusRequester,
                    onSeekTo = onSeekTo,
                    elapsedClockMs = elapsedClockMs
                )

                Spacer(modifier = Modifier.height(18.dp))

                TransportControlsRow(
                    isPlaying = isPlaying,
                    canSeek = canSeek,
                    lyricsVisible = showLyrics,
                    accentState = accentState,
                    onAccentState = onAccentState,
                    playBtnCorner = playBtnCorner,
                    playFocusRequester = playFocusRequester,
                    previousFocusRequester = previousFocusRequester,
                    seekFocusRequester = seekFocusRequester,
                    lyricsFocusRequester = lyricsFocusRequester,
                    lyricsEntryTargetProvider = lyricsEntryTargetProvider,
                    onPrevious = onPrevious,
                    onTogglePlayPause = onTogglePlayPause,
                    onNext = onNext,
                    onOpenHistory = onOpenHistory,
                    onEnableAmbient = onEnableAmbient,
                    onReturnAudioToPhone = onReturnAudioToPhone,
                    onToggleLyrics = { showLyrics = !showLyrics },
                    onOpenDrawer = onOpenDrawer,
                    sourceUi = sourceUi
                )

                Spacer(modifier = Modifier.height(18.dp))

                StatusChipsRow(
                    eqPreset = state.eqPreset,
                    customEqEnabled = state.customEqEnabled,
                    latencyProfile = state.latencyProfile,
                    targetBufferMs = state.diagnostics.targetBufferMs,
                    toslinkKeepAliveEnabled = state.toslinkKeepAliveEnabled,
                    accentState = accentState
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TvLyricsPanel(
    lyrics: LyricsPayload?,
    nowPlaying: NowPlayingPayload?,
    isPlaying: Boolean,
    canSeek: Boolean,
    isAmbient: Boolean,
    audioDelayMs: Long,
    audioDelayProvider: (() -> Long)? = null,
    lyricsOffsetMs: Long,
    lyricsFontSize: LyricsFontSize = LyricsFontSize.NORMAL,
    accentState: State<Color>,
    onSeekTo: (Long) -> Unit,
    onAdjustOffsetMs: (Long) -> Unit,
    onResetOffsetMs: () -> Unit,
    elapsedClockMs: () -> Long = SystemClock::elapsedRealtime,
    entryRequesterRef: Array<(() -> FocusRequester?)?> = remember { arrayOfNulls(1) },
    previousFocusRequester: FocusRequester = remember { FocusRequester() },
    sourceUi: SourceDevicePresentation = TvSourceDeviceUi.resolve(null),
    modifier: Modifier = Modifier
) {
    SideEffect { tvLyricsPanelRecompositionCountForTest++ }
    val accentProvider: () -> Color = remember(accentState) { { accentState.value } }
    val matchedLyrics = lyrics?.takeIf { candidate ->
        nowPlaying != null && LrcParser.isTrackMatch(candidate.trackKey, nowPlaying)
    } ?: lyrics?.takeIf { nowPlaying == null }
    val trackKey = matchedLyrics?.trackKey ?: ""
    val latestNowPlaying = rememberUpdatedState(nowPlaying)
    val latestAudioDelay = rememberUpdatedState(audioDelayMs)
    val latestAudioDelayProvider = rememberUpdatedState(audioDelayProvider)
    val latestOffsetMs = rememberUpdatedState(lyricsOffsetMs)
    val syncedLines = if (matchedLyrics?.status == LyricsStatus.SYNCED) matchedLyrics.lines else emptyList()
    val plainLines = remember(matchedLyrics?.status, matchedLyrics?.plainText) {
        if (matchedLyrics?.status == LyricsStatus.PLAIN) {
            matchedLyrics.plainText.orEmpty().lines().filter { it.isNotBlank() }
        } else {
            emptyList()
        }
    }
    val latestSyncedLines = rememberUpdatedState(syncedLines)
    val latestPlainLines = rememberUpdatedState(plainLines)
    val latestLyricsStatus = rememberUpdatedState(matchedLyrics?.status)
    val shouldTick = syncedLines.isNotEmpty() && isPlaying && !isAmbient

    fun computeActiveLineIndex(clockMs: Long = elapsedClockMs()): Int {
        val lines = latestSyncedLines.value
        if (lines.isEmpty()) return -1
        val cur = latestNowPlaying.value ?: return -1
        val elapsed = if (cur.updatedAtRealtimeMs > 0L) {
            (clockMs - cur.updatedAtRealtimeMs).coerceAtLeast(0L)
        } else {
            0L
        }
        val posMs = TvPlaybackFormatter.interpolatedPositionMs(
            positionMs = cur.positionMs,
            durationMs = cur.durationMs,
            playbackSpeed = cur.playbackSpeed,
            isPlaying = cur.isPlaying,
            elapsedDeltaMs = elapsed
        )
        return LrcParser.findActiveLineIndex(
            lines = lines,
            positionMs = posMs,
            audioDelayMs = latestAudioDelayProvider.value?.invoke() ?: latestAudioDelay.value,
            manualOffsetMs = latestOffsetMs.value
        )
    }

    var activeLineIndex by remember(trackKey, matchedLyrics?.status) {
        mutableIntStateOf(
            Snapshot.withoutReadObservation { computeActiveLineIndex() }
        )
    }

    LaunchedEffect(
        shouldTick,
        trackKey,
        matchedLyrics?.status,
        syncedLines,
        nowPlaying,
        lyricsOffsetMs,
        audioDelayMs
    ) {
        fun refreshActiveLine() {
            val next = computeActiveLineIndex(elapsedClockMs())
            if (next != activeLineIndex) {
                activeLineIndex = next
            }
        }
        refreshActiveLine()
        val audioDelayCollector = launch {
            snapshotFlow {
                latestAudioDelayProvider.value?.invoke() ?: latestAudioDelay.value
            }.distinctUntilChanged().collect {
                refreshActiveLine()
            }
        }
        if (shouldTick) {
            while (isActive) {
                delay(100L)
                refreshActiveLine()
            }
        }
        audioDelayCollector.join()
    }

    val listState = rememberLazyListState()
    var manualBrowsePaused by remember(trackKey) { mutableStateOf(false) }
    var browseActivitySeq by remember(trackKey) { mutableIntStateOf(0) }
    var isProgrammaticScroll by remember(listState) { mutableStateOf(false) }
    var pendingSeekTargetIndex by remember(trackKey) { mutableIntStateOf(-1) }
    var pendingAutoFocusIndex by remember(trackKey, matchedLyrics?.status) { mutableIntStateOf(-1) }
    var targetRowComposedSeq by remember(trackKey, matchedLyrics?.status) { mutableIntStateOf(0) }
    var listHasFocus by remember { mutableStateOf(false) }
    var focusedRowIndex by remember(trackKey, matchedLyrics?.status) { mutableIntStateOf(-1) }
    val latestActiveLineIndex = rememberUpdatedState(activeLineIndex)
    val rowFocusRequesters = remember { mutableMapOf<Int, FocusRequester>() }
    val latestRowFocusRequesters = rememberUpdatedState(rowFocusRequesters)
    val listHoldFocusRequester = remember { FocusRequester() }
    val offsetMinusFocusRequester = remember { FocusRequester() }
    val offsetResetFocusRequester = remember { FocusRequester() }
    val offsetPlusFocusRequester = remember { FocusRequester() }
    var lastFocusedOffsetChipRequester by remember { mutableStateOf(offsetMinusFocusRequester) }
    val handlingEntryFocusRedirect = remember { booleanArrayOf(false) }

    fun resolveEntryTargetIndex(): Int {
        val layoutInfo = listState.layoutInfo
        val visible = layoutInfo.visibleItemsInfo
        val usableEnd = (layoutInfo.viewportEndOffset - layoutInfo.afterContentPadding).coerceAtLeast(1)
        val firstCleanVisible = visible.firstOrNull { item ->
            item.offset >= 0 && (item.offset + item.size) <= usableEnd
        }?.index
            ?: visible.firstOrNull { item ->
                item.offset >= 0 && item.offset < layoutInfo.viewportEndOffset
            }?.index
            ?: visible.firstOrNull { item ->
                item.offset + item.size > 0 && item.offset < layoutInfo.viewportEndOffset
            }?.index
            ?: visible.firstOrNull()?.index
            ?: 0

        val currentSynced = latestSyncedLines.value
        val currentPlain = latestPlainLines.value
        return when (latestLyricsStatus.value) {
            LyricsStatus.SYNCED -> {
                if (currentSynced.isEmpty()) {
                    -1
                } else if (visible.isEmpty()) {
                    listState.firstVisibleItemIndex.coerceIn(0, currentSynced.lastIndex)
                } else {
                    val active = latestActiveLineIndex.value
                    val activeVisible = active >= 0 && visible.any { item ->
                        item.index == active &&
                            item.offset >= 0 &&
                            item.offset < usableEnd &&
                            ((item.offset + item.size) <= usableEnd || item.size >= usableEnd)
                    }
                    if (activeVisible) active else firstCleanVisible.coerceIn(0, currentSynced.lastIndex)
                }
            }
            LyricsStatus.PLAIN -> {
                if (currentPlain.isEmpty()) {
                    -1
                } else if (visible.isEmpty()) {
                    listState.firstVisibleItemIndex.coerceIn(0, currentPlain.lastIndex)
                } else {
                    firstCleanVisible.coerceIn(0, currentPlain.lastIndex)
                }
            }
            else -> -1
        }
    }

    fun resolveEntryRowRequester(): FocusRequester? {
        val requesters = latestRowFocusRequesters.value
        val targetIdx = resolveEntryTargetIndex()
        val directReq = targetIdx.takeIf { it >= 0 }?.let { requesters[it] }
        if (directReq != null) return directReq
        return listState.layoutInfo.visibleItemsInfo
            .asSequence()
            .mapNotNull { requesters[it.index] }
            .firstOrNull()
    }

    DisposableEffect(entryRequesterRef, trackKey, matchedLyrics?.status) {
        val provider: () -> FocusRequester? = { resolveEntryRowRequester() }
        entryRequesterRef[0] = provider
        onDispose {
            if (entryRequesterRef[0] === provider) {
                entryRequesterRef[0] = null
            }
        }
    }

    fun requestEntryRowFocus(): Boolean {
        if (handlingEntryFocusRedirect[0]) return false
        handlingEntryFocusRedirect[0] = true
        try {
            val targetReq = resolveEntryRowRequester() ?: return false
            if (runCatching { targetReq.requestFocus() }.getOrDefault(false)) {
                return true
            }
            val requesters = latestRowFocusRequesters.value
            val anyVisibleReq = listState.layoutInfo.visibleItemsInfo
                .asSequence()
                .mapNotNull { requesters[it.index] }
                .firstOrNull { it !== targetReq }
            return anyVisibleReq != null && runCatching { anyVisibleReq.requestFocus() }.getOrDefault(false)
        } finally {
            handlingEntryFocusRedirect[0] = false
        }
    }

    fun clearPendingAutoFocusSafely(preferredIndex: Int = -1) {
        val wasHoldFocused = listHasFocus && focusedRowIndex < 0 && pendingAutoFocusIndex >= 0
        pendingAutoFocusIndex = -1
        if (wasHoldFocused) {
            val requesters = latestRowFocusRequesters.value
            val directReq = preferredIndex.takeIf { it >= 0 }?.let { requesters[it] }
            if (directReq != null && runCatching { directReq.requestFocus() }.getOrDefault(false)) {
                return
            }
            val anyVisibleReq = listState.layoutInfo.visibleItemsInfo
                .firstOrNull { requesters[it.index] != null }
                ?.let { requesters[it.index] }
            if (anyVisibleReq == null || !runCatching { anyVisibleReq.requestFocus() }.getOrDefault(false)) {
                requestEntryRowFocus()
            }
        }
    }

    val lyricsBringIntoViewSpec = remember {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(
                offset: Float,
                size: Float,
                containerSize: Float
            ): Float {
                if (isProgrammaticScroll) return 0f
                if (containerSize <= 0f || size <= 0f) return 0f
                val maxTargetTop = (containerSize - size).coerceAtLeast(0f)
                val targetTop = (containerSize * LYRICS_UPPER_THIRD_FRACTION).coerceIn(0f, maxTargetTop)
                return offset - targetTop
            }
        }
    }

    LaunchedEffect(trackKey) {
        snapshotFlow { browseActivitySeq }
            .collectLatest { seq ->
                if (seq > 0) {
                    manualBrowsePaused = true
                    delay(4_500L)
                    manualBrowsePaused = false
                    browseActivitySeq = 0
                } else if (pendingSeekTargetIndex < 0) {
                    manualBrowsePaused = false
                }
            }
    }

    LaunchedEffect(trackKey) {
        snapshotFlow { pendingSeekTargetIndex }
            .collectLatest { seekTarget ->
                if (seekTarget >= 0) {
                    delay(900L)
                    pendingSeekTargetIndex = -1
                    manualBrowsePaused = false
                    browseActivitySeq = 0
                }
            }
    }

    LaunchedEffect(trackKey) {
        snapshotFlow {
            LyricsAutoResumeSnapshot(
                activeLineIndex = activeLineIndex,
                focusedRowIndex = focusedRowIndex,
                manualBrowsePaused = manualBrowsePaused,
                pendingSeekTargetIndex = pendingSeekTargetIndex
            )
        }.collect { snap ->
            val seekTarget = snap.pendingSeekTargetIndex
            if (seekTarget >= 0) {
                if (snap.activeLineIndex == seekTarget) {
                    pendingSeekTargetIndex = -1
                    manualBrowsePaused = false
                    browseActivitySeq = 0
                }
                return@collect
            }
            if (snap.manualBrowsePaused && snap.activeLineIndex >= 0 && snap.focusedRowIndex == snap.activeLineIndex) {
                manualBrowsePaused = false
                browseActivitySeq = 0
            }
        }
    }

    LaunchedEffect(listState, trackKey, matchedLyrics?.status) {
        snapshotFlow { listState.isScrollInProgress }
            .collect { inProgress ->
                val activeIdx = activeLineIndex
                val focusedOnActive = listHasFocus && activeIdx >= 0 && focusedRowIndex == activeIdx
                if (inProgress && !isProgrammaticScroll && pendingSeekTargetIndex < 0 && !focusedOnActive) {
                    browseActivitySeq++
                }
            }
    }

    LaunchedEffect(trackKey, matchedLyrics?.status) {
        snapshotFlow {
            Triple(pendingAutoFocusIndex, targetRowComposedSeq, manualBrowsePaused)
        }.collectLatest { (target, _, paused) ->
            if (target >= 0 && !paused) {
                val req = rowFocusRequesters[target]
                if (req != null) {
                    withFrameNanos {}
                    if (pendingAutoFocusIndex == target && !manualBrowsePaused) {
                        runCatching { req.requestFocus() }
                        pendingAutoFocusIndex = -1
                    }
                }
            }
        }
    }

    LaunchedEffect(listState, trackKey, matchedLyrics?.status, matchedLyrics?.plainText) {
        if (matchedLyrics?.status == LyricsStatus.PLAIN) {
            isProgrammaticScroll = true
            try {
                listState.scrollToItem(0, 0)
            } finally {
                isProgrammaticScroll = false
            }
        }
    }

    LaunchedEffect(listState, trackKey, matchedLyrics?.status) {
        if (matchedLyrics?.status != LyricsStatus.SYNCED) return@LaunchedEffect
        var hasPositionedInitial = false
        var currentScrollJob: Job? = null
        var scrollGeneration = 0L
        val triggerChannel = Channel<Unit>(Channel.CONFLATED)

        try {
            suspend fun alignTargetToOffset(
                targetIdx: Int,
                desiredOffsetPx: Int,
                thresholdPx: Float,
                durationMillis: Int
            ) {
                val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == targetIdx } ?: return
                val deltaPx = (item.offset - desiredOffsetPx).toFloat()
                val canMove = (deltaPx > 0f && listState.canScrollForward) ||
                    (deltaPx < 0f && listState.canScrollBackward)
                if (abs(deltaPx) > thresholdPx && canMove) {
                    if (durationMillis > 0) {
                        listState.animateScrollBy(
                            value = deltaPx,
                            animationSpec = tween(durationMillis = durationMillis, easing = FastOutSlowInEasing)
                        )
                    } else {
                        listState.scrollBy(deltaPx)
                    }
                }
            }

            suspend fun prepareFocusBeforeScroll(targetIdx: Int, shouldPreserveFocus: Boolean) {
                if (!shouldPreserveFocus) return
                val directReq = rowFocusRequesters[targetIdx]
                if (directReq != null) {
                    pendingAutoFocusIndex = -1
                    runCatching { directReq.requestFocus() }
                } else {
                    pendingAutoFocusIndex = targetIdx
                    focusedRowIndex = -1
                    withFrameNanos {}
                    runCatching { listHoldFocusRequester.requestFocus() }
                }
            }

            fun completeFocusAfterScroll(targetIdx: Int, shouldPreserveFocus: Boolean) {
                if (shouldPreserveFocus && focusedRowIndex != targetIdx) {
                    val req = rowFocusRequesters[targetIdx]
                    if (req != null) {
                        pendingAutoFocusIndex = -1
                        runCatching { req.requestFocus() }
                    }
                }
            }

            launch {
                snapshotFlow { Triple(activeLineIndex, manualBrowsePaused, syncedLines.size) }
                    .collect { (target, paused, size) ->
                        if (paused || size == 0) {
                            scrollGeneration++
                            currentScrollJob?.cancel()
                            isProgrammaticScroll = false
                            if (paused || target < 0) {
                                clearPendingAutoFocusSafely()
                            }
                        } else if (target < 0) {
                            if (currentScrollJob?.isActive == true) {
                                scrollGeneration++
                                currentScrollJob?.cancel()
                            }
                            triggerChannel.trySend(Unit)
                        } else {
                            if (currentScrollJob?.isActive == true && !isIndexNearbyVisible(listState.layoutInfo.visibleItemsInfo, target, maxDistance = 2)) {
                                scrollGeneration++
                                currentScrollJob?.cancel()
                            }
                            triggerChannel.trySend(Unit)
                        }
                    }
            }

            for (ignored in triggerChannel) {
                currentScrollJob?.join()
                currentScrollJob = null
                val target = activeLineIndex
                val totalLines = syncedLines.size
                if (manualBrowsePaused || totalLines <= 0) {
                    clearPendingAutoFocusSafely()
                    isProgrammaticScroll = false
                    continue
                }

                var layoutWaits = 0
                while (listState.layoutInfo.viewportSize.height == 0 && layoutWaits < 6) {
                    withFrameNanos {}
                    layoutWaits++
                }
                val layoutInfo = listState.layoutInfo
                val viewportHeight = layoutInfo.viewportSize.height
                if (viewportHeight <= 0) {
                    isProgrammaticScroll = false
                    continue
                }

                val shouldPreserveFocus = listHasFocus || pendingAutoFocusIndex >= 0
                if (target < 0) {
                    val atTop = listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
                    if (!hasPositionedInitial) {
                        hasPositionedInitial = true
                        if (!atTop) {
                            isProgrammaticScroll = true
                            try {
                                prepareFocusBeforeScroll(0, shouldPreserveFocus)
                                listState.scrollToItem(0, 0)
                                completeFocusAfterScroll(0, shouldPreserveFocus)
                            } finally {
                                clearPendingAutoFocusSafely(0)
                                isProgrammaticScroll = false
                            }
                        }
                        continue
                    }
                    if (atTop) {
                        clearPendingAutoFocusSafely(0)
                        isProgrammaticScroll = false
                        continue
                    }
                    val myGen = ++scrollGeneration
                    isProgrammaticScroll = true
                    currentScrollJob = launch {
                        try {
                            prepareFocusBeforeScroll(0, shouldPreserveFocus)
                            if (listState.layoutInfo.visibleItemsInfo.any { it.index == 0 }) {
                                alignTargetToOffset(0, desiredOffsetPx = 0, thresholdPx = 3f, durationMillis = 500)
                            } else {
                                listState.animateScrollToItem(index = 0, scrollOffset = 0)
                            }
                            completeFocusAfterScroll(0, shouldPreserveFocus)
                            while (listState.isScrollInProgress) {
                                withFrameNanos {}
                            }
                        } finally {
                            if (manualBrowsePaused || activeLineIndex < 0 || focusedRowIndex == 0) {
                                clearPendingAutoFocusSafely(0)
                            }
                            if (myGen == scrollGeneration) {
                                isProgrammaticScroll = false
                            }
                        }
                    }
                    currentScrollJob?.join()
                    if (!manualBrowsePaused && activeLineIndex >= 0) {
                        triggerChannel.trySend(Unit)
                    }
                    continue
                }

                val clampedTarget = target.coerceIn(0, totalLines - 1)
                val desiredItemOffset = ((viewportHeight * LYRICS_UPPER_THIRD_FRACTION).roundToInt() - layoutInfo.beforeContentPadding)
                    .coerceAtLeast(0)
                val currentItem = layoutInfo.visibleItemsInfo.firstOrNull { it.index == clampedTarget }
                val currentDeltaPx = currentItem?.let { (it.offset - desiredItemOffset).toFloat() }
                val alreadySettled = currentDeltaPx != null &&
                    (abs(currentDeltaPx) <= 3f ||
                        (currentDeltaPx > 0f && !listState.canScrollForward) ||
                        (currentDeltaPx < 0f && !listState.canScrollBackward))

                if (!hasPositionedInitial) {
                    hasPositionedInitial = true
                    isProgrammaticScroll = true
                    try {
                        prepareFocusBeforeScroll(clampedTarget, shouldPreserveFocus)
                        if (!alreadySettled) {
                            listState.scrollToItem(index = clampedTarget, scrollOffset = -desiredItemOffset)
                            withFrameNanos {}
                            val updatedLayout = listState.layoutInfo
                            val refinedOffset = ((updatedLayout.viewportSize.height * LYRICS_UPPER_THIRD_FRACTION).roundToInt() - updatedLayout.beforeContentPadding)
                                .coerceAtLeast(0)
                            alignTargetToOffset(
                                targetIdx = clampedTarget,
                                desiredOffsetPx = refinedOffset,
                                thresholdPx = 3f,
                                durationMillis = 0
                            )
                        }
                        completeFocusAfterScroll(clampedTarget, shouldPreserveFocus)
                        withFrameNanos {}
                    } finally {
                        if (manualBrowsePaused || activeLineIndex < 0 || focusedRowIndex == clampedTarget) {
                            clearPendingAutoFocusSafely(clampedTarget)
                        }
                        isProgrammaticScroll = false
                    }
                    continue
                }

                if (alreadySettled) {
                    completeFocusAfterScroll(clampedTarget, shouldPreserveFocus)
                    isProgrammaticScroll = false
                    continue
                }

                val myGen = ++scrollGeneration
                isProgrammaticScroll = true
                currentScrollJob = launch {
                    try {
                        prepareFocusBeforeScroll(clampedTarget, shouldPreserveFocus)
                        val visibleNow = listState.layoutInfo.visibleItemsInfo
                        val gapPx = listState.layoutInfo.mainAxisItemSpacing
                        val visibleItem = visibleNow.firstOrNull { it.index == clampedTarget }
                        if (visibleItem != null) {
                            alignTargetToOffset(
                                targetIdx = clampedTarget,
                                desiredOffsetPx = desiredItemOffset,
                                thresholdPx = 3f,
                                durationMillis = 500
                            )
                        } else if (visibleNow.isNotEmpty() && isIndexNearbyVisible(visibleNow, clampedTarget, maxDistance = 2)) {
                            val avgSpanPx = visibleNow.sumOf { it.size + gapPx }.toFloat() / visibleNow.size.coerceAtLeast(1)
                            val minVis = visibleNow.first()
                            val maxVis = visibleNow.last()
                            val estimatedDeltaPx = if (clampedTarget > maxVis.index) {
                                (maxVis.offset + maxVis.size + gapPx + (clampedTarget - maxVis.index - 1) * avgSpanPx) - desiredItemOffset
                            } else {
                                (minVis.offset - (minVis.index - clampedTarget) * avgSpanPx) - desiredItemOffset
                            }
                            if (abs(estimatedDeltaPx) > 3f) {
                                listState.animateScrollBy(
                                    value = estimatedDeltaPx,
                                    animationSpec = tween(durationMillis = 500, easing = FastOutSlowInEasing)
                                )
                            }
                            alignTargetToOffset(
                                targetIdx = clampedTarget,
                                desiredOffsetPx = desiredItemOffset,
                                thresholdPx = 6f,
                                durationMillis = 180
                            )
                        } else {
                            listState.animateScrollToItem(index = clampedTarget, scrollOffset = -desiredItemOffset)
                            withFrameNanos {}
                            alignTargetToOffset(
                                targetIdx = clampedTarget,
                                desiredOffsetPx = desiredItemOffset,
                                thresholdPx = 6f,
                                durationMillis = 220
                            )
                        }
                        completeFocusAfterScroll(clampedTarget, shouldPreserveFocus)
                        while (listState.isScrollInProgress) {
                            withFrameNanos {}
                        }
                    } finally {
                        if (manualBrowsePaused || activeLineIndex < 0 || focusedRowIndex == clampedTarget) {
                            clearPendingAutoFocusSafely(clampedTarget)
                        }
                        if (myGen == scrollGeneration) {
                            isProgrammaticScroll = false
                        }
                    }
                }
                currentScrollJob?.join()
                if (!manualBrowsePaused &&
                    ((activeLineIndex >= 0 && activeLineIndex != clampedTarget) ||
                        (activeLineIndex < 0 && (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0)))
                ) {
                    triggerChannel.trySend(Unit)
                }
            }
        } finally {
            isProgrammaticScroll = false
        }
    }

    val canFocusSyncedList = matchedLyrics?.status == LyricsStatus.SYNCED && syncedLines.isNotEmpty()

    val listContainerModifier = remember(listState, previousFocusRequester, trackKey, matchedLyrics?.status) {
        Modifier
            .fillMaxSize()
            .onFocusChanged { focusState ->
                listHasFocus = focusState.hasFocus
                if (!focusState.hasFocus) {
                    focusedRowIndex = -1
                }
            }
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown) {
                    if (ev.key == Key.DirectionRight) {
                        clearPendingAutoFocusSafely(activeLineIndex)
                        if (runCatching { previousFocusRequester.requestFocus() }.getOrDefault(false)) {
                            return@onPreviewKeyEvent true
                        }
                    }
                    if (ev.key == Key.DirectionUp &&
                        focusedRowIndex == 0 &&
                        latestLyricsStatus.value == LyricsStatus.SYNCED
                    ) {
                        clearPendingAutoFocusSafely(activeLineIndex)
                        if (runCatching { lastFocusedOffsetChipRequester.requestFocus() }.getOrDefault(false)) {
                            return@onPreviewKeyEvent true
                        }
                    }
                }
                val isNavKey = ev.type == KeyEventType.KeyDown &&
                    (ev.key == Key.DirectionUp ||
                        ev.key == Key.DirectionDown ||
                        ev.key == Key.PageUp ||
                        ev.key == Key.PageDown)
                if (isNavKey) {
                    if (pendingAutoFocusIndex >= 0) {
                        clearPendingAutoFocusSafely(activeLineIndex)
                    }
                    val exitingTopToChips = ev.key == Key.DirectionUp &&
                        focusedRowIndex == 0 &&
                        latestLyricsStatus.value == LyricsStatus.SYNCED
                    if (!exitingTopToChips && (manualBrowsePaused || (focusedRowIndex >= 0 && focusedRowIndex != activeLineIndex))) {
                        browseActivitySeq++
                    }
                }
                false
            }
    }

    val listBrowseModifier = remember(trackKey, matchedLyrics?.status) {
        Modifier
            .fillMaxSize()
            .testTag("tv_lyrics_list")
            .verticalFadingEdge(
                topFadeHeight = 34.dp,
                bottomFadeHeight = 50.dp
            )
    }

    val cardShape = remember { RoundedCornerShape(24.dp) }
    Column(
        modifier = modifier
            .testTag("tv_lyrics_panel")
            .clip(cardShape)
            .background(Color.White.copy(alpha = 0.08f))
            .border(1.2.dp, Color.White.copy(alpha = 0.16f), cardShape)
            .padding(horizontal = 14.dp, vertical = 14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DynamicTintIcon(
                    imageVector = Icons.Rounded.Lyrics,
                    contentDescription = null,
                    tintProvider = accentProvider,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = stringResource(R.string.tv_lyrics_title),
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            val badgeText = when (matchedLyrics?.status) {
                LyricsStatus.SYNCED -> matchedLyrics.source?.let {
                    stringResource(R.string.tv_lyrics_badge_sync, it)
                } ?: stringResource(R.string.tv_lyrics_badge_sync_short)
                LyricsStatus.PLAIN -> matchedLyrics.source?.let {
                    stringResource(R.string.tv_lyrics_badge_text, it)
                } ?: stringResource(R.string.tv_lyrics_badge_text_short)
                LyricsStatus.LOADING -> stringResource(R.string.tv_lyrics_badge_searching)
                else -> stringResource(R.string.tv_lyrics_badge_text_short)
            }
            StatusChip(text = badgeText, active = matchedLyrics?.status == LyricsStatus.SYNCED, accentProvider = accentProvider)
        }

        Spacer(modifier = Modifier.height(8.dp))

        if (matchedLyrics?.status == LyricsStatus.SYNCED) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TvLyricsOffsetChip(
                    text = stringResource(R.string.tv_lyrics_offset_minus),
                    active = false,
                    accentProvider = accentProvider,
                    modifier = Modifier
                        .testTag("tv_lyrics_offset_minus")
                        .focusRequester(offsetMinusFocusRequester)
                        .onFocusChanged { if (it.isFocused) lastFocusedOffsetChipRequester = offsetMinusFocusRequester }
                        .focusProperties {
                            if (canFocusSyncedList) {
                                down = resolveEntryRowRequester() ?: FocusRequester.Default
                            }
                        },
                    onClick = { onAdjustOffsetMs(-500L) }
                )
                val formattedOffset = if (lyricsOffsetMs == 0L) "0.0" else "%+.1f".format(Locale.US, lyricsOffsetMs / 1000.0)
                TvLyricsOffsetChip(
                    text = stringResource(R.string.tv_lyrics_offset_value, formattedOffset),
                    active = lyricsOffsetMs != 0L,
                    accentProvider = accentProvider,
                    modifier = Modifier
                        .testTag("tv_lyrics_offset_reset")
                        .focusRequester(offsetResetFocusRequester)
                        .onFocusChanged { if (it.isFocused) lastFocusedOffsetChipRequester = offsetResetFocusRequester }
                        .focusProperties {
                            if (canFocusSyncedList) {
                                down = resolveEntryRowRequester() ?: FocusRequester.Default
                            }
                        },
                    onClick = onResetOffsetMs
                )
                TvLyricsOffsetChip(
                    text = stringResource(R.string.tv_lyrics_offset_plus),
                    active = false,
                    accentProvider = accentProvider,
                    modifier = Modifier
                        .testTag("tv_lyrics_offset_plus")
                        .focusRequester(offsetPlusFocusRequester)
                        .onFocusChanged { if (it.isFocused) lastFocusedOffsetChipRequester = offsetPlusFocusRequester }
                        .focusProperties {
                            right = previousFocusRequester
                            if (canFocusSyncedList) {
                                down = resolveEntryRowRequester() ?: FocusRequester.Default
                            }
                        },
                    onClick = { onAdjustOffsetMs(500L) }
                )
            }
        }

        when (matchedLyrics?.status) {
            LyricsStatus.SYNCED -> {
                Box(modifier = listContainerModifier) {
                    Spacer(
                        modifier = Modifier
                            .size(1.dp)
                            .align(Alignment.TopStart)
                            .focusRequester(listHoldFocusRequester)
                            .focusProperties {
                                canFocus = pendingAutoFocusIndex >= 0
                                right = previousFocusRequester
                            }
                            .focusable()
                    )
                    CompositionLocalProvider(LocalBringIntoViewSpec provides lyricsBringIntoViewSpec) {
                        LazyColumn(
                            state = listState,
                            modifier = listBrowseModifier,
                            contentPadding = PaddingValues(top = 34.dp, bottom = 52.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            itemsIndexed(
                                items = syncedLines,
                                key = { index, line -> "${index}_${line.startTimeMs}" },
                                contentType = { _, _ -> "synced_lyric_line" }
                            ) { index, line ->
                                SideEffect { tvLyricsItemScopeRecompositionCountForTest++ }
                                val rowRequester = remember(index) { FocusRequester() }
                                DisposableEffect(rowFocusRequesters, index, rowRequester) {
                                    rowFocusRequesters[index] = rowRequester
                                    if (index == pendingAutoFocusIndex) {
                                        targetRowComposedSeq++
                                    }
                                    onDispose {
                                        if (rowFocusRequesters[index] === rowRequester) {
                                            rowFocusRequesters.remove(index)
                                        }
                                    }
                                }
                                val rowBaseMod = remember(index, rowRequester, previousFocusRequester) {
                                    Modifier
                                        .focusProperties {
                                            right = previousFocusRequester
                                            if (index == 0) {
                                                up = lastFocusedOffsetChipRequester
                                            }
                                        }
                                        .focusRequester(rowRequester)
                                }
                                val isActive = index == activeLineIndex
                                val isPast = activeLineIndex >= 0 && index < activeLineIndex
                                val startTimeMs = line.startTimeMs
                                val onRowFocusChanged = remember(index, trackKey, matchedLyrics?.status) {
                                    { rowFocused: Boolean ->
                                        if (rowFocused) {
                                            focusedRowIndex = index
                                            if (!isProgrammaticScroll && activeLineIndex >= 0 && index != activeLineIndex) {
                                                pendingSeekTargetIndex = -1
                                                browseActivitySeq++
                                                manualBrowsePaused = true
                                            } else if (
                                                index == activeLineIndex &&
                                                activeLineIndex >= 0 &&
                                                (manualBrowsePaused || browseActivitySeq > 0) &&
                                                (pendingSeekTargetIndex < 0 || pendingSeekTargetIndex == index)
                                            ) {
                                                pendingSeekTargetIndex = -1
                                                manualBrowsePaused = false
                                                browseActivitySeq = 0
                                            }
                                        }
                                    }
                                }
                                val onRowClick = remember(index, canSeek, startTimeMs, onSeekTo, trackKey, matchedLyrics?.status) {
                                    {
                                        if (canSeek) {
                                            pendingSeekTargetIndex = index
                                            manualBrowsePaused = true
                                            browseActivitySeq = 0
                                            onSeekTo(startTimeMs)
                                        }
                                    }
                                }
                                TvSyncedLyricRow(
                                    index = index,
                                    text = line.text,
                                    isActive = isActive,
                                    isPast = isPast,
                                    canSeek = canSeek,
                                    lyricsFontSize = lyricsFontSize,
                                    accentProvider = accentProvider,
                                    modifier = rowBaseMod,
                                    onFocusChanged = onRowFocusChanged,
                                    onClick = onRowClick
                                )
                            }
                        }
                    }
                }
            }
            LyricsStatus.PLAIN -> {
                Box(modifier = listContainerModifier) {
                    CompositionLocalProvider(LocalBringIntoViewSpec provides lyricsBringIntoViewSpec) {
                        LazyColumn(
                            state = listState,
                            modifier = listBrowseModifier,
                            contentPadding = PaddingValues(top = 34.dp, bottom = 52.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            itemsIndexed(
                                items = plainLines,
                                key = { index, _ -> index },
                                contentType = { _, _ -> "plain_lyric_line" }
                            ) { index, line ->
                                SideEffect { tvLyricsItemScopeRecompositionCountForTest++ }
                                val rowRequester = remember(index) { FocusRequester() }
                                DisposableEffect(rowFocusRequesters, index, rowRequester) {
                                    rowFocusRequesters[index] = rowRequester
                                    onDispose {
                                        if (rowFocusRequesters[index] === rowRequester) {
                                            rowFocusRequesters.remove(index)
                                        }
                                    }
                                }
                                val rowRightMod = remember(index, rowRequester, previousFocusRequester) {
                                    Modifier
                                        .focusProperties { right = previousFocusRequester }
                                        .focusRequester(rowRequester)
                                }
                                TvPlainLyricRow(
                                    index = index,
                                    text = line,
                                    lyricsFontSize = lyricsFontSize,
                                    accentProvider = accentProvider,
                                    modifier = rowRightMod
                                )
                            }
                        }
                    }
                }
            }
            LyricsStatus.LOADING -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(R.string.tv_lyrics_loading),
                        color = Color(0xFFD5C4D0),
                        fontSize = 15.sp
                    )
                }
            }
            LyricsStatus.NOT_FOUND -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(R.string.tv_lyrics_not_found),
                        color = Color(0xFFD5C4D0),
                        fontSize = 15.sp
                    )
                }
            }
            LyricsStatus.ERROR -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(R.string.tv_lyrics_error),
                        color = Color(0xFFD5C4D0),
                        fontSize = 15.sp
                    )
                }
            }
            null, LyricsStatus.EMPTY -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(sourceUi.lyricsEmptyHintRes),
                        color = Color(0xFFD5C4D0),
                        fontSize = 14.sp,
                        lineHeight = 20.sp
                    )
                }
            }
        }
    }
}

private fun isIndexNearbyVisible(
    visibleItems: List<LazyListItemInfo>,
    targetIndex: Int,
    maxDistance: Int
): Boolean {
    if (visibleItems.isEmpty()) return false
    val minIdx = visibleItems.first().index
    val maxIdx = visibleItems.last().index
    return targetIndex in (minIdx - maxDistance)..(maxIdx + maxDistance)
}

private fun Modifier.verticalFadingEdge(
    topFadeHeight: Dp = 34.dp,
    bottomFadeHeight: Dp = 50.dp
): Modifier = this
    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
    .drawWithCache {
        val w = size.width
        val h = size.height
        val topPx = topFadeHeight.toPx().coerceIn(0f, h * 0.35f)
        val botPx = bottomFadeHeight.toPx().coerceIn(0f, h * 0.45f)
        val botStartY = (h - botPx).coerceAtLeast(0f)
        val topSize = Size(w, topPx)
        val botTopLeft = Offset(0f, botStartY)
        val botSize = Size(w, botPx)
        val topBrush = if (w > 0f && topPx > 0f) {
            Brush.verticalGradient(
                colorStops = arrayOf(
                    0.00f to Color.Transparent,
                    0.28f to Color.Black.copy(alpha = 0.18f),
                    0.62f to Color.Black.copy(alpha = 0.68f),
                    1.00f to Color.Black
                ),
                startY = 0f,
                endY = topPx
            )
        } else {
            null
        }
        val botBrush = if (w > 0f && botPx > 0f) {
            Brush.verticalGradient(
                colorStops = arrayOf(
                    0.00f to Color.Black,
                    0.38f to Color.Black.copy(alpha = 0.68f),
                    0.72f to Color.Black.copy(alpha = 0.18f),
                    1.00f to Color.Transparent
                ),
                startY = botStartY,
                endY = h
            )
        } else {
            null
        }
        onDrawWithContent {
            drawContent()
            if (topBrush != null) {
                drawRect(
                    brush = topBrush,
                    topLeft = Offset.Zero,
                    size = topSize,
                    blendMode = BlendMode.DstIn
                )
            }
            if (botBrush != null) {
                drawRect(
                    brush = botBrush,
                    topLeft = botTopLeft,
                    size = botSize,
                    blendMode = BlendMode.DstIn
                )
            }
        }
    }

private fun DrawScope.drawRoundedOutlineRect(
    color: Color,
    cornerRadiusPx: Float,
    strokeWidthPx: Float
) {
    if (color.alpha <= 0.001f || strokeWidthPx <= 0f) return
    val half = strokeWidthPx * 0.5f
    val innerCorner = (cornerRadiusPx - half).coerceAtLeast(0f)
    drawRoundRect(
        color = color,
        topLeft = Offset(half, half),
        size = Size(
            (size.width - strokeWidthPx).coerceAtLeast(0f),
            (size.height - strokeWidthPx).coerceAtLeast(0f)
        ),
        cornerRadius = CornerRadius(innerCorner, innerCorner),
        style = Stroke(width = strokeWidthPx)
    )
}

@Composable
private fun TvLyricsOffsetChip(
    text: String,
    active: Boolean,
    accentProvider: () -> Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val latestAccentProvider = rememberUpdatedState(accentProvider)
    Box(
        modifier = modifier
            .clip(ChipShape)
            .drawBehind {
                val accent = latestAccentProvider.value()
                val bg = when {
                    focused -> accent.copy(alpha = 0.28f)
                    active -> accent.copy(alpha = 0.16f)
                    else -> Color.White.copy(alpha = 0.08f)
                }
                val cornerPx = 10.dp.toPx()
                drawRoundRect(color = bg, cornerRadius = CornerRadius(cornerPx, cornerPx))
                val border = if (focused) accent else Color.White.copy(alpha = 0.16f)
                drawRoundedOutlineRect(border, cornerPx, 1.dp.toPx())
            }
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Text(
            text = text,
            color = if (active || focused) Color.White else Color(0xFFD5C4D0),
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
        )
    }
}

private val PlainLyricStyleCompact = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium)
private val PlainLyricStyleNormal = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium)
private val PlainLyricStyleLarge = TextStyle(fontSize = 19.sp, lineHeight = 27.sp, fontWeight = FontWeight.Medium)
private val SyncedLyricStyleCompact = TextStyle(fontSize = 13.5.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold)
private val SyncedLyricStyleNormal = TextStyle(fontSize = 15.5.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
private val SyncedLyricStyleLarge = TextStyle(fontSize = 18.sp, lineHeight = 25.sp, fontWeight = FontWeight.SemiBold)

@Composable
private fun TvPlainLyricRow(
    index: Int,
    text: String,
    lyricsFontSize: LyricsFontSize = LyricsFontSize.NORMAL,
    accentProvider: () -> Color,
    modifier: Modifier = Modifier
) {
    SideEffect { tvPlainRowRecompositionCountForTest++ }
    var focused by remember { mutableStateOf(false) }
    val latestAccentProvider = rememberUpdatedState(accentProvider)
    val focusAnim = remember { Animatable(0f) }
    val focusAnimActivated = remember { booleanArrayOf(false) }
    if (!focusAnimActivated[0] && focused) {
        focusAnimActivated[0] = true
    }
    if (focusAnimActivated[0]) {
        LaunchedEffect(focused) {
            focusAnim.animateTo(
                targetValue = if (focused) 1f else 0f,
                animationSpec = tween(durationMillis = 180)
            )
        }
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .testTag("tv_plain_row_$index")
            .drawBehind {
                val t = focusAnim.value.coerceIn(0f, 1f)
                if (t > 0.001f) {
                    val cornerPx = 12.dp.toPx()
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.12f * t),
                        cornerRadius = CornerRadius(cornerPx, cornerPx)
                    )
                    drawRoundedOutlineRect(latestAccentProvider.value().copy(alpha = t), cornerPx, 1.5.dp.toPx())
                }
            }
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .padding(horizontal = 12.dp, vertical = 7.dp)
    ) {
        val rowTextStyle = when (lyricsFontSize) {
            LyricsFontSize.COMPACT -> PlainLyricStyleCompact
            LyricsFontSize.NORMAL -> PlainLyricStyleNormal
            LyricsFontSize.LARGE -> PlainLyricStyleLarge
        }
        BasicText(
            text = text,
            style = rowTextStyle,
            color = {
                val t = focusAnim.value.coerceIn(0f, 1f)
                if (t <= 0.001f) {
                    PlainLyricRestColor
                } else {
                    lerp(PlainLyricRestColor, Color.White, t)
                }
            }
        )
    }
}

@Composable
private fun TvSyncedLyricRow(
    index: Int,
    text: String,
    isActive: Boolean,
    isPast: Boolean,
    canSeek: Boolean,
    lyricsFontSize: LyricsFontSize = LyricsFontSize.NORMAL,
    accentProvider: () -> Color,
    modifier: Modifier = Modifier,
    onFocusChanged: (Boolean) -> Unit = {},
    onClick: () -> Unit
) {
    SideEffect { tvSyncedRowRecompositionCountForTest++ }
    var focused by remember { mutableStateOf(false) }
    val latestAccentProvider = rememberUpdatedState(accentProvider)
    val latestIsPast = rememberUpdatedState(isPast)
    val activeInit = remember { isActive }
    val activeAnim = remember { Animatable(if (activeInit) 1f else 0f) }
    val activeAnimActivated = remember { booleanArrayOf(false) }
    if (!activeAnimActivated[0] && isActive != activeInit) {
        activeAnimActivated[0] = true
    }
    if (activeAnimActivated[0]) {
        LaunchedEffect(isActive) {
            activeAnim.animateTo(
                targetValue = if (isActive) 1f else 0f,
                animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing)
            )
        }
    }
    val focusAnim = remember { Animatable(0f) }
    val focusAnimActivated = remember { booleanArrayOf(false) }
    if (!focusAnimActivated[0] && focused) {
        focusAnimActivated[0] = true
    }
    if (focusAnimActivated[0]) {
        LaunchedEffect(focused) {
            focusAnim.animateTo(
                targetValue = if (focused) 1f else 0f,
                animationSpec = tween(durationMillis = 180)
            )
        }
    }
    val interactionModifier = if (canSeek) {
        Modifier.clickable(onClick = onClick)
    } else {
        Modifier.focusable()
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .testTag("tv_lyrics_row_$index")
            .semantics { selected = isActive }
            .drawBehind {
                val accent = latestAccentProvider.value()
                val act = activeAnim.value.coerceIn(0f, 1f)
                val foc = focusAnim.value.coerceIn(0f, 1f)
                val inactiveBg = lerp(Color.Transparent, Color.White.copy(alpha = 0.12f), foc)
                val activeBg = lerp(accent.copy(alpha = 0.20f), accent.copy(alpha = 0.28f), foc)
                val bg = lerp(inactiveBg, activeBg, act)
                val cornerPx = 14.dp.toPx()
                if (bg.alpha > 0.001f) {
                    drawRoundRect(
                        color = bg,
                        cornerRadius = CornerRadius(cornerPx, cornerPx)
                    )
                }
                val inactiveBorder = lerp(Color.Transparent, accent, foc)
                val activeBorder = lerp(accent.copy(alpha = 0.36f), accent, foc)
                val border = lerp(inactiveBorder, activeBorder, act)
                drawRoundedOutlineRect(border, cornerPx, 1.5.dp.toPx())
                if (act > 0.01f) {
                    val barW = 3.dp.toPx()
                    val vPad = 8.dp.toPx()
                    val barH = (size.height - vPad * 2f).coerceAtLeast(barW)
                    drawRoundRect(
                        color = accent.copy(alpha = act),
                        topLeft = Offset(5.dp.toPx(), (size.height - barH) * 0.5f),
                        size = Size(barW, barH),
                        cornerRadius = CornerRadius(barW * 0.5f, barW * 0.5f)
                    )
                }
            }
            .onFocusChanged { focusState ->
                focused = focusState.isFocused
                onFocusChanged(focusState.isFocused)
            }
            .then(interactionModifier)
            .padding(start = 16.dp, end = 22.dp, top = 7.dp, bottom = 7.dp)
    ) {
        val rowTextStyle = when (lyricsFontSize) {
            LyricsFontSize.COMPACT -> SyncedLyricStyleCompact
            LyricsFontSize.NORMAL -> SyncedLyricStyleNormal
            LyricsFontSize.LARGE -> SyncedLyricStyleLarge
        }
        BasicText(
            text = text,
            style = rowTextStyle,
            color = {
                val act = activeAnim.value.coerceIn(0f, 1f)
                val foc = focusAnim.value.coerceIn(0f, 1f)
                val highlight = maxOf(act, foc)
                val restColor = if (latestIsPast.value) SyncedLyricPastColor else SyncedLyricUpcomingColor
                val restAlpha = if (latestIsPast.value) 0.56f else 0.86f
                val alpha = restAlpha + (1f - restAlpha) * highlight
                val baseColor = if (highlight <= 0.001f) restColor else lerp(restColor, Color.White, highlight)
                baseColor.copy(alpha = alpha)
            },
            modifier = Modifier
                .graphicsLayer {
                    val act = activeAnim.value.coerceIn(0f, 1f)
                    val foc = focusAnim.value.coerceIn(0f, 1f)
                    val s = 0.94f + (1.055f - 0.94f) * act + (1.02f - 0.94f) * foc * (1f - act)
                    scaleX = s
                    scaleY = s
                    transformOrigin = TransformOrigin(0f, 0.5f)
                }
                .let { m -> if (isActive) m.testTag("tv_lyrics_active_$index") else m }
        )
    }
}

@Composable
private fun CoverArtworkPanel(
    mediaKind: MediaKind,
    targetRatio: Float,
    coverCorner: Dp,
    fromAccent: Color,
    toAccent: Color,
    transitionProgress: () -> Float,
    artworkBitmap: ImageBitmap?,
    connectedDeviceName: String?,
    appLabel: String?,
    sourceUi: SourceDevicePresentation = TvSourceDeviceUi.resolve(null),
    modifier: Modifier = Modifier
) {
    SideEffect { tvCoverRecompositionCountForTest++ }
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        val shape = remember(coverCorner) { RoundedCornerShape(coverCorner) }
        Box(
            modifier = Modifier
                .fillMaxWidth(0.9f)
                .aspectRatio(targetRatio)
                .clip(shape)
                .drawWithCache {
                    val bgBase = Color(0xFF1A1D21)
                    val fromBrush = Brush.linearGradient(
                        listOf(fromAccent.copy(alpha = 0.55f).compositeOver(bgBase), bgBase)
                    )
                    val toBrush = Brush.linearGradient(
                        listOf(toAccent.copy(alpha = 0.55f).compositeOver(bgBase), bgBase)
                    )
                    val sameAccent = fromAccent == toAccent
                    onDrawBehind {
                        val t = transitionProgress().coerceIn(0f, 1f)
                        when {
                            sameAccent || t >= 0.999f -> drawRect(toBrush)
                            t <= 0.001f -> drawRect(fromBrush)
                            else -> {
                                drawRect(fromBrush)
                                drawRect(brush = toBrush, alpha = t)
                            }
                        }
                    }
                }
                .border(1.5.dp, Color.White.copy(alpha = 0.16f), shape),
            contentAlignment = Alignment.Center
        ) {
            if (artworkBitmap != null) {
                Image(
                    bitmap = artworkBitmap,
                    contentDescription = stringResource(R.string.tv_cd_artwork),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = if (mediaKind == MediaKind.VIDEO) Icons.Rounded.Movie else Icons.Rounded.MusicNote,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.85f),
                    modifier = Modifier.size(96.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(18.dp))

        val appText = appLabel?.takeIf { it.isNotBlank() } ?: stringResource(R.string.tv_system_audio)
        Box(
            modifier = Modifier
                .clip(PillShape)
                .background(Color.White.copy(alpha = 0.11f))
                .border(1.dp, Color.White.copy(alpha = 0.16f), PillShape)
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = sourceUi.icon,
                    contentDescription = null,
                    tint = Color(0xFFF3E4EE),
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "${connectedDeviceName?.takeIf { it.isNotBlank() } ?: stringResource(sourceUi.fallbackDeviceNameRes)} • $appText",
                    color = Color(0xFFF3E4EE),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
internal fun tvTransportDisplayLabel(rawTransport: String): String = when {
    rawTransport.isBlank() -> stringResource(R.string.tv_diag_waiting)
    rawTransport.equals("LAN TCP", ignoreCase = true) -> stringResource(R.string.tv_transport_wifi_lan)
    else -> rawTransport
}

@Composable
private fun TvHeaderStatusRow(
    transportName: String,
    codecName: String,
    bitrateKbps: Int,
    sleepTimerMinutes: Int?,
    sleepRemainingSec: Int,
    accentState: State<Color>
) {
    SideEffect { tvHeaderRecompositionCountForTest++ }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .clip(PillShape)
                .drawBehind {
                    drawRect(accentState.value.copy(alpha = 0.18f))
                }
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .drawBehind {
                        drawRect(accentState.value)
                    }
            )
            val kbpsText = when {
                codecName == "PCM 20ms" || codecName.contains("Lossless", ignoreCase = true) ->
                    stringResource(R.string.tv_codec_pcm_lossless)
                codecName.contains("PCM") -> "PCM 10ms"
                else -> "Opus ${bitrateKbps}k"
            }
            val effectiveTransport = tvTransportDisplayLabel(transportName)
            BasicText(
                text = "$effectiveTransport • $kbpsText",
                style = TextStyle(
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold
                ),
                color = { accentState.value },
                maxLines = 1,
                softWrap = false
            )
        }

        TvWallClockBadge(
            sleepTimerMinutes = sleepTimerMinutes,
            sleepRemainingSec = sleepRemainingSec
        )
    }
}

@Composable
private fun TvWallClockBadge(
    sleepTimerMinutes: Int?,
    sleepRemainingSec: Int
) {
    var wallClockMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val clockFormatter = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }

    LaunchedEffect(Unit) {
        while (isActive) {
            val now = System.currentTimeMillis()
            wallClockMs = now
            val msToNextMinute = (60_000L - (now % 60_000L)).coerceAtLeast(250L) + 50L
            delay(msToNextMinute)
        }
    }

    val sleepBadge = if (sleepTimerMinutes != null && sleepRemainingSec > 0) {
        val m = sleepRemainingSec / 60
        val s = sleepRemainingSec % 60
        val raw = stringResource(R.string.tv_sleep_badge, "%d:%02d".format(m, s)).trimStart()
        if (raw.startsWith("•")) " $raw" else " • $raw"
    } else ""
    Text(
        text = "${clockFormatter.format(Date(wallClockMs))}$sleepBadge",
        color = Color(0xFFD6C7D2),
        fontSize = 15.sp,
        fontWeight = FontWeight.Medium
    )
}

@Composable
private fun TrackMetadataPanel(
    title: String?,
    artist: String?,
    album: String?,
    sourceUi: SourceDevicePresentation
) {
    Text(
        text = title?.takeIf { it.isNotBlank() } ?: stringResource(sourceUi.streamTitleFallbackRes),
        color = Color.White,
        fontSize = 36.sp,
        lineHeight = 42.sp,
        fontWeight = FontWeight.ExtraBold,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
    )

    Spacer(modifier = Modifier.height(8.dp))

    val subtitle = listOfNotNull(
        artist?.takeIf { it.isNotBlank() },
        album?.takeIf { it.isNotBlank() }
    ).joinToString(" — ").ifBlank { stringResource(R.string.tv_stream_subtitle_fallback) }
    Text(
        text = subtitle,
        color = Color(0xFFE5D2DE),
        fontSize = 20.sp,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

/**
 * Single lightweight Canvas drawing all 12 rounded spectrum bars in the Draw phase,
 * avoiding 12 separate Box layouts and 12 animateFloatAsState coroutines.
 */
@Composable
private fun SpectrumVisualizerCanvas(
    barsProvider: () -> List<Float>,
    isPlaying: Boolean,
    accentProvider: () -> Color,
    modifier: Modifier = Modifier
) {
    val prevLevels = remember { FloatArray(SPECTRUM_BAR_COUNT) { MIN_BAR_LEVEL } }
    val targetLevels = remember { FloatArray(SPECTRUM_BAR_COUNT) { MIN_BAR_LEVEL } }
    val morph = remember { Animatable(1f) }
    val latestBarsProvider = rememberUpdatedState(barsProvider)

    LaunchedEffect(isPlaying) {
        snapshotFlow { latestBarsProvider.value() }.collect { bars ->
            val progress = morph.value
            var changed = false
            for (i in 0 until SPECTRUM_BAR_COUNT) {
                val currentVal = prevLevels[i] + (targetLevels[i] - prevLevels[i]) * progress
                prevLevels[i] = currentVal
                val nextTarget = if (isPlaying) {
                    (bars.getOrNull(i) ?: MIN_BAR_LEVEL).coerceIn(MIN_BAR_LEVEL, 1f)
                } else {
                    MIN_BAR_LEVEL
                }
                if (abs(nextTarget - currentVal) >= 0.005f) {
                    changed = true
                }
                targetLevels[i] = nextTarget
            }
            if (changed) {
                morph.snapTo(0f)
                morph.animateTo(1f, tween(durationMillis = 90, easing = LinearEasing))
            }
        }
    }

    Canvas(
        modifier = modifier
            .width(173.dp)
            .height(34.dp)
            .graphicsLayer()
    ) {
        val barColor = accentProvider().copy(alpha = 0.88f)
        val barWidthPx = 8.dp.toPx()
        val gapPx = 7.dp.toPx()
        val cornerRadius = CornerRadius(barWidthPx * 0.5f, barWidthPx * 0.5f)
        val t = morph.value
        val maxH = size.height
        for (i in 0 until SPECTRUM_BAR_COUNT) {
            val level = (prevLevels[i] + (targetLevels[i] - prevLevels[i]) * t).coerceIn(MIN_BAR_LEVEL, 1f)
            val barH = maxH * level
            val x = i * (barWidthPx + gapPx)
            drawRoundRect(
                color = barColor,
                topLeft = Offset(x, maxH - barH),
                size = Size(barWidthPx, barH),
                cornerRadius = cornerRadius
            )
        }
    }
}

@Composable
private fun TvPlaybackTimelineSection(
    nowPlaying: NowPlayingPayload?,
    accentState: State<Color>,
    isAmbientClock: Boolean,
    shouldRequestFocus: Boolean,
    seekFocusRequester: FocusRequester,
    playFocusRequester: FocusRequester,
    onSeekTo: (Long) -> Unit,
    elapsedClockMs: () -> Long = SystemClock::elapsedRealtime
) {
    SideEffect { tvTimelineRecompositionCountForTest++ }
    val durationMs = nowPlaying?.durationMs ?: 0L
    val canSeek = durationMs > 0L && nowPlaying?.supportsSeek == true
    val trackKey = nowPlaying?.let(LrcParser::trackIdentityKey)

    var nowMs by remember { mutableLongStateOf(elapsedClockMs()) }
    var timelineFocused by remember { mutableStateOf(false) }
    var restorePlayFocusToken by remember { mutableIntStateOf(0) }
    var pendingScrubMs by remember(trackKey) { mutableStateOf<Long?>(null) }
    var committedOverrideMs by remember(trackKey) { mutableStateOf<Long?>(null) }
    var committedOverrideAtMs by remember(trackKey) { mutableLongStateOf(0L) }
    var committedOverridePlaying by remember(trackKey) { mutableStateOf(false) }
    var scrubDebounceSeq by remember(trackKey) { mutableIntStateOf(0) }
    var commitSeq by remember(trackKey) { mutableIntStateOf(0) }
    var handledCommitSeq by remember(trackKey) { mutableIntStateOf(0) }
    var consecutiveSteps by remember(trackKey) { mutableIntStateOf(0) }
    var lastScrubDirection by remember(trackKey) { mutableIntStateOf(0) }

    val latestCanSeek by rememberUpdatedState(canSeek)
    val latestShouldRequestFocus by rememberUpdatedState(shouldRequestFocus)

    val commitSeek: (Long) -> Unit = { target ->
        val clamped = WaveProgressMath.clampSeekPositionMs(target, durationMs)
        val elapsedNow = elapsedClockMs()
        nowMs = elapsedNow
        committedOverrideMs = clamped
        committedOverrideAtMs = elapsedNow
        committedOverridePlaying = nowPlaying?.isPlaying == true
        commitSeq++
        onSeekTo(clamped)
    }

    LaunchedEffect(canSeek, trackKey, nowPlaying?.isPlaying, restorePlayFocusToken, shouldRequestFocus) {
        if (!canSeek) {
            pendingScrubMs = null
            committedOverrideMs = null
            committedOverrideAtMs = 0L
            committedOverridePlaying = false
            consecutiveSteps = 0
            if ((timelineFocused || restorePlayFocusToken > 0) && shouldRequestFocus) {
                restorePlayFocusToken = 0
                runCatching { playFocusRequester.requestFocus() }
            } else {
                restorePlayFocusToken = 0
            }
        } else {
            val activeOverride = committedOverrideMs
            val nowPlayingState = nowPlaying?.isPlaying == true
            if (activeOverride != null && nowPlayingState != committedOverridePlaying) {
                val elapsedNow = elapsedClockMs()
                val speed = nowPlaying?.playbackSpeed?.takeIf { it > 0f && it.isFinite() } ?: 1.0f
                val snapshotPos = if (committedOverridePlaying) {
                    TvPlaybackFormatter.interpolatedPositionMs(
                        positionMs = activeOverride,
                        durationMs = durationMs,
                        playbackSpeed = speed,
                        isPlaying = true,
                        elapsedDeltaMs = (elapsedNow - committedOverrideAtMs).coerceAtLeast(0L)
                    )
                } else {
                    activeOverride
                }
                committedOverrideMs = snapshotPos
                committedOverrideAtMs = elapsedNow
                committedOverridePlaying = nowPlayingState
                nowMs = elapsedNow
            }
            if (restorePlayFocusToken > 0) {
                restorePlayFocusToken = 0
            }
        }
    }

    LaunchedEffect(commitSeq) {
        if (commitSeq > 0 && committedOverrideMs != null) {
            delay(1_500L)
            committedOverrideMs = null
            committedOverrideAtMs = 0L
        }
    }

    LaunchedEffect(trackKey, scrubDebounceSeq) {
        if (scrubDebounceSeq == 0) return@LaunchedEffect
        if (pendingScrubMs == null) return@LaunchedEffect
        delay(280L)
        val target = pendingScrubMs ?: return@LaunchedEffect
        pendingScrubMs = null
        consecutiveSteps = 0
        commitSeek(target)
    }

    LaunchedEffect(
        nowPlaying?.isPlaying,
        nowPlaying?.positionMs,
        nowPlaying?.updatedAtRealtimeMs,
        nowPlaying?.durationMs
    ) {
        nowMs = elapsedClockMs()
        if (nowPlaying != null && nowPlaying.isPlaying && nowPlaying.durationMs > 0L) {
            while (isActive) {
                delay(500L)
                nowMs = elapsedClockMs()
            }
        }
    }

    val latestNowPlaying = rememberUpdatedState(nowPlaying)
    val computeCurrentPosMs: () -> Long = remember(durationMs, elapsedClockMs) {
        {
            val scrub = pendingScrubMs
            val np = latestNowPlaying.value
            when {
                scrub != null -> scrub
                np != null -> {
                    val overrideBaseMs = committedOverrideMs
                    val sourcePosMs = overrideBaseMs ?: np.positionMs
                    val sourceAtMs = if (overrideBaseMs != null) committedOverrideAtMs else np.updatedAtRealtimeMs
                    val elapsedDelta = if (sourceAtMs > 0L) (nowMs - sourceAtMs).coerceAtLeast(0L) else 0L
                    TvPlaybackFormatter.interpolatedPositionMs(
                        positionMs = sourcePosMs,
                        durationMs = durationMs,
                        playbackSpeed = np.playbackSpeed,
                        isPlaying = np.isPlaying,
                        elapsedDeltaMs = elapsedDelta
                    )
                }
                else -> 0L
            }
        }
    }
    val initialProgress = remember(trackKey) {
        val pos = computeCurrentPosMs()
        if (durationMs > 0L) (pos.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
    }
    val progressAnim = remember { Animatable(initialProgress) }
    var lastTrackKey by remember { mutableStateOf(trackKey) }

    LaunchedEffect(
        trackKey,
        durationMs,
        nowPlaying?.positionMs,
        nowPlaying?.updatedAtRealtimeMs,
        nowPlaying?.isPlaying,
        nowPlaying?.playbackSpeed,
        commitSeq
    ) {
        snapshotFlow {
            val pos = computeCurrentPosMs()
            val scrubbingNow = pendingScrubMs != null
            val raw = if (durationMs > 0L) (pos.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
            raw to scrubbingNow
        }.distinctUntilChanged().collectLatest { (rawProgress, isScrubbingNow) ->
            val snap = TvPlaybackFormatter.shouldSnapTimeline(
                previousTrackKey = lastTrackKey,
                currentTrackKey = trackKey,
                displayedProgress = progressAnim.value,
                targetProgress = rawProgress
            )
            lastTrackKey = trackKey
            val didJustCommit = handledCommitSeq != commitSeq
            if (didJustCommit) {
                handledCommitSeq = commitSeq
            }
            val delta = rawProgress - progressAnim.value
            if (snap || isScrubbingNow || didJustCommit || delta < 0f) {
                if (rawProgress != progressAnim.value) {
                    progressAnim.snapTo(rawProgress)
                }
            } else if (delta > 0.00005f) {
                progressAnim.animateTo(rawProgress, tween(durationMillis = 450, easing = LinearEasing))
            }
        }
    }
    val quantizedSemanticsProgressState = remember(durationMs, computeCurrentPosMs) {
        derivedStateOf {
            val pos = computeCurrentPosMs()
            val raw = if (durationMs > 0L) (pos.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
            if (pendingScrubMs != null || committedOverrideMs != null) {
                raw
            } else {
                ((raw * 100f).toInt() / 100f).coerceIn(0f, 1f)
            }
        }
    }
    val semanticsProgressProvider: () -> Float = remember(quantizedSemanticsProgressState) {
        { quantizedSemanticsProgressState.value }
    }

    val focusWeight = animateFloatAsState(
        targetValue = if (canSeek && timelineFocused) 1f else 0f,
        animationSpec = tween(180),
        label = "timelineFocus"
    )
    val timelineShape = remember { RoundedCornerShape(16.dp) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("tv_timeline_scrubber")
            .graphicsLayer {
                val scale = if (canSeek && timelineFocused) 1.018f else 1f
                scaleX = scale
                scaleY = scale
            }
            .clip(timelineShape)
            .drawBehind {
                val t = focusWeight.value.coerceIn(0f, 1f)
                if (t > 0.001f) {
                    val accent = accentState.value
                    val cornerPx = 16.dp.toPx()
                    drawRoundRect(
                        color = accent.copy(alpha = 0.14f * t),
                        cornerRadius = CornerRadius(cornerPx, cornerPx)
                    )
                    drawRoundedOutlineRect(accent.copy(alpha = t), cornerPx, 2.dp.toPx())
                }
            }
            .padding(horizontal = if (canSeek) 8.dp else 0.dp, vertical = 4.dp)
            .focusRequester(seekFocusRequester)
            .onFocusChanged { focusState ->
                val wasFocused = timelineFocused
                timelineFocused = focusState.isFocused
                if (!focusState.isFocused) {
                    val pending = pendingScrubMs
                    pendingScrubMs = null
                    consecutiveSteps = 0
                    if (pending != null && latestCanSeek) {
                        commitSeek(pending)
                    } else if (wasFocused && !latestCanSeek && latestShouldRequestFocus) {
                        restorePlayFocusToken++
                    }
                }
            }
            .focusProperties {
                canFocus = canSeek
                down = playFocusRequester
            }
            .onPreviewKeyEvent { keyEvent ->
                if (!canSeek || keyEvent.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (keyEvent.key) {
                    Key.DirectionLeft, Key.DirectionRight -> {
                        val dir = if (keyEvent.key == Key.DirectionRight) 1 else -1
                        val stepCount = if (pendingScrubMs != null && lastScrubDirection == dir) {
                            consecutiveSteps + 1
                        } else {
                            1
                        }
                        val anchorMs = pendingScrubMs ?: computeCurrentPosMs()
                        val target = WaveProgressMath.stepSeekPositionMs(anchorMs, durationMs, dir, stepCount)
                        lastScrubDirection = dir
                        consecutiveSteps = stepCount
                        pendingScrubMs = target
                        scrubDebounceSeq++
                        true
                    }
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                        val target = pendingScrubMs
                        if (target != null) {
                            pendingScrubMs = null
                            consecutiveSteps = 0
                            commitSeek(target)
                            true
                        } else {
                            false
                        }
                    }
                    else -> false
                }
            }
            .focusable(enabled = canSeek)
    ) {
        ExpressiveWavyProgressBar(
            progressProvider = { progressAnim.value },
            isPlaying = nowPlaying?.isPlaying ?: false,
            hasDuration = durationMs > 0L,
            isAmbient = isAmbientClock,
            isFocused = canSeek && timelineFocused,
            semanticsProgressProvider = semanticsProgressProvider,
            color = Color.White,
            trackColor = Color.White.copy(alpha = 0.22f),
            thumbColor = Color.White,
            colorProvider = { accentState.value },
            thumbColorProvider = { if (canSeek && timelineFocused) Color.White else accentState.value },
            modifier = Modifier.fillMaxWidth()
        )
    }

    Spacer(modifier = Modifier.height(6.dp))

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        TimelineCurrentTimestampText(
            posMsProvider = computeCurrentPosMs,
            isHighlighted = canSeek && timelineFocused,
            accentState = accentState
        )
        if (canSeek && timelineFocused) {
            val hintText = if (pendingScrubMs != null) {
                stringResource(R.string.tv_seek_scrubbing, TvPlaybackFormatter.formatTimestampMs(pendingScrubMs!!))
            } else {
                stringResource(R.string.tv_seek_hint)
            }
            Box(
                modifier = Modifier
                    .clip(PillShape)
                    .drawBehind {
                        val accent = accentState.value
                        val cornerPx = size.height * 0.5f
                        drawRoundRect(
                            color = accent.copy(alpha = 0.20f),
                            cornerRadius = CornerRadius(cornerPx, cornerPx)
                        )
                        drawRoundedOutlineRect(accent.copy(alpha = 0.55f), cornerPx, 1.dp.toPx())
                    }
                    .padding(horizontal = 10.dp, vertical = 2.dp)
            ) {
                Text(
                    text = hintText,
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                )
            }
        }
        Text(
            text = if (durationMs > 0L) TvPlaybackFormatter.formatTimestampMs(durationMs) else stringResource(R.string.tv_badge_live),
            color = Color(0xFFD5C4D0),
            fontSize = 14.sp,
            style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
        )
    }
}

@Composable
private fun TransportControlsRow(
    isPlaying: Boolean,
    canSeek: Boolean,
    lyricsVisible: Boolean,
    accentState: State<Color>,
    onAccentState: State<Color>,
    playBtnCorner: Dp,
    playFocusRequester: FocusRequester,
    previousFocusRequester: FocusRequester = remember { FocusRequester() },
    seekFocusRequester: FocusRequester,
    lyricsFocusRequester: FocusRequester,
    lyricsEntryTargetProvider: (() -> FocusRequester?)?,
    onPrevious: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onOpenHistory: () -> Unit,
    onEnableAmbient: () -> Unit,
    onReturnAudioToPhone: () -> Unit = {},
    onToggleLyrics: () -> Unit,
    onOpenDrawer: () -> Unit,
    sourceUi: SourceDevicePresentation
) {
    SideEffect { tvTransportRecompositionCountForTest++ }
    val focusUpModifier = if (canSeek) {
        Modifier.focusProperties { up = seekFocusRequester }
    } else {
        Modifier
    }
    val prevModifier = if (lyricsEntryTargetProvider != null) {
        focusUpModifier.focusProperties {
            left = lyricsEntryTargetProvider.invoke() ?: FocusRequester.Default
        }
    } else {
        focusUpModifier
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ExpressiveFocusButton(
            onClick = onPrevious,
            cornerRadius = 999.dp,
            contentPadding = PaddingValues(9.dp),
            modifier = prevModifier.focusRequester(previousFocusRequester)
        ) {
            Icon(Icons.Rounded.SkipPrevious, contentDescription = stringResource(R.string.tv_cd_previous), modifier = Modifier.size(19.dp))
        }

        ExpressiveFocusButton(
            onClick = onTogglePlayPause,
            isPrimary = true,
            accentProvider = { accentState.value },
            onAccentProvider = { onAccentState.value },
            cornerRadius = playBtnCorner,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
            modifier = focusUpModifier.focusRequester(playFocusRequester)
        ) {
            Icon(
                imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                contentDescription = stringResource(if (isPlaying) R.string.tv_cd_pause else R.string.tv_cd_play),
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = stringResource(if (isPlaying) R.string.tv_action_pause else R.string.tv_action_play),
                fontWeight = FontWeight.ExtraBold,
                fontSize = 15.sp,
                maxLines = 1,
                softWrap = false
            )
        }

        ExpressiveFocusButton(
            onClick = onNext,
            cornerRadius = 999.dp,
            contentPadding = PaddingValues(9.dp),
            modifier = focusUpModifier
        ) {
            Icon(Icons.Rounded.SkipNext, contentDescription = stringResource(R.string.tv_cd_next), modifier = Modifier.size(19.dp))
        }

        ExpressiveFocusButton(
            onClick = onOpenHistory,
            cornerRadius = 999.dp,
            contentPadding = PaddingValues(9.dp),
            modifier = focusUpModifier
        ) {
            Icon(Icons.Rounded.History, contentDescription = stringResource(R.string.tv_cd_history), modifier = Modifier.size(19.dp))
        }

        ExpressiveFocusButton(
            onClick = onEnableAmbient,
            cornerRadius = 999.dp,
            contentPadding = PaddingValues(9.dp),
            modifier = focusUpModifier
        ) {
            Icon(Icons.Rounded.Bedtime, contentDescription = stringResource(R.string.tv_cd_oled), modifier = Modifier.size(19.dp))
        }

        ExpressiveFocusButton(
            onClick = onReturnAudioToPhone,
            cornerRadius = 999.dp,
            contentPadding = PaddingValues(9.dp),
            modifier = focusUpModifier
        ) {
            Icon(
                imageVector = sourceUi.icon,
                contentDescription = stringResource(sourceUi.returnAudioCdRes),
                modifier = Modifier.size(19.dp)
            )
        }

        ExpressiveFocusButton(
            onClick = onToggleLyrics,
            cornerRadius = 999.dp,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 11.dp),
            modifier = focusUpModifier.focusRequester(lyricsFocusRequester)
        ) {
            DynamicTintIcon(
                imageVector = Icons.Rounded.Lyrics,
                contentDescription = stringResource(if (lyricsVisible) R.string.tv_lyrics_hide else R.string.tv_lyrics_show),
                tintProvider = { if (lyricsVisible) accentState.value else Color.White },
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            BasicText(
                text = stringResource(R.string.tv_action_lyrics),
                style = TextStyle(
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp
                ),
                color = { if (lyricsVisible) accentState.value else Color.White },
                maxLines = 1,
                softWrap = false
            )
        }

        ExpressiveFocusButton(
            onClick = onOpenDrawer,
            cornerRadius = 999.dp,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 11.dp),
            modifier = focusUpModifier
        ) {
            Icon(Icons.Rounded.Tune, contentDescription = stringResource(R.string.tv_cd_settings), modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = stringResource(R.string.tv_action_settings),
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StatusChipsRow(
    eqPreset: EqPreset,
    customEqEnabled: Boolean = false,
    latencyProfile: LatencyProfile,
    targetBufferMs: Int,
    toslinkKeepAliveEnabled: Boolean,
    accentState: State<Color>
) {
    SideEffect { tvStatusChipsRecompositionCountForTest++ }
    val accentProvider: () -> Color = remember(accentState) { { accentState.value } }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        val eqLabel = if (customEqEnabled) {
            stringResource(R.string.tv_eq_custom)
        } else {
            when (eqPreset) {
                EqPreset.ORIGINAL -> stringResource(R.string.tv_eq_original)
                EqPreset.CLEAR_SPEECH -> stringResource(R.string.tv_eq_voice)
                EqPreset.WARM_BASS -> stringResource(R.string.tv_eq_warm_bass)
                EqPreset.NIGHT_EQ -> stringResource(R.string.tv_eq_night)
            }
        }
        val eqName = stringResource(R.string.tv_eq_chip, eqLabel)
        val profileText = if (latencyProfile == LatencyProfile.VIDEO) {
            stringResource(R.string.tv_profile_chip_video, targetBufferMs)
        } else {
            stringResource(R.string.tv_profile_chip_music, targetBufferMs)
        }
        StatusChip(eqName, active = customEqEnabled || eqPreset != EqPreset.ORIGINAL, accentProvider = accentProvider)
        StatusChip(profileText, active = latencyProfile == LatencyProfile.VIDEO, accentProvider = accentProvider)
        if (toslinkKeepAliveEnabled) {
            StatusChip(stringResource(R.string.tv_chip_toslink_warm), active = false, accentProvider = accentProvider)
        }
    }
}

@Composable
private fun StatusChip(text: String, active: Boolean, accentProvider: () -> Color) {
    val latestAccentProvider = rememberUpdatedState(accentProvider)
    Box(
        modifier = Modifier
            .clip(ChipShape)
            .drawBehind {
                val cornerPx = 10.dp.toPx()
                if (active) {
                    val accent = latestAccentProvider.value()
                    drawRoundRect(
                        color = accent.copy(alpha = 0.20f),
                        cornerRadius = CornerRadius(cornerPx, cornerPx)
                    )
                    drawRoundedOutlineRect(accent.copy(alpha = 0.40f), cornerPx, 1.dp.toPx())
                } else {
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.08f),
                        cornerRadius = CornerRadius(cornerPx, cornerPx)
                    )
                }
            }
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(
            text = text,
            color = if (active) Color.White else Color(0xFFE2D3DE),
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun DynamicTintIcon(
    imageVector: ImageVector,
    contentDescription: String?,
    tintProvider: () -> Color,
    modifier: Modifier = Modifier
) {
    Icon(
        imageVector = imageVector,
        contentDescription = contentDescription,
        tint = tintProvider(),
        modifier = modifier
    )
}

@Composable
private fun TimelineCurrentTimestampText(
    posMsProvider: () -> Long,
    isHighlighted: Boolean,
    accentState: State<Color>
) {
    val latestPosProvider = rememberUpdatedState(posMsProvider)
    val formattedText by remember {
        derivedStateOf { TvPlaybackFormatter.formatTimestampMs(latestPosProvider.value()) }
    }
    BasicText(
        text = formattedText,
        style = LocalTextStyle.current.copy(
            fontSize = 14.sp,
            fontWeight = if (isHighlighted) FontWeight.Bold else FontWeight.Normal,
            fontFeatureSettings = "tnum"
        ),
        color = { if (isHighlighted) accentState.value else Color(0xFFD5C4D0) },
        maxLines = 1,
        softWrap = false
    )
}

private data class LyricsAutoResumeSnapshot(
    val activeLineIndex: Int,
    val focusedRowIndex: Int,
    val manualBrowsePaused: Boolean,
    val pendingSeekTargetIndex: Int
)

private val PlainLyricRestColor = Color(0xFFEDE3EC)
private val SyncedLyricPastColor = Color(0xFFA0919D)
private val SyncedLyricUpcomingColor = Color(0xFFDFD1DC)

private const val SPECTRUM_BAR_COUNT = 12
private const val MIN_BAR_LEVEL = 0.08f
private const val LYRICS_UPPER_THIRD_FRACTION = 0.28f

@Preview(name = "TvPlayerScreen Playing Music", widthDp = 960, heightDp = 540, showBackground = true)
@Composable
private fun TvPlayerScreenMusicPreview() {
    TvPlayerScreen(
        state = TvReceiverUiState(
            isConnected = true,
            connectedDeviceName = "Phone",
            latencyProfile = LatencyProfile.MUSIC,
            eqPreset = EqPreset.WARM_BASS,
            spectrumBars = listOf(0.4f, 0.7f, 0.9f, 0.6f, 0.5f, 0.8f, 0.4f, 0.3f, 0.6f, 0.5f, 0.3f, 0.2f),
            nowPlaying = NowPlayingPayload(
                title = "Starlight",
                artist = "Muse",
                album = "Black Holes and Revelations",
                appLabel = "Spotify",
                mediaKind = MediaKind.MUSIC,
                isPlaying = true,
                positionMs = 64_000L,
                durationMs = 240_000L
            ),
            diagnostics = TvDiagnosticsUi(
                transportName = "LAN TCP",
                codecName = "Opus 20ms",
                bitrateKbps = 192,
                targetBufferMs = 160
            )
        ),
        palette = TvExpressivePalette.Default,
        artworkBitmap = null,
        onTogglePlayPause = {},
        onNext = {},
        onPrevious = {},
        onOpenHistory = {},
        onOpenDrawer = {},
        onEnableAmbient = {},
        playFocusRequester = remember { FocusRequester() },
        shouldRequestFocus = false
    )
}

@Preview(name = "TvPlayerScreen Video", widthDp = 960, heightDp = 540, showBackground = true)
@Composable
private fun TvPlayerScreenVideoPreview() {
    TvPlayerScreen(
        state = TvReceiverUiState(
            isConnected = true,
            connectedDeviceName = "Phone",
            latencyProfile = LatencyProfile.VIDEO,
            eqPreset = EqPreset.CLEAR_SPEECH,
            spectrumBars = listOf(0.2f, 0.4f, 0.6f, 0.5f, 0.3f, 0.4f, 0.2f, 0.1f, 0.2f, 0.1f, 0.1f, 0.1f),
            nowPlaying = NowPlayingPayload(
                title = "Evening Acoustic Session",
                artist = "Soundstage Live",
                appLabel = "YouTube",
                mediaKind = MediaKind.VIDEO,
                isPlaying = true,
                positionMs = 125_000L,
                durationMs = 620_000L
            ),
            diagnostics = TvDiagnosticsUi(
                transportName = "LAN TCP",
                codecName = "PCM 10ms",
                targetBufferMs = 50
            )
        ),
        palette = TvExpressivePalette.Default,
        artworkBitmap = null,
        onTogglePlayPause = {},
        onNext = {},
        onPrevious = {},
        onOpenHistory = {},
        onOpenDrawer = {},
        onEnableAmbient = {},
        playFocusRequester = remember { FocusRequester() },
        shouldRequestFocus = false
    )
}
