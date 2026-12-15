package com.ilya.tvstream.sender.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.ilya.tvstream.sender.R
import com.ilya.tvstream.shared.protocol.AlbumArtPacket
import com.ilya.tvstream.shared.protocol.ArbitrationState
import com.ilya.tvstream.shared.protocol.AudioCodecMode
import com.ilya.tvstream.shared.protocol.AudioFramePacket
import com.ilya.tvstream.shared.protocol.AudioQualityPolicy
import com.ilya.tvstream.shared.protocol.FrameCodec
import com.ilya.tvstream.shared.protocol.HeartbeatPayload
import com.ilya.tvstream.shared.protocol.HelloPayload
import com.ilya.tvstream.shared.protocol.LatencyProfile
import com.ilya.tvstream.shared.protocol.LyricsPayload
import com.ilya.tvstream.shared.protocol.MsgType
import com.ilya.tvstream.shared.protocol.NowPlayingPayload
import com.ilya.tvstream.shared.protocol.ProfileUpdatePayload
import com.ilya.tvstream.shared.protocol.ProtocolAuth
import com.ilya.tvstream.shared.protocol.ProtocolPayloadCodec
import com.ilya.tvstream.shared.protocol.RawFrame
import com.ilya.tvstream.shared.protocol.RemoteCommandPayload
import com.ilya.tvstream.shared.protocol.SessionControlAction
import com.ilya.tvstream.shared.protocol.SessionControlPayload
import com.ilya.tvstream.shared.protocol.SourcePlatform
import com.ilya.tvstream.shared.protocol.VolumeControlPayload
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select

interface PhoneTransportCallbacks {
    fun onTransportConnected(transportName: String, receiverName: String, discoveredLanIp: String?, isHandover: Boolean)
    fun onStandbyWaiting(activeDeviceName: String?)
    fun onRemoteCommandReceived(cmd: RemoteCommandPayload)
    fun onProfileUpdateReceived(update: ProfileUpdatePayload)
    fun onHeartbeatPong(rttMs: Long, stats: HeartbeatPayload)
    fun onDisconnected(reason: DisconnectReason, message: String)
    fun onArtworkRequested(hash: String)
    fun onVolumeControlReceived(payload: VolumeControlPayload) {}
}

enum class TransportModeSetting {
    AUTO_LAN_FIRST,
    BLUETOOTH_ONLY,
    LAN_ONLY
}

interface LinkTransport : Closeable {
    val isLan: Boolean
    val input: InputStream
    fun writeBlocking(bytes: ByteArray): Boolean
    fun writeBlocking(bytes: ByteArray, offset: Int, length: Int): Boolean =
        writeBlocking(if (offset == 0 && length == bytes.size) bytes else bytes.copyOfRange(offset, offset + length))
    fun setReadTimeoutMs(timeoutMs: Int)
}

interface TransportConnector {
    fun connectTcp(host: String, port: Int, onPendingOpen: (Closeable) -> Unit): LinkTransport?
    fun connectBluetooth(btAddress: String, onPendingOpen: (Closeable) -> Unit): LinkTransport?
}

interface LanAuthSecretStore {
    fun getSecret(receiverKey: String): String?
    fun saveSecret(receiverKey: String, secretHex: String)
    fun clearSecret(receiverKey: String) {}
    fun clearAll() {}
}

class SharedPreferencesLanAuthSecretStore(
    private val prefs: android.content.SharedPreferences
) : LanAuthSecretStore {
    override fun getSecret(receiverKey: String): String? {
        if (receiverKey.isBlank()) return null
        return synchronized(this) {
            prefs.getString("$KEY_SECRET_PREFIX$receiverKey", null)?.takeIf { ProtocolAuth.isValidSecretHex(it) }
        }
    }

    override fun saveSecret(receiverKey: String, secretHex: String) {
        if (receiverKey.isBlank() || !ProtocolAuth.isValidSecretHex(secretHex)) return
        synchronized(this) {
            prefs.edit().putString("$KEY_SECRET_PREFIX$receiverKey", secretHex).apply()
        }
    }

    override fun clearSecret(receiverKey: String) {
        if (receiverKey.isBlank()) return
        synchronized(this) {
            prefs.edit().remove("$KEY_SECRET_PREFIX$receiverKey").apply()
        }
    }

    override fun clearAll() {
        synchronized(this) {
            val keys = prefs.all.keys.filter { it.startsWith(KEY_SECRET_PREFIX) }
            if (keys.isNotEmpty()) {
                val ed = prefs.edit()
                keys.forEach { ed.remove(it) }
                ed.apply()
            }
        }
    }

    companion object {
        private const val KEY_SECRET_PREFIX = "lan_secret_"
    }
}

internal class SocketLinkTransport(
    override val isLan: Boolean,
    override val input: InputStream,
    private val output: OutputStream,
    private val closable: Closeable,
    private val rawSocket: Socket? = null
) : LinkTransport {
    private val writeLock = Any()

    override fun writeBlocking(bytes: ByteArray): Boolean = writeBlocking(bytes, 0, bytes.size)

    override fun writeBlocking(bytes: ByteArray, offset: Int, length: Int): Boolean = synchronized(writeLock) {
        return try {
            output.write(bytes, offset, length)
            output.flush()
            true
        } catch (_: Throwable) {
            false
        }
    }

    override fun setReadTimeoutMs(timeoutMs: Int) {
        runCatching { rawSocket?.soTimeout = timeoutMs }
    }

    override fun close() {
        runCatching { closable.close() }
    }

    internal fun rawSocketForTest(): Socket? = rawSocket
}

internal class AndroidTransportConnector(
    private val context: Context,
    private val socketFactory: () -> Socket = { Socket() }
) : TransportConnector {
    override fun connectTcp(host: String, port: Int, onPendingOpen: (Closeable) -> Unit): LinkTransport? {
        val socket = socketFactory()
        onPendingOpen(socket)
        return runCatching {
            socket.receiveBufferSize = PhoneTransportManager.LAN_TCP_SOCKET_BUFFER_BYTES
            socket.sendBufferSize = PhoneTransportManager.LAN_TCP_SOCKET_BUFFER_BYTES
            runCatching { socket.trafficClass = PhoneTransportManager.TCP_TRAFFIC_CLASS_LOW_DELAY }
            socket.connect(InetSocketAddress(host, port), 1_400)
            runCatching { socket.trafficClass = PhoneTransportManager.TCP_TRAFFIC_CLASS_LOW_DELAY }
            socket.tcpNoDelay = true
            socket.keepAlive = true
            SocketLinkTransport(
                isLan = true,
                input = BufferedInputStream(socket.getInputStream(), PhoneTransportManager.SOCKET_STREAM_BUFFER_BYTES),
                output = socket.getOutputStream(),
                closable = socket,
                rawSocket = socket
            )
        }.onFailure {
            runCatching { socket.close() }
        }.getOrNull()
    }

    @SuppressLint("MissingPermission")
    override fun connectBluetooth(btAddress: String, onPendingOpen: (Closeable) -> Unit): LinkTransport? {
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter ?: return null
        if (!adapter.isEnabled) return null
        val device = runCatching { adapter.getRemoteDevice(btAddress) }.getOrNull() ?: return null
        val btSock: BluetoothSocket = runCatching {
            device.createRfcommSocketToServiceRecord(PhoneTransportManager.SERVICE_UUID)
        }.getOrNull() ?: return null
        onPendingOpen(btSock)
        return runCatching {
            runCatching { adapter.cancelDiscovery() }
            btSock.connect()
            SocketLinkTransport(
                isLan = false,
                input = BufferedInputStream(btSock.inputStream, PhoneTransportManager.SOCKET_STREAM_BUFFER_BYTES),
                output = btSock.outputStream,
                closable = btSock
            )
        }.onFailure {
            runCatching { btSock.close() }
        }.getOrNull()
    }
}

/**
 * Dual-transport client connecting phone sender to Android TV receiver:
 * - Generation-guarded `startConnecting()`/`stop()` so stale in-flight sockets never hijack a newer session.
 * - Safe lock-free handover (`isHandover=true`): awaits HANDOVER_OK on replacement TCP, swaps `activeLink`,
 *   then closes the old BT socket without interrupting the writer coroutine.
 * - Gates audio/metadata frames on `sessionActivated` so `STANDBY_BUSY` never wastes bandwidth.
 */
class PhoneTransportManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val deviceId: String,
    private val callbacks: PhoneTransportCallbacks,
    private val connector: TransportConnector = AndroidTransportConnector(context),
    private val clockElapsedMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val clockWallMs: () -> Long = { System.currentTimeMillis() },
    private val deviceNameProvider: () -> String = { Build.MODEL },
    private val authSecretStore: LanAuthSecretStore = SharedPreferencesLanAuthSecretStore(
        context.getSharedPreferences(AUTH_PREFS_NAME, Context.MODE_PRIVATE)
    ),
    private val onAudioPacketConsumed: (AudioFramePacket) -> Unit = {}
) {
    private val active = AtomicBoolean(false)
    private val sessionActivated = AtomicBoolean(false)
    private val connectionGeneration = AtomicLong(0L)
    private var transportJob: Job? = null
    private var heartbeatJob: Job? = null
    @Volatile private var activeLink: LinkTransport? = null
    @Volatile private var pendingConnectClosable: Closeable? = null
    @Volatile private var handoverInProgress: Boolean = false
    @Volatile private var activeReceiverName: String = "WaveBridge TV"

    private val clearingQueues = AtomicBoolean(false)
    private val audioOverflowCount = AtomicLong(0L)
    @Volatile private var lastOverflowLogMs: Long = 0L
    @Volatile private var lastSlowWriteLogMs: Long = 0L

    private val controlChannel = Channel<RawFrame>(capacity = 64)
    private val audioChannel = Channel<AudioFramePacket>(
        capacity = AUDIO_CHANNEL_CAPACITY,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    ) { dropped ->
        onAudioPacketConsumed(dropped)
        if (!clearingQueues.get() && active.get() && sessionActivated.get()) {
            val count = audioOverflowCount.incrementAndGet()
            val now = clockElapsedMs()
            if (now - lastOverflowLogMs >= LAG_WARN_THROTTLE_MS) {
                lastOverflowLogMs = now
                runCatching { Log.w(TAG, "audioChannel overflow (dropped oldest frame), total=$count") }
            }
        }
    }

    @Volatile private var transportSetting = TransportModeSetting.AUTO_LAN_FIRST
    @Volatile private var targetBtAddress: String? = null
    @Volatile private var cachedLanHost: String? = null
    @Volatile private var cachedLanPort: Int = 47820
    @Volatile private var latencyProfile: LatencyProfile = LatencyProfile.MUSIC
    @Volatile private var codecMode: AudioCodecMode = AudioCodecMode.OPUS_20MS
    @Volatile private var bitrateKbps: Int = 192
    @Volatile private var lastSentArtHash: String? = null
    @Volatile private var lastMeasuredRttMs: Long = -1L
    @Volatile private var hasBtPermission: Boolean = false
    private val remoteCommandLock = Any()
    private var pendingSleepCommandSeq: Long = 0L
    private var pendingSleepCommandMinutes: Int? = null
    private var pendingAmbientCommandSeq: Long = 0L
    private var pendingAmbientCommandActive: Boolean? = null

    fun configure(
        mode: TransportModeSetting,
        btAddress: String?,
        lanHost: String?,
        lanPort: Int,
        profile: LatencyProfile,
        codec: AudioCodecMode,
        bitrate: Int,
        hasBtPerm: Boolean
    ) {
        this.transportSetting = mode
        this.targetBtAddress = btAddress
        val parsed = com.ilya.tvstream.sender.service.BtTargetSelector.parseLanHostAndPort(lanHost, lanPort)
        this.cachedLanHost = parsed?.first
        this.cachedLanPort = parsed?.second ?: lanPort
        this.latencyProfile = profile
        this.codecMode = codec
        this.bitrateKbps = bitrate
        this.hasBtPermission = hasBtPerm
    }

    fun startConnecting() {
        stop(DisconnectReason.USER_STOP, sendBye = false)
        resetRemoteHeartbeatCommands()
        val gen = connectionGeneration.incrementAndGet()
        active.set(true)
        sessionActivated.set(false)
        handoverInProgress = false
        transportJob = scope.launch(Dispatchers.IO) {
            runConnectionLoop(gen)
        }
    }

    fun stop(reason: DisconnectReason = DisconnectReason.USER_STOP, sendBye: Boolean = true) {
        connectionGeneration.incrementAndGet()
        active.set(false)
        sessionActivated.set(false)
        handoverInProgress = false
        resetRemoteHeartbeatCommands()

        val pending = pendingConnectClosable
        pendingConnectClosable = null
        val linkToClose = activeLink
        activeLink = null

        heartbeatJob?.cancel()
        transportJob?.cancel()
        clearQueues()

        if (pending != null || linkToClose != null) {
            scope.launch(Dispatchers.IO) {
                runCatching { pending?.close() }
                if (linkToClose != null) {
                    if (sendBye) {
                        runCatching {
                            val bye = ProtocolPayloadCodec.encodeSessionControl(
                                SessionControlPayload(SessionControlAction.BYE, "Stopped on phone")
                            )
                            linkToClose.writeBlocking(FrameCodec.encode(MsgType.SESSION_CONTROL, bye))
                        }
                    }
                    linkToClose.close()
                }
            }
        }
        if (reason != DisconnectReason.USER_STOP) {
            callbacks.onDisconnected(reason, context.getString(R.string.phone_status_disconnected))
        }
    }

    fun sendAudioFrame(packet: AudioFramePacket) {
        if (!active.get() || !sessionActivated.get()) {
            onAudioPacketConsumed(packet)
            return
        }
        if (audioChannel.trySend(packet).isFailure) {
            onAudioPacketConsumed(packet)
        }
    }

    fun sendRemoteTvSleepCommand(minutes: Int) {
        val safeMinutes = if (minutes <= 0) 0 else minutes.coerceIn(1, 240)
        synchronized(remoteCommandLock) {
            pendingSleepCommandSeq++
            pendingSleepCommandMinutes = safeMinutes
        }
        sendImmediateHeartbeatPing()
    }

    fun sendRemoteTvAmbientCommand(activeClock: Boolean) {
        synchronized(remoteCommandLock) {
            pendingAmbientCommandSeq++
            pendingAmbientCommandActive = activeClock
        }
        sendImmediateHeartbeatPing()
    }

    fun resetStoredPairingSecrets(receiverName: String? = null, lanHost: String? = null) {
        if (!receiverName.isNullOrBlank() || !lanHost.isNullOrBlank()) {
            authSecretStore.clearSecret(secretStoreKey(receiverName, lanHost))
        } else {
            authSecretStore.clearAll()
        }
    }

    private fun resetRemoteHeartbeatCommands() {
        synchronized(remoteCommandLock) {
            pendingSleepCommandSeq = 0L
            pendingSleepCommandMinutes = null
            pendingAmbientCommandSeq = 0L
            pendingAmbientCommandActive = null
        }
    }

    private fun sendImmediateHeartbeatPing() {
        if (!active.get() || !sessionActivated.get()) return
        controlChannel.trySend(RawFrame(MsgType.HEARTBEAT_PING, ProtocolPayloadCodec.encodeHeartbeat(buildHeartbeatPing())))
    }

    private fun buildHeartbeatPing(): HeartbeatPayload = synchronized(remoteCommandLock) {
        HeartbeatPayload(
            clientTimeMs = clockWallMs(),
            measuredRttMs = lastMeasuredRttMs,
            tvSleepCommandSeq = pendingSleepCommandSeq,
            tvSleepCommandMinutes = pendingSleepCommandMinutes,
            tvAmbientCommandSeq = pendingAmbientCommandSeq,
            tvAmbientCommandActive = pendingAmbientCommandActive
        )
    }

    fun sendNowPlaying(payload: NowPlayingPayload, artBytes: ByteArray?) {
        if (!active.get() || !sessionActivated.get()) return
        controlChannel.trySend(RawFrame(MsgType.NOW_PLAYING, ProtocolPayloadCodec.encodeNowPlaying(payload)))
        val hash = payload.artworkHash
        if (hash != null && artBytes != null && hash != lastSentArtHash) {
            val queued = controlChannel.trySend(RawFrame(MsgType.ALBUM_ART, AlbumArtPacket(hash, artBytes).toByteArray())).isSuccess
            if (queued) {
                lastSentArtHash = hash
            }
        }
    }

    fun forceSendArtwork(hash: String, artBytes: ByteArray) {
        if (!active.get() || !sessionActivated.get()) return
        val queued = controlChannel.trySend(RawFrame(MsgType.ALBUM_ART, AlbumArtPacket(hash, artBytes).toByteArray())).isSuccess
        if (queued) {
            lastSentArtHash = hash
        }
    }

    fun sendProfileUpdate(update: ProfileUpdatePayload) {
        if (!active.get() || !sessionActivated.get()) return
        controlChannel.trySend(RawFrame(MsgType.PROFILE_UPDATE, ProtocolPayloadCodec.encodeProfileUpdate(update)))
    }

    fun sendLyrics(payload: LyricsPayload) {
        if (!active.get() || !sessionActivated.get()) return
        controlChannel.trySend(RawFrame(MsgType.LYRICS_UPDATE, ProtocolPayloadCodec.encodeLyricsUpdate(payload)))
    }

    fun sendVolumeControl(payload: VolumeControlPayload) {
        if (!active.get() || !sessionActivated.get()) return
        controlChannel.trySend(RawFrame(MsgType.VOLUME_CONTROL, ProtocolPayloadCodec.encodeVolumeControl(payload)))
    }

    fun activeCodecForTransport(
        isLan: Boolean,
        profile: LatencyProfile,
        bitrateKbps: Int = this.bitrateKbps
    ): AudioCodecMode = AudioQualityPolicy.resolveCodec(isLan, profile, bitrateKbps)

    private suspend fun runConnectionLoop(gen: Long) {
        var attempt = 0
        var firstFailureMs = 0L

        while (active.get() && connectionGeneration.get() == gen) {
            sessionActivated.set(false)
            val link = connectBestLink(gen)
            if (!active.get() || connectionGeneration.get() != gen) {
                link?.close()
                break
            }
            if (link == null) {
                val now = clockElapsedMs()
                if (firstFailureMs == 0L) firstFailureMs = now
                val delayMs = SenderReconnectPolicy.nextDelayMs(attempt, DisconnectReason.UNEXPECTED_DROP, now - firstFailureMs)
                if (delayMs == null) {
                    if (connectionGeneration.get() == gen) {
                        active.set(false)
                        callbacks.onDisconnected(
                            DisconnectReason.USER_STOP,
                            context.getString(R.string.phone_status_reconnect_timeout)
                        )
                    }
                    break
                }
                callbacks.onDisconnected(
                    DisconnectReason.UNEXPECTED_DROP,
                    context.getString(R.string.phone_status_searching_receiver, attempt + 1)
                )
                attempt++
                delay(delayMs)
                continue
            }

            attempt = 0
            firstFailureMs = 0L
            lastSentArtHash = null
            lastMeasuredRttMs = -1L
            activeLink = link

            val effectiveCodec = activeCodecForTransport(link.isLan, latencyProfile, bitrateKbps)
            codecMode = effectiveCodec
            val hello = HelloPayload(
                deviceId = deviceId,
                deviceName = deviceNameProvider(),
                codec = effectiveCodec,
                bitrateKbps = bitrateKbps,
                latencyProfile = latencyProfile,
                isHandover = false,
                sourcePlatform = SourcePlatform.ANDROID
            )
            link.writeBlocking(FrameCodec.encode(MsgType.HELLO, ProtocolPayloadCodec.encodeHello(hello)))

            val terminalReason = runActiveSession(link, gen, hello)
            link.close()
            if (activeLink === link) activeLink = null
            sessionActivated.set(false)

            if (connectionGeneration.get() != gen) break
            if (terminalReason != DisconnectReason.UNEXPECTED_DROP) {
                active.set(false)
                val userMsg = when (terminalReason) {
                    DisconnectReason.PREEMPTED_BY_OTHER -> context.getString(R.string.phone_status_preempted)
                    DisconnectReason.TAKEOVER_DENIED -> context.getString(R.string.phone_status_denied_tv)
                    DisconnectReason.USER_STOP -> context.getString(R.string.phone_status_returned_to_phone)
                    else -> context.getString(R.string.phone_status_closed)
                }
                callbacks.onDisconnected(terminalReason, userMsg)
                break
            }
        }
    }

    private suspend fun runActiveSession(
        initialLink: LinkTransport,
        gen: Long,
        initialHello: HelloPayload
    ): DisconnectReason {
        var currentLink = initialLink
        var lastRxElapsed = clockElapsedMs()
        var handoverAttempted = false

        val writerDispatcher = Executors.newSingleThreadExecutor { runnable ->
            Thread({
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
                runnable.run()
            }, WRITER_THREAD_NAME).apply {
                priority = Thread.MAX_PRIORITY
                isDaemon = true
            }
        }.asCoroutineDispatcher()

        val writerJob = scope.launch(writerDispatcher) {
            var scratchBuf = ByteArray(INITIAL_WRITER_SCRATCH_BYTES)
            while (isActive && active.get() && connectionGeneration.get() == gen) {
                val next: Any = controlChannel.tryReceive().getOrNull()
                    ?: audioChannel.tryReceive().getOrNull()
                    ?: select {
                        controlChannel.onReceive { it }
                        audioChannel.onReceive { it }
                    }
                val frameLen = when (next) {
                    is AudioFramePacket -> {
                        val needed = FrameCodec.encodedSize(AudioFramePacket.HEADER_SIZE + next.payload.size)
                        if (scratchBuf.size < needed) {
                            scratchBuf = ByteArray(needed)
                        }
                        FrameCodec.encodeAudioPacketInto(next, scratchBuf).also {
                            onAudioPacketConsumed(next)
                        }
                    }
                    is RawFrame -> {
                        val needed = FrameCodec.encodedSize(next.payload.size)
                        if (scratchBuf.size < needed) {
                            scratchBuf = ByteArray(needed)
                        }
                        FrameCodec.encodeInto(next.type, next.payload, scratchBuf)
                    }
                    else -> continue
                }
                val target = activeLink ?: break
                val writeStart = clockElapsedMs()
                val wrote = target.writeBlocking(scratchBuf, 0, frameLen)
                val writeElapsed = clockElapsedMs() - writeStart
                if (wrote && writeElapsed > SLOW_WRITE_WARN_MS) {
                    val now = clockElapsedMs()
                    if (now - lastSlowWriteLogMs >= LAG_WARN_THROTTLE_MS) {
                        lastSlowWriteLogMs = now
                        runCatching {
                            Log.w(TAG, "Slow socket write ${writeElapsed}ms (${frameLen}B, isLan=${target.isLan})")
                        }
                    }
                }
                if (!wrote) {
                    var spins = 0
                    while (handoverInProgress && spins < 20) {
                        delay(15L)
                        spins++
                    }
                    val replacement = activeLink
                    if (replacement != null && replacement !== target && replacement.writeBlocking(scratchBuf, 0, frameLen)) {
                        continue
                    }
                    break
                }
            }
        }

        heartbeatJob?.cancel()
        heartbeatJob = scope.launch(Dispatchers.IO) {
            while (isActive && active.get() && connectionGeneration.get() == gen) {
                delay(1_000L)
                val ping = buildHeartbeatPing()
                controlChannel.trySend(RawFrame(MsgType.HEARTBEAT_PING, ProtocolPayloadCodec.encodeHeartbeat(ping)))
                val silentMs = clockElapsedMs() - lastRxElapsed
                if (silentMs > DEAD_LINK_TIMEOUT_MS) {
                    activeLink?.close()
                    break
                }
            }
        }

        return try {
            while (active.get() && connectionGeneration.get() == gen) {
                val frame = FrameCodec.readFrame(currentLink.input) ?: break
                lastRxElapsed = clockElapsedMs()
                when (frame.type) {
                    MsgType.HELLO_ACK -> {
                        val ack = ProtocolPayloadCodec.decodeHelloAck(frame.payload)
                        activeReceiverName = ack.receiverName
                        if (!ack.lanHost.isNullOrBlank()) {
                            cachedLanHost = ack.lanHost
                            cachedLanPort = ack.lanPort
                        }
                        ack.authSecretHex?.takeIf { it.isNotBlank() }?.let { secretHex ->
                            authSecretStore.saveSecret(secretStoreKey(ack.receiverName, ack.lanHost ?: cachedLanHost), secretHex)
                        }
                        val challengeNonce = ack.authChallengeNonce
                        if (!ack.accepted && !challengeNonce.isNullOrBlank()) {
                            val secret = authSecretStore.getSecret(secretStoreKey(ack.receiverName, ack.lanHost ?: cachedLanHost))
                            val hmac = secret?.let {
                                ProtocolAuth.computeHelloHmac(it, challengeNonce, deviceId, isHandover = false)
                            } ?: ""
                            currentLink.writeBlocking(
                                FrameCodec.encode(
                                    MsgType.HELLO,
                                    ProtocolPayloadCodec.encodeHello(
                                        initialHello.copy(authChallenge = challengeNonce, authHmac = hmac)
                                    )
                                )
                            )
                            continue
                        }
                        when (ack.arbitrationState) {
                            ArbitrationState.ACTIVE, ArbitrationState.HANDOVER_OK -> {
                                sessionActivated.set(true)
                                val label = if (currentLink.isLan) "LAN TCP" else "BT RFCOMM"
                                callbacks.onTransportConnected(
                                    label,
                                    ack.receiverName,
                                    ack.lanHost,
                                    ack.arbitrationState == ArbitrationState.HANDOVER_OK
                                )
                                val host = ack.lanHost
                                if (!currentLink.isLan && !host.isNullOrBlank() &&
                                    transportSetting == TransportModeSetting.AUTO_LAN_FIRST && !handoverAttempted
                                ) {
                                    handoverAttempted = true
                                    tryUpgradeToLan(currentLink, host, ack.lanPort, gen)?.let { upgraded ->
                                        currentLink = upgraded
                                        continue
                                    }
                                }
                            }
                            ArbitrationState.STANDBY_BUSY -> {
                                sessionActivated.set(false)
                                callbacks.onStandbyWaiting(ack.activeDeviceName)
                            }
                        }
                    }
                    MsgType.REMOTE_COMMAND -> callbacks.onRemoteCommandReceived(ProtocolPayloadCodec.decodeRemoteCommand(frame.payload))
                    MsgType.PROFILE_UPDATE -> callbacks.onProfileUpdateReceived(ProtocolPayloadCodec.decodeProfileUpdate(frame.payload))
                    MsgType.VOLUME_CONTROL -> callbacks.onVolumeControlReceived(ProtocolPayloadCodec.decodeVolumeControl(frame.payload))
                    MsgType.HEARTBEAT_PONG -> {
                        val pong = ProtocolPayloadCodec.decodeHeartbeat(frame.payload)
                        val rtt = (clockWallMs() - pong.clientTimeMs).coerceIn(0L, 5_000L)
                        lastMeasuredRttMs = rtt
                        callbacks.onHeartbeatPong(rtt, pong)
                    }
                    MsgType.ARTWORK_REQUEST -> {
                        val req = ProtocolPayloadCodec.decodeArtworkRequest(frame.payload)
                        callbacks.onArtworkRequested(req.artworkHash)
                    }
                    MsgType.SESSION_CONTROL -> {
                        val ctrl = ProtocolPayloadCodec.decodeSessionControl(frame.payload)
                        when (ctrl.action) {
                            SessionControlAction.PREEMPTED_BY_OTHER -> return DisconnectReason.PREEMPTED_BY_OTHER
                            SessionControlAction.TAKEOVER_DENIED, SessionControlAction.PREEMPT_TIMEOUT ->
                                return DisconnectReason.TAKEOVER_DENIED
                            SessionControlAction.TAKEOVER_GRANTED -> {
                                ctrl.authSecretHex?.takeIf { it.isNotBlank() }?.let { secretHex ->
                                    authSecretStore.saveSecret(secretStoreKey(activeReceiverName, cachedLanHost), secretHex)
                                }
                                sessionActivated.set(true)
                                val label = if (currentLink.isLan) "LAN TCP" else "BT RFCOMM"
                                callbacks.onTransportConnected(label, activeReceiverName, cachedLanHost, false)
                                val host = cachedLanHost
                                if (!currentLink.isLan && !host.isNullOrBlank() &&
                                    transportSetting == TransportModeSetting.AUTO_LAN_FIRST && !handoverAttempted
                                ) {
                                    handoverAttempted = true
                                    tryUpgradeToLan(currentLink, host, cachedLanPort, gen)?.let { upgraded ->
                                        currentLink = upgraded
                                        continue
                                    }
                                }
                            }
                            SessionControlAction.BYE -> return DisconnectReason.USER_STOP
                            else -> Unit
                        }
                    }
                    else -> Unit
                }
            }
            if (active.get() && connectionGeneration.get() == gen) DisconnectReason.UNEXPECTED_DROP else DisconnectReason.USER_STOP
        } catch (_: Throwable) {
            if (active.get() && connectionGeneration.get() == gen) DisconnectReason.UNEXPECTED_DROP else DisconnectReason.USER_STOP
        } finally {
            heartbeatJob?.cancel()
            writerJob.cancel()
            currentLink.close()
            writerDispatcher.close()
        }
    }

    private fun tryUpgradeToLan(oldLink: LinkTransport, host: String, port: Int, gen: Long): LinkTransport? {
        handoverInProgress = true
        return try {
            val upgraded = performLanHandover(host, port, gen) ?: return null
            activeLink = upgraded
            oldLink.close()
            lastSentArtHash = null
            callbacks.onTransportConnected("LAN TCP", activeReceiverName, host, true)
            upgraded
        } finally {
            handoverInProgress = false
        }
    }

    private fun performLanHandover(host: String, port: Int, gen: Long): LinkTransport? {
        if (connectionGeneration.get() != gen) return null
        val tcpLink = connector.connectTcp(host, port) { closable ->
            pendingConnectClosable = closable
        }
        pendingConnectClosable = null
        if (tcpLink == null || connectionGeneration.get() != gen) {
            tcpLink?.close()
            return null
        }

        tcpLink.setReadTimeoutMs(2_000)
        val upgradeCodec = activeCodecForTransport(isLan = true, profile = latencyProfile, bitrateKbps = bitrateKbps)
        val hello = HelloPayload(
            deviceId = deviceId,
            deviceName = deviceNameProvider(),
            codec = upgradeCodec,
            bitrateKbps = bitrateKbps,
            latencyProfile = latencyProfile,
            isHandover = true,
            sourcePlatform = SourcePlatform.ANDROID
        )
        if (!tcpLink.writeBlocking(FrameCodec.encode(MsgType.HELLO, ProtocolPayloadCodec.encodeHello(hello)))) {
            tcpLink.close()
            return null
        }

        val confirmed = runCatching {
            val frame = FrameCodec.readFrame(tcpLink.input)
            if (frame?.type == MsgType.HELLO_ACK) {
                var ack = ProtocolPayloadCodec.decodeHelloAck(frame.payload)
                val resolvedHost = ack.lanHost?.takeIf { it.isNotBlank() } ?: host
                ack.authSecretHex?.takeIf { it.isNotBlank() }?.let { secretHex ->
                    authSecretStore.saveSecret(secretStoreKey(ack.receiverName, resolvedHost), secretHex)
                }
                val challengeNonce = ack.authChallengeNonce
                if (!ack.accepted && !challengeNonce.isNullOrBlank()) {
                    val secret = authSecretStore.getSecret(secretStoreKey(ack.receiverName, resolvedHost))
                    val hmac = secret?.let {
                        ProtocolAuth.computeHelloHmac(it, challengeNonce, deviceId, isHandover = true)
                    } ?: ""
                    val authReply = hello.copy(authChallenge = challengeNonce, authHmac = hmac)
                    if (!tcpLink.writeBlocking(FrameCodec.encode(MsgType.HELLO, ProtocolPayloadCodec.encodeHello(authReply)))) {
                        return@runCatching false
                    }
                    val frame2 = FrameCodec.readFrame(tcpLink.input)
                    if (frame2?.type != MsgType.HELLO_ACK) return@runCatching false
                    ack = ProtocolPayloadCodec.decodeHelloAck(frame2.payload)
                }
                ack.accepted && ack.arbitrationState == ArbitrationState.HANDOVER_OK
            } else {
                false
            }
        }.getOrDefault(false)

        if (!confirmed || connectionGeneration.get() != gen) {
            tcpLink.close()
            return null
        }
        tcpLink.setReadTimeoutMs(0)
        codecMode = upgradeCodec
        return tcpLink
    }

    private fun connectBestLink(gen: Long): LinkTransport? {
        val lanIp = cachedLanHost
        if (transportSetting != TransportModeSetting.BLUETOOTH_ONLY && !lanIp.isNullOrBlank()) {
            val link = connector.connectTcp(lanIp, cachedLanPort) { pendingConnectClosable = it }
            pendingConnectClosable = null
            if (connectionGeneration.get() != gen) {
                link?.close()
                return null
            }
            if (link != null) return link
        }
        val btAddr = targetBtAddress
        if (transportSetting != TransportModeSetting.LAN_ONLY && hasBtPermission && !btAddr.isNullOrBlank()) {
            val bt = connector.connectBluetooth(btAddr) { pendingConnectClosable = it }
            pendingConnectClosable = null
            if (connectionGeneration.get() != gen) {
                bt?.close()
                return null
            }
            if (bt != null) return bt
        }
        return null
    }

    private fun clearQueues() {
        clearingQueues.set(true)
        try {
            while (controlChannel.tryReceive().isSuccess) Unit
            while (true) {
                val pkt = audioChannel.tryReceive().getOrNull() ?: break
                onAudioPacketConsumed(pkt)
            }
        } finally {
            clearingQueues.set(false)
        }
    }

    internal fun audioOverflowCountForTest(): Long = audioOverflowCount.get()

    private fun secretStoreKey(receiverName: String?, host: String?): String =
        Companion.secretStoreKey(receiverName, host)

    companion object {
        internal fun secretStoreKey(receiverName: String?, host: String?): String {
            val cleanName = receiverName?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            val cleanHost = host?.trim()?.takeIf { it.isNotEmpty() }
            return when {
                cleanName != null && cleanHost != null -> "pair:$cleanName@$cleanHost"
                cleanHost != null -> "host:$cleanHost"
                cleanName != null -> "name:$cleanName"
                else -> "default"
            }
        }
        val SERVICE_UUID: UUID = UUID.fromString("7d8e9a10-4b2c-4f31-9a8d-2c5e7b1048f2")
        const val AUDIO_CHANNEL_CAPACITY: Int = 128
        const val LAN_TCP_SOCKET_BUFFER_BYTES: Int = 256 * 1024
        const val SOCKET_STREAM_BUFFER_BYTES: Int = 32_768
        const val TCP_TRAFFIC_CLASS_LOW_DELAY: Int = 0x10
        const val WRITER_THREAD_NAME: String = "WaveBridgeNetWriter"
        private const val AUTH_PREFS_NAME = "wavebridge_phone_lan_auth"
        private const val INITIAL_WRITER_SCRATCH_BYTES = 4_096
        private const val DEAD_LINK_TIMEOUT_MS = 5_000L
        private const val SLOW_WRITE_WARN_MS = 25L
        private const val LAG_WARN_THROTTLE_MS = 2_500L
        private const val TAG = "WaveBridgeNet"
    }
}
