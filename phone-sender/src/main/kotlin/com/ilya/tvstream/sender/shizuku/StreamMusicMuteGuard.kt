package com.ilya.tvstream.sender.shizuku

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.util.Log
import java.util.concurrent.locks.ReentrantLock
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Seam for `AudioManager.STREAM_MUSIC` mute & volume protection without showing system UI overlays.
 */
internal interface HardMuteAdapter {
    fun isMasterMuted(): Boolean
    fun tryEnableMasterMute(): Boolean
    fun disableMasterMute()
    fun requestTransientAudioFocus(): Boolean
    fun abandonTransientAudioFocus()
}

internal interface StreamVolumeAdapter {
    fun isMusicStreamMuted(): Boolean
    fun getMusicStreamVolume(): Int
    fun adjustMusicMute()
    fun adjustMusicUnmute()
    fun setMusicStreamVolume(index: Int)
}

internal class AndroidHardMuteAdapter(
    private val audioManager: AudioManager
) : HardMuteAdapter {

    private enum class MasterMuteBackend {
        NONE,
        AUDIO_MANAGER,
        AUDIO_SYSTEM
    }

    private val lock = Any()
    private var appliedVia: MasterMuteBackend = MasterMuteBackend.NONE
    private var activeFocusRequest: AudioFocusRequest? = null

    @SuppressLint("PrivateApi")
    private fun isAudioManagerMasterMuted(): Boolean = runCatching {
        AudioManager::class.java.getMethod("isMasterMute").invoke(audioManager) as? Boolean
    }.getOrNull() == true

    @SuppressLint("PrivateApi")
    private fun isAudioSystemMasterMuted(): Boolean = runCatching {
        Class.forName("android.media.AudioSystem").getMethod("getMasterMute").invoke(null) as? Boolean
    }.getOrNull() == true

    @SuppressLint("PrivateApi")
    private fun setAudioManagerMasterMute(mute: Boolean): Boolean = runCatching {
        AudioManager::class.java
            .getMethod("setMasterMute", Boolean::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            .invoke(audioManager, mute, 0)
        true
    }.getOrDefault(false)

    @SuppressLint("PrivateApi")
    private fun setAudioSystemMasterMute(mute: Boolean): Boolean = runCatching {
        val rc = Class.forName("android.media.AudioSystem")
            .getMethod("setMasterMute", Boolean::class.javaPrimitiveType)
            .invoke(null, mute) as? Int
        rc == 0
    }.getOrDefault(false)

    override fun isMasterMuted(): Boolean = synchronized(lock) {
        isAudioManagerMasterMuted() || isAudioSystemMasterMuted()
    }

    override fun tryEnableMasterMute(): Boolean = synchronized(lock) {
        if (setAudioManagerMasterMute(true) && (isAudioManagerMasterMuted() || isAudioSystemMasterMuted())) {
            appliedVia = MasterMuteBackend.AUDIO_MANAGER
            return@synchronized true
        }
        if (setAudioSystemMasterMute(true) && isAudioSystemMasterMuted()) {
            appliedVia = MasterMuteBackend.AUDIO_SYSTEM
            return@synchronized true
        }
        appliedVia = MasterMuteBackend.NONE
        false
    }

    override fun disableMasterMute() {
        synchronized(lock) {
            when (appliedVia) {
                MasterMuteBackend.AUDIO_MANAGER -> {
                    setAudioManagerMasterMute(false)
                    if (isAudioManagerMasterMuted() || isAudioSystemMasterMuted()) {
                        setAudioSystemMasterMute(false)
                    }
                }
                MasterMuteBackend.AUDIO_SYSTEM -> {
                    setAudioSystemMasterMute(false)
                }
                MasterMuteBackend.NONE -> Unit
            }
            appliedVia = MasterMuteBackend.NONE
        }
    }

    override fun requestTransientAudioFocus(): Boolean = synchronized(lock) {
        activeFocusRequest?.let { prev ->
            activeFocusRequest = null
            runCatching { audioManager.abandonAudioFocusRequest(prev) }
        }
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .build()
        val res = runCatching { audioManager.requestAudioFocus(req) }
            .getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        if (res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            activeFocusRequest = req
            true
        } else {
            false
        }
    }

    override fun abandonTransientAudioFocus() {
        val req = synchronized(lock) {
            activeFocusRequest.also { activeFocusRequest = null }
        } ?: return
        runCatching { audioManager.abandonAudioFocusRequest(req) }
    }
}

internal class AndroidStreamVolumeAdapter(
    private val audioManager: AudioManager
) : StreamVolumeAdapter {
    override fun isMusicStreamMuted(): Boolean =
        runCatching { audioManager.isStreamMute(AudioManager.STREAM_MUSIC) }.getOrDefault(false)

    override fun getMusicStreamVolume(): Int =
        runCatching { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(-1)

    override fun adjustMusicMute() {
        runCatching {
            audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
        }
    }

    override fun adjustMusicUnmute() {
        runCatching {
            audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
        }
    }

    override fun setMusicStreamVolume(index: Int) {
        if (index < 0) return
        runCatching {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, index, 0)
        }
    }
}

/**
 * Prevents short speaker volume spikes when Android's AudioPolicy switches between
 * `SPEAKER` and `REMOTE_SUBMIX` (`registerAudioPolicy` / `unregisterAudioPolicy`).
 *
 * Pre-switch wait lets in-flight PCM drain while muted; post-switch wait allows AudioFlinger
 * and HAL to apply the destination device's volume curve before unmuting and verifying index.
 */
internal class StreamMusicMuteGuard internal constructor(
    private val adapter: StreamVolumeAdapter,
    internal val preSwitchWaitMs: Long = DEFAULT_PRE_SWITCH_WAIT_MS,
    internal val postSwitchWaitMs: Long = DEFAULT_POST_SWITCH_WAIT_MS,
    private val sleeper: (Long) -> Unit = ::sleepUninterruptibly,
    private val hardMuteAdapter: HardMuteAdapter? = null,
    internal val focusPreSwitchWaitMs: Long = DEFAULT_FOCUS_PRE_SWITCH_WAIT_MS,
    internal val focusPostSwitchWaitMs: Long = DEFAULT_FOCUS_POST_SWITCH_WAIT_MS
) {
    constructor(audioManager: AudioManager) : this(AndroidStreamVolumeAdapter(audioManager))

    internal data class MuteSnapshot(
        val wasMuted: Boolean,
        val savedVolumeIndex: Int,
        val wasMasterMuted: Boolean = false,
        val tempZeroVolumeApplied: Boolean = false
    )

    private val transitionLock = ReentrantLock()
    private val stateLock = Any()

    // Guarded by stateLock
    private var depth: Int = 0
    private var activeSnapshot: MuteSnapshot? = null
    private var muteAppliedByGuard: Boolean = false
    private var masterMuteAppliedByGuard: Boolean = false
    private var audioFocusAppliedByGuard: Boolean = false

    // Guarded by safetySnapshots itself (used by Binder/coroutine caller safety net)
    private val safetySnapshots = mutableListOf<MuteSnapshot>()

    fun <T> runWithMuteWindow(
        reason: String = "audio_policy",
        useHardMute: Boolean = false,
        shouldMute: () -> Boolean = { true },
        block: () -> T
    ): T {
        transitionLock.lock()
        var enteredOuter = false
        var bypassed = false
        var wasInterruptedOnEntry = false
        var outerSnapshot: MuteSnapshot? = null
        var effectivePreWaitMs = preSwitchWaitMs
        var effectivePostWaitMs = postSwitchWaitMs
        try {
            val skipNow = synchronized(stateLock) {
                depth == 0 && !shouldMute()
            }
            if (skipNow) {
                bypassed = true
                return block()
            }
            var shouldPreSleep = false
            synchronized(stateLock) {
                enteredOuter = (depth == 0)
                if (enteredOuter) {
                    val wasMuted = adapter.isMusicStreamMuted()
                    val savedVol = adapter.getMusicStreamVolume()
                    var wasMasterMuted = false
                    var tempZeroApplied = false
                    var hardMuteMode = "none"

                    val hard = hardMuteAdapter
                    if (useHardMute && hard != null) {
                        wasMasterMuted = runCatching { hard.isMasterMuted() }.getOrDefault(false)
                        if (!wasMasterMuted) {
                            val masterEnabled = runCatching { hard.tryEnableMasterMute() }.getOrDefault(false)
                            if (masterEnabled) {
                                masterMuteAppliedByGuard = true
                                audioFocusAppliedByGuard = false
                                hardMuteMode = "master"
                            } else {
                                masterMuteAppliedByGuard = false
                                val focusOk = runCatching { hard.requestTransientAudioFocus() }.getOrDefault(false)
                                audioFocusAppliedByGuard = focusOk
                                hardMuteMode = if (focusOk) "focus" else "zero_vol"
                            }
                        } else {
                            masterMuteAppliedByGuard = false
                            audioFocusAppliedByGuard = false
                            hardMuteMode = "preserved_master"
                        }
                    } else {
                        masterMuteAppliedByGuard = false
                        audioFocusAppliedByGuard = false
                    }

                    if (!wasMuted) {
                        wasInterruptedOnEntry = Thread.interrupted()
                        adapter.adjustMusicMute()
                        muteAppliedByGuard = true
                        if (useHardMute && hard != null && !masterMuteAppliedByGuard && !wasMasterMuted && savedVol > 0) {
                            adapter.setMusicStreamVolume(0)
                            tempZeroApplied = true
                        }
                    } else {
                        muteAppliedByGuard = false
                    }

                    val snap = MuteSnapshot(
                        wasMuted = wasMuted,
                        savedVolumeIndex = savedVol,
                        wasMasterMuted = wasMasterMuted,
                        tempZeroVolumeApplied = tempZeroApplied
                    )
                    activeSnapshot = snap
                    outerSnapshot = snap

                    val usedFocusFallback = useHardMute && hard != null && !masterMuteAppliedByGuard && !wasMasterMuted
                    effectivePreWaitMs = if (usedFocusFallback) maxOf(preSwitchWaitMs, focusPreSwitchWaitMs) else preSwitchWaitMs
                    effectivePostWaitMs = if (usedFocusFallback) maxOf(postSwitchWaitMs, focusPostSwitchWaitMs) else postSwitchWaitMs
                    shouldPreSleep = (muteAppliedByGuard || masterMuteAppliedByGuard || audioFocusAppliedByGuard || tempZeroApplied) && effectivePreWaitMs > 0L

                    logInfo(
                        "MuteGuard enter reason=$reason wasMuted=$wasMuted savedVol=$savedVol " +
                            "appliedMute=$muteAppliedByGuard hardMute=$hardMuteMode wasMaster=$wasMasterMuted " +
                            "preWaitMs=$effectivePreWaitMs"
                    )
                }
                depth++
            }

            if (enteredOuter && shouldPreSleep) {
                if (sleepPreservingInterruptStatus(effectivePreWaitMs)) {
                    wasInterruptedOnEntry = true
                }
            }

            return block()
        } finally {
            try {
                if (bypassed) {
                    // Transition condition already became false before entering mute window.
                } else if (enteredOuter) {
                    val shouldWaitPost: Boolean
                    val snap: MuteSnapshot?
                    synchronized(stateLock) {
                        snap = activeSnapshot ?: outerSnapshot
                        val restoringStream = muteAppliedByGuard && snap != null && !snap.wasMuted
                        val restoringMaster = masterMuteAppliedByGuard && snap != null && !snap.wasMasterMuted
                        val restoringFocus = audioFocusAppliedByGuard
                        shouldWaitPost = restoringStream || restoringMaster || restoringFocus
                    }
                    if (shouldWaitPost && effectivePostWaitMs > 0L) {
                        if (sleepPreservingInterruptStatus(effectivePostWaitMs)) {
                            wasInterruptedOnEntry = true
                        }
                    }
                    synchronized(stateLock) {
                        val finalSnap = activeSnapshot ?: snap
                        if (muteAppliedByGuard && finalSnap != null && !finalSnap.wasMuted) {
                            muteAppliedByGuard = false
                            adapter.adjustMusicUnmute()
                            val postVol = adapter.getMusicStreamVolume()
                            val needsRestoreVol = finalSnap.savedVolumeIndex >= 0 &&
                                (finalSnap.tempZeroVolumeApplied || postVol != finalSnap.savedVolumeIndex)
                            val restoredVol = if (needsRestoreVol) {
                                adapter.setMusicStreamVolume(finalSnap.savedVolumeIndex)
                                finalSnap.savedVolumeIndex
                            } else {
                                postVol
                            }
                            logInfo(
                                "MuteGuard exit reason=$reason unmuted=true savedVol=${finalSnap.savedVolumeIndex} " +
                                    "observedVol=$postVol restoredVol=$restoredVol postWaitMs=$effectivePostWaitMs"
                            )
                        } else if (finalSnap != null && finalSnap.wasMuted) {
                            muteAppliedByGuard = false
                            logInfo("MuteGuard exit reason=$reason preservedUserMute=true savedVol=${finalSnap.savedVolumeIndex}")
                        }
                        if (masterMuteAppliedByGuard && (finalSnap == null || !finalSnap.wasMasterMuted)) {
                            masterMuteAppliedByGuard = false
                            runCatching { hardMuteAdapter?.disableMasterMute() }
                            logInfo("MuteGuard exit reason=$reason disabledMasterMute=true")
                        } else {
                            masterMuteAppliedByGuard = false
                        }
                        if (audioFocusAppliedByGuard) {
                            audioFocusAppliedByGuard = false
                            runCatching { hardMuteAdapter?.abandonTransientAudioFocus() }
                            logInfo("MuteGuard exit reason=$reason abandonedAudioFocus=true")
                        }
                        depth = (depth - 1).coerceAtLeast(0)
                        if (depth == 0) {
                            activeSnapshot = null
                        }
                    }
                } else {
                    synchronized(stateLock) {
                        depth = (depth - 1).coerceAtLeast(0)
                    }
                }
            } finally {
                transitionLock.unlock()
                if (wasInterruptedOnEntry) {
                    Thread.currentThread().interrupt()
                }
            }
        }
    }

    fun restoreIfStranded(source: String = "destroy") {
        synchronized(stateLock) {
            val snap = activeSnapshot ?: return
            if (!snap.wasMuted && (muteAppliedByGuard || snap.tempZeroVolumeApplied || adapter.isMusicStreamMuted())) {
                muteAppliedByGuard = false
                adapter.adjustMusicUnmute()
                val observed = adapter.getMusicStreamVolume()
                if (snap.savedVolumeIndex >= 0 && (snap.tempZeroVolumeApplied || observed != snap.savedVolumeIndex)) {
                    adapter.setMusicStreamVolume(snap.savedVolumeIndex)
                }
                logWarn(
                    "MuteGuard restoreIfStranded source=$source savedVol=${snap.savedVolumeIndex} " +
                        "observedVol=$observed nowMuted=${adapter.isMusicStreamMuted()}"
                )
            } else {
                muteAppliedByGuard = false
            }
            if (masterMuteAppliedByGuard && !snap.wasMasterMuted) {
                masterMuteAppliedByGuard = false
                runCatching { hardMuteAdapter?.disableMasterMute() }
                logWarn("MuteGuard restoreIfStranded source=$source disabledMasterMute=true")
            } else {
                masterMuteAppliedByGuard = false
            }
            if (audioFocusAppliedByGuard) {
                audioFocusAppliedByGuard = false
                runCatching { hardMuteAdapter?.abandonTransientAudioFocus() }
                logWarn("MuteGuard restoreIfStranded source=$source abandonedAudioFocus=true")
            }
            activeSnapshot = null
            depth = 0
        }
    }

    suspend fun <T> runWithIpcSafetyNet(
        delayFn: suspend (Long) -> Unit = { ms -> delay(ms) },
        block: suspend () -> T
    ): T {
        val snap = MuteSnapshot(
            wasMuted = adapter.isMusicStreamMuted(),
            savedVolumeIndex = adapter.getMusicStreamVolume()
        )
        synchronized(safetySnapshots) {
            safetySnapshots.add(snap)
        }
        try {
            return block()
        } finally {
            withContext(NonCancellable) {
                val stillTracked = synchronized(safetySnapshots) {
                    safetySnapshots.remove(snap)
                }
                if (stillTracked && !snap.wasMuted && adapter.isMusicStreamMuted()) {
                    if (postSwitchWaitMs > 0L) {
                        delayFn(postSwitchWaitMs)
                    }
                    adapter.adjustMusicUnmute()
                    val observed = adapter.getMusicStreamVolume()
                    if (snap.savedVolumeIndex >= 0 && observed != snap.savedVolumeIndex) {
                        adapter.setMusicStreamVolume(snap.savedVolumeIndex)
                    }
                    logWarn(
                        "MuteGuard IPC safety net restored stranded mute savedVol=${snap.savedVolumeIndex} " +
                            "observedVol=$observed nowMuted=${adapter.isMusicStreamMuted()}"
                    )
                }
            }
        }
    }

    fun <T> runBlockingSafetyNet(
        waitBeforeUnmuteOnStranded: Boolean = true,
        block: () -> T
    ): T {
        val snap = MuteSnapshot(
            wasMuted = adapter.isMusicStreamMuted(),
            savedVolumeIndex = adapter.getMusicStreamVolume()
        )
        synchronized(safetySnapshots) {
            safetySnapshots.add(snap)
        }
        try {
            return block()
        } finally {
            val stillTracked = synchronized(safetySnapshots) {
                safetySnapshots.remove(snap)
            }
            if (stillTracked && !snap.wasMuted && adapter.isMusicStreamMuted()) {
                val interrupted = Thread.interrupted()
                try {
                    if (waitBeforeUnmuteOnStranded && postSwitchWaitMs > 0L) {
                        sleepPreservingInterruptStatus(postSwitchWaitMs)
                    }
                    adapter.adjustMusicUnmute()
                    val observed = adapter.getMusicStreamVolume()
                    if (snap.savedVolumeIndex >= 0 && observed != snap.savedVolumeIndex) {
                        adapter.setMusicStreamVolume(snap.savedVolumeIndex)
                    }
                    logWarn(
                        "MuteGuard blocking safety net restored stranded mute savedVol=${snap.savedVolumeIndex} " +
                            "observedVol=$observed nowMuted=${adapter.isMusicStreamMuted()}"
                    )
                } finally {
                    if (interrupted) {
                        Thread.currentThread().interrupt()
                    }
                }
            }
        }
    }

    fun restoreSafetySnapshotsIfStranded(source: String = "onDestroy") {
        val pending: List<MuteSnapshot> = synchronized(safetySnapshots) {
            val copy = safetySnapshots.toList()
            safetySnapshots.clear()
            copy
        }
        if (pending.isEmpty()) return
        val anyUnmutedExpected = pending.any { !it.wasMuted }
        val targetVolume = pending.firstOrNull { !it.wasMuted && it.savedVolumeIndex >= 0 }?.savedVolumeIndex ?: -1
        if (anyUnmutedExpected && adapter.isMusicStreamMuted()) {
            adapter.adjustMusicUnmute()
            if (targetVolume >= 0 && adapter.getMusicStreamVolume() != targetVolume) {
                adapter.setMusicStreamVolume(targetVolume)
            }
            logWarn(
                "MuteGuard restoreSafetySnapshotsIfStranded source=$source targetVol=$targetVolume " +
                    "nowMuted=${adapter.isMusicStreamMuted()}"
            )
        }
    }

    internal fun injectStrandedSafetySnapshotForTest(wasMuted: Boolean, savedVolumeIndex: Int) {
        synchronized(safetySnapshots) {
            safetySnapshots += MuteSnapshot(wasMuted = wasMuted, savedVolumeIndex = savedVolumeIndex)
        }
    }

    private fun sleepPreservingInterruptStatus(durationMs: Long): Boolean {
        val wasInterrupted = Thread.interrupted()
        return try {
            sleeper(durationMs)
            wasInterrupted || Thread.interrupted()
        } catch (_: InterruptedException) {
            true
        }
    }

    private fun logInfo(msg: String) {
        runCatching { Log.i(TAG, msg) }
    }

    private fun logWarn(msg: String) {
        runCatching { Log.w(TAG, msg) }
    }

    companion object {
        private const val TAG = "WaveBridgeShizuku"
        const val DEFAULT_PRE_SWITCH_WAIT_MS: Long = 70L
        const val DEFAULT_POST_SWITCH_WAIT_MS: Long = 300L
        const val DEFAULT_FOCUS_PRE_SWITCH_WAIT_MS: Long = 100L
        const val DEFAULT_FOCUS_POST_SWITCH_WAIT_MS: Long = 320L

        internal fun sleepUninterruptibly(durationMs: Long) {
            if (durationMs <= 0L) return
            val deadlineNs = System.nanoTime() + durationMs * 1_000_000L
            var interrupted = Thread.interrupted()
            while (true) {
                val remainingNs = deadlineNs - System.nanoTime()
                if (remainingNs <= 0L) break
                val waitMs = remainingNs / 1_000_000L
                val waitNs = (remainingNs % 1_000_000L).toInt()
                try {
                    Thread.sleep(waitMs, waitNs)
                } catch (_: InterruptedException) {
                    interrupted = true
                }
            }
            if (interrupted) {
                Thread.currentThread().interrupt()
            }
        }
    }
}
