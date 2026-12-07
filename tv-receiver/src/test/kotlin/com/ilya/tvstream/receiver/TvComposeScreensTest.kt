package com.ilya.tvstream.receiver

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertRangeInfoEquals
import androidx.compose.ui.test.isNotFocusable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import com.ilya.tvstream.receiver.service.HistoryEntry
import com.ilya.tvstream.receiver.service.TakeoverPromptUi
import com.ilya.tvstream.receiver.service.TvDiagnosticsUi
import com.ilya.tvstream.receiver.service.TvPromptKind
import com.ilya.tvstream.receiver.service.TvReceiverUiState
import com.ilya.tvstream.receiver.ui.ExpressiveWavyProgressBar
import com.ilya.tvstream.receiver.ui.HistoryOverlay
import com.ilya.tvstream.receiver.ui.IdleReadyScreen
import com.ilya.tvstream.receiver.ui.OledAmbientClockScreen
import com.ilya.tvstream.receiver.ui.QuickSettingsDrawer
import com.ilya.tvstream.receiver.ui.TakeoverBanner
import com.ilya.tvstream.receiver.ui.TvExpressivePalette
import com.ilya.tvstream.receiver.ui.TvPlayerScreen
import com.ilya.tvstream.shared.lyrics.LrcParser
import com.ilya.tvstream.shared.protocol.TvVolumeMode
import com.ilya.tvstream.shared.protocol.EqPreset
import com.ilya.tvstream.shared.protocol.LatencyProfile
import com.ilya.tvstream.shared.protocol.LyricsLine
import com.ilya.tvstream.shared.protocol.LyricsPayload
import com.ilya.tvstream.shared.protocol.LyricsStatus
import com.ilya.tvstream.shared.protocol.MediaKind
import com.ilya.tvstream.shared.protocol.NowPlayingPayload
import kotlin.math.abs
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ru-w960dp-h540dp-land-television")
class TvComposeScreensTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun idleReadyScreenTriggersBtDiscoverablePermissionsAndSettings() {
        var reqPerms = 0
        var btDiscover = 0
        var openSettings = 0
        val state = TvReceiverUiState(
            hasBluetoothConnectPermission = false,
            btAdapterName = "Android TV",
            lanIpAddress = "192.168.1.9",
            pairedPhones = listOf("Reference Phone")
        )
        composeRule.setContent {
            IdleReadyScreen(
                state = state,
                onRequestPermissions = { reqPerms++ },
                onMakeBtDiscoverable = { btDiscover++ },
                onOpenSettings = { openSettings++ }
            )
        }

        composeRule.onNodeWithText("Видимость BT").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Настройки").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Разрешить доступ к Bluetooth").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Сопряжены: Reference Phone", substring = true).assertIsDisplayed()

        assertEquals(1, btDiscover)
        assertEquals(1, openSettings)
        assertEquals(1, reqPerms)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun tvPlayerScreenRendersTrackInfoControlsAndActions() {
        var toggleCalls = 0
        var nextCalls = 0
        var prevCalls = 0
        var histCalls = 0
        var ambientCalls = 0
        var drawerCalls = 0

        val state = TvReceiverUiState(
            isConnected = true,
            connectedDeviceName = "Reference Phone",
            latencyProfile = LatencyProfile.VIDEO,
            eqPreset = EqPreset.WARM_BASS,
            nowPlaying = NowPlayingPayload(
                title = "Starlight",
                artist = "Muse",
                mediaKind = MediaKind.MUSIC,
                isPlaying = true,
                durationMs = 240_000L,
                positionMs = 30_000L
            ),
            diagnostics = TvDiagnosticsUi(
                transportName = "LAN TCP",
                codecName = "PCM 10ms",
                rttMs = 14L
            )
        )

        composeRule.setContent {
            TvPlayerScreen(
                state = state,
                palette = TvExpressivePalette.Default,
                artworkBitmap = null,
                onTogglePlayPause = { toggleCalls++ },
                onNext = { nextCalls++ },
                onPrevious = { prevCalls++ },
                onOpenHistory = { histCalls++ },
                onOpenDrawer = { drawerCalls++ },
                onEnableAmbient = { ambientCalls++ },
                playFocusRequester = FocusRequester(),
                shouldRequestFocus = true
            )
        }

        composeRule.onNodeWithText("Starlight").assertIsDisplayed()
        composeRule.onNodeWithText("Muse").assertIsDisplayed()
        composeRule.onNodeWithText("↓ Настройки").assertDoesNotExist()
        composeRule.onNodeWithText("Настройки").assertIsDisplayed()
        // Enter D-pad / keyboard mode and verify Key.DirectionDown never triggers Settings drawer
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithText("Пауза").performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onNodeWithText("Пауза").assertIsFocused()
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        assertEquals(0, drawerCalls)

        composeRule.onNodeWithText("Пауза").performClick()
        composeRule.onNodeWithContentDescription("Следующий").performClick()
        composeRule.onNodeWithContentDescription("Предыдущий").performClick()
        composeRule.onNodeWithContentDescription("История треков").performClick()
        composeRule.onNodeWithContentDescription("OLED часы").performClick()
        composeRule.onNodeWithContentDescription("Меню настроек").performClick()

        assertEquals(1, toggleCalls)
        assertEquals(1, nextCalls)
        assertEquals(1, prevCalls)
        assertEquals(1, histCalls)
        assertEquals(1, ambientCalls)
        assertEquals(1, drawerCalls)
    }

    @Test
    fun tvPlayerScreenSnapsTimelineImmediatelyOnPreviousAndRendersLinearBar() {
        var nowPlaying by mutableStateOf(
            NowPlayingPayload(
                title = "Track A",
                artist = "Artist",
                mediaKind = MediaKind.MUSIC,
                isPlaying = false,
                durationMs = 240_000L,
                positionMs = 120_000L
            )
        )
        composeRule.setContent {
            TvPlayerScreen(
                state = TvReceiverUiState(
                    isConnected = true,
                    connectedDeviceName = "Reference Phone",
                    nowPlaying = nowPlaying
                ),
                palette = TvExpressivePalette.Default,
                artworkBitmap = null,
                onTogglePlayPause = {},
                onNext = {},
                onPrevious = {},
                onOpenHistory = {},
                onOpenDrawer = {},
                onEnableAmbient = {},
                playFocusRequester = FocusRequester(),
                shouldRequestFocus = false
            )
        }

        composeRule.onNodeWithText("02:00").assertIsDisplayed()
        nowPlaying = nowPlaying.copy(positionMs = 0L)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("00:00").assertIsDisplayed()
        composeRule.onNodeWithText("02:00").assertDoesNotExist()
    }

    @Test
    fun expressiveWavyProgressBarFlattensSafelyWhenPausedLiveOrAmbient() {
        var isPlaying by mutableStateOf(true)
        var hasDuration by mutableStateOf(true)
        var isAmbient by mutableStateOf(false)
        composeRule.setContent {
            ExpressiveWavyProgressBar(
                progressProvider = { 0.5f },
                isPlaying = isPlaying,
                hasDuration = hasDuration,
                isAmbient = isAmbient,
                color = Color(0xFFFFB4D9),
                trackColor = Color.White.copy(alpha = 0.2f),
                modifier = Modifier
                    .width(320.dp)
                    .testTag("wavy_static")
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("wavy_static").assertRangeInfoEquals(ProgressBarRangeInfo(0.5f, 0f..1f))

        isPlaying = false
        composeRule.mainClock.advanceTimeBy(320L)
        composeRule.onNodeWithTag("wavy_static").assertRangeInfoEquals(ProgressBarRangeInfo(0.5f, 0f..1f))

        isPlaying = true
        hasDuration = false
        composeRule.mainClock.advanceTimeBy(320L)
        isAmbient = true
        hasDuration = true
        composeRule.mainClock.advanceTimeBy(320L)
        composeRule.onNodeWithTag("wavy_static").assertRangeInfoEquals(ProgressBarRangeInfo(0.5f, 0f..1f))
    }

    @Test
    fun quickSettingsDrawerAndOverlaysTriggerCallbacks() {
        val selectedEq = mutableListOf<EqPreset>()
        val selectedLatency = mutableListOf<LatencyProfile>()
        val selectedTimer = mutableListOf<Int?>()
        var closed = 0
        var ambient = 0

        val state = TvReceiverUiState(
            isConnected = true,
            diagnostics = TvDiagnosticsUi(transportName = "LAN TCP", codecName = "Opus 20ms", bitrateKbps = 192)
        )

        composeRule.setContent {
            QuickSettingsDrawer(
                state = state,
                palette = TvExpressivePalette.Default,
                onSelectEq = { selectedEq += it },
                onSelectLatency = { selectedLatency += it },
                onToggleNightDrc = {},
                onToggleLoudness = {},
                onTogglePureOled = {},
                onToggleToslinkKeepAlive = {},
                onSetSleepTimer = { selectedTimer += it },
                onEnableAmbient = { ambient++ },
                onClose = { closed++ }
            )
        }

        composeRule.onNodeWithText("Тёплый бас", substring = true).performClick()
        composeRule.onNodeWithText("Видео (Мин. задержка)", substring = true).performClick()
        composeRule.onNodeWithText("15 мин").performClick()
        composeRule.onNodeWithText("Закрыть (Назад)").performClick()

        assertEquals(listOf(EqPreset.WARM_BASS), selectedEq)
        assertEquals(listOf(LatencyProfile.VIDEO), selectedLatency)
        assertEquals(listOf(15), selectedTimer)
        assertEquals(1, closed)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun historyOverlayDpadScrollsFocusableEntriesAndNavigatesBackUp() {
        var histClose = 0
        val entries = (1..15).map { idx ->
            val kind = when (idx % 3) {
                0 -> MediaKind.VIDEO
                1 -> MediaKind.MUSIC
                else -> MediaKind.PODCAST
            }
            val src = when (kind) {
                MediaKind.VIDEO -> "YouTube"
                MediaKind.MUSIC -> "Spotify"
                MediaKind.PODCAST -> "Pocket Casts"
            }
            HistoryEntry(
                title = "Track $idx",
                artist = "Artist $idx",
                appLabel = src,
                mediaKind = kind,
                recordedAtMs = 1_700_000_000_000L + idx * 60_000L
            )
        }
        composeRule.setContent {
            HistoryOverlay(
                history = entries,
                palette = TvExpressivePalette.Default,
                onClose = { histClose++ }
            )
        }
        composeRule.onNodeWithText("YouTube", substring = true).assertIsDisplayed()
        // Enter D-pad / keyboard mode regardless of Robolectric default touch mode
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithText("Назад").performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onNodeWithText("Назад").assertIsFocused()

        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithText("Назад").assertIsNotFocused()
        composeRule.onNodeWithText("Track 1").assertIsFocused()

        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithText("Назад").assertIsFocused()

        repeat(15) {
            composeRule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        }
        composeRule.onNodeWithText("Track 15").assertIsDisplayed().assertIsFocused()

        composeRule.onNodeWithText("Назад").performClick()
        assertEquals(1, histClose)
    }

    @Test
    fun historyOverlayDisplaysItemsAndNavigatesBack() {
        var histClose = 0
        composeRule.setContent {
            HistoryOverlay(
                history = listOf(HistoryEntry("track", "artist", "Spotify", MediaKind.MUSIC, 1_700_000_000_000L)),
                palette = TvExpressivePalette.Default,
                onClose = { histClose++ }
            )
        }
        composeRule.onNodeWithText("track").assertIsDisplayed()
        composeRule.onNodeWithText("Назад").performClick()
        assertEquals(1, histClose)
    }

    @Test
    fun takeoverBannerTriggersAcceptAndReject() {
        var acceptCount = 0
        var rejectCount = 0
        composeRule.setContent {
            TakeoverBanner(
                prompt = TakeoverPromptUi("Guest Phone", 8),
                palette = TvExpressivePalette.Default,
                onAccept = { acceptCount++ },
                onReject = { rejectCount++ }
            )
        }
        composeRule.onNodeWithText("Входящий поток: Guest Phone").assertIsDisplayed()
        composeRule.onNodeWithText("Переключить").performClick()
        composeRule.onNodeWithText("Оставить текущий").performClick()
        assertEquals(1, acceptCount)
        assertEquals(1, rejectCount)
    }

    @Test
    fun oledAmbientClockRendersSingleDeviceSubtitleAndWakes() {
        var wakeCount = 0
        composeRule.setContent {
            OledAmbientClockScreen(
                title = null,
                artist = null,
                connectedDeviceName = "Reference Phone",
                artworkBitmap = null,
                onWake = { wakeCount++ }
            )
        }
        // When title == null, shows single "Reference Phone • WaveBridge" subtitle (not duplicate name)
        composeRule.onNodeWithText("Reference Phone • WaveBridge").assertIsDisplayed().performClick()
        assertTrue(wakeCount >= 1)
    }

    @Test
    fun oledAmbientClockRendersTrackTitleAndArtistWithDevice() {
        composeRule.setContent {
            OledAmbientClockScreen(
                title = "Midnight",
                artist = "Muse",
                connectedDeviceName = "Reference Phone",
                artworkBitmap = null,
                onWake = {}
            )
        }
        composeRule.onNodeWithText("Midnight").assertIsDisplayed()
        composeRule.onNodeWithText("Muse • Reference Phone").assertIsDisplayed()
    }

    @Test
    fun expressiveWavyProgressBarZeroRecompositionWhileAnimatingAndPreservesSemantics() {
        var recompositions = 0
        composeRule.setContent {
            SideEffect { recompositions++ }
            ExpressiveWavyProgressBar(
                progressProvider = { 0.45f },
                isPlaying = true,
                hasDuration = true,
                isAmbient = false,
                color = Color(0xFFFFB4D9),
                trackColor = Color.White.copy(alpha = 0.2f),
                modifier = Modifier
                    .width(320.dp)
                    .testTag("wavy_bar")
            )
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("wavy_bar")
            .assertRangeInfoEquals(ProgressBarRangeInfo(0.45f, 0f..1f))
        val settledCount = recompositions
        composeRule.mainClock.advanceTimeBy(1_200L)
        assertEquals(
            "Wave phase animation must read strictly inside Draw phase with zero recompositions",
            settledCount,
            recompositions
        )
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun tvPlayerScreenSingleRowControlsAndDpadSeekFlow() {
        val seekTargets = mutableListOf<Long>()
        val state = TvReceiverUiState(
            isConnected = true,
            connectedDeviceName = "Reference Phone",
            nowPlaying = NowPlayingPayload(
                title = "Seekable Song",
                artist = "Muse",
                mediaKind = MediaKind.MUSIC,
                isPlaying = false,
                durationMs = 240_000L,
                positionMs = 60_000L,
                supportsSeek = true
            )
        )

        composeRule.setContent {
            TvPlayerScreen(
                state = state,
                palette = TvExpressivePalette.Default,
                artworkBitmap = null,
                onTogglePlayPause = {},
                onNext = {},
                onPrevious = {},
                onOpenHistory = {},
                onOpenDrawer = {},
                onEnableAmbient = {},
                onSeekTo = { seekTargets += it },
                playFocusRequester = FocusRequester(),
                shouldRequestFocus = true
            )
        }

        composeRule.waitForIdle()
        // Settings button must sit on the same horizontal row as Play/Pause button
        val playBounds = composeRule.onNodeWithText("Играть").fetchSemanticsNode().boundsInRoot
        val settingsBounds = composeRule.onNodeWithText("Настройки").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expected single-row controls, but settings.center.y=${settingsBounds.center.y} vs play.center.y=${playBounds.center.y}",
            abs(settingsBounds.center.y - playBounds.center.y) < 12f
        )
        assertTrue(settingsBounds.left > playBounds.right)

        // Enter keyboard/D-pad mode and focus Играть
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithText("Играть").performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onNodeWithText("Играть").assertIsFocused()

        // DPAD_UP from controls focuses wavy timeline bar
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithTag("tv_timeline_scrubber").assertIsFocused()
        composeRule.onNodeWithText("Играть").assertIsNotFocused()

        // DPAD_RIGHT steps +10s immediately in UI and debounces ~280ms before emitting SEEK_TO
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithText("01:10").assertIsDisplayed()
        assertEquals(0, seekTargets.size)
        composeRule.mainClock.advanceTimeBy(350L)
        composeRule.waitForIdle()
        assertEquals(listOf(70_000L), seekTargets)

        // Rapid consecutive presses accelerate (+10s, +20s, +30s -> 70s -> 130s) & DPAD_CENTER confirms immediately
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.mainClock.advanceTimeBy(60L)
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.mainClock.advanceTimeBy(60L)
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithText("02:10").assertIsDisplayed()
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.waitForIdle()
        assertEquals(listOf(70_000L, 130_000L), seekTargets)

        // DPAD_LEFT steps backward (-10s -> 02:00) and commits after debounce
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionLeft) }
        composeRule.onNodeWithText("02:00").assertIsDisplayed()
        composeRule.mainClock.advanceTimeBy(350L)
        composeRule.waitForIdle()
        assertEquals(listOf(70_000L, 130_000L, 120_000L), seekTargets)

        // DPAD_DOWN returns focus back to Play/Pause
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithText("Играть").assertIsFocused()
        composeRule.onNodeWithTag("tv_timeline_scrubber").assertIsNotFocused()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun tvPlayerScreenCanSeekFlipWhileFocusedDropsPendingSeekAndRestoresFocusToPlay() {
        val seekTargets = mutableListOf<Long>()
        var npState by mutableStateOf(
            NowPlayingPayload(
                title = "Transition Song",
                artist = "Muse",
                isPlaying = false,
                durationMs = 200_000L,
                positionMs = 40_000L,
                supportsSeek = true
            )
        )
        composeRule.setContent {
            TvPlayerScreen(
                state = TvReceiverUiState(isConnected = true, connectedDeviceName = "Phone A", nowPlaying = npState),
                palette = TvExpressivePalette.Default,
                artworkBitmap = null,
                onTogglePlayPause = {},
                onNext = {},
                onPrevious = {},
                onOpenHistory = {},
                onOpenDrawer = {},
                onEnableAmbient = {},
                onSeekTo = { seekTargets += it },
                playFocusRequester = FocusRequester(),
                shouldRequestFocus = true
            )
        }

        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithText("Играть").performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithTag("tv_timeline_scrubber").assertIsFocused()

        // Start a scrub (debounce not yet fired), then flip supportsSeek -> false while focused
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithText("00:50").assertIsDisplayed()
        npState = npState.copy(supportsSeek = false)
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(350L)

        // Must NOT fire a stray SEEK_TO on an unseekable track and must return focus to Play/Pause
        assertEquals(emptyList<Long>(), seekTargets)
        composeRule.onNodeWithTag("tv_timeline_scrubber").assert(isNotFocusable())
        composeRule.onNodeWithText("Играть").assertIsFocused()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun tvPlayerScreenNonSeekableOrLiveTimelineIsNotFocusable() {
        var npState by mutableStateOf(
            NowPlayingPayload(
                title = "Unseekable",
                artist = "Radio",
                isPlaying = false,
                durationMs = 180_000L,
                positionMs = 30_000L,
                supportsSeek = false
            )
        )
        composeRule.setContent {
            TvPlayerScreen(
                state = TvReceiverUiState(isConnected = true, connectedDeviceName = "Phone A", nowPlaying = npState),
                palette = TvExpressivePalette.Default,
                artworkBitmap = null,
                onTogglePlayPause = {},
                onNext = {},
                onPrevious = {},
                onOpenHistory = {},
                onOpenDrawer = {},
                onEnableAmbient = {},
                onSeekTo = {},
                playFocusRequester = FocusRequester(),
                shouldRequestFocus = true
            )
        }

        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithText("Играть").performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithText("Играть").assertIsFocused()
        composeRule.onNodeWithTag("tv_timeline_scrubber").assert(isNotFocusable())

        // LIVE stream (durationMs == 0) is also not focusable even if supportsSeek = true
        npState = npState.copy(durationMs = 0L, supportsSeek = true)
        composeRule.waitForIdle()
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithText("Играть").assertIsFocused()
        composeRule.onNodeWithTag("tv_timeline_scrubber").assert(isNotFocusable())
    }

    @Test
    fun tvPlayerScreenZeroRecompositionBetweenTimelineTicksWhileWavePlaying() {
        var outerRecompositions = 0
        val state = TvReceiverUiState(
            isConnected = true,
            connectedDeviceName = "Reference Phone",
            nowPlaying = NowPlayingPayload(
                title = "Playing Track",
                artist = "Artist",
                mediaKind = MediaKind.MUSIC,
                isPlaying = true,
                durationMs = 240_000L,
                positionMs = 40_000L,
                supportsSeek = true
            )
        )
        composeRule.setContent {
            SideEffect { outerRecompositions++ }
            TvPlayerScreen(
                state = state,
                palette = TvExpressivePalette.Default,
                artworkBitmap = null,
                onTogglePlayPause = {},
                onNext = {},
                onPrevious = {},
                onOpenHistory = {},
                onOpenDrawer = {},
                onEnableAmbient = {},
                onSeekTo = {},
                playFocusRequester = FocusRequester(),
                shouldRequestFocus = false
            )
        }

        composeRule.mainClock.advanceTimeBy(700L)
        val afterSettle = outerRecompositions
        composeRule.mainClock.advanceTimeBy(320L)
        assertEquals(afterSettle, outerRecompositions)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun tvPlayerScreenLyricsPanelHiddenByDefaultTogglesSingleRowAndHighlightsSyncedLine() {
        val np = NowPlayingPayload(
            packageName = "com.skiy.lane",
            title = "Starlight",
            artist = "Muse",
            album = "Black Holes",
            mediaKind = MediaKind.MUSIC,
            isPlaying = false,
            durationMs = 200_000L,
            positionMs = 45_000L,
            supportsSeek = true
        )
        val lyrics = LyricsPayload(
            trackKey = LrcParser.trackIdentityKey(np),
            status = LyricsStatus.SYNCED,
            source = "LRCLIB",
            lines = listOf(
                LyricsLine(10_000L, "First verse line"),
                LyricsLine(40_000L, "Highlighted chorus line"),
                LyricsLine(90_000L, "Final bridge line")
            )
        )
        val seekTargets = mutableListOf<Long>()
        composeRule.setContent {
            TvPlayerScreen(
                state = TvReceiverUiState(
                    isConnected = true,
                    connectedDeviceName = "Reference Phone",
                    nowPlaying = np,
                    lyrics = lyrics
                ),
                palette = TvExpressivePalette.Default,
                artworkBitmap = null,
                onTogglePlayPause = {},
                onNext = {},
                onPrevious = {},
                onOpenHistory = {},
                onOpenDrawer = {},
                onEnableAmbient = {},
                onSeekTo = { seekTargets += it },
                playFocusRequester = FocusRequester(),
                shouldRequestFocus = true
            )
        }

        composeRule.waitForIdle()
        // Panel MUST be hidden by default
        composeRule.onNodeWithTag("tv_lyrics_panel").assertDoesNotExist()

        // All buttons in TransportControlsRow stay on ONE horizontal row including «Текст» and «Настройки»
        val playBounds = composeRule.onNodeWithText("Играть").fetchSemanticsNode().boundsInRoot
        val lyricsBtnBounds = composeRule.onNodeWithText("Текст").fetchSemanticsNode().boundsInRoot
        val settingsBounds = composeRule.onNodeWithText("Настройки").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expected «Текст» on same row as Play, diff=${abs(lyricsBtnBounds.center.y - playBounds.center.y)}",
            abs(lyricsBtnBounds.center.y - playBounds.center.y) < 12f
        )
        assertTrue(
            "Expected «Настройки» on same row as Play, diff=${abs(settingsBounds.center.y - playBounds.center.y)}",
            abs(settingsBounds.center.y - playBounds.center.y) < 12f
        )
        assertTrue(lyricsBtnBounds.left > playBounds.right)
        assertTrue(settingsBounds.left >= lyricsBtnBounds.right - 2f)

        // Toggling «Текст» reveals synced lyrics card with highlighted active line + source badge
        composeRule.onNodeWithText("Текст").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_panel").assertIsDisplayed()
        composeRule.onNodeWithText("LRCLIB", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Highlighted chorus line").assertIsDisplayed()

        // Clicking synced line seeks directly when supportsSeek == true
        composeRule.onNodeWithText("Final bridge line").performClick()
        assertEquals(listOf(90_000L), seekTargets)

        // DPAD_UP from Play -> scrubber and DPAD_DOWN -> Play still work while lyrics panel is open
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithText("Играть").performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onNodeWithText("Играть").assertIsFocused()
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.onNodeWithTag("tv_timeline_scrubber").assertIsFocused()
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithText("Играть").assertIsFocused()

        // Clicking «Текст» again hides the panel
        composeRule.onNodeWithText("Текст").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_panel").assertDoesNotExist()
    }

    @Test
    fun tvPlayerScreenPausedSyncedLyricsDoesNotRecomposeOuterScreen() {
        var outerRecompositions = 0
        val np = NowPlayingPayload(
            packageName = "com.skiy.lane",
            title = "Paused Song",
            artist = "Artist",
            mediaKind = MediaKind.MUSIC,
            isPlaying = false,
            durationMs = 180_000L,
            positionMs = 30_000L
        )
        val state = TvReceiverUiState(
            isConnected = true,
            connectedDeviceName = "Reference Phone",
            nowPlaying = np,
            lyrics = LyricsPayload(
                trackKey = LrcParser.trackIdentityKey(np),
                status = LyricsStatus.SYNCED,
                source = "Metadata",
                lines = listOf(LyricsLine(10_000L, "Line 1"), LyricsLine(50_000L, "Line 2"))
            )
        )
        composeRule.setContent {
            SideEffect { outerRecompositions++ }
            TvPlayerScreen(
                state = state,
                palette = TvExpressivePalette.Default,
                artworkBitmap = null,
                onTogglePlayPause = {},
                onNext = {},
                onPrevious = {},
                onOpenHistory = {},
                onOpenDrawer = {},
                onEnableAmbient = {},
                playFocusRequester = FocusRequester(),
                shouldRequestFocus = false
            )
        }
        composeRule.onNodeWithText("Текст").performClick()
        composeRule.waitForIdle()
        val afterToggle = outerRecompositions
        composeRule.mainClock.advanceTimeBy(1_500L)
        assertEquals(afterToggle, outerRecompositions)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun overlaysCloseOnSingleBackOrEscapeAndSystemDispatcherWithoutFinishingHostActivity() {
        var hostActivity: ComponentActivity? = null
        var overlayMode by mutableStateOf("drawer")
        var drawerCloses = 0
        var historyCloses = 0
        var takeoverRejects = 0

        composeRule.setContent {
            hostActivity = LocalActivity.current as ComponentActivity
            val state = TvReceiverUiState(isConnected = true)
            when (overlayMode) {
                "drawer" -> QuickSettingsDrawer(
                    state = state,
                    palette = TvExpressivePalette.Default,
                    onSelectEq = {},
                    onSelectLatency = {},
                    onToggleNightDrc = {},
                    onToggleLoudness = {},
                    onTogglePureOled = {},
                    onToggleToslinkKeepAlive = {},
                    onSetSleepTimer = {},
                    onEnableAmbient = {},
                    onClose = { drawerCloses++ }
                )
                "history" -> HistoryOverlay(
                    history = listOf(HistoryEntry("Song", "Artist", "Lane", MediaKind.MUSIC, 1_700_000_000_000L)),
                    palette = TvExpressivePalette.Default,
                    onClose = { historyCloses++ }
                )
                "takeover" -> TakeoverBanner(
                    prompt = TakeoverPromptUi("Reference Phone", remainingSec = 8),
                    palette = TvExpressivePalette.Default,
                    onAccept = {},
                    onReject = { takeoverRejects++ }
                )
            }
        }

        // 1) Focused QuickSettingsDrawer item ("✓ Оригинал"): SINGLE hardware KEYCODE_BACK closes immediately!
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithText("✓ Оригинал").performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onNodeWithText("✓ Оригинал").assertIsFocused()

        val activity = hostActivity!!
        composeRule.runOnUiThread {
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
        }
        composeRule.waitForIdle()
        assertEquals(1, drawerCloses)
        assertFalse(activity.isFinishing)

        // 2) Focused lower item ("15 мин"): SINGLE Key.Escape closes immediately!
        composeRule.onNodeWithText("15 мин").performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onNodeWithText("15 мин").assertIsFocused()
        composeRule.onRoot().performKeyInput { pressKey(Key.Escape) }
        composeRule.waitForIdle()
        assertEquals(2, drawerCloses)
        assertFalse(activity.isFinishing)

        // 3) HistoryOverlay focused row closes on SINGLE Key.Back
        overlayMode = "history"
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Назад").performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithText("Song").assertIsFocused()
        composeRule.onRoot().performKeyInput { pressKey(Key.Back) }
        composeRule.waitForIdle()
        assertEquals(1, historyCloses)

        // 4) TakeoverBanner focused button closes on SINGLE Key.Back AND OnBackPressedDispatcher works
        overlayMode = "takeover"
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Переключить").performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onNodeWithText("Переключить").assertIsFocused()
        composeRule.onRoot().performKeyInput { pressKey(Key.Back) }
        composeRule.waitForIdle()
        assertEquals(1, takeoverRejects)

        composeRule.runOnUiThread {
            activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        assertEquals(2, takeoverRejects)
        assertFalse(activity.isFinishing)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun quickSettingsCloseOnSingleBackRestoresFocusToPlayerAndIdleScreens() {
        var isConnected by mutableStateOf(false)
        var drawerOpen by mutableStateOf(false)
        composeRule.setContent {
            val state = TvReceiverUiState(
                isConnected = isConnected,
                connectedDeviceName = if (isConnected) "Reference Phone" else null,
                nowPlaying = if (isConnected) {
                    NowPlayingPayload(title = "Track", artist = "Artist", isPlaying = true, durationMs = 120_000L)
                } else {
                    null
                }
            )
            if (!isConnected) {
                IdleReadyScreen(
                    state = state,
                    onRequestPermissions = {},
                    onMakeBtDiscoverable = {},
                    onOpenSettings = { drawerOpen = true },
                    shouldRequestFocus = !drawerOpen
                )
            } else {
                TvPlayerScreen(
                    state = state,
                    palette = TvExpressivePalette.Default,
                    artworkBitmap = null,
                    onTogglePlayPause = {},
                    onNext = {},
                    onPrevious = {},
                    onOpenHistory = {},
                    onOpenDrawer = { drawerOpen = true },
                    onEnableAmbient = {},
                    playFocusRequester = androidx.compose.runtime.remember { FocusRequester() },
                    shouldRequestFocus = !drawerOpen
                )
            }
            if (drawerOpen) {
                QuickSettingsDrawer(
                    state = state,
                    palette = TvExpressivePalette.Default,
                    onSelectEq = {},
                    onSelectLatency = {},
                    onToggleNightDrc = {},
                    onToggleLoudness = {},
                    onTogglePureOled = {},
                    onToggleToslinkKeepAlive = {},
                    onSetSleepTimer = {},
                    onEnableAmbient = {},
                    onClose = { drawerOpen = false }
                )
            }
        }

        // Open drawer from IdleReadyScreen, enter D-pad mode, press Back ONCE -> closes & restores Idle Settings button focus
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        drawerOpen = true
        composeRule.waitForIdle()
        composeRule.onNodeWithText("✓ Оригинал").assertIsFocused()
        composeRule.onRoot().performKeyInput { pressKey(Key.Back) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Закрыть (Назад)").assertDoesNotExist()
        composeRule.onNodeWithText("Настройки").assertIsFocused()

        // Switch to connected TvPlayerScreen, open drawer, press Back ONCE -> closes & restores Play/Pause focus
        isConnected = true
        drawerOpen = true
        composeRule.waitForIdle()
        composeRule.onNodeWithText("✓ Оригинал").assertIsFocused()
        composeRule.onRoot().performKeyInput { pressKey(Key.Back) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Закрыть (Назад)").assertDoesNotExist()
        composeRule.onNodeWithText("Пауза").assertIsFocused()
    }

    @Test
    fun quickSettingsDrawerControlsAutoAmbientBitrateAndDualModeVolume() {
        val bitrates = mutableListOf<Int>()
        var autoToggles = 0
        val volModes = mutableListOf<TvVolumeMode>()
        val volAdjusts = mutableListOf<Int>()
        var mutes = 0

        composeRule.setContent {
            QuickSettingsDrawer(
                state = TvReceiverUiState(
                    isConnected = true,
                    autoAmbientEnabled = false,
                    sleepTimerMinutes = 15,
                    sleepRemainingSec = 696,
                    volumeMode = TvVolumeMode.SYSTEM,
                    volumePercent = 75,
                    volumeMuted = false,
                    systemVolumeFixed = true,
                    diagnostics = TvDiagnosticsUi(bitrateKbps = 192)
                ),
                palette = TvExpressivePalette.Default,
                onSelectEq = {},
                onSelectLatency = {},
                onToggleNightDrc = {},
                onToggleLoudness = {},
                onTogglePureOled = {},
                onToggleToslinkKeepAlive = {},
                onSetSleepTimer = {},
                onEnableAmbient = {},
                onClose = {},
                onSelectBitrate = { bitrates += it },
                onToggleAutoAmbient = { autoToggles++ },
                onSelectVolumeMode = { volModes += it },
                onAdjustVolume = { volAdjusts += it },
                onToggleVolumeMute = { mutes++ }
            )
        }

        composeRule.onNodeWithText("256k", substring = true).performClick()
        composeRule.onNodeWithText("Авто-OLED (2м): Выкл").performClick()
        composeRule.onNodeWithText("Сброс (11:36)").assertIsDisplayed()
        composeRule.onNodeWithText("Поток (dB)").performClick()
        composeRule.onNodeWithText("+5%").performClick()
        composeRule.onNodeWithText("-5%").performClick()
        composeRule.onNodeWithText("Без звука: Выкл").performClick()
        composeRule.onNodeWithText("Системная громкость фиксирована", substring = true).assertIsDisplayed()

        assertEquals(listOf(256), bitrates)
        assertEquals(1, autoToggles)
        assertEquals(listOf(TvVolumeMode.STREAM_GAIN), volModes)
        assertEquals(listOf(5, -5), volAdjusts)
        assertEquals(1, mutes)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun trustPromptBannerSupportsDpadAcceptSingleBackRejectAndAllFourLocalesResolveTvStrings() {
        var accepts = 0
        var rejects = 0
        var showPrompt by mutableStateOf(false)
        composeRule.setContent {
            Box(modifier = Modifier.fillMaxSize()) {
                if (showPrompt) {
                    TakeoverBanner(
                        prompt = TakeoverPromptUi(
                            pendingDeviceName = "Guest Phone",
                            remainingSec = 9,
                            kind = TvPromptKind.TRUST_NEW_LAN_DEVICE
                        ),
                        palette = TvExpressivePalette.Default,
                        onAccept = { accepts++ },
                        onReject = { rejects++ }
                    )
                }
            }
        }

        // Switch Robolectric Compose host into TV D-pad (non-touch) mode before showing the banner
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        showPrompt = true
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Новое устройство по LAN: Guest Phone").assertIsDisplayed()
        composeRule.onNodeWithText("Разрешить").assertIsFocused().performClick()
        assertEquals(1, accepts)

        composeRule.onRoot().performKeyInput { pressKey(Key.Back) }
        assertEquals(1, rejects)

        val appContext = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        listOf(
            java.util.Locale.ENGLISH to listOf("New LAN device: Guest", "Allow & trust"),
            java.util.Locale.forLanguageTag("ru") to listOf("Новое устройство по LAN: Guest", "Разрешить"),
            java.util.Locale.forLanguageTag("es") to listOf("Nuevo dispositivo LAN: Guest", "Permitir"),
            java.util.Locale.SIMPLIFIED_CHINESE to listOf("新局域网设备：Guest", "允许并信任")
        ).forEach { (loc, expected) ->
            val cfg = android.content.res.Configuration(appContext.resources.configuration).apply { setLocale(loc) }
            val localized = appContext.createConfigurationContext(cfg)
            assertEquals(expected[0], localized.getString(R.string.tv_trust_incoming, "Guest"))
            assertEquals(expected[1], localized.getString(R.string.tv_trust_accept))
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "es-w960dp-h540dp-land-television")
    fun tvPlayerLiveBadgeUsesLocalizedStringInSpanish() {
        composeRule.setContent {
            TvPlayerScreen(
                state = TvReceiverUiState(
                    isConnected = true,
                    connectedDeviceName = "Phone A",
                    nowPlaying = NowPlayingPayload(
                        title = "Live Stream",
                        artist = "Station",
                        isPlaying = true,
                        durationMs = 0L,
                        positionMs = 12_000L,
                        supportsSeek = false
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
                onSeekTo = {},
                playFocusRequester = FocusRequester(),
                shouldRequestFocus = false
            )
        }
        composeRule.onNodeWithText("EN VIVO").assertIsDisplayed()
        composeRule.onNodeWithText("Óptica activa").assertIsDisplayed()
    }

    @Test
    @Config(sdk = [34], qualifiers = "en-w960dp-h540dp-land-television")
    fun quickSettingsDrawerEnglishVolumeModeUsesCompactStreamLabelWithoutEllipsis() {
        composeRule.setContent {
            QuickSettingsDrawer(
                state = TvReceiverUiState(isConnected = true, volumeMode = TvVolumeMode.STREAM_GAIN),
                palette = TvExpressivePalette.Default,
                onSelectEq = {},
                onSelectLatency = {},
                onToggleNightDrc = {},
                onToggleLoudness = {},
                onTogglePureOled = {},
                onToggleToslinkKeepAlive = {},
                onSetSleepTimer = {},
                onEnableAmbient = {},
                onClose = {}
            )
        }
        composeRule.onNodeWithText("Stream (dB)").assertIsDisplayed()
        composeRule.onNodeWithText("TV System").assertIsDisplayed()
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    fun tvLyricsPanelMakesNonSeekAndPlainRowsFocusableCompensatesAudioDelayAndClosesOnBack() {
        var offsetMs by mutableStateOf(0L)
        var lyricsStatus by mutableStateOf(LyricsStatus.SYNCED)
        val lines = (0..14).map { idx -> LyricsLine((idx + 1) * 5_000L, "Lyric line $idx") }
        val baseNp = NowPlayingPayload(
            packageName = "com.skiy.lane",
            title = "Track",
            artist = "Artist",
            isPlaying = true,
            positionMs = 5_100L, // Line 0 starts at 5_000ms, but 300ms delay shifts speaker pos to 4_800ms!
            durationMs = 120_000L,
            supportsSeek = false
        )
        var backHandledByActivity = 0

        composeRule.setContent {
            androidx.activity.compose.BackHandler { backHandledByActivity++ }
            TvPlayerScreen(
                state = TvReceiverUiState(
                    isConnected = true,
                    connectedDeviceName = "Pixel 9 Pro",
                    nowPlaying = baseNp,
                    lyrics = LyricsPayload(
                        trackKey = LrcParser.trackIdentityKey(baseNp),
                        status = lyricsStatus,
                        source = "LRCLIB",
                        plainText = (0..10).joinToString("\n") { "Plain stanza line $it" },
                        lines = lines
                    ),
                    lyricsOffsetMs = offsetMs,
                    diagnostics = TvDiagnosticsUi(
                        jitterBufferMs = 200,
                        audioTrackLatencyMs = 100,
                        rttMs = 0L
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
                onAdjustLyricsOffsetMs = { offsetMs += it },
                onResetLyricsOffsetMs = { offsetMs = 0L },
                playFocusRequester = FocusRequester(),
                shouldRequestFocus = false
            )
        }

        // Open lyrics panel
        composeRule.onNodeWithText("Текст").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_panel").assertIsDisplayed()

        // Non-seek synced rows must still be focusable (even when canSeek == false)
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithTag("tv_lyrics_row_0")
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
        composeRule.onNodeWithTag("tv_lyrics_active_0").assertDoesNotExist() // Held back by 300ms audio delay!

        // +0.5s manual offset shifts effective speaker pos from 4_800ms to 5_300ms -> Line 0 activates!
        composeRule.onNodeWithTag("tv_lyrics_offset_plus").performClick()
        composeRule.waitForIdle()
        assertEquals(500L, offsetMs)
        composeRule.onNodeWithTag("tv_lyrics_active_0").assertIsDisplayed()

        // PLAIN mode rows must also be focusable for TV D-pad scrolling and jump Right to Previous
        lyricsStatus = LyricsStatus.PLAIN
        composeRule.waitForIdle()
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithTag("tv_plain_row_0")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithTag("tv_plain_row_1").assertIsFocused()
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Предыдущий").assertIsFocused()

        // Pressing Back from inside TvLyricsPanel closes panel without letting activity BackHandler fire and restores Play/Pause focus
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionLeft) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_plain_row_0").assertIsFocused()
        composeRule.onRoot().performKeyInput { pressKey(Key.Back) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_panel").assertDoesNotExist()
        composeRule.onNodeWithText("Пауза").assertIsFocused()
        assertEquals(0, backHandledByActivity)

        // Clicking Lyrics toggle button closes TvLyricsPanel while keeping focus on the Lyrics button itself
        composeRule.onNodeWithText("Текст").performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onNodeWithText("Текст").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_panel").assertIsDisplayed()
        composeRule.onNodeWithText("Текст").assertIsFocused()
        composeRule.onNodeWithText("Текст").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_panel").assertDoesNotExist()
        composeRule.onNodeWithText("Текст").assertIsFocused()
    }

    @Test
    fun quickSettingsDrawerShowsLosslessOptionAndTvHeaderRendersPcmLosslessBadge() {
        val selectedRates = mutableListOf<Int>()
        var showDrawer by mutableStateOf(false)
        val state = TvReceiverUiState(
            isConnected = true,
            connectedDeviceName = "Phone",
            bitrateKbps = 1536,
            diagnostics = TvDiagnosticsUi(
                transportName = "LAN TCP",
                codecName = "PCM 20ms",
                bitrateKbps = 1536,
                rttMs = 8L
            )
        )

        composeRule.setContent {
            TvPlayerScreen(
                state = state,
                palette = TvExpressivePalette.Default,
                artworkBitmap = null,
                onTogglePlayPause = {},
                onNext = {},
                onPrevious = {},
                onOpenHistory = {},
                onOpenDrawer = {},
                onEnableAmbient = {},
                playFocusRequester = FocusRequester(),
                shouldRequestFocus = false
            )
            if (showDrawer) {
                QuickSettingsDrawer(
                    state = state,
                    palette = TvExpressivePalette.Default,
                    onSelectEq = {},
                    onSelectLatency = {},
                    onSelectBitrate = { selectedRates += it },
                    onToggleNightDrc = {},
                    onToggleLoudness = {},
                    onTogglePureOled = {},
                    onToggleToslinkKeepAlive = {},
                    onSetSleepTimer = {},
                    onEnableAmbient = {},
                    onClose = {}
                )
            }
        }

        composeRule.onNodeWithText("LAN TCP • PCM Lossless").assertIsDisplayed()
        showDrawer = true
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Lossless").performClick()
        assertEquals(listOf(1536), selectedRates)

        val k128Bounds = composeRule.onNodeWithText("128k").fetchSemanticsNode().boundsInRoot
        val k192Bounds = composeRule.onNodeWithText("192k").fetchSemanticsNode().boundsInRoot
        val k256Bounds = composeRule.onNodeWithText("256k").fetchSemanticsNode().boundsInRoot
        val losslessBounds = composeRule.onNodeWithText("Lossless").fetchSemanticsNode().boundsInRoot
        assertTrue(abs(k192Bounds.center.y - k128Bounds.center.y) < 12f)
        assertTrue(abs(k256Bounds.center.y - k128Bounds.center.y) < 12f)
        assertTrue(abs(losslessBounds.center.y - k128Bounds.center.y) < 12f)
        assertTrue(losslessBounds.left >= k256Bounds.right - 2f)

        // Entire QuickSettingsDrawer must fit 1080p TV viewport (540dp height) without vertical scroll
        val rootBounds = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        val oledBounds = composeRule.onNodeWithText("AMOLED чёрный", substring = true).fetchSemanticsNode().boundsInRoot
        val rttBounds = composeRule.onNodeWithText("RTT сети").fetchSemanticsNode().boundsInRoot
        assertTrue("Expected AMOLED toggle within 540dp height: ${oledBounds.bottom} <= ${rootBounds.bottom}", oledBounds.bottom <= rootBounds.bottom + 1f)
        assertTrue("Expected RTT diagnostics within 540dp height: ${rttBounds.bottom} <= ${rootBounds.bottom}", rttBounds.bottom <= rootBounds.bottom + 1f)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun tvLyricsPanelTracksSequentialActiveLinesWhileFocusedWithoutTriggeringBrowsePause() {
        val lines = (0..24).map { idx -> LyricsLine(startTimeMs = (idx + 1) * 5_000L, text = "Karaoke step $idx") }
        var np by mutableStateOf(
            NowPlayingPayload(
                packageName = "com.skiy.lane",
                title = "Sequential Song",
                artist = "Band",
                mediaKind = MediaKind.MUSIC,
                isPlaying = true,
                positionMs = 6_000L, // activeLineIndex = 0
                durationMs = 150_000L,
                supportsSeek = true
            )
        )
        val lyrics = LyricsPayload(
            trackKey = LrcParser.trackIdentityKey(np),
            status = LyricsStatus.SYNCED,
            source = "LRCLIB",
            lines = lines
        )

        composeRule.setContent {
            TvPlayerScreen(
                state = TvReceiverUiState(
                    isConnected = true,
                    connectedDeviceName = "Phone",
                    nowPlaying = np,
                    lyrics = lyrics
                ),
                palette = TvExpressivePalette.Default,
                artworkBitmap = null,
                onTogglePlayPause = {},
                onNext = {},
                onPrevious = {},
                onOpenHistory = {},
                onOpenDrawer = {},
                onEnableAmbient = {},
                onSeekTo = {},
                playFocusRequester = FocusRequester(),
                shouldRequestFocus = true
            )
        }

        composeRule.onNodeWithText("Текст").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Предыдущий")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionLeft) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_row_0").assertIsFocused()

        // Advance activeLineIndex step-by-step while focus stays on the active row -> smooth continuous tracking
        for (lineIdx in 1..4) {
            composeRule.mainClock.advanceTimeBy(900L)
            np = np.copy(positionMs = (lineIdx + 1) * 5_000L + 1_000L)
            composeRule.waitForIdle()
            composeRule.mainClock.advanceTimeBy(600L)
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("tv_lyrics_row_$lineIdx").assertIsDisplayed().assertIsFocused()
        }

        // Cross 4.5s mark without stalling or re-triggering browse pause when later lines arrive
        composeRule.mainClock.advanceTimeBy(2_500L)
        np = np.copy(positionMs = 41_000L) // activeLineIndex = 7
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(600L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_row_7").assertIsDisplayed().assertIsFocused()
    }

    @Test
    fun tvPlayerAndDrawerExposeReturnAudioToPhoneActionsWithoutBreakingSingleRowLayout() {
        var playerReturns = 0
        var drawerReturns = 0
        var showDrawer by mutableStateOf(false)
        val connectedState = TvReceiverUiState(
            isConnected = true,
            connectedDeviceName = "Phone",
            nowPlaying = NowPlayingPayload(title = "Track", artist = "Artist", isPlaying = false),
            diagnostics = TvDiagnosticsUi(transportName = "LAN TCP", codecName = "Opus 20ms", bitrateKbps = 192)
        )

        composeRule.setContent {
            TvPlayerScreen(
                state = connectedState,
                palette = TvExpressivePalette.Default,
                artworkBitmap = null,
                onTogglePlayPause = {},
                onNext = {},
                onPrevious = {},
                onOpenHistory = {},
                onOpenDrawer = {},
                onEnableAmbient = {},
                onReturnAudioToPhone = { playerReturns++ },
                playFocusRequester = FocusRequester(),
                shouldRequestFocus = false
            )
            if (showDrawer) {
                QuickSettingsDrawer(
                    state = connectedState,
                    palette = TvExpressivePalette.Default,
                    onSelectEq = {},
                    onSelectLatency = {},
                    onToggleNightDrc = {},
                    onToggleLoudness = {},
                    onTogglePureOled = {},
                    onToggleToslinkKeepAlive = {},
                    onSetSleepTimer = {},
                    onEnableAmbient = {},
                    onReturnAudioToPhone = { drawerReturns++ },
                    onClose = {}
                )
            }
        }

        val rootBounds = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        val playBounds = composeRule.onNodeWithText("Играть").fetchSemanticsNode().boundsInRoot
        val settingsBounds = composeRule.onNodeWithText("Настройки").fetchSemanticsNode().boundsInRoot
        val returnBounds = composeRule.onNodeWithContentDescription("Вернуть звук на телефон")
            .assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expected return-to-phone button on same TransportControlsRow as Play, diff=${abs(returnBounds.center.y - playBounds.center.y)}",
            abs(returnBounds.center.y - playBounds.center.y) < 12f
        )
        assertTrue(
            "Expected Settings button unclipped inside 960dp root: ${settingsBounds.right} <= ${rootBounds.right}",
            settingsBounds.right <= rootBounds.right + 1f
        )
        composeRule.onNodeWithContentDescription("Вернуть звук на телефон").performClick()
        assertEquals(1, playerReturns)

        showDrawer = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_drawer_return_audio").assertIsDisplayed().performClick()
        assertEquals(1, drawerReturns)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun tvLyricsPanelEntersListFromRightPauseOnDpadResetsOnSeekClickAndAutoResumesFocusAfterIdle() {
        val seekTargets = mutableListOf<Long>()
        val lines = (0..24).map { idx -> LyricsLine(startTimeMs = (idx + 1) * 5_000L, text = "Karaoke line $idx") }
        var np by mutableStateOf(
            NowPlayingPayload(
                packageName = "com.skiy.lane",
                title = "Karaoke Song",
                artist = "Band",
                mediaKind = MediaKind.MUSIC,
                isPlaying = true,
                positionMs = 6_000L, // activeLineIndex = 0
                durationMs = 150_000L,
                supportsSeek = true
            )
        )
        val lyrics = LyricsPayload(
            trackKey = LrcParser.trackIdentityKey(np),
            status = LyricsStatus.SYNCED,
            source = "LRCLIB",
            lines = lines
        )

        composeRule.setContent {
            TvPlayerScreen(
                state = TvReceiverUiState(
                    isConnected = true,
                    connectedDeviceName = "Phone",
                    nowPlaying = np,
                    lyrics = lyrics
                ),
                palette = TvExpressivePalette.Default,
                artworkBitmap = null,
                onTogglePlayPause = {},
                onNext = {},
                onPrevious = {},
                onOpenHistory = {},
                onOpenDrawer = {},
                onEnableAmbient = {},
                onSeekTo = { seekTargets += it },
                playFocusRequester = FocusRequester(),
                shouldRequestFocus = true
            )
        }

        // Open lyrics panel
        composeRule.onNodeWithText("Текст").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_panel").assertIsDisplayed()

        // Re-enter synced list from Previous -> D-pad Right jumps straight back to Previous (skipping seekable timeline)
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithContentDescription("Предыдущий")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionLeft) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_offset_minus").assertIsNotFocused()
        composeRule.onNodeWithTag("tv_lyrics_row_0").assertIsFocused()

        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Предыдущий").assertIsFocused()
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionLeft) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_row_0").assertIsFocused()

        // D-pad Down pauses auto-scroll for 4.5s while browsing
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_row_1").assertIsFocused()

        np = np.copy(positionMs = 81_000L) // activeLineIndex = 15 (far off-screen)
        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.waitForIdle()
        // Still within 4.5s manual pause -> stay on row 1 without jumping away from user
        composeRule.onNodeWithTag("tv_lyrics_row_1").assertIsFocused()

        // After 4.5s idle without click -> auto-scroll returns to active row 15 in upper third AND never drops focus out to buttons
        composeRule.mainClock.advanceTimeBy(4_000L)
        composeRule.waitForIdle()
        val listBounds = composeRule.onNodeWithTag("tv_lyrics_list").fetchSemanticsNode().boundsInRoot
        val row15Bounds = composeRule.onNodeWithTag("tv_lyrics_row_15")
            .assertIsDisplayed()
            .assertIsFocused()
            .fetchSemanticsNode().boundsInRoot
        val relativeTopFraction = (row15Bounds.top - listBounds.top) / listBounds.height.coerceAtLeast(1f)
        assertTrue(
            "Expected active row 15 in upper third (~0.28) of lyrics list, fraction=$relativeTopFraction (rowTop=${row15Bounds.top}, list=$listBounds)",
            relativeTopFraction in 0.18f..0.38f
        )

        // Browse up once into pause, click row 14 -> holds browse pause until confirmed position arrives without jumping back to row 15
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_row_14").assertIsFocused().performClick()
        assertEquals(listOf(75_000L), seekTargets)

        composeRule.mainClock.advanceTimeBy(250L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_row_14").assertIsDisplayed().assertIsFocused()

        // Once phone confirms new position at row 14 -> seek confirmation completes & tracking follows subsequent lines smoothly
        np = np.copy(positionMs = 76_000L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_row_14").assertIsSelected()
        composeRule.onNodeWithTag("tv_lyrics_active_14", useUnmergedTree = true).assertIsDisplayed()

        np = np.copy(positionMs = 101_000L) // activeLineIndex = 19
        composeRule.mainClock.advanceTimeBy(600L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_row_19").assertIsDisplayed().assertIsFocused()
    }

    @Test
    fun tvSyncedLyricRowMaintainsConstantHeightWhenBorderlineLineBecomesActive() {
        val borderlineLine = "He believes in a beauty and gentle"
        var np by mutableStateOf(
            NowPlayingPayload(
                packageName = "com.skiy.lane",
                title = "Gentle Song",
                artist = "Band",
                mediaKind = MediaKind.MUSIC,
                isPlaying = false,
                positionMs = 1_000L, // active = 0
                durationMs = 120_000L
            )
        )
        val lines = listOf(
            LyricsLine(startTimeMs = 500L, text = "Intro line"),
            LyricsLine(startTimeMs = 5_000L, text = borderlineLine)
        )
        val lyrics = LyricsPayload(
            trackKey = LrcParser.trackIdentityKey(np),
            status = LyricsStatus.SYNCED,
            source = "LRCLIB",
            lines = lines
        )

        composeRule.setContent {
            TvPlayerScreen(
                state = TvReceiverUiState(
                    isConnected = true,
                    connectedDeviceName = "Phone",
                    nowPlaying = np,
                    lyrics = lyrics
                ),
                palette = TvExpressivePalette.Default,
                artworkBitmap = null,
                onTogglePlayPause = {},
                onNext = {},
                onPrevious = {},
                onOpenHistory = {},
                onOpenDrawer = {},
                onEnableAmbient = {},
                playFocusRequester = FocusRequester(),
                shouldRequestFocus = false
            )
        }

        composeRule.onNodeWithText("Текст").performClick()
        composeRule.waitForIdle()
        val inactiveHeight = composeRule.onNodeWithTag("tv_lyrics_row_1").fetchSemanticsNode().boundsInRoot.height

        np = np.copy(positionMs = 6_000L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_active_1").assertIsDisplayed()
        val activeHeight = composeRule.onNodeWithTag("tv_lyrics_row_1").fetchSemanticsNode().boundsInRoot.height

        assertTrue(
            "Expected stable height for '$borderlineLine', inactive=$inactiveHeight, active=$activeHeight",
            abs(activeHeight - inactiveHeight) < 1f
        )
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun tvLyricsPanelExitsBrowsePauseEarlyWhenPlaybackReachesFocusedRowOrUserReturnsAndHandlesFarReturnWithoutFocusEscape() {
        val lines = (0..39).map { idx -> LyricsLine(startTimeMs = (idx + 1) * 5_000L, text = "Line number $idx") }
        var np by mutableStateOf(
            NowPlayingPayload(
                packageName = "com.skiy.lane",
                title = "Long Karaoke Song",
                artist = "Band",
                mediaKind = MediaKind.MUSIC,
                isPlaying = true,
                positionMs = 6_000L, // activeLineIndex = 0
                durationMs = 240_000L,
                supportsSeek = true
            )
        )
        val lyrics = LyricsPayload(
            trackKey = LrcParser.trackIdentityKey(np),
            status = LyricsStatus.SYNCED,
            source = "LRCLIB",
            lines = lines
        )

        composeRule.setContent {
            TvPlayerScreen(
                state = TvReceiverUiState(
                    isConnected = true,
                    connectedDeviceName = "Phone",
                    nowPlaying = np,
                    lyrics = lyrics
                ),
                palette = TvExpressivePalette.Default,
                artworkBitmap = null,
                onTogglePlayPause = {},
                onNext = {},
                onPrevious = {},
                onOpenHistory = {},
                onOpenDrawer = {},
                onEnableAmbient = {},
                onSeekTo = {},
                playFocusRequester = FocusRequester(),
                shouldRequestFocus = true
            )
        }

        composeRule.onNodeWithText("Текст").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Предыдущий")
            .performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionLeft) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_row_0").assertIsFocused()

        // 1) User browses down then returns with Up back onto active row 0 -> early reset without 4.5s wait
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_row_1").assertIsFocused()
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_row_0").assertIsFocused()

        np = np.copy(positionMs = 11_000L) // active = 1 after only 300ms (<< 4.5s)
        composeRule.mainClock.advanceTimeBy(450L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_row_1").assertIsDisplayed().assertIsFocused()

        // 2) User browses to row 2; playback naturally catches up to row 2 -> early resume tracks onward to row 3 immediately
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_row_2").assertIsFocused()
        np = np.copy(positionMs = 16_000L) // playback arrives at row 2
        composeRule.mainClock.advanceTimeBy(300L)
        composeRule.waitForIdle()
        np = np.copy(positionMs = 21_000L) // advances to row 3 well inside 4.5s window
        composeRule.mainClock.advanceTimeBy(450L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_row_3").assertIsDisplayed().assertIsFocused()

        // 3) Far jump return (focused on row 4, playback at offscreen row 28): outer buttons must NEVER steal focus mid-scroll
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_row_4").assertIsFocused()
        np = np.copy(positionMs = 146_000L) // active = 28 (well offscreen)
        composeRule.mainClock.advanceTimeBy(4_600L)
        repeat(20) {
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.onNodeWithText("Пауза").assertIsNotFocused()
            composeRule.onNodeWithContentDescription("Предыдущий").assertIsNotFocused()
            composeRule.onNodeWithText("Текст").assertIsNotFocused()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_row_28").assertIsDisplayed().assertIsFocused()

        // 4) Click-to-seek without confirmation expires after 900ms window and auto-returns to active row 28
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionUp) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_row_27").assertIsFocused().performClick()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_row_27").assertIsFocused() // still inside 900ms confirmation window

        composeRule.mainClock.advanceTimeBy(600L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_row_28").assertIsDisplayed().assertIsFocused()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun lyricsOffsetChipsNavigateRightToPreviousAndBackPreservesOuterFocus() {
        var backHandledByActivity = 0
        val np = NowPlayingPayload(
            title = "Chip Focus Track",
            artist = "Band",
            isPlaying = true,
            positionMs = 5_000L,
            durationMs = 120_000L,
            supportsSeek = true
        )
        val lyrics = LyricsPayload(
            trackKey = LrcParser.trackIdentityKey(np),
            status = LyricsStatus.SYNCED,
            lines = listOf(LyricsLine(2_000L, "Line 0"), LyricsLine(10_000L, "Line 1"))
        )
        val state = TvReceiverUiState(
            isConnected = true,
            connectedDeviceName = "Phone",
            nowPlaying = np,
            lyrics = lyrics
        )
        composeRule.setContent {
            androidx.activity.compose.BackHandler { backHandledByActivity++ }
            TvPlayerScreen(
                state = state,
                palette = TvExpressivePalette.Default,
                artworkBitmap = null,
                onTogglePlayPause = {},
                onNext = {},
                onPrevious = {},
                onOpenHistory = {},
                onOpenDrawer = {},
                onEnableAmbient = {},
                onSeekTo = {},
                playFocusRequester = FocusRequester(),
                shouldRequestFocus = true
            )
        }

        // Open lyrics panel; focus stays on Текст button (outside TvLyricsPanel)
        composeRule.onNodeWithText("Текст").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_panel").assertIsDisplayed()

        // Offset chips step horizontally -0.5s -> 0.0s -> +0.5s -> Right directly to Previous (skipping seekbar)
        composeRule.onNodeWithTag("tv_lyrics_offset_minus")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_offset_reset").assertIsFocused()
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_offset_plus").assertIsFocused()
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Предыдущий").assertIsFocused()

        // Pressing Back while focus is outside TvLyricsPanel closes panel WITHOUT stealing focus to Play/Pause
        composeRule.onRoot().performKeyInput { pressKey(Key.Back) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_panel").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Предыдущий").assertIsFocused()
        composeRule.onNodeWithText("Пауза").assertIsNotFocused()
        assertEquals(0, backHandledByActivity)

        // Pressing Back while focused on Текст button closes panel WITHOUT stealing focus to Play/Pause
        composeRule.onNodeWithText("Текст").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_panel").assertIsDisplayed()
        composeRule.onNodeWithText("Текст")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
        composeRule.onRoot().performKeyInput { pressKey(Key.Back) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_panel").assertDoesNotExist()
        composeRule.onNodeWithText("Текст").assertIsFocused()
        composeRule.onNodeWithText("Пауза").assertIsNotFocused()

        // Pressing Back while focused INSIDE TvLyricsPanel restores focus to Play/Pause
        composeRule.onNodeWithText("Текст").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_row_0")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
        composeRule.onRoot().performKeyInput { pressKey(Key.Back) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_panel").assertDoesNotExist()
        composeRule.onNodeWithText("Пауза").assertIsFocused()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun tvLyricsOffsetChipsNavigateDownToLyricsListAndUpBackAcrossSeekStatesAndScrolledList() {
        var canSeek by mutableStateOf(true)
        var positionMs by mutableStateOf(2_000L) // activeLineIndex = 0
        val lines = (0..29).map { idx -> LyricsLine(startTimeMs = (idx + 1) * 2_000L, text = "Dpad lyric row $idx") }
        val baseNp = NowPlayingPayload(
            packageName = "com.skiy.lane",
            title = "Offset Chip Dpad",
            artist = "Band",
            mediaKind = MediaKind.MUSIC,
            isPlaying = false,
            positionMs = positionMs,
            durationMs = 120_000L,
            supportsSeek = true
        )
        val lyrics = LyricsPayload(
            trackKey = LrcParser.trackIdentityKey(baseNp),
            status = LyricsStatus.SYNCED,
            source = "LRCLIB",
            lines = lines
        )

        composeRule.setContent {
            TvPlayerScreen(
                state = TvReceiverUiState(
                    isConnected = true,
                    connectedDeviceName = "Phone",
                    nowPlaying = baseNp.copy(positionMs = positionMs, supportsSeek = canSeek),
                    lyrics = lyrics
                ),
                palette = TvExpressivePalette.Default,
                artworkBitmap = null,
                onTogglePlayPause = {},
                onNext = {},
                onPrevious = {},
                onOpenHistory = {},
                onOpenDrawer = {},
                onEnableAmbient = {},
                onSeekTo = {},
                playFocusRequester = FocusRequester(),
                shouldRequestFocus = true
            )
        }

        composeRule.onNodeWithText("Текст").performClick()
        composeRule.waitForIdle()
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }

        val chipTags = listOf("tv_lyrics_offset_minus", "tv_lyrics_offset_reset", "tv_lyrics_offset_plus")

        // 1) canSeek = true, at top (row 0 active): DirectionDown from ALL 3 chips enters tv_lyrics_row_0; DirectionUp returns to chips
        for (chipTag in chipTags) {
            composeRule.onNodeWithTag(chipTag)
                .performSemanticsAction(SemanticsActions.RequestFocus)
                .assertIsFocused()
            composeRule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("tv_lyrics_row_0").assertIsFocused()
            composeRule.onRoot().performKeyInput { pressKey(Key.DirectionUp) }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(chipTag).assertIsFocused()
        }

        // 2) Right from +0.5s chip still jumps directly to Previous
        composeRule.onNodeWithTag("tv_lyrics_offset_plus")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Предыдущий").assertIsFocused()

        // 3) canSeek = false: DirectionDown from ALL 3 chips still enters tv_lyrics_row_0 and DirectionUp returns to chips
        canSeek = false
        composeRule.waitForIdle()
        for (chipTag in chipTags) {
            composeRule.onNodeWithTag(chipTag)
                .performSemanticsAction(SemanticsActions.RequestFocus)
                .assertIsFocused()
            composeRule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("tv_lyrics_row_0").assertIsFocused()
            composeRule.onRoot().performKeyInput { pressKey(Key.DirectionUp) }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(chipTag).assertIsFocused()
        }

        // 4) Scrolled list (activeLineIndex = 18 off-top-scrolled): DirectionDown from each chip targets active row 18
        canSeek = true
        positionMs = 38_500L // active = 18
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_row_18").assertIsDisplayed()
        for (chipTag in chipTags) {
            composeRule.onNodeWithTag(chipTag)
                .performSemanticsAction(SemanticsActions.RequestFocus)
                .assertIsFocused()
            composeRule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("tv_lyrics_row_18").assertIsFocused()
        }

        // 5) Manually scrolled down when activeLineIndex = 0 (off-screen above): DirectionDown lands on a visible composed row
        positionMs = 2_000L // active = 0
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_row_0").performSemanticsAction(SemanticsActions.RequestFocus)
        repeat(16) {
            composeRule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
            composeRule.waitForIdle()
        }
        composeRule.onNodeWithTag("tv_lyrics_row_16").assertIsFocused().assertIsDisplayed()
        composeRule.onNodeWithTag("tv_lyrics_offset_reset")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.waitForIdle()
        // Any composed visible row (e.g. first visible row in 10..20) must hold focus; row 0 (off-screen) must not steal or drop focus
        val anyVisibleRowFocused = (10..22).any { idx ->
            runCatching {
                composeRule.onNodeWithTag("tv_lyrics_row_$idx").assertIsFocused()
                true
            }.getOrDefault(false)
        }
        assertTrue("Expected DirectionDown from chip to land on a visible composed tv_lyrics_row_* when active row is off-screen", anyVisibleRowFocused)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun tvLyricsOffsetChipsSkipBottomClippedActiveRowUnderFade() {
        var positionMs by mutableStateOf(6_000L) // activeLineIndex = 0
        val lines = (0..24).map { idx ->
            val extra = if (idx == 0) " opening line" else " lyric line $idx with extra words"
            LyricsLine(startTimeMs = (idx + 1) * 5_000L, text = "Row $idx$extra")
        }
        val baseNp = NowPlayingPayload(
            packageName = "com.skiy.lane",
            title = "Clipped Active Row",
            artist = "Band",
            mediaKind = MediaKind.MUSIC,
            isPlaying = false,
            positionMs = positionMs,
            durationMs = 150_000L,
            supportsSeek = true
        )
        val lyrics = LyricsPayload(
            trackKey = LrcParser.trackIdentityKey(baseNp),
            status = LyricsStatus.SYNCED,
            source = "LRCLIB",
            lines = lines
        )

        composeRule.setContent {
            TvPlayerScreen(
                state = TvReceiverUiState(
                    isConnected = true,
                    connectedDeviceName = "Phone",
                    nowPlaying = baseNp.copy(positionMs = positionMs),
                    lyrics = lyrics
                ),
                palette = TvExpressivePalette.Default,
                artworkBitmap = null,
                onTogglePlayPause = {},
                onNext = {},
                onPrevious = {},
                onOpenHistory = {},
                onOpenDrawer = {},
                onEnableAmbient = {},
                onSeekTo = {},
                playFocusRequester = FocusRequester(),
                shouldRequestFocus = true
            )
        }

        composeRule.onNodeWithText("Текст").performClick()
        composeRule.waitForIdle()
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }

        // Pause auto-scroll near the top by manually browsing down from row 0 -> row 1
        composeRule.onNodeWithTag("tv_lyrics_row_0")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_row_1").assertIsFocused()

        val listBounds = composeRule.onNodeWithTag("tv_lyrics_list").fetchSemanticsNode().boundsInRoot
        val bottomPaddingPx = with(composeRule.density) { 52.dp.toPx() }
        val usableBottomRoot = listBounds.bottom - bottomPaddingPx
        var clippedIdx = (2..15).firstOrNull { idx ->
            runCatching {
                val b = composeRule.onNodeWithTag("tv_lyrics_row_$idx").fetchSemanticsNode().boundsInRoot
                b.top < usableBottomRoot - 2f && b.bottom > usableBottomRoot + 2f
            }.getOrDefault(false)
        }
        if (clippedIdx == null) {
            // One extra browse step can shift items slightly if needed, or scroll down until a row straddles usableBottomRoot
            for (step in 0..3) {
                composeRule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
                composeRule.waitForIdle()
                clippedIdx = (2..18).firstOrNull { idx ->
                    runCatching {
                        val b = composeRule.onNodeWithTag("tv_lyrics_row_$idx").fetchSemanticsNode().boundsInRoot
                        b.top < usableBottomRoot - 2f && b.bottom > usableBottomRoot + 2f
                    }.getOrDefault(false)
                }
                if (clippedIdx != null) break
            }
        }
        assertTrue("Test setup expected a row straddling bottom 52dp fade boundary ($usableBottomRoot)", clippedIdx != null)

        // Make the bottom-clipped row active while manualBrowsePaused keeps it pinned under the bottom fade
        positionMs = (clippedIdx!! + 1) * 5_000L + 1_000L
        composeRule.waitForIdle()

        val topPaddingPx = with(composeRule.density) { 24.dp.toPx() }
        val cleanVisibleIdx = (0 until clippedIdx).first { idx ->
            val b = composeRule.onNodeWithTag("tv_lyrics_row_$idx").fetchSemanticsNode().boundsInRoot
            b.top >= listBounds.top + topPaddingPx - 1f && b.bottom <= usableBottomRoot + 1f
        }

        for (chipTag in listOf("tv_lyrics_offset_minus", "tv_lyrics_offset_reset", "tv_lyrics_offset_plus")) {
            composeRule.onNodeWithTag(chipTag)
                .performSemanticsAction(SemanticsActions.RequestFocus)
                .assertIsFocused()
            composeRule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("tv_lyrics_row_$clippedIdx").assertIsNotFocused()
            composeRule.onNodeWithTag("tv_lyrics_row_$cleanVisibleIdx").assertIsFocused()
        }
    }

    @Test
    fun tvLyricsPanelInitialOpenMidTrackPositionsActiveRowAndProtectsFinalRows() {
        val lines = (0..29).map { idx ->
            LyricsLine(
                startTimeMs = (idx + 1) * 3_000L,
                text = "Line $idx with readable lyric text for TV screen"
            )
        }
        var positionMs by mutableStateOf(52_000L) // activeLineIndex = 16
        val baseNp = NowPlayingPayload(
            packageName = "com.skiy.lane",
            title = "Mid Track Open",
            artist = "Band",
            mediaKind = MediaKind.MUSIC,
            isPlaying = false,
            positionMs = positionMs,
            durationMs = 120_000L,
            supportsSeek = true
        )
        val lyrics = LyricsPayload(
            trackKey = LrcParser.trackIdentityKey(baseNp),
            status = LyricsStatus.SYNCED,
            source = "LRCLIB",
            lines = lines
        )

        composeRule.setContent {
            TvPlayerScreen(
                state = TvReceiverUiState(
                    isConnected = true,
                    connectedDeviceName = "Phone",
                    nowPlaying = baseNp.copy(positionMs = positionMs),
                    lyrics = lyrics
                ),
                palette = TvExpressivePalette.Default,
                artworkBitmap = null,
                onTogglePlayPause = {},
                onNext = {},
                onPrevious = {},
                onOpenHistory = {},
                onOpenDrawer = {},
                onEnableAmbient = {},
                onSeekTo = {},
                playFocusRequester = FocusRequester(),
                shouldRequestFocus = false
            )
        }

        // Open lyrics mid-track -> row 16 must immediately appear in working zone ~28-35% without clipping
        composeRule.onNodeWithText("Текст").performClick()
        composeRule.waitForIdle()
        val listBounds = composeRule.onNodeWithTag("tv_lyrics_list").fetchSemanticsNode().boundsInRoot
        val row16Bounds = composeRule.onNodeWithTag("tv_lyrics_row_16").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val frac16 = (row16Bounds.top - listBounds.top) / listBounds.height.coerceAtLeast(1f)
        assertTrue(
            "Expected mid-track open row 16 inside working zone 0.18..0.40, was $frac16",
            frac16 in 0.18f..0.40f
        )
        assertTrue(row16Bounds.top >= listBounds.top + 8f)
        assertTrue(row16Bounds.bottom <= listBounds.bottom - 8f)

        // Advance to very last line (index 29) -> must be completely visible with comfortable bottom contentPadding
        positionMs = 95_000L
        composeRule.waitForIdle()
        val row29Bounds = composeRule.onNodeWithTag("tv_lyrics_row_29").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expected last row 29 bottom (${row29Bounds.bottom}) comfortably above list bottom (${listBounds.bottom})",
            row29Bounds.bottom <= listBounds.bottom - 16f
        )
        assertTrue(row29Bounds.top >= listBounds.top + 16f)
    }

    @Test
    fun tvPlayerScreenPaletteCrossfadeDoesNotRecomposeRootOrCoverDuringAnimation() {
        val p1 = TvExpressivePalette(
            glowPrimary = Color(0xFFB3261E),
            glowSecondary = Color(0xFF6750A4),
            accent = Color(0xFFD0BCFF),
            onAccent = Color(0xFF1A1124),
            surfaceCard = Color(0xFF1B1922)
        )
        val p2 = TvExpressivePalette(
            glowPrimary = Color(0xFF006D77),
            glowSecondary = Color(0xFF1D3557),
            accent = Color(0xFF83C5BE),
            onAccent = Color(0xFF081C1D),
            surfaceCard = Color(0xFF172125)
        )
        var activePalette by mutableStateOf(p1)
        val state = TvReceiverUiState(
            isConnected = true,
            connectedDeviceName = "Phone",
            nowPlaying = NowPlayingPayload(
                title = "Palette Crossfade Song",
                artist = "Band",
                mediaKind = MediaKind.MUSIC,
                isPlaying = false,
                positionMs = 15_000L,
                durationMs = 180_000L
            )
        )

        composeRule.setContent {
            TvPlayerScreen(
                state = state,
                palette = activePalette,
                artworkBitmap = null,
                onTogglePlayPause = {},
                onNext = {},
                onPrevious = {},
                onOpenHistory = {},
                onOpenDrawer = {},
                onEnableAmbient = {},
                playFocusRequester = FocusRequester(),
                shouldRequestFocus = false
            )
        }
        composeRule.waitForIdle()

        activePalette = p2
        // Let LaunchedEffect(palette) start the 600ms Animatable transition
        composeRule.mainClock.advanceTimeBy(48L)
        val rootAfterStart = com.ilya.tvstream.receiver.ui.tvPlayerRecompositionCountForTest
        val coverAfterStart = com.ilya.tvstream.receiver.ui.tvCoverRecompositionCountForTest

        // Step across all remaining frames of the 600ms palette crossfade: root & cover panel must do ZERO recompositions
        repeat(35) {
            composeRule.mainClock.advanceTimeBy(16L)
        }
        assertEquals(
            "TvPlayerScreen root must not recompose during draw-phase palette crossfade frames",
            rootAfterStart,
            com.ilya.tvstream.receiver.ui.tvPlayerRecompositionCountForTest
        )
        assertEquals(
            "CoverArtworkPanel must not recompose or recreate gradient shaders during palette crossfade frames",
            coverAfterStart,
            com.ilya.tvstream.receiver.ui.tvCoverRecompositionCountForTest
        )
        composeRule.waitForIdle()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun tvLyricsPanelResetsScrollToTopOnTrackSwitchIntoIntroAndPlainModeAndSkipsClippedTopRow() {
        val linesA = (0..29).map { idx -> LyricsLine(startTimeMs = (idx + 1) * 3_000L, text = "Track A row $idx") }
        val linesB = (0..29).map { idx -> LyricsLine(startTimeMs = 15_000L + idx * 3_000L, text = "Track B row $idx") }
        val npA = NowPlayingPayload(
            packageName = "com.skiy.lane",
            title = "Song One",
            artist = "Band",
            mediaKind = MediaKind.MUSIC,
            isPlaying = false,
            positionMs = 64_000L, // row 20
            durationMs = 150_000L,
            supportsSeek = true
        )
        val npB = npA.copy(title = "Song Two", positionMs = 1_000L) // intro before 15_000ms -> activeLineIndex = -1
        val npC = npA.copy(title = "Song Three", positionMs = 1_000L)

        var currentNp by mutableStateOf(npA)
        var currentLyrics by mutableStateOf(
            LyricsPayload(
                trackKey = LrcParser.trackIdentityKey(npA),
                status = LyricsStatus.SYNCED,
                source = "LRCLIB",
                lines = linesA
            )
        )

        composeRule.setContent {
            TvPlayerScreen(
                state = TvReceiverUiState(
                    isConnected = true,
                    connectedDeviceName = "Phone",
                    nowPlaying = currentNp,
                    lyrics = currentLyrics
                ),
                palette = TvExpressivePalette.Default,
                artworkBitmap = null,
                onTogglePlayPause = {},
                onNext = {},
                onPrevious = {},
                onOpenHistory = {},
                onOpenDrawer = {},
                onEnableAmbient = {},
                onSeekTo = {},
                playFocusRequester = FocusRequester(),
                shouldRequestFocus = true
            )
        }

        // Open lyrics on Song One at row 20
        composeRule.onNodeWithText("Текст").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_row_20").assertIsDisplayed()

        // Skip to Song Two during intro (activeLineIndex == -1): list MUST reset to row 0 immediately
        currentNp = npB
        currentLyrics = LyricsPayload(
            trackKey = LrcParser.trackIdentityKey(npB),
            status = LyricsStatus.SYNCED,
            source = "LRCLIB",
            lines = linesB
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_row_0").assertIsDisplayed()

        // Scroll Song Two down manually so row 0 is off/clipped and test DirectionDown from chip -> never hits clipped top sliver
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithTag("tv_lyrics_offset_minus")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_row_0").assertIsFocused()
        repeat(15) {
            composeRule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
            composeRule.waitForIdle()
        }
        composeRule.onNodeWithTag("tv_lyrics_offset_plus")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.waitForIdle()
        val listBounds = composeRule.onNodeWithTag("tv_lyrics_list").fetchSemanticsNode().boundsInRoot
        val focusedIdx = (0..29).firstOrNull { idx ->
            runCatching {
                composeRule.onNodeWithTag("tv_lyrics_row_$idx").assertIsFocused()
                true
            }.getOrDefault(false)
        }
        assertTrue("Expected DirectionDown from chip to focus a visible row", focusedIdx != null)
        val landedBounds = composeRule.onNodeWithTag("tv_lyrics_row_$focusedIdx").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expected landed row $focusedIdx to sit below list top (${landedBounds.top} >= ${listBounds.top})",
            landedBounds.top >= listBounds.top - 1f
        )

        // Skip to Song Three (PLAIN lyrics with 6 lines while list was previously scrolled to ~15): MUST reset to row 0 and allow focus!
        currentNp = npC
        currentLyrics = LyricsPayload(
            trackKey = LrcParser.trackIdentityKey(npC),
            status = LyricsStatus.PLAIN,
            source = "LRCLIB",
            plainText = (0..5).joinToString("\n") { "Plain track line $it" }
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_plain_row_0").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Предыдущий")
            .performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionLeft) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_plain_row_0").assertIsFocused()
    }

    @Test
    fun tvLyricsPanelAutoScrollsSmoothlyAfterLoadingToSyncedTransitionWithSameTrackKey() {
        val lines = (0..29).map { idx ->
            LyricsLine(startTimeMs = (idx + 1) * 3_000L, text = "Synced row $idx")
        }
        val baseNp = NowPlayingPayload(
            packageName = "ru.yandex.music",
            title = "Same Track Key",
            artist = "Band",
            mediaKind = MediaKind.MUSIC,
            isPlaying = false,
            positionMs = 42_000L,
            durationMs = 150_000L,
            supportsSeek = true
        )
        val sameTrackKey = LrcParser.trackIdentityKey(baseNp)
        var positionMs by mutableStateOf(42_000L) // row 13
        var currentLyrics by mutableStateOf(
            LyricsPayload(
                trackKey = sameTrackKey,
                status = LyricsStatus.LOADING,
                source = "LRCLIB"
            )
        )

        composeRule.setContent {
            TvPlayerScreen(
                state = TvReceiverUiState(
                    isConnected = true,
                    connectedDeviceName = "Phone",
                    nowPlaying = baseNp.copy(positionMs = positionMs),
                    lyrics = currentLyrics
                ),
                palette = TvExpressivePalette.Default,
                artworkBitmap = null,
                onTogglePlayPause = {},
                onNext = {},
                onPrevious = {},
                onOpenHistory = {},
                onOpenDrawer = {},
                onEnableAmbient = {},
                onSeekTo = {},
                playFocusRequester = FocusRequester(),
                shouldRequestFocus = false
            )
        }

        // Open lyrics while status is LOADING (before SYNCED arrives with the SAME trackKey)
        composeRule.onNodeWithText("Текст").performClick()
        composeRule.waitForIdle()

        // LRCLIB resolves -> status switches LOADING -> SYNCED with the exact same trackKey
        currentLyrics = LyricsPayload(
            trackKey = sameTrackKey,
            status = LyricsStatus.SYNCED,
            source = "LRCLIB",
            lines = lines
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_row_13").assertIsDisplayed()

        // Step across subsequent lines within <2s (far shorter than 4500ms manualBrowsePaused cooldown)
        for (nextPos in listOf(45_000L, 48_000L, 51_000L, 54_000L, 66_000L)) {
            positionMs = nextPos
            composeRule.mainClock.advanceTimeBy(160L)
        }
        composeRule.waitForIdle()

        val listBounds = composeRule.onNodeWithTag("tv_lyrics_list").fetchSemanticsNode().boundsInRoot
        val row21Bounds = composeRule.onNodeWithTag("tv_lyrics_row_21").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val frac21 = (row21Bounds.top - listBounds.top) / listBounds.height.coerceAtLeast(1f)
        assertTrue(
            "Expected auto-scroll to keep following row 21 into working zone (0.15..0.48), was $frac21",
            frac21 in 0.15f..0.48f
        )
    }

    @Test
    fun tvLyricsPanelCancellingFarJumpDoesNotClobberNextScrollProgrammaticFlag() {
        val lines = (0..29).map { idx ->
            LyricsLine(startTimeMs = (idx + 1) * 3_000L, text = "Jump line $idx")
        }
        val baseNp = NowPlayingPayload(
            packageName = "ru.yandex.music",
            title = "Far Jump Track",
            artist = "Band",
            mediaKind = MediaKind.MUSIC,
            isPlaying = false,
            positionMs = 3_000L,
            durationMs = 150_000L,
            supportsSeek = true
        )
        var positionMs by mutableStateOf(3_000L) // row 0
        val lyrics = LyricsPayload(
            trackKey = LrcParser.trackIdentityKey(baseNp),
            status = LyricsStatus.SYNCED,
            source = "LRCLIB",
            lines = lines
        )

        composeRule.setContent {
            TvPlayerScreen(
                state = TvReceiverUiState(
                    isConnected = true,
                    connectedDeviceName = "Phone",
                    nowPlaying = baseNp.copy(positionMs = positionMs),
                    lyrics = lyrics
                ),
                palette = TvExpressivePalette.Default,
                artworkBitmap = null,
                onTogglePlayPause = {},
                onNext = {},
                onPrevious = {},
                onOpenHistory = {},
                onOpenDrawer = {},
                onEnableAmbient = {},
                onSeekTo = {},
                playFocusRequester = FocusRequester(),
                shouldRequestFocus = false
            )
        }

        composeRule.onNodeWithText("Текст").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_row_0").assertIsDisplayed()

        // Trigger first far jump to row 14 and cancel it mid-flight with a second far jump to row 27
        positionMs = 45_000L
        composeRule.mainClock.advanceTimeBy(48L)
        positionMs = 84_000L
        composeRule.mainClock.advanceTimeBy(700L)
        composeRule.waitForIdle()

        // Must land on row 27 AND immediately follow row 28 without tripping false manualBrowsePaused
        composeRule.onNodeWithTag("tv_lyrics_row_27").assertIsDisplayed()
        positionMs = 87_000L
        composeRule.mainClock.advanceTimeBy(600L)
        composeRule.waitForIdle()
        val listBounds = composeRule.onNodeWithTag("tv_lyrics_list").fetchSemanticsNode().boundsInRoot
        val row28Bounds = composeRule.onNodeWithTag("tv_lyrics_row_28").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(row28Bounds.bottom <= listBounds.bottom - 12f)
        assertTrue(row28Bounds.top >= listBounds.top + 12f)
    }

    @Test
    fun tvLyricsPanelScrollsBackToTopWhenSeekingIntoIntroOnSameTrack() {
        val lines = (0..29).map { idx ->
            LyricsLine(startTimeMs = 15_000L + idx * 3_000L, text = "Intro seek line $idx")
        }
        val baseNp = NowPlayingPayload(
            packageName = "ru.yandex.music",
            title = "Intro Seek Song",
            artist = "Band",
            mediaKind = MediaKind.MUSIC,
            isPlaying = false,
            positionMs = 75_000L, // row 20
            durationMs = 150_000L,
            supportsSeek = true
        )
        var positionMs by mutableStateOf(75_000L)
        val lyrics = LyricsPayload(
            trackKey = LrcParser.trackIdentityKey(baseNp),
            status = LyricsStatus.SYNCED,
            source = "LRCLIB",
            lines = lines
        )

        composeRule.setContent {
            TvPlayerScreen(
                state = TvReceiverUiState(
                    isConnected = true,
                    connectedDeviceName = "Phone",
                    nowPlaying = baseNp.copy(positionMs = positionMs),
                    lyrics = lyrics
                ),
                palette = TvExpressivePalette.Default,
                artworkBitmap = null,
                onTogglePlayPause = {},
                onNext = {},
                onPrevious = {},
                onOpenHistory = {},
                onOpenDrawer = {},
                onEnableAmbient = {},
                onSeekTo = {},
                playFocusRequester = FocusRequester(),
                shouldRequestFocus = false
            )
        }

        composeRule.onNodeWithText("Текст").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_row_20").assertIsDisplayed()

        // Seek back into song intro (activeLineIndex == -1) on the SAME track -> must return smoothly to row 0
        positionMs = 1_000L
        composeRule.mainClock.advanceTimeBy(800L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_lyrics_row_0").assertIsDisplayed()
    }

    @Test
    fun tvPlayerScreenPaletteSpectrumAndLyricHighlightAvoidFrameRateRecompositions() {
        val p1 = TvExpressivePalette(
            glowPrimary = Color(0xFFB3261E),
            glowSecondary = Color(0xFF6750A4),
            accent = Color(0xFFD0BCFF),
            onAccent = Color(0xFF1A1124),
            surfaceCard = Color(0xFF1B1922)
        )
        val p2 = TvExpressivePalette(
            glowPrimary = Color(0xFF006D77),
            glowSecondary = Color(0xFF1D3557),
            accent = Color(0xFF83C5BE),
            onAccent = Color(0xFF081C1D),
            surfaceCard = Color(0xFF172125)
        )
        val lines = (0..12).map { idx ->
            LyricsLine(startTimeMs = (idx + 1) * 3_000L, text = "Zero recompose line $idx")
        }
        val baseNp = NowPlayingPayload(
            title = "Perf Track",
            artist = "Band",
            mediaKind = MediaKind.MUSIC,
            isPlaying = false,
            positionMs = 3_000L,
            durationMs = 180_000L
        )
        var activePalette by mutableStateOf(p1)
        var positionMs by mutableStateOf(3_000L)
        var liveBars by mutableStateOf(listOf(0.2f, 0.4f, 0.6f, 0.5f))
        val lyrics = LyricsPayload(
            trackKey = LrcParser.trackIdentityKey(baseNp),
            status = LyricsStatus.SYNCED,
            source = "LRCLIB",
            lines = lines
        )

        composeRule.setContent {
            TvPlayerScreen(
                state = TvReceiverUiState(
                    isConnected = true,
                    connectedDeviceName = "Phone",
                    nowPlaying = baseNp.copy(positionMs = positionMs),
                    lyrics = lyrics
                ),
                palette = activePalette,
                artworkBitmap = null,
                onTogglePlayPause = {},
                onNext = {},
                onPrevious = {},
                onOpenHistory = {},
                onOpenDrawer = {},
                onEnableAmbient = {},
                playFocusRequester = FocusRequester(),
                shouldRequestFocus = false,
                spectrumBarsProvider = { liveBars }
            )
        }
        composeRule.onNodeWithText("Текст").performClick()
        composeRule.waitForIdle()

        // 1. 10 Hz spectrum updates via spectrumBarsProvider must cause ZERO recompositions anywhere
        val rootBeforeSpec = com.ilya.tvstream.receiver.ui.tvPlayerRecompositionCountForTest
        val headerBeforeSpec = com.ilya.tvstream.receiver.ui.tvHeaderRecompositionCountForTest
        val transportBeforeSpec = com.ilya.tvstream.receiver.ui.tvTransportRecompositionCountForTest
        val lyricsBeforeSpec = com.ilya.tvstream.receiver.ui.tvLyricsPanelRecompositionCountForTest
        repeat(8) { tick ->
            liveBars = listOf((tick % 5) * 0.2f, 0.5f, 0.8f, 0.3f)
            composeRule.mainClock.advanceTimeBy(100L)
        }
        assertEquals(rootBeforeSpec, com.ilya.tvstream.receiver.ui.tvPlayerRecompositionCountForTest)
        assertEquals(headerBeforeSpec, com.ilya.tvstream.receiver.ui.tvHeaderRecompositionCountForTest)
        assertEquals(transportBeforeSpec, com.ilya.tvstream.receiver.ui.tvTransportRecompositionCountForTest)
        assertEquals(lyricsBeforeSpec, com.ilya.tvstream.receiver.ui.tvLyricsPanelRecompositionCountForTest)

        // 2. 600ms palette crossfade must cause ZERO recompositions in root & ALL children (including TvLyricsPanel & rows)
        activePalette = p2
        composeRule.mainClock.advanceTimeBy(48L)
        val rootAtPalStart = com.ilya.tvstream.receiver.ui.tvPlayerRecompositionCountForTest
        val coverAtPalStart = com.ilya.tvstream.receiver.ui.tvCoverRecompositionCountForTest
        val headerAtPalStart = com.ilya.tvstream.receiver.ui.tvHeaderRecompositionCountForTest
        val timelineAtPalStart = com.ilya.tvstream.receiver.ui.tvTimelineRecompositionCountForTest
        val transportAtPalStart = com.ilya.tvstream.receiver.ui.tvTransportRecompositionCountForTest
        val chipsAtPalStart = com.ilya.tvstream.receiver.ui.tvStatusChipsRecompositionCountForTest
        val lyricsAtPalStart = com.ilya.tvstream.receiver.ui.tvLyricsPanelRecompositionCountForTest
        val rowsAtPalStart = com.ilya.tvstream.receiver.ui.tvSyncedRowRecompositionCountForTest

        repeat(35) {
            composeRule.mainClock.advanceTimeBy(16L)
        }
        assertEquals(rootAtPalStart, com.ilya.tvstream.receiver.ui.tvPlayerRecompositionCountForTest)
        assertEquals(coverAtPalStart, com.ilya.tvstream.receiver.ui.tvCoverRecompositionCountForTest)
        assertEquals(headerAtPalStart, com.ilya.tvstream.receiver.ui.tvHeaderRecompositionCountForTest)
        assertEquals(timelineAtPalStart, com.ilya.tvstream.receiver.ui.tvTimelineRecompositionCountForTest)
        assertEquals(transportAtPalStart, com.ilya.tvstream.receiver.ui.tvTransportRecompositionCountForTest)
        assertEquals(chipsAtPalStart, com.ilya.tvstream.receiver.ui.tvStatusChipsRecompositionCountForTest)
        assertEquals(lyricsAtPalStart, com.ilya.tvstream.receiver.ui.tvLyricsPanelRecompositionCountForTest)
        assertEquals(rowsAtPalStart, com.ilya.tvstream.receiver.ui.tvSyncedRowRecompositionCountForTest)

        // 3. Lyric active-row highlight swap must recompose at transition ONCE and then ZERO times during 220ms color/scale animation
        positionMs = 6_000L // row 0 -> row 1
        composeRule.mainClock.advanceTimeBy(32L)
        val rowsDuringHighlightAnim = com.ilya.tvstream.receiver.ui.tvSyncedRowRecompositionCountForTest
        repeat(15) {
            composeRule.mainClock.advanceTimeBy(16L)
        }
        assertEquals(rowsDuringHighlightAnim, com.ilya.tvstream.receiver.ui.tvSyncedRowRecompositionCountForTest)
        composeRule.waitForIdle()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun tvPlayerScreenSeekHoldSurvivesOptimisticEchoAndStaleUpdateWhileTickingSmoothly() {
        var fakeElapsedMs = 10_000L
        var npState by mutableStateOf(
            NowPlayingPayload(
                title = "Smooth Seek",
                artist = "Band",
                isPlaying = true,
                durationMs = 200_000L,
                positionMs = 40_000L,
                updatedAtRealtimeMs = fakeElapsedMs,
                supportsSeek = true
            )
        )
        val seekCalls = mutableListOf<Long>()

        composeRule.setContent {
            TvPlayerScreen(
                state = TvReceiverUiState(
                    isConnected = true,
                    connectedDeviceName = "Phone A",
                    nowPlaying = npState
                ),
                palette = TvExpressivePalette.Default,
                artworkBitmap = null,
                onTogglePlayPause = {},
                onNext = {},
                onPrevious = {},
                onOpenHistory = {},
                onOpenDrawer = {},
                onEnableAmbient = {},
                onSeekTo = { target ->
                    seekCalls += target
                    // Mimic coordinator's immediate optimistic update
                    npState = npState.copy(
                        positionMs = target,
                        updatedAtRealtimeMs = fakeElapsedMs
                    )
                },
                playFocusRequester = FocusRequester(),
                shouldRequestFocus = false,
                elapsedClockMs = { fakeElapsedMs }
            )
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tv_timeline_scrubber").performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onNodeWithTag("tv_timeline_scrubber").assertIsFocused()
        composeRule.onRoot().performKeyInput {
            pressKey(Key.DirectionRight)
            pressKey(Key.DirectionRight)
            pressKey(Key.DirectionRight)
            pressKey(Key.DirectionCenter)
        }
        composeRule.waitForIdle()
        assertEquals(1, seekCalls.size)
        val soughtMs = seekCalls.single()
        assertTrue("Expected forward seek >= 100s, got $soughtMs", soughtMs >= 100_000L)
        val expectedInitialLabel = com.ilya.tvstream.receiver.ui.TvPlaybackFormatter.formatTimestampMs(soughtMs)
        composeRule.onNodeWithText(expectedInitialLabel).assertIsDisplayed()

        composeRule.mainClock.autoAdvance = false
        try {
            // 1. Even AFTER optimistic echo arrived (which updated nowPlaying.positionMs=soughtMs),
            //    a stale pre-seek snapshot arriving 120ms later MUST NOT cause bounce back to 00:40!
            fakeElapsedMs += 120L
            composeRule.mainClock.advanceTimeBy(120L)
            npState = npState.copy(
                positionMs = 40_200L,
                updatedAtRealtimeMs = fakeElapsedMs
            )
            composeRule.mainClock.advanceTimeBy(32L)
            composeRule.onNodeWithText("00:40").assertDoesNotExist()
            composeRule.onNodeWithText(expectedInitialLabel).assertIsDisplayed()

            // 2. While holding against stale updates (< 1500ms) and isPlaying=true, displayed position keeps ticking smoothly past initial target
            repeat(2) {
                fakeElapsedMs += 520L
                composeRule.mainClock.advanceTimeBy(520L)
            }
            composeRule.mainClock.advanceTimeBy(32L)
            val expectedAdvancedLabel = com.ilya.tvstream.receiver.ui.TvPlaybackFormatter.formatTimestampMs(soughtMs + 1_000L)
            composeRule.onNodeWithText(expectedAdvancedLabel).assertIsDisplayed()
            composeRule.onNodeWithText("00:40").assertDoesNotExist()
            composeRule.onNodeWithText("00:41").assertDoesNotExist()

            // 3. Once the 1500ms hold expires without confirmation (simulating rejected seek), position reverts
            fakeElapsedMs += 450L
            composeRule.mainClock.advanceTimeBy(450L)
            composeRule.onNodeWithText("00:41").assertIsDisplayed()
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun quickSettingsDrawerAndHistoryInheritUnifiedTypographyScaleAndTnumWithoutClipping() {
        fun layoutForText(nodeText: String, substring: Boolean = false): androidx.compose.ui.text.TextLayoutResult {
            val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            composeRule.onNodeWithText(nodeText, substring = substring, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { fn -> fn(results) }
            return results.single()
        }

        val customFamily = androidx.compose.ui.text.font.FontFamily.Monospace
        var mode by mutableStateOf("drawer_default")
        composeRule.setContent {
            com.ilya.tvstream.receiver.ui.WaveBridgeTvTheme {
                when (mode) {
                    "drawer_default" -> QuickSettingsDrawer(
                        state = TvReceiverUiState(
                            isConnected = true,
                            volumeMode = TvVolumeMode.SYSTEM,
                            volumePercent = 90,
                            systemVolumeFixed = true,
                            bitrateKbps = 192,
                            diagnostics = TvDiagnosticsUi(
                                transportName = "LAN TCP",
                                jitterBufferMs = 45,
                                targetBufferMs = 60,
                                rttMs = 3
                            )
                        ),
                        palette = TvExpressivePalette.Default,
                        onSelectEq = {},
                        onSelectLatency = {},
                        onToggleNightDrc = {},
                        onToggleLoudness = {},
                        onTogglePureOled = {},
                        onToggleToslinkKeepAlive = {},
                        onSetSleepTimer = {},
                        onEnableAmbient = {},
                        onClose = {}
                    )
                    else -> androidx.compose.runtime.CompositionLocalProvider(
                        androidx.compose.material3.LocalTextStyle provides androidx.compose.material3.LocalTextStyle.current.copy(
                            fontFamily = customFamily
                        )
                    ) {
                        HistoryOverlay(
                            history = listOf(
                                HistoryEntry("Night Drive", "Kavinsky", "Spotify", MediaKind.MUSIC, 1_700_000_000_000L)
                            ),
                            palette = TvExpressivePalette.Default,
                            onClose = {}
                        )
                    }
                }
            }
        }

        // Verify strict 4-level typography hierarchy & tnum without clipping
        val titleLayout = layoutForText("Настройки WaveBridge")
        val sectionLayout = layoutForText("Эквалайзер")
        val itemLayout = layoutForText("Оригинал", substring = true)
        val chipLayout = layoutForText("Lossless")
        val sleepChipLayout = layoutForText("15 мин")
        val volumeModeLayout = layoutForText("Поток (dB)")
        val systemModeLayout = layoutForText("Система ТВ")
        val volumePercentLayout = layoutForText("90%")

        assertEquals(20f, titleLayout.layoutInput.style.fontSize.value, 0.1f)
        assertEquals(13f, sectionLayout.layoutInput.style.fontSize.value, 0.1f)
        assertEquals(16f, volumePercentLayout.layoutInput.style.fontSize.value, 0.1f)
        assertEquals(12f, itemLayout.layoutInput.style.fontSize.value, 0.1f)
        assertEquals(12f, chipLayout.layoutInput.style.fontSize.value, 0.1f)
        assertEquals(12f, sleepChipLayout.layoutInput.style.fontSize.value, 0.1f)
        assertEquals(12f, volumeModeLayout.layoutInput.style.fontSize.value, 0.1f)
        assertEquals(12f, systemModeLayout.layoutInput.style.fontSize.value, 0.1f)

        assertEquals("tnum", chipLayout.layoutInput.style.fontFeatureSettings)
        assertEquals("tnum", sleepChipLayout.layoutInput.style.fontFeatureSettings)
        assertEquals("tnum", volumePercentLayout.layoutInput.style.fontFeatureSettings)

        // Verify chip container allocations & single-row alignment on 960x540dp
        val losslessBtnBounds = composeRule.onNodeWithText("Lossless").fetchSemanticsNode().boundsInRoot
        val sleep15BtnBounds = composeRule.onNodeWithText("15 мин").fetchSemanticsNode().boundsInRoot
        val streamModeBtnBounds = composeRule.onNodeWithText("Поток (dB)").fetchSemanticsNode().boundsInRoot
        val systemModeBtnBounds = composeRule.onNodeWithText("Система ТВ").fetchSemanticsNode().boundsInRoot
        assertTrue("Lossless chip must have ample horizontal width (${losslessBtnBounds.width}dp)", losslessBtnBounds.width >= 76f)
        assertTrue("15 мин chip must have ample width (${sleep15BtnBounds.width}dp)", sleep15BtnBounds.width >= 48f)
        assertTrue("Поток (dB) chip must have ample width (${streamModeBtnBounds.width}dp)", streamModeBtnBounds.width >= 80f)
        assertTrue("Система ТВ chip must sit next to Поток (dB) on the same row", abs(systemModeBtnBounds.center.y - streamModeBtnBounds.center.y) < 4f && systemModeBtnBounds.left >= streamModeBtnBounds.right)

        // Switch to HistoryOverlay and verify time tnum merges over LocalTextStyle without wiping customFamily
        mode = "history"
        composeRule.waitForIdle()
        val timeFmt = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
            .format(java.util.Date(1_700_000_000_000L))
        val timeLayout = layoutForText(timeFmt)
        assertEquals("tnum", timeLayout.layoutInput.style.fontFeatureSettings)
        assertEquals(customFamily, timeLayout.layoutInput.style.fontFamily)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun historyOverlayLoadsThumbnailsLazilyClearsLruCacheOnDisposeAndSupportsDpadClear() {
        val loadedHashes = java.util.Collections.synchronizedList(mutableListOf<String>())
        val loaderOnMainThread = java.util.concurrent.atomic.AtomicBoolean(false)
        val entries = (0 until 50).map { i ->
            HistoryEntry(
                title = "History Song $i",
                artist = "Band $i",
                appLabel = "Spotify",
                mediaKind = MediaKind.MUSIC,
                recordedAtMs = 1_700_000_000_000L + i * 60_000L,
                artworkHash = if (i < 40) "hash-$i" else null
            )
        }
        var currentEntries by mutableStateOf(entries)
        var showOverlay by mutableStateOf(true)
        var clearClicks = 0

        val tinyBmp = android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888)
        val tinyImageBitmap = tinyBmp.asImageBitmap()

        composeRule.setContent {
            if (showOverlay) {
                HistoryOverlay(
                    history = currentEntries,
                    palette = TvExpressivePalette.Default,
                    onClose = { showOverlay = false },
                    onClearHistory = {
                        clearClicks++
                        currentEntries = emptyList()
                    },
                    thumbnailLoader = { hash ->
                        if (android.os.Looper.getMainLooper().isCurrentThread) {
                            loaderOnMainThread.set(true)
                        }
                        loadedHashes += hash
                        tinyImageBitmap
                    }
                )
            }
        }

        composeRule.waitForIdle()
        val deadline = System.currentTimeMillis() + 2_000L
        while (loadedHashes.isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10L)
            composeRule.waitForIdle()
        }

        assertFalse("Thumbnail loader must execute off Main thread", loaderOnMainThread.get())
        assertTrue("Expected visible thumbnails loaded", loadedHashes.isNotEmpty())
        assertTrue("Expected lazy loading of visible items only, loaded=${loadedHashes.size}", loadedHashes.size < 25)
        assertTrue("Top item thumbnail must load", loadedHashes.contains("hash-0"))

        val loadsAfterOpen = loadedHashes.size
        // Close and reopen HistoryOverlay -> LruCache was cleared on dispose so visible hash-0 loads freshly again
        showOverlay = false
        composeRule.waitForIdle()
        showOverlay = true
        composeRule.waitForIdle()
        val deadline2 = System.currentTimeMillis() + 2_000L
        while (loadedHashes.size <= loadsAfterOpen && System.currentTimeMillis() < deadline2) {
            Thread.sleep(10L)
            composeRule.waitForIdle()
        }
        assertTrue("Closing overlay must evict LruCache so reopen re-loads visible thumbnails", loadedHashes.size > loadsAfterOpen)

        // D-pad Left from Back focuses Clear button; Enter clears history and returns focus to Back
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithText("Назад").performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onNodeWithText("Назад").assertIsFocused()

        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionLeft) }
        composeRule.onNodeWithTag("tv_history_clear").assertIsFocused()
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.waitForIdle()

        assertEquals(1, clearClicks)
        composeRule.onNodeWithText("Пока пусто").assertIsDisplayed()
        composeRule.onNodeWithText("Назад").assertIsFocused()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun historyOverlayPreservesRowDpadFocusWhenArtworkHashUpdatesLive() {
        val loadedHashes = java.util.Collections.synchronizedList(mutableListOf<String>())
        val tinyBmp = android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888)
        val tinyImageBitmap = tinyBmp.asImageBitmap()
        var topEntry by mutableStateOf(
            HistoryEntry(
                title = "Live Track",
                artist = "Live Artist",
                appLabel = "Yandex Music",
                mediaKind = MediaKind.MUSIC,
                recordedAtMs = 1_700_000_000_000L,
                artworkHash = null
            )
        )

        composeRule.setContent {
            HistoryOverlay(
                history = listOf(topEntry),
                palette = TvExpressivePalette.Default,
                onClose = {},
                thumbnailLoader = { hash ->
                    loadedHashes += hash
                    tinyImageBitmap
                }
            )
        }

        // Navigate D-pad Down onto the first history row
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithText("Назад").performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithText("Live Track").assertIsFocused()

        // Artwork hash arrives late -> row must load thumbnail AND keep D-pad focus without recreating row node
        topEntry = topEntry.copy(artworkHash = "lateHash")
        composeRule.waitForIdle()
        val deadline = System.currentTimeMillis() + 2_000L
        while (!loadedHashes.contains("lateHash") && System.currentTimeMillis() < deadline) {
            Thread.sleep(10L)
            composeRule.waitForIdle()
        }
        assertTrue(loadedHashes.contains("lateHash"))
        composeRule.onNodeWithText("Live Track").assertIsFocused()
    }
}
