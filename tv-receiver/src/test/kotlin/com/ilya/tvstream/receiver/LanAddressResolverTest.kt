package com.ilya.tvstream.receiver

import com.ilya.tvstream.receiver.network.LanAddressResolver
import com.ilya.tvstream.receiver.network.NetIfaceInfo
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LanAddressResolverTest {

    @Test
    fun ignoresVpnTunWireguardAndLinkLocalAndPrefersEthernetOverWlan() {
        val ifaces = listOf(
            NetIfaceInfo("lo", isUp = true, isLoopback = true, ipv4Addresses = listOf("127.0.0.1")),
            NetIfaceInfo("tun0", isUp = true, isLoopback = false, ipv4Addresses = listOf("10.8.0.2")),
            NetIfaceInfo("wg0", isUp = true, isLoopback = false, ipv4Addresses = listOf("10.66.0.1")),
            NetIfaceInfo("ppp0", isUp = true, isLoopback = false, ipv4Addresses = listOf("192.168.100.2")),
            NetIfaceInfo("eth1", isUp = true, isLoopback = false, ipv4Addresses = listOf("169.254.12.34")),
            NetIfaceInfo("wlan0", isUp = true, isLoopback = false, ipv4Addresses = listOf("192.168.1.50")),
            NetIfaceInfo("eth0", isUp = true, isLoopback = false, ipv4Addresses = listOf("192.168.1.9"))
        )

        assertEquals("192.168.1.9", LanAddressResolver.selectBestLanIpv4(ifaces))
    }

    @Test
    fun fallsBackToWlanWhenEthernetDownAndReturnsNullWhenOnlyVpnUp() {
        val wlanOnly = listOf(
            NetIfaceInfo("eth0", isUp = false, isLoopback = false, ipv4Addresses = listOf("192.168.1.9")),
            NetIfaceInfo("tun0", isUp = true, isLoopback = false, ipv4Addresses = listOf("10.8.0.2")),
            NetIfaceInfo("wlan0", isUp = true, isLoopback = false, ipv4Addresses = listOf("192.168.1.50"))
        )
        assertEquals("192.168.1.50", LanAddressResolver.selectBestLanIpv4(wlanOnly))

        val vpnOnly = listOf(
            NetIfaceInfo("tun0", isUp = true, isLoopback = false, ipv4Addresses = listOf("10.8.0.2")),
            NetIfaceInfo("dummy0", isUp = true, isLoopback = false, ipv4Addresses = listOf("192.0.2.1"))
        )
        assertNull(LanAddressResolver.selectBestLanIpv4(vpnOnly))
    }

    @Test
    fun prioritizesSiteLocal172And10AndEnOverWlanAndRejectsInvalidIps() {
        val ifaces = listOf(
            NetIfaceInfo("wlan0", isUp = true, isLoopback = false, ipv4Addresses = listOf("198.51.100.5", "10.0.0.20")),
            NetIfaceInfo("en0", isUp = true, isLoopback = false, ipv4Addresses = listOf("0.0.0.0", "bad", "203.0.113.10", "172.16.4.5")),
            NetIfaceInfo("rmnet0", isUp = true, isLoopback = false, ipv4Addresses = listOf("10.50.0.1")),
            NetIfaceInfo("usb0", isUp = true, isLoopback = false, ipv4Addresses = listOf("172.32.1.1"))
        )
        // en0 wins over wlan0, and inside en0 172.16.4.5 (RFC1918 172.16..31) beats public 203.0.113.10
        assertEquals("172.16.4.5", LanAddressResolver.selectBestLanIpv4(ifaces))

        // usb0 (other) with non-site-local 172.32.1.1 still works when nothing else available
        val nonPrivateFallback = listOf(
            NetIfaceInfo("usb0", isUp = true, isLoopback = false, ipv4Addresses = listOf("172.32.1.1", "172.notnum.1.1"))
        )
        assertEquals("172.32.1.1", LanAddressResolver.selectBestLanIpv4(nonPrivateFallback))

        // Live resolver returns null or valid IPv4 string without throwing
        val live = LanAddressResolver.resolveCurrentLanIpv4()
        if (live != null) {
            assertEquals(3, live.count { it == '.' })
        }
    }

    @Test
    fun trustedLocalClientAddressAcceptsPrivateRfc1918LinkLocalLoopbackAndRejectsPublicIps() {
        val accepted = listOf(
            "127.0.0.1",
            "10.0.0.12",
            "172.16.0.5",
            "172.31.255.254",
            "192.168.1.42",
            "169.254.10.20",
            "::1",
            "fe80::1",
            "fc00::1",
            "fd12:3456:789a::1"
        )
        for (ip in accepted) {
            assertTrue("Expected local/private IP $ip to be allowed", LanAddressResolver.isTrustedLocalClientAddress(InetAddress.getByName(ip)))
        }

        val rejected = listOf(
            "8.8.8.8",
            "1.1.1.1",
            "172.15.0.1",
            "172.32.0.1",
            "192.0.2.1",
            "100.64.0.1",
            "2001:4860:4860::8888"
        )
        for (ip in rejected) {
            assertFalse("Expected public/non-local IP $ip to be rejected", LanAddressResolver.isTrustedLocalClientAddress(InetAddress.getByName(ip)))
        }
        assertFalse(LanAddressResolver.isTrustedLocalClientAddress(null))
    }
}
