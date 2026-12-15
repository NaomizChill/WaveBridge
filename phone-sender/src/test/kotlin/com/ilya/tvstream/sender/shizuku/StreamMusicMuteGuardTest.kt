package com.ilya.tvstream.sender.shizuku

import android.content.Context
import android.media.AudioManager
import android.os.DeadObjectException
import androidx.test.core.app.ApplicationProvider
import com.ilya.tvstream.sender.service.CaptureModePreference
import com.ilya.tvstream.sender.service.SenderForegroundService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StreamMusicMuteGuardTest {

    private class RecordingVolumeAdapter(
        var muted: Boolean = false,
        var volume: Int = 4,
        var postSwitchVolumeDrift: Int? = null
    ) : StreamVolumeAdapter {
        val events = mutableListOf<String>()

        override fun isMusicStreamMuted(): Boolean {
            events += "isMuted=$muted"
            return muted
        }

        override fun getMusicStreamVolume(): Int {
            events += "getVol=$volume"
            return volume
        }

        override fun adjustMusicMute() {
            events += "adjustMute"
            muted = true
        }

        override fun adjustMusicUnmute() {
            events += "adjustUnmute"
            muted = false
            postSwitchVolumeDrift?.let { drifted ->
                volume = drifted
                postSwitchVolumeDrift = null
            }
        }

        override fun setMusicStreamVolume(index: Int) {
            events += "setVol=$index"
            volume = index
        }
    }

    @Test
    fun guardSnapshotsMutesWaitsBeforeAndAfterAndRestoresOriginalLowVolume() {
        val adapter = RecordingVolumeAdapter(
            muted = false,
            volume = 4,
            postSwitchVolumeDrift = 25
        )
        val guard = StreamMusicMuteGuard(
            adapter = adapter,
            preSwitchWaitMs = 70L,
            postSwitchWaitMs = 300L,
            sleeper = { ms -> adapter.events += "sleep=$ms" }
        )

        val result = guard.runWithMuteWindow {
            assertTrue("STREAM_MUSIC must be muted during AudioPolicy switch", adapter.muted)
            adapter.events += "SWITCH_POLICY"
            "OK"
        }

        assertEquals("OK", result)
        assertFalse("STREAM_MUSIC must be unmuted after transition", adapter.muted)
        assertEquals("Saved low volume must be restored after AudioFlinger drift", 4, adapter.volume)
        assertEquals(
            listOf(
                "isMuted=false",
                "getVol=4",
                "adjustMute",
                "sleep=70",
                "SWITCH_POLICY",
                "sleep=300",
                "adjustUnmute",
                "getVol=25",
                "setVol=4"
            ),
            adapter.events
        )
    }

    @Test
    fun guardPreservesExistingUserMuteWithoutForceUnmutingOrDelaying() {
        val adapter = RecordingVolumeAdapter(muted = true, volume = 3)
        val guard = StreamMusicMuteGuard(
            adapter = adapter,
            preSwitchWaitMs = 70L,
            postSwitchWaitMs = 300L,
            sleeper = { ms -> adapter.events += "sleep=$ms" }
        )

        guard.runWithMuteWindow {
            adapter.events += "SWITCH_POLICY"
        }

        assertTrue("Pre-existing user mute must be preserved", adapter.muted)
        assertEquals(3, adapter.volume)
        assertEquals(
            listOf("isMuted=true", "getVol=3", "SWITCH_POLICY"),
            adapter.events
        )
    }

    @Test
    fun guardAlwaysUnmutesAndRestoresVolumeOnExceptionAndThreadInterrupt() {
        val adapter = RecordingVolumeAdapter(muted = false, volume = 5, postSwitchVolumeDrift = 20)
        val guard = StreamMusicMuteGuard(
            adapter = adapter,
            preSwitchWaitMs = 70L,
            postSwitchWaitMs = 300L,
            sleeper = { ms -> adapter.events += "sleep=$ms" }
        )

        var thrown: Throwable? = null
        try {
            guard.runWithMuteWindow {
                adapter.events += "POLICY_FAIL"
                throw IllegalStateException("AudioPolicy rejected")
            }
        } catch (t: Throwable) {
            thrown = t
        }
        assertTrue(thrown is IllegalStateException)
        assertFalse("STREAM_MUSIC must never stay muted after exception", adapter.muted)
        assertEquals(5, adapter.volume)

        // Real uninterruptible sleep path: interrupting thread must NOT abort 70/300ms waits or unmute
        val started = CountDownLatch(1)
        val done = CountDownLatch(1)
        var capturedWasInterruptedAfter = false
        val customAdapter = RecordingVolumeAdapter(muted = false, volume = 4, postSwitchVolumeDrift = 18)
        val timedGuard = StreamMusicMuteGuard(
            adapter = customAdapter,
            preSwitchWaitMs = 65L,
            postSwitchWaitMs = 260L
        )
        var elapsedMs = 0L
        val worker = Thread {
            started.countDown()
            Thread.currentThread().interrupt()
            val t0 = System.nanoTime()
            timedGuard.runWithMuteWindow {
                customAdapter.events += "SWITCH"
            }
            elapsedMs = (System.nanoTime() - t0) / 1_000_000L
            capturedWasInterruptedAfter = Thread.interrupted()
            done.countDown()
        }
        worker.start()
        assertTrue(started.await(1, TimeUnit.SECONDS))
        assertTrue(done.await(3, TimeUnit.SECONDS))
        assertTrue("Full pre+post waits must execute despite interrupt (got ${elapsedMs}ms)", elapsedMs >= 290L)
        assertTrue("Thread interrupt status should be restored after unmute", capturedWasInterruptedAfter)
        assertFalse(customAdapter.muted)
        assertEquals(4, customAdapter.volume)
    }

    @Test
    fun nestedReapplyWindowKeepsOutermostMuteWithoutIntermediateUnmute() {
        val adapter = RecordingVolumeAdapter(muted = false, volume = 6)
        val guard = StreamMusicMuteGuard(
            adapter = adapter,
            preSwitchWaitMs = 70L,
            postSwitchWaitMs = 300L,
            sleeper = { ms -> adapter.events += "sleep=$ms" }
        )

        guard.runWithMuteWindow {
            adapter.events += "UNREGISTER_OLD"
            guard.runWithMuteWindow {
                assertTrue(adapter.muted)
                adapter.events += "REGISTER_NEW"
            }
            assertTrue("Must remain muted between unregister and register", adapter.muted)
            adapter.events += "AFTER_INNER"
        }

        assertFalse(adapter.muted)
        assertEquals(
            listOf(
                "isMuted=false",
                "getVol=6",
                "adjustMute",
                "sleep=70",
                "UNREGISTER_OLD",
                "REGISTER_NEW",
                "AFTER_INNER",
                "sleep=300",
                "adjustUnmute",
                "getVol=6"
            ),
            adapter.events
        )
    }

    @Test
    fun shizukuAudioUserServiceProtectsActiveUnregisterSkipsIdleStopAndRestoresOnDestroy() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val adapter = RecordingVolumeAdapter(muted = false, volume = 4)
        val guard = StreamMusicMuteGuard(
            adapter = adapter,
            preSwitchWaitMs = 70L,
            postSwitchWaitMs = 300L,
            sleeper = { ms -> adapter.events += "sleep=$ms" }
        )
        var exits = 0
        val svc = ShizukuAudioUserService(ctx, guard) { exits++ }

        // Idle stop/destroy must NOT spuriously mute user's music
        svc.stopCapture()
        assertTrue("Idle stop must not mute STREAM_MUSIC", adapter.events.isEmpty())

        // Simulate active AudioPolicy held in ShizukuAudioUserService
        val policyField = ShizukuAudioUserService::class.java.getDeclaredField("audioPolicyObj").apply {
            isAccessible = true
        }
        val mgrField = ShizukuAudioUserService::class.java.getDeclaredField("audioManagerObj").apply {
            isAccessible = true
        }
        policyField.set(svc, Any())
        mgrField.set(svc, ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager)

        svc.stopCapture()
        assertFalse("STREAM_MUSIC must be unmuted after active stopCapture", adapter.muted)
        assertEquals(4, adapter.volume)
        assertTrue(adapter.events.contains("adjustMute"))
        assertTrue(adapter.events.contains("sleep=70"))
        assertTrue(adapter.events.contains("sleep=300"))
        assertTrue(adapter.events.contains("adjustUnmute"))

        // If mute were somehow left stranded, destroy() must always restore before exit
        adapter.events.clear()
        val depthField = StreamMusicMuteGuard::class.java.getDeclaredField("depth").apply { isAccessible = true }
        val snapField = StreamMusicMuteGuard::class.java.getDeclaredField("activeSnapshot").apply { isAccessible = true }
        val appliedField = StreamMusicMuteGuard::class.java.getDeclaredField("muteAppliedByGuard").apply { isAccessible = true }
        adapter.muted = true
        adapter.volume = 25
        depthField.setInt(guard, 1)
        snapField.set(guard, StreamMusicMuteGuard.MuteSnapshot(wasMuted = false, savedVolumeIndex = 4))
        appliedField.setBoolean(guard, true)

        svc.destroy()
        assertFalse("destroy() must restore stranded STREAM_MUSIC mute", adapter.muted)
        assertEquals("destroy() must restore saved low volume", 4, adapter.volume)
        assertEquals(1, exits)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun coroutineCancellationAndServiceDestroyRecoverFromStrandedMuteViaNonCancellable() = runBlocking {
        val adapter = RecordingVolumeAdapter(muted = false, volume = 3, postSwitchVolumeDrift = 22)
        val guard = StreamMusicMuteGuard(
            adapter = adapter,
            preSwitchWaitMs = 70L,
            postSwitchWaitMs = 300L,
            sleeper = { ms -> adapter.events += "sleep=$ms" }
        )
        val ipcStarted = CountDownLatch(1)
        val job = launch(kotlinx.coroutines.Dispatchers.Default) {
            guard.runWithIpcSafetyNet(delayFn = { ms -> adapter.events += "suspendDelay=$ms" }) {
                // Simulate remote Shizuku process muted STREAM_MUSIC and hung before crash/cancel
                adapter.muted = true
                adapter.volume = 22
                ipcStarted.countDown()
                delay(5_000L)
            }
        }
        assertTrue(ipcStarted.await(1, TimeUnit.SECONDS))
        job.cancel(CancellationException("user cancelled"))
        job.join()

        assertFalse("Cancelled IPC safety net must unmute via NonCancellable", adapter.muted)
        assertEquals("Cancelled IPC safety net must restore original low volume", 3, adapter.volume)
        assertTrue(adapter.events.contains("suspendDelay=300"))
        assertTrue(adapter.events.contains("adjustUnmute"))

        // Verify SenderForegroundService + real Robolectric AudioManager on DeadObjectException during stop/onDestroy
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.setStreamVolume(AudioManager.STREAM_MUSIC, 4, 0)
        if (am.isStreamMute(AudioManager.STREAM_MUSIC)) {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
        }
        assertFalse(am.isStreamMute(AudioManager.STREAM_MUSIC))

        val serviceController = Robolectric.buildService(SenderForegroundService::class.java).create()
        val service = serviceController.get()
        service.setCaptureMode(CaptureModePreference.SHIZUKU_SILENT)
        val shizukuField = SenderForegroundService::class.java.getDeclaredField("shizukuAudioService").apply {
            isAccessible = true
        }
        val crashingShizuku = object : IShizukuAudioService.Stub() {
            override fun registerClientToken(clientToken: android.os.IBinder?) {}
            override fun startCaptureLoopback(uid: Int, writeFd: android.os.ParcelFileDescriptor?, clientToken: android.os.IBinder?) = ""
            override fun stopCapture() {
                // Simulate ShizukuAudioUserService muted STREAM_MUSIC then crashed mid-unregister!
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
                throw DeadObjectException("Simulated binder crash mid-mute")
            }
            override fun dispatchMediaCommand(token: android.media.session.MediaSession.Token?, packageName: String?, action: String?, actionLabel: String?, seekPosMs: Long) = false
            override fun destroy() {}
            override fun installApkStream(apkFd: android.os.ParcelFileDescriptor?, sizeBytes: Long) = null
            override fun grantWaveBridgePermissions(clientToken: android.os.IBinder?) = "{}"
            override fun startCaptureLoopbackFiltered(sampleRateHz: Int, writeFd: android.os.ParcelFileDescriptor?, deathToken: android.os.IBinder?, filterMode: Int, targetUids: IntArray?) = ""
        }
        shizukuField.set(service, crashingShizuku)

        service.stopStreamingSession("Stopped")
        assertFalse("Service safety net must recover STREAM_MUSIC after Binder crash", am.isStreamMute(AudioManager.STREAM_MUSIC))
        assertEquals(4, am.getStreamVolume(AudioManager.STREAM_MUSIC))

        // Re-verify destroy() safety snapshot recovery when AudioManager was left muted
        val safetyGuard = service.shizukuMuteSafetyGuardForTest()
        safetyGuard.injectStrandedSafetySnapshotForTest(wasMuted = false, savedVolumeIndex = 4)
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
        assertTrue(am.isStreamMute(AudioManager.STREAM_MUSIC))

        serviceController.destroy()
        assertFalse("onDestroy must never leave STREAM_MUSIC muted", am.isStreamMute(AudioManager.STREAM_MUSIC))
        assertEquals(4, am.getStreamVolume(AudioManager.STREAM_MUSIC))
    }

    @Test
    fun concurrentStopCaptureAndCaptureThreadExitMuteOnceWithoutDoubleMuteBlip() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val adapter = RecordingVolumeAdapter(muted = false, volume = 2)
        val pipeBreakEntered = CountDownLatch(1)
        val releasePipeThread = CountDownLatch(1)
        val guard = StreamMusicMuteGuard(
            adapter = adapter,
            preSwitchWaitMs = 70L,
            postSwitchWaitMs = 300L,
            sleeper = { ms ->
                adapter.events += "sleep=$ms"
                if (ms == 70L) {
                    releasePipeThread.countDown()
                    pipeBreakEntered.await(300, TimeUnit.MILLISECONDS)
                    Thread.sleep(40L)
                }
            }
        )

        val svc = ShizukuAudioUserService(ctx, guard) {}
        val policyField = ShizukuAudioUserService::class.java.getDeclaredField("audioPolicyObj").apply {
            isAccessible = true
        }
        val mgrField = ShizukuAudioUserService::class.java.getDeclaredField("audioManagerObj").apply {
            isAccessible = true
        }
        val threadField = ShizukuAudioUserService::class.java.getDeclaredField("captureThread").apply {
            isAccessible = true
        }
        val stopInternalMethod = ShizukuAudioUserService::class.java.getDeclaredMethod("stopCaptureInternal").apply {
            isAccessible = true
        }

        val workerReady = CountDownLatch(1)
        val fakeCaptureThread = Thread {
            workerReady.countDown()
            releasePipeThread.await(1, TimeUnit.SECONDS)
            pipeBreakEntered.countDown()
            stopInternalMethod.invoke(svc)
        }
        policyField.set(svc, Any())
        mgrField.set(svc, ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager)
        threadField.set(svc, fakeCaptureThread)
        fakeCaptureThread.start()
        assertTrue(workerReady.await(1, TimeUnit.SECONDS))

        svc.stopCapture()
        fakeCaptureThread.join(1_500L)

        assertFalse("fakeCaptureThread must exit promptly without deadlock", fakeCaptureThread.isAlive)
        assertFalse("STREAM_MUSIC must end unmuted", adapter.muted)
        assertEquals(2, adapter.volume)
        assertEquals("Must mute only once across concurrent stopCapture + captureThread exit", 1, adapter.events.count { it == "adjustMute" })
        assertEquals("Must unmute only once across concurrent stopCapture + captureThread exit", 1, adapter.events.count { it == "adjustUnmute" })
    }

    @Test
    fun androidHardMuteAdapterRequestsAndAbandonsTransientAudioFocusWithoutLeaking() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val hardAdapter = AndroidHardMuteAdapter(am)

        // Robolectric lacks real AudioService master-mute implementation; verify fail-closed fallback behavior
        assertFalse(hardAdapter.tryEnableMasterMute())
        hardAdapter.disableMasterMute()

        val shadowAm = org.robolectric.Shadows.shadowOf(am)
        assertTrue(hardAdapter.requestTransientAudioFocus())
        val firstReq = shadowAm.lastAudioFocusRequest?.audioFocusRequest
        assertTrue(firstReq != null)

        // Second request before abandon must abandon the first request rather than dropping it
        assertTrue(hardAdapter.requestTransientAudioFocus())
        assertEquals(firstReq, shadowAm.lastAbandonedAudioFocusRequest)

        val secondReq = shadowAm.lastAudioFocusRequest?.audioFocusRequest
        hardAdapter.abandonTransientAudioFocus()
        assertEquals(secondReq, shadowAm.lastAbandonedAudioFocusRequest)
    }

    @Test
    fun hardMuteFallbackWithAlreadyMutedStreamStillRequestsAudioFocusAndWaits() {
        val adapter = RecordingVolumeAdapter(muted = true, volume = 4)
        val hardEvents = mutableListOf<String>()
        val hard = object : HardMuteAdapter {
            var focusHeld = false
            override fun isMasterMuted() = false
            override fun tryEnableMasterMute(): Boolean {
                hardEvents += "tryMaster"
                return false
            }
            override fun disableMasterMute() {
                hardEvents += "disableMaster"
            }
            override fun requestTransientAudioFocus(): Boolean {
                hardEvents += "reqFocus"
                focusHeld = true
                return true
            }
            override fun abandonTransientAudioFocus() {
                hardEvents += "abandonFocus"
                focusHeld = false
            }
        }
        val guard = StreamMusicMuteGuard(
            adapter = adapter,
            preSwitchWaitMs = 70L,
            postSwitchWaitMs = 300L,
            sleeper = { ms -> hardEvents += "sleep=$ms" },
            hardMuteAdapter = hard,
            focusPreSwitchWaitMs = 100L,
            focusPostSwitchWaitMs = 320L
        )

        guard.runWithMuteWindow(reason = "unregister_audio_policy", useHardMute = true) {
            assertTrue(hard.focusHeld)
            hardEvents += "UNREGISTER"
        }

        assertFalse(hard.focusHeld)
        assertTrue("Pre-existing user STREAM_MUSIC mute must stay preserved", adapter.muted)
        assertEquals(listOf("tryMaster", "reqFocus", "sleep=100", "UNREGISTER", "sleep=320", "abandonFocus"), hardEvents)
    }
}
