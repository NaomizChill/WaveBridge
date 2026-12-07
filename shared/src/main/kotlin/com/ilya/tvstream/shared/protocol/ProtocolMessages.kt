package com.ilya.tvstream.shared.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

data class AudioFramePacket(
    val seq: Long,
    val captureTimestampUs: Long,
    val durationMs: Int,
    val flags: Int,
    val payload: ByteArray
) {
    fun toByteArray(): ByteArray {
        val buf = ByteBuffer.allocate(HEADER_SIZE + payload.size).order(ByteOrder.BIG_ENDIAN)
        buf.putInt((seq and 0xFFFF_FFFFL).toInt())
        buf.putLong(captureTimestampUs)
        buf.putShort(durationMs.toShort())
        buf.put(flags.toByte())
        buf.put(payload)
        return buf.array()
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioFramePacket) return false
        return seq == other.seq &&
            captureTimestampUs == other.captureTimestampUs &&
            durationMs == other.durationMs &&
            flags == other.flags &&
            payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int {
        var result = seq.hashCode()
        result = 31 * result + captureTimestampUs.hashCode()
        result = 31 * result + durationMs
        result = 31 * result + flags
        result = 31 * result + payload.contentHashCode()
        return result
    }

    companion object {
        const val HEADER_SIZE: Int = 15

        fun fromByteArray(bytes: ByteArray): AudioFramePacket {
            if (bytes.size < HEADER_SIZE) {
                throw ProtocolException("AudioFramePacket too short: ${bytes.size} bytes")
            }
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
            val seq = buf.int.toLong() and 0xFFFF_FFFFL
            val timestampUs = buf.long
            val durationMs = buf.short.toInt() and 0xFFFF
            val flags = buf.get().toInt() and 0xFF
            val payload = ByteArray(bytes.size - HEADER_SIZE)
            buf.get(payload)
            return AudioFramePacket(seq, timestampUs, durationMs, flags, payload)
        }
    }
}

data class AlbumArtPacket(
    val artworkHash: String,
    val jpegBytes: ByteArray
) {
    fun toByteArray(): ByteArray {
        val hashBytes = artworkHash.encodeToByteArray()
        if (hashBytes.isEmpty() || hashBytes.size > 255) {
            throw ProtocolException("Invalid artworkHash byte length: ${hashBytes.size}")
        }
        val out = ByteArray(1 + hashBytes.size + jpegBytes.size)
        out[0] = hashBytes.size.toByte()
        hashBytes.copyInto(out, destinationOffset = 1)
        jpegBytes.copyInto(out, destinationOffset = 1 + hashBytes.size)
        return out
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AlbumArtPacket) return false
        return artworkHash == other.artworkHash && jpegBytes.contentEquals(other.jpegBytes)
    }

    override fun hashCode(): Int = 31 * artworkHash.hashCode() + jpegBytes.contentHashCode()

    companion object {
        fun fromByteArray(bytes: ByteArray): AlbumArtPacket {
            if (bytes.size < 2) {
                throw ProtocolException("AlbumArtPacket too short: ${bytes.size}")
            }
            val hashLen = bytes[0].toInt() and 0xFF
            if (hashLen == 0 || 1 + hashLen > bytes.size) {
                throw ProtocolException("Corrupt AlbumArtPacket hashLen=$hashLen total=${bytes.size}")
            }
            val hash = bytes.decodeToString(1, 1 + hashLen)
            val jpeg = bytes.copyOfRange(1 + hashLen, bytes.size)
            return AlbumArtPacket(hash, jpeg)
        }
    }
}

@Serializable
data class HelloPayload(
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

@Serializable
data class HelloAckPayload(
    val accepted: Boolean,
    val sessionId: String,
    val receiverName: String,
    val arbitrationState: ArbitrationState,
    val activeDeviceName: String? = null,
    val lanHost: String? = null,
    val lanPort: Int = 47820,
    val authChallengeNonce: String? = null,
    val authSecretHex: String? = null
)

@Serializable
data class NowPlayingPayload(
    val title: String,
    val artist: String,
    val album: String = "",
    val packageName: String = "",
    val appLabel: String = "",
    val mediaKind: MediaKind = MediaKind.MUSIC,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
    val updatedAtRealtimeMs: Long = 0L,
    val artworkHash: String? = null,
    val supportsSeek: Boolean = false,
    val supportsNext: Boolean = false,
    val supportsPrevious: Boolean = false
)

@Serializable
data class RemoteCommandPayload(
    val action: RemoteAction,
    val seekPositionMs: Long? = null
)

@Serializable
data class ProfileUpdatePayload(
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
data class HeartbeatPayload(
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

@Serializable
data class SessionControlPayload(
    val action: SessionControlAction,
    val reason: String = "",
    val authSecretHex: String? = null
)

@Serializable
data class ArtworkRequestPayload(
    val artworkHash: String
)

@Serializable
data class LyricsLine(
    val startTimeMs: Long,
    val text: String
)

@Serializable
data class LyricsPayload(
    val trackKey: String = "",
    val status: LyricsStatus = LyricsStatus.EMPTY,
    val source: String? = null,
    val plainText: String? = null,
    val lines: List<LyricsLine> = emptyList(),
    val offsetMs: Long = 0L
)

@Serializable
data class VolumeControlPayload(
    val revision: Long,
    val origin: ProfileOrigin,
    val mode: TvVolumeMode = TvVolumeMode.STREAM_GAIN,
    val volumePercent: Int = 100,
    val muted: Boolean = false,
    val systemVolumeFixed: Boolean = false
)

object ProtocolPayloadCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encodeHello(v: HelloPayload): ByteArray = json.encodeToString(v).encodeToByteArray()
    fun decodeHello(bytes: ByteArray): HelloPayload = decodeJson(bytes)

    fun encodeHelloAck(v: HelloAckPayload): ByteArray = json.encodeToString(v).encodeToByteArray()
    fun decodeHelloAck(bytes: ByteArray): HelloAckPayload = decodeJson(bytes)

    fun encodeNowPlaying(v: NowPlayingPayload): ByteArray = json.encodeToString(v).encodeToByteArray()
    fun decodeNowPlaying(bytes: ByteArray): NowPlayingPayload = decodeJson(bytes)
    fun decodeNowPlaying(raw: String): NowPlayingPayload = decodeJson(raw)

    fun encodeRemoteCommand(v: RemoteCommandPayload): ByteArray = json.encodeToString(v).encodeToByteArray()
    fun decodeRemoteCommand(bytes: ByteArray): RemoteCommandPayload = decodeJson(bytes)

    fun encodeProfileUpdate(v: ProfileUpdatePayload): ByteArray = json.encodeToString(v).encodeToByteArray()
    fun decodeProfileUpdate(bytes: ByteArray): ProfileUpdatePayload = decodeJson(bytes)

    fun encodeHeartbeat(v: HeartbeatPayload): ByteArray = json.encodeToString(v).encodeToByteArray()
    fun decodeHeartbeat(bytes: ByteArray): HeartbeatPayload = decodeJson(bytes)

    fun encodeSessionControl(v: SessionControlPayload): ByteArray = json.encodeToString(v).encodeToByteArray()
    fun decodeSessionControl(bytes: ByteArray): SessionControlPayload = decodeJson(bytes)

    fun encodeArtworkRequest(v: ArtworkRequestPayload): ByteArray = json.encodeToString(v).encodeToByteArray()
    fun decodeArtworkRequest(bytes: ByteArray): ArtworkRequestPayload = decodeJson(bytes)

    fun encodeLyricsUpdate(v: LyricsPayload): ByteArray = json.encodeToString(v).encodeToByteArray()
    fun decodeLyricsUpdate(bytes: ByteArray): LyricsPayload = decodeJson(bytes)
    fun decodeLyricsUpdate(raw: String): LyricsPayload = decodeJson(raw)

    fun encodeVolumeControl(v: VolumeControlPayload): ByteArray = json.encodeToString(v).encodeToByteArray()
    fun decodeVolumeControl(bytes: ByteArray): VolumeControlPayload = decodeJson(bytes)

    private inline fun <reified T> decodeJson(bytes: ByteArray): T = decodeJson(bytes.decodeToString())

    private inline fun <reified T> decodeJson(raw: String): T = try {
        json.decodeFromString(raw)
    } catch (e: Exception) {
        throw ProtocolException("Failed to decode ${T::class.simpleName}: ${e.message}", e)
    }
}

object ProtocolAuth {
    const val SECRET_BYTES: Int = 32
    const val NONCE_BYTES: Int = 16
    private const val HMAC_ALGORITHM = "HmacSHA256"
    private val secureRandom = SecureRandom()
    private val hexDigits = charArrayOf('0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'a', 'b', 'c', 'd', 'e', 'f')

    fun generateSecretHex(): String = randomHex(SECRET_BYTES)

    fun generateChallengeNonce(): String = randomHex(NONCE_BYTES)

    fun isValidSecretHex(secretHex: String?): Boolean =
        secretHex != null && secretHex.length == SECRET_BYTES * 2 && decodeHex(secretHex) != null

    fun computeHelloHmac(
        secretHex: String,
        nonce: String,
        deviceId: String,
        isHandover: Boolean
    ): String? {
        val keyBytes = decodeHex(secretHex) ?: return null
        if (keyBytes.size != SECRET_BYTES || nonce.isBlank() || deviceId.isBlank()) return null
        val mac = Mac.getInstance(HMAC_ALGORITHM).apply {
            init(SecretKeySpec(keyBytes, HMAC_ALGORITHM))
        }
        val transcript = "$nonce\n$deviceId\n${if (isHandover) 1 else 0}".encodeToByteArray()
        return toHex(mac.doFinal(transcript))
    }

    fun verifyHelloHmac(
        secretHex: String,
        nonce: String,
        deviceId: String,
        isHandover: Boolean,
        providedHmac: String?
    ): Boolean {
        val expectedHex = computeHelloHmac(secretHex, nonce, deviceId, isHandover) ?: return false
        val expectedBytes = decodeHex(expectedHex) ?: return false
        val providedBytes = providedHmac?.trim()?.let(::decodeHex) ?: return false
        return expectedBytes.size == providedBytes.size && MessageDigest.isEqual(expectedBytes, providedBytes)
    }

    private fun randomHex(numBytes: Int): String {
        val buf = ByteArray(numBytes)
        secureRandom.nextBytes(buf)
        return toHex(buf)
    }

    private fun toHex(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = hexDigits[v ushr 4]
            out[i * 2 + 1] = hexDigits[v and 0x0F]
        }
        return String(out)
    }

    private fun decodeHex(hex: String): ByteArray? {
        if (hex.isEmpty() || (hex.length and 1) != 0) return null
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(hex[i * 2], 16)
            val lo = Character.digit(hex[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }
}
