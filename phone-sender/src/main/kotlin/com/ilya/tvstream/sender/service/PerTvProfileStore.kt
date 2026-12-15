package com.ilya.tvstream.sender.service

import android.content.SharedPreferences
import com.ilya.tvstream.shared.protocol.CustomEqSpec
import com.ilya.tvstream.shared.protocol.EqPreset
import com.ilya.tvstream.shared.protocol.LatencyProfile
import com.ilya.tvstream.shared.protocol.StereoBalancePolicy
import com.ilya.tvstream.shared.protocol.TvVolumeMode
import com.ilya.tvstream.shared.protocol.VideoSyncPolicy
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class PerTvProfileConfig(
    val latencyProfile: LatencyProfile = LatencyProfile.MUSIC,
    val eqPreset: EqPreset = EqPreset.ORIGINAL,
    val customEqEnabled: Boolean = false,
    val customEqBandsDb: List<Float> = CustomEqSpec.ZERO_BANDS_DB,
    val nightModeDrcEnabled: Boolean = false,
    val loudnessEnabled: Boolean = false,
    val videoSyncOffsetMs: Int = 0,
    val tvVolumeMode: TvVolumeMode = TvVolumeMode.STREAM_GAIN,
    val monoEnabled: Boolean = false,
    val balance: Float = 0f,
    val autoLevelerEnabled: Boolean = false
) {
    fun normalized(): PerTvProfileConfig = copy(
        customEqBandsDb = CustomEqSpec.normalizeBands(customEqBandsDb),
        videoSyncOffsetMs = VideoSyncPolicy.clampOffsetMs(videoSyncOffsetMs),
        balance = StereoBalancePolicy.clamp(balance)
    )
}

/**
 * Persists per-TV audio/EQ/sync/volume settings as stable JSON inside [SharedPreferences].
 */
class PerTvProfileStore(
    private val prefs: SharedPreferences
) {
    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    fun getProfile(tvKey: String?): PerTvProfileConfig? {
        if (tvKey.isNullOrBlank()) return null
        val all = readMapLocked()
        return all[tvKey]?.normalized()
    }

    fun saveProfile(tvKey: String?, config: PerTvProfileConfig) {
        if (tvKey.isNullOrBlank()) return
        val clean = config.normalized()
        synchronized(this) {
            val map = readMapLocked().toMutableMap()
            map[tvKey] = clean
            val bounded = if (map.size > MAX_SAVED_PROFILES) {
                map.entries.drop(map.size - MAX_SAVED_PROFILES).associate { it.key to it.value }
            } else {
                map
            }
            prefs.edit().putString(KEY_TV_PROFILE_MAP, json.encodeToString(bounded)).apply()
        }
    }

    private fun readMapLocked(): Map<String, PerTvProfileConfig> = synchronized(this) {
        val raw = prefs.getString(KEY_TV_PROFILE_MAP, null)?.takeIf { it.isNotBlank() } ?: return emptyMap()
        return runCatching {
            json.decodeFromString<Map<String, PerTvProfileConfig>>(raw)
        }.getOrDefault(emptyMap())
    }

    companion object {
        private const val KEY_TV_PROFILE_MAP = "tv_profile_map_json"
        private const val MAX_SAVED_PROFILES = 32

        fun stableKey(
            btAddress: String?,
            lanHost: String?,
            lanPort: Int,
            receiverName: String?
        ): String? {
            btAddress?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }?.let { return "bt:$it" }
            val cleanHost = lanHost?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            if (cleanHost != null) {
                val safePort = if (lanPort in 1..65535) lanPort else 47820
                return "lan:$cleanHost:$safePort"
            }
            receiverName?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let { return "name:$it" }
            return null
        }
    }
}
