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
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import org.lsposed.hiddenapibypass.HiddenApiBypass

internal interface LoopbackRecordHandle {
    fun startRecording()
    fun read(buffer: ByteArray, offset: Int, size: Int): Int
    fun stop()
    fun release()
}

internal class AudioRecordLoopbackHandle(
    private val record: AudioRecord
) : LoopbackRecordHandle {
    override fun startRecording() = record.startRecording()
    override fun read(buffer: ByteArray, offset: Int, size: Int): Int = record.read(buffer, offset, size)
    override fun stop() = record.stop()
    override fun release() = record.release()
}

internal data class LoopbackPolicyRegistration(
    val policy: Any?,
    val record: LoopbackRecordHandle?,
    val error: String?
)

internal interface LoopbackPolicyBackend {
    fun registerLoopback(
        context: Context,
        audioManager: AudioManager,
        sampleRateHz: Int,
        filterMode: Int,
        targetUids: IntArray
    ): LoopbackPolicyRegistration

    fun unregisterPolicy(audioManager: AudioManager, policy: Any)
}

/**
 * Shizuku privileged UserService running as `com.android.shell` (UID 2000).
 * Serializes start, stop, and process-death cleanup under [lifecycleLock] so AudioPolicy mute is not left active.
 */
@Keep
class ShizukuAudioUserService() : IShizukuAudioService.Stub() {

    private var injectedContext: Context? = null
    private var onProcessExit: () -> Unit = { exitProcess(0) }
    private var policyBackend: LoopbackPolicyBackend = DefaultLoopbackPolicyBackend()
    private var firstReadWaitMs: Long = DEFAULT_FIRST_READ_WAIT_MS

    @Suppress("unused")
    constructor(context: Context) : this() {
        injectedContext = context
    }

    internal constructor(context: Context, onProcessExit: () -> Unit) : this(context) {
        this.onProcessExit = onProcessExit
    }

    internal constructor(
        context: Context,
        muteGuard: StreamMusicMuteGuard,
        onProcessExit: () -> Unit
    ) : this(context, onProcessExit) {
        this.injectedMuteGuard = muteGuard
    }

    internal constructor(
        context: Context,
        muteGuard: StreamMusicMuteGuard,
        policyBackend: LoopbackPolicyBackend,
        firstReadWaitMs: Long = DEFAULT_FIRST_READ_WAIT_MS,
        onProcessExit: () -> Unit
    ) : this(context, muteGuard, onProcessExit) {
        this.policyBackend = policyBackend
        this.firstReadWaitMs = firstReadWaitMs
    }

    private inner class DefaultLoopbackPolicyBackend : LoopbackPolicyBackend {
        override fun registerLoopback(
            context: Context,
            audioManager: AudioManager,
            sampleRateHz: Int,
            filterMode: Int,
            targetUids: IntArray
        ): LoopbackPolicyRegistration {
            val res = tryRegisterLoopbackAudioPolicy(
                context = context,
                audioManager = audioManager,
                sampleRateHz = sampleRateHz,
                filterMode = filterMode,
                targetUids = targetUids
            )
            val policy = audioPolicyObj
            val handle = res.record?.let(::AudioRecordLoopbackHandle)
            return LoopbackPolicyRegistration(policy = policy, record = handle, error = res.error)
        }

        override fun unregisterPolicy(audioManager: AudioManager, policy: Any) {
            runCatching {
                val unregister = AudioManager::class.java.getMethod(
                    "unregisterAudioPolicy",
                    Class.forName("android.media.audiopolicy.AudioPolicy")
                )
                unregister.invoke(audioManager, policy)
            }
        }
    }

    private val opLock = Any()
    private val lifecycleLock = Any()
    @Volatile private var injectedMuteGuard: StreamMusicMuteGuard? = null
    @Volatile private var defaultMuteGuard: StreamMusicMuteGuard? = null
    private val nextCaptureSessionId = AtomicLong(0L)
    private var activeCaptureSessionId: Long = 0L
    private var activeSessionRunning: AtomicBoolean? = null
    private var captureThread: Thread? = null
    @Volatile private var activeAudioRecord: LoopbackRecordHandle? = null
    private var audioPolicyObj: Any? = null
    private var audioManagerObj: AudioManager? = null
    private var teardownDepth: Int = 0
    private var activeDeathToken: IBinder? = null
    private var activeDeathRecipient: IBinder.DeathRecipient? = null
    private var registeredClientToken: IBinder? = null
    private var registeredClientRecipient: IBinder.DeathRecipient? = null
    internal var callerUidVerifier: () -> Boolean = ::verifyProductionCallerUid

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { HiddenApiBypass.addHiddenApiExemptions("L") }
        }
    }

    private fun verifyProductionCallerUid(): Boolean {
        val ctx = resolveShellContext() ?: return false
        val expectedUid = runCatching {
            ctx.packageManager.getPackageUid(ShizukuPermissionGranter.TARGET_PACKAGE, 0)
        }.getOrNull() ?: return false
        val callingUid = Binder.getCallingUid()
        if (callingUid < Process.FIRST_APPLICATION_UID) return false
        if (Process.myUid() < Process.FIRST_APPLICATION_UID && callingUid == Process.myUid()) return false
        return callingUid == expectedUid
    }

    private fun isRegisteredTokenValid(clientToken: IBinder?): Boolean = synchronized(lifecycleLock) {
        val reg = registeredClientToken ?: return@synchronized false
        clientToken != null && clientToken === reg
    }

    override fun registerClientToken(clientToken: IBinder?) {
        if (!callerUidVerifier()) {
            Log.w("WaveBridgeShizuku", "Rejected registerClientToken from unauthorized UID ${Binder.getCallingUid()}")
            return
        }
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
    ): String = startCaptureLoopbackFiltered(
        sampleRateHz = sampleRateHz,
        writeFd = writeFd,
        deathToken = deathToken,
        filterMode = FILTER_MODE_ALL_MEDIA,
        targetUids = null
    )

    @SuppressLint("WrongConstant")
    override fun startCaptureLoopbackFiltered(
        sampleRateHz: Int,
        writeFd: ParcelFileDescriptor,
        deathToken: IBinder?,
        filterMode: Int,
        targetUids: IntArray?
    ): String {
        if (!callerUidVerifier()) {
            writeFd.closeQuietly()
            return "ERROR: Unauthorized caller UID"
        }
        val normalizedUids = (targetUids ?: intArrayOf()).filter { it > 0 }.distinct().toIntArray()
        if (filterMode == FILTER_MODE_INCLUDE && normalizedUids.isEmpty()) {
            writeFd.closeQuietly()
            return "ERROR: No matching app UIDs selected for audio filter"
        }
        val callingIdent = Binder.clearCallingIdentity()
        try {
            synchronized(opLock) {
                val shellContext: Context
                val audioManager: AudioManager
                synchronized(lifecycleLock) {
                    val resolvedContext = resolveShellContext()
                    if (resolvedContext == null) {
                        writeFd.closeQuietly()
                        return "ERROR: Failed to obtain com.android.shell context"
                    }
                    val resolvedAudioManager = resolvedContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                    if (resolvedAudioManager == null) {
                        writeFd.closeQuietly()
                        return "ERROR: AudioManager unavailable"
                    }
                    shellContext = resolvedContext
                    audioManager = resolvedAudioManager
                    audioManagerObj = resolvedAudioManager
                }

                val guard = resolveMuteGuard(audioManager)
                var priorTeardownClaimed = false
                val hadPriorPolicy = synchronized(lifecycleLock) {
                    val hasPolicy = audioPolicyObj != null
                    if (hasPolicy) {
                        teardownDepth++
                        priorTeardownClaimed = true
                    }
                    hasPolicy
                }
                val releasePriorTeardown = {
                    synchronized(lifecycleLock) {
                        if (priorTeardownClaimed) {
                            priorTeardownClaimed = false
                            teardownDepth = (teardownDepth - 1).coerceAtLeast(0)
                        }
                    }
                }
                var fdTransferredToThread = false
                val result = try {
                    guard.runWithMuteWindow(
                        reason = "register_audio_policy",
                        useHardMute = hadPriorPolicy
                    ) {
                        try {
                            stopCaptureInternalLocked(skipMuteWindow = true)
                        } finally {
                            releasePriorTeardown()
                        }

                        var readyRecord: LoopbackRecordHandle? = null
                        var setupError: String? = null
                        synchronized(lifecycleLock) {
                            if (deathToken != null) {
                                val recipient = IBinder.DeathRecipient { destroy() }
                                runCatching {
                                    deathToken.linkToDeath(recipient, 0)
                                    activeDeathToken = deathToken
                                    activeDeathRecipient = recipient
                                }
                            }

                            val mixResult = policyBackend.registerLoopback(
                                context = shellContext,
                                audioManager = audioManager,
                                sampleRateHz = sampleRateHz,
                                filterMode = filterMode,
                                targetUids = normalizedUids
                            )
                            audioPolicyObj = mixResult.policy
                            readyRecord = mixResult.record
                            setupError = mixResult.error
                        }

                        val recordHandle = readyRecord
                        if (recordHandle == null) {
                            synchronized(lifecycleLock) {
                                unlinkActiveDeathTokenLocked()
                            }
                            return@runWithMuteWindow "SHIZUKU_FALLBACK: $setupError"
                        }

                        val sessionId = nextCaptureSessionId.incrementAndGet()
                        val sessionRunning = AtomicBoolean(true)
                        val startedLatch = CountDownLatch(1)
                        val firstReadOrDoneLatch = CountDownLatch(1)
                        val startedOk = AtomicBoolean(false)
                        val firstReadReceived = AtomicBoolean(false)
                        val loopExited = AtomicBoolean(false)
                        val connectOwnsTeardown = AtomicBoolean(true)
                        val startError = AtomicReference<Throwable?>(null)
                        val earlyReadError = AtomicReference<Throwable?>(null)

                        synchronized(lifecycleLock) {
                            activeCaptureSessionId = sessionId
                            activeSessionRunning = sessionRunning
                            activeAudioRecord = recordHandle
                            fdTransferredToThread = true
                            captureThread = thread(name = "ShizukuAudioLoopback", priority = Thread.MAX_PRIORITY) {
                                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
                                val chunkBytes = (sampleRateHz / 100) * 2 * 2
                                val buffer = ByteArray(chunkBytes)
                                DataOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(writeFd)).use { out ->
                                    try {
                                        recordHandle.startRecording()
                                        startedOk.set(true)
                                        startedLatch.countDown()
                                        while (sessionRunning.get()) {
                                            val read = recordHandle.read(buffer, 0, buffer.size)
                                            if (read > 0) {
                                                firstReadReceived.set(true)
                                                firstReadOrDoneLatch.countDown()
                                                out.writeInt(read)
                                                out.write(buffer, 0, read)
                                                out.flush()
                                            } else if (read == 0) {
                                                Thread.sleep(5)
                                            } else {
                                                break
                                            }
                                        }
                                    } catch (t: Throwable) {
                                        if (!startedOk.get()) {
                                            startError.set(t)
                                        } else if (!firstReadReceived.get()) {
                                            earlyReadError.set(t)
                                        }
                                    } finally {
                                        loopExited.set(true)
                                        startedLatch.countDown()
                                        firstReadOrDoneLatch.countDown()
                                        val shouldSelfTeardown = !connectOwnsTeardown.compareAndSet(true, false)
                                        if (startedOk.get() && shouldSelfTeardown) {
                                            stopCaptureInternalForSession(sessionId)
                                        }
                                    }
                                }
                            }
                        }

                        val startSignaled = startedLatch.await(START_RECORDING_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                        val capturedStartErr = startError.get()
                        if (!startSignaled || !startedOk.get() || capturedStartErr != null) {
                            connectOwnsTeardown.set(false)
                            synchronized(lifecycleLock) {
                                teardownDepth++
                            }
                            try {
                                stopCaptureInternalLocked(skipMuteWindow = true)
                            } finally {
                                synchronized(lifecycleLock) {
                                    teardownDepth = (teardownDepth - 1).coerceAtLeast(0)
                                }
                            }
                            val detail = capturedStartErr?.cause?.message
                                ?: capturedStartErr?.message
                                ?: "AudioRecord.startRecording failed"
                            return@runWithMuteWindow "SHIZUKU_FALLBACK: $detail"
                        }

                        if (firstReadWaitMs > 0L) {
                            firstReadOrDoneLatch.await(firstReadWaitMs, TimeUnit.MILLISECONDS)
                        }
                        val threadOwnedCleanup = !connectOwnsTeardown.compareAndSet(true, false)
                        if (threadOwnedCleanup || (!firstReadReceived.get() && loopExited.get())) {
                            synchronized(lifecycleLock) {
                                teardownDepth++
                            }
                            try {
                                stopCaptureInternalLocked(skipMuteWindow = true)
                            } finally {
                                synchronized(lifecycleLock) {
                                    teardownDepth = (teardownDepth - 1).coerceAtLeast(0)
                                }
                            }
                            val err = earlyReadError.get()
                            val detail = err?.cause?.message
                                ?: err?.message
                                ?: "AudioRecord loopback read failed"
                            return@runWithMuteWindow "SHIZUKU_FALLBACK: $detail"
                        }
                        "OK"
                    }
                } finally {
                    releasePriorTeardown()
                    if (!fdTransferredToThread) {
                        writeFd.closeQuietly()
                    }
                }

                if (result != "OK") {
                    writeFd.closeQuietly()
                }
                return result
            }
        } finally {
            Binder.restoreCallingIdentity(callingIdent)
        }
    }

    private data class PolicySetupResult(val record: AudioRecord?, val error: String?)

    internal enum class MixingRuleStatus {
        APPLIED,
        FALLBACK_ALL_MEDIA,
        FAILED
    }

    internal data class MixingRuleOutcome(
        val status: MixingRuleStatus,
        val detail: String? = null
    )

    @SuppressLint("PrivateApi", "MissingPermission")
    private fun tryRegisterLoopbackAudioPolicy(
        context: Context,
        audioManager: AudioManager,
        sampleRateHz: Int,
        filterMode: Int,
        targetUids: IntArray
    ): PolicySetupResult {
        return try {
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRateHz)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()

            val mixingRuleClass = Class.forName("android.media.audiopolicy.AudioMixingRule")
            val mixingRuleBuilderClass = Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder")
            val audioMixClass = Class.forName("android.media.audiopolicy.AudioMix")
            val audioMixBuilderClass = Class.forName("android.media.audiopolicy.AudioMix\$Builder")
            val routeLoopback = audioMixClass.getField("ROUTE_FLAG_LOOP_BACK").getInt(null)

            fun buildMixWithPrivileged(requestPrivilegedCapture: Boolean): Pair<Any?, String?> {
                val ruleBuilder = mixingRuleBuilderClass.getDeclaredConstructor().newInstance()
                val ruleOutcome = configureMixingRuleBuilder(
                    ruleBuilder = ruleBuilder,
                    mixingRuleClass = mixingRuleClass,
                    mixingRuleBuilderClass = mixingRuleBuilderClass,
                    filterMode = filterMode,
                    targetUids = targetUids,
                    requestPrivilegedCapture = requestPrivilegedCapture
                )
                if (ruleOutcome.status == MixingRuleStatus.FAILED) {
                    return null to (ruleOutcome.detail ?: "Audio app filter unavailable on this Android version")
                }
                val mixingRule = mixingRuleBuilderClass.getMethod("build").invoke(ruleBuilder)
                val mixBuilder = audioMixBuilderClass.getConstructor(mixingRuleClass).newInstance(mixingRule)
                audioMixBuilderClass.getMethod("setFormat", AudioFormat::class.java).invoke(mixBuilder, format)
                audioMixBuilderClass.getMethod("setRouteFlags", Int::class.javaPrimitiveType).invoke(mixBuilder, routeLoopback)
                val mix = audioMixBuilderClass.getMethod("build").invoke(mixBuilder)
                    ?: return null to "Failed to build AudioMix"
                return mix to null
            }

            val (audioMix, mixError) = buildAudioMixWithPrivilegedFallback(
                allowPrivilegedFirst = true,
                builder = ::buildMixWithPrivileged
            )
            if (audioMix == null) {
                return PolicySetupResult(null, mixError ?: "Failed to build AudioMix")
            }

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
                ?: return PolicySetupResult(null, "Failed to build AudioPolicy")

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
            val record = createLoopbackAudioRecord(
                policyClass = policyClass,
                audioMixClass = audioMixClass,
                policy = policy,
                audioMix = audioMix,
                context = context,
                shellRecordContext = shellRecordContext,
                sampleRateHz = sampleRateHz
            )
            if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { record?.release() }
                unregisterAudioPolicyLocked()
                Log.w("WaveBridgeShizuku", "createAudioRecordSink uninitialized: $record")
                return PolicySetupResult(null, "AudioRecord loopback sink not initialized")
            }
            Log.i(
                "WaveBridgeShizuku",
                "AudioPolicy loopback registered on ${context.packageName} (recordCtx=${shellRecordContext.packageName})"
            )
            PolicySetupResult(record, null)
        } catch (t: Throwable) {
            unregisterAudioPolicyLocked()
            val causeMsg = t.cause?.message ?: t.message ?: t.javaClass.simpleName
            Log.e("WaveBridgeShizuku", "Loopback registration failed: $causeMsg", t)
            PolicySetupResult(null, "Android restricted AudioPolicy loopback: $causeMsg")
        }
    }

    @SuppressLint("PrivateApi", "MissingPermission")
    private fun createLoopbackAudioRecord(
        policyClass: Class<*>,
        audioMixClass: Class<*>,
        policy: Any,
        audioMix: Any,
        context: Context,
        shellRecordContext: Context,
        sampleRateHz: Int
    ): AudioRecord? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && context.packageName == "com.android.shell") {
            val directRecord = createAudioRecordSinkWithShellContext(
                policyClass = policyClass,
                audioMixClass = audioMixClass,
                audioMix = audioMix,
                shellRecordContext = shellRecordContext,
                sampleRateHz = sampleRateHz
            )
            if (directRecord != null) {
                return directRecord
            }
        }

        val twoArgCreate = runCatching {
            policyClass.getMethod("createAudioRecordSink", audioMixClass, AudioRecord.Builder::class.java)
        }.getOrNull()
        if (twoArgCreate != null) {
            val minBuf = computeLoopbackBufferBytes(sampleRateHz)
            val recordBuilder = AudioRecord.Builder().setBufferSizeInBytes(minBuf)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && context.packageName == "com.android.shell") {
                recordBuilder.setContext(shellRecordContext)
            }
            val built = runCatching {
                twoArgCreate.invoke(policy, audioMix, recordBuilder) as? AudioRecord
            }.getOrNull()
            if (built != null && built.state == AudioRecord.STATE_INITIALIZED) {
                return built
            }
            runCatching { built?.release() }
        }

        return runCatching {
            policyClass.getMethod("createAudioRecordSink", audioMixClass)
                .invoke(policy, audioMix) as? AudioRecord
        }.getOrNull()
    }

    @SuppressLint("PrivateApi", "MissingPermission")
    private fun createAudioRecordSinkWithShellContext(
        policyClass: Class<*>,
        audioMixClass: Class<*>,
        audioMix: Any,
        shellRecordContext: Context,
        sampleRateHz: Int
    ): AudioRecord? {
        return runCatching {
            val mixFormat = audioMixClass.getMethod("getFormat").invoke(audioMix) as AudioFormat
            val inMask = runCatching {
                AudioFormat::class.java
                    .getMethod("inChannelMaskFromOutChannelMask", Int::class.javaPrimitiveType)
                    .invoke(null, mixFormat.channelMask) as Int
            }.getOrDefault(AudioFormat.CHANNEL_IN_STEREO)
            val recordFormat = AudioFormat.Builder(mixFormat).setChannelMask(inMask).build()

            val addrMethod = policyClass.getDeclaredMethod("addressForTag", audioMixClass).apply {
                isAccessible = true
            }
            val addrTag = addrMethod.invoke(null, audioMix) as String

            val attrsBuilder = AudioAttributes.Builder()
            val presetMethod = AudioAttributes.Builder::class.java.getMethod(
                "setInternalCapturePreset",
                Int::class.javaPrimitiveType
            )
            val addTagMethod = AudioAttributes.Builder::class.java.getMethod("addTag", String::class.java)
            // MediaRecorder.AudioSource.REMOTE_SUBMIX (8), matching AudioPolicy.createAudioRecordSink
            presetMethod.invoke(attrsBuilder, 8)
            addTagMethod.invoke(attrsBuilder, addrTag)
            addTagMethod.invoke(attrsBuilder, "fixedVolume")
            val isCallRedirect = runCatching {
                audioMixClass.getMethod("isForCallRedirection").invoke(audioMix) as? Boolean
            }.getOrNull() == true
            if (isCallRedirect) {
                runCatching {
                    AudioAttributes.Builder::class.java.getMethod("setForCallRedirection").invoke(attrsBuilder)
                }
            }
            val attrs = attrsBuilder.build()

            val minBuf = computeLoopbackBufferBytes(sampleRateHz)
            val recordBuilder = AudioRecord.Builder()
                .setAudioFormat(recordFormat)
                .setBufferSizeInBytes(minBuf)
            AudioRecord.Builder::class.java
                .getMethod("setAudioAttributes", AudioAttributes::class.java)
                .invoke(recordBuilder, attrs)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                recordBuilder.setContext(shellRecordContext)
            }
            val record = recordBuilder.build()
            if (record.state == AudioRecord.STATE_INITIALIZED) {
                Log.i(
                    "WaveBridgeShizuku",
                    "Created AudioRecord sink with com.android.shell attribution op=${shellRecordContext.opPackageName}"
                )
                record
            } else {
                Log.w("WaveBridgeShizuku", "Shell-context AudioRecord uninitialized (state=${record.state})")
                runCatching { record.release() }
                null
            }
        }.onFailure { err ->
            val msg = err.cause?.message ?: err.message ?: err.javaClass.simpleName
            Log.w("WaveBridgeShizuku", "Direct shell AudioRecord sink fallback: $msg")
        }.getOrNull()
    }

    private fun computeLoopbackBufferBytes(sampleRateHz: Int): Int {
        val rawMinBuf = AudioRecord.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_IN_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(3_840)
        val target = (rawMinBuf * 3).coerceAtLeast((sampleRateHz / 50) * 4 * 6)
        return (target + 3) and 3.inv()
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
        policyBackend.unregisterPolicy(mgr, policy)
    }

    private fun unlinkActiveDeathTokenLocked() {
        val token = activeDeathToken
        val rec = activeDeathRecipient
        if (token != null && rec != null) {
            runCatching { token.unlinkToDeath(rec, 0) }
        }
        activeDeathToken = null
        activeDeathRecipient = null
    }

    private fun resolveMuteGuard(audioManager: AudioManager): StreamMusicMuteGuard {
        injectedMuteGuard?.let { return it }
        defaultMuteGuard?.let { return it }
        return synchronized(lifecycleLock) {
            injectedMuteGuard ?: defaultMuteGuard ?: StreamMusicMuteGuard(
                adapter = AndroidStreamVolumeAdapter(audioManager),
                hardMuteAdapter = AndroidHardMuteAdapter(audioManager)
            ).also {
                defaultMuteGuard = it
            }
        }
    }

    override fun stopCapture() {
        val callingIdent = Binder.clearCallingIdentity()
        try {
            synchronized(opLock) {
                stopCaptureInternalLocked(skipMuteWindow = false)
            }
        } finally {
            Binder.restoreCallingIdentity(callingIdent)
        }
    }

    private fun stopCaptureInternal() {
        stopCaptureInternalForSession(callerSessionId = null)
    }

    private fun stopCaptureInternalForSession(callerSessionId: Long?) {
        val callingIdent = Binder.clearCallingIdentity()
        try {
            stopCaptureInternalLocked(
                skipMuteWindow = false,
                fromCaptureThread = true,
                callerSessionId = callerSessionId
            )
        } finally {
            Binder.restoreCallingIdentity(callingIdent)
        }
    }

    private fun stopCaptureInternalLocked(
        skipMuteWindow: Boolean = false,
        fromCaptureThread: Boolean = false,
        callerSessionId: Long? = null
    ) {
        val guardToUse: StreamMusicMuteGuard?
        var claimedTeardown = false
        synchronized(lifecycleLock) {
            if (fromCaptureThread) {
                if (teardownDepth > 0) return
                if (callerSessionId != null && callerSessionId != activeCaptureSessionId) return
            }
            val hadPolicy = audioPolicyObj != null
            val teardownActive = teardownDepth > 0
            if (!skipMuteWindow && (hadPolicy || teardownActive)) {
                guardToUse = injectedMuteGuard ?: defaultMuteGuard ?: audioManagerObj?.let(::resolveMuteGuard)
                teardownDepth++
                claimedTeardown = true
            } else {
                guardToUse = null
            }
        }
        val cleanupBody = {
            val recordToStop: LoopbackRecordHandle?
            val threadToJoin: Thread?
            val unregError: Throwable?
            synchronized(lifecycleLock) {
                if (fromCaptureThread && callerSessionId != null && callerSessionId != activeCaptureSessionId) {
                    recordToStop = null
                    threadToJoin = null
                    unregError = null
                } else {
                    activeSessionRunning?.set(false)
                    activeSessionRunning = null
                    activeCaptureSessionId = 0L
                    unregError = runCatching { unregisterAudioPolicyLocked() }.exceptionOrNull()
                    recordToStop = activeAudioRecord
                    activeAudioRecord = null
                    threadToJoin = captureThread?.takeIf { it !== Thread.currentThread() }
                    captureThread = null
                    unlinkActiveDeathTokenLocked()
                }
            }
            runCatching { recordToStop?.stop() }
            runCatching { recordToStop?.release() }
            threadToJoin?.interrupt()
            runCatching { threadToJoin?.join(400) }
            unregError?.let { throw it }
        }
        try {
            if (guardToUse != null) {
                guardToUse.runWithMuteWindow(
                    reason = "unregister_audio_policy",
                    useHardMute = true,
                    shouldMute = {
                        synchronized(lifecycleLock) {
                            audioPolicyObj != null &&
                                (!fromCaptureThread || callerSessionId == null || callerSessionId == activeCaptureSessionId)
                        }
                    }
                ) {
                    cleanupBody()
                }
            } else {
                cleanupBody()
            }
        } finally {
            if (claimedTeardown) {
                synchronized(lifecycleLock) {
                    teardownDepth = (teardownDepth - 1).coerceAtLeast(0)
                }
            }
        }
    }

    override fun destroy() {
        val callingIdent = Binder.clearCallingIdentity()
        try {
            synchronized(opLock) {
                stopCaptureInternalLocked(skipMuteWindow = false)
                synchronized(lifecycleLock) {
                    val clientTok = registeredClientToken
                    val clientRec = registeredClientRecipient
                    if (clientTok != null && clientRec != null) {
                        runCatching { clientTok.unlinkToDeath(clientRec, 0) }
                    }
                    registeredClientToken = null
                    registeredClientRecipient = null
                }
                (injectedMuteGuard ?: defaultMuteGuard)?.restoreIfStranded("destroy")
            }
        } finally {
            Binder.restoreCallingIdentity(callingIdent)
            onProcessExit()
        }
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

    override fun installApkStream(apkFd: ParcelFileDescriptor?, sizeBytes: Long): String? =
        installApkStreamWithRunnerForTest(apkFd, sizeBytes, ::executePmInstallStdin)

    override fun grantWaveBridgePermissions(clientToken: IBinder?): String {
        if (!callerUidVerifier()) {
            return ShizukuPermissionGrantReport(
                authorized = false,
                errorMessage = "Unauthorized caller UID ${Binder.getCallingUid()}"
            ).toWireJson()
        }
        if (!isRegisteredTokenValid(clientToken)) {
            return ShizukuPermissionGrantReport(
                authorized = false,
                errorMessage = "Invalid or unregistered client token"
            ).toWireJson()
        }
        return grantWaveBridgePermissionsWithRunnerForTest(
            runner = ShizukuPermissionGranter.CommandRunner { argv ->
                ShizukuPermissionGranter.runDirectCommand(argv)
            }
        )
    }

    internal fun grantWaveBridgePermissionsWithRunnerForTest(
        runner: ShizukuPermissionGranter.CommandRunner
    ): String {
        val callingIdent = Binder.clearCallingIdentity()
        return try {
            val ctx = resolveShellContext()
            val report = ShizukuPermissionGranter.executeBatchGrant(
                context = ctx,
                runner = runner
            )
            report.toWireJson()
        } finally {
            Binder.restoreCallingIdentity(callingIdent)
        }
    }

    internal fun buildAudioMixWithPrivilegedFallback(
        allowPrivilegedFirst: Boolean = true,
        builder: (requestPrivilegedCapture: Boolean) -> Pair<Any?, String?>
    ): Pair<Any?, String?> {
        if (!allowPrivilegedFirst) {
            return builder(false)
        }
        return try {
            builder(true)
        } catch (t: Throwable) {
            val cause = t.cause ?: t
            val msg = cause.message ?: ""
            if (cause is IllegalArgumentException &&
                (msg.contains("16000", ignoreCase = true) || msg.contains("privileged", ignoreCase = true))
            ) {
                Log.w("WaveBridgeShizuku", "Retrying 48 kHz AudioMix without allowPrivilegedPlaybackCapture: $msg")
                builder(false)
            } else {
                throw t
            }
        }
    }

    internal fun configureMixingRuleBuilder(
        ruleBuilder: Any,
        mixingRuleClass: Class<*>,
        mixingRuleBuilderClass: Class<*>,
        filterMode: Int,
        targetUids: IntArray,
        requestPrivilegedCapture: Boolean = true
    ): MixingRuleOutcome {
        val attrMedia = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
        val attrGame = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).build()
        val attrUnknown = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_UNKNOWN).build()

        val ruleMatchUsage = mixingRuleClass.getField("RULE_MATCH_ATTRIBUTE_USAGE").getInt(null)
        val addRuleMethod = mixingRuleBuilderClass.getMethod(
            "addRule",
            AudioAttributes::class.java,
            Int::class.javaPrimitiveType
        )
        addRuleMethod.invoke(ruleBuilder, attrMedia, ruleMatchUsage)
        addRuleMethod.invoke(ruleBuilder, attrGame, ruleMatchUsage)
        addRuleMethod.invoke(ruleBuilder, attrUnknown, ruleMatchUsage)

        if (requestPrivilegedCapture) {
            // Android 16 caps allowPrivilegedPlaybackCapture(true) at <=16 kHz; try privileged on older ROMs
            // and fall back cleanly to 48 kHz standard loopback if AudioMix.Builder rejects 48 kHz.
            val privEnabled = runCatching {
                val m = mixingRuleBuilderClass.getMethod("allowPrivilegedPlaybackCapture", Boolean::class.javaPrimitiveType)
                m.invoke(ruleBuilder, true)
                true
            }.getOrDefault(false)
            if (!privEnabled) {
                runCatching {
                    val m = mixingRuleBuilderClass.getMethod("allowPrivilegedMediaPlaybackCapture", Boolean::class.javaPrimitiveType)
                    m.invoke(ruleBuilder, true)
                }
            }
        }

        val cleanUids = targetUids.filter { it > 0 }.distinct()
        if (filterMode == FILTER_MODE_ALL_MEDIA || (filterMode == FILTER_MODE_EXCLUDE && cleanUids.isEmpty())) {
            return MixingRuleOutcome(MixingRuleStatus.APPLIED)
        }
        if (filterMode == FILTER_MODE_INCLUDE && cleanUids.isEmpty()) {
            return MixingRuleOutcome(MixingRuleStatus.FAILED, "No matching app UIDs provided")
        }

        return try {
            val ruleMatchUid = mixingRuleClass.getField("RULE_MATCH_UID").getInt(null)
            when (filterMode) {
                FILTER_MODE_INCLUDE -> {
                    val addMixMethod = runCatching {
                        mixingRuleBuilderClass.getMethod("addMixRule", Int::class.javaPrimitiveType, Any::class.java)
                    }.getOrElse {
                        mixingRuleBuilderClass.getMethod("addRule", Int::class.javaPrimitiveType, Any::class.java)
                    }
                    for (uid in cleanUids) {
                        addMixMethod.invoke(ruleBuilder, ruleMatchUid, Integer.valueOf(uid))
                    }
                    Log.i("WaveBridgeShizuku", "AudioPolicy UID include filter active: ${cleanUids.joinToString(",")}")
                    MixingRuleOutcome(MixingRuleStatus.APPLIED)
                }
                FILTER_MODE_EXCLUDE -> {
                    val excludeMixMethod = runCatching {
                        mixingRuleBuilderClass.getMethod("excludeMixRule", Int::class.javaPrimitiveType, Any::class.java)
                    }.getOrNull()
                    if (excludeMixMethod != null) {
                        for (uid in cleanUids) {
                            excludeMixMethod.invoke(ruleBuilder, ruleMatchUid, Integer.valueOf(uid))
                        }
                    } else {
                        val ruleExcludeUid = mixingRuleClass.getField("RULE_EXCLUDE_UID").getInt(null)
                        val addMixMethod = mixingRuleBuilderClass.getMethod(
                            "addMixRule",
                            Int::class.javaPrimitiveType,
                            Any::class.java
                        )
                        for (uid in cleanUids) {
                            addMixMethod.invoke(ruleBuilder, ruleExcludeUid, Integer.valueOf(uid))
                        }
                    }
                    Log.i("WaveBridgeShizuku", "AudioPolicy UID exclude filter active: ${cleanUids.joinToString(",")}")
                    MixingRuleOutcome(MixingRuleStatus.APPLIED)
                }
                else -> MixingRuleOutcome(MixingRuleStatus.APPLIED)
            }
        } catch (t: Throwable) {
            val causeMsg = t.cause?.message ?: t.message ?: t.javaClass.simpleName
            Log.w("WaveBridgeShizuku", "AudioPolicy UID filter failed (mode=$filterMode): $causeMsg")
            if (filterMode == FILTER_MODE_INCLUDE) {
                MixingRuleOutcome(MixingRuleStatus.FAILED, "Per-app include filter unsupported: $causeMsg")
            } else {
                // Safe fallback for exclude mode on ROMs lacking excludeMixRule: keep usage-based capture running
                MixingRuleOutcome(MixingRuleStatus.FALLBACK_ALL_MEDIA, "Exclude fallback: $causeMsg")
            }
        }
    }

    companion object {
        const val FILTER_MODE_ALL_MEDIA = 0
        const val FILTER_MODE_INCLUDE = 1
        const val FILTER_MODE_EXCLUDE = 2
        internal const val DEFAULT_FIRST_READ_WAIT_MS = 150L
        private const val START_RECORDING_TIMEOUT_MS = 1_500L
    }

    internal fun installApkStreamWithRunnerForTest(
        apkFd: ParcelFileDescriptor?,
        sizeBytes: Long,
        commandRunner: (sizeBytes: Long, stdin: InputStream) -> String?
    ): String? {
        if (apkFd == null) {
            return "Missing APK file descriptor"
        }
        if (sizeBytes <= 0L) {
            apkFd.closeQuietly()
            return "Invalid APK size: $sizeBytes"
        }
        val callingIdent = Binder.clearCallingIdentity()
        return try {
            ParcelFileDescriptor.AutoCloseInputStream(apkFd).use { input ->
                commandRunner(sizeBytes, input)
            }
        } catch (t: Throwable) {
            Log.w("WaveBridgeShizuku", "installApkStream failed: ${t.message}")
            t.message ?: "Shizuku APK install failed"
        } finally {
            Binder.restoreCallingIdentity(callingIdent)
        }
    }

    private fun executePmInstallStdin(sizeBytes: Long, stdin: InputStream): String? {
        val process = ProcessBuilder("pm", "install", "-r", "-S", sizeBytes.toString())
            .redirectErrorStream(true)
            .start()
        val outputBuilder = StringBuilder()
        val readerThread = thread(start = true, isDaemon = true, name = "WaveBridgePmOutput") {
            runCatching {
                process.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        if (outputBuilder.length < 1024) {
                            outputBuilder.append(line).append('\n')
                        }
                    }
                }
            }
        }
        var copyError: Throwable? = null
        try {
            process.outputStream.use { out ->
                val buf = ByteArray(16 * 1024)
                var remaining = sizeBytes
                while (remaining > 0L) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val read = stdin.read(buf, 0, toRead)
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    remaining -= read
                }
                out.flush()
            }
        } catch (t: Throwable) {
            copyError = t
        }
        if (copyError != null) {
            process.destroyForcibly()
            return copyError.message ?: "Failed to stream APK into pm install"
        }
        val finished = process.waitFor(90, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            return "Timed out waiting for pm install"
        }
        readerThread.join(1_500L)
        val exitCode = process.exitValue()
        val output = outputBuilder.toString().trim()
        if (exitCode == 0 && output.contains("Success", ignoreCase = true)) {
            Log.i("WaveBridgeShizuku", "pm install succeeded ($sizeBytes bytes)")
            return null
        }
        return output.ifBlank { "pm install exited with code $exitCode" }
    }

    private fun ParcelFileDescriptor.closeQuietly() {
        runCatching { close() }
    }
}
