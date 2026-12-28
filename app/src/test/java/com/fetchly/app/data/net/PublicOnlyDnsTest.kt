package com.fetchly.app.data.net

import java.net.InetAddress
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PublicOnlyDnsTest {

    private fun addressOf(literal: String): InetAddress = InetAddress.getByName(literal)

    @Test
    fun `loopback, lan and link-local literals are private`() {
        assertTrue(isPrivateAddress(addressOf("127.0.0.1")))
        assertTrue(isPrivateAddress(addressOf("10.1.2.3")))
        assertTrue(isPrivateAddress(addressOf("192.168.1.1")))
        assertTrue(isPrivateAddress(addressOf("172.20.0.1")))
        assertTrue(isPrivateAddress(addressOf("169.254.1.1")))
        assertTrue(isPrivateAddress(addressOf("0.0.0.0")))
        assertTrue(isPrivateAddress(addressOf("::1")))
        assertTrue(isPrivateAddress(addressOf("fd00::1")))
        assertTrue(isPrivateAddress(addressOf("fe80::1")))
    }

    @Test
    fun `cgnat, test-net, multicast, reserved and ipv6 transition ranges are private`() {
        val nonPublic = listOf(
            "100.64.0.1",
            "100.127.255.254",
            "0.1.2.3",
            "198.18.0.1",
            "198.19.255.254",
            "192.0.0.1",
            "192.0.2.1",
            "198.51.100.1",
            "203.0.113.1",
            "224.0.0.1",
            "239.255.255.255",
            "240.0.0.1",
            "255.255.255.255",
            "::",
            "::127.0.0.1",
            "::ffff:0:127.0.0.1",
            "64:ff9b::127.0.0.1",
            "64:ff9b:1::1",
            "2002:7f00:0001::1",
            "2001::1",
            "fec0::1",
            "ff02::1",
            "fc00::1",
        )
        for (literal in nonPublic) {
            assertTrue("Expected non-public: $literal", isPrivateAddress(addressOf(literal)))
        }
    }

    @Test
    fun `public literals are not private`() {
        assertFalse(isPrivateAddress(addressOf("8.8.8.8")))
        assertFalse(isPrivateAddress(addressOf("1.1.1.1")))
        assertFalse(isPrivateAddress(addressOf("100.63.255.255")))
        assertFalse(isPrivateAddress(addressOf("100.128.0.1")))
        assertFalse(isPrivateAddress(addressOf("198.17.255.255")))
        assertFalse(isPrivateAddress(addressOf("198.20.0.1")))
        assertFalse(isPrivateAddress(addressOf("223.255.255.254")))
        assertFalse(isPrivateAddress(addressOf("2606:4700:4700::1111")))
        assertFalse(isPrivateAddress(addressOf("2001:4860:4860::8888")))
    }
}
