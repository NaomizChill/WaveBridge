package com.ilya.tvstream.shared.session

import com.ilya.tvstream.shared.protocol.AudioCodecMode
import com.ilya.tvstream.shared.protocol.EqPreset
import com.ilya.tvstream.shared.protocol.LatencyProfile
import com.ilya.tvstream.shared.protocol.ProfileOrigin
import com.ilya.tvstream.shared.protocol.ProfileUpdatePayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceArbitrationTest {

    @Test
    fun singleDeviceActivatesAutomatically() {
        val sm = DeviceArbitrationStateMachine()
        val res = sm.onConnect(deviceId = "phone-1", deviceName = "Phone A", isHandover = false, nowMs = 1_000L)
        assertEquals(ArbitrationOutcome.AcceptedActive, res)
        assertEquals("phone-1", sm.activeDeviceId())
    }

    @Test
    fun sameDeviceHandoverSwapsTransportWithoutConflict() {
        val sm = DeviceArbitrationStateMachine()
        sm.onConnect("phone-1", "Phone A", isHandover = false, nowMs = 1_000L)
        val swap = sm.onConnect("phone-1", "Phone A", isHandover = true, nowMs = 2_000L)
        assertEquals(ArbitrationOutcome.HandoverSwapped, swap)
        assertEquals("phone-1", sm.activeDeviceId())
    }

    @Test
    fun distinctDeviceWhileFirstPlayingEntersStandbyAndFollowsPromptDecision() {
        val sm = DeviceArbitrationStateMachine()
        sm.onConnect("phone-1", "Phone A", isHandover = false, nowMs = 1_000L)
        sm.onAudioActivity("phone-1", isAudible = true, nowMs = 5_000L)

        val second = sm.onConnect("tablet-2", "Tablet B", isHandover = false, nowMs = 6_000L)
        assertTrue(second is ArbitrationOutcome.StandbyPendingPrompt)
        assertEquals("phone-1", sm.activeDeviceId())

        // Reject switches nothing and targets challenger
        val rejectedId = sm.onPromptDecision(accept = false)
        assertEquals("tablet-2", rejectedId)
        assertEquals("phone-1", sm.activeDeviceId())

        // Another attempt -> accept -> preempts phone-1
        sm.onConnect("tablet-2", "Tablet B", isHandover = false, nowMs = 7_000L)
        val preemptedId = sm.onPromptDecision(accept = true)
        assertEquals("phone-1", preemptedId)
        assertEquals("tablet-2", sm.activeDeviceId())
    }

    @Test
    fun secondDeviceAutoPreemptsIfCurrentPausedOver15Seconds() {
        val sm = DeviceArbitrationStateMachine()
        sm.onConnect("phone-1", "Phone A", isHandover = false, nowMs = 1_000L)
        sm.onAudioActivity("phone-1", isAudible = true, nowMs = 2_000L)
        sm.onAudioActivity("phone-1", isAudible = false, nowMs = 3_000L)

        val res = sm.onConnect("phone-2", "Backup Phone", isHandover = false, nowMs = 20_000L) // +17s silent > 15s
        assertEquals(ArbitrationOutcome.AutoPreempted("phone-1"), res)
        assertEquals("phone-2", sm.activeDeviceId())
    }

    @Test
    fun promptTimeoutDismissesPendingChallengerWithoutDisruptingActive() {
        val sm = DeviceArbitrationStateMachine()
        sm.onConnect("phone-1", "Phone A", isHandover = false, nowMs = 1_000L)
        sm.onAudioActivity("phone-1", isAudible = true, nowMs = 2_000L)
        sm.onConnect("phone-2", "Guest Phone", isHandover = false, nowMs = 3_000L)

        val timedOutId = sm.onPromptTimeout()
        assertEquals("phone-2", timedOutId)
        assertEquals("phone-1", sm.activeDeviceId())
        assertNull(sm.onPromptTimeout())
    }
}

class ProfileSyncTrackerTest {

    @Test
    fun ignoresStaleRevisionsAndBumpsMonotonically() {
        val tracker = ProfileSyncTracker()
        val r1 = tracker.nextOutgoingRevision()
        val r2 = tracker.nextOutgoingRevision()
        assertTrue(r2 > r1)

        val incomingNewer = ProfileUpdatePayload(
            revision = r2 + 5,
            origin = ProfileOrigin.RECEIVER,
            latencyProfile = LatencyProfile.VIDEO,
            codec = AudioCodecMode.PCM_10MS,
            bitrateKbps = 256,
            eqPreset = EqPreset.WARM_BASS,
            nightModeDrcEnabled = true,
            loudnessEnabled = true
        )
        assertTrue(tracker.acceptIncoming(incomingNewer))
        assertFalse("Duplicate revision must be ignored", tracker.acceptIncoming(incomingNewer))
        assertFalse("Older revision must be ignored", tracker.acceptIncoming(incomingNewer.copy(revision = r2)))
    }

    @Test
    fun separateSendersAndReceiversUseMonotonicWallClockRevisionsWithoutLockout() {
        val phoneTracker = ProfileSyncTracker(clockProviderMs = { 10_000L })
        val tvTracker = ProfileSyncTracker(clockProviderMs = { 10_500L })

        val phoneRev = phoneTracker.nextOutgoingRevision()
        assertTrue(tvTracker.acceptIncoming(
            ProfileUpdatePayload(phoneRev, ProfileOrigin.SENDER, LatencyProfile.MUSIC, AudioCodecMode.OPUS_20MS, 192, EqPreset.ORIGINAL, false, false)
        ))
        // Even if phone and TV bumped independently, TV's next change wins monotonically > phoneRev
        val tvRev = tvTracker.nextOutgoingRevision()
        assertTrue("TV revision ($tvRev) must exceed phone revision ($phoneRev)", tvRev > phoneRev)
        assertTrue(phoneTracker.acceptIncoming(
            ProfileUpdatePayload(tvRev, ProfileOrigin.RECEIVER, LatencyProfile.VIDEO, AudioCodecMode.PCM_10MS, 256, EqPreset.WARM_BASS, true, false)
        ))
        // Stuck wall clock still forces monotonic bump on subsequent outgoing updates
        val stalePhone = ProfileSyncTracker(clockProviderMs = { 500L })
        assertTrue(stalePhone.acceptIncoming(
            ProfileUpdatePayload(10_000L, ProfileOrigin.RECEIVER, LatencyProfile.MUSIC, AudioCodecMode.OPUS_20MS, 192, EqPreset.ORIGINAL, false, false)
        ))
        assertEquals(10_001L, stalePhone.nextOutgoingRevision())
    }
}

class ArbitrationEdgeCasesTest {

    @Test
    fun reconnectWithSameIdPromptsOnlyWithinThresholdAndHandlesDisconnects() {
        val sm = DeviceArbitrationStateMachine()
        assertNull(sm.onPromptDecision(true))

        sm.onConnect("p1", "Phone 1", isHandover = false, nowMs = 1_000L)
        sm.onAudioActivity("other", isAudible = false, nowMs = 2_000L) // ignored non-active
        sm.onAudioActivity("p1", isAudible = false, nowMs = 5_000L)
        sm.onAudioActivity("p1", isAudible = false, nowMs = 6_000L) // repeated silent does not reset idle timestamp

        // Distinct phone within 15s (6000 - 5000 <= 15s) -> still prompts!
        val prompt = sm.onConnect("p2", "Phone 2", isHandover = false, nowMs = 10_000L)
        assertTrue(prompt is ArbitrationOutcome.StandbyPendingPrompt)

        // Pending challenger disconnects
        sm.onDisconnect("unknown")
        sm.onDisconnect("p2")
        assertNull(sm.onPromptDecision(true))

        // Same device non-handover reconnect recovers active state
        val re = sm.onConnect("p1", "Phone 1", isHandover = false, nowMs = 30_000L)
        assertEquals(ArbitrationOutcome.AcceptedActive, re)

        // Active disconnects -> clears activeDeviceId
        sm.onDisconnect("p1")
        assertNull(sm.activeDeviceId())
    }
}
