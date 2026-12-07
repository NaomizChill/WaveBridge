package com.ilya.tvstream.sender.shizuku

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import androidx.annotation.Keep
import java.io.DataOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import org.lsposed.hiddenapibypass.HiddenApiBypass

/**
 * Shizuku privileged UserService running as `com.android.shell` (UID 2000).
 * Serializes start, stop, and process-death cleanup under [lifecycleLock] so AudioPolicy mute is not left active.
 */
@Keep
class ShizukuAudioUserService() : IShizukuAudioService.Stub() {

    private var injectedContext: Context? = null
    private var onProcessExit: () -> Unit = { exitProcess(0) }

    @Suppress("unused")
    constructor(context: Context) : this() {
        injectedContext = context
    }

    internal constructor(context: Context, onProcessExit: () -> Unit) : this(context) {
        this.onProcessExit = onProcessExit
    }

    private val lifecycleLock = Any()
    private val capturing = AtomicBoolean(false)
    private var captureThread: Thread? = null
    @Volatile private var activeAudioRecord: AudioRecord? = null
    private var audioPolicyObj: Any? = null
    private var audioManagerObj: AudioManager? = null
    private var activeDeathToken: IBinder? = null
    private var activeDeathRecipient: IBinder.DeathRecipient? = null
    private var registeredClientToken: IBinder? = null
    private var registeredClientRecipient: IBinder.DeathRecipient? = null

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { HiddenApiBypass.addHiddenApiExemptions("L") }
        }
    }

    override fun registerClientToken(clientToken: IBinder?) {
        val callingIdent = Binder.clearCallingIdentity()
        try {
            synchronized(lifecycleLock) {
                val oldTok = registeredClientToken
                val oldRec = registeredClientRecipient
                if (oldTok != null && oldRec != null) {
                    runCatching { oldTok.unlinkToDeath(oldRec, 0) }
                }
                registeredClientToken = null
                registeredClientRecipient = null

                if (clientToken != null) {
                    val rec = IBinder.DeathRecipient { onClientProcessDied() }
                    runCatching {
                        clientToken.linkToDeath(rec, 0)
                        registeredClientToken = clientToken
                        registeredClientRecipient = rec
                    }
                }
            }
        } finally {
            Binder.restoreCallingIdentity(callingIdent)
        }
    }

    internal fun onClientProcessDiedForTest() {
        onClientProcessDied()
    }

    private fun onClientProcessDied() {
        destroy()
    }

    @SuppressLint("WrongConstant")
    override fun startCaptureLoopback(
        sampleRateHz: Int,
        writeFd: ParcelFileDescriptor,
        deathToken: IBinder?
    ): String {
        val callingIdent = Binder.clearCallingIdentity()
        try {
            stopCaptureInternalLocked()

            synchronized(lifecycleLock) {
                val shellContext = resolveShellContext()
                if (shellContext == null) {
                    writeFd.closeQuietly()
                    return "ERROR: Failed to obtain com.android.shell context"
                }

                val audioManager = shellContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                if (audioManager == null) {
                    writeFd.closeQuietly()
                    return "ERROR: AudioManager unavailable"
                }
                audioManagerObj = audioManager

                if (deathToken != null) {
                    val recipient = IBinder.DeathRecipient { destroy() }
                    runCatching {
                        deathToken.linkToDeath(recipient, 0)
                        activeDeathToken = deathToken
                        activeDeathRecipient = recipient
                    }
                }

                val mixResult = tryRegisterLoopbackAudioPolicy(shellContext, audioManager, sampleRateHz)
                val audioRecord = mixResult.record
                if (audioRecord == null) {
                    writeFd.closeQuietly()
                    return "SHIZUKU_FALLBACK: ${mixResult.error}"
                }

                activeAudioRecord = audioRecord
                capturing.set(true)
                captureThread = thread(name = "ShizukuAudioLoopback", priority = Thread.MAX_PRIORITY) {
                    runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
                    val chunkBytes = (sampleRateHz / 100) * 2 * 2
                    val buffer = ByteArray(chunkBytes)
                    DataOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(writeFd)).use { out ->
                        try {
                            audioRecord.startRecording()
                            while (capturing.get()) {
                                val read = audioRecord.read(buffer, 0, buffer.size)
                                if (read > 0) {
                                    out.writeInt(read)
                                    out.write(buffer, 0, read)
                                    out.flush()
                                } else if (read < 0) {
                                    break
                                }
                            }
                        } catch (_: Throwable) {
                        } finally {
                            stopCaptureInternal()
                        }
                    }
                }
                return "OK"
            }
        } finally {
            Binder.restoreCallingIdentity(callingIdent)
        }
    }

    private data class PolicySetupResult(val record: AudioRecord?, val error: String?)

    @SuppressLint("PrivateApi", "MissingPermission")
    private fun tryRegisterLoopbackAudioPolicy(
        context: Context,
        audioManager: AudioManager,
        sampleRateHz: Int
    ): PolicySetupResult {
        return try {
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRateHz)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()

            val attrMedia = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
            val attrGame = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).build()
            val attrUnknown = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_UNKNOWN).build()

            val mixingRuleClass = Class.forName("android.media.audiopolicy.AudioMixingRule")
            val mixingRuleBuilderClass = Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder")
            val ruleBuilder = mixingRuleBuilderClass.getDeclaredConstructor().newInstance()
            val ruleMatchUid = mixingRuleClass.getField("RULE_MATCH_ATTRIBUTE_USAGE").getInt(null)
            val addRuleMethod = mixingRuleBuilderClass.getMethod("addRule", AudioAttributes::class.java, Int::class.javaPrimitiveType)
            addRuleMethod.invoke(ruleBuilder, attrMedia, ruleMatchUid)
            addRuleMethod.invoke(ruleBuilder, attrGame, ruleMatchUid)
            addRuleMethod.invoke(ruleBuilder, attrUnknown, ruleMatchUid)
            runCatching {
                val allowPriv = mixingRuleBuilderClass.getMethod("allowPrivilegedMediaPlaybackCapture", Boolean::class.javaPrimitiveType)
                allowPriv.invoke(ruleBuilder, true)
            }
            val mixingRule = mixingRuleBuilderClass.getMethod("build").invoke(ruleBuilder)

            val audioMixClass = Class.forName("android.media.audiopolicy.AudioMix")
            val audioMixBuilderClass = Class.forName("android.media.audiopolicy.AudioMix\$Builder")
            val mixBuilder = audioMixBuilderClass.getConstructor(mixingRuleClass).newInstance(mixingRule)
            val routeLoopback = audioMixClass.getField("ROUTE_FLAG_LOOP_BACK").getInt(null)
            audioMixBuilderClass.getMethod("setFormat", AudioFormat::class.java).invoke(mixBuilder, format)
            audioMixBuilderClass.getMethod("setRouteFlags", Int::class.javaPrimitiveType).invoke(mixBuilder, routeLoopback)
            val audioMix = audioMixBuilderClass.getMethod("build").invoke(mixBuilder)

            val policyContext: Context? = if (context.packageName == "com.android.shell") context else null
            val policyBuilderClass = Class.forName("android.media.audiopolicy.AudioPolicy\$Builder")
            val policyBuilder = policyBuilderClass.getConstructor(Context::class.java).newInstance(policyContext)
            val targetLooper = Looper.getMainLooper() ?: Looper.myLooper()
            if (targetLooper != null) {
                runCatching {
                    policyBuilderClass.getMethod("setLooper", Looper::class.java).invoke(policyBuilder, targetLooper)
                }
            }
            policyBuilderClass.getMethod("addMix", audioMixClass).invoke(policyBuilder, audioMix)
            val policy = policyBuilderClass.getMethod("build").invoke(policyBuilder)

            val registerMethod = AudioManager::class.java.getMethod(
                "registerAudioPolicy",
                Class.forName("android.media.audiopolicy.AudioPolicy")
            )
            val res = registerMethod.invoke(audioManager, policy) as Int
            if (res != 0) {
                Log.w("WaveBridgeShizuku", "registerAudioPolicy returned $res")
                return PolicySetupResult(null, "registerAudioPolicy returned $res (restricted by OS policy)")
            }
            audioPolicyObj = policy

            val policyClass = Class.forName("android.media.audiopolicy.AudioPolicy")
            val shellRecordContext = resolveRecordContext(context)
            val twoArgCreate = runCatching {
                policyClass.getMethod("createAudioRecordSink", audioMixClass, AudioRecord.Builder::class.java)
            }.getOrNull()
            val record = if (twoArgCreate != null) {
                val rawMinBuf = AudioRecord.getMinBufferSize(
                    sampleRateHz,
                    AudioFormat.CHANNEL_IN_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                val minBuf = (rawMinBuf.coerceAtLeast(3_840) * 3).coerceAtLeast((sampleRateHz / 50) * 4 * 6)
                val recordBuilder = AudioRecord.Builder().setBufferSizeInBytes(minBuf)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && context.packageName == "com.android.shell") {
                    recordBuilder.setContext(shellRecordContext)
                }
                val attrPkg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    runCatching { shellRecordContext.attributionSource.packageName }.getOrNull()
                } else null
                Log.i(
                    "WaveBridgeShizuku",
                    "Creating AudioRecord sink via 2-arg API pkg=${context.packageName} op=${shellRecordContext.opPackageName} attrPkg=$attrPkg"
                )
                twoArgCreate.invoke(policy, audioMix, recordBuilder) as? AudioRecord
            } else {
                policyClass.getMethod("createAudioRecordSink", audioMixClass)
                    .invoke(policy, audioMix) as? AudioRecord
            }
            if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
                unregisterAudioPolicyLocked()
                Log.w("WaveBridgeShizuku", "createAudioRecordSink uninitialized: $record")
                return PolicySetupResult(null, "AudioRecord loopback sink not initialized")
            }
            Log.i("WaveBridgeShizuku", "AudioPolicy loopback registered on ${context.packageName}")
            PolicySetupResult(record, null)
        } catch (t: Throwable) {
            unregisterAudioPolicyLocked()
            val causeMsg = t.cause?.message ?: t.message ?: t.javaClass.simpleName
            Log.e("WaveBridgeShizuku", "Loopback registration failed: $causeMsg", t)
            PolicySetupResult(null, "Android restricted AudioPolicy loopback: $causeMsg")
        }
    }

    internal fun resolveShellContextForTest(): Context? = resolveShellContext()

    internal fun resolveRecordContextForTest(context: Context): Context = resolveRecordContext(context)

    /**
     * Android 15-17 `AudioPolicy.createAudioRecordSink(AudioMix)` constructs `AudioRecord.Builder()`
     * without `setContext(...)`, causing `AudioFlinger` to reject `uid=2000` paired with
     * `AttributionSource.myAttributionSource().packageName == appPackageName`.
     */
    private fun resolveRecordContext(context: Context): Context {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return context
        val myUid = Process.myUid()
        val currentAttr = runCatching { context.attributionSource }.getOrNull()
        if (currentAttr != null &&
            currentAttr.packageName == "com.android.shell" &&
            currentAttr.uid == myUid
        ) {
            return context
        }
        val rawAttrBuilder = AttributionSource.Builder(myUid)
            .setPackageName("com.android.shell")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            rawAttrBuilder.setPid(Process.myPid())
        }
        val rawAttr = rawAttrBuilder.build()
        val registeredAttr = runCatching {
            val pm = context.getSystemService("permission")
            pm?.javaClass
                ?.getMethod("registerAttributionSource", AttributionSource::class.java)
                ?.invoke(pm, rawAttr) as? AttributionSource
        }.getOrNull() ?: rawAttr
        return object : ContextWrapper(context) {
            override fun getOpPackageName(): String = "com.android.shell"
            override fun getAttributionSource(): AttributionSource = registeredAttr
        }
    }

    @SuppressLint("PrivateApi")
    private fun resolveShellContext(): Context? {
        runCatching {
            val atClass = Class.forName("android.app.ActivityThread")
            val at = runCatching { atClass.getMethod("currentActivityThread").invoke(null) }.getOrNull()
                ?: atClass.getMethod("systemMain").invoke(null)
            val sysCtx = atClass.getMethod("getSystemContext").invoke(at) as? Context
            if (sysCtx != null) {
                val shell = runCatching { sysCtx.createPackageContext("com.android.shell", 0) }.getOrNull()
                Log.i("WaveBridgeShizuku", "AT ctx=${sysCtx.packageName} shell=${shell?.packageName}")
                if (shell != null) return shell
            }
        }.onFailure {
            Log.w("WaveBridgeShizuku", "ActivityThread context lookup failed: ${it.message}")
        }
        injectedContext?.let { base ->
            val shell = runCatching { base.createPackageContext("com.android.shell", 0) }.getOrNull()
            Log.i("WaveBridgeShizuku", "Injected base=${base.packageName} shell=${shell?.packageName}")
            return shell ?: base
        }
        return null
    }

    private fun unregisterAudioPolicyLocked() {
        val policy = audioPolicyObj ?: return
        val mgr = audioManagerObj ?: return
        audioPolicyObj = null
        runCatching {
            val unregister = AudioManager::class.java.getMethod(
                "unregisterAudioPolicy",
                Class.forName("android.media.audiopolicy.AudioPolicy")
            )
            unregister.invoke(mgr, policy)
        }
    }

    override fun stopCapture() {
        val callingIdent = Binder.clearCallingIdentity()
        try {
            stopCaptureInternalLocked()
        } finally {
            Binder.restoreCallingIdentity(callingIdent)
        }
    }

    private fun stopCaptureInternal() {
        val callingIdent = Binder.clearCallingIdentity()
        try {
            stopCaptureInternalLocked()
        } finally {
            Binder.restoreCallingIdentity(callingIdent)
        }
    }

    private fun stopCaptureInternalLocked() {
        val threadToJoin: Thread?
        synchronized(lifecycleLock) {
            capturing.set(false)
            runCatching { activeAudioRecord?.stop() }
            runCatching { activeAudioRecord?.release() }
            activeAudioRecord = null
            threadToJoin = captureThread?.takeIf { it !== Thread.currentThread() }
            captureThread = null
            unregisterAudioPolicyLocked()

            val token = activeDeathToken
            val rec = activeDeathRecipient
            if (token != null && rec != null) {
                runCatching { token.unlinkToDeath(rec, 0) }
            }
            activeDeathToken = null
            activeDeathRecipient = null
        }
        threadToJoin?.interrupt()
        runCatching { threadToJoin?.join(400) }
    }

    override fun destroy() {
        stopCaptureInternal()
        synchronized(lifecycleLock) {
            val clientTok = registeredClientToken
            val clientRec = registeredClientRecipient
            if (clientTok != null && clientRec != null) {
                runCatching { clientTok.unlinkToDeath(clientRec, 0) }
            }
            registeredClientToken = null
            registeredClientRecipient = null
        }
        onProcessExit()
    }

    override fun dispatchMediaCommand(
        token: MediaSession.Token?,
        targetPackage: String,
        sessionTag: String,
        actionName: String,
        seekPositionMs: Long
    ): Boolean {
        if (token == null || targetPackage.isBlank()) return false
        val callingIdent = Binder.clearCallingIdentity()
        return try {
            val shellContext = resolveShellContext() ?: return false
            val target = MediaController(shellContext, token)
            val pb = runCatching { target.playbackState }.getOrNull()
            val controls = target.transportControls
            val actions = pb?.actions ?: 0L
            val state = pb?.state
            val isActivelyPlaying = state == PlaybackState.STATE_PLAYING ||
                state == PlaybackState.STATE_BUFFERING ||
                state == PlaybackState.STATE_FAST_FORWARDING ||
                state == PlaybackState.STATE_REWINDING ||
                (state == PlaybackState.STATE_CONNECTING &&
                    actions != 0L &&
                    (actions and PlaybackState.ACTION_PLAY) == 0L &&
                    (actions and PlaybackState.ACTION_PAUSE) != 0L)

            val dispatched = when (actionName) {
                "PLAY" -> dispatchPlayOrPause(target, controls, actions, wantPause = false)
                "PAUSE" -> dispatchPlayOrPause(target, controls, actions, wantPause = true)
                "TOGGLE" -> dispatchPlayOrPause(target, controls, actions, wantPause = isActivelyPlaying)
                "NEXT" -> {
                    controls.skipToNext()
                    true
                }
                "PREVIOUS" -> {
                    controls.skipToPrevious()
                    true
                }
                "SEEK_TO" -> {
                    if (seekPositionMs >= 0L) {
                        controls.seekTo(seekPositionMs)
                        true
                    } else {
                        false
                    }
                }
                else -> false
            }
            Log.i(
                "WaveBridgeShizuku",
                "dispatchMediaCommand pkg=$targetPackage action=$actionName seek=$seekPositionMs state=$state ok=$dispatched"
            )
            dispatched
        } catch (t: Throwable) {
            Log.w("WaveBridgeShizuku", "dispatchMediaCommand failed pkg=$targetPackage action=$actionName: ${t.message}")
            false
        } finally {
            Binder.restoreCallingIdentity(callingIdent)
        }
    }

    private fun dispatchPlayOrPause(
        controller: MediaController,
        controls: MediaController.TransportControls,
        actions: Long,
        wantPause: Boolean
    ): Boolean {
        val hasDedicated = if (wantPause) {
            (actions and PlaybackState.ACTION_PAUSE) != 0L
        } else {
            (actions and PlaybackState.ACTION_PLAY) != 0L
        }
        val hasPlayPauseToggle = (actions and PlaybackState.ACTION_PLAY_PAUSE) != 0L
        if (!hasDedicated && hasPlayPauseToggle) {
            val code = KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            val now = SystemClock.uptimeMillis()
            val down = controller.dispatchMediaButtonEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
            val up = controller.dispatchMediaButtonEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
            if (down || up) return true
        }
        if (wantPause) controls.pause() else controls.play()
        return true
    }

    private fun ParcelFileDescriptor.closeQuietly() {
        runCatching { close() }
    }
}
