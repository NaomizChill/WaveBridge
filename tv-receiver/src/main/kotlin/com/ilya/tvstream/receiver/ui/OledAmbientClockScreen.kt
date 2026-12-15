package com.ilya.tvstream.receiver.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import com.ilya.tvstream.receiver.R
import com.ilya.tvstream.shared.protocol.SourcePlatform
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

private val AmbientArtShape = RoundedCornerShape(14.dp)

/**
 * Pure black (#000000) ambient clock for OLED burn-in protection.
 * Accepts only minimal display fields so telemetry updates do not recompose it;
 * shifts across 4 screen zones every 60 seconds and wakes on any remote button.
 */
@Composable
fun OledAmbientClockScreen(
    title: String?,
    artist: String?,
    connectedDeviceName: String?,
    artworkBitmap: ImageBitmap?,
    onWake: () -> Unit,
    sourcePlatform: String = SourcePlatform.ANDROID
) {
    val sourceUi = remember(sourcePlatform) { TvSourceDeviceUi.resolve(sourcePlatform) }
    BackHandler { onWake() }
    val wakeFocus = remember { FocusRequester() }
    var quadrant by remember { mutableIntStateOf(0) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }

    LaunchedEffect(Unit) {
        runCatching { wakeFocus.requestFocus() }
        while (isActive) {
            delay(60_000L)
            quadrant = (quadrant + 1) % 4
        }
    }

    val targetNorm = when (quadrant) {
        0 -> Offset(0.12f, 0.14f)
        1 -> Offset(0.78f, 0.22f)
        2 -> Offset(0.70f, 0.74f)
        else -> Offset(0.18f, 0.68f)
    }
    val animNorm by animateOffsetAsState(
        targetValue = targetNorm,
        animationSpec = tween(durationMillis = 1_200),
        label = "oledDrift"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged { boxSize = it }
            .focusRequester(wakeFocus)
            .focusable()
            .clickable { onWake() }
            .onPreviewKeyEvent {
                false // Allow MainActivity.dispatchKeyEvent to pass Volume/Media keys and wake on D-pad
            }
            .padding(64.dp)
    ) {
        Column(
            modifier = Modifier.offset {
                val maxX = (boxSize.width - 460.dp.roundToPx()).coerceAtLeast(0)
                val maxY = (boxSize.height - 200.dp.roundToPx()).coerceAtLeast(0)
                IntOffset((maxX * animNorm.x).toInt(), (maxY * animNorm.y).toInt())
            },
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            OledClockTimeText()

            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(AmbientArtShape)
                        .background(Color(0xFF1E1E24)),
                    contentAlignment = Alignment.Center
                ) {
                    if (artworkBitmap != null) {
                        Image(
                            bitmap = artworkBitmap,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = Color(0xFFA1A1AA))
                    }
                }
                Spacer(modifier = Modifier.width(16.dp))
                Column {
                    Text(
                        text = title?.ifBlank { null } ?: stringResource(sourceUi.ambientTitleFallbackRes),
                        color = Color(0xFFE4E4E7),
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    val deviceLabel = connectedDeviceName?.takeIf { it.isNotBlank() }
                        ?: stringResource(sourceUi.fallbackDeviceNameRes)
                    val sub = artist?.takeIf { it.isNotBlank() }?.let { artistName ->
                        "$artistName • $deviceLabel"
                    } ?: "$deviceLabel • WaveBridge"
                    Text(
                        text = sub,
                        color = Color(0xFF8E8E98),
                        fontSize = 15.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun OledClockTimeText() {
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val clockFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }

    LaunchedEffect(Unit) {
        while (isActive) {
            val now = System.currentTimeMillis()
            nowMs = now
            val msToNextMinute = (60_000L - (now % 60_000L)).coerceAtLeast(250L) + 50L
            delay(msToNextMinute)
        }
    }

    Text(
        text = clockFmt.format(Date(nowMs)),
        color = Color(0xFFE4E4E7),
        fontSize = 84.sp,
        fontWeight = FontWeight.Light,
        letterSpacing = (-2).sp
    )
}

@Preview(name = "OledAmbientClockScreen", widthDp = 960, heightDp = 540, showBackground = true)
@Composable
private fun OledAmbientClockPreview() {
    OledAmbientClockScreen(
        title = "Midnight",
        artist = "Muse",
        connectedDeviceName = "Phone",
        artworkBitmap = null,
        onWake = {}
    )
}
