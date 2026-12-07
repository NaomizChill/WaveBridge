package com.ilya.tvstream.sender.service

import android.content.Context
import android.media.AudioManager
import android.os.Build
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Monitors cellular + VoIP call audio modes (`MODE_IN_CALL`, `MODE_IN_COMMUNICATION`)
 * via `AudioManager.OnModeChangedListener` on Android 12+ and lightweight polling on Android 10-11.
 */
class CallStateGuard(
    context: Context,
    private val onCallStateChanged: (isInCall: Boolean) -> Unit
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val lifecycleLock = Any()
    private var executor: ExecutorService? = null
    @Volatile private var registered = false

    private val modeListener = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        AudioManager.OnModeChangedListener { mode ->
            onCallStateChanged(isModeInCall(mode))
        }
    } else {
        null
    }

    fun start() {
        synchronized(lifecycleLock) {
            if (registered) return
            val listener = modeListener
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && listener != null) {
                runCatching {
                    val exec = Executors.newSingleThreadExecutor()
                    executor = exec
                    audioManager.addOnModeChangedListener(exec, listener)
                    registered = true
                    if (isModeInCall(audioManager.mode)) {
                        onCallStateChanged(true)
                    }
                }.onFailure {
                    registered = false
                    executor?.shutdownNow()
                    executor = null
                }
                return
            }

            // Android 10-11 (API 29-30) lacks addOnModeChangedListener; poll mode periodically while active.
            runCatching {
                val pollExec = Executors.newSingleThreadScheduledExecutor { runnable ->
                    Thread(runnable, "WaveBridgeCallStatePoll").apply { isDaemon = true }
                }
                executor = pollExec
                registered = true
                var lastInCall = isModeInCall(audioManager.mode)
                if (lastInCall) {
                    onCallStateChanged(true)
                }
                pollExec.scheduleWithFixedDelay(
                    {
                        if (!registered) return@scheduleWithFixedDelay
                        runCatching {
                            val curInCall = isModeInCall(audioManager.mode)
                            if (curInCall != lastInCall) {
                                lastInCall = curInCall
                                onCallStateChanged(curInCall)
                            }
                        }
                    },
                    PRE_S_POLL_INTERVAL_MS,
                    PRE_S_POLL_INTERVAL_MS,
                    TimeUnit.MILLISECONDS
                )
            }.onFailure {
                registered = false
                executor?.shutdownNow()
                executor = null
            }
        }
    }

    fun stop() {
        synchronized(lifecycleLock) {
            if (registered) {
                val listener = modeListener
                if (listener != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    runCatching { audioManager.removeOnModeChangedListener(listener) }
                }
                registered = false
            }
            executor?.shutdownNow()
            executor = null
        }
    }

    private fun isModeInCall(mode: Int): Boolean =
        mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION

    private companion object {
        const val PRE_S_POLL_INTERVAL_MS = 350L
    }
}
