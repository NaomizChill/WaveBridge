package com.ilya.tvstream.sender

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.test.core.app.ApplicationProvider
import org.robolectric.Shadows
import org.robolectric.shadows.ShadowToast
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertRangeInfoEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.down
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.moveTo
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.up
import androidx.compose.ui.unit.dp
import com.ilya.tvstream.sender.capture.AudioAppFilterMode
import com.ilya.tvstream.sender.capture.SelectableAudioApp
import com.ilya.tvstream.sender.lyrics.LrclibSearchCandidate
import com.ilya.tvstream.sender.lyrics.LrclibSearchResult
import com.ilya.tvstream.sender.ota.PhoneOtaUiState
import com.ilya.tvstream.sender.shizuku.ShizukuPermissionGrantReport
import com.ilya.tvstream.shared.ota.OtaReleaseInfo
import com.ilya.tvstream.shared.protocol.CustomEqSpec
import com.ilya.tvstream.shared.protocol.LyricsLine
import com.ilya.tvstream.shared.protocol.LyricsPayload
import com.ilya.tvstream.shared.protocol.LyricsStatus
import com.ilya.tvstream.sender.service.CaptureModePreference
import com.ilya.tvstream.sender.service.PairedTvTarget
import com.ilya.tvstream.sender.service.PhoneDiagnosticsUi
import com.ilya.tvstream.sender.service.PhoneSenderUiState
import com.ilya.tvstream.sender.service.TransportPreference
import com.ilya.tvstream.sender.ui.AudioAppFilterDialog
import com.ilya.tvstream.sender.ui.DiagnosticsDialog
import com.ilya.tvstream.sender.ui.NowPlayingTimeline
import com.ilya.tvstream.sender.ui.PermissionsOnboardingDialog
import com.ilya.tvstream.sender.ui.SenderHomeIdlePreview
import com.ilya.tvstream.sender.ui.SenderHomePermissionsRequiredPreview
import com.ilya.tvstream.sender.ui.SenderHomeScreen
import com.ilya.tvstream.sender.ui.SenderHomeStreamingPreview
import com.ilya.tvstream.sender.ui.SenderWavyProgressBar
import com.ilya.tvstream.shared.protocol.EqPreset
import com.ilya.tvstream.shared.protocol.LatencyProfile
import com.ilya.tvstream.shared.protocol.MediaKind
import com.ilya.tvstream.shared.protocol.NowPlayingPayload
import com.ilya.tvstream.shared.protocol.TvVolumeMode
import java.util.Locale
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ru-w412dp-h915dp-port")
class PhoneComposeScreensTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun senderHomeScreenDisplaysStreamingStateTargetControlsAndActions() {
        var stopCalls = 0
        var toggleCalls = 0
        var openPerms = 0
        val selectedLatencies = mutableListOf<LatencyProfile>()
        val selectedTransports = mutableListOf<TransportPreference>()

        val state = PhoneSenderUiState(
            isStreaming = true,
            statusBanner = "Connected to Living Room TV",
            connectedReceiverName = "Living Room TV",
            targets = listOf(PairedTvTarget("Living Room TV", "AA:BB:CC:11:22:33", "192.168.1.25")),
            selectedTargetIndex = 0,
            manualLanIp = "192.168.1.25",
            captureModePreference = CaptureModePreference.MEDIA_PROJECTION,
            transportPreference = TransportPreference.AUTO_LAN_FIRST,
            latencyProfile = LatencyProfile.MUSIC,
            bitrateKbps = 192,
            eqPreset = EqPreset.ORIGINAL,
            nowPlaying = NowPlayingPayload(
                title = "Bohemian",
                artist = "Queen",
                mediaKind = MediaKind.MUSIC,
                isPlaying = true,
                positionMs = 45_000L,
                durationMs = 354_000L
            ),
            diagnostics = PhoneDiagnosticsUi(
                transportName = "LAN TCP",
                codecName = "Opus 20ms",
                bitrateKbps = 192,
                rttMs = 15L
            )
        )

        composeRule.setContent {
            SenderHomeScreen(
                state = state,
                onStartStreaming = {},
                onReturnToPhone = { stopCalls++ },
                onToggleMediaPlayback = { toggleCalls++ },
                onSkipNext = {},
                onSkipPrevious = {},
                onSelectTarget = {},
                onManualLanChanged = {},
                onCaptureModeChanged = {},
                onRequestShizukuPermission = {},
                onTransportPrefChanged = { selectedTransports += it },
                onLatencyProfileChanged = { selectedLatencies += it },
                onBitrateChanged = {},
                onSelectEqPreset = {},
                onNightDrcChanged = {},
                onLoudnessChanged = {},
                onPauseOnCallChanged = {},
                onOpenPermissionsSheet = { openPerms++ },
                onOpenDiagnosticsSheet = {}
            )
        }

        composeRule.onNodeWithText("Bohemian").assertIsDisplayed()
        composeRule.onNodeWithText("Звук на телефон").performScrollTo().performClick()
        composeRule.onNodeWithText("Пауза").performScrollTo().performClick()
        composeRule.onNodeWithText("Видео (Мин. задержка)").performScrollTo().performClick()
        composeRule.onNodeWithText("Только Bluetooth").performScrollTo().performClick()

        assertEquals(1, stopCalls)
        assertEquals(1, toggleCalls)
        assertEquals(listOf(LatencyProfile.VIDEO), selectedLatencies)
        assertEquals(listOf(TransportPreference.BLUETOOTH_ONLY), selectedTransports)
    }

    @Test
    fun permissionsOnboardingDialogShowsShizukuRowAndTriggersActions() {
        var runtimeCalls = 0
        var nlsCalls = 0
        var batteryCalls = 0
        var appSettingsCalls = 0
        var shizukuCalls = 0
        var dismissCalls = 0

        val state = PhoneSenderUiState(
            hasRecordAudio = false,
            hasBluetoothConnect = true,
            hasPostNotifications = true,
            hasNotificationListenerAccess = false,
            hasBatteryExemption = false,
            shizukuPermissionGranted = false
        )

        composeRule.setContent {
            PermissionsOnboardingDialog(
                state = state,
                onRequestRuntimePermissions = { runtimeCalls++ },
                onOpenNotificationAccess = { nlsCalls++ },
                onRequestBatteryExemption = { batteryCalls++ },
                onOpenAppSettings = { appSettingsCalls++ },
                onRequestShizukuPermission = { shizukuCalls++ },
                onDismiss = { dismissCalls++ }
            )
        }

        composeRule.onNodeWithText("• Shizuku (тихий режим, опц.)").assertIsDisplayed()
        composeRule.onNodeWithText("Открыть «О приложении» (для ⋮)").performClick()
        composeRule.onNodeWithText("Готово").performClick()

        assertEquals(1, appSettingsCalls)
        assertEquals(1, dismissCalls)
    }

    @Test
    fun diagnosticsDialogDisplaysMetricsAndLastError() {
        var closed = 0
        val state = PhoneSenderUiState(
            diagnostics = PhoneDiagnosticsUi(
                transportName = "BT RFCOMM",
                codecName = "Opus 20ms",
                bitrateKbps = 256,
                captureActiveLabel = "MediaProjection",
                shizukuStatus = "Не подключено",
                receiverBufferMs = 55,
                lateDrops = 2,
                rttMs = 34,
                lastError = "Sample Error"
            )
        )

        composeRule.setContent {
            DiagnosticsDialog(state = state, onDismiss = { closed++ })
        }

        composeRule.onNodeWithText("BT RFCOMM").assertIsDisplayed()
        composeRule.onNodeWithText("Последнее событие: Sample Error").assertIsDisplayed()
        composeRule.onNodeWithText("Закрыть").performClick()
        assertEquals(1, closed)
    }

    @Test
    fun linearProgressBarAndIdleShizukuHomeRenderAllStatesAndActions() {
        var startCalls = 0
        var shizukuCalls = 0
        var openPerms = 0
        composeRule.setContent {
            Column {
                SenderWavyProgressBar(
                    progressProvider = { 0.5f },
                    isPlaying = false,
                    hasDuration = false,
                    color = Color.Cyan,
                    trackColor = Color.DarkGray,
                    modifier = Modifier.width(240.dp)
                )
                SenderWavyProgressBar(
                    progressProvider = { 0.2f },
                    isPlaying = false,
                    hasDuration = false,
                    color = Color.Cyan,
                    trackColor = Color.DarkGray,
                    modifier = Modifier.width(240.dp)
                )
                SenderHomeScreen(
                    state = PhoneSenderUiState(
                        isStreaming = false,
                        captureModePreference = CaptureModePreference.SHIZUKU_SILENT,
                        shizukuRunning = true,
                        shizukuPermissionGranted = false,
                        hasRecordAudio = true,
                        hasBluetoothConnect = true
                    ),
                    onStartStreaming = { startCalls++ },
                    onReturnToPhone = {},
                    onToggleMediaPlayback = {},
                    onSkipNext = {},
                    onSkipPrevious = {},
                    onSelectTarget = {},
                    onManualLanChanged = {},
                    onCaptureModeChanged = {},
                    onRequestShizukuPermission = { shizukuCalls++ },
                    onTransportPrefChanged = {},
                    onLatencyProfileChanged = {},
                    onBitrateChanged = {},
                    onSelectEqPreset = {},
                    onNightDrcChanged = {},
                    onLoudnessChanged = {},
                    onPauseOnCallChanged = {},
                    onOpenPermissionsSheet = { openPerms++ },
                    onOpenDiagnosticsSheet = {}
                )
            }
        }
        composeRule.onNodeWithText("Выдать Shizuku").performScrollTo().performClick()
        composeRule.onNodeWithText("Чек-лист разрешений и диагностика").performScrollTo().performClick()
        assertEquals(1, shizukuCalls)
        assertEquals(1, openPerms)
    }

    @Test
    fun nowPlayingTimelineTicksWhilePlayingAndSnapsImmediatelyOnPreviousOrTrackChange() {
        var fakeClockMs = 10_000L
        var nowPlayingState by mutableStateOf(
            NowPlayingPayload(
                title = "Track One",
                artist = "Artist A",
                packageName = "com.music",
                isPlaying = true,
                positionMs = 45_000L,
                durationMs = 180_000L,
                playbackSpeed = 1.0f,
                updatedAtRealtimeMs = 10_000L
            )
        )

        composeRule.setContent {
            NowPlayingTimeline(
                nowPlaying = nowPlayingState,
                accentColor = Color.Cyan,
                trackColor = Color.DarkGray,
                realtimeClockMs = { fakeClockMs }
            )
        }

        composeRule.onNodeWithText("00:45").assertIsDisplayed()
        composeRule.onNodeWithText("03:00").assertIsDisplayed()
        composeRule.onNodeWithTag("now_playing_progress")
            .assertRangeInfoEquals(ProgressBarRangeInfo(0.25f, 0f..1f))

        fakeClockMs = 12_000L
        composeRule.mainClock.advanceTimeBy(550L)
        composeRule.onNodeWithText("00:47").assertIsDisplayed()
        composeRule.onNodeWithTag("now_playing_progress")
            .assertRangeInfoEquals(ProgressBarRangeInfo(47_000f / 180_000f, 0f..1f))

        // Instant Previous snap (position decreases on same track)
        fakeClockMs = 12_100L
        nowPlayingState = nowPlayingState.copy(
            positionMs = 0L,
            updatedAtRealtimeMs = 12_100L
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithText("00:00").assertIsDisplayed()
        composeRule.onNodeWithTag("now_playing_progress")
            .assertRangeInfoEquals(ProgressBarRangeInfo(0f, 0f..1f))

        // Instant Track Identity change
        fakeClockMs = 12_200L
        nowPlayingState = nowPlayingState.copy(
            title = "Track Zero",
            positionMs = 10_000L,
            durationMs = 200_000L,
            updatedAtRealtimeMs = 12_200L
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithText("00:10").assertIsDisplayed()
        composeRule.onNodeWithText("03:20").assertIsDisplayed()
        composeRule.onNodeWithTag("now_playing_progress")
            .assertRangeInfoEquals(ProgressBarRangeInfo(0.05f, 0f..1f))
    }

    @Test
    fun nowPlayingTimelineDoesNotTickWhenPausedOrLive() {
        var fakeClockMs = 10_000L
        var nowPlayingState by mutableStateOf(
            NowPlayingPayload(
                title = "Paused Song",
                artist = "Artist",
                isPlaying = false,
                positionMs = 45_000L,
                durationMs = 180_000L,
                updatedAtRealtimeMs = 10_000L
            )
        )

        composeRule.setContent {
            NowPlayingTimeline(
                nowPlaying = nowPlayingState,
                accentColor = Color.Cyan,
                trackColor = Color.DarkGray,
                realtimeClockMs = { fakeClockMs }
            )
        }

        fakeClockMs = 15_000L
        composeRule.mainClock.advanceTimeBy(1_500L)
        composeRule.onNodeWithText("00:45").assertIsDisplayed()

        // Playing LIVE stream (durationMs == 0) should not advance interpolated position
        nowPlayingState = nowPlayingState.copy(
            title = "Live Stream",
            isPlaying = true,
            positionMs = 30_000L,
            durationMs = 0L,
            updatedAtRealtimeMs = 15_000L
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithText("LIVE").assertIsDisplayed()
        composeRule.onNodeWithText("00:30").assertIsDisplayed()
        fakeClockMs = 20_000L
        composeRule.mainClock.advanceTimeBy(1_500L)
        composeRule.onNodeWithText("00:30").assertIsDisplayed()
    }

    @Test
    fun senderHomeScreenDecodesArtworkAsynchronouslyAndPreviewsRenderWithoutCrash() {
        val bmp = Bitmap.createBitmap(12, 12, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawColor(AndroidColor.MAGENTA)
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
        val validPng = baos.toByteArray()

        var uiState by mutableStateOf(
            PhoneSenderUiState(
                isStreaming = true,
                nowPlaying = NowPlayingPayload(
                    title = "Art Track",
                    artist = "Artist",
                    isPlaying = false,
                    positionMs = 12_000L,
                    durationMs = 120_000L
                ),
                artworkBytes = validPng
            )
        )

        composeRule.setContent {
            SenderHomeScreen(
                state = uiState,
                onStartStreaming = {},
                onReturnToPhone = {},
                onToggleMediaPlayback = {},
                onSkipNext = {},
                onSkipPrevious = {},
                onSelectTarget = {},
                onManualLanChanged = {},
                onCaptureModeChanged = {},
                onRequestShizukuPermission = {},
                onTransportPrefChanged = {},
                onLatencyProfileChanged = {},
                onBitrateChanged = {},
                onSelectEqPreset = {},
                onNightDrcChanged = {},
                onLoudnessChanged = {},
                onPauseOnCallChanged = {},
                onOpenPermissionsSheet = {},
                onOpenDiagnosticsSheet = {}
            )
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("Art Track").assertIsDisplayed()

        // Corrupt bytes fall back to placeholder state without crashing
        uiState = uiState.copy(artworkBytes = byteArrayOf(9, 8, 7))
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Art Track").assertIsDisplayed()
    }

    @Test
    fun senderHomeScreenPreviewsRenderWithoutCrash() {
        var previewIndex by mutableStateOf(0)
        composeRule.setContent {
            when (previewIndex) {
                0 -> SenderHomeIdlePreview()
                1 -> SenderHomeStreamingPreview()
                else -> SenderHomePermissionsRequiredPreview()
            }
        }
        composeRule.onNodeWithText("Включить звук на ТВ").assertIsDisplayed()

        previewIndex = 1
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Звук на телефон").assertIsDisplayed()

        previewIndex = 2
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Настроить разрешения для старта").assertIsDisplayed()
    }

    @Test
    fun senderWavyProgressBarZeroRecompositionWhileAnimatingAndPreservesSemantics() {
        var recompositions = 0
        composeRule.setContent {
            SideEffect { recompositions++ }
            SenderWavyProgressBar(
                progressProvider = { 0.35f },
                isPlaying = true,
                hasDuration = true,
                color = Color.Cyan,
                trackColor = Color.DarkGray,
                modifier = Modifier
                    .width(240.dp)
                    .fillMaxWidth()
                    .testTag("wavy_bar")
            )
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("wavy_bar")
            .assertRangeInfoEquals(ProgressBarRangeInfo(0.35f, 0f..1f))
        val settled = recompositions
        composeRule.mainClock.advanceTimeBy(900L)
        assertEquals("Phone wavy progress animation must cause zero recompositions", settled, recompositions)
    }

    @Test
    fun nowPlayingTimelineAllowsTouchSeekWhenSupportedAndIgnoresWhenUnsupported() {
        val seekTargets = mutableListOf<Long>()
        var payload by mutableStateOf(
            NowPlayingPayload(
                title = "Seekable Song",
                artist = "Artist",
                isPlaying = false,
                positionMs = 40_000L,
                durationMs = 200_000L,
                supportsSeek = true
            )
        )

        composeRule.setContent {
            NowPlayingTimeline(
                nowPlaying = payload,
                accentColor = Color.Cyan,
                trackColor = Color.DarkGray,
                onSeekTo = { seekTargets += it },
                modifier = Modifier.width(300.dp)
            )
        }

        composeRule.onNodeWithTag("now_playing_progress").performTouchInput {
            val thumbR = with(density) { com.ilya.tvstream.sender.ui.SenderWavyProgressDefaults.ThumbRadius.toPx() }
            val targetX = thumbR + (width - 2f * thumbR) * 0.75f
            click(Offset(targetX, centerY))
        }
        composeRule.waitForIdle()
        assertEquals(1, seekTargets.size)
        assertTrue("Expected seek near 150000ms, got ${seekTargets.first()}", seekTargets.first() in 140_000L..160_000L)
        composeRule.onNodeWithTag("now_playing_progress")
            .assertRangeInfoEquals(ProgressBarRangeInfo(0.75f, 0f..1f))

        // Unsupported seek must ignore clicks
        payload = payload.copy(supportsSeek = false, positionMs = 40_000L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("now_playing_progress").performTouchInput {
            click(Offset(width * 0.25f, centerY))
        }
        composeRule.waitForIdle()
        assertEquals(1, seekTargets.size)
    }

    @Test
    fun nowPlayingTimelineHorizontalDragSurvivesMidGestureMetadataUpdates() {
        val seekTargets = mutableListOf<Long>()
        var payload by mutableStateOf(
            NowPlayingPayload(
                title = "Drag Track",
                artist = "Artist",
                isPlaying = true,
                positionMs = 20_000L,
                durationMs = 200_000L,
                supportsSeek = true
            )
        )

        composeRule.setContent {
            NowPlayingTimeline(
                nowPlaying = payload,
                accentColor = Color.Cyan,
                trackColor = Color.DarkGray,
                onSeekTo = { seekTargets += it },
                modifier = Modifier.width(300.dp)
            )
        }

        // Begin horizontal drag past touch slop
        composeRule.onNodeWithTag("now_playing_progress").performTouchInput {
            down(Offset(width * 0.10f, centerY))
            moveTo(Offset(width * 0.45f, centerY))
        }
        composeRule.waitForIdle()

        // Emit a background metadata/position update mid-drag -> must NOT cancel drag or freeze preview
        payload = payload.copy(positionMs = 22_000L, updatedAtRealtimeMs = 1_000L)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("now_playing_progress").performTouchInput {
            val thumbR = with(density) { com.ilya.tvstream.sender.ui.SenderWavyProgressDefaults.ThumbRadius.toPx() }
            val targetX = thumbR + (width - 2f * thumbR) * 0.80f
            moveTo(Offset(targetX, centerY))
            up()
        }
        composeRule.waitForIdle()

        assertEquals(1, seekTargets.size)
        assertTrue("Expected drag commit near 160000ms, got ${seekTargets.first()}", seekTargets.first() in 150_000L..170_000L)
        composeRule.onNodeWithTag("now_playing_progress")
            .assertRangeInfoEquals(ProgressBarRangeInfo(0.80f, 0f..1f))
    }

    @Test
    fun nowPlayingMirrorCardRendersCollapsibleLyricsTapSeekAndDefaultOnLrclibToggle() {
        val toggles = mutableListOf<Boolean>()
        val seeks = mutableListOf<Long>()
        val np = NowPlayingPayload(
            title = "Burning",
            artist = "Hitsujibungaku",
            appLabel = "Lane",
            packageName = "com.skiy.lane",
            isPlaying = true,
            positionMs = 15_000L,
            durationMs = 235_000L,
            supportsSeek = true
        )
        val lyrics = LyricsPayload(
            trackKey = "com.skiy.lane|Burning|Hitsujibungaku||235000",
            status = LyricsStatus.SYNCED,
            source = "LRCLIB",
            lines = listOf(
                LyricsLine(10_000L, "First synced line"),
                LyricsLine(42_000L, "Target tap seek line")
            )
        )

        composeRule.setContent {
            SenderHomeScreen(
                state = PhoneSenderUiState(
                    nowPlaying = np,
                    lyrics = lyrics
                ),
                onStartStreaming = {},
                onReturnToPhone = {},
                onToggleMediaPlayback = {},
                onSkipNext = {},
                onSkipPrevious = {},
                onSelectTarget = {},
                onManualLanChanged = {},
                onCaptureModeChanged = {},
                onRequestShizukuPermission = {},
                onTransportPrefChanged = {},
                onLatencyProfileChanged = {},
                onBitrateChanged = {},
                onSelectEqPreset = {},
                onNightDrcChanged = {},
                onLoudnessChanged = {},
                onPauseOnCallChanged = {},
                onLyricsAutoFetchChanged = { toggles += it },
                onOpenPermissionsSheet = {},
                onOpenDiagnosticsSheet = {},
                onSeekTo = { seeks += it }
            )
        }

        // Toggle is ON by default and delegates change to false when tapped
        composeRule.onNodeWithTag("lyrics_autofetch_switch").assertIsOn().performClick()
        assertEquals(listOf(false), toggles)

        // Expand lyrics card and tap second synced line to seek
        composeRule.onNodeWithTag("phone_lyrics_toggle").performClick()
        composeRule.onNodeWithText("Target tap seek line").assertIsDisplayed().performClick()
        assertEquals(listOf(42_000L), seeks)
    }

    @Test
    fun senderHomeScreenControlsTvVolumeModeMuteSliderBgKeysAndBitratePresets() {
        val volModes = mutableListOf<TvVolumeMode>()
        val bitrates = mutableListOf<Int>()
        var mutes = 0
        val bgKeys = mutableListOf<Boolean>()

        composeRule.setContent {
            SenderHomeScreen(
                state = PhoneSenderUiState(
                    isStreaming = true,
                    bitrateKbps = 192,
                    volumeMode = TvVolumeMode.SYSTEM,
                    volumePercent = 65,
                    volumeMuted = false,
                    systemVolumeFixed = true,
                    bgVolumeKeysEnabled = false
                ),
                onStartStreaming = {},
                onReturnToPhone = {},
                onToggleMediaPlayback = {},
                onSkipNext = {},
                onSkipPrevious = {},
                onSelectTarget = {},
                onManualLanChanged = {},
                onCaptureModeChanged = {},
                onRequestShizukuPermission = {},
                onTransportPrefChanged = {},
                onLatencyProfileChanged = {},
                onBitrateChanged = { bitrates += it },
                onSelectEqPreset = {},
                onNightDrcChanged = {},
                onLoudnessChanged = {},
                onPauseOnCallChanged = {},
                onVolumeModeChanged = { volModes += it },
                onVolumePercentChanged = {},
                onVolumeMuteToggled = { mutes++ },
                onBgVolumeKeysChanged = { bgKeys += it },
                onOpenPermissionsSheet = {},
                onOpenDiagnosticsSheet = {}
            )
        }

        composeRule.onNodeWithTag("phone_volume_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("65%").assertIsDisplayed()
        composeRule.onNodeWithText("Системная громкость на приставке зафиксирована", substring = true)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText("Поток (Оптика)").performScrollTo().performClick()
        composeRule.onNodeWithTag("phone_volume_mute").performScrollTo().performClick()
        composeRule.onNodeWithTag("bg_volume_keys_switch").performScrollTo().performClick()
        composeRule.onNodeWithText("256 kbps").performScrollTo().performClick()

        assertEquals(listOf(TvVolumeMode.STREAM_GAIN), volModes)
        assertEquals(1, mutes)
        assertEquals(listOf(true), bgKeys)
        assertEquals(listOf(256), bitrates)

        // Verify EN, RU, ES, ZH-CN localization configurations resolve core app, Auto-DND & Shizuku hints
        val appContext = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        listOf(
            Locale.ENGLISH to listOf("Stream audio to TV", "Auto Do Not Disturb while streaming", "AudioMmapOut"),
            Locale.forLanguageTag("ru") to listOf("Включить звук на ТВ", "Авто «Не беспокоить» на время стрима", "AudioMmapOut"),
            Locale.forLanguageTag("es") to listOf("Enviar audio al TV", "Modo No molestar automático al transmitir", "AudioMmapOut"),
            Locale.SIMPLIFIED_CHINESE to listOf("开启电视音频投送", "推流期间自动开启勿扰模式", "AudioMmapOut")
        ).forEach { (loc, expectedSnippets) ->
            val cfg = android.content.res.Configuration(appContext.resources.configuration).apply { setLocale(loc) }
            val localizedCtx = appContext.createConfigurationContext(cfg)
            assertEquals(expectedSnippets[0], localizedCtx.getString(R.string.phone_action_start_stream))
            assertEquals(expectedSnippets[1], localizedCtx.getString(R.string.phone_switch_auto_dnd))
            assertTrue(localizedCtx.getString(R.string.phone_shizuku_mmap_hint).contains(expectedSnippets[2]))
        }
    }

    @Test
    fun shizukuMmapHintAndMediaProjectionVolumeLimitationRenderOnlyWhenTriggered() {
        var mmapHint by mutableStateOf(false)
        var bgKeys by mutableStateOf(false)
        var reacquiring by mutableStateOf(false)
        var reacquireClicks = 0
        composeRule.setContent {
            SenderHomeScreen(
                state = PhoneSenderUiState(
                    isStreaming = true,
                    captureModePreference = CaptureModePreference.SHIZUKU_SILENT,
                    shizukuMmapSilenceHint = mmapHint,
                    isReacquiringShizukuAudio = reacquiring,
                    bgVolumeKeysEnabled = bgKeys
                ),
                onStartStreaming = {},
                onReturnToPhone = {},
                onToggleMediaPlayback = {},
                onSkipNext = {},
                onSkipPrevious = {},
                onSelectTarget = {},
                onManualLanChanged = {},
                onCaptureModeChanged = {},
                onRequestShizukuPermission = {},
                onTransportPrefChanged = {},
                onLatencyProfileChanged = {},
                onBitrateChanged = {},
                onSelectEqPreset = {},
                onNightDrcChanged = {},
                onLoudnessChanged = {},
                onPauseOnCallChanged = {},
                onReacquireShizukuAudio = { reacquireClicks++ },
                onOpenPermissionsSheet = {},
                onOpenDiagnosticsSheet = {}
            )
        }

        composeRule.onNodeWithTag("shizuku_mmap_hint").assertDoesNotExist()
        composeRule.onNodeWithTag("shizuku_mmap_reacquire_btn").assertDoesNotExist()
        mmapHint = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("shizuku_mmap_hint").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("shizuku_mmap_reacquire_btn").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(1, reacquireClicks)

        reacquiring = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("shizuku_mmap_reacquire_btn").assertIsDisplayed()
    }

    @Test
    @Config(sdk = [34], qualifiers = "es-w412dp-h915dp-port")
    fun nowPlayingLiveBadgeUsesLocalizedStringInSpanish() {
        composeRule.setContent {
            SenderHomeScreen(
                state = PhoneSenderUiState(
                    isStreaming = true,
                    nowPlaying = NowPlayingPayload(
                        title = "Radio",
                        artist = "Station",
                        isPlaying = true,
                        durationMs = 0L,
                        positionMs = 15_000L
                    )
                ),
                onStartStreaming = {},
                onReturnToPhone = {},
                onToggleMediaPlayback = {},
                onSkipNext = {},
                onSkipPrevious = {},
                onSelectTarget = {},
                onManualLanChanged = {},
                onCaptureModeChanged = {},
                onRequestShizukuPermission = {},
                onTransportPrefChanged = {},
                onLatencyProfileChanged = {},
                onBitrateChanged = {},
                onSelectEqPreset = {},
                onNightDrcChanged = {},
                onLoudnessChanged = {},
                onPauseOnCallChanged = {},
                onOpenPermissionsSheet = {},
                onOpenDiagnosticsSheet = {}
            )
        }
        composeRule.onNodeWithText("EN VIVO").assertIsDisplayed()
    }

    @Test
    fun phoneExpandedLyricsUsesLazyColumnIsolatesNestedScrollAndSupportsDelayOffset() {
        var nowMs by mutableLongStateOf(5_200L) // Audio delay 300ms shifts speaker pos to 4_900ms!
        var offsetMs by mutableLongStateOf(0L)
        val outerScrollState = mutableStateOf<androidx.compose.foundation.ScrollState?>(null)
        val lines = (0..30).map { i -> LyricsLine((i + 1) * 5_000L, "Phone line $i") }
        val np = NowPlayingPayload(
            packageName = "com.skiy.lane",
            title = "Long Song",
            artist = "Band",
            isPlaying = true,
            positionMs = 5_200L,
            durationMs = 200_000L,
            updatedAtRealtimeMs = 5_200L
        )
        composeRule.setContent {
            SenderHomeScreen(
                state = PhoneSenderUiState(
                    isStreaming = true,
                    nowPlaying = np,
                    lyrics = LyricsPayload(
                        trackKey = com.ilya.tvstream.shared.lyrics.LrcParser.trackIdentityKey(np),
                        status = LyricsStatus.SYNCED,
                        source = "LRCLIB",
                        lines = lines
                    ),
                    lyricsOffsetMs = offsetMs,
                    diagnostics = PhoneDiagnosticsUi(
                        receiverBufferMs = 200,
                        audioTrackLatencyMs = 100,
                        rttMs = 0L
                    )
                ),
                onStartStreaming = {},
                onReturnToPhone = {},
                onToggleMediaPlayback = {},
                onSkipNext = {},
                onSkipPrevious = {},
                onSelectTarget = {},
                onManualLanChanged = {},
                onCaptureModeChanged = {},
                onRequestShizukuPermission = {},
                onTransportPrefChanged = {},
                onLatencyProfileChanged = {},
                onBitrateChanged = {},
                onSelectEqPreset = {},
                onNightDrcChanged = {},
                onLoudnessChanged = {},
                onPauseOnCallChanged = {},
                onAdjustLyricsOffsetMs = { offsetMs += it },
                onResetLyricsOffsetMs = { offsetMs = 0L },
                onOpenPermissionsSheet = {},
                onOpenDiagnosticsSheet = {},
                realtimeClockMs = { nowMs }
            )
        }

        // Scroll to and open expanded lyrics section
        composeRule.onNodeWithTag("phone_lyrics_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("phone_lyrics_list").assertIsDisplayed()

        // Audio delay (300ms) keeps line 0 inactive at 5_200ms (speaker at 4_900ms)
        composeRule.onNodeWithTag("phone_lyrics_row_0").performScrollTo().assertIsNotSelected()
        composeRule.onNodeWithTag("phone_lyrics_active_0", useUnmergedTree = true).assertDoesNotExist()
        // Advance clock / offset click -> line 0 becomes active
        composeRule.onNodeWithTag("phone_lyrics_offset_plus").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(500L, offsetMs)
        composeRule.onNodeWithTag("phone_lyrics_row_0").performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag("phone_lyrics_active_0", useUnmergedTree = true).assertExists()

        // Reset offset -> returns to 0
        composeRule.onNodeWithTag("phone_lyrics_offset_reset").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(0L, offsetMs)
    }

    @Test
    fun phoneExpandedLyricsIsolatesNestedScrollFromOuterColumn() {
        val lines = (0..40).map { i -> LyricsLine((i + 1) * 3_000L, "Nested line $i") }
        val np = NowPlayingPayload(
            packageName = "com.skiy.lane",
            title = "Scroll Song",
            artist = "Band",
            isPlaying = false,
            positionMs = 0L,
            durationMs = 200_000L
        )
        lateinit var outerScroll: androidx.compose.foundation.ScrollState

        composeRule.setContent {
            outerScroll = rememberScrollState()
            Column(
                modifier = Modifier
                    .width(360.dp)
                    .height(260.dp)
                    .verticalScroll(outerScroll)
            ) {
                com.ilya.tvstream.sender.ui.PhoneExpandedLyricsBody(
                    nowPlaying = np,
                    lyrics = LyricsPayload(
                        trackKey = com.ilya.tvstream.shared.lyrics.LrcParser.trackIdentityKey(np),
                        status = LyricsStatus.SYNCED,
                        source = "LRCLIB",
                        lines = lines
                    ),
                    lyricsAutoFetchEnabled = true,
                    onSeekTo = {},
                    realtimeClockMs = { 10_000L }
                )
                androidx.compose.foundation.layout.Spacer(modifier = Modifier.height(500.dp))
            }
        }

        composeRule.onNodeWithTag("phone_lyrics_list").assertIsDisplayed()
        composeRule.onNodeWithTag("phone_lyrics_list").performTouchInput { swipeUp() }
        composeRule.waitForIdle()
        assertEquals("Swiping inside expanded lyrics must not scroll outer container", 0, outerScroll.value)
    }

    @Test
    fun senderHomeScreenShowsLosslessBitrateOptionAndCodecBadge() {
        val selectedRates = mutableListOf<Int>()
        var transport by mutableStateOf("LAN TCP")
        var codecName by mutableStateOf("PCM 20ms")
        var activeRate by mutableStateOf(1536)

        composeRule.setContent {
            SenderHomeScreen(
                state = PhoneSenderUiState(
                    isStreaming = true,
                    latencyProfile = LatencyProfile.MUSIC,
                    bitrateKbps = 1536,
                    diagnostics = PhoneDiagnosticsUi(
                        transportName = transport,
                        codecName = codecName,
                        bitrateKbps = activeRate,
                        rttMs = 6L
                    )
                ),
                onStartStreaming = {},
                onReturnToPhone = {},
                onToggleMediaPlayback = {},
                onSkipNext = {},
                onSkipPrevious = {},
                onSelectTarget = {},
                onManualLanChanged = {},
                onCaptureModeChanged = {},
                onRequestShizukuPermission = {},
                onTransportPrefChanged = {},
                onLatencyProfileChanged = {},
                onBitrateChanged = { selectedRates += it },
                onSelectEqPreset = {},
                onNightDrcChanged = {},
                onLoudnessChanged = {},
                onPauseOnCallChanged = {},
                onOpenPermissionsSheet = {},
                onOpenDiagnosticsSheet = {}
            )
        }

        composeRule.onNodeWithText("PCM Lossless", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Lossless (PCM)").performScrollTo().performClick()
        assertEquals(listOf(1536), selectedRates)

        // When active link falls back to BT while pref stays 1536, show BT 256k hint
        transport = "BT RFCOMM"
        codecName = "Opus 20ms"
        activeRate = 256
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Opus 256k (BT)", substring = true).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun phoneExpandedLyricsClickToSeekResetsManualScrollPauseImmediately() {
        var nowClockMs = 1_000L
        val seekTargets = mutableListOf<Long>()
        val lines = (0..29).map { i -> LyricsLine((i + 1) * 5_000L, "Seek reset line $i") }
        var np by mutableStateOf(
            NowPlayingPayload(
                packageName = "com.skiy.lane",
                title = "Long Track",
                artist = "Band",
                isPlaying = true,
                positionMs = 6_000L,
                durationMs = 200_000L,
                supportsSeek = true,
                updatedAtRealtimeMs = 1_000L
            )
        )

        composeRule.setContent {
            Column(modifier = Modifier.width(360.dp).height(300.dp)) {
                com.ilya.tvstream.sender.ui.PhoneExpandedLyricsBody(
                    nowPlaying = np,
                    lyrics = LyricsPayload(
                        trackKey = com.ilya.tvstream.shared.lyrics.LrcParser.trackIdentityKey(np),
                        status = LyricsStatus.SYNCED,
                        source = "LRCLIB",
                        lines = lines
                    ),
                    lyricsAutoFetchEnabled = true,
                    onSeekTo = { seekTargets += it },
                    realtimeClockMs = { nowClockMs }
                )
            }
        }

        // Swipe up -> triggers 4.5s manual pause so line 0..N stay where scrolled
        composeRule.onNodeWithTag("phone_lyrics_list").performTouchInput { swipeUp() }
        composeRule.waitForIdle()

        // Tap a visible scrolled row (line 8) -> calls onSeekTo AND clears 4.5s manual pause immediately
        composeRule.onNodeWithTag("phone_lyrics_row_8").performScrollTo().performClick()
        assertEquals(listOf(45_000L), seekTargets)

        // Advance only 300ms (< 4.5s) and jump playback to line 26 -> must auto-scroll right away
        nowClockMs = 1_300L
        np = np.copy(positionMs = 136_000L, updatedAtRealtimeMs = 1_300L)
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("phone_lyrics_row_26").assertIsDisplayed()
    }

    @Test
    fun accessibilityVolumeStatusAndSettingsActionAppearInVolumeCardAndPermissionsDialog() {
        var cardA11yClicks = 0
        var dialogA11yClicks = 0
        var showDialog by mutableStateOf(false)

        composeRule.setContent {
            val state = PhoneSenderUiState(
                isStreaming = true,
                bgVolumeKeysEnabled = true,
                hasAccessibilityVolumeAccess = false
            )
            SenderHomeScreen(
                state = state,
                onStartStreaming = {},
                onReturnToPhone = {},
                onToggleMediaPlayback = {},
                onSkipNext = {},
                onSkipPrevious = {},
                onSelectTarget = {},
                onManualLanChanged = {},
                onCaptureModeChanged = {},
                onRequestShizukuPermission = {},
                onTransportPrefChanged = {},
                onLatencyProfileChanged = {},
                onBitrateChanged = {},
                onSelectEqPreset = {},
                onNightDrcChanged = {},
                onLoudnessChanged = {},
                onPauseOnCallChanged = {},
                onOpenAccessibilitySettings = { cardA11yClicks++ },
                onOpenPermissionsSheet = {},
                onOpenDiagnosticsSheet = {}
            )
            if (showDialog) {
                PermissionsOnboardingDialog(
                    state = state,
                    onRequestRuntimePermissions = {},
                    onOpenNotificationAccess = {},
                    onOpenAccessibilitySettings = { dialogA11yClicks++ },
                    onRequestBatteryExemption = {},
                    onOpenAppSettings = {},
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithTag("phone_volume_a11y_action").performScrollTo().performClick()
        assertEquals(1, cardA11yClicks)

        showDialog = true
        composeRule.waitForIdle()
        composeRule.onNodeWithText("• Спец. возможности: кнопки громкости поверх др. приложений").assertIsDisplayed()
        composeRule.onNodeWithText("или «Спец. возможности»", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("phone_perm_a11y_grant").performClick()
        assertEquals(1, dialogA11yClicks)
    }

    @Test
    fun lyricsErrorStateRendersRetryButtonAndInvokesCallback() {
        var retries = 0
        val np = NowPlayingPayload(
            packageName = "com.skiy.lane",
            title = "Offline Song",
            artist = "Band",
            mediaKind = MediaKind.MUSIC,
            isPlaying = true,
            durationMs = 180_000L
        )
        composeRule.setContent {
            SenderHomeScreen(
                state = PhoneSenderUiState(
                    isStreaming = true,
                    nowPlaying = np,
                    lyricsAutoFetchEnabled = true,
                    lyrics = LyricsPayload(
                        trackKey = com.ilya.tvstream.shared.lyrics.LrcParser.trackIdentityKey(np),
                        status = LyricsStatus.ERROR,
                        source = "LRCLIB"
                    )
                ),
                onStartStreaming = {},
                onReturnToPhone = {},
                onToggleMediaPlayback = {},
                onSkipNext = {},
                onSkipPrevious = {},
                onSelectTarget = {},
                onManualLanChanged = {},
                onCaptureModeChanged = {},
                onRequestShizukuPermission = {},
                onTransportPrefChanged = {},
                onLatencyProfileChanged = {},
                onBitrateChanged = {},
                onSelectEqPreset = {},
                onNightDrcChanged = {},
                onLoudnessChanged = {},
                onPauseOnCallChanged = {},
                onRetryLyricsLookup = { retries++ },
                onOpenPermissionsSheet = {},
                onOpenDiagnosticsSheet = {}
            )
        }

        composeRule.onNodeWithTag("phone_lyrics_toggle").performScrollTo().performClick()
        composeRule.onNodeWithTag("phone_lyrics_retry").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(1, retries)
    }

    @Test
    fun heroCodecBadgeDisplaysPcmLosslessForPcm10msAndPcm20ms() {
        var codecName by mutableStateOf("PCM 10ms")
        composeRule.setContent {
            SenderHomeScreen(
                state = PhoneSenderUiState(
                    isStreaming = true,
                    latencyProfile = LatencyProfile.VIDEO,
                    bitrateKbps = com.ilya.tvstream.shared.protocol.AudioQualityPolicy.LOSSLESS_PCM_BITRATE_KBPS,
                    diagnostics = PhoneDiagnosticsUi(
                        transportName = "LAN TCP",
                        codecName = codecName,
                        bitrateKbps = com.ilya.tvstream.shared.protocol.AudioQualityPolicy.LOSSLESS_PCM_BITRATE_KBPS
                    )
                ),
                onStartStreaming = {},
                onReturnToPhone = {},
                onToggleMediaPlayback = {},
                onSkipNext = {},
                onSkipPrevious = {},
                onSelectTarget = {},
                onManualLanChanged = {},
                onCaptureModeChanged = {},
                onRequestShizukuPermission = {},
                onTransportPrefChanged = {},
                onLatencyProfileChanged = {},
                onBitrateChanged = {},
                onSelectEqPreset = {},
                onNightDrcChanged = {},
                onLoudnessChanged = {},
                onPauseOnCallChanged = {},
                onOpenPermissionsSheet = {},
                onOpenDiagnosticsSheet = {}
            )
        }
        composeRule.onNodeWithText("PCM Lossless", substring = true).assertIsDisplayed()

        codecName = "PCM 20ms"
        composeRule.waitForIdle()
        composeRule.onNodeWithText("PCM Lossless", substring = true).assertIsDisplayed()
    }

    @Test
    fun senderHomeScreenVolumeReadoutAndTimestampsPreserveLocalTextStyleWithTnum() {
        fun layoutForText(nodeText: String): androidx.compose.ui.text.TextLayoutResult {
            val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            composeRule.onNodeWithText(nodeText, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { fn -> fn(results) }
            return results.single()
        }

        val customFamily = androidx.compose.ui.text.font.FontFamily.Monospace
        composeRule.setContent {
            androidx.compose.material3.MaterialTheme(
                typography = androidx.compose.material3.Typography(
                    bodyLarge = androidx.compose.ui.text.TextStyle(
                        fontFamily = customFamily,
                        fontSize = androidx.compose.ui.unit.TextUnit(17f, androidx.compose.ui.unit.TextUnitType.Sp)
                    )
                )
            ) {
                com.ilya.tvstream.sender.ui.SenderHomeScreen(
                    state = PhoneSenderUiState(
                        isStreaming = true,
                        volumePercent = 90,
                        nowPlaying = NowPlayingPayload(
                            title = "Time Track",
                            artist = "Artist",
                            isPlaying = false,
                            positionMs = 65_000L,
                            durationMs = 210_000L,
                            supportsSeek = true
                        )
                    ),
                    onStartStreaming = {},
                    onReturnToPhone = {},
                    onToggleMediaPlayback = {},
                    onSkipNext = {},
                    onSkipPrevious = {},
                    onSelectTarget = {},
                    onManualLanChanged = {},
                    onCaptureModeChanged = {},
                    onRequestShizukuPermission = {},
                    onTransportPrefChanged = {},
                    onLatencyProfileChanged = {},
                    onBitrateChanged = {},
                    onSelectEqPreset = {},
                    onNightDrcChanged = {},
                    onLoudnessChanged = {},
                    onPauseOnCallChanged = {},
                    onOpenPermissionsSheet = {},
                    onOpenDiagnosticsSheet = {}
                )
            }
        }

        val volLayout = layoutForText("90%")
        assertEquals("tnum", volLayout.layoutInput.style.fontFeatureSettings)
        assertEquals(customFamily, volLayout.layoutInput.style.fontFamily)
        assertEquals(17f, volLayout.layoutInput.style.fontSize.value, 0.1f)

        val posLayout = layoutForText("01:05")
        assertEquals("tnum", posLayout.layoutInput.style.fontFeatureSettings)
        assertEquals(customFamily, posLayout.layoutInput.style.fontFamily)

        val durLayout = layoutForText("03:30")
        assertEquals("tnum", durLayout.layoutInput.style.fontFeatureSettings)
        assertEquals(customFamily, durLayout.layoutInput.style.fontFamily)
    }

    @Test
    fun supportDialogOpensBoostyAndCopiesAllCryptoWalletAddresses() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val shadowApp = Shadows.shadowOf(app)
        while (shadowApp.nextStartedActivity != null) {
            // Drain any unrelated prior activity starts in this Robolectric test.
        }
        val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

        composeRule.setContent {
            SenderHomeScreen(
                state = PhoneSenderUiState(),
                onStartStreaming = {},
                onReturnToPhone = {},
                onToggleMediaPlayback = {},
                onSkipNext = {},
                onSkipPrevious = {},
                onSelectTarget = {},
                onManualLanChanged = {},
                onCaptureModeChanged = {},
                onRequestShizukuPermission = {},
                onTransportPrefChanged = {},
                onLatencyProfileChanged = {},
                onBitrateChanged = {},
                onSelectEqPreset = {},
                onNightDrcChanged = {},
                onLoudnessChanged = {},
                onPauseOnCallChanged = {},
                onOpenPermissionsSheet = {},
                onOpenDiagnosticsSheet = {}
            )
        }

        composeRule.onNodeWithTag("phone_support_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Поддержать проект").assertIsDisplayed()
        composeRule.onNodeWithText("Boosty и крипто-кошельки").assertIsDisplayed()

        composeRule.onNodeWithTag("phone_support_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("phone_support_dialog").assertIsDisplayed()
        composeRule.onNodeWithText(
            "Все функции WaveBridge бесплатны. Поддержка добровольна и не даёт платных привилегий."
        ).assertIsDisplayed()

        // Test copying each crypto wallet address
        composeRule.onNodeWithTag("phone_support_copy_ton").performClick()
        assertEquals(
            "UQAyh3wO7iAn1MkhcXERYfufDBTmdss7FQ5csYd5eaLbsLo8",
            clipboard.primaryClip?.getItemAt(0)?.text?.toString()
        )
        assertEquals("Адрес скопирован", ShadowToast.getTextOfLatestToast())

        composeRule.onNodeWithTag("phone_support_copy_trc20").performClick()
        assertEquals(
            "TDdLtWSE21d9GDFJxrbos5vo1cLZdHSZYi",
            clipboard.primaryClip?.getItemAt(0)?.text?.toString()
        )

        composeRule.onNodeWithTag("phone_support_copy_evm").performClick()
        assertEquals(
            "0xFe6107503800e2CdCa2f3f4353AF7B326E415A70",
            clipboard.primaryClip?.getItemAt(0)?.text?.toString()
        )

        // Test Boosty link button
        composeRule.onNodeWithTag("phone_support_boosty").performClick()
        val startedIntent = shadowApp.nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, startedIntent?.action)
        assertEquals(Uri.parse("https://boosty.to/naomizchill/donate"), startedIntent?.data)
    }

    @Test
    fun supportDialogHandlesMissingBrowserWithoutCrashing() {
        composeRule.setContent {
            val baseContext = LocalContext.current
            val failingContext = object : ContextWrapper(baseContext) {
                override fun startActivity(intent: Intent) {
                    throw ActivityNotFoundException("No browser installed")
                }
            }
            CompositionLocalProvider(LocalContext provides failingContext) {
                SenderHomeScreen(
                    state = PhoneSenderUiState(),
                    onStartStreaming = {},
                    onReturnToPhone = {},
                    onToggleMediaPlayback = {},
                    onSkipNext = {},
                    onSkipPrevious = {},
                    onSelectTarget = {},
                    onManualLanChanged = {},
                    onCaptureModeChanged = {},
                    onRequestShizukuPermission = {},
                    onTransportPrefChanged = {},
                    onLatencyProfileChanged = {},
                    onBitrateChanged = {},
                    onSelectEqPreset = {},
                    onNightDrcChanged = {},
                    onLoudnessChanged = {},
                    onPauseOnCallChanged = {},
                    onOpenPermissionsSheet = {},
                    onOpenDiagnosticsSheet = {}
                )
            }
        }

        composeRule.onNodeWithTag("phone_support_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("phone_support_boosty").performClick()
        assertEquals("Нет браузера для открытия ссылки", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun customEqShowsFiveBandSlidersAndResetAction() {
        var selectCustomCalls = 0
        var resetCalls = 0
        val changedBands = mutableListOf<Pair<Int, Float>>()
        var customEnabled by mutableStateOf(false)

        composeRule.setContent {
            SenderHomeScreen(
                state = PhoneSenderUiState(
                    eqPreset = EqPreset.ORIGINAL,
                    customEqEnabled = customEnabled,
                    customEqBandsDb = listOf(4.0f, -2.5f, 0.0f, 3.0f, 6.5f)
                ),
                onStartStreaming = {},
                onReturnToPhone = {},
                onToggleMediaPlayback = {},
                onSkipNext = {},
                onSkipPrevious = {},
                onSelectTarget = {},
                onManualLanChanged = {},
                onCaptureModeChanged = {},
                onRequestShizukuPermission = {},
                onTransportPrefChanged = {},
                onLatencyProfileChanged = {},
                onBitrateChanged = {},
                onSelectEqPreset = {},
                onNightDrcChanged = {},
                onLoudnessChanged = {},
                onPauseOnCallChanged = {},
                onOpenPermissionsSheet = {},
                onOpenDiagnosticsSheet = {},
                onSelectCustomEq = {
                    selectCustomCalls++
                    customEnabled = true
                },
                onCustomEqBandChanged = { idx, gain -> changedBands += idx to gain },
                onResetCustomEq = { resetCalls++ }
            )
        }

        composeRule.onNodeWithTag("phone_eq_custom").performScrollTo().assertIsNotSelected().performClick()
        composeRule.waitForIdle()
        assertEquals(1, selectCustomCalls)

        composeRule.onNodeWithTag("phone_eq_custom").assertIsSelected()
        composeRule.onNodeWithText("Оригинал").assertIsNotSelected()
        composeRule.onNodeWithTag("phone_eq_custom_panel").performScrollTo().assertIsDisplayed()
        CustomEqSpec.BAND_FREQUENCIES_HZ.forEachIndexed { idx, freq ->
            composeRule.onNodeWithText("$freq Гц").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("phone_eq_band_slider_$idx").performScrollTo().assertIsDisplayed()
        }

        composeRule.onNodeWithTag("phone_eq_band_slider_0")
            .performSemanticsAction(SemanticsActions.SetProgress) { fn -> fn(7.3f) }
        composeRule.waitForIdle()
        assertTrue(changedBands.any { it.first == 0 && it.second == 7.5f })

        composeRule.onNodeWithTag("phone_eq_custom_reset").performScrollTo().performClick()
        assertEquals(1, resetCalls)
    }

    @Test
    fun videoSyncOffsetAndTvSleepOledControlsWorkWhenStreaming() {
        var offsetUpdated = 999
        val sleepSelections = mutableListOf<Int>()
        var oledToggled = 0
        var latencyProfile by mutableStateOf(LatencyProfile.MUSIC)

        composeRule.setContent {
            SenderHomeScreen(
                state = PhoneSenderUiState(
                    isStreaming = true,
                    latencyProfile = latencyProfile,
                    videoSyncOffsetMs = 45,
                    tvAmbientClockActive = false,
                    tvSleepTimerMinutes = 30,
                    tvSleepRemainingSec = 1750,
                    diagnostics = PhoneDiagnosticsUi(transportName = "LAN TCP", receiverBufferMs = 85)
                ),
                onStartStreaming = {},
                onReturnToPhone = {},
                onToggleMediaPlayback = {},
                onSkipNext = {},
                onSkipPrevious = {},
                onSelectTarget = {},
                onManualLanChanged = {},
                onCaptureModeChanged = {},
                onRequestShizukuPermission = {},
                onTransportPrefChanged = {},
                onLatencyProfileChanged = {},
                onBitrateChanged = {},
                onSelectEqPreset = {},
                onNightDrcChanged = {},
                onLoudnessChanged = {},
                onPauseOnCallChanged = {},
                onOpenPermissionsSheet = {},
                onOpenDiagnosticsSheet = {},
                onVideoSyncOffsetChanged = { offsetUpdated = it },
                onSetTvSleepTimer = { sleepSelections += it },
                onToggleTvAmbientClock = { oledToggled++ }
            )
        }

        composeRule.onNodeWithTag("phone_video_sync_slider").assertDoesNotExist()
        composeRule.onNodeWithTag("phone_tv_controls_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Сон ТВ: 29:10").assertIsDisplayed()
        composeRule.onNodeWithTag("phone_tv_oled_chip").performClick()
        composeRule.onNodeWithTag("phone_tv_sleep_15").performClick()
        assertEquals(1, oledToggled)
        assertEquals(listOf(15), sleepSelections)

        latencyProfile = LatencyProfile.VIDEO
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("phone_video_sync_slider").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Целевой буфер: 85 мс").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("phone_video_sync_reset").performClick()
        assertEquals(0, offsetUpdated)
    }

    @Test
    fun lyricsCandidatePickerListsAndSelectsAlternativeLrclibMatch() {
        val searchQueries = mutableListOf<String?>()
        val chosenCandidates = mutableListOf<Pair<String, LrclibSearchCandidate>>()
        val np = NowPlayingPayload(
            packageName = "com.music",
            title = "Test Track",
            artist = "Test Artist",
            mediaKind = MediaKind.MUSIC,
            isPlaying = true,
            durationMs = 200_000L
        )
        val candidates = listOf(
            LrclibSearchCandidate(
                id = 10L,
                trackName = "Test Track (Live)",
                artistName = "Test Artist",
                albumName = "Concert",
                durationSec = 210L,
                syncedLyrics = "[00:05.00] Live line",
                plainLyrics = "Live line"
            ),
            LrclibSearchCandidate(
                id = 11L,
                trackName = "Test Track (Acoustic)",
                artistName = "Test Artist",
                albumName = null,
                durationSec = 195L,
                syncedLyrics = null,
                plainLyrics = "Acoustic text"
            )
        )

        composeRule.setContent {
            SenderHomeScreen(
                state = PhoneSenderUiState(
                    isStreaming = true,
                    nowPlaying = np,
                    lyrics = LyricsPayload(
                        trackKey = "Test Artist|Test Track",
                        status = LyricsStatus.PLAIN,
                        plainText = "Original"
                    )
                ),
                onStartStreaming = {},
                onReturnToPhone = {},
                onToggleMediaPlayback = {},
                onSkipNext = {},
                onSkipPrevious = {},
                onSelectTarget = {},
                onManualLanChanged = {},
                onCaptureModeChanged = {},
                onRequestShizukuPermission = {},
                onTransportPrefChanged = {},
                onLatencyProfileChanged = {},
                onBitrateChanged = {},
                onSelectEqPreset = {},
                onNightDrcChanged = {},
                onLoudnessChanged = {},
                onPauseOnCallChanged = {},
                onOpenPermissionsSheet = {},
                onOpenDiagnosticsSheet = {},
                onSearchLyricsCandidates = { query ->
                    searchQueries += query
                    LrclibSearchResult.Candidates(candidates)
                },
                onSelectLyricsCandidate = { key, cand ->
                    chosenCandidates += key to cand
                }
            )
        }

        composeRule.onNodeWithTag("phone_lyrics_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
        try {
            fun pumpDialogFrames() {
                repeat(8) {
                    composeRule.mainClock.advanceTimeBy(16L)
                    org.robolectric.shadows.ShadowLooper.idleMainLooper()
                }
            }
            composeRule.onNodeWithTag("phone_lyrics_pick_other").performClick()
            pumpDialogFrames()

            composeRule.onNodeWithTag("phone_lyrics_picker_dialog").assertIsDisplayed()
            composeRule.onNodeWithText("Test Track (Live)").assertIsDisplayed()
            composeRule.onNodeWithText("[LRC]").assertIsDisplayed()
            composeRule.onNodeWithText("[Текст]").assertIsDisplayed()

            composeRule.onNodeWithTag("phone_lyrics_picker_query")
                .performTextReplacement("Custom Search Query")
            pumpDialogFrames()
            composeRule.onNodeWithTag("phone_lyrics_picker_search").performClick()
            pumpDialogFrames()
            assertTrue(searchQueries.contains("Custom Search Query"))

            composeRule.onNodeWithText("Test Track (Live)").performClick()
            pumpDialogFrames()
            assertEquals(1, chosenCandidates.size)
            assertEquals(10L, chosenCandidates.single().second.id)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun phoneOtaBannerAndDialogAndResetPairingConfirmationWorkCorrectly() {
        var checkCalls = 0
        var downloadCalls = 0
        var dismissBannerCalls = 0
        var resetPairingCalls = 0
        val betaStates = mutableListOf<Boolean>()
        val release = OtaReleaseInfo(
            tagName = "v1.2.0",
            versionName = "1.2.0",
            isPreRelease = false,
            notes = "Better EQ headroom",
            assetName = "phone-sender-release.apk",
            apkUrl = "https://github.com/NaomizChill/WaveBridge/releases/download/v1.2.0/phone-sender-release.apk",
            apkSizeBytes = 5_242_880L,
            htmlUrl = "https://github.com/NaomizChill/WaveBridge/releases/tag/v1.2.0",
            publishedAt = "2026-12-12T00:00:00Z"
        )

        composeRule.setContent {
            SenderHomeScreen(
                state = PhoneSenderUiState(),
                onStartStreaming = {},
                onReturnToPhone = {},
                onToggleMediaPlayback = {},
                onSkipNext = {},
                onSkipPrevious = {},
                onSelectTarget = {},
                onManualLanChanged = {},
                onCaptureModeChanged = {},
                onRequestShizukuPermission = {},
                onTransportPrefChanged = {},
                onLatencyProfileChanged = {},
                onBitrateChanged = {},
                onSelectEqPreset = {},
                onNightDrcChanged = {},
                onLoudnessChanged = {},
                onPauseOnCallChanged = {},
                onOpenPermissionsSheet = {},
                onOpenDiagnosticsSheet = {},
                onResetTvPairing = { resetPairingCalls++ },
                otaState = PhoneOtaUiState(
                    currentVersionName = "1.1.0",
                    availableRelease = release,
                    installViaShizukuAvailable = true
                ),
                onCheckUpdates = { checkCalls++ },
                onDownloadAndInstallUpdate = { downloadCalls++ },
                onToggleOtaBeta = { betaStates += it },
                onDismissOtaBanner = { dismissBannerCalls++ }
            )
        }

        // Unobtrusive OTA banner shown near top (alongside Settings row subtitle)
        composeRule.onNodeWithTag("phone_ota_banner").assertIsDisplayed()
        composeRule.onAllNodesWithText("Доступно обновление v1.2.0").let { nodes ->
            assertEquals(2, nodes.fetchSemanticsNodes().size)
            nodes[0].assertIsDisplayed()
        }
        composeRule.onNodeWithTag("phone_ota_banner_dismiss").performClick()
        assertEquals(1, dismissBannerCalls)

        // Open OTA dialog from Settings row
        composeRule.onNodeWithTag("phone_ota_row").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("phone_ota_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("Доступна тихая установка через Shizuku").assertIsDisplayed()
        composeRule.onNodeWithText("Проверить обновления").assertIsDisplayed()
        composeRule.onNodeWithText("Открыть GitHub Releases").assertIsDisplayed()
        val checkBounds = composeRule.onNodeWithTag("phone_ota_check_btn").fetchSemanticsNode().boundsInRoot
        val githubBounds = composeRule.onNodeWithText("Открыть GitHub Releases").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expected check updates button to have uncrushed width, was ${checkBounds.width}",
            checkBounds.width >= 200f
        )
        assertTrue(
            "Expected GitHub Releases button below check updates button (checkBottom=${checkBounds.bottom}, githubTop=${githubBounds.top})",
            githubBounds.top >= checkBounds.bottom - 1f
        )
        composeRule.onNodeWithTag("phone_ota_beta_switch").performClick()
        assertEquals(listOf(true), betaStates)
        composeRule.onNodeWithTag("phone_ota_check_btn").performClick()
        composeRule.onNodeWithTag("phone_ota_install_btn").performClick()
        assertEquals(1, checkCalls)
        assertEquals(1, downloadCalls)
        composeRule.onNodeWithText("Закрыть").performClick()
        composeRule.waitForIdle()

        // Reset TV pairing requires confirmation
        composeRule.onNodeWithTag("phone_reset_pairing_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("phone_reset_pairing_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("phone_reset_pairing_confirm").performClick()
        assertEquals(1, resetPairingCalls)
    }

    @Test
    @Config(qualifiers = "ru-w840dp-h600dp-land")
    fun adaptiveWideLayoutDisplaysTwoColumnsSideBySideAndRestoresDialogState() {
        val restorationTester = StateRestorationTester(composeRule)
        restorationTester.setContent {
            SenderHomeScreen(
                state = PhoneSenderUiState(customEqEnabled = false),
                onStartStreaming = {},
                onReturnToPhone = {},
                onToggleMediaPlayback = {},
                onSkipNext = {},
                onSkipPrevious = {},
                onSelectTarget = {},
                onManualLanChanged = {},
                onCaptureModeChanged = {},
                onRequestShizukuPermission = {},
                onTransportPrefChanged = {},
                onLatencyProfileChanged = {},
                onBitrateChanged = {},
                onSelectEqPreset = {},
                onNightDrcChanged = {},
                onLoudnessChanged = {},
                onPauseOnCallChanged = {},
                onOpenPermissionsSheet = {},
                onOpenDiagnosticsSheet = {}
            )
        }

        val leftBounds = composeRule.onNodeWithTag("phone_wide_left_pane").fetchSemanticsNode().boundsInRoot
        val rightBounds = composeRule.onNodeWithTag("phone_wide_right_pane").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expected wide two-column layout: right.left=${rightBounds.left} >= left.right=${leftBounds.right}",
            rightBounds.left >= leftBounds.right - 2f
        )

        // Open support dialog, recreate state, and verify dialog remains restored via rememberSaveable
        composeRule.onNodeWithTag("phone_support_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("phone_support_dialog").assertIsDisplayed()
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("phone_support_dialog").assertIsDisplayed()
    }

    @Test
    fun allThirteenLocalesResolvePhoneSenderStrings() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val localeTags = listOf(
            "en", "ru", "es", "zh-CN", "de", "ja", "fr", "ko", "zh-TW", "it", "pt", "pt-BR", "pl"
        )
        val startLabels = mutableMapOf<String, String>()
        val settingsLabels = mutableMapOf<String, String>()
        localeTags.forEach { tag ->
            val cfg = android.content.res.Configuration(baseContext.resources.configuration).apply {
                setLocale(Locale.forLanguageTag(tag))
            }
            val localized = baseContext.createConfigurationContext(cfg)
            val start = localized.getString(R.string.phone_action_start_stream)
            val settings = localized.getString(R.string.phone_action_open_settings)
            assertTrue("Expected non-blank start label for $tag", start.isNotBlank())
            assertTrue("Expected non-blank settings label for $tag", settings.isNotBlank())
            startLabels[tag] = start
            settingsLabels[tag] = settings
        }

        assertEquals(13, startLabels.size)
        assertTrue(startLabels.values.distinct().size >= 11)
        assertEquals("Definições", settingsLabels["pt"])
        assertEquals("Configurações", settingsLabels["pt-BR"])
        assertEquals(startLabels["en"], baseContext.createConfigurationContext(
            android.content.res.Configuration(baseContext.resources.configuration).apply {
                setLocale(Locale.forLanguageTag("ar"))
            }
        ).getString(R.string.phone_action_start_stream))
    }

    @Test
    @Config(qualifiers = "de-w412dp-h915dp-port")
    fun germanLongStringsFitInSenderHomeAndDialogs() {
        assertLongLocaleSenderLayoutFitsCleanly()
    }

    @Test
    @Config(qualifiers = "fr-w412dp-h915dp-port")
    fun frenchLongStringsFitInSenderHomeAndDialogs() {
        assertLongLocaleSenderLayoutFitsCleanly()
    }

    @Test
    @Config(qualifiers = "pt-rBR-w412dp-h915dp-port")
    fun brazilianPortugueseLongStringsFitInSenderHomeAndDialogs() {
        assertLongLocaleSenderLayoutFitsCleanly()
    }

    @Test
    @Config(qualifiers = "pl-w412dp-h915dp-port")
    fun polishLongStringsFitInSenderHomeAndDialogs() {
        assertLongLocaleSenderLayoutFitsCleanly()
    }

    private fun assertLongLocaleSenderLayoutFitsCleanly() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        var streaming by mutableStateOf(false)
        composeRule.setContent {
            SenderHomeScreen(
                state = PhoneSenderUiState(
                    isStreaming = streaming,
                    statusBanner = ctx.getString(R.string.phone_subtitle_ready),
                    targets = listOf(PairedTvTarget("Living Room OLED TV", "AA:BB:CC:11:22:33", "192.168.1.25")),
                    selectedTargetIndex = 0,
                    latencyProfile = LatencyProfile.VIDEO,
                    videoSyncOffsetMs = 35,
                    customEqEnabled = true,
                    customEqBandsDb = listOf(6.0f, 3.0f, 0.0f, -2.0f, 4.5f),
                    tvSleepTimerMinutes = 30,
                    tvSleepRemainingSec = 1750,
                    hasRecordAudio = true,
                    hasBluetoothConnect = true,
                    hasPostNotifications = true,
                    diagnostics = PhoneDiagnosticsUi(transportName = "LAN TCP", receiverBufferMs = 75)
                ),
                otaState = PhoneOtaUiState(
                    currentVersionName = "1.1.0",
                    availableRelease = OtaReleaseInfo(
                        tagName = "v1.2.0",
                        versionName = "1.2.0",
                        isPreRelease = false,
                        notes = "Release notes",
                        assetName = "phone-sender-release.apk",
                        apkUrl = "https://github.com/NaomizChill/WaveBridge/releases/download/v1.2.0/phone-sender-release.apk",
                        apkSizeBytes = 12_000_000L,
                        htmlUrl = "https://github.com/NaomizChill/WaveBridge/releases/tag/v1.2.0",
                        publishedAt = "2026-12-12T00:00:00Z"
                    )
                ),
                onStartStreaming = {},
                onReturnToPhone = {},
                onToggleMediaPlayback = {},
                onSkipNext = {},
                onSkipPrevious = {},
                onSelectTarget = {},
                onManualLanChanged = {},
                onCaptureModeChanged = {},
                onRequestShizukuPermission = {},
                onTransportPrefChanged = {},
                onLatencyProfileChanged = {},
                onBitrateChanged = {},
                onSelectEqPreset = {},
                onSelectCustomEq = {},
                onCustomEqBandChanged = { _, _ -> },
                onResetCustomEq = {},
                onVideoSyncOffsetChanged = {},
                onSetTvSleepTimer = {},
                onToggleTvAmbientClock = {},
                onResetTvPairing = {},
                onNightDrcChanged = {},
                onLoudnessChanged = {},
                onPauseOnCallChanged = {},
                onOpenPermissionsSheet = {},
                onOpenDiagnosticsSheet = {},
                onCheckUpdates = {},
                onDownloadAndInstallUpdate = {},
                onCancelUpdateDownload = {},
                onDismissOtaBanner = {},
                onToggleOtaAutoCheck = {},
                onToggleOtaBeta = {},
                onOpenOtaUnknownSources = {},
                onOpenOtaReleases = {}
            )
        }

        val rootBounds = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        composeRule.onNodeWithTag("phone_ota_banner").assertIsDisplayed()
        val startButton = composeRule.onNodeWithText(ctx.getString(R.string.phone_action_start_stream)).performScrollTo()
        startButton.assertIsDisplayed()
        val startBounds = startButton.fetchSemanticsNode().boundsInRoot
        assertTrue(startBounds.width > 0f && startBounds.height > 0f && startBounds.right <= rootBounds.right + 1f)

        val customEqChip = composeRule.onNodeWithTag("phone_eq_custom").performScrollTo()
        customEqChip.assertIsDisplayed()
        val eqChipBounds = customEqChip.fetchSemanticsNode().boundsInRoot
        assertTrue(eqChipBounds.width > 0f && eqChipBounds.height > 0f)
        assertTrue(eqChipBounds.right <= rootBounds.right + 1f)

        composeRule.onNodeWithTag("phone_eq_custom_panel").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("phone_eq_custom_reset").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("phone_video_sync_slider").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("phone_reset_pairing_button").performScrollTo().assertIsDisplayed()

        streaming = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("phone_tv_controls_card").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("phone_support_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("phone_support_dialog").assertIsDisplayed()
    }

    @Test
    fun permissionsDialogShowsShizukuBatchGrantButtonAndHonestReport() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        var grantCalls = 0
        composeRule.setContent {
            PermissionsOnboardingDialog(
                state = PhoneSenderUiState(
                    shizukuRunning = true,
                    shizukuPermissionGranted = true,
                    hasRecordAudio = false,
                    hasBluetoothConnect = true,
                    shizukuPermReport = ShizukuPermissionGrantReport(
                        authorized = true,
                        recordAudioGranted = true,
                        bluetoothConnectGranted = true,
                        postNotificationsGranted = true,
                        restrictedSettingsAllowed = true,
                        notificationListenerAllowed = true,
                        batteryOptimizationIgnored = true,
                        accessibilityEnabled = false,
                        accessibilityBlockedByFirmware = true
                    )
                ),
                onRequestRuntimePermissions = {},
                onOpenNotificationAccess = {},
                onRequestBatteryExemption = {},
                onOpenAppSettings = {},
                onGrantAllViaShizuku = { grantCalls++ },
                onDismiss = {}
            )
        }

        composeRule.onNodeWithTag("phone_perm_shizuku_grant_all")
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, grantCalls)
        composeRule.onNodeWithTag("shizuku_grant_report_card").assertIsDisplayed()
        composeRule.onNodeWithText(ctx.getString(R.string.phone_shizuku_result_partial), substring = true)
            .assertIsDisplayed()
        composeRule.onNodeWithText(ctx.getString(R.string.phone_shizuku_result_a11y_manual), substring = true)
            .assertIsDisplayed()
    }

    @Test
    fun audioAppFilterDialogFiltersPrioritizesPlayingAndAppliesModeSelection() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        var appliedMode: AudioAppFilterMode? = null
        var appliedPackages: Set<String> = emptySet()

        composeRule.setContent {
            AudioAppFilterDialog(
                initialMode = AudioAppFilterMode.ALL_MEDIA,
                initialSelectedPackages = emptySet(),
                onLoadApps = {
                    listOf(
                        SelectableAudioApp(
                            packageName = "ru.yandex.music",
                            label = "Yandex Music",
                            uid = 10205,
                            isActiveMediaSession = true,
                            isCurrentlyPlaying = true
                        ),
                        SelectableAudioApp(
                            packageName = "org.telegram.messenger",
                            label = "Telegram",
                            uid = 10310
                        )
                    )
                },
                onApply = { m, p ->
                    appliedMode = m
                    appliedPackages = p
                },
                onDismiss = {},
                ioDispatcher = kotlinx.coroutines.Dispatchers.Main.immediate
            )
        }

        composeRule.onNodeWithTag("audio_app_filter_dialog").assertIsDisplayed()
        composeRule.onNodeWithText(ctx.getString(R.string.phone_app_filter_all_hint)).assertIsDisplayed()

        composeRule.mainClock.autoAdvance = false
        try {
            fun pumpDialogFrames() {
                repeat(16) {
                    composeRule.mainClock.advanceTimeBy(16L)
                    org.robolectric.shadows.ShadowLooper.idleMainLooper()
                }
            }

            // Switch to INCLUDE_SELECTED
            composeRule.onNodeWithTag("app_filter_mode_include").performClick()
            pumpDialogFrames()
            composeRule.onNodeWithText(ctx.getString(R.string.phone_app_filter_badge_playing)).assertIsDisplayed()

            // Select app, verify search filters cleanly, and apply
            composeRule.onNodeWithTag("app_filter_item_ru.yandex.music").performClick()
            pumpDialogFrames()
            composeRule.onNodeWithTag("app_filter_search_input").performTextReplacement("Tele")
            pumpDialogFrames()
            composeRule.onNodeWithTag("app_filter_item_org.telegram.messenger").assertIsDisplayed()

            composeRule.onNodeWithTag("app_filter_apply_btn").performClick()
            pumpDialogFrames()
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
        assertEquals(AudioAppFilterMode.INCLUDE_SELECTED, appliedMode)
        assertEquals(setOf("ru.yandex.music"), appliedPackages)
    }

    @Test
    fun allThirteenLocalesResolveNewShizukuAndAppFilterStrings() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val langs = listOf("en", "ru", "es", "zh-CN", "de", "ja", "fr", "ko", "zh-TW", "it", "pt-PT", "pt-BR", "pl")
        for (lang in langs) {
            val cfg = android.content.res.Configuration(ctx.resources.configuration).apply {
                setLocale(java.util.Locale.forLanguageTag(lang))
            }
            val localized = ctx.createConfigurationContext(cfg)
            assertTrue(
                "Missing phone_shizuku_grant_all in $lang",
                localized.getString(R.string.phone_shizuku_grant_all).isNotBlank()
            )
            assertTrue(
                "Missing phone_app_filter_title in $lang",
                localized.getString(R.string.phone_app_filter_title).isNotBlank()
            )
        }
    }

    @Test
    fun senderHomeScreenShowsShizukuBatchButtonAndAppFilterRow() {
        var grantAllCalls = 0
        var openedPickerLoaded = 0
        composeRule.setContent {
            SenderHomeScreen(
                state = PhoneSenderUiState(
                    shizukuRunning = true,
                    shizukuPermissionGranted = true,
                    hasRecordAudio = false,
                    hasBluetoothConnect = true,
                    audioAppFilterMode = AudioAppFilterMode.EXCLUDE_SELECTED,
                    audioAppFilterPackages = setOf("org.telegram.messenger")
                ),
                onStartStreaming = {},
                onReturnToPhone = {},
                onToggleMediaPlayback = {},
                onSkipNext = {},
                onSkipPrevious = {},
                onSelectTarget = {},
                onManualLanChanged = {},
                onCaptureModeChanged = {},
                onRequestShizukuPermission = {},
                onTransportPrefChanged = {},
                onLatencyProfileChanged = {},
                onBitrateChanged = {},
                onSelectEqPreset = {},
                onNightDrcChanged = {},
                onLoudnessChanged = {},
                onPauseOnCallChanged = {},
                onOpenPermissionsSheet = {},
                onOpenDiagnosticsSheet = {},
                onGrantAllViaShizuku = { grantAllCalls++ },
                onLoadSelectableAudioApps = {
                    openedPickerLoaded++
                    emptyList()
                }
            )
        }

        composeRule.onNodeWithTag("phone_home_shizuku_grant_all")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, grantAllCalls)

        composeRule.onNodeWithTag("phone_app_filter_row")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("audio_app_filter_dialog").assertIsDisplayed()
        assertTrue(openedPickerLoaded >= 1)
    }

    @Test
    fun senderHomeScreenExposesMonoAutoLevelerAndStereoBalanceControls() {
        var monoState by mutableStateOf(false)
        var autoLevelState by mutableStateOf(false)
        var balanceState by mutableStateOf(-0.5f)
        val balanceUpdates = mutableListOf<Pair<Float, Boolean>>()

        composeRule.setContent {
            SenderHomeScreen(
                state = PhoneSenderUiState(
                    monoEnabled = monoState,
                    balance = balanceState,
                    autoLevelerEnabled = autoLevelState
                ),
                onStartStreaming = {},
                onReturnToPhone = {},
                onToggleMediaPlayback = {},
                onSkipNext = {},
                onSkipPrevious = {},
                onSelectTarget = {},
                onManualLanChanged = {},
                onCaptureModeChanged = {},
                onRequestShizukuPermission = {},
                onTransportPrefChanged = {},
                onLatencyProfileChanged = {},
                onBitrateChanged = {},
                onSelectEqPreset = {},
                onNightDrcChanged = {},
                onLoudnessChanged = {},
                onPauseOnCallChanged = {},
                onOpenPermissionsSheet = {},
                onOpenDiagnosticsSheet = {},
                onMonoChanged = { monoState = it },
                onBalanceChanged = { b, imm ->
                    balanceUpdates += b to imm
                    balanceState = b
                },
                onAutoLevelerChanged = { autoLevelState = it }
            )
        }

        composeRule.onNodeWithTag("phone_switch_mono").performScrollTo().performClick()
        composeRule.onNodeWithTag("phone_switch_auto_leveler").performScrollTo().performClick()
        composeRule.onNodeWithTag("phone_balance_reset").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertTrue(monoState)
        assertTrue(autoLevelState)
        assertEquals(0f, balanceState, 0.001f)
        assertEquals(0f to true, balanceUpdates.last())
    }

    @Test
    fun senderUiFormatsLanTcpAsWifiLanInHeroBadgeAndDiagnostics() {
        val state = PhoneSenderUiState(
            isStreaming = true,
            diagnostics = PhoneDiagnosticsUi(
                transportName = "LAN TCP",
                codecName = "PCM 20ms",
                bitrateKbps = 1536,
                rttMs = 8L
            )
        )
        var showDiag by mutableStateOf(false)
        composeRule.setContent {
            SenderHomeScreen(
                state = state,
                onStartStreaming = {},
                onReturnToPhone = {},
                onToggleMediaPlayback = {},
                onSkipNext = {},
                onSkipPrevious = {},
                onSelectTarget = {},
                onManualLanChanged = {},
                onCaptureModeChanged = {},
                onRequestShizukuPermission = {},
                onTransportPrefChanged = {},
                onLatencyProfileChanged = {},
                onBitrateChanged = {},
                onSelectEqPreset = {},
                onNightDrcChanged = {},
                onLoudnessChanged = {},
                onPauseOnCallChanged = {},
                onOpenPermissionsSheet = {},
                onOpenDiagnosticsSheet = { showDiag = true }
            )
            if (showDiag) {
                DiagnosticsDialog(state = state, onDismiss = { showDiag = false })
            }
        }

        composeRule.onNodeWithText("В эфире • Wi-Fi / LAN").assertIsDisplayed()
        composeRule.onNodeWithText("LAN TCP", substring = true).assertDoesNotExist()
        showDiag = true
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("Wi-Fi / LAN").assertCountEquals(2)
    }

    @Test
    fun senderHomeScreenExposesScanQrAndPinShortcutButtons() {
        var scanClicked = 0
        val pinnedTargets = mutableListOf<PairedTvTarget>()

        composeRule.setContent {
            SenderHomeScreen(
                state = PhoneSenderUiState(
                    targets = listOf(PairedTvTarget("RT-G2 Next", "AA:BB:CC:11:22:33", "192.168.1.9")),
                    selectedTargetIndex = 0
                ),
                onStartStreaming = {},
                onReturnToPhone = {},
                onToggleMediaPlayback = {},
                onSkipNext = {},
                onSkipPrevious = {},
                onSelectTarget = {},
                onManualLanChanged = {},
                onCaptureModeChanged = {},
                onRequestShizukuPermission = {},
                onTransportPrefChanged = {},
                onLatencyProfileChanged = {},
                onBitrateChanged = {},
                onSelectEqPreset = {},
                onNightDrcChanged = {},
                onLoudnessChanged = {},
                onPauseOnCallChanged = {},
                onOpenPermissionsSheet = {},
                onOpenDiagnosticsSheet = {},
                onOpenQrScanner = { scanClicked++ },
                onPinTvShortcut = { pinnedTargets += it }
            )
        }

        composeRule.onNodeWithTag("phone_scan_qr_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("phone_pin_shortcut_button").performScrollTo().performClick()

        assertEquals(1, scanClicked)
        assertEquals(1, pinnedTargets.size)
        assertEquals("RT-G2 Next", pinnedTargets.single().name)
        assertEquals("192.168.1.9", pinnedTargets.single().lastLanIp)
    }

    @Test
    fun qrScannerDialogHandlesCameraPermissionStatesManualValidationAndZxingLuminanceRoundTrip() {
        // 1. Verify ZXing encoder -> Y-plane luminance decoder roundtrip
        val qrPayload = "wavebridge://connect?host=192.168.1.9&port=47820&name=Living%20Room%20TV"
        val size = 240
        val matrix = com.google.zxing.qrcode.QRCodeWriter().encode(
            qrPayload,
            com.google.zxing.BarcodeFormat.QR_CODE,
            size,
            size
        )
        val yPlane = ByteArray(size * size) { idx ->
            val x = idx % size
            val y = idx / size
            if (matrix.get(x, y)) 16.toByte() else 235.toByte()
        }
        assertEquals(qrPayload, com.ilya.tvstream.sender.ui.decodeQrTextFromLuminance(yPlane, size, size))

        // 1b. Verify QrScanScratch reuses yPlane/rowBuf across padded rowStride frames
        val scratch = com.ilya.tvstream.sender.ui.QrScanScratch()
        val initialYRef = scratch.yPlane
        val paddedStride = size + 16
        val paddedBuf = java.nio.ByteBuffer.allocate(paddedStride * size)
        for (row in 0 until size) {
            paddedBuf.put(yPlane, row * size, size)
            repeat(16) { paddedBuf.put(0.toByte()) }
        }
        paddedBuf.flip()
        val extracted = com.ilya.tvstream.sender.ui.extractTightYPlane(
            buffer = paddedBuf,
            width = size,
            height = size,
            rowStride = paddedStride,
            pixelStride = 1,
            scratch = scratch
        )
        assertTrue(extracted === initialYRef)
        assertEquals(
            qrPayload,
            com.ilya.tvstream.sender.ui.decodeQrTextFromLuminance(extracted, size, size, scratch.reader)
        )

        // 2. Verify UI dialog permission states and strict URI validation
        var grantCalls = 0
        var settingsCalls = 0
        var dismissCalls = 0
        val resolved = mutableListOf<com.ilya.tvstream.shared.protocol.LanQrConnectTarget>()
        var showSettings by mutableStateOf(false)

        composeRule.setContent {
            com.ilya.tvstream.sender.ui.QrScannerDialog(
                hasCameraPermission = false,
                showCameraSettingsAction = showSettings,
                onRequestCameraPermission = { grantCalls++ },
                onOpenAppSettings = { settingsCalls++ },
                onTargetResolved = { resolved += it },
                onDismiss = { dismissCalls++ }
            )
        }

        composeRule.onNodeWithTag("phone_qr_grant_camera").assertIsDisplayed().performClick()
        assertEquals(1, grantCalls)

        showSettings = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("phone_qr_open_settings").assertIsDisplayed().performClick()
        assertEquals(1, settingsCalls)

        // Malformed URI must NOT resolve
        composeRule.onNodeWithTag("phone_qr_manual_input").performTextReplacement("https://evil.example/connect")
        composeRule.onNodeWithTag("phone_qr_apply_button").performClick()
        assertTrue(resolved.isEmpty())
        assertEquals(0, dismissCalls)

        // Valid WaveBridge URI resolves and dismisses dialog cleanly
        composeRule.onNodeWithTag("phone_qr_manual_input")
            .performTextReplacement("wavebridge://connect?host=192.168.1.9&port=47821&name=RT-G2%20Next")
        composeRule.onNodeWithTag("phone_qr_apply_button").performClick()
        assertEquals(1, resolved.size)
        assertEquals("192.168.1.9", resolved.single().host)
        assertEquals(47821, resolved.single().port)
        assertEquals("RT-G2 Next", resolved.single().tvName)
        assertEquals(1, dismissCalls)
    }
}
