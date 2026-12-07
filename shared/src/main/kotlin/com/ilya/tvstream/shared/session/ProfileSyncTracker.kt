package com.ilya.tvstream.shared.session

import com.ilya.tvstream.shared.protocol.ProfileUpdatePayload
import kotlin.math.max

class ProfileSyncTracker(
    private val clockProviderMs: () -> Long = { System.currentTimeMillis() }
) {
    private var latestRevision: Long = 0L

    @Synchronized
    fun nextOutgoingRevision(): Long {
        latestRevision = max(latestRevision + 1L, clockProviderMs())
        return latestRevision
    }

    @Synchronized
    fun acceptRevision(revision: Long): Boolean {
        if (revision <= latestRevision) return false
        latestRevision = revision
        return true
    }

    @Synchronized
    fun acceptIncoming(update: ProfileUpdatePayload): Boolean = acceptRevision(update.revision)
}
