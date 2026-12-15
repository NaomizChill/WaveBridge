package com.ilya.tvstream.sender

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.ilya.tvstream.sender.transport.DisconnectReason
import com.ilya.tvstream.sender.transport.LinkTransport
import com.ilya.tvstream.sender.transport.PhoneTransportCallbacks
import com.ilya.tvstream.sender.transport.PhoneTransportManager
import com.ilya.tvstream.sender.transport.SocketLinkTransport
import com.ilya.tvstream.sender.transport.TransportConnector
import com.ilya.tvstream.sender.transport.TransportModeSetting
import com.ilya.tvstream.shared.protocol.AlbumArtPacket
import com.ilya.tvstream.shared.protocol.ArbitrationState
import com.ilya.tvstream.shared.protocol.ArtworkRequestPayload
import com.ilya.tvstream.shared.protocol.AudioCodecMode
import com.ilya.tvstream.shared.protocol.AudioFramePacket
import com.ilya.tvstream.shared.protocol.EqPreset
import com.ilya.tvstream.shared.protocol.FrameCodec
import com.ilya.tvstream.shared.protocol.HeartbeatPayload
import com.ilya.tvstream.shared.protocol.HelloAckPayload
import com.ilya.tvstream.shared.protocol.LatencyProfile
import com.ilya.tvstream.shared.protocol.LyricsLine
import com.ilya.tvstream.shared.protocol.LyricsPayload
import com.ilya.tvstream.shared.protocol.LyricsStatus
import com.ilya.tvstream.shared.protocol.MsgType
import com.ilya.tvstream.shared.protocol.NowPlayingPayload
import com.ilya.tvstream.shared.protocol.ProfileOrigin
import com.ilya.tvstream.shared.protocol.ProfileUpdatePayload
import com.ilya.tvstream.shared.protocol.ProtocolPayloadCodec
import com.ilya.tvstream.shared.protocol.RemoteAction
import com.ilya.tvstream.shared.protocol.RemoteCommandPayload
import com.ilya.tvstream.shared.protocol.SessionControlAction
import com.ilya.tvstream.shared.protocol.SessionControlPayload
import com.ilya.tvstream.shared.protocol.SourcePlatform
import com.ilya.tvstream.shared.protocol.TvVolumeMode
import com.ilya.tvstream.shared.protocol.VolumeControlPayload
import java.io.BufferedInputStream
import java.io.Closeable
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneTransportLoopbackTest {

    private lateinit var serverSocket: ServerSocket
    private lateinit var scope: CoroutineScope
    private val elapsedMs = AtomicLong(1_000L)
    private val wallMs = AtomicLong(1_700_000_000_000L)

    @Before
    fun setUp() {
        serverSocket = ServerSocket(0)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @After
    fun tearDown() {
        scope.cancel()
        runCatching { serverSocket.close() }
    }

    private fun waitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(15L)
        }
        assertTrue("Timed out after ${timeoutMs}ms", predicate())
    }

    private class RecordingCallbacks : PhoneTransportCallbacks {
        val connected = CopyOnWriteArrayList<Triple<String, String?, Boolean>>()
        val standbys = CopyOnWriteArrayList<String?>()
        val remotes = CopyOnWriteArrayList<RemoteCommandPayload>()
        val profiles = CopyOnWriteArrayList<ProfileUpdatePayload>()
        val pongs = CopyOnWriteArrayList<Pair<Long, HeartbeatPayload>>()
        val disconnected = CopyOnWriteArrayList<Pair<DisconnectReason, String>>()
        val artworkRequests = CopyOnWriteArrayList<String>()
        val volumeControls = CopyOnWriteArrayList<VolumeControlPayload>()

        override fun onTransportConnected(transportName: String, receiverName: String, discoveredLanIp: String?, isHandover: Boolean) {
            connected += Triple(transportName, discoveredLanIp, isHandover)
        }

        override fun onStandbyWaiting(activeDeviceName: String?) {
            standbys += activeDeviceName
        }

        override fun onRemoteCommandReceived(cmd: RemoteCommandPayload) {
            remotes += cmd
        }

        override fun onProfileUpdateReceived(update: ProfileUpdatePayload) {
            profiles += update
        }

        override fun onHeartbeatPong(rttMs: Long, stats: HeartbeatPayload) {
            pongs += rttMs to stats
        }

        override fun onDisconnected(reason: DisconnectReason, message: String) {
            disconnected += reason to message
        }

        override fun onVolumeControlReceived(payload: VolumeControlPayload) {
            volumeControls += payload
        }

        override fun onArtworkRequested(hash: String) {
            artworkRequests += hash
        }
    }

    @Test
    fun upgradesBtToLanViaHandoverAndStreamsAudioControlFramesWithoutWriterBreak() {
        val receivedAudioSeqs = CopyOnWriteArrayList<Long>()
        val artReqDone = CountDownLatch(1)
        val preemptDone = CountDownLatch(1)

        val serverThread = Thread {
            // 1) Accept initial "BT" link
            val btSock = serverSocket.accept()
            val btIn = BufferedInputStream(btSock.getInputStream())
            val btHelloPayload = FrameCodec.readFrame(btIn)!!.payload
            assertTrue(
                "Initial HELLO wire frame must explicitly include sourcePlatform=ANDROID",
                btHelloPayload.decodeToString().contains("\"sourcePlatform\":\"ANDROID\"")
            )
            val helloBt = ProtocolPayloadCodec.decodeHello(btHelloPayload)
            assertEquals(SourcePlatform.ANDROID, helloBt.sourcePlatform)
            assertFalse(helloBt.isHandover)

            btSock.getOutputStream().write(
                FrameCodec.encode(
                    MsgType.HELLO_ACK,
                    ProtocolPayloadCodec.encodeHelloAck(
                        HelloAckPayload(
                            accepted = true,
                            sessionId = "s1",
                            receiverName = "Living Room TV",
                            arbitrationState = ArbitrationState.ACTIVE,
                            lanHost = "127.0.0.1",
                            lanPort = serverSocket.localPort
                        )
                    )
                )
            )
            btSock.getOutputStream().flush()

            // 2) Accept handover TCP link
            val lanSock = serverSocket.accept()
            val lanIn = BufferedInputStream(lanSock.getInputStream())
            val lanHelloPayload = FrameCodec.readFrame(lanIn)!!.payload
            assertTrue(
                "Handover HELLO wire frame must explicitly include sourcePlatform=ANDROID",
                lanHelloPayload.decodeToString().contains("\"sourcePlatform\":\"ANDROID\"")
            )
            val helloLan = ProtocolPayloadCodec.decodeHello(lanHelloPayload)
            assertEquals(SourcePlatform.ANDROID, helloLan.sourcePlatform)
            assertTrue(helloLan.isHandover)

            lanSock.getOutputStream().write(
                FrameCodec.encode(
                    MsgType.HELLO_ACK,
                    ProtocolPayloadCodec.encodeHelloAck(
                        HelloAckPayload(
                            accepted = true,
                            sessionId = "s1",
                            receiverName = "Living Room TV",
                            arbitrationState = ArbitrationState.HANDOVER_OK,
                            lanHost = "127.0.0.1",
                            lanPort = serverSocket.localPort
                        )
                    )
                )
            )
            lanSock.getOutputStream().flush()

            // Wait briefly then close old BT socket
            Thread.sleep(50)
            runCatching { btSock.close() }

            // Push remote command, profile update, artwork request, heartbeat pong
            lanSock.getOutputStream().write(
                FrameCodec.encode(MsgType.REMOTE_COMMAND, ProtocolPayloadCodec.encodeRemoteCommand(RemoteCommandPayload(RemoteAction.NEXT)))
            )
            lanSock.getOutputStream().write(
                FrameCodec.encode(
                    MsgType.PROFILE_UPDATE,
                    ProtocolPayloadCodec.encodeProfileUpdate(
                        ProfileUpdatePayload(99L, ProfileOrigin.RECEIVER, LatencyProfile.VIDEO, AudioCodecMode.PCM_10MS, 192, EqPreset.CLEAR_SPEECH, true, false)
                    )
                )
            )
            lanSock.getOutputStream().write(
                FrameCodec.encode(MsgType.ARTWORK_REQUEST, ProtocolPayloadCodec.encodeArtworkRequest(ArtworkRequestPayload("hash-1")))
            )
            lanSock.getOutputStream().flush()

            // Read audio frames sent after handover!
            while (receivedAudioSeqs.size < 3) {
                val f = FrameCodec.readFrame(lanIn) ?: break
                if (f.type == MsgType.AUDIO_FRAME) {
                    receivedAudioSeqs += AudioFramePacket.fromByteArray(f.payload).seq
                } else if (f.type == MsgType.HEARTBEAT_PING) {
                    val hb = ProtocolPayloadCodec.decodeHeartbeat(f.payload)
                    lanSock.getOutputStream().write(
                        FrameCodec.encode(MsgType.HEARTBEAT_PONG, ProtocolPayloadCodec.encodeHeartbeat(hb.copy(jitterBufferMs = 45)))
                    )
                    lanSock.getOutputStream().flush()
                }
            }
            artReqDone.await(2, TimeUnit.SECONDS)

            // Send PREEMPTED_BY_OTHER -> Phone must terminate without auto-retry!
            lanSock.getOutputStream().write(
                FrameCodec.encode(
                    MsgType.SESSION_CONTROL,
                    ProtocolPayloadCodec.encodeSessionControl(SessionControlPayload(SessionControlAction.PREEMPTED_BY_OTHER, "Other"))
                )
            )
            lanSock.getOutputStream().flush()
            preemptDone.await(2, TimeUnit.SECONDS)
            lanSock.close()
        }.apply { start() }

        val hybridConnector = object : TransportConnector {
            override fun connectTcp(host: String, port: Int, onPendingOpen: (Closeable) -> Unit): LinkTransport? {
                val s = Socket()
                onPendingOpen(s)
                s.connect(InetSocketAddress(host, port), 1_000)
                return SocketLinkTransport(true, BufferedInputStream(s.getInputStream()), s.getOutputStream(), s, s)
            }

            override fun connectBluetooth(btAddress: String, onPendingOpen: (Closeable) -> Unit): LinkTransport? {
                val s = Socket()
                onPendingOpen(s)
                s.connect(InetSocketAddress("127.0.0.1", serverSocket.localPort), 1_000)
                // Wrapped with isLan = false to simulate BT RFCOMM before handover!
                return SocketLinkTransport(false, BufferedInputStream(s.getInputStream()), s.getOutputStream(), s, s)
            }
        }

        val cb = RecordingCallbacks()
        val mgr = PhoneTransportManager(
            context = ApplicationProvider.getApplicationContext<Context>(),
            scope = scope,
            deviceId = "phone-1",
            callbacks = cb,
            connector = hybridConnector,
            clockElapsedMs = { elapsedMs.get() },
            clockWallMs = { wallMs.get() },
            deviceNameProvider = { "Reference Phone" }
        )
        // Configure with cachedLanHost = null so initial link is BT, then upgraded via HELLO_ACK lanHost!
        mgr.configure(
            mode = TransportModeSetting.AUTO_LAN_FIRST,
            btAddress = "AA:BB:CC:DD:EE:FF",
            lanHost = null,
            lanPort = serverSocket.localPort,
            profile = LatencyProfile.MUSIC,
            codec = AudioCodecMode.OPUS_20MS,
            bitrate = 192,
            hasBtPerm = true
        )
        mgr.startConnecting()

        waitUntil { cb.connected.any { it.first == "LAN TCP" && it.third } }
        waitUntil { cb.remotes.size == 1 && cb.profiles.size == 1 && cb.artworkRequests == listOf("hash-1") }
        artReqDone.countDown()

        mgr.sendNowPlaying(NowPlayingPayload("Song", "Singer", artworkHash = "hash-1", isPlaying = true), byteArrayOf(1, 2, 3))
        mgr.forceSendArtwork("hash-1", byteArrayOf(1, 2, 3))
        for (s in 1L..3L) {
            mgr.sendAudioFrame(AudioFramePacket(s, s * 20_000L, 20, 0, byteArrayOf(9, 8)))
        }
        waitUntil { receivedAudioSeqs.size >= 3 }
        preemptDone.countDown()
        waitUntil { cb.disconnected.any { it.first == DisconnectReason.PREEMPTED_BY_OTHER } }

        serverThread.join(3_000)
        mgr.stop()
    }

    @Test
    fun standbyBusyGatesAudioUntilTakeoverGrantedAndStopCancelsPendingConnect() {
        val framesDuringStandby = CopyOnWriteArrayList<MsgType>()
        val unlockedAfterGrant = CountDownLatch(1)

        val serverThread = Thread {
            val s = serverSocket.accept()
            val input = BufferedInputStream(s.getInputStream())
            FrameCodec.readFrame(input)!! // HELLO
            s.getOutputStream().write(
                FrameCodec.encode(
                    MsgType.HELLO_ACK,
                    ProtocolPayloadCodec.encodeHelloAck(
                        HelloAckPayload(
                            accepted = false,
                            sessionId = "s2",
                            receiverName = "Living Room TV",
                            arbitrationState = ArbitrationState.STANDBY_BUSY,
                            activeDeviceName = "Old Phone"
                        )
                    )
                )
            )
            s.getOutputStream().flush()
            Thread.sleep(150)

            s.getOutputStream().write(
                FrameCodec.encode(
                    MsgType.SESSION_CONTROL,
                    ProtocolPayloadCodec.encodeSessionControl(SessionControlPayload(SessionControlAction.TAKEOVER_GRANTED, "Accepted"))
                )
            )
            s.getOutputStream().flush()

            // Expect audio frames ONLY after TAKEOVER_GRANTED!
            while (framesDuringStandby.size < 1) {
                val f = FrameCodec.readFrame(input) ?: break
                framesDuringStandby += f.type
            }
            unlockedAfterGrant.countDown()
            s.close()
        }.apply { start() }

        val blockingStarted = CountDownLatch(1)
        val pendingClosed = AtomicBoolean(false)
        val testConnector = object : TransportConnector {
            override fun connectTcp(host: String, port: Int, onPendingOpen: (Closeable) -> Unit): LinkTransport? {
                if (host == "blocking.host") {
                    val blockLatch = CountDownLatch(1)
                    onPendingOpen(Closeable {
                        pendingClosed.set(true)
                        blockLatch.countDown()
                    })
                    blockingStarted.countDown()
                    blockLatch.await(2, TimeUnit.SECONDS)
                    return null
                }
                val s = Socket()
                onPendingOpen(s)
                s.connect(InetSocketAddress(host, port), 1_000)
                return SocketLinkTransport(true, BufferedInputStream(s.getInputStream()), s.getOutputStream(), s, s)
            }

            override fun connectBluetooth(btAddress: String, onPendingOpen: (Closeable) -> Unit): LinkTransport? = null
        }

        val cb = RecordingCallbacks()
        val mgr = PhoneTransportManager(
            context = ApplicationProvider.getApplicationContext<Context>(),
            scope = scope,
            deviceId = "phone-2",
            callbacks = cb,
            connector = testConnector,
            clockElapsedMs = { elapsedMs.get() },
            clockWallMs = { wallMs.get() }
        )

        // Part A: blocking connect aborted by stop()
        mgr.configure(TransportModeSetting.LAN_ONLY, null, "blocking.host", serverSocket.localPort, LatencyProfile.MUSIC, AudioCodecMode.OPUS_20MS, 192, false)
        mgr.startConnecting()
        assertTrue(blockingStarted.await(2, TimeUnit.SECONDS))
        mgr.stop()
        waitUntil { pendingClosed.get() }

        // Part B: STANDBY_BUSY gates audio until TAKEOVER_GRANTED
        mgr.configure(TransportModeSetting.LAN_ONLY, null, "127.0.0.1", serverSocket.localPort, LatencyProfile.MUSIC, AudioCodecMode.OPUS_20MS, 192, false)
        mgr.startConnecting()

        waitUntil { cb.standbys.contains("Old Phone") }
        // Must be dropped silently while STANDBY_BUSY!
        mgr.sendAudioFrame(AudioFramePacket(10L, 100L, 20, 0, byteArrayOf(1)))
        assertTrue(framesDuringStandby.isEmpty())

        waitUntil { cb.connected.isNotEmpty() }
        mgr.sendAudioFrame(AudioFramePacket(11L, 200L, 20, 0, byteArrayOf(2)))
        assertTrue(unlockedAfterGrant.await(2, TimeUnit.SECONDS))
        assertTrue(framesDuringStandby.contains(MsgType.AUDIO_FRAME))

        serverThread.join(3_000)
        mgr.stop()
    }

    @Test
    fun sendsTrackTransitionWithClearedArtworkThenFreshAlbumArtPacket() {
        val receivedNowPlaying = CopyOnWriteArrayList<NowPlayingPayload>()
        val receivedArt = CopyOnWriteArrayList<Pair<String, ByteArray>>()
        val done = CountDownLatch(1)

        val serverThread = Thread {
            val s = serverSocket.accept()
            val input = BufferedInputStream(s.getInputStream())
            FrameCodec.readFrame(input)!! // HELLO
            s.getOutputStream().write(
                FrameCodec.encode(
                    MsgType.HELLO_ACK,
                    ProtocolPayloadCodec.encodeHelloAck(
                        HelloAckPayload(
                            accepted = true,
                            sessionId = "s3",
                            receiverName = "Living Room TV",
                            arbitrationState = ArbitrationState.ACTIVE
                        )
                    )
                )
            )
            s.getOutputStream().flush()

            while (receivedNowPlaying.size < 3 || receivedArt.size < 2) {
                val f = FrameCodec.readFrame(input) ?: break
                when (f.type) {
                    MsgType.NOW_PLAYING -> receivedNowPlaying += ProtocolPayloadCodec.decodeNowPlaying(f.payload)
                    MsgType.ALBUM_ART -> {
                        val pkt = AlbumArtPacket.fromByteArray(f.payload)
                        receivedArt += pkt.artworkHash to pkt.jpegBytes
                    }
                    else -> Unit
                }
            }
            done.countDown()
            s.close()
        }.apply { start() }

        val tcpConnector = object : TransportConnector {
            override fun connectTcp(host: String, port: Int, onPendingOpen: (Closeable) -> Unit): LinkTransport? {
                val s = Socket()
                onPendingOpen(s)
                s.connect(InetSocketAddress(host, port), 1_000)
                return SocketLinkTransport(true, BufferedInputStream(s.getInputStream()), s.getOutputStream(), s, s)
            }

            override fun connectBluetooth(btAddress: String, onPendingOpen: (Closeable) -> Unit): LinkTransport? = null
        }

        val cb = RecordingCallbacks()
        val mgr = PhoneTransportManager(
            context = ApplicationProvider.getApplicationContext<Context>(),
            scope = scope,
            deviceId = "phone-3",
            callbacks = cb,
            connector = tcpConnector,
            clockElapsedMs = { elapsedMs.get() },
            clockWallMs = { wallMs.get() }
        )
        mgr.configure(TransportModeSetting.LAN_ONLY, null, "127.0.0.1", serverSocket.localPort, LatencyProfile.VIDEO, AudioCodecMode.PCM_10MS, 192, false)
        mgr.startConnecting()
        waitUntil { cb.connected.isNotEmpty() }

        // 1) Music track with art
        mgr.sendNowPlaying(
            NowPlayingPayload("Music Track", "Lane", packageName = "com.skiy.lane", artworkHash = "hash-music", isPlaying = true),
            byteArrayOf(10, 20, 30)
        )
        // 2) Switch to YouTube before thumbnail finishes downloading (artworkHash=null)
        mgr.sendNowPlaying(
            NowPlayingPayload("YouTube Video", "Creator", packageName = "app.revanced.android.youtube", artworkHash = null, isPlaying = true),
            null
        )
        // 3) YouTube thumbnail arrives
        mgr.sendNowPlaying(
            NowPlayingPayload("YouTube Video", "Creator", packageName = "app.revanced.android.youtube", artworkHash = "hash-yt", isPlaying = true),
            byteArrayOf(40, 50, 60)
        )

        assertTrue(done.await(3, TimeUnit.SECONDS))
        assertEquals("hash-music", receivedNowPlaying[0].artworkHash)
        assertEquals(null, receivedNowPlaying[1].artworkHash)
        assertEquals("hash-yt", receivedNowPlaying[2].artworkHash)
        assertEquals(listOf("hash-music", "hash-yt"), receivedArt.map { it.first })

        serverThread.join(3_000)
        mgr.stop()
    }

    @Test
    fun sendsLyricsUpdateOverActiveLink() {
        val receivedLyrics = CopyOnWriteArrayList<LyricsPayload>()
        val done = CountDownLatch(1)

        val serverThread = Thread {
            val s = serverSocket.accept()
            val input = BufferedInputStream(s.getInputStream())
            FrameCodec.readFrame(input)!! // HELLO
            s.getOutputStream().write(
                FrameCodec.encode(
                    MsgType.HELLO_ACK,
                    ProtocolPayloadCodec.encodeHelloAck(
                        HelloAckPayload(
                            accepted = true,
                            sessionId = "s4",
                            receiverName = "Living Room TV",
                            arbitrationState = ArbitrationState.ACTIVE
                        )
                    )
                )
            )
            s.getOutputStream().flush()

            while (receivedLyrics.isEmpty()) {
                val f = FrameCodec.readFrame(input) ?: break
                if (f.type == MsgType.LYRICS_UPDATE) {
                    receivedLyrics += ProtocolPayloadCodec.decodeLyricsUpdate(f.payload)
                }
            }
            done.countDown()
            s.close()
        }.apply { start() }

        val tcpConnector = object : TransportConnector {
            override fun connectTcp(host: String, port: Int, onPendingOpen: (Closeable) -> Unit): LinkTransport? {
                val s = Socket()
                onPendingOpen(s)
                s.connect(InetSocketAddress(host, port), 1_000)
                return SocketLinkTransport(true, BufferedInputStream(s.getInputStream()), s.getOutputStream(), s, s)
            }

            override fun connectBluetooth(btAddress: String, onPendingOpen: (Closeable) -> Unit): LinkTransport? = null
        }

        val cb = RecordingCallbacks()
        val mgr = PhoneTransportManager(
            context = ApplicationProvider.getApplicationContext<Context>(),
            scope = scope,
            deviceId = "phone-4",
            callbacks = cb,
            connector = tcpConnector,
            clockElapsedMs = { elapsedMs.get() },
            clockWallMs = { wallMs.get() }
        )
        mgr.configure(TransportModeSetting.LAN_ONLY, null, "127.0.0.1", serverSocket.localPort, LatencyProfile.MUSIC, AudioCodecMode.OPUS_20MS, 192, false)
        mgr.startConnecting()
        waitUntil { cb.connected.isNotEmpty() }

        val expected = LyricsPayload(
            trackKey = "com.skiy.lane|Song|Singer|Album|180000",
            status = LyricsStatus.SYNCED,
            source = "LRCLIB",
            lines = listOf(
                LyricsLine(1_200L, "Line one"),
                LyricsLine(4_500L, "Line two")
            )
        )
        mgr.sendLyrics(expected)

        assertTrue(done.await(3, TimeUnit.SECONDS))
        assertEquals(listOf(expected), receivedLyrics.toList())

        serverThread.join(3_000)
        mgr.stop()
    }

    @Test
    fun receivesAndSendsVolumeControlOverActiveLink() {
        val serverReceived = CopyOnWriteArrayList<VolumeControlPayload>()
        val incomingFromTv = VolumeControlPayload(
            revision = 44L,
            origin = ProfileOrigin.RECEIVER,
            mode = TvVolumeMode.STREAM_GAIN,
            volumePercent = 72,
            muted = false,
            systemVolumeFixed = true
        )
        val outgoingFromPhone = VolumeControlPayload(
            revision = 45L,
            origin = ProfileOrigin.SENDER,
            mode = TvVolumeMode.STREAM_GAIN,
            volumePercent = 40,
            muted = true,
            systemVolumeFixed = true
        )
        val done = CountDownLatch(1)

        val serverThread = Thread {
            val s = serverSocket.accept()
            val input = BufferedInputStream(s.getInputStream())
            FrameCodec.readFrame(input)!! // HELLO
            s.getOutputStream().write(
                FrameCodec.encode(
                    MsgType.HELLO_ACK,
                    ProtocolPayloadCodec.encodeHelloAck(
                        HelloAckPayload(
                            accepted = true,
                            sessionId = "s-vol",
                            receiverName = "Living Room TV",
                            arbitrationState = ArbitrationState.ACTIVE
                        )
                    )
                )
            )
            s.getOutputStream().write(
                FrameCodec.encode(
                    MsgType.VOLUME_CONTROL,
                    ProtocolPayloadCodec.encodeVolumeControl(incomingFromTv)
                )
            )
            s.getOutputStream().flush()

            while (serverReceived.isEmpty()) {
                val f = FrameCodec.readFrame(input) ?: break
                if (f.type == MsgType.VOLUME_CONTROL) {
                    serverReceived += ProtocolPayloadCodec.decodeVolumeControl(f.payload)
                }
            }
            done.countDown()
            s.close()
        }.apply { start() }

        val tcpConnector = object : TransportConnector {
            override fun connectTcp(host: String, port: Int, onPendingOpen: (Closeable) -> Unit): LinkTransport? {
                val s = Socket()
                onPendingOpen(s)
                s.connect(InetSocketAddress(host, port), 1_000)
                return SocketLinkTransport(true, BufferedInputStream(s.getInputStream()), s.getOutputStream(), s, s)
            }

            override fun connectBluetooth(btAddress: String, onPendingOpen: (Closeable) -> Unit): LinkTransport? = null
        }

        val cb = RecordingCallbacks()
        val mgr = PhoneTransportManager(
            context = ApplicationProvider.getApplicationContext<Context>(),
            scope = scope,
            deviceId = "sender-vol",
            callbacks = cb,
            connector = tcpConnector,
            clockElapsedMs = { elapsedMs.get() },
            clockWallMs = { wallMs.get() }
        )
        mgr.configure(TransportModeSetting.LAN_ONLY, null, "127.0.0.1", serverSocket.localPort, LatencyProfile.MUSIC, AudioCodecMode.OPUS_20MS, 192, false)
        mgr.startConnecting()
        waitUntil { cb.volumeControls.size == 1 }
        assertEquals(incomingFromTv, cb.volumeControls[0])

        mgr.sendVolumeControl(outgoingFromPhone)
        assertTrue(done.await(3, TimeUnit.SECONDS))
        assertEquals(listOf(outgoingFromPhone), serverReceived.toList())

        serverThread.join(3_000)
        mgr.stop()
    }

    @Test
    fun lossless1536PrefSelectsPcm20msOnLanAndFallsBackToOpus20msOnBtWithoutLosingPref() {
        val btHelloCodec = CopyOnWriteArrayList<AudioCodecMode>()
        val lanHelloCodec = CopyOnWriteArrayList<AudioCodecMode>()
        val btHelloBitrates = CopyOnWriteArrayList<Int>()
        val lanHelloBitrates = CopyOnWriteArrayList<Int>()

        val btPipeIn = java.io.PipedInputStream(8192)
        val btPipeOut = java.io.PipedOutputStream(btPipeIn)
        val btReplyIn = java.io.PipedInputStream(8192)
        val btReplyOut = java.io.PipedOutputStream(btReplyIn)

        val btServerThread = Thread {
            val f = FrameCodec.readFrame(BufferedInputStream(btPipeIn)) ?: return@Thread
            val hello = ProtocolPayloadCodec.decodeHello(f.payload)
            btHelloCodec += hello.codec
            btHelloBitrates += hello.bitrateKbps
            btReplyOut.write(
                FrameCodec.encode(
                    MsgType.HELLO_ACK,
                    ProtocolPayloadCodec.encodeHelloAck(
                        HelloAckPayload(
                            accepted = true,
                            sessionId = "s-bt",
                            receiverName = "Living Room TV",
                            arbitrationState = ArbitrationState.ACTIVE,
                            lanHost = "127.0.0.1",
                            lanPort = serverSocket.localPort
                        )
                    )
                )
            )
            btReplyOut.flush()
            Thread.sleep(600)
            runCatching { btReplyOut.close() }
        }.apply { start() }

        val lanServerThread = Thread {
            val s = serverSocket.accept()
            val input = BufferedInputStream(s.getInputStream())
            val f = FrameCodec.readFrame(input)!!
            val hello = ProtocolPayloadCodec.decodeHello(f.payload)
            lanHelloCodec += hello.codec
            lanHelloBitrates += hello.bitrateKbps
            s.getOutputStream().write(
                FrameCodec.encode(
                    MsgType.HELLO_ACK,
                    ProtocolPayloadCodec.encodeHelloAck(
                        HelloAckPayload(
                            accepted = true,
                            sessionId = "s-lan",
                            receiverName = "Living Room TV",
                            arbitrationState = ArbitrationState.ACTIVE
                        )
                    )
                )
            )
            s.getOutputStream().flush()
            Thread.sleep(200)
            s.close()
        }.apply { start() }

        val connector = object : TransportConnector {
            override fun connectTcp(host: String, port: Int, onPendingOpen: (Closeable) -> Unit): LinkTransport? {
                val s = Socket()
                onPendingOpen(s)
                s.connect(InetSocketAddress(host, port), 1_000)
                return SocketLinkTransport(true, BufferedInputStream(s.getInputStream()), s.getOutputStream(), s, s)
            }

            override fun connectBluetooth(btAddress: String, onPendingOpen: (Closeable) -> Unit): LinkTransport? {
                val closeAll = Closeable {
                    runCatching { btPipeOut.close() }
                    runCatching { btReplyIn.close() }
                }
                onPendingOpen(closeAll)
                return SocketLinkTransport(false, BufferedInputStream(btReplyIn), btPipeOut, closeAll)
            }
        }

        val mgr = PhoneTransportManager(
            context = ApplicationProvider.getApplicationContext<Context>(),
            scope = scope,
            deviceId = "sender-lossless",
            callbacks = RecordingCallbacks(),
            connector = connector,
            clockElapsedMs = { elapsedMs.get() },
            clockWallMs = { wallMs.get() }
        )

        val losslessKbps = com.ilya.tvstream.shared.protocol.AudioQualityPolicy.LOSSLESS_PCM_BITRATE_KBPS
        assertEquals(AudioCodecMode.PCM_20MS, mgr.activeCodecForTransport(true, LatencyProfile.MUSIC, losslessKbps))
        assertEquals(AudioCodecMode.OPUS_20MS, mgr.activeCodecForTransport(false, LatencyProfile.MUSIC, losslessKbps))
        assertEquals(AudioCodecMode.PCM_10MS, mgr.activeCodecForTransport(true, LatencyProfile.VIDEO, losslessKbps))

        mgr.configure(
            mode = TransportModeSetting.AUTO_LAN_FIRST,
            btAddress = "AA:BB:CC:DD:EE:FF",
            lanHost = null,
            lanPort = serverSocket.localPort,
            profile = LatencyProfile.MUSIC,
            codec = AudioCodecMode.OPUS_20MS,
            bitrate = losslessKbps,
            hasBtPerm = true
        )
        mgr.startConnecting()
        waitUntil { btHelloCodec.size == 1 && lanHelloCodec.size == 1 }
        assertEquals(listOf(AudioCodecMode.OPUS_20MS), btHelloCodec.toList())
        assertEquals(listOf(losslessKbps), btHelloBitrates.toList())
        assertEquals(listOf(AudioCodecMode.PCM_20MS), lanHelloCodec.toList())
        assertEquals(listOf(losslessKbps), lanHelloBitrates.toList())

        mgr.stop()
        btServerThread.join(2_000)
        lanServerThread.join(2_000)
    }

    @Test
    fun audioChannelCapacityAndLanSocketBuffersHoldBurstWithZeroOverflows() {
        assertTrue(PhoneTransportManager.AUDIO_CHANNEL_CAPACITY >= 128)
        assertTrue(PhoneTransportManager.LAN_TCP_SOCKET_BUFFER_BYTES >= 262_144)

        val receivedCount = java.util.concurrent.atomic.AtomicInteger(0)
        val done = CountDownLatch(1)
        val serverThread = Thread {
            val s = serverSocket.accept()
            val input = BufferedInputStream(s.getInputStream())
            FrameCodec.readFrame(input)!! // HELLO
            s.getOutputStream().write(
                FrameCodec.encode(
                    MsgType.HELLO_ACK,
                    ProtocolPayloadCodec.encodeHelloAck(
                        HelloAckPayload(
                            accepted = true,
                            sessionId = "s-burst",
                            receiverName = "TV",
                            arbitrationState = ArbitrationState.ACTIVE
                        )
                    )
                )
            )
            s.getOutputStream().flush()
            while (receivedCount.get() < 110) {
                val f = FrameCodec.readFrame(input) ?: break
                if (f.type == MsgType.AUDIO_FRAME) receivedCount.incrementAndGet()
            }
            done.countDown()
            s.close()
        }.apply { start() }

        val tcpConnector = object : TransportConnector {
            override fun connectTcp(host: String, port: Int, onPendingOpen: (Closeable) -> Unit): LinkTransport? {
                val s = Socket()
                onPendingOpen(s)
                s.connect(InetSocketAddress(host, port), 1_000)
                return SocketLinkTransport(true, BufferedInputStream(s.getInputStream()), s.getOutputStream(), s, s)
            }

            override fun connectBluetooth(btAddress: String, onPendingOpen: (Closeable) -> Unit): LinkTransport? = null
        }

        val cb = RecordingCallbacks()
        val mgr = PhoneTransportManager(
            context = ApplicationProvider.getApplicationContext<Context>(),
            scope = scope,
            deviceId = "sender-burst",
            callbacks = cb,
            connector = tcpConnector,
            clockElapsedMs = { elapsedMs.get() },
            clockWallMs = { wallMs.get() }
        )
        mgr.configure(TransportModeSetting.LAN_ONLY, null, "127.0.0.1", serverSocket.localPort, LatencyProfile.MUSIC, AudioCodecMode.PCM_20MS, 1536, false)
        mgr.startConnecting()
        waitUntil { cb.connected.isNotEmpty() }

        for (i in 1L..110L) {
            mgr.sendAudioFrame(AudioFramePacket(i, i * 20_000L, 20, 0, ByteArray(16)))
        }
        assertTrue(done.await(4, TimeUnit.SECONDS))
        assertEquals(0L, mgr.audioOverflowCountForTest())
        mgr.stop()
        serverThread.join(2_000)
    }

    @Test
    fun writerJobUsesDedicatedAudioPriorityThreadAndConnectorConfiguresTcpLowDelay() {
        val receivedPackets = CopyOnWriteArrayList<AudioFramePacket>()
        val done = CountDownLatch(1)
        val serverThread = Thread {
            val s = serverSocket.accept()
            val input = BufferedInputStream(s.getInputStream())
            FrameCodec.readFrame(input)!! // HELLO
            s.getOutputStream().write(
                FrameCodec.encode(
                    MsgType.HELLO_ACK,
                    ProtocolPayloadCodec.encodeHelloAck(
                        HelloAckPayload(
                            accepted = true,
                            sessionId = "s-writer-thread",
                            receiverName = "TV",
                            arbitrationState = ArbitrationState.ACTIVE
                        )
                    )
                )
            )
            s.getOutputStream().flush()
            while (receivedPackets.size < 3) {
                val f = FrameCodec.readFrame(input) ?: break
                if (f.type == MsgType.AUDIO_FRAME) {
                    receivedPackets += AudioFramePacket.fromByteArray(f.payload)
                }
            }
            done.countDown()
            s.close()
        }.apply { start() }

        val writerThreadNames = CopyOnWriteArrayList<String>()
        val recordedTrafficClasses = CopyOnWriteArrayList<Int>()
        val realConnector = com.ilya.tvstream.sender.transport.AndroidTransportConnector(
            context = ApplicationProvider.getApplicationContext(),
            socketFactory = {
                object : Socket() {
                    override fun setTrafficClass(tc: Int) {
                        recordedTrafficClasses += tc
                        runCatching { super.setTrafficClass(tc) }
                    }
                }
            }
        )
        var connectedLink: SocketLinkTransport? = null
        val spyingConnector = object : TransportConnector {
            override fun connectTcp(host: String, port: Int, onPendingOpen: (Closeable) -> Unit): LinkTransport? {
                val real = realConnector.connectTcp(host, port, onPendingOpen) as? SocketLinkTransport ?: return null
                connectedLink = real
                return object : LinkTransport {
                    override val isLan: Boolean get() = real.isLan
                    override val input: java.io.InputStream get() = real.input
                    override fun writeBlocking(bytes: ByteArray): Boolean = writeBlocking(bytes, 0, bytes.size)
                    override fun writeBlocking(bytes: ByteArray, offset: Int, length: Int): Boolean {
                        writerThreadNames += Thread.currentThread().name
                        return real.writeBlocking(bytes, offset, length)
                    }
                    override fun setReadTimeoutMs(timeoutMs: Int) = real.setReadTimeoutMs(timeoutMs)
                    override fun close() = real.close()
                }
            }

            override fun connectBluetooth(btAddress: String, onPendingOpen: (Closeable) -> Unit): LinkTransport? = null
        }

        val cb = RecordingCallbacks()
        val mgr = PhoneTransportManager(
            context = ApplicationProvider.getApplicationContext<Context>(),
            scope = scope,
            deviceId = "sender-writer-thread",
            callbacks = cb,
            connector = spyingConnector,
            clockElapsedMs = { elapsedMs.get() },
            clockWallMs = { wallMs.get() }
        )
        mgr.configure(TransportModeSetting.LAN_ONLY, null, "127.0.0.1", serverSocket.localPort, LatencyProfile.MUSIC, AudioCodecMode.PCM_20MS, 1536, false)
        mgr.startConnecting()
        waitUntil { cb.connected.isNotEmpty() }

        val sock = connectedLink!!.rawSocketForTest()!!
        assertTrue(sock.tcpNoDelay)
        assertTrue(sock.keepAlive)
        assertEquals(
            listOf(
                PhoneTransportManager.TCP_TRAFFIC_CLASS_LOW_DELAY,
                PhoneTransportManager.TCP_TRAFFIC_CLASS_LOW_DELAY
            ),
            recordedTrafficClasses.toList()
        )

        val expected = (1L..3L).map { idx ->
            AudioFramePacket(idx, idx * 20_000L, 20, idx.toInt(), byteArrayOf(idx.toByte(), (idx + 10).toByte()))
        }
        writerThreadNames.clear()
        expected.forEach(mgr::sendAudioFrame)

        assertTrue(done.await(3, TimeUnit.SECONDS))
        assertEquals(expected, receivedPackets.toList())
        assertEquals(3, writerThreadNames.size)
        assertTrue(
            "Expected all session writes on ${PhoneTransportManager.WRITER_THREAD_NAME}, got $writerThreadNames",
            writerThreadNames.all { it.startsWith(PhoneTransportManager.WRITER_THREAD_NAME) }
        )

        mgr.stop()
        serverThread.join(2_000)
    }

    @Test
    fun phoneTransportRespondsToLanChallengeWithPersistedSecretAndStoresSecretOnTakeoverGrant() {
        val secret = com.ilya.tvstream.shared.protocol.ProtocolAuth.generateSecretHex()
        val nonce = "0123456789abcdef0123456789abcdef"
        val phase2Verified = CountDownLatch(1)

        val serverThread = Thread {
            // Connection 1: initial TOFU -> STANDBY_BUSY -> TAKEOVER_GRANTED with authSecretHex
            val s1 = serverSocket.accept()
            val in1 = BufferedInputStream(s1.getInputStream())
            val h1 = ProtocolPayloadCodec.decodeHello(FrameCodec.readFrame(in1)!!.payload)
            s1.getOutputStream().write(
                FrameCodec.encode(
                    MsgType.HELLO_ACK,
                    ProtocolPayloadCodec.encodeHelloAck(
                        HelloAckPayload(false, "s1", "ChallengeTV", ArbitrationState.STANDBY_BUSY, lanHost = "127.0.0.1", lanPort = serverSocket.localPort)
                    )
                )
            )
            s1.getOutputStream().write(
                FrameCodec.encode(
                    MsgType.SESSION_CONTROL,
                    ProtocolPayloadCodec.encodeSessionControl(
                        SessionControlPayload(SessionControlAction.TAKEOVER_GRANTED, "Approved", authSecretHex = secret)
                    )
                )
            )
            s1.getOutputStream().flush()
            runCatching { Thread.sleep(80L); s1.close() }

            // Connection 2: reconnects and receives challenge nonce -> must answer with valid HMAC
            val s2 = serverSocket.accept()
            val in2 = BufferedInputStream(s2.getInputStream())
            ProtocolPayloadCodec.decodeHello(FrameCodec.readFrame(in2)!!.payload)
            s2.getOutputStream().write(
                FrameCodec.encode(
                    MsgType.HELLO_ACK,
                    ProtocolPayloadCodec.encodeHelloAck(
                        HelloAckPayload(false, "s2", "ChallengeTV", ArbitrationState.STANDBY_BUSY, lanHost = "127.0.0.1", lanPort = serverSocket.localPort, authChallengeNonce = nonce)
                    )
                )
            )
            s2.getOutputStream().flush()

            val authHello = ProtocolPayloadCodec.decodeHello(FrameCodec.readFrame(in2)!!.payload)
            assertEquals(nonce, authHello.authChallenge)
            assertTrue(
                com.ilya.tvstream.shared.protocol.ProtocolAuth.verifyHelloHmac(
                    secretHex = secret,
                    nonce = nonce,
                    deviceId = authHello.deviceId,
                    isHandover = authHello.isHandover,
                    providedHmac = authHello.authHmac
                )
            )
            s2.getOutputStream().write(
                FrameCodec.encode(
                    MsgType.HELLO_ACK,
                    ProtocolPayloadCodec.encodeHelloAck(
                        HelloAckPayload(true, "s2", "ChallengeTV", ArbitrationState.ACTIVE, lanHost = "127.0.0.1", lanPort = serverSocket.localPort)
                    )
                )
            )
            s2.getOutputStream().flush()
            phase2Verified.countDown()
        }
        serverThread.start()

        val cb = RecordingCallbacks()
        val mgr = PhoneTransportManager(
            context = ApplicationProvider.getApplicationContext<Context>(),
            scope = scope,
            deviceId = "sender-hmac-dev",
            callbacks = cb,
            connector = com.ilya.tvstream.sender.transport.AndroidTransportConnector(
                context = ApplicationProvider.getApplicationContext()
            ),
            clockElapsedMs = { elapsedMs.get() },
            clockWallMs = { wallMs.get() }
        )
        mgr.configure(TransportModeSetting.LAN_ONLY, null, "127.0.0.1", serverSocket.localPort, LatencyProfile.MUSIC, AudioCodecMode.OPUS_20MS, 192, false)
        mgr.startConnecting()
        waitUntil { cb.connected.isNotEmpty() }
        assertTrue(phase2Verified.await(3, TimeUnit.SECONDS))
        waitUntil { cb.connected.size >= 2 }

        mgr.stop()
        serverThread.join(2_000)
    }

    @Test
    fun phoneTransportIsolatesLanAuthSecretsAcrossSameModelReceiversOnDifferentIps() {
        val secretA = com.ilya.tvstream.shared.protocol.ProtocolAuth.generateSecretHex()
        val secretB = com.ilya.tvstream.shared.protocol.ProtocolAuth.generateSecretHex()
        val nonceA = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        val nonceB = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        val app = ApplicationProvider.getApplicationContext<Context>()
        val prefs = app.getSharedPreferences("isolated_secrets_${System.nanoTime()}", Context.MODE_PRIVATE)
        val store = com.ilya.tvstream.sender.transport.SharedPreferencesLanAuthSecretStore(prefs)
        val observedHmacs = CopyOnWriteArrayList<Pair<String, Boolean>>()

        fun runChallengeSession(hostLabel: String, issueSecret: String, nonce: String, expectHmacValid: Boolean) {
            val srv = ServerSocket(0)
            val thread = Thread {
                val s1 = srv.accept()
                val in1 = BufferedInputStream(s1.getInputStream())
                ProtocolPayloadCodec.decodeHello(FrameCodec.readFrame(in1)!!.payload)
                s1.getOutputStream().write(
                    FrameCodec.encode(
                        MsgType.HELLO_ACK,
                        ProtocolPayloadCodec.encodeHelloAck(
                            HelloAckPayload(false, "s1", "RockTek TV", ArbitrationState.STANDBY_BUSY, lanHost = hostLabel, lanPort = srv.localPort)
                        )
                    )
                )
                s1.getOutputStream().write(
                    FrameCodec.encode(
                        MsgType.SESSION_CONTROL,
                        ProtocolPayloadCodec.encodeSessionControl(
                            SessionControlPayload(SessionControlAction.TAKEOVER_GRANTED, "Approved", authSecretHex = issueSecret)
                        )
                    )
                )
                s1.getOutputStream().flush()
                runCatching { Thread.sleep(60L); s1.close() }

                val s2 = srv.accept()
                val in2 = BufferedInputStream(s2.getInputStream())
                ProtocolPayloadCodec.decodeHello(FrameCodec.readFrame(in2)!!.payload)
                s2.getOutputStream().write(
                    FrameCodec.encode(
                        MsgType.HELLO_ACK,
                        ProtocolPayloadCodec.encodeHelloAck(
                            HelloAckPayload(false, "s2", "RockTek TV", ArbitrationState.STANDBY_BUSY, lanHost = hostLabel, lanPort = srv.localPort, authChallengeNonce = nonce)
                        )
                    )
                )
                s2.getOutputStream().flush()
                val reply = ProtocolPayloadCodec.decodeHello(FrameCodec.readFrame(in2)!!.payload)
                val ok = com.ilya.tvstream.shared.protocol.ProtocolAuth.verifyHelloHmac(
                    secretHex = issueSecret,
                    nonce = nonce,
                    deviceId = reply.deviceId,
                    isHandover = reply.isHandover,
                    providedHmac = reply.authHmac
                )
                observedHmacs += hostLabel to ok
                s2.getOutputStream().write(
                    FrameCodec.encode(
                        MsgType.HELLO_ACK,
                        ProtocolPayloadCodec.encodeHelloAck(
                            HelloAckPayload(true, "s2", "RockTek TV", ArbitrationState.ACTIVE, lanHost = hostLabel, lanPort = srv.localPort)
                        )
                    )
                )
                s2.getOutputStream().flush()
                s2.close()
            }.apply { start() }

            val cb = RecordingCallbacks()
            val realConnector = com.ilya.tvstream.sender.transport.AndroidTransportConnector(app)
            val mgr = PhoneTransportManager(
                context = app,
                scope = scope,
                deviceId = "sender-multi-tv",
                callbacks = cb,
                connector = object : TransportConnector {
                    override fun connectTcp(host: String, port: Int, onPendingOpen: (Closeable) -> Unit) =
                        realConnector.connectTcp("127.0.0.1", srv.localPort, onPendingOpen)
                    override fun connectBluetooth(btAddress: String, onPendingOpen: (Closeable) -> Unit): LinkTransport? = null
                },
                clockElapsedMs = { elapsedMs.get() },
                clockWallMs = { wallMs.get() },
                authSecretStore = store
            )
            mgr.configure(TransportModeSetting.LAN_ONLY, null, hostLabel, srv.localPort, LatencyProfile.MUSIC, AudioCodecMode.OPUS_20MS, 192, false)
            mgr.startConnecting()
            waitUntil(4_000L) { cb.connected.size >= 2 && observedHmacs.any { it.first == hostLabel } }
            mgr.stop()
            thread.join(2_000L)
            srv.close()
            assertEquals(expectHmacValid, observedHmacs.last { it.first == hostLabel }.second)
        }

        runChallengeSession("192.168.1.50", secretA, nonceA, true)
        runChallengeSession("192.168.1.51", secretB, nonceB, true)

        // Now reconnect to first TV (192.168.1.50), secretA must still be preserved and valid!
        val checkSrv = ServerSocket(0)
        val verifiedOriginal = CountDownLatch(1)
        val checkThread = Thread {
            val s = checkSrv.accept()
            val input = BufferedInputStream(s.getInputStream())
            ProtocolPayloadCodec.decodeHello(FrameCodec.readFrame(input)!!.payload)
            s.getOutputStream().write(
                FrameCodec.encode(
                    MsgType.HELLO_ACK,
                    ProtocolPayloadCodec.encodeHelloAck(
                        HelloAckPayload(false, "s3", "RockTek TV", ArbitrationState.STANDBY_BUSY, lanHost = "192.168.1.50", lanPort = checkSrv.localPort, authChallengeNonce = "cccccccccccccccccccccccccccccccc")
                    )
                )
            )
            s.getOutputStream().flush()
            val reply = ProtocolPayloadCodec.decodeHello(FrameCodec.readFrame(input)!!.payload)
            if (com.ilya.tvstream.shared.protocol.ProtocolAuth.verifyHelloHmac(secretA, "cccccccccccccccccccccccccccccccc", reply.deviceId, reply.isHandover, reply.authHmac)) {
                verifiedOriginal.countDown()
            }
            s.getOutputStream().write(
                FrameCodec.encode(
                    MsgType.HELLO_ACK,
                    ProtocolPayloadCodec.encodeHelloAck(HelloAckPayload(true, "s3", "RockTek TV", ArbitrationState.ACTIVE, lanHost = "192.168.1.50", lanPort = checkSrv.localPort))
                )
            )
            s.getOutputStream().flush()
            s.close()
        }.apply { start() }

        val cb3 = RecordingCallbacks()
        val realConnector = com.ilya.tvstream.sender.transport.AndroidTransportConnector(app)
        val mgr3 = PhoneTransportManager(
            context = app,
            scope = scope,
            deviceId = "sender-multi-tv",
            callbacks = cb3,
            connector = object : TransportConnector {
                override fun connectTcp(host: String, port: Int, onPendingOpen: (Closeable) -> Unit) =
                    realConnector.connectTcp("127.0.0.1", checkSrv.localPort, onPendingOpen)
                override fun connectBluetooth(btAddress: String, onPendingOpen: (Closeable) -> Unit): LinkTransport? = null
            },
            clockElapsedMs = { elapsedMs.get() },
            clockWallMs = { wallMs.get() },
            authSecretStore = store
        )
        mgr3.configure(TransportModeSetting.LAN_ONLY, null, "192.168.1.50", checkSrv.localPort, LatencyProfile.MUSIC, AudioCodecMode.OPUS_20MS, 192, false)
        mgr3.startConnecting()
        assertTrue("First TV secret must NOT be overwritten by same-model second TV on different IP", verifiedOriginal.await(3, TimeUnit.SECONDS))
        mgr3.stop()
        checkThread.join(2_000L)
        checkSrv.close()
    }

    @Test
    fun sendsRemoteSleepAndAmbientCommandsOverHeartbeatAndClearsLanAuthSecret() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val prefs = app.getSharedPreferences("auth_reset_${System.nanoTime()}", Context.MODE_PRIVATE)
        val store = com.ilya.tvstream.sender.transport.SharedPreferencesLanAuthSecretStore(prefs)
        val key = com.ilya.tvstream.sender.transport.PhoneTransportManager.secretStoreKey("Living Room TV", "192.168.1.10")
        val secret = com.ilya.tvstream.shared.protocol.ProtocolAuth.generateSecretHex()
        store.saveSecret(key, secret)
        assertEquals(secret, store.getSecret(key))
        store.clearSecret(key)
        org.junit.Assert.assertNull(store.getSecret(key))
        store.saveSecret(key, secret)
        store.clearAll()
        org.junit.Assert.assertNull(store.getSecret(key))

        val receivedHeartbeats = CopyOnWriteArrayList<HeartbeatPayload>()
        val srvThread = Thread {
            val s = serverSocket.accept()
            val input = BufferedInputStream(s.getInputStream())
            ProtocolPayloadCodec.decodeHello(FrameCodec.readFrame(input)!!.payload)
            s.getOutputStream().write(
                FrameCodec.encode(
                    MsgType.HELLO_ACK,
                    ProtocolPayloadCodec.encodeHelloAck(
                        HelloAckPayload(true, "s-cmd", "Living Room TV", ArbitrationState.ACTIVE)
                    )
                )
            )
            s.getOutputStream().flush()
            while (true) {
                val frame = runCatching { FrameCodec.readFrame(input) }.getOrNull() ?: break
                if (frame.type == MsgType.HEARTBEAT_PING) {
                    val ping = ProtocolPayloadCodec.decodeHeartbeat(frame.payload)
                    receivedHeartbeats += ping
                    if (ping.tvSleepCommandMinutes == 30) {
                        val pong = HeartbeatPayload(
                            clientTimeMs = ping.clientTimeMs,
                            tvAmbientClockActive = true,
                            tvSleepTimerMinutes = 30,
                            tvSleepRemainingSec = 1800
                        )
                        s.getOutputStream().write(FrameCodec.encode(MsgType.HEARTBEAT_PONG, ProtocolPayloadCodec.encodeHeartbeat(pong)))
                        s.getOutputStream().flush()
                    }
                }
            }
            s.close()
        }.apply { start() }

        val cb = RecordingCallbacks()
        val realConnector = com.ilya.tvstream.sender.transport.AndroidTransportConnector(app)
        val mgr = PhoneTransportManager(
            context = app,
            scope = scope,
            deviceId = "sender-cmd",
            callbacks = cb,
            connector = object : TransportConnector {
                override fun connectTcp(host: String, port: Int, onPendingOpen: (Closeable) -> Unit) =
                    realConnector.connectTcp("127.0.0.1", serverSocket.localPort, onPendingOpen)
                override fun connectBluetooth(btAddress: String, onPendingOpen: (Closeable) -> Unit): LinkTransport? = null
            },
            clockElapsedMs = { elapsedMs.get() },
            clockWallMs = { wallMs.get() }
        )
        mgr.configure(TransportModeSetting.LAN_ONLY, null, "127.0.0.1", serverSocket.localPort, LatencyProfile.MUSIC, AudioCodecMode.OPUS_20MS, 192, false)
        mgr.startConnecting()
        waitUntil { cb.connected.isNotEmpty() }

        mgr.sendRemoteTvAmbientCommand(true)
        mgr.sendRemoteTvSleepCommand(30)

        waitUntil { cb.pongs.any { it.second.tvSleepTimerMinutes == 30 && it.second.tvAmbientClockActive } }
        assertTrue(receivedHeartbeats.any { it.tvAmbientCommandSeq > 0L && it.tvAmbientCommandActive == true })
        assertTrue(receivedHeartbeats.any { it.tvSleepCommandSeq > 0L && it.tvSleepCommandMinutes == 30 })

        mgr.stop()
        srvThread.join(2_000L)
    }
}
