package com.ilya.tvstream.receiver.service

data class ReceiverPowerState(
    val isAmbientClock: Boolean,
    val keepScreenOn: Boolean
)

/**
 * Screen sleep and ambient clock policy:
 * - While actively playing (when auto-ambient is allowed): after 2 min of no D-pad input (or manual toggle),
 *   switches UI to #000000 Ambient Clock while holding WakeLock.
 * - Active video playback can disable auto-ambient takeover while still allowing manual Ambient Clock.
 * - While paused or disconnected >= 5 min: releases the screen WakeLock so TV screensaver and HDMI-CEC sleep engage.
 */
object ReceiverPowerPolicy {
    const val AMBIENT_IDLE_TIMEOUT_MS: Long = 120_000L
    const val PAUSED_SLEEP_RELEASE_MS: Long = 300_000L

    fun evaluate(
        isConnected: Boolean,
        isActivelyPlaying: Boolean,
        elapsedSinceInputMs: Long,
        elapsedSincePausedOrDisconnectedMs: Long,
        manualAmbientRequested: Boolean,
        allowAutoAmbient: Boolean = true,
        autoAmbientEnabled: Boolean = true
    ): ReceiverPowerState {
        val canAutoAmbient = allowAutoAmbient && autoAmbientEnabled
        if (isConnected && isActivelyPlaying) {
            val ambient = manualAmbientRequested || (canAutoAmbient && elapsedSinceInputMs >= AMBIENT_IDLE_TIMEOUT_MS)
            return ReceiverPowerState(isAmbientClock = ambient, keepScreenOn = true)
        }
        if (elapsedSincePausedOrDisconnectedMs >= PAUSED_SLEEP_RELEASE_MS) {
            return ReceiverPowerState(isAmbientClock = false, keepScreenOn = false)
        }
        val ambient = manualAmbientRequested || (canAutoAmbient && isConnected && elapsedSinceInputMs >= AMBIENT_IDLE_TIMEOUT_MS)
        return ReceiverPowerState(isAmbientClock = ambient, keepScreenOn = true)
    }
}
