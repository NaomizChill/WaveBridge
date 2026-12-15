package com.ilya.tvstream.receiver.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.wifi.WifiManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.ilya.tvstream.receiver.R
import java.io.File
import com.ilya.tvstream.receiver.audio.OpusDecoderEngine
import com.ilya.tvstream.receiver.audio.PcmOutputEngine
import com.ilya.tvstream.receiver.audio.SystemVolumeState
import com.ilya.tvstream.receiver.audio.TvSystemVolumeController
import com.ilya.tvstream.receiver.media.TvMediaSessionHost
import com.ilya.tvstream.receiver.network.LanAddressResolver
import com.ilya.tvstream.receiver.transport.ReceiverServerCallbacks
import com.ilya.tvstream.receiver.transport.ReceiverStreamServer
import com.ilya.tvstream.receiver.ui.TvSourceDeviceUi
import com.ilya.tvstream.shared.audio.DspConfig
import com.ilya.tvstream.shared.protocol.AudioFramePacket
import com.ilya.tvstream.shared.protocol.EqPreset
import com.ilya.tvstream.shared.protocol.HeartbeatPayload
import com.ilya.tvstream.shared.protocol.LatencyProfile
import com.ilya.tvstream.shared.protocol.LyricsPayload
import com.ilya.tvstream.shared.protocol.NowPlayingPayload
import com.ilya.tvstream.shared.protocol.ProfileUpdatePayload
import com.ilya.tvstream.shared.protocol.RemoteAction
import com.ilya.tvstream.shared.protocol.RemoteCommandPayload
import com.ilya.tvstream.shared.protocol.SourcePlatform
import com.ilya.tvstream.shared.protocol.TvVolumeMode
import com.ilya.tvstream.shared.protocol.VolumeControlPayload
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

object TvNowPlayingRebaser {
    fun rebaseToTvClock(
        payload: NowPlayingPayload,
        tvElapsedNowMs: Long = SystemClock.elapsedRealtime()
    ): NowPlayingPayload = payload.copy(updatedAtRealtimeMs = tvElapsedNowMs)
}

class ReceiverForegroundService : Service(), ReceiverServerCallbacks {

    inner class LocalBinder : Binder() {
        val service: ReceiverForegroundService get() = this@ReceiverForegroundService
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var outputEngine: PcmOutputEngine
    private lateinit var streamServer: ReceiverStreamServer
    private lateinit var mediaSessionHost: TvMediaSessionHost
    private lateinit var coordinator: TvReceiverCoordinator
    private var partialWakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var activeWifiLockMode: Int? = null
    @Volatile private var isSessionActiveForLock: Boolean = false
    @Volatile private var isSessionLanForLock: Boolean = false
    private var connectivityManager: ConnectivityManager? = null
    private lateinit var systemVolumeController: TvSystemVolumeController
    private lateinit var historyStore: TvHistoryStore

    private data class QueuedAudioFrame(
        val packet: AudioFramePacket,
        val generation: Long
    )

    private val streamGeneration = AtomicLong(0L)
    private val decodeQueue = ArrayBlockingQueue<QueuedAudioFrame>(DECODE_QUEUE_CAPACITY)
    @Volatile private var lastDecodeOverflowLogMs: Long = 0L
    private var decodeOverflowCount: Long = 0L
    private val decodeRunning = AtomicBoolean(true)
    private var decodeExecutor: ExecutorService? = null
    private var decodeWorkerFuture: Future<*>? = null
    private var tickerJob: Job? = null
    private var pendingArtworkTimeoutJob: Job? = null

    val uiState: StateFlow<TvReceiverUiState> get() = coordinator.uiState

    private val btStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                if (state == BluetoothAdapter.STATE_ON && hasBluetoothPermission()) {
                    streamServer.restartBluetoothAcceptLoop()
                    refreshLocalDeviceInfo()
                }
            }
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            serviceScope.launch { refreshLocalDeviceInfo() }
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            serviceScope.launch { refreshLocalDeviceInfo() }
        }

        override fun onLost(network: Network) {
            serviceScope.launch { refreshLocalDeviceInfo() }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        systemVolumeController = TvSystemVolumeController(this)
        historyStore = TvHistoryStore(File(filesDir, HISTORY_DIR_NAME))
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val initialAutoAmbient = prefs.getBoolean(KEY_AUTO_AMBIENT_ENABLED, true)
        val initialVolumeMode = prefs.getString(KEY_VOLUME_MODE, null)
            ?.let { runCatching { TvVolumeMode.valueOf(it) }.getOrNull() }
            ?: TvVolumeMode.STREAM_GAIN
        val initialVolumePercent = prefs.getInt(KEY_VOLUME_PERCENT, 100).coerceIn(0, 100)
        val initialVolumeMuted = prefs.getBoolean(KEY_VOLUME_MUTED, false)
        val initialLyricsFontSize = prefs.getString(KEY_LYRICS_FONT_SIZE, null)
            ?.let { runCatching { LyricsFontSize.valueOf(it) }.getOrNull() }
            ?: LyricsFontSize.NORMAL
        val trustPrefs = getSharedPreferences("wavebridge_tv_trust", Context.MODE_PRIVATE)
        val initialTrustedCount = trustPrefs.getStringSet("trusted_tcp_device_ids", emptySet()).orEmpty().size
        val initialMono = prefs.getBoolean(KEY_MONO_ENABLED, false)
        val initialBalance = prefs.getFloat(KEY_STEREO_BALANCE, 0f)
        val initialAutoLeveler = prefs.getBoolean(KEY_AUTO_LEVELER_ENABLED, false)

        coordinator = TvReceiverCoordinator(
            effects = object : TvCoordinatorEffects {
                override fun configureAudio(profile: LatencyProfile, isLanTransport: Boolean, dspConfig: DspConfig) {
                    isSessionLanForLock = isLanTransport
                    outputEngine.configureProfile(profile, isLanTransport, dspConfig)
                    syncWifiLockForProfile(active = isSessionActiveForLock, profile = profile, isLan = isLanTransport)
                }

                override fun configureAudio(
                    profile: LatencyProfile,
                    isLanTransport: Boolean,
                    dspConfig: DspConfig,
                    videoSyncOffsetMs: Int
                ) {
                    isSessionLanForLock = isLanTransport
                    outputEngine.configureProfile(profile, isLanTransport, dspConfig, videoSyncOffsetMs)
                    syncWifiLockForProfile(active = isSessionActiveForLock, profile = profile, isLan = isLanTransport)
                }

                override fun setToslinkKeepAlive(enabled: Boolean) {
                    outputEngine.toslinkKeepAliveEnabled = enabled
                }

                override fun fadeOutForSleepTimer() = outputEngine.fadeOutForSleepTimer()

                override fun restoreFullGain() = outputEngine.restoreFullGain()

                override fun resetAudioBuffer() = outputEngine.resetBufferForStreamEnd()

                override fun sendProfileUpdate(update: ProfileUpdatePayload) = streamServer.sendProfileUpdate(update)

                override fun pushImmediateHeartbeat() = streamServer.pushImmediateHeartbeat()

                override fun forgetAllTrustedPhones() = streamServer.forgetAllTrustedPhones()

                override fun sendRemoteCommand(cmd: RemoteCommandPayload) = streamServer.sendRemoteCommand(cmd)

                override fun respondToTakeover(accept: Boolean) = streamServer.respondToTakeover(accept)

                override fun disconnectActiveSession() = streamServer.sendByeAndDisconnectActive()

                override fun isAudioRecentlyAudible(nowElapsedMs: Long): Boolean =
                    outputEngine.isRecentlyAudible(nowElapsedMs)

                override fun onSessionMediaStateChanged(
                    connected: Boolean,
                    nowPlaying: NowPlayingPayload?,
                    artworkBytes: ByteArray?,
                    deferPendingArtwork: Boolean
                ) {
                    onSessionMediaStateChanged(
                        connected = connected,
                        nowPlaying = nowPlaying,
                        artworkBytes = artworkBytes,
                        deferPendingArtwork = deferPendingArtwork,
                        sourcePlatform = SourcePlatform.ANDROID
                    )
                }

                override fun onSessionMediaStateChanged(
                    connected: Boolean,
                    nowPlaying: NowPlayingPayload?,
                    artworkBytes: ByteArray?,
                    deferPendingArtwork: Boolean,
                    sourcePlatform: String
                ) {
                    isSessionActiveForLock = connected
                    if (connected) {
                        acquirePartialWakeLock()
                        syncWifiLockForProfile(
                            active = true,
                            profile = coordinator.uiState.value.latencyProfile,
                            isLan = isSessionLanForLock
                        )
                        mediaSessionHost.requestFocusIfNeeded()
                    } else {
                        isSessionLanForLock = false
                        releasePartialWakeLock()
                        mediaSessionHost.abandonFocus()
                    }
                    mediaSessionHost.updateMetadata(
                        nowPlaying = nowPlaying,
                        artworkBytes = artworkBytes,
                        active = connected,
                        deferPendingArtwork = deferPendingArtwork,
                        sourcePlatform = sourcePlatform
                    )
                }

                override fun onNotificationUpdateNeeded(state: TvReceiverUiState) {
                    refreshNotification(state)
                }

                override fun setStreamOutputGain(gain: Float) {
                    outputEngine.setOutputGain(gain)
                }

                override fun readSystemVolumeState(): SystemVolumeState =
                    systemVolumeController.readState()

                override fun applySystemVolume(percent: Int, muted: Boolean): SystemVolumeState =
                    systemVolumeController.applyVolume(percent, muted)

                override fun sendVolumeControl(payload: VolumeControlPayload) {
                    streamServer.sendVolumeControl(payload)
                }

                override fun schedulePendingArtworkTimeout(expectedHash: String, delayMs: Long) {
                    pendingArtworkTimeoutJob?.cancel()
                    pendingArtworkTimeoutJob = serviceScope.launch {
                        delay(delayMs)
                        coordinator.onPendingArtworkTimeout(expectedHash)
                    }
                }

                override fun cancelPendingArtworkTimeout() {
                    pendingArtworkTimeoutJob?.cancel()
                    pendingArtworkTimeoutJob = null
                }

                override fun saveReceiverSettings(
                    autoAmbientEnabled: Boolean,
                    volumeMode: TvVolumeMode,
                    volumePercent: Int,
                    muted: Boolean
                ) {
                    saveReceiverSettings(autoAmbientEnabled, volumeMode, volumePercent, muted, LyricsFontSize.NORMAL)
                }

                override fun saveReceiverSettings(
                    autoAmbientEnabled: Boolean,
                    volumeMode: TvVolumeMode,
                    volumePercent: Int,
                    muted: Boolean,
                    lyricsFontSize: LyricsFontSize
                ) {
                    prefs.edit {
                        putBoolean(KEY_AUTO_AMBIENT_ENABLED, autoAmbientEnabled)
                        putString(KEY_VOLUME_MODE, volumeMode.name)
                        putInt(KEY_VOLUME_PERCENT, volumePercent.coerceIn(0, 100))
                        putBoolean(KEY_VOLUME_MUTED, muted)
                        putString(KEY_LYRICS_FONT_SIZE, lyricsFontSize.name)
                    }
                }

                override fun saveReceiverDspExtras(
                    monoEnabled: Boolean,
                    balance: Float,
                    autoLevelerEnabled: Boolean
                ) {
                    prefs.edit {
                        putBoolean(KEY_MONO_ENABLED, monoEnabled)
                        putFloat(KEY_STEREO_BALANCE, balance)
                        putBoolean(KEY_AUTO_LEVELER_ENABLED, autoLevelerEnabled)
                    }
                }

                override fun persistHistory(entries: List<HistoryEntry>) {
                    serviceScope.launch { historyStore.persistHistory(entries) }
                }

                override fun saveHistoryThumbnail(artworkHash: String, artworkBytes: ByteArray) {
                    serviceScope.launch { historyStore.saveThumbnail(artworkHash, artworkBytes) }
                }

                override fun clearHistoryStorage() {
                    serviceScope.launch { historyStore.clearAll() }
                }
            },
            clockElapsedMs = { SystemClock.elapsedRealtime() },
            clockWallMs = { System.currentTimeMillis() },
            initialAutoAmbientEnabled = initialAutoAmbient,
            initialVolumeMode = initialVolumeMode,
            initialVolumePercent = initialVolumePercent,
            initialVolumeMuted = initialVolumeMuted,
            initialLyricsFontSize = initialLyricsFontSize,
            initialTrustedPhoneCount = initialTrustedCount,
            initialMonoEnabled = initialMono,
            initialBalance = initialBalance,
            initialAutoLevelerEnabled = initialAutoLeveler,
            deferHistoryPersistUntilRestored = true
        )

        outputEngine = PcmOutputEngine(
            opusDecoder = OpusDecoderEngine(context = this)
        ) { stats, bars, decoderStatus ->
            coordinator.onTelemetry(stats, bars, decoderStatus, outputEngine.currentSinkLatencyMs())
        }

        mediaSessionHost = TvMediaSessionHost(
            context = this,
            onRemoteCommand = { cmd -> sendRemoteCommand(cmd) },
            onAudioFocusLost = { sendRemoteCommand(RemoteCommandPayload(RemoteAction.PAUSE)) }
        )

        streamServer = ReceiverStreamServer(this, serviceScope, this)

        outputEngine.start()
        coordinator.applyInitialVolumeGain()
        coordinator.updateDecoderStatus(outputEngine.probeOpusDecoder())
        mediaSessionHost.start()

        serviceScope.launch {
            val restored = historyStore.loadHistory()
            coordinator.restoreHistory(restored)
        }

        decodeRunning.set(true)
        decodeExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "WaveBridgeDecode").apply { priority = Thread.MAX_PRIORITY }
        }
        decodeWorkerFuture = decodeExecutor?.submit {
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
            while (decodeRunning.get() && !Thread.currentThread().isInterrupted) {
                val queued = try {
                    decodeQueue.take()
                } catch (_: InterruptedException) {
                    break
                }
                if (queued.generation != streamGeneration.get()) {
                    continue
                }
                val pkt = queued.packet
                outputEngine.onIncomingAudioFrame(
                    pkt.seq,
                    pkt.captureTimestampUs,
                    pkt.durationMs,
                    pkt.flags,
                    pkt.payload
                )
            }
        }

        val hasBt = hasBluetoothPermission()
        promoteForeground(hasBt)
        streamServer.start(hasBt)
        refreshLocalDeviceInfo()

        ContextCompat.registerReceiver(
            this,
            btStateReceiver,
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED
        )
        connectivityManager = getSystemService(ConnectivityManager::class.java)?.also { cm ->
            runCatching { cm.registerDefaultNetworkCallback(networkCallback) }
        }
        startTicker()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        promoteForeground(hasBluetoothPermission())
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    fun notifyPermissionsUpdated() {
        val hasBt = hasBluetoothPermission()
        promoteForeground(hasBt)
        if (hasBt) {
            streamServer.restartBluetoothAcceptLoop()
        }
        refreshLocalDeviceInfo()
    }

    fun refreshLocalDeviceInfo() {
        val hasBt = hasBluetoothPermission()
        coordinator.updateLocalDeviceInfo(
            hasBtPermission = hasBt,
            btAdapterName = streamServer.readAdapterName(hasBt),
            lanIpAddress = LanAddressResolver.resolveCurrentLanIpv4(),
            pairedPhones = streamServer.readBondedPhoneNames(hasBt),
            hasBtAdvertisePermission = hasBluetoothAdvertisePermission(),
            hasPostNotificationsPermission = hasPostNotificationsPermission(),
            canInstallUpdatesPermission = canInstallUpdatesPermission()
        )
    }

    private fun hasBluetoothPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun hasBluetoothAdvertisePermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun hasPostNotificationsPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun canInstallUpdatesPermission(): Boolean =
        runCatching { packageManager.canRequestPackageInstalls() }.getOrDefault(true)

    private fun promoteForeground(hasBtPermission: Boolean) {
        val notif = buildNotification(uiState.value)
        val fgsType = ReceiverFgsTypeResolver.resolveTypes(hasBtPermission, Build.VERSION.SDK_INT)
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notif, fgsType)
    }

    private fun createNotificationChannel() {
        val mgr = getSystemService(NotificationManager::class.java)
        mgr.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.tv_notif_channel_name), NotificationManager.IMPORTANCE_LOW)
        )
    }

    internal fun buildNotification(state: TvReceiverUiState): Notification {
        val sourceUi = TvSourceDeviceUi.resolve(state.connectedSourcePlatform)
        val title = if (state.isConnected) {
            val fallbackName = getString(sourceUi.fallbackDeviceNameRes)
            getString(
                R.string.tv_notif_connected,
                state.connectedDeviceName?.takeIf { it.isNotBlank() } ?: fallbackName
            )
        } else {
            getString(R.string.tv_notif_ready)
        }
        val text = state.nowPlaying?.let { np ->
            val effectiveTitle = np.title.takeIf { it.isNotBlank() }
                ?: getString(sourceUi.streamTitleFallbackRes)
            val effectiveArtist = np.artist.takeIf { it.isNotBlank() }
            if (effectiveArtist != null) "$effectiveTitle — $effectiveArtist" else effectiveTitle
        } ?: "BT: ${state.btAdapterName} • ${getString(R.string.tv_transport_wifi_lan)}: ${state.lanIpAddress ?: getString(R.string.tv_notif_unavailable)}"

        val builder = Notification.Builder(this, CHANNEL_ID)
        return builder
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_wavebridge_notif)
            .setOngoing(true)
            .build()
    }

    private fun startTicker() {
        tickerJob = serviceScope.launch {
            while (isActive) {
                delay(1_000L)
                coordinator.tickOneSecond()
            }
        }
    }

    // --- UI Actions ---

    fun notifyUserInput() = coordinator.notifyUserInput()
    fun enableAmbientClockNow() = coordinator.enableAmbientClockNow()
    fun sendRemoteCommand(cmd: RemoteCommandPayload, fromUserInput: Boolean = true) =
        coordinator.sendRemoteCommand(cmd, fromUserInput)
    fun selectEqPreset(preset: EqPreset) = coordinator.selectEqPreset(preset)
    fun selectCustomEq() = coordinator.selectCustomEq()
    fun setLyricsFontSize(size: LyricsFontSize) = coordinator.setLyricsFontSize(size)
    fun forgetTrustedPhones() = coordinator.forgetTrustedPhones()
    fun setNightDrcEnabled(enabled: Boolean) = coordinator.setNightDrcEnabled(enabled)
    fun setLoudnessEnabled(enabled: Boolean) = coordinator.setLoudnessEnabled(enabled)
    fun setMonoEnabled(enabled: Boolean) = coordinator.setMonoEnabled(enabled)
    fun stepBalance(delta: Float, resetToCenter: Boolean = false) = coordinator.stepBalance(delta, resetToCenter)
    fun setAutoLevelerEnabled(enabled: Boolean) = coordinator.setAutoLevelerEnabled(enabled)
    fun setLatencyProfile(profile: LatencyProfile) = coordinator.setLatencyProfile(profile)
    fun selectBitrateKbps(bitrateKbps: Int) = coordinator.selectBitrateKbps(bitrateKbps)
    fun setAutoAmbientEnabled(enabled: Boolean) = coordinator.setAutoAmbientEnabled(enabled)
    fun setVolumeMode(mode: TvVolumeMode) = coordinator.setVolumeMode(mode)
    fun setVolumePercent(percent: Int) = coordinator.setVolumePercent(percent)
    fun setVolumeMuted(muted: Boolean) = coordinator.setVolumeMuted(muted)
    fun adjustVolumeBy(deltaPercent: Int) = coordinator.adjustVolumeBy(deltaPercent)
    fun togglePureOledBackground() = coordinator.togglePureOledBackground()
    fun toggleToslinkKeepAlive() = coordinator.toggleToslinkKeepAlive()
    fun setSleepTimerMinutes(minutes: Int?) = coordinator.setSleepTimerMinutes(minutes)
    fun respondToTakeover(accept: Boolean) = coordinator.respondToTakeover(accept)
    fun returnAudioToPhone() = coordinator.returnAudioToPhone()
    fun adjustLyricsOffsetMs(deltaMs: Long) = coordinator.adjustLyricsOffsetMs(deltaMs)
    fun resetLyricsOffsetMs() = coordinator.resetLyricsOffsetMs()
    fun clearHistory() = coordinator.clearHistory()
    suspend fun loadHistoryThumbnail(artworkHash: String): ImageBitmap? =
        if (::historyStore.isInitialized) historyStore.loadThumbnailBitmap(artworkHash) else null

    // --- ReceiverServerCallbacks ---

    override fun onSessionActiveChanged(
        activeDeviceName: String?,
        isLan: Boolean,
        latencyProfile: LatencyProfile,
        bitrateKbps: Int,
        codecLabel: String
    ) {
        onSessionActiveChanged(
            activeDeviceName = activeDeviceName,
            isLan = isLan,
            latencyProfile = latencyProfile,
            bitrateKbps = bitrateKbps,
            codecLabel = codecLabel,
            sourcePlatform = SourcePlatform.ANDROID
        )
    }

    override fun onSessionActiveChanged(
        activeDeviceName: String?,
        isLan: Boolean,
        latencyProfile: LatencyProfile,
        bitrateKbps: Int,
        codecLabel: String,
        sourcePlatform: String
    ) {
        serviceScope.launch {
            coordinator.onSessionActiveChanged(
                activeDeviceName = activeDeviceName,
                isLan = isLan,
                latencyProfile = latencyProfile,
                bitrateKbps = bitrateKbps,
                codecLabel = codecLabel,
                sourcePlatform = sourcePlatform
            )
        }
    }

    override fun onStreamResetNeeded() {
        streamGeneration.incrementAndGet()
        decodeQueue.clear()
        coordinator.onStreamResetNeeded()
    }

    override fun onAudioPacketReceived(packet: AudioFramePacket, isLan: Boolean) {
        val queued = QueuedAudioFrame(packet, streamGeneration.get())
        if (!decodeQueue.offer(queued)) {
            decodeOverflowCount++
            decodeQueue.poll()
            decodeQueue.offer(queued)
            val now = SystemClock.elapsedRealtime()
            if (now - lastDecodeOverflowLogMs >= LAG_WARN_THROTTLE_MS) {
                lastDecodeOverflowLogMs = now
                runCatching {
                    Log.w(TAG, "decodeQueue overflow (dropped oldest), total=$decodeOverflowCount, isLan=$isLan")
                }
            }
        }
    }

    override fun onNowPlayingReceived(payload: NowPlayingPayload, cachedArt: ByteArray?) {
        serviceScope.launch { coordinator.onNowPlayingReceived(payload, cachedArt) }
    }

    override fun onArtworkReceived(hash: String, bytes: ByteArray) {
        serviceScope.launch { coordinator.onArtworkReceived(hash, bytes) }
    }

    override fun onProfileUpdateReceived(update: ProfileUpdatePayload) {
        serviceScope.launch { coordinator.onProfileUpdateReceived(update) }
    }

    override fun onLyricsReceived(payload: LyricsPayload) {
        serviceScope.launch { coordinator.onLyricsReceived(payload) }
    }

    override fun onVolumeControlReceived(payload: VolumeControlPayload) {
        serviceScope.launch { coordinator.onVolumeControlReceived(payload) }
    }

    override fun onHeartbeatUpdated(rttMs: Long, transportLabel: String) {
        serviceScope.launch { coordinator.onHeartbeatUpdated(rttMs, transportLabel) }
    }

    override fun onRemoteHeartbeatCommands(ping: HeartbeatPayload) {
        // Apply synchronously before ReceiverStreamServer builds the immediate HEARTBEAT_PONG.
        coordinator.onRemoteHeartbeatCommands(ping)
    }

    override fun onTrustedPhonesChanged(count: Int) {
        serviceScope.launch { coordinator.onTrustedPhonesChanged(count) }
    }

    override fun onTakeoverPrompt(pendingDeviceName: String?, remainingSec: Int) {
        serviceScope.launch { coordinator.onTakeoverPrompt(pendingDeviceName, remainingSec) }
    }

    override fun onDeviceTrustPrompt(pendingDeviceName: String?, remainingSec: Int) {
        serviceScope.launch { coordinator.onDeviceTrustPrompt(pendingDeviceName, remainingSec) }
    }

    override fun provideCurrentHeartbeatStats(): HeartbeatPayload =
        coordinator.buildHeartbeatStats(outputEngine.jitterBuffer.stats(), outputEngine.currentSinkLatencyMs())

    private fun refreshNotification(state: TvReceiverUiState) {
        val mgr = getSystemService(NotificationManager::class.java)
        mgr.notify(NOTIFICATION_ID, buildNotification(state))
    }

    private fun acquirePartialWakeLock() {
        if (partialWakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            partialWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WaveBridgeTV::AudioLock")
        }
        if (partialWakeLock?.isHeld == false) {
            partialWakeLock?.acquire(4 * 60 * 60 * 1000L)
        }
    }

    private fun syncWifiLockForProfile(
        active: Boolean,
        profile: LatencyProfile,
        isLan: Boolean = isSessionLanForLock
    ) {
        if (active && isLan) {
            val desiredMode = wifiLockModeForProfile(profile, Build.VERSION.SDK_INT)
            if (wifiLock != null && activeWifiLockMode != desiredMode) {
                runCatching {
                    if (wifiLock?.isHeld == true) {
                        wifiLock?.release()
                    }
                }
                wifiLock = null
                activeWifiLockMode = null
            }
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                wifiLock = wm?.createWifiLock(desiredMode, "WaveBridgeTV::WifiLock")?.apply {
                    setReferenceCounted(false)
                }
                if (wifiLock != null) {
                    activeWifiLockMode = desiredMode
                }
            }
            if (wifiLock?.isHeld == false) {
                runCatching { wifiLock?.acquire() }
            }
        } else {
            runCatching {
                if (wifiLock?.isHeld == true) {
                    wifiLock?.release()
                }
            }
        }
    }

    private fun releasePartialWakeLock() {
        isSessionActiveForLock = false
        isSessionLanForLock = false
        runCatching {
            if (partialWakeLock?.isHeld == true) {
                partialWakeLock?.release()
            }
        }
        syncWifiLockForProfile(active = false, profile = LatencyProfile.MUSIC, isLan = false)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        createNotificationChannel()
        refreshNotification(coordinator.uiState.value)
    }

    override fun onDestroy() {
        super.onDestroy()
        tickerJob?.cancel()
        pendingArtworkTimeoutJob?.cancel()
        decodeRunning.set(false)
        decodeWorkerFuture?.cancel(true)
        decodeExecutor?.shutdownNow()
        decodeQueue.clear()
        runCatching { connectivityManager?.unregisterNetworkCallback(networkCallback) }
        runCatching { unregisterReceiver(btStateReceiver) }
        streamServer.stop()
        outputEngine.stop()
        mediaSessionHost.release()
        releasePartialWakeLock()
        serviceScope.cancel()
    }

    companion object {
        const val DECODE_QUEUE_CAPACITY: Int = 128
        private const val LAG_WARN_THROTTLE_MS: Long = 2_500L
        private const val TAG = "WaveBridgeAudio"
        private const val CHANNEL_ID = "wavebridge_tv_channel"
        private const val NOTIFICATION_ID = 1001
        private const val PREFS_NAME = "wavebridge_tv_prefs"
        private const val KEY_AUTO_AMBIENT_ENABLED = "auto_ambient_enabled"
        private const val KEY_VOLUME_MODE = "tv_volume_mode"
        private const val KEY_VOLUME_PERCENT = "tv_volume_percent"
        private const val KEY_VOLUME_MUTED = "tv_volume_muted"
        private const val KEY_LYRICS_FONT_SIZE = "lyrics_font_size"
        private const val KEY_MONO_ENABLED = "mono_enabled"
        private const val KEY_STEREO_BALANCE = "stereo_balance"
        private const val KEY_AUTO_LEVELER_ENABLED = "auto_leveler"
        private const val HISTORY_DIR_NAME = "history"

        @Suppress("DEPRECATION")
        fun wifiLockModeForApi(sdkInt: Int): Int =
            if (sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }

        @Suppress("DEPRECATION")
        fun wifiLockModeForProfile(profile: LatencyProfile, sdkInt: Int): Int =
            when (profile) {
                LatencyProfile.MUSIC -> WifiManager.WIFI_MODE_FULL_HIGH_PERF
                LatencyProfile.VIDEO -> wifiLockModeForApi(sdkInt)
            }
    }
}
