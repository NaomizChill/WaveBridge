package com.ilya.tvstream.sender

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.ilya.tvstream.sender.capture.AudioAppFilterMode
import com.ilya.tvstream.sender.capture.SelectableAudioApp
import com.ilya.tvstream.sender.lyrics.LrclibSearchCandidate
import com.ilya.tvstream.sender.lyrics.LrclibSearchResult
import com.ilya.tvstream.sender.ota.PhoneOtaManager
import com.ilya.tvstream.sender.service.CaptureModePreference
import com.ilya.tvstream.sender.service.PairedTvTarget
import com.ilya.tvstream.sender.service.PhoneSenderUiState
import com.ilya.tvstream.sender.service.SenderForegroundService
import com.ilya.tvstream.sender.ui.DiagnosticsDialog
import com.ilya.tvstream.sender.ui.PermissionsOnboardingDialog
import com.ilya.tvstream.sender.ui.QrScannerDialog
import com.ilya.tvstream.sender.ui.SenderHomeScreen
import com.ilya.tvstream.sender.widget.PinShortcutOutcome
import com.ilya.tvstream.sender.widget.TvShortcutHelper
import com.ilya.tvstream.shared.protocol.LanQrConnectTarget
import com.ilya.tvstream.shared.protocol.WaveBridgeConnectUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku

class MainActivity : ComponentActivity() {

    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        val state = boundService?.uiState?.value
        if (state != null && shouldInterceptVolumeKey(state.isStreaming, event.keyCode)) {
            if (event.action == android.view.KeyEvent.ACTION_DOWN) {
                when (event.keyCode) {
                    android.view.KeyEvent.KEYCODE_VOLUME_UP -> boundService?.adjustTvVolumeBy(5)
                    android.view.KeyEvent.KEYCODE_VOLUME_DOWN -> boundService?.adjustTvVolumeBy(-5)
                    android.view.KeyEvent.KEYCODE_VOLUME_MUTE -> boundService?.toggleTvVolumeMute()
                }
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    companion object {
        private const val KEY_CAMERA_PERM_ASKED = "camera_permission_asked"

        fun shouldInterceptVolumeKey(isStreaming: Boolean, keyCode: Int): Boolean {
            if (!isStreaming) return false
            return keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP ||
                keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN ||
                keyCode == android.view.KeyEvent.KEYCODE_VOLUME_MUTE
        }
    }

    private var boundService by mutableStateOf<SenderForegroundService?>(null)
    private var isBound = false
    private var shouldRefreshOnResume = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingRefreshRunnable: Runnable? = null

    private val otaManager: PhoneOtaManager by lazy(LazyThreadSafetyMode.NONE) {
        PhoneOtaManager(
            context = applicationContext,
            canUseShizukuInstall = {
                runCatching {
                    Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
                }.getOrDefault(false)
            },
            installViaShizuku = { pfd, sizeBytes ->
                SenderForegroundService.installApkViaShizuku(pfd, sizeBytes)
            },
            scope = lifecycleScope
        )
    }

    private var pendingShizukuAutoGrantOffer by mutableStateOf(false)
    private var hasCameraPermission by mutableStateOf(false)
    private var cameraPermissionAsked by mutableStateOf(false)
    private var pendingQrTarget: LanQrConnectTarget? = null

    private val cameraPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
        cameraPermissionAsked = true
    }

    private val shizukuPermListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
        boundService?.refreshSystemChecks()
        otaManager.refreshInstallCapabilities()
        if (grantResult == PackageManager.PERMISSION_GRANTED) {
            pendingShizukuAutoGrantOffer = true
        }
    }

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        boundService?.refreshSystemChecks()
    }

    private val mediaProjectionConsentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            val svcIntent = Intent(this, SenderForegroundService::class.java).apply {
                action = SenderForegroundService.ACTION_START_MEDIA_PROJECTION
                putExtra(SenderForegroundService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(SenderForegroundService.EXTRA_RESULT_DATA, data)
            }
            ContextCompat.startForegroundService(this, svcIntent)
        }
    }

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val b = service as? SenderForegroundService.LocalBinder ?: return
            boundService = b.service
            isBound = true
            pendingQrTarget?.let { target ->
                pendingQrTarget = null
                b.service.applyQrConnectTarget(target)
            }
            schedulePostFrameSystemChecks(b.service)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            boundService = null
            isBound = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        setContent {
            val ctx = LocalContext.current
            val colorScheme = remember(ctx) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    dynamicDarkColorScheme(ctx)
                } else {
                    darkColorScheme(
                        primary = androidx.compose.ui.graphics.Color(0xFF6FB3A0),
                        onPrimary = androidx.compose.ui.graphics.Color(0xFF0A1C17),
                        primaryContainer = androidx.compose.ui.graphics.Color(0xFF1F3530),
                        onPrimaryContainer = androidx.compose.ui.graphics.Color(0xFFBCE6DA),
                        background = androidx.compose.ui.graphics.Color(0xFF121417),
                        surface = androidx.compose.ui.graphics.Color(0xFF181B1F),
                        surfaceContainer = androidx.compose.ui.graphics.Color(0xFF1D2025),
                        surfaceContainerLow = androidx.compose.ui.graphics.Color(0xFF16191D),
                        outlineVariant = androidx.compose.ui.graphics.Color(0xFF2B313A)
                    )
                }
            }

            MaterialTheme(colorScheme = colorScheme) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    SenderBoundContent()
                }
            }
        }

        cameraPermissionAsked = savedInstanceState?.getBoolean(KEY_CAMERA_PERM_ASKED, false) == true
        hasCameraPermission = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (savedInstanceState == null) {
            handleIncomingDeepLink(intent)
        }

        runCatching { Shizuku.addRequestPermissionResultListener(shizukuPermListener) }
        bindService(Intent(this, SenderForegroundService::class.java), conn, Context.BIND_AUTO_CREATE)
        otaManager.maybeAutoCheckOnLaunch()
        lifecycleScope.launch(Dispatchers.IO) { publishDynamicShortcut() }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_CAMERA_PERM_ASKED, cameraPermissionAsked)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingDeepLink(intent)
    }

    private fun handleIncomingDeepLink(incoming: Intent?) {
        if (incoming?.action != Intent.ACTION_VIEW) return
        val data = incoming.data ?: return
        if (!data.scheme.equals(WaveBridgeConnectUri.SCHEME, ignoreCase = true)) return
        val parsed = WaveBridgeConnectUri.parse(incoming.dataString)
        if (parsed != null) {
            val svc = boundService
            if (svc != null) {
                svc.applyQrConnectTarget(parsed)
            } else {
                pendingQrTarget = parsed
            }
            val label = parsed.tvName ?: parsed.formattedHostPort()
            Toast.makeText(this, getString(R.string.phone_qr_connected_banner, label), Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, getString(R.string.phone_qr_deeplink_invalid), Toast.LENGTH_SHORT).show()
        }
    }

    @Composable
    private fun SenderBoundContent() {
        val service = boundService
        val state = if (service != null) {
            service.uiState.collectAsStateWithLifecycle().value
        } else {
            PhoneSenderUiState()
        }
        val otaState by otaManager.uiState.collectAsStateWithLifecycle()
        var showPermissions by rememberSaveable { mutableStateOf(false) }
        var showDiagnostics by rememberSaveable { mutableStateOf(false) }
        var showQrScanner by rememberSaveable { mutableStateOf(false) }

        val onStartStreaming = remember(service) {
            { startStreamingFromVisibleActivity(service?.uiState?.value ?: PhoneSenderUiState()) }
        }
        val onReturnToPhone = remember(service) {
            { service?.stopStreamingSession(getString(R.string.phone_status_returned_to_phone)) ?: Unit }
        }
        val onToggleMediaPlayback = remember(service) {
            { service?.toggleMediaPlayback() ?: Unit }
        }
        val onSkipNext = remember(service) {
            { service?.skipNextMedia() ?: Unit }
        }
        val onSkipPrevious = remember(service) {
            { service?.skipPreviousMedia() ?: Unit }
        }
        val onSeekTo: (Long) -> Unit = remember(service) {
            { posMs -> service?.seekMediaTo(posMs) }
        }
        val onSelectTarget: (Int) -> Unit = remember(service) {
            { idx -> service?.selectTarget(idx) }
        }
        val onManualLanChanged: (String) -> Unit = remember(service) {
            { ip -> service?.setManualLanHost(ip) }
        }
        val onCaptureModeChanged: (CaptureModePreference) -> Unit = remember(service) {
            { newMode ->
                val current = service?.uiState?.value ?: PhoneSenderUiState()
                val wasStreaming = current.isStreaming
                service?.setCaptureMode(newMode)
                if (wasStreaming && newMode == CaptureModePreference.MEDIA_PROJECTION) {
                    startStreamingFromVisibleActivity(current.copy(captureModePreference = newMode))
                }
            }
        }
        val onRequestShizukuPermission = remember(this) {
            {
                runCatching {
                    if (Shizuku.pingBinder() && Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                        Shizuku.requestPermission(1001)
                    }
                }
                Unit
            }
        }
        val onTransportPrefChanged: (com.ilya.tvstream.sender.service.TransportPreference) -> Unit = remember(service) {
            { pref -> service?.setTransportPreference(pref) }
        }
        val onLatencyProfileChanged: (com.ilya.tvstream.shared.protocol.LatencyProfile) -> Unit = remember(service) {
            { profile -> service?.setLatencyProfile(profile) }
        }
        val onBitrateChanged: (Int) -> Unit = remember(service) {
            { kbps -> service?.setBitrateKbps(kbps) }
        }
        val onSelectEqPreset: (com.ilya.tvstream.shared.protocol.EqPreset) -> Unit = remember(service) {
            { preset -> service?.selectEqPreset(preset) }
        }
        val onNightDrcChanged: (Boolean) -> Unit = remember(service) {
            { enabled -> service?.setNightDrc(enabled) }
        }
        val onLoudnessChanged: (Boolean) -> Unit = remember(service) {
            { enabled -> service?.setLoudness(enabled) }
        }
        val onPauseOnCallChanged: (Boolean) -> Unit = remember(service) {
            { enabled -> service?.setPauseOnCall(enabled) }
        }
        val onAutoDndChanged: (Boolean) -> Unit = remember(service) {
            { enabled ->
                service?.setAutoDndEnabled(enabled)
                if (enabled && service?.uiState?.value?.hasDndPolicyAccess == false) {
                    runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) }
                }
            }
        }
        val onOpenDndPolicySettings: () -> Unit = remember(this) {
            {
                runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) }
                Unit
            }
        }
        val onLyricsAutoFetchChanged: (Boolean) -> Unit = remember(service) {
            { enabled -> service?.setLyricsAutoFetchEnabled(enabled) }
        }
        val onRetryLyricsLookup: () -> Unit = remember(service) {
            { service?.retryLyricsLookup() }
        }
        val onVolumeModeChanged: (com.ilya.tvstream.shared.protocol.TvVolumeMode) -> Unit = remember(service) {
            { mode -> service?.setVolumeMode(mode) }
        }
        val onVolumePercentChanged: (Int) -> Unit = remember(service) {
            { percent -> service?.setVolumePercent(percent) }
        }
        val onVolumeMuteToggled: () -> Unit = remember(service) {
            { service?.toggleTvVolumeMute() }
        }
        val onBgVolumeKeysChanged: (Boolean) -> Unit = remember(service) {
            { enabled -> service?.setBgVolumeKeysEnabled(enabled) }
        }
        val onAdjustLyricsOffsetMs: (Long) -> Unit = remember(service) {
            { deltaMs -> service?.adjustLyricsOffsetMs(deltaMs) }
        }
        val onResetLyricsOffsetMs: () -> Unit = remember(service) {
            { service?.resetLyricsOffsetMs() }
        }
        val onReacquireShizukuAudio: () -> Unit = remember(service) {
            { service?.reacquireShizukuAudioStream() }
        }
        val onSelectCustomEq: () -> Unit = remember(service) {
            { service?.selectCustomEq() }
        }
        val onCustomEqBandChanged: (Int, Float) -> Unit = remember(service) {
            { idx, gain -> service?.setCustomEqBandDb(idx, gain) }
        }
        val onResetCustomEq: () -> Unit = remember(service) {
            { service?.resetCustomEqBands() }
        }
        val onVideoSyncOffsetChanged: (Int) -> Unit = remember(service) {
            { offset -> service?.setVideoSyncOffsetMs(offset) }
        }
        val onMonoChanged: (Boolean) -> Unit = remember(service) {
            { enabled -> service?.setMonoEnabled(enabled) }
        }
        val onBalanceChanged: (Float, Boolean) -> Unit = remember(service) {
            { bal, immediate -> service?.setStereoBalance(bal, immediate) }
        }
        val onAutoLevelerChanged: (Boolean) -> Unit = remember(service) {
            { enabled -> service?.setAutoLevelerEnabled(enabled) }
        }
        val onSetTvSleepTimer: (Int) -> Unit = remember(service) {
            { mins -> service?.setTvSleepTimer(mins) }
        }
        val onToggleTvAmbientClock: () -> Unit = remember(service) {
            { service?.toggleTvAmbientClock() }
        }
        val onResetTvPairing: () -> Unit = remember(service) {
            { service?.resetTvLanPairing() }
        }
        val onSearchLyricsCandidates: (suspend (String?) -> LrclibSearchResult)? = remember(service) {
            service?.let { svc ->
                { queryOverride -> svc.searchLyricsCandidates(queryOverride) }
            }
        }
        val onSelectLyricsCandidate: (String, LrclibSearchCandidate) -> Unit = remember(service) {
            { trackKey, cand -> service?.selectLyricsCandidate(trackKey, cand) }
        }

        SenderHomeScreen(
            state = state,
            onStartStreaming = onStartStreaming,
            onReturnToPhone = onReturnToPhone,
            onToggleMediaPlayback = onToggleMediaPlayback,
            onSkipNext = onSkipNext,
            onSkipPrevious = onSkipPrevious,
            onSelectTarget = onSelectTarget,
            onManualLanChanged = onManualLanChanged,
            onCaptureModeChanged = onCaptureModeChanged,
            onRequestShizukuPermission = onRequestShizukuPermission,
            onReacquireShizukuAudio = onReacquireShizukuAudio,
            onTransportPrefChanged = onTransportPrefChanged,
            onLatencyProfileChanged = onLatencyProfileChanged,
            onBitrateChanged = onBitrateChanged,
            onSelectEqPreset = onSelectEqPreset,
            onNightDrcChanged = onNightDrcChanged,
            onLoudnessChanged = onLoudnessChanged,
            onPauseOnCallChanged = onPauseOnCallChanged,
            onAutoDndChanged = onAutoDndChanged,
            onOpenDndPolicySettings = onOpenDndPolicySettings,
            onLyricsAutoFetchChanged = onLyricsAutoFetchChanged,
            onRetryLyricsLookup = onRetryLyricsLookup,
            onAdjustLyricsOffsetMs = onAdjustLyricsOffsetMs,
            onResetLyricsOffsetMs = onResetLyricsOffsetMs,
            onVolumeModeChanged = onVolumeModeChanged,
            onVolumePercentChanged = onVolumePercentChanged,
            onVolumeMuteToggled = onVolumeMuteToggled,
            onBgVolumeKeysChanged = onBgVolumeKeysChanged,
            onOpenAccessibilitySettings = {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            },
            onOpenPermissionsSheet = { showPermissions = true },
            onOpenDiagnosticsSheet = { showDiagnostics = true },
            onSeekTo = onSeekTo,
            onSelectCustomEq = onSelectCustomEq,
            onCustomEqBandChanged = onCustomEqBandChanged,
            onResetCustomEq = onResetCustomEq,
            onVideoSyncOffsetChanged = onVideoSyncOffsetChanged,
            onMonoChanged = onMonoChanged,
            onBalanceChanged = onBalanceChanged,
            onAutoLevelerChanged = onAutoLevelerChanged,
            onSetTvSleepTimer = onSetTvSleepTimer,
            onToggleTvAmbientClock = onToggleTvAmbientClock,
            onResetTvPairing = onResetTvPairing,
            onSearchLyricsCandidates = onSearchLyricsCandidates,
            onSelectLyricsCandidate = onSelectLyricsCandidate,
            otaState = otaState,
            onCheckUpdates = { otaManager.launchCheckForUpdates(manual = true) },
            onDownloadAndInstallUpdate = { otaManager.launchDownloadAndInstall() },
            onCancelUpdateDownload = { otaManager.cancelDownload() },
            onToggleOtaAutoCheck = { otaManager.setAutoCheckEnabled(it) },
            onToggleOtaBeta = { otaManager.setIncludePreReleases(it) },
            onOpenOtaUnknownSources = {
                if (!otaManager.openUnknownSourcesSettings()) {
                    Toast.makeText(this, getString(R.string.phone_support_no_browser), Toast.LENGTH_SHORT).show()
                }
            },
            onOpenOtaReleases = {
                if (!otaManager.openReleasesInBrowser()) {
                    Toast.makeText(this, getString(R.string.phone_support_no_browser), Toast.LENGTH_SHORT).show()
                }
            },
            onDismissOtaBanner = { otaManager.dismissBanner() },
            onGrantAllViaShizuku = { service?.grantAllPermissionsViaShizuku() },
            onDismissShizukuPermReport = { service?.clearShizukuPermReport() },
            onLoadSelectableAudioApps = { service?.loadSelectableAudioApps() ?: emptyList() },
            onSetAudioAppFilter = { mode, pkgs -> service?.setAudioAppFilter(mode, pkgs) },
            onOpenQrScanner = {
                hasCameraPermission = ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.CAMERA
                ) == PackageManager.PERMISSION_GRANTED
                showQrScanner = true
            },
            onPinTvShortcut = { target ->
                val outcome = TvShortcutHelper.pinShortcutForTarget(this, target)
                val msg = when (outcome) {
                    is PinShortcutOutcome.Requested -> getString(R.string.phone_shortcut_pinned_toast, target.name)
                    PinShortcutOutcome.Unsupported -> getString(R.string.phone_shortcut_unsupported_toast)
                }
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }
        )

        val shouldOfferAutoGrant = pendingShizukuAutoGrantOffer &&
            state.shizukuPermissionGranted &&
            (!state.hasRecordAudio ||
                !state.hasBluetoothConnect ||
                !state.hasPostNotifications ||
                !state.hasNotificationListenerAccess ||
                !state.hasBatteryExemption ||
                !state.hasAccessibilityVolumeAccess)
        if (shouldOfferAutoGrant) {
            AlertDialog(
                onDismissRequest = { pendingShizukuAutoGrantOffer = false },
                title = { Text(stringResource(R.string.phone_shizuku_grant_prompt_title)) },
                text = { Text(stringResource(R.string.phone_shizuku_grant_prompt_body)) },
                dismissButton = {
                    TextButton(onClick = { pendingShizukuAutoGrantOffer = false }) {
                        Text(stringResource(R.string.phone_shizuku_grant_prompt_later))
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            pendingShizukuAutoGrantOffer = false
                            service?.grantAllPermissionsViaShizuku()
                        }
                    ) {
                        Text(stringResource(R.string.phone_shizuku_grant_prompt_apply))
                    }
                }
            )
        }

        if (showPermissions) {
            PermissionsOnboardingDialog(
                state = state,
                onRequestRuntimePermissions = { requestMissingRuntimePermissions() },
                onOpenNotificationAccess = {
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                },
                onOpenAccessibilitySettings = {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                },
                onRequestBatteryExemption = { requestBatteryOptimizationExemption() },
                onOpenAppSettings = {
                    startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.parse("package:$packageName")
                        }
                    )
                },
                onRequestShizukuPermission = onRequestShizukuPermission,
                onGrantAllViaShizuku = { service?.grantAllPermissionsViaShizuku() },
                onDismiss = {
                    showPermissions = false
                    service?.refreshSystemChecks()
                }
            )
        }

        if (showDiagnostics) {
            DiagnosticsDialog(state = state, onDismiss = { showDiagnostics = false })
        }

        if (showQrScanner) {
            val showSettingsFallback = !hasCameraPermission && cameraPermissionAsked &&
                !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
            QrScannerDialog(
                hasCameraPermission = hasCameraPermission,
                showCameraSettingsAction = showSettingsFallback,
                onRequestCameraPermission = { cameraPermLauncher.launch(Manifest.permission.CAMERA) },
                onOpenAppSettings = {
                    startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.parse("package:$packageName")
                        }
                    )
                },
                onTargetResolved = { target ->
                    val svc = boundService
                    if (svc != null) {
                        svc.applyQrConnectTarget(target)
                    } else {
                        pendingQrTarget = target
                    }
                    val label = target.tvName ?: target.formattedHostPort()
                    Toast.makeText(this, getString(R.string.phone_qr_connected_banner, label), Toast.LENGTH_SHORT).show()
                },
                onDismiss = { showQrScanner = false }
            )
        }
    }

    private fun schedulePostFrameSystemChecks(service: SenderForegroundService) {
        pendingRefreshRunnable?.let { mainHandler.removeCallbacks(it) }
        val runnable = Runnable {
            pendingRefreshRunnable = null
            if (!isDestroyed && isBound && boundService === service) {
                service.refreshSystemChecks()
            }
        }
        pendingRefreshRunnable = runnable
        mainHandler.post(runnable)
    }

    override fun onPause() {
        super.onPause()
        shouldRefreshOnResume = true
    }

    override fun onResume() {
        super.onResume()
        hasCameraPermission = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (shouldRefreshOnResume) {
            shouldRefreshOnResume = false
            boundService?.refreshSystemChecks()
        }
        otaManager.refreshInstallCapabilities()
        otaManager.onResumeCheckPendingInstall()
    }

    private fun startStreamingFromVisibleActivity(state: PhoneSenderUiState) {
        if (state.captureModePreference == CaptureModePreference.SHIZUKU_SILENT) {
            ContextCompat.startForegroundService(
                this,
                Intent(this, SenderForegroundService::class.java).setAction(SenderForegroundService.ACTION_START_SHIZUKU)
            )
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestMissingRuntimePermissions()
            return
        }
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mpm.createScreenCaptureIntent()
        }
        mediaProjectionConsentLauncher.launch(intent)
    }

    private fun requestMissingRuntimePermissions() {
        val list = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            list += Manifest.permission.RECORD_AUDIO
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            list += Manifest.permission.BLUETOOTH_CONNECT
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            list += Manifest.permission.POST_NOTIFICATIONS
        }
        if (list.isNotEmpty()) {
            permLauncher.launch(list.toTypedArray())
        }
    }

    private fun requestBatteryOptimizationExemption() {
        runCatching {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        }
    }

    private fun publishDynamicShortcut() {
        runCatching {
            val launchIntent = Intent(this, StartCaptureTrampolineActivity::class.java).apply {
                action = Intent.ACTION_VIEW
            }
            val shortcut = ShortcutInfoCompat.Builder(this, "cast_to_tv")
                .setShortLabel(getString(R.string.phone_shortcut_short))
                .setLongLabel(getString(R.string.phone_shortcut_long))
                .setIcon(IconCompat.createWithResource(this, R.mipmap.ic_launcher))
                .setIntent(launchIntent)
                .build()
            ShortcutManagerCompat.pushDynamicShortcut(this, shortcut)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        pendingRefreshRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRefreshRunnable = null
        runCatching { Shizuku.removeRequestPermissionResultListener(shizukuPermListener) }
        if (isBound) {
            unbindService(conn)
            isBound = false
        }
    }
}
