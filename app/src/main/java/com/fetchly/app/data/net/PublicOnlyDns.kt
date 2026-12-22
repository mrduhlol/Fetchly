package com.fetchly.app.data.net

import java.net.InetAddress
import java.net.UnknownHostException
import okhttp3.Dns

/**
 * Refuses to resolve any host that points at the phone's own network.
 *
 * The check in [com.fetchly.app.domain.security.UrlSecurity] covers what a
 * user pastes; this covers what happens after that — redirects, and DNS
 * answers that might differ from (or outlive) the original validation.
 */
object PublicOnlyDns : Dns {

    override fun lookup(hostname: String): List<InetAddress> {
        val addresses = Dns.SYSTEM.lookup(hostname)
        if (addresses.any(::isPrivateAddress)) {
            throw UnknownHostException("$hostname resolves to a private address")
        }
        return addresses
    }
}

/** Loopback, LAN, link-local, unspecified, multicast, unique-local, and embedded-IPv4 private ranges. */
internal fun isPrivateAddress(address: InetAddress): Boolean {
    if (address.isLoopbackAddress ||
        address.isAnyLocalAddress ||
        address.isLinkLocalAddress ||
        address.isSiteLocalAddress ||
        address.isMulticastAddress ||
        address.isUniqueLocalIpv6()
    ) {
        return true
    }
    val bytes = address.address
    return when (bytes.size) {
        4 -> isPrivateIpv4Bytes(bytes, 0)
        16 -> isPrivateIpv6Bytes(bytes)
        else -> true
    }
}

private fun isPrivateIpv4Bytes(bytes: ByteArray, offset: Int): Boolean {
    val a = bytes[offset].toInt() and 0xFF
    val b = bytes[offset + 1].toInt() and 0xFF
    val c = bytes[offset + 2].toInt() and 0xFF
    val d = bytes[offset + 3].toInt() and 0xFF
    return a == 0 ||
        a == 10 ||
        (a == 100 && b in 64..127) ||
        a == 127 ||
        (a == 169 && b == 254) ||
        (a == 172 && b in 16..31) ||
        (a == 192 && b == 168) ||
        a in 224..239 || // 224.0.0.0/4 multicast
        a >= 240 || // 240.0.0.0/4 reserved
        (a == 255 && b == 255 && c == 255 && d == 255)
}

private fun isPrivateIpv6Bytes(bytes: ByteArray): Boolean {
    fun u8(i: Int) = bytes[i].toInt() and 0xFF
    fun allZero(from: Int, toExclusive: Int): Boolean = (from until toExclusive).all { u8(it) == 0 }

    val b0 = u8(0)
    val b1 = u8(1)
    if ((b0 and 0xFE) == 0xFC) return true // fc00::/7 unique local
    if (b0 == 0xFE && (b1 and 0xC0) == 0x80) return true // fe80::/10 link-local
    if (b0 == 0xFE && (b1 and 0xC0) == 0xC0) return true // fec0::/10 deprecated site-local
    if (b0 == 0xFF) return true // ff00::/8 multicast
    if (allZero(0, 16)) return true // ::
    if (allZero(0, 15) && u8(15) == 1) return true // ::1

    // ::a.b.c.d (IPv4-compatible IPv6)
    if (allZero(0, 12)) return isPrivateIpv4Bytes(bytes, 12)
    // ::ffff:a.b.c.d (IPv4-mapped IPv6)
    if (allZero(0, 10) && u8(10) == 0xFF && u8(11) == 0xFF) return isPrivateIpv4Bytes(bytes, 12)
    // ::ffff:0:a.b.c.d (IPv4-translated IPv6)
    if (allZero(0, 8) && u8(8) == 0xFF && u8(9) == 0xFF && u8(10) == 0 && u8(11) == 0) {
        return isPrivateIpv4Bytes(bytes, 12)
    }
    // 64:ff9b::/96 (NAT64 well-known prefix)
    if (u8(0) == 0x00 && u8(1) == 0x64 && u8(2) == 0xFF && u8(3) == 0x9B && allZero(4, 12)) {
        return isPrivateIpv4Bytes(bytes, 12)
    }
    // 64:ff9b:1::/48 (NAT64 local-use prefix)
    if (u8(0) == 0x00 && u8(1) == 0x64 && u8(2) == 0xFF && u8(3) == 0x9B && u8(4) == 0x00 && u8(5) == 0x01) {
        return true
    }
    // 2002::/16 (6to4)
    if (u8(0) == 0x20 && u8(1) == 0x02) return isPrivateIpv4Bytes(bytes, 2)
    // 2001:0000::/32 (Teredo — client IPv4 is bitwise-inverted in bytes 12..15)
    if (u8(0) == 0x20 && u8(1) == 0x01 && u8(2) == 0x00 && u8(3) == 0x00) {
        val client = byteArrayOf(
            (u8(12) xor 0xFF).toByte(),
            (u8(13) xor 0xFF).toByte(),
            (u8(14) xor 0xFF).toByte(),
            (u8(15) xor 0xFF).toByte(),
        )
        return isPrivateIpv4Bytes(client, 0)
    }
    return false
}

/** fc00::/7 — Java's isSiteLocalAddress doesn't cover unique-local IPv6. */
internal fun InetAddress.isUniqueLocalIpv6(): Boolean {
    val bytes = address
    return bytes.size == 16 && (bytes[0].toInt() and 0xFE) == 0xFC
}
