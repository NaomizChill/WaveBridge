package com.ilya.tvstream.shared.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolMessagesTest {

    @Test
    fun roundTripsAudioFramePacketWithUnsignedSeqAndFlags() {
        val opusBytes = byteArrayOf(0x48, 0x11, 0x22, 0x33)
        val packet = AudioFramePacket(
            seq = 0xFFFF_FFF0L,
            captureTimestampUs = 9_876_543_210L,
            durationMs = 10,
            flags = AudioFrameFlags.RAW_PCM_10MS or AudioFrameFlags.DISCONTINUITY or AudioFrameFlags.VIDEO_LOW_LATENCY,
            payload = opusBytes
        )
        val encoded = packet.toByteArray()
        val decoded = AudioFramePacket.fromByteArray(encoded)

        assertEquals(packet.seq, decoded.seq)
        assertEquals(packet.captureTimestampUs, decoded.captureTimestampUs)
        assertEquals(10, decoded.durationMs)
        assertEquals(packet.flags, decoded.flags)
        assertArrayEquals(opusBytes, decoded.payload)
    }

    @Test
    fun roundTripsSilenceDtxZeroPayloadAudioPacket() {
        val silence = AudioFramePacket(
            seq = 42L,
            captureTimestampUs = 123_456L,
            durationMs = 20,
            flags = AudioFrameFlags.SILENCE_DTX,
            payload = ByteArray(0)
        )
        val decoded = AudioFramePacket.fromByteArray(silence.toByteArray())
        assertEquals(AudioFrameFlags.SILENCE_DTX, decoded.flags)
        assertEquals(0, decoded.payload.size)

        assertThrows(ProtocolException::class.java) {
            AudioFramePacket.fromByteArray(ByteArray(8))
        }
    }

    @Test
    fun roundTripsAlbumArtPacket() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x10, 0x20, 0xFF.toByte(), 0xD9.toByte())
        val art = AlbumArtPacket(artworkHash = "abc123def456", jpegBytes = jpeg)
        val decoded = AlbumArtPacket.fromByteArray(art.toByteArray())
        assertEquals("abc123def456", decoded.artworkHash)
        assertArrayEquals(jpeg, decoded.jpegBytes)
    }

    @Test
    fun roundTripsCyrillicAndEmojiMetadataAndControlPayloads() {
        val nowPlaying = NowPlayingPayload(
            title = "Группа крови 🎸",
            artist = "Кино",
            album = "Звезда по имени Солнце",
            packageName = "com.spotify.music",
            appLabel = "Spotify",
            mediaKind = MediaKind.MUSIC,
            isPlaying = true,
            positionMs = 84_500L,
            durationMs = 285_000L,
            playbackSpeed = 1.0f,
            updatedAtRealtimeMs = 1_500_000L,
            artworkHash = "deadbeef",
            supportsSeek = true,
            supportsNext = true,
            supportsPrevious = true
        )
        val json = ProtocolPayloadCodec.encodeNowPlaying(nowPlaying)
        val decoded = ProtocolPayloadCodec.decodeNowPlaying(json)
        assertEquals(nowPlaying, decoded)

        val ack = HelloAckPayload(
            accepted = true,
            sessionId = "sess-1",
            receiverName = "Living Room TV",
            arbitrationState = ArbitrationState.ACTIVE,
            activeDeviceName = "Reference Phone",
            lanHost = "192.168.1.9",
            lanPort = 47820
        )
        assertEquals(ack, ProtocolPayloadCodec.decodeHelloAck(ProtocolPayloadCodec.encodeHelloAck(ack)))

        val cmd = RemoteCommandPayload(action = RemoteAction.SEEK_TO, seekPositionMs = 45_000L)
        assertEquals(cmd, ProtocolPayloadCodec.decodeRemoteCommand(ProtocolPayloadCodec.encodeRemoteCommand(cmd)))

        val unknownExtraJson = """{"title":"Test","unknownFutureField":123,"artist":"A","album":"","packageName":"p","appLabel":"App","mediaKind":"VIDEO","isPlaying":false,"positionMs":0,"durationMs":0,"playbackSpeed":1.0,"updatedAtRealtimeMs":1,"artworkHash":null,"supportsSeek":false,"supportsNext":false,"supportsPrevious":false}"""
        val tolerant = ProtocolPayloadCodec.decodeNowPlaying(unknownExtraJson)
        assertEquals(MediaKind.VIDEO, tolerant.mediaKind)
    }

    @Test
    fun roundTripsHelloProfileHeartbeatSessionControlAndArtworkRequest() {
        val hello = HelloPayload(
            deviceId = "dev-1",
            deviceName = "Reference Phone",
            codec = AudioCodecMode.PCM_10MS,
            bitrateKbps = 256,
            latencyProfile = LatencyProfile.VIDEO,
            isHandover = true
        )
        assertEquals(hello, ProtocolPayloadCodec.decodeHello(ProtocolPayloadCodec.encodeHello(hello)))

        val prof = ProfileUpdatePayload(
            revision = 42L,
            origin = ProfileOrigin.RECEIVER,
            latencyProfile = LatencyProfile.VIDEO,
            codec = AudioCodecMode.PCM_10MS,
            bitrateKbps = 256,
            eqPreset = EqPreset.NIGHT_EQ,
            nightModeDrcEnabled = true,
            loudnessEnabled = true
        )
        assertEquals(prof, ProtocolPayloadCodec.decodeProfileUpdate(ProtocolPayloadCodec.encodeProfileUpdate(prof)))

        val hb = HeartbeatPayload(
            clientTimeMs = 1000L,
            jitterBufferMs = 40,
            lateDrops = 2L,
            concealedFrames = 1L,
            underruns = 0L,
            transportName = "LAN TCP",
            activeCodec = "PCM 10ms"
        )
        assertEquals(hb, ProtocolPayloadCodec.decodeHeartbeat(ProtocolPayloadCodec.encodeHeartbeat(hb)))

        val ctrl = SessionControlPayload(SessionControlAction.TAKEOVER_GRANTED, "OK")
        assertEquals(ctrl, ProtocolPayloadCodec.decodeSessionControl(ProtocolPayloadCodec.encodeSessionControl(ctrl)))

        val req = ArtworkRequestPayload("hash-77")
        assertEquals(req, ProtocolPayloadCodec.decodeArtworkRequest(ProtocolPayloadCodec.encodeArtworkRequest(req)))

        assertNull(MsgType.fromCode(0x7F.toByte()))
        assertThrows(ProtocolException::class.java) {
            ProtocolPayloadCodec.decodeHello("{bad-json".encodeToByteArray())
        }
        assertThrows(ProtocolException::class.java) {
            AlbumArtPacket("", byteArrayOf(1)).toByteArray()
        }
        assertThrows(ProtocolException::class.java) {
            AlbumArtPacket.fromByteArray(byteArrayOf(1))
        }
        assertThrows(ProtocolException::class.java) {
            AlbumArtPacket.fromByteArray(byteArrayOf(0, 0, 1, 2))
        }

        val p1 = AudioFramePacket(1L, 2L, 20, 0, byteArrayOf(5, 6))
        val p2 = AudioFramePacket(1L, 2L, 20, 0, byteArrayOf(5, 6))
        assertEquals(p1, p2)
        assertEquals(p1.hashCode(), p2.hashCode())
        assertNotEquals(p1, p1.copy(payload = byteArrayOf(9)))

        val a1 = AlbumArtPacket("h", byteArrayOf(7, 8))
        val a2 = AlbumArtPacket("h", byteArrayOf(7, 8))
        assertEquals(a1, a2)
        assertEquals(a1.hashCode(), a2.hashCode())
    }

    @Test
    fun roundTripsVolumeControlPayloadOverFrameCodec() {
        val vol = VolumeControlPayload(
            revision = 77L,
            origin = ProfileOrigin.SENDER,
            mode = TvVolumeMode.STREAM_GAIN,
            volumePercent = 64,
            muted = false,
            systemVolumeFixed = true
        )
        val encoded = FrameCodec.encode(MsgType.VOLUME_CONTROL, ProtocolPayloadCodec.encodeVolumeControl(vol))
        val decodedFrame = FrameCodec.readFrame(encoded.inputStream())!!
        assertEquals(MsgType.VOLUME_CONTROL, decodedFrame.type)
        assertEquals(vol, ProtocolPayloadCodec.decodeVolumeControl(decodedFrame.payload))
    }

    @Test
    fun audioQualityPolicyResolvesLosslessPcmOverLanAndFallsBackToOpus256OnBluetooth() {
        assertEquals(AudioQualityPolicy.LOSSLESS_PCM_BITRATE_KBPS, 1536)
        assertEquals(
            AudioCodecMode.PCM_20MS,
            AudioQualityPolicy.resolveCodec(isLan = true, LatencyProfile.MUSIC, 1536)
        )
        assertEquals(
            AudioCodecMode.OPUS_20MS,
            AudioQualityPolicy.resolveCodec(isLan = false, LatencyProfile.MUSIC, 1536)
        )
        assertEquals(
            256,
            AudioQualityPolicy.effectiveBitrateKbps(AudioCodecMode.OPUS_20MS, 1536)
        )
        assertEquals(
            1536,
            AudioQualityPolicy.effectiveBitrateKbps(AudioCodecMode.PCM_20MS, 1536)
        )
        assertEquals(
            AudioCodecMode.PCM_10MS,
            AudioQualityPolicy.resolveCodec(isLan = true, LatencyProfile.VIDEO, 1536)
        )
        assertEquals(
            AudioCodecMode.OPUS_20MS,
            AudioQualityPolicy.resolveCodec(isLan = true, LatencyProfile.MUSIC, 256)
        )

        val packet = AudioFramePacket(
            seq = 12L,
            captureTimestampUs = 40_000L,
            durationMs = 20,
            flags = AudioFrameFlags.RAW_PCM_20MS,
            payload = ByteArray(3840) { 0x1A }
        )
        val decoded = AudioFramePacket.fromByteArray(packet.toByteArray())
        assertEquals(AudioFrameFlags.RAW_PCM_20MS, decoded.flags)
        assertEquals(20, decoded.durationMs)
    }

    @Test
    fun protocolAuthGenerates256BitSecretAndVerifiesChallengeHmacConstantTime() {
        val secret = ProtocolAuth.generateSecretHex()
        val nonce = ProtocolAuth.generateChallengeNonce()
        assertEquals(64, secret.length)
        assertEquals(32, nonce.length)
        assertTrue(ProtocolAuth.isValidSecretHex(secret))

        val mac = ProtocolAuth.computeHelloHmac(secret, nonce, "dev-pixel", isHandover = false)
        assertNotNull(mac)
        assertTrue(ProtocolAuth.verifyHelloHmac(secret, nonce, "dev-pixel", isHandover = false, providedHmac = mac))
        assertFalse(ProtocolAuth.verifyHelloHmac(secret, nonce, "dev-other", isHandover = false, providedHmac = mac))
        assertFalse(ProtocolAuth.verifyHelloHmac(secret, nonce, "dev-pixel", isHandover = true, providedHmac = mac))
        assertFalse(ProtocolAuth.verifyHelloHmac(secret, "0".repeat(32), "dev-pixel", isHandover = false, providedHmac = mac))
        assertFalse(ProtocolAuth.verifyHelloHmac(secret, nonce, "dev-pixel", isHandover = false, providedHmac = null))
        assertFalse(ProtocolAuth.verifyHelloHmac(secret, nonce, "dev-pixel", isHandover = false, providedHmac = "deadbeef"))

        val hello = HelloPayload(
            deviceId = "dev-pixel",
            deviceName = "Pixel",
            codec = AudioCodecMode.PCM_20MS,
            authChallenge = nonce,
            authHmac = mac
        )
        assertEquals(hello, ProtocolPayloadCodec.decodeHello(ProtocolPayloadCodec.encodeHello(hello)))

        val ack = HelloAckPayload(
            accepted = false,
            sessionId = "dev-pixe",
            receiverName = "Living Room TV",
            arbitrationState = ArbitrationState.STANDBY_BUSY,
            authChallengeNonce = nonce,
            authSecretHex = secret
        )
        assertEquals(ack, ProtocolPayloadCodec.decodeHelloAck(ProtocolPayloadCodec.encodeHelloAck(ack)))
    }
}
