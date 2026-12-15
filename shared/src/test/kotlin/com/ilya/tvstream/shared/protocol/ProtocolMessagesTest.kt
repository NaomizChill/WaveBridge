package com.ilya.tvstream.shared.protocol

import kotlinx.serialization.Serializable
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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

    @Serializable
    private data class LegacyV100ProfileUpdatePayload(
        val revision: Long,
        val origin: ProfileOrigin,
        val latencyProfile: LatencyProfile,
        val codec: AudioCodecMode,
        val bitrateKbps: Int,
        val eqPreset: EqPreset,
        val nightModeDrcEnabled: Boolean,
        val loudnessEnabled: Boolean
    )

    @Serializable
    private data class LegacyV100HeartbeatPayload(
        val clientTimeMs: Long,
        val jitterBufferMs: Int = 0,
        val lateDrops: Long = 0L,
        val concealedFrames: Long = 0L,
        val underruns: Long = 0L,
        val transportName: String = "",
        val activeCodec: String = "",
        val measuredRttMs: Long = -1L,
        val audioTrackLatencyMs: Int = 0
    )

    @Test
    fun maintainsStrictV100WireCompatibilityForProfileAndHeartbeatPayloads() {
        val v100ProfileJson = """
            {"revision":42,"origin":"SENDER","latencyProfile":"VIDEO","codec":"PCM_10MS","bitrateKbps":1536,"eqPreset":"WARM_BASS","nightModeDrcEnabled":true,"loudnessEnabled":false}
        """.trimIndent()
        val decodedProfile = ProtocolPayloadCodec.decodeProfileUpdate(v100ProfileJson.encodeToByteArray())
        assertEquals(EqPreset.WARM_BASS, decodedProfile.eqPreset)
        assertFalse(decodedProfile.customEqEnabled)
        assertTrue(decodedProfile.customEqBandsDb.isEmpty())
        assertEquals(0, decodedProfile.videoSyncOffsetMs)

        val v100HeartbeatJson = """
            {"clientTimeMs":123456,"jitterBufferMs":40,"lateDrops":1,"concealedFrames":0,"underruns":0,"transportName":"LAN","activeCodec":"PCM 10ms","measuredRttMs":4,"audioTrackLatencyMs":45}
        """.trimIndent()
        val decodedHb = ProtocolPayloadCodec.decodeHeartbeat(v100HeartbeatJson.encodeToByteArray())
        assertEquals(123_456L, decodedHb.clientTimeMs)
        assertFalse(decodedHb.tvAmbientClockActive)
        assertEquals(0, decodedHb.tvSleepTimerMinutes)
        assertEquals(0, decodedHb.tvSleepRemainingSec)
        assertEquals(0L, decodedHb.tvSleepCommandSeq)
        assertNull(decodedHb.tvSleepCommandMinutes)
        assertEquals(0L, decodedHb.tvAmbientCommandSeq)
        assertNull(decodedHb.tvAmbientCommandActive)

        // Serialize v1.1.0 payloads and verify BOTH round-trip AND legacy v1.0.0 ignoreUnknownKeys decode!
        val v110Profile = ProfileUpdatePayload(
            revision = 99L,
            origin = ProfileOrigin.SENDER,
            latencyProfile = LatencyProfile.VIDEO,
            codec = AudioCodecMode.PCM_10MS,
            bitrateKbps = AudioQualityPolicy.LOSSLESS_PCM_BITRATE_KBPS,
            eqPreset = EqPreset.ORIGINAL,
            nightModeDrcEnabled = false,
            loudnessEnabled = true,
            customEqEnabled = true,
            customEqBandsDb = listOf(6.0f, 1.5f, -2.0f, 3.5f, 8.0f),
            videoSyncOffsetMs = 120
        )
        val encodedProfileBytes = FrameCodec.encode(
            MsgType.PROFILE_UPDATE,
            ProtocolPayloadCodec.encodeProfileUpdate(v110Profile)
        )
        val decodedProfileFrame = FrameCodec.readFrame(encodedProfileBytes.inputStream())!!
        assertEquals(v110Profile, ProtocolPayloadCodec.decodeProfileUpdate(decodedProfileFrame.payload))

        val legacyJson = kotlinx.serialization.json.Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
        val v100SeenProfile = legacyJson.decodeFromString<LegacyV100ProfileUpdatePayload>(
            decodedProfileFrame.payload.decodeToString()
        )
        assertEquals(EqPreset.ORIGINAL, v100SeenProfile.eqPreset)
        assertEquals(99L, v100SeenProfile.revision)

        val v110Heartbeat = HeartbeatPayload(
            clientTimeMs = 999L,
            jitterBufferMs = 160,
            tvAmbientClockActive = true,
            tvSleepTimerMinutes = 30,
            tvSleepRemainingSec = 1795,
            tvSleepCommandSeq = 3L,
            tvSleepCommandMinutes = 30,
            tvAmbientCommandSeq = 2L,
            tvAmbientCommandActive = true
        )
        val encodedHbBytes = FrameCodec.encode(
            MsgType.HEARTBEAT_PONG,
            ProtocolPayloadCodec.encodeHeartbeat(v110Heartbeat)
        )
        val decodedHbFrame = FrameCodec.readFrame(encodedHbBytes.inputStream())!!
        assertEquals(v110Heartbeat, ProtocolPayloadCodec.decodeHeartbeat(decodedHbFrame.payload))

        val v100SeenHb = legacyJson.decodeFromString<LegacyV100HeartbeatPayload>(
            decodedHbFrame.payload.decodeToString()
        )
        assertEquals(999L, v100SeenHb.clientTimeMs)
        assertEquals(160, v100SeenHb.jitterBufferMs)
    }

    @Test
    fun profileUpdatePreservesV100CompatibilityWithMonoBalanceAndAutoLevelerDefaults() {
        val legacyJson = kotlinx.serialization.json.Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
        val v100 = LegacyV100ProfileUpdatePayload(
            revision = 42L,
            origin = ProfileOrigin.SENDER,
            latencyProfile = LatencyProfile.MUSIC,
            codec = AudioCodecMode.PCM_20MS,
            bitrateKbps = 1536,
            eqPreset = EqPreset.WARM_BASS,
            nightModeDrcEnabled = true,
            loudnessEnabled = false
        )
        val v100Bytes = legacyJson.encodeToString(LegacyV100ProfileUpdatePayload.serializer(), v100).encodeToByteArray()
        val decodedDefaults = ProtocolPayloadCodec.decodeProfileUpdate(v100Bytes)
        assertFalse(decodedDefaults.monoEnabled)
        assertEquals(0f, decodedDefaults.balance, 0.0001f)
        assertFalse(decodedDefaults.autoLevelerEnabled)

        val v110WithNewDsp = ProfileUpdatePayload(
            revision = 77L,
            origin = ProfileOrigin.RECEIVER,
            latencyProfile = LatencyProfile.VIDEO,
            codec = AudioCodecMode.PCM_10MS,
            bitrateKbps = 1536,
            eqPreset = EqPreset.CLEAR_SPEECH,
            nightModeDrcEnabled = false,
            loudnessEnabled = true,
            customEqEnabled = false,
            monoEnabled = true,
            balance = -0.5f,
            autoLevelerEnabled = true
        )
        val encoded = ProtocolPayloadCodec.encodeProfileUpdate(v110WithNewDsp)
        val decoded = ProtocolPayloadCodec.decodeProfileUpdate(encoded)
        assertEquals(v110WithNewDsp, decoded)

        val seenByV100 = legacyJson.decodeFromString(
            LegacyV100ProfileUpdatePayload.serializer(),
            encoded.decodeToString()
        )
        assertEquals(77L, seenByV100.revision)
        assertEquals(EqPreset.CLEAR_SPEECH, seenByV100.eqPreset)
        assertTrue(seenByV100.loudnessEnabled)
    }

    @Test
    fun fromByteArrayDecodesSliceOffsetAndReusesEmptyDtxPayloadSingleton() {
        val rawPcm = AudioFramePacket(
            seq = 0x1234_5678L,
            captureTimestampUs = 9_999_888_777L,
            durationMs = 10,
            flags = AudioFrameFlags.RAW_PCM_10MS,
            payload = byteArrayOf(0x10, 0x20, 0x30, 0x40)
        )
        val encoded = rawPcm.toByteArray()
        val padded = ByteArray(100) { 0x7E }
        encoded.copyInto(padded, destinationOffset = 23)
        val sliced = AudioFramePacket.fromByteArray(padded, offset = 23, length = encoded.size)
        assertEquals(rawPcm, sliced)

        val dtxA = AudioFramePacket.fromByteArray(
            AudioFramePacket(1L, 2L, 20, AudioFrameFlags.SILENCE_DTX, ByteArray(0)).toByteArray()
        )
        val dtxB = AudioFramePacket.fromByteArray(
            AudioFramePacket(2L, 3L, 20, AudioFrameFlags.SILENCE_DTX, ByteArray(0)).toByteArray()
        )
        assertSame("Empty DTX payloads must share singleton array", dtxA.payload, dtxB.payload)
    }

    @Test
    fun roundTripsVolumeControlApplyLevelFlagAndMaintainsLegacyDefault() {
        val modeOnly = VolumeControlPayload(
            revision = 42L,
            origin = ProfileOrigin.SENDER,
            mode = TvVolumeMode.SYSTEM,
            volumePercent = 100,
            muted = false,
            systemVolumeFixed = false,
            applyVolumeLevel = false
        )
        val decodedModeOnly = ProtocolPayloadCodec.decodeVolumeControl(ProtocolPayloadCodec.encodeVolumeControl(modeOnly))
        assertEquals(modeOnly, decodedModeOnly)
        assertFalse(decodedModeOnly.applyVolumeLevel)

        val legacyBytes = """{"revision":43,"origin":"SENDER","mode":"STREAM_GAIN","volumePercent":75,"muted":false,"systemVolumeFixed":false}""".encodeToByteArray()
        val decodedLegacy = ProtocolPayloadCodec.decodeVolumeControl(legacyBytes)
        assertEquals(75, decodedLegacy.volumePercent)
        assertTrue(decodedLegacy.applyVolumeLevel)
    }

    @Serializable
    private data class LegacyHelloPayloadWithoutPlatform(
        val deviceId: String,
        val deviceName: String,
        val codec: AudioCodecMode,
        val sampleRateHz: Int = 48_000,
        val channels: Int = 2,
        val bitrateKbps: Int = 192,
        val latencyProfile: LatencyProfile = LatencyProfile.MUSIC,
        val isHandover: Boolean = false,
        val authChallenge: String? = null,
        val authHmac: String? = null
    )

    @Test
    fun helloPayloadBackwardCompatibilityAndSourcePlatformSerialization() {
        val defaultHello = HelloPayload(
            deviceId = "dev-default",
            deviceName = "Pixel",
            codec = AudioCodecMode.OPUS_20MS
        )
        assertEquals(SourcePlatform.ANDROID, defaultHello.sourcePlatform)

        val legacyJson = kotlinx.serialization.json.Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
        val legacyWireBytes = legacyJson.encodeToString(
            LegacyHelloPayloadWithoutPlatform.serializer(),
            LegacyHelloPayloadWithoutPlatform(
                deviceId = "legacy-1",
                deviceName = "Legacy Phone",
                codec = AudioCodecMode.OPUS_20MS,
                bitrateKbps = 256,
                latencyProfile = LatencyProfile.VIDEO
            )
        ).encodeToByteArray()
        val decodedFromLegacy = ProtocolPayloadCodec.decodeHello(legacyWireBytes)
        assertEquals(SourcePlatform.ANDROID, decodedFromLegacy.sourcePlatform)
        assertEquals("Legacy Phone", decodedFromLegacy.deviceName)

        for (platform in listOf(
            SourcePlatform.ANDROID,
            SourcePlatform.WINDOWS,
            SourcePlatform.STEAMOS,
            SourcePlatform.LINUX,
            SourcePlatform.MACOS,
            "CHROMEOS"
        )) {
            val payload = HelloPayload(
                deviceId = "dev-$platform",
                deviceName = "Node $platform",
                codec = AudioCodecMode.PCM_20MS,
                bitrateKbps = 1536,
                sourcePlatform = platform
            )
            val decoded = ProtocolPayloadCodec.decodeHello(ProtocolPayloadCodec.encodeHello(payload))
            assertEquals(payload, decoded)
            assertEquals(platform, decoded.sourcePlatform)
        }

        val windowsWire = ProtocolPayloadCodec.encodeHello(
            HelloPayload(
                deviceId = "win-1",
                deviceName = "Desktop",
                codec = AudioCodecMode.OPUS_20MS,
                sourcePlatform = SourcePlatform.WINDOWS
            )
        ).decodeToString()
        val seenByLegacyTv = legacyJson.decodeFromString(
            LegacyHelloPayloadWithoutPlatform.serializer(),
            windowsWire
        )
        assertEquals("win-1", seenByLegacyTv.deviceId)
        assertEquals("Desktop", seenByLegacyTv.deviceName)
    }

    @Test
    fun sourcePlatformResolvesKnownKindsAndFallbackDeviceNames() {
        assertEquals(SourcePlatformKind.ANDROID, SourcePlatform.resolveKind("ANDROID"))
        assertEquals(SourcePlatformKind.ANDROID, SourcePlatform.resolveKind("android"))
        assertEquals(SourcePlatformKind.WINDOWS, SourcePlatform.resolveKind(" windows "))
        assertEquals(SourcePlatformKind.STEAMOS, SourcePlatform.resolveKind("SteamOS"))
        assertEquals(SourcePlatformKind.LINUX, SourcePlatform.resolveKind("LINUX"))
        assertEquals(SourcePlatformKind.MACOS, SourcePlatform.resolveKind("macOS"))
        assertEquals(SourcePlatformKind.UNKNOWN, SourcePlatform.resolveKind("CHROMEOS"))
        assertEquals(SourcePlatformKind.UNKNOWN, SourcePlatform.resolveKind(""))
        assertEquals(SourcePlatformKind.UNKNOWN, SourcePlatform.resolveKind(null))

        assertEquals(SourcePlatform.WINDOWS, SourcePlatform.normalizeWireValue("windows"))
        assertEquals(SourcePlatform.UNKNOWN, SourcePlatform.normalizeWireValue("CHROMEOS"))

        assertEquals("WaveBridge Phone", SourcePlatform.fallbackDeviceName(SourcePlatform.ANDROID))
        assertEquals("WaveBridge Desktop", SourcePlatform.fallbackDeviceName(SourcePlatform.WINDOWS))
        assertEquals("WaveBridge Steam Deck", SourcePlatform.fallbackDeviceName(SourcePlatform.STEAMOS))
        assertEquals("WaveBridge Desktop", SourcePlatform.fallbackDeviceName(SourcePlatform.LINUX))
        assertEquals("WaveBridge Desktop", SourcePlatform.fallbackDeviceName(SourcePlatform.MACOS))
        assertEquals("WaveBridge Device", SourcePlatform.fallbackDeviceName("CHROMEOS"))
        assertEquals("WaveBridge Device", SourcePlatform.fallbackDeviceName(null))
    }

    @Test
    fun decodeHelloCoercesExplicitNullSourcePlatformToAndroid() {
        val wireWithNullPlatform =
            """{"deviceId":"win-null","deviceName":"PC","codec":"OPUS_20MS","bitrateKbps":256,"latencyProfile":"MUSIC","authToken":"tok","sessionNonce":"nonce","isHandover":false,"sourcePlatform":null}"""
                .encodeToByteArray()

        val decoded = ProtocolPayloadCodec.decodeHello(wireWithNullPlatform)
        assertEquals("win-null", decoded.deviceId)
        assertEquals("PC", decoded.deviceName)
        assertEquals(SourcePlatform.ANDROID, decoded.sourcePlatform)
    }
}
