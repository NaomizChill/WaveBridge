package com.ilya.tvstream.sender

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Binder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.service.notification.StatusBarNotification
import androidx.test.core.app.ApplicationProvider
import com.ilya.tvstream.sender.MainActivity
import com.ilya.tvstream.sender.media.PhoneRemoteVolumeSession
import com.ilya.tvstream.sender.metadata.ActiveMediaMonitor
import com.ilya.tvstream.sender.metadata.WaveBridgeNotificationListener
import com.ilya.tvstream.sender.network.DiscoveredLanReceiver
import com.ilya.tvstream.sender.service.AutoDndController
import com.ilya.tvstream.sender.service.BtTargetSelector
import com.ilya.tvstream.sender.service.CallStateGuard
import com.ilya.tvstream.sender.service.CaptureModePreference
import com.ilya.tvstream.sender.service.PairedTvTarget
import com.ilya.tvstream.sender.service.SenderForegroundService
import com.ilya.tvstream.sender.service.TransportPreference
import com.ilya.tvstream.sender.service.WaveBridgeTileService
import com.ilya.tvstream.sender.shizuku.ShizukuAudioUserService
import com.ilya.tvstream.sender.transport.DisconnectReason
import com.ilya.tvstream.shared.protocol.EqPreset
import com.ilya.tvstream.shared.protocol.HeartbeatPayload
import com.ilya.tvstream.shared.protocol.LatencyProfile
import com.ilya.tvstream.shared.protocol.MediaKind
import com.ilya.tvstream.shared.protocol.NowPlayingPayload
import com.ilya.tvstream.shared.protocol.ProfileOrigin
import com.ilya.tvstream.shared.protocol.ProfileUpdatePayload
import com.ilya.tvstream.shared.protocol.ProtocolPayloadCodec
import com.ilya.tvstream.shared.protocol.RemoteAction
import com.ilya.tvstream.shared.protocol.RemoteCommandPayload
import com.ilya.tvstream.shared.protocol.TvVolumeMode
import com.ilya.tvstream.shared.protocol.VolumeControlPayload
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneAndroidComponentsTest {

    @Test
    fun callStateGuardDetectsInitialCallModeAndCleansUpExecutorOnStop() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.mode = AudioManager.MODE_IN_COMMUNICATION

        val events = mutableListOf<Boolean>()
        val guard = CallStateGuard(ctx) { events += it }
        guard.start()
        assertEquals(listOf(true), events)

        guard.stop()
        // Safe idempotent stop/restart check
        am.mode = AudioManager.MODE_NORMAL
        guard.start()
        assertEquals(listOf(true), events)
        guard.stop()
    }

    @Test
    fun activeMediaMonitorPublishesMetadataAsyncArtCacheAndClearsWhenControllerLost() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val listenerComp = ComponentName(app, com.ilya.tvstream.sender.metadata.WaveBridgeNotificationListener::class.java)
        android.provider.Settings.Secure.putString(
            app.contentResolver,
            "enabled_notification_listeners",
            listenerComp.flattenToString()
        )

        val emissions = mutableListOf<Pair<NowPlayingPayload?, ByteArray?>>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val monitor = ActiveMediaMonitor(app, workScope = scope) { np, art ->
            emissions += np to art
        }
        assertTrue(monitor.isPermissionGranted())

        val session = MediaSession(app, "PlayerA")
        val artBmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        Canvas(artBmp).drawColor(AndroidColor.MAGENTA)
        val meta = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, "Track One")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "Artist A")
            .putString(MediaMetadata.METADATA_KEY_ALBUM, "Album A")
            .putLong(MediaMetadata.METADATA_KEY_DURATION, 200_000L)
            .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, artBmp)
            .build()
        val pbPlaying = PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SEEK_TO)
            .setState(PlaybackState.STATE_PLAYING, 12_000L, 1.0f)
            .build()

        val ctrl = MediaController(app, session.sessionToken)
        val shadowCtrl = Shadows.shadowOf(ctrl)
        shadowCtrl.setPackageName("com.spotify.music")
        shadowCtrl.setMetadata(meta)
        shadowCtrl.setPlaybackState(pbPlaying)

        val msm = app.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        val shadowMsm = Shadows.shadowOf(msm)
        shadowMsm.addController(ctrl)

        monitor.start()
        assertEquals(1, emissions.size)
        assertEquals("Track One", emissions[0].first?.title)
        assertNotNull(emissions[0].second)

        // Same key doesn't duplicate
        monitor.refreshNow()
        assertEquals(1, emissions.size)

        // Duration change invalidates dedupKey and preserves cached art!
        val metaUpdated = MediaMetadata.Builder(meta)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, 240_000L)
            .build()
        shadowCtrl.setMetadata(metaUpdated)
        shadowCtrl.executeOnMetadataChanged(metaUpdated)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(2, emissions.size)
        assertEquals(240_000L, emissions[1].first?.durationMs)

        // Remote commands invoke safely on active controller
        monitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.TOGGLE))
        monitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.PLAY))
        monitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.PAUSE))
        monitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.NEXT))
        monitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.PREVIOUS))
        monitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.SEEK_TO, 50_000L))

        // Controller disappears -> clears state and emits (null, null) exactly once!
        shadowMsm.clearControllers()
        monitor.refreshNow()
        assertEquals(3, emissions.size)
        assertNull(emissions[2].first)
        assertNull(emissions[2].second)

        monitor.publishFromController()
        assertEquals(3, emissions.size)
        monitor.stop()
        session.release()
    }

    @Test
    fun shizukuAudioUserServiceHandlesFallbackWithoutCrashAndCleansPipe() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val svcWithCtx = ShizukuAudioUserService(ctx)
        assertNotNull(svcWithCtx.resolveShellContextForTest())

        // App-attributed context must be wrapped to com.android.shell attribution for AudioRecord sink
        val wrapped = svcWithCtx.resolveRecordContextForTest(ctx)
        assertEquals("com.android.shell", wrapped.opPackageName)
        assertEquals("com.android.shell", wrapped.attributionSource.packageName)
        assertEquals(android.os.Process.myUid(), wrapped.attributionSource.uid)
        assertEquals(android.os.Process.myPid(), wrapped.attributionSource.pid)

        // Already shell-attributed context is returned unchanged so native PermissionManager registration stays intact
        val preserved = svcWithCtx.resolveRecordContextForTest(wrapped)
        org.junit.Assert.assertSame(wrapped, preserved)

        val svc = ShizukuAudioUserService()
        val pipe = ParcelFileDescriptor.createPipe()
        val res = svc.startCaptureLoopback(48_000, pipe[1], Binder())
        assertTrue(res.startsWith("ERROR:") || res.startsWith("SHIZUKU_FALLBACK:"))
        svc.stopCapture()
        pipe[0].close()
    }

    @Test
    fun tileServiceTrampolineAndSenderForegroundServiceLifecycleAndMutatorsWork() {
        val svcController = Robolectric.buildService(SenderForegroundService::class.java)
            .create()
            .startCommand(0, 1)
        val service = svcController.get()
        val binder = service.onBind(Intent()) as SenderForegroundService.LocalBinder
        assertEquals(service, binder.service)

        service.setManualLanHost("192.168.1.9")
        assertEquals("192.168.1.9", service.uiState.value.manualLanIp)

        service.setCaptureMode(CaptureModePreference.SHIZUKU_SILENT)
        assertEquals(CaptureModePreference.SHIZUKU_SILENT, service.uiState.value.captureModePreference)

        service.setTransportPreference(TransportPreference.LAN_ONLY)
        assertEquals(TransportPreference.LAN_ONLY, service.uiState.value.transportPreference)

        service.setLatencyProfile(LatencyProfile.VIDEO)
        assertEquals("PCM 10ms", service.uiState.value.diagnostics.codecName)

        service.setBitrateKbps(256)
        assertEquals(256, service.uiState.value.bitrateKbps)

        service.selectEqPreset(EqPreset.NIGHT_EQ)
        assertTrue(service.uiState.value.nightModeDrcEnabled)
        service.setNightDrc(false)
        service.setLoudness(true)
        service.setPauseOnCall(false)

        // Simulate Shizuku unavailable fallback -> must NOT leave user trapped in SHIZUKU_SILENT!
        service.setCaptureMode(CaptureModePreference.SHIZUKU_SILENT)
        service.startShizukuSession()
        Thread.sleep(150)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(CaptureModePreference.MEDIA_PROJECTION, service.uiState.value.captureModePreference)

        // Switching to IP:port should be accepted and parsed without failing LAN validation
        service.setManualLanHost("192.168.1.9:47820")
        assertEquals("192.168.1.9:47820", service.uiState.value.manualLanIp)

        // Also instantiate NotificationListener component
        assertNotNull(WaveBridgeNotificationListener())

        // Incoming transport callbacks & service actions update state & notification safely
        service.onTransportConnected("LAN TCP", "Living Room TV", "192.168.1.9", isHandover = false)
        service.onHeartbeatPong(14L, HeartbeatPayload(clientTimeMs = System.currentTimeMillis() - 14L, jitterBufferMs = 30, lateDrops = 0, transportName = "LAN TCP"))
        service.onStandbyWaiting("Phone B")
        service.onProfileUpdateReceived(
            ProfileUpdatePayload(
                revision = System.currentTimeMillis() + 5_000L,
                origin = ProfileOrigin.RECEIVER,
                latencyProfile = LatencyProfile.MUSIC,
                codec = com.ilya.tvstream.shared.protocol.AudioCodecMode.OPUS_20MS,
                bitrateKbps = 128,
                eqPreset = EqPreset.WARM_BASS,
                nightModeDrcEnabled = true,
                loudnessEnabled = false
            )
        )
        service.onArtworkRequested("none")
        service.onRemoteCommandReceived(RemoteCommandPayload(RemoteAction.TOGGLE))
        service.seekMediaTo(90_000L, echoToReceiver = true)
        service.seekMediaTo(-500L, echoToReceiver = false)
        service.onRemoteCommandReceived(RemoteCommandPayload(RemoteAction.SEEK_TO, seekPositionMs = 45_000L))
        Robolectric.flushForegroundThreadScheduler()
        assertEquals(null, service.uiState.value.nowPlaying) // no active media session registered in unit sandbox

        // Verify seekMediaTo clamps & updates uiState when nowPlaying is active
        val serviceClass = SenderForegroundService::class.java
        val uiStateField = serviceClass.getDeclaredField("_uiState").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val stateFlow = uiStateField.get(service) as kotlinx.coroutines.flow.MutableStateFlow<com.ilya.tvstream.sender.service.PhoneSenderUiState>
        stateFlow.value = stateFlow.value.copy(
            nowPlaying = NowPlayingPayload(
                title = "Seekable",
                artist = "Band",
                isPlaying = true,
                positionMs = 10_000L,
                durationMs = 120_000L,
                supportsSeek = true
            )
        )
        service.seekMediaTo(75_000L, echoToReceiver = false)
        assertEquals(75_000L, service.uiState.value.nowPlaying?.positionMs)
        service.seekMediaTo(999_000L, echoToReceiver = false)
        assertEquals(120_000L, service.uiState.value.nowPlaying?.positionMs)
        service.onRemoteCommandReceived(RemoteCommandPayload(RemoteAction.SEEK_TO, seekPositionMs = -200L))
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0L, service.uiState.value.nowPlaying?.positionMs)

        // Optimistic sleep timer & OLED clock state stays resilient against an in-flight stale heartbeat pong
        stateFlow.value = stateFlow.value.copy(isStreaming = true)
        service.setTvSleepTimer(15)
        service.toggleTvAmbientClock()
        assertEquals(15, service.uiState.value.tvSleepTimerMinutes)
        assertEquals(900, service.uiState.value.tvSleepRemainingSec)
        assertTrue(service.uiState.value.tvAmbientClockActive)
        service.onHeartbeatPong(
            8L,
            HeartbeatPayload(
                clientTimeMs = System.currentTimeMillis() - 8L,
                tvAmbientClockActive = false,
                tvSleepTimerMinutes = 0,
                tvSleepRemainingSec = 0
            )
        )
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(15, service.uiState.value.tvSleepTimerMinutes)
        assertTrue(service.uiState.value.tvAmbientClockActive)

        service.onDisconnected(DisconnectReason.UNEXPECTED_DROP, "Lost")
        service.onDisconnected(DisconnectReason.PREEMPTED_BY_OTHER, "Other")
        service.onStartCommand(Intent().setAction(SenderForegroundService.ACTION_TOGGLE_PAUSE_MEDIA), 0, 2)
        service.onStartCommand(Intent().setAction(SenderForegroundService.ACTION_RETURN_TO_PHONE), 0, 3)
        service.onStartCommand(
            Intent().setAction(SenderForegroundService.ACTION_START_MEDIA_PROJECTION)
                .putExtra(SenderForegroundService.EXTRA_RESULT_CODE, Activity.RESULT_CANCELED),
            0,
            4
        )
        service.stopStreamingSession("Done")
        assertFalse(SenderForegroundService.isStreamingGlobal)

        val app = ApplicationProvider.getApplicationContext<Application>()
        val shadowApp = Shadows.shadowOf(app)

        // TileService & Trampoline checks across Shizuku, missing RECORD_AUDIO, and granted RECORD_AUDIO
        val tileController = Robolectric.buildService(WaveBridgeTileService::class.java).create()
        tileController.get().onStartListening()
        tileController.get().onClick()
        val startedFromTile = shadowApp.nextStartedActivity
        assertNotNull(startedFromTile)
        assertEquals(StartCaptureTrampolineActivity::class.java.name, startedFromTile.component?.className)

        val trampolineStop = Robolectric.buildActivity(
            StartCaptureTrampolineActivity::class.java,
            Intent().putExtra(StartCaptureTrampolineActivity.EXTRA_STOP_IF_ACTIVE, true)
        ).create().get()
        assertTrue(trampolineStop.isFinishing)
        assertEquals(SenderForegroundService.ACTION_RETURN_TO_PHONE, shadowApp.nextStartedService?.action)

        // Shizuku mode trampoline starts FGS and finishes
        app.getSharedPreferences("wavebridge_sender", Context.MODE_PRIVATE)
            .edit().putString("capture_mode", CaptureModePreference.SHIZUKU_SILENT.name).commit()
        val trampolineShizuku = Robolectric.buildActivity(StartCaptureTrampolineActivity::class.java).create().get()
        assertTrue(trampolineShizuku.isFinishing)
        assertEquals(SenderForegroundService.ACTION_START_SHIZUKU, shadowApp.nextStartedService?.action)

        // MediaProjection mode without RECORD_AUDIO redirects to MainActivity
        app.getSharedPreferences("wavebridge_sender", Context.MODE_PRIVATE)
            .edit().putString("capture_mode", CaptureModePreference.MEDIA_PROJECTION.name).commit()
        val trampolineNoPerm = Robolectric.buildActivity(StartCaptureTrampolineActivity::class.java).create().get()
        assertTrue(trampolineNoPerm.isFinishing)
        assertEquals(MainActivity::class.java.name, shadowApp.nextStartedActivity?.component?.className)

        // MediaProjection mode WITH RECORD_AUDIO launches consent intent
        shadowApp.grantPermissions(Manifest.permission.RECORD_AUDIO, Manifest.permission.BLUETOOTH_CONNECT)
        val trampolineWithPerm = Robolectric.buildActivity(StartCaptureTrampolineActivity::class.java).create().get()
        assertNotNull(trampolineWithPerm)

        // MainActivity bound synchronously to service
        shadowApp.setComponentNameAndServiceForBindService(
            ComponentName(app, SenderForegroundService::class.java),
            binder
        )
        shadowApp.setBindServiceCallsOnServiceConnectedDirectly(true)
        val act = Robolectric.buildActivity(MainActivity::class.java).create().start().resume().pause().stop().destroy().get()
        assertNotNull(act)

        svcController.destroy()
    }

    private fun enableNotificationListener(app: Application) {
        val listenerComp = ComponentName(app, WaveBridgeNotificationListener::class.java)
        android.provider.Settings.Secure.putString(
            app.contentResolver,
            "enabled_notification_listeners",
            listenerComp.flattenToString()
        )
    }

    private fun buildPlaybackInfo(playbackType: Int): MediaController.PlaybackInfo {
        val cls = MediaController.PlaybackInfo::class.java
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        val sixArg = cls.declaredConstructors.firstOrNull { it.parameterCount == 6 }
        if (sixArg != null) {
            sixArg.isAccessible = true
            return sixArg.newInstance(playbackType, 0, 15, 10, attrs, null) as MediaController.PlaybackInfo
        }
        val fiveArg = cls.declaredConstructors.firstOrNull { it.parameterCount == 5 }
        if (fiveArg != null) {
            fiveArg.isAccessible = true
            return fiveArg.newInstance(playbackType, 0, 15, 10, attrs) as MediaController.PlaybackInfo
        }
        val zeroArg = cls.getDeclaredConstructor()
        zeroArg.isAccessible = true
        return (zeroArg.newInstance() as MediaController.PlaybackInfo).also { info ->
            val field = cls.declaredFields.first { it.name.contains("Type", ignoreCase = true) }
            field.isAccessible = true
            field.setInt(info, playbackType)
        }
    }

    @Test
    fun ignoresCastRemotePlaybackSessionsAndNeverLetsRemoteOverrideLocal() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        enableNotificationListener(app)

        val emissions = mutableListOf<Pair<NowPlayingPayload?, ByteArray?>>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val monitor = ActiveMediaMonitor(app, workScope = scope) { np, art ->
            emissions += np to art
        }

        val sLocal = MediaSession(app, "LocalLane")
        val cLocal = MediaController(app, sLocal.sessionToken)
        Shadows.shadowOf(cLocal).apply {
            setPackageName("com.skiy.lane")
            setPlaybackInfo(buildPlaybackInfo(MediaController.PlaybackInfo.PLAYBACK_TYPE_LOCAL))
            setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, "Local Song")
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, "Lane Artist")
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, 180_000L)
                    .build()
            )
            setPlaybackState(
                PlaybackState.Builder().setState(PlaybackState.STATE_PAUSED, 15_000L, 1.0f).build()
            )
        }

        val sCast = MediaSession(app, "cast_rcn_media_session")
        val cCast = MediaController(app, sCast.sessionToken)
        Shadows.shadowOf(cCast).apply {
            setPackageName("com.google.android.gms")
            setPlaybackInfo(buildPlaybackInfo(MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE))
            setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, "TV Cast Show")
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, "Cast")
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, 600_000L)
                    .build()
            )
            setPlaybackState(
                PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 25_000L, 1.0f).build()
            )
        }

        val msm = app.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        val shadowMsm = Shadows.shadowOf(msm)
        shadowMsm.addController(cCast)
        shadowMsm.addController(cLocal)

        monitor.start()
        assertEquals("com.skiy.lane", emissions.last().first?.packageName)
        assertEquals("Local Song", emissions.last().first?.title)

        // When only Cast remote session remains, monitor clears local state instead of showing Cast RCN
        shadowMsm.clearControllers()
        shadowMsm.addController(cCast)
        monitor.refreshNow()
        assertNull(emissions.last().first)

        monitor.stop()
        sLocal.release()
        sCast.release()
    }

    @Test
    fun switchesFromMusicToExistingYouTubeRevancedSessionViaPerControllerCallbackAndKeepsRecencyOnPause() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        enableNotificationListener(app)

        val emissions = mutableListOf<Pair<NowPlayingPayload?, ByteArray?>>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val monitor = ActiveMediaMonitor(app, workScope = scope) { np, art ->
            emissions += np to art
        }

        val sMusic = MediaSession(app, "LaneMusic")
        val cMusic = MediaController(app, sMusic.sessionToken)
        val shadowMusic = Shadows.shadowOf(cMusic).apply {
            setPackageName("com.skiy.lane")
            setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, "Nightcall")
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, "Kavinsky")
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, 250_000L)
                    .build()
            )
            setPlaybackState(
                PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 30_000L, 1.0f).build()
            )
        }

        val sYt = MediaSession(app, "YouTubeRevanced")
        val cYt = MediaController(app, sYt.sessionToken)
        val shadowYt = Shadows.shadowOf(cYt).apply {
            setPackageName("app.revanced.android.youtube")
            setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, "Old Video")
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, "Old Channel")
                    .build()
            )
            setPlaybackState(
                PlaybackState.Builder().setState(PlaybackState.STATE_PAUSED, 0L, 1.0f).build()
            )
        }

        val msm = app.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        val shadowMsm = Shadows.shadowOf(msm)
        shadowMsm.addController(cMusic)
        shadowMsm.addController(cYt)

        monitor.start()
        assertEquals("com.skiy.lane", emissions.last().first?.packageName)

        // Music pauses and existing YouTube session updates metadata & starts playing WITHOUT onActiveSessionsChanged!
        val pausedMusic = PlaybackState.Builder().setState(PlaybackState.STATE_PAUSED, 32_000L, 1.0f).build()
        shadowMusic.setPlaybackState(pausedMusic)
        shadowMusic.executeOnPlaybackStateChanged(pausedMusic)

        val ytMeta = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, "Reference Phone Review")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "Tech Channel")
            .putLong(MediaMetadata.METADATA_KEY_DURATION, 900_000L)
            .build()
        val ytPlay = PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 1_000L, 1.0f).build()
        shadowYt.setMetadata(ytMeta)
        shadowYt.executeOnMetadataChanged(ytMeta)
        shadowYt.setPlaybackState(ytPlay)
        shadowYt.executeOnPlaybackStateChanged(ytPlay)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val activeYt = emissions.last().first
        assertNotNull(activeYt)
        assertEquals("app.revanced.android.youtube", activeYt?.packageName)
        assertEquals(MediaKind.VIDEO, activeYt?.mediaKind)
        assertEquals("Reference Phone Review", activeYt?.title)
        assertEquals("Tech Channel", activeYt?.artist)

        // Pausing YouTube keeps YouTube on screen (breaks PAUSED tie by recency over older paused music!)
        val ytPause = PlaybackState.Builder().setState(PlaybackState.STATE_PAUSED, 5_000L, 1.0f).build()
        shadowYt.setPlaybackState(ytPause)
        shadowYt.executeOnPlaybackStateChanged(ytPause)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals("app.revanced.android.youtube", emissions.last().first?.packageName)
        assertEquals(false, emissions.last().first?.isPlaying)

        monitor.stop()
        sMusic.release()
        sYt.release()
    }

    @Test
    fun extractsArtworkFromDisplayIconUriHttpUrlAndWaveBridgeNotificationListenerFallback() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        enableNotificationListener(app)

        // Start a local TCP HTTP server serving an oversized 1280x720 PNG thumbnail (tests HTTP fetch + downsampling)
        val bmp = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawColor(AndroidColor.BLUE)
        val pngBytes = ByteArrayOutputStream().apply { bmp.compress(Bitmap.CompressFormat.PNG, 100, this) }.toByteArray()
        val server = ServerSocket(0)
        val serverPort = server.localPort
        val serverThread = Thread {
            runCatching {
                while (!server.isClosed) {
                    val sock = server.accept()
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val header = "HTTP/1.1 200 OK\r\nContent-Type: image/png\r\nContent-Length: ${pngBytes.size}\r\nConnection: close\r\n\r\n"
                        s.getOutputStream().write(header.toByteArray(Charsets.US_ASCII))
                        s.getOutputStream().write(pngBytes)
                        s.getOutputStream().flush()
                    }
                }
            }
        }.apply { isDaemon = true; start() }

        try {
            val emissions = mutableListOf<Pair<NowPlayingPayload?, ByteArray?>>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val monitor = ActiveMediaMonitor(app, workScope = scope) { np, art ->
                emissions += np to art
            }

            val sYt = MediaSession(app, "YtHttp")
            val cYt = MediaController(app, sYt.sessionToken)
            val shadowYt = Shadows.shadowOf(cYt).apply {
                setPackageName("app.revanced.android.youtube")
                setMetadata(
                    MediaMetadata.Builder()
                        .putString(MediaMetadata.METADATA_KEY_TITLE, "HTTP Thumbnail Video")
                        .putString(MediaMetadata.METADATA_KEY_ARTIST, "Channel X")
                        .putString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI, "http://127.0.0.1:$serverPort/thumb.png")
                        .putLong(MediaMetadata.METADATA_KEY_DURATION, 120_000L)
                        .build()
                )
                setPlaybackState(
                    PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0L, 1.0f).build()
                )
            }

            val msm = app.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            val shadowMsm = Shadows.shadowOf(msm)
            shadowMsm.addController(cYt)

            monitor.start()
            val deadline = System.currentTimeMillis() + 2_000L
            while (emissions.lastOrNull()?.second == null && System.currentTimeMillis() < deadline) {
                Thread.sleep(20L)
            }
            val httpArt = emissions.lastOrNull()?.second
            assertNotNull("Expected downloaded HTTP thumbnail artwork", httpArt)
            val decodedHttp = BitmapFactory.decodeByteArray(httpArt, 0, httpArt!!.size)
            assertTrue(decodedHttp.width <= 512 && decodedHttp.height <= 512)
            assertEquals(MediaKind.VIDEO, emissions.last().first?.mediaKind)

            // Also test content:// URI artwork extraction
            val contentUri = android.net.Uri.parse("content://com.example.test.provider/cover.png")
            Shadows.shadowOf(app.contentResolver).registerInputStream(contentUri, ByteArrayInputStream(pngBytes))
            val contentMeta = MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, "Content URI Video")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "Channel C")
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI, contentUri.toString())
                .putLong(MediaMetadata.METADATA_KEY_DURATION, 180_000L)
                .build()
            shadowYt.setMetadata(contentMeta)
            shadowYt.executeOnMetadataChanged(contentMeta)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertNotNull("Expected content:// URI artwork", emissions.last().second)

            // Now test WaveBridgeNotificationListener fallback (ReVanced puts 144x108 largeIcon + title + text in MediaStyle notification)
            val nlsController = Robolectric.buildService(WaveBridgeNotificationListener::class.java).create()
            val nls = nlsController.get()
            nls.onListenerConnected()

            val notifBmp = Bitmap.createBitmap(144, 108, Bitmap.Config.ARGB_8888)
            Canvas(notifBmp).drawColor(AndroidColor.RED)
            val notif = Notification.Builder(app, "media")
                .setContentTitle("Notif ReVanced Title")
                .setContentText("Notif ReVanced Channel")
                .setSmallIcon(com.ilya.tvstream.sender.R.drawable.ic_wavebridge_tile)
                .setLargeIcon(Icon.createWithBitmap(notifBmp))
                .setCategory(Notification.CATEGORY_TRANSPORT)
                .build()
            @Suppress("DEPRECATION")
            val sbn = StatusBarNotification(
                "app.revanced.android.youtube",
                "app.revanced.android.youtube",
                101,
                null,
                1000,
                0,
                0,
                notif,
                android.os.Process.myUserHandle(),
                System.currentTimeMillis()
            )
            nls.onNotificationPosted(sbn)

            val metaNoArtNoTitle = MediaMetadata.Builder()
                .putLong(MediaMetadata.METADATA_KEY_DURATION, 300_000L)
                .build()
            shadowYt.setMetadata(metaNoArtNoTitle)
            shadowYt.executeOnMetadataChanged(metaNoArtNoTitle)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val fallbackEmit = emissions.last()
            assertEquals("Notif ReVanced Title", fallbackEmit.first?.title)
            assertEquals("Notif ReVanced Channel", fallbackEmit.first?.artist)
            assertNotNull("Expected notification largeIcon fallback artwork", fallbackEmit.second)

            nls.onNotificationRemoved(sbn)
            nls.onListenerDisconnected()
            nlsController.destroy()
            monitor.stop()
            sYt.release()
        } finally {
            runCatching { server.close() }
            serverThread.join(1_000L)
        }
    }

    @Test
    fun clearsStaleArtworkImmediatelyInSenderForegroundServiceOnTrackOrPackageChange() {
        val prevMusic = NowPlayingPayload(
            title = "Song A",
            artist = "Artist A",
            packageName = "com.skiy.lane",
            artworkHash = "hash-a"
        )
        val prevBytes = byteArrayOf(1, 2, 3, 4)

        // Switching to YouTube with artBytes == null MUST NEVER retain Song A's artworkBytes (even if artworkHash is non-null or null)
        val ytWithNullArtAndNullHash = NowPlayingPayload(
            title = "Video B",
            artist = "Channel B",
            packageName = "app.revanced.android.youtube",
            artworkHash = null
        )
        assertNull(SenderForegroundService.resolveNextArtworkBytes(prevMusic, prevBytes, ytWithNullArtAndNullHash, null))

        val ytWithNullArtAndNewHash = ytWithNullArtAndNullHash.copy(artworkHash = "hash-b")
        assertNull(SenderForegroundService.resolveNextArtworkBytes(prevMusic, prevBytes, ytWithNullArtAndNewHash, null))

        // Same track + same hash with artBytes == null preserves cached artworkBytes
        assertArrayEquals(prevBytes, SenderForegroundService.resolveNextArtworkBytes(prevMusic, prevBytes, prevMusic.copy(positionMs = 5_000L), null))

        // Live service check via Robolectric
        val app = ApplicationProvider.getApplicationContext<Application>()
        enableNotificationListener(app)
        val msm = app.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        val shadowMsm = Shadows.shadowOf(msm)

        val sMusic = MediaSession(app, "LaneSvc")
        val cMusic = MediaController(app, sMusic.sessionToken)
        val artBmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        Canvas(artBmp).drawColor(AndroidColor.GREEN)
        Shadows.shadowOf(cMusic).apply {
            setPackageName("com.skiy.lane")
            setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, "Lane Song")
                    .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, artBmp)
                    .build()
            )
            setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 1_000L, 1.0f).build())
        }
        shadowMsm.addController(cMusic)

        val svcController = Robolectric.buildService(SenderForegroundService::class.java).create()
        val svc = svcController.get()
        val artDeadline = System.currentTimeMillis() + 1_500L
        while (svc.uiState.value.artworkBytes == null && System.currentTimeMillis() < artDeadline) {
            Thread.sleep(15L)
        }
        assertNotNull(svc.uiState.value.artworkBytes)

        // Switch to ReVanced YouTube without artwork -> artworkBytes must clear immediately!
        val sYt = MediaSession(app, "YtSvc")
        val cYt = MediaController(app, sYt.sessionToken)
        Shadows.shadowOf(cYt).apply {
            setPackageName("app.revanced.android.youtube")
            setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, "YouTube Clip")
                    .build()
            )
            setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0L, 1.0f).build())
        }
        shadowMsm.clearControllers()
        shadowMsm.addController(cYt)
        // Simulate active sessions update by refreshing service monitor via start command or session swap
        svc.onTransportConnected("LAN TCP", "Living Room TV", "192.168.1.9", false)
        // Trigger refresh through ActiveMediaMonitor's session listener on main looper
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val clearDeadline = System.currentTimeMillis() + 1_500L
        while (svc.uiState.value.nowPlaying?.packageName != "app.revanced.android.youtube" && System.currentTimeMillis() < clearDeadline) {
            Thread.sleep(15L)
        }
        assertEquals("app.revanced.android.youtube", svc.uiState.value.nowPlaying?.packageName)
        assertNull("Previous song's artworkBytes must be cleared immediately", svc.uiState.value.artworkBytes)

        svcController.destroy()
        sMusic.release()
        sYt.release()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun interpolatesPositionFromLastUpdateTimeAndNeverSuppressesPreviousRestartToZeroWithPromptRefreshes() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        enableNotificationListener(app)

        val fakeElapsed = AtomicLong(60_000L)
        val emissions = mutableListOf<Pair<NowPlayingPayload?, ByteArray?>>()
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val testScope = CoroutineScope(SupervisorJob() + testDispatcher)
        val monitor = ActiveMediaMonitor(
            context = app,
            workScope = testScope,
            clockElapsedMs = { fakeElapsed.get() }
        ) { np, art ->
            emissions += np to art
        }

        val session = MediaSession(app, "TimelinePlayer")
        val ctrl = MediaController(app, session.sessionToken)
        val shadowCtrl = Shadows.shadowOf(ctrl).apply {
            setPackageName("com.spotify.music")
            setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, "Timeline Song")
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, "Artist")
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, 120_000L)
                    .build()
            )
            // Reported 10s at updateTime=50_000 with 1.5x speed -> at elapsed=60_000 must be 25_000ms!
            setPlaybackState(
                PlaybackState.Builder()
                    .setState(PlaybackState.STATE_PLAYING, 10_000L, 1.5f, 50_000L)
                    .build()
            )
        }

        val msm = app.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        Shadows.shadowOf(msm).addController(ctrl)

        monitor.start()
        runCurrent()
        assertEquals(1, emissions.size)
        assertEquals(25_000L, emissions[0].first?.positionMs)
        assertEquals(60_000L, emissions[0].first?.updatedAtRealtimeMs)

        // Advance time by 3s (projected pos = 29_500ms), trigger PREVIOUS -> player restarts to 0ms (within same 0s bucket if started at 0!)
        fakeElapsed.set(63_000L)
        monitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.PREVIOUS))
        // Simulate player taking 45ms to update PlaybackState to position = 0L
        advanceTimeBy(45L)
        runCurrent()
        shadowCtrl.setPlaybackState(
            PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, 0L, 1.0f, 63_000L)
                .build()
        )
        // Follow-up refresh at ~60ms must publish the 0:00 reset automatically!
        advanceTimeBy(30L)
        runCurrent()
        assertEquals(2, emissions.size)
        assertEquals(0L, emissions[1].first?.positionMs)
        assertEquals(63_000L, emissions[1].first?.updatedAtRealtimeMs)

        // Even when restarting from 0ms + 500ms elapsed (0L / 1000 == 0!) after PREVIOUS, never suppress restart to 0:00!
        fakeElapsed.set(63_500L)
        monitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.PREVIOUS))
        advanceTimeBy(45L)
        runCurrent()
        shadowCtrl.setPlaybackState(
            PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, 0L, 1.0f, 63_500L)
                .build()
        )
        advanceTimeBy(30L)
        runCurrent()
        assertEquals(3, emissions.size)
        assertEquals(0L, emissions[2].first?.positionMs)
        assertEquals(63_500L, emissions[2].first?.updatedAtRealtimeMs)

        // Non-playing state or updateTime <= 0 must NOT extrapolate, and playing position clamps to durationMs
        val pbUpdateTimeZero = PlaybackState.Builder()
            .setState(PlaybackState.STATE_PLAYING, 12_000L, 1.0f, 0L)
            .build()
        assertEquals(12_000L, ActiveMediaMonitor.computeInterpolatedPositionMs(pbUpdateTimeZero, 120_000L, 65_000L))
        val pbPaused = PlaybackState.Builder()
            .setState(PlaybackState.STATE_PAUSED, 12_000L, 1.0f, 50_000L)
            .build()
        assertEquals(12_000L, ActiveMediaMonitor.computeInterpolatedPositionMs(pbPaused, 120_000L, 65_000L))
        val pbOverDuration = PlaybackState.Builder()
            .setState(PlaybackState.STATE_PLAYING, 115_000L, 1.0f, 50_000L)
            .build()
        assertEquals(120_000L, ActiveMediaMonitor.computeInterpolatedPositionMs(pbOverDuration, 120_000L, 65_000L))
        assertNull(
            ActiveMediaMonitor.decodeSampledBitmap(
                byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x40, 0x4B),
                64
            )
        )

        monitor.stop()
        session.release()
    }

    @Test
    fun suppressesOutOfOrderConcurrentPublishFromControllerAfterSessionSwitchAndClear() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        enableNotificationListener(app)

        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawColor(AndroidColor.CYAN)
        val pngBytes = ByteArrayOutputStream().apply { bmp.compress(Bitmap.CompressFormat.PNG, 100, this) }.toByteArray()

        val slow1Entered = CountDownLatch(1)
        val slow1Release = CountDownLatch(1)
        val slow1Completed = CountDownLatch(1)
        val slow2Entered = CountDownLatch(1)
        val slow2Release = CountDownLatch(1)
        val slow2Completed = CountDownLatch(1)

        fun blockingStream(entered: CountDownLatch, release: CountDownLatch, completed: CountDownLatch): InputStream {
            val delegate = ByteArrayInputStream(pngBytes)
            return object : InputStream() {
                override fun read(): Int {
                    gateIfNeeded()
                    return synchronized(delegate) { delegate.read() }
                }
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    gateIfNeeded()
                    val r = synchronized(delegate) { delegate.read(b, off, len) }
                    if (r < 0) completed.countDown()
                    return r
                }
                private fun gateIfNeeded() {
                    entered.countDown()
                    release.await(3, TimeUnit.SECONDS)
                }
            }
        }

        val slowUri1 = android.net.Uri.parse("content://com.example.test.provider/slow_1.png")
        val slowUri2 = android.net.Uri.parse("content://com.example.test.provider/slow_2.png")
        Shadows.shadowOf(app.contentResolver).registerInputStream(
            slowUri1,
            blockingStream(slow1Entered, slow1Release, slow1Completed)
        )
        Shadows.shadowOf(app.contentResolver).registerInputStream(
            slowUri2,
            blockingStream(slow2Entered, slow2Release, slow2Completed)
        )

        val emissions = CopyOnWriteArrayList<Pair<NowPlayingPayload?, ByteArray?>>()
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val monitor = ActiveMediaMonitor(app, workScope = ioScope) { np, art ->
            emissions += np to art
        }

        val sSlow1 = MediaSession(app, "SlowMusic1")
        val cSlow1 = MediaController(app, sSlow1.sessionToken)
        Shadows.shadowOf(cSlow1).apply {
            setPackageName("com.skiy.lane")
            setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, "Slow Music 1")
                    .putString(MediaMetadata.METADATA_KEY_ART_URI, slowUri1.toString())
                    .build()
            )
            setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 1_000L, 1.0f).build())
        }

        val sFastYt = MediaSession(app, "FastYt")
        val cFastYt = MediaController(app, sFastYt.sessionToken)
        Shadows.shadowOf(cFastYt).apply {
            setPackageName("app.revanced.android.youtube")
            setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, "Instant YT")
                    .build()
            )
            setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0L, 1.0f).build())
        }

        val msm = app.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        val shadowMsm = Shadows.shadowOf(msm)
        shadowMsm.addController(cSlow1)

        // 1) Slow job starts and blocks mid-read on Dispatchers.IO
        monitor.start()
        assertTrue(slow1Entered.await(2, TimeUnit.SECONDS))

        // 2) Switch immediately to Fast YT while slow job is still blocked
        shadowMsm.clearControllers()
        shadowMsm.addController(cFastYt)
        monitor.refreshNow()
        val ytDeadline = System.currentTimeMillis() + 2_000L
        while (emissions.lastOrNull()?.first?.title != "Instant YT" && System.currentTimeMillis() < ytDeadline) {
            Thread.sleep(10L)
        }
        assertEquals("Instant YT", emissions.last().first?.title)

        // 3) Unblock slow job #1 -> stale job must be suppressed and never overwrite Instant YT or null artwork
        slow1Release.countDown()
        assertTrue(slow1Completed.await(2, TimeUnit.SECONDS))
        Thread.sleep(80L)
        assertTrue(emissions.none { it.first?.title == "Slow Music 1" })
        assertEquals("Instant YT", emissions.last().first?.title)
        assertNull(emissions.last().second)

        // 4) Now test snapshot == null clear path while another slow job is mid-flight
        val sSlow2 = MediaSession(app, "SlowMusic2")
        val cSlow2 = MediaController(app, sSlow2.sessionToken)
        Shadows.shadowOf(cSlow2).apply {
            setPackageName("com.skiy.lane")
            setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, "Slow Music 2")
                    .putString(MediaMetadata.METADATA_KEY_ART_URI, slowUri2.toString())
                    .build()
            )
            setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 1_000L, 1.0f).build())
        }
        shadowMsm.clearControllers()
        shadowMsm.addController(cSlow2)
        assertTrue(slow2Entered.await(2, TimeUnit.SECONDS))

        shadowMsm.clearControllers()
        monitor.refreshNow()
        assertNull(emissions.last().first)
        assertNull(emissions.last().second)

        slow2Release.countDown()
        assertTrue(slow2Completed.await(2, TimeUnit.SECONDS))
        Thread.sleep(80L)
        assertTrue(emissions.none { it.first?.title == "Slow Music 2" })
        assertNull(emissions.last().first)
        assertNull(emissions.last().second)

        monitor.stop()
        ioScope.cancel()
        sSlow1.release()
        sSlow2.release()
        sFastYt.release()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun laneIgnoredTransportControlsFallsBackToBridgeOnceAndCachesPackageForInstantSeek() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        enableNotificationListener(app)

        val fakeElapsed = AtomicLong(10_000L)
        val fallbackCalls = mutableListOf<Pair<String, RemoteCommandPayload>>()
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val testScope = CoroutineScope(SupervisorJob() + testDispatcher)

        val session = MediaSession(app, "LaneSession")
        val ctrl = MediaController(app, session.sessionToken)
        val shadowCtrl = Shadows.shadowOf(ctrl).apply {
            setPackageName("com.skiy.lane")
            setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, "Burning")
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, "Hitsujibungaku")
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, 235_000L)
                    .build()
            )
            setPlaybackState(
                PlaybackState.Builder()
                    .setActions(17403L)
                    .setState(PlaybackState.STATE_CONNECTING, 40_000L, 1.0f, 10_000L)
                    .build()
            )
        }
        val msm = app.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        Shadows.shadowOf(msm).addController(ctrl)

        val monitor = ActiveMediaMonitor(
            context = app,
            workScope = testScope,
            clockElapsedMs = { fakeElapsed.get() },
            commandFallback = com.ilya.tvstream.sender.metadata.MediaCommandFallback { target, cmd ->
                fallbackCalls += target.packageName to cmd
                true
            },
            commandVerifyDelayMs = 150L
        ) { _, _ -> }

        monitor.start()
        runCurrent()

        // 1) STATE_CONNECTING without ACTION_PLAY bit (17403 has ACTION_PAUSE+ACTION_PLAY_PAUSE) -> TOGGLE resolves PAUSE
        monitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.TOGGLE))
        runCurrent()
        assertEquals(0, fallbackCalls.size) // waits verify window on first untrusted call

        // Simulate Lane ignoring transportControls (no state/pos update after 150ms)
        advanceTimeBy(160L)
        runCurrent()
        assertEquals(1, fallbackCalls.size)
        assertEquals("com.skiy.lane", fallbackCalls[0].first)
        assertEquals(RemoteAction.PAUSE, fallbackCalls[0].second.action)

        // Update state via callback -> must NOT fire duplicate fallback
        shadowCtrl.setPlaybackState(
            PlaybackState.Builder().setActions(17403L).setState(PlaybackState.STATE_PAUSED, 40_000L, 1.0f, 10_160L).build()
        )
        shadowCtrl.executeOnPlaybackStateChanged(ctrl.playbackState)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        advanceTimeBy(300L)
        runCurrent()
        assertEquals(1, fallbackCalls.size)

        // 2) Single timeout does NOT pin yet (threshold = 2): second ignored command still waits verify delay, then pins
        monitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.PLAY))
        runCurrent()
        assertEquals(1, fallbackCalls.size)
        advanceTimeBy(160L)
        runCurrent()
        assertEquals(2, fallbackCalls.size)
        assertEquals(RemoteAction.PLAY, fallbackCalls[1].second.action)

        // 3) Third command to now-pinned com.skiy.lane uses direct bridge with 0ms delay!
        monitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.SEEK_TO, seekPositionMs = 85_000L))
        runCurrent()
        assertEquals(3, fallbackCalls.size)
        assertEquals(RemoteAction.SEEK_TO, fallbackCalls[2].second.action)
        assertEquals(85_000L, fallbackCalls[2].second.seekPositionMs)

        monitor.stop()
        session.release()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun revancedImmediateStateChangeCancelsFallbackAndPreventsDoubleToggle() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        enableNotificationListener(app)

        val fallbackCalls = mutableListOf<RemoteCommandPayload>()
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val testScope = CoroutineScope(SupervisorJob() + testDispatcher)

        val session = MediaSession(app, "YouTube playerlib")
        val ctrl = MediaController(app, session.sessionToken)
        val shadowCtrl = Shadows.shadowOf(ctrl).apply {
            setPackageName("app.revanced.android.youtube")
            setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, "Video Title")
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, 300_000L)
                    .build()
            )
            setPlaybackState(
                PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SEEK_TO)
                    .setState(PlaybackState.STATE_PLAYING, 12_000L, 1.0f, 5_000L)
                    .build()
            )
        }
        val msm = app.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        Shadows.shadowOf(msm).addController(ctrl)

        val monitor = ActiveMediaMonitor(
            context = app,
            workScope = testScope,
            commandFallback = com.ilya.tvstream.sender.metadata.MediaCommandFallback { _, cmd ->
                fallbackCalls += cmd
                true
            },
            commandVerifyDelayMs = 150L
        ) { _, _ -> }

        monitor.start()
        runCurrent()

        monitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.TOGGLE))
        advanceTimeBy(30L)
        shadowCtrl.setPlaybackState(
            PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SEEK_TO)
                .setState(PlaybackState.STATE_PAUSED, 12_030L, 1.0f, 5_030L)
                .build()
        )
        shadowCtrl.executeOnPlaybackStateChanged(ctrl.playbackState)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        advanceTimeBy(500L)
        runCurrent()
        assertEquals(0, fallbackCalls.size)

        monitor.stop()
        session.release()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun rejectedSeekForcesAuthoritativeRepublishToRevertOptimisticUi() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        enableNotificationListener(app)

        val fakeElapsed = AtomicLong(20_000L)
        val emissions = mutableListOf<NowPlayingPayload?>()
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val testScope = CoroutineScope(SupervisorJob() + testDispatcher)

        val session = MediaSession(app, "LaneNoShizuku")
        val ctrl = MediaController(app, session.sessionToken)
        Shadows.shadowOf(ctrl).apply {
            setPackageName("com.skiy.lane")
            setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, "Burning")
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, 235_000L)
                    .build()
            )
            setPlaybackState(
                PlaybackState.Builder()
                    .setActions(17403L)
                    .setState(PlaybackState.STATE_PAUSED, 40_000L, 1.0f, 20_000L)
                    .build()
            )
        }
        val msm = app.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        Shadows.shadowOf(msm).addController(ctrl)

        val monitor = ActiveMediaMonitor(
            context = app,
            workScope = testScope,
            clockElapsedMs = { fakeElapsed.get() },
            commandFallback = com.ilya.tvstream.sender.metadata.MediaCommandFallback { _, _ -> false },
            commandVerifyDelayMs = 120L
        ) { np, _ ->
            emissions += np
        }

        monitor.start()
        runCurrent()
        assertEquals(1, emissions.size)
        assertEquals(40_000L, emissions[0]?.positionMs)

        // Attempt SEEK_TO when both primary & fallback fail -> must force re-publish of real 40_000L!
        fakeElapsed.set(20_050L)
        monitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.SEEK_TO, seekPositionMs = 150_000L))
        advanceTimeBy(450L)
        runCurrent()

        assertTrue("Expected authoritative re-publish after rejected seek, emissions=${emissions.size}", emissions.size >= 2)
        assertEquals(40_000L, emissions.last()?.positionMs)

        monitor.stop()
        session.release()
    }

    @Test
    fun waveBridgeNotificationListenerMatchesMediaActionsBySemanticTitleAndShizukuDispatchIsSafe() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prevPi = android.app.PendingIntent.getBroadcast(ctx, 1, Intent("PREV"), android.app.PendingIntent.FLAG_IMMUTABLE)
        val pausePi = android.app.PendingIntent.getBroadcast(ctx, 2, Intent("PAUSE"), android.app.PendingIntent.FLAG_IMMUTABLE)
        val nextPi = android.app.PendingIntent.getBroadcast(ctx, 3, Intent("NEXT"), android.app.PendingIntent.FLAG_IMMUTABLE)
        val favPi = android.app.PendingIntent.getBroadcast(ctx, 4, Intent("FAV"), android.app.PendingIntent.FLAG_IMMUTABLE)

        val notif = Notification.Builder(ctx, "ch")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Burning")
            .setContentText("Hitsujibungaku")
            .addAction(Notification.Action.Builder(null, "К предыдущему файлу", prevPi).build())
            .addAction(Notification.Action.Builder(null, "Приостановить", pausePi).build())
            .addAction(Notification.Action.Builder(null, "К следующему файлу", nextPi).build())
            .addAction(Notification.Action.Builder(null, "Убрать из любимых треков", favPi).build())
            .build()
        @Suppress("DEPRECATION")
        val sbn = StatusBarNotification("com.skiy.lane", "com.skiy.lane", 1001, null, 10573, 0, 0, notif, android.os.Process.myUserHandle(), 1000L)

        assertEquals(prevPi, WaveBridgeNotificationListener.findMediaActionIntent(listOf(sbn), RemoteAction.PREVIOUS))
        assertEquals(pausePi, WaveBridgeNotificationListener.findMediaActionIntent(listOf(sbn), RemoteAction.PAUSE))
        assertEquals(pausePi, WaveBridgeNotificationListener.findMediaActionIntent(listOf(sbn), RemoteAction.TOGGLE))
        assertEquals(nextPi, WaveBridgeNotificationListener.findMediaActionIntent(listOf(sbn), RemoteAction.NEXT))
        // When notification currently offers "Приостановить", explicit PLAY must NOT blindly hit Pause
        assertNull(WaveBridgeNotificationListener.findMediaActionIntent(listOf(sbn), RemoteAction.PLAY))

        // Spanish and Simplified Chinese notification action titles match too
        val notifEs = Notification.Builder(ctx, "ch")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Pista")
            .setContentText("Artista")
            .addAction(Notification.Action.Builder(null, "Anterior", prevPi).build())
            .addAction(Notification.Action.Builder(null, "Reproducir", pausePi).build())
            .addAction(Notification.Action.Builder(null, "Siguiente", nextPi).build())
            .addAction(Notification.Action.Builder(null, "Me gusta", favPi).build())
            .build()
        @Suppress("DEPRECATION")
        val sbnEs = StatusBarNotification("com.example.esplayer", "com.example.esplayer", 1002, null, 10574, 0, 0, notifEs, android.os.Process.myUserHandle(), 1001L)
        assertEquals(prevPi, WaveBridgeNotificationListener.findMediaActionIntent(listOf(sbnEs), RemoteAction.PREVIOUS))
        assertEquals(pausePi, WaveBridgeNotificationListener.findMediaActionIntent(listOf(sbnEs), RemoteAction.PLAY))
        assertEquals(nextPi, WaveBridgeNotificationListener.findMediaActionIntent(listOf(sbnEs), RemoteAction.NEXT))
        assertNull(WaveBridgeNotificationListener.findMediaActionIntent(listOf(sbnEs), RemoteAction.PAUSE))

        val notifZh = Notification.Builder(ctx, "ch")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("歌曲")
            .setContentText("歌手")
            .addAction(Notification.Action.Builder(null, "上一首", prevPi).build())
            .addAction(Notification.Action.Builder(null, "暂停", pausePi).build())
            .addAction(Notification.Action.Builder(null, "下一首", nextPi).build())
            .addAction(Notification.Action.Builder(null, "收藏", favPi).build())
            .build()
        @Suppress("DEPRECATION")
        val sbnZh = StatusBarNotification("com.example.zhplayer", "com.example.zhplayer", 1003, null, 10575, 0, 0, notifZh, android.os.Process.myUserHandle(), 1002L)
        assertEquals(prevPi, WaveBridgeNotificationListener.findMediaActionIntent(listOf(sbnZh), RemoteAction.PREVIOUS))
        assertEquals(pausePi, WaveBridgeNotificationListener.findMediaActionIntent(listOf(sbnZh), RemoteAction.PAUSE))
        assertEquals(nextPi, WaveBridgeNotificationListener.findMediaActionIntent(listOf(sbnZh), RemoteAction.NEXT))

        val svc = ShizukuAudioUserService(ctx)
        assertFalse(svc.dispatchMediaCommand(null, "com.skiy.lane", "", "SEEK_TO", 50_000L))
        val directSession = MediaSession(ctx, "DirectTokenSession")
        assertTrue(svc.dispatchMediaCommand(directSession.sessionToken, "com.skiy.lane", "", "SEEK_TO", 50_000L))
        directSession.release()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun playingPositionHeartbeatDuringVerifyWindowDoesNotSuppressPauseOrSeekFallback() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val mm = app.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        val session = MediaSession(app, "LaneHeartbeat")
        val ctrl = MediaController(app, session.sessionToken)
        val playing1 = PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SEEK_TO)
            .setState(PlaybackState.STATE_PLAYING, 40_000L, 1.0f, 10_000L)
            .build()
        val shadowCtrl = Shadows.shadowOf(ctrl).apply {
            setPackageName("com.skiy.lane")
            setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, "Beat Track")
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, "Artist")
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, 200_000L)
                    .build()
            )
            setPlaybackState(playing1)
        }
        Shadows.shadowOf(mm).addController(ctrl)

        val fakeElapsed = java.util.concurrent.atomic.AtomicLong(10_000L)
        val fallbackCalls = mutableListOf<RemoteCommandPayload>()
        val testScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val monitor = com.ilya.tvstream.sender.metadata.ActiveMediaMonitor(
            context = app,
            workScope = testScope,
            clockElapsedMs = { fakeElapsed.get() },
            commandFallback = com.ilya.tvstream.sender.metadata.MediaCommandFallback { _, cmd ->
                fallbackCalls += cmd
                true
            },
            commandVerifyDelayMs = 150L
        ) { _, _ -> }

        monitor.start()
        runCurrent()

        // 1) PAUSE rejected by Lane, while normal playback ticks +60ms during the verification window
        monitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.PAUSE))
        advanceTimeBy(30L)
        fakeElapsed.set(10_030L)
        val playingTick2 = PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SEEK_TO)
            .setState(PlaybackState.STATE_PLAYING, 40_030L, 1.0f, 10_030L)
            .build()
        shadowCtrl.setPlaybackState(playingTick2)
        shadowCtrl.executeOnPlaybackStateChanged(playingTick2)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        advanceTimeBy(150L)
        runCurrent()
        assertEquals(
            "Expected PAUSE fallback even though PLAYING position/updateTime ticked during verify window",
            listOf(RemoteCommandPayload(RemoteAction.PAUSE)),
            fallbackCalls
        )

        // 2) SEEK_TO(140_000L) rejected while normal forward playback ticks +40ms -> must still fire fallback!
        fallbackCalls.clear()
        monitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.SEEK_TO, seekPositionMs = 140_000L))
        advanceTimeBy(40L)
        fakeElapsed.set(10_070L)
        val playingTick3 = PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SEEK_TO)
            .setState(PlaybackState.STATE_PLAYING, 40_070L, 1.0f, 10_070L)
            .build()
        shadowCtrl.setPlaybackState(playingTick3)
        shadowCtrl.executeOnPlaybackStateChanged(playingTick3)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        advanceTimeBy(150L)
        runCurrent()
        assertEquals(listOf(RemoteCommandPayload(RemoteAction.SEEK_TO, 140_000L)), fallbackCalls)
    }

    @Test
    fun shizukuAudioUserServiceLinksClientTokenDeathAndTriggersExit() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        var exitCalls = 0
        val svc = ShizukuAudioUserService(ctx) { exitCalls++ }
        assertTrue(SenderForegroundService.SHIZUKU_USER_SERVICE_VERSION >= 4)

        svc.registerClientToken(Binder())
        svc.onClientProcessDiedForTest()
        assertEquals(1, exitCalls)

        svc.destroy()
        assertEquals(2, exitCalls)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun activeMediaMonitorRetainsRecentYoutubeEndSessionOverPausedMusicPlayer() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        enableNotificationListener(app)
        val fakeElapsed = AtomicLong(10_000L)
        val emissions = mutableListOf<NowPlayingPayload?>()
        val testScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))

        val laneSession = MediaSession(app, "LaneBg")
        val laneCtrl = MediaController(app, laneSession.sessionToken)
        val shadowLane = Shadows.shadowOf(laneCtrl).apply {
            setPackageName("com.skiy.lane")
            setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, "Background Track")
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, 180_000L)
                    .build()
            )
            setPlaybackState(
                PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE)
                    .setState(PlaybackState.STATE_PAUSED, 45_000L, 1.0f, 5_000L)
                    .build()
            )
        }

        val ytSession = MediaSession(app, "YouTubeFg")
        val ytCtrl = MediaController(app, ytSession.sessionToken)
        val shadowYt = Shadows.shadowOf(ytCtrl).apply {
            setPackageName("app.revanced.android.youtube")
            setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, "Ended Video")
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, 600_000L)
                    .build()
            )
            setPlaybackState(
                PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SEEK_TO)
                    .setState(PlaybackState.STATE_PLAYING, 599_000L, 1.0f, 10_000L)
                    .build()
            )
        }

        val mm = app.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        Shadows.shadowOf(mm).addController(laneCtrl)
        Shadows.shadowOf(mm).addController(ytCtrl)

        val monitor = ActiveMediaMonitor(
            context = app,
            workScope = testScope,
            clockElapsedMs = { fakeElapsed.get() }
        ) { np, _ ->
            emissions += np
        }
        monitor.start()
        runCurrent()
        assertEquals("app.revanced.android.youtube", emissions.last()?.packageName)

        // Video hits end -> STATE_NONE(0), position=0, metadata intact; 15s later still holds YouTube over paused Lane
        fakeElapsed.set(25_000L)
        val ytEnded = PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_SEEK_TO)
            .setState(PlaybackState.STATE_NONE, 0L, 1.0f, 11_000L)
            .build()
        shadowYt.setPlaybackState(ytEnded)
        shadowYt.executeOnPlaybackStateChanged(ytEnded)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        monitor.refreshNow()
        runCurrent()
        assertEquals("app.revanced.android.youtube", emissions.last()?.packageName)
        assertEquals("Ended Video", emissions.last()?.title)

        // When user hits Play in Lane -> switches immediately to Lane
        fakeElapsed.set(26_000L)
        val lanePlaying = PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE)
            .setState(PlaybackState.STATE_PLAYING, 45_000L, 1.0f, 26_000L)
            .build()
        shadowLane.setPlaybackState(lanePlaying)
        shadowLane.executeOnPlaybackStateChanged(lanePlaying)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        monitor.refreshNow()
        runCurrent()
        assertEquals("com.skiy.lane", emissions.last()?.packageName)

        monitor.stop()
        laneSession.release()
        ytSession.release()
    }

    @Suppress("DEPRECATION")
    @Test
    fun phoneRemoteVolumeSessionMapsRelativeAndAbsoluteVolumeWithoutMediaButtonFlag() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val deltas = mutableListOf<Int>()
        val absolutes = mutableListOf<Int>()
        var muteToggles = 0

        val helper = PhoneRemoteVolumeSession(
            context = ctx,
            onAdjustVolumeDelta = { deltas += it },
            onSetVolumePercent = { absolutes += it },
            onToggleMute = { muteToggles++ }
        )
        helper.update(enabled = true, volumePercent = 65, muted = false, receiverLabel = "Living Room TV")

        val session = helper.sessionForTest()!!
        val controller = session.controller
        assertEquals(0L, controller.flags and MediaSession.FLAG_HANDLES_MEDIA_BUTTONS.toLong())
        val vp = helper.volumeProviderForTest()!!
        assertEquals(android.media.VolumeProvider.VOLUME_CONTROL_ABSOLUTE, vp.volumeControl)
        assertEquals(100, vp.maxVolume)
        assertEquals(65, vp.currentVolume)

        vp.onAdjustVolume(AudioManager.ADJUST_RAISE)
        vp.onAdjustVolume(AudioManager.ADJUST_LOWER)
        vp.onAdjustVolume(AudioManager.ADJUST_TOGGLE_MUTE)
        vp.onSetVolumeTo(42)

        assertEquals(listOf(5, -5), deltas)
        assertEquals(1, muteToggles)
        assertEquals(listOf(42), absolutes)

        helper.update(enabled = true, volumePercent = 42, muted = true, receiverLabel = "Living Room TV")
        assertEquals(0, vp.currentVolume)

        helper.update(enabled = false, volumePercent = 42, muted = false, receiverLabel = null)
        assertNull(helper.sessionForTest())
    }

    @Suppress("DEPRECATION")
    @Test
    fun phoneRemoteVolumeSessionRefreshPriorityPreservesZeroMediaButtonFlagAndPlayingState() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val helper = PhoneRemoteVolumeSession(
            context = ctx,
            onAdjustVolumeDelta = {},
            onSetVolumePercent = {},
            onToggleMute = {}
        )
        // Safe no-op when disabled
        helper.refreshPriority()
        assertNull(helper.sessionForTest())

        helper.update(enabled = true, volumePercent = 50, muted = false, receiverLabel = "Living Room TV")
        val session = helper.sessionForTest()!!
        assertEquals(0, helper.refreshPriorityCountForTest())

        helper.refreshPriority()
        assertEquals(1, helper.refreshPriorityCountForTest())
        assertTrue(session.isActive)
        assertEquals(PlaybackState.STATE_PLAYING, helper.lastPlaybackStateForTest()?.state)
        assertEquals(0L, helper.lastPlaybackStateForTest()?.actions)
        assertEquals(0L, session.controller.flags and MediaSession.FLAG_HANDLES_MEDIA_BUTTONS.toLong())

        helper.release()
    }

    @Test
    fun activeMediaMonitorSignalsExternalActivityOnlyOnTransitionsAndIgnoresRoutinePlayingTicks() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val listenerComp = ComponentName(app, com.ilya.tvstream.sender.metadata.WaveBridgeNotificationListener::class.java)
        android.provider.Settings.Secure.putString(
            app.contentResolver,
            "enabled_notification_listeners",
            listenerComp.flattenToString()
        )

        var activitySignals = 0
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val monitor = ActiveMediaMonitor(
            context = app,
            workScope = scope,
            onExternalSessionActivity = { activitySignals++ }
        ) { _, _ -> }

        val session = MediaSession(app, "PlayerVolPriority")
        val pbPlaying1 = PlaybackState.Builder()
            .setState(PlaybackState.STATE_PLAYING, 1_000L, 1.0f)
            .build()
        val pbPlayingTick1 = PlaybackState.Builder()
            .setState(PlaybackState.STATE_PLAYING, 4_000L, 1.0f)
            .build()
        val pbPlayingTick2 = PlaybackState.Builder()
            .setState(PlaybackState.STATE_PLAYING, 7_000L, 1.0f)
            .build()
        val pbPaused = PlaybackState.Builder()
            .setState(PlaybackState.STATE_PAUSED, 7_500L, 0.0f)
            .build()
        val pbResumed = PlaybackState.Builder()
            .setState(PlaybackState.STATE_PLAYING, 8_000L, 1.0f)
            .build()
        val ctrl = MediaController(app, session.sessionToken)
        val shadowCtrl = Shadows.shadowOf(ctrl)
        shadowCtrl.setPackageName("com.skiy.lane")
        shadowCtrl.setPlaybackState(pbPlaying1)

        val msm = app.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        Shadows.shadowOf(msm).addController(ctrl)

        monitor.start()
        assertEquals(1, activitySignals)

        // Routine 3s STATE_PLAYING position ticks and refreshNow() must NOT re-trigger priority spam
        shadowCtrl.setPlaybackState(pbPlayingTick1)
        shadowCtrl.executeOnPlaybackStateChanged(pbPlayingTick1)
        shadowCtrl.setPlaybackState(pbPlayingTick2)
        shadowCtrl.executeOnPlaybackStateChanged(pbPlayingTick2)
        monitor.refreshNow()
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1, activitySignals)

        // Real transition PAUSED -> PLAYING triggers priority refresh once
        shadowCtrl.setPlaybackState(pbPaused)
        shadowCtrl.executeOnPlaybackStateChanged(pbPaused)
        assertEquals(1, activitySignals)
        shadowCtrl.setPlaybackState(pbResumed)
        shadowCtrl.executeOnPlaybackStateChanged(pbResumed)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(2, activitySignals)

        monitor.stop()
        session.release()
    }

    @Test
    fun autoDndControllerSavesRestoresPriorityFilterAndHonorsPolicyAccessAndExistingDnd() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNm = Shadows.shadowOf(nm)

        // 1) Without policy access -> leaves interruption filter untouched
        shadowNm.setNotificationPolicyAccessGranted(false)
        nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
        val controller = AutoDndController(ctx)
        assertFalse(controller.hasPolicyAccess())
        controller.syncState(enabled = true, streaming = true)
        assertEquals(NotificationManager.INTERRUPTION_FILTER_ALL, nm.currentInterruptionFilter)

        // 2) With policy access & enabled + streaming -> enters PRIORITY and restores ALL on stop
        shadowNm.setNotificationPolicyAccessGranted(true)
        assertTrue(controller.hasPolicyAccess())
        controller.syncState(enabled = true, streaming = true)
        assertEquals(NotificationManager.INTERRUPTION_FILTER_PRIORITY, nm.currentInterruptionFilter)

        controller.syncState(enabled = true, streaming = false)
        assertEquals(NotificationManager.INTERRUPTION_FILTER_ALL, nm.currentInterruptionFilter)

        // 3) Surviving process restart/force-stop: new AutoDndController instance must still restore ALL
        nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
        controller.syncState(enabled = true, streaming = true)
        assertEquals(NotificationManager.INTERRUPTION_FILTER_PRIORITY, nm.currentInterruptionFilter)
        val restartedController = AutoDndController(ctx)
        restartedController.syncState(enabled = false, streaming = false)
        assertEquals(NotificationManager.INTERRUPTION_FILTER_ALL, nm.currentInterruptionFilter)

        // 4) If user already had DND active before stream, WaveBridge must NOT overwrite it on stop (even after restart)
        nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALARMS)
        restartedController.syncState(enabled = true, streaming = true)
        assertEquals(NotificationManager.INTERRUPTION_FILTER_ALARMS, nm.currentInterruptionFilter)
        AutoDndController(ctx).syncState(enabled = true, streaming = false)
        assertEquals(NotificationManager.INTERRUPTION_FILTER_ALARMS, nm.currentInterruptionFilter)
    }

    @Test
    fun btTargetSelectorMergesNsdDiscoveredReceiversWithoutDuplicates() {
        val initial = listOf(
            PairedTvTarget("Living Room TV", "AA:BB:CC:11:22:33", null)
        )
        val merged = BtTargetSelector.mergeLanDiscovery(
            existing = initial,
            discovered = listOf(
                DiscoveredLanReceiver("Living Room TV", "192.168.1.25", 47820),
                DiscoveredLanReceiver("Bedroom TV", "192.168.1.30", 47820)
            )
        )
        assertEquals(2, merged.size)
        assertEquals("192.168.1.25", merged[0].lastLanIp)
        assertEquals("AA:BB:CC:11:22:33", merged[0].btAddress)
        assertEquals("Bedroom TV", merged[1].name)
        assertEquals("192.168.1.30", merged[1].lastLanIp)
        assertNull(merged[1].btAddress)

        assertTrue(MainActivity.shouldInterceptVolumeKey(isStreaming = true, android.view.KeyEvent.KEYCODE_VOLUME_UP))
        assertFalse(MainActivity.shouldInterceptVolumeKey(isStreaming = false, android.view.KeyEvent.KEYCODE_VOLUME_UP))
    }

    @Test
    fun stopStreamingSessionPreventsShizukuPipeClosedErrorAndDiscardsStaleCaptureErrorRace() {
        val serviceController = Robolectric.buildService(SenderForegroundService::class.java).create()
        val service = serviceController.get()

        val captureField = SenderForegroundService::class.java.getDeclaredField("captureController").apply {
            isAccessible = true
        }
        val captureController = captureField.get(service) as com.ilya.tvstream.sender.capture.AudioCaptureController

        val shizukuField = SenderForegroundService::class.java.getDeclaredField("shizukuAudioService").apply {
            isAccessible = true
        }
        val pipeIn = java.io.PipedInputStream()
        val pipeOut = java.io.PipedOutputStream(pipeIn)
        val started = java.util.concurrent.CountDownLatch(1)
        val worker = Thread {
            started.countDown()
            captureController.pumpShizukuPipeLoop(java.io.DataInputStream(pipeIn), standaloneForTest = true)
        }
        worker.start()
        assertTrue(started.await(1, java.util.concurrent.TimeUnit.SECONDS))
        Thread.sleep(40)

        val fakeShizuku = object : com.ilya.tvstream.sender.shizuku.IShizukuAudioService.Stub() {
            override fun registerClientToken(clientToken: android.os.IBinder?) {}

            override fun startCaptureLoopback(
                uid: Int,
                writeFd: android.os.ParcelFileDescriptor?,
                clientToken: android.os.IBinder?
            ): String? = null

            override fun stopCapture() {
                runCatching { pipeOut.close() }
                worker.join(1000)
            }

            override fun dispatchMediaCommand(
                token: android.media.session.MediaSession.Token?,
                packageName: String?,
                action: String?,
                actionLabel: String?,
                seekPosMs: Long
            ): Boolean = false

            override fun destroy() {}

            override fun installApkStream(
                apkFd: android.os.ParcelFileDescriptor?,
                sizeBytes: Long
            ): String? {
                apkFd?.close()
                return null
            }

            override fun grantWaveBridgePermissions(clientToken: android.os.IBinder?): String = "{}"

            override fun startCaptureLoopbackFiltered(
                sampleRateHz: Int,
                writeFd: android.os.ParcelFileDescriptor?,
                deathToken: android.os.IBinder?,
                filterMode: Int,
                targetUids: IntArray?
            ): String? = null
        }
        shizukuField.set(service, fakeShizuku)

        // Simulate user stopping stream while Shizuku pipe is open
        service.stopStreamingSession("Звук возвращён на телефон")
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        assertFalse(worker.isAlive)
        assertEquals("Звук возвращён на телефон", service.uiState.value.statusBanner)
        assertNull("Normal stop must not record Shizuku closed error", service.uiState.value.diagnostics.lastError)

        // Also guard against an already-queued onCaptureError race scheduled right before user stop
        val onErrField = com.ilya.tvstream.sender.capture.AudioCaptureController::class.java
            .getDeclaredField("onCaptureError").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val onCaptureError = onErrField.get(captureController) as (String) -> Unit
        val queued = java.util.concurrent.CountDownLatch(1)
        Thread {
            onCaptureError("Shizuku pipe closed")
            queued.countDown()
        }.start()
        assertTrue(queued.await(1, java.util.concurrent.TimeUnit.SECONDS))

        service.stopStreamingSession("Звук возвращён на телефон")
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        assertEquals("Звук возвращён на телефон", service.uiState.value.statusBanner)
        assertNull("Stale capture error must not overwrite user stop", service.uiState.value.diagnostics.lastError)

        serviceController.destroy()
    }

    @Test
    fun trackChangeWithCachedLyricsEnqueuesNowPlayingStrictlyBeforeLyricsUpdate() {
        val serviceController = Robolectric.buildService(SenderForegroundService::class.java).create()
        val service = serviceController.get()

        val transportField = SenderForegroundService::class.java.getDeclaredField("transportManager").apply { isAccessible = true }
        val transport = transportField.get(service)
        val activeField = transport.javaClass.getDeclaredField("active").apply { isAccessible = true }
        val sessionActField = transport.javaClass.getDeclaredField("sessionActivated").apply { isAccessible = true }
        val controlChField = transport.javaClass.getDeclaredField("controlChannel").apply { isAccessible = true }
        (activeField.get(transport) as java.util.concurrent.atomic.AtomicBoolean).set(true)
        (sessionActField.get(transport) as java.util.concurrent.atomic.AtomicBoolean).set(true)
        @Suppress("UNCHECKED_CAST")
        val controlChannel = controlChField.get(transport) as kotlinx.coroutines.channels.Channel<com.ilya.tvstream.shared.protocol.RawFrame>

        val uiFlowField = SenderForegroundService::class.java.getDeclaredField("_uiState").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val uiFlow = uiFlowField.get(service) as kotlinx.coroutines.flow.MutableStateFlow<com.ilya.tvstream.sender.service.PhoneSenderUiState>
        uiFlow.value = uiFlow.value.copy(isStreaming = true)

        val np = NowPlayingPayload(
            packageName = "com.skiy.lane",
            title = "Hooked Up",
            artist = "Jamiroquai",
            album = "Emergency",
            durationMs = 276_000L,
            isPlaying = true
        )
        val trackKey = com.ilya.tvstream.shared.lyrics.LrcParser.trackIdentityKey(np)
        val cachedLyrics = com.ilya.tvstream.shared.protocol.LyricsPayload(
            trackKey = trackKey,
            status = com.ilya.tvstream.shared.protocol.LyricsStatus.SYNCED,
            source = "LRCLIB",
            lines = listOf(com.ilya.tvstream.shared.protocol.LyricsLine(1_000L, "Line 1"))
        )

        val lyricsRepoField = SenderForegroundService::class.java.getDeclaredField("lyricsRepository").apply { isAccessible = true }
        val lyricsRepo = lyricsRepoField.get(service)
        val memCacheField = lyricsRepo.javaClass.getDeclaredField("memCache").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val memCache = memCacheField.get(lyricsRepo) as MutableMap<String, com.ilya.tvstream.shared.protocol.LyricsPayload>
        memCache[trackKey] = cachedLyrics

        val mediaMonitorField = SenderForegroundService::class.java.getDeclaredField("mediaMonitor").apply { isAccessible = true }
        val monitor = mediaMonitorField.get(service)
        val onMetaField = ActiveMediaMonitor::class.java.getDeclaredField("onMetadataUpdated").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val onMetadataUpdated = onMetaField.get(monitor) as (NowPlayingPayload?, ByteArray?) -> Unit

        onMetadataUpdated(np, null)

        val types = mutableListOf<com.ilya.tvstream.shared.protocol.MsgType>()
        while (true) {
            val frame = controlChannel.tryReceive().getOrNull() ?: break
            types += frame.type
        }
        val npIdx = types.indexOf(com.ilya.tvstream.shared.protocol.MsgType.NOW_PLAYING)
        val lyrIdx = types.indexOf(com.ilya.tvstream.shared.protocol.MsgType.LYRICS_UPDATE)
        assertTrue("Expected NOW_PLAYING before LYRICS_UPDATE, got $types", npIdx >= 0 && lyrIdx > npIdx)

        serviceController.destroy()
    }

    @Test
    @Config(sdk = [34], qualifiers = "ru")
    fun senderForegroundServiceOnConfigurationChangedRelocalizesBannerAndNotification() {
        val serviceController = Robolectric.buildService(SenderForegroundService::class.java).create()
        val service = serviceController.get()

        val uiFlowField = SenderForegroundService::class.java.getDeclaredField("_uiState").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val uiFlow = uiFlowField.get(service) as kotlinx.coroutines.flow.MutableStateFlow<com.ilya.tvstream.sender.service.PhoneSenderUiState>
        uiFlow.value = uiFlow.value.copy(
            isStreaming = true,
            isReconnecting = false,
            targets = listOf(com.ilya.tvstream.sender.service.PairedTvTarget("AirPods Pro", "11:22:33:44:55:66", null)),
            selectedTargetIndex = 0,
            connectedReceiverName = "RT-G2 Next",
            captureModePreference = CaptureModePreference.SHIZUKU_SILENT,
            statusBanner = service.getString(R.string.phone_status_connected, "RT-G2 Next"),
            diagnostics = uiFlow.value.diagnostics.copy(
                captureActiveLabel = service.getString(R.string.phone_capture_label_shizuku),
                shizukuStatus = service.getString(R.string.phone_shizuku_status_active)
            )
        )
        assertEquals("Подключено к RT-G2 Next", service.uiState.value.statusBanner)

        val enCfg = android.content.res.Configuration(service.resources.configuration).apply {
            setLocale(java.util.Locale.ENGLISH)
        }
        @Suppress("DEPRECATION")
        service.resources.updateConfiguration(enCfg, service.resources.displayMetrics)
        service.onConfigurationChanged(enCfg)

        assertEquals("Connected to RT-G2 Next", service.uiState.value.statusBanner)
        assertEquals("Shizuku (Silent phone)", service.uiState.value.diagnostics.captureActiveLabel)
        assertEquals("Active (Silent phone)", service.uiState.value.diagnostics.shizukuStatus)
        val nm = service.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = nm.getNotificationChannel("wavebridge_sender_channel")
        assertEquals("WaveBridge TV Stream", channel?.name?.toString())
        val posted = Shadows.shadowOf(nm).allNotifications.lastOrNull()
        assertNotNull(posted)
        assertEquals(
            "Audio to TV • RT-G2 Next",
            posted!!.extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString()
        )
        assertEquals(
            "Shizuku (Silent phone)",
            posted.extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString()
        )

        serviceController.destroy()
    }

    @Test
    fun activeMediaMonitorDoesNotAdvanceDuringBufferingAndCorrectsMidStreamPositionDrift() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        var elapsedNow = 10_000L
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val emissions = mutableListOf<NowPlayingPayload?>()
        val monitor = ActiveMediaMonitor(
            context = app,
            workScope = scope,
            clockElapsedMs = { elapsedNow }
        ) { np, _ ->
            emissions += np
        }

        val session = MediaSession(app, "PlayerBuf")
        val meta = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, "Buffered Song")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "Artist B")
            .putLong(MediaMetadata.METADATA_KEY_DURATION, 200_000L)
            .build()
        val ctrl = MediaController(app, session.sessionToken)
        val shadowCtrl = Shadows.shadowOf(ctrl)
        shadowCtrl.setPackageName("com.skiy.lane")
        shadowCtrl.setMetadata(meta)
        val pbBuffering = PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SEEK_TO)
            .setState(PlaybackState.STATE_BUFFERING, 0L, 1.0f, 10_000L)
            .build()
        shadowCtrl.setPlaybackState(pbBuffering)

        val msm = app.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        Shadows.shadowOf(msm).addController(ctrl)

        monitor.start()
        assertTrue(emissions.isNotEmpty())
        assertFalse("STATE_BUFFERING must not advance lyrics/timeline timer ahead of audio", emissions.last()!!.isPlaying)

        // Buffering finishes 700ms later and audio starts at 0ms -> must publish PLAY anchor immediately
        elapsedNow = 10_700L
        val pbPlayingStart = PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SEEK_TO)
            .setState(PlaybackState.STATE_PLAYING, 0L, 1.0f, 10_700L)
            .build()
        shadowCtrl.setPlaybackState(pbPlayingStart)
        shadowCtrl.executeOnPlaybackStateChanged(pbPlayingStart)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        assertTrue(emissions.last()!!.isPlaying)
        assertEquals(0L, emissions.last()!!.positionMs)
        assertEquals(10_700L, emissions.last()!!.updatedAtRealtimeMs)

        // 1s later player reports genuine 260ms drift (< 800ms) with updated PlaybackState timestamp -> must resync
        elapsedNow = 11_700L
        val countBeforeDrift = emissions.size
        val pbDrifted = PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SEEK_TO)
            .setState(PlaybackState.STATE_PLAYING, 1_260L, 1.0f, 11_700L)
            .build()
        shadowCtrl.setPlaybackState(pbDrifted)
        shadowCtrl.executeOnPlaybackStateChanged(pbDrifted)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        assertTrue("Player PlaybackState timestamp update with 260ms drift must resync NowPlaying", emissions.size > countBeforeDrift)
        assertEquals(1_260L, emissions.last()!!.positionMs)
        monitor.stop()
        scope.cancel()
    }

    @Test
    fun phoneServicePropagatesAudioTrackLatencyFromHeartbeatAndResyncsLyricsOffset() {
        val serviceController = Robolectric.buildService(SenderForegroundService::class.java).create()
        val service = serviceController.get()

        service.onHeartbeatPong(
            rttMs = 30L,
            stats = com.ilya.tvstream.shared.protocol.HeartbeatPayload(
                clientTimeMs = 1_000L,
                jitterBufferMs = 160,
                audioTrackLatencyMs = 90
            )
        )
        assertEquals(90, service.uiState.value.diagnostics.audioTrackLatencyMs)
        assertEquals(160, service.uiState.value.diagnostics.receiverBufferMs)

        val np = NowPlayingPayload(packageName = "com.skiy.lane", title = "T1", artist = "A1", durationMs = 180_000L, isPlaying = true)
        val trackKey = com.ilya.tvstream.shared.lyrics.LrcParser.trackIdentityKey(np)
        val uiFlowField = SenderForegroundService::class.java.getDeclaredField("_uiState").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val uiFlow = uiFlowField.get(service) as kotlinx.coroutines.flow.MutableStateFlow<com.ilya.tvstream.sender.service.PhoneSenderUiState>
        uiFlow.value = uiFlow.value.copy(
            nowPlaying = np,
            lyrics = com.ilya.tvstream.shared.protocol.LyricsPayload(
                trackKey = trackKey,
                status = com.ilya.tvstream.shared.protocol.LyricsStatus.SYNCED,
                lines = listOf(com.ilya.tvstream.shared.protocol.LyricsLine(1_000L, "Hi"))
            )
        )

        service.adjustLyricsOffsetMs(-500L)
        assertEquals(-500L, service.uiState.value.lyricsOffsetMs)
        service.adjustLyricsOffsetMs(1_000L)
        assertEquals(500L, service.uiState.value.lyricsOffsetMs)
        service.resetLyricsOffsetMs()
        assertEquals(0L, service.uiState.value.lyricsOffsetMs)

        serviceController.destroy()
    }

    @Test
    fun artworkHttpFetchRetriesUsesTtlCooldownUserAgentMediaStyleFallbackAndServiceLruCache() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        enableNotificationListener(app)
        var elapsedNow = 10_000L
        var httpAttempts = 0
        val sampleBmp = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888).apply {
            eraseColor(AndroidColor.CYAN)
        }
        val samplePng = ByteArrayOutputStream().also { sampleBmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val emissions = mutableListOf<Pair<NowPlayingPayload?, ByteArray?>>()
        val monitor = ActiveMediaMonitor(
            context = app,
            workScope = scope,
            clockElapsedMs = { elapsedNow },
            httpRetryDelaysMs = listOf(0L, 0L),
            httpFetcher = { _ ->
                httpAttempts++
                if (httpAttempts <= 3) null else samplePng
            }
        ) { np, art ->
            emissions += np to art
        }

        // First track HTTP URL fails all 3 attempts -> puts URI in 30s TTL cooldown (not permanent)
        val uri = "https://art.example.invalid/cover.png"
        val session = MediaSession(app, "ArtRetrySession")
        val metaHttp = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, "Retry Song")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "Artist R")
            .putString(MediaMetadata.METADATA_KEY_ART_URI, uri)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, 120_000L)
            .build()
        val ctrl = MediaController(app, session.sessionToken)
        val shadowCtrl = Shadows.shadowOf(ctrl)
        shadowCtrl.setPackageName("com.music.test")
        shadowCtrl.setMetadata(metaHttp)
        shadowCtrl.setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 1_000L, 1.0f).build())
        Shadows.shadowOf(app.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager).addController(ctrl)

        monitor.start()
        assertEquals("Should retry transient HTTP artwork failures 3 times before cooldown", 3, httpAttempts)
        assertNull(emissions.last().second)

        // Immediate refresh inside 30s TTL must NOT hammer network
        monitor.refreshNow()
        assertEquals(3, httpAttempts)

        // After 31s cooldown expiry, refresh retries and succeeds on attempt 4
        elapsedNow += 31_000L
        monitor.refreshNow()
        assertEquals(4, httpAttempts)
        assertNotNull("Expected HTTP artwork after TTL cooldown expiry", emissions.last().second)

        // MediaStyle notification icon fallback MUST survive title reformatting/truncation for same package
        val nlsController = Robolectric.buildService(WaveBridgeNotificationListener::class.java).create()
        val nls = nlsController.get()
        nls.onListenerConnected()
        val largeBmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).apply { eraseColor(AndroidColor.GREEN) }
        val mediaNotif = Notification.Builder(app, "media")
            .setContentTitle("Completely Reformatted Widget Header")
            .setContentText("Artist X")
            .setLargeIcon(Icon.createWithBitmap(largeBmp))
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .build()
        @Suppress("DEPRECATION")
        val sbn = StatusBarNotification(
            "com.music.test",
            "com.music.test",
            42,
            null,
            1000,
            0,
            0,
            mediaNotif,
            android.os.Process.myUserHandle(),
            1_000L
        )
        nls.onNotificationPosted(sbn)
        val metaMismatchedTitle = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, "Track Official Title")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "Artist X")
            .putLong(MediaMetadata.METADATA_KEY_DURATION, 150_000L)
            .build()
        shadowCtrl.setMetadata(metaMismatchedTitle)
        shadowCtrl.executeOnMetadataChanged(metaMismatchedTitle)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertNotNull("Active MediaStyle largeIcon must be retained even if notification title text differs", emissions.last().second)

        // Service artwork LRU serves earlier track hash after rapid track switch
        val svcController = Robolectric.buildService(SenderForegroundService::class.java).create()
        val svc = svcController.get()
        val tmField = SenderForegroundService::class.java.getDeclaredField("transportManager").apply { isAccessible = true }
        val tm = tmField.get(svc)
        val activeField = tm.javaClass.getDeclaredField("active").apply { isAccessible = true }
        val activatedField = tm.javaClass.getDeclaredField("sessionActivated").apply { isAccessible = true }
        val ctrlChanField = tm.javaClass.getDeclaredField("controlChannel").apply { isAccessible = true }
        (activeField.get(tm) as java.util.concurrent.atomic.AtomicBoolean).set(true)
        (activatedField.get(tm) as java.util.concurrent.atomic.AtomicBoolean).set(true)
        @Suppress("UNCHECKED_CAST")
        val ctrlChan = ctrlChanField.get(tm) as kotlinx.coroutines.channels.Channel<com.ilya.tvstream.shared.protocol.RawFrame>

        val mmField = SenderForegroundService::class.java.getDeclaredField("mediaMonitor").apply { isAccessible = true }
        val svcMonitor = mmField.get(svc)
        val onMetaField = ActiveMediaMonitor::class.java.getDeclaredField("onMetadataUpdated").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val onMetaUpdated = onMetaField.get(svcMonitor) as (NowPlayingPayload?, ByteArray?) -> Unit

        val oldBytes = byteArrayOf(11, 22, 33, 44)
        val newBytes = byteArrayOf(55, 66, 77, 88)
        onMetaUpdated(NowPlayingPayload("Old", "A", packageName = "com.music.test", artworkHash = "hash_old"), oldBytes)
        onMetaUpdated(NowPlayingPayload("New", "A", packageName = "com.music.test", artworkHash = "hash_new"), newBytes)
        while (ctrlChan.tryReceive().isSuccess) Unit

        svc.onArtworkRequested("hash_old")
        val resentFrame = ctrlChan.tryReceive().getOrNull()
        assertNotNull("Service LRU must still serve hash_old after rapid track switch", resentFrame)
        assertEquals(com.ilya.tvstream.shared.protocol.MsgType.ALBUM_ART, resentFrame!!.type)
        val pkt = com.ilya.tvstream.shared.protocol.AlbumArtPacket.fromByteArray(resentFrame.payload)
        assertEquals("hash_old", pkt.artworkHash)

        // Verify defaultFetchHttpBytes sends User-Agent over real loopback socket
        val server = java.net.ServerSocket(0)
        var observedUserAgent = ""
        val serverThread = Thread {
            runCatching {
                server.accept().use { sock ->
                    val reader = sock.getInputStream().bufferedReader()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("User-Agent:", ignoreCase = true)) {
                            observedUserAgent = line
                        }
                    }
                    val out = sock.getOutputStream()
                    out.write("HTTP/1.1 200 OK\r\nContent-Length: ${samplePng.size}\r\nConnection: close\r\n\r\n".toByteArray())
                    out.write(samplePng)
                    out.flush()
                }
            }
        }.apply { start() }
        val fetchMethod = ActiveMediaMonitor::class.java.getDeclaredMethod("defaultFetchHttpBytes", String::class.java).apply {
            isAccessible = true
        }
        val fetched = fetchMethod.invoke(monitor, "http://127.0.0.1:${server.localPort}/cover.png") as ByteArray?
        serverThread.join(1_500L)
        runCatching { server.close() }
        assertNotNull(fetched)
        assertTrue("HTTP fetch must send non-empty User-Agent header, got '$observedUserAgent'", observedUserAgent.contains("WaveBridge", ignoreCase = true))

        svcController.destroy()
        nls.onNotificationRemoved(sbn)
        nls.onListenerDisconnected()
        nlsController.destroy()
        monitor.stop()
        session.release()
        scope.cancel()
    }

    @Test
    fun shizukuMmapReacquireOnlyRunsExplicitlyStopsEarlyWhenNonZeroResumesAndFallsBackWhenStuck() {
        val svcController = Robolectric.buildService(SenderForegroundService::class.java).create()
        val svc = svcController.get()
        val uiFlowField = SenderForegroundService::class.java.getDeclaredField("_uiState").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val uiFlow = uiFlowField.get(svc) as kotlinx.coroutines.flow.MutableStateFlow<com.ilya.tvstream.sender.service.PhoneSenderUiState>
        val zeroField = SenderForegroundService::class.java.getDeclaredField("rawShizukuZeroPcmActive").apply { isAccessible = true }

        val sentActions = java.util.Collections.synchronizedList(mutableListOf<RemoteAction>())
        val mmField = SenderForegroundService::class.java.getDeclaredField("mediaMonitor").apply { isAccessible = true }
        val monitor = mmField.get(svc) as ActiveMediaMonitor
        val app = ApplicationProvider.getApplicationContext<Application>()
        val session = MediaSession(app, "ReacquireSession")
        val ctrl = MediaController(app, session.sessionToken)
        val shadowCtrl = Shadows.shadowOf(ctrl)
        shadowCtrl.setPackageName("com.skiy.lane")
        val msm = app.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        Shadows.shadowOf(msm).addController(ctrl)
        val fallbackField = ActiveMediaMonitor::class.java.getDeclaredField("commandFallback").apply { isAccessible = true }
        fallbackField.set(monitor, com.ilya.tvstream.sender.metadata.MediaCommandFallback { _, cmd ->
            sentActions += cmd.action
            true
        })
        monitor.pinPackageForBridgeForTest("com.skiy.lane")
        shadowCtrl.setPlaybackState(
            PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS)
                .setState(PlaybackState.STATE_PLAYING, 5_000L, 1.0f)
                .build()
        )
        monitor.start()

        // Case 1: Stream recovers after PAUSE -> PLAY -> must NOT invoke NEXT/PREVIOUS
        zeroField.setBoolean(svc, true)
        uiFlow.value = uiFlow.value.copy(
            isStreaming = true,
            captureModePreference = CaptureModePreference.SHIZUKU_SILENT,
            shizukuMmapSilenceHint = true,
            nowPlaying = NowPlayingPayload("T", "A", packageName = "com.skiy.lane", isPlaying = true, supportsNext = true, supportsPrevious = true)
        )
        assertTrue(sentActions.isEmpty()) // NEVER runs automatically!

        kotlinx.coroutines.runBlocking<Unit> {
            zeroField.setBoolean(svc, false) // simulates PCM becoming non-zero right after Pause->Play
            svc.performShizukuStreamReacquire(pausePlayDelayMs = 25L, waitNonZeroTimeoutMs = 40L)
        }
        val deadline1 = System.currentTimeMillis() + 1_000L
        while (sentActions.size < 2 && System.currentTimeMillis() < deadline1) {
            Thread.sleep(10L)
        }
        assertEquals(listOf(RemoteAction.PAUSE, RemoteAction.PLAY), sentActions.toList())
        assertFalse(svc.uiState.value.isReacquiringShizukuAudio)

        // Case 2: Stream stays zero after PAUSE -> PLAY -> NEVER disrupts track queue with NEXT/PREVIOUS
        sentActions.clear()
        zeroField.setBoolean(svc, true)
        kotlinx.coroutines.runBlocking<Unit> {
            svc.performShizukuStreamReacquire(pausePlayDelayMs = 25L, waitNonZeroTimeoutMs = 40L)
        }
        val deadline2 = System.currentTimeMillis() + 1_000L
        while (sentActions.size < 2 && System.currentTimeMillis() < deadline2) {
            Thread.sleep(10L)
        }
        assertEquals(
            listOf(RemoteAction.PAUSE, RemoteAction.PLAY),
            sentActions.toList()
        )
        assertFalse(svc.uiState.value.isReacquiringShizukuAudio)

        monitor.stop()
        session.release()
        svcController.destroy()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun activeMediaMonitorRequiresRepeatedTimeoutsAndRespectsTtlBeforeBridgePinning() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val nowMs = AtomicLong(10_000L)
        val fallbackCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val monitor = ActiveMediaMonitor(
            context = app,
            workScope = CoroutineScope(dispatcher + SupervisorJob()),
            clockElapsedMs = { nowMs.get() },
            commandFallback = com.ilya.tvstream.sender.metadata.MediaCommandFallback { _, _ ->
                fallbackCalls.incrementAndGet()
                true
            },
            commandVerifyDelayMs = 180L,
            onMetadataUpdated = { _, _ -> }
        )
        val session = MediaSession(app, "BridgeTtlSession")
        val ctrl = MediaController(app, session.sessionToken)
        Shadows.shadowOf(ctrl).setPackageName("com.slow.player")
        Shadows.shadowOf(ctrl).setPlaybackState(
            PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE)
                .setState(PlaybackState.STATE_PAUSED, 5_000L, 1.0f)
                .build()
        )
        Shadows.shadowOf(app.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager).addController(ctrl)
        monitor.start()
        try {
            // Timeout #1: executes fallback once, does NOT pin package immediately
            monitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.PLAY))
            advanceTimeBy(180L)
            runCurrent()
            assertEquals(1, fallbackCalls.get())
            assertFalse("First single timeout must not permanently pin package to bridge", monitor.isBridgePinnedForTest("com.slow.player"))

            // Immediate follow-up BEFORE verify delay should NOT bypass direct dispatch yet (still 0 extra fallback immediately)
            monitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.PLAY))
            runCurrent()
            assertEquals(1, fallbackCalls.get())

            // Timeout #2 (consecutive): now pins package with TTL
            advanceTimeBy(180L)
            runCurrent()
            assertEquals(2, fallbackCalls.get())
            assertTrue("Consecutive timeouts should temporarily pin package", monitor.isBridgePinnedForTest("com.slow.player"))

            // While pinned, command goes directly to fallback without waiting 180ms
            monitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.PAUSE))
            runCurrent()
            assertEquals(3, fallbackCalls.get())

            // After TTL expires, pin clears so direct MediaController dispatch is retried
            nowMs.addAndGet(ActiveMediaMonitor.BRIDGE_PIN_TTL_MS + 1_000L)
            assertFalse(monitor.isBridgePinnedForTest("com.slow.player"))

            // Healthy confirmation between isolated timeouts MUST reset consecutive failure counter to 0
            monitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.PLAY))
            advanceTimeBy(180L)
            runCurrent()
            assertEquals(4, fallbackCalls.get()) // failure #1

            monitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.PLAY))
            Shadows.shadowOf(ctrl).setPlaybackState(
                PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE)
                    .setState(PlaybackState.STATE_PLAYING, 5_100L, 1.0f)
                    .build()
            )
            Shadows.shadowOf(ctrl).executeOnPlaybackStateChanged(ctrl.playbackState)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            runCurrent() // fast confirmation cancels verify job -> MUST still reset failure counter!

            monitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.PAUSE))
            advanceTimeBy(180L)
            runCurrent()
            assertEquals(5, fallbackCalls.get())
            assertFalse(
                "Isolated timeouts separated by a healthy confirmed command must NOT pin package",
                monitor.isBridgePinnedForTest("com.slow.player")
            )
        } finally {
            monitor.stop()
            session.release()
        }
    }

    @Suppress("DEPRECATION")
    @Test
    fun wifiLockModeSelectsHighPerfBeforeApi34AndLowLatencyFromApi34() {
        assertEquals(
            android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF,
            SenderForegroundService.wifiLockModeForApi(android.os.Build.VERSION_CODES.TIRAMISU)
        )
        assertEquals(
            android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY,
            SenderForegroundService.wifiLockModeForApi(android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        )
        assertEquals(
            android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF,
            SenderForegroundService.wifiLockModeForProfile(
                LatencyProfile.MUSIC,
                android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE
            )
        )
        assertEquals(
            android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY,
            SenderForegroundService.wifiLockModeForProfile(
                LatencyProfile.VIDEO,
                android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE
            )
        )
    }

    @Test
    fun waveBridgeVolumeAccessibilityServiceFiltersVolumeKeysOnlyWhenStreamingAndEnabled() {
        val svcController = Robolectric.buildService(SenderForegroundService::class.java).create()
        val senderService = svcController.get()
        val uiFlowField = SenderForegroundService::class.java.getDeclaredField("_uiState").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val uiFlow = uiFlowField.get(senderService) as kotlinx.coroutines.flow.MutableStateFlow<com.ilya.tvstream.sender.service.PhoneSenderUiState>
        val a11yController = Robolectric.buildService(
            com.ilya.tvstream.sender.service.WaveBridgeVolumeAccessibilityService::class.java
        ).create()
        val a11yService = a11yController.get()

        try {
            val downVolDown = android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_VOLUME_DOWN)
            val upVolDown = android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_VOLUME_DOWN)
            val downVolUp = android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_VOLUME_UP)
            val upVolUp = android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_VOLUME_UP)
            val downMute = android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_VOLUME_MUTE)
            val upMute = android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_VOLUME_MUTE)
            val downBack = android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BACK)

            // When not streaming or toggle disabled -> must pass through (return false)
            uiFlow.value = uiFlow.value.copy(volumePercent = 60, volumeMuted = false, isStreaming = false, bgVolumeKeysEnabled = true)
            SenderForegroundService.isStreamingGlobal = false
            SenderForegroundService.isBgVolumeKeysEnabledGlobal = true
            assertFalse(a11yService.onKeyEvent(downVolDown))
            assertFalse(a11yService.onKeyEvent(upVolDown))
            assertEquals(60, senderService.uiState.value.volumePercent)

            SenderForegroundService.isStreamingGlobal = true
            SenderForegroundService.isBgVolumeKeysEnabledGlobal = false
            assertFalse(a11yService.onKeyEvent(downVolUp))
            assertEquals(60, senderService.uiState.value.volumePercent)

            // Active streaming + toggle ON -> intercepts DOWN & UP for volume keys, ignores unrelated keys
            SenderForegroundService.isStreamingGlobal = true
            SenderForegroundService.isBgVolumeKeysEnabledGlobal = true
            uiFlow.value = uiFlow.value.copy(isStreaming = true, bgVolumeKeysEnabled = true, volumePercent = 60, volumeMuted = false)

            assertFalse(a11yService.onKeyEvent(downBack))
            assertTrue(a11yService.onKeyEvent(downVolDown))
            assertTrue(a11yService.onKeyEvent(upVolDown))
            assertEquals(55, senderService.uiState.value.volumePercent)

            assertTrue(a11yService.onKeyEvent(downVolUp))
            assertTrue(a11yService.onKeyEvent(upVolUp))
            assertEquals(60, senderService.uiState.value.volumePercent)

            assertTrue(a11yService.onKeyEvent(downMute))
            assertTrue(a11yService.onKeyEvent(upMute))
            assertTrue(senderService.uiState.value.volumeMuted)

            // Secure setting detection reflects Accessibility enable state accurately
            val app = ApplicationProvider.getApplicationContext<Application>()
            android.provider.Settings.Secure.putString(app.contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "")
            android.provider.Settings.Secure.putInt(app.contentResolver, android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, 0)
            assertFalse(SenderForegroundService.isAccessibilityVolumeServiceEnabled(app))

            val comp = ComponentName(app, com.ilya.tvstream.sender.service.WaveBridgeVolumeAccessibilityService::class.java)
            android.provider.Settings.Secure.putInt(app.contentResolver, android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            android.provider.Settings.Secure.putString(
                app.contentResolver,
                android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                comp.flattenToString()
            )
            assertTrue(SenderForegroundService.isAccessibilityVolumeServiceEnabled(app))
        } finally {
            SenderForegroundService.isStreamingGlobal = false
            SenderForegroundService.isBgVolumeKeysEnabledGlobal = false
            a11yController.destroy()
            svcController.destroy()
        }
    }

    @Test
    fun senderForegroundServicePausesNsdDuringStreamingAndResumesOnReconnectOrStop() {
        val svcController = Robolectric.buildService(SenderForegroundService::class.java).create()
        val service = svcController.get()
        var startCalls = 0
        var stopCalls = 0
        service.installNsdBackendForTest(object : com.ilya.tvstream.sender.network.NsdBackend {
            override fun discoverServices(serviceType: String, listener: android.net.nsd.NsdManager.DiscoveryListener) {
                startCalls++
            }

            override fun stopServiceDiscovery(listener: android.net.nsd.NsdManager.DiscoveryListener) {
                stopCalls++
            }
        })
        try {
            assertTrue(service.isNsdDiscoveryActiveForTest())
            assertEquals(1, startCalls)

            val uiFlowField = SenderForegroundService::class.java.getDeclaredField("_uiState").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val uiFlow = uiFlowField.get(service) as kotlinx.coroutines.flow.MutableStateFlow<com.ilya.tvstream.sender.service.PhoneSenderUiState>
            uiFlow.value = uiFlow.value.copy(isStreaming = true)

            service.onTransportConnected("LAN TCP", "Living Room TV", "192.168.1.9", isHandover = false)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertFalse(service.isNsdDiscoveryActiveForTest())
            assertEquals(1, stopCalls)

            service.onDisconnected(DisconnectReason.UNEXPECTED_DROP, "Lost")
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue(service.isNsdDiscoveryActiveForTest())
            assertEquals(2, startCalls)

            service.onTransportConnected("LAN TCP", "Living Room TV", "192.168.1.9", isHandover = false)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertFalse(service.isNsdDiscoveryActiveForTest())
            assertEquals(2, stopCalls)

            service.stopStreamingSession("Done")
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue(service.isNsdDiscoveryActiveForTest())
            assertEquals(3, startCalls)
        } finally {
            svcController.destroy()
            assertFalse(service.isNsdDiscoveryActiveForTest())
            assertEquals(3, stopCalls)
        }
    }

    @Suppress("DEPRECATION")
    @Test
    fun senderWifiLockHeldOnActiveLanInMusicAndVideoAndReleasedOnBtOrStop() {
        val svcController = Robolectric.buildService(SenderForegroundService::class.java).create()
        val service = svcController.get()
        try {
            val uiFlowField = SenderForegroundService::class.java.getDeclaredField("_uiState").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val uiFlow = uiFlowField.get(service) as kotlinx.coroutines.flow.MutableStateFlow<com.ilya.tvstream.sender.service.PhoneSenderUiState>
            val wakeField = SenderForegroundService::class.java.getDeclaredField("partialWakeLock").apply { isAccessible = true }
            val wifiField = SenderForegroundService::class.java.getDeclaredField("wifiLock").apply { isAccessible = true }
            val modeField = SenderForegroundService::class.java.getDeclaredField("activeWifiLockMode").apply { isAccessible = true }

            uiFlow.value = uiFlow.value.copy(isStreaming = true, latencyProfile = LatencyProfile.MUSIC)
            service.onTransportConnected("LAN TCP", "Living Room TV", "192.168.1.9", isHandover = false)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val wake1 = wakeField.get(service) as? android.os.PowerManager.WakeLock
            val wifi1 = wifiField.get(service) as? android.net.wifi.WifiManager.WifiLock
            assertTrue("Partial wake lock must be held while streaming", wake1?.isHeld == true)
            assertTrue("HIGH_PERF Wi-Fi lock must be held in MUSIC profile on active LAN", wifi1?.isHeld == true)
            assertEquals(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, modeField.get(service))

            service.setLatencyProfile(LatencyProfile.VIDEO)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val wifi2 = wifiField.get(service) as? android.net.wifi.WifiManager.WifiLock
            assertTrue("Wi-Fi lock must remain acquired when switching to VIDEO while streaming", wifi2?.isHeld == true)
            assertEquals(
                SenderForegroundService.wifiLockModeForApi(android.os.Build.VERSION.SDK_INT),
                modeField.get(service)
            )

            service.onProfileUpdateReceived(
                ProfileUpdatePayload(
                    revision = System.currentTimeMillis() + 10_000L,
                    origin = ProfileOrigin.RECEIVER,
                    latencyProfile = LatencyProfile.MUSIC,
                    codec = com.ilya.tvstream.shared.protocol.AudioCodecMode.PCM_20MS,
                    eqPreset = EqPreset.WARM_BASS,
                    nightModeDrcEnabled = false,
                    loudnessEnabled = false,
                    bitrateKbps = 1536
                )
            )
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val wifi3 = wifiField.get(service) as? android.net.wifi.WifiManager.WifiLock
            assertTrue("HIGH_PERF Wi-Fi lock must remain held when receiver switches back to MUSIC", wifi3?.isHeld == true)
            assertEquals(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, modeField.get(service))
            assertTrue("Partial wake lock must remain held in MUSIC", wake1?.isHeld == true)

            // Bluetooth transport must NOT keep Wi-Fi lock
            service.onTransportConnected("BT RFCOMM", "Living Room TV", null, isHandover = false)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val wifiBt = wifiField.get(service) as? android.net.wifi.WifiManager.WifiLock
            assertFalse("Wi-Fi lock must be released on BT RFCOMM transport", wifiBt?.isHeld == true)

            service.onTransportConnected("LAN TCP", "Living Room TV", "192.168.1.9", isHandover = false)
            service.setLatencyProfile(LatencyProfile.VIDEO)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val wifiLan2 = wifiField.get(service) as? android.net.wifi.WifiManager.WifiLock
            assertTrue(wifiLan2?.isHeld == true)

            service.stopStreamingSession("Done")
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertFalse(wifiLan2?.isHeld == true)
            assertFalse(wake1?.isHeld == true)
        } finally {
            svcController.destroy()
        }
    }

    @Config(sdk = [30])
    @Test
    fun callStateGuardPollsAudioModeOnPreApi31AndStopsOnDestroy() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.mode = AudioManager.MODE_NORMAL

        val events = java.util.Collections.synchronizedList(mutableListOf<Boolean>())
        val guard = CallStateGuard(ctx) { events += it }
        guard.start()
        try {
            assertTrue(events.isEmpty())

            am.mode = AudioManager.MODE_IN_COMMUNICATION
            val enterDeadline = System.currentTimeMillis() + 1_200L
            while (events.size < 1 && System.currentTimeMillis() < enterDeadline) {
                Thread.sleep(20L)
            }
            assertEquals(listOf(true), events.toList())

            am.mode = AudioManager.MODE_NORMAL
            val exitDeadline = System.currentTimeMillis() + 1_200L
            while (events.size < 2 && System.currentTimeMillis() < exitDeadline) {
                Thread.sleep(20L)
            }
            assertEquals(listOf(true, false), events.toList())
        } finally {
            guard.stop()
        }

        am.mode = AudioManager.MODE_IN_CALL
        Thread.sleep(650L)
        assertEquals(listOf(true, false), events.toList())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun activeMediaMonitorPreservesActiveBridgePinAfterHealthyConfirmationDuringTtl() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        enableNotificationListener(app)
        val nowMs = AtomicLong(10_000L)
        val fallbackCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val monitor = ActiveMediaMonitor(
            context = app,
            workScope = CoroutineScope(dispatcher + SupervisorJob()),
            clockElapsedMs = { nowMs.get() },
            commandFallback = com.ilya.tvstream.sender.metadata.MediaCommandFallback { _, _ ->
                fallbackCalls.incrementAndGet()
                true
            },
            commandVerifyDelayMs = 180L,
            onMetadataUpdated = { _, _ -> }
        )
        val session = MediaSession(app, "BridgeKeepPinSession")
        val ctrl = MediaController(app, session.sessionToken)
        val shadowCtrl = Shadows.shadowOf(ctrl).apply {
            setPackageName("com.slow.player")
            setPlaybackState(
                PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE)
                    .setState(PlaybackState.STATE_PAUSED, 5_000L, 1.0f, 10_000L)
                    .build()
            )
        }
        Shadows.shadowOf(app.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager).addController(ctrl)
        monitor.start()
        try {
            // Pin package after 2 consecutive timeouts
            monitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.PLAY))
            advanceTimeBy(180L)
            runCurrent()
            monitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.PLAY))
            advanceTimeBy(180L)
            runCurrent()
            assertTrue(monitor.isBridgePinnedForTest("com.slow.player"))
            assertEquals(2, fallbackCalls.get())

            // Execute command while pinned -> player confirms PLAYING -> must NOT erase active 5-min TTL pin!
            nowMs.addAndGet(5_000L)
            monitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.PLAY))
            runCurrent()
            assertEquals(3, fallbackCalls.get())

            val playingState = PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE)
                .setState(PlaybackState.STATE_PLAYING, 5_100L, 1.0f, nowMs.get())
                .build()
            shadowCtrl.setPlaybackState(playingState)
            shadowCtrl.executeOnPlaybackStateChanged(playingState)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            runCurrent()

            assertTrue(
                "Active 5-minute TTL pin must survive confirmed command responses instead of being cleared by resetBridgeFailures",
                monitor.isBridgePinnedForTest("com.slow.player")
            )

            // Subsequent command inside TTL still routes straight through bridge without waiting 180ms
            nowMs.addAndGet(ActiveMediaMonitor.BRIDGE_PIN_TTL_MS - 10_000L)
            assertTrue(monitor.isBridgePinnedForTest("com.slow.player"))
            monitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.PAUSE))
            runCurrent()
            assertEquals(4, fallbackCalls.get())

            // After full TTL expires, pin clears
            nowMs.addAndGet(10_000L)
            assertFalse(monitor.isBridgePinnedForTest("com.slow.player"))
        } finally {
            monitor.stop()
            session.release()
        }
    }

    @Config(sdk = [30])
    @Test
    fun senderForegroundServiceOnlyPollsCallStateOnApi30DuringActiveStreaming() {
        val svcController = Robolectric.buildService(SenderForegroundService::class.java).create()
        val service = svcController.get()
        try {
            val callGuardField = SenderForegroundService::class.java.getDeclaredField("callGuard").apply { isAccessible = true }
            val callGuard = callGuardField.get(service) as CallStateGuard
            val registeredField = CallStateGuard::class.java.getDeclaredField("registered").apply { isAccessible = true }

            assertFalse("CallStateGuard must NOT poll audioManager.mode on API 30 while service is idle", registeredField.getBoolean(callGuard))

            // Start streaming pipeline -> CallStateGuard begins polling while active
            val uiFlowField = SenderForegroundService::class.java.getDeclaredField("_uiState").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val uiFlow = uiFlowField.get(service) as kotlinx.coroutines.flow.MutableStateFlow<com.ilya.tvstream.sender.service.PhoneSenderUiState>
            uiFlow.value = uiFlow.value.copy(
                transportPreference = TransportPreference.LAN_ONLY,
                manualLanIp = "192.168.1.9"
            )
            val startPipeline = SenderForegroundService::class.java.getDeclaredMethod("startTransportAndPipeline", String::class.java).apply {
                isAccessible = true
            }
            val started = startPipeline.invoke(service, "Test Capture") as Boolean
            assertTrue(started)
            assertTrue("CallStateGuard must poll audioManager.mode on API 30 while streaming", registeredField.getBoolean(callGuard))

            // Stop streaming -> polling stops immediately
            service.stopStreamingSession("Done")
            assertFalse("CallStateGuard must stop polling when stream ends", registeredField.getBoolean(callGuard))
        } finally {
            svcController.destroy()
        }
    }

    @Config(sdk = [30])
    @Test
    fun senderForegroundServicePausesImmediatelyWhenStreamStartsDuringActiveCallOnApi30() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.mode = AudioManager.MODE_IN_COMMUNICATION

        val svcController = Robolectric.buildService(SenderForegroundService::class.java).create()
        val service = svcController.get()
        try {
            val uiFlowField = SenderForegroundService::class.java.getDeclaredField("_uiState").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val uiFlow = uiFlowField.get(service) as kotlinx.coroutines.flow.MutableStateFlow<com.ilya.tvstream.sender.service.PhoneSenderUiState>
            uiFlow.value = uiFlow.value.copy(
                transportPreference = TransportPreference.LAN_ONLY,
                manualLanIp = "192.168.1.9",
                pauseOnCallEnabled = true
            )
            val startPipeline = SenderForegroundService::class.java.getDeclaredMethod("startTransportAndPipeline", String::class.java).apply {
                isAccessible = true
            }
            val started = startPipeline.invoke(service, "Test Capture") as Boolean
            assertTrue(started)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val captureField = SenderForegroundService::class.java.getDeclaredField("captureController").apply { isAccessible = true }
            val capture = captureField.get(service) as com.ilya.tvstream.sender.capture.AudioCaptureController
            val pausedField = SenderForegroundService::class.java.getDeclaredField("pausedByCall").apply { isAccessible = true }

            assertTrue("Streaming started while in a call must immediately set pausedByCall", pausedField.getBoolean(service))
            assertTrue("Capture must immediately pause when streaming starts during active call", capture.externalPaused)
        } finally {
            am.mode = AudioManager.MODE_NORMAL
            svcController.destroy()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun seekToSuppressesIntermediateOldPositionAndBufferingEmitsUntilConfirmedOrRejected() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        enableNotificationListener(app)

        val fakeElapsed = AtomicLong(30_000L)
        val emissions = mutableListOf<NowPlayingPayload?>()
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val testScope = CoroutineScope(SupervisorJob() + testDispatcher)

        val session = MediaSession(app, "SeekHoldSession")
        val ctrl = MediaController(app, session.sessionToken)
        val shadowCtrl = Shadows.shadowOf(ctrl).apply {
            setPackageName("com.fast.player")
            setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, "Track 1")
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, "Artist 1")
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, 240_000L)
                    .build()
            )
            setPlaybackState(
                PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SEEK_TO)
                    .setState(PlaybackState.STATE_PLAYING, 40_000L, 1.0f, 30_000L)
                    .build()
            )
        }
        val msm = app.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        Shadows.shadowOf(msm).addController(ctrl)

        var fallbackAccepts = false
        val monitor = ActiveMediaMonitor(
            context = app,
            workScope = testScope,
            clockElapsedMs = { fakeElapsed.get() },
            commandFallback = com.ilya.tvstream.sender.metadata.MediaCommandFallback { _, _ -> fallbackAccepts },
            commandVerifyDelayMs = 150L
        ) { np, _ ->
            emissions += np
        }

        monitor.start()
        runCurrent()
        assertEquals(1, emissions.size)
        assertEquals(40_000L, emissions.last()?.positionMs)

        // Issue SEEK_TO(150_000L) -> pending seek confirmation window active
        fakeElapsed.set(30_010L)
        monitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.SEEK_TO, seekPositionMs = 150_000L))
        runCurrent()

        // 1) Intermediate STATE_BUFFERING at pre-seek 40_050L changes isPlaying true -> false (coreKey diff),
        //    must NOT emit old pre-seek position!
        fakeElapsed.set(30_030L)
        val bufferingOldPos = PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SEEK_TO)
            .setState(PlaybackState.STATE_BUFFERING, 40_050L, 1.0f, 30_030L)
            .build()
        shadowCtrl.setPlaybackState(bufferingOldPos)
        shadowCtrl.executeOnPlaybackStateChanged(bufferingOldPos)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        runCurrent()

        // 2) 60ms refreshNow() at pre-seek 40_120L must ALSO NOT emit old pre-seek position!
        fakeElapsed.set(30_070L)
        shadowCtrl.setPlaybackState(
            PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SEEK_TO)
                .setState(PlaybackState.STATE_PLAYING, 40_120L, 1.0f, 30_070L)
                .build()
        )
        monitor.refreshNow()
        advanceTimeBy(70L)
        runCurrent()

        assertEquals(
            "Intermediate pre-seek/buffering emissions must be suppressed while SEEK_TO is awaiting confirmation: $emissions",
            1,
            emissions.size
        )

        // 3) Player actually reaches target ~150_050L -> confirmed & emitted immediately
        fakeElapsed.set(30_110L)
        val confirmedState = PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SEEK_TO)
            .setState(PlaybackState.STATE_PLAYING, 150_050L, 1.0f, 30_110L)
            .build()
        shadowCtrl.setPlaybackState(confirmedState)
        shadowCtrl.executeOnPlaybackStateChanged(confirmedState)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        runCurrent()

        assertEquals(2, emissions.size)
        assertEquals(150_050L, emissions.last()?.positionMs)
        assertTrue(emissions.last()?.isPlaying == true)

        // 4) If player genuinely rejects a seek, forcePublishCurrent() still restores actual position
        fakeElapsed.set(31_000L)
        shadowCtrl.setPlaybackState(
            PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SEEK_TO)
                .setState(PlaybackState.STATE_PAUSED, 150_200L, 1.0f, 31_000L)
                .build()
        )
        shadowCtrl.executeOnPlaybackStateChanged(ctrl.playbackState)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        val beforeRejectedCount = emissions.size

        monitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.SEEK_TO, seekPositionMs = 210_000L))
        advanceTimeBy(460L)
        runCurrent()
        assertEquals(beforeRejectedCount + 1, emissions.size)
        assertEquals(150_200L, emissions.last()?.positionMs)

        // 5) Track switch while SEEK_TO is pending emits the new track immediately (not suppressed)
        fakeElapsed.set(32_000L)
        monitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.SEEK_TO, seekPositionMs = 20_000L))
        runCurrent()
        val countBeforeTrackSwitch = emissions.size
        shadowCtrl.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, "Track 2")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "Artist 2")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, 180_000L)
                .build()
        )
        shadowCtrl.setPlaybackState(
            PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SEEK_TO)
                .setState(PlaybackState.STATE_PLAYING, 1_000L, 1.0f, 32_000L)
                .build()
        )
        shadowCtrl.executeOnMetadataChanged(ctrl.metadata)
        shadowCtrl.executeOnPlaybackStateChanged(ctrl.playbackState)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        assertEquals(countBeforeTrackSwitch + 1, emissions.size)
        assertEquals("Track 2", emissions.last()?.title)
        assertEquals(1_000L, emissions.last()?.positionMs)

        monitor.stop()
        session.release()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun slowBufferingSeeksWithoutFallbackNeverPinBridgeOrTriggerFalseRevert() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        enableNotificationListener(app)

        val fakeElapsed = AtomicLong(40_000L)
        val emissions = mutableListOf<NowPlayingPayload?>()
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val testScope = CoroutineScope(SupervisorJob() + testDispatcher)

        val session = MediaSession(app, "SlowSeekSession")
        val ctrl = MediaController(app, session.sessionToken)
        val shadowCtrl = Shadows.shadowOf(ctrl).apply {
            setPackageName("com.slowseek.player")
            setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, "Long Track")
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, "Artist")
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, 300_000L)
                    .build()
            )
            setPlaybackState(
                PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SEEK_TO)
                    .setState(PlaybackState.STATE_PLAYING, 20_000L, 1.0f, 40_000L)
                    .build()
            )
        }
        Shadows.shadowOf(app.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager).addController(ctrl)

        val monitor = ActiveMediaMonitor(
            context = app,
            workScope = testScope,
            clockElapsedMs = { fakeElapsed.get() },
            commandFallback = com.ilya.tvstream.sender.metadata.MediaCommandFallback { _, _ -> false },
            commandVerifyDelayMs = 180L
        ) { np, _ ->
            emissions += np
        }

        monitor.start()
        runCurrent()
        assertEquals(1, emissions.size)

        // Two slow seeks whose buffering finishes at +240ms (> 180ms verify delay) while fallback returns false:
        // Neither must pin bridgeCached=true nor emit a spurious duplicate revert at +460ms!
        for ((idx, targetPos) in listOf(90_000L, 160_000L).withIndex()) {
            val baseTime = 41_000L + idx * 2_000L
            fakeElapsed.set(baseTime)
            monitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.SEEK_TO, seekPositionMs = targetPos))
            runCurrent()

            advanceTimeBy(180L)
            runCurrent()
            assertFalse(
                "Slow buffering SEEK_TO without Shizuku fallback must NOT pin package to bridge",
                monitor.isBridgePinnedForTest("com.slowseek.player")
            )

            // Seek confirms at +240ms
            fakeElapsed.set(baseTime + 240L)
            val confirmed = PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SEEK_TO)
                .setState(PlaybackState.STATE_PLAYING, targetPos, 1.0f, baseTime + 240L)
                .build()
            shadowCtrl.setPlaybackState(confirmed)
            shadowCtrl.executeOnPlaybackStateChanged(confirmed)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            runCurrent()

            val emissionsAtConfirm = emissions.size
            assertEquals(targetPos, emissions.last()?.positionMs)

            // Wait past +460ms -> must NOT emit redundant forcePublishCurrent()
            advanceTimeBy(300L)
            runCurrent()
            assertEquals(
                "Confirmed seek must not trigger duplicate forcePublishCurrent emission",
                emissionsAtConfirm,
                emissions.size
            )
        }

        // Third seek still works normally (not locked out by false bridge pin) and must not revert
        fakeElapsed.set(50_000L)
        monitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.SEEK_TO, seekPositionMs = 220_000L))
        runCurrent()
        fakeElapsed.set(50_100L)
        val thirdConfirmed = PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SEEK_TO)
            .setState(PlaybackState.STATE_PLAYING, 220_000L, 1.0f, 50_100L)
            .build()
        shadowCtrl.setPlaybackState(thirdConfirmed)
        shadowCtrl.executeOnPlaybackStateChanged(thirdConfirmed)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        assertEquals(220_000L, emissions.last()?.positionMs)

        // Even if package WERE pinned while commandFallback does not support SEEK_TO, SEEK_TO must fall back to primary seekTo and succeed
        monitor.pinPackageForBridgeForTest("com.slowseek.player")
        fakeElapsed.set(52_000L)
        val countBeforePinnedSeek = emissions.size
        monitor.executeRemoteCommand(RemoteCommandPayload(RemoteAction.SEEK_TO, seekPositionMs = 250_000L))
        runCurrent()
        fakeElapsed.set(52_080L)
        val fourthConfirmed = PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SEEK_TO)
            .setState(PlaybackState.STATE_PLAYING, 250_000L, 1.0f, 52_080L)
            .build()
        shadowCtrl.setPlaybackState(fourthConfirmed)
        shadowCtrl.executeOnPlaybackStateChanged(fourthConfirmed)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        assertEquals(countBeforePinnedSeek + 1, emissions.size)
        assertEquals(250_000L, emissions.last()?.positionMs)

        monitor.stop()
        session.release()
    }

    @Test
    fun senderForegroundServiceEnablesLrclibAutoFetchByDefaultAndRespectsSavedFalsePref() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        app.getSharedPreferences("wavebridge_sender", Context.MODE_PRIVATE).edit().clear().commit()

        val lyricsRepoField = SenderForegroundService::class.java.getDeclaredField("lyricsRepository").apply {
            isAccessible = true
        }

        val c1 = Robolectric.buildService(SenderForegroundService::class.java).create()
        val s1 = c1.get()
        try {
            val repo1 = lyricsRepoField.get(s1) as com.ilya.tvstream.sender.lyrics.LyricsRepository
            assertTrue("uiState.lyricsAutoFetchEnabled must default to true", s1.uiState.value.lyricsAutoFetchEnabled)
            assertTrue("lyricsRepository.autoFetchEnabled must default to true", repo1.autoFetchEnabled)

            s1.setLyricsAutoFetchEnabled(false)
            assertFalse(s1.uiState.value.lyricsAutoFetchEnabled)
            assertFalse(repo1.autoFetchEnabled)
        } finally {
            c1.destroy()
        }

        val c2 = Robolectric.buildService(SenderForegroundService::class.java).create()
        val s2 = c2.get()
        try {
            val repo2 = lyricsRepoField.get(s2) as com.ilya.tvstream.sender.lyrics.LyricsRepository
            assertFalse("Saved false pref must override default true on startup", s2.uiState.value.lyricsAutoFetchEnabled)
            assertFalse("Saved false pref must propagate to LyricsRepository on startup", repo2.autoFetchEnabled)
        } finally {
            c2.destroy()
        }
    }

    @Test
    fun shizukuPermissionGranterPreservesAccessibilityServicesAndHandlesFirmwareBlock() {
        // 1) Merge helper handles "null", blank, existing services (TalkBack / Shizuku pairing), and deduplication
        val (fromNull, nullPresent) = com.ilya.tvstream.sender.shizuku.ShizukuPermissionGranter.mergeAccessibilityServices("null")
        assertFalse(nullPresent)
        assertEquals(com.ilya.tvstream.sender.shizuku.ShizukuPermissionGranter.ACCESSIBILITY_SERVICE_COMPONENT, fromNull)

        val existing = "com.google.android.marvin.talkback/.TalkBackService:moe.shizuku.privileged.api/moe.shizuku.manager.adb.AdbPairingAccessibilityService"
        val (merged, already) = com.ilya.tvstream.sender.shizuku.ShizukuPermissionGranter.mergeAccessibilityServices(existing)
        assertFalse(already)
        assertTrue(merged.startsWith(existing))
        assertTrue(merged.contains(com.ilya.tvstream.sender.shizuku.ShizukuPermissionGranter.ACCESSIBILITY_SERVICE_COMPONENT))

        val (_, idempotentFull) = com.ilya.tvstream.sender.shizuku.ShizukuPermissionGranter.mergeAccessibilityServices(merged)
        assertTrue(idempotentFull)
        val (_, idempotentShort) = com.ilya.tvstream.sender.shizuku.ShizukuPermissionGranter.mergeAccessibilityServices(
            "$existing:${com.ilya.tvstream.sender.shizuku.ShizukuPermissionGranter.ACCESSIBILITY_SERVICE_SHORT_COMPONENT}"
        )
        assertTrue(idempotentShort)

        // 2) Full whitelist command execution & preservation + MIUI firmware block honesty
        val recordedCalls = mutableListOf<List<String>>()
        var currentA11y = "moe.shizuku.privileged.api/moe.shizuku.manager.adb.AdbPairingAccessibilityService"
        var currentA11yMaster = "0"
        val okReport = com.ilya.tvstream.sender.shizuku.ShizukuPermissionGranter.executeBatchGrant(
            context = null,
            sdkInt = 36,
            permissionChecker = { true },
            runner = { argv ->
                recordedCalls += argv
                when {
                    argv == listOf("settings", "get", "secure", "enabled_accessibility_services") ->
                        com.ilya.tvstream.sender.shizuku.ShizukuPermissionGranter.CommandOutput(0, currentA11y)
                    argv.take(4) == listOf("settings", "put", "secure", "enabled_accessibility_services") -> {
                        currentA11y = argv[4]
                        com.ilya.tvstream.sender.shizuku.ShizukuPermissionGranter.CommandOutput(0, "")
                    }
                    argv == listOf("settings", "put", "secure", "accessibility_enabled", "1") -> {
                        currentA11yMaster = "1"
                        com.ilya.tvstream.sender.shizuku.ShizukuPermissionGranter.CommandOutput(0, "")
                    }
                    argv == listOf("settings", "get", "secure", "accessibility_enabled") ->
                        com.ilya.tvstream.sender.shizuku.ShizukuPermissionGranter.CommandOutput(0, currentA11yMaster)
                    else -> com.ilya.tvstream.sender.shizuku.ShizukuPermissionGranter.CommandOutput(0, "Success")
                }
            }
        )
        assertTrue(okReport.allGranted())
        assertFalse(okReport.accessibilityBlockedByFirmware)
        assertTrue(
            recordedCalls.any {
                it == listOf("appops", "set", "com.ilya.tvstream.sender", "ACCESS_RESTRICTED_SETTINGS", "allow")
            }
        )
        assertTrue(
            recordedCalls.any {
                it == listOf(
                    "cmd",
                    "notification",
                    "allow_listener",
                    "com.ilya.tvstream.sender/com.ilya.tvstream.sender.metadata.WaveBridgeNotificationListener"
                )
            }
        )
        assertTrue(
            recordedCalls.any { it == listOf("dumpsys", "deviceidle", "whitelist", "+com.ilya.tvstream.sender") }
        )
        assertTrue(
            currentA11y.contains("moe.shizuku.privileged.api/moe.shizuku.manager.adb.AdbPairingAccessibilityService") &&
                currentA11y.contains(com.ilya.tvstream.sender.shizuku.ShizukuPermissionGranter.ACCESSIBILITY_SERVICE_COMPONENT)
        )

        // MIUI/HyperOS blocks writing enabled_accessibility_services -> must not crash, reports honest manual status
        val blockedReport = com.ilya.tvstream.sender.shizuku.ShizukuPermissionGranter.executeBatchGrant(
            context = null,
            sdkInt = 36,
            permissionChecker = { true },
            runner = { argv ->
                if (argv.take(3) == listOf("settings", "put", "secure")) {
                    com.ilya.tvstream.sender.shizuku.ShizukuPermissionGranter.CommandOutput(
                        255,
                        "java.lang.SecurityException: Permission denial: writing to settings requires:android.permission.WRITE_SECURE_SETTINGS"
                    )
                } else {
                    com.ilya.tvstream.sender.shizuku.ShizukuPermissionGranter.CommandOutput(0, "")
                }
            }
        )
        assertTrue(blockedReport.authorized)
        assertTrue(blockedReport.recordAudioGranted)
        assertTrue(blockedReport.restrictedSettingsAllowed)
        assertTrue(blockedReport.notificationListenerAllowed)
        assertTrue(blockedReport.batteryOptimizationIgnored)
        assertFalse(blockedReport.accessibilityEnabled)
        assertTrue(blockedReport.accessibilityBlockedByFirmware)
    }

    @Test
    fun shizukuAudioUserServiceValidatesCallerUidAndClientTokenOnGrant() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val svc = ShizukuAudioUserService(ctx) {}

        // 1) Unauthorized UID rejected before token check
        svc.callerUidVerifier = { false }
        val unauthJson = svc.grantWaveBridgePermissions(Binder())
        val unauthReport = com.ilya.tvstream.sender.shizuku.ShizukuPermissionGrantReport.fromWireJson(unauthJson)!!
        assertFalse(unauthReport.authorized)

        // 2) Registered client token mismatch rejected
        svc.callerUidVerifier = { true }
        val regToken = Binder()
        svc.registerClientToken(regToken)
        val wrongTokenReport = com.ilya.tvstream.sender.shizuku.ShizukuPermissionGrantReport.fromWireJson(
            svc.grantWaveBridgePermissions(Binder())
        )!!
        assertFalse(wrongTokenReport.authorized)

        // 3) Null token rejected
        val nullTokenReport = com.ilya.tvstream.sender.shizuku.ShizukuPermissionGrantReport.fromWireJson(
            svc.grantWaveBridgePermissions(null)
        )!!
        assertFalse(nullTokenReport.authorized)
    }

    @Test
    fun activeMediaMonitorPrioritizesPlayingPackagesAndSenderServicePersistsAppFilter() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        app.getSharedPreferences("wavebridge_sender", Context.MODE_PRIVATE).edit().clear().commit()

        val mm = app.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        val sPaused = MediaSession(app, "PausedSess")
        val cPaused = MediaController(app, sPaused.sessionToken)
        Shadows.shadowOf(cPaused).apply {
            setPackageName("org.telegram.messenger")
            setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PAUSED, 1000L, 1.0f).build())
        }
        val sPlaying = MediaSession(app, "PlayingSess")
        val cPlaying = MediaController(app, sPlaying.sessionToken)
        Shadows.shadowOf(cPlaying).apply {
            setPackageName("ru.yandex.music")
            setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 2000L, 1.0f).build())
        }
        Shadows.shadowOf(mm).addController(cPaused)
        Shadows.shadowOf(mm).addController(cPlaying)

        enableNotificationListener(app)

        val monitor = com.ilya.tvstream.sender.metadata.ActiveMediaMonitor(context = app) { _, _ -> }
        monitor.start()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val snap = monitor.activeMediaPackagesSnapshot()
        assertEquals(2, snap.size)
        assertEquals("ru.yandex.music", snap[0].packageName)
        assertTrue(snap[0].isPlaying)
        assertEquals("org.telegram.messenger", snap[1].packageName)
        assertFalse(snap[1].isPlaying)
        monitor.stop()
        sPaused.release()
        sPlaying.release()

        // Persistence roundtrip in SenderForegroundService
        val c1 = Robolectric.buildService(SenderForegroundService::class.java).create()
        val s1 = c1.get()
        try {
            s1.setAudioAppFilter(
                com.ilya.tvstream.sender.capture.AudioAppFilterMode.INCLUDE_SELECTED,
                setOf("ru.yandex.music", "com.google.android.youtube")
            )
            assertEquals(
                com.ilya.tvstream.sender.capture.AudioAppFilterMode.INCLUDE_SELECTED,
                s1.uiState.value.audioAppFilterMode
            )
            assertEquals(setOf("ru.yandex.music", "com.google.android.youtube"), s1.uiState.value.audioAppFilterPackages)
        } finally {
            c1.destroy()
        }

        val c2 = Robolectric.buildService(SenderForegroundService::class.java).create()
        val s2 = c2.get()
        try {
            assertEquals(
                com.ilya.tvstream.sender.capture.AudioAppFilterMode.INCLUDE_SELECTED,
                s2.uiState.value.audioAppFilterMode
            )
            assertEquals(setOf("ru.yandex.music", "com.google.android.youtube"), s2.uiState.value.audioAppFilterPackages)
        } finally {
            c2.destroy()
        }
    }

    @Test
    fun senderForegroundServicePersistsAndSyncsMonoBalanceAndAutoLeveler() {
        val c1 = Robolectric.buildService(SenderForegroundService::class.java).create()
        val s1 = c1.get()
        try {
            s1.setMonoEnabled(true)
            s1.setStereoBalance(-1.6f, immediateSync = true) // clamped to -1.0f
            s1.setAutoLevelerEnabled(true)

            assertTrue(s1.uiState.value.monoEnabled)
            assertEquals(-1.0f, s1.uiState.value.balance, 0.0001f)
            assertTrue(s1.uiState.value.autoLevelerEnabled)
        } finally {
            c1.destroy()
        }

        val c2 = Robolectric.buildService(SenderForegroundService::class.java).create()
        val s2 = c2.get()
        try {
            assertTrue(s2.uiState.value.monoEnabled)
            assertEquals(-1.0f, s2.uiState.value.balance, 0.0001f)
            assertTrue(s2.uiState.value.autoLevelerEnabled)

            s2.onProfileUpdateReceived(
                ProfileUpdatePayload(
                    revision = System.currentTimeMillis() + 50_000L,
                    origin = ProfileOrigin.RECEIVER,
                    latencyProfile = s2.uiState.value.latencyProfile,
                    codec = com.ilya.tvstream.shared.protocol.AudioCodecMode.PCM_20MS,
                    eqPreset = s2.uiState.value.eqPreset,
                    nightModeDrcEnabled = s2.uiState.value.nightModeDrcEnabled,
                    loudnessEnabled = s2.uiState.value.loudnessEnabled,
                    bitrateKbps = 1536,
                    monoEnabled = false,
                    balance = 0.75f,
                    autoLevelerEnabled = false
                )
            )
            assertFalse(s2.uiState.value.monoEnabled)
            assertEquals(0.75f, s2.uiState.value.balance, 0.0001f)
            assertFalse(s2.uiState.value.autoLevelerEnabled)
        } finally {
            c2.destroy()
        }
    }

    @Test
    fun senderForegroundServiceAppliesQrAndPinnedShortcutTargetsAndMaintainsLastTvNamePref() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val c1 = Robolectric.buildService(SenderForegroundService::class.java).create()
        val s1 = c1.get()
        try {
            s1.setTransportPreference(TransportPreference.BLUETOOTH_ONLY)
            s1.applyQrConnectTarget(
                com.ilya.tvstream.shared.protocol.LanQrConnectTarget(
                    host = "192.168.1.9",
                    port = 47821,
                    tvName = "RT-G2 Next"
                )
            )
            assertEquals("192.168.1.9:47821", s1.uiState.value.manualLanIp)
            assertEquals(47821, s1.uiState.value.manualLanPort)
            assertEquals(TransportPreference.AUTO_LAN_FIRST, s1.uiState.value.transportPreference)
            assertTrue(s1.uiState.value.targets.any { it.name == "RT-G2 Next" && it.lastLanIp == "192.168.1.9" })

            s1.setTransportPreference(TransportPreference.BLUETOOTH_ONLY)
            s1.applyPinnedShortcutTarget(
                host = "192.168.1.55",
                port = 47820,
                btAddress = null,
                tvName = "Bedroom TV"
            )
            assertEquals("192.168.1.55", s1.uiState.value.manualLanIp)
            assertEquals("Bedroom TV", s1.uiState.value.targets[s1.uiState.value.selectedTargetIndex].name)
            assertEquals(TransportPreference.AUTO_LAN_FIRST, s1.uiState.value.transportPreference)

            // BT-only pinned shortcut must switch LAN_ONLY away cleanly
            s1.setTransportPreference(TransportPreference.LAN_ONLY)
            s1.applyPinnedShortcutTarget(
                host = null,
                port = 47820,
                btAddress = "AA:BB:CC:DD:EE:FF",
                tvName = "BT Soundbar"
            )
            assertEquals(TransportPreference.BLUETOOTH_ONLY, s1.uiState.value.transportPreference)

            val prefs = ctx.getSharedPreferences("wavebridge_sender", Context.MODE_PRIVATE)
            assertEquals("BT Soundbar", prefs.getString("last_tv_name", null))
        } finally {
            c1.destroy()
        }
    }

    @Test
    fun widgetProviderBuildsRemoteViewsAndTrampolineTogglesOrForwardsShortcutTargets() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val target = PairedTvTarget("RT-G2 Next", "11:22:33:44:55:66", "192.168.1.9", 47820)

        val idleRv = com.ilya.tvstream.sender.widget.WaveBridgeWidgetProvider.buildWidgetRemoteViews(
            context = app,
            isStreaming = false,
            tvName = "RT-G2 Next"
        )
        assertNotNull(idleRv)
        val liveRv = com.ilya.tvstream.sender.widget.WaveBridgeWidgetProvider.buildWidgetRemoteViews(
            context = app,
            isStreaming = true,
            tvName = null
        )
        assertNotNull(liveRv)

        // Inflated 1x1 widget must expose @android:id/background with clipToOutline enabled and crisp icon + label bounds
        val hostParent = android.widget.FrameLayout(app)
        val idleRoot = idleRv.apply(app, hostParent)
        val bgView = idleRoot.findViewById<android.view.View>(android.R.id.background)
        assertNotNull("Widget root must use @android:id/background for Android 12+ rounded corner enforcement", bgView)
        assertTrue("Widget background view must enable clipToOutline", bgView.clipToOutline)
        val idleLabel = idleRoot.findViewById<android.widget.TextView>(R.id.widget_label)
        assertEquals("RT-G2 Next", idleLabel.text.toString())

        val liveRoot = liveRv.apply(app, hostParent)
        val liveLabel = liveRoot.findViewById<android.widget.TextView>(R.id.widget_label)
        assertEquals(app.getString(R.string.phone_widget_status_live), liveLabel.text.toString())
        assertEquals(1, liveLabel.maxLines)
        assertEquals(android.text.TextUtils.TruncateAt.END, liveLabel.ellipsize)
        assertEquals(android.widget.TextView.AUTO_SIZE_TEXT_TYPE_UNIFORM, liveLabel.autoSizeTextType)

        val longNameRv = com.ilya.tvstream.sender.widget.WaveBridgeWidgetProvider.buildWidgetRemoteViews(
            context = app,
            isStreaming = false,
            tvName = "Living Room Samsung QLED 65"
        )
        val longNameLabel = longNameRv.apply(app, hostParent).findViewById<android.widget.TextView>(R.id.widget_label)
        assertEquals("Living Room Samsung QLED 65", longNameLabel.text.toString())
        assertEquals(1, longNameLabel.maxLines)
        assertEquals(android.text.TextUtils.TruncateAt.END, longNameLabel.ellipsize)

        // SDK 31+ drawable-v31 shapes must NOT include outer stroke that gets clipped by launcher corner masks
        val idleShape = app.resources.getXml(R.drawable.bg_wavebridge_widget_idle)
        var hasStroke = false
        while (idleShape.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            if (idleShape.eventType == org.xmlpull.v1.XmlPullParser.START_TAG && idleShape.name == "stroke") {
                hasStroke = true
            }
        }
        idleShape.close()
        assertFalse("Widget idle background drawable must not have an outer stroke that clips on rounded launchers", hasStroke)

        val activeShape = app.resources.getXml(R.drawable.bg_wavebridge_widget_active)
        var hasActiveStroke = false
        var hasSystemCornerAttr = false
        while (activeShape.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            if (activeShape.eventType == org.xmlpull.v1.XmlPullParser.START_TAG) {
                if (activeShape.name == "stroke") hasActiveStroke = true
                if (activeShape.name == "corners") {
                    val radiusRes = activeShape.getAttributeResourceValue("http://schemas.android.com/apk/res/android", "radius", 0)
                    hasSystemCornerAttr = (radiusRes == android.R.dimen.system_app_widget_background_radius)
                }
            }
        }
        activeShape.close()
        assertFalse("Widget active background drawable must not have an outer stroke", hasActiveStroke)
        assertTrue("SDK 34 drawable-v31 widget shape must use system_app_widget_background_radius", hasSystemCornerAttr)

        // SDK 31+ widget metadata resolves previewLayout so Android 12-16 launcher shows the real 1x1 card
        val xpp = app.resources.getXml(R.xml.wavebridge_widget_info)
        var foundPreviewLayout = 0
        while (xpp.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            if (xpp.eventType == org.xmlpull.v1.XmlPullParser.START_TAG && xpp.name == "appwidget-provider") {
                foundPreviewLayout = xpp.getAttributeResourceValue("http://schemas.android.com/apk/res/android", "previewLayout", 0)
                break
            }
        }
        xpp.close()
        assertEquals(R.layout.wavebridge_widget_1x1, foundPreviewLayout)

        // Shortcut helper builds immutable explicit intent, visible launcher icon & stable id
        val shortcutInfo = com.ilya.tvstream.sender.widget.TvShortcutHelper.buildPinnedShortcutInfo(app, target)
        assertEquals("tv_11_22_33_44_55_66", shortcutInfo.id)
        assertEquals(R.mipmap.ic_launcher, shortcutInfo.icon?.resId)
        assertTrue(shortcutInfo.shortLabel.toString().contains("RT-G2"))
        val shortcutIntent = shortcutInfo.intent
        assertEquals(StartCaptureTrampolineActivity.ACTION_PINNED_TV_SHORTCUT, shortcutIntent.action)
        assertEquals("192.168.1.9", shortcutIntent.getStringExtra(StartCaptureTrampolineActivity.EXTRA_TARGET_HOST))
        assertEquals("11:22:33:44:55:66", shortcutIntent.getStringExtra(StartCaptureTrampolineActivity.EXTRA_TARGET_BT_ADDR))

        // Trampoline toggles active session OFF when matching TV or widget toggle pressed
        SenderForegroundService.isStreamingGlobal = true
        SenderForegroundService.activeReceiverNameGlobal = "RT-G2 Next"
        try {
            val stopCtrl = Robolectric.buildActivity(StartCaptureTrampolineActivity::class.java, shortcutIntent).create()
            val stopAct = stopCtrl.get()
            assertTrue(stopAct.isFinishing)
            val startedSvc = Shadows.shadowOf(app).nextStartedService
            assertNotNull(startedSvc)
            assertEquals(SenderForegroundService.ACTION_RETURN_TO_PHONE, startedSvc.action)
        } finally {
            SenderForegroundService.isStreamingGlobal = false
            SenderForegroundService.activeReceiverNameGlobal = null
        }

        // Trampoline toggles active session OFF even when TV handshake changed activeReceiverNameGlobal vs shortcut name
        val hostOnlyTarget = PairedTvTarget("192.168.1.9", null, "192.168.1.9", 47820)
        val hostShortcutIntent = com.ilya.tvstream.sender.widget.TvShortcutHelper.buildShortcutIntent(app, hostOnlyTarget)
        SenderForegroundService.isStreamingGlobal = true
        SenderForegroundService.activeReceiverNameGlobal = "RT-G2 Next"
        SenderForegroundService.activeReceiverHostGlobal = "192.168.1.9"
        try {
            val stopCtrl = Robolectric.buildActivity(StartCaptureTrampolineActivity::class.java, hostShortcutIntent).create()
            assertTrue(stopCtrl.get().isFinishing)
            val startedSvc = Shadows.shadowOf(app).nextStartedService
            assertNotNull(startedSvc)
            assertEquals(SenderForegroundService.ACTION_RETURN_TO_PHONE, startedSvc.action)
        } finally {
            SenderForegroundService.isStreamingGlobal = false
            SenderForegroundService.activeReceiverNameGlobal = null
            SenderForegroundService.activeReceiverHostGlobal = null
            SenderForegroundService.activeReceiverBtAddrGlobal = null
        }

        // Trampoline passes pinned TV target extras into Shizuku start intent when idle
        app.getSharedPreferences("wavebridge_sender", Context.MODE_PRIVATE)
            .edit()
            .putString("capture_mode", CaptureModePreference.SHIZUKU_SILENT.name)
            .commit()
        val startCtrl = Robolectric.buildActivity(StartCaptureTrampolineActivity::class.java, shortcutIntent).create()
        assertTrue(startCtrl.get().isFinishing)
        val startSvc = Shadows.shadowOf(app).nextStartedService
        assertNotNull(startSvc)
        assertEquals(SenderForegroundService.ACTION_START_SHIZUKU, startSvc.action)
        assertEquals("192.168.1.9", startSvc.getStringExtra(StartCaptureTrampolineActivity.EXTRA_TARGET_HOST))
        assertEquals("RT-G2 Next", startSvc.getStringExtra(StartCaptureTrampolineActivity.EXTRA_TARGET_NAME))
    }

    @Test
    fun mainActivityValidatesWaveBridgeConnectDeepLinkRejectsMalformedUriAndSkipsReplayOnRecreate() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val binderCtrl = Robolectric.buildService(SenderForegroundService::class.java).create()
        val binderSvc = binderCtrl.get()
        Shadows.shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, SenderForegroundService::class.java),
            binderSvc.onBind(null)
        )
        Shadows.shadowOf(app).setBindServiceCallsOnServiceConnectedDirectly(true)

        val validIntent = Intent(Intent.ACTION_VIEW).apply {
            data = android.net.Uri.parse("wavebridge://connect?host=192.168.1.9&port=47820&name=RockTek%20TV")
        }
        val actCtrl = Robolectric.buildActivity(MainActivity::class.java, validIntent).create().start().resume()
        try {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals("192.168.1.9", binderSvc.uiState.value.manualLanIp)

            // Configuration-change recreate must NOT re-apply old initial deep link over newer manual IP
            binderSvc.setManualLanHost("192.168.1.77")
            actCtrl.recreate()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals("192.168.1.77", binderSvc.uiState.value.manualLanIp)

            // onNewIntent malformed URI must fail closed and not overwrite valid target
            val badIntent = Intent(Intent.ACTION_VIEW).apply {
                data = android.net.Uri.parse("wavebridge://connect?host=999.999.1.1&port=70000")
            }
            actCtrl.newIntent(badIntent)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals("192.168.1.77", binderSvc.uiState.value.manualLanIp)
            assertTrue(ShadowToast.getTextOfLatestToast().isNotBlank())
        } finally {
            runCatching { actCtrl.pause().stop().destroy() }
            runCatching { binderCtrl.destroy() }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun onTransportConnectedWithSavedTvProfileAndModeSwitchPreserveTvVolumeLevel() {
        val svcController = Robolectric.buildService(SenderForegroundService::class.java).create()
        val service = svcController.get()
        try {
            val transportField = SenderForegroundService::class.java.getDeclaredField("transportManager").apply { isAccessible = true }
            val transport = transportField.get(service)
            val activeField = transport::class.java.getDeclaredField("active").apply { isAccessible = true }
            val activatedField = transport::class.java.getDeclaredField("sessionActivated").apply { isAccessible = true }
            val ctrlChannelField = transport::class.java.getDeclaredField("controlChannel").apply { isAccessible = true }
            (activeField.get(transport) as java.util.concurrent.atomic.AtomicBoolean).set(true)
            (activatedField.get(transport) as java.util.concurrent.atomic.AtomicBoolean).set(true)
            @Suppress("UNCHECKED_CAST")
            val ctrlChan = ctrlChannelField.get(transport) as kotlinx.coroutines.channels.Channel<com.ilya.tvstream.shared.protocol.RawFrame>

            val uiFlowField = SenderForegroundService::class.java.getDeclaredField("_uiState").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val uiFlow = uiFlowField.get(service) as kotlinx.coroutines.flow.MutableStateFlow<com.ilya.tvstream.sender.service.PhoneSenderUiState>
            uiFlow.value = uiFlow.value.copy(
                isStreaming = true,
                volumePercent = 100,
                volumeMode = TvVolumeMode.STREAM_GAIN
            )
            service.setManualLanHost("192.168.1.9")

            // Save a per-TV profile first (simulating subsequent connect to RockTek RT-G2 Next)
            service.onTransportConnected("LAN TCP", "RT-G2 Next", "192.168.1.9", isHandover = false)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            while (ctrlChan.tryReceive().isSuccess) { /* drain initial frames */ }

            // Reconnect with savedForTv present -> any VOLUME_CONTROL sent MUST NOT apply phone's 100% level to TV
            service.onTransportConnected("LAN TCP", "RT-G2 Next", "192.168.1.9", isHandover = false)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val reconnectVolFrames = mutableListOf<VolumeControlPayload>()
            while (true) {
                val frame = ctrlChan.tryReceive().getOrNull() ?: break
                if (frame.type == com.ilya.tvstream.shared.protocol.MsgType.VOLUME_CONTROL) {
                    reconnectVolFrames += ProtocolPayloadCodec.decodeVolumeControl(frame.payload)
                }
            }
            assertTrue(reconnectVolFrames.isNotEmpty())
            assertTrue("Reconnect must never force applyVolumeLevel=true onto TV", reconnectVolFrames.none { it.applyVolumeLevel })

            // Mode switch uses applyVolumeLevel=false; explicit slider adjustment uses applyVolumeLevel=true
            service.setVolumeMode(TvVolumeMode.SYSTEM)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val modeFrame = ctrlChan.tryReceive().getOrNull()
            assertNotNull(modeFrame)
            assertEquals(com.ilya.tvstream.shared.protocol.MsgType.VOLUME_CONTROL, modeFrame!!.type)
            assertFalse(ProtocolPayloadCodec.decodeVolumeControl(modeFrame.payload).applyVolumeLevel)

            service.setVolumePercent(25)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val pctFrame = ctrlChan.tryReceive().getOrNull()
            assertNotNull(pctFrame)
            val decodedPct = ProtocolPayloadCodec.decodeVolumeControl(pctFrame!!.payload)
            assertTrue(decodedPct.applyVolumeLevel)
            assertEquals(25, decodedPct.volumePercent)
        } finally {
            runCatching { svcController.destroy() }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun startCaptureTrampolineUsesEmptyTaskAffinityAndExcludeFromRecentsSoWidgetDoesNotSurfaceMainActivity() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val pm = app.packageManager
        val mainInfo = pm.getActivityInfo(ComponentName(app, MainActivity::class.java), 0)
        val trampolineInfo = pm.getActivityInfo(ComponentName(app, StartCaptureTrampolineActivity::class.java), 0)

        assertTrue(
            "StartCaptureTrampolineActivity must specify excludeFromRecents=true",
            (trampolineInfo.flags and android.content.pm.ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS) != 0
        )
        org.junit.Assert.assertNotEquals(
            "StartCaptureTrampolineActivity must not share taskAffinity with MainActivity",
            mainInfo.taskAffinity,
            trampolineInfo.taskAffinity
        )
        assertTrue(
            "StartCaptureTrampolineActivity must use empty taskAffinity",
            trampolineInfo.taskAffinity.isNullOrEmpty()
        )
    }

    @Test
    @Config(sdk = [29])
    fun widgetPreApi31BaseDrawablesAvoidClippedStrokesAndInflateCleanly() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        listOf(R.drawable.bg_wavebridge_widget_idle, R.drawable.bg_wavebridge_widget_active).forEach { resId ->
            val parser = app.resources.getXml(resId)
            var hasStroke = false
            var hasCorners = false
            while (parser.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (parser.eventType == org.xmlpull.v1.XmlPullParser.START_TAG) {
                    if (parser.name == "stroke") hasStroke = true
                    if (parser.name == "corners") hasCorners = true
                }
            }
            parser.close()
            assertFalse("Pre-v31 widget background must not include clipped <stroke>", hasStroke)
            assertTrue("Pre-v31 widget background must declare <corners>", hasCorners)
        }
        val rv = com.ilya.tvstream.sender.widget.WaveBridgeWidgetProvider.buildWidgetRemoteViews(
            context = app,
            isStreaming = true,
            tvName = "RT-G2 Next"
        )
        val root = rv.apply(app, android.widget.FrameLayout(app))
        val bg = root.findViewById<android.view.View>(android.R.id.background)
        assertNotNull(bg)
        assertNotNull(bg.background)
        assertEquals("RT-G2 Next", root.findViewById<android.widget.TextView>(R.id.widget_label).text.toString())
    }
}
