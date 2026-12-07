package com.ilya.tvstream.sender.service

import android.accessibilityservice.AccessibilityService
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/**
 * Minimal hardware volume key filter active strictly while WaveBridge is streaming with background
 * volume key forwarding enabled. Sets `canRetrieveWindowContent="false"` and zero event types
 * so no screen contents are ever accessed.
 */
class WaveBridgeVolumeAccessibilityService : AccessibilityService() {

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    public override fun onKeyEvent(event: KeyEvent?): Boolean {
        event ?: return false
        return handleKeyEventWithState(
            event = event,
            isStreaming = SenderForegroundService.isStreamingGlobal,
            bgVolumeKeysEnabled = SenderForegroundService.isBgVolumeKeysEnabledGlobal,
            onStepUp = { SenderForegroundService.dispatchGlobalTvVolumeStep(VOLUME_STEP_PERCENT) },
            onStepDown = { SenderForegroundService.dispatchGlobalTvVolumeStep(-VOLUME_STEP_PERCENT) },
            onToggleMute = { SenderForegroundService.dispatchGlobalTvVolumeMute() }
        )
    }

    companion object {
        private const val VOLUME_STEP_PERCENT = 5

        internal fun handleKeyEventWithState(
            event: KeyEvent,
            isStreaming: Boolean,
            bgVolumeKeysEnabled: Boolean,
            onStepUp: () -> Unit,
            onStepDown: () -> Unit,
            onToggleMute: () -> Unit
        ): Boolean {
            if (!isStreaming || !bgVolumeKeysEnabled) return false
            val action = event.action
            val handledKey = when (event.keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    if (action == KeyEvent.ACTION_DOWN) onStepUp()
                    true
                }
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    if (action == KeyEvent.ACTION_DOWN) onStepDown()
                    true
                }
                KeyEvent.KEYCODE_VOLUME_MUTE -> {
                    if (action == KeyEvent.ACTION_DOWN) onToggleMute()
                    true
                }
                else -> false
            }
            if (!handledKey) return false
            return action == KeyEvent.ACTION_DOWN || action == KeyEvent.ACTION_UP
        }
    }
}
