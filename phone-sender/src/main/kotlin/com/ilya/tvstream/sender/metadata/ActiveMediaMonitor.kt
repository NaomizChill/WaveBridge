package com.ilya.tvstream.sender.metadata

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import androidx.core.app.NotificationManagerCompat
import com.ilya.tvstream.sender.lyrics.LyricsMetadataExtractor
import com.ilya.tvstream.shared.lyrics.LrcParser
import com.ilya.tvstream.shared.protocol.LyricsPayload
import com.ilya.tvstream.shared.protocol.NowPlayingPayload
import com.ilya.tvstream.shared.protocol.RemoteAction
import com.ilya.tvstream.shared.protocol.RemoteCommandPayload
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class MediaCommandTarget(
    val packageName: String,
    val sessionTag: String,
    val sessionToken: MediaSession.Token?,
    val playbackState: PlaybackState?
)

data class ActiveMediaAppInfo(
    val packageName: String,
    val isPlaying: Boolean
)

fun interface MediaCommandFallback {
    suspend fun dispatch(target: MediaCommandTarget, command: RemoteCommandPayload): Boolean
}

class ActiveMediaMonitor(
    private val context: Context,
    private val workScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val clockElapsedMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val httpFetcher: ((String) -> ByteArray?)? = null,
    private val httpRetryDelaysMs: List<Long> = listOf(200L, 450L),
    private val commandFallback: MediaCommandFallback? = null,
    private val commandVerifyDelayMs: Long = DEFAULT_COMMAND_VERIFY_DELAY_MS,
    private val onExternalSessionActivity: () -> Unit = {},
    private val onMetadataUpdated: (NowPlayingPayload?, ByteArray?) -> Unit
) {
    private data class ControllerRecord(
        val controller: MediaController,
        val token: MediaSession.Token,
        val callback: MediaController.Callback,
        var latestState: PlaybackState?,
        var latestMeta: MediaMetadata?,
        var lastActiveSeq: Long,
        var lastSeenRawState: Int?,
        var lastSeenTrackKey: String,
        var recentlyEndedAtElapsedMs: Long? = null
    )

    private data class CachedUriArt(
        val uri: String,
        val jpegBytes: ByteArray,
        val hash: String,
        val width: Int,
        val height: Int
    )

    private data class CommandBaseline(
        val token: MediaSession.Token,
        val action: RemoteAction,
        val seekTargetMs: Long?,
        val prevState: Int?,
        val prevUpdateTime: Long,
        val prevEstimatedPosMs: Long,
        val prevDurationMs: Long,
        val prevSpeed: Float,
        val baselineElapsedMs: Long,
        val prevTrackKey: String,
        @Volatile var fallbackDispatched: Boolean = false
    )

    private val sessionManager = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
    private val listenerComponent = ComponentName(context, WaveBridgeNotificationListener::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val sessionLock = Any()
    private val publishLock = Any()
    private val publishGeneration = AtomicLong(0L)

    private val controllerRecords = LinkedHashMap<MediaSession.Token, ControllerRecord>()
    private var orderedLocalTokens: List<MediaSession.Token> = emptyList()
    private var activeController: MediaController? = null
    private var eventSeqCounter: Long = 0L

    @Volatile private var listening: Boolean = false
    private var lastEmittedCoreKey: String? = null
    private var lastEmittedPayload: NowPlayingPayload? = null
    private var lastEmittedArtHash: String? = null
    private var lastEmittedPbState: Int? = null
    private var lastEmittedPbUpdateTimeMs: Long = Long.MIN_VALUE
    private var cachedRawArtFingerprint: String? = null
    private var cachedArtHash: String? = null
    private var cachedArtBytes: ByteArray? = null
    private var pendingCommandBaseline: CommandBaseline? = null
    private var activeHttpArtTarget: Pair<MediaSession.Token, String>? = null

    private var publishJob: Job? = null
    private var artFetchJob: Job? = null
    private var commandRefreshJob: Job? = null
    private var commandFallbackJob: Job? = null
    @Volatile private var forceNextEmit: Boolean = false
    @Volatile private var latestMetaLyricsPair: Pair<String, LyricsPayload?>? = null
    private data class BridgePackageState(
        val consecutiveFailures: Int = 0,
        val bridgeUntilElapsedMs: Long = 0L
    )

    private val bridgePackageStates: MutableMap<String, BridgePackageState> = Collections.synchronizedMap(HashMap())

    private val uriArtCache: MutableMap<String, CachedUriArt> = Collections.synchronizedMap(
        object : LinkedHashMap<String, CachedUriArt>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedUriArt>?): Boolean = size > 16
        }
    )
    private val failedUriCooldownUntilMs: MutableMap<String, Long> = Collections.synchronizedMap(
        object : LinkedHashMap<String, Long>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean = size > 32
        }
    )

    private fun isUriInFailureCooldown(uriStr: String, nowElapsedMs: Long): Boolean {
        val until = failedUriCooldownUntilMs[uriStr] ?: return false
        if (nowElapsedMs >= until) {
            failedUriCooldownUntilMs.remove(uriStr)
            return false
        }
        return true
    }

    private val sessionsChangedListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        selectBestController(controllers.orEmpty())
    }

    private val notifChangeListener: (String) -> Unit = { pkg ->
        val matchesActive = synchronized(sessionLock) { activeController?.packageName == pkg }
        if (matchesActive) {
            publishFromController()
        }
    }

    fun isPermissionGranted(): Boolean =
        NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)

    fun activeMediaPackagesSnapshot(): List<ActiveMediaAppInfo> = synchronized(sessionLock) {
        val perPackage = LinkedHashMap<String, Boolean>()
        for (rec in controllerRecords.values) {
            val pkg = runCatching { rec.controller.packageName }.getOrNull()?.trim().orEmpty()
            if (pkg.isEmpty()) continue
            val st = rec.latestState?.state
            val isPlaying = st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING
            perPackage[pkg] = (perPackage[pkg] == true) || isPlaying
        }
        perPackage.entries
            .map { ActiveMediaAppInfo(packageName = it.key, isPlaying = it.value) }
            .sortedWith(compareByDescending<ActiveMediaAppInfo> { it.isPlaying }.thenBy { it.packageName })
    }

    fun start() {
        if (listening || !isPermissionGranted()) return
        try {
            val initial = sessionManager.getActiveSessions(listenerComponent)
            sessionManager.addOnActiveSessionsChangedListener(sessionsChangedListener, listenerComponent, mainHandler)
            listening = true
            WaveBridgeNotificationListener.addChangeListener(notifChangeListener)
            selectBestController(initial)
        } catch (_: SecurityException) {
            listening = false
        }
    }

    fun stop() {
        WaveBridgeNotificationListener.removeChangeListener(notifChangeListener)
        if (listening) {
            runCatching { sessionManager.removeOnActiveSessionsChangedListener(sessionsChangedListener) }
            listening = false
        }
        synchronized(publishLock) {
            publishGeneration.incrementAndGet()
            publishJob?.cancel()
            publishJob = null
            artFetchJob?.cancel()
            artFetchJob = null
            commandRefreshJob?.cancel()
            commandRefreshJob = null
            commandFallbackJob?.cancel()
            commandFallbackJob = null
            forceNextEmit = false
            latestMetaLyricsPair = null
            activeHttpArtTarget = null
            lastEmittedCoreKey = null
            lastEmittedPayload = null
            lastEmittedArtHash = null
            cachedRawArtFingerprint = null
            cachedArtHash = null
            cachedArtBytes = null
            pendingCommandBaseline = null
        }
        val toUnregister = synchronized(sessionLock) {
            val list = controllerRecords.values.toList()
            controllerRecords.clear()
            orderedLocalTokens = emptyList()
            activeController = null
            list
        }
        toUnregister.forEach { rec ->
            runCatching { rec.controller.unregisterCallback(rec.callback) }
        }
        uriArtCache.clear()
        failedUriCooldownUntilMs.clear()
        workScope.cancel()
    }

    fun refreshNow() {
        if (!listening) {
            start()
        } else {
            runCatching { sessionManager.getActiveSessions(listenerComponent) }
                .getOrNull()
                ?.let { selectBestController(it) }
        }
    }

    fun executeRemoteCommand(cmd: RemoteCommandPayload) {
        val (controller, latestPb) = synchronized(sessionLock) {
            val ctrl = activeController
            val pb = ctrl?.let { controllerRecords[it.sessionToken]?.latestState ?: runCatching { it.playbackState }.getOrNull() }
            ctrl to pb
        }
        if (controller == null) {
            Log.w(TAG, "CmdDispatch skip action=${cmd.action} reason=no_active_controller")
            return
        }
        val pkg = controller.packageName.orEmpty()
        val tag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { controller.tag }.getOrNull().orEmpty()
        } else {
            ""
        }
        val resolvedAction = resolveEffectiveAction(cmd.action, latestPb)
        val resolvedCmd = if (resolvedAction == cmd.action) cmd else cmd.copy(action = resolvedAction)
        val isSeek = resolvedAction == RemoteAction.SEEK_TO
        val token = controller.sessionToken
        val target = MediaCommandTarget(pkg, tag, token, latestPb)
        val now = clockElapsedMs()
        val bridgeCached = pkg.isNotEmpty() && isBridgeActive(pkg, now)

        Log.i(
            TAG,
            "CmdDispatch start pkg=$pkg tag=$tag action=${resolvedCmd.action} seekMs=${resolvedCmd.seekPositionMs} " +
                "state=${latestPb?.state} actions=${latestPb?.actions} bridgeCached=$bridgeCached"
        )

        markCommandBaseline(controller, resolvedAction, resolvedCmd.seekPositionMs)
        commandFallbackJob?.cancel()

        if (bridgeCached) {
            commandFallbackJob = workScope.launch {
                val ok = dispatchWithBuiltInFallbacks(controller, target, resolvedCmd)
                Log.i(TAG, "CmdDispatch cachedBridge pkg=$pkg action=${resolvedCmd.action} ok=$ok")
                if (!ok && isSeek) {
                    sendPrimaryTransportControl(controller, resolvedCmd)
                }
                delay(60L)
                if (listening && isActive) refreshNow()
                delay(220L)
                if (listening && isActive) refreshNow()
                if (isSeek && isCommandStillPending(token)) {
                    Log.w(TAG, "CmdDispatch seek unconfirmed pkg=$pkg reverting optimistic UI")
                    forcePublishCurrent()
                }
            }
            return
        }

        sendPrimaryTransportControl(controller, resolvedCmd)
        scheduleCommandFollowUpRefreshes()

        commandFallbackJob = workScope.launch {
            delay(commandVerifyDelayMs.coerceAtLeast(1L))
            if (!listening || !isActive) return@launch
            if (!isCommandStillPending(token)) {
                resetBridgeFailures(pkg)
                return@launch
            }

            synchronized(publishLock) {
                pendingCommandBaseline?.takeIf { it.token == token }?.fallbackDispatched = true
            }
            val ok = dispatchWithBuiltInFallbacks(controller, target, resolvedCmd)
            if (pkg.isNotEmpty() && (!isSeek || ok)) {
                recordBridgeTimeoutFailure(pkg)
            }
            Log.i(TAG, "CmdDispatch fallback pkg=$pkg action=${resolvedCmd.action} ok=$ok")
            delay(60L)
            if (listening && isActive) refreshNow()
            delay(220L)
            if (listening && isActive) refreshNow()
            if (isSeek && isCommandStillPending(token)) {
                Log.w(TAG, "CmdDispatch seek rejected pkg=$pkg reverting optimistic UI")
                forcePublishCurrent()
            }
        }
    }

    private fun resolveEffectiveAction(action: RemoteAction, pb: PlaybackState?): RemoteAction {
        if (action != RemoteAction.TOGGLE) return action
        val shouldPause = isActivelyPlayingState(pb?.state, pb?.actions ?: 0L)
        return if (shouldPause) RemoteAction.PAUSE else RemoteAction.PLAY
    }

    private fun isActivelyPlayingState(state: Int?, actions: Long): Boolean =
        state == PlaybackState.STATE_PLAYING ||
            state == PlaybackState.STATE_BUFFERING ||
            state == PlaybackState.STATE_FAST_FORWARDING ||
            state == PlaybackState.STATE_REWINDING ||
            (state == PlaybackState.STATE_CONNECTING &&
                actions != 0L &&
                (actions and PlaybackState.ACTION_PLAY) == 0L &&
                (actions and PlaybackState.ACTION_PAUSE) != 0L)

    private fun sendPrimaryTransportControl(controller: MediaController, cmd: RemoteCommandPayload) {
        val controls = controller.transportControls
        when (cmd.action) {
            RemoteAction.PLAY -> controls.play()
            RemoteAction.PAUSE -> controls.pause()
            RemoteAction.TOGGLE -> controls.pause()
            RemoteAction.NEXT -> controls.skipToNext()
            RemoteAction.PREVIOUS -> controls.skipToPrevious()
            RemoteAction.SEEK_TO -> cmd.seekPositionMs?.let { controls.seekTo(it.coerceAtLeast(0L)) }
        }
    }

    private suspend fun dispatchWithBuiltInFallbacks(
        controller: MediaController,
        target: MediaCommandTarget,
        command: RemoteCommandPayload
    ): Boolean {
        commandFallback?.let { customFallback ->
            if (customFallback.dispatch(target, command)) return true
            if (command.action == RemoteAction.SEEK_TO) return false
        }
        if (command.action != RemoteAction.SEEK_TO &&
            WaveBridgeNotificationListener.dispatchMediaAction(target.packageName, command.action)
        ) {
            return true
        }
        return dispatchMediaButtonEventFallback(controller, command.action)
    }

    private fun dispatchMediaButtonEventFallback(controller: MediaController, action: RemoteAction): Boolean {
        val keyCode = when (action) {
            RemoteAction.PLAY -> KeyEvent.KEYCODE_MEDIA_PLAY
            RemoteAction.PAUSE -> KeyEvent.KEYCODE_MEDIA_PAUSE
            RemoteAction.TOGGLE -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            RemoteAction.NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
            RemoteAction.PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            RemoteAction.SEEK_TO -> return false
        }
        val now = SystemClock.uptimeMillis()
        val down = runCatching {
            controller.dispatchMediaButtonEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        }.getOrDefault(false)
        val up = runCatching {
            controller.dispatchMediaButtonEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
        }.getOrDefault(false)
        return down || up
    }

    private fun isCommandConfirmed(
        base: CommandBaseline,
        token: MediaSession.Token,
        pb: PlaybackState?,
        meta: MediaMetadata?,
        elapsedNowMs: Long
    ): Boolean {
        if (base.token != token) return false
        val stateNow = pb?.state
        val actionsNow = pb?.actions ?: 0L
        val trackKeyNow = quickTrackKey(meta)
        val durationNow = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0L) ?: base.prevDurationMs
        val posNow = computeInterpolatedPositionMs(pb, durationNow, elapsedNowMs)
        val elapsedSinceCmd = (elapsedNowMs - base.baselineElapsedMs).coerceAtLeast(0L)
        val expectedLinearPos = if (isActivelyPlayingState(base.prevState, actionsNow)) {
            val raw = base.prevEstimatedPosMs + (elapsedSinceCmd * base.prevSpeed.coerceIn(0.25f, 3.0f)).toLong()
            if (base.prevDurationMs > 0L) raw.coerceIn(0L, base.prevDurationMs) else raw.coerceAtLeast(0L)
        } else {
            base.prevEstimatedPosMs
        }
        return when (base.action) {
            RemoteAction.PAUSE -> stateNow != null && !isActivelyPlayingState(stateNow, actionsNow)
            RemoteAction.PLAY -> isActivelyPlayingState(stateNow, actionsNow)
            RemoteAction.TOGGLE -> stateNow != null && stateNow != base.prevState
            RemoteAction.NEXT -> trackKeyNow != base.prevTrackKey || (posNow <= 2_500L && expectedLinearPos >= 4_000L)
            RemoteAction.PREVIOUS -> trackKeyNow != base.prevTrackKey ||
                posNow + 2_500L < expectedLinearPos ||
                (expectedLinearPos < 4_000L && (pb?.lastPositionUpdateTime ?: -1L) != base.prevUpdateTime && posNow <= 1_500L)
            RemoteAction.SEEK_TO -> {
                val target = base.seekTargetMs ?: return false
                val nearTarget = kotlin.math.abs(posNow - target) <= 4_500L
                val targetDiffersFromLinear = kotlin.math.abs(target - expectedLinearPos) > 4_500L
                nearTarget && (targetDiffersFromLinear || (pb?.lastPositionUpdateTime ?: -1L) != base.prevUpdateTime)
            }
        }
    }

    private fun isCommandStillPending(token: MediaSession.Token): Boolean = synchronized(publishLock) {
        val base = pendingCommandBaseline ?: return@synchronized false
        if (base.token != token) return@synchronized false
        val (pb, meta) = synchronized(sessionLock) {
            val rec = controllerRecords[token]
            rec?.latestState to rec?.latestMeta
        }
        !isCommandConfirmed(base, token, pb, meta, clockElapsedMs())
    }

    private fun forcePublishCurrent() {
        synchronized(publishLock) {
            pendingCommandBaseline = null
            forceNextEmit = true
        }
        publishFromController()
    }

    private fun markCommandBaseline(controller: MediaController, action: RemoteAction, seekTargetMs: Long?) {
        val (pb, meta) = synchronized(sessionLock) {
            val rec = controllerRecords[controller.sessionToken]
            val p = rec?.latestState ?: runCatching { controller.playbackState }.getOrNull()
            val m = rec?.latestMeta ?: runCatching { controller.metadata }.getOrNull()
            p to m
        }
        val elapsedNow = clockElapsedMs()
        val durationMs = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0L) ?: 0L
        val estPos = computeInterpolatedPositionMs(pb, durationMs, elapsedNow)
        val speed = pb?.playbackSpeed?.takeIf { it > 0f && it.isFinite() } ?: 1.0f
        synchronized(publishLock) {
            pendingCommandBaseline = CommandBaseline(
                token = controller.sessionToken,
                action = action,
                seekTargetMs = seekTargetMs?.coerceAtLeast(0L),
                prevState = pb?.state,
                prevUpdateTime = pb?.lastPositionUpdateTime ?: -1L,
                prevEstimatedPosMs = estPos,
                prevDurationMs = durationMs,
                prevSpeed = speed,
                baselineElapsedMs = elapsedNow,
                prevTrackKey = quickTrackKey(meta)
            )
        }
    }

    private fun scheduleCommandFollowUpRefreshes() {
        synchronized(publishLock) {
            commandRefreshJob?.cancel()
            commandRefreshJob = workScope.launch {
                delay(60L)
                if (listening && isActive) refreshNow()
                delay(190L)
                if (listening && isActive) refreshNow()
            }
        }
    }

    private fun selectBestController(controllers: List<MediaController>) {
        val local = controllers.filter { it.packageName != context.packageName && !isRemoteSession(it) }
        val localTokenSet = local.map { it.sessionToken }.toSet()

        val staleCallbacks = mutableListOf<Pair<MediaController, MediaController.Callback>>()
        val newRegistrations = mutableListOf<Pair<MediaController, MediaController.Callback>>()
        var externalPlayingActivity = false

        synchronized(sessionLock) {
            val removedTokens = controllerRecords.keys.filter { it !in localTokenSet }
            for (tok in removedTokens) {
                controllerRecords.remove(tok)?.let { rec ->
                    staleCallbacks += rec.controller to rec.callback
                }
            }

            for (ctrl in local) {
                val tok = ctrl.sessionToken
                val existing = controllerRecords[tok]
                val pb = runCatching { ctrl.playbackState }.getOrNull()
                val meta = runCatching { ctrl.metadata }.getOrNull()
                if (existing == null) {
                        val pbState = pb?.state
                        val seq = if (isActivelyPlayingState(pbState)) ++eventSeqCounter else 0L
                        if (isActivelyPlayingState(pbState)) {
                            externalPlayingActivity = true
                        }
                        val endedAt = if (isEndedState(pb?.state) && seq > 0L && quickTrackKey(meta).isNotEmpty()) {
                            clockElapsedMs()
                        } else {
                            null
                        }
                        val cb = createControllerCallback(ctrl, tok)
                        newRegistrations += ctrl to cb
                        controllerRecords[tok] = ControllerRecord(
                            controller = ctrl,
                            token = tok,
                            callback = cb,
                            latestState = pb,
                            latestMeta = meta,
                            lastActiveSeq = seq,
                            lastSeenRawState = pb?.state,
                            lastSeenTrackKey = quickTrackKey(meta),
                            recentlyEndedAtElapsedMs = endedAt
                        )
                    } else {
                        if (pb != null) {
                            val rawState = pb.state
                            val actions = pb.actions
                            val prevActions = existing.latestState?.actions ?: 0L
                            val becamePlaying = transitionedIntoPlaying(rawState, actions, existing.lastSeenRawState, prevActions)
                            if (becamePlaying ||
                                (rawState != existing.lastSeenRawState && existing.lastSeenRawState != null)
                            ) {
                                existing.lastActiveSeq = ++eventSeqCounter
                            }
                            if (becamePlaying) {
                                externalPlayingActivity = true
                            }
                            updateEndedHoldTimestamp(existing, rawState)
                            existing.lastSeenRawState = rawState
                            existing.latestState = pb
                        }
                        if (meta != null) {
                            val tk = quickTrackKey(meta)
                            if (tk.isEmpty()) {
                                existing.recentlyEndedAtElapsedMs = null
                            } else if (tk != existing.lastSeenTrackKey) {
                                val prevTrackWasNonEmpty = existing.lastSeenTrackKey.isNotEmpty()
                                existing.lastActiveSeq = ++eventSeqCounter
                                existing.lastSeenTrackKey = tk
                                val pbNow = pb ?: existing.latestState
                                if (prevTrackWasNonEmpty && isActivelyPlayingState(pbNow?.state, pbNow?.actions ?: 0L)) {
                                    externalPlayingActivity = true
                                }
                            }
                            existing.latestMeta = meta
                        }
                    }
            }

            orderedLocalTokens = local.map { it.sessionToken }
            activeController = pickBestRecordLocked()?.controller
        }

        staleCallbacks.forEach { (ctrl, cb) -> runCatching { ctrl.unregisterCallback(cb) } }
        newRegistrations.forEach { (ctrl, cb) -> runCatching { ctrl.registerCallback(cb, mainHandler) } }

        if (externalPlayingActivity) {
            onExternalSessionActivity()
        }
        publishFromController()
    }

    private fun createControllerCallback(
        controller: MediaController,
        token: MediaSession.Token
    ): MediaController.Callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            val effectivePb = state ?: runCatching { controller.playbackState }.getOrNull()
            val rawState = effectivePb?.state
            val newActions = effectivePb?.actions ?: 0L
            var shouldSignalActivity = false
            synchronized(sessionLock) {
                val rec = controllerRecords[token] ?: return
                val prevState = rec.lastSeenRawState
                val prevActions = rec.latestState?.actions ?: 0L
                val becamePlaying = transitionedIntoPlaying(rawState, newActions, prevState, prevActions)
                if (becamePlaying || (rawState != prevState && prevState != null)) {
                    rec.lastActiveSeq = ++eventSeqCounter
                }
                updateEndedHoldTimestamp(rec, rawState)
                rec.lastSeenRawState = rawState
                rec.latestState = effectivePb
                val prevToken = activeController?.sessionToken
                activeController = pickBestRecordLocked()?.controller
                val activeChangedToPlaying = activeController?.sessionToken != prevToken &&
                    isActivelyPlayingState(rawState, newActions)
                shouldSignalActivity = becamePlaying || activeChangedToPlaying
            }
            if (shouldSignalActivity) {
                onExternalSessionActivity()
            }
            publishFromController()
        }

        override fun onMetadataChanged(metadata: MediaMetadata?) {
            val effectiveMeta = metadata ?: runCatching { controller.metadata }.getOrNull()
            synchronized(sessionLock) {
                val rec = controllerRecords[token] ?: return
                val tk = quickTrackKey(effectiveMeta)
                if (tk.isEmpty()) {
                    rec.recentlyEndedAtElapsedMs = null
                } else if (tk != rec.lastSeenTrackKey) {
                    rec.lastActiveSeq = ++eventSeqCounter
                    rec.lastSeenTrackKey = tk
                }
                rec.latestMeta = effectiveMeta
                activeController = pickBestRecordLocked()?.controller
            }
            publishFromController()
        }

        override fun onAudioInfoChanged(info: MediaController.PlaybackInfo) {
            if (info.playbackType == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE) {
                val removed = synchronized(sessionLock) {
                    orderedLocalTokens = orderedLocalTokens.filter { it != token }
                    val rec = controllerRecords.remove(token)
                    activeController = pickBestRecordLocked()?.controller
                    rec
                }
                removed?.let { runCatching { it.controller.unregisterCallback(it.callback) } }
                publishFromController()
            }
        }

        override fun onSessionDestroyed() {
            val removed = synchronized(sessionLock) {
                orderedLocalTokens = orderedLocalTokens.filter { it != token }
                val rec = controllerRecords.remove(token)
                activeController = pickBestRecordLocked()?.controller
                rec
            }
            removed?.let { runCatching { it.controller.unregisterCallback(it.callback) } }
            publishFromController()
        }
    }

    private fun transitionedIntoPlaying(
        rawState: Int?,
        actions: Long,
        prevRawState: Int?,
        prevActions: Long
    ): Boolean =
        isActivelyPlayingState(rawState, actions) && !isActivelyPlayingState(prevRawState, prevActions)

    private fun pickBestRecordLocked(): ControllerRecord? {
        val nowElapsed = clockElapsedMs()
        var best: ControllerRecord? = null
        var bestScore = Int.MIN_VALUE
        var bestSeq = Long.MIN_VALUE
        var bestUpdateTime = Long.MIN_VALUE
        var bestHasMeta = -1
        var bestOrderBonus = Int.MIN_VALUE

        orderedLocalTokens.forEachIndexed { idx, tok ->
            val rec = controllerRecords[tok] ?: return@forEachIndexed
            val pb = rec.latestState
            val hasMeta = if (quickTrackKey(rec.latestMeta).isNotEmpty()) 1 else 0
            val endedAt = rec.recentlyEndedAtElapsedMs
            val heldEnded = hasMeta == 1 &&
                isEndedState(pb?.state) &&
                endedAt != null &&
                (nowElapsed - endedAt) in 0L..IDLE_SESSION_HOLD_MS
            val stateScore = scoreController(pb?.state, heldEnded)
            val seq = rec.lastActiveSeq
            val updateTime = pb?.lastPositionUpdateTime?.coerceAtLeast(0L) ?: 0L
            val orderBonus = -idx

            val wins = best == null ||
                stateScore != bestScore && stateScore > bestScore ||
                (stateScore == bestScore && seq != bestSeq && seq > bestSeq) ||
                (stateScore == bestScore && seq == bestSeq && updateTime != bestUpdateTime && updateTime > bestUpdateTime) ||
                (stateScore == bestScore && seq == bestSeq && updateTime == bestUpdateTime && hasMeta != bestHasMeta && hasMeta > bestHasMeta) ||
                (stateScore == bestScore && seq == bestSeq && updateTime == bestUpdateTime && hasMeta == bestHasMeta && orderBonus > bestOrderBonus)

            if (wins) {
                best = rec
                bestScore = stateScore
                bestSeq = seq
                bestUpdateTime = updateTime
                bestHasMeta = hasMeta
                bestOrderBonus = orderBonus
            }
        }
        return best
    }

    private fun isRemoteSession(controller: MediaController): Boolean {
        val playbackType = runCatching { controller.playbackInfo?.playbackType }.getOrNull()
        if (playbackType == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE) return true
        val pkg = controller.packageName
        if (pkg == "com.google.android.gms" && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val tag = runCatching { controller.tag }.getOrNull().orEmpty()
            if (tag.contains("cast_rcn", ignoreCase = true) || tag.contains("cast", ignoreCase = true)) {
                return true
            }
        }
        return false
    }

    private fun updateEndedHoldTimestamp(rec: ControllerRecord, rawState: Int?) {
        if (isActivelyPlayingState(rawState) || rawState == PlaybackState.STATE_PAUSED) {
            rec.recentlyEndedAtElapsedMs = null
        } else if (isEndedState(rawState)) {
            val prevWasRelevant = isActivelyPlayingState(rec.lastSeenRawState) ||
                rec.lastSeenRawState == PlaybackState.STATE_PAUSED ||
                rec.lastActiveSeq > 0L
            if (prevWasRelevant && quickTrackKey(rec.latestMeta).isNotEmpty()) {
                if (rec.recentlyEndedAtElapsedMs == null) {
                    rec.recentlyEndedAtElapsedMs = clockElapsedMs()
                }
            } else {
                rec.recentlyEndedAtElapsedMs = null
            }
        } else {
            rec.recentlyEndedAtElapsedMs = null
        }
    }

    private fun isEndedState(state: Int?): Boolean =
        state == PlaybackState.STATE_NONE || state == PlaybackState.STATE_STOPPED

    private fun isActivelyPlayingState(state: Int?): Boolean = when (state) {
        PlaybackState.STATE_PLAYING,
        PlaybackState.STATE_BUFFERING,
        PlaybackState.STATE_FAST_FORWARDING,
        PlaybackState.STATE_REWINDING,
        PlaybackState.STATE_SKIPPING_TO_NEXT,
        PlaybackState.STATE_SKIPPING_TO_PREVIOUS -> true
        else -> false
    }

    private fun scoreController(state: Int?, heldEnded: Boolean = false): Int = when {
        state == PlaybackState.STATE_PLAYING -> 6
        state == PlaybackState.STATE_BUFFERING ||
            state == PlaybackState.STATE_FAST_FORWARDING ||
            state == PlaybackState.STATE_REWINDING ||
            state == PlaybackState.STATE_SKIPPING_TO_NEXT ||
            state == PlaybackState.STATE_SKIPPING_TO_PREVIOUS -> 5
        heldEnded -> 4
        state == PlaybackState.STATE_PAUSED -> 3
        state == PlaybackState.STATE_STOPPED || state == PlaybackState.STATE_CONNECTING -> 2
        else -> 1
    }

    private fun quickTrackKey(meta: MediaMetadata?): String {
        if (meta == null) return ""
        val t = readMetadataText(meta, MediaMetadata.METADATA_KEY_TITLE)
            ?: readMetadataText(meta, MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?: ""
        val a = readMetadataText(meta, MediaMetadata.METADATA_KEY_ARTIST)
            ?: readMetadataText(meta, MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: ""
        val d = meta.getLong(MediaMetadata.METADATA_KEY_DURATION)
        val u = readMetadataText(meta, MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI)
            ?: readMetadataText(meta, MediaMetadata.METADATA_KEY_ART_URI)
            ?: readMetadataText(meta, MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
            ?: ""
        return if (t.isEmpty() && a.isEmpty() && d <= 0L && u.isEmpty()) "" else "$t|$a|$d|$u"
    }

    fun metadataLyricsFor(nowPlaying: NowPlayingPayload): LyricsPayload? {
        val key = LrcParser.trackIdentityKey(nowPlaying)
        val cached = latestMetaLyricsPair
        return if (cached != null && cached.first == key) cached.second else null
    }

    internal fun publishFromController() {
        val initData = synchronized(publishLock) {
            val gen = publishGeneration.incrementAndGet()
            publishJob?.cancel()
            val snapshot = synchronized(sessionLock) {
                val c = activeController ?: return@synchronized null
                val rec = controllerRecords[c.sessionToken]
                val meta = rec?.latestMeta ?: runCatching { c.metadata }.getOrNull()
                val pb = rec?.latestState ?: runCatching { c.playbackState }.getOrNull()
                Triple(c, meta, pb)
            }
            if (snapshot == null) {
                artFetchJob?.cancel()
                artFetchJob = null
                activeHttpArtTarget = null
                latestMetaLyricsPair = null
                if (lastEmittedCoreKey != null || lastEmittedPayload != null) {
                    lastEmittedCoreKey = null
                    lastEmittedPayload = null
                    lastEmittedArtHash = null
                    lastEmittedPbState = null
                    lastEmittedPbUpdateTimeMs = Long.MIN_VALUE
                    cachedRawArtFingerprint = null
                    cachedArtHash = null
                    cachedArtBytes = null
                    onMetadataUpdated(null, null)
                }
                return
            }
            Triple(
                gen,
                snapshot,
                Triple(cachedRawArtFingerprint, cachedArtHash, cachedArtBytes)
            )
        }

        val (gen, snapshot, cachedSnapshot) = initData
        val (c, meta, pb) = snapshot
        val token = c.sessionToken
        val pkg = c.packageName

        val launchedJob = workScope.launch {
            if (!isActive || publishGeneration.get() != gen) return@launch
            val notifFallback = WaveBridgeNotificationListener.findMediaFallback(context, pkg)

            val metaTitle = readMetadataText(meta, MediaMetadata.METADATA_KEY_TITLE)
                ?: readMetadataText(meta, MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            val title = metaTitle ?: notifFallback?.title ?: ""
            val artist = readMetadataText(meta, MediaMetadata.METADATA_KEY_ARTIST)
                ?: readMetadataText(meta, MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                ?: readMetadataText(meta, MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
                ?: readMetadataText(meta, MediaMetadata.METADATA_KEY_AUTHOR)
                ?: notifFallback?.artist
                ?: ""
            val album = readMetadataText(meta, MediaMetadata.METADATA_KEY_ALBUM) ?: ""
            val durationMs = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0L) ?: 0L

            val elapsedNow = clockElapsedMs()
            val pbState = pb?.state
            val pbUpdateTimeMs = pb?.lastPositionUpdateTime ?: 0L
            val posMs = computeInterpolatedPositionMs(pb, durationMs, elapsedNow)
            val isPlaying = pbState == PlaybackState.STATE_PLAYING
            val speed = pb?.playbackSpeed?.takeIf { it > 0f && it.isFinite() } ?: 1.0f
            val actions = pb?.actions ?: 0L

            val embeddedPrimaryBitmap = extractEmbeddedPrimaryBitmap(meta)
            val embeddedDisplayIcon = extractEmbeddedDisplayIcon(meta)
            val candidateUris = extractArtworkUris(meta)
            val httpArtUri = candidateUris.firstOrNull { isHttpUrl(it) }

            var cachedUriArt: CachedUriArt? = null
            for (u in candidateUris) {
                val hit = uriArtCache[u]
                if (hit != null) {
                    cachedUriArt = hit
                    break
                }
            }

            val notifTitle = notifFallback?.title
            val notifMatchesMeta = metaTitle == null ||
                notifTitle == null ||
                notifFallback?.isMediaStyle == true ||
                notifTitle.equals(metaTitle, ignoreCase = true) ||
                notifTitle.contains(metaTitle, ignoreCase = true) ||
                metaTitle.contains(notifTitle, ignoreCase = true)
            val safeNotifIcon = if (notifMatchesMeta) notifFallback?.largeIcon else null

            val rawLocalBitmap: Bitmap? = if (cachedUriArt != null) {
                null
            } else {
                embeddedPrimaryBitmap
                    ?: extractLocalUriBitmap(candidateUris)
                    ?: embeddedDisplayIcon
                    ?: safeNotifIcon
            }

            if (!isActive || publishGeneration.get() != gen) return@launch

            val (prevCachedFp, _, prevCachedBytes) = cachedSnapshot
            var artW = cachedUriArt?.width ?: (rawLocalBitmap?.width ?: 0)
            var artH = cachedUriArt?.height ?: (rawLocalBitmap?.height ?: 0)

            var computedFp: String? = null
            var computedHash: String? = null
            var computedBytes: ByteArray? = null
            var hasResolvedLocalArt = false
            var reusedCachedArt = false

            if (cachedUriArt != null) {
                hasResolvedLocalArt = true
                computedFp = "uri:${cachedUriArt.uri}"
                computedHash = cachedUriArt.hash
                computedBytes = cachedUriArt.jpegBytes
            } else if (rawLocalBitmap != null) {
                val fp = computeBitmapFingerprint(rawLocalBitmap, pkg)
                if (fp == prevCachedFp && prevCachedBytes != null) {
                    hasResolvedLocalArt = true
                    reusedCachedArt = true
                    computedFp = fp
                } else {
                    val encoded = encodeScaledJpeg(rawLocalBitmap)
                    if (encoded != null) {
                        hasResolvedLocalArt = true
                        computedFp = fp
                        computedHash = sha256Short(encoded)
                        computedBytes = encoded
                    }
                }
            }

            if (!hasResolvedLocalArt) {
                artW = 0
                artH = 0
            }

            val mediaKind = MediaKindDetector.detect(pkg, artW, artH, durationMs)
            val appLabel = runCatching {
                val pm = context.packageManager
                val info = pm.getApplicationInfo(pkg, 0)
                pm.getApplicationLabel(info).toString()
            }.getOrDefault(pkg)

            val activeStillMatches = synchronized(sessionLock) { activeController?.sessionToken == token }
            if (!activeStillMatches || !isActive || publishGeneration.get() != gen) return@launch

            synchronized(publishLock) {
                if (publishGeneration.get() != gen || !isActive || !listening) return@launch
                val tokenMatches = synchronized(sessionLock) { activeController?.sessionToken == token }
                if (!tokenMatches) return@launch

                var newlyCompressedBytes: ByteArray? = null
                if (cachedUriArt != null) {
                    val fp = computedFp
                    if (fp != cachedRawArtFingerprint || cachedArtBytes == null || lastEmittedArtHash != computedHash) {
                        cachedRawArtFingerprint = fp
                        cachedArtHash = computedHash
                        cachedArtBytes = computedBytes
                        newlyCompressedBytes = computedBytes
                    }
                } else if (hasResolvedLocalArt) {
                    if (!reusedCachedArt || cachedRawArtFingerprint != computedFp || cachedArtBytes == null) {
                        if (computedBytes != null) {
                            cachedRawArtFingerprint = computedFp
                            cachedArtHash = computedHash
                            cachedArtBytes = computedBytes
                            newlyCompressedBytes = computedBytes
                        }
                    }
                } else {
                    cachedRawArtFingerprint = null
                    cachedArtHash = null
                    cachedArtBytes = null
                }

                val currentHash = cachedArtHash
                val payload = NowPlayingPayload(
                    title = title,
                    artist = artist,
                    album = album,
                    packageName = pkg,
                    appLabel = appLabel,
                    mediaKind = mediaKind,
                    isPlaying = isPlaying,
                    positionMs = posMs,
                    durationMs = durationMs,
                    playbackSpeed = speed,
                    updatedAtRealtimeMs = elapsedNow,
                    artworkHash = currentHash,
                    supportsSeek = (actions and PlaybackState.ACTION_SEEK_TO) != 0L,
                    supportsNext = (actions and PlaybackState.ACTION_SKIP_TO_NEXT) != 0L,
                    supportsPrevious = (actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0L
                )

                val coreKey = "${payload.packageName}|${payload.mediaKind}|${payload.appLabel}|" +
                    "${payload.title}|${payload.artist}|${payload.album}|${payload.durationMs}|" +
                    "${payload.playbackSpeed}|${payload.supportsSeek}|${payload.supportsNext}|${payload.supportsPrevious}|" +
                    "${payload.isPlaying}|${payload.artworkHash}"

                val prev = lastEmittedPayload
                val projectedPrevPosMs = prev?.let { p ->
                    if (p.isPlaying && p.updatedAtRealtimeMs > 0L && elapsedNow > p.updatedAtRealtimeMs) {
                        val adv = ((elapsedNow - p.updatedAtRealtimeMs) * p.playbackSpeed.coerceAtLeast(0.1f)).toLong()
                        val raw = p.positionMs + adv
                        if (p.durationMs > 0L) raw.coerceIn(0L, p.durationMs) else raw.coerceAtLeast(0L)
                    } else {
                        p.positionMs
                    }
                }
                val jumpedBackward = prev != null && (
                    posMs < prev.positionMs ||
                        (projectedPrevPosMs != null && posMs + 250L < projectedPrevPosMs) ||
                        (posMs == 0L && (projectedPrevPosMs ?: 0L) > 150L)
                    )
                val jumpedForward = projectedPrevPosMs != null && posMs > projectedPrevPosMs + 800L
                val leftBuffering = lastEmittedPbState == PlaybackState.STATE_BUFFERING &&
                    pbState == PlaybackState.STATE_PLAYING
                val pbTimestampChanged = pbUpdateTimeMs > 0L && pbUpdateTimeMs != lastEmittedPbUpdateTimeMs
                val correctedDrift = (leftBuffering || pbTimestampChanged) &&
                    projectedPrevPosMs != null &&
                    kotlin.math.abs(posMs - projectedPrevPosMs) >= POSITION_DRIFT_SYNC_THRESHOLD_MS
                val activeBaseline = pendingCommandBaseline
                val trackKeyNow = quickTrackKey(meta)
                if (activeBaseline != null &&
                    activeBaseline.action == RemoteAction.SEEK_TO &&
                    activeBaseline.token == token &&
                    trackKeyNow != activeBaseline.prevTrackKey
                ) {
                    pendingCommandBaseline = null
                    commandFallbackJob?.cancel()
                }
                val currentBaseline = pendingCommandBaseline
                val commandObservedNewState = currentBaseline?.let { base ->
                    isCommandConfirmed(base, token, pb, meta, elapsedNow)
                } ?: false
                if (commandObservedNewState) {
                    val rescuedByFallback = currentBaseline?.fallbackDispatched == true
                    pendingCommandBaseline = null
                    if (!rescuedByFallback) {
                        resetBridgeFailures(pkg)
                    }
                    commandFallbackJob?.cancel()
                }
                val suppressPendingSeekIntermediate = currentBaseline != null &&
                    currentBaseline.action == RemoteAction.SEEK_TO &&
                    currentBaseline.token == token &&
                    trackKeyNow == currentBaseline.prevTrackKey &&
                    !commandObservedNewState
                val mustEmitForRevert = forceNextEmit
                forceNextEmit = false

                if (mustEmitForRevert ||
                    (!suppressPendingSeekIntermediate && (
                        coreKey != lastEmittedCoreKey ||
                            newlyCompressedBytes != null ||
                            jumpedBackward ||
                            jumpedForward ||
                            leftBuffering ||
                            correctedDrift ||
                            commandObservedNewState
                        ))
                ) {
                    lastEmittedCoreKey = coreKey
                    lastEmittedPayload = payload
                    lastEmittedArtHash = payload.artworkHash
                    lastEmittedPbState = pbState
                    lastEmittedPbUpdateTimeMs = pbUpdateTimeMs
                    val lyricsKey = LrcParser.trackIdentityKey(payload)
                    if (latestMetaLyricsPair?.first != lyricsKey) {
                        val notifExtras = WaveBridgeNotificationListener.findLatestExtras(pkg)
                        latestMetaLyricsPair = lyricsKey to LyricsMetadataExtractor.extract(lyricsKey, meta, notifExtras)
                    }
                    onMetadataUpdated(payload, newlyCompressedBytes ?: cachedArtBytes)
                }

                if (httpArtUri != null &&
                    embeddedPrimaryBitmap == null &&
                    cachedUriArt == null &&
                    !isUriInFailureCooldown(httpArtUri, elapsedNow)
                ) {
                    ensureHttpArtFetchLocked(token, httpArtUri)
                } else if (httpArtUri == null) {
                    artFetchJob?.cancel()
                    artFetchJob = null
                    activeHttpArtTarget = null
                }
            }
        }
        synchronized(publishLock) {
            if (publishGeneration.get() == gen) {
                publishJob = launchedJob
            } else {
                launchedJob.cancel()
            }
        }
    }

    private fun ensureHttpArtFetchLocked(token: MediaSession.Token, uriStr: String) {
        val currentTarget = activeHttpArtTarget
        if (currentTarget == (token to uriStr) && artFetchJob?.isActive == true) {
            return
        }
        artFetchJob?.cancel()
        activeHttpArtTarget = token to uriStr
        val fetchJob = workScope.launch {
            var encoded: ByteArray? = null
            var bmpW = 0
            var bmpH = 0
            val maxAttempts = 1 + httpRetryDelaysMs.size
            for (attempt in 0 until maxAttempts) {
                if (!isActive || activeHttpArtTarget != (token to uriStr)) return@launch
                if (attempt > 0) {
                    val waitMs = httpRetryDelaysMs.getOrElse(attempt - 1) { 0L }
                    if (waitMs > 0L) delay(waitMs)
                    if (!isActive || activeHttpArtTarget != (token to uriStr)) return@launch
                }
                val rawBytes = runCatching {
                    httpFetcher?.invoke(uriStr) ?: defaultFetchHttpBytes(uriStr)
                }.getOrNull()
                val bmp = rawBytes?.let { decodeSampledBitmap(it, 512) }
                if (bmp != null) {
                    bmpW = bmp.width
                    bmpH = bmp.height
                    encoded = try {
                        encodeScaledJpeg(bmp)
                    } finally {
                        bmp.recycle()
                    }
                    if (encoded != null && bmpW > 0 && bmpH > 0) {
                        break
                    }
                }
            }
            val validEncoded = encoded
            if (validEncoded != null && bmpW > 0 && bmpH > 0) {
                failedUriCooldownUntilMs.remove(uriStr)
                uriArtCache[uriStr] = CachedUriArt(
                    uri = uriStr,
                    jpegBytes = validEncoded,
                    hash = sha256Short(validEncoded),
                    width = bmpW,
                    height = bmpH
                )
                val shouldPublish = synchronized(publishLock) {
                    listening && isActive && activeHttpArtTarget == (token to uriStr) &&
                        synchronized(sessionLock) { activeController?.sessionToken == token }
                }
                if (shouldPublish) {
                    publishFromController()
                }
            } else {
                failedUriCooldownUntilMs[uriStr] = clockElapsedMs() + FAILED_URI_COOLDOWN_MS
            }
        }
        if (activeHttpArtTarget == (token to uriStr)) {
            artFetchJob = fetchJob
        } else {
            fetchJob.cancel()
        }
    }

    private fun readMetadataText(meta: MediaMetadata?, key: String): String? {
        if (meta == null) return null
        val s = meta.getString(key)?.trim()
        if (!s.isNullOrEmpty()) return s
        return meta.getText(key)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun extractEmbeddedPrimaryBitmap(meta: MediaMetadata?): Bitmap? {
        if (meta == null) return null
        meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)?.takeIf { isValidBitmap(it) }?.let { return it }
        meta.getBitmap(MediaMetadata.METADATA_KEY_ART)?.takeIf { isValidBitmap(it) }?.let { return it }
        return null
    }

    private fun extractEmbeddedDisplayIcon(meta: MediaMetadata?): Bitmap? =
        meta?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)?.takeIf { isValidBitmap(it) }

    private fun extractArtworkUris(meta: MediaMetadata?): List<String> {
        if (meta == null) return emptyList()
        return listOfNotNull(
            readMetadataText(meta, MediaMetadata.METADATA_KEY_ALBUM_ART_URI),
            readMetadataText(meta, MediaMetadata.METADATA_KEY_ART_URI),
            readMetadataText(meta, MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI)
        ).distinct()
    }

    private fun extractLocalUriBitmap(uris: List<String>): Bitmap? {
        for (uriStr in uris) {
            if (isHttpUrl(uriStr)) continue
            val bytes = runCatching {
                context.contentResolver.openInputStream(Uri.parse(uriStr))?.use { stream ->
                    readStreamCapped(stream, MAX_ARTWORK_DOWNLOAD_BYTES)
                }
            }.getOrNull() ?: continue
            decodeSampledBitmap(bytes, 512)?.let { return it }
        }
        return null
    }

    private fun isHttpUrl(uriStr: String): Boolean =
        uriStr.startsWith("http://", ignoreCase = true) || uriStr.startsWith("https://", ignoreCase = true)

    private fun defaultFetchHttpBytes(uriStr: String): ByteArray? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(uriStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = HTTP_CONNECT_TIMEOUT_MS
                readTimeout = HTTP_READ_TIMEOUT_MS
                instanceFollowRedirects = true
                requestMethod = "GET"
                setRequestProperty("User-Agent", ARTWORK_USER_AGENT)
            }
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.use { stream -> readStreamCapped(stream, MAX_ARTWORK_DOWNLOAD_BYTES) }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun readStreamCapped(stream: InputStream, maxBytes: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val read = stream.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) return null
            out.write(buf, 0, read)
        }
        return out.toByteArray().takeIf { it.isNotEmpty() }
    }

    private fun computeBitmapFingerprint(bmp: Bitmap, pkg: String): String {
        val sb = StringBuilder(pkg).append(':').append(bmp.width).append('x').append(bmp.height)
        val w = bmp.width
        val h = bmp.height
        if (w > 0 && h > 0) {
            for (gx in 1..3) {
                for (gy in 1..3) {
                    val px = bmp.getPixel((w * gx) / 4, (h * gy) / 4)
                    sb.append(':').append(px)
                }
            }
        }
        return sb.toString()
    }

    private fun encodeScaledJpeg(src: Bitmap): ByteArray? = runCatching {
        val (tw, th) = MediaKindDetector.fitInsideBox(src.width, src.height, 512)
        val scaled = if (tw != src.width || th != src.height) {
            Bitmap.createScaledBitmap(src, tw, th, true)
        } else {
            src
        }
        ByteArrayOutputStream().use { bos ->
            scaled.compress(Bitmap.CompressFormat.JPEG, 82, bos)
            if (scaled !== src) scaled.recycle()
            bos.toByteArray()
        }
    }.getOrNull()

    private fun sha256Short(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.take(12).joinToString("") { "%02x".format(it) }
    }

    private fun isValidBitmap(bmp: Bitmap?): Boolean =
        bmp != null && !bmp.isRecycled && bmp.width > 0 && bmp.height > 0

    internal fun pinPackageForBridgeForTest(pkg: String) {
        if (pkg.isBlank()) return
        synchronized(bridgePackageStates) {
            bridgePackageStates[pkg] = BridgePackageState(0, clockElapsedMs() + BRIDGE_PIN_TTL_MS)
        }
    }

    internal fun isBridgePinnedForTest(pkg: String): Boolean =
        pkg.isNotBlank() && isBridgeActive(pkg, clockElapsedMs())

    private fun isBridgeActive(pkg: String, nowElapsedMs: Long): Boolean = synchronized(bridgePackageStates) {
        val state = bridgePackageStates[pkg] ?: return@synchronized false
        if (state.bridgeUntilElapsedMs <= 0L) return@synchronized false
        if (nowElapsedMs >= state.bridgeUntilElapsedMs) {
            bridgePackageStates.remove(pkg)
            return@synchronized false
        }
        true
    }

    private fun resetBridgeFailures(pkg: String) {
        if (pkg.isEmpty()) return
        val now = clockElapsedMs()
        synchronized(bridgePackageStates) {
            val prev = bridgePackageStates[pkg] ?: return
            if (prev.bridgeUntilElapsedMs > now) {
                if (prev.consecutiveFailures != 0) {
                    bridgePackageStates[pkg] = prev.copy(consecutiveFailures = 0)
                }
            } else {
                bridgePackageStates.remove(pkg)
            }
        }
    }

    private fun recordBridgeTimeoutFailure(pkg: String) {
        val now = clockElapsedMs()
        synchronized(bridgePackageStates) {
            val prev = bridgePackageStates[pkg]
            val baseFailures = if (prev != null && prev.bridgeUntilElapsedMs > 0L && now >= prev.bridgeUntilElapsedMs) {
                0
            } else {
                prev?.consecutiveFailures ?: 0
            }
            val nextFailures = baseFailures + 1
            bridgePackageStates[pkg] = if (nextFailures >= BRIDGE_FAILURE_THRESHOLD) {
                BridgePackageState(consecutiveFailures = 0, bridgeUntilElapsedMs = now + BRIDGE_PIN_TTL_MS)
            } else {
                BridgePackageState(consecutiveFailures = nextFailures, bridgeUntilElapsedMs = 0L)
            }
        }
    }

    companion object {
        private const val TAG = "ActiveMediaMonitor"
        private const val DEFAULT_COMMAND_VERIFY_DELAY_MS = 180L
        private const val BRIDGE_FAILURE_THRESHOLD = 2
        internal const val BRIDGE_PIN_TTL_MS = 5 * 60_000L
        private const val IDLE_SESSION_HOLD_MS = 180_000L
        private const val POSITION_DRIFT_SYNC_THRESHOLD_MS = 120L
        private const val FAILED_URI_COOLDOWN_MS = 30_000L
        private const val HTTP_CONNECT_TIMEOUT_MS = 4_500
        private const val HTTP_READ_TIMEOUT_MS = 6_000
        private const val ARTWORK_USER_AGENT = "WaveBridge/1.0 (Android)"
        private const val MAX_ARTWORK_DOWNLOAD_BYTES = 4 * 1024 * 1024

        internal fun computeInterpolatedPositionMs(
            pb: PlaybackState?,
            durationMs: Long,
            elapsedNowMs: Long
        ): Long {
            if (pb == null || pb.position < 0L) return 0L
            val basePos = pb.position
            val speed = pb.playbackSpeed.takeIf { it > 0f && it.isFinite() } ?: 1.0f
            val raw = if (pb.state == PlaybackState.STATE_PLAYING &&
                pb.lastPositionUpdateTime > 0L &&
                elapsedNowMs > pb.lastPositionUpdateTime
            ) {
                val deltaMs = elapsedNowMs - pb.lastPositionUpdateTime
                basePos + (deltaMs * speed).toLong()
            } else {
                basePos
            }
            return if (durationMs > 0L) raw.coerceIn(0L, durationMs) else raw.coerceAtLeast(0L)
        }

        internal fun decodeSampledBitmap(bytes: ByteArray, maxDim: Int = 512): Bitmap? {
            if (bytes.isEmpty()) return null
            return runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                val w = bounds.outWidth
                val h = bounds.outHeight
                if (w <= 0 || h <= 0) return null
                var inSampleSize = 1
                while ((w / inSampleSize) > maxDim * 2 || (h / inSampleSize) > maxDim * 2) {
                    inSampleSize *= 2
                }
                val opts = BitmapFactory.Options().apply {
                    this.inSampleSize = inSampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            }.getOrNull()
        }
    }
}
