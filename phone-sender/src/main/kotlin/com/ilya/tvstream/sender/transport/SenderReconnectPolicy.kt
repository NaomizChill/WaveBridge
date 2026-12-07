package com.ilya.tvstream.sender.transport

enum class DisconnectReason {
    UNEXPECTED_DROP,
    PREEMPTED_BY_OTHER,
    TAKEOVER_DENIED,
    USER_STOP
}

object SenderReconnectPolicy {
    private const val MAX_WINDOW_MS = 60_000L
    private const val MAX_DELAY_MS = 10_000L

    fun nextDelayMs(attempt: Int, reason: DisconnectReason, elapsedReconnectMs: Long): Long? {
        if (reason != DisconnectReason.UNEXPECTED_DROP) return null
        if (elapsedReconnectMs >= MAX_WINDOW_MS) return null
        val shift = attempt.coerceIn(0, 4)
        return (1_000L shl shift).coerceAtMost(MAX_DELAY_MS)
    }
}
