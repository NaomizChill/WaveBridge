package com.ilya.tvstream.receiver

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.ImageBitmap
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ilya.tvstream.receiver.service.ReceiverForegroundService
import com.ilya.tvstream.receiver.service.TvReceiverCoordinator
import com.ilya.tvstream.receiver.service.TvReceiverUiState
import com.ilya.tvstream.receiver.ui.HistoryOverlay
import com.ilya.tvstream.receiver.ui.IdleReadyScreen
import com.ilya.tvstream.receiver.ui.OledAmbientClockScreen
import com.ilya.tvstream.receiver.ui.QuickSettingsDrawer
import com.ilya.tvstream.receiver.ui.TakeoverBanner
import com.ilya.tvstream.receiver.ui.TvExpressivePalette
import com.ilya.tvstream.receiver.ui.TvPlayerScreen
import com.ilya.tvstream.receiver.ui.TvThemeExtractor
import com.ilya.tvstream.receiver.ui.WaveBridgeTvTheme
import com.ilya.tvstream.shared.protocol.RemoteAction
import com.ilya.tvstream.shared.protocol.RemoteCommandPayload
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

class MainActivity : ComponentActivity() {

    private var boundService by mutableStateOf<ReceiverForegroundService?>(null)
    private var isBound = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        boundService?.notifyPermissionsUpdated()
    }

    private val discoverableLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        boundService?.refreshLocalDeviceInfo()
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as? ReceiverForegroundService.LocalBinder ?: return
            boundService = binder.service
            isBound = true
            binder.service.notifyPermissionsUpdated()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            boundService = null
            isBound = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val svcIntent = Intent(this, ReceiverForegroundService::class.java)
        ContextCompat.startForegroundService(this, svcIntent)
        bindService(svcIntent, connection, Context.BIND_AUTO_CREATE)
        requestMissingRuntimePermissions()

        setContent {
            WaveBridgeTvTheme {
            val service = boundService
            val emptyStateFlow = remember { MutableStateFlow(TvReceiverUiState()) }
            val stableStateFlow = remember(service) {
                (service?.uiState ?: emptyStateFlow)
                    .map { if (it.spectrumBars.isEmpty()) it else it.copy(spectrumBars = emptyList()) }
                    .distinctUntilChanged()
            }
            val spectrumStateFlow = remember(service) {
                (service?.uiState ?: emptyStateFlow)
                    .map { it.spectrumBars }
                    .distinctUntilChanged()
            }
            val state by stableStateFlow.collectAsStateWithLifecycle(
                initialValue = (service?.uiState?.value ?: TvReceiverUiState()).let {
                    if (it.spectrumBars.isEmpty()) it else it.copy(spectrumBars = emptyList())
                }
            )
            val spectrumBarsState = spectrumStateFlow.collectAsStateWithLifecycle(
                initialValue = service?.uiState?.value?.spectrumBars ?: emptyList()
            )
            var showDrawer by remember { mutableStateOf(false) }
            var showHistory by remember { mutableStateOf(false) }
            var artworkBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
            var palette by remember { mutableStateOf(TvExpressivePalette.Default) }
            var lastDecodedBytes by remember { mutableStateOf<ByteArray?>(null) }
            val playFocusRequester = remember { FocusRequester() }
            val overlayBlockingBackground = !state.isAmbientClock && (showDrawer || showHistory || state.takeoverPrompt != null)
            val onWakeFromAmbient = remember(boundService) {
                { boundService?.notifyUserInput(); Unit }
            }

            LaunchedEffect(state.keepScreenOn) {
                if (state.keepScreenOn) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }

            LaunchedEffect(state.artworkBytes, state.isConnected) {
                val bytes = state.artworkBytes
                if (!state.isConnected) {
                    lastDecodedBytes = null
                    artworkBitmap = null
                    palette = TvExpressivePalette.Default
                    return@LaunchedEffect
                }
                if (bytes == null) {
                    if (artworkBitmap == null && palette == TvExpressivePalette.Default) {
                        lastDecodedBytes = null
                        return@LaunchedEffect
                    }
                    if (state.nowPlaying?.artworkHash == null) {
                        delay(TvReceiverCoordinator.ARTWORK_CLEAR_DEBOUNCE_MS)
                    }
                    lastDecodedBytes = null
                    artworkBitmap = null
                    palette = TvExpressivePalette.Default
                    return@LaunchedEffect
                }
                val prev = lastDecodedBytes
                if (prev != null && (prev === bytes || (prev.size == bytes.size && prev.contentEquals(bytes)))) {
                    return@LaunchedEffect
                }
                val (bmp, pal) = TvThemeExtractor.extractPaletteAndBitmap(bytes)
                lastDecodedBytes = bytes
                artworkBitmap = bmp
                palette = pal
            }

            Box(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .focusProperties { canFocus = !overlayBlockingBackground }
                ) {
                    when {
                        state.isAmbientClock -> {
                            OledAmbientClockScreen(
                                title = state.nowPlaying?.title,
                                artist = state.nowPlaying?.artist,
                                connectedDeviceName = state.connectedDeviceName,
                                artworkBitmap = artworkBitmap,
                                onWake = onWakeFromAmbient
                            )
                        }
                        !state.isConnected -> {
                            IdleReadyScreen(
                                state = state,
                                onRequestPermissions = { requestMissingRuntimePermissions() },
                                onMakeBtDiscoverable = { requestBluetoothDiscoverability() },
                                onOpenSettings = { showDrawer = true },
                                shouldRequestFocus = !overlayBlockingBackground
                            )
                        }
                        else -> {
                            TvPlayerScreen(
                                state = state,
                                palette = palette,
                                artworkBitmap = artworkBitmap,
                                onTogglePlayPause = {
                                    boundService?.sendRemoteCommand(RemoteCommandPayload(RemoteAction.TOGGLE))
                                },
                                onNext = {
                                    boundService?.sendRemoteCommand(RemoteCommandPayload(RemoteAction.NEXT))
                                },
                                onPrevious = {
                                    boundService?.sendRemoteCommand(RemoteCommandPayload(RemoteAction.PREVIOUS))
                                },
                                onOpenHistory = {
                                    boundService?.notifyUserInput()
                                    showHistory = true
                                },
                                onOpenDrawer = {
                                    boundService?.notifyUserInput()
                                    showDrawer = true
                                },
                                onEnableAmbient = {
                                    boundService?.enableAmbientClockNow()
                                },
                                onReturnAudioToPhone = {
                                    boundService?.returnAudioToPhone()
                                },
                                onSeekTo = { positionMs ->
                                    boundService?.sendRemoteCommand(
                                        RemoteCommandPayload(
                                            action = RemoteAction.SEEK_TO,
                                            seekPositionMs = positionMs
                                        )
                                    )
                                },
                                onAdjustLyricsOffsetMs = { deltaMs ->
                                    boundService?.adjustLyricsOffsetMs(deltaMs)
                                },
                                onResetLyricsOffsetMs = {
                                    boundService?.resetLyricsOffsetMs()
                                },
                                lyricsBackEnabled = !overlayBlockingBackground,
                                playFocusRequester = playFocusRequester,
                                shouldRequestFocus = !overlayBlockingBackground,
                                spectrumBarsProvider = { spectrumBarsState.value }
                            )
                        }
                    }
                }

                val takeoverActive = state.takeoverPrompt != null
                if (showDrawer && !state.isAmbientClock) {
                    Box(modifier = Modifier.fillMaxSize().focusProperties { canFocus = !takeoverActive }) {
                        QuickSettingsDrawer(
                            state = state,
                            palette = palette,
                            onSelectEq = { boundService?.selectEqPreset(it) },
                            onSelectLatency = { boundService?.setLatencyProfile(it) },
                            onSelectBitrate = { boundService?.selectBitrateKbps(it) },
                            onToggleNightDrc = { boundService?.setNightDrcEnabled(it) },
                            onToggleLoudness = { boundService?.setLoudnessEnabled(it) },
                            onTogglePureOled = { boundService?.togglePureOledBackground() },
                            onToggleToslinkKeepAlive = { boundService?.toggleToslinkKeepAlive() },
                            onToggleAutoAmbient = {
                                val nextAuto = !state.autoAmbientEnabled
                                boundService?.setAutoAmbientEnabled(nextAuto)
                            },
                            onSelectVolumeMode = { boundService?.setVolumeMode(it) },
                            onAdjustVolume = { boundService?.adjustVolumeBy(it) },
                            onToggleVolumeMute = { boundService?.setVolumeMuted(!state.volumeMuted) },
                            onSetSleepTimer = { boundService?.setSleepTimerMinutes(it) },
                            onEnableAmbient = { boundService?.enableAmbientClockNow() },
                            onReturnAudioToPhone = { boundService?.returnAudioToPhone() },
                            onClose = {
                                showDrawer = false
                                boundService?.notifyUserInput()
                            },
                            backEnabled = !takeoverActive
                        )
                    }
                }

                if (showHistory && !state.isAmbientClock) {
                    val thumbnailLoader: suspend (String) -> ImageBitmap? = remember(service) {
                        { hash -> service?.loadHistoryThumbnail(hash) }
                    }
                    Box(modifier = Modifier.fillMaxSize().focusProperties { canFocus = !takeoverActive }) {
                        HistoryOverlay(
                            history = state.history,
                            palette = palette,
                            onClose = {
                                showHistory = false
                                boundService?.notifyUserInput()
                            },
                            backEnabled = !takeoverActive,
                            onClearHistory = { boundService?.clearHistory() },
                            thumbnailLoader = thumbnailLoader
                        )
                    }
                }

                state.takeoverPrompt?.let { prompt ->
                    TakeoverBanner(
                        prompt = prompt,
                        palette = palette,
                        onAccept = { boundService?.respondToTakeover(true) },
                        onReject = { boundService?.respondToTakeover(false) }
                    )
                }
            }
            }
        }
    }

    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val isMediaKey = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                KeyEvent.isMediaSessionKey(event.keyCode)
            } else {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_MEDIA_PLAY,
                    KeyEvent.KEYCODE_MEDIA_PAUSE,
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                    KeyEvent.KEYCODE_MEDIA_NEXT,
                    KeyEvent.KEYCODE_MEDIA_PREVIOUS,
                    KeyEvent.KEYCODE_MEDIA_STOP,
                    KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
                    KeyEvent.KEYCODE_MEDIA_REWIND,
                    KeyEvent.KEYCODE_HEADSETHOOK -> true
                    else -> false
                }
            }
            val isVolumeOrMediaKey = event.keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
                event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
                event.keyCode == KeyEvent.KEYCODE_VOLUME_MUTE ||
                isMediaKey
            if (isVolumeOrMediaKey) {
                return super.dispatchKeyEvent(event)
            }
            val svc = boundService
            if (svc != null && svc.uiState.value.isAmbientClock) {
                svc.notifyUserInput()
                return true
            }
            svc?.notifyUserInput()
        }
        return super.dispatchKeyEvent(event)
    }

    private fun requestBluetoothDiscoverability() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_ADVERTISE) != PackageManager.PERMISSION_GRANTED
        ) {
            permissionLauncher.launch(arrayOf(Manifest.permission.BLUETOOTH_ADVERTISE))
            return
        }
        runCatching {
            val intent = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
                putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120)
            }
            discoverableLauncher.launch(intent)
        }
    }

    private fun requestMissingRuntimePermissions() {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                needed += Manifest.permission.BLUETOOTH_CONNECT
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_ADVERTISE) != PackageManager.PERMISSION_GRANTED) {
                needed += Manifest.permission.BLUETOOTH_ADVERTISE
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            needed += Manifest.permission.POST_NOTIFICATIONS
        }
        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isBound) {
            unbindService(connection)
            isBound = false
        }
    }
}
