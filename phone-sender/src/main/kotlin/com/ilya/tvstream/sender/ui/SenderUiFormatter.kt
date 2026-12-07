package com.ilya.tvstream.sender.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ilya.tvstream.sender.R
import com.ilya.tvstream.sender.service.CaptureModePreference
import com.ilya.tvstream.sender.service.PhoneSenderUiState
import com.ilya.tvstream.sender.service.TransportPreference
import com.ilya.tvstream.shared.ui.WaveProgressMath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class ReadinessKey(
    val captureModePreference: CaptureModePreference,
    val transportPreference: TransportPreference,
    val hasRecordAudio: Boolean,
    val hasBluetoothConnect: Boolean,
    val shizukuRunning: Boolean,
    val shizukuPermissionGranted: Boolean,
    val hasNotificationListenerAccess: Boolean,
    val hasBatteryExemption: Boolean,
    val hasPostNotifications: Boolean
)

data class ReadinessSummary(
    val isReadyToStream: Boolean,
    val missingCoreSteps: List<String>,
    val recommendedSteps: List<String>
)

object SenderUiFormatter {
    fun readinessKey(state: PhoneSenderUiState): ReadinessKey = ReadinessKey(
        captureModePreference = state.captureModePreference,
        transportPreference = state.transportPreference,
        hasRecordAudio = state.hasRecordAudio,
        hasBluetoothConnect = state.hasBluetoothConnect,
        shizukuRunning = state.shizukuRunning,
        shizukuPermissionGranted = state.shizukuPermissionGranted,
        hasNotificationListenerAccess = state.hasNotificationListenerAccess,
        hasBatteryExemption = state.hasBatteryExemption,
        hasPostNotifications = state.hasPostNotifications
    )

    fun evaluateReadiness(state: PhoneSenderUiState, context: Context? = null): ReadinessSummary =
        evaluateReadiness(readinessKey(state), context)

    fun evaluateReadiness(key: ReadinessKey, context: Context? = null): ReadinessSummary {
        val missingCore = mutableListOf<String>()
        if (key.captureModePreference == CaptureModePreference.MEDIA_PROJECTION && !key.hasRecordAudio) {
            missingCore += context?.getString(R.string.phone_readiness_core_mic)
                ?: "Microphone (RECORD_AUDIO, required by Android for playback capture)"
        }
        if (key.transportPreference != TransportPreference.LAN_ONLY && !key.hasBluetoothConnect) {
            missingCore += context?.getString(R.string.phone_readiness_core_bt)
                ?: "Bluetooth / Nearby devices"
        }
        if (key.captureModePreference == CaptureModePreference.SHIZUKU_SILENT &&
            (!key.shizukuRunning || !key.shizukuPermissionGranted)
        ) {
            missingCore += context?.getString(R.string.phone_readiness_core_shizuku)
                ?: "Shizuku permission (or switch back to MediaProjection)"
        }

        val recommended = mutableListOf<String>()
        if (!key.hasNotificationListenerAccess) {
            recommended += context?.getString(R.string.phone_readiness_rec_nl)
                ?: "Notification access (for track titles, artwork, and TV remote)"
        }
        if (!key.hasBatteryExemption) {
            recommended += context?.getString(R.string.phone_readiness_rec_battery)
                ?: "Unrestricted background battery (prevents screen-off stalls)"
        }
        if (!key.hasPostNotifications) {
            recommended += context?.getString(R.string.phone_readiness_rec_notif)
                ?: "Notifications (for quick-stop shade controls)"
        }

        return ReadinessSummary(
            isReadyToStream = missingCore.isEmpty(),
            missingCoreSteps = missingCore,
            recommendedSteps = recommended
        )
    }

    fun computeInterpolatedPositionMs(
        positionMs: Long,
        durationMs: Long,
        playbackSpeed: Float,
        isPlaying: Boolean,
        updatedAtRealtimeMs: Long,
        nowRealtimeMs: Long
    ): Long {
        val base = positionMs.coerceAtLeast(0L)
        val delta = if (isPlaying && updatedAtRealtimeMs > 0L && nowRealtimeMs > updatedAtRealtimeMs) {
            ((nowRealtimeMs - updatedAtRealtimeMs) * playbackSpeed.coerceIn(0.25f, 3.0f)).toLong()
        } else {
            0L
        }
        val raw = base + delta
        return if (durationMs > 0L) raw.coerceIn(0L, durationMs) else raw
    }

    fun computeProgressFraction(positionMs: Long, durationMs: Long): Float =
        if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f

    suspend fun decodeArtworkBitmap(
        bytes: ByteArray?,
        bitmapDecoder: (ByteArray) -> Bitmap? = { data ->
            BitmapFactory.decodeByteArray(data, 0, data.size)
        }
    ): ImageBitmap? = withContext(Dispatchers.Default) {
        if (bytes == null || bytes.isEmpty()) return@withContext null
        val bitmap = runCatching { bitmapDecoder(bytes) }.getOrNull()
        if (bitmap == null || bitmap.width <= 0 || bitmap.height <= 0) {
            null
        } else {
            bitmap.asImageBitmap()
        }
    }

    fun formatTimestampMs(ms: Long): String {
        val sec = (ms.coerceAtLeast(0L)) / 1000L
        val h = sec / 3600L
        val m = (sec % 3600L) / 60L
        val s = sec % 60L
        return if (h > 0L) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }

    fun restrictedSettingsGuideText(context: Context? = null): String =
        context?.getString(R.string.phone_restricted_guide)
            ?: "If Android 13+ blocks Notification Access or Accessibility with Restricted Setting: 1) Tap WaveBridge once in that list and dismiss the dialog; 2) Open Settings -> Apps -> WaveBridge -> ⋮ (top right) -> Allow restricted settings; 3) Return and enable the toggle."
}

object SenderWavyProgressDefaults {
    val Wavelength: Dp = 20.dp
    val Amplitude: Dp = 2.5.dp
    val StrokeWidth: Dp = 3.5.dp
    val ThumbRadius: Dp = 6.dp
}

/**
 * Wavy progress bar for the phone controller. Caches the periodic wave Path per layout size
 * and supports tap or drag seeking when the active media session supports SEEK_TO.
 */
@Composable
fun SenderWavyProgressBar(
    progressProvider: () -> Float,
    isPlaying: Boolean,
    hasDuration: Boolean,
    color: Color,
    trackColor: Color,
    modifier: Modifier = Modifier,
    canSeek: Boolean = false,
    onSeekFractionPreview: ((Float?) -> Unit)? = null,
    onSeekFraction: ((Float) -> Unit)? = null,
    wavelength: Dp = SenderWavyProgressDefaults.Wavelength,
    amplitude: Dp = SenderWavyProgressDefaults.Amplitude,
    strokeWidth: Dp = SenderWavyProgressDefaults.StrokeWidth,
    thumbRadius: Dp = SenderWavyProgressDefaults.ThumbRadius
) {
    val shouldAnimateWave = WaveProgressMath.shouldAnimateWave(
        isPlaying = isPlaying,
        durationMs = if (hasDuration) 1L else 0L,
        isAmbient = false
    )
    val lastPhase = remember { FloatArray(1) }
    val phaseState: State<Float>? = if (shouldAnimateWave) {
        rememberInfiniteTransition(label = "phoneWave").animateFloat(
            initialValue = 0f,
            targetValue = WaveProgressMath.TWO_PI,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "phoneWavePhase"
        )
    } else {
        null
    }
    val latestPhaseState = rememberUpdatedState(phaseState)
    val latestProgressProvider = rememberUpdatedState(progressProvider)
    val latestColor = rememberUpdatedState(color)
    val latestTrackColor = rememberUpdatedState(trackColor)
    val latestOnPreview = rememberUpdatedState(onSeekFractionPreview)
    val latestOnSeek = rememberUpdatedState(onSeekFraction)

    val ampState = animateFloatAsState(
        targetValue = if (shouldAnimateWave) 1f else 0f,
        animationSpec = tween(durationMillis = 280),
        label = "phoneWaveAmp"
    )

    val gestureModifier = if (canSeek) {
        Modifier.pointerInput(canSeek) {
            awaitEachGesture {
                var dragging = false
                try {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    val thumbRadiusPx = thumbRadius.toPx()
                    fun frac(x: Float): Float = WaveProgressMath.touchFractionForX(x, w, thumbRadiusPx)
                    var lastFrac = frac(down.position.x)
                    val dragChange = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ ->
                        dragging = true
                        lastFrac = frac(change.position.x)
                        latestOnPreview.value?.invoke(lastFrac)
                        change.consume()
                    }
                    if (dragChange != null && dragging) {
                        val completed = horizontalDrag(dragChange.id) { change ->
                            lastFrac = frac(change.position.x)
                            latestOnPreview.value?.invoke(lastFrac)
                            change.consume()
                        }
                        if (completed) {
                            latestOnSeek.value?.invoke(lastFrac)
                        }
                    } else if (!dragging && !down.isConsumed) {
                        val upOrCancel = currentEvent.changes.firstOrNull { it.id == down.id }
                        if (upOrCancel != null && !upOrCancel.pressed && !upOrCancel.isConsumed && upOrCancel.changedToUpIgnoreConsumed()) {
                            latestOnSeek.value?.invoke(lastFrac)
                        }
                    }
                } finally {
                    latestOnPreview.value?.invoke(null)
                }
            }
        }
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .then(gestureModifier)
            .height(24.dp)
            .graphicsLayer()
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(
                    latestProgressProvider.value().coerceIn(0f, 1f),
                    0f..1f
                )
            }
            .drawWithCache {
                val trackStrokePx = (strokeWidth.toPx() * 0.85f).coerceAtLeast(1f)
                val thumbRadiusPx = thumbRadius.toPx()

                onDrawWithContent {
                    val w = size.width
                    val h = size.height
                    if (w <= 0f || h <= 0f) return@onDrawWithContent
                    val cy = h * 0.5f
                    val activeColor = latestColor.value
                    val bgTrackColor = latestTrackColor.value
                    val geom = WaveProgressMath.computeWavyBarGeometry(
                        widthPx = w,
                        progress = latestProgressProvider.value(),
                        thumbRadiusPx = thumbRadiusPx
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

                    drawContent()

                    drawCircle(
                        color = activeColor,
                        radius = thumbRadiusPx,
                        center = Offset(geom.thumbCenterPx, cy)
                    )
                }
            }
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawWithContent {
                    val w = size.width
                    val h = size.height
                    if (w <= 0f || h <= 0f) return@drawWithContent
                    val thumbR = thumbRadius.toPx()
                    val geom = WaveProgressMath.computeWavyBarGeometry(
                        widthPx = w,
                        progress = latestProgressProvider.value(),
                        thumbRadiusPx = thumbR
                    )
                    if (WaveProgressMath.shouldDrawActiveTrack(geom.activeWidthPx, thumbR)) {
                        clipRect(
                            left = geom.activeStartPx,
                            top = 0f,
                            right = geom.activeEndPx,
                            bottom = h
                        ) {
                            this@drawWithContent.drawContent()
                        }
                    }
                }
        ) {
            Spacer(
                modifier = Modifier
                    .layout { measurable, constraints ->
                        val maxW = if (constraints.hasBoundedWidth) constraints.maxWidth else 0
                        val maxH = if (constraints.hasBoundedHeight) constraints.maxHeight else 0
                        val extraW = WaveProgressMath.extraWaveWidthPx(wavelength.toPx())
                        val placeable = measurable.measure(
                            Constraints.fixed((maxW + extraW).coerceAtLeast(1), maxH.coerceAtLeast(1))
                        )
                        layout(maxW, maxH) {
                            placeable.placeRelative(0, 0)
                        }
                    }
                    .graphicsLayer {
                        translationX = WaveProgressMath.resolveWaveTranslationXPx(
                            ampFraction = ampState.value.coerceIn(0f, 1f),
                            currentPhaseRad = latestPhaseState.value?.value,
                            lastPhaseHolder = lastPhase,
                            wavelengthPx = wavelength.toPx()
                        )
                    }
                    .drawWithCache {
                        val totalW = size.width
                        val h = size.height
                        val cy = h * 0.5f
                        val waveLenPx = wavelength.toPx().coerceAtLeast(1f)
                        val extraW = WaveProgressMath.extraWaveWidthPx(waveLenPx).toFloat()
                        val trackW = (totalW - extraW).coerceAtLeast(0f)
                        val thumbRadiusPx = thumbRadius.toPx()
                        val visibleW = (totalW - waveLenPx).coerceAtLeast(0f)
                        val maxAmpPx = amplitude.toPx().coerceAtLeast(0f)
                        val strokePx = strokeWidth.toPx().coerceAtLeast(1f)
                        val cachedStroke = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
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
                                samplesPerWave = 12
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

                        onDrawBehind {
                            if (totalW <= 0f || h <= 0f) return@onDrawBehind
                            val activeColor = latestColor.value
                            val ampFrac = WaveProgressMath.resolveWaveRenderScale(
                                trackWidthPx = trackW,
                                progress = latestProgressProvider.value(),
                                thumbRadiusPx = thumbRadiusPx,
                                wavelengthPx = waveLenPx,
                                maxAmplitudePx = maxAmpPx,
                                animFraction = ampState.value
                            )
                            when {
                                ampFrac <= 0f -> {
                                    drawLine(
                                        color = activeColor,
                                        start = Offset(0f, cy),
                                        end = Offset(totalW, cy),
                                        strokeWidth = strokePx,
                                        cap = StrokeCap.Round
                                    )
                                }
                                ampFrac >= 1f -> {
                                    drawPath(path = cachedWavePath, color = activeColor, style = cachedStroke)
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
            )
        }
    }
}
