package com.ilya.tvstream.receiver

import com.ilya.tvstream.receiver.service.ReceiverPowerPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceiverPowerPolicyTest {

    @Test
    fun entersOledAmbientAfter2MinIdleWhilePlayingAndKeepsScreenOn() {
        val before2Min = ReceiverPowerPolicy.evaluate(
            isConnected = true,
            isActivelyPlaying = true,
            elapsedSinceInputMs = 119_000L,
            elapsedSincePausedOrDisconnectedMs = 0L,
            manualAmbientRequested = false
        )
        assertFalse(before2Min.isAmbientClock)
        assertTrue(before2Min.keepScreenOn)

        val after2Min = ReceiverPowerPolicy.evaluate(
            isConnected = true,
            isActivelyPlaying = true,
            elapsedSinceInputMs = 120_000L,
            elapsedSincePausedOrDisconnectedMs = 0L,
            manualAmbientRequested = false
        )
        assertTrue(after2Min.isAmbientClock)
        assertTrue(after2Min.keepScreenOn)
    }

    @Test
    fun releasesWakeLockAfter5MinPausedOrDisconnectedSoAerialViewsEngages() {
        val pausedShortly = ReceiverPowerPolicy.evaluate(
            isConnected = true,
            isActivelyPlaying = false,
            elapsedSinceInputMs = 150_000L,
            elapsedSincePausedOrDisconnectedMs = 299_000L,
            manualAmbientRequested = true
        )
        assertTrue(pausedShortly.keepScreenOn)
        assertTrue(pausedShortly.isAmbientClock)

        val pausedOver5Min = ReceiverPowerPolicy.evaluate(
            isConnected = true,
            isActivelyPlaying = false,
            elapsedSinceInputMs = 310_000L,
            elapsedSincePausedOrDisconnectedMs = 300_000L,
            manualAmbientRequested = true
        )
        assertFalse(pausedOver5Min.keepScreenOn)
        assertFalse(pausedOver5Min.isAmbientClock)

        val idleDisconnectedOver5Min = ReceiverPowerPolicy.evaluate(
            isConnected = false,
            isActivelyPlaying = false,
            elapsedSinceInputMs = 300_000L,
            elapsedSincePausedOrDisconnectedMs = 300_000L,
            manualAmbientRequested = false
        )
        assertFalse(idleDisconnectedOver5Min.keepScreenOn)
    }

    @Test
    fun honorsManualAmbientImmediatelyAndResetsIdleDisconnectBefore5Min() {
        val manualPlayingNow = ReceiverPowerPolicy.evaluate(
            isConnected = true,
            isActivelyPlaying = true,
            elapsedSinceInputMs = 0L,
            elapsedSincePausedOrDisconnectedMs = 0L,
            manualAmbientRequested = true
        )
        assertTrue(manualPlayingNow.isAmbientClock)
        assertTrue(manualPlayingNow.keepScreenOn)

        val idleShortDisconnect = ReceiverPowerPolicy.evaluate(
            isConnected = false,
            isActivelyPlaying = false,
            elapsedSinceInputMs = 200_000L,
            elapsedSincePausedOrDisconnectedMs = 60_000L,
            manualAmbientRequested = false
        )
        assertFalse(idleShortDisconnect.isAmbientClock)
        assertTrue(idleShortDisconnect.keepScreenOn)
    }

    @Test
    fun avoidsAutoAmbientWhenAllowAutoAmbientIsFalseUnlessManuallyRequested() {
        val videoAutoBlocked = ReceiverPowerPolicy.evaluate(
            isConnected = true,
            isActivelyPlaying = true,
            elapsedSinceInputMs = 180_000L,
            elapsedSincePausedOrDisconnectedMs = 0L,
            manualAmbientRequested = false,
            allowAutoAmbient = false
        )
        assertFalse(videoAutoBlocked.isAmbientClock)
        assertTrue(videoAutoBlocked.keepScreenOn)

        val videoManualAllowed = ReceiverPowerPolicy.evaluate(
            isConnected = true,
            isActivelyPlaying = true,
            elapsedSinceInputMs = 0L,
            elapsedSincePausedOrDisconnectedMs = 0L,
            manualAmbientRequested = true,
            allowAutoAmbient = false
        )
        assertTrue(videoManualAllowed.isAmbientClock)
        assertTrue(videoManualAllowed.keepScreenOn)

        val videoPausedOver5Min = ReceiverPowerPolicy.evaluate(
            isConnected = true,
            isActivelyPlaying = false,
            elapsedSinceInputMs = 310_000L,
            elapsedSincePausedOrDisconnectedMs = 300_000L,
            manualAmbientRequested = false,
            allowAutoAmbient = false
        )
        assertFalse(videoPausedOver5Min.isAmbientClock)
        assertFalse(videoPausedOver5Min.keepScreenOn)
    }
}
