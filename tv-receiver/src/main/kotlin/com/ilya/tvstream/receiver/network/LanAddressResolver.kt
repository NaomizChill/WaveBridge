package com.ilya.tvstream.receiver.network

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface

data class NetIfaceInfo(
    val name: String,
    val isUp: Boolean,
    val isLoopback: Boolean,
    val ipv4Addresses: List<String>
)

object LanAddressResolver {
    private val ignoredPrefixes = listOf("tun", "tap", "ppp", "wg", "dummy", "rmnet", "lo", "clat", "v4-")

    fun selectBestLanIpv4(interfaces: List<NetIfaceInfo>): String? {
        val candidates = interfaces
            .asSequence()
            .filter { it.isUp && !it.isLoopback }
            .filter { iface ->
                val lower = iface.name.lowercase()
                ignoredPrefixes.none { lower.startsWith(it) }
            }
            .flatMap { iface ->
                val prio = interfacePriority(iface.name.lowercase())
                iface.ipv4Addresses
                    .asSequence()
                    .filter { isUsableLanIpv4(it) }
                    .map { ip -> Triple(prio, isSiteLocal(ip), ip) }
            }
            .sortedWith(compareBy<Triple<Int, Boolean, String>>({ it.first }, { if (it.second) 0 else 1 }))
            .toList()

        return candidates.firstOrNull()?.third
    }

    fun resolveCurrentLanIpv4(): String? {
        val ifaces = runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().map { iface ->
                val ipv4s = iface.inetAddresses.toList()
                    .filterIsInstance<Inet4Address>()
                    .mapNotNull { it.hostAddress }
                NetIfaceInfo(
                    name = iface.name,
                    isUp = iface.isUp,
                    isLoopback = iface.isLoopback,
                    ipv4Addresses = ipv4s
                )
            }
        }.getOrDefault(emptyList())
        return selectBestLanIpv4(ifaces)
    }

    private fun interfacePriority(lowerName: String): Int = when {
        lowerName.startsWith("eth") -> 0
        lowerName.startsWith("en") -> 1
        lowerName.startsWith("wlan") -> 2
        else -> 3
    }

    private fun isUsableLanIpv4(ip: String): Boolean {
        if (ip.isBlank() || ip.startsWith("127.") || ip.startsWith("169.254.") || ip == "0.0.0.0") {
            return false
        }
        return ip.count { it == '.' } == 3
    }

    private fun isSiteLocal(ip: String): Boolean {
        if (ip.startsWith("192.168.") || ip.startsWith("10.")) return true
        if (ip.startsWith("172.")) {
            val second = ip.removePrefix("172.").substringBefore('.').toIntOrNull() ?: return false
            return second in 16..31
        }
        return false
    }

    fun isTrustedLocalClientAddress(address: InetAddress?): Boolean {
        val candidate = unwrapIpv4MappedIfNeeded(address) ?: return false
        if (candidate.isLoopbackAddress || candidate.isLinkLocalAddress || candidate.isSiteLocalAddress) {
            return true
        }
        if (candidate is Inet6Address) {
            val bytes = candidate.address
            // IPv6 Unique Local Address (fc00::/7)
            if (bytes.size == 16 && (bytes[0].toInt() and 0xFE) == 0xFC) {
                return true
            }
        }
        return false
    }

    private fun unwrapIpv4MappedIfNeeded(address: InetAddress?): InetAddress? {
        if (address !is Inet6Address) return address
        val bytes = address.address
        if (bytes.size != 16) return address
        val isMapped = (0..9).all { bytes[it] == 0.toByte() } &&
            bytes[10] == 0xFF.toByte() &&
            bytes[11] == 0xFF.toByte()
        return if (isMapped) {
            runCatching { InetAddress.getByAddress(bytes.copyOfRange(12, 16)) }.getOrDefault(address)
        } else {
            address
        }
    }
}
