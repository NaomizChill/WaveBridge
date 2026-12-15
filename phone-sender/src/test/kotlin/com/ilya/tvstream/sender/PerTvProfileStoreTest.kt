package com.ilya.tvstream.sender

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.ilya.tvstream.sender.service.PerTvProfileConfig
import com.ilya.tvstream.sender.service.PerTvProfileStore
import com.ilya.tvstream.shared.protocol.EqPreset
import com.ilya.tvstream.shared.protocol.LatencyProfile
import com.ilya.tvstream.shared.protocol.TvVolumeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PerTvProfileStoreTest {

    @Test
    fun persistsDistinctProfilesPerTvHandlesCorruptJsonAndNormalizesCustomBands() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val prefs = ctx.getSharedPreferences("test_per_tv_${System.nanoTime()}", Context.MODE_PRIVATE)
        val store = PerTvProfileStore(prefs)

        val keyTvA = PerTvProfileStore.stableKey(
            btAddress = "aa:bb:cc:dd:ee:01",
            lanHost = "192.168.1.50",
            lanPort = 47820,
            receiverName = "Living Room TV"
        )!!
        val keyTvB = PerTvProfileStore.stableKey(
            btAddress = null,
            lanHost = "192.168.1.99",
            lanPort = 47820,
            receiverName = "Bedroom TV"
        )!!

        val profileA = PerTvProfileConfig(
            latencyProfile = LatencyProfile.VIDEO,
            eqPreset = EqPreset.WARM_BASS,
            customEqEnabled = true,
            customEqBandsDb = listOf(8.0f, 3.5f, -2.0f, 0f, 6.0f),
            nightModeDrcEnabled = true,
            loudnessEnabled = true,
            videoSyncOffsetMs = 110,
            tvVolumeMode = TvVolumeMode.SYSTEM,
            monoEnabled = true,
            balance = -0.5f,
            autoLevelerEnabled = true
        )
        store.saveProfile(keyTvA, profileA)

        val profileB = PerTvProfileConfig(
            latencyProfile = LatencyProfile.MUSIC,
            eqPreset = EqPreset.CLEAR_SPEECH,
            customEqEnabled = false,
            customEqBandsDb = listOf(0f, 0f, 0f, 0f, 0f),
            nightModeDrcEnabled = false,
            loudnessEnabled = false,
            videoSyncOffsetMs = -20,
            tvVolumeMode = TvVolumeMode.STREAM_GAIN
        )
        store.saveProfile(keyTvB, profileB)

        val reloadedA = store.getProfile(keyTvA)
        val reloadedB = store.getProfile(keyTvB)
        assertNotNull(reloadedA)
        assertEquals(profileA, reloadedA)
        assertEquals(profileB, reloadedB)
        assertNull(store.getProfile("lan:192.168.1.250:47820"))

        // Out-of-bounds custom bands & video offset are clamped safely on save/load
        store.saveProfile(
            "name:bedroom",
            PerTvProfileConfig(
                customEqEnabled = true,
                customEqBandsDb = listOf(42f, -30f, Float.NaN),
                videoSyncOffsetMs = 500
            )
        )
        val normalized = store.getProfile("name:bedroom")!!
        assertEquals(listOf(12f, -12f, 0f, 0f, 0f), normalized.customEqBandsDb)
        assertEquals(160, normalized.videoSyncOffsetMs)

        // Corrupt JSON does not crash
        prefs.edit().putString("tv_profile_map_json", "{not valid json!!!").apply()
        assertNull(store.getProfile(keyTvA))
    }
}
