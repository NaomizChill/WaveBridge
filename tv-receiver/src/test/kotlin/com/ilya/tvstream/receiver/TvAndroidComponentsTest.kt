package com.ilya.tvstream.receiver

import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.media.AudioManager
import android.media.MediaFormat
import android.media.session.PlaybackState
import android.view.KeyEvent
import androidx.test.core.app.ApplicationProvider
import com.ilya.tvstream.receiver.audio.OpusDecoderEngine
import com.ilya.tvstream.receiver.audio.TvSystemVolumeController
import com.ilya.tvstream.receiver.media.TvMediaSessionHost
import com.ilya.tvstream.receiver.service.ReceiverForegroundService
import com.ilya.tvstream.shared.protocol.EqPreset
import com.ilya.tvstream.shared.protocol.LatencyProfile
import com.ilya.tvstream.shared.protocol.MediaKind
import com.ilya.tvstream.shared.protocol.NowPlayingPayload
import com.ilya.tvstream.shared.protocol.RemoteAction
import com.ilya.tvstream.shared.protocol.RemoteCommandPayload
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioManager
import org.robolectric.shadows.ShadowMediaCodec
import org.robolectric.shadows.ShadowMediaCodecList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TvAndroidComponentsTest {

    @Test
    fun tvMediaSessionHostManagesFocusMetadataCacheAndLifecycle() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        Shadows.shadowOf(am).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)

        val commands = mutableListOf<RemoteCommandPayload>()
        var focusLost = 0
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val host = TvMediaSessionHost(
            context = context,
            onRemoteCommand = { commands += it },
            onAudioFocusLost = { focusLost++ },
            decodeScope = scope
        )
        host.start()
        host.requestFocusIfNeeded()

        // Active with null metadata -> active fallback state + title
        host.updateMetadata(nowPlaying = null, artworkBytes = null, active = true)

        // Active with track + PNG artwork -> decodes async and hits cache on repeat
        val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawColor(AndroidColor.RED)
        val artBytes = ByteArrayOutputStream().apply {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, this)
        }.toByteArray()

        val np = NowPlayingPayload(
            title = "Midnight",
            artist = "Artists",
            album = "LP",
            mediaKind = MediaKind.MUSIC,
            isPlaying = true,
            positionMs = 15_000L,
            durationMs = 180_000L,
            artworkHash = "h1",
            supportsSeek = true,
            supportsNext = true,
            supportsPrevious = true
        )
        host.updateMetadata(np, artBytes, active = true)
        host.updateMetadata(np.copy(positionMs = 20_000L), artBytes, active = true) // cache hit path

        // Inactive resets session
        host.updateMetadata(np, null, active = false)
        host.abandonFocus()
        host.release()
    }

    @Test
    fun tvMediaSessionHostIgnoresTransientAudioFocusLossAndPausesOnlyOnPermanentLoss() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        Shadows.shadowOf(am).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)

        var focusLost = 0
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val host = TvMediaSessionHost(
            context = context,
            onRemoteCommand = {},
            onAudioFocusLost = { focusLost++ },
            decodeScope = scope
        )
        host.start()
        host.requestFocusIfNeeded()

        host.onAudioFocusChangeForTest(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        host.onAudioFocusChangeForTest(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertEquals("Transient focus loss must NOT pause phone playback", 0, focusLost)

        host.onAudioFocusChangeForTest(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals("Permanent focus loss MUST trigger pause", 1, focusLost)

        host.release()
    }

    @Test
    fun opusDecoderEngineHandlesEmptyStartupAndShadowMediaCodec() {
        val codecInfo = android.media.MediaCodecInfo.CodecCapabilities.createFromProfileLevel(
            MediaFormat.MIMETYPE_AUDIO_OPUS,
            0,
            0
        )
        ShadowMediaCodecList.addCodec(
            org.robolectric.shadows.MediaCodecInfoBuilder.newBuilder()
                .setName("c2.android.opus.decoder")
                .setIsEncoder(false)
                .setCapabilities(codecInfo)
                .build()
        )
        ShadowMediaCodec.addDecoder(
            "c2.android.opus.decoder.float",
            ShadowMediaCodec.CodecConfig(4096, 4096) { input, output ->
                val floats = floatArrayOf(0.5f, 1.25f, -1.30f, 0.0f)
                val bb = ByteBuffer.allocate(floats.size * 4).order(ByteOrder.nativeOrder())
                bb.asFloatBuffer().put(floats)
                output.put(bb.array())
                input.position(input.limit())
            }
        )
        ShadowMediaCodec.addDecoder(
            "c2.android.opus.decoder.pcm16",
            ShadowMediaCodec.CodecConfig(4096, 4096) { input, output ->
                val pcmOut = ShortArray(960) { 100 }
                val bb = ByteBuffer.allocate(pcmOut.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                bb.asShortBuffer().put(pcmOut)
                output.put(bb.array())
                input.position(input.limit())
            }
        )

        val defaultEngine = OpusDecoderEngine()
        assertEquals(0, defaultEngine.decode(ByteArray(0), 0L, flushFirst = false).size)
        assertTrue(defaultEngine.ensureStarted())
        assertTrue(defaultEngine.lastStatus.contains("OK"))
        // Echo codec receives 4+ bytes -> produces valid >=1 float sample without crashing
        val echoDecoded = defaultEngine.decode(byteArrayOf(0x01, 0x02, 0x03, 0x04), 1_000L, flushFirst = true)
        assertTrue("Expected default decoder smoke output non-empty", echoDecoded.isNotEmpty())
        defaultEngine.release()

        // Explicit Float decoder via MediaCodec.createByCodecName exercises full ENCODING_PCM_FLOAT -> limited PCM16 decode path
        val floatEngine = OpusDecoderEngine(
            codecFactory = { android.media.MediaCodec.createByCodecName("c2.android.opus.decoder.float") }
        )
        assertTrue(floatEngine.ensureStarted())
        assertEquals(android.media.AudioFormat.ENCODING_PCM_FLOAT, floatEngine.activePcmEncodingForTest())
        val floatDecoded = floatEngine.decode(byteArrayOf(0x11, 0x22, 0x33), 20_000L, flushFirst = false)
        assertEquals(4, floatDecoded.size)
        assertEquals(16_384, floatDecoded[0].toInt())
        assertTrue(floatDecoded[1] in 31_100..32_767)
        assertTrue(floatDecoded[2] in -32_767..-31_100)
        floatEngine.release()

        // If Float codec initialization fails on first attempt, OpusDecoderEngine falls back to ENCODING_PCM_16BIT
        var factoryAttempt = 0
        val fallbackEngine = OpusDecoderEngine(
            codecFactory = {
                factoryAttempt++
                if (factoryAttempt == 1) {
                    throw IllegalArgumentException("Float output unsupported")
                }
                android.media.MediaCodec.createByCodecName("c2.android.opus.decoder.pcm16")
            }
        )
        assertTrue(fallbackEngine.ensureStarted())
        assertEquals(2, factoryAttempt)
        assertEquals(android.media.AudioFormat.ENCODING_PCM_16BIT, fallbackEngine.activePcmEncodingForTest())
        val pcmFallbackDecoded = fallbackEngine.decode(byteArrayOf(0x01, 0x02), 40_000L, flushFirst = false)
        assertEquals(960, pcmFallbackDecoded.size)
        assertEquals(100.toShort(), pcmFallbackDecoded[0])
        fallbackEngine.release()

        // Float PCM soft-limiter math boundaries
        val overSamples = floatArrayOf(0.5f, 0.95f, 1.25f, -1.30f)
        val converted = OpusDecoderEngine.floatSamplesToLimitedPcm16(overSamples)
        assertEquals(4, converted.size)
        assertEquals(16_384, converted[0].toInt())
        assertTrue("Sample above 0.95f must exceed linear 0.95f while staying smoothly bounded < 32767", converted[2] > converted[1] && converted[2] < Short.MAX_VALUE)
        assertTrue("Negative over -1.30f must stay negative without overflow wrap", converted[3] < (-31_100).toShort() && converted[3] > (-32_768).toShort())
        assertTrue("OpusDecoderEngine float config flag must request ENCODING_PCM_FLOAT", OpusDecoderEngine.shouldPreferFloatPcmOutput())
    }

    @Test
    fun receiverForegroundServiceAndMainActivityLifecycleAndKeyEventsWork() {
        val svcController = Robolectric.buildService(ReceiverForegroundService::class.java)
            .create()
            .startCommand(0, 1)
        val service = svcController.get()
        val binder = service.onBind(Intent()) as ReceiverForegroundService.LocalBinder
        assertEquals(service, binder.service)

        service.notifyPermissionsUpdated()
        service.refreshLocalDeviceInfo()
        service.selectEqPreset(EqPreset.CLEAR_SPEECH)
        service.setNightDrcEnabled(true)
        service.setLoudnessEnabled(true)
        service.setLatencyProfile(LatencyProfile.VIDEO)
        service.togglePureOledBackground()
        service.toggleToslinkKeepAlive()
        service.setSleepTimerMinutes(15)
        service.enableAmbientClockNow()
        assertTrue(service.uiState.value.isAmbientClock)

        // Volume & media keys must pass through to Android OS while Ambient stays undisturbed or handles D-pad wake
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val shadowApp = Shadows.shadowOf(app)
        shadowApp.setComponentNameAndServiceForBindService(
            android.content.ComponentName(app, ReceiverForegroundService::class.java),
            binder
        )
        shadowApp.setBindServiceCallsOnServiceConnectedDirectly(true)
        val actController = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        val activity = actController.get()
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP))
        assertTrue(service.uiState.value.isAmbientClock)

        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER))
        assertFalse(service.uiState.value.isAmbientClock)

        // Drive connected track state through MainActivity's Compose UI host
        service.onSessionActiveChanged("Reference Phone", true, LatencyProfile.VIDEO, 192, "PCM 10ms")
        service.onNowPlayingReceived(
            NowPlayingPayload("Song", "Artist", isPlaying = true, durationMs = 120_000L, positionMs = 30_000L),
            cachedArt = null
        )
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        service.sendRemoteCommand(RemoteCommandPayload(RemoteAction.PAUSE))
        service.respondToTakeover(false)

        actController.pause().stop().destroy()
        svcController.destroy()
    }

    @Test
    fun tvSystemVolumeControllerScalesStreamMusicAndHandlesFixedVolume() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val ctrl = TvSystemVolumeController(context)
        val initial = ctrl.readState()
        assertFalse(initial.isFixed)

        val updated = ctrl.applyVolume(percent = 50, muted = false)
        assertFalse(updated.isFixed)
        assertTrue(updated.effectivePercent in 40..60)

        val muted = ctrl.applyVolume(percent = 50, muted = true)
        assertTrue(muted.muted || muted.effectivePercent == 0)

        // Verify fixed-volume path reports fixed without mutating stream
        val fixedCtrl = TvSystemVolumeController(
            audioManager = am,
            isFixedChecker = { true }
        )
        val fixedState = fixedCtrl.applyVolume(percent = 30, muted = false)
        assertTrue(fixedState.isFixed)

        // Read-only HAL (isVolumeFixed=false, yet underlying stream stays pinned at max index)
        val maxIdx = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
        val roCtrl = TvSystemVolumeController(
            audioManager = am,
            isFixedChecker = { false },
            streamIndexReader = { maxIdx },
            streamIndexWriter = { /* no-op HAL */ }
        )
        val roState = roCtrl.applyVolume(percent = 40, muted = false)
        assertTrue(roState.isFixed)
        assertEquals(100, roState.effectivePercent)
    }

    @Test
    @Config(sdk = [34], qualifiers = "ru")
    fun receiverForegroundServiceOnConfigurationChangedRefreshesNotificationInNewLocale() {
        val svcController = Robolectric.buildService(ReceiverForegroundService::class.java).create()
        val service = svcController.get()
        service.onSessionActiveChanged("Pixel 9 Pro", true, LatencyProfile.MUSIC, 256, "Opus 20ms")
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val enCfg = android.content.res.Configuration(service.resources.configuration).apply {
            setLocale(java.util.Locale.ENGLISH)
        }
        @Suppress("DEPRECATION")
        service.resources.updateConfiguration(enCfg, service.resources.displayMetrics)
        service.onConfigurationChanged(enCfg)

        val nm = service.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        val channel = nm.getNotificationChannel("wavebridge_tv_channel")
        assertEquals("WaveBridge TV Receiver", channel?.name?.toString())
        val posted = Shadows.shadowOf(nm).allNotifications.lastOrNull()
        assertNotNull(posted)
        val title = posted!!.extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString().orEmpty()
        assertTrue("Expected English TV notification title after locale switch, got: $title", title.contains("Pixel 9 Pro") && !title.any { it in '\u0400'..'\u04FF' })

        svcController.destroy()
    }

    @Suppress("DEPRECATION")
    @Test
    fun receiverDecodeQueueCapacityAndWifiLockModeMatchApiLevelRequirements() {
        assertTrue(ReceiverForegroundService.DECODE_QUEUE_CAPACITY >= 128)
        assertEquals(
            android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF,
            ReceiverForegroundService.wifiLockModeForApi(android.os.Build.VERSION_CODES.TIRAMISU)
        )
        assertEquals(
            android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY,
            ReceiverForegroundService.wifiLockModeForApi(android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        )
    }

    @Test
    fun receiverWifiLockOnlyHeldInVideoLatencyProfileAndReleasedInMusicAndDisconnect() {
        val svcController = Robolectric.buildService(ReceiverForegroundService::class.java).create()
        val service = svcController.get()
        try {
            val wakeField = ReceiverForegroundService::class.java.getDeclaredField("partialWakeLock").apply { isAccessible = true }
            val wifiField = ReceiverForegroundService::class.java.getDeclaredField("wifiLock").apply { isAccessible = true }

            service.onSessionActiveChanged("Pixel 9 Pro", true, LatencyProfile.MUSIC, 1536, "PCM 20ms")
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            val wake1 = wakeField.get(service) as? android.os.PowerManager.WakeLock
            val wifi1 = wifiField.get(service) as? android.net.wifi.WifiManager.WifiLock
            assertTrue("Partial wake lock must be held while streaming", wake1?.isHeld == true)
            assertFalse("Low-latency Wi-Fi lock must NOT be held in MUSIC profile", wifi1?.isHeld == true)

            service.setLatencyProfile(LatencyProfile.VIDEO)
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            val wifi2 = wifiField.get(service) as? android.net.wifi.WifiManager.WifiLock
            assertTrue("Wi-Fi lock must be acquired in VIDEO profile", wifi2?.isHeld == true)

            service.setLatencyProfile(LatencyProfile.MUSIC)
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertFalse("Wi-Fi lock must be released when switching back to MUSIC", wifi2?.isHeld == true)
            assertTrue("Partial wake lock must remain held in MUSIC", wake1?.isHeld == true)

            service.setLatencyProfile(LatencyProfile.VIDEO)
            service.onSessionActiveChanged(null, false, LatencyProfile.VIDEO, 256, "Opus 20ms")
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertFalse(wifi2?.isHeld == true)
            assertFalse(wake1?.isHeld == true)
        } finally {
            svcController.destroy()
        }
    }

    @Test
    fun tvMediaSessionHostIgnoresStaleSlowArtworkDecodeAfterTrackChange() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val ioExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "TestArtDecode") }
        val dispatcher = ioExecutor.asCoroutineDispatcher()
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val firstEntered = java.util.concurrent.CountDownLatch(1)
        val releaseFirst = java.util.concurrent.CountDownLatch(1)
        val staleBmp = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val freshBmp = Bitmap.createBitmap(12, 12, Bitmap.Config.ARGB_8888)
        val calls = java.util.concurrent.atomic.AtomicInteger(0)

        val host = TvMediaSessionHost(
            context = context,
            onRemoteCommand = {},
            onAudioFocusLost = {},
            decodeScope = scope,
            bitmapDecoder = { _: ByteArray ->
                if (calls.incrementAndGet() == 1) {
                    firstEntered.countDown()
                    releaseFirst.await(2, java.util.concurrent.TimeUnit.SECONDS)
                    staleBmp
                } else {
                    freshBmp
                }
            }
        )
        try {
            host.start()
            val t1 = NowPlayingPayload("Old Song", "Artist 1", artworkHash = "art1")
            val t2 = NowPlayingPayload("New Song", "Artist 2", artworkHash = "art2")
            host.updateMetadata(t1, byteArrayOf(1, 2, 3), active = true)
            assertTrue(firstEntered.await(2, java.util.concurrent.TimeUnit.SECONDS))

            // Switch to Track 2 with art2 and wait for fresh decode BEFORE Track 1 finishes slow decode
            host.updateMetadata(t2, null, active = true)
            releaseFirst.countDown()
            Thread.sleep(60L)

            val meta = host.lastPublishedMetadataForTest
            assertEquals("New Song", meta?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE))
            assertEquals(null, meta?.getBitmap(android.media.MediaMetadata.METADATA_KEY_ALBUM_ART))
            val cachedBitmapField = TvMediaSessionHost::class.java.getDeclaredField("cachedArtBitmap").apply { isAccessible = true }
            assertEquals(null, cachedBitmapField.get(host))
        } finally {
            host.release()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun receiverForegroundServiceDiscardsPreResetQueuedAudioFrames() {
        val svcController = Robolectric.buildService(ReceiverForegroundService::class.java).create()
        val service = svcController.get()
        try {
            // Pause background decode worker deterministically so pre-reset frame stays queued until reset
            val decodeRunningField = ReceiverForegroundService::class.java.getDeclaredField("decodeRunning").apply { isAccessible = true }
            (decodeRunningField.get(service) as java.util.concurrent.atomic.AtomicBoolean).set(false)
            val futureField = ReceiverForegroundService::class.java.getDeclaredField("decodeWorkerFuture").apply { isAccessible = true }
            (futureField.get(service) as? java.util.concurrent.Future<*>)?.cancel(true)

            val stalePacket = com.ilya.tvstream.shared.protocol.AudioFramePacket(
                seq = 1L,
                captureTimestampUs = 1_000L,
                durationMs = 20,
                flags = 0,
                payload = byteArrayOf(1, 2, 3, 4)
            )
            service.onAudioPacketReceived(stalePacket, isLan = true)
            val queueField = ReceiverForegroundService::class.java.getDeclaredField("decodeQueue").apply { isAccessible = true }
            val queue = queueField.get(service) as java.util.Queue<*>
            assertEquals(1, queue.size)

            val genField = ReceiverForegroundService::class.java.getDeclaredField("streamGeneration").apply { isAccessible = true }
            val preResetGen = (genField.get(service) as java.util.concurrent.atomic.AtomicLong).get()

            service.onStreamResetNeeded()
            assertTrue("decodeQueue must be cleared immediately on stream reset", queue.isEmpty())
            assertTrue(
                "streamGeneration must increment on stream reset so in-flight pre-reset frames are skipped",
                (genField.get(service) as java.util.concurrent.atomic.AtomicLong).get() > preResetGen
            )
        } finally {
            svcController.destroy()
        }
    }

    @Test
    fun tvMediaSessionHostSkipsRedundantSetMetadataAndPlaybackStateWhenUnchanged() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val ioExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "TestArtDedup") }
        val dispatcher = ioExecutor.asCoroutineDispatcher()
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val decodeCount = java.util.concurrent.atomic.AtomicInteger(0)
        val elapsedMs = java.util.concurrent.atomic.AtomicLong(10_000L)
        val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        var returnNullBitmap = false

        val host = TvMediaSessionHost(
            context = context,
            onRemoteCommand = {},
            onAudioFocusLost = {},
            decodeScope = scope,
            bitmapDecoder = { _: ByteArray ->
                decodeCount.incrementAndGet()
                if (returnNullBitmap) null else bmp
            },
            clockElapsedMs = { elapsedMs.get() }
        )
        try {
            host.start()
            val art = byteArrayOf(10, 20, 30, 40)
            val t1 = NowPlayingPayload(
                title = "Track A",
                artist = "Artist A",
                album = "Album A",
                durationMs = 180_000L,
                positionMs = 1_000L,
                isPlaying = true,
                artworkHash = "hash-a"
            )
            // Initial update with uncached art -> publishes ONCE directly with decoded bitmap (no intermediate null-art blip!)
            host.updateMetadata(t1, art, active = true)
            val deadline = System.currentTimeMillis() + 2_000L
            while (host.metadataPublishCountForTest < 1 && System.currentTimeMillis() < deadline) {
                Thread.sleep(10L)
            }
            Thread.sleep(40L)
            assertEquals(1, host.metadataPublishCountForTest)
            assertNotNull(host.lastPublishedMetadataForTest?.getBitmap(android.media.MediaMetadata.METADATA_KEY_ALBUM_ART))
            assertEquals(1, host.playbackStatePublishCountForTest)
            assertEquals(1, decodeCount.get())

            // Duplicate update within 350ms playing drift tolerance -> skips BOTH setMetadata and setPlaybackState
            elapsedMs.addAndGet(100L)
            host.updateMetadata(t1.copy(positionMs = 1_120L), art, active = true)
            Thread.sleep(40L)
            assertEquals(1, host.metadataPublishCountForTest)
            assertEquals(1, host.playbackStatePublishCountForTest)
            assertEquals(1, decodeCount.get())

            // Pause & repeated paused ticks -> playbackState updates once on pause, skips duplicate paused update
            host.updateMetadata(t1.copy(positionMs = 15_000L, isPlaying = false), art, active = true)
            host.updateMetadata(t1.copy(positionMs = 15_000L, isPlaying = false), byteArrayOf(10, 20, 30, 40), active = true)
            Thread.sleep(40L)
            assertEquals(1, host.metadataPublishCountForTest)
            assertEquals(2, host.playbackStatePublishCountForTest)
            assertEquals(1, decodeCount.get())

            // Track change while debounced old artwork stays identical: publishes metadata once without re-decoding bitmap
            val t2 = t1.copy(title = "Track B", artworkHash = "hash-b", positionMs = 0L)
            host.updateMetadata(t2, art, active = true)
            assertEquals(2, host.metadataPublishCountForTest)
            assertEquals(3, host.playbackStatePublishCountForTest)
            assertEquals(1, decodeCount.get())

            // Incoming new artwork bytes for t2 -> waits for decode & publishes once with new bitmap (no null-art blip in between)
            val art2 = byteArrayOf(50, 60, 70, 80)
            host.updateMetadata(t2, art2, active = true)
            val deadline2 = System.currentTimeMillis() + 2_000L
            while (host.metadataPublishCountForTest < 3 && System.currentTimeMillis() < deadline2) {
                Thread.sleep(10L)
            }
            assertEquals(3, host.metadataPublishCountForTest)
            assertNotNull(host.lastPublishedMetadataForTest?.getBitmap(android.media.MediaMetadata.METADATA_KEY_ALBUM_ART))
            assertEquals(3, host.playbackStatePublishCountForTest) // same paused state & pos=0 -> skipped redundant setPlaybackState

            // Corrupt new artwork decode failure still publishes text metadata once without bitmap
            returnNullBitmap = true
            val t3 = t1.copy(title = "Track C", artworkHash = "hash-c", positionMs = 0L)
            host.updateMetadata(t3, byteArrayOf(99, 98, 97), active = true)
            val deadline3 = System.currentTimeMillis() + 2_000L
            while (host.metadataPublishCountForTest < 4 && System.currentTimeMillis() < deadline3) {
                Thread.sleep(10L)
            }
            assertEquals(4, host.metadataPublishCountForTest)
            assertEquals("Track C", host.lastPublishedMetadataForTest?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE))
            assertEquals(null, host.lastPublishedMetadataForTest?.getBitmap(android.media.MediaMetadata.METADATA_KEY_ALBUM_ART))

            // Clearing artwork when already null skips duplicate setMetadata
            host.updateMetadata(t3, null, active = true)
            assertEquals(4, host.metadataPublishCountForTest)

            // Skipping to Track 4 with deferPendingArtwork = true updates PlaybackState immediately, cancels stale art, and skips intermediate setMetadata
            val t4 = t1.copy(title = "Track D", artworkHash = "hash-d", positionMs = 2_000L, isPlaying = false)
            returnNullBitmap = false
            val pbBeforeDefer = host.playbackStatePublishCountForTest
            host.updateMetadata(t4, null, active = true, deferPendingArtwork = true)
            Thread.sleep(30L)
            assertEquals(4, host.metadataPublishCountForTest)
            assertEquals(pbBeforeDefer + 1, host.playbackStatePublishCountForTest)

            // When incoming ALBUM_ART arrives, setMetadata publishes ONCE with the new bitmap
            host.updateMetadata(t4, byteArrayOf(41, 42, 43, 44), active = true, deferPendingArtwork = false)
            val deadline4 = System.currentTimeMillis() + 2_000L
            while (host.metadataPublishCountForTest < 5 && System.currentTimeMillis() < deadline4) {
                Thread.sleep(10L)
            }
            assertEquals(5, host.metadataPublishCountForTest)
            assertEquals("Track D", host.lastPublishedMetadataForTest?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE))
            assertNotNull(host.lastPublishedMetadataForTest?.getBitmap(android.media.MediaMetadata.METADATA_KEY_ALBUM_ART))
        } finally {
            host.release()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun tvHistoryStorePersists50TracksDownscalesThumbnailsTo96AndPrunesOldFiles() = kotlinx.coroutines.runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("wavebridge_history_test").toFile()
        try {
            val store = com.ilya.tvstream.receiver.service.TvHistoryStore(dir)

            // Create large 320x240 JPEG bytes
            val bmp = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
            Canvas(bmp).drawColor(AndroidColor.rgb(40, 120, 200))
            val baos = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 90, baos)
            val largeArt = baos.toByteArray()
            bmp.recycle()

            // Save 55 tracks & thumbnails -> oldest 5 get evicted from history + disk thumbs LRU
            val entries = (1..55).map { i ->
                val hash = "hash_$i"
                store.saveThumbnail(hash, largeArt)
                com.ilya.tvstream.receiver.service.HistoryEntry(
                    title = "Song $i",
                    artist = "Artist $i",
                    appLabel = "Spotify",
                    mediaKind = MediaKind.MUSIC,
                    recordedAtMs = 1_700_000_000_000L + i * 1_000L,
                    artworkHash = hash
                )
            }
            store.persistHistory(entries)

            // Reload from fresh store instance -> returns top 50 preserving artworkHash
            val reloadedStore = com.ilya.tvstream.receiver.service.TvHistoryStore(dir)
            val restored = reloadedStore.loadHistory()
            assertEquals(50, restored.size)
            assertEquals("Song 1", restored.first().title)
            assertEquals("hash_1", restored.first().artworkHash)
            assertEquals("Song 50", restored.last().title)

            // Disk thumbnails pruned to keep only active 50 tracks (hash_51..55 pruned)
            val thumbs = store.thumbsDirForTest().listFiles()?.toList().orEmpty()
            assertEquals(50, thumbs.size)
            assertTrue(store.thumbnailFileForTest("hash_1").exists())
            assertFalse(store.thumbnailFileForTest("hash_55").exists())

            // Stored thumbnail decoded from disk is downscaled <= 96x96
            val loadedThumb = reloadedStore.loadThumbnailBitmap("hash_1")
            assertNotNull(loadedThumb)
            assertTrue(loadedThumb!!.width <= 96 && loadedThumb.height <= 96)

            // Path-traversal hash is safely sanitized inside thumbsDirForTest
            val traversalHash = "../../etc/passwd"
            store.saveThumbnail(traversalHash, largeArt)
            val safeFile = store.thumbnailFileForTest(traversalHash)
            assertEquals(store.thumbsDirForTest().canonicalPath, safeFile.parentFile!!.canonicalPath)

            // clearAll wipes both history.json and all thumbnails
            store.clearAll()
            assertTrue(reloadedStore.loadHistory().isEmpty())
            assertTrue(store.thumbsDirForTest().listFiles()?.isEmpty() ?: true)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun tvHistoryStorePreventsStalePersistAndSaveThumbnailFromOverwritingLaterClearAll() = kotlinx.coroutines.runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("wavebridge_history_race_test").toFile()
        val ioPool = java.util.concurrent.Executors.newFixedThreadPool(3)
        try {
            val bmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
            Canvas(bmp).drawColor(AndroidColor.MAGENTA)
            val baos = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 90, baos)
            val artBytes = baos.toByteArray()
            bmp.recycle()

            val hash = "race_0"
            val enteredBeforeClear = java.util.concurrent.CountDownLatch(2)
            val clearFinished = java.util.concurrent.CountDownLatch(1)
            val dispatchIndex = java.util.concurrent.atomic.AtomicInteger(0)
            val deterministicRaceIo = object : kotlinx.coroutines.CoroutineDispatcher() {
                override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                    val idx = dispatchIndex.incrementAndGet()
                    ioPool.execute {
                        if (idx <= 2) {
                            enteredBeforeClear.countDown()
                            clearFinished.await(2, java.util.concurrent.TimeUnit.SECONDS)
                        }
                        block.run()
                    }
                }
            }

            val store = com.ilya.tvstream.receiver.service.TvHistoryStore(dir, ioDispatcher = deterministicRaceIo)
            val entryOld = listOf(
                com.ilya.tvstream.receiver.service.HistoryEntry("Old", "A", "Spotify", MediaKind.MUSIC, 1_000L, hash)
            )

            val saveFuture = java.util.concurrent.CompletableFuture.runAsync {
                kotlinx.coroutines.runBlocking { store.saveThumbnail(hash, artBytes) }
            }
            val persistFuture = java.util.concurrent.CompletableFuture.runAsync {
                kotlinx.coroutines.runBlocking { store.persistHistory(entryOld) }
            }
            assertTrue(
                "saveThumbnail and persistHistory must both reach ioDispatcher before clearAll",
                enteredBeforeClear.await(2, java.util.concurrent.TimeUnit.SECONDS)
            )

            store.clearAll()
            clearFinished.countDown()

            saveFuture.get(5, java.util.concurrent.TimeUnit.SECONDS)
            persistFuture.get(5, java.util.concurrent.TimeUnit.SECONDS)

            assertTrue("clearAll launched after stale persistHistory must leave history empty", store.loadHistory().isEmpty())
            assertFalse("clearAll launched after stale saveThumbnail must leave no resurrected thumbnail", store.thumbnailFileForTest(hash).exists())
        } finally {
            ioPool.shutdownNow()
            dir.deleteRecursively()
        }
    }
}
