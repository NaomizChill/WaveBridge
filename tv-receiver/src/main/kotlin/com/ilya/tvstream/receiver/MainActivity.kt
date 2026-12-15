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
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.ImageBitmap
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.ilya.tvstream.receiver.ota.TvOtaManager
import com.ilya.tvstream.receiver.service.LyricsFontSize
import com.ilya.tvstream.receiver.service.ReceiverForegroundService
import com.ilya.tvstream.receiver.service.TvReceiverCoordinator
import com.ilya.tvstream.receiver.service.TvReceiverUiState
import com.ilya.tvstream.receiver.ui.HistoryOverlay
import com.ilya.tvstream.receiver.ui.IdleReadyScreen
import com.ilya.tvstream.receiver.ui.OledAmbientClockScreen
import com.ilya.tvstream.receiver.ui.QuickSettingsDrawer
import com.ilya.tvstream.receiver.ui.TakeoverBanner
import com.ilya.tvstream.receiver.ui.TvExpressivePalette
import com.ilya.tvstream.receiver.ui.TvDonationDialog
import com.ilya.tvstream.receiver.ui.TvOtaDialog
import com.ilya.tvstream.receiver.ui.TvPermissionsDialog
import com.ilya.tvstream.receiver.ui.TvPlayerScreen
import com.ilya.tvstream.receiver.ui.TvQrConnectDialog
import com.ilya.tvstream.receiver.ui.TvThemeExtractor
import com.ilya.tvstream.receiver.ui.WaveBridgeTvTheme
import com.ilya.tvstream.shared.lyrics.LrcParser
import com.ilya.tvstream.shared.protocol.RemoteAction
import com.ilya.tvstream.shared.protocol.RemoteCommandPayload
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private enum class TvPrimaryScreenMode {
    AMBIENT,
    IDLE,
    PLAYER
}

class MainActivity : ComponentActivity() {

    private var boundService by mutableStateOf<ReceiverForegroundService?>(null)
    private var isBound = false
    private lateinit var otaManager: TvOtaManager
    private var showPermissionsDialog by mutableStateOf(false)

    private val tvPrefs by lazy { getSharedPreferences(TV_PREFS_NAME, Context.MODE_PRIVATE) }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        boundService?.notifyPermissionsUpdated()
        if (!hasMissingTvRuntimePermissions()) {
            markPermissionsOnboardingDismissed()
            showPermissionsDialog = false
        }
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

        otaManager = TvOtaManager(context = applicationContext, scope = lifecycleScope)
        otaManager.maybeAutoCheckOnLaunch()

        val svcIntent = Intent(this, ReceiverForegroundService::class.java)
        ContextCompat.startForegroundService(this, svcIntent)
        bindService(svcIntent, connection, Context.BIND_AUTO_CREATE)
        val onboardingDismissed = tvPrefs.getBoolean(KEY_PERMISSIONS_ONBOARDING_DISMISSED, false)
        showPermissionsDialog = savedInstanceState?.getBoolean(KEY_STATE_SHOW_PERMS_DIALOG)
            ?: (!onboardingDismissed && hasMissingTvRuntimePermissions())

        setContent {
            WaveBridgeTvTheme {
            val service = boundService
            val emptyStateFlow = remember { MutableStateFlow(TvReceiverUiState()) }
            val stableStateFlow = remember(service) {
                (service?.uiState ?: emptyStateFlow)
                    .map { it.withoutVolatileTelemetry() }
                    .distinctUntilChanged()
            }
            val spectrumStateFlow = remember(service) {
                (service?.uiState ?: emptyStateFlow)
                    .map { it.spectrumBars }
                    .distinctUntilChanged()
            }
            val audioDelayStateFlow = remember(service) {
                (service?.uiState ?: emptyStateFlow)
                    .map {
                        LrcParser.computeAudioOutputDelayMs(
                            jitterBufferMs = it.diagnostics.jitterBufferMs,
                            audioTrackLatencyMs = it.diagnostics.audioTrackLatencyMs,
                            rttMs = it.diagnostics.rttMs
                        )
                    }
                    .distinctUntilChanged()
            }
            val state by stableStateFlow.collectAsStateWithLifecycle(
                initialValue = (service?.uiState?.value ?: TvReceiverUiState()).withoutVolatileTelemetry()
            )
            val otaState by otaManager.uiState.collectAsStateWithLifecycle()
            val spectrumBarsState = spectrumStateFlow.collectAsStateWithLifecycle(
                initialValue = service?.uiState?.value?.spectrumBars ?: emptyList()
            )
            val audioDelayState = audioDelayStateFlow.collectAsStateWithLifecycle(
                initialValue = service?.uiState?.value?.let {
                    LrcParser.computeAudioOutputDelayMs(
                        jitterBufferMs = it.diagnostics.jitterBufferMs,
                        audioTrackLatencyMs = it.diagnostics.audioTrackLatencyMs,
                        rttMs = it.diagnostics.rttMs
                    )
                } ?: 0L
            )
            var showDrawer by rememberSaveable { mutableStateOf(false) }
            var showHistory by rememberSaveable { mutableStateOf(false) }
            var showOtaDialog by rememberSaveable { mutableStateOf(false) }
            var showDonationDialog by rememberSaveable { mutableStateOf(false) }
            var qrDialogUri by rememberSaveable { mutableStateOf<String?>(null) }
            var artworkBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
            var palette by remember { mutableStateOf(TvExpressivePalette.Default) }
            var lastDecodedBytes by remember { mutableStateOf<ByteArray?>(null) }
            val playFocusRequester = remember { FocusRequester() }
            val overlayBlockingBackground = !state.isAmbientClock && (
                showDrawer || showHistory || showOtaDialog || showPermissionsDialog ||
                    showDonationDialog || qrDialogUri != null || state.takeoverPrompt != null
                )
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

            val screenMode = when {
                state.isAmbientClock -> TvPrimaryScreenMode.AMBIENT
                !state.isConnected -> TvPrimaryScreenMode.IDLE
                else -> TvPrimaryScreenMode.PLAYER
            }

            Box(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .focusProperties { canFocus = !overlayBlockingBackground }
                ) {
                    AnimatedContent(
                        targetState = screenMode,
                        transitionSpec = {
                            fadeIn(animationSpec = tween(220)) togetherWith fadeOut(animationSpec = tween(180))
                        },
                        contentKey = { it },
                        label = "tv_primary_screen"
                    ) { mode ->
                        val isActiveMode = mode == screenMode
                        when (mode) {
                            TvPrimaryScreenMode.AMBIENT -> {
                                OledAmbientClockScreen(
                                    title = state.nowPlaying?.title,
                                    artist = state.nowPlaying?.artist,
                                    connectedDeviceName = state.connectedDeviceName,
                                    artworkBitmap = artworkBitmap,
                                    onWake = onWakeFromAmbient,
                                    sourcePlatform = state.connectedSourcePlatform
                                )
                            }
                            TvPrimaryScreenMode.IDLE -> {
                                IdleReadyScreen(
                                    state = state,
                                    onRequestPermissions = {
                                        boundService?.notifyUserInput()
                                        showPermissionsDialog = true
                                    },
                                    onMakeBtDiscoverable = { requestBluetoothDiscoverability() },
                                    onOpenSettings = { showDrawer = true },
                                    shouldRequestFocus = !overlayBlockingBackground && isActiveMode,
                                    otaUpdateAvailableTag = otaState.availableRelease?.tagName,
                                    onOpenUpdates = {
                                        boundService?.notifyUserInput()
                                        showOtaDialog = true
                                    },
                                    onOpenSupport = {
                                        boundService?.notifyUserInput()
                                        showDonationDialog = true
                                    },
                                    onOpenQrConnect = { uri ->
                                        boundService?.notifyUserInput()
                                        qrDialogUri = uri
                                    }
                                )
                            }
                            TvPrimaryScreenMode.PLAYER -> {
                                TvPlayerScreen(
                                    state = state,
                                    palette = palette,
                                    artworkBitmap = artworkBitmap,
                                    onTogglePlayPause = remember(service) {
                                        { boundService?.sendRemoteCommand(RemoteCommandPayload(RemoteAction.TOGGLE)) }
                                    },
                                    onNext = remember(service) {
                                        { boundService?.sendRemoteCommand(RemoteCommandPayload(RemoteAction.NEXT)) }
                                    },
                                    onPrevious = remember(service) {
                                        { boundService?.sendRemoteCommand(RemoteCommandPayload(RemoteAction.PREVIOUS)) }
                                    },
                                    onOpenHistory = remember(service) {
                                        {
                                            boundService?.notifyUserInput()
                                            showHistory = true
                                        }
                                    },
                                    onOpenDrawer = remember(service) {
                                        {
                                            boundService?.notifyUserInput()
                                            showDrawer = true
                                        }
                                    },
                                    onEnableAmbient = remember(service) {
                                        { boundService?.enableAmbientClockNow() }
                                    },
                                    onReturnAudioToPhone = remember(service) {
                                        { boundService?.returnAudioToPhone() }
                                    },
                                    onSeekTo = remember(service) {
                                        { positionMs ->
                                            boundService?.sendRemoteCommand(
                                                RemoteCommandPayload(
                                                    action = RemoteAction.SEEK_TO,
                                                    seekPositionMs = positionMs
                                                )
                                            )
                                        }
                                    },
                                    onAdjustLyricsOffsetMs = remember(service) {
                                        { deltaMs -> boundService?.adjustLyricsOffsetMs(deltaMs) }
                                    },
                                    onResetLyricsOffsetMs = remember(service) {
                                        { boundService?.resetLyricsOffsetMs() }
                                    },
                                    lyricsBackEnabled = !overlayBlockingBackground && isActiveMode,
                                    playFocusRequester = playFocusRequester,
                                    shouldRequestFocus = !overlayBlockingBackground && isActiveMode,
                                    spectrumBarsProvider = remember { { spectrumBarsState.value } },
                                    audioDelayMsProvider = remember { { audioDelayState.value } }
                                )
                            }
                        }
                    }
                }

                val takeoverActive = state.takeoverPrompt != null
                AnimatedVisibility(
                    visible = showDrawer && !state.isAmbientClock,
                    enter = fadeIn(animationSpec = tween(180)) + slideInVertically(animationSpec = tween(200)) { it / 12 },
                    exit = fadeOut(animationSpec = tween(150)) + slideOutVertically(animationSpec = tween(150)) { it / 12 },
                    label = "tv_drawer_overlay"
                ) {
                    val drawerLiveState by (service?.uiState ?: emptyStateFlow).collectAsStateWithLifecycle(
                        initialValue = service?.uiState?.value ?: state
                    )
                    Box(modifier = Modifier.fillMaxSize().focusProperties { canFocus = !takeoverActive && !showOtaDialog && !showPermissionsDialog }) {
                        QuickSettingsDrawer(
                            state = drawerLiveState,
                            palette = palette,
                            onSelectEq = { boundService?.selectEqPreset(it) },
                            onSelectCustomEq = { boundService?.selectCustomEq() },
                            onSelectLatency = { boundService?.setLatencyProfile(it) },
                            onSelectBitrate = { boundService?.selectBitrateKbps(it) },
                            onToggleNightDrc = { boundService?.setNightDrcEnabled(it) },
                            onToggleLoudness = { boundService?.setLoudnessEnabled(it) },
                            onToggleMono = { boundService?.setMonoEnabled(it) },
                            onStepBalance = { delta, reset -> boundService?.stepBalance(delta, reset) },
                            onToggleAutoLeveler = { boundService?.setAutoLevelerEnabled(it) },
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
                            onCycleLyricsFontSize = {
                                val sizes = LyricsFontSize.entries
                                val next = sizes[(sizes.indexOf(state.lyricsFontSize) + 1) % sizes.size]
                                boundService?.setLyricsFontSize(next)
                            },
                            onForgetTrustedPhones = { boundService?.forgetTrustedPhones() },
                            otaUpdateAvailableTag = otaState.availableRelease?.tagName,
                            onOpenOtaDialog = {
                                showDrawer = false
                                showOtaDialog = true
                                boundService?.notifyUserInput()
                            },
                            onClose = {
                                showDrawer = false
                                boundService?.notifyUserInput()
                            },
                            backEnabled = showDrawer && !state.isAmbientClock && !takeoverActive && !showOtaDialog && !showPermissionsDialog
                        )
                    }
                }

                AnimatedVisibility(
                    visible = showHistory && !state.isAmbientClock,
                    enter = fadeIn(animationSpec = tween(180)),
                    exit = fadeOut(animationSpec = tween(150)),
                    label = "tv_history_overlay"
                ) {
                    val thumbnailLoader: suspend (String) -> ImageBitmap? = remember(service) {
                        { hash -> service?.loadHistoryThumbnail(hash) }
                    }
                    Box(modifier = Modifier.fillMaxSize().focusProperties { canFocus = !takeoverActive && !showOtaDialog && !showPermissionsDialog }) {
                        HistoryOverlay(
                            history = state.history,
                            palette = palette,
                            onClose = {
                                showHistory = false
                                boundService?.notifyUserInput()
                            },
                            backEnabled = showHistory && !state.isAmbientClock && !takeoverActive && !showOtaDialog && !showPermissionsDialog,
                            onClearHistory = { boundService?.clearHistory() },
                            thumbnailLoader = thumbnailLoader
                        )
                    }
                }

                AnimatedVisibility(
                    visible = showPermissionsDialog && !state.isAmbientClock && !state.isConnected,
                    enter = fadeIn(animationSpec = tween(180)),
                    exit = fadeOut(animationSpec = tween(150)),
                    label = "tv_permissions_overlay"
                ) {
                    Box(modifier = Modifier.fillMaxSize().focusProperties { canFocus = !takeoverActive && !showOtaDialog }) {
                        TvPermissionsDialog(
                            state = state,
                            palette = palette,
                            onGrantNeeded = {
                                boundService?.notifyUserInput()
                                requestMissingRuntimePermissions()
                            },
                            onSkipWifiOnly = {
                                markPermissionsOnboardingDismissed()
                                showPermissionsDialog = false
                                boundService?.notifyUserInput()
                            },
                            onOpenInstallSettings = {
                                otaManager.openUnknownSourcesSettings()
                            },
                            onClose = {
                                markPermissionsOnboardingDismissed()
                                showPermissionsDialog = false
                                boundService?.notifyUserInput()
                            },
                            backEnabled = showPermissionsDialog && !state.isAmbientClock && !takeoverActive && !showOtaDialog
                        )
                    }
                }

                AnimatedVisibility(
                    visible = showOtaDialog && !state.isAmbientClock,
                    enter = fadeIn(animationSpec = tween(180)),
                    exit = fadeOut(animationSpec = tween(150)),
                    label = "tv_ota_overlay"
                ) {
                    Box(modifier = Modifier.fillMaxSize().focusProperties { canFocus = !takeoverActive }) {
                        TvOtaDialog(
                            otaState = otaState,
                            palette = palette,
                            onCheckUpdates = { otaManager.launchCheckForUpdates(manual = true) },
                            onDownloadAndInstall = { otaManager.launchDownloadAndInstall() },
                            onCancelDownload = { otaManager.cancelDownload() },
                            onToggleAutoCheck = { otaManager.setAutoCheckEnabled(it) },
                            onToggleBeta = { otaManager.setIncludePreReleases(it) },
                            onOpenUnknownSources = { otaManager.openUnknownSourcesSettings() },
                            onOpenReleases = {
                                if (!otaManager.openReleasesInBrowser()) {
                                    Toast.makeText(
                                        this@MainActivity,
                                        getString(R.string.tv_ota_no_browser),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            },
                            onClose = {
                                showOtaDialog = false
                                boundService?.notifyUserInput()
                            },
                            backEnabled = showOtaDialog && !state.isAmbientClock && !takeoverActive
                        )
                    }
                }

                AnimatedVisibility(
                    visible = qrDialogUri != null && !state.isAmbientClock && !state.isConnected,
                    enter = fadeIn(animationSpec = tween(180)),
                    exit = fadeOut(animationSpec = tween(150)),
                    label = "tv_qr_connect_overlay"
                ) {
                    val uri = qrDialogUri
                    if (uri != null) {
                        val endpointText = state.lanIpAddress?.let { "$it:${state.lanPort}" }.orEmpty()
                        Box(modifier = Modifier.fillMaxSize().focusProperties { canFocus = !takeoverActive }) {
                            TvQrConnectDialog(
                                qrUri = uri,
                                endpointLabel = endpointText,
                                tvName = state.btAdapterName,
                                palette = palette,
                                onClose = {
                                    qrDialogUri = null
                                    boundService?.notifyUserInput()
                                },
                                backEnabled = qrDialogUri != null && !state.isAmbientClock && !takeoverActive
                            )
                        }
                    }
                }

                AnimatedVisibility(
                    visible = showDonationDialog && !state.isAmbientClock,
                    enter = fadeIn(animationSpec = tween(180)),
                    exit = fadeOut(animationSpec = tween(150)),
                    label = "tv_donation_overlay"
                ) {
                    Box(modifier = Modifier.fillMaxSize().focusProperties { canFocus = !takeoverActive }) {
                        TvDonationDialog(
                            palette = palette,
                            onClose = {
                                showDonationDialog = false
                                boundService?.notifyUserInput()
                            },
                            backEnabled = showDonationDialog && !state.isAmbientClock && !takeoverActive
                        )
                    }
                }

                var lastTakeoverPrompt by remember { mutableStateOf(state.takeoverPrompt) }
                if (state.takeoverPrompt != null) {
                    lastTakeoverPrompt = state.takeoverPrompt
                }
                AnimatedVisibility(
                    visible = state.takeoverPrompt != null,
                    enter = fadeIn(animationSpec = tween(160)),
                    exit = fadeOut(animationSpec = tween(140)),
                    label = "tv_takeover_overlay"
                ) {
                    lastTakeoverPrompt?.let { prompt ->
                        TakeoverBanner(
                            prompt = prompt,
                            palette = palette,
                            onAccept = { boundService?.respondToTakeover(true) },
                            onReject = { boundService?.respondToTakeover(false) },
                            backEnabled = state.takeoverPrompt != null
                        )
                    }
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

    private fun hasMissingTvRuntimePermissions(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_ADVERTISE) != PackageManager.PERMISSION_GRANTED
            ) {
                return true
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return true
        }
        return false
    }

    private fun markPermissionsOnboardingDismissed() {
        tvPrefs.edit().putBoolean(KEY_PERMISSIONS_ONBOARDING_DISMISSED, true).apply()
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

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_STATE_SHOW_PERMS_DIALOG, showPermissionsDialog)
    }

    override fun onResume() {
        super.onResume()
        boundService?.refreshLocalDeviceInfo()
        if (::otaManager.isInitialized) {
            otaManager.onResumeCheckPendingInstall()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isBound) {
            unbindService(connection)
            isBound = false
        }
    }

    companion object {
        private const val TV_PREFS_NAME = "wavebridge_tv_prefs"
        private const val KEY_PERMISSIONS_ONBOARDING_DISMISSED = "perm_onboarding_dismissed"
        private const val KEY_STATE_SHOW_PERMS_DIALOG = "state_show_perms_dialog"
    }
}

private fun TvReceiverUiState.withoutVolatileTelemetry(): TvReceiverUiState {
    val cleanDiag = diagnostics.copy(
        jitterBufferMs = 0,
        lateDrops = 0,
        concealedFrames = 0,
        underruns = 0,
        driftAdjustments = 0,
        audioTrackLatencyMs = 0,
        rttMs = 0L
    )
    return if (spectrumBars.isEmpty() && diagnostics == cleanDiag) {
        this
    } else {
        copy(
            spectrumBars = emptyList(),
            diagnostics = cleanDiag
        )
    }
}
