package com.ilya.tvstream.receiver

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.ilya.tvstream.receiver.transport.ReceiverServerCallbacks
import com.ilya.tvstream.receiver.transport.ReceiverStreamServer
import com.ilya.tvstream.receiver.transport.SharedPreferencesTcpDeviceTrustStore
import com.ilya.tvstream.receiver.transport.TcpDeviceTrustStore
import com.ilya.tvstream.shared.audio.JitterBufferStats
import com.ilya.tvstream.shared.lyrics.LrcParser
import com.ilya.tvstream.shared.protocol.AlbumArtPacket
import com.ilya.tvstream.shared.protocol.ArbitrationState
import com.ilya.tvstream.shared.protocol.AudioCodecMode
import com.ilya.tvstream.shared.protocol.AudioFrameFlags
import com.ilya.tvstream.shared.protocol.AudioFramePacket
import com.ilya.tvstream.shared.protocol.EqPreset
import com.ilya.tvstream.shared.protocol.FrameCodec
import com.ilya.tvstream.shared.protocol.HeartbeatPayload
import com.ilya.tvstream.shared.protocol.HelloPayload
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
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReceiverStreamServerLoopbackTest {

    private lateinit var scope: CoroutineScope
    private lateinit var server: ReceiverStreamServer
    private lateinit var callbacks: RecordingCallbacks
    private val elapsedMs = AtomicLong(10_000L)
    private val wallMs = AtomicLong(1_700_000_000_000L)

    private class RecordingCallbacks : ReceiverServerCallbacks {
        val sessionEvents = CopyOnWriteArrayList<String?>()
        val sessionCodecLabels = CopyOnWriteArrayList<String>()
        val sessionSourcePlatforms = CopyOnWriteArrayList<String>()
        val streamResetCount = AtomicInteger(0)
        val audioPackets = CopyOnWriteArrayList<Pair<AudioFramePacket, Boolean>>()
        val nowPlayings = CopyOnWriteArrayList<Pair<NowPlayingPayload, ByteArray?>>()
        val artworks = CopyOnWriteArrayList<Pair<String, ByteArray>>()
        val profileUpdates = CopyOnWriteArrayList<ProfileUpdatePayload>()
        val heartbeats = CopyOnWriteArrayList<Pair<Long, String>>()
        val takeoverPrompts = CopyOnWriteArrayList<Pair<String?, Int>>()
        val deviceTrustPrompts = CopyOnWriteArrayList<Pair<String?, Int>>()
        val lyricsPayloads = CopyOnWriteArrayList<LyricsPayload>()
        val volumeControls = CopyOnWriteArrayList<VolumeControlPayload>()

        override fun onSessionActiveChanged(
            activeDeviceName: String?,
            isLan: Boolean,
            latencyProfile: LatencyProfile,
            bitrateKbps: Int,
            codecLabel: String
        ) {
            onSessionActiveChanged(
                activeDeviceName = activeDeviceName,
                isLan = isLan,
                latencyProfile = latencyProfile,
                bitrateKbps = bitrateKbps,
                codecLabel = codecLabel,
                sourcePlatform = SourcePlatform.ANDROID
            )
        }

        override fun onSessionActiveChanged(
            activeDeviceName: String?,
            isLan: Boolean,
            latencyProfile: LatencyProfile,
            bitrateKbps: Int,
            codecLabel: String,
            sourcePlatform: String
        ) {
            sessionEvents += activeDeviceName
            sessionCodecLabels += codecLabel
            sessionSourcePlatforms += sourcePlatform
        }

        override fun onStreamResetNeeded() {
            streamResetCount.incrementAndGet()
        }

        override fun onAudioPacketReceived(packet: AudioFramePacket, isLan: Boolean) {
            audioPackets += packet to isLan
        }

        override fun onNowPlayingReceived(payload: NowPlayingPayload, cachedArt: ByteArray?) {
            nowPlayings += payload to cachedArt
        }

        override fun onArtworkReceived(hash: String, bytes: ByteArray) {
            artworks += hash to bytes
        }

        override fun onProfileUpdateReceived(update: ProfileUpdatePayload) {
            profileUpdates += update
        }

        override fun onHeartbeatUpdated(rttMs: Long, transportLabel: String) {
            heartbeats += rttMs to transportLabel
        }

        override fun onTakeoverPrompt(pendingDeviceName: String?, remainingSec: Int) {
            takeoverPrompts += pendingDeviceName to remainingSec
        }

        override fun onDeviceTrustPrompt(pendingDeviceName: String?, remainingSec: Int) {
            deviceTrustPrompts += pendingDeviceName to remainingSec
        }

        override fun onLyricsReceived(payload: LyricsPayload) {
            lyricsPayloads += payload
        }

        override fun onVolumeControlReceived(payload: VolumeControlPayload) {
            volumeControls += payload
        }

        override fun provideCurrentHeartbeatStats(): HeartbeatPayload = HeartbeatPayload(
            clientTimeMs = 0L,
            jitterBufferMs = 42,
            lateDrops = 1,
            concealedFrames = 0,
            underruns = 0,
            transportName = "LAN TCP",
            activeCodec = "Opus 20ms"
        )
    }

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        callbacks = RecordingCallbacks()
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        server = ReceiverStreamServer(
            context = appContext,
            scope = scope,
            callbacks = callbacks,
            tcpPort = 0,
            enableNsd = false,
            enableBluetooth = false,
            lanIpProvider = { "127.0.0.1" },
            receiverNameProvider = { "TestTV" },
            clockElapsedMs = { elapsedMs.get() },
            clockWallMs = { wallMs.get() },
            tcpTrustStore = object : TcpDeviceTrustStore {
                private val trusted = hashSetOf("dev-1", "dev-A", "dev-B", "dev-C", "dev-D")
                override fun isTrusted(deviceId: String): Boolean = trusted.contains(deviceId)
                override fun trust(deviceId: String) {
                    trusted.add(deviceId)
                }
            }
        )
        server.start(hasBtPermission = false)
        waitUntil(2_000L) { server.boundTcpPort() > 0 }
    }

    @After
    fun tearDown() {
        server.stop()
        scope.cancel()
    }

    private fun openClient(): Pair<Socket, BufferedInputStream> {
        val sock = Socket()
        sock.connect(InetSocketAddress("127.0.0.1", server.boundTcpPort()), 2_000)
        sock.soTimeout = 3_000
        return sock to BufferedInputStream(sock.getInputStream())
    }

    private fun waitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(15L)
        }
        assertTrue("Condition timed out after ${timeoutMs}ms", predicate())
    }

    @Test
    fun handlesHelloHandoverAudioMetadataArtworkHeartbeatAndBye() {
        val (sock1, in1) = openClient()
        try {
            sock1.getOutputStream().write(
                FrameCodec.encode(
                    MsgType.HELLO,
                    ProtocolPayloadCodec.encodeHello(HelloPayload("dev-1", "Phone A", AudioCodecMode.OPUS_20MS, isHandover = false))
                )
            )
            sock1.getOutputStream().flush()
            val ack1Frame = FrameCodec.readFrame(in1)
            assertNotNull(ack1Frame)
            assertEquals(MsgType.HELLO_ACK, ack1Frame!!.type)
            val ack1 = ProtocolPayloadCodec.decodeHelloAck(ack1Frame.payload)
            assertEquals(ArbitrationState.ACTIVE, ack1.arbitrationState)
            assertEquals("TestTV", ack1.receiverName)

            waitUntil { callbacks.sessionEvents.lastOrNull() == "Phone A" }
            assertEquals(1, callbacks.streamResetCount.get())

            // Handover on a replacement socket MUST deliver HANDOVER_OK immediately while keeping sock1 alive briefly
            val (sock2, in2) = openClient()
            try {
                sock2.getOutputStream().write(
                    FrameCodec.encode(
                        MsgType.HELLO,
                        ProtocolPayloadCodec.encodeHello(HelloPayload("dev-1", "Phone A", AudioCodecMode.OPUS_20MS, isHandover = true))
                    )
                )
                sock2.getOutputStream().flush()
                val ack2Frame = FrameCodec.readFrame(in2)
                assertNotNull(ack2Frame)
                assertEquals(MsgType.HELLO_ACK, ack2Frame!!.type)
                val ack2 = ProtocolPayloadCodec.decodeHelloAck(ack2Frame.payload)
                assertEquals(ArbitrationState.HANDOVER_OK, ack2.arbitrationState)
                assertEquals(1, callbacks.streamResetCount.get()) // no buffer reset during smooth handover

                // Wait for 300ms deferred close of old socket
                waitUntil(2_000L) {
                    FrameCodec.readFrame(in1) == null
                }

                // Audio packet reaches active callback
                val pkt = AudioFramePacket(seq = 7L, captureTimestampUs = 1234L, durationMs = 20, flags = 0, payload = byteArrayOf(1, 2, 3))
                sock2.getOutputStream().write(FrameCodec.encode(MsgType.AUDIO_FRAME, pkt.toByteArray()))
                sock2.getOutputStream().flush()
                waitUntil { callbacks.audioPackets.size == 1 }
                assertEquals(7L, callbacks.audioPackets[0].first.seq)
                assertTrue(callbacks.audioPackets[0].second)

                // NowPlaying miss triggers ARTWORK_REQUEST -> ALBUM_ART -> next NowPlaying hits LRU cache!
                val np = NowPlayingPayload(title = "Track", artist = "Band", artworkHash = "art1", isPlaying = true)
                sock2.getOutputStream().write(FrameCodec.encode(MsgType.NOW_PLAYING, ProtocolPayloadCodec.encodeNowPlaying(np)))
                sock2.getOutputStream().flush()
                val artReqFrame = FrameCodec.readFrame(in2)!!
                assertEquals(MsgType.ARTWORK_REQUEST, artReqFrame.type)
                assertEquals("art1", ProtocolPayloadCodec.decodeArtworkRequest(artReqFrame.payload).artworkHash)
                waitUntil { callbacks.nowPlayings.size == 1 }
                assertNull(callbacks.nowPlayings[0].second)

                val jpeg = byteArrayOf(10, 20, 30, 40)
                sock2.getOutputStream().write(FrameCodec.encode(MsgType.ALBUM_ART, AlbumArtPacket("art1", jpeg).toByteArray()))
                sock2.getOutputStream().flush()
                waitUntil { callbacks.artworks.size == 1 }
                assertTrue(jpeg.contentEquals(callbacks.artworks[0].second))

                sock2.getOutputStream().write(
                    FrameCodec.encode(MsgType.NOW_PLAYING, ProtocolPayloadCodec.encodeNowPlaying(np.copy(positionMs = 5_000L)))
                )
                sock2.getOutputStream().flush()
                waitUntil { callbacks.nowPlayings.size == 2 }
                assertTrue(jpeg.contentEquals(callbacks.nowPlayings[1].second))

                val lyrics = LyricsPayload(
                    trackKey = LrcParser.trackIdentityKey(np),
                    status = LyricsStatus.SYNCED,
                    source = "LRCLIB",
                    lines = listOf(
                        LyricsLine(1_000L, "TV Line One"),
                        LyricsLine(4_000L, "TV Line Two")
                    )
                )
                sock2.getOutputStream().write(
                    FrameCodec.encode(MsgType.LYRICS_UPDATE, ProtocolPayloadCodec.encodeLyricsUpdate(lyrics))
                )
                sock2.getOutputStream().flush()
                waitUntil { callbacks.lyricsPayloads.size == 1 }
                assertEquals(lyrics, callbacks.lyricsPayloads[0])

                // Heartbeat ping -> pong (measuredRttMs overrides skewed wall clock when present)
                val ping = HeartbeatPayload(clientTimeMs = wallMs.get() - 720L, measuredRttMs = 14L)
                sock2.getOutputStream().write(FrameCodec.encode(MsgType.HEARTBEAT_PING, ProtocolPayloadCodec.encodeHeartbeat(ping)))
                sock2.getOutputStream().flush()
                val pongFrame = FrameCodec.readFrame(in2)!!
                assertEquals(MsgType.HEARTBEAT_PONG, pongFrame.type)
                assertEquals(42, ProtocolPayloadCodec.decodeHeartbeat(pongFrame.payload).jitterBufferMs)
                assertEquals(14L, ProtocolPayloadCodec.decodeHeartbeat(pongFrame.payload).measuredRttMs)
                waitUntil { callbacks.heartbeats.isNotEmpty() }
                assertEquals(14L, callbacks.heartbeats.last().first)

                // Outgoing remote command & profile update reach sock2; incoming profile update reaches callback
                server.sendRemoteCommand(RemoteCommandPayload(RemoteAction.NEXT))
                val cmdFrame = FrameCodec.readFrame(in2)!!
                assertEquals(MsgType.REMOTE_COMMAND, cmdFrame.type)
                assertEquals(RemoteAction.NEXT, ProtocolPayloadCodec.decodeRemoteCommand(cmdFrame.payload).action)

                server.sendProfileUpdate(
                    ProfileUpdatePayload(
                        revision = 5L,
                        origin = ProfileOrigin.RECEIVER,
                        latencyProfile = LatencyProfile.VIDEO,
                        codec = AudioCodecMode.PCM_10MS,
                        bitrateKbps = 192,
                        eqPreset = EqPreset.ORIGINAL,
                        nightModeDrcEnabled = false,
                        loudnessEnabled = false
                    )
                )
                val profOut = FrameCodec.readFrame(in2)!!
                assertEquals(MsgType.PROFILE_UPDATE, profOut.type)

                sock2.getOutputStream().write(
                    FrameCodec.encode(
                        MsgType.PROFILE_UPDATE,
                        ProtocolPayloadCodec.encodeProfileUpdate(
                            ProfileUpdatePayload(
                                revision = 8L,
                                origin = ProfileOrigin.SENDER,
                                latencyProfile = LatencyProfile.MUSIC,
                                codec = AudioCodecMode.OPUS_20MS,
                                bitrateKbps = 256,
                                eqPreset = EqPreset.WARM_BASS,
                                nightModeDrcEnabled = true,
                                loudnessEnabled = false
                            )
                        )
                    )
                )
                sock2.getOutputStream().flush()
                waitUntil { callbacks.profileUpdates.size == 1 }
                assertEquals(256, callbacks.profileUpdates[0].bitrateKbps)

                val volOut = VolumeControlPayload(
                    revision = 9L,
                    origin = ProfileOrigin.RECEIVER,
                    mode = TvVolumeMode.STREAM_GAIN,
                    volumePercent = 70,
                    muted = false
                )
                server.sendVolumeControl(volOut)
                val volFrameOut = FrameCodec.readFrame(in2)!!
                assertEquals(MsgType.VOLUME_CONTROL, volFrameOut.type)
                assertEquals(volOut, ProtocolPayloadCodec.decodeVolumeControl(volFrameOut.payload))

                val volIn = volOut.copy(revision = 10L, origin = ProfileOrigin.SENDER, volumePercent = 45, muted = true)
                sock2.getOutputStream().write(FrameCodec.encode(MsgType.VOLUME_CONTROL, ProtocolPayloadCodec.encodeVolumeControl(volIn)))
                sock2.getOutputStream().flush()
                waitUntil { callbacks.volumeControls.size == 1 }
                assertEquals(volIn, callbacks.volumeControls[0])

                // Graceful BYE closes session without error
                sock2.getOutputStream().write(
                    FrameCodec.encode(
                        MsgType.SESSION_CONTROL,
                        ProtocolPayloadCodec.encodeSessionControl(SessionControlPayload(SessionControlAction.BYE, "Done"))
                    )
                )
                sock2.getOutputStream().flush()
                waitUntil { callbacks.sessionEvents.lastOrNull() == null }
            } finally {
                runCatching { sock2.close() }
            }
        } finally {
            runCatching { sock1.close() }
        }
    }

    @Test
    fun handlesTakeoverAcceptDenyChallengerDisconnectAutoPreemptAndUnauthTimeout() {
        val (s1, in1) = openClient()
        val (s2, in2) = openClient()
        val (s3, in3) = openClient()
        val (idleSock, idleIn) = openClient()

        try {
            // Device A active & actively sending audio
            s1.getOutputStream().write(
                FrameCodec.encode(MsgType.HELLO, ProtocolPayloadCodec.encodeHello(HelloPayload("dev-A", "Phone A", AudioCodecMode.OPUS_20MS)))
            )
            s1.getOutputStream().flush()
            assertEquals(ArbitrationState.ACTIVE, ProtocolPayloadCodec.decodeHelloAck(FrameCodec.readFrame(in1)!!.payload).arbitrationState)
            val audio = AudioFramePacket(1L, 1L, 20, flags = 0, payload = byteArrayOf(5, 6, 7))
            s1.getOutputStream().write(FrameCodec.encode(MsgType.AUDIO_FRAME, audio.toByteArray()))
            s1.getOutputStream().flush()
            waitUntil { callbacks.audioPackets.size == 1 }

            // Device B challenges while A is active -> STANDBY_BUSY + prompt
            s2.getOutputStream().write(
                FrameCodec.encode(MsgType.HELLO, ProtocolPayloadCodec.encodeHello(HelloPayload("dev-B", "Phone B", AudioCodecMode.OPUS_20MS)))
            )
            s2.getOutputStream().flush()
            val ackB = ProtocolPayloadCodec.decodeHelloAck(FrameCodec.readFrame(in2)!!.payload)
            assertEquals(ArbitrationState.STANDBY_BUSY, ackB.arbitrationState)
            waitUntil { callbacks.takeoverPrompts.any { it.first == "Phone B" } }

            // Deny B -> B receives TAKEOVER_DENIED and closes
            server.respondToTakeover(accept = false)
            val denyFrame = FrameCodec.readFrame(in2)!!
            assertEquals(MsgType.SESSION_CONTROL, denyFrame.type)
            assertEquals(SessionControlAction.TAKEOVER_DENIED, ProtocolPayloadCodec.decodeSessionControl(denyFrame.payload).action)

            // Device C challenges -> accept -> A receives PREEMPTED_BY_OTHER, C receives TAKEOVER_GRANTED
            s3.getOutputStream().write(
                FrameCodec.encode(MsgType.HELLO, ProtocolPayloadCodec.encodeHello(HelloPayload("dev-C", "Phone C", AudioCodecMode.OPUS_20MS)))
            )
            s3.getOutputStream().flush()
            assertEquals(ArbitrationState.STANDBY_BUSY, ProtocolPayloadCodec.decodeHelloAck(FrameCodec.readFrame(in3)!!.payload).arbitrationState)
            waitUntil { callbacks.takeoverPrompts.any { it.first == "Phone C" } }

            server.respondToTakeover(accept = true)
            val preemptA = FrameCodec.readFrame(in1)!!
            assertEquals(SessionControlAction.PREEMPTED_BY_OTHER, ProtocolPayloadCodec.decodeSessionControl(preemptA.payload).action)
            val grantC = FrameCodec.readFrame(in3)!!
            assertEquals(SessionControlAction.TAKEOVER_GRANTED, ProtocolPayloadCodec.decodeSessionControl(grantC.payload).action)
            waitUntil { callbacks.sessionEvents.lastOrNull() == "Phone C" }

            // Phone C transitions to SILENCE_DTX -> starts 15s idle timer while keepalive ping prevents watchdog kick
            s3.getOutputStream().write(
                FrameCodec.encode(
                    MsgType.AUDIO_FRAME,
                    AudioFramePacket(1L, 1L, 20, flags = AudioFrameFlags.SILENCE_DTX, payload = ByteArray(0)).toByteArray()
                )
            )
            s3.getOutputStream().flush()
            waitUntil { callbacks.audioPackets.size >= 2 }

            // Advance 8s: unauthenticated idleSock (>5s) is kicked by watchdog; keep s3 alive with HEARTBEAT_PING
            elapsedMs.addAndGet(8_000L)
            s3.getOutputStream().write(
                FrameCodec.encode(
                    MsgType.HEARTBEAT_PING,
                    ProtocolPayloadCodec.encodeHeartbeat(HeartbeatPayload(clientTimeMs = wallMs.get() - 5L))
                )
            )
            s3.getOutputStream().flush()
            assertEquals(MsgType.HEARTBEAT_PONG, FrameCodec.readFrame(in3)!!.type)
            waitUntil(4_000L) { FrameCodec.readFrame(idleIn) == null }

            // Advance +8s (16s since s3 connected with zero audio > 15s AutoPreempt, only 8s since ping < 10s watchdog)
            elapsedMs.addAndGet(8_000L)
            val (s4, in4) = openClient()
            try {
                s4.getOutputStream().write(
                    FrameCodec.encode(MsgType.HELLO, ProtocolPayloadCodec.encodeHello(HelloPayload("dev-D", "Phone D", AudioCodecMode.OPUS_20MS)))
                )
                s4.getOutputStream().flush()
                assertEquals(ArbitrationState.ACTIVE, ProtocolPayloadCodec.decodeHelloAck(FrameCodec.readFrame(in4)!!.payload).arbitrationState)
                val preemptC = FrameCodec.readFrame(in3)!!
                assertEquals(SessionControlAction.PREEMPTED_BY_OTHER, ProtocolPayloadCodec.decodeSessionControl(preemptC.payload).action)
            } finally {
                runCatching { s4.close() }
            }
        } finally {
            runCatching { s1.close() }
            runCatching { s2.close() }
            runCatching { s3.close() }
            runCatching { idleSock.close() }
        }
    }

    @Test
    fun unknownTcpDevicePromptsOnTvRejectsUntilApprovedThenPersistsWhileBtAutoTrusts() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val prefsName = "trust_test_${System.nanoTime()}"
        val prefs = appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val cb1 = RecordingCallbacks()
        val srv1 = ReceiverStreamServer(
            context = appContext,
            scope = scope,
            callbacks = cb1,
            tcpPort = 0,
            enableNsd = false,
            enableBluetooth = false,
            lanIpProvider = { "127.0.0.1" },
            receiverNameProvider = { "TestTV" },
            clockElapsedMs = { elapsedMs.get() },
            clockWallMs = { wallMs.get() },
            tcpTrustStore = SharedPreferencesTcpDeviceTrustStore(prefs)
        )
        srv1.start(hasBtPermission = false)
        waitUntil(2_000L) { srv1.boundTcpPort() > 0 }

        try {
            // 1) Unknown TCP device receives STANDBY_BUSY + TV trust prompt; audio before approval is dropped
            val sock1 = Socket().apply {
                connect(InetSocketAddress("127.0.0.1", srv1.boundTcpPort()), 2_000)
                soTimeout = 3_000
            }
            val in1 = BufferedInputStream(sock1.getInputStream())
            try {
                sock1.getOutputStream().write(
                    FrameCodec.encode(MsgType.HELLO, ProtocolPayloadCodec.encodeHello(HelloPayload("tcp-new-1", "Guest Phone", AudioCodecMode.OPUS_20MS)))
                )
                sock1.getOutputStream().flush()
                val ack1 = ProtocolPayloadCodec.decodeHelloAck(FrameCodec.readFrame(in1)!!.payload)
                assertFalse(ack1.accepted)
                assertEquals(ArbitrationState.STANDBY_BUSY, ack1.arbitrationState)
                waitUntil { cb1.deviceTrustPrompts.any { it.first == "Guest Phone" } }

                sock1.getOutputStream().write(
                    FrameCodec.encode(MsgType.AUDIO_FRAME, AudioFramePacket(1L, 1L, 20, flags = 0, payload = byteArrayOf(1, 2, 3)).toByteArray())
                )
                sock1.getOutputStream().flush()
                Thread.sleep(60L)
                assertTrue("Unapproved TCP client must not deliver audio", cb1.audioPackets.isEmpty())

                // 2) Reject -> receives TAKEOVER_DENIED and closes without persisting trust
                srv1.respondToTakeover(accept = false)
                val deny = FrameCodec.readFrame(in1)!!
                assertEquals(SessionControlAction.TAKEOVER_DENIED, ProtocolPayloadCodec.decodeSessionControl(deny.payload).action)
            } finally {
                runCatching { sock1.close() }
            }

            // 3) Reconnect -> still untrusted, prompts again; approve -> TAKEOVER_GRANTED & audio accepted
            val sock2 = Socket().apply {
                connect(InetSocketAddress("127.0.0.1", srv1.boundTcpPort()), 2_000)
                soTimeout = 3_000
            }
            val in2 = BufferedInputStream(sock2.getInputStream())
            try {
                cb1.deviceTrustPrompts.clear()
                sock2.getOutputStream().write(
                    FrameCodec.encode(MsgType.HELLO, ProtocolPayloadCodec.encodeHello(HelloPayload("tcp-new-1", "Guest Phone", AudioCodecMode.OPUS_20MS)))
                )
                sock2.getOutputStream().flush()
                assertEquals(ArbitrationState.STANDBY_BUSY, ProtocolPayloadCodec.decodeHelloAck(FrameCodec.readFrame(in2)!!.payload).arbitrationState)
                waitUntil { cb1.deviceTrustPrompts.any { it.first == "Guest Phone" } }

                srv1.respondToTakeover(accept = true)
                val grant = FrameCodec.readFrame(in2)!!
                val grantPayload = ProtocolPayloadCodec.decodeSessionControl(grant.payload)
                assertEquals(SessionControlAction.TAKEOVER_GRANTED, grantPayload.action)
                val provisionedSecret = grantPayload.authSecretHex
                assertNotNull("TOFU approval must provision a 256-bit shared secret", provisionedSecret)
                assertEquals(64, provisionedSecret!!.length)
                waitUntil { cb1.sessionEvents.lastOrNull() == "Guest Phone" }

                sock2.getOutputStream().write(
                    FrameCodec.encode(MsgType.AUDIO_FRAME, AudioFramePacket(2L, 2L, 20, flags = 0, payload = byteArrayOf(9, 8)).toByteArray())
                )
                sock2.getOutputStream().flush()
                waitUntil { cb1.audioPackets.size == 1 }

                // 4) New server instance sharing persisted prefs verifies HMAC challenge before trusting tcp-new-1
                sock2.close()
                waitUntil { cb1.sessionEvents.lastOrNull() == null }
                srv1.stop()

                val cb2 = RecordingCallbacks()
                val srv2 = ReceiverStreamServer(
                    context = appContext,
                    scope = scope,
                    callbacks = cb2,
                    tcpPort = 0,
                    enableNsd = false,
                    enableBluetooth = false,
                    lanIpProvider = { "127.0.0.1" },
                    receiverNameProvider = { "TestTV" },
                    clockElapsedMs = { elapsedMs.get() },
                    clockWallMs = { wallMs.get() },
                    tcpTrustStore = SharedPreferencesTcpDeviceTrustStore(appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE))
                )
                srv2.start(hasBtPermission = false)
                waitUntil(2_000L) { srv2.boundTcpPort() > 0 }
                try {
                    val sock3 = Socket().apply {
                        connect(InetSocketAddress("127.0.0.1", srv2.boundTcpPort()), 2_000)
                        soTimeout = 3_000
                    }
                    val in3 = BufferedInputStream(sock3.getInputStream())
                    try {
                        val helloInit = HelloPayload("tcp-new-1", "Guest Phone", AudioCodecMode.OPUS_20MS)
                        sock3.getOutputStream().write(
                            FrameCodec.encode(MsgType.HELLO, ProtocolPayloadCodec.encodeHello(helloInit))
                        )
                        sock3.getOutputStream().flush()
                        val challengeAck = ProtocolPayloadCodec.decodeHelloAck(FrameCodec.readFrame(in3)!!.payload)
                        assertFalse(challengeAck.accepted)
                        assertNotNull("Trusted TCP reconnect must issue challenge nonce", challengeAck.authChallengeNonce)

                        val hmac = com.ilya.tvstream.shared.protocol.ProtocolAuth.computeHelloHmac(
                            secretHex = provisionedSecret,
                            nonce = challengeAck.authChallengeNonce!!,
                            deviceId = "tcp-new-1",
                            isHandover = false
                        )!!
                        sock3.getOutputStream().write(
                            FrameCodec.encode(
                                MsgType.HELLO,
                                ProtocolPayloadCodec.encodeHello(
                                    helloInit.copy(authChallenge = challengeAck.authChallengeNonce, authHmac = hmac)
                                )
                            )
                        )
                        sock3.getOutputStream().flush()
                        val ack3 = ProtocolPayloadCodec.decodeHelloAck(FrameCodec.readFrame(in3)!!.payload)
                        assertTrue(ack3.accepted)
                        assertEquals(ArbitrationState.ACTIVE, ack3.arbitrationState)
                        assertTrue(cb2.deviceTrustPrompts.isEmpty())
                    } finally {
                        runCatching { sock3.close() }
                    }
                    waitUntil { cb2.sessionEvents.lastOrNull() == null }

                    // Unknown BT device connects over non-LAN stream -> auto-trusted with zero prompt
                    val btClientToServerOut = PipedOutputStream()
                    val btServerIn = PipedInputStream(btClientToServerOut, 8192)
                    val btServerToClientOut = PipedOutputStream()
                    val btClientIn = PipedInputStream(btServerToClientOut, 8192)
                    srv2.acceptStreamForTest(isLan = false, input = btServerIn, output = btServerToClientOut) {
                        runCatching { btServerIn.close() }
                        runCatching { btServerToClientOut.close() }
                    }
                    try {
                        btClientToServerOut.write(
                            FrameCodec.encode(MsgType.HELLO, ProtocolPayloadCodec.encodeHello(HelloPayload("bt-only-unknown", "BT Phone", AudioCodecMode.OPUS_20MS)))
                        )
                        btClientToServerOut.flush()
                        val btAck = ProtocolPayloadCodec.decodeHelloAck(FrameCodec.readFrame(btClientIn)!!.payload)
                        assertTrue(btAck.accepted)
                        assertEquals(ArbitrationState.ACTIVE, btAck.arbitrationState)
                        assertTrue(cb2.deviceTrustPrompts.isEmpty())
                    } finally {
                        runCatching { btClientToServerOut.close() }
                        runCatching { btClientIn.close() }
                    }
                } finally {
                    srv2.stop()
                }
                return
            } finally {
                runCatching { sock2.close() }
            }
        } finally {
            srv1.stop()
        }
    }

    @Test
    fun invalidLanTcpHmacPreservesOwnerTrustWhileRequiringTvConfirmation() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val prefs = appContext.getSharedPreferences("trust_auth_bad_hmac_${System.nanoTime()}", Context.MODE_PRIVATE)
        val trustStore = SharedPreferencesTcpDeviceTrustStore(prefs)
        trustStore.trustWithSecret("tcp-auth-dev")
        assertTrue(trustStore.isTrusted("tcp-auth-dev"))

        val cb = RecordingCallbacks()
        val srv = ReceiverStreamServer(
            context = appContext,
            scope = scope,
            callbacks = cb,
            tcpPort = 0,
            enableNsd = false,
            enableBluetooth = false,
            lanIpProvider = { "127.0.0.1" },
            receiverNameProvider = { "TestTV" },
            clockElapsedMs = { elapsedMs.get() },
            clockWallMs = { wallMs.get() },
            tcpTrustStore = trustStore
        )
        srv.start(hasBtPermission = false)
        waitUntil(2_000L) { srv.boundTcpPort() > 0 }
        try {
            val sock = Socket().apply {
                connect(InetSocketAddress("127.0.0.1", srv.boundTcpPort()), 2_000)
                soTimeout = 3_000
            }
            val input = BufferedInputStream(sock.getInputStream())
            try {
                val initHello = HelloPayload("tcp-auth-dev", "Spoofed Pixel", AudioCodecMode.OPUS_20MS)
                sock.getOutputStream().write(FrameCodec.encode(MsgType.HELLO, ProtocolPayloadCodec.encodeHello(initHello)))
                sock.getOutputStream().flush()
                val challenge = ProtocolPayloadCodec.decodeHelloAck(FrameCodec.readFrame(input)!!.payload)
                assertNotNull(challenge.authChallengeNonce)

                // Reply with bad HMAC -> server must require TV confirmation without erasing existing owner trust
                sock.getOutputStream().write(
                    FrameCodec.encode(
                        MsgType.HELLO,
                        ProtocolPayloadCodec.encodeHello(
                            initHello.copy(authChallenge = challenge.authChallengeNonce, authHmac = "00".repeat(32))
                        )
                    )
                )
                sock.getOutputStream().flush()
                val ack2 = ProtocolPayloadCodec.decodeHelloAck(FrameCodec.readFrame(input)!!.payload)
                assertFalse(ack2.accepted)
                assertEquals(ArbitrationState.STANDBY_BUSY, ack2.arbitrationState)
                assertTrue("Invalid HMAC must NOT wipe existing owner trust before user decision", trustStore.isTrusted("tcp-auth-dev"))
                waitUntil { cb.deviceTrustPrompts.any { it.first == "Spoofed Pixel" } }

                sock.getOutputStream().write(
                    FrameCodec.encode(MsgType.AUDIO_FRAME, AudioFramePacket(1L, 1L, 20, flags = 0, payload = byteArrayOf(7)).toByteArray())
                )
                sock.getOutputStream().flush()
                Thread.sleep(50L)
                assertTrue("Unauthenticated client must not deliver audio", cb.audioPackets.isEmpty())
            } finally {
                runCatching { sock.close() }
            }
        } finally {
            srv.stop()
        }
    }

    @Test
    fun tcpServerExposesLargeBufferConstantsAndReportsPcmLosslessSessionCodec() {
        assertTrue(ReceiverStreamServer.LAN_TCP_SOCKET_BUFFER_BYTES >= 262_144)
        assertTrue(ReceiverStreamServer.SOCKET_STREAM_BUFFER_BYTES >= 32_768)

        val sock = Socket().apply {
            connect(InetSocketAddress("127.0.0.1", server.boundTcpPort()), 2_000)
            soTimeout = 3_000
        }
        val input = BufferedInputStream(sock.getInputStream())
        sock.getOutputStream().write(
            FrameCodec.encode(
                MsgType.HELLO,
                ProtocolPayloadCodec.encodeHello(
                    HelloPayload(
                        deviceId = "dev-1",
                        deviceName = "Lossless Phone",
                        codec = AudioCodecMode.PCM_20MS,
                        bitrateKbps = 1536
                    )
                )
            )
        )
        sock.getOutputStream().flush()
        val ack = ProtocolPayloadCodec.decodeHelloAck(FrameCodec.readFrame(input)!!.payload)
        assertTrue(ack.accepted)
        waitUntil { callbacks.sessionEvents.any { it == "Lossless Phone" } }
        assertEquals(
            com.ilya.tvstream.shared.protocol.AudioQualityPolicy.formatCodecLabel(AudioCodecMode.PCM_20MS),
            callbacks.sessionCodecLabels.last()
        )
        runCatching { sock.close() }
    }

    @Test
    fun sendByeAndDisconnectActiveSendsByeFrameAndClearsSessionWithoutPromptOnReconnect() {
        val sock = Socket().apply {
            connect(InetSocketAddress("127.0.0.1", server.boundTcpPort()), 2_000)
            soTimeout = 3_000
        }
        val input = BufferedInputStream(sock.getInputStream())
        sock.getOutputStream().write(
            FrameCodec.encode(
                MsgType.HELLO,
                ProtocolPayloadCodec.encodeHello(
                    HelloPayload(deviceId = "dev-1", deviceName = "Pixel 9", codec = AudioCodecMode.OPUS_20MS)
                )
            )
        )
        sock.getOutputStream().flush()
        val ack = ProtocolPayloadCodec.decodeHelloAck(FrameCodec.readFrame(input)!!.payload)
        assertTrue(ack.accepted)
        waitUntil { callbacks.sessionEvents.lastOrNull() == "Pixel 9" }

        server.sendByeAndDisconnectActive("Sound returned to phone")

        val frame = FrameCodec.readFrame(input)
        assertNotNull(frame)
        assertEquals(MsgType.SESSION_CONTROL, frame!!.type)
        val ctrl = ProtocolPayloadCodec.decodeSessionControl(frame.payload)
        assertEquals(SessionControlAction.BYE, ctrl.action)
        assertEquals("Sound returned to phone", ctrl.reason)
        assertNull(FrameCodec.readFrame(input))
        waitUntil { callbacks.sessionEvents.lastOrNull() == null }
        runCatching { sock.close() }

        // Clean reconnect afterwards must succeed without triggering any takeover prompt
        val sock2 = Socket().apply {
            connect(InetSocketAddress("127.0.0.1", server.boundTcpPort()), 2_000)
            soTimeout = 3_000
        }
        val in2 = BufferedInputStream(sock2.getInputStream())
        sock2.getOutputStream().write(
            FrameCodec.encode(
                MsgType.HELLO,
                ProtocolPayloadCodec.encodeHello(
                    HelloPayload(deviceId = "dev-1", deviceName = "Pixel 9", codec = AudioCodecMode.OPUS_20MS)
                )
            )
        )
        sock2.getOutputStream().flush()
        val ack2 = ProtocolPayloadCodec.decodeHelloAck(FrameCodec.readFrame(in2)!!.payload)
        assertTrue(ack2.accepted)
        waitUntil { callbacks.sessionEvents.lastOrNull() == "Pixel 9" }
        assertTrue(callbacks.takeoverPrompts.isEmpty())
        runCatching { sock2.close() }
    }

    @Test
    fun configureAcceptedTcpSocketSetsLowDelayTrafficClassAndTcpOptions() {
        assertEquals(0x10, ReceiverStreamServer.TCP_LOW_DELAY_TRAFFIC_CLASS)
        var recordedTrafficClass: Int? = null
        var recordedNoDelay: Boolean? = null
        var recordedKeepAlive: Boolean? = null
        var recordedTimeout: Int? = null
        var recordedRecvBuf: Int? = null
        var recordedSendBuf: Int? = null
        val fakeSocket = object : Socket() {
            override fun setTrafficClass(tc: Int) {
                recordedTrafficClass = tc
            }

            override fun setTcpNoDelay(on: Boolean) {
                recordedNoDelay = on
            }

            override fun setKeepAlive(on: Boolean) {
                recordedKeepAlive = on
            }

            override fun setSoTimeout(timeout: Int) {
                recordedTimeout = timeout
            }

            override fun setReceiveBufferSize(size: Int) {
                recordedRecvBuf = size
            }

            override fun setSendBufferSize(size: Int) {
                recordedSendBuf = size
            }
        }
        ReceiverStreamServer.configureAcceptedTcpSocket(fakeSocket)
        assertEquals(0x10, recordedTrafficClass)
        assertEquals(true, recordedNoDelay)
        assertEquals(true, recordedKeepAlive)
        assertEquals(0, recordedTimeout)
        assertEquals(ReceiverStreamServer.LAN_TCP_SOCKET_BUFFER_BYTES, recordedRecvBuf)
        assertEquals(ReceiverStreamServer.LAN_TCP_SOCKET_BUFFER_BYTES, recordedSendBuf)
    }

    @Test
    fun concurrentBtChallengerDoesNotHijackPendingLanTrustPromptAndBtTakeoverProvisionsSecret() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val prefs = appContext.getSharedPreferences("trust_concurrent_${System.nanoTime()}", Context.MODE_PRIVATE)
        val trustStore = SharedPreferencesTcpDeviceTrustStore(prefs)
        trustStore.trustWithSecret("active-dev")

        val cb = RecordingCallbacks()
        val srv = ReceiverStreamServer(
            context = appContext,
            scope = scope,
            callbacks = cb,
            tcpPort = 0,
            enableNsd = false,
            enableBluetooth = false,
            lanIpProvider = { "127.0.0.1" },
            receiverNameProvider = { "TestTV" },
            clockElapsedMs = { elapsedMs.get() },
            clockWallMs = { wallMs.get() },
            tcpTrustStore = trustStore
        )
        srv.start(hasBtPermission = false)
        waitUntil(2_000L) { srv.boundTcpPort() > 0 }
        try {
            // 1) Active phone A authenticated over BT stream
            val aOut = PipedOutputStream()
            val aServerIn = PipedInputStream(aOut, 8192)
            val aServerOut = PipedOutputStream()
            val aIn = PipedInputStream(aServerOut, 8192)
            srv.acceptStreamForTest(isLan = false, input = aServerIn, output = aServerOut) {
                runCatching { aServerIn.close() }
                runCatching { aServerOut.close() }
            }
            aOut.write(FrameCodec.encode(MsgType.HELLO, ProtocolPayloadCodec.encodeHello(HelloPayload("active-dev", "Phone A", AudioCodecMode.OPUS_20MS))))
            aOut.flush()
            assertEquals(ArbitrationState.ACTIVE, ProtocolPayloadCodec.decodeHelloAck(FrameCodec.readFrame(aIn)!!.payload).arbitrationState)

            // 2) Untrusted LAN phone C connects -> opens deviceTrustPrompt
            val cSock = Socket().apply {
                connect(InetSocketAddress("127.0.0.1", srv.boundTcpPort()), 2_000)
                soTimeout = 3_000
            }
            val cIn = BufferedInputStream(cSock.getInputStream())
            cSock.getOutputStream().write(
                FrameCodec.encode(MsgType.HELLO, ProtocolPayloadCodec.encodeHello(HelloPayload("lan-untrusted-c", "Untrusted C", AudioCodecMode.OPUS_20MS)))
            )
            cSock.getOutputStream().flush()
            val cAck = ProtocolPayloadCodec.decodeHelloAck(FrameCodec.readFrame(cIn)!!.payload)
            assertEquals(ArbitrationState.STANDBY_BUSY, cAck.arbitrationState)
            waitUntil { cb.deviceTrustPrompts.any { it.first == "Untrusted C" } }

            // 3) While C prompt is active, BT phone B arrives -> must be rejected busy without clobbering C or opening takeover banner!
            val b1Out = PipedOutputStream()
            val b1ServerIn = PipedInputStream(b1Out, 8192)
            val b1ServerOut = PipedOutputStream()
            val b1In = PipedInputStream(b1ServerOut, 8192)
            srv.acceptStreamForTest(isLan = false, input = b1ServerIn, output = b1ServerOut) {
                runCatching { b1ServerIn.close() }
                runCatching { b1ServerOut.close() }
            }
            b1Out.write(FrameCodec.encode(MsgType.HELLO, ProtocolPayloadCodec.encodeHello(HelloPayload("bt-untrusted-b", "BT Phone B", AudioCodecMode.OPUS_20MS))))
            b1Out.flush()
            val b1Ack = ProtocolPayloadCodec.decodeHelloAck(FrameCodec.readFrame(b1In)!!.payload)
            assertEquals(ArbitrationState.STANDBY_BUSY, b1Ack.arbitrationState)
            val b1Ctrl = ProtocolPayloadCodec.decodeSessionControl(FrameCodec.readFrame(b1In)!!.payload)
            assertEquals(SessionControlAction.TAKEOVER_DENIED, b1Ctrl.action)
            assertTrue("Busy challenger must NOT hijack active trust prompt with takeover banner", cb.takeoverPrompts.isEmpty())

            // Reject C -> clears trust prompt without granting C trust
            srv.respondToTakeover(false)
            val cCtrl = ProtocolPayloadCodec.decodeSessionControl(FrameCodec.readFrame(cIn)!!.payload)
            assertEquals(SessionControlAction.TAKEOVER_DENIED, cCtrl.action)
            assertFalse(trustStore.isTrusted("lan-untrusted-c"))
            runCatching { cSock.close() }

            // 4) Now BT Phone B (no LAN secret yet!) challenges active Phone A -> approved BT takeover MUST provision LAN authSecretHex
            assertFalse(trustStore.isTrusted("bt-untrusted-b"))
            val b2Out = PipedOutputStream()
            val b2ServerIn = PipedInputStream(b2Out, 8192)
            val b2ServerOut = PipedOutputStream()
            val b2In = PipedInputStream(b2ServerOut, 8192)
            srv.acceptStreamForTest(isLan = false, input = b2ServerIn, output = b2ServerOut) {
                runCatching { b2ServerIn.close() }
                runCatching { b2ServerOut.close() }
            }
            b2Out.write(FrameCodec.encode(MsgType.HELLO, ProtocolPayloadCodec.encodeHello(HelloPayload("bt-untrusted-b", "BT Phone B", AudioCodecMode.OPUS_20MS))))
            b2Out.flush()
            val b2Ack = ProtocolPayloadCodec.decodeHelloAck(FrameCodec.readFrame(b2In)!!.payload)
            assertEquals(ArbitrationState.STANDBY_BUSY, b2Ack.arbitrationState)
            waitUntil { cb.takeoverPrompts.any { it.first == "BT Phone B" } }

            srv.respondToTakeover(true)
            val b2Ctrl = ProtocolPayloadCodec.decodeSessionControl(FrameCodec.readFrame(b2In)!!.payload)
            assertEquals(SessionControlAction.TAKEOVER_GRANTED, b2Ctrl.action)
            assertNotNull("Approved BT takeover must provision LAN authSecretHex for seamless upgrade", b2Ctrl.authSecretHex)
            assertEquals(trustStore.sharedSecretHex("bt-untrusted-b"), b2Ctrl.authSecretHex)

            // Forget all trusted phones clears trust store cleanly
            srv.forgetAllTrustedPhones()
            assertFalse(trustStore.isTrusted("bt-untrusted-b"))
            assertTrue(trustStore.trustedDeviceIds().isEmpty())
        } finally {
            srv.stop()
        }
    }

    @Test
    fun tracksSourcePlatformSelectsFallbackDeviceNameAndPlatformByeReason() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val cases = listOf(
            Triple(SourcePlatform.WINDOWS, "WaveBridge Desktop", R.string.tv_ctrl_returned_to_windows),
            Triple(SourcePlatform.STEAMOS, "WaveBridge Steam Deck", R.string.tv_ctrl_returned_to_steamos),
            Triple(SourcePlatform.LINUX, "WaveBridge Desktop", R.string.tv_ctrl_returned_to_linux),
            Triple(SourcePlatform.MACOS, "WaveBridge Desktop", R.string.tv_ctrl_returned_to_macos),
            Triple(SourcePlatform.ANDROID, "WaveBridge Phone", R.string.tv_ctrl_returned_to_phone),
            Triple("CHROMEOS", "WaveBridge Device", R.string.tv_ctrl_returned_to_device)
        )

        cases.forEach { (wirePlatform, expectedFallbackName, expectedByeReasonRes) ->
            val beforeSessionCount = callbacks.sessionEvents.size
            val sock = Socket().apply {
                connect(InetSocketAddress("127.0.0.1", server.boundTcpPort()), 2_000)
                soTimeout = 3_000
            }
            val input = BufferedInputStream(sock.getInputStream())
            sock.getOutputStream().write(
                FrameCodec.encode(
                    MsgType.HELLO,
                    ProtocolPayloadCodec.encodeHello(
                        HelloPayload(
                            deviceId = "dev-1",
                            deviceName = "   ",
                            codec = AudioCodecMode.OPUS_20MS,
                            sourcePlatform = wirePlatform
                        )
                    )
                )
            )
            sock.getOutputStream().flush()
            val ack = ProtocolPayloadCodec.decodeHelloAck(FrameCodec.readFrame(input)!!.payload)
            assertTrue("Platform $wirePlatform must be accepted", ack.accepted)
            waitUntil { callbacks.sessionEvents.size > beforeSessionCount && callbacks.sessionEvents.lastOrNull() == expectedFallbackName }

            val expectedNormalized = SourcePlatform.normalizeWireValue(wirePlatform)
            assertEquals(expectedNormalized, callbacks.sessionSourcePlatforms.lastOrNull())

            server.sendByeAndDisconnectActive()
            val frame = FrameCodec.readFrame(input)
            assertNotNull("Platform $wirePlatform must receive BYE frame", frame)
            assertEquals(MsgType.SESSION_CONTROL, frame!!.type)
            val ctrl = ProtocolPayloadCodec.decodeSessionControl(frame.payload)
            assertEquals(SessionControlAction.BYE, ctrl.action)
            assertEquals(app.getString(expectedByeReasonRes), ctrl.reason)
            runCatching { sock.close() }
            waitUntil { callbacks.sessionEvents.lastOrNull() == null }
        }
    }

    @Test
    fun legacyWireHelloWithoutPlatformNullPlatformAndUntrustedDesktopPromptWorkOverTcp() {
        val app = ApplicationProvider.getApplicationContext<Context>()

        // 1) Raw legacy JSON omitting sourcePlatform + empty deviceName -> defaults to ANDROID & WaveBridge Phone
        run {
            val beforeCount = callbacks.sessionEvents.size
            val (sock, input) = openClient()
            val legacyHelloBytes =
                """{"deviceId":"dev-1","deviceName":"","codec":"OPUS_20MS","bitrateKbps":256,"latencyProfile":"MUSIC"}"""
                    .encodeToByteArray()
            sock.getOutputStream().write(FrameCodec.encode(MsgType.HELLO, legacyHelloBytes))
            sock.getOutputStream().flush()
            val ack = ProtocolPayloadCodec.decodeHelloAck(FrameCodec.readFrame(input)!!.payload)
            assertTrue("Legacy HELLO omitting sourcePlatform must be accepted", ack.accepted)
            waitUntil { callbacks.sessionEvents.size > beforeCount && callbacks.sessionEvents.lastOrNull() == "WaveBridge Phone" }
            assertEquals(SourcePlatform.ANDROID, callbacks.sessionSourcePlatforms.lastOrNull())

            server.sendByeAndDisconnectActive()
            val byeFrame = FrameCodec.readFrame(input)!!
            val byeCtrl = ProtocolPayloadCodec.decodeSessionControl(byeFrame.payload)
            assertEquals(app.getString(R.string.tv_ctrl_returned_to_phone), byeCtrl.reason)
            runCatching { sock.close() }
            waitUntil { callbacks.sessionEvents.lastOrNull() == null }
        }

        // 2) Raw JSON with explicit "sourcePlatform": null + whitespace deviceName -> coerces to ANDROID
        run {
            val beforeCount = callbacks.sessionEvents.size
            val (sock, input) = openClient()
            val nullPlatformBytes =
                """{"deviceId":"dev-1","deviceName":"   ","codec":"OPUS_20MS","bitrateKbps":256,"latencyProfile":"MUSIC","sourcePlatform":null}"""
                    .encodeToByteArray()
            sock.getOutputStream().write(FrameCodec.encode(MsgType.HELLO, nullPlatformBytes))
            sock.getOutputStream().flush()
            val ackFrame = FrameCodec.readFrame(input)
            assertNotNull("Explicit null sourcePlatform must not drop TCP handshake", ackFrame)
            val ack = ProtocolPayloadCodec.decodeHelloAck(ackFrame!!.payload)
            assertTrue(ack.accepted)
            waitUntil { callbacks.sessionEvents.size > beforeCount && callbacks.sessionEvents.lastOrNull() == "WaveBridge Phone" }
            assertEquals(SourcePlatform.ANDROID, callbacks.sessionSourcePlatforms.lastOrNull())

            server.sendByeAndDisconnectActive()
            assertNotNull(FrameCodec.readFrame(input))
            runCatching { sock.close() }
            waitUntil { callbacks.sessionEvents.lastOrNull() == null }
        }

        // 3) Untrusted LAN WINDOWS client with blank deviceName -> trust prompt uses WaveBridge Desktop & promotion preserves WINDOWS
        run {
            val beforeCount = callbacks.sessionEvents.size
            val (sock, input) = openClient()
            sock.getOutputStream().write(
                FrameCodec.encode(
                    MsgType.HELLO,
                    ProtocolPayloadCodec.encodeHello(
                        HelloPayload(
                            deviceId = "untrusted-win-lan",
                            deviceName = "  ",
                            codec = AudioCodecMode.OPUS_20MS,
                            sourcePlatform = SourcePlatform.WINDOWS
                        )
                    )
                )
            )
            sock.getOutputStream().flush()
            val ack = ProtocolPayloadCodec.decodeHelloAck(FrameCodec.readFrame(input)!!.payload)
            assertEquals(ArbitrationState.STANDBY_BUSY, ack.arbitrationState)
            waitUntil { callbacks.deviceTrustPrompts.any { it.first == "WaveBridge Desktop" } }

            server.respondToTakeover(true)
            val granted = ProtocolPayloadCodec.decodeSessionControl(FrameCodec.readFrame(input)!!.payload)
            assertEquals(SessionControlAction.TAKEOVER_GRANTED, granted.action)
            waitUntil { callbacks.sessionEvents.size > beforeCount && callbacks.sessionEvents.lastOrNull() == "WaveBridge Desktop" }
            assertEquals(SourcePlatform.WINDOWS, callbacks.sessionSourcePlatforms.lastOrNull())

            server.sendByeAndDisconnectActive()
            val byeCtrl = ProtocolPayloadCodec.decodeSessionControl(FrameCodec.readFrame(input)!!.payload)
            assertEquals(app.getString(R.string.tv_ctrl_returned_to_windows), byeCtrl.reason)
            runCatching { sock.close() }
            waitUntil { callbacks.sessionEvents.lastOrNull() == null }
        }
    }
}
