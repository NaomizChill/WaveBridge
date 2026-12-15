package com.ilya.tvstream.receiver.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.SharedPreferences
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.content.edit
import com.ilya.tvstream.receiver.R
import com.ilya.tvstream.receiver.network.LanAddressResolver
import com.ilya.tvstream.receiver.ui.TvSourceDeviceUi
import com.ilya.tvstream.shared.protocol.AlbumArtPacket
import com.ilya.tvstream.shared.protocol.ArbitrationState
import com.ilya.tvstream.shared.protocol.ArtworkRequestPayload
import com.ilya.tvstream.shared.protocol.AudioFrameFlags
import com.ilya.tvstream.shared.protocol.AudioFramePacket
import com.ilya.tvstream.shared.protocol.AudioQualityPolicy
import com.ilya.tvstream.shared.protocol.FrameCodec
import com.ilya.tvstream.shared.protocol.HeartbeatPayload
import com.ilya.tvstream.shared.protocol.HelloAckPayload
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
import com.ilya.tvstream.shared.session.ArbitrationOutcome
import com.ilya.tvstream.shared.session.DeviceArbitrationStateMachine
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.LinkedHashSet
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

interface ReceiverServerCallbacks {
    fun onSessionActiveChanged(
        activeDeviceName: String?,
        isLan: Boolean,
        latencyProfile: LatencyProfile,
        bitrateKbps: Int,
        codecLabel: String
    )
    fun onSessionActiveChanged(
        activeDeviceName: String?,
        isLan: Boolean,
        latencyProfile: LatencyProfile,
        bitrateKbps: Int,
        codecLabel: String,
        sourcePlatform: String
    ) {
        onSessionActiveChanged(activeDeviceName, isLan, latencyProfile, bitrateKbps, codecLabel)
    }
    fun onStreamResetNeeded()
    fun onAudioPacketReceived(packet: AudioFramePacket, isLan: Boolean)
    fun onNowPlayingReceived(payload: NowPlayingPayload, cachedArt: ByteArray?)
    fun onArtworkReceived(hash: String, bytes: ByteArray)
    fun onProfileUpdateReceived(update: ProfileUpdatePayload)
    fun onLyricsReceived(payload: LyricsPayload)
    fun onVolumeControlReceived(payload: com.ilya.tvstream.shared.protocol.VolumeControlPayload)
    fun onHeartbeatUpdated(rttMs: Long, transportLabel: String)
    fun onRemoteHeartbeatCommands(ping: HeartbeatPayload) {}
    fun onTakeoverPrompt(pendingDeviceName: String?, remainingSec: Int)
    fun onDeviceTrustPrompt(pendingDeviceName: String?, remainingSec: Int) {}
    fun onTrustedPhonesChanged(count: Int) {}
    fun provideCurrentHeartbeatStats(): HeartbeatPayload
}

interface TcpDeviceTrustStore {
    fun isTrusted(deviceId: String): Boolean
    fun trust(deviceId: String)
    fun sharedSecretHex(deviceId: String): String? = null
    fun trustWithSecret(deviceId: String): String? {
        trust(deviceId)
        return null
    }
    fun revokeTrust(deviceId: String) {}
    fun trustedDeviceIds(): Set<String> = emptySet()
    fun clearAll() {}
}

class SharedPreferencesTcpDeviceTrustStore(
    private val prefs: SharedPreferences,
    private val key: String = KEY_TRUSTED_TCP_DEVICE_IDS
) : TcpDeviceTrustStore {
    override fun isTrusted(deviceId: String): Boolean = sharedSecretHex(deviceId) != null

    override fun trust(deviceId: String) {
        trustWithSecret(deviceId)
    }

    override fun sharedSecretHex(deviceId: String): String? {
        if (deviceId.isBlank()) return null
        return synchronized(this) {
            prefs.getString(secretKeyFor(deviceId), null)?.takeIf { ProtocolAuth.isValidSecretHex(it) }
        }
    }

    override fun trustWithSecret(deviceId: String): String? {
        if (deviceId.isBlank()) return null
        val freshSecret = ProtocolAuth.generateSecretHex()
        synchronized(this) {
            val next = LinkedHashSet(prefs.getStringSet(key, emptySet()).orEmpty())
            next.add(deviceId)
            prefs.edit {
                putStringSet(key, next)
                putString(secretKeyFor(deviceId), freshSecret)
            }
        }
        return freshSecret
    }

    override fun revokeTrust(deviceId: String) {
        if (deviceId.isBlank()) return
        synchronized(this) {
            val next = LinkedHashSet(prefs.getStringSet(key, emptySet()).orEmpty())
            next.remove(deviceId)
            prefs.edit {
                putStringSet(key, next)
                remove(secretKeyFor(deviceId))
            }
        }
    }

    override fun trustedDeviceIds(): Set<String> = synchronized(this) {
        prefs.getStringSet(key, emptySet()).orEmpty().toSet()
    }

    override fun clearAll() {
        synchronized(this) {
            val ids = prefs.getStringSet(key, emptySet()).orEmpty()
            val secretKeys = prefs.all.keys.filter { it.startsWith(KEY_TRUST_SECRET_PREFIX) }
            prefs.edit {
                remove(key)
                ids.forEach { remove(secretKeyFor(it)) }
                secretKeys.forEach { remove(it) }
            }
        }
    }

    private fun secretKeyFor(deviceId: String): String = "$KEY_TRUST_SECRET_PREFIX$deviceId"

    companion object {
        private const val KEY_TRUSTED_TCP_DEVICE_IDS = "trusted_tcp_device_ids"
        private const val KEY_TRUST_SECRET_PREFIX = "trusted_tcp_secret_"
    }
}

/**
 * Dual-transport server listening on BT RFCOMM and LAN TCP (`0.0.0.0:47820`).
 * Synchronizes arbitration transitions, flushes closing control frames before closing sockets,
 * and closes server sockets on stop.
 */
class ReceiverStreamServer(
    private val context: Context,
    private val scope: CoroutineScope,
    private val callbacks: ReceiverServerCallbacks,
    private val tcpPort: Int = LAN_TCP_PORT,
    private val enableNsd: Boolean = true,
    private val enableBluetooth: Boolean = true,
    private val lanIpProvider: () -> String? = { LanAddressResolver.resolveCurrentLanIpv4() },
    private val receiverNameProvider: () -> String = { Build.MODEL },
    private val clockElapsedMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val clockWallMs: () -> Long = { System.currentTimeMillis() },
    private val tcpTrustStore: TcpDeviceTrustStore = SharedPreferencesTcpDeviceTrustStore(
        context.getSharedPreferences(TRUST_PREFS_NAME, Context.MODE_PRIVATE)
    )
) {
    private val arbitrationLock = Any()
    private val arbitration = DeviceArbitrationStateMachine()
    private val sessionsByDevice = ConcurrentHashMap<String, ClientConnection>()
    private val allConnections = ConcurrentHashMap.newKeySet<ClientConnection>()
    private val artworkLru = object : LinkedHashMap<String, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?): Boolean = size > 16
    }

    private var tcpServerSocket: ServerSocket? = null
    private var btServerSocket: BluetoothServerSocket? = null
    private var tcpAcceptJob: Job? = null
    private var btAcceptJob: Job? = null
    private var watchdogJob: Job? = null
    private var promptCountdownJob: Job? = null
    private var nsdManager: NsdManager? = null
    private var nsdListener: NsdManager.RegistrationListener? = null

    @Volatile private var currentActiveConn: ClientConnection? = null
    @Volatile private var pendingChallengerDeviceId: String? = null
    @Volatile private var pendingTrustConn: ClientConnection? = null
    private val running = AtomicBoolean(false)

    internal fun acceptStreamForTest(
        isLan: Boolean,
        input: InputStream,
        output: OutputStream,
        closable: Closeable
    ) {
        handleAcceptedSocket(isLan = isLan, input = input, output = output, closable = closable)
    }

    fun boundTcpPort(): Int = tcpServerSocket?.localPort ?: tcpPort

    fun start(hasBtPermission: Boolean) {
        if (!running.compareAndSet(false, true)) return
        startTcpServer()
        if (enableBluetooth && hasBtPermission) {
            restartBluetoothAcceptLoop()
        }
        startWatchdog()
    }

    fun restartBluetoothAcceptLoop() {
        if (!running.get() || !enableBluetooth) return
        btAcceptJob?.cancel()
        runCatching { btServerSocket?.close() }
        btServerSocket = null

        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return
        val adapter = manager.adapter ?: return
        if (!adapter.isEnabled) return

        btAcceptJob = scope.launch(Dispatchers.IO) {
            while (isActive && running.get()) {
                var server: BluetoothServerSocket? = null
                try {
                    @SuppressLint("MissingPermission")
                    val opened = adapter.listenUsingRfcommWithServiceRecord("WaveBridgeAudio", SERVICE_UUID)
                    server = opened
                    btServerSocket = opened
                    while (isActive && running.get()) {
                        val btSocket: BluetoothSocket = opened.accept()
                        handleAcceptedSocket(
                            isLan = false,
                            input = btSocket.inputStream,
                            output = btSocket.outputStream,
                            closable = btSocket
                        )
                    }
                } catch (_: SecurityException) {
                    break
                } catch (_: Throwable) {
                    if (!running.get()) break
                    delay(1_500L)
                } finally {
                    runCatching { server?.close() }
                    if (btServerSocket === server) btServerSocket = null
                }
            }
        }
    }

    fun readBondedPhoneNames(hasBtPermission: Boolean): List<String> {
        if (!hasBtPermission) return emptyList()
        return runCatching {
            val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            @SuppressLint("MissingPermission")
            adapter?.bondedDevices.orEmpty().mapNotNull { it.name }.distinct()
        }.getOrDefault(emptyList())
    }

    fun readAdapterName(hasBtPermission: Boolean): String {
        if (!hasBtPermission) return Build.MODEL
        return runCatching {
            val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            @SuppressLint("MissingPermission")
            adapter?.name
        }.getOrNull() ?: Build.MODEL
    }

    private fun startTcpServer() {
        tcpAcceptJob = scope.launch(Dispatchers.IO) {
            while (isActive && running.get()) {
                var server: ServerSocket? = null
                try {
                    // Construct unbound so SO_REUSEADDR and enlarged RCVBUF take effect before listen/SYN-ACK
                    server = ServerSocket().apply {
                        reuseAddress = true
                        receiveBufferSize = LAN_TCP_SOCKET_BUFFER_BYTES
                        bind(InetSocketAddress(tcpPort))
                    }
                    tcpServerSocket = server
                    if (enableNsd) registerNsd()
                    while (isActive && running.get()) {
                        val socket: Socket = server.accept()
                        if (!LanAddressResolver.isTrustedLocalClientAddress(socket.inetAddress)) {
                            runCatching { socket.close() }
                            continue
                        }
                        configureAcceptedTcpSocket(socket)
                        handleAcceptedSocket(
                            isLan = true,
                            input = socket.getInputStream(),
                            output = socket.getOutputStream(),
                            closable = socket
                        )
                    }
                } catch (_: Throwable) {
                    if (!running.get()) break
                    delay(1_000L)
                } finally {
                    runCatching { server?.close() }
                    if (tcpServerSocket === server) tcpServerSocket = null
                }
            }
        }
    }

    private fun registerNsd() {
        runCatching {
            val mgr = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
            nsdManager = mgr
            val info = NsdServiceInfo().apply {
                serviceName = "WaveBridge-${receiverNameProvider()}"
                serviceType = "_wavebridge._tcp."
                port = boundTcpPort()
            }
            val listener = object : NsdManager.RegistrationListener {
                override fun onRegistrationFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) {}
                override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) {}
                override fun onServiceRegistered(serviceInfo: NsdServiceInfo?) {}
                override fun onServiceUnregistered(serviceInfo: NsdServiceInfo?) {}
            }
            nsdListener = listener
            mgr.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        }
    }

    private fun startWatchdog() {
        watchdogJob = scope.launch(Dispatchers.IO) {
            while (isActive && running.get()) {
                delay(2_000L)
                val now = clockElapsedMs()
                for (conn in allConnections) {
                    if (conn === pendingTrustConn) continue
                    val limit = if (conn.deviceId == null) UNAUTH_TIMEOUT_MS else DEAD_LINK_TIMEOUT_MS
                    val idleMs = now - conn.lastRxElapsedMs
                    if (idleMs > limit) {
                        conn.closeNow()
                    }
                }
            }
        }
    }

    private fun handleAcceptedSocket(isLan: Boolean, input: InputStream, output: OutputStream, closable: Closeable) {
        val bufferedInput = BufferedInputStream(input, SOCKET_STREAM_BUFFER_BYTES)
        val conn = ClientConnection(
            isLan = isLan,
            closable = closable,
            scope = scope,
            output = output,
            initialElapsedMs = clockElapsedMs(),
            clockElapsedMs = clockElapsedMs
        )
        allConnections.add(conn)
        scope.launch(Dispatchers.IO) {
            val readScratch = FrameCodec.ReadScratch()
            try {
                while (isActive && running.get()) {
                    val hasFrame = FrameCodec.readNextFrame(bufferedInput, readScratch) { type, payloadBuf, length ->
                        conn.lastRxElapsedMs = clockElapsedMs()
                        dispatchFrame(conn, type, payloadBuf, length)
                    }
                    if (!hasFrame) break
                }
            } catch (_: Throwable) {
            } finally {
                onConnectionClosed(conn)
            }
        }
    }

    private fun dispatchFrame(conn: ClientConnection, type: MsgType, payloadBuf: ByteArray, length: Int) {
        when (type) {
            MsgType.HELLO -> {
                val payload = if (length == 0) EMPTY_FRAME_BYTES else payloadBuf.copyOf(length)
                handleHello(conn, ProtocolPayloadCodec.decodeHello(payload))
            }
            MsgType.AUDIO_FRAME -> {
                if (conn === currentActiveConn && !conn.superseded) {
                    val pkt = AudioFramePacket.fromByteArray(payloadBuf, offset = 0, length = length)
                    val audible = (pkt.flags and AudioFrameFlags.SILENCE_DTX) == 0 && pkt.payload.isNotEmpty()
                    val now = clockElapsedMs()
                    val prev = conn.prevAudioRxElapsedMs
                    conn.prevAudioRxElapsedMs = now
                    if (prev > 0L && audible && now - prev > RX_GAP_WARN_MS &&
                        now - conn.lastRxGapLogMs >= LAG_WARN_THROTTLE_MS
                    ) {
                        conn.lastRxGapLogMs = now
                        runCatching {
                            Log.w(TAG, "Audio RX gap ${now - prev}ms (seq=${pkt.seq}, isLan=${conn.isLan})")
                        }
                    }
                    conn.deviceId?.let {
                        synchronized(arbitrationLock) {
                            arbitration.onAudioActivity(it, audible, now)
                        }
                    }
                    callbacks.onAudioPacketReceived(pkt, conn.isLan)
                }
            }
            MsgType.NOW_PLAYING -> {
                if (conn === currentActiveConn && !conn.superseded) {
                    val payload = if (length == 0) EMPTY_FRAME_BYTES else payloadBuf.copyOf(length)
                    val np = ProtocolPayloadCodec.decodeNowPlaying(payload)
                    val hash = np.artworkHash
                    val artBytes = hash?.let { h -> synchronized(artworkLru) { artworkLru[h] } }
                    if (hash != null && artBytes == null) {
                        val req = ProtocolPayloadCodec.encodeArtworkRequest(ArtworkRequestPayload(hash))
                        conn.send(MsgType.ARTWORK_REQUEST, req)
                    }
                    callbacks.onNowPlayingReceived(np, artBytes)
                }
            }
            MsgType.ALBUM_ART -> {
                if (conn === currentActiveConn && !conn.superseded) {
                    val payload = if (length == 0) EMPTY_FRAME_BYTES else payloadBuf.copyOf(length)
                    val pkt = AlbumArtPacket.fromByteArray(payload)
                    synchronized(artworkLru) { artworkLru[pkt.artworkHash] = pkt.jpegBytes }
                    callbacks.onArtworkReceived(pkt.artworkHash, pkt.jpegBytes)
                }
            }
            MsgType.PROFILE_UPDATE -> {
                if (conn === currentActiveConn && !conn.superseded) {
                    val payload = if (length == 0) EMPTY_FRAME_BYTES else payloadBuf.copyOf(length)
                    callbacks.onProfileUpdateReceived(ProtocolPayloadCodec.decodeProfileUpdate(payload))
                }
            }
            MsgType.LYRICS_UPDATE -> {
                if (conn === currentActiveConn && !conn.superseded) {
                    val payload = if (length == 0) EMPTY_FRAME_BYTES else payloadBuf.copyOf(length)
                    callbacks.onLyricsReceived(ProtocolPayloadCodec.decodeLyricsUpdate(payload))
                }
            }
            MsgType.VOLUME_CONTROL -> {
                if (conn === currentActiveConn && !conn.superseded) {
                    val payload = if (length == 0) EMPTY_FRAME_BYTES else payloadBuf.copyOf(length)
                    callbacks.onVolumeControlReceived(ProtocolPayloadCodec.decodeVolumeControl(payload))
                }
            }
            MsgType.HEARTBEAT_PING -> {
                val payload = if (length == 0) EMPTY_FRAME_BYTES else payloadBuf.copyOf(length)
                val ping = ProtocolPayloadCodec.decodeHeartbeat(payload)
                val now = clockWallMs()
                val rtt = if (ping.measuredRttMs >= 0L) {
                    ping.measuredRttMs.coerceIn(0L, 5_000L)
                } else {
                    (now - ping.clientTimeMs).coerceIn(0L, 5_000L)
                }
                if (conn === currentActiveConn && !conn.superseded) {
                    callbacks.onRemoteHeartbeatCommands(ping)
                }
                val stats = callbacks.provideCurrentHeartbeatStats().copy(
                    clientTimeMs = ping.clientTimeMs,
                    transportName = if (conn.isLan) "LAN TCP" else "BT RFCOMM",
                    measuredRttMs = rtt
                )
                conn.send(MsgType.HEARTBEAT_PONG, ProtocolPayloadCodec.encodeHeartbeat(stats))
                if (conn === currentActiveConn && !conn.superseded) {
                    callbacks.onHeartbeatUpdated(rtt, stats.transportName)
                }
            }
            MsgType.SESSION_CONTROL -> {
                val payload = if (length == 0) EMPTY_FRAME_BYTES else payloadBuf.copyOf(length)
                val ctrl = ProtocolPayloadCodec.decodeSessionControl(payload)
                if (ctrl.action == SessionControlAction.BYE) {
                    conn.closeNow()
                }
            }
            else -> Unit
        }
    }

    private fun handleHello(conn: ClientConnection, hello: HelloPayload) {
        if (hello.deviceId.isBlank() || hello.deviceId.length > 128) {
            conn.closeNow()
            return
        }
        val normalizedPlatform = SourcePlatform.normalizeWireValue(hello.sourcePlatform)
        val safeDeviceName = hello.deviceName.trim()
            .ifBlank { SourcePlatform.fallbackDeviceName(normalizedPlatform) }
            .take(48)
        val lanHost = lanIpProvider()

        var isTrusted = !conn.isLan || tcpTrustStore.isTrusted(hello.deviceId)
        var effectiveHandover = hello.isHandover
        val storedSecret = if (conn.isLan) tcpTrustStore.sharedSecretHex(hello.deviceId) else null
        if (conn.isLan && isTrusted && storedSecret != null && conn.authenticatedLanDeviceId != hello.deviceId) {
            if (hello.authChallenge == null) {
                val nonce = ProtocolAuth.generateChallengeNonce()
                conn.pendingChallengeNonce = nonce
                conn.pendingChallengeDeviceId = hello.deviceId
                conn.lastRxElapsedMs = clockElapsedMs()
                conn.send(
                    MsgType.HELLO_ACK,
                    ProtocolPayloadCodec.encodeHelloAck(
                        HelloAckPayload(
                            accepted = false,
                            sessionId = hello.deviceId.take(8),
                            receiverName = receiverNameProvider(),
                            arbitrationState = ArbitrationState.STANDBY_BUSY,
                            activeDeviceName = currentActiveConn?.deviceName,
                            lanHost = lanHost,
                            lanPort = boundTcpPort(),
                            authChallengeNonce = nonce
                        )
                    )
                )
                return
            }
            val expectedNonce = conn.pendingChallengeNonce
            val expectedDevId = conn.pendingChallengeDeviceId
            conn.pendingChallengeNonce = null
            conn.pendingChallengeDeviceId = null
            val verified = expectedNonce != null &&
                expectedDevId == hello.deviceId &&
                hello.authChallenge == expectedNonce &&
                ProtocolAuth.verifyHelloHmac(
                    secretHex = storedSecret,
                    nonce = expectedNonce,
                    deviceId = hello.deviceId,
                    isHandover = hello.isHandover,
                    providedHmac = hello.authHmac
                )
            if (verified) {
                conn.authenticatedLanDeviceId = hello.deviceId
            } else {
                // Require TV user confirmation without erasing the existing owner's trusted LAN secret.
                isTrusted = false
                effectiveHandover = false
            }
        }

        conn.deviceId = hello.deviceId
        conn.deviceName = safeDeviceName
        conn.sourcePlatform = normalizedPlatform
        conn.bitrateKbps = hello.bitrateKbps
        conn.latencyProfile = hello.latencyProfile
        conn.codecLabel = AudioQualityPolicy.formatCodecLabel(hello.codec)
        conn.lastRxElapsedMs = clockElapsedMs()

        if (conn.isLan && !isTrusted) {
            val promptAccepted: Boolean
            synchronized(arbitrationLock) {
                if (pendingTrustConn === conn) return
                promptAccepted = pendingTrustConn == null && pendingChallengerDeviceId == null
                if (promptAccepted) {
                    pendingTrustConn = conn
                }
            }
            val standbyAck = HelloAckPayload(
                accepted = false,
                sessionId = hello.deviceId.take(8),
                receiverName = receiverNameProvider(),
                arbitrationState = ArbitrationState.STANDBY_BUSY,
                activeDeviceName = currentActiveConn?.deviceName,
                lanHost = lanHost,
                lanPort = boundTcpPort()
            )
            if (!promptAccepted) {
                rejectBusyPrompt(conn, standbyAck)
                return
            }
            conn.send(MsgType.HELLO_ACK, ProtocolPayloadCodec.encodeHelloAck(standbyAck))
            startTrustPromptTimer(conn, safeDeviceName)
            return
        }

        var busyPromptBlocked = false
        var applied: ArbitrationApplyResult? = null
        synchronized(arbitrationLock) {
            val activeId = currentActiveConn?.deviceId
            val anotherPromptActive = pendingTrustConn != null ||
                (pendingChallengerDeviceId != null && pendingChallengerDeviceId != hello.deviceId)
            if (anotherPromptActive && activeId != null && activeId != hello.deviceId) {
                busyPromptBlocked = true
            } else {
                applied = applyArbitrationOutcomeLocked(
                    conn = conn,
                    deviceId = hello.deviceId,
                    deviceName = safeDeviceName,
                    isHandover = effectiveHandover
                )
            }
        }
        if (busyPromptBlocked) {
            rejectBusyPrompt(
                conn,
                HelloAckPayload(
                    accepted = false,
                    sessionId = hello.deviceId.take(8),
                    receiverName = receiverNameProvider(),
                    arbitrationState = ArbitrationState.STANDBY_BUSY,
                    activeDeviceName = currentActiveConn?.deviceName,
                    lanHost = lanHost,
                    lanPort = boundTcpPort()
                )
            )
            return
        }
        val result = applied ?: return
        val ackState = result.ackState

        val provisionedBtSecret = if (!conn.isLan && ackState != ArbitrationState.STANDBY_BUSY) {
            val existing = tcpTrustStore.sharedSecretHex(hello.deviceId)
            existing ?: tcpTrustStore.trustWithSecret(hello.deviceId)?.also {
                callbacks.onTrustedPhonesChanged(trustedPhoneCount())
            }
        } else {
            null
        }
        val ack = HelloAckPayload(
            accepted = ackState != ArbitrationState.STANDBY_BUSY,
            sessionId = hello.deviceId.take(8),
            receiverName = receiverNameProvider(),
            arbitrationState = ackState,
            activeDeviceName = currentActiveConn?.deviceName,
            lanHost = lanHost,
            lanPort = boundTcpPort(),
            authSecretHex = provisionedBtSecret
        )
        // Send HELLO_ACK on replacement socket FIRST before closing old handover socket!
        conn.send(MsgType.HELLO_ACK, ProtocolPayloadCodec.encodeHelloAck(ack))
        dispatchAppliedSideEffects(result, context.getString(R.string.tv_ctrl_preempted))
    }

    private fun rejectBusyPrompt(conn: ClientConnection, standbyAck: HelloAckPayload) {
        conn.send(MsgType.HELLO_ACK, ProtocolPayloadCodec.encodeHelloAck(standbyAck))
        conn.sendAndClose(
            MsgType.SESSION_CONTROL,
            ProtocolPayloadCodec.encodeSessionControl(
                SessionControlPayload(SessionControlAction.TAKEOVER_DENIED, context.getString(R.string.tv_ctrl_busy))
            )
        )
    }

    private fun dispatchAppliedSideEffects(
        applied: ArbitrationApplyResult,
        preemptedMessage: String,
        deferHandoverClose: Boolean = true
    ) {
        applied.staleImmediate?.closeNow()
        applied.staleDeferredForHandover?.let { prev ->
            if (deferHandoverClose) {
                scope.launch(Dispatchers.IO) {
                    delay(300L)
                    prev.closeNow()
                }
            } else {
                prev.closeNow()
            }
        }
        applied.preemptedOldConn?.sendAndClose(
            MsgType.SESSION_CONTROL,
            ProtocolPayloadCodec.encodeSessionControl(
                SessionControlPayload(SessionControlAction.PREEMPTED_BY_OTHER, preemptedMessage)
            )
        )
        applied.promptPendingName?.let { startTakeoverPromptTimer(it) }
    }

    private data class ArbitrationApplyResult(
        val ackState: ArbitrationState,
        val staleImmediate: ClientConnection? = null,
        val staleDeferredForHandover: ClientConnection? = null,
        val preemptedOldConn: ClientConnection? = null,
        val promptPendingName: String? = null
    )

    private fun applyArbitrationOutcomeLocked(
        conn: ClientConnection,
        deviceId: String,
        deviceName: String,
        isHandover: Boolean
    ): ArbitrationApplyResult {
        val staleSameDevice = sessionsByDevice[deviceId]?.takeIf { it !== conn }?.also { it.superseded = true }
        val outcome = arbitration.onConnect(
            deviceId = deviceId,
            deviceName = deviceName,
            isHandover = isHandover,
            nowMs = clockElapsedMs()
        )
        sessionsByDevice[deviceId] = conn
        return when (outcome) {
            ArbitrationOutcome.AcceptedActive -> {
                promoteConnectionLocked(conn, isFreshSession = true)
                ArbitrationApplyResult(ArbitrationState.ACTIVE, staleImmediate = staleSameDevice)
            }
            ArbitrationOutcome.HandoverSwapped -> {
                promoteConnectionLocked(conn, isFreshSession = false)
                ArbitrationApplyResult(ArbitrationState.HANDOVER_OK, staleDeferredForHandover = staleSameDevice)
            }
            is ArbitrationOutcome.AutoPreempted -> {
                val preempted = sessionsByDevice.remove(outcome.previousDeviceId)
                promoteConnectionLocked(conn, isFreshSession = true)
                ArbitrationApplyResult(
                    ArbitrationState.ACTIVE,
                    staleImmediate = staleSameDevice,
                    preemptedOldConn = preempted
                )
            }
            is ArbitrationOutcome.StandbyPendingPrompt -> {
                pendingChallengerDeviceId = deviceId
                ArbitrationApplyResult(
                    ArbitrationState.STANDBY_BUSY,
                    staleImmediate = staleSameDevice,
                    promptPendingName = outcome.pendingDeviceName
                )
            }
        }
    }

    private fun promoteConnectionLocked(conn: ClientConnection, isFreshSession: Boolean) {
        if (isFreshSession) {
            callbacks.onStreamResetNeeded()
        }
        currentActiveConn = conn
        callbacks.onSessionActiveChanged(
            activeDeviceName = conn.deviceName
                ?: context.getString(TvSourceDeviceUi.resolve(conn.sourcePlatform).fallbackDeviceNameRes),
            isLan = conn.isLan,
            latencyProfile = conn.latencyProfile,
            bitrateKbps = conn.bitrateKbps,
            codecLabel = conn.codecLabel,
            sourcePlatform = conn.sourcePlatform
        )
    }

    private fun startTakeoverPromptTimer(deviceName: String) {
        promptCountdownJob?.cancel()
        promptCountdownJob = scope.launch {
            for (sec in 10 downTo 1) {
                callbacks.onTakeoverPrompt(deviceName, sec)
                delay(1_000L)
            }
            callbacks.onTakeoverPrompt(null, 0)
            val rejectedConn: ClientConnection?
            synchronized(arbitrationLock) {
                pendingChallengerDeviceId = null
                val rejectedId = arbitration.onPromptTimeout()
                rejectedConn = rejectedId?.let { sessionsByDevice.remove(it) }
            }
            rejectedConn?.sendAndClose(
                MsgType.SESSION_CONTROL,
                ProtocolPayloadCodec.encodeSessionControl(
                    SessionControlPayload(SessionControlAction.PREEMPT_TIMEOUT, context.getString(R.string.tv_ctrl_preempt_timeout))
                )
            )
        }
    }

    private fun startTrustPromptTimer(conn: ClientConnection, deviceName: String) {
        promptCountdownJob?.cancel()
        promptCountdownJob = scope.launch {
            for (sec in 10 downTo 1) {
                callbacks.onDeviceTrustPrompt(deviceName, sec)
                delay(1_000L)
            }
            callbacks.onDeviceTrustPrompt(null, 0)
            val timedOutConn: ClientConnection?
            synchronized(arbitrationLock) {
                if (pendingTrustConn === conn) {
                    pendingTrustConn = null
                    timedOutConn = conn
                } else {
                    timedOutConn = null
                }
            }
            timedOutConn?.sendAndClose(
                MsgType.SESSION_CONTROL,
                ProtocolPayloadCodec.encodeSessionControl(
                    SessionControlPayload(SessionControlAction.PREEMPT_TIMEOUT, context.getString(R.string.tv_ctrl_preempt_timeout))
                )
            )
        }
    }

    fun respondToTakeover(accept: Boolean) {
        promptCountdownJob?.cancel()

        val trustConn = synchronized(arbitrationLock) {
            val currentTrust = pendingTrustConn
            pendingTrustConn = null
            currentTrust
        }
        if (trustConn != null) {
            callbacks.onDeviceTrustPrompt(null, 0)
            if (!accept) {
                trustConn.sendAndClose(
                    MsgType.SESSION_CONTROL,
                    ProtocolPayloadCodec.encodeSessionControl(
                        SessionControlPayload(SessionControlAction.TAKEOVER_DENIED, context.getString(R.string.tv_ctrl_rejected))
                    )
                )
                return
            }
            val trustedId = trustConn.deviceId
            val trustedName = trustConn.deviceName
                ?: context.getString(TvSourceDeviceUi.resolve(trustConn.sourcePlatform).fallbackDeviceNameRes)
            if (trustedId.isNullOrBlank()) {
                trustConn.closeNow()
                return
            }
            val issuedSecret = tcpTrustStore.trustWithSecret(trustedId)
            callbacks.onTrustedPhonesChanged(trustedPhoneCount())
            trustConn.authenticatedLanDeviceId = trustedId

            val applied = synchronized(arbitrationLock) {
                applyArbitrationOutcomeLocked(
                    conn = trustConn,
                    deviceId = trustedId,
                    deviceName = trustedName,
                    isHandover = false
                )
            }
            dispatchAppliedSideEffects(applied, context.getString(R.string.tv_ctrl_switched), deferHandoverClose = false)
            if (applied.ackState != ArbitrationState.STANDBY_BUSY) {
                trustConn.send(
                    MsgType.SESSION_CONTROL,
                    ProtocolPayloadCodec.encodeSessionControl(
                        SessionControlPayload(
                            SessionControlAction.TAKEOVER_GRANTED,
                            context.getString(R.string.tv_ctrl_allowed),
                            authSecretHex = issuedSecret
                        )
                    )
                )
            }
            return
        }

        callbacks.onTakeoverPrompt(null, 0)

        var displacedConn: ClientConnection? = null
        var acceptedConn: ClientConnection? = null
        var rejectedConn: ClientConnection? = null
        var grantedSecretHex: String? = null

        synchronized(arbitrationLock) {
            pendingChallengerDeviceId = null
            val affectedId = arbitration.onPromptDecision(accept) ?: return
            if (accept) {
                displacedConn = sessionsByDevice.remove(affectedId)
                arbitration.activeDeviceId()?.let { newActiveId ->
                    sessionsByDevice[newActiveId]?.let { newConn ->
                        promoteConnectionLocked(newConn, isFreshSession = true)
                        acceptedConn = newConn
                        grantedSecretHex = tcpTrustStore.sharedSecretHex(newActiveId)
                            ?: if (!newConn.isLan) {
                                tcpTrustStore.trustWithSecret(newActiveId)?.also {
                                    callbacks.onTrustedPhonesChanged(trustedPhoneCount())
                                }
                            } else {
                                null
                            }
                    }
                }
            } else {
                rejectedConn = sessionsByDevice.remove(affectedId)
            }
        }

        displacedConn?.sendAndClose(
            MsgType.SESSION_CONTROL,
            ProtocolPayloadCodec.encodeSessionControl(
                SessionControlPayload(SessionControlAction.PREEMPTED_BY_OTHER, context.getString(R.string.tv_ctrl_switched))
            )
        )
        acceptedConn?.send(
            MsgType.SESSION_CONTROL,
            ProtocolPayloadCodec.encodeSessionControl(
                SessionControlPayload(
                    SessionControlAction.TAKEOVER_GRANTED,
                    context.getString(R.string.tv_ctrl_allowed),
                    authSecretHex = grantedSecretHex
                )
            )
        )
        rejectedConn?.sendAndClose(
            MsgType.SESSION_CONTROL,
            ProtocolPayloadCodec.encodeSessionControl(
                SessionControlPayload(SessionControlAction.TAKEOVER_DENIED, context.getString(R.string.tv_ctrl_rejected))
            )
        )
    }

    fun sendRemoteCommand(command: RemoteCommandPayload) {
        currentActiveConn?.send(MsgType.REMOTE_COMMAND, ProtocolPayloadCodec.encodeRemoteCommand(command))
    }

    fun sendProfileUpdate(update: ProfileUpdatePayload) {
        currentActiveConn?.send(MsgType.PROFILE_UPDATE, ProtocolPayloadCodec.encodeProfileUpdate(update))
    }

    fun sendVolumeControl(payload: VolumeControlPayload) {
        currentActiveConn?.send(MsgType.VOLUME_CONTROL, ProtocolPayloadCodec.encodeVolumeControl(payload))
    }

    fun pushImmediateHeartbeat() {
        val conn = currentActiveConn ?: return
        val stats = callbacks.provideCurrentHeartbeatStats().copy(
            transportName = if (conn.isLan) "LAN TCP" else "BT RFCOMM"
        )
        conn.send(MsgType.HEARTBEAT_PONG, ProtocolPayloadCodec.encodeHeartbeat(stats))
    }

    fun trustedPhoneCount(): Int = tcpTrustStore.trustedDeviceIds().size

    fun forgetAllTrustedPhones() {
        tcpTrustStore.clearAll()
        if (currentActiveConn?.isLan == true) {
            sendByeAndDisconnectActive()
        }
        callbacks.onTrustedPhonesChanged(0)
    }

    fun sendByeAndDisconnectActive(reason: String? = null) {
        val conn: ClientConnection
        var becameIdle = false
        var cancelBanner = false
        var cancelTrustBanner = false

        synchronized(arbitrationLock) {
            conn = currentActiveConn ?: return
            conn.superseded = true
            currentActiveConn = null
            becameIdle = true
            val id = conn.deviceId
            if (id != null && sessionsByDevice[id] === conn) {
                sessionsByDevice.remove(id)
                arbitration.onDisconnect(id)
            }
            if (pendingChallengerDeviceId != null) {
                pendingChallengerDeviceId = null
                cancelBanner = true
            }
            if (pendingTrustConn === conn) {
                pendingTrustConn = null
                cancelTrustBanner = true
            }
        }

        val effectiveReason = reason
            ?: context.getString(TvSourceDeviceUi.resolve(conn.sourcePlatform).returnedToSourceReasonRes)
        emitDisconnectCallbacks(cancelTrustBanner, cancelBanner, becameIdle)
        conn.sendAndClose(
            MsgType.SESSION_CONTROL,
            ProtocolPayloadCodec.encodeSessionControl(
                SessionControlPayload(SessionControlAction.BYE, effectiveReason)
            )
        )
    }

    private fun onConnectionClosed(conn: ClientConnection) {
        allConnections.remove(conn)
        conn.closeNow()
        var becameIdle = false
        var cancelBanner = false
        var cancelTrustBanner = false

        synchronized(arbitrationLock) {
            if (conn.superseded) return
            if (pendingTrustConn === conn) {
                pendingTrustConn = null
                cancelTrustBanner = true
            }
            val id = conn.deviceId ?: return
            if (pendingChallengerDeviceId == id) {
                pendingChallengerDeviceId = null
                cancelBanner = true
            }
            if (sessionsByDevice[id] === conn) {
                sessionsByDevice.remove(id)
                arbitration.onDisconnect(id)
            }
            if (currentActiveConn === conn) {
                currentActiveConn = null
                becameIdle = true
            }
        }

        emitDisconnectCallbacks(cancelTrustBanner, cancelBanner, becameIdle)
    }

    private fun emitDisconnectCallbacks(
        cancelTrustBanner: Boolean,
        cancelBanner: Boolean,
        becameIdle: Boolean
    ) {
        if (cancelTrustBanner) {
            promptCountdownJob?.cancel()
            callbacks.onDeviceTrustPrompt(null, 0)
        }
        if (cancelBanner) {
            promptCountdownJob?.cancel()
            callbacks.onTakeoverPrompt(null, 0)
        }
        if (becameIdle) {
            callbacks.onSessionActiveChanged(
                activeDeviceName = null,
                isLan = false,
                latencyProfile = LatencyProfile.MUSIC,
                bitrateKbps = 0,
                codecLabel = "-",
                sourcePlatform = SourcePlatform.ANDROID
            )
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        promptCountdownJob?.cancel()
        watchdogJob?.cancel()
        tcpAcceptJob?.cancel()
        btAcceptJob?.cancel()
        runCatching { tcpServerSocket?.close() }
        runCatching { btServerSocket?.close() }
        nsdListener?.let { listener -> runCatching { nsdManager?.unregisterService(listener) } }
        allConnections.forEach { it.closeNow() }
        allConnections.clear()
        sessionsByDevice.values.forEach { it.closeNow() }
        sessionsByDevice.clear()
        pendingTrustConn?.closeNow()
        pendingTrustConn = null
        currentActiveConn = null
    }

    private class ClientConnection(
        val isLan: Boolean,
        private val closable: Closeable,
        scope: CoroutineScope,
        private val output: OutputStream,
        initialElapsedMs: Long,
        private val clockElapsedMs: () -> Long
    ) {
        @Volatile var deviceId: String? = null
        @Volatile var deviceName: String? = null
        @Volatile var sourcePlatform: String = SourcePlatform.ANDROID
        @Volatile var bitrateKbps: Int = 192
        @Volatile var latencyProfile: LatencyProfile = LatencyProfile.MUSIC
        @Volatile var codecLabel: String = "Opus 20ms"
        @Volatile var lastRxElapsedMs: Long = initialElapsedMs
        @Volatile var prevAudioRxElapsedMs: Long = 0L
        @Volatile var lastRxGapLogMs: Long = 0L
        @Volatile var lastSlowWriteLogMs: Long = 0L
        @Volatile var superseded: Boolean = false
        @Volatile var pendingChallengeNonce: String? = null
        @Volatile var pendingChallengeDeviceId: String? = null
        @Volatile var authenticatedLanDeviceId: String? = null

        private val txChannel = Channel<RawFrame>(capacity = 64)
        private val closing = AtomicBoolean(false)
        private val closed = AtomicBoolean(false)

        init {
            scope.launch(Dispatchers.IO) {
                try {
                    for (frame in txChannel) {
                        val wire = FrameCodec.encode(frame.type, frame.payload)
                        val startMs = clockElapsedMs()
                        output.write(wire)
                        output.flush()
                        val elapsed = clockElapsedMs() - startMs
                        if (elapsed > SLOW_WRITE_WARN_MS && startMs - lastSlowWriteLogMs >= LAG_WARN_THROTTLE_MS) {
                            lastSlowWriteLogMs = startMs
                            runCatching {
                                Log.w(TAG, "Slow control tx ${elapsed}ms (${wire.size}B, isLan=$isLan)")
                            }
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    closed.set(true)
                    runCatching { closable.close() }
                }
            }
        }

        fun send(type: MsgType, payload: ByteArray) {
            if (!closing.get() && !closed.get()) {
                txChannel.trySend(RawFrame(type, payload))
            }
        }

        /**
         * Queues final control frame and closes txChannel so the writer coroutine flushes it before closing the socket.
         */
        fun sendAndClose(type: MsgType, payload: ByteArray) {
            if (closing.compareAndSet(false, true)) {
                txChannel.trySend(RawFrame(type, payload))
                txChannel.close()
            }
        }

        fun closeNow() {
            closing.set(true)
            if (closed.compareAndSet(false, true)) {
                txChannel.close()
                runCatching { closable.close() }
            }
        }
    }

    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("7d8e9a10-4b2c-4f31-9a8d-2c5e7b1048f2")
        const val LAN_TCP_PORT: Int = 47820
        const val LAN_TCP_SOCKET_BUFFER_BYTES: Int = 256 * 1024
        const val SOCKET_STREAM_BUFFER_BYTES: Int = 32_768
        const val TCP_LOW_DELAY_TRAFFIC_CLASS: Int = 0x10

        internal fun configureAcceptedTcpSocket(socket: Socket) {
            runCatching {
                socket.receiveBufferSize = LAN_TCP_SOCKET_BUFFER_BYTES
                socket.sendBufferSize = LAN_TCP_SOCKET_BUFFER_BYTES
            }
            runCatching { socket.tcpNoDelay = true }
            runCatching { socket.keepAlive = true }
            runCatching { socket.soTimeout = 0 }
            runCatching { socket.trafficClass = TCP_LOW_DELAY_TRAFFIC_CLASS }
        }
        private val EMPTY_FRAME_BYTES = ByteArray(0)
        private const val TRUST_PREFS_NAME = "wavebridge_tv_trust"
        private const val DEAD_LINK_TIMEOUT_MS: Long = 10_000L
        private const val UNAUTH_TIMEOUT_MS: Long = 5_000L
        private const val RX_GAP_WARN_MS: Long = 120L
        private const val SLOW_WRITE_WARN_MS: Long = 25L
        private const val LAG_WARN_THROTTLE_MS: Long = 2_500L
        private const val TAG = "WaveBridgeNet"
    }
}
