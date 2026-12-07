package com.ilya.tvstream.sender

import com.ilya.tvstream.sender.capture.SilenceDecision
import com.ilya.tvstream.sender.capture.SilenceDetector
import com.ilya.tvstream.sender.transport.DisconnectReason
import com.ilya.tvstream.sender.transport.SenderReconnectPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SenderPoliciesTest {

    @Test
    fun reconnectBackoffFollows1sTo10sUpTo60sAndStopsOnPreemptionOrUserStop() {
        assertEquals(1_000L, SenderReconnectPolicy.nextDelayMs(0, DisconnectReason.UNEXPECTED_DROP, 0L))
        assertEquals(2_000L, SenderReconnectPolicy.nextDelayMs(1, DisconnectReason.UNEXPECTED_DROP, 1_000L))
        assertEquals(4_000L, SenderReconnectPolicy.nextDelayMs(2, DisconnectReason.UNEXPECTED_DROP, 3_000L))
        assertEquals(8_000L, SenderReconnectPolicy.nextDelayMs(3, DisconnectReason.UNEXPECTED_DROP, 7_000L))
        assertEquals(10_000L, SenderReconnectPolicy.nextDelayMs(4, DisconnectReason.UNEXPECTED_DROP, 15_000L))
        assertEquals(10_000L, SenderReconnectPolicy.nextDelayMs(8, DisconnectReason.UNEXPECTED_DROP, 55_000L))
        assertNull(SenderReconnectPolicy.nextDelayMs(9, DisconnectReason.UNEXPECTED_DROP, 60_000L))

        // Must never fight preempting phone or restart after user stop
        assertNull(SenderReconnectPolicy.nextDelayMs(0, DisconnectReason.PREEMPTED_BY_OTHER, 0L))
        assertNull(SenderReconnectPolicy.nextDelayMs(0, DisconnectReason.USER_STOP, 0L))
        assertNull(SenderReconnectPolicy.nextDelayMs(0, DisconnectReason.TAKEOVER_DENIED, 0L))
    }

    @Test
    fun silenceDetectorRespects400MsHoldoverAnd200MsDtxCadence() {
        val detector = SilenceDetector()
        val loudPcm = ShortArray(960 * 2) { 4_000 }
        val quietPcm = ShortArray(960 * 2) { 5 } // well below -66 dBFS (~16 in 16-bit signed)

        assertEquals(SilenceDecision.SEND_AUDIO, detector.evaluate(loudPcm, durationMs = 20, nowMs = 1_000L))

        // During <400ms quiet dips (silence begins at 1200ms), keep sending normal audio
        assertEquals(SilenceDecision.SEND_AUDIO, detector.evaluate(quietPcm, durationMs = 20, nowMs = 1_200L))
        assertEquals(SilenceDecision.SEND_AUDIO, detector.evaluate(quietPcm, durationMs = 20, nowMs = 1_450L))

        // Cross >= 400ms quiet (1200 + 410 = 1610) -> emit SILENCE_DTX immediately, skip intermediate, emit again at >= +200ms
        assertEquals(SilenceDecision.SEND_SILENCE_DTX, detector.evaluate(quietPcm, durationMs = 20, nowMs = 1_610L))
        assertEquals(SilenceDecision.SKIP, detector.evaluate(quietPcm, durationMs = 20, nowMs = 1_650L))
        assertEquals(SilenceDecision.SEND_SILENCE_DTX, detector.evaluate(quietPcm, durationMs = 20, nowMs = 1_820L))

        // Instant wake when sound resumes
        assertEquals(SilenceDecision.SEND_AUDIO, detector.evaluate(loudPcm, durationMs = 20, nowMs = 1_840L))
    }

    @Test
    fun shizukuAndMediaProjectionFgsIncludeMediaPlaybackOnApi34PlusAndGateConnectedDeviceOnBtPermission() {
        val shizukuNoBt = com.ilya.tvstream.sender.service.SenderFgsTypeResolver.resolveTypes(
            isShizuku = true,
            hasBtPermission = false,
            sdkInt = 35
        )
        assertEquals(android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK, shizukuNoBt)

        val shizukuWithBt = com.ilya.tvstream.sender.service.SenderFgsTypeResolver.resolveTypes(
            isShizuku = true,
            hasBtPermission = true,
            sdkInt = 35
        )
        assertEquals(
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            shizukuWithBt
        )

        assertEquals(
            0,
            com.ilya.tvstream.sender.service.SenderFgsTypeResolver.resolveTypes(
                isShizuku = true,
                hasBtPermission = true,
                sdkInt = 33
            )
        )

        val mpNoBt = com.ilya.tvstream.sender.service.SenderFgsTypeResolver.resolveTypes(
            isShizuku = false,
            hasBtPermission = false,
            sdkInt = 35
        )
        assertEquals(
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            mpNoBt
        )

        val mpWithBt = com.ilya.tvstream.sender.service.SenderFgsTypeResolver.resolveTypes(
            isShizuku = false,
            hasBtPermission = true,
            sdkInt = 35
        )
        assertEquals(
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            mpWithBt
        )
    }

    @Test
    fun btTargetSelectorFiltersPeripheralsPrioritizesTvAndValidatesLanHosts() {
        val selector = com.ilya.tvstream.sender.service.BtTargetSelector
        val devices = listOf(
            com.ilya.tvstream.sender.service.BtTargetSelector.BondedBtDeviceInfo(
                name = "Wireless Mouse",
                address = "11:22:33:44:55:01",
                majorDeviceClass = android.bluetooth.BluetoothClass.Device.Major.PERIPHERAL
            ),
            com.ilya.tvstream.sender.service.BtTargetSelector.BondedBtDeviceInfo(
                name = "Bedroom Speaker",
                address = "11:22:33:44:55:02",
                majorDeviceClass = android.bluetooth.BluetoothClass.Device.Major.AUDIO_VIDEO
            ),
            com.ilya.tvstream.sender.service.BtTargetSelector.BondedBtDeviceInfo(
                name = "Living Room Android TV",
                address = "AA:BB:CC:11:22:33",
                majorDeviceClass = android.bluetooth.BluetoothClass.Device.Major.AUDIO_VIDEO
            )
        )
        val ranked = selector.selectTargets(
            bonded = devices,
            lastAddr = "AA:BB:CC:11:22:33",
            knownLanByAddr = { if (it == "AA:BB:CC:11:22:33") "192.168.1.25" else null }
        )
        assertEquals(2, ranked.size)
        assertEquals("Living Room Android TV", ranked.first().name)
        assertEquals("192.168.1.25", ranked.first().lastLanIp)

        org.junit.Assert.assertTrue(selector.isValidLanHost("192.168.1.9"))
        org.junit.Assert.assertTrue(selector.isValidLanHost("10.0.0.1"))
        org.junit.Assert.assertTrue(selector.isValidLanHost("tv-living.local"))
        org.junit.Assert.assertTrue(selector.isValidLanHost("192.168.1.9:47820"))
        assertEquals("192.168.1.9" to 47820, selector.parseLanHostAndPort("192.168.1.9:47820"))
        assertEquals("192.168.1.9" to 48000, selector.parseLanHostAndPort("192.168.1.9:48000", 47820))
        assertEquals("192.168.1.9" to 47820, selector.parseLanHostAndPort(" 192.168.1.9 "))
        assertNull(selector.parseLanHostAndPort("192.168.1.9:99999"))
        org.junit.Assert.assertFalse(selector.isValidLanHost(""))
        org.junit.Assert.assertFalse(selector.isValidLanHost("999.168.1.9"))
        org.junit.Assert.assertFalse(selector.isValidLanHost("bad host"))

        // Structural ByteArray equality on PhoneSenderUiState
        val u1 = com.ilya.tvstream.sender.service.PhoneSenderUiState(artworkBytes = byteArrayOf(1, 2, 3))
        val u2 = com.ilya.tvstream.sender.service.PhoneSenderUiState(artworkBytes = byteArrayOf(1, 2, 3))
        val u3 = com.ilya.tvstream.sender.service.PhoneSenderUiState(artworkBytes = byteArrayOf(9, 8, 7))
        assertEquals(u1, u2)
        assertEquals(u1.hashCode(), u2.hashCode())
        org.junit.Assert.assertNotEquals(u1, u3)
    }
}
