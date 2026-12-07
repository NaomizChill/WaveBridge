package com.ilya.tvstream.sender

import android.graphics.Bitmap
import com.ilya.tvstream.sender.service.CaptureModePreference
import com.ilya.tvstream.sender.service.PhoneDiagnosticsUi
import com.ilya.tvstream.sender.service.PhoneSenderUiState
import com.ilya.tvstream.sender.service.TransportPreference
import com.ilya.tvstream.sender.ui.SenderUiFormatter
import com.ilya.tvstream.shared.lyrics.LrcParser
import com.ilya.tvstream.shared.protocol.NowPlayingPayload
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SenderUiMapperTest {

    @Test
    fun computesCoreReadinessAndActionablePermissionChecklists() {
        val missingCore = PhoneSenderUiState(
            captureModePreference = CaptureModePreference.MEDIA_PROJECTION,
            transportPreference = TransportPreference.AUTO_LAN_FIRST,
            hasRecordAudio = false,
            hasBluetoothConnect = false
        )
        val summaryMissing = SenderUiFormatter.evaluateReadiness(missingCore)
        assertFalse(summaryMissing.isReadyToStream)
        assertTrue(summaryMissing.missingCoreSteps.any { it.contains("RECORD_AUDIO") || it.contains("микрофон", ignoreCase = true) })
        assertTrue(summaryMissing.missingCoreSteps.any { it.contains("Bluetooth", ignoreCase = true) })

        val readyCore = PhoneSenderUiState(
            captureModePreference = CaptureModePreference.MEDIA_PROJECTION,
            transportPreference = TransportPreference.AUTO_LAN_FIRST,
            hasRecordAudio = true,
            hasBluetoothConnect = true,
            hasNotificationListenerAccess = false,
            hasBatteryExemption = false
        )
        val summaryReady = SenderUiFormatter.evaluateReadiness(readyCore)
        assertTrue(summaryReady.isReadyToStream)
        assertEquals(0, summaryReady.missingCoreSteps.size)
        assertTrue(summaryReady.recommendedSteps.size >= 2)
        assertEquals("02:14", SenderUiFormatter.formatTimestampMs(134_000L))
        assertEquals("1:01:40", SenderUiFormatter.formatTimestampMs(3_700_000L))
        assertEquals("00:00", SenderUiFormatter.formatTimestampMs(-50L))
        assertTrue(SenderUiFormatter.restrictedSettingsGuideText().contains("Android 13"))

        val shizukuMissing = SenderUiFormatter.evaluateReadiness(
            PhoneSenderUiState(
                captureModePreference = CaptureModePreference.SHIZUKU_SILENT,
                transportPreference = TransportPreference.LAN_ONLY,
                shizukuRunning = false,
                shizukuPermissionGranted = false,
                hasBluetoothConnect = false
            )
        )
        assertFalse(shizukuMissing.isReadyToStream)
        assertEquals(1, shizukuMissing.missingCoreSteps.size)

        val shizukuReady = SenderUiFormatter.evaluateReadiness(
            PhoneSenderUiState(
                captureModePreference = CaptureModePreference.SHIZUKU_SILENT,
                transportPreference = TransportPreference.LAN_ONLY,
                shizukuRunning = true,
                shizukuPermissionGranted = true,
                hasPostNotifications = true,
                hasBatteryExemption = true,
                hasNotificationListenerAccess = true
            )
        )
        assertTrue(shizukuReady.isReadyToStream)
        assertEquals(0, shizukuReady.recommendedSteps.size)
    }

    @Test
    fun readinessKeyIgnoresHeartbeatRttAndPlaybackUpdates() {
        val base = PhoneSenderUiState(
            captureModePreference = CaptureModePreference.MEDIA_PROJECTION,
            transportPreference = TransportPreference.AUTO_LAN_FIRST,
            hasRecordAudio = true,
            hasBluetoothConnect = true,
            hasPostNotifications = true,
            hasNotificationListenerAccess = true,
            hasBatteryExemption = true
        )
        val updatedTelemetryAndPlayback = base.copy(
            isStreaming = true,
            statusBanner = "Подключено к Living Room TV",
            nowPlaying = NowPlayingPayload(
                title = "Track A",
                artist = "Artist A",
                positionMs = 42_000L,
                durationMs = 200_000L,
                isPlaying = true
            ),
            artworkBytes = byteArrayOf(1, 2, 3),
            diagnostics = PhoneDiagnosticsUi(rttMs = 37L, receiverBufferMs = 60, lateDrops = 4L)
        )

        assertEquals(
            SenderUiFormatter.readinessKey(base),
            SenderUiFormatter.readinessKey(updatedTelemetryAndPlayback)
        )
        assertNotEquals(
            SenderUiFormatter.readinessKey(base),
            SenderUiFormatter.readinessKey(base.copy(hasRecordAudio = false))
        )
        assertNotEquals(
            SenderUiFormatter.readinessKey(base),
            SenderUiFormatter.readinessKey(base.copy(captureModePreference = CaptureModePreference.SHIZUKU_SILENT))
        )
    }

    @Test
    fun computesInterpolatedPositionAndTrackIdentityKey() {
        assertEquals(
            47_000L,
            SenderUiFormatter.computeInterpolatedPositionMs(
                positionMs = 45_000L,
                durationMs = 180_000L,
                playbackSpeed = 1.0f,
                isPlaying = true,
                updatedAtRealtimeMs = 10_000L,
                nowRealtimeMs = 12_000L
            )
        )
        assertEquals(
            48_000L,
            SenderUiFormatter.computeInterpolatedPositionMs(
                positionMs = 45_000L,
                durationMs = 180_000L,
                playbackSpeed = 1.5f,
                isPlaying = true,
                updatedAtRealtimeMs = 10_000L,
                nowRealtimeMs = 12_000L
            )
        )
        assertEquals(
            180_000L,
            SenderUiFormatter.computeInterpolatedPositionMs(
                positionMs = 179_000L,
                durationMs = 180_000L,
                playbackSpeed = 1.0f,
                isPlaying = true,
                updatedAtRealtimeMs = 10_000L,
                nowRealtimeMs = 20_000L
            )
        )
        assertEquals(
            45_000L,
            SenderUiFormatter.computeInterpolatedPositionMs(
                positionMs = 45_000L,
                durationMs = 180_000L,
                playbackSpeed = 1.0f,
                isPlaying = false,
                updatedAtRealtimeMs = 10_000L,
                nowRealtimeMs = 15_000L
            )
        )
        assertEquals(
            45_000L,
            SenderUiFormatter.computeInterpolatedPositionMs(
                positionMs = 45_000L,
                durationMs = 180_000L,
                playbackSpeed = 1.0f,
                isPlaying = true,
                updatedAtRealtimeMs = 0L,
                nowRealtimeMs = 99_000L
            )
        )
        assertEquals(0.25f, SenderUiFormatter.computeProgressFraction(45_000L, 180_000L), 0.0001f)
        assertEquals(0f, SenderUiFormatter.computeProgressFraction(45_000L, 0L), 0.0001f)

        val trackA = NowPlayingPayload(title = "Song A", artist = "Artist", packageName = "pkg", durationMs = 180_000L, positionMs = 10_000L)
        val trackATicked = trackA.copy(positionMs = 25_000L, isPlaying = false)
        val trackB = trackA.copy(title = "Song B")
        assertEquals(LrcParser.trackIdentityKey(trackA), LrcParser.trackIdentityKey(trackATicked))
        assertNotEquals(LrcParser.trackIdentityKey(trackA), LrcParser.trackIdentityKey(trackB))
    }

    @Test
    fun decodeArtworkBitmapRunsOnDefaultDispatcherAndHandlesInvalidInputs() = runBlocking {
        assertNull(SenderUiFormatter.decodeArtworkBitmap(null))
        assertNull(SenderUiFormatter.decodeArtworkBitmap(ByteArray(0)))

        var decoderThreadName: String? = null
        val invalid = SenderUiFormatter.decodeArtworkBitmap(byteArrayOf(1, 2, 3)) {
            decoderThreadName = Thread.currentThread().name
            error("corrupt")
        }
        assertNull(invalid)
        assertNotNull(decoderThreadName)
        assertTrue("Expected Dispatchers.Default worker thread, got $decoderThreadName", decoderThreadName!!.contains("DefaultDispatcher"))
    }

    @Test
    fun senderWavyBarDefaultsFitComfortablyInsideThumb() {
        assertTrue(
            com.ilya.tvstream.shared.ui.WaveProgressMath.doesWaveFitInsideThumb(
                amplitudeDp = com.ilya.tvstream.sender.ui.SenderWavyProgressDefaults.Amplitude.value,
                strokeWidthDp = com.ilya.tvstream.sender.ui.SenderWavyProgressDefaults.StrokeWidth.value,
                thumbRadiusDp = com.ilya.tvstream.sender.ui.SenderWavyProgressDefaults.ThumbRadius.value
            )
        )
        assertEquals(6f, com.ilya.tvstream.sender.ui.SenderWavyProgressDefaults.ThumbRadius.value, 0.001f)
        assertEquals(2.5f, com.ilya.tvstream.sender.ui.SenderWavyProgressDefaults.Amplitude.value, 0.001f)
        assertEquals(3.5f, com.ilya.tvstream.sender.ui.SenderWavyProgressDefaults.StrokeWidth.value, 0.001f)
    }
}
