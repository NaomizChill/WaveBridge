package com.ilya.tvstream.shared.session

sealed interface ArbitrationOutcome {
    data object AcceptedActive : ArbitrationOutcome
    data object HandoverSwapped : ArbitrationOutcome
    data class StandbyPendingPrompt(val pendingDeviceName: String, val timeoutMs: Long = 10_000L) : ArbitrationOutcome
    data class AutoPreempted(val previousDeviceId: String) : ArbitrationOutcome
}

/**
 * Multi-device session arbiter:
 * - Single device activates automatically
 * - Same deviceId with isHandover=true swaps the transport link
 * - Distinct device while active auto-preempts if the active stream has been idle/silent >15s; otherwise prompts TV UI
 */
class DeviceArbitrationStateMachine(
    private val autoPreemptIdleThresholdMs: Long = 15_000L,
    private val promptTimeoutMs: Long = 10_000L
) {
    private var activeId: String? = null
    private var lastAudibleTimestampMs: Long = 0L
    private var isCurrentlyAudible: Boolean = true
    private var pendingChallengerId: String? = null

    @Synchronized
    fun activeDeviceId(): String? = activeId

    @Synchronized
    fun onConnect(deviceId: String, deviceName: String, isHandover: Boolean, nowMs: Long): ArbitrationOutcome {
        val current = activeId
        if (current == null) {
            activeId = deviceId
            lastAudibleTimestampMs = nowMs
            isCurrentlyAudible = true
            pendingChallengerId = null
            return ArbitrationOutcome.AcceptedActive
        }
        if (current == deviceId) {
            // Same phone upgrading or failing over transport (BT <-> LAN) preserves the active session
            if (!isHandover) {
                lastAudibleTimestampMs = nowMs
                isCurrentlyAudible = true
                pendingChallengerId = null
            }
            return if (isHandover) ArbitrationOutcome.HandoverSwapped else ArbitrationOutcome.AcceptedActive
        }

        val idleMs = nowMs - lastAudibleTimestampMs
        if (!isCurrentlyAudible && idleMs > autoPreemptIdleThresholdMs) {
            activeId = deviceId
            lastAudibleTimestampMs = nowMs
            isCurrentlyAudible = true
            pendingChallengerId = null
            return ArbitrationOutcome.AutoPreempted(current)
        }

        pendingChallengerId = deviceId
        return ArbitrationOutcome.StandbyPendingPrompt(deviceName, promptTimeoutMs)
    }

    @Synchronized
    fun onAudioActivity(deviceId: String, isAudible: Boolean, nowMs: Long) {
        if (deviceId != activeId) return
        if (isAudible) {
            isCurrentlyAudible = true
            lastAudibleTimestampMs = nowMs
        } else if (isCurrentlyAudible) {
            isCurrentlyAudible = false
            lastAudibleTimestampMs = nowMs
        }
    }

    /**
     * When [accept] is true, returns the displaced [deviceId] (to receive PREEMPTED_BY_OTHER).
     * When false, returns the rejected challenger [deviceId] (to receive TAKEOVER_DENIED).
     */
    @Synchronized
    fun onPromptDecision(accept: Boolean): String? {
        val challenger = pendingChallengerId ?: return null
        pendingChallengerId = null
        return if (accept) {
            val displaced = activeId
            activeId = challenger
            isCurrentlyAudible = true
            displaced
        } else {
            challenger
        }
    }

    @Synchronized
    fun onPromptTimeout(): String? {
        val challenger = pendingChallengerId ?: return null
        pendingChallengerId = null
        return challenger
    }

    @Synchronized
    fun onDisconnect(deviceId: String) {
        if (activeId == deviceId) {
            activeId = null
            pendingChallengerId = null
        } else if (pendingChallengerId == deviceId) {
            pendingChallengerId = null
        }
    }
}
