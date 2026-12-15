package com.ilya.tvstream.receiver

import android.content.pm.ServiceInfo
import com.ilya.tvstream.receiver.audio.SystemVolumeState
import com.ilya.tvstream.receiver.service.ReceiverFgsTypeResolver
import com.ilya.tvstream.receiver.service.TvCoordinatorEffects
import com.ilya.tvstream.receiver.service.TvReceiverCoordinator
import com.ilya.tvstream.receiver.service.TvReceiverUiState
import com.ilya.tvstream.shared.audio.DspConfig
import com.ilya.tvstream.shared.audio.JitterBufferStats
import com.ilya.tvstream.shared.protocol.AudioCodecMode
import com.ilya.tvstream.shared.protocol.EqPreset
import com.ilya.tvstream.shared.protocol.HeartbeatPayload
import com.ilya.tvstream.shared.protocol.LatencyProfile
import com.ilya.tvstream.shared.lyrics.LrcParser
import com.ilya.tvstream.shared.protocol.LyricsLine
import com.ilya.tvstream.shared.protocol.LyricsPayload
import com.ilya.tvstream.shared.protocol.LyricsStatus
import com.ilya.tvstream.shared.protocol.MediaKind
import com.ilya.tvstream.shared.protocol.NowPlayingPayload
import com.ilya.tvstream.shared.protocol.ProfileOrigin
import com.ilya.tvstream.shared.protocol.ProfileUpdatePayload
import com.ilya.tvstream.shared.protocol.RemoteAction
import com.ilya.tvstream.shared.protocol.RemoteCommandPayload
import com.ilya.tvstream.shared.protocol.SourcePlatform
import com.ilya.tvstream.shared.protocol.TvVolumeMode
import com.ilya.tvstream.shared.protocol.VolumeControlPayload
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvReceiverCoordinatorTest {

    private class FakeEffects : TvCoordinatorEffects {
        var elapsedNowMs: Long = 10_000L
        var wallNowMs: Long = 1_700_000_000_000L
        var audioRecentlyAudible: Boolean = false
        var fadeOutCount = 0
        var restoreGainCount = 0
        var resetCount = 0
        val configuredAudio = mutableListOf<Triple<LatencyProfile, Boolean, DspConfig>>()
        val toslinkChanges = mutableListOf<Boolean>()
        val sentProfiles = mutableListOf<ProfileUpdatePayload>()
        val sentCommands = mutableListOf<RemoteCommandPayload>()
        val takeoverResponses = mutableListOf<Boolean>()
        val mediaStateUpdates = mutableListOf<Triple<Boolean, NowPlayingPayload?, ByteArray?>>()
        val mediaStateDeferredFlags = mutableListOf<Boolean>()
        val mediaSourcePlatforms = mutableListOf<String>()
        var notificationUpdates = 0
        var disconnectSessionCount = 0
        val streamGains = mutableListOf<Float>()
        val sentVolumeControls = mutableListOf<VolumeControlPayload>()
        var systemVolumeState = SystemVolumeState(effectivePercent = 60, muted = false, isFixed = false)
        val persistedSettings = mutableListOf<Triple<Boolean, TvVolumeMode, Int>>()
        val scheduledArtworkTimeouts = mutableListOf<Pair<String, Long>>()
        var canceledArtworkTimeoutCount = 0
        val persistedHistorySnapshots = mutableListOf<List<com.ilya.tvstream.receiver.service.HistoryEntry>>()
        val savedThumbnails = mutableListOf<Pair<String, ByteArray>>()
        var clearedHistoryStorageCount = 0

        override fun configureAudio(profile: LatencyProfile, isLanTransport: Boolean, dspConfig: DspConfig) {
            configuredAudio += Triple(profile, isLanTransport, dspConfig)
        }

        override fun setToslinkKeepAlive(enabled: Boolean) {
            toslinkChanges += enabled
        }

        override fun fadeOutForSleepTimer() {
            fadeOutCount++
        }

        override fun restoreFullGain() {
            restoreGainCount++
        }

        override fun resetAudioBuffer() {
            resetCount++
        }

        override fun sendProfileUpdate(update: ProfileUpdatePayload) {
            sentProfiles += update
        }

        override fun sendRemoteCommand(cmd: RemoteCommandPayload) {
            sentCommands += cmd
        }

        override fun respondToTakeover(accept: Boolean) {
            takeoverResponses += accept
        }

        override fun disconnectActiveSession() {
            disconnectSessionCount++
        }

        override fun isAudioRecentlyAudible(nowElapsedMs: Long): Boolean = audioRecentlyAudible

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
            mediaStateUpdates += Triple(connected, nowPlaying, artworkBytes)
            mediaStateDeferredFlags += deferPendingArtwork
            mediaSourcePlatforms += sourcePlatform
        }

        override fun onNotificationUpdateNeeded(state: com.ilya.tvstream.receiver.service.TvReceiverUiState) {
            notificationUpdates++
        }

        override fun setStreamOutputGain(gain: Float) {
            streamGains += gain
        }

        override fun readSystemVolumeState(): SystemVolumeState = systemVolumeState

        override fun applySystemVolume(percent: Int, muted: Boolean): SystemVolumeState {
            if (!systemVolumeState.isFixed) {
                systemVolumeState = systemVolumeState.copy(effectivePercent = percent, muted = muted)
            }
            return systemVolumeState
        }

        override fun sendVolumeControl(payload: VolumeControlPayload) {
            sentVolumeControls += payload
        }

        override fun schedulePendingArtworkTimeout(expectedHash: String, delayMs: Long) {
            scheduledArtworkTimeouts += expectedHash to delayMs
        }

        override fun cancelPendingArtworkTimeout() {
            canceledArtworkTimeoutCount++
        }

        override fun saveReceiverSettings(
            autoAmbientEnabled: Boolean,
            volumeMode: TvVolumeMode,
            volumePercent: Int,
            muted: Boolean
        ) {
            persistedSettings += Triple(autoAmbientEnabled, volumeMode, volumePercent)
        }

        override fun persistHistory(entries: List<com.ilya.tvstream.receiver.service.HistoryEntry>) {
            persistedHistorySnapshots += entries
        }

        override fun saveHistoryThumbnail(artworkHash: String, artworkBytes: ByteArray) {
            savedThumbnails += artworkHash to artworkBytes
        }

        override fun clearHistoryStorage() {
            clearedHistoryStorageCount++
        }
    }

    @Test
    fun sleepTimerFadesOutPausesAndRestoresFullGainOnPlayOrToggleOrReset() {
        val effects = FakeEffects()
        val coordinator = TvReceiverCoordinator(effects, { effects.elapsedNowMs }, { effects.wallNowMs })

        coordinator.onSessionActiveChanged("Reference Phone", true, LatencyProfile.MUSIC, 192, "Opus 20ms")
        assertEquals(1, effects.restoreGainCount)

        coordinator.setSleepTimerMinutes(1)
        assertEquals(60, coordinator.uiState.value.sleepRemainingSec)

        // Advance 30s -> half left
        effects.elapsedNowMs += 30_000L
        coordinator.tickOneSecond()
        assertEquals(30, coordinator.uiState.value.sleepRemainingSec)
        assertEquals(0, effects.fadeOutCount)

        // Advance past 60s -> fades out, pauses, clears timer
        effects.elapsedNowMs += 30_000L
        coordinator.tickOneSecond()
        assertEquals(1, effects.fadeOutCount)
        assertEquals(RemoteAction.PAUSE, effects.sentCommands.last().action)
        assertNull(coordinator.uiState.value.sleepTimerMinutes)
        assertEquals(0, coordinator.uiState.value.sleepRemainingSec)

        // Playback resume / user toggle must restore full gain!
        coordinator.sendRemoteCommand(RemoteCommandPayload(RemoteAction.PLAY), fromUserInput = true)
        assertEquals(3, effects.restoreGainCount) // initial connect + setSleepTimerMinutes + PLAY
        coordinator.sendRemoteCommand(RemoteCommandPayload(RemoteAction.TOGGLE), fromUserInput = true)
        assertEquals(4, effects.restoreGainCount)

        // New playing NOW_PLAYING also restores full gain
        coordinator.onNowPlayingReceived(NowPlayingPayload(title = "Song", artist = "Band", isPlaying = true), cachedArt = null)
        assertEquals(5, effects.restoreGainCount)
    }

    @Test
    fun historyDeduplicatesAndCapsAt50RecordsArtworkHashPersistsAndClears() {
        val effects = FakeEffects()
        val coordinator = TvReceiverCoordinator(effects, { effects.elapsedNowMs }, { effects.wallNowMs })
        coordinator.onSessionActiveChanged("Phone A", true, LatencyProfile.MUSIC, 192, "Opus 20ms")

        // First track with artwork A
        val artA = byteArrayOf(1, 2, 3)
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(title = "Track 1", artist = "Artist 1", artworkHash = "hashA", isPlaying = true),
            cachedArt = artA
        )
        assertTrue(artA.contentEquals(coordinator.uiState.value.artworkBytes))
        assertEquals("hashA", coordinator.uiState.value.history.first().artworkHash)
        assertTrue(effects.savedThumbnails.any { it.first == "hashA" && it.second.contentEquals(artA) })
        assertEquals(1, effects.persistedHistorySnapshots.size)

        // Position progress update with same hash keeps existing artwork and doesn't duplicate history
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(title = "Track 1", artist = "Artist 1", artworkHash = "hashA", positionMs = 5_000L, isPlaying = true),
            cachedArt = null
        )
        assertEquals(1, coordinator.uiState.value.history.size)
        assertTrue(artA.contentEquals(coordinator.uiState.value.artworkBytes))

        // New track with DIFFERENT artworkHash retains previous artwork briefly until artB arrives or debounce expires
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(title = "Track 2", artist = "Artist 2", artworkHash = "hashB", isPlaying = true),
            cachedArt = null
        )
        assertTrue(artA.contentEquals(coordinator.uiState.value.artworkBytes))
        assertEquals(listOf("hashB" to TvReceiverCoordinator.ARTWORK_CLEAR_DEBOUNCE_MS), effects.scheduledArtworkTimeouts)
        assertEquals(2, coordinator.uiState.value.history.size)
        assertEquals("hashB", coordinator.uiState.value.history.first().artworkHash)

        // Mismatched hashC is ignored while awaiting hashB; matching hashB attaches, saves thumbnail, and cancels timeout
        val artC = byteArrayOf(9, 9)
        coordinator.onArtworkReceived("hashC", artC)
        assertTrue(artA.contentEquals(coordinator.uiState.value.artworkBytes))

        val artB = byteArrayOf(4, 5, 6)
        coordinator.onArtworkReceived("hashB", artB)
        assertTrue(artB.contentEquals(coordinator.uiState.value.artworkBytes))
        assertTrue(effects.canceledArtworkTimeoutCount >= 1)
        assertTrue(effects.savedThumbnails.any { it.first == "hashB" && it.second.contentEquals(artB) })

        // Fill > 50 unique tracks -> caps at 50 newest-first
        for (i in 3..60) {
            effects.wallNowMs += 1_000L
            coordinator.onNowPlayingReceived(
                NowPlayingPayload(title = "Track $i", artist = "Artist $i", artworkHash = "h$i", isPlaying = true),
                cachedArt = null
            )
        }
        assertEquals(50, coordinator.uiState.value.history.size)
        assertEquals("Track 60", coordinator.uiState.value.history.first().title)
        assertEquals("h60", coordinator.uiState.value.history.first().artworkHash)
        assertEquals("Track 11", coordinator.uiState.value.history.last().title)
        assertEquals(50, effects.persistedHistorySnapshots.last().size)

        // Null artworkHash clears UI art
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(title = "Track 61", artist = "Artist 61", artworkHash = null, isPlaying = true),
            cachedArt = null
        )
        assertNull(coordinator.uiState.value.artworkBytes)

        // Clear history wipes in-memory list, delegates to persistent clear, and blocks stale late startup restore
        coordinator.clearHistory()
        assertTrue(coordinator.uiState.value.history.isEmpty())
        assertEquals(1, effects.clearedHistoryStorageCount)

        val diskRestored = listOf(
            com.ilya.tvstream.receiver.service.HistoryEntry(
                title = "Restored",
                artist = "Band",
                appLabel = "Spotify",
                mediaKind = MediaKind.MUSIC,
                recordedAtMs = 999L,
                artworkHash = "restoredHash"
            )
        )
        coordinator.restoreHistory(diskRestored)
        assertTrue("Late startup restore must not undo explicit user clearHistory", coordinator.uiState.value.history.isEmpty())

        // Fresh coordinator startup restores disk history
        val coldCoordinator = TvReceiverCoordinator(FakeEffects(), { effects.elapsedNowMs }, { effects.wallNowMs })
        coldCoordinator.restoreHistory(diskRestored)
        assertEquals(diskRestored, coldCoordinator.uiState.value.history)
    }

    @Test
    fun transientStaleArtworkHashOnTrackSwitchUpdatesActiveHistoryEntryWhenRealArtArrives() {
        val effects = FakeEffects()
        val coordinator = TvReceiverCoordinator(effects, { effects.elapsedNowMs }, { effects.wallNowMs })
        coordinator.onSessionActiveChanged("Phone A", true, LatencyProfile.MUSIC, 192, "Opus 20ms")

        val artA = byteArrayOf(1, 1, 1)
        val artB = byteArrayOf(2, 2, 2)
        val artC = byteArrayOf(3, 3, 3)

        coordinator.onNowPlayingReceived(
            NowPlayingPayload(title = "Track A", artist = "Artist A", artworkHash = "hashA", isPlaying = true),
            cachedArt = artA
        )
        assertEquals("hashA", coordinator.uiState.value.history.first().artworkHash)

        // Simulate track B starting while sender still emits Track A's stale artworkHash on the first frame
        effects.wallNowMs += 1_000L
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(title = "Track B", artist = "Artist B", artworkHash = "hashA", isPlaying = true),
            cachedArt = artA
        )
        assertEquals(2, coordinator.uiState.value.history.size)
        assertEquals("Track B", coordinator.uiState.value.history.first().title)
        assertEquals("hashA", coordinator.uiState.value.history.first().artworkHash)

        // Real Track B artwork arrives 200ms later: active history entry must update from stale hashA -> hashB
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(title = "Track B", artist = "Artist B", artworkHash = "hashB", isPlaying = true),
            cachedArt = null
        )
        assertEquals("hashB", coordinator.uiState.value.history.first().artworkHash)
        assertEquals("hashB", effects.persistedHistorySnapshots.last().first().artworkHash)
        coordinator.onArtworkReceived("hashB", artB)
        assertTrue(effects.savedThumbnails.any { it.first == "hashB" && it.second.contentEquals(artB) })

        // Track C arrives with stale hashB, then onArtworkReceived(hashC) resolves while nowPlaying still clears hash -> updates hashC
        effects.wallNowMs += 1_000L
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(title = "Track C", artist = "Artist C", artworkHash = "hashB", isPlaying = true),
            cachedArt = artB
        )
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(title = "Track C", artist = "Artist C", artworkHash = null, isPlaying = true),
            cachedArt = null
        )
        coordinator.onArtworkReceived("hashC", artC)
        assertEquals("hashC", coordinator.uiState.value.history.first().artworkHash)
        assertEquals("hashC", effects.persistedHistorySnapshots.last().first().artworkHash)
        assertTrue(effects.savedThumbnails.any { it.first == "hashC" && it.second.contentEquals(artC) })
    }

    @Test
    fun syncsProfilesBidirectionallyAndUpdatesCodecLabelOnVideoLan() {
        val effects = FakeEffects()
        val coordinator = TvReceiverCoordinator(effects, { effects.elapsedNowMs }, { effects.wallNowMs })
        coordinator.onSessionActiveChanged("Phone A", true, LatencyProfile.MUSIC, 192, "Opus 20ms")

        coordinator.selectEqPreset(EqPreset.NIGHT_EQ)
        assertTrue(coordinator.uiState.value.nightModeDrcEnabled)
        assertEquals(EqPreset.NIGHT_EQ, effects.sentProfiles.last().eqPreset)

        coordinator.setNightDrcEnabled(false)
        coordinator.setLoudnessEnabled(true)
        assertFalse(coordinator.uiState.value.nightModeDrcEnabled)
        assertTrue(coordinator.uiState.value.loudnessEnabled)

        coordinator.setLatencyProfile(LatencyProfile.VIDEO)
        assertEquals("PCM 10ms", coordinator.uiState.value.diagnostics.codecName)
        assertEquals(AudioCodecMode.PCM_10MS, effects.sentProfiles.last().codec)

        // Older incoming revision from phone is rejected; higher revision accepted
        val stalePhoneRev = ProfileUpdatePayload(
            revision = 1L,
            origin = ProfileOrigin.SENDER,
            latencyProfile = LatencyProfile.MUSIC,
            codec = AudioCodecMode.OPUS_20MS,
            bitrateKbps = 128,
            eqPreset = EqPreset.ORIGINAL,
            nightModeDrcEnabled = false,
            loudnessEnabled = false
        )
        coordinator.onProfileUpdateReceived(stalePhoneRev)
        assertEquals(LatencyProfile.VIDEO, coordinator.uiState.value.latencyProfile)

        val newerPhoneRev = stalePhoneRev.copy(
            revision = effects.wallNowMs + 500L,
            bitrateKbps = 256,
            eqPreset = EqPreset.WARM_BASS
        )
        coordinator.onProfileUpdateReceived(newerPhoneRev)
        assertEquals(LatencyProfile.MUSIC, coordinator.uiState.value.latencyProfile)
        assertEquals(256, coordinator.uiState.value.diagnostics.bitrateKbps)
        assertEquals("Opus 20ms", coordinator.uiState.value.diagnostics.codecName)
        assertEquals(EqPreset.WARM_BASS, coordinator.uiState.value.eqPreset)
    }

    @Test
    fun usesAudibleFallbackWhenNowPlayingMissingAndThrottlesSpectrumAndTogglesSettings() {
        val effects = FakeEffects()
        val coordinator = TvReceiverCoordinator(effects, { effects.elapsedNowMs }, { effects.wallNowMs })
        coordinator.updateLocalDeviceInfo(true, "Android TV", "192.168.1.9", listOf("Reference Phone"))
        assertEquals("192.168.1.9", coordinator.uiState.value.lanIpAddress)

        coordinator.onSessionActiveChanged("Phone A", true, LatencyProfile.MUSIC, 192, "Opus 20ms")
        effects.audioRecentlyAudible = true

        // 3 minutes passed since input while playing via audible audio (nowPlaying == null) -> Ambient ON, Screen ON
        effects.elapsedNowMs += 130_000L
        coordinator.tickOneSecond()
        assertTrue(coordinator.uiState.value.isAmbientClock)
        assertTrue(coordinator.uiState.value.keepScreenOn)

        // Input wakes Ambient clock
        coordinator.notifyUserInput()
        assertFalse(coordinator.uiState.value.isAmbientClock)

        // Manual ambient mode, toggles, takeover, heartbeat & telemetry throttling
        coordinator.enableAmbientClockNow()
        assertTrue(coordinator.uiState.value.isAmbientClock)
        coordinator.togglePureOledBackground()
        assertTrue(coordinator.uiState.value.pureOledBackground)
        coordinator.toggleToslinkKeepAlive()
        assertFalse(coordinator.uiState.value.toslinkKeepAliveEnabled)
        coordinator.respondToTakeover(true)
        assertEquals(listOf(true), effects.takeoverResponses)
        coordinator.onHeartbeatUpdated(18L, "LAN TCP")
        assertEquals(18L, coordinator.uiState.value.diagnostics.rttMs)
        coordinator.onTakeoverPrompt("Second Phone", 7)
        assertEquals("Second Phone", coordinator.uiState.value.takeoverPrompt?.pendingDeviceName)
        coordinator.onTakeoverPrompt(null, 0)
        assertNull(coordinator.uiState.value.takeoverPrompt)

        val stats = JitterBufferStats(currentFillMs = 40, targetMs = 45, lateDrops = 1, concealedFrames = 2, underruns = 0, driftAdjustments = 3)
        val hb = coordinator.buildHeartbeatStats(stats)
        assertEquals(40, hb.jitterBufferMs)
        assertEquals("LAN TCP", hb.transportName)

        // First telemetry >= 65ms after 0 -> updates spectrum; immediate +10ms telemetry -> throttles spectrum while updating stats
        val bars1 = FloatArray(12) { 0.8f }
        coordinator.onTelemetry(stats, bars1, "c2.android.opus.decoder OK")
        assertEquals(0.8f, coordinator.uiState.value.spectrumBars[0], 0.001f)
        effects.elapsedNowMs += 10L
        val bars2 = FloatArray(12) { 0.2f }
        coordinator.onTelemetry(stats.copy(currentFillMs = 60), bars2, "c2.android.opus.decoder OK")
        assertEquals(0.8f, coordinator.uiState.value.spectrumBars[0], 0.001f)
        assertEquals(60, coordinator.uiState.value.diagnostics.jitterBufferMs)

        // Stop streaming -> resets buffer and enters 5min paused sleep
        effects.audioRecentlyAudible = false
        coordinator.onSessionActiveChanged(null, true, LatencyProfile.MUSIC, 0, "—")
        assertEquals(1, effects.resetCount)
        effects.elapsedNowMs += 310_000L
        coordinator.tickOneSecond()
        assertFalse(coordinator.uiState.value.keepScreenOn)

        // FGS type resolution checks
        assertEquals(0, ReceiverFgsTypeResolver.resolveTypes(true, sdkInt = 33))
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            ReceiverFgsTypeResolver.resolveTypes(hasBtPermission = false, sdkInt = 34)
        )
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            ReceiverFgsTypeResolver.resolveTypes(hasBtPermission = true, sdkInt = 34)
        )
    }

    @Test
    fun skipsTelemetryUiUpdatesInAmbientModeAndThrottlesVisibleSpectrumAndDiagnostics() {
        val effects = FakeEffects()
        val coordinator = TvReceiverCoordinator(effects, { effects.elapsedNowMs }, { effects.wallNowMs })
        coordinator.onSessionActiveChanged("Reference Phone", true, LatencyProfile.MUSIC, 192, "Opus 20ms")

        val baseStats = JitterBufferStats(currentFillMs = 50, targetMs = 160, lateDrops = 0, concealedFrames = 0, underruns = 0, driftAdjustments = 0)
        coordinator.onTelemetry(baseStats, FloatArray(12) { 0.4f }, "OK")
        assertEquals(50, coordinator.uiState.value.diagnostics.jitterBufferMs)
        assertEquals(0.4f, coordinator.uiState.value.spectrumBars[0], 0.001f)

        // While Ambient Clock is active, telemetry must NOT mutate _uiState at all
        coordinator.enableAmbientClockNow()
        effects.elapsedNowMs += 2_000L
        coordinator.onTelemetry(
            baseStats.copy(currentFillMs = 99, underruns = 5),
            FloatArray(12) { 0.9f },
            "OK"
        )
        assertEquals(50, coordinator.uiState.value.diagnostics.jitterBufferMs)
        assertEquals(0L, coordinator.uiState.value.diagnostics.underruns)
        assertEquals(0.4f, coordinator.uiState.value.spectrumBars[0], 0.001f)

        // Wake back to player UI -> first telemetry refreshes immediately, then spectrum throttles at ~100ms and minor diagnostics at ~450ms
        coordinator.notifyUserInput()
        coordinator.onTelemetry(baseStats.copy(currentFillMs = 54), FloatArray(12) { 0.75f }, "OK")
        assertEquals(0.75f, coordinator.uiState.value.spectrumBars[0], 0.001f)
        assertEquals(54, coordinator.uiState.value.diagnostics.jitterBufferMs)

        // +65ms later -> spectrum STILL throttled (< 100ms), minor fill delta (54 -> 58) STILL throttled (< 450ms)
        effects.elapsedNowMs += 65L
        coordinator.onTelemetry(baseStats.copy(currentFillMs = 58), FloatArray(12) { 0.2f }, "OK")
        assertEquals(0.75f, coordinator.uiState.value.spectrumBars[0], 0.001f)
        assertEquals(54, coordinator.uiState.value.diagnostics.jitterBufferMs)

        // +40ms more (total 105ms since 0.75f spectrum, still < 450ms since diag) -> spectrum updates, minor diag stays 54
        effects.elapsedNowMs += 40L
        coordinator.onTelemetry(baseStats.copy(currentFillMs = 58), FloatArray(12) { 0.35f }, "OK")
        assertEquals(0.35f, coordinator.uiState.value.spectrumBars[0], 0.001f)
        assertEquals(54, coordinator.uiState.value.diagnostics.jitterBufferMs)

        // Significant underrun change updates diagnostics immediately even before 450ms
        effects.elapsedNowMs += 10L
        coordinator.onTelemetry(baseStats.copy(currentFillMs = 58, underruns = 1), FloatArray(12) { 0.9f }, "OK")
        assertEquals(1L, coordinator.uiState.value.diagnostics.underruns)

        // +460ms elapsed -> routine diagnostics fill update passes through
        effects.elapsedNowMs += 460L
        coordinator.onTelemetry(baseStats.copy(currentFillMs = 61, underruns = 1), FloatArray(12) { 0.5f }, "OK")
        assertEquals(61, coordinator.uiState.value.diagnostics.jitterBufferMs)
    }

    @Test
    fun avoidsAutoAmbientDuringActiveVideoPlaybackUnlessManual() {
        val effects = FakeEffects()
        val coordinator = TvReceiverCoordinator(effects, { effects.elapsedNowMs }, { effects.wallNowMs })
        coordinator.onSessionActiveChanged("Reference Phone", true, LatencyProfile.VIDEO, 192, "PCM 10ms")
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(
                title = "YouTube Video",
                artist = "Creator",
                mediaKind = MediaKind.VIDEO,
                isPlaying = true
            ),
            cachedArt = null
        )

        // After 3 minutes idle during active VIDEO playback -> auto-ambient must NOT engage
        effects.elapsedNowMs += 180_000L
        coordinator.tickOneSecond()
        assertFalse(coordinator.uiState.value.isAmbientClock)
        assertTrue(coordinator.uiState.value.keepScreenOn)

        // Manual Ambient still engages when user explicitly requests it
        coordinator.enableAmbientClockNow()
        assertTrue(coordinator.uiState.value.isAmbientClock)
        coordinator.notifyUserInput()
        assertFalse(coordinator.uiState.value.isAmbientClock)

        // Switching to MUSIC allows normal 2-min auto-ambient
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(
                title = "Music Track",
                artist = "Band",
                mediaKind = MediaKind.MUSIC,
                isPlaying = true
            ),
            cachedArt = null
        )
        effects.elapsedNowMs += 130_000L
        coordinator.tickOneSecond()
        assertTrue(coordinator.uiState.value.isAmbientClock)
    }

    @Test
    fun preservesConcurrentRttAndCodecUpdatesDuringBackgroundTelemetryUpdates() {
        val effects = FakeEffects()
        val elapsedClock = AtomicLong(10_000L)
        val coordinator = TvReceiverCoordinator(effects, { elapsedClock.get() }, { effects.wallNowMs })
        coordinator.onSessionActiveChanged("Reference Phone", true, LatencyProfile.MUSIC, 192, "Opus 20ms")
        coordinator.onHeartbeatUpdated(12L, "LAN TCP")

        val iterations = 400
        val startGate = CountDownLatch(1)
        val doneGate = CountDownLatch(2)
        val audioExec = Executors.newSingleThreadExecutor()
        val mainExec = Executors.newSingleThreadExecutor()

        audioExec.execute {
            startGate.await()
            for (i in 1..iterations) {
                elapsedClock.addAndGet(500L)
                coordinator.onTelemetry(
                    JitterBufferStats(
                        currentFillMs = 40 + (i % 30),
                        targetMs = 50,
                        lateDrops = i.toLong(),
                        concealedFrames = 0L,
                        underruns = 0L,
                        driftAdjustments = 0L
                    ),
                    FloatArray(12) { (i % 10) * 0.1f },
                    "OK"
                )
            }
            doneGate.countDown()
        }

        mainExec.execute {
            startGate.await()
            for (i in 1..iterations) {
                coordinator.onHeartbeatUpdated(100L + i, "LAN TCP")
                if (i == iterations / 2) {
                    coordinator.onProfileUpdateReceived(
                        ProfileUpdatePayload(
                            revision = effects.wallNowMs + 999L,
                            origin = ProfileOrigin.SENDER,
                            latencyProfile = LatencyProfile.VIDEO,
                            codec = AudioCodecMode.PCM_10MS,
                            bitrateKbps = 256,
                            eqPreset = EqPreset.CLEAR_SPEECH,
                            nightModeDrcEnabled = false,
                            loudnessEnabled = false
                        )
                    )
                }
            }
            doneGate.countDown()
        }

        startGate.countDown()
        assertTrue(doneGate.await(10, TimeUnit.SECONDS))
        audioExec.shutdown()
        mainExec.shutdown()

        val diag = coordinator.uiState.value.diagnostics
        assertEquals(100L + iterations, diag.rttMs)
        assertEquals("PCM 10ms", diag.codecName)
        assertEquals(256, coordinator.uiState.value.bitrateKbps)
        assertEquals(com.ilya.tvstream.shared.protocol.AudioQualityPolicy.LOSSLESS_PCM_BITRATE_KBPS, diag.bitrateKbps)
        assertEquals("LAN TCP", diag.transportName)
        assertEquals(iterations.toLong(), diag.lateDrops)
    }

    @Test
    fun sendRemoteSeekCommandUpdatesUiPositionOptimisticallyAndClampsBounds() {
        val effects = FakeEffects()
        val coordinator = TvReceiverCoordinator(effects, { effects.elapsedNowMs }, { effects.wallNowMs })
        coordinator.onSessionActiveChanged("Reference Phone", true, LatencyProfile.MUSIC, 192, "Opus 20ms")
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(
                title = "Seek Track",
                artist = "Band",
                isPlaying = true,
                positionMs = 20_000L,
                durationMs = 120_000L,
                supportsSeek = true
            ),
            cachedArt = null
        )
        coordinator.enableAmbientClockNow()
        effects.elapsedNowMs += 2_500L

        coordinator.sendRemoteCommand(RemoteCommandPayload(RemoteAction.SEEK_TO, seekPositionMs = 75_000L))
        assertEquals(false, coordinator.uiState.value.isAmbientClock)
        assertEquals(75_000L, coordinator.uiState.value.nowPlaying?.positionMs)
        assertEquals(effects.elapsedNowMs, coordinator.uiState.value.nowPlaying?.updatedAtRealtimeMs)
        assertEquals(RemoteCommandPayload(RemoteAction.SEEK_TO, 75_000L), effects.sentCommands.last())

        coordinator.sendRemoteCommand(RemoteCommandPayload(RemoteAction.SEEK_TO, seekPositionMs = 999_000L))
        assertEquals(120_000L, coordinator.uiState.value.nowPlaying?.positionMs)

        coordinator.sendRemoteCommand(RemoteCommandPayload(RemoteAction.SEEK_TO, seekPositionMs = -500L))
        assertEquals(0L, coordinator.uiState.value.nowPlaying?.positionMs)

        // LIVE stream (durationMs == 0) clamps negative seek target >= 0 without redundant mediaStateUpdates
        val updatesBeforeLiveSeek = effects.mediaStateUpdates.size
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(title = "Live", artist = "Stream", isPlaying = true, durationMs = 0L, supportsSeek = false),
            cachedArt = null
        )
        val afterLiveTrack = effects.mediaStateUpdates.size
        assertTrue(afterLiveTrack > updatesBeforeLiveSeek)
        coordinator.sendRemoteCommand(RemoteCommandPayload(RemoteAction.SEEK_TO, seekPositionMs = -900L))
        assertEquals(RemoteCommandPayload(RemoteAction.SEEK_TO, 0L), effects.sentCommands.last())
        assertEquals(afterLiveTrack, effects.mediaStateUpdates.size)
    }

    @Test
    fun lyricsUpdatesOnlyWhenTrackKeyMatchesAndClearOnTrackSwitchOrDisconnect() {
        val effects = FakeEffects()
        val coordinator = TvReceiverCoordinator(effects, { effects.elapsedNowMs }, { effects.wallNowMs })
        coordinator.onSessionActiveChanged("Reference Phone", true, LatencyProfile.MUSIC, 192, "Opus 20ms")

        val trackA = NowPlayingPayload(
            packageName = "com.skiy.lane",
            title = "Song A",
            artist = "Artist A",
            album = "Album A",
            durationMs = 180_000L,
            isPlaying = true
        )
        coordinator.onNowPlayingReceived(trackA, cachedArt = null)

        val stale = LyricsPayload(
            trackKey = "other.pkg|Other|Artist|Album|180000",
            status = LyricsStatus.SYNCED,
            source = "LRCLIB",
            lines = listOf(LyricsLine(1_000L, "Stale line"))
        )
        coordinator.onLyricsReceived(stale)
        assertNull(coordinator.uiState.value.lyrics)

        val validA = LyricsPayload(
            trackKey = LrcParser.trackIdentityKey(trackA),
            status = LyricsStatus.SYNCED,
            source = "LRCLIB",
            lines = listOf(LyricsLine(2_000L, "Verse A1"), LyricsLine(8_000L, "Chorus A2"))
        )
        coordinator.onLyricsReceived(validA)
        assertEquals(validA, coordinator.uiState.value.lyrics)

        val trackB = trackA.copy(title = "Song B")
        coordinator.onNowPlayingReceived(trackB, cachedArt = null)
        assertNull(coordinator.uiState.value.lyrics)

        val validB = LyricsPayload(
            trackKey = LrcParser.trackIdentityKey(trackB),
            status = LyricsStatus.PLAIN,
            source = "Metadata",
            plainText = "Plain lyrics B"
        )
        coordinator.onLyricsReceived(validB)
        assertEquals(validB, coordinator.uiState.value.lyrics)

        coordinator.onSessionActiveChanged(null, false, LatencyProfile.MUSIC, 0, "-")
        assertNull(coordinator.uiState.value.lyrics)
    }

    @Test
    fun autoAmbientDisabledBlocksTwoMinuteClockWhilePreservingManualAndSleepRelease() {
        val effects = FakeEffects()
        val coordinator = TvReceiverCoordinator(effects, { effects.elapsedNowMs }, { effects.wallNowMs })
        coordinator.onSessionActiveChanged("Phone", true, LatencyProfile.MUSIC, 192, "Opus 20ms")
        coordinator.onNowPlayingReceived(
            NowPlayingPayload("Track", "Artist", mediaKind = MediaKind.MUSIC, isPlaying = true),
            cachedArt = null
        )

        coordinator.setAutoAmbientEnabled(false)
        assertFalse(coordinator.uiState.value.autoAmbientEnabled)

        // Advance > 2 min idle while music plays -> must NOT enter Ambient Clock
        effects.elapsedNowMs += 130_000L
        coordinator.tickOneSecond()
        assertFalse(coordinator.uiState.value.isAmbientClock)
        assertTrue(coordinator.uiState.value.keepScreenOn)

        // Manual OLED-clock still works immediately
        coordinator.enableAmbientClockNow()
        assertTrue(coordinator.uiState.value.isAmbientClock)
        coordinator.notifyUserInput()
        assertFalse(coordinator.uiState.value.isAmbientClock)

        // Pause >= 5 min -> releases WakeLock
        coordinator.onNowPlayingReceived(
            NowPlayingPayload("Track", "Artist", mediaKind = MediaKind.MUSIC, isPlaying = false),
            cachedArt = null
        )
        effects.elapsedNowMs += 310_000L
        coordinator.tickOneSecond()
        assertFalse(coordinator.uiState.value.keepScreenOn)
    }

    @Test
    fun selectBitrateKbpsUpdatesDiagnosticsAndSendsReceiverProfile() {
        val effects = FakeEffects()
        val coordinator = TvReceiverCoordinator(effects, { effects.elapsedNowMs }, { effects.wallNowMs })
        coordinator.onSessionActiveChanged("Phone", true, LatencyProfile.MUSIC, 192, "Opus 20ms")

        coordinator.selectBitrateKbps(256)
        assertEquals(256, coordinator.uiState.value.diagnostics.bitrateKbps)
        assertEquals(256, effects.sentProfiles.last().bitrateKbps)
        assertEquals(ProfileOrigin.RECEIVER, effects.sentProfiles.last().origin)

        coordinator.selectBitrateKbps(128)
        assertEquals(128, coordinator.uiState.value.diagnostics.bitrateKbps)
        assertEquals(128, effects.sentProfiles.last().bitrateKbps)
    }

    @Test
    fun dualModeVolumeSyncsStreamGainAndDetectsFixedSystemVolume() {
        val effects = FakeEffects()
        val coordinator = TvReceiverCoordinator(
            effects = effects,
            clockElapsedMs = { effects.elapsedNowMs },
            clockWallMs = { effects.wallNowMs },
            initialVolumeMode = TvVolumeMode.STREAM_GAIN,
            initialVolumePercent = 80,
            initialVolumeMuted = false
        )
        coordinator.onSessionActiveChanged("Phone", true, LatencyProfile.MUSIC, 192, "Opus 20ms")
        assertEquals(1, effects.sentVolumeControls.size)
        assertEquals(80, effects.sentVolumeControls.last().volumePercent)

        // Phone updates stream gain -> applies log scalar < 1f
        effects.wallNowMs += 100L
        coordinator.onVolumeControlReceived(
            VolumeControlPayload(
                revision = effects.wallNowMs,
                origin = ProfileOrigin.SENDER,
                mode = TvVolumeMode.STREAM_GAIN,
                volumePercent = 50,
                muted = false
            )
        )
        assertEquals(50, coordinator.uiState.value.volumePercent)
        assertTrue(effects.streamGains.last() in 0.04f..0.10f)

        // Switching to SYSTEM mode on a fixed-volume TV resets stream gain to 1f and surfaces fixed flag
        effects.systemVolumeState = SystemVolumeState(effectivePercent = 100, muted = false, isFixed = true)
        effects.wallNowMs += 100L
        coordinator.setVolumeMode(TvVolumeMode.SYSTEM)
        assertEquals(TvVolumeMode.SYSTEM, coordinator.uiState.value.volumeMode)
        assertTrue(coordinator.uiState.value.systemVolumeFixed)
        assertEquals(1f, effects.streamGains.last(), 0.001f)
        assertTrue(effects.sentVolumeControls.last().systemVolumeFixed)

        // Restore 20% STREAM_GAIN on TV; reconnect mode-only sync with phone default 100% must NEVER overwrite 20%
        effects.wallNowMs += 100L
        coordinator.setVolumeMode(TvVolumeMode.STREAM_GAIN)
        effects.wallNowMs += 100L
        coordinator.setVolumePercent(20)
        assertEquals(20, coordinator.uiState.value.volumePercent)
        val sentBeforeReconnect = effects.sentVolumeControls.size
        effects.wallNowMs += 100L
        coordinator.onVolumeControlReceived(
            VolumeControlPayload(
                revision = effects.wallNowMs,
                origin = ProfileOrigin.SENDER,
                mode = TvVolumeMode.STREAM_GAIN,
                volumePercent = 100,
                muted = true,
                applyVolumeLevel = false
            )
        )
        assertEquals(20, coordinator.uiState.value.volumePercent)
        assertFalse(coordinator.uiState.value.volumeMuted)
        assertTrue(effects.sentVolumeControls.size > sentBeforeReconnect)
        assertEquals(20, effects.sentVolumeControls.last().volumePercent)
    }

    @Test
    fun buffersEarlyLyricsBeforeNowPlayingAndPreservesOnLateMetadataRefinement() {
        val effects = FakeEffects()
        val coordinator = TvReceiverCoordinator(effects, { effects.elapsedNowMs }, { effects.wallNowMs })
        coordinator.onSessionActiveChanged("Phone", true, LatencyProfile.MUSIC, 192, "Opus 20ms")

        val earlyNp = NowPlayingPayload(
            packageName = "com.skiy.lane",
            title = "Hooked Up",
            artist = "Jamiroquai",
            album = "",
            durationMs = 0L,
            isPlaying = true
        )
        val earlyLyrics = LyricsPayload(
            trackKey = LrcParser.trackIdentityKey(earlyNp),
            status = LyricsStatus.SYNCED,
            source = "LRCLIB",
            lines = listOf(LyricsLine(1_000L, "Line 1"), LyricsLine(4_000L, "Line 2"))
        )

        // LYRICS_UPDATE arrives before NOW_PLAYING -> held safely without showing on empty track
        coordinator.onLyricsReceived(earlyLyrics)
        assertNull(coordinator.uiState.value.lyrics)

        // NOW_PLAYING arrives with initial metadata -> buffered lyrics attach immediately
        coordinator.onNowPlayingReceived(earlyNp, cachedArt = null)
        assertEquals(earlyLyrics, coordinator.uiState.value.lyrics)

        // Later NOW_PLAYING refines album and durationMs -> lyrics remain attached
        coordinator.onNowPlayingReceived(
            earlyNp.copy(album = "Emergency on Planet Earth", durationMs = 276_000L),
            cachedArt = null
        )
        assertEquals(earlyLyrics, coordinator.uiState.value.lyrics)

        // Genuine track switch clears old lyrics
        coordinator.onNowPlayingReceived(
            earlyNp.copy(title = "Space Cowboy", album = "Return of the Space Cowboy", durationMs = 385_000L),
            cachedArt = null
        )
        assertNull(coordinator.uiState.value.lyrics)
    }

    @Test
    fun propagatesAudioTrackLatencyToDiagnosticsHeartbeatAndHandlesLyricsOffset() {
        val effects = FakeEffects()
        val coordinator = TvReceiverCoordinator(effects, { effects.elapsedNowMs }, { effects.wallNowMs })
        coordinator.onSessionActiveChanged("Phone", true, LatencyProfile.MUSIC, 192, "Opus 20ms")

        val stats = JitterBufferStats(currentFillMs = 160, targetMs = 160, lateDrops = 0L, concealedFrames = 0L, underruns = 0L, driftAdjustments = 0L)
        coordinator.onTelemetry(stats, FloatArray(12), "OK", audioTrackLatencyMs = 96)
        assertEquals(96, coordinator.uiState.value.diagnostics.audioTrackLatencyMs)
        val hb = coordinator.buildHeartbeatStats(stats, audioTrackLatencyMs = 96)
        assertEquals(96, hb.audioTrackLatencyMs)

        val np = NowPlayingPayload("Song", "Artist", isPlaying = true, durationMs = 120_000L)
        coordinator.onNowPlayingReceived(np, cachedArt = null)
        coordinator.onLyricsReceived(
            LyricsPayload(
                trackKey = LrcParser.trackIdentityKey(np),
                status = LyricsStatus.SYNCED,
                lines = listOf(LyricsLine(2_000L, "Line"))
            )
        )
        coordinator.adjustLyricsOffsetMs(-500L)
        assertEquals(-500L, coordinator.uiState.value.lyricsOffsetMs)
        coordinator.adjustLyricsOffsetMs(1_000L)
        assertEquals(500L, coordinator.uiState.value.lyricsOffsetMs)
        coordinator.resetLyricsOffsetMs()
        assertEquals(0L, coordinator.uiState.value.lyricsOffsetMs)

        // Track change resets manual lyrics offset to 0
        coordinator.adjustLyricsOffsetMs(500L)
        coordinator.onNowPlayingReceived(np.copy(title = "Other Song"), cachedArt = null)
        assertEquals(0L, coordinator.uiState.value.lyricsOffsetMs)
    }

    @Test
    fun losslessBitratePreferenceSelectsPcmLosslessOnLanAndFallsBackToOpus256OnBt() {
        val effects = FakeEffects()
        val coordinator = TvReceiverCoordinator(effects, { effects.elapsedNowMs }, { effects.wallNowMs })
        val losslessKbps = com.ilya.tvstream.shared.protocol.AudioQualityPolicy.LOSSLESS_PCM_BITRATE_KBPS

        // Connected over LAN + Music -> selecting 1536 activates PCM_20MS (PCM Lossless)
        coordinator.onSessionActiveChanged("Phone", isLan = true, LatencyProfile.MUSIC, 192, "Opus 20ms")
        effects.wallNowMs += 100L
        coordinator.selectBitrateKbps(losslessKbps)

        assertEquals(losslessKbps, coordinator.uiState.value.bitrateKbps)
        assertEquals(losslessKbps, coordinator.uiState.value.diagnostics.bitrateKbps)
        assertEquals("PCM 20ms", coordinator.uiState.value.diagnostics.codecName)
        assertEquals(AudioCodecMode.PCM_20MS, effects.sentProfiles.last().codec)
        assertEquals(losslessKbps, effects.sentProfiles.last().bitrateKbps)

        // Switching to Bluetooth RFCOMM keeps preference 1536 while active transport falls back to Opus 256k
        coordinator.onSessionActiveChanged("Phone", isLan = false, LatencyProfile.MUSIC, losslessKbps, "Opus 20ms")
        assertEquals(losslessKbps, coordinator.uiState.value.bitrateKbps)
        assertEquals(256, coordinator.uiState.value.diagnostics.bitrateKbps)
        assertEquals("Opus 20ms", coordinator.uiState.value.diagnostics.codecName)
    }

    @Test
    fun returnAudioToPhoneExitsAmbientClockAndDisconnectsActiveSession() {
        val effects = FakeEffects()
        val coordinator = TvReceiverCoordinator(effects, { effects.elapsedNowMs }, { effects.wallNowMs })
        coordinator.onSessionActiveChanged("Phone", isLan = true, LatencyProfile.MUSIC, 192, "Opus 20ms")
        coordinator.enableAmbientClockNow()
        assertTrue(coordinator.uiState.value.isAmbientClock)

        effects.elapsedNowMs += 5_000L
        coordinator.returnAudioToPhone()

        assertEquals(1, effects.disconnectSessionCount)
        assertFalse(coordinator.uiState.value.isAmbientClock)
    }

    @Test
    fun pcm10msAndPcm20msReportLossless1536BitrateAcrossSessionProfileAndRemoteUpdate() {
        val effects = FakeEffects()
        val coordinator = TvReceiverCoordinator(effects, { effects.elapsedNowMs }, { effects.wallNowMs })
        val losslessKbps = com.ilya.tvstream.shared.protocol.AudioQualityPolicy.LOSSLESS_PCM_BITRATE_KBPS

        coordinator.onSessionActiveChanged("Phone", isLan = true, LatencyProfile.VIDEO, losslessKbps, "PCM 10ms")
        assertEquals("PCM 10ms", coordinator.uiState.value.diagnostics.codecName)
        assertEquals(losslessKbps, coordinator.uiState.value.diagnostics.bitrateKbps)

        coordinator.onSessionActiveChanged("Phone", isLan = true, LatencyProfile.VIDEO, 192, "Opus 20ms")
        coordinator.selectBitrateKbps(losslessKbps)
        assertEquals("PCM 10ms", coordinator.uiState.value.diagnostics.codecName)
        assertEquals(losslessKbps, coordinator.uiState.value.diagnostics.bitrateKbps)

        effects.wallNowMs += 500L
        coordinator.onProfileUpdateReceived(
            ProfileUpdatePayload(
                revision = effects.wallNowMs + 1_000L,
                origin = ProfileOrigin.SENDER,
                latencyProfile = LatencyProfile.VIDEO,
                codec = AudioCodecMode.PCM_10MS,
                bitrateKbps = 192,
                eqPreset = EqPreset.WARM_BASS,
                nightModeDrcEnabled = false,
                loudnessEnabled = false
            )
        )
        assertEquals("PCM 10ms", coordinator.uiState.value.diagnostics.codecName)
        assertEquals(losslessKbps, coordinator.uiState.value.diagnostics.bitrateKbps)

        // Unsupported bitrate in incoming profile update keeps prev.bitrateKbps=1536 and resolves codec from prefRate
        coordinator.onSessionActiveChanged("Phone", isLan = true, LatencyProfile.MUSIC, losslessKbps, "PCM 20ms")
        effects.wallNowMs += 500L
        coordinator.onProfileUpdateReceived(
            ProfileUpdatePayload(
                revision = effects.wallNowMs + 1_500L,
                origin = ProfileOrigin.SENDER,
                latencyProfile = LatencyProfile.MUSIC,
                codec = AudioCodecMode.OPUS_20MS,
                bitrateKbps = 320,
                eqPreset = EqPreset.ORIGINAL,
                nightModeDrcEnabled = false,
                loudnessEnabled = false
            )
        )
        assertEquals(losslessKbps, coordinator.uiState.value.bitrateKbps)
        assertEquals("PCM 20ms", coordinator.uiState.value.diagnostics.codecName)
        assertEquals(losslessKbps, coordinator.uiState.value.diagnostics.bitrateKbps)
    }

    @Test
    fun retainsPreviousArtworkDuringShortDebounceAndClearsOnlyOnTimeoutOrStaleIgnore() {
        val effects = FakeEffects()
        val coordinator = TvReceiverCoordinator(effects, { effects.elapsedNowMs }, { effects.wallNowMs })
        coordinator.onSessionActiveChanged("Phone A", true, LatencyProfile.MUSIC, 192, "Opus 20ms")

        val artA = byteArrayOf(1, 2, 3)
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(title = "Track 1", artist = "Artist 1", artworkHash = "hashA", isPlaying = true),
            cachedArt = artA
        )
        assertTrue(artA.contentEquals(coordinator.uiState.value.artworkBytes))

        // Skip to Track 2 without cached art -> holds artA and schedules 350ms timeout for hashB
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(title = "Track 2", artist = "Artist 2", artworkHash = "hashB", isPlaying = true),
            cachedArt = null
        )
        assertTrue(artA.contentEquals(coordinator.uiState.value.artworkBytes))
        assertEquals(listOf("hashB" to TvReceiverCoordinator.ARTWORK_CLEAR_DEBOUNCE_MS), effects.scheduledArtworkTimeouts)

        // Duplicate progress update for hashB must NOT reset/reschedule the debounce countdown
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(title = "Track 2", artist = "Artist 2", artworkHash = "hashB", positionMs = 1_500L, isPlaying = true),
            cachedArt = null
        )
        assertEquals(1, effects.scheduledArtworkTimeouts.size)

        // Stale timeout for hashA is ignored
        coordinator.onPendingArtworkTimeout("hashA")
        assertTrue(artA.contentEquals(coordinator.uiState.value.artworkBytes))

        // Rapid skip to Track 3 (hashC) replaces pending hash -> stale timeout for hashB is ignored
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(title = "Track 3", artist = "Artist 3", artworkHash = "hashC", isPlaying = true),
            cachedArt = null
        )
        assertEquals("hashC", effects.scheduledArtworkTimeouts.last().first)
        coordinator.onPendingArtworkTimeout("hashB")
        assertTrue(artA.contentEquals(coordinator.uiState.value.artworkBytes))

        // Active timeout for hashC clears artworkBytes
        coordinator.onPendingArtworkTimeout("hashC")
        assertNull(coordinator.uiState.value.artworkBytes)
        assertNull(effects.mediaStateUpdates.last().third)

        // If Track 4 has artD, then Track 5 arrives with artworkHash=null -> clears immediately with cancellation
        val artD = byteArrayOf(7, 8, 9)
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(title = "Track 4", artist = "Artist 4", artworkHash = "hashD", isPlaying = true),
            cachedArt = artD
        )
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(title = "Track 5", artist = "Artist 5", artworkHash = null, isPlaying = true),
            cachedArt = null
        )
        assertNull(coordinator.uiState.value.artworkBytes)
    }

    @Test
    fun doesNotLeakPreviousArtworkToMediaSessionWhileNewArtworkIsPending() {
        val effects = FakeEffects()
        val coordinator = TvReceiverCoordinator(effects, { effects.elapsedNowMs }, { effects.wallNowMs })
        coordinator.onSessionActiveChanged("Phone A", true, LatencyProfile.MUSIC, 192, "Opus 20ms")

        val artA = byteArrayOf(1, 2, 3, 4)
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(title = "Track 1", artist = "Artist 1", artworkHash = "hashA", isPlaying = true),
            cachedArt = artA
        )
        assertTrue(artA.contentEquals(effects.mediaStateUpdates.last().third))

        // Skip to Track 2 while artB is still arriving -> UI keeps artA debounce, MediaSession update must NOT bind artA to Track 2
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(title = "Track 2", artist = "Artist 2", artworkHash = "hashB", isPlaying = true),
            cachedArt = null
        )
        assertTrue(artA.contentEquals(coordinator.uiState.value.artworkBytes))
        assertNull(effects.mediaStateUpdates.last().third)
        assertTrue(effects.mediaStateDeferredFlags.last())

        // Incoming artB cancels defer and passes artB for single MediaSession publish
        val artB = byteArrayOf(5, 6, 7, 8)
        coordinator.onArtworkReceived("hashB", artB)
        assertTrue(artB.contentEquals(effects.mediaStateUpdates.last().third))
        assertFalse(effects.mediaStateDeferredFlags.last())

        // Initial startup Track 3 (when cur.artworkBytes == null) ALSO defers until art arrives or timeout expires
        val effectsFresh = FakeEffects()
        val freshCoordinator = TvReceiverCoordinator(effectsFresh, { effectsFresh.elapsedNowMs }, { effectsFresh.wallNowMs })
        freshCoordinator.onSessionActiveChanged("Phone A", true, LatencyProfile.MUSIC, 192, "Opus 20ms")
        freshCoordinator.onNowPlayingReceived(
            NowPlayingPayload(title = "Track 3", artist = "Artist 3", artworkHash = "hashC", isPlaying = true),
            cachedArt = null
        )
        assertTrue(effectsFresh.mediaStateDeferredFlags.last())
        assertEquals(listOf("hashC" to TvReceiverCoordinator.ARTWORK_CLEAR_DEBOUNCE_MS), effectsFresh.scheduledArtworkTimeouts)
        freshCoordinator.onPendingArtworkTimeout("hashC")
        assertFalse(effectsFresh.mediaStateDeferredFlags.last())
        assertNull(effectsFresh.mediaStateUpdates.last().third)
    }

    @Test
    fun localSeekHoldsTargetAgainstStaleIncomingPositionsUntilConfirmedOrExpired() {
        val effects = FakeEffects()
        val coordinator = TvReceiverCoordinator(effects, { effects.elapsedNowMs }, { effects.wallNowMs })
        coordinator.onSessionActiveChanged("Phone A", true, LatencyProfile.MUSIC, 192, "Opus 20ms")

        effects.elapsedNowMs = 10_000L
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(
                title = "Track 1",
                artist = "Artist 1",
                durationMs = 240_000L,
                positionMs = 30_000L,
                isPlaying = true,
                updatedAtRealtimeMs = 10_000L,
                supportsSeek = true
            ),
            cachedArt = null
        )

        // Issue local SEEK_TO(120_000L) at t=10_500 -> optimistic update + 1500ms hold window
        effects.elapsedNowMs = 10_500L
        coordinator.sendRemoteCommand(RemoteCommandPayload(RemoteAction.SEEK_TO, seekPositionMs = 120_000L))
        assertEquals(120_000L, coordinator.uiState.value.nowPlaying?.positionMs)
        assertEquals(10_500L, coordinator.uiState.value.nowPlaying?.updatedAtRealtimeMs)

        // Pre-seek / STATE_BUFFERING update at old position (30_700L -> far > 4500L) at t=10_700 must NOT roll back positionMs,
        // yet still updates isPlaying=false / metadata and passes held nowPlaying to onSessionMediaStateChanged!
        effects.elapsedNowMs = 10_700L
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(
                title = "Track 1",
                artist = "Artist 1",
                album = "Live Album",
                durationMs = 240_000L,
                positionMs = 30_700L,
                isPlaying = false,
                updatedAtRealtimeMs = 10_700L,
                supportsSeek = true
            ),
            cachedArt = null
        )
        val heldNp = coordinator.uiState.value.nowPlaying!!
        assertEquals("Held seek position must not bounce back to old pre-seek 30_700ms", 120_000L, heldNp.positionMs)
        assertFalse("Playback state update (isPlaying=false) must still apply during hold", heldNp.isPlaying)
        assertEquals("Live Album", heldNp.album)
        assertEquals(120_000L, effects.mediaStateUpdates.last().second?.positionMs)

        // Near-target confirmation (121_200L -> diff <= 4500L) updates position and clears hold
        effects.elapsedNowMs = 10_900L
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(
                title = "Track 1",
                artist = "Artist 1",
                durationMs = 240_000L,
                positionMs = 121_200L,
                isPlaying = true,
                updatedAtRealtimeMs = 10_900L,
                supportsSeek = true
            ),
            cachedArt = null
        )
        assertEquals(121_200L, coordinator.uiState.value.nowPlaying?.positionMs)
        assertTrue(coordinator.uiState.value.nowPlaying?.isPlaying == true)

        // Once hold was cleared on confirmation, a genuine phone-initiated seek back to 50_000L is accepted immediately
        effects.elapsedNowMs = 11_000L
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(
                title = "Track 1",
                artist = "Artist 1",
                durationMs = 240_000L,
                positionMs = 50_000L,
                isPlaying = true,
                updatedAtRealtimeMs = 11_000L,
                supportsSeek = true
            ),
            cachedArt = null
        )
        assertEquals(50_000L, coordinator.uiState.value.nowPlaying?.positionMs)

        // Hold expiry (> 1500ms): seek to 180_000 at t=12_000, wait until t=13_600 -> rejected update to 60_000 accepted
        effects.elapsedNowMs = 12_000L
        coordinator.sendRemoteCommand(RemoteCommandPayload(RemoteAction.SEEK_TO, seekPositionMs = 180_000L))
        assertEquals(180_000L, coordinator.uiState.value.nowPlaying?.positionMs)
        effects.elapsedNowMs = 13_600L
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(
                title = "Track 1",
                artist = "Artist 1",
                durationMs = 240_000L,
                positionMs = 60_000L,
                isPlaying = true,
                updatedAtRealtimeMs = 13_600L,
                supportsSeek = true
            ),
            cachedArt = null
        )
        assertEquals(60_000L, coordinator.uiState.value.nowPlaying?.positionMs)

        // Track switch clears hold immediately even within 1500ms window
        effects.elapsedNowMs = 14_000L
        coordinator.sendRemoteCommand(RemoteCommandPayload(RemoteAction.SEEK_TO, seekPositionMs = 200_000L))
        effects.elapsedNowMs = 14_200L
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(
                title = "Track 2",
                artist = "Artist 2",
                durationMs = 180_000L,
                positionMs = 1_000L,
                isPlaying = true,
                updatedAtRealtimeMs = 14_200L,
                supportsSeek = true
            ),
            cachedArt = null
        )
        assertEquals("Track 2", coordinator.uiState.value.nowPlaying?.title)
        assertEquals(1_000L, coordinator.uiState.value.nowPlaying?.positionMs)
    }

    @Test
    fun deferredStartupRestorePreservesPriorDiskHistoryWhenEarlyTrackArrivesBeforeLoadCompletes() {
        val effects = FakeEffects()
        val coordinator = TvReceiverCoordinator(
            effects = effects,
            clockElapsedMs = { effects.elapsedNowMs },
            clockWallMs = { effects.wallNowMs },
            deferHistoryPersistUntilRestored = true
        )
        coordinator.onSessionActiveChanged("Phone A", true, LatencyProfile.MUSIC, 192, "Opus 20ms")

        // Phone connects and sends a track BEFORE disk history load finishes
        effects.wallNowMs = 2_000_000L
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(title = "New Startup Track", artist = "New Artist", artworkHash = "hNew", isPlaying = true),
            cachedArt = byteArrayOf(7, 8)
        )
        assertEquals(1, coordinator.uiState.value.history.size)
        assertTrue(
            "Must NOT overwrite history.json with [New Startup Track] before disk restore completes",
            effects.persistedHistorySnapshots.isEmpty()
        )

        // Disk load finishes with 2 older tracks -> merges and persists combined history
        val diskTracks = listOf(
            com.ilya.tvstream.receiver.service.HistoryEntry("Old 1", "A1", "Spotify", MediaKind.MUSIC, 1_500_000L, "hOld1"),
            com.ilya.tvstream.receiver.service.HistoryEntry("Old 2", "A2", "Spotify", MediaKind.MUSIC, 1_000_000L, "hOld2")
        )
        coordinator.restoreHistory(diskTracks)
        assertEquals(listOf("New Startup Track", "Old 1", "Old 2"), coordinator.uiState.value.history.map { it.title })
        assertEquals(1, effects.persistedHistorySnapshots.size)
        assertEquals(listOf("New Startup Track", "Old 1", "Old 2"), effects.persistedHistorySnapshots.single().map { it.title })

        // Subsequent track persists immediately now that startup restore completed
        effects.wallNowMs = 2_100_000L
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(title = "Later Track", artist = "Later Artist", artworkHash = "hLater", isPlaying = true),
            cachedArt = null
        )
        assertEquals(2, effects.persistedHistorySnapshots.size)
        assertEquals("Later Track", effects.persistedHistorySnapshots.last().first().title)
    }

    @Test
    fun thumbnailResavedAfterFiftyArtlessTracksEvictPreviousHashFromHistory() {
        val effects = FakeEffects()
        val coordinator = TvReceiverCoordinator(effects, { effects.elapsedNowMs }, { effects.wallNowMs })
        coordinator.onSessionActiveChanged("Phone A", true, LatencyProfile.MUSIC, 192, "Opus 20ms")

        val artA = byteArrayOf(10, 20, 30)
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(title = "Cover Track", artist = "Artist A", artworkHash = "hashA", isPlaying = true),
            cachedArt = artA
        )
        assertEquals(1, effects.savedThumbnails.count { it.first == "hashA" })

        // 50 artless tracks evict "Cover Track" from the 50-item history (causing disk pruning of hashA.jpg)
        for (i in 1..50) {
            effects.wallNowMs += 1_000L
            coordinator.onNowPlayingReceived(
                NowPlayingPayload(title = "NoArt $i", artist = "Artist $i", artworkHash = null, isPlaying = true),
                cachedArt = null
            )
        }
        assertTrue(coordinator.uiState.value.history.none { it.artworkHash == "hashA" })

        // Playing "Cover Track" again must re-trigger saveHistoryThumbnail for hashA even though lastSavedThumbHash was hashA
        effects.wallNowMs += 1_000L
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(title = "Cover Track", artist = "Artist A", artworkHash = "hashA", isPlaying = true),
            cachedArt = artA
        )
        assertEquals(2, effects.savedThumbnails.count { it.first == "hashA" })
    }

    @Test
    fun syncsCustomEqVideoOffsetRemoteSleepAmbientAndLyricsFontSizeCleanly() {
        val effects = FakeEffects()
        var lastOffsetConfigured = 0
        val syncingEffects = object : TvCoordinatorEffects by effects {
            override fun configureAudio(
                profile: LatencyProfile,
                isLanTransport: Boolean,
                dspConfig: DspConfig,
                videoSyncOffsetMs: Int
            ) {
                lastOffsetConfigured = videoSyncOffsetMs
                effects.configureAudio(profile, isLanTransport, dspConfig)
            }
        }
        val coordinator = TvReceiverCoordinator(syncingEffects, { effects.elapsedNowMs }, { effects.wallNowMs })
        coordinator.onSessionActiveChanged("Phone", true, LatencyProfile.VIDEO, 1536, "PCM 10ms")

        effects.wallNowMs += 200L
        coordinator.onProfileUpdateReceived(
            ProfileUpdatePayload(
                revision = effects.wallNowMs + 500L,
                origin = ProfileOrigin.SENDER,
                latencyProfile = LatencyProfile.VIDEO,
                codec = AudioCodecMode.PCM_10MS,
                bitrateKbps = 1536,
                eqPreset = EqPreset.ORIGINAL,
                nightModeDrcEnabled = false,
                loudnessEnabled = true,
                customEqEnabled = true,
                customEqBandsDb = listOf(5f, 1.5f, 0f, 3f, 7.5f),
                videoSyncOffsetMs = 95
            )
        )
        assertTrue(coordinator.uiState.value.customEqEnabled)
        assertEquals(listOf(5f, 1.5f, 0f, 3f, 7.5f), coordinator.uiState.value.customEqBandsDb)
        assertEquals(95, coordinator.uiState.value.videoSyncOffsetMs)
        assertEquals(95, lastOffsetConfigured)
        assertTrue(effects.configuredAudio.last().third.customEqEnabled)

        // Switching to a preset keeps saved custom bands and syncs back to sender
        effects.wallNowMs += 200L
        coordinator.selectEqPreset(EqPreset.CLEAR_SPEECH)
        assertFalse(coordinator.uiState.value.customEqEnabled)
        assertEquals(listOf(5f, 1.5f, 0f, 3f, 7.5f), coordinator.uiState.value.customEqBandsDb)
        assertFalse(effects.sentProfiles.last().customEqEnabled)

        effects.wallNowMs += 200L
        coordinator.selectCustomEq()
        assertTrue(coordinator.uiState.value.customEqEnabled)
        assertTrue(effects.sentProfiles.last().customEqEnabled)
        assertEquals(listOf(5f, 1.5f, 0f, 3f, 7.5f), effects.sentProfiles.last().customEqBandsDb)

        // Remote heartbeat commands from phone handle OLED & sleep with monotonic deduplication
        coordinator.onRemoteHeartbeatCommands(
            HeartbeatPayload(
                clientTimeMs = effects.wallNowMs,
                tvAmbientCommandSeq = 1L,
                tvAmbientCommandActive = true,
                tvSleepCommandSeq = 1L,
                tvSleepCommandMinutes = 30
            )
        )
        assertTrue(coordinator.uiState.value.isAmbientClock)
        assertEquals(30, coordinator.uiState.value.sleepTimerMinutes)
        assertEquals(1800, coordinator.uiState.value.sleepRemainingSec)

        // Duplicate seq=1 after user locally disabled ambient must NOT re-trigger
        coordinator.notifyUserInput()
        assertFalse(coordinator.uiState.value.isAmbientClock)
        coordinator.onRemoteHeartbeatCommands(
            HeartbeatPayload(
                clientTimeMs = effects.wallNowMs,
                tvAmbientCommandSeq = 1L,
                tvAmbientCommandActive = true
            )
        )
        assertFalse(coordinator.uiState.value.isAmbientClock)

        // Lyrics font size cycles / sets cleanly
        coordinator.setLyricsFontSize(com.ilya.tvstream.receiver.service.LyricsFontSize.LARGE)
        assertEquals(com.ilya.tvstream.receiver.service.LyricsFontSize.LARGE, coordinator.uiState.value.lyricsFontSize)

        // Mono, L-R Balance & Auto-Leveler apply to DSP, sync bidirectionally and persist cleanly
        effects.wallNowMs += 200L
        coordinator.setMonoEnabled(true)
        coordinator.stepBalance(-0.5f)
        coordinator.setAutoLevelerEnabled(true)

        assertTrue(coordinator.uiState.value.monoEnabled)
        assertEquals(-0.5f, coordinator.uiState.value.balance, 0.001f)
        assertTrue(coordinator.uiState.value.autoLevelerEnabled)
        assertTrue(effects.configuredAudio.last().third.monoEnabled)
        assertEquals(-0.5f, effects.configuredAudio.last().third.balance, 0.001f)
        assertTrue(effects.configuredAudio.last().third.autoLevelerEnabled)
        assertTrue(effects.sentProfiles.last().monoEnabled)
        assertEquals(-0.5f, effects.sentProfiles.last().balance, 0.001f)
        assertTrue(effects.sentProfiles.last().autoLevelerEnabled)

        // Reset balance to center
        coordinator.stepBalance(0f, resetToCenter = true)
        assertEquals(0f, coordinator.uiState.value.balance, 0.001f)
    }

    @Test
    fun connectAfterExtendedIdleGrantsFullTwoMinutesBeforeAutoAmbient() {
        val effects = FakeEffects()
        val coordinator = TvReceiverCoordinator(effects, { effects.elapsedNowMs }, { effects.wallNowMs })

        // TV sits open on idle screen > 2 minutes before phone connects
        effects.elapsedNowMs += 130_000L
        coordinator.tickOneSecond()
        assertFalse(coordinator.uiState.value.isConnected)
        assertFalse(coordinator.uiState.value.isAmbientClock)
        assertTrue(coordinator.uiState.value.keepScreenOn)

        // Phone connects and starts music -> immediate tick MUST NOT enter OLED clock
        coordinator.onSessionActiveChanged("Reference Phone", isLan = true, LatencyProfile.MUSIC, 192, "Opus 20ms")
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(title = "Song", artist = "Band", mediaKind = MediaKind.MUSIC, isPlaying = true),
            cachedArt = null
        )
        effects.elapsedNowMs += 1_000L
        coordinator.tickOneSecond()
        assertFalse(
            "Stream start after >2m idle must open player, not OLED clock immediately",
            coordinator.uiState.value.isAmbientClock
        )
        assertTrue(coordinator.uiState.value.keepScreenOn)

        // Gives a full 2 minutes (120s) from connect time
        effects.elapsedNowMs += 118_000L // total 119s since connect
        coordinator.tickOneSecond()
        assertFalse(coordinator.uiState.value.isAmbientClock)

        effects.elapsedNowMs += 1_000L // total 120s since connect
        coordinator.tickOneSecond()
        assertTrue(coordinator.uiState.value.isAmbientClock)
    }

    @Test
    fun connectClearsStaleAmbientAndWakeReleaseUnlessManuallyRequested() {
        val effects = FakeEffects()
        val coordinator = TvReceiverCoordinator(effects, { effects.elapsedNowMs }, { effects.wallNowMs })

        // 1) Idle > 5 min releases keepScreenOn; connecting immediately restores keepScreenOn without OLED
        effects.elapsedNowMs += 310_000L
        coordinator.tickOneSecond()
        assertFalse(coordinator.uiState.value.keepScreenOn)

        coordinator.onSessionActiveChanged("Phone", isLan = true, LatencyProfile.MUSIC, 192, "Opus 20ms")
        assertTrue(coordinator.uiState.value.keepScreenOn)
        assertFalse(coordinator.uiState.value.isAmbientClock)
        effects.elapsedNowMs += 1_000L
        coordinator.tickOneSecond()
        assertTrue(coordinator.uiState.value.keepScreenOn)
        assertFalse(coordinator.uiState.value.isAmbientClock)

        // 2) Auto-ambient active -> disconnect -> immediate reconnect before tickOneSecond() must NOT retain stale isAmbientClock
        effects.elapsedNowMs += 120_000L
        coordinator.tickOneSecond()
        assertTrue(coordinator.uiState.value.isAmbientClock)
        coordinator.onSessionActiveChanged(null, isLan = true, LatencyProfile.MUSIC, 0, "-")
        assertFalse(coordinator.uiState.value.isAmbientClock)

        coordinator.onSessionActiveChanged("Phone", isLan = true, LatencyProfile.MUSIC, 192, "Opus 20ms")
        assertFalse(coordinator.uiState.value.isAmbientClock)
        effects.elapsedNowMs += 1_000L
        coordinator.tickOneSecond()
        assertFalse(coordinator.uiState.value.isAmbientClock)

        // 3) Explicit manual ambient requested before connect IS preserved
        coordinator.onSessionActiveChanged(null, isLan = false, LatencyProfile.MUSIC, 0, "-")
        coordinator.enableAmbientClockNow()
        assertTrue(coordinator.uiState.value.isAmbientClock)
        coordinator.onSessionActiveChanged("Phone", isLan = true, LatencyProfile.MUSIC, 192, "Opus 20ms")
        assertTrue(coordinator.uiState.value.isAmbientClock)
    }

    @Test
    fun btToLanHandoverInsideActiveSessionPreservesAmbientTimerAndOledState() {
        val effects = FakeEffects()
        val coordinator = TvReceiverCoordinator(effects, { effects.elapsedNowMs }, { effects.wallNowMs })

        // Connect over BT first
        coordinator.onSessionActiveChanged("Phone", isLan = false, LatencyProfile.MUSIC, 192, "Opus 20ms")
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(title = "Song", artist = "Band", mediaKind = MediaKind.MUSIC, isPlaying = true),
            cachedArt = null
        )

        // 90s idle over BT -> handover to LAN TCP at 90s
        effects.elapsedNowMs += 90_000L
        coordinator.tickOneSecond()
        assertFalse(coordinator.uiState.value.isAmbientClock)

        coordinator.onSessionActiveChanged("Phone", isLan = true, LatencyProfile.MUSIC, 192, "Opus 20ms")
        assertFalse(coordinator.uiState.value.isAmbientClock)

        // 30s later (120s total since initial connect, only 30s since handover) -> auto-ambient engages on schedule
        effects.elapsedNowMs += 30_000L
        coordinator.tickOneSecond()
        assertTrue(coordinator.uiState.value.isAmbientClock)

        // Subsequent handover inside active session while already in OLED does NOT dismiss OLED clock
        coordinator.onSessionActiveChanged("Phone", isLan = false, LatencyProfile.MUSIC, 192, "Opus 20ms")
        assertTrue(coordinator.uiState.value.isAmbientClock)
        effects.elapsedNowMs += 1_000L
        coordinator.tickOneSecond()
        assertTrue(coordinator.uiState.value.isAmbientClock)
    }

    @Test
    fun connectWhilePausedAfterExtendedIdleGrantsFullTwoMinutesBeforeAutoAmbient() {
        val effects = FakeEffects()
        val coordinator = TvReceiverCoordinator(effects, { effects.elapsedNowMs }, { effects.wallNowMs })

        effects.elapsedNowMs += 150_000L
        coordinator.tickOneSecond()
        assertFalse(coordinator.uiState.value.isAmbientClock)

        coordinator.onSessionActiveChanged("Phone", isLan = true, LatencyProfile.MUSIC, 192, "Opus 20ms")
        coordinator.onNowPlayingReceived(
            NowPlayingPayload(title = "Paused Song", artist = "Band", mediaKind = MediaKind.MUSIC, isPlaying = false),
            cachedArt = null
        )
        effects.elapsedNowMs += 1_000L
        coordinator.tickOneSecond()
        assertFalse(coordinator.uiState.value.isAmbientClock)
        assertTrue(coordinator.uiState.value.keepScreenOn)

        effects.elapsedNowMs += 118_000L // 119s since connect
        coordinator.tickOneSecond()
        assertFalse(coordinator.uiState.value.isAmbientClock)

        effects.elapsedNowMs += 1_000L // 120s since connect
        coordinator.tickOneSecond()
        assertTrue(coordinator.uiState.value.isAmbientClock)
    }

    @Test
    fun tracksConnectedSourcePlatformAcrossSessionAndResetsOnDisconnect() {
        val effects = FakeEffects()
        val coordinator = TvReceiverCoordinator(effects, { effects.elapsedNowMs }, { effects.wallNowMs })

        assertEquals(SourcePlatform.ANDROID, coordinator.uiState.value.connectedSourcePlatform)

        coordinator.onSessionActiveChanged(
            activeDeviceName = "Gaming PC",
            isLan = true,
            latencyProfile = LatencyProfile.MUSIC,
            bitrateKbps = 256,
            codecLabel = "Opus 20ms",
            sourcePlatform = SourcePlatform.WINDOWS
        )
        assertEquals(SourcePlatform.WINDOWS, coordinator.uiState.value.connectedSourcePlatform)
        assertEquals(SourcePlatform.WINDOWS, effects.mediaSourcePlatforms.lastOrNull())

        coordinator.onNowPlayingReceived(
            NowPlayingPayload(title = "Track", artist = "Artist", isPlaying = true),
            cachedArt = null
        )
        assertEquals(SourcePlatform.WINDOWS, effects.mediaSourcePlatforms.lastOrNull())

        coordinator.onSessionActiveChanged(
            activeDeviceName = null,
            isLan = false,
            latencyProfile = LatencyProfile.MUSIC,
            bitrateKbps = 0,
            codecLabel = "-",
            sourcePlatform = SourcePlatform.ANDROID
        )
        assertEquals(SourcePlatform.ANDROID, coordinator.uiState.value.connectedSourcePlatform)

        val winState = TvReceiverUiState(isConnected = true, connectedDeviceName = "Host", connectedSourcePlatform = SourcePlatform.WINDOWS)
        val deckState = TvReceiverUiState(isConnected = true, connectedDeviceName = "Host", connectedSourcePlatform = SourcePlatform.STEAMOS)
        assertFalse("UiState equals must distinguish connectedSourcePlatform", winState == deckState)

        // Verify 3-arg default-parameter call through TvCoordinatorEffects has no overload resolution ambiguity
        val ifaceEffects: TvCoordinatorEffects = effects
        ifaceEffects.onSessionMediaStateChanged(true, null, null)
        assertEquals(SourcePlatform.ANDROID, effects.mediaSourcePlatforms.lastOrNull())
    }
}
