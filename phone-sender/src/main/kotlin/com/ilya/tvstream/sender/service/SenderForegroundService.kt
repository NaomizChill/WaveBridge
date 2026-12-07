package com.ilya.tvstream.sender.service

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.wifi.WifiManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.provider.Settings
import android.service.quicksettings.TileService
import android.text.TextUtils
import android.view.accessibility.AccessibilityManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.ilya.tvstream.sender.R
import com.ilya.tvstream.sender.capture.AudioCaptureController
import com.ilya.tvstream.sender.lyrics.LyricsRepository
import com.ilya.tvstream.sender.media.PhoneRemoteVolumeSession
import com.ilya.tvstream.sender.metadata.ActiveMediaMonitor
import com.ilya.tvstream.sender.metadata.MediaCommandTarget
import com.ilya.tvstream.sender.metadata.WaveBridgeNotificationListener
import com.ilya.tvstream.sender.network.DiscoveredLanReceiver
import com.ilya.tvstream.sender.network.NsdReceiverDiscovery
import com.ilya.tvstream.sender.shizuku.IShizukuAudioService
import com.ilya.tvstream.sender.shizuku.ShizukuAudioUserService
import com.ilya.tvstream.sender.transport.DisconnectReason
import com.ilya.tvstream.sender.transport.PhoneTransportCallbacks
import com.ilya.tvstream.sender.transport.PhoneTransportManager
import com.ilya.tvstream.sender.transport.TransportModeSetting
import com.ilya.tvstream.shared.lyrics.LrcParser
import com.ilya.tvstream.shared.protocol.AudioCodecMode
import com.ilya.tvstream.shared.protocol.AudioQualityPolicy
import com.ilya.tvstream.shared.protocol.EqPreset
import com.ilya.tvstream.shared.protocol.HeartbeatPayload
import com.ilya.tvstream.shared.protocol.LatencyProfile
import com.ilya.tvstream.shared.protocol.NowPlayingPayload
import com.ilya.tvstream.shared.protocol.ProfileOrigin
import com.ilya.tvstream.shared.protocol.ProfileUpdatePayload
import com.ilya.tvstream.shared.protocol.RemoteAction
import com.ilya.tvstream.shared.protocol.RemoteCommandPayload
import com.ilya.tvstream.shared.protocol.TvVolumeMode
import com.ilya.tvstream.shared.protocol.VolumeControlPayload
import com.ilya.tvstream.shared.session.ProfileSyncTracker
import java.io.File
import java.lang.ref.WeakReference
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import rikka.shizuku.Shizuku

object BtTargetSelector {
    data class BondedBtDeviceInfo(
        val name: String?,
        val address: String,
        val majorDeviceClass: Int
    )

    private val IPV4_REGEX = Regex(
        "^((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)$"
    )

    fun parseLanHostAndPort(rawInput: String?, defaultPort: Int = 47820): Pair<String, Int>? {
        val trimmed = rawInput?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() || it == '/' }) return null
        val colonCount = trimmed.count { it == ':' }
        val hostPart: String
        val portPart: Int
        if (colonCount == 1) {
            val idx = trimmed.indexOf(':')
            hostPart = trimmed.substring(0, idx).trim()
            val parsedPort = trimmed.substring(idx + 1).trim().toIntOrNull() ?: return null
            if (parsedPort !in 1..65535) return null
            portPart = parsedPort
        } else if (colonCount == 0) {
            hostPart = trimmed
            portPart = defaultPort
        } else {
            return null
        }
        if (hostPart.isEmpty()) return null
        val hostOk = if (hostPart.any { it.isDigit() } && hostPart.count { it == '.' } == 3) {
            IPV4_REGEX.matches(hostPart)
        } else {
            hostPart.all { it.isLetterOrDigit() || it == '-' || it == '.' }
        }
        return if (hostOk) hostPart to portPart else null
    }

    fun isValidLanHost(host: String?): Boolean = parseLanHostAndPort(host) != null

    fun selectTargets(
        bonded: List<BondedBtDeviceInfo>,
        lastAddr: String?,
        knownLanByAddr: (String) -> String?
    ): List<PairedTvTarget> {
        val filtered = bonded.filterNot { dev ->
            dev.majorDeviceClass == BluetoothClass.Device.Major.PERIPHERAL
        }
        val sorted = filtered.sortedByDescending { dev ->
            val n = dev.name.orEmpty().lowercase()
            when {
                dev.address == lastAddr -> 4
                knownLanByAddr(dev.address) != null -> 3
                n.contains("wavebridge") || n.contains("android tv") || n.contains("google tv") || n.contains("shield") -> 2
                n.contains("tv") || n.contains("box") || n.contains("stick") -> 1
                else -> 0
            }
        }
        return sorted.map { dev ->
            PairedTvTarget(
                name = dev.name ?: dev.address,
                btAddress = dev.address,
                lastLanIp = knownLanByAddr(dev.address)
            )
        }
    }

    fun mergeLanDiscovery(
        existing: List<PairedTvTarget>,
        discovered: List<com.ilya.tvstream.sender.network.DiscoveredLanReceiver>
    ): List<PairedTvTarget> {
        if (discovered.isEmpty()) return existing
        val result = existing.toMutableList()
        val matchedHosts = HashSet<String>()
        for (recv in discovered) {
            val cleanRecvName = recv.name.trim()
            val idx = result.indexOfFirst { target ->
                target.lastLanIp == recv.host ||
                    (cleanRecvName.isNotEmpty() &&
                        (target.name.equals(cleanRecvName, ignoreCase = true) ||
                            target.name.contains(cleanRecvName, ignoreCase = true) ||
                            cleanRecvName.contains(target.name, ignoreCase = true)))
            }
            if (idx >= 0) {
                val cur = result[idx]
                if (cur.lastLanIp.isNullOrBlank()) {
                    result[idx] = cur.copy(lastLanIp = recv.host)
                }
                matchedHosts += recv.host
            } else if (recv.host !in matchedHosts) {
                result += PairedTvTarget(
                    name = cleanRecvName.ifBlank { "WaveBridge TV (${recv.host})" },
                    btAddress = null,
                    lastLanIp = recv.host
                )
                matchedHosts += recv.host
            }
        }
        return result
    }
}

object SenderFgsTypeResolver {
    fun resolveTypes(isShizuku: Boolean, hasBtPermission: Boolean, sdkInt: Int): Int {
        if (isShizuku) {
            if (sdkInt < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return 0
            val base = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            return if (hasBtPermission) {
                base or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            } else {
                base
            }
        }
        if (sdkInt < Build.VERSION_CODES.Q) return 0
        val base = if (sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        }
        return if (sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && hasBtPermission) {
            base or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        } else {
            base
        }
    }
}

class SenderForegroundService : Service(), PhoneTransportCallbacks {

    inner class LocalBinder : Binder() {
        val service: SenderForegroundService get() = this@SenderForegroundService
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _uiState = MutableStateFlow(PhoneSenderUiState())
    val uiState: StateFlow<PhoneSenderUiState> = _uiState.asStateFlow()

    private val prefs by lazy { getSharedPreferences("wavebridge_sender", Context.MODE_PRIVATE) }
    private val profileTracker = ProfileSyncTracker()
    private val volumeSyncTracker = ProfileSyncTracker()

    private lateinit var transportManager: PhoneTransportManager
    private lateinit var captureController: AudioCaptureController
    @Volatile private var captureErrorEpoch: Long = 0L
    private lateinit var mediaMonitor: ActiveMediaMonitor
    private lateinit var lyricsRepository: LyricsRepository
    private lateinit var callGuard: CallStateGuard
    private lateinit var autoDndController: AutoDndController
    private lateinit var remoteVolumeSession: PhoneRemoteVolumeSession
    private var nsdDiscovery: NsdReceiverDiscovery? = null
    @Volatile private var isServiceDestroyed: Boolean = false
    @Volatile private var discoveredLanReceivers: List<DiscoveredLanReceiver> = emptyList()
    @Volatile private var rawShizukuZeroPcmActive: Boolean = false
    private var reacquireJob: Job? = null
    private var remoteVolumeRefreshJob: Job? = null
    private val artworkCacheByHash: MutableMap<String, ByteArray> = java.util.Collections.synchronizedMap(
        object : LinkedHashMap<String, ByteArray>(8, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?): Boolean = size > 8
        }
    )
    private var lastMediaTrackKey: String? = null
    private var lastMediaPkg: String? = null
    private var lastMediaPlaying: Boolean = false

    private var mediaProjection: MediaProjection? = null
    private var partialWakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    @Volatile private var streamingLocksActive: Boolean = false
    private var shizukuAudioService: IShizukuAudioService? = null
    private var shizukuServiceArgs: Shizuku.UserServiceArgs? = null
    private val shizukuBindMutex = Mutex()
    private val shizukuDeathToken = Binder()
    @Volatile private var shizukuReadFd: ParcelFileDescriptor? = null
    private var shizukuStartJob: Job? = null
    private var pausedByCall = false

    private val shizukuConn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val bound = IShizukuAudioService.Stub.asInterface(service)
            shizukuAudioService = bound
            runCatching { bound?.registerClientToken(shizukuDeathToken) }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            shizukuAudioService = null
        }
    }

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            serviceScope.launch { stopStreamingSession(getString(R.string.phone_status_projection_stopped)) }
        }
    }

    override fun onCreate() {
        super.onCreate()
        activeInstanceRef = WeakReference(this)
        createNotificationChannel()

        val deviceId = prefs.getString("device_id", null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString("device_id", it).apply()
        }

        transportManager = PhoneTransportManager(
            context = this,
            scope = serviceScope,
            deviceId = deviceId,
            callbacks = this,
            onAudioPacketConsumed = { packet ->
                if (::captureController.isInitialized) {
                    captureController.recyclePcmPayload(packet)
                }
            }
        )
        autoDndController = AutoDndController(this)
        captureController = AudioCaptureController(
            onEncodedPacket = { packet -> transportManager.sendAudioFrame(packet) },
            onCaptureError = { err ->
                val errorEpoch = captureErrorEpoch
                serviceScope.launch {
                    if (errorEpoch != captureErrorEpoch) return@launch
                    _uiState.update { it.copy(diagnostics = it.diagnostics.copy(lastError = err)) }
                    stopStreamingSession(err)
                }
            },
            onShizukuZeroPcmHintChanged = { zeroWindow ->
                rawShizukuZeroPcmActive = zeroWindow
                serviceScope.launch { updateShizukuMmapHint() }
            },
            context = this
        )
        lyricsRepository = LyricsRepository(
            scope = serviceScope,
            cacheDir = File(cacheDir, "lyrics_cache")
        ) { payload ->
            val next = _uiState.updateAndGet { prev ->
                val adjustedPayload = if (payload != null && prev.nowPlaying != null && LrcParser.isTrackMatch(payload.trackKey, prev.nowPlaying)) {
                    payload.copy(offsetMs = prev.lyricsOffsetMs)
                } else {
                    payload
                }
                prev.copy(lyrics = adjustedPayload)
            }
            if (next.isStreaming && next.lyrics != null) {
                transportManager.sendLyrics(next.lyrics)
            }
        }
        mediaMonitor = ActiveMediaMonitor(
            context = this,
            commandFallback = { target, command ->
                dispatchMediaCommandFallback(target, command)
            },
            onExternalSessionActivity = {
                serviceScope.launch {
                    val cur = _uiState.value
                    if (cur.isStreaming && cur.bgVolumeKeysEnabled) {
                        scheduleRemoteVolumePriorityRefresh(delayMs = 350L)
                    }
                }
            }
        ) { nowPlaying, artBytes ->
            val newTrackKey = nowPlaying?.let { "${it.packageName}|${it.title}|${it.artist}" }
            val trackOrPlaybackChanged = nowPlaying != null && (
                lastMediaPkg != nowPlaying.packageName ||
                    lastMediaTrackKey != newTrackKey ||
                    (!lastMediaPlaying && nowPlaying.isPlaying)
                )
            lastMediaPkg = nowPlaying?.packageName
            lastMediaTrackKey = newTrackKey
            lastMediaPlaying = nowPlaying?.isPlaying == true

            val next = _uiState.updateAndGet { prev ->
                val sameSongForOffset = prev.nowPlaying != null &&
                    nowPlaying != null &&
                    LrcParser.isTrackMatch(LrcParser.trackIdentityKey(prev.nowPlaying), nowPlaying)
                val resolvedArt = resolveNextArtworkBytes(prev.nowPlaying, prev.artworkBytes, nowPlaying, artBytes)
                val artHash = nowPlaying?.artworkHash
                if (artHash != null && resolvedArt != null) {
                    artworkCacheByHash[artHash] = resolvedArt
                }
                prev.copy(
                    nowPlaying = nowPlaying,
                    artworkBytes = resolvedArt,
                    lyricsOffsetMs = if (sameSongForOffset) prev.lyricsOffsetMs else 0L,
                    shizukuMmapSilenceHint = computeShizukuMmapHint(
                        isStreaming = prev.isStreaming,
                        captureMode = prev.captureModePreference,
                        zeroWindowActive = rawShizukuZeroPcmActive,
                        mediaPlaying = nowPlaying?.isPlaying == true
                    )
                )
            }
            if (next.isStreaming && nowPlaying != null) {
                transportManager.sendNowPlaying(nowPlaying, artBytes)
                refreshNotification(next)
                if (next.bgVolumeKeysEnabled && trackOrPlaybackChanged) {
                    scheduleRemoteVolumePriorityRefresh()
                }
            }
            lyricsRepository.onTrackChanged(
                nowPlaying = nowPlaying,
                metadataLyrics = nowPlaying?.let { mediaMonitor.metadataLyricsFor(it) }
            )
        }
        callGuard = CallStateGuard(this) { inCall ->
            serviceScope.launch {
                val state = _uiState.value
                if (!state.isStreaming || !state.pauseOnCallEnabled) return@launch
                if (inCall && !pausedByCall) {
                    pausedByCall = true
                    captureController.externalPaused = true
                    mediaMonitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.PAUSE))
                    state.nowPlaying?.let { np ->
                        transportManager.sendNowPlaying(np.copy(isPlaying = false), null)
                    }
                } else if (!inCall && pausedByCall) {
                    pausedByCall = false
                    captureController.externalPaused = false
                }
            }
        }

        remoteVolumeSession = PhoneRemoteVolumeSession(
            context = this,
            onAdjustVolumeDelta = { delta -> serviceScope.launch { adjustTvVolumeBy(delta) } },
            onSetVolumePercent = { pct -> serviceScope.launch { setVolumePercent(pct) } },
            onToggleMute = { serviceScope.launch { toggleTvVolumeMute() } },
            onFallbackMediaCommand = { cmd -> serviceScope.launch { mediaMonitor.executeRemoteCommand(cmd) } }
        )
        nsdDiscovery = NsdReceiverDiscovery(this) { list ->
            discoveredLanReceivers = list
            serviceScope.launch {
                _uiState.update { cur ->
                    cur.copy(targets = BtTargetSelector.mergeLanDiscovery(cur.targets, list))
                }
            }
        }.also { it.start() }

        loadSavedSettings()
        refreshSystemChecks()
        mediaMonitor.start()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_RETURN_TO_PHONE -> stopStreamingSession(getString(R.string.phone_status_returned_to_phone))
            ACTION_TOGGLE_PAUSE_MEDIA -> mediaMonitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.TOGGLE))
            ACTION_START_MEDIA_PROJECTION -> {
                val resCode = intent.getIntExtra(EXTRA_RESULT_CODE, Int.MIN_VALUE)
                val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                if (resCode != Int.MIN_VALUE && data != null) {
                    startMediaProjectionSession(resCode, data)
                }
            }
            ACTION_START_SHIZUKU -> startShizukuSession()
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    fun startMediaProjectionSession(resultCode: Int, consentData: Intent) {
        stopStreamingSession(clearStatus = false)
        refreshSystemChecks()
        val fgsType = SenderFgsTypeResolver.resolveTypes(
            isShizuku = false,
            hasBtPermission = _uiState.value.hasBluetoothConnect,
            sdkInt = Build.VERSION.SDK_INT
        )
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(_uiState.value.copy(isStreaming = true)), fgsType)

        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val proj = runCatching { mpm.getMediaProjection(resultCode, consentData) }.getOrNull()
        if (proj == null) {
            stopStreamingSession(getString(R.string.phone_status_projection_failed))
            return
        }
        proj.registerCallback(projectionCallback, null)
        mediaProjection = proj

        startTransportAndPipeline(captureLabel = getString(R.string.phone_capture_label_mp)).let { ok ->
            if (!ok) {
                runCatching {
                    proj.unregisterCallback(projectionCallback)
                    proj.stop()
                }
                mediaProjection = null
                return
            }
        }
        captureController.startMediaProjectionCapture(proj)
    }

    fun startShizukuSession() {
        stopStreamingSession(clearStatus = false)
        refreshSystemChecks()
        val fgsType = SenderFgsTypeResolver.resolveTypes(
            isShizuku = true,
            hasBtPermission = _uiState.value.hasBluetoothConnect,
            sdkInt = Build.VERSION.SDK_INT
        )
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(_uiState.value.copy(isStreaming = true)), fgsType)

        shizukuStartJob = serviceScope.launch(Dispatchers.IO) {
            val myJob = kotlin.coroutines.coroutineContext[Job]
            val svc = ensureShizukuUserService()
            if (!isActive || shizukuStartJob !== myJob) return@launch
            if (svc == null) {
                serviceScope.launch {
                    prefs.edit().putString("capture_mode", CaptureModePreference.MEDIA_PROJECTION.name).apply()
                    _uiState.update {
                        it.copy(
                            captureModePreference = CaptureModePreference.MEDIA_PROJECTION,
                            diagnostics = it.diagnostics.copy(
                                shizukuStatus = getString(R.string.phone_shizuku_status_connect_failed),
                                lastError = getString(R.string.phone_shizuku_err_fallback)
                            )
                        )
                    }
                    stopStreamingSession(getString(R.string.phone_status_shizuku_switched))
                }
                return@launch
            }
            val pipe = ParcelFileDescriptor.createPipe()
            shizukuReadFd = pipe[0]
            val result = runCatching {
                svc.startCaptureLoopback(48_000, pipe[1], shizukuDeathToken)
            }.getOrElse { "ERROR: ${it.message}" }
            runCatching { pipe[1].close() }

            if (!isActive || shizukuStartJob !== myJob) {
                runCatching { svc.stopCapture() }
                runCatching { pipe[0].close() }
                shizukuReadFd = null
                return@launch
            }

            if (result != "OK") {
                runCatching { pipe[0].close() }
                shizukuReadFd = null
                serviceScope.launch {
                    prefs.edit().putString("capture_mode", CaptureModePreference.MEDIA_PROJECTION.name).apply()
                    _uiState.update {
                        it.copy(
                            captureModePreference = CaptureModePreference.MEDIA_PROJECTION,
                            diagnostics = it.diagnostics.copy(shizukuStatus = result, lastError = result)
                        )
                    }
                    stopStreamingSession(getString(R.string.phone_status_shizuku_loopback_failed))
                }
                return@launch
            }

            serviceScope.launch {
                if (myJob?.isCancelled == true || shizukuStartJob !== myJob) {
                    runCatching { svc.stopCapture() }
                    runCatching { pipe[0].close() }
                    shizukuReadFd = null
                    return@launch
                }
                val shizukuActiveLabel = getString(R.string.phone_shizuku_status_active)
                val shizukuCaptureLabel = getString(R.string.phone_capture_label_shizuku)
                _uiState.update { it.copy(diagnostics = it.diagnostics.copy(shizukuStatus = shizukuActiveLabel)) }
                if (!startTransportAndPipeline(captureLabel = shizukuCaptureLabel)) {
                    runCatching { svc.stopCapture() }
                    runCatching { pipe[0].close() }
                    shizukuReadFd = null
                    return@launch
                }
                captureController.startShizukuPipeCapture(pipe[0])
            }
        }
    }

    private fun resolveConfiguredEndpoint(state: PhoneSenderUiState): Pair<String?, Int> {
        val selected = state.targets.getOrNull(state.selectedTargetIndex)
        val raw = state.manualLanIp.ifBlank { selected?.lastLanIp } ?: return null to state.manualLanPort
        val parsed = BtTargetSelector.parseLanHostAndPort(raw, state.manualLanPort)
        return if (parsed != null) parsed.first to parsed.second else null to state.manualLanPort
    }

    private fun startTransportAndPipeline(captureLabel: String): Boolean {
        val state = _uiState.value
        val selected = state.targets.getOrNull(state.selectedTargetIndex)
        val (lanHost, lanPort) = resolveConfiguredEndpoint(state)
        val mode = when (state.transportPreference) {
            TransportPreference.AUTO_LAN_FIRST -> TransportModeSetting.AUTO_LAN_FIRST
            TransportPreference.BLUETOOTH_ONLY -> TransportModeSetting.BLUETOOTH_ONLY
            TransportPreference.LAN_ONLY -> TransportModeSetting.LAN_ONLY
        }
        if (mode == TransportModeSetting.LAN_ONLY && lanHost.isNullOrBlank()) {
            _uiState.update {
                it.copy(diagnostics = it.diagnostics.copy(lastError = getString(R.string.phone_err_invalid_lan_ip)))
            }
            stopStreamingSession(getString(R.string.phone_status_invalid_lan_ip))
            return false
        }
        acquirePartialWakeLock()
        setNsdDiscoveryActive(false)
        mediaMonitor.refreshNow()
        val isLanInitially = mode == TransportModeSetting.LAN_ONLY ||
            (mode == TransportModeSetting.AUTO_LAN_FIRST && !lanHost.isNullOrBlank())
        val initialCodec = transportManager.activeCodecForTransport(
            isLanInitially,
            state.latencyProfile,
            state.bitrateKbps
        )
        captureController.codecMode = initialCodec
        captureController.bitrateKbps = state.bitrateKbps
        captureController.externalPaused = false
        pausedByCall = false

        transportManager.configure(
            mode = mode,
            btAddress = selected?.btAddress,
            lanHost = lanHost,
            lanPort = lanPort,
            profile = state.latencyProfile,
            codec = initialCodec,
            bitrate = state.bitrateKbps,
            hasBtPerm = state.hasBluetoothConnect
        )
        transportManager.startConnecting()

        isStreamingGlobal = true
        isBgVolumeKeysEnabledGlobal = state.bgVolumeKeysEnabled
        requestTileRefresh()
        autoDndController.syncState(enabled = state.autoDndEnabled, streaming = true)
        _uiState.update {
            val targetLabel = lanHost ?: selected?.name ?: "WaveBridge TV"
            it.copy(
                isStreaming = true,
                isReconnecting = false,
                connectedReceiverName = null,
                statusBanner = getString(R.string.phone_status_connecting, targetLabel),
                shizukuMmapSilenceHint = false,
                diagnostics = applyCodecDiagnostics(
                    initialCodec,
                    state.bitrateKbps,
                    it.diagnostics.copy(
                        captureActiveLabel = captureLabel,
                        lastError = null
                    )
                )
            )
        }
        syncCallGuard(streaming = true, pauseOnCall = state.pauseOnCallEnabled)
        return true
    }

    fun stopStreamingSession(statusText: String? = null, clearStatus: Boolean = true) {
        captureErrorEpoch++
        shizukuStartJob?.cancel()
        shizukuStartJob = null
        reacquireJob?.cancel()
        reacquireJob = null
        remoteVolumeRefreshJob?.cancel()
        remoteVolumeRefreshJob = null
        rawShizukuZeroPcmActive = false
        captureController.beginStop()
        // Close pipes/MediaProjection AFTER clearing captureController.running so EOF is ignored on intentional stop!
        runCatching { shizukuAudioService?.stopCapture() }
        runCatching { shizukuReadFd?.close() }
        shizukuReadFd = null
        runCatching {
            mediaProjection?.unregisterCallback(projectionCallback)
            mediaProjection?.stop()
        }
        mediaProjection = null
        transportManager.stop(DisconnectReason.USER_STOP, sendBye = true)
        captureController.stop()
        callGuard.stop()
        pausedByCall = false
        autoDndController.restoreIfApplied()
        releasePartialWakeLock()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        if (::remoteVolumeSession.isInitialized) {
            remoteVolumeSession.update(enabled = false, volumePercent = 100, muted = false, receiverLabel = null)
        }

        isStreamingGlobal = false
        requestTileRefresh()
        if (clearStatus) {
            setNsdDiscoveryActive(true)
            _uiState.update {
                it.copy(
                    isStreaming = false,
                    isReconnecting = false,
                    connectedReceiverName = null,
                    statusBanner = statusText ?: getString(R.string.phone_status_ready),
                    shizukuMmapSilenceHint = false,
                    isReacquiringShizukuAudio = false,
                    diagnostics = it.diagnostics.copy(
                        transportName = "",
                        captureActiveLabel = ""
                    )
                )
            }
        } else {
            _uiState.update { it.copy(shizukuMmapSilenceHint = false, isReacquiringShizukuAudio = false) }
        }
    }

    private fun requestTileRefresh() {
        runCatching {
            TileService.requestListeningState(
                this,
                ComponentName(this, WaveBridgeTileService::class.java)
            )
        }
    }

    private suspend fun dispatchMediaCommandFallback(
        target: MediaCommandTarget,
        command: RemoteCommandPayload
    ): Boolean {
        val shizukuOk = dispatchMediaCommandViaShizuku(target, command)
        if (shizukuOk) return true
        if (command.action != RemoteAction.SEEK_TO) {
            return WaveBridgeNotificationListener.dispatchMediaAction(target.packageName, command.action)
        }
        return false
    }

    private suspend fun dispatchMediaCommandViaShizuku(
        target: MediaCommandTarget,
        command: RemoteCommandPayload
    ): Boolean {
        val granted = runCatching {
            Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (!granted) return false
        val svc = ensureShizukuUserService() ?: return false
        val posMs = command.seekPositionMs ?: -1L
        val firstAttempt = runCatching {
            svc.dispatchMediaCommand(
                target.sessionToken,
                target.packageName,
                target.sessionTag,
                command.action.name,
                posMs
            )
        }
        if (firstAttempt.isSuccess) return firstAttempt.getOrDefault(false)

        shizukuAudioService = null
        val rebound = ensureShizukuUserService() ?: return false
        return runCatching {
            rebound.dispatchMediaCommand(
                target.sessionToken,
                target.packageName,
                target.sessionTag,
                command.action.name,
                posMs
            )
        }.getOrDefault(false)
    }

    private suspend fun ensureShizukuUserService(): IShizukuAudioService? = shizukuBindMutex.withLock {
        shizukuAudioService?.let { existing ->
            if (existing.asBinder().isBinderAlive) return@withLock existing
            shizukuAudioService = null
        }
        if (!Shizuku.pingBinder()) return@withLock null
        val granted = runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)
        if (!granted) return@withLock null

        val args = Shizuku.UserServiceArgs(
            ComponentName(packageName, ShizukuAudioUserService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("audio_service")
            .debuggable(false)
            .version(SHIZUKU_USER_SERVICE_VERSION)
        shizukuServiceArgs = args

        runCatching { Shizuku.bindUserService(args, shizukuConn) }
        repeat(20) {
            if (shizukuAudioService != null) return@withLock shizukuAudioService
            delay(100L)
        }
        runCatching { Shizuku.unbindUserService(args, shizukuConn, true) }
        null
    }

    fun refreshSystemChecks() {
        val btPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else true
        val recPerm = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val notifPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else true
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val batteryOptIgnored = pm.isIgnoringBatteryOptimizations(packageName)
        val nlsGranted = mediaMonitor.isPermissionGranted()
        if (nlsGranted) mediaMonitor.start()
        val dndAccessGranted = autoDndController.hasPolicyAccess()

        val shizukuRunning = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val shizukuGranted = if (shizukuRunning) {
            runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)
        } else false
        val a11yVolumeEnabled = isAccessibilityVolumeServiceEnabled(this)

        val targets = BtTargetSelector.mergeLanDiscovery(loadBondedTargets(btPerm), discoveredLanReceivers)
        val updated = _uiState.updateAndGet { cur ->
            val savedIdx = prefs.getInt("target_idx", 0).coerceIn(0, (targets.size - 1).coerceAtLeast(0))
            cur.copy(
                targets = targets,
                selectedTargetIndex = savedIdx,
                hasBluetoothConnect = btPerm,
                hasRecordAudio = recPerm,
                hasPostNotifications = notifPerm,
                hasNotificationListenerAccess = nlsGranted,
                hasBatteryExemption = batteryOptIgnored,
                hasDndPolicyAccess = dndAccessGranted,
                hasAccessibilityVolumeAccess = a11yVolumeEnabled,
                shizukuRunning = shizukuRunning,
                shizukuInstalled = shizukuRunning || isShizukuPackageInstalled(),
                shizukuPermissionGranted = shizukuGranted
            )
        }
        autoDndController.syncState(enabled = updated.autoDndEnabled, streaming = updated.isStreaming)
        if (!updated.isStreaming || updated.isReconnecting) {
            setNsdDiscoveryActive(true)
        }
    }

    private fun isShizukuPackageInstalled(): Boolean {
        return runCatching {
            packageManager.getPackageInfo("moe.shizuku.privileged.api", 0)
            true
        }.getOrDefault(false)
    }

    @Suppress("MissingPermission")
    private fun loadBondedTargets(hasBtPerm: Boolean): List<PairedTvTarget> {
        val lastLan = prefs.getString("last_lan_ip", null)
        if (!hasBtPerm) {
            return if (!lastLan.isNullOrBlank()) listOf(PairedTvTarget("WaveBridge LAN ($lastLan)", null, lastLan)) else emptyList()
        }
        val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter ?: return emptyList()
        val bonded = runCatching { adapter.bondedDevices.orEmpty() }.getOrDefault(emptyList())
        val infos = bonded.map { dev ->
            BtTargetSelector.BondedBtDeviceInfo(
                name = dev.name,
                address = dev.address,
                majorDeviceClass = dev.bluetoothClass?.majorDeviceClass ?: 0
            )
        }
        return BtTargetSelector.selectTargets(
            bonded = infos,
            lastAddr = prefs.getString("last_bt_addr", null),
            knownLanByAddr = { addr -> prefs.getString("lan_$addr", null) }
        )
    }

    // --- UI Configuration Mutators ---

    fun selectTarget(index: Int) {
        prefs.edit().putInt("target_idx", index).apply()
        _uiState.update { it.copy(selectedTargetIndex = index) }
    }

    fun setManualLanHost(ip: String) {
        prefs.edit().putString("manual_lan_ip", ip.trim()).apply()
        _uiState.update { it.copy(manualLanIp = ip.trim()) }
    }

    fun setCaptureMode(mode: CaptureModePreference) {
        val prev = _uiState.value
        val changed = prev.captureModePreference != mode
        prefs.edit().putString("capture_mode", mode.name).apply()
        _uiState.update { it.copy(captureModePreference = mode) }
        if (prev.isStreaming && changed) {
            if (mode == CaptureModePreference.SHIZUKU_SILENT) {
                startShizukuSession()
            } else {
                stopStreamingSession(getString(R.string.phone_status_switched_mp))
            }
        }
    }

    fun setTransportPreference(pref: TransportPreference) {
        prefs.edit().putString("transport_pref", pref.name).apply()
        _uiState.update { it.copy(transportPreference = pref) }
        val state = _uiState.value
        val selected = state.targets.getOrNull(state.selectedTargetIndex)
        val (lanHost, lanPort) = resolveConfiguredEndpoint(state)
        val mode = when (pref) {
            TransportPreference.AUTO_LAN_FIRST -> TransportModeSetting.AUTO_LAN_FIRST
            TransportPreference.BLUETOOTH_ONLY -> TransportModeSetting.BLUETOOTH_ONLY
            TransportPreference.LAN_ONLY -> TransportModeSetting.LAN_ONLY
        }
        val isLanNow = mode == TransportModeSetting.LAN_ONLY || (mode == TransportModeSetting.AUTO_LAN_FIRST && !lanHost.isNullOrBlank())
        val targetCodec = transportManager.activeCodecForTransport(isLanNow, state.latencyProfile, state.bitrateKbps)
        if (captureController.codecMode != targetCodec) {
            captureController.codecMode = targetCodec
            captureController.forceDiscontinuityNext = true
        }
        _uiState.update {
            it.copy(diagnostics = applyCodecDiagnostics(targetCodec, state.bitrateKbps, it.diagnostics))
        }
        transportManager.configure(
            mode = mode,
            btAddress = selected?.btAddress,
            lanHost = lanHost,
            lanPort = lanPort,
            profile = state.latencyProfile,
            codec = targetCodec,
            bitrate = state.bitrateKbps,
            hasBtPerm = state.hasBluetoothConnect
        )
        if (state.isStreaming) {
            if (mode == TransportModeSetting.LAN_ONLY && lanHost.isNullOrBlank()) {
                stopStreamingSession(getString(R.string.phone_status_invalid_lan_ip))
            } else {
                transportManager.startConnecting()
            }
        }
    }

    fun setLatencyProfile(profile: LatencyProfile) {
        updateAndSyncProfile { it.copy(latencyProfile = profile) }
    }

    fun setBitrateKbps(kbps: Int) {
        val clamped = AudioQualityPolicy.normalizeBitrateSelection(kbps)
        if (captureController.bitrateKbps != clamped) {
            captureController.bitrateKbps = clamped
            captureController.forceDiscontinuityNext = true
        }
        updateAndSyncProfile { it.copy(bitrateKbps = clamped) }
    }

    fun selectEqPreset(preset: EqPreset) {
        updateAndSyncProfile {
            it.copy(
                eqPreset = preset,
                nightModeDrcEnabled = if (preset == EqPreset.NIGHT_EQ) true else it.nightModeDrcEnabled
            )
        }
    }

    fun setNightDrc(enabled: Boolean) {
        updateAndSyncProfile { it.copy(nightModeDrcEnabled = enabled) }
    }

    fun setLoudness(enabled: Boolean) {
        updateAndSyncProfile { it.copy(loudnessEnabled = enabled) }
    }

    fun setPauseOnCall(enabled: Boolean) {
        prefs.edit().putBoolean("pause_on_call", enabled).apply()
        val updated = _uiState.updateAndGet { it.copy(pauseOnCallEnabled = enabled) }
        syncCallGuard(updated.isStreaming, updated.pauseOnCallEnabled)
    }

    private fun syncCallGuard(streaming: Boolean, pauseOnCall: Boolean) {
        if (streaming && pauseOnCall) {
            callGuard.start()
        } else {
            callGuard.stop()
            pausedByCall = false
            if (::captureController.isInitialized) {
                captureController.externalPaused = false
            }
        }
    }

    fun setAutoDndEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("auto_dnd_enabled", enabled).apply()
        val hasAccess = autoDndController.hasPolicyAccess()
        val updated = _uiState.updateAndGet {
            it.copy(
                autoDndEnabled = enabled,
                hasDndPolicyAccess = hasAccess
            )
        }
        autoDndController.syncState(enabled = updated.autoDndEnabled, streaming = updated.isStreaming)
    }

    fun setLyricsAutoFetchEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("lyrics_auto_fetch", enabled).apply()
        _uiState.update { it.copy(lyricsAutoFetchEnabled = enabled) }
        lyricsRepository.setAutoFetchEnabled(enabled)
    }

    fun retryLyricsLookup() {
        lyricsRepository.retryLyricsLookup()
    }

    fun adjustLyricsOffsetMs(deltaMs: Long) {
        val next = _uiState.updateAndGet { prev ->
            val newOffset = (prev.lyricsOffsetMs + deltaMs).coerceIn(-10_000L, 10_000L)
            prev.copy(
                lyricsOffsetMs = newOffset,
                lyrics = prev.lyrics?.copy(offsetMs = newOffset)
            )
        }
        if (next.isStreaming && next.lyrics != null) {
            transportManager.sendLyrics(next.lyrics)
        }
    }

    fun resetLyricsOffsetMs() {
        val next = _uiState.updateAndGet { prev ->
            prev.copy(
                lyricsOffsetMs = 0L,
                lyrics = prev.lyrics?.copy(offsetMs = 0L)
            )
        }
        if (next.isStreaming && next.lyrics != null) {
            transportManager.sendLyrics(next.lyrics)
        }
    }

    fun setVolumeMode(mode: TvVolumeMode) {
        val updated = _uiState.updateAndGet { it.copy(volumeMode = mode) }
        syncRemoteVolumeSession(updated)
        sendCurrentVolumeToReceiver(updated)
    }

    fun setVolumePercent(percent: Int) {
        val clamped = percent.coerceIn(0, 100)
        val updated = _uiState.updateAndGet { cur ->
            val nextMuted = if (clamped > 0) false else cur.volumeMuted
            cur.copy(volumePercent = clamped, volumeMuted = nextMuted)
        }
        syncRemoteVolumeSession(updated)
        sendCurrentVolumeToReceiver(updated)
    }

    fun setVolumeMuted(muted: Boolean) {
        val updated = _uiState.updateAndGet { it.copy(volumeMuted = muted) }
        syncRemoteVolumeSession(updated)
        sendCurrentVolumeToReceiver(updated)
    }

    fun adjustTvVolumeBy(deltaPercent: Int) {
        val cur = _uiState.value
        setVolumePercent((cur.volumePercent + deltaPercent).coerceIn(0, 100))
    }

    fun toggleTvVolumeMute() {
        val cur = _uiState.value
        setVolumeMuted(!cur.volumeMuted)
    }

    fun setBgVolumeKeysEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("bg_volume_keys", enabled).apply()
        isBgVolumeKeysEnabledGlobal = enabled
        val updated = _uiState.updateAndGet { it.copy(bgVolumeKeysEnabled = enabled) }
        syncRemoteVolumeSession(updated)
        if (updated.isStreaming && enabled) {
            scheduleRemoteVolumePriorityRefresh(delayMs = 200L)
        } else {
            remoteVolumeRefreshJob?.cancel()
        }
    }

    private fun sendCurrentVolumeToReceiver(state: PhoneSenderUiState) {
        if (!state.isStreaming) return
        val rev = volumeSyncTracker.nextOutgoingRevision()
        transportManager.sendVolumeControl(
            VolumeControlPayload(
                revision = rev,
                origin = ProfileOrigin.SENDER,
                mode = state.volumeMode,
                volumePercent = state.volumePercent,
                muted = state.volumeMuted,
                systemVolumeFixed = state.systemVolumeFixed
            )
        )
    }

    private fun syncRemoteVolumeSession(state: PhoneSenderUiState) {
        if (!::remoteVolumeSession.isInitialized) return
        remoteVolumeSession.update(
            enabled = state.isStreaming && state.bgVolumeKeysEnabled,
            volumePercent = state.volumePercent,
            muted = state.volumeMuted,
            receiverLabel = state.connectedReceiverName
        )
    }

    private fun scheduleRemoteVolumePriorityRefresh(delayMs: Long = 350L) {
        remoteVolumeRefreshJob?.cancel()
        remoteVolumeRefreshJob = serviceScope.launch {
            delay(delayMs)
            val state = _uiState.value
            if (state.isStreaming && state.bgVolumeKeysEnabled && ::remoteVolumeSession.isInitialized) {
                remoteVolumeSession.refreshPriority()
            }
        }
    }

    private fun updateShizukuMmapHint() {
        _uiState.update { prev ->
            prev.copy(
                shizukuMmapSilenceHint = computeShizukuMmapHint(
                    isStreaming = prev.isStreaming,
                    captureMode = prev.captureModePreference,
                    zeroWindowActive = rawShizukuZeroPcmActive,
                    mediaPlaying = prev.nowPlaying?.isPlaying == true
                )
            )
        }
    }

    fun toggleMediaPlayback() {
        mediaMonitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.TOGGLE))
    }

    fun reacquireShizukuAudioStream() {
        val cur = _uiState.value
        if (!cur.isStreaming ||
            cur.captureModePreference != CaptureModePreference.SHIZUKU_SILENT ||
            cur.isReacquiringShizukuAudio ||
            reacquireJob?.isActive == true
        ) {
            return
        }
        reacquireJob?.cancel()
        reacquireJob = serviceScope.launch {
            performShizukuStreamReacquire()
        }
    }

    internal suspend fun performShizukuStreamReacquire(
        pausePlayDelayMs: Long = 350L,
        waitNonZeroTimeoutMs: Long = 900L
    ) {
        val snapshot = _uiState.value
        if (!snapshot.isStreaming ||
            snapshot.captureModePreference != CaptureModePreference.SHIZUKU_SILENT ||
            snapshot.isReacquiringShizukuAudio
        ) {
            return
        }
        val entered = _uiState.updateAndGet { cur ->
            if (cur.isReacquiringShizukuAudio) cur else cur.copy(isReacquiringShizukuAudio = true)
        }
        if (!entered.isReacquiringShizukuAudio) return
        try {
            mediaMonitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.PAUSE))
            delay(pausePlayDelayMs)
            mediaMonitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.PLAY))

            var waited = 0L
            val pollStep = 100L.coerceAtMost(waitNonZeroTimeoutMs.coerceAtLeast(1L))
            while (waited < waitNonZeroTimeoutMs && rawShizukuZeroPcmActive) {
                delay(pollStep)
                waited += pollStep
            }
        } finally {
            _uiState.update { it.copy(isReacquiringShizukuAudio = false) }
        }
    }

    fun skipNextMedia() = mediaMonitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.NEXT))
    fun skipPreviousMedia() = mediaMonitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.PREVIOUS))
    fun seekMediaTo(positionMs: Long, echoToReceiver: Boolean = true) {
        val nowElapsed = android.os.SystemClock.elapsedRealtime()
        val updated = _uiState.updateAndGet { prev ->
            val np = prev.nowPlaying ?: return@updateAndGet prev
            val clamped = if (np.durationMs > 0L) positionMs.coerceIn(0L, np.durationMs) else positionMs.coerceAtLeast(0L)
            prev.copy(
                nowPlaying = np.copy(
                    positionMs = clamped,
                    updatedAtRealtimeMs = nowElapsed
                )
            )
        }
        val target = updated.nowPlaying?.positionMs ?: positionMs.coerceAtLeast(0L)
        if (echoToReceiver && updated.isStreaming && updated.nowPlaying != null) {
            transportManager.sendNowPlaying(updated.nowPlaying, null)
        }
        mediaMonitor.executeRemoteCommand(
            RemoteCommandPayload(action = RemoteAction.SEEK_TO, seekPositionMs = target)
        )
    }

    private fun updateAndSyncProfile(transform: (PhoneSenderUiState) -> PhoneSenderUiState) {
        val next = _uiState.updateAndGet { transform(it) }
        saveAudioSettings(next)
        syncWifiLockForProfile(next.latencyProfile)

        val selected = next.targets.getOrNull(next.selectedTargetIndex)
        val (lanHost, lanPort) = resolveConfiguredEndpoint(next)
        val isLan = next.diagnostics.transportName.startsWith("LAN") ||
            (!next.isStreaming && (next.transportPreference == TransportPreference.LAN_ONLY ||
                (next.transportPreference == TransportPreference.AUTO_LAN_FIRST && !lanHost.isNullOrBlank())))
        val targetCodec = transportManager.activeCodecForTransport(isLan, next.latencyProfile, next.bitrateKbps)
        if (captureController.codecMode != targetCodec) {
            captureController.codecMode = targetCodec
            captureController.forceDiscontinuityNext = true
        }
        val mode = when (next.transportPreference) {
            TransportPreference.AUTO_LAN_FIRST -> TransportModeSetting.AUTO_LAN_FIRST
            TransportPreference.BLUETOOTH_ONLY -> TransportModeSetting.BLUETOOTH_ONLY
            TransportPreference.LAN_ONLY -> TransportModeSetting.LAN_ONLY
        }
        transportManager.configure(
            mode = mode,
            btAddress = selected?.btAddress,
            lanHost = lanHost,
            lanPort = lanPort,
            profile = next.latencyProfile,
            codec = targetCodec,
            bitrate = next.bitrateKbps,
            hasBtPerm = next.hasBluetoothConnect
        )
        _uiState.update {
            it.copy(
                diagnostics = applyCodecDiagnostics(targetCodec, next.bitrateKbps, it.diagnostics)
            )
        }
        if (next.isStreaming) {
            val rev = profileTracker.nextOutgoingRevision()
            transportManager.sendProfileUpdate(
                ProfileUpdatePayload(
                    revision = rev,
                    origin = ProfileOrigin.SENDER,
                    latencyProfile = next.latencyProfile,
                    codec = targetCodec,
                    bitrateKbps = next.bitrateKbps,
                    eqPreset = next.eqPreset,
                    nightModeDrcEnabled = next.nightModeDrcEnabled,
                    loudnessEnabled = next.loudnessEnabled
                )
            )
        }
    }

    private fun saveAudioSettings(state: PhoneSenderUiState) {
        prefs.edit()
            .putString("latency_profile", state.latencyProfile.name)
            .putInt("bitrate_kbps", state.bitrateKbps)
            .putString("eq_preset", state.eqPreset.name)
            .putBoolean("night_drc", state.nightModeDrcEnabled)
            .putBoolean("loudness", state.loudnessEnabled)
            .apply()
    }

    private fun loadSavedSettings() {
        _uiState.update {
            it.copy(
                manualLanIp = prefs.getString("manual_lan_ip", "").orEmpty(),
                captureModePreference = runCatching {
                    CaptureModePreference.valueOf(prefs.getString("capture_mode", CaptureModePreference.MEDIA_PROJECTION.name)!!)
                }.getOrDefault(CaptureModePreference.MEDIA_PROJECTION),
                transportPreference = runCatching {
                    TransportPreference.valueOf(prefs.getString("transport_pref", TransportPreference.AUTO_LAN_FIRST.name)!!)
                }.getOrDefault(TransportPreference.AUTO_LAN_FIRST),
                latencyProfile = runCatching {
                    LatencyProfile.valueOf(prefs.getString("latency_profile", LatencyProfile.MUSIC.name)!!)
                }.getOrDefault(LatencyProfile.MUSIC),
                bitrateKbps = AudioQualityPolicy.normalizeBitrateSelection(prefs.getInt("bitrate_kbps", 192)),
                eqPreset = runCatching {
                    EqPreset.valueOf(prefs.getString("eq_preset", EqPreset.ORIGINAL.name)!!)
                }.getOrDefault(EqPreset.ORIGINAL),
                nightModeDrcEnabled = prefs.getBoolean("night_drc", false),
                loudnessEnabled = prefs.getBoolean("loudness", false),
                pauseOnCallEnabled = prefs.getBoolean("pause_on_call", true),
                autoDndEnabled = prefs.getBoolean("auto_dnd_enabled", false),
                lyricsAutoFetchEnabled = prefs.getBoolean("lyrics_auto_fetch", true),
                bgVolumeKeysEnabled = prefs.getBoolean("bg_volume_keys", false)
            )
        }
        isBgVolumeKeysEnabledGlobal = _uiState.value.bgVolumeKeysEnabled
        lyricsRepository.setAutoFetchEnabled(prefs.getBoolean("lyrics_auto_fetch", true))
    }

    // --- PhoneTransportCallbacks ---

    override fun onTransportConnected(transportName: String, receiverName: String, discoveredLanIp: String?, isHandover: Boolean) {
        serviceScope.launch {
            setNsdDiscoveryActive(false)
            val isLan = transportName.startsWith("LAN")
            val cur = _uiState.value
            if (cur.isStreaming) {
                acquirePartialWakeLock()
            }
            val nextCodec = transportManager.activeCodecForTransport(isLan, cur.latencyProfile, cur.bitrateKbps)
            if (captureController.codecMode != nextCodec) {
                captureController.codecMode = nextCodec
                captureController.forceDiscontinuityNext = true
            }
            if (!discoveredLanIp.isNullOrBlank() || cur.targets.getOrNull(cur.selectedTargetIndex)?.btAddress != null) {
                val ed = prefs.edit()
                if (!discoveredLanIp.isNullOrBlank()) {
                    ed.putString("last_lan_ip", discoveredLanIp)
                    cur.targets.getOrNull(cur.selectedTargetIndex)?.btAddress?.let { btAddr ->
                        ed.putString("lan_$btAddr", discoveredLanIp)
                    }
                }
                cur.targets.getOrNull(cur.selectedTargetIndex)?.btAddress?.let { btAddr ->
                    ed.putString("last_bt_addr", btAddr)
                }
                ed.apply()
            }

            // Always synchronize active EQ/Loudness/NightDRC & Profile immediately upon connect/handover
            val rev = profileTracker.nextOutgoingRevision()
            transportManager.sendProfileUpdate(
                ProfileUpdatePayload(
                    revision = rev,
                    origin = ProfileOrigin.SENDER,
                    latencyProfile = cur.latencyProfile,
                    codec = nextCodec,
                    bitrateKbps = cur.bitrateKbps,
                    eqPreset = cur.eqPreset,
                    nightModeDrcEnabled = cur.nightModeDrcEnabled,
                    loudnessEnabled = cur.loudnessEnabled
                )
            )
            cur.nowPlaying?.let { np ->
                val art = cur.artworkBytes ?: np.artworkHash?.let { artworkCacheByHash[it] }
                transportManager.sendNowPlaying(np, art)
            }
            cur.lyrics?.let { lyr -> transportManager.sendLyrics(lyr.copy(offsetMs = cur.lyricsOffsetMs)) }

            val nextState = _uiState.updateAndGet { latest ->
                latest.copy(
                    isReconnecting = false,
                    connectedReceiverName = receiverName,
                    statusBanner = getString(R.string.phone_status_connected, receiverName),
                    diagnostics = applyCodecDiagnostics(
                        nextCodec,
                        latest.bitrateKbps,
                        latest.diagnostics.copy(transportName = transportName)
                    )
                )
            }
            syncRemoteVolumeSession(nextState)
            if (nextState.bgVolumeKeysEnabled) {
                scheduleRemoteVolumePriorityRefresh(delayMs = 200L)
            }
            refreshNotification(nextState)
        }
    }

    override fun onStandbyWaiting(activeDeviceName: String?) {
        serviceScope.launch {
            val activeName = activeDeviceName ?: getString(R.string.phone_status_another_device)
            _uiState.update {
                it.copy(statusBanner = getString(R.string.phone_status_standby_waiting, activeName))
            }
        }
    }

    override fun onRemoteCommandReceived(cmd: RemoteCommandPayload) {
        serviceScope.launch {
            val targetPos = cmd.seekPositionMs
            if (cmd.action == RemoteAction.SEEK_TO && targetPos != null) {
                seekMediaTo(targetPos, echoToReceiver = false)
            } else {
                mediaMonitor.executeRemoteCommand(cmd)
            }
        }
    }

    override fun onProfileUpdateReceived(update: ProfileUpdatePayload) {
        serviceScope.launch {
            if (!profileTracker.acceptIncoming(update)) return@launch
            val prefBitrate = AudioQualityPolicy.normalizeBitrateSelection(update.bitrateKbps)
            var targetCodec = AudioCodecMode.OPUS_20MS
            val next = _uiState.updateAndGet { cur ->
                val isLan = cur.diagnostics.transportName.startsWith("LAN")
                targetCodec = transportManager.activeCodecForTransport(isLan, update.latencyProfile, prefBitrate)
                cur.copy(
                    latencyProfile = update.latencyProfile,
                    eqPreset = update.eqPreset,
                    nightModeDrcEnabled = update.nightModeDrcEnabled,
                    loudnessEnabled = update.loudnessEnabled,
                    bitrateKbps = prefBitrate,
                    diagnostics = applyCodecDiagnostics(targetCodec, prefBitrate, cur.diagnostics)
                )
            }
            if (captureController.codecMode != targetCodec) {
                captureController.codecMode = targetCodec
                captureController.forceDiscontinuityNext = true
            }
            captureController.bitrateKbps = prefBitrate
            saveAudioSettings(next)
            syncWifiLockForProfile(next.latencyProfile)

            val selected = next.targets.getOrNull(next.selectedTargetIndex)
            val (lanHost, lanPort) = resolveConfiguredEndpoint(next)
            val mode = when (next.transportPreference) {
                TransportPreference.AUTO_LAN_FIRST -> TransportModeSetting.AUTO_LAN_FIRST
                TransportPreference.BLUETOOTH_ONLY -> TransportModeSetting.BLUETOOTH_ONLY
                TransportPreference.LAN_ONLY -> TransportModeSetting.LAN_ONLY
            }
            transportManager.configure(
                mode = mode,
                btAddress = selected?.btAddress,
                lanHost = lanHost,
                lanPort = lanPort,
                profile = next.latencyProfile,
                codec = targetCodec,
                bitrate = next.bitrateKbps,
                hasBtPerm = next.hasBluetoothConnect
            )
        }
    }

    override fun onVolumeControlReceived(payload: VolumeControlPayload) {
        serviceScope.launch {
            if (!volumeSyncTracker.acceptRevision(payload.revision)) return@launch
            val next = _uiState.updateAndGet { cur ->
                cur.copy(
                    volumeMode = payload.mode,
                    volumePercent = payload.volumePercent.coerceIn(0, 100),
                    volumeMuted = payload.muted,
                    systemVolumeFixed = payload.systemVolumeFixed
                )
            }
            syncRemoteVolumeSession(next)
        }
    }

    override fun onHeartbeatPong(rttMs: Long, stats: HeartbeatPayload) {
        serviceScope.launch {
            _uiState.update {
                it.copy(
                    diagnostics = it.diagnostics.copy(
                        rttMs = rttMs,
                        receiverBufferMs = stats.jitterBufferMs,
                        audioTrackLatencyMs = stats.audioTrackLatencyMs,
                        lateDrops = stats.lateDrops,
                        transportName = stats.transportName.ifBlank { it.diagnostics.transportName }
                    )
                )
            }
        }
    }

    override fun onDisconnected(reason: DisconnectReason, message: String) {
        serviceScope.launch {
            if (reason == DisconnectReason.UNEXPECTED_DROP && _uiState.value.isStreaming) {
                setNsdDiscoveryActive(true)
                val next = _uiState.value.copy(isReconnecting = true, statusBanner = message)
                _uiState.value = next
                refreshNotification(next)
            } else {
                stopStreamingSession(message)
            }
        }
    }

    private fun setNsdDiscoveryActive(active: Boolean) {
        if (active && !isServiceDestroyed) {
            nsdDiscovery?.start()
        } else {
            nsdDiscovery?.stop()
        }
    }

    internal fun isNsdDiscoveryActiveForTest(): Boolean = nsdDiscovery?.isStartedForTest() == true

    internal fun installNsdBackendForTest(backend: com.ilya.tvstream.sender.network.NsdBackend) {
        nsdDiscovery?.stop()
        nsdDiscovery = NsdReceiverDiscovery(this, backend) { list ->
            discoveredLanReceivers = list
            serviceScope.launch {
                _uiState.update { cur ->
                    cur.copy(targets = BtTargetSelector.mergeLanDiscovery(cur.targets, list))
                }
            }
        }.also {
            if (!isServiceDestroyed && (!_uiState.value.isStreaming || _uiState.value.isReconnecting)) {
                it.start()
            }
        }
    }

    override fun onArtworkRequested(hash: String) {
        serviceScope.launch {
            val bytes = artworkCacheByHash[hash]
                ?: _uiState.value.artworkBytes?.takeIf { _uiState.value.nowPlaying?.artworkHash == hash }
            if (bytes != null) {
                transportManager.forceSendArtwork(hash, bytes)
            }
        }
    }

    private fun createNotificationChannel() {
        val mgr = getSystemService(NotificationManager::class.java)
        mgr.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.phone_notif_channel_name), NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun refreshNotification(state: PhoneSenderUiState) {
        val mgr = getSystemService(NotificationManager::class.java)
        mgr.notify(NOTIFICATION_ID, buildNotification(state))
    }

    private fun buildNotification(state: PhoneSenderUiState): Notification {
        val openIntent = packageManager.getLaunchIntentForPackage(packageName)
            ?: Intent(this, com.ilya.tvstream.sender.StartCaptureTrampolineActivity::class.java)
        val openPending = PendingIntent.getActivity(
            this,
            1,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val returnPending = PendingIntent.getService(
            this,
            2,
            Intent(this, SenderForegroundService::class.java).setAction(ACTION_RETURN_TO_PHONE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val togglePending = PendingIntent.getService(
            this,
            3,
            Intent(this, SenderForegroundService::class.java).setAction(ACTION_TOGGLE_PAUSE_MEDIA),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val targetName = state.connectedReceiverName?.takeIf { it.isNotBlank() }
            ?: state.targets.getOrNull(state.selectedTargetIndex)?.name
            ?: "WaveBridge TV"
        val title = if (state.isReconnecting) {
            getString(R.string.phone_notif_title_reconnecting, targetName)
        } else {
            getString(R.string.phone_notif_title_active, targetName)
        }
        val content = state.nowPlaying?.let {
            listOf(it.title, it.artist).filter { s -> s.isNotBlank() }.joinToString(" — ")
        }?.ifBlank { null } ?: state.diagnostics.captureActiveLabel.ifBlank { getString(R.string.phone_diag_idle) }

        val builder = Notification.Builder(this, CHANNEL_ID)
        val toggleLabel = getString(if (state.nowPlaying?.isPlaying == false) R.string.phone_action_play else R.string.phone_action_pause)
        return builder
            .setContentTitle(title)
            .setContentText(content)
            .setSmallIcon(R.drawable.ic_wavebridge_tile)
            .setContentIntent(openPending)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.phone_action_return_phone), returnPending).build())
            .addAction(Notification.Action.Builder(null, toggleLabel, togglePending).build())
            .build()
    }

    private fun acquirePartialWakeLock() {
        streamingLocksActive = true
        if (partialWakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            partialWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WaveBridgeSender::StreamLock")
        }
        if (partialWakeLock?.isHeld == false) {
            partialWakeLock?.acquire(4 * 60 * 60 * 1000L)
        }
        syncWifiLockForProfile(_uiState.value.latencyProfile)
    }

    private fun syncWifiLockForProfile(profile: LatencyProfile) {
        if (streamingLocksActive && profile == LatencyProfile.VIDEO) {
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                wifiLock = wm?.createWifiLock(wifiLockModeForApi(Build.VERSION.SDK_INT), "WaveBridgeSender::WifiLock")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wifiLock?.isHeld == false) {
                runCatching { wifiLock?.acquire() }
            }
        } else {
            runCatching {
                if (wifiLock?.isHeld == true) wifiLock?.release()
            }
        }
    }

    private fun releasePartialWakeLock() {
        streamingLocksActive = false
        runCatching {
            if (partialWakeLock?.isHeld == true) partialWakeLock?.release()
        }
        runCatching {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        createNotificationChannel()
        val next = _uiState.updateAndGet { cur ->
            val localizedBanner = when {
                cur.isReconnecting -> cur.statusBanner
                cur.isStreaming && cur.connectedReceiverName != null ->
                    getString(R.string.phone_status_connected, cur.connectedReceiverName)
                !cur.isStreaming && cur.diagnostics.lastError == null ->
                    getString(R.string.phone_status_ready)
                else -> cur.statusBanner
            }
            val localizedCapture = if (cur.isStreaming && cur.diagnostics.captureActiveLabel.isNotBlank()) {
                when (cur.captureModePreference) {
                    CaptureModePreference.SHIZUKU_SILENT -> getString(R.string.phone_capture_label_shizuku)
                    CaptureModePreference.MEDIA_PROJECTION -> getString(R.string.phone_capture_label_mp)
                }
            } else {
                cur.diagnostics.captureActiveLabel
            }
            val localizedShizukuStatus = if (
                cur.isStreaming && cur.captureModePreference == CaptureModePreference.SHIZUKU_SILENT
            ) {
                getString(R.string.phone_shizuku_status_active)
            } else {
                cur.diagnostics.shizukuStatus
            }
            cur.copy(
                statusBanner = localizedBanner,
                diagnostics = cur.diagnostics.copy(
                    captureActiveLabel = localizedCapture,
                    shizukuStatus = localizedShizukuStatus
                )
            )
        }
        if (next.isStreaming) {
            refreshNotification(next)
        }
    }

    override fun onDestroy() {
        isServiceDestroyed = true
        super.onDestroy()
        if (activeInstanceRef?.get() === this) {
            activeInstanceRef = null
        }
        stopStreamingSession(clearStatus = false)
        autoDndController.restoreIfApplied()
        setNsdDiscoveryActive(false)
        if (::remoteVolumeSession.isInitialized) {
            remoteVolumeSession.release()
        }
        runCatching {
            shizukuAudioService?.stopCapture()
            shizukuAudioService?.destroy()
        }
        shizukuAudioService = null
        shizukuServiceArgs?.let { args ->
            runCatching { Shizuku.unbindUserService(args, shizukuConn, true) }
        }
        mediaMonitor.stop()
        callGuard.stop()
        serviceScope.cancel()
    }

    private fun applyCodecDiagnostics(
        codec: AudioCodecMode,
        prefBitrateKbps: Int,
        diag: PhoneDiagnosticsUi
    ): PhoneDiagnosticsUi = diag.copy(
        bitrateKbps = AudioQualityPolicy.effectiveBitrateKbps(codec, prefBitrateKbps),
        codecName = AudioQualityPolicy.formatCodecLabel(codec)
    )

    companion object {
        const val SHIZUKU_USER_SERVICE_VERSION: Int = 4
        @Volatile var isStreamingGlobal: Boolean = false
        @Volatile var isBgVolumeKeysEnabledGlobal: Boolean = false
        @Volatile private var activeInstanceRef: WeakReference<SenderForegroundService>? = null
        const val ACTION_START_MEDIA_PROJECTION = "com.ilya.tvstream.sender.START_MP"
        const val ACTION_START_SHIZUKU = "com.ilya.tvstream.sender.START_SHIZUKU"
        const val ACTION_RETURN_TO_PHONE = "com.ilya.tvstream.sender.RETURN_PHONE"
        const val ACTION_TOGGLE_PAUSE_MEDIA = "com.ilya.tvstream.sender.TOGGLE_PAUSE"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL_ID = "wavebridge_sender_channel"
        private const val NOTIFICATION_ID = 2001

        fun dispatchGlobalTvVolumeStep(deltaPercent: Int): Boolean {
            val svc = activeInstanceRef?.get() ?: return false
            svc.adjustTvVolumeBy(deltaPercent)
            return true
        }

        fun dispatchGlobalTvVolumeMute(): Boolean {
            val svc = activeInstanceRef?.get() ?: return false
            svc.toggleTvVolumeMute()
            return true
        }

        fun isAccessibilityVolumeServiceEnabled(context: Context): Boolean {
            val expected = ComponentName(context, WaveBridgeVolumeAccessibilityService::class.java)
            val enabledServices = runCatching {
                Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            }.getOrNull().orEmpty()
            val a11yEnabled = runCatching {
                Settings.Secure.getInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1
            }.getOrDefault(false)
            if (a11yEnabled && enabledServices.isNotBlank()) {
                val splitter = TextUtils.SimpleStringSplitter(':')
                splitter.setString(enabledServices)
                while (splitter.hasNext()) {
                    val comp = ComponentName.unflattenFromString(splitter.next())
                    if (comp == expected) return true
                }
            }
            val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
            return am?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                ?.any { info ->
                    info.resolveInfo?.serviceInfo?.let {
                        it.packageName == context.packageName && it.name == WaveBridgeVolumeAccessibilityService::class.java.name
                    } == true
                } == true
        }

        @Suppress("DEPRECATION")
        fun wifiLockModeForApi(sdkInt: Int): Int =
            if (sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }

        internal fun computeShizukuMmapHint(
            isStreaming: Boolean,
            captureMode: CaptureModePreference,
            zeroWindowActive: Boolean,
            mediaPlaying: Boolean
        ): Boolean = isStreaming && captureMode == CaptureModePreference.SHIZUKU_SILENT && zeroWindowActive && mediaPlaying

        internal fun resolveNextArtworkBytes(
            prev: NowPlayingPayload?,
            prevArtBytes: ByteArray?,
            next: NowPlayingPayload?,
            incomingArtBytes: ByteArray?
        ): ByteArray? {
            if (next == null) return null
            if (incomingArtBytes != null) return incomingArtBytes
            val nextHash = next.artworkHash ?: return null
            val sameMediaIdentity = prev != null &&
                prev.packageName == next.packageName &&
                prev.title == next.title &&
                prev.artist == next.artist &&
                prev.artworkHash == nextHash
            return if (sameMediaIdentity) prevArtBytes else null
        }
    }
}
