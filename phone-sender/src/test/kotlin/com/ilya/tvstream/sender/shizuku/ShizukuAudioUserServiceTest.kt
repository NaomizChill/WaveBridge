package com.ilya.tvstream.sender.shizuku

import android.content.Context
import android.media.AudioManager
import android.os.Binder
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import java.io.DataInputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ShizukuAudioUserServiceTest {

    private class EventVolumeAdapter(
        val events: MutableList<String>,
        var muted: Boolean = false,
        var volume: Int = 2,
        var postSwitchVolumeDrift: Int? = null
    ) : StreamVolumeAdapter {
        override fun isMusicStreamMuted(): Boolean {
            events += "isMusicMuted=$muted"
            return muted
        }

        override fun getMusicStreamVolume(): Int {
            events += "getMusicVol=$volume"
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
            events += "setMusicVol=$index"
            volume = index
        }
    }

    private class EventHardMuteAdapter(
        val events: MutableList<String>,
        var masterMuted: Boolean = false,
        var allowMasterMute: Boolean = true,
        var throwOnMasterMute: Boolean = false,
        var focusGranted: Boolean = true
    ) : HardMuteAdapter {
        var focusHeld = false

        override fun isMasterMuted(): Boolean {
            events += "isMasterMuted=$masterMuted"
            return masterMuted
        }

        override fun tryEnableMasterMute(): Boolean {
            events += "tryEnableMasterMute"
            if (throwOnMasterMute) {
                throw SecurityException("Permission denial: MODIFY_AUDIO_SETTINGS_PRIVILEGED")
            }
            if (!allowMasterMute) {
                return false
            }
            masterMuted = true
            return true
        }

        override fun disableMasterMute() {
            events += "disableMasterMute"
            masterMuted = false
        }

        override fun requestTransientAudioFocus(): Boolean {
            events += "requestTransientAudioFocus"
            focusHeld = focusGranted
            return focusGranted
        }

        override fun abandonTransientAudioFocus() {
            events += "abandonTransientAudioFocus"
            focusHeld = false
        }
    }

    private class FakeRecordHandle(
        val id: String,
        val events: MutableList<String>,
        private val blockReadUntilStopped: Boolean = true,
        private val throwOnStart: Throwable? = null,
        private val firstReadGate: CountDownLatch? = null,
        private val firstReadResult: Int? = null,
        private val secondReadGate: CountDownLatch? = null
    ) : LoopbackRecordHandle {
        private val stopped = AtomicBoolean(false)
        private val stopLatch = CountDownLatch(1)
        private val readCount = AtomicInteger(0)
        val firstReadEntered = CountDownLatch(1)
        val secondReadEntered = CountDownLatch(1)
        val totalReadCalls = AtomicInteger(0)

        override fun startRecording() {
            events += "recordStart:$id"
            throwOnStart?.let { throw it }
        }

        override fun read(buffer: ByteArray, offset: Int, size: Int): Int {
            totalReadCalls.incrementAndGet()
            val n = readCount.incrementAndGet()
            if (n == 1) {
                firstReadEntered.countDown()
                if (firstReadGate != null) {
                    firstReadGate.await(1_000L, TimeUnit.MILLISECONDS)
                }
                if (firstReadResult != null) {
                    events += "recordFirstReadResult:$id=$firstReadResult"
                    return firstReadResult
                }
                if (stopped.get()) return -1
                events += "recordFirstRead:$id"
                buffer.fill(0x2A, offset, offset + minOf(size, 64))
                return minOf(size, 64)
            }
            if (n == 2 && secondReadGate != null) {
                secondReadEntered.countDown()
                val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(2_000L)
                var interrupted = false
                while (true) {
                    val remNs = deadlineNs - System.nanoTime()
                    if (remNs <= 0L) break
                    try {
                        if (secondReadGate.await(remNs, TimeUnit.NANOSECONDS)) break
                    } catch (_: InterruptedException) {
                        interrupted = true
                    }
                }
                if (interrupted) Thread.currentThread().interrupt()
                return -1
            }
            if (blockReadUntilStopped) {
                stopLatch.await(2_000L, TimeUnit.MILLISECONDS)
                return -1
            }
            return -1
        }

        override fun stop() {
            events += "recordStop:$id"
            stopped.set(true)
            stopLatch.countDown()
        }

        override fun release() {
            events += "recordRelease:$id"
        }
    }

    private class FakePolicyBackend(
        val events: MutableList<String>,
        private val recordFactory: (attempt: Int) -> FakeRecordHandle,
        private val throwOnUnregister: Boolean = false
    ) : LoopbackPolicyBackend {
        private val attempts = AtomicInteger(0)
        val registeredPolicies = mutableListOf<String>()
        val unregisteredPolicies = mutableListOf<String>()

        override fun registerLoopback(
            context: Context,
            audioManager: AudioManager,
            sampleRateHz: Int,
            filterMode: Int,
            targetUids: IntArray
        ): LoopbackPolicyRegistration {
            val idx = attempts.incrementAndGet()
            val policyToken = "policy-$idx"
            registeredPolicies += policyToken
            events += "registerPolicy:$policyToken"
            return LoopbackPolicyRegistration(
                policy = policyToken,
                record = recordFactory(idx),
                error = null
            )
        }

        override fun unregisterPolicy(audioManager: AudioManager, policy: Any) {
            events += "unregisterPolicy:$policy"
            unregisteredPolicies += policy.toString()
            if (throwOnUnregister) {
                throw IllegalStateException("Simulated unregister failure")
            }
        }
    }

    @Test
    fun connectStartsCaptureThreadAndWaitsFirstReadInsideMuteWindowBeforeUnmuting() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val events = CopyOnWriteArrayList<String>()
        val volAdapter = EventVolumeAdapter(events, muted = false, volume = 2)
        val hardAdapter = EventHardMuteAdapter(events, masterMuted = false)
        val guard = StreamMusicMuteGuard(
            adapter = volAdapter,
            preSwitchWaitMs = 70L,
            postSwitchWaitMs = 300L,
            sleeper = { ms -> events += "sleep=$ms" },
            hardMuteAdapter = hardAdapter
        )
        lateinit var createdRecord: FakeRecordHandle
        val backend = FakePolicyBackend(
            events = events,
            recordFactory = { idx ->
                FakeRecordHandle("r$idx", events).also { createdRecord = it }
            }
        )
        val svc = ShizukuAudioUserService(
            context = ctx,
            muteGuard = guard,
            policyBackend = backend,
            firstReadWaitMs = 150L
        ) {}.apply { callerUidVerifier = { true } }

        val pipe = ParcelFileDescriptor.createPipe()
        try {
            val res = svc.startCaptureLoopbackFiltered(
                sampleRateHz = 48_000,
                writeFd = pipe[1],
                deathToken = Binder(),
                filterMode = ShizukuAudioUserService.FILTER_MODE_ALL_MEDIA,
                targetUids = null
            )
            assertEquals("OK", res)
            assertFalse("STREAM_MUSIC must be unmuted after connect", volAdapter.muted)
            assertFalse("MasterMute must not be engaged on fresh connect", events.contains("tryEnableMasterMute"))

            val muteIdx = events.indexOf("adjustMute")
            val regIdx = events.indexOf("registerPolicy:policy-1")
            val startIdx = events.indexOf("recordStart:r1")
            val firstReadIdx = events.indexOf("recordFirstRead:r1")
            val postSleepIdx = events.indexOf("sleep=300")
            val unmuteIdx = events.indexOf("adjustUnmute")

            assertTrue("Expected all lifecycle events, got $events", minOf(muteIdx, regIdx, startIdx, firstReadIdx, postSleepIdx, unmuteIdx) >= 0)
            assertTrue("registerPolicy must run inside mute window: $events", regIdx in (muteIdx + 1) until unmuteIdx)
            assertTrue("startRecording must run inside mute window BEFORE post-switch sleep & unmute: $events", startIdx in (regIdx + 1) until postSleepIdx)
            assertTrue("firstRead must complete inside mute window BEFORE post-switch sleep & unmute: $events", firstReadIdx in (startIdx + 1) until unmuteIdx)
            assertTrue("postSwitchWait must run AFTER firstRead and BEFORE unmute: $events", postSleepIdx in (firstReadIdx + 1) until unmuteIdx)

            // Verify pipe actually received framed PCM chunk written by captureThread
            DataInputStream(ParcelFileDescriptor.AutoCloseInputStream(pipe[0])).use { input ->
                val len = input.readInt()
                assertEquals(64, len)
                val data = ByteArray(len)
                input.readFully(data)
                assertEquals(0x2A.toByte(), data[0])
            }
        } finally {
            runCatching { svc.stopCapture() }
            runCatching { pipe[0].close() }
        }
    }

    @Test
    fun connectCleansUpAndUnmutesWhenStartRecordingThrowsOrFirstReadTimesOut() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val events = CopyOnWriteArrayList<String>()
        val volAdapter = EventVolumeAdapter(events, muted = false, volume = 2)
        val hardAdapter = EventHardMuteAdapter(events, masterMuted = false)
        val guard = StreamMusicMuteGuard(
            adapter = volAdapter,
            preSwitchWaitMs = 70L,
            postSwitchWaitMs = 300L,
            sleeper = { ms -> events += "sleep=$ms" },
            hardMuteAdapter = hardAdapter
        )
        val failingBackend = FakePolicyBackend(
            events = events,
            recordFactory = { idx ->
                FakeRecordHandle("fail-$idx", events, throwOnStart = IllegalStateException("AudioFlinger denied startRecording"))
            }
        )
        val svcFail = ShizukuAudioUserService(
            context = ctx,
            muteGuard = guard,
            policyBackend = failingBackend,
            firstReadWaitMs = 150L
        ) {}.apply { callerUidVerifier = { true } }

        val pipeFail = ParcelFileDescriptor.createPipe()
        try {
            val res = svcFail.startCaptureLoopbackFiltered(
                sampleRateHz = 48_000,
                writeFd = pipeFail[1],
                deathToken = Binder(),
                filterMode = ShizukuAudioUserService.FILTER_MODE_ALL_MEDIA,
                targetUids = null
            )
            assertTrue("Expected fallback error on startRecording failure, got $res", res.startsWith("SHIZUKU_FALLBACK:"))
            assertFalse("STREAM_MUSIC must be unmuted after startRecording failure", volAdapter.muted)
            assertTrue("Registered AudioPolicy must be unregistered when startRecording fails: $events", events.contains("unregisterPolicy:policy-1"))
            assertEquals("Saved volume must stay intact", 2, volAdapter.volume)
        } finally {
            runCatching { pipeFail[0].close() }
        }

        // Slow/stalled first read must time out boundedly at firstReadWaitMs without deadlocking
        events.clear()
        val stalledGate = CountDownLatch(1)
        val stalledBackend = FakePolicyBackend(
            events = events,
            recordFactory = { idx ->
                FakeRecordHandle("slow-$idx", events, firstReadGate = stalledGate)
            }
        )
        val svcSlow = ShizukuAudioUserService(
            context = ctx,
            muteGuard = guard,
            policyBackend = stalledBackend,
            firstReadWaitMs = 40L
        ) {}.apply { callerUidVerifier = { true } }
        val pipeSlow = ParcelFileDescriptor.createPipe()
        try {
            val res = svcSlow.startCaptureLoopbackFiltered(
                sampleRateHz = 48_000,
                writeFd = pipeSlow[1],
                deathToken = Binder(),
                filterMode = ShizukuAudioUserService.FILTER_MODE_ALL_MEDIA,
                targetUids = null
            )
            assertEquals("OK", res)
            assertFalse("STREAM_MUSIC must unmute even when first read took > firstReadWaitMs", volAdapter.muted)
            val startIdx = events.indexOf("recordStart:slow-1")
            val postSleepIdx = events.indexOf("sleep=300")
            val unmuteIdx = events.indexOf("adjustUnmute")
            assertTrue("startRecording must still precede postSwitchWait & unmute: $events", startIdx in 0 until postSleepIdx)
            assertTrue(postSleepIdx < unmuteIdx)
        } finally {
            stalledGate.countDown()
            runCatching { svcSlow.stopCapture() }
            runCatching { pipeSlow[0].close() }
        }
    }

    @Test
    fun disconnectEnablesMasterMuteAndUnregistersPolicyBeforeStoppingAudioRecordWithoutDeadlock() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val events = CopyOnWriteArrayList<String>()
        val volAdapter = EventVolumeAdapter(events, muted = false, volume = 2)
        val hardAdapter = EventHardMuteAdapter(events, masterMuted = false, allowMasterMute = true)
        val guard = StreamMusicMuteGuard(
            adapter = volAdapter,
            preSwitchWaitMs = 70L,
            postSwitchWaitMs = 300L,
            sleeper = { ms -> events += "sleep=$ms" },
            hardMuteAdapter = hardAdapter
        )
        val backend = FakePolicyBackend(
            events = events,
            recordFactory = { idx -> FakeRecordHandle("rec-$idx", events, blockReadUntilStopped = true) }
        )
        val svc = ShizukuAudioUserService(
            context = ctx,
            muteGuard = guard,
            policyBackend = backend,
            firstReadWaitMs = 150L
        ) {}.apply { callerUidVerifier = { true } }

        val pipe = ParcelFileDescriptor.createPipe()
        try {
            assertEquals(
                "OK",
                svc.startCaptureLoopbackFiltered(48_000, pipe[1], Binder(), ShizukuAudioUserService.FILTER_MODE_ALL_MEDIA, null)
            )
            events.clear()
            volAdapter.postSwitchVolumeDrift = 25

            svc.stopCapture()

            assertFalse("MasterMute must be restored after stopCapture", hardAdapter.masterMuted)
            assertFalse("STREAM_MUSIC must be unmuted after stopCapture", volAdapter.muted)
            assertEquals("Saved low volume 2/25 must be restored after drift", 2, volAdapter.volume)
            assertFalse("AudioFocus fallback must not be used when MasterMute works", events.contains("requestTransientAudioFocus"))

            val masterOnIdx = events.indexOf("tryEnableMasterMute")
            val muteIdx = events.indexOf("adjustMute")
            val preSleepIdx = events.indexOf("sleep=70")
            val unregIdx = events.indexOf("unregisterPolicy:policy-1")
            val stopIdx = events.indexOf("recordStop:rec-1")
            val releaseIdx = events.indexOf("recordRelease:rec-1")
            val postSleepIdx = events.indexOf("sleep=300")
            val unmuteIdx = events.indexOf("adjustUnmute")
            val setVolIdx = events.indexOf("setMusicVol=2")
            val masterOffIdx = events.indexOf("disableMasterMute")

            assertTrue("Missing expected disconnect events: $events", minOf(masterOnIdx, muteIdx, preSleepIdx, unregIdx, stopIdx, releaseIdx, postSleepIdx, unmuteIdx, setVolIdx, masterOffIdx) >= 0)
            assertTrue("MasterMute must engage BEFORE unregisterPolicy: $events", masterOnIdx < preSleepIdx && preSleepIdx < unregIdx)
            assertTrue("unregisterPolicy MUST execute BEFORE AudioRecord.stop(): $events", unregIdx < stopIdx)
            assertTrue("AudioRecord.stop() must execute before release() and postSwitchSleep: $events", stopIdx < releaseIdx && releaseIdx < postSleepIdx)
            assertTrue("Volume must be restored BEFORE disabling MasterMute: $events", unmuteIdx < setVolIdx && setVolIdx < masterOffIdx)
        } finally {
            runCatching { pipe[0].close() }
        }
    }

    @Test
    fun deathRecipientForceStopProtectsUnregisterWithMasterMuteAndRestoresBeforeExit() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val events = CopyOnWriteArrayList<String>()
        val volAdapter = EventVolumeAdapter(events, muted = false, volume = 2)
        val hardAdapter = EventHardMuteAdapter(events, masterMuted = false, allowMasterMute = true)
        val guard = StreamMusicMuteGuard(
            adapter = volAdapter,
            preSwitchWaitMs = 70L,
            postSwitchWaitMs = 300L,
            sleeper = { ms -> events += "sleep=$ms" },
            hardMuteAdapter = hardAdapter
        )
        val backend = FakePolicyBackend(
            events = events,
            recordFactory = { idx -> FakeRecordHandle("force-$idx", events, blockReadUntilStopped = true) }
        )
        var exitMasterMuteState: Boolean? = null
        var exitStreamMuteState: Boolean? = null
        var exitVolState: Int? = null
        val exitCount = AtomicInteger(0)
        val svc = ShizukuAudioUserService(
            context = ctx,
            muteGuard = guard,
            policyBackend = backend,
            firstReadWaitMs = 150L
        ) {
            exitCount.incrementAndGet()
            exitMasterMuteState = hardAdapter.masterMuted
            exitStreamMuteState = volAdapter.muted
            exitVolState = volAdapter.volume
        }.apply { callerUidVerifier = { true } }

        val pipe = ParcelFileDescriptor.createPipe()
        try {
            val clientToken = Binder()
            svc.registerClientToken(clientToken)
            assertEquals(
                "OK",
                svc.startCaptureLoopbackFiltered(48_000, pipe[1], clientToken, ShizukuAudioUserService.FILTER_MODE_ALL_MEDIA, null)
            )
            events.clear()
            volAdapter.postSwitchVolumeDrift = 25

            // Simulate am force-stop killing client app -> DeathRecipient inside ShizukuAudioUserService (uid=2000)
            svc.onClientProcessDiedForTest()

            assertEquals(1, exitCount.get())
            assertEquals(false, exitMasterMuteState)
            assertEquals(false, exitStreamMuteState)
            assertEquals(2, exitVolState)
            val masterOnIdx = events.indexOf("tryEnableMasterMute")
            val unregIdx = events.indexOf("unregisterPolicy:policy-1")
            val stopIdx = events.indexOf("recordStop:force-1")
            val masterOffIdx = events.indexOf("disableMasterMute")
            assertTrue("DeathRecipient teardown must enable MasterMute before unregister and unregister before stop: $events", masterOnIdx in 0 until unregIdx && unregIdx in (masterOnIdx + 1) until stopIdx && stopIdx < masterOffIdx)
        } finally {
            runCatching { pipe[0].close() }
        }
    }

    @Test
    fun disconnectFallsBackToTransientAudioFocusAndZeroVolumeWhenMasterMuteDenied() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val events = CopyOnWriteArrayList<String>()
        val volAdapter = EventVolumeAdapter(events, muted = false, volume = 2)
        val hardAdapter = EventHardMuteAdapter(
            events = events,
            masterMuted = false,
            allowMasterMute = false,
            throwOnMasterMute = true
        )
        val guard = StreamMusicMuteGuard(
            adapter = volAdapter,
            preSwitchWaitMs = 70L,
            postSwitchWaitMs = 300L,
            sleeper = { ms -> events += "sleep=$ms" },
            hardMuteAdapter = hardAdapter,
            focusPreSwitchWaitMs = 100L,
            focusPostSwitchWaitMs = 320L
        )
        val backend = FakePolicyBackend(
            events = events,
            recordFactory = { idx -> FakeRecordHandle("fb-$idx", events, blockReadUntilStopped = true) }
        )
        val svc = ShizukuAudioUserService(
            context = ctx,
            muteGuard = guard,
            policyBackend = backend,
            firstReadWaitMs = 150L
        ) {}.apply { callerUidVerifier = { true } }

        val pipe = ParcelFileDescriptor.createPipe()
        try {
            assertEquals(
                "OK",
                svc.startCaptureLoopbackFiltered(48_000, pipe[1], Binder(), ShizukuAudioUserService.FILTER_MODE_ALL_MEDIA, null)
            )
            events.clear()
            volAdapter.postSwitchVolumeDrift = 25

            svc.stopCapture()

            assertFalse("AudioFocus must be abandoned after disconnect", hardAdapter.focusHeld)
            assertFalse("STREAM_MUSIC must be unmuted after fallback disconnect", volAdapter.muted)
            assertEquals("Saved low volume 2/25 must be restored after temporary 0 index", 2, volAdapter.volume)

            val focusReqIdx = events.indexOf("requestTransientAudioFocus")
            val zeroVolIdx = events.indexOf("setMusicVol=0")
            val focusPreSleepIdx = events.indexOf("sleep=100")
            val unregIdx = events.indexOf("unregisterPolicy:policy-1")
            val stopIdx = events.indexOf("recordStop:fb-1")
            val focusPostSleepIdx = events.indexOf("sleep=320")
            val unmuteIdx = events.indexOf("adjustUnmute")
            val restoreVolIdx = events.indexOf("setMusicVol=2")
            val abandonIdx = events.indexOf("abandonTransientAudioFocus")

            assertTrue("Missing fallback events: $events", minOf(focusReqIdx, zeroVolIdx, focusPreSleepIdx, unregIdx, stopIdx, focusPostSleepIdx, unmuteIdx, restoreVolIdx, abandonIdx) >= 0)
            assertTrue("AudioFocus + 0-index + 100ms pre-wait must run BEFORE unregisterPolicy: $events", focusReqIdx < focusPreSleepIdx && zeroVolIdx < focusPreSleepIdx && focusPreSleepIdx < unregIdx)
            assertTrue("unregisterPolicy must precede recordStop: $events", unregIdx < stopIdx)
            assertTrue("320ms settle must run after stop and before unmute + restoreVol + abandonFocus: $events", stopIdx < focusPostSleepIdx && focusPostSleepIdx < unmuteIdx && unmuteIdx < restoreVolIdx && restoreVolIdx < abandonIdx)
        } finally {
            runCatching { pipe[0].close() }
        }
    }

    @Test
    fun preservesPreExistingMasterMuteAndAlwaysRestoresOnExceptionOrStrandedDestroy() {
        val events = mutableListOf<String>()
        val volAdapter = EventVolumeAdapter(events, muted = true, volume = 5)
        val hardAdapter = EventHardMuteAdapter(events, masterMuted = true, allowMasterMute = true)
        val guard = StreamMusicMuteGuard(
            adapter = volAdapter,
            preSwitchWaitMs = 70L,
            postSwitchWaitMs = 300L,
            sleeper = { ms -> events += "sleep=$ms" },
            hardMuteAdapter = hardAdapter
        )

        // Pre-existing user MasterMute=true & STREAM_MUSIC muted=true must NOT be force-unmuted
        guard.runWithMuteWindow(reason = "unregister_audio_policy", useHardMute = true) {
            events += "UNREGISTER"
        }
        assertTrue(hardAdapter.masterMuted)
        assertTrue(volAdapter.muted)
        assertFalse(events.contains("tryEnableMasterMute"))
        assertFalse(events.contains("disableMasterMute"))

        // Pre-existing STREAM_MUSIC mute=true + MasterMute=false -> MasterMute MUST still wait pre+post and restore
        events.clear()
        hardAdapter.masterMuted = false
        guard.runWithMuteWindow(reason = "unregister_audio_policy", useHardMute = true) {
            assertTrue(hardAdapter.masterMuted)
            events += "UNREGISTER"
        }
        assertFalse(hardAdapter.masterMuted)
        assertTrue("Existing user STREAM_MUSIC mute must stay preserved", volAdapter.muted)
        assertEquals(
            listOf(
                "isMusicMuted=true",
                "getMusicVol=5",
                "isMasterMuted=false",
                "tryEnableMasterMute",
                "sleep=70",
                "UNREGISTER",
                "sleep=300",
                "disableMasterMute"
            ),
            events
        )

        // Exception mid-unregister with AudioFocus fallback MUST still abandon focus and restore savedVol
        events.clear()
        volAdapter.muted = false
        volAdapter.volume = 3
        hardAdapter.allowMasterMute = false
        var caught = false
        try {
            guard.runWithMuteWindow(reason = "unregister_audio_policy", useHardMute = true) {
                assertTrue(hardAdapter.focusHeld)
                assertEquals(0, volAdapter.volume)
                throw IllegalStateException("unregister exploded")
            }
        } catch (_: IllegalStateException) {
            caught = true
        }
        assertTrue(caught)
        assertFalse(hardAdapter.focusHeld)
        assertFalse(volAdapter.muted)
        assertEquals(3, volAdapter.volume)

        // Stranded state simulated directly -> restoreIfStranded must clear MasterMute, AudioFocus, and STREAM_MUSIC mute
        events.clear()
        hardAdapter.allowMasterMute = true
        hardAdapter.masterMuted = true
        hardAdapter.focusHeld = true
        volAdapter.muted = true
        volAdapter.volume = 0
        val depthF = StreamMusicMuteGuard::class.java.getDeclaredField("depth").apply { isAccessible = true }
        val snapF = StreamMusicMuteGuard::class.java.getDeclaredField("activeSnapshot").apply { isAccessible = true }
        val muteAppF = StreamMusicMuteGuard::class.java.getDeclaredField("muteAppliedByGuard").apply { isAccessible = true }
        val masterAppF = StreamMusicMuteGuard::class.java.getDeclaredField("masterMuteAppliedByGuard").apply { isAccessible = true }
        val focusAppF = StreamMusicMuteGuard::class.java.getDeclaredField("audioFocusAppliedByGuard").apply { isAccessible = true }
        depthF.setInt(guard, 1)
        snapF.set(guard, StreamMusicMuteGuard.MuteSnapshot(wasMuted = false, savedVolumeIndex = 3, wasMasterMuted = false, tempZeroVolumeApplied = true))
        muteAppF.setBoolean(guard, true)
        masterAppF.setBoolean(guard, true)
        focusAppF.setBoolean(guard, true)

        guard.restoreIfStranded("destroy")
        assertFalse(hardAdapter.masterMuted)
        assertFalse(hardAdapter.focusHeld)
        assertFalse(volAdapter.muted)
        assertEquals(3, volAdapter.volume)
    }

    @Test
    fun reapplyFilterWhilePolicyActiveEngagesHardMuteBeforeTearingDownPriorPolicy() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val events = CopyOnWriteArrayList<String>()
        val volAdapter = EventVolumeAdapter(events, muted = false, volume = 2)
        val hardAdapter = EventHardMuteAdapter(events, masterMuted = false, allowMasterMute = true)
        val guard = StreamMusicMuteGuard(
            adapter = volAdapter,
            preSwitchWaitMs = 70L,
            postSwitchWaitMs = 300L,
            sleeper = { ms -> events += "sleep=$ms" },
            hardMuteAdapter = hardAdapter
        )
        val backend = FakePolicyBackend(
            events = events,
            recordFactory = { idx -> FakeRecordHandle("re-$idx", events, blockReadUntilStopped = true) }
        )
        val svc = ShizukuAudioUserService(
            context = ctx,
            muteGuard = guard,
            policyBackend = backend,
            firstReadWaitMs = 150L
        ) {}.apply { callerUidVerifier = { true } }

        val pipe1 = ParcelFileDescriptor.createPipe()
        val pipe2 = ParcelFileDescriptor.createPipe()
        try {
            assertEquals("OK", svc.startCaptureLoopbackFiltered(48_000, pipe1[1], Binder(), ShizukuAudioUserService.FILTER_MODE_ALL_MEDIA, null))
            events.clear()

            // Re-applying filter while policy-1 is active MUST engage MasterMute and unregister policy-1 before stopping re-1
            assertEquals(
                "OK",
                svc.startCaptureLoopbackFiltered(48_000, pipe2[1], Binder(), ShizukuAudioUserService.FILTER_MODE_INCLUDE, intArrayOf(10312))
            )
            assertFalse(hardAdapter.masterMuted)
            assertFalse(volAdapter.muted)

            val masterOnIdx = events.indexOf("tryEnableMasterMute")
            val unreg1Idx = events.indexOf("unregisterPolicy:policy-1")
            val stop1Idx = events.indexOf("recordStop:re-1")
            val reg2Idx = events.indexOf("registerPolicy:policy-2")
            val start2Idx = events.indexOf("recordStart:re-2")
            val masterOffIdx = events.indexOf("disableMasterMute")

            assertTrue("Reapply must hard-mute and unregister policy-1 before stopping re-1 and starting policy-2: $events",
                masterOnIdx in 0 until unreg1Idx &&
                    unreg1Idx < stop1Idx &&
                    stop1Idx < reg2Idx &&
                    reg2Idx < start2Idx &&
                    start2Idx < masterOffIdx
            )
        } finally {
            runCatching { svc.stopCapture() }
            runCatching { pipe1[0].close() }
            runCatching { pipe2[0].close() }
        }
    }

    @Test
    fun unregisterPolicyExceptionStillStopsReleasesRecordAndRestoresMasterMute() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val events = CopyOnWriteArrayList<String>()
        val volAdapter = EventVolumeAdapter(events, muted = false, volume = 2, postSwitchVolumeDrift = 20)
        val hardAdapter = EventHardMuteAdapter(events, masterMuted = false, allowMasterMute = true)
        val guard = StreamMusicMuteGuard(
            adapter = volAdapter,
            preSwitchWaitMs = 70L,
            postSwitchWaitMs = 300L,
            sleeper = { ms -> events += "sleep=$ms" },
            hardMuteAdapter = hardAdapter
        )
        val backend = FakePolicyBackend(
            events = events,
            recordFactory = { idx -> FakeRecordHandle("err-$idx", events, blockReadUntilStopped = true) },
            throwOnUnregister = true
        )
        val svc = ShizukuAudioUserService(
            context = ctx,
            muteGuard = guard,
            policyBackend = backend,
            firstReadWaitMs = 150L
        ) {}.apply { callerUidVerifier = { true } }

        val pipe = ParcelFileDescriptor.createPipe()
        try {
            assertEquals(
                "OK",
                svc.startCaptureLoopbackFiltered(48_000, pipe[1], Binder(), ShizukuAudioUserService.FILTER_MODE_ALL_MEDIA, null)
            )
            events.clear()
            volAdapter.postSwitchVolumeDrift = 20

            var threw = false
            try {
                svc.stopCapture()
            } catch (_: IllegalStateException) {
                threw = true
            }

            assertTrue(threw)
            assertFalse("MasterMute must be disabled even when unregisterPolicy throws", hardAdapter.masterMuted)
            assertFalse("STREAM_MUSIC must be unmuted even when unregisterPolicy throws", volAdapter.muted)
            assertEquals(2, volAdapter.volume)
            assertTrue("recordStop must still execute when unregisterPolicy throws: $events", events.contains("recordStop:err-1"))
            assertTrue("recordRelease must still execute when unregisterPolicy throws: $events", events.contains("recordRelease:err-1"))
            assertTrue("disableMasterMute must still execute: $events", events.contains("disableMasterMute"))
        } finally {
            runCatching { pipe[0].close() }
        }
    }

    @Test
    fun staleCaptureThreadExitingPastJoinTimeoutDoesNotStopOrCorruptNewSession() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val events = CopyOnWriteArrayList<String>()
        val volAdapter = EventVolumeAdapter(events, muted = false, volume = 2)
        val hardAdapter = EventHardMuteAdapter(events, masterMuted = false, allowMasterMute = true)
        val guard = StreamMusicMuteGuard(
            adapter = volAdapter,
            preSwitchWaitMs = 0L,
            postSwitchWaitMs = 0L,
            sleeper = { ms -> events += "sleep=$ms" },
            hardMuteAdapter = hardAdapter
        )
        val slowExitGate = CountDownLatch(1)
        lateinit var record1: FakeRecordHandle
        lateinit var record2: FakeRecordHandle
        val backend = FakePolicyBackend(
            events = events,
            recordFactory = { idx ->
                if (idx == 1) {
                    FakeRecordHandle("stale-$idx", events, secondReadGate = slowExitGate).also { record1 = it }
                } else {
                    FakeRecordHandle("fresh-$idx", events, blockReadUntilStopped = true).also { record2 = it }
                }
            }
        )
        val svc = ShizukuAudioUserService(
            context = ctx,
            muteGuard = guard,
            policyBackend = backend,
            firstReadWaitMs = 150L
        ) {}.apply { callerUidVerifier = { true } }

        val pipe1 = ParcelFileDescriptor.createPipe()
        val pipe2 = ParcelFileDescriptor.createPipe()
        try {
            assertEquals(
                "OK",
                svc.startCaptureLoopbackFiltered(48_000, pipe1[1], Binder(), ShizukuAudioUserService.FILTER_MODE_ALL_MEDIA, null)
            )
            assertTrue(record1.secondReadEntered.await(1, TimeUnit.SECONDS))

            // Reapply filter while stale-1 is blocked past join(400) -> session 2 becomes active
            assertEquals(
                "OK",
                svc.startCaptureLoopbackFiltered(48_000, pipe2[1], Binder(), ShizukuAudioUserService.FILTER_MODE_INCLUDE, intArrayOf(10312))
            )
            assertTrue(record2.firstReadEntered.await(1, TimeUnit.SECONDS))

            // Unblock stale thread 1 AFTER session 2 is already active: it must exit without touching policy-2 or fresh-2!
            events.clear()
            slowExitGate.countDown()
            Thread.sleep(150L)

            assertFalse("Stale captureThread MUST NOT unregister active policy-2: $events", events.contains("unregisterPolicy:policy-2"))
            assertFalse("Stale captureThread MUST NOT stop active fresh-2: $events", events.contains("recordStop:fresh-2"))
            assertEquals("Stale record-1 must not resume reading after session 2 flipped capturing", 2, record1.totalReadCalls.get())
        } finally {
            slowExitGate.countDown()
            runCatching { svc.stopCapture() }
            runCatching { pipe1[0].close() }
            runCatching { pipe2[0].close() }
        }
    }

    @Test
    fun concurrentDestroyWaitsForInFlightCaptureThreadPostSwitchSettleBeforeRestoring() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val events = CopyOnWriteArrayList<String>()
        val volAdapter = EventVolumeAdapter(events, muted = false, volume = 2)
        val hardAdapter = EventHardMuteAdapter(events, masterMuted = false, allowMasterMute = true)
        val inPostWait = CountDownLatch(1)
        val releasePostWait = CountDownLatch(1)
        val armPostWaitLatch = AtomicBoolean(false)
        val guard = StreamMusicMuteGuard(
            adapter = volAdapter,
            preSwitchWaitMs = 10L,
            postSwitchWaitMs = 300L,
            sleeper = { ms ->
                events += "sleep=$ms"
                if (ms == 300L && armPostWaitLatch.get()) {
                    inPostWait.countDown()
                    releasePostWait.await(2, TimeUnit.SECONDS)
                }
            },
            hardMuteAdapter = hardAdapter
        )
        val secondReadGate = CountDownLatch(1)
        lateinit var rec: FakeRecordHandle
        val backend = FakePolicyBackend(
            events = events,
            recordFactory = { idx ->
                FakeRecordHandle("wait-$idx", events, secondReadGate = secondReadGate).also { rec = it }
            }
        )
        val exitedLatch = CountDownLatch(1)
        var masterMuteAtExit: Boolean? = null
        var streamMuteAtExit: Boolean? = null
        val svc = ShizukuAudioUserService(
            context = ctx,
            muteGuard = guard,
            policyBackend = backend,
            firstReadWaitMs = 150L
        ) {
            masterMuteAtExit = hardAdapter.masterMuted
            streamMuteAtExit = volAdapter.muted
            exitedLatch.countDown()
        }.apply { callerUidVerifier = { true } }

        val pipe = ParcelFileDescriptor.createPipe()
        try {
            assertEquals(
                "OK",
                svc.startCaptureLoopbackFiltered(48_000, pipe[1], Binder(), ShizukuAudioUserService.FILTER_MODE_ALL_MEDIA, null)
            )
            assertTrue(rec.secondReadEntered.await(1, TimeUnit.SECONDS))

            // Trigger captureThread EOF/stopCaptureInternal and pause it mid-300ms post-switch settle
            armPostWaitLatch.set(true)
            secondReadGate.countDown()
            assertTrue("captureThread must enter postSwitchWaitMs settle", inPostWait.await(1, TimeUnit.SECONDS))

            // Concurrently invoke destroy() (DeathRecipient / unbind) while captureThread is still settling
            val destroyThread = Thread { svc.destroy() }.apply { start() }
            Thread.sleep(100L)

            assertTrue("destroy() MUST wait for active postSwitchWaitMs settle before exiting", exitedLatch.count > 0)
            assertTrue("MasterMute MUST stay enabled until postSwitchWaitMs settle finishes", hardAdapter.masterMuted)
            assertTrue("STREAM_MUSIC MUST stay muted until postSwitchWaitMs settle finishes", volAdapter.muted)

            releasePostWait.countDown()
            assertTrue(exitedLatch.await(2, TimeUnit.SECONDS))
            destroyThread.join(1_000L)
            assertEquals(false, masterMuteAtExit)
            assertEquals(false, streamMuteAtExit)
            assertEquals(2, volAdapter.volume)
        } finally {
            releasePostWait.countDown()
            secondReadGate.countDown()
            runCatching { pipe[0].close() }
        }
    }

    @Test
    fun connectReturnsFallbackAndCleansUpInSingleMuteWindowWhenFirstReadFailsImmediately() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val events = CopyOnWriteArrayList<String>()
        val volAdapter = EventVolumeAdapter(events, muted = false, volume = 2)
        val hardAdapter = EventHardMuteAdapter(events, masterMuted = false, allowMasterMute = true)
        val guard = StreamMusicMuteGuard(
            adapter = volAdapter,
            preSwitchWaitMs = 70L,
            postSwitchWaitMs = 300L,
            sleeper = { ms -> events += "sleep=$ms" },
            hardMuteAdapter = hardAdapter
        )
        val backend = FakePolicyBackend(
            events = events,
            recordFactory = { idx ->
                FakeRecordHandle("badread-$idx", events, firstReadResult = -3)
            }
        )
        val svc = ShizukuAudioUserService(
            context = ctx,
            muteGuard = guard,
            policyBackend = backend,
            firstReadWaitMs = 150L
        ) {}.apply { callerUidVerifier = { true } }

        val pipe = ParcelFileDescriptor.createPipe()
        try {
            val res = svc.startCaptureLoopbackFiltered(
                sampleRateHz = 48_000,
                writeFd = pipe[1],
                deathToken = Binder(),
                filterMode = ShizukuAudioUserService.FILTER_MODE_ALL_MEDIA,
                targetUids = null
            )
            Thread.sleep(50L)
            assertTrue("Expected SHIZUKU_FALLBACK when first read returns < 0 immediately, got $res", res.startsWith("SHIZUKU_FALLBACK:"))
            assertFalse("STREAM_MUSIC must be unmuted", volAdapter.muted)
            assertFalse("MasterMute must not stay enabled", hardAdapter.masterMuted)
            assertTrue("AudioPolicy must be unregistered: $events", events.contains("unregisterPolicy:policy-1"))
            assertEquals("Must not trigger a second mute-unmute cycle: $events", 1, events.count { it == "adjustMute" })
            assertEquals("Must not trigger a second mute-unmute cycle: $events", 1, events.count { it == "adjustUnmute" })
        } finally {
            runCatching { pipe[0].close() }
        }
    }

    @Test
    fun reapplyFilterCaptureThreadExitingDuringPreWaitDoesNotTimeoutJoinOrSpuriouslyMuteNewSession() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val events = CopyOnWriteArrayList<String>()
        val volAdapter = EventVolumeAdapter(events, muted = false, volume = 2)
        val hardAdapter = EventHardMuteAdapter(events, masterMuted = false, allowMasterMute = true)
        val secondReadGate = CountDownLatch(1)
        val triggerOldThreadExitOnPreWait = AtomicBoolean(false)
        val guard = StreamMusicMuteGuard(
            adapter = volAdapter,
            preSwitchWaitMs = 70L,
            postSwitchWaitMs = 10L,
            sleeper = { ms ->
                events += "sleep=$ms"
                if (ms == 70L && triggerOldThreadExitOnPreWait.compareAndSet(true, false)) {
                    // Simulate old captureThread hitting pipe/read EOF during reapplyFilter's 70ms preWait
                    secondReadGate.countDown()
                    Thread.sleep(25L)
                }
            },
            hardMuteAdapter = hardAdapter
        )
        lateinit var rec1: FakeRecordHandle
        val backend = FakePolicyBackend(
            events = events,
            recordFactory = { idx ->
                if (idx == 1) {
                    FakeRecordHandle("prewait-$idx", events, secondReadGate = secondReadGate).also { rec1 = it }
                } else {
                    FakeRecordHandle("next-$idx", events, blockReadUntilStopped = true)
                }
            }
        )
        val svc = ShizukuAudioUserService(
            context = ctx,
            muteGuard = guard,
            policyBackend = backend,
            firstReadWaitMs = 150L
        ) {}.apply { callerUidVerifier = { true } }

        val pipe1 = ParcelFileDescriptor.createPipe()
        val pipe2 = ParcelFileDescriptor.createPipe()
        try {
            assertEquals(
                "OK",
                svc.startCaptureLoopbackFiltered(48_000, pipe1[1], Binder(), ShizukuAudioUserService.FILTER_MODE_ALL_MEDIA, null)
            )
            assertTrue(rec1.secondReadEntered.await(1, TimeUnit.SECONDS))

            events.clear()
            triggerOldThreadExitOnPreWait.set(true)
            val t0 = System.nanoTime()
            assertEquals(
                "OK",
                svc.startCaptureLoopbackFiltered(48_000, pipe2[1], Binder(), ShizukuAudioUserService.FILTER_MODE_INCLUDE, intArrayOf(10312))
            )
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0)
            Thread.sleep(60L)

            assertTrue("reapplyFilter must not stall on join(400) waiting for transitionLock (took ${elapsedMs}ms)", elapsedMs < 350L)
            assertEquals("Must mute only once for reapplyFilter without spurious follow-up mute: $events", 1, events.count { it == "adjustMute" })
            assertEquals("Must enable MasterMute only once without spurious follow-up mute: $events", 1, events.count { it == "tryEnableMasterMute" })
            assertFalse("policy-2 must remain registered: $events", events.contains("unregisterPolicy:policy-2"))
        } finally {
            secondReadGate.countDown()
            runCatching { svc.stopCapture() }
            runCatching { pipe1[0].close() }
            runCatching { pipe2[0].close() }
        }
    }
}
