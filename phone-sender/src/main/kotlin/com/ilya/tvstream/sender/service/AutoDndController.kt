package com.ilya.tvstream.sender.service

import android.app.NotificationManager
import android.content.Context

/**
 * Manages optional Do Not Disturb (Priority only) activation while streaming is active.
 * Persists ownership across process death so an interrupted stream restores DND on next launch,
 * while never overriding pre-existing DND state set outside WaveBridge.
 */
class AutoDndController(
    context: Context,
    prefsName: String = DEFAULT_PREFS_NAME
) {
    private val appContext = context.applicationContext
    private val notificationManager: NotificationManager? =
        appContext.getSystemService(NotificationManager::class.java)
    private val prefs = appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    fun hasPolicyAccess(): Boolean =
        runCatching { notificationManager?.isNotificationPolicyAccessGranted == true }
            .getOrDefault(false)

    private fun isAppliedPriorityFilter(): Boolean =
        prefs.getBoolean(KEY_APPLIED_PRIORITY_FILTER, false)

    private fun setAppliedPriorityFilter(applied: Boolean) {
        prefs.edit().putBoolean(KEY_APPLIED_PRIORITY_FILTER, applied).apply()
    }

    fun syncState(enabled: Boolean, streaming: Boolean) {
        if (enabled && streaming) {
            activateIfNeeded()
        } else {
            restoreIfApplied()
        }
    }

    private fun activateIfNeeded() {
        val mgr = notificationManager ?: return
        if (isAppliedPriorityFilter() || !hasPolicyAccess()) return
        val current = runCatching { mgr.currentInterruptionFilter }
            .getOrDefault(NotificationManager.INTERRUPTION_FILTER_ALL)
        if (current == NotificationManager.INTERRUPTION_FILTER_ALL) {
            runCatching {
                mgr.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
                setAppliedPriorityFilter(true)
            }
        }
    }

    fun restoreIfApplied() {
        if (!isAppliedPriorityFilter()) return
        val mgr = notificationManager ?: run {
            setAppliedPriorityFilter(false)
            return
        }
        if (!hasPolicyAccess()) return
        setAppliedPriorityFilter(false)
        runCatching {
            val current = mgr.currentInterruptionFilter
            if (current == NotificationManager.INTERRUPTION_FILTER_PRIORITY) {
                mgr.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
            }
        }
    }

    companion object {
        private const val DEFAULT_PREFS_NAME = "wavebridge_sender_dnd"
        private const val KEY_APPLIED_PRIORITY_FILTER = "auto_dnd_applied"
    }
}
