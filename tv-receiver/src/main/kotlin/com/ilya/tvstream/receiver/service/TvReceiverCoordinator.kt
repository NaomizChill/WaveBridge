package com.ilya.tvstream.receiver.service

import android.content.pm.ServiceInfo
import android.os.Build
import com.ilya.tvstream.receiver.audio.SystemVolumeState
import com.ilya.tvstream.shared.audio.DspConfig
import com.ilya.tvstream.shared.audio.JitterBufferStats
import com.ilya.tvstream.shared.audio.VolumeGainMath
import com.ilya.tvstream.shared.lyrics.LrcParser
import com.ilya.tvstream.shared.protocol.AudioCodecMode
import com.ilya.tvstream.shared.protocol.AudioQualityPolicy
import com.ilya.tvstream.shared.protocol.CustomEqSpec
import com.ilya.tvstream.shared.protocol.EqPreset
import com.ilya.tvstream.shared.protocol.HeartbeatPayload
import com.ilya.tvstream.shared.protocol.LatencyProfile
import com.ilya.tvstream.shared.protocol.LyricsPayload
import com.ilya.tvstream.shared.protocol.MediaKind
import com.ilya.tvstream.shared.protocol.NowPlayingPayload
import com.ilya.tvstream.shared.protocol.ProfileOrigin
import com.ilya.tvstream.shared.protocol.ProfileUpdatePayload
import com.ilya.tvstream.shared.protocol.RemoteAction
import com.ilya.tvstream.shared.protocol.RemoteCommandPayload
import com.ilya.tvstream.shared.protocol.SourcePlatform
import com.ilya.tvstream.shared.protocol.StereoBalancePolicy
import com.ilya.tvstream.shared.protocol.TvVolumeMode
import com.ilya.tvstream.shared.protocol.VideoSyncPolicy
import com.ilya.tvstream.shared.protocol.VolumeControlPayload
import com.ilya.tvstream.shared.session.ProfileSyncTracker
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet

object ReceiverFgsTypeResolver {
    fun resolveTypes(hasBtPermission: Boolean, sdkInt: Int): Int {
        if (sdkInt < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return 0
        return if (hasBtPermission) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        }
    }
}

interface TvCoordinatorEffects {
    fun configureAudio(profile: LatencyProfile, isLanTransport: Boolean, dspConfig: DspConfig)
    fun configureAudio(
        profile: LatencyProfile,
        isLanTransport: Boolean,
        dspConfig: DspConfig,
        videoSyncOffsetMs: Int
    ) {
        configureAudio(profile, isLanTransport, dspConfig)
    }
    fun setToslinkKeepAlive(enabled: Boolean)
    fun fadeOutForSleepTimer()
    fun restoreFullGain()
    fun resetAudioBuffer()
    fun sendProfileUpdate(update: ProfileUpdatePayload)
    fun pushImmediateHeartbeat() {}
    fun forgetAllTrustedPhones() {}
    fun sendRemoteCommand(cmd: RemoteCommandPayload)
    fun respondToTakeover(accept: Boolean)
    fun disconnectActiveSession() {}
    fun isAudioRecentlyAudible(nowElapsedMs: Long): Boolean
    fun onSessionMediaStateChanged(
        connected: Boolean,
        nowPlaying: NowPlayingPayload?,
        artworkBytes: ByteArray?,
        deferPendingArtwork: Boolean = false
    )
    fun onSessionMediaStateChanged(
        connected: Boolean,
        nowPlaying: NowPlayingPayload?,
        artworkBytes: ByteArray?,
        deferPendingArtwork: Boolean,
        sourcePlatform: String
    ) {
        onSessionMediaStateChanged(connected, nowPlaying, artworkBytes, deferPendingArtwork)
    }
    fun onNotificationUpdateNeeded(state: TvReceiverUiState)
    fun setStreamOutputGain(gain: Float)
    fun readSystemVolumeState(): com.ilya.tvstream.receiver.audio.SystemVolumeState
    fun applySystemVolume(percent: Int, muted: Boolean): com.ilya.tvstream.receiver.audio.SystemVolumeState
    fun sendVolumeControl(payload: com.ilya.tvstream.shared.protocol.VolumeControlPayload)
    fun schedulePendingArtworkTimeout(expectedHash: String, delayMs: Long) {}
    fun cancelPendingArtworkTimeout() {}
    fun saveReceiverSettings(
        autoAmbientEnabled: Boolean,
        volumeMode: com.ilya.tvstream.shared.protocol.TvVolumeMode,
        volumePercent: Int,
        muted: Boolean
    )
    fun saveReceiverSettings(
        autoAmbientEnabled: Boolean,
        volumeMode: com.ilya.tvstream.shared.protocol.TvVolumeMode,
        volumePercent: Int,
        muted: Boolean,
        lyricsFontSize: LyricsFontSize
    ) {
        saveReceiverSettings(autoAmbientEnabled, volumeMode, volumePercent, muted)
    }
    fun saveReceiverDspExtras(
        monoEnabled: Boolean,
        balance: Float,
        autoLevelerEnabled: Boolean
    ) {}
    fun persistHistory(entries: List<HistoryEntry>) {}
    fun saveHistoryThumbnail(artworkHash: String, artworkBytes: ByteArray) {}
    fun clearHistoryStorage() {}
}

/**
 * State coordinator for the WaveBridge TV receiver.
 * Handles sleep-timer gain recovery, 50-track history deduplication, artwork hash clearing,
 * power/ambient evaluation with audible audio fallback, spectrum UI throttling, and bidirectional profile sync.
 */
class TvReceiverCoordinator(
    private val effects: TvCoordinatorEffects,
    private val clockElapsedMs: () -> Long,
    private val clockWallMs: () -> Long,
    private val profileTracker: ProfileSyncTracker = ProfileSyncTracker(clockWallMs),
    initialAutoAmbientEnabled: Boolean = true,
    initialVolumeMode: TvVolumeMode = TvVolumeMode.STREAM_GAIN,
    initialVolumePercent: Int = 100,
    initialVolumeMuted: Boolean = false,
    initialLyricsFontSize: LyricsFontSize = LyricsFontSize.NORMAL,
    initialTrustedPhoneCount: Int = 0,
    initialMonoEnabled: Boolean = false,
    initialBalance: Float = 0f,
    initialAutoLevelerEnabled: Boolean = false,
    deferHistoryPersistUntilRestored: Boolean = false
) {
    private val _uiState = MutableStateFlow(
        TvReceiverUiState(
            autoAmbientEnabled = initialAutoAmbientEnabled,
            volumeMode = initialVolumeMode,
            volumePercent = initialVolumePercent.coerceIn(0, 100),
            volumeMuted = initialVolumeMuted,
            lyricsFontSize = initialLyricsFontSize,
            trustedPhoneCount = initialTrustedPhoneCount.coerceAtLeast(0),
            monoEnabled = initialMonoEnabled,
            balance = StereoBalancePolicy.clamp(initialBalance),
            autoLevelerEnabled = initialAutoLevelerEnabled
        )
    )
    val uiState: StateFlow<TvReceiverUiState> = _uiState.asStateFlow()

    private val volumeSyncTracker = ProfileSyncTracker(clockWallMs)
    @Volatile private var lastHandledSleepCommandSeq: Long = 0L
    @Volatile private var lastHandledAmbientCommandSeq: Long = 0L

    fun applyInitialVolumeGain() {
        val initState = _uiState.value
        val gain = if (initState.volumeMode == TvVolumeMode.STREAM_GAIN) {
            VolumeGainMath.percentToScalarGain(initState.volumePercent, initState.volumeMuted)
        } else {
            1f
        }
        effects.setStreamOutputGain(gain)
    }

    private val powerStateLock = Any()
    private var lastUserInputElapsedMs: Long = clockElapsedMs()
    private var pausedOrDisconnectedSinceMs: Long = clockElapsedMs()
    private var manualAmbientRequested: Boolean = false
    private var sleepTargetElapsedMs: Long? = null
    private var lastLoggedTrackKey: String? = null
    private var historyClearedByUser: Boolean = false
    private var historyRestoreCompleted: Boolean = !deferHistoryPersistUntilRestored
    private var pendingHistoryPersistAfterRestore: Boolean = false
    private val seekLock = Any()
    private var pendingLocalSeekTargetMs: Long = -1L
    private var pendingLocalSeekTrackKey: String? = null
    private var pendingLocalSeekUntilMs: Long = 0L
    private val artworkLock = Any()
    private var displayedArtworkHash: String? = null
    private var pendingArtworkHash: String? = null
    private var lastSavedThumbHash: String? = null
    private var pendingLyrics: LyricsPayload? = null

    @Volatile
    private var lastSpectrumEmitElapsedMs: Long = 0L

    @Volatile
    private var lastDiagnosticsEmitElapsedMs: Long = 0L

    fun updateLocalDeviceInfo(
        hasBtPermission: Boolean,
        btAdapterName: String,
        lanIpAddress: String?,
        pairedPhones: List<String>,
        hasBtAdvertisePermission: Boolean = true,
        hasPostNotificationsPermission: Boolean = true,
        canInstallUpdatesPermission: Boolean = true
    ) {
        _uiState.update {
            it.copy(
                hasBluetoothConnectPermission = hasBtPermission,
                hasBluetoothAdvertisePermission = hasBtAdvertisePermission,
                hasPostNotificationsPermission = hasPostNotificationsPermission,
                canInstallUpdatesPermission = canInstallUpdatesPermission,
                btAdapterName = btAdapterName,
                lanIpAddress = lanIpAddress,
                pairedPhones = pairedPhones
            )
        }
    }

    fun updateDecoderStatus(status: String) {
        _uiState.update { it.copy(diagnostics = it.diagnostics.copy(opusDecoderStatus = status)) }
    }

    fun onTelemetry(
        stats: JitterBufferStats,
        bars: FloatArray,
        decoderStatus: String,
        audioTrackLatencyMs: Int = 0
    ) {
        val cur = _uiState.value
        if (cur.isAmbientClock) return

        val now = clockElapsedMs()
        val spectrumDue = (now - lastSpectrumEmitElapsedMs) >= SPECTRUM_THROTTLE_MS
        val emitSpectrum = spectrumDue && barsChanged(cur.spectrumBars, bars)

        val curDiag = cur.diagnostics
        val significantDiagChange =
            stats.targetMs != curDiag.targetBufferMs ||
                stats.underruns != curDiag.underruns ||
                stats.lateDrops != curDiag.lateDrops ||
                decoderStatus != curDiag.opusDecoderStatus ||
                audioTrackLatencyMs != curDiag.audioTrackLatencyMs ||
                abs(stats.currentFillMs - curDiag.jitterBufferMs) >= SIGNIFICANT_BUFFER_DELTA_MS
        val diagDue = significantDiagChange || (now - lastDiagnosticsEmitElapsedMs) >= DIAGNOSTICS_THROTTLE_MS
        val emitDiag = diagDue && (
            stats.currentFillMs != curDiag.jitterBufferMs ||
                stats.targetMs != curDiag.targetBufferMs ||
                stats.lateDrops != curDiag.lateDrops ||
                stats.concealedFrames != curDiag.concealedFrames ||
                stats.underruns != curDiag.underruns ||
                stats.driftAdjustments != curDiag.driftAdjustments ||
                audioTrackLatencyMs != curDiag.audioTrackLatencyMs ||
                decoderStatus != curDiag.opusDecoderStatus
            )
        if (!emitSpectrum && !emitDiag) return

        if (emitSpectrum) lastSpectrumEmitElapsedMs = now
        if (emitDiag) lastDiagnosticsEmitElapsedMs = now
        val nextSpectrum = if (emitSpectrum) bars.toList() else null

        _uiState.update { state ->
            if (state.isAmbientClock) return@update state
            val updatedDiag = if (emitDiag) {
                state.diagnostics.copy(
                    jitterBufferMs = stats.currentFillMs,
                    targetBufferMs = stats.targetMs,
                    lateDrops = stats.lateDrops,
                    concealedFrames = stats.concealedFrames,
                    underruns = stats.underruns,
                    driftAdjustments = stats.driftAdjustments,
                    audioTrackLatencyMs = audioTrackLatencyMs,
                    opusDecoderStatus = decoderStatus
                )
            } else {
                state.diagnostics
            }
            state.copy(
                spectrumBars = nextSpectrum ?: state.spectrumBars,
                diagnostics = updatedDiag
            )
        }
    }

    private fun barsChanged(existing: List<Float>, incoming: FloatArray): Boolean {
        if (existing.size != incoming.size) return true
        for (i in incoming.indices) {
            if (abs(existing[i] - incoming[i]) >= SPECTRUM_EPSILON) return true
        }
        return false
    }

    fun tickOneSecond() {
        val now = clockElapsedMs()
        var sleepExpiredNow = false
        synchronized(powerStateLock) {
            val cur = _uiState.value
            val playing = cur.isConnected && (cur.nowPlaying?.isPlaying ?: effects.isAudioRecentlyAudible(now))

            if (playing) {
                pausedOrDisconnectedSinceMs = now
            }

            val sleepRemaining = sleepTargetElapsedMs?.let { target ->
                val rem = ((target - now) / 1000L).toInt().coerceAtLeast(0)
                if (rem == 0) {
                    sleepTargetElapsedMs = null
                    sleepExpiredNow = true
                    _uiState.update { it.copy(sleepTimerMinutes = null, sleepRemainingSec = 0) }
                    0
                } else {
                    rem
                }
            } ?: 0

            val allowAutoAmbient = !(playing && cur.nowPlaying?.mediaKind == MediaKind.VIDEO)
            val power = ReceiverPowerPolicy.evaluate(
                isConnected = cur.isConnected,
                isActivelyPlaying = playing,
                elapsedSinceInputMs = now - lastUserInputElapsedMs,
                elapsedSincePausedOrDisconnectedMs = now - pausedOrDisconnectedSinceMs,
                manualAmbientRequested = manualAmbientRequested,
                allowAutoAmbient = allowAutoAmbient,
                autoAmbientEnabled = cur.autoAmbientEnabled
            )
            if (!power.keepScreenOn) {
                manualAmbientRequested = false
            }
            if (power.isAmbientClock != cur.isAmbientClock ||
                power.keepScreenOn != cur.keepScreenOn ||
                sleepRemaining != cur.sleepRemainingSec
            ) {
                _uiState.update {
                    it.copy(
                        isAmbientClock = power.isAmbientClock,
                        keepScreenOn = power.keepScreenOn,
                        sleepRemainingSec = sleepRemaining
                    )
                }
            }
        }
        if (sleepExpiredNow) {
            effects.fadeOutForSleepTimer()
            sendRemoteCommand(RemoteCommandPayload(RemoteAction.PAUSE), fromUserInput = false)
        }
    }

    fun notifyUserInput() {
        val pushUpdate = synchronized(powerStateLock) {
            lastUserInputElapsedMs = clockElapsedMs()
            if (manualAmbientRequested || _uiState.value.isAmbientClock) {
                manualAmbientRequested = false
                lastSpectrumEmitElapsedMs = 0L
                lastDiagnosticsEmitElapsedMs = 0L
                _uiState.update { it.copy(isAmbientClock = false, keepScreenOn = true) }
                true
            } else {
                false
            }
        }
        if (pushUpdate) {
            effects.pushImmediateHeartbeat()
        }
    }

    fun enableAmbientClockNow() {
        synchronized(powerStateLock) {
            manualAmbientRequested = true
            _uiState.update { it.copy(isAmbientClock = true, keepScreenOn = true) }
        }
        effects.pushImmediateHeartbeat()
    }

    fun restoreHistory(persistedEntries: List<HistoryEntry>) {
        val snapshotToPersist = synchronized(artworkLock) {
            if (historyClearedByUser) {
                historyRestoreCompleted = true
                pendingHistoryPersistAfterRestore = false
                return@synchronized null
            }
            val normalized = persistedEntries.take(MAX_HISTORY_ENTRIES)
            val updated = if (normalized.isNotEmpty()) {
                _uiState.updateAndGet { cur ->
                    if (cur.history.isEmpty()) {
                        cur.copy(history = normalized)
                    } else {
                        val seen = cur.history.mapTo(HashSet(cur.history.size)) {
                            "${it.recordedAtMs}|${it.title}|${it.artist}"
                        }
                        val mergedTail = normalized.filter {
                            "${it.recordedAtMs}|${it.title}|${it.artist}" !in seen
                        }
                        cur.copy(history = (cur.history + mergedTail).take(MAX_HISTORY_ENTRIES))
                    }
                }
            } else {
                _uiState.value
            }
            historyRestoreCompleted = true
            val shouldPersist = pendingHistoryPersistAfterRestore
            pendingHistoryPersistAfterRestore = false
            if (shouldPersist) updated.history else null
        }
        if (snapshotToPersist != null) {
            effects.persistHistory(snapshotToPersist)
        }
    }

    fun clearHistory() {
        notifyUserInput()
        synchronized(artworkLock) {
            historyClearedByUser = true
            historyRestoreCompleted = true
            pendingHistoryPersistAfterRestore = false
            lastLoggedTrackKey = null
            lastSavedThumbHash = null
            _uiState.update { it.copy(history = emptyList()) }
        }
        effects.clearHistoryStorage()
    }

    fun sendRemoteCommand(cmd: RemoteCommandPayload, fromUserInput: Boolean = true) {
        if (fromUserInput) notifyUserInput()
        if (cmd.action == RemoteAction.PLAY || cmd.action == RemoteAction.TOGGLE) {
            effects.restoreFullGain()
        }
        val requestedSeekMs = cmd.seekPositionMs
        val effectiveCmd = if (cmd.action == RemoteAction.SEEK_TO && requestedSeekMs != null) {
            val now = clockElapsedMs()
            var appliedSeek = false
            val updatedState = _uiState.updateAndGet { state ->
                appliedSeek = false
                val np = state.nowPlaying ?: return@updateAndGet state
                if (np.durationMs <= 0L) return@updateAndGet state
                val clamped = requestedSeekMs.coerceIn(0L, np.durationMs)
                appliedSeek = true
                state.copy(
                    nowPlaying = np.copy(
                        positionMs = clamped,
                        updatedAtRealtimeMs = now
                    )
                )
            }
            val effectivePos = if (appliedSeek) {
                val activeNp = updatedState.nowPlaying
                val pos = activeNp?.positionMs ?: requestedSeekMs.coerceAtLeast(0L)
                synchronized(seekLock) {
                    pendingLocalSeekTargetMs = pos
                    pendingLocalSeekTrackKey = activeNp?.let(LrcParser::trackIdentityKey)
                    pendingLocalSeekUntilMs = now + LOCAL_SEEK_HOLD_MS
                }
                activeNp?.also { np ->
                    val deferArt = synchronized(artworkLock) {
                        pendingArtworkHash != null && np.artworkHash == pendingArtworkHash
                    }
                    effects.onSessionMediaStateChanged(
                        connected = updatedState.isConnected,
                        nowPlaying = np,
                        artworkBytes = if (deferArt) null else updatedState.artworkBytes,
                        deferPendingArtwork = deferArt,
                        sourcePlatform = updatedState.connectedSourcePlatform
                    )
                }
                pos
            } else {
                requestedSeekMs.coerceAtLeast(0L)
            }
            cmd.copy(seekPositionMs = effectivePos)
        } else {
            if (cmd.action == RemoteAction.NEXT || cmd.action == RemoteAction.PREVIOUS) {
                clearPendingLocalSeek()
            }
            cmd
        }
        effects.sendRemoteCommand(effectiveCmd)
    }

    fun selectEqPreset(preset: EqPreset) {
        notifyUserInput()
        val nightDrc = if (preset == EqPreset.NIGHT_EQ) true else _uiState.value.nightModeDrcEnabled
        applyLocalAndSyncProfile {
            it.copy(
                eqPreset = preset,
                customEqEnabled = false,
                nightModeDrcEnabled = nightDrc
            )
        }
    }

    fun selectCustomEq() {
        notifyUserInput()
        applyLocalAndSyncProfile {
            it.copy(customEqEnabled = true)
        }
    }

    fun setLyricsFontSize(size: LyricsFontSize) {
        notifyUserInput()
        val updated = _uiState.updateAndGet { it.copy(lyricsFontSize = size) }
        persistSettings(updated)
    }

    fun forgetTrustedPhones() {
        notifyUserInput()
        effects.forgetAllTrustedPhones()
        _uiState.update { it.copy(trustedPhoneCount = 0) }
    }

    fun onTrustedPhonesChanged(count: Int) {
        _uiState.update { it.copy(trustedPhoneCount = count.coerceAtLeast(0)) }
    }

    fun setNightDrcEnabled(enabled: Boolean) {
        notifyUserInput()
        applyLocalAndSyncProfile { it.copy(nightModeDrcEnabled = enabled) }
    }

    fun setLoudnessEnabled(enabled: Boolean) {
        notifyUserInput()
        applyLocalAndSyncProfile { it.copy(loudnessEnabled = enabled) }
    }

    fun setMonoEnabled(enabled: Boolean) {
        notifyUserInput()
        applyLocalAndSyncProfile { it.copy(monoEnabled = enabled) }
        persistSettings(_uiState.value)
    }

    fun stepBalance(delta: Float, resetToCenter: Boolean = false) {
        notifyUserInput()
        applyLocalAndSyncProfile { cur ->
            val nextBal = if (resetToCenter) 0f else StereoBalancePolicy.step(cur.balance, delta)
            cur.copy(balance = nextBal)
        }
        persistSettings(_uiState.value)
    }

    fun setAutoLevelerEnabled(enabled: Boolean) {
        notifyUserInput()
        applyLocalAndSyncProfile { it.copy(autoLevelerEnabled = enabled) }
        persistSettings(_uiState.value)
    }

    fun setLatencyProfile(profile: LatencyProfile) {
        notifyUserInput()
        applyLocalAndSyncProfile { it.copy(latencyProfile = profile) }
    }

    fun selectBitrateKbps(bitrateKbps: Int) {
        notifyUserInput()
        val clamped = AudioQualityPolicy.normalizeBitrateSelection(bitrateKbps)
        applyLocalAndSyncProfile { cur ->
            cur.copy(
                bitrateKbps = clamped,
                diagnostics = cur.diagnostics.copy(bitrateKbps = clamped)
            )
        }
    }

    fun setAutoAmbientEnabled(enabled: Boolean) {
        val updated = synchronized(powerStateLock) {
            lastUserInputElapsedMs = clockElapsedMs()
            _uiState.updateAndGet { cur ->
                val nextAmbient = if (enabled) cur.isAmbientClock else manualAmbientRequested && cur.isAmbientClock
                cur.copy(
                    autoAmbientEnabled = enabled,
                    isAmbientClock = nextAmbient,
                    keepScreenOn = true
                )
            }
        }
        persistSettings(updated)
    }

    fun setVolumeMode(mode: TvVolumeMode) {
        notifyUserInput()
        val prev = _uiState.value
        val sys = effects.readSystemVolumeState()
        val targetPercent = if (mode == TvVolumeMode.SYSTEM && !sys.isFixed) sys.effectivePercent else prev.volumePercent
        val targetMuted = if (mode == TvVolumeMode.SYSTEM && !sys.isFixed) sys.muted else prev.volumeMuted
        applyVolumeChange(
            mode = mode,
            percent = targetPercent,
            muted = targetMuted,
            applyToSystemAudio = false,
            persist = true,
            broadcastToSender = true
        )
    }

    fun setVolumePercent(percent: Int) {
        notifyUserInput()
        val clamped = percent.coerceIn(0, 100)
        val cur = _uiState.value
        val nextMuted = if (clamped > 0) false else cur.volumeMuted
        applyVolumeChange(
            mode = cur.volumeMode,
            percent = clamped,
            muted = nextMuted,
            applyToSystemAudio = true,
            persist = true,
            broadcastToSender = true
        )
    }

    fun setVolumeMuted(muted: Boolean) {
        notifyUserInput()
        val cur = _uiState.value
        applyVolumeChange(
            mode = cur.volumeMode,
            percent = cur.volumePercent,
            muted = muted,
            applyToSystemAudio = true,
            persist = true,
            broadcastToSender = true
        )
    }

    fun adjustVolumeBy(deltaPercent: Int) {
        val cur = _uiState.value
        setVolumePercent((cur.volumePercent + deltaPercent).coerceIn(0, 100))
    }

    fun togglePureOledBackground() {
        notifyUserInput()
        _uiState.update { it.copy(pureOledBackground = !it.pureOledBackground) }
    }

    fun toggleToslinkKeepAlive() {
        notifyUserInput()
        val next = !_uiState.value.toslinkKeepAliveEnabled
        effects.setToslinkKeepAlive(next)
        _uiState.update { it.copy(toslinkKeepAliveEnabled = next) }
    }

    fun setSleepTimerMinutes(minutes: Int?) {
        notifyUserInput()
        effects.restoreFullGain()
        val sanitized = minutes?.takeIf { it > 0 }?.coerceIn(1, 240)
        synchronized(powerStateLock) {
            sleepTargetElapsedMs = sanitized?.let { clockElapsedMs() + it * 60_000L }
            _uiState.update {
                it.copy(sleepTimerMinutes = sanitized, sleepRemainingSec = (sanitized ?: 0) * 60)
            }
        }
        effects.pushImmediateHeartbeat()
    }

    fun respondToTakeover(accept: Boolean) {
        notifyUserInput()
        effects.respondToTakeover(accept)
    }

    fun returnAudioToPhone() {
        notifyUserInput()
        effects.disconnectActiveSession()
    }

    private fun applyLocalAndSyncProfile(transform: (TvReceiverUiState) -> TvReceiverUiState) {
        lateinit var codec: AudioCodecMode
        var isLan = false
        val updated = _uiState.updateAndGet { current ->
            val rawUpdated = transform(current)
            isLan = rawUpdated.diagnostics.transportName.startsWith("LAN")
            codec = AudioQualityPolicy.resolveCodec(isLan, rawUpdated.latencyProfile, rawUpdated.bitrateKbps)
            val codecLabel = AudioQualityPolicy.formatCodecLabel(codec)
            val effectiveRate = AudioQualityPolicy.effectiveBitrateKbps(codec, rawUpdated.bitrateKbps)
            rawUpdated.copy(
                diagnostics = rawUpdated.diagnostics.copy(
                    codecName = codecLabel,
                    bitrateKbps = effectiveRate
                )
            )
        }

        effects.configureAudio(
            profile = updated.latencyProfile,
            isLanTransport = isLan,
            dspConfig = DspConfig(
                eqPreset = updated.eqPreset,
                nightModeDrcEnabled = updated.nightModeDrcEnabled,
                loudnessEnabled = updated.loudnessEnabled,
                customEqEnabled = updated.customEqEnabled,
                customEqBandsDb = updated.customEqBandsDb,
                monoEnabled = updated.monoEnabled,
                balance = updated.balance,
                autoLevelerEnabled = updated.autoLevelerEnabled
            ),
            videoSyncOffsetMs = updated.videoSyncOffsetMs
        )
        val rev = profileTracker.nextOutgoingRevision()
        effects.sendProfileUpdate(
            ProfileUpdatePayload(
                revision = rev,
                origin = ProfileOrigin.RECEIVER,
                latencyProfile = updated.latencyProfile,
                codec = codec,
                bitrateKbps = updated.bitrateKbps,
                eqPreset = updated.eqPreset,
                nightModeDrcEnabled = updated.nightModeDrcEnabled,
                loudnessEnabled = updated.loudnessEnabled,
                customEqEnabled = updated.customEqEnabled,
                customEqBandsDb = CustomEqSpec.normalizeBands(updated.customEqBandsDb),
                videoSyncOffsetMs = VideoSyncPolicy.clampOffsetMs(updated.videoSyncOffsetMs),
                monoEnabled = updated.monoEnabled,
                balance = StereoBalancePolicy.clamp(updated.balance),
                autoLevelerEnabled = updated.autoLevelerEnabled
            )
        )
    }

    fun onSessionActiveChanged(
        activeDeviceName: String?,
        isLan: Boolean,
        latencyProfile: LatencyProfile,
        bitrateKbps: Int,
        codecLabel: String,
        sourcePlatform: String = SourcePlatform.ANDROID
    ) {
        val connected = activeDeviceName != null
        val normalizedPlatform = if (connected) {
            SourcePlatform.normalizeWireValue(sourcePlatform)
        } else {
            SourcePlatform.ANDROID
        }
        val now = clockElapsedMs()
        if (connected) {
            effects.restoreFullGain()
        } else {
            effects.resetAudioBuffer()
            effects.cancelPendingArtworkTimeout()
            synchronized(artworkLock) {
                displayedArtworkHash = null
                pendingArtworkHash = null
            }
            lastLoggedTrackKey = null
            clearPendingLocalSeek()
            pendingLyrics = null
            lastSpectrumEmitElapsedMs = 0L
            lastDiagnosticsEmitElapsedMs = 0L
        }

        val nextState = synchronized(powerStateLock) {
            pausedOrDisconnectedSinceMs = now
            val wasConnected = _uiState.value.isConnected
            if (!connected) {
                manualAmbientRequested = false
                lastHandledSleepCommandSeq = 0L
                lastHandledAmbientCommandSeq = 0L
            } else if (!wasConnected) {
                lastUserInputElapsedMs = now
                lastSpectrumEmitElapsedMs = 0L
                lastDiagnosticsEmitElapsedMs = 0L
            }
            _uiState.updateAndGet { prev ->
                val effectiveProfile = if (connected) latencyProfile else prev.latencyProfile
                val prefBitrate = if (connected && bitrateKbps in AudioQualityPolicy.SUPPORTED_BITRATES_KBPS) {
                    bitrateKbps
                } else {
                    prev.bitrateKbps
                }
                val activeCodec = AudioQualityPolicy.resolveCodec(isLan, effectiveProfile, prefBitrate)
                val effectiveRate = if (!connected) {
                    0
                } else {
                    AudioQualityPolicy.effectiveBitrateKbps(
                        activeCodec,
                        if (bitrateKbps > 0) bitrateKbps else prefBitrate
                    )
                }
                val effectiveLabel = if (!connected && codecLabel == "-") "-" else AudioQualityPolicy.formatCodecLabel(activeCodec)
                val nextAmbientClock = when {
                    !connected -> false
                    !wasConnected && !manualAmbientRequested -> false
                    else -> prev.isAmbientClock
                }
                val nextKeepScreenOn = if (connected) true else prev.keepScreenOn
                prev.copy(
                    isConnected = connected,
                    connectedDeviceName = activeDeviceName,
                    connectedSourcePlatform = normalizedPlatform,
                    latencyProfile = effectiveProfile,
                    bitrateKbps = prefBitrate,
                    isAmbientClock = nextAmbientClock,
                    keepScreenOn = nextKeepScreenOn,
                    nowPlaying = if (connected) prev.nowPlaying else null,
                    artworkBytes = if (connected) prev.artworkBytes else null,
                    lyrics = if (connected) prev.lyrics else null,
                    lyricsOffsetMs = if (connected) prev.lyricsOffsetMs else 0L,
                    diagnostics = prev.diagnostics.copy(
                        transportName = if (!connected) "" else if (isLan) "LAN TCP" else "BT RFCOMM",
                        bitrateKbps = effectiveRate,
                        codecName = effectiveLabel
                    )
                )
            }
        }
        effects.configureAudio(
            nextState.latencyProfile,
            isLan,
            DspConfig(
                eqPreset = nextState.eqPreset,
                nightModeDrcEnabled = nextState.nightModeDrcEnabled,
                loudnessEnabled = nextState.loudnessEnabled,
                customEqEnabled = nextState.customEqEnabled,
                customEqBandsDb = nextState.customEqBandsDb,
                monoEnabled = nextState.monoEnabled,
                balance = nextState.balance,
                autoLevelerEnabled = nextState.autoLevelerEnabled
            ),
            nextState.videoSyncOffsetMs
        )
        val deferArtOnConnect = connected && synchronized(artworkLock) {
            pendingArtworkHash != null && nextState.nowPlaying?.artworkHash == pendingArtworkHash
        }
        effects.onSessionMediaStateChanged(
            connected = connected,
            nowPlaying = nextState.nowPlaying,
            artworkBytes = if (deferArtOnConnect) null else nextState.artworkBytes,
            deferPendingArtwork = deferArtOnConnect,
            sourcePlatform = nextState.connectedSourcePlatform
        )
        effects.onNotificationUpdateNeeded(nextState)
        if (connected) {
            val sys = effects.readSystemVolumeState()
            applyVolumeChange(
                mode = nextState.volumeMode,
                percent = if (nextState.volumeMode == TvVolumeMode.SYSTEM && !sys.isFixed) sys.effectivePercent else nextState.volumePercent,
                muted = if (nextState.volumeMode == TvVolumeMode.SYSTEM && !sys.isFixed) sys.muted else nextState.volumeMuted,
                applyToSystemAudio = false,
                persist = false,
                broadcastToSender = true
            )
        }
    }

    fun onStreamResetNeeded() {
        effects.resetAudioBuffer()
    }

    fun onNowPlayingReceived(payload: NowPlayingPayload, cachedArt: ByteArray?) {
        val now = clockElapsedMs()
        val rebased = TvNowPlayingRebaser.rebaseToTvClock(payload, now)
        if (rebased.isPlaying) {
            effects.restoreFullGain()
        }
        val trackKey = trackLogKey(rebased.title, rebased.artist)
        val shouldAppendHistory = rebased.title.isNotBlank() && trackKey != lastLoggedTrackKey
        val heldTargetForIncoming: Long? = synchronized(seekLock) {
            val seekTrackKey = pendingLocalSeekTrackKey
            val target = pendingLocalSeekTargetMs
            if (seekTrackKey == null || target < 0L) {
                null
            } else if (now >= pendingLocalSeekUntilMs || !LrcParser.isTrackMatch(seekTrackKey, rebased)) {
                pendingLocalSeekTargetMs = -1L
                pendingLocalSeekTrackKey = null
                pendingLocalSeekUntilMs = 0L
                null
            } else if (kotlin.math.abs(rebased.positionMs - target) <= SEEK_CONFIRM_TOLERANCE_MS) {
                pendingLocalSeekTargetMs = -1L
                pendingLocalSeekTrackKey = null
                pendingLocalSeekUntilMs = 0L
                null
            } else {
                target
            }
        }
        val wallNow = if (shouldAppendHistory) clockWallMs() else 0L

        var scheduleTimeoutHash: String? = null
        var cancelTimeout = false
        var isDeferringArtwork = false
        var historyChanged = false
        var shouldPersistNow = false
        var thumbHashToSave: String? = null
        val next = synchronized(artworkLock) {
            scheduleTimeoutHash = null
            cancelTimeout = false
            isDeferringArtwork = false
            historyChanged = false
            shouldPersistNow = false
            thumbHashToSave = null
            _uiState.updateAndGet { cur ->
                val effectiveNowPlaying = if (heldTargetForIncoming != null) {
                    val clampedHeld = if (rebased.durationMs > 0L) {
                        heldTargetForIncoming.coerceIn(0L, rebased.durationMs)
                    } else {
                        heldTargetForIncoming.coerceAtLeast(0L)
                    }
                    val heldUpdatedAt = if (cur.nowPlaying != null && cur.nowPlaying.isPlaying && rebased.isPlaying) {
                        cur.nowPlaying.updatedAtRealtimeMs
                    } else {
                        now
                    }
                    rebased.copy(
                        positionMs = clampedHeld,
                        updatedAtRealtimeMs = heldUpdatedAt
                    )
                } else {
                    rebased
                }
                val sameSongAsCurrent = cur.nowPlaying != null &&
                    LrcParser.isTrackMatch(LrcParser.trackIdentityKey(cur.nowPlaying), effectiveNowPlaying)
                val updatedHistory = when {
                    shouldAppendHistory -> {
                        historyChanged = true
                        val entry = HistoryEntry(
                            title = effectiveNowPlaying.title,
                            artist = effectiveNowPlaying.artist,
                            appLabel = effectiveNowPlaying.appLabel,
                            mediaKind = effectiveNowPlaying.mediaKind,
                            recordedAtMs = wallNow,
                            artworkHash = effectiveNowPlaying.artworkHash
                        )
                        (listOf(entry) + cur.history).take(MAX_HISTORY_ENTRIES)
                    }
                    !effectiveNowPlaying.artworkHash.isNullOrBlank() &&
                        cur.history.firstOrNull()?.let {
                            it.artworkHash != effectiveNowPlaying.artworkHash &&
                                trackLogKey(it.title, it.artist) == trackKey
                        } == true -> {
                        historyChanged = true
                        listOf(cur.history.first().copy(artworkHash = effectiveNowPlaying.artworkHash)) +
                            cur.history.drop(1)
                    }
                    else -> cur.history
                }
                if (historyChanged) {
                    if (historyRestoreCompleted) {
                        shouldPersistNow = true
                    } else {
                        pendingHistoryPersistAfterRestore = true
                    }
                }
                val incomingArtHash = effectiveNowPlaying.artworkHash
                if (cachedArt != null &&
                    !incomingArtHash.isNullOrBlank() &&
                    (lastSavedThumbHash != incomingArtHash || cur.history.none { it.artworkHash == incomingArtHash })
                ) {
                    lastSavedThumbHash = incomingArtHash
                    thumbHashToSave = incomingArtHash
                }

                // Hold previous artwork briefly while new ALBUM_ART is in flight to avoid color dips on skips.
                val artToShow = when {
                    cachedArt != null -> {
                        displayedArtworkHash = effectiveNowPlaying.artworkHash
                        if (pendingArtworkHash != null) {
                            pendingArtworkHash = null
                            cancelTimeout = true
                        }
                        cachedArt
                    }
                    effectiveNowPlaying.artworkHash == null -> {
                        displayedArtworkHash = null
                        if (pendingArtworkHash != null) {
                            pendingArtworkHash = null
                            cancelTimeout = true
                        }
                        null
                    }
                    effectiveNowPlaying.artworkHash == displayedArtworkHash -> {
                        if (pendingArtworkHash != null) {
                            pendingArtworkHash = null
                            cancelTimeout = true
                        }
                        cur.artworkBytes
                    }
                    cur.artworkBytes != null -> {
                        if (pendingArtworkHash != effectiveNowPlaying.artworkHash) {
                            pendingArtworkHash = effectiveNowPlaying.artworkHash
                            scheduleTimeoutHash = effectiveNowPlaying.artworkHash
                        }
                        cur.artworkBytes
                    }
                    else -> {
                        displayedArtworkHash = null
                        if (pendingArtworkHash != effectiveNowPlaying.artworkHash) {
                            pendingArtworkHash = effectiveNowPlaying.artworkHash
                            scheduleTimeoutHash = effectiveNowPlaying.artworkHash
                        }
                        null
                    }
                }
                isDeferringArtwork = pendingArtworkHash != null && pendingArtworkHash == effectiveNowPlaying.artworkHash
                val pendingMatched = pendingLyrics?.takeIf { LrcParser.isTrackMatch(it.trackKey, effectiveNowPlaying) }
                if (pendingMatched != null) {
                    pendingLyrics = null
                }
                val lyricsToKeep = when {
                    pendingMatched != null -> pendingMatched
                    cur.lyrics != null && LrcParser.isTrackMatch(cur.lyrics.trackKey, effectiveNowPlaying) -> cur.lyrics
                    else -> null
                }
                val nextOffset = when {
                    pendingMatched != null && !sameSongAsCurrent -> pendingMatched.offsetMs
                    sameSongAsCurrent -> cur.lyricsOffsetMs
                    else -> 0L
                }

                cur.copy(
                    nowPlaying = effectiveNowPlaying,
                    artworkBytes = artToShow,
                    lyrics = lyricsToKeep,
                    lyricsOffsetMs = nextOffset,
                    history = updatedHistory
                )
            }
        }
        if (shouldAppendHistory) {
            lastLoggedTrackKey = trackKey
        }
        if (shouldPersistNow) {
            effects.persistHistory(next.history)
        }
        val saveThumbHash = thumbHashToSave
        if (saveThumbHash != null && cachedArt != null) {
            effects.saveHistoryThumbnail(saveThumbHash, cachedArt)
        }
        val hashToSchedule = scheduleTimeoutHash
        if (hashToSchedule != null) {
            effects.schedulePendingArtworkTimeout(hashToSchedule, ARTWORK_CLEAR_DEBOUNCE_MS)
        } else if (cancelTimeout) {
            effects.cancelPendingArtworkTimeout()
        }
        val sessionArt = if (isDeferringArtwork) null else next.artworkBytes
        effects.onSessionMediaStateChanged(
            connected = next.isConnected,
            nowPlaying = next.nowPlaying,
            artworkBytes = sessionArt,
            deferPendingArtwork = isDeferringArtwork,
            sourcePlatform = next.connectedSourcePlatform
        )
        effects.onNotificationUpdateNeeded(next)
    }

    fun onArtworkReceived(hash: String, bytes: ByteArray) {
        var applied = false
        var cancelTimeout = false
        var shouldPersistNow = false
        var shouldSaveThumb = false
        val next = synchronized(artworkLock) {
            shouldPersistNow = false
            shouldSaveThumb = false
            _uiState.updateAndGet { cur ->
                if (cur.nowPlaying?.artworkHash == hash || cur.nowPlaying?.artworkHash == null) {
                    applied = true
                    displayedArtworkHash = hash
                    if (pendingArtworkHash != null) {
                        pendingArtworkHash = null
                        cancelTimeout = true
                    }
                    if (hash.isNotBlank() &&
                        (lastSavedThumbHash != hash || cur.history.none { it.artworkHash == hash })
                    ) {
                        lastSavedThumbHash = hash
                        shouldSaveThumb = true
                    }
                    val currentNp = cur.nowPlaying
                    val updatedHistory = if (
                        hash.isNotBlank() &&
                        currentNp != null &&
                        cur.history.firstOrNull()?.let {
                            it.artworkHash != hash &&
                                trackLogKey(it.title, it.artist) == trackLogKey(currentNp.title, currentNp.artist)
                        } == true
                    ) {
                        if (historyRestoreCompleted) {
                            shouldPersistNow = true
                        } else {
                            pendingHistoryPersistAfterRestore = true
                        }
                        listOf(cur.history.first().copy(artworkHash = hash)) + cur.history.drop(1)
                    } else {
                        cur.history
                    }
                    cur.copy(artworkBytes = bytes, history = updatedHistory)
                } else {
                    applied = false
                    cur
                }
            }
        }
        if (cancelTimeout) {
            effects.cancelPendingArtworkTimeout()
        }
        if (shouldPersistNow) {
            effects.persistHistory(next.history)
        }
        if (shouldSaveThumb && hash.isNotBlank()) {
            effects.saveHistoryThumbnail(hash, bytes)
        }
        if (applied) {
            effects.onSessionMediaStateChanged(
                connected = next.isConnected,
                nowPlaying = next.nowPlaying,
                artworkBytes = bytes,
                deferPendingArtwork = false,
                sourcePlatform = next.connectedSourcePlatform
            )
        }
    }

    fun onPendingArtworkTimeout(expectedHash: String) {
        var resolved = false
        val next = synchronized(artworkLock) {
            val current = _uiState.value
            if (
                current.nowPlaying?.artworkHash == expectedHash &&
                pendingArtworkHash == expectedHash &&
                displayedArtworkHash != expectedHash
            ) {
                pendingArtworkHash = null
                displayedArtworkHash = null
                resolved = true
                _uiState.updateAndGet { cur ->
                    if (cur.nowPlaying?.artworkHash == expectedHash && cur.artworkBytes != null) {
                        cur.copy(artworkBytes = null)
                    } else {
                        cur
                    }
                }
            } else {
                current
            }
        }
        if (resolved) {
            effects.onSessionMediaStateChanged(
                connected = next.isConnected,
                nowPlaying = next.nowPlaying,
                artworkBytes = next.artworkBytes,
                deferPendingArtwork = false,
                sourcePlatform = next.connectedSourcePlatform
            )
            effects.onNotificationUpdateNeeded(next)
        }
    }

    fun onLyricsReceived(payload: LyricsPayload) {
        _uiState.update { cur ->
            val np = cur.nowPlaying
            if (np == null || !LrcParser.isTrackMatch(payload.trackKey, np)) {
                pendingLyrics = payload
                cur
            } else {
                pendingLyrics = null
                val sameLyrics = cur.lyrics != null && LrcParser.isTrackMatch(cur.lyrics.trackKey, np)
                val nextOffset = if (!sameLyrics || cur.lyrics?.offsetMs != payload.offsetMs) {
                    payload.offsetMs
                } else {
                    cur.lyricsOffsetMs
                }
                cur.copy(lyrics = payload, lyricsOffsetMs = nextOffset)
            }
        }
    }

    fun adjustLyricsOffsetMs(deltaMs: Long) {
        notifyUserInput()
        _uiState.update { cur ->
            val nextOffset = (cur.lyricsOffsetMs + deltaMs).coerceIn(-10_000L, 10_000L)
            cur.copy(lyricsOffsetMs = nextOffset)
        }
    }

    fun resetLyricsOffsetMs() {
        notifyUserInput()
        _uiState.update { it.copy(lyricsOffsetMs = 0L) }
    }

    fun onVolumeControlReceived(payload: VolumeControlPayload) {
        if (!volumeSyncTracker.acceptRevision(payload.revision)) return
        if (!payload.applyVolumeLevel) {
            val prev = _uiState.value
            val sys = effects.readSystemVolumeState()
            val targetPercent = if (payload.mode == TvVolumeMode.SYSTEM && !sys.isFixed) sys.effectivePercent else prev.volumePercent
            val targetMuted = if (payload.mode == TvVolumeMode.SYSTEM && !sys.isFixed) sys.muted else prev.volumeMuted
            applyVolumeChange(
                mode = payload.mode,
                percent = targetPercent,
                muted = targetMuted,
                applyToSystemAudio = false,
                persist = payload.mode != prev.volumeMode,
                broadcastToSender = true
            )
            return
        }
        applyVolumeChange(
            mode = payload.mode,
            percent = payload.volumePercent.coerceIn(0, 100),
            muted = payload.muted,
            applyToSystemAudio = true,
            persist = true,
            broadcastToSender = false
        )
    }

    private fun applyVolumeChange(
        mode: TvVolumeMode,
        percent: Int,
        muted: Boolean,
        applyToSystemAudio: Boolean,
        persist: Boolean,
        broadcastToSender: Boolean
    ) {
        val clamped = percent.coerceIn(0, 100)
        val sysState: SystemVolumeState = if (mode == TvVolumeMode.SYSTEM) {
            effects.setStreamOutputGain(1f)
            if (applyToSystemAudio) effects.applySystemVolume(clamped, muted) else effects.readSystemVolumeState()
        } else {
            effects.setStreamOutputGain(VolumeGainMath.percentToScalarGain(clamped, muted))
            effects.readSystemVolumeState()
        }
        val effectivePercent = if (mode == TvVolumeMode.SYSTEM && !sysState.isFixed && !muted) {
            sysState.effectivePercent
        } else {
            clamped
        }
        val effectiveMuted = if (mode == TvVolumeMode.SYSTEM && !sysState.isFixed) {
            sysState.muted
        } else {
            muted
        }
        val updated = _uiState.updateAndGet { cur ->
            cur.copy(
                volumeMode = mode,
                volumePercent = effectivePercent,
                volumeMuted = effectiveMuted,
                systemVolumeFixed = sysState.isFixed
            )
        }
        if (persist) {
            persistSettings(updated)
        }
        if (broadcastToSender) {
            val rev = volumeSyncTracker.nextOutgoingRevision()
            effects.sendVolumeControl(
                VolumeControlPayload(
                    revision = rev,
                    origin = ProfileOrigin.RECEIVER,
                    mode = updated.volumeMode,
                    volumePercent = updated.volumePercent,
                    muted = updated.volumeMuted,
                    systemVolumeFixed = updated.systemVolumeFixed
                )
            )
        }
    }

    private fun persistSettings(state: TvReceiverUiState) {
        effects.saveReceiverSettings(
            autoAmbientEnabled = state.autoAmbientEnabled,
            volumeMode = state.volumeMode,
            volumePercent = state.volumePercent,
            muted = state.volumeMuted,
            lyricsFontSize = state.lyricsFontSize
        )
        effects.saveReceiverDspExtras(
            monoEnabled = state.monoEnabled,
            balance = state.balance,
            autoLevelerEnabled = state.autoLevelerEnabled
        )
    }

    fun onProfileUpdateReceived(update: ProfileUpdatePayload) {
        if (!profileTracker.acceptIncoming(update)) return
        val isLan = _uiState.value.diagnostics.transportName.startsWith("LAN")
        val normalizedBands = if (update.customEqBandsDb.isNotEmpty()) {
            CustomEqSpec.normalizeBands(update.customEqBandsDb)
        } else {
            _uiState.value.customEqBandsDb
        }
        val clampedOffsetMs = VideoSyncPolicy.clampOffsetMs(update.videoSyncOffsetMs)
        val clampedBalance = StereoBalancePolicy.clamp(update.balance)
        effects.configureAudio(
            profile = update.latencyProfile,
            isLanTransport = isLan,
            dspConfig = DspConfig(
                eqPreset = update.eqPreset,
                nightModeDrcEnabled = update.nightModeDrcEnabled,
                loudnessEnabled = update.loudnessEnabled,
                customEqEnabled = update.customEqEnabled,
                customEqBandsDb = normalizedBands,
                monoEnabled = update.monoEnabled,
                balance = clampedBalance,
                autoLevelerEnabled = update.autoLevelerEnabled
            ),
            videoSyncOffsetMs = clampedOffsetMs
        )
        val saved = _uiState.updateAndGet { prev ->
            val prefRate = if (update.bitrateKbps in AudioQualityPolicy.SUPPORTED_BITRATES_KBPS) {
                update.bitrateKbps
            } else {
                prev.bitrateKbps
            }
            val resolvedCodec = AudioQualityPolicy.resolveCodec(isLan, update.latencyProfile, prefRate)
            val diagBitrate = AudioQualityPolicy.effectiveBitrateKbps(resolvedCodec, prefRate)
            prev.copy(
                latencyProfile = update.latencyProfile,
                bitrateKbps = prefRate,
                eqPreset = update.eqPreset,
                customEqEnabled = update.customEqEnabled,
                customEqBandsDb = normalizedBands,
                nightModeDrcEnabled = update.nightModeDrcEnabled,
                loudnessEnabled = update.loudnessEnabled,
                videoSyncOffsetMs = clampedOffsetMs,
                monoEnabled = update.monoEnabled,
                balance = clampedBalance,
                autoLevelerEnabled = update.autoLevelerEnabled,
                diagnostics = prev.diagnostics.copy(
                    bitrateKbps = diagBitrate,
                    codecName = AudioQualityPolicy.formatCodecLabel(resolvedCodec)
                )
            )
        }
        persistSettings(saved)
    }

    fun onRemoteHeartbeatCommands(ping: HeartbeatPayload) {
        synchronized(powerStateLock) {
            if (ping.tvSleepCommandSeq > lastHandledSleepCommandSeq && ping.tvSleepCommandMinutes != null) {
                lastHandledSleepCommandSeq = ping.tvSleepCommandSeq
                val targetMin = ping.tvSleepCommandMinutes?.takeIf { it > 0 }?.coerceIn(1, 240)
                effects.restoreFullGain()
                sleepTargetElapsedMs = targetMin?.let { clockElapsedMs() + it * 60_000L }
                _uiState.update {
                    it.copy(sleepTimerMinutes = targetMin, sleepRemainingSec = (targetMin ?: 0) * 60)
                }
            }
            if (ping.tvAmbientCommandSeq > lastHandledAmbientCommandSeq && ping.tvAmbientCommandActive != null) {
                lastHandledAmbientCommandSeq = ping.tvAmbientCommandSeq
                if (ping.tvAmbientCommandActive == true) {
                    manualAmbientRequested = true
                    _uiState.update { it.copy(isAmbientClock = true, keepScreenOn = true) }
                } else {
                    manualAmbientRequested = false
                    lastUserInputElapsedMs = clockElapsedMs()
                    lastSpectrumEmitElapsedMs = 0L
                    lastDiagnosticsEmitElapsedMs = 0L
                    _uiState.update { it.copy(isAmbientClock = false, keepScreenOn = true) }
                }
            }
        }
    }

    fun onHeartbeatUpdated(rttMs: Long, transportLabel: String) {
        val diag = _uiState.value.diagnostics
        if (diag.rttMs == rttMs && diag.transportName == transportLabel) return
        _uiState.update {
            it.copy(diagnostics = it.diagnostics.copy(rttMs = rttMs, transportName = transportLabel))
        }
    }

    fun onTakeoverPrompt(pendingDeviceName: String?, remainingSec: Int) {
        _uiState.update {
            it.copy(takeoverPrompt = pendingDeviceName?.let { name -> TakeoverPromptUi(name, remainingSec, TvPromptKind.TAKEOVER) })
        }
    }

    fun onDeviceTrustPrompt(pendingDeviceName: String?, remainingSec: Int) {
        _uiState.update {
            it.copy(takeoverPrompt = pendingDeviceName?.let { name -> TakeoverPromptUi(name, remainingSec, TvPromptKind.TRUST_NEW_LAN_DEVICE) })
        }
    }

    fun buildHeartbeatStats(jb: JitterBufferStats, audioTrackLatencyMs: Int = 0): HeartbeatPayload {
        val state = _uiState.value
        val diag = state.diagnostics
        return HeartbeatPayload(
            clientTimeMs = clockWallMs(),
            jitterBufferMs = jb.currentFillMs,
            lateDrops = jb.lateDrops,
            concealedFrames = jb.concealedFrames,
            underruns = jb.underruns,
            transportName = diag.transportName,
            activeCodec = diag.codecName,
            audioTrackLatencyMs = audioTrackLatencyMs,
            tvAmbientClockActive = state.isAmbientClock,
            tvSleepTimerMinutes = state.sleepTimerMinutes ?: 0,
            tvSleepRemainingSec = state.sleepRemainingSec
        )
    }

    private fun trackLogKey(title: String, artist: String): String = "$title|$artist"

    private fun clearPendingLocalSeek() {
        synchronized(seekLock) {
            pendingLocalSeekTargetMs = -1L
            pendingLocalSeekTrackKey = null
            pendingLocalSeekUntilMs = 0L
        }
    }

    companion object {
        const val MAX_HISTORY_ENTRIES = 50
        const val ARTWORK_CLEAR_DEBOUNCE_MS = 350L
        internal const val LOCAL_SEEK_HOLD_MS = 1_500L
        internal const val SEEK_CONFIRM_TOLERANCE_MS = 4_500L
        private const val SPECTRUM_THROTTLE_MS = 100L
        private const val DIAGNOSTICS_THROTTLE_MS = 450L
        private const val SIGNIFICANT_BUFFER_DELTA_MS = 15
        private const val SPECTRUM_EPSILON = 0.005f
    }
}
