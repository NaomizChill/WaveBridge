package com.ilya.tvstream.shared.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class WaveBridgeConnectUriTest {

    @Test
    fun buildUriAndParseRoundTripsIpv4PortAndUnicodeName() {
        val uri = WaveBridgeConnectUri.buildUri(
            host = "192.168.1.9",
            port = 47820,
            name = "RockTek Гостиная & TV"
        )
        assertNotNull(uri)
        val parsed = WaveBridgeConnectUri.parse(uri)
        assertEquals(
            LanQrConnectTarget(
                host = "192.168.1.9",
                port = 47820,
                tvName = "RockTek Гостиная & TV"
            ),
            parsed
        )
        assertEquals("192.168.1.9", parsed?.formattedHostPort())
    }

    @Test
    fun parseDefaultsPortTo47820WhenOmittedAndFormatsCustomPort() {
        val parsed = WaveBridgeConnectUri.parse("wavebridge://connect?host=192.168.50.12&name=Bedroom+TV")
        assertEquals(
            LanQrConnectTarget(host = "192.168.50.12", port = 47820, tvName = "Bedroom TV"),
            parsed
        )

        val custom = WaveBridgeConnectUri.parse("wavebridge://connect?host=10.0.0.4&port=48100")
        assertEquals(48100, custom?.port)
        assertEquals("10.0.0.4:48100", custom?.formattedHostPort())
    }

    @Test
    fun parseRejectsUntrustedSchemesHostsPortsAndMalformedInput() {
        assertNull(WaveBridgeConnectUri.parse(null))
        assertNull(WaveBridgeConnectUri.parse(""))
        assertNull(WaveBridgeConnectUri.parse("https://connect?host=192.168.1.9"))
        assertNull(WaveBridgeConnectUri.parse("wavebridge://exec?host=192.168.1.9"))
        assertNull(WaveBridgeConnectUri.parse("wavebridge://connect"))
        assertNull(WaveBridgeConnectUri.parse("wavebridge://connect?port=47820"))
        assertNull(WaveBridgeConnectUri.parse("wavebridge://connect?host=999.168.1.9"))
        assertNull(WaveBridgeConnectUri.parse("wavebridge://connect?host=192.168.1.9&port=0"))
        assertNull(WaveBridgeConnectUri.parse("wavebridge://connect?host=192.168.1.9&port=70000"))
        assertNull(WaveBridgeConnectUri.parse("wavebridge://connect?host=192.168.1.9&port=abc"))
        assertNull(WaveBridgeConnectUri.parse("wavebridge://connect?host=192.168.1.9/evil"))
        assertNull(WaveBridgeConnectUri.parse("wavebridge://connect?host=192.168.1.9&name=ok%ZZ"))
        assertNull(WaveBridgeConnectUri.parse("wavebridge://connect?host=192.168.1.9\nevil"))
        assertNull(WaveBridgeConnectUri.parse("wavebridge://connect?host=192.168.1.9&name=" + "A".repeat(600)))
    }

    @Test
    fun parseQrOrHostInputAcceptsPlainIpv4OrDeepLinkAndSanitizesName() {
        assertEquals(
            LanQrConnectTarget("192.168.1.9", 47820, null),
            WaveBridgeConnectUri.parseQrOrHostInput("192.168.1.9")
        )
        assertEquals(
            LanQrConnectTarget("192.168.1.9", 47999, null),
            WaveBridgeConnectUri.parseQrOrHostInput("192.168.1.9:47999")
        )
        val sanitized = WaveBridgeConnectUri.parse(
            "wavebridge://connect?host=192.168.1.9&port=47820&name=Living%09%09Room%20" + "X".repeat(80)
        )
        assertNotNull(sanitized)
        assertEquals(WaveBridgeConnectUri.MAX_NAME_LENGTH, sanitized?.tvName?.length)
    }
}
