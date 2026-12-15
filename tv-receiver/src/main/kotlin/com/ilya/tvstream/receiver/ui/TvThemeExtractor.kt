package com.ilya.tvstream.receiver.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.graphics.ColorUtils
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.palette.graphics.Palette
import com.ilya.tvstream.shared.protocol.MediaKind
import com.ilya.tvstream.shared.ui.CoverAccentMath
import com.ilya.tvstream.shared.ui.WaveProgressMath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.ceil

object TvPlaybackFormatter {
    fun interpolatedPositionMs(
        positionMs: Long,
        durationMs: Long,
        playbackSpeed: Float,
        isPlaying: Boolean,
        elapsedDeltaMs: Long
    ): Long {
        val base = positionMs.coerceAtLeast(0L)
        val delta = if (isPlaying && elapsedDeltaMs > 0L) {
            (elapsedDeltaMs * playbackSpeed.coerceIn(0.25f, 3.0f)).toLong()
        } else {
            0L
        }
        val raw = base + delta
        return if (durationMs > 0L) raw.coerceIn(0L, durationMs) else raw
    }

    fun formatTimestampMs(ms: Long): String {
        val safeSec = (ms.coerceAtLeast(0L)) / 1000L
        val hours = safeSec / 3600L
        val minutes = (safeSec % 3600L) / 60L
        val secs = safeSec % 60L
        return if (hours > 0L) {
            "%d:%02d:%02d".format(hours, minutes, secs)
        } else {
            "%02d:%02d".format(minutes, secs)
        }
    }

    fun coverAspectRatio(mediaKind: MediaKind): Float =
        if (mediaKind == MediaKind.VIDEO) 16f / 9f else 1f

    fun shouldSnapTimeline(
        previousTrackKey: String?,
        currentTrackKey: String?,
        displayedProgress: Float,
        targetProgress: Float
    ): Boolean {
        if (previousTrackKey != currentTrackKey) return true
        if (targetProgress < displayedProgress) return true
        return (targetProgress - displayedProgress) > 0.06f
    }
}

data class TvExpressivePalette(
    val accent: Color,
    val onAccent: Color,
    val glowPrimary: Color,
    val glowSecondary: Color,
    val surfaceCard: Color
) {
    companion object {
        val Default = TvExpressivePalette(
            accent = Color(0xFF6FB3A0),
            onAccent = Color(0xFF0A1C17),
            glowPrimary = Color(0xFF172622),
            glowSecondary = Color(0xFF13191B),
            surfaceCard = Color(0xFF1A1D21)
        )
    }
}

object TvThemeExtractor {
    private const val MIN_POPULATION_FRACTION = 0.02f
    private const val MIN_CONTRASTING_POPULATION_FRACTION = 0.04f
    private const val DARK_ON_ACCENT = 0xFF0F1316.toInt()
    private const val LIGHT_ON_ACCENT = 0xFFF5F7F5.toInt()
    internal const val MAX_ARTWORK_UI_DIM_PX = 512

    internal fun decodeSampledBitmap(
        bytes: ByteArray,
        maxDimPx: Int = MAX_ARTWORK_UI_DIM_PX
    ): Bitmap? {
        if (bytes.isEmpty() || maxDimPx <= 0) return null
        val boundsOpts = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
        var inSampleSize = 1
        val maxSrcDim = maxOf(boundsOpts.outWidth, boundsOpts.outHeight)
        if (maxSrcDim > maxDimPx) {
            while ((maxSrcDim / (inSampleSize * 2)) >= maxDimPx) {
                inSampleSize *= 2
            }
        }
        val decodeOpts = BitmapFactory.Options().apply {
            this.inSampleSize = inSampleSize
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) ?: return null
        val scaled = scaleBitmapToMaxDim(decoded, maxDimPx)
        if (scaled !== decoded) {
            decoded.recycle()
        }
        return scaled
    }

    internal fun scaleBitmapToMaxDim(bitmap: Bitmap, maxDimPx: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val maxDim = maxOf(w, h)
        if (w <= 0 || h <= 0 || maxDimPx <= 0 || maxDim <= maxDimPx) return bitmap
        val scale = maxDimPx.toFloat() / maxDim.toFloat()
        val targetW = (w * scale).toInt().coerceAtLeast(1)
        val targetH = (h * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
    }

    suspend fun extractPaletteAndBitmap(
        bytes: ByteArray?,
        bitmapDecoder: (ByteArray) -> Bitmap? = { data ->
            decodeSampledBitmap(data, MAX_ARTWORK_UI_DIM_PX)
        }
    ): Pair<ImageBitmap?, TvExpressivePalette> =
        withContext(Dispatchers.Default) {
            if (bytes == null || bytes.isEmpty()) {
                return@withContext null to TvExpressivePalette.Default
            }
            val rawBitmap = runCatching { bitmapDecoder(bytes) }.getOrNull()
            if (rawBitmap == null || rawBitmap.width <= 0 || rawBitmap.height <= 0) {
                return@withContext null to TvExpressivePalette.Default
            }
            val uiBitmap = scaleBitmapToMaxDim(rawBitmap, MAX_ARTWORK_UI_DIM_PX)
            val palette = runCatching {
                // Palette internally downsamples to ~112x112 area; keeping uiBitmap <= 512px bounds decode + GPU upload.
                Palette.from(uiBitmap).maximumColorCount(16).generate()
            }.getOrNull()
            uiBitmap.asImageBitmap() to extractPaletteFromPalette(palette)
        }

    internal fun extractPaletteFromPalette(palette: Palette?): TvExpressivePalette {
        if (palette == null || palette.swatches.isEmpty()) {
            return TvExpressivePalette.Default
        }
        val swatches = palette.swatches
        val totalPopulation = swatches.sumOf { it.population.toLong() }.coerceAtLeast(1L)
        val minPopulation = maxOf(1L, (totalPopulation * MIN_POPULATION_FRACTION).toLong())
        val hsl = FloatArray(3)

        fun isEligibleAccent(swatch: Palette.Swatch?): Boolean {
            if (swatch == null || swatch.population < minPopulation) return false
            ColorUtils.colorToHSL(swatch.rgb, hsl)
            return CoverAccentMath.isEligibleAccentHsl(hsl)
        }

        val saturatedDominant = swatches
            .filter { isEligibleAccent(it) }
            .maxByOrNull { it.population }

        val chosenAccentSwatch = listOfNotNull(
            palette.vibrantSwatch,
            palette.lightVibrantSwatch,
            palette.darkVibrantSwatch,
            palette.dominantSwatch,
            saturatedDominant
        ).firstOrNull(::isEligibleAccent) ?: return TvExpressivePalette.Default

        ColorUtils.colorToHSL(chosenAccentSwatch.rgb, hsl)
        val accentHue = hsl[0]
        CoverAccentMath.normalizeAccentHsl(hsl)
        val normalizedAccentRgb = ColorUtils.HSLToColor(hsl) or 0xFF000000.toInt()

        val darkContrast = ColorUtils.calculateContrast(DARK_ON_ACCENT, normalizedAccentRgb)
        val lightContrast = ColorUtils.calculateContrast(LIGHT_ON_ACCENT, normalizedAccentRgb)
        val onAccentRgb = if (darkContrast >= lightContrast) DARK_ON_ACCENT else LIGHT_ON_ACCENT

        val minContrastingPopulation = maxOf(1L, (totalPopulation * MIN_CONTRASTING_POPULATION_FRACTION).toLong())
        val allCandidates = (
            swatches +
                listOfNotNull(
                    palette.darkMutedSwatch,
                    palette.darkVibrantSwatch,
                    palette.mutedSwatch,
                    palette.dominantSwatch,
                    palette.lightMutedSwatch,
                    palette.lightVibrantSwatch
                )
            ).distinctBy { it.rgb }

        val eligibleContrasting = allCandidates.mapNotNull { swatch ->
            if (swatch.population <= 0) return@mapNotNull null
            val swatchHsl = FloatArray(3)
            ColorUtils.colorToHSL(swatch.rgb, swatchHsl)
            val r = android.graphics.Color.red(swatch.rgb)
            val g = android.graphics.Color.green(swatch.rgb)
            val b = android.graphics.Color.blue(swatch.rgb)
            val maxC = maxOf(r, g, b)
            val minC = minOf(r, g, b)
            val hsvSat = if (maxC > 0) (maxC - minC).toFloat() / maxC.toFloat() else 0f
            if (!CoverAccentMath.isEligibleContrastingAmbient(swatchHsl, hsvSat, accentHue)) {
                return@mapNotNull null
            }
            Triple(swatch, swatchHsl, swatch.population.toLong())
        }

        val contrastingAmbientSwatch = eligibleContrasting
            .mapNotNull { (swatch, swatchHsl, pop) ->
                val familyPopulation = eligibleContrasting.sumOf { (_, otherHsl, otherPop) ->
                    if (CoverAccentMath.hueDistanceDeg(swatchHsl[0], otherHsl[0]) <= CoverAccentMath.CONTRASTING_HUE_CLUSTER_DEG) {
                        otherPop
                    } else {
                        0L
                    }
                }
                if (familyPopulation < minContrastingPopulation) return@mapNotNull null
                val effectivePopFraction = (0.35f * pop + 0.65f * familyPopulation) / totalPopulation.toFloat()
                val score = CoverAccentMath.scoreContrastingAmbientCandidate(
                    populationFraction = effectivePopFraction,
                    hsl = swatchHsl,
                    accentHue = accentHue
                )
                swatch to score
            }
            .maxByOrNull { it.second }
            ?.first

        val ambientSourceSwatch = contrastingAmbientSwatch ?: listOfNotNull(
            palette.darkVibrantSwatch,
            palette.darkMutedSwatch,
            palette.mutedSwatch,
            palette.dominantSwatch
        ).firstOrNull { swatch ->
            if (swatch.population < minPopulation) return@firstOrNull false
            ColorUtils.colorToHSL(swatch.rgb, hsl)
            hsl[1] >= 0.12f &&
                CoverAccentMath.hslChroma(hsl) >= CoverAccentMath.MIN_CONTRASTING_CHROMA &&
                CoverAccentMath.hueDistanceDeg(accentHue, hsl[0]) < CoverAccentMath.MIN_CONTRASTING_HUE_DELTA_DEG
        } ?: chosenAccentSwatch

        ColorUtils.colorToHSL(ambientSourceSwatch.rgb, hsl)
        CoverAccentMath.normalizeAmbientPrimaryHsl(hsl)
        val glowPrimaryRgb = ColorUtils.HSLToColor(hsl) or 0xFF000000.toInt()

        CoverAccentMath.normalizeAmbientSecondaryHsl(hsl)
        val glowSecondaryRgb = ColorUtils.HSLToColor(hsl) or 0xFF000000.toInt()

        return TvExpressivePalette(
            accent = Color(normalizedAccentRgb),
            onAccent = Color(onAccentRgb),
            glowPrimary = Color(glowPrimaryRgb),
            glowSecondary = Color(glowSecondaryRgb),
            surfaceCard = Color(0xFF1A1D21)
        )
    }
}

@Composable
fun ExpressiveFocusButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isPrimary: Boolean = false,
    accent: Color = Color(0xFF6FB3A0),
    onAccent: Color = Color(0xFF0A1C17),
    accentProvider: (() -> Color)? = null,
    onAccentProvider: (() -> Color)? = null,
    cornerRadius: Dp = 18.dp,
    contentPadding: PaddingValues = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
    focusedScale: Float = 1.03f,
    unfocusedBorderColor: Color = Color(0xFF2D333B),
    content: @Composable RowScope.() -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val shape = remember(cornerRadius) { RoundedCornerShape(cornerRadius) }
    val latestAccent = rememberUpdatedState(accent)
    val latestOnAccent = rememberUpdatedState(onAccent)
    val latestAccentProvider = rememberUpdatedState(accentProvider)
    val latestOnAccentProvider = rememberUpdatedState(onAccentProvider)
    val hasDynamicContainer = isPrimary && accentProvider != null
    val hasDynamicContentTint = isPrimary && onAccentProvider != null
    val container = when {
        hasDynamicContainer -> Color.Transparent
        isPrimary -> accent
        focused -> Color(0xFF2B313A)
        else -> Color(0xFF1E2228)
    }
    val borderColor = if (focused) Color(0xFFEDEFEA) else unfocusedBorderColor
    val contentColor = when {
        hasDynamicContentTint -> Color.White
        isPrimary -> onAccent
        else -> Color(0xFFEDEFEA)
    }

    Surface(
        onClick = onClick,
        shape = shape,
        color = container,
        contentColor = contentColor,
        border = BorderStroke(if (focused) 2.dp else 1.dp, borderColor),
        modifier = modifier
            .semantics { role = Role.Button }
            .graphicsLayer {
                val scale = if (focused) focusedScale else 1.0f
                scaleX = scale
                scaleY = scale
            }
            .onFocusChanged { focused = it.isFocused }
    ) {
        Row(
            modifier = Modifier
                .then(
                    if (hasDynamicContainer) {
                        Modifier.drawBehind {
                            drawRect(latestAccentProvider.value?.invoke() ?: latestAccent.value)
                        }
                    } else {
                        Modifier
                    }
                )
                .defaultMinSize(minHeight = 44.dp)
                .padding(contentPadding),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (hasDynamicContentTint) {
                DynamicContentTintRowContent(
                    fgProvider = { latestOnAccentProvider.value?.invoke() ?: latestOnAccent.value },
                    content = content
                )
            } else {
                content()
            }
        }
    }
}

@Composable
private fun RowScope.DynamicContentTintRowContent(
    fgProvider: () -> Color,
    content: @Composable RowScope.() -> Unit
) {
    CompositionLocalProvider(LocalContentColor provides fgProvider()) {
        content()
    }
}

/**
 * Intercepts Back / Escape before Compose's RootModifierNode converts KeyDown into
 * FocusDirection.Exit while still registering [BackHandler] for system back gestures.
 */
@Composable
fun Modifier.overlayBackModifier(
    enabled: Boolean = true,
    onDismiss: () -> Unit
): Modifier {
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    BackHandler(enabled = enabled) {
        latestOnDismiss()
    }
    val backKeyDownPending = remember { booleanArrayOf(false) }
    LaunchedEffect(enabled) {
        if (!enabled) backKeyDownPending[0] = false
    }
    return this.onPreviewKeyEvent { event ->
        if (!enabled) {
            backKeyDownPending[0] = false
            return@onPreviewKeyEvent false
        }
        if (event.key != Key.Back && event.key != Key.Escape) {
            return@onPreviewKeyEvent false
        }
        when (event.type) {
            KeyEventType.KeyDown -> {
                if (event.nativeKeyEvent.repeatCount == 0 && !event.nativeKeyEvent.isCanceled) {
                    backKeyDownPending[0] = true
                }
                true
            }
            KeyEventType.KeyUp -> {
                val shouldDismiss = backKeyDownPending[0] && !event.nativeKeyEvent.isCanceled
                backKeyDownPending[0] = false
                if (shouldDismiss) {
                    latestOnDismiss()
                }
                true
            }
            else -> false
        }
    }
}

object TvWavyProgressDefaults {
    val Wavelength: Dp = 26.dp
    val Amplitude: Dp = 3.dp
    val StrokeWidth: Dp = 4.dp
    val ThumbNormal: Dp = 7.dp
    val ThumbFocused: Dp = 9.dp
    val FocusHaloExtra: Dp = 4.dp
}

/**
 * Wavy playback progress bar for the TV player.
 * Generates the periodic wave Path once per layout size inside drawWithCache and shifts via phase translate.
 * Wave phase, amplitude, colors, and progress are sampled during the Draw phase (0 recompositions).
 */
@Composable
fun ExpressiveWavyProgressBar(
    progressProvider: () -> Float,
    isPlaying: Boolean,
    hasDuration: Boolean,
    color: Color,
    trackColor: Color,
    modifier: Modifier = Modifier,
    thumbColor: Color = Color.White,
    isAmbient: Boolean = false,
    isFocused: Boolean = false,
    semanticsProgress: Float? = null,
    semanticsProgressProvider: (() -> Float)? = null,
    colorProvider: (() -> Color)? = null,
    thumbColorProvider: (() -> Color)? = null,
    wavelength: Dp = TvWavyProgressDefaults.Wavelength,
    amplitude: Dp = TvWavyProgressDefaults.Amplitude,
    strokeWidth: Dp = TvWavyProgressDefaults.StrokeWidth,
    thumbNormal: Dp = TvWavyProgressDefaults.ThumbNormal,
    thumbFocused: Dp = TvWavyProgressDefaults.ThumbFocused,
    focusHaloExtra: Dp = TvWavyProgressDefaults.FocusHaloExtra
) {
    val shouldAnimateWave = WaveProgressMath.shouldAnimateWave(
        isPlaying = isPlaying,
        durationMs = if (hasDuration) 1L else 0L,
        isAmbient = isAmbient
    )
    val lastPhase = remember { FloatArray(1) }
    val phaseState: State<Float>? = if (shouldAnimateWave) {
        rememberInfiniteTransition(label = "tvWave").animateFloat(
            initialValue = 0f,
            targetValue = WaveProgressMath.TWO_PI,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "tvWavePhase"
        )
    } else {
        null
    }
    val latestPhaseState = rememberUpdatedState(phaseState)
    val latestProgressProvider = rememberUpdatedState(progressProvider)
    val latestColor = rememberUpdatedState(color)
    val latestColorProvider = rememberUpdatedState(colorProvider)
    val latestTrackColor = rememberUpdatedState(trackColor)
    val latestThumbColor = rememberUpdatedState(thumbColor)
    val latestThumbColorProvider = rememberUpdatedState(thumbColorProvider)
    val latestIsFocused = rememberUpdatedState(isFocused)
    val latestSemanticsProgress = rememberUpdatedState(semanticsProgress)
    val latestSemanticsProgressProvider = rememberUpdatedState(semanticsProgressProvider)

    val ampState = animateFloatAsState(
        targetValue = if (shouldAnimateWave) 1f else 0f,
        animationSpec = tween(durationMillis = 280),
        label = "tvWaveAmp"
    )

    Box(
        modifier = modifier
            .height(28.dp)
            .graphicsLayer()
            .semantics {
                val reported = latestSemanticsProgressProvider.value?.invoke()
                    ?: latestSemanticsProgress.value
                    ?: latestProgressProvider.value()
                progressBarRangeInfo = ProgressBarRangeInfo(
                    reported.coerceIn(0f, 1f),
                    0f..1f
                )
            }
            .drawWithCache {
                val w = size.width
                val h = size.height
                val cy = h * 0.5f
                val trackStrokePx = (strokeWidth.toPx() * 0.85f).coerceAtLeast(1f)
                val thumbNormalPx = thumbNormal.toPx()
                val thumbFocusedPx = thumbFocused.toPx()
                val focusHaloExtraPx = focusHaloExtra.toPx()
                val waveLenPx = wavelength.toPx().coerceAtLeast(1f)
                val extraW = WaveProgressMath.extraWaveWidthPx(waveLenPx).toFloat()
                val visibleW = (w + extraW - waveLenPx).coerceAtLeast(0f)
                val maxAmpPx = amplitude.toPx().coerceAtLeast(0f)
                val strokePx = strokeWidth.toPx().coerceAtLeast(1f)
                val cachedStroke = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Miter)
                val cachedWavePath = Path()
                val scratchPath = Path()
                val matrix = Matrix()

                if (visibleW > 0f && maxAmpPx > 0f) {
                    var prevX = 0f
                    var prevY = cy
                    WaveProgressMath.forEachPeriodicWavePoint(
                        widthPx = visibleW,
                        wavelengthPx = waveLenPx,
                        amplitudePx = maxAmpPx,
                        centerY = cy,
                        samplesPerWave = 8
                    ) { x, y, isFirst ->
                        if (isFirst) {
                            cachedWavePath.moveTo(x, y)
                        } else {
                            val midX = WaveProgressMath.smoothWaveMidpoint(prevX, x)
                            val midY = WaveProgressMath.smoothWaveMidpoint(prevY, y)
                            cachedWavePath.quadraticTo(prevX, prevY, midX, midY)
                        }
                        prevX = x
                        prevY = y
                    }
                    cachedWavePath.lineTo(prevX, prevY)
                }
                val wavePadPx = ceil(strokePx).toInt()
                val bmpWidth = (ceil(visibleW).toInt() + wavePadPx * 2).coerceAtLeast(1)
                val bmpHeight = ceil(h).toInt().coerceAtLeast(1)
                val cachedWaveBitmap = if (visibleW > 0f && maxAmpPx > 0f && h > 0f) {
                    runCatching {
                        ImageBitmap(bmpWidth, bmpHeight, ImageBitmapConfig.Argb8888).also { bmp ->
                            val offscreenCanvas = Canvas(bmp)
                            val paint = Paint().also { p ->
                                p.color = Color.White
                                p.isAntiAlias = true
                                p.style = PaintingStyle.Stroke
                                p.strokeWidth = strokePx
                                p.strokeCap = StrokeCap.Round
                                p.strokeJoin = StrokeJoin.Miter
                            }
                            offscreenCanvas.save()
                            offscreenCanvas.translate(wavePadPx.toFloat(), 0f)
                            offscreenCanvas.drawPath(cachedWavePath, paint)
                            offscreenCanvas.restore()
                        }
                    }.getOrNull()
                } else {
                    null
                }
                var cachedTintColor = Color.Unspecified
                var cachedColorFilter: ColorFilter? = null

                onDrawBehind {
                    if (w <= 0f || h <= 0f) return@onDrawBehind
                    val activeColor = latestColorProvider.value?.invoke() ?: latestColor.value
                    val bgTrackColor = latestTrackColor.value
                    val headThumbColor = latestThumbColorProvider.value?.invoke() ?: latestThumbColor.value
                    val focusedNow = latestIsFocused.value
                    val thumbR = if (focusedNow) thumbFocusedPx else thumbNormalPx
                    val progressNow = latestProgressProvider.value()
                    val geom = WaveProgressMath.computeWavyBarGeometry(
                        widthPx = w,
                        progress = progressNow,
                        thumbRadiusPx = thumbR
                    )

                    if (geom.trackEndPx - geom.thumbCenterPx > 0.5f) {
                        drawLine(
                            color = bgTrackColor,
                            start = Offset(geom.thumbCenterPx, cy),
                            end = Offset(geom.trackEndPx, cy),
                            strokeWidth = trackStrokePx,
                            cap = StrokeCap.Round
                        )
                    }

                    if (WaveProgressMath.shouldDrawActiveTrack(geom.activeWidthPx, thumbR)) {
                        val animFrac = ampState.value.coerceIn(0f, 1f)
                        val ampFrac = WaveProgressMath.resolveWaveRenderScale(
                            trackWidthPx = w,
                            progress = progressNow,
                            thumbRadiusPx = thumbR,
                            wavelengthPx = waveLenPx,
                            maxAmplitudePx = maxAmpPx,
                            animFraction = animFrac
                        )
                        val shiftX = WaveProgressMath.resolveWaveTranslationXPx(
                            ampFraction = animFrac,
                            currentPhaseRad = latestPhaseState.value?.value,
                            lastPhaseHolder = lastPhase,
                            wavelengthPx = waveLenPx
                        )
                        clipRect(
                            left = geom.activeStartPx,
                            top = 0f,
                            right = geom.activeEndPx,
                            bottom = h
                        ) {
                            translate(left = shiftX, top = 0f) {
                                when {
                                    ampFrac <= 0f -> {
                                        drawLine(
                                            color = activeColor,
                                            start = Offset(0f, cy),
                                            end = Offset(w + extraW, cy),
                                            strokeWidth = strokePx,
                                            cap = StrokeCap.Round
                                        )
                                    }
                                    ampFrac >= 1f -> {
                                        if (cachedWaveBitmap != null) {
                                            if (activeColor != cachedTintColor) {
                                                cachedTintColor = activeColor
                                                cachedColorFilter = ColorFilter.tint(activeColor)
                                            }
                                            drawImage(
                                                image = cachedWaveBitmap,
                                                topLeft = Offset(-wavePadPx.toFloat(), 0f),
                                                colorFilter = cachedColorFilter
                                            )
                                        } else {
                                            drawPath(path = cachedWavePath, color = activeColor, style = cachedStroke)
                                        }
                                    }
                                    else -> {
                                        scratchPath.rewind()
                                        scratchPath.addPath(cachedWavePath)
                                        matrix.reset()
                                        matrix.values[Matrix.ScaleY] = ampFrac
                                        matrix.values[Matrix.TranslateY] = cy * (1f - ampFrac)
                                        scratchPath.transform(matrix)
                                        drawPath(path = scratchPath, color = activeColor, style = cachedStroke)
                                    }
                                }
                            }
                        }
                    }

                    if (focusedNow) {
                        drawCircle(
                            color = activeColor.copy(alpha = 0.35f),
                            radius = thumbR + focusHaloExtraPx,
                            center = Offset(geom.thumbCenterPx, cy)
                        )
                    }
                    drawCircle(
                        color = headThumbColor,
                        radius = thumbR,
                        center = Offset(geom.thumbCenterPx, cy)
                    )
                }
            }
    )
}

object TvThemeTokens {
    val DarkColorScheme = darkColorScheme(
        primary = Color(0xFF6FB3A0),
        onPrimary = Color(0xFF0A1C17),
        background = Color(0xFF090C11),
        surface = Color(0xFF171A1E),
        onBackground = Color(0xFFEDEFEA),
        onSurface = Color(0xFFEDEFEA),
        onSurfaceVariant = Color(0xFFA1A1AA)
    )

    val Typography = Typography(
        headlineSmall = TextStyle(
            fontSize = 22.sp,
            lineHeight = 28.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.sp
        ),
        titleLarge = TextStyle(
            fontSize = 20.sp,
            lineHeight = 26.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.sp
        ),
        titleMedium = TextStyle(
            fontSize = 16.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.sp
        ),
        titleSmall = TextStyle(
            fontSize = 13.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.sp
        ),
        bodyLarge = TextStyle(
            fontSize = 16.sp,
            lineHeight = 22.sp,
            fontWeight = FontWeight.Normal,
            letterSpacing = 0.sp
        ),
        bodyMedium = TextStyle(
            fontSize = 14.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.sp
        ),
        labelLarge = TextStyle(
            fontSize = 12.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.sp
        )
    )
}

@Composable
fun WaveBridgeTvTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = TvThemeTokens.DarkColorScheme,
        typography = TvThemeTokens.Typography,
        content = content
    )
}
