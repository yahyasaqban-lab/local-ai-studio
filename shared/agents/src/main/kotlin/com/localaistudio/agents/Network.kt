package com.localaistudio.agents

import java.net.Inet4Address
import java.net.NetworkInterface

fun detectLanIpv4(): String {
    return try {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return "127.0.0.1"
        for (iface in interfaces) {
            if (!iface.isUp || iface.isLoopback) continue
            for (addr in iface.inetAddresses) {
                if (addr is Inet4Address && !addr.isLoopbackAddress) {
                    return addr.hostAddress ?: continue
                }
            }
        }
        "127.0.0.1"
    } catch (_: Exception) {
        "127.0.0.1"
    }
}

/** True for localhost, .local names and private IPv4 ranges, where cleartext http:// is allowed. */
fun isLoopbackOrPrivateLanHost(host: String): Boolean {
    if (host == "localhost" || host == "::1" || host == "[::1]" || host.endsWith(".local")) return true
    val parts = host.split('.')
    if (parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }) {
        val a = parts[0].toInt()
        val b = parts[1].toInt()
        if (a == 127 || a == 10) return true
        if (a == 192 && b == 168) return true
        if (a == 172 && b in 16..31) return true
    }
    return false
}
