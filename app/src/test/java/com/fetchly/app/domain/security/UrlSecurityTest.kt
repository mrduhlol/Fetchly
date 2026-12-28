package com.fetchly.app.domain.security

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlSecurityTest {

    private fun valid(raw: String?): String =
        (UrlSecurity.validate(raw) as UrlValidation.Valid).url

    private fun invalidReason(raw: String?): String =
        (UrlSecurity.validate(raw) as UrlValidation.Invalid).reason

    @Test
    fun `accepts normal links and trims surrounding whitespace`() {
        assertEquals("https://youtu.be/dQw4w9WgXcQ", valid("  https://youtu.be/dQw4w9WgXcQ  "))
        assertEquals("http://example.com/a.mp4", valid("http://example.com/a.mp4"))
        assertEquals(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            valid("https://www.youtube.com/watch?v=dQw4w9WgXcQ"),
        )
    }

    @Test
    fun `blank input asks for a link`() {
        assertEquals("Paste a link first.", invalidReason(null))
        assertEquals("Paste a link first.", invalidReason("   "))
    }

    @Test
    fun `prose and multi-line text are rejected`() {
        assertTrue(invalidReason("check this out https://youtu.be/x").contains("spaces"))
        assertTrue(invalidReason("https://a.com/x\nhttps://b.com/y").contains("spaces"))
    }

    @Test
    fun `non http schemes are rejected`() {
        assertEquals("Only http and https links are supported.", invalidReason("ftp://example.com/a.mp4"))
        assertEquals("Only http and https links are supported.", invalidReason("javascript:alert(1)"))
    }

    @Test
    fun `schemeless text gets a prefix hint`() {
        assertEquals(
            "That doesn't look like a link — links need to start with http:// or https://.",
            invalidReason("youtu.be/dQw4w9WgXcQ"),
        )
    }

    @Test
    fun `local and private hosts are rejected`() {
        assertEquals("Local network links aren't supported.", invalidReason("https://localhost/x"))
        assertEquals("Local network links aren't supported.", invalidReason("https://router.local/x"))
        assertEquals("Local network links aren't supported.", invalidReason("https://127.0.0.1/x"))
        assertEquals("Local network links aren't supported.", invalidReason("https://10.0.0.5/x"))
        assertEquals("Local network links aren't supported.", invalidReason("https://192.168.1.10/x"))
        assertEquals("Local network links aren't supported.", invalidReason("https://172.16.4.4/x"))
        assertEquals("Local network links aren't supported.", invalidReason("https://[::1]/x"))
    }

    @Test
    fun `obfuscated loopback and lan literals are rejected`() {
        // inet_aton short/hex/octal forms resolve to loopback or LAN.
        assertEquals("Local network links aren't supported.", invalidReason("https://127.1/x"))
        assertEquals("Local network links aren't supported.", invalidReason("https://2130706433/x"))
        assertEquals("Local network links aren't supported.", invalidReason("https://0x7f000001/x"))
        assertEquals("Local network links aren't supported.", invalidReason("https://0177.0.0.1/x"))
        // IPv4-mapped IPv6 literals are still the same private address.
        assertEquals("Local network links aren't supported.", invalidReason("https://[::ffff:127.0.0.1]/x"))
        assertEquals("Local network links aren't supported.", invalidReason("https://[::ffff:192.168.1.5]/x"))
        // Unique-local, link-local and unspecified IPv6.
        assertEquals("Local network links aren't supported.", invalidReason("https://[fd12:3456::1]/x"))
        assertEquals("Local network links aren't supported.", invalidReason("https://[fe80::1]/x"))
        assertEquals("Local network links aren't supported.", invalidReason("https://[::]/x"))
    }

    @Test
    fun `non-public ipv4 cidrs and ipv6 transition ranges are rejected`() {
        val blocked = listOf(
            "https://100.64.0.1/x",
            "https://100.127.255.254/x",
            "https://0.1.2.3/x",
            "https://198.18.0.1/x",
            "https://198.19.255.254/x",
            "https://192.0.0.1/x",
            "https://192.0.2.1/x",
            "https://198.51.100.1/x",
            "https://203.0.113.1/x",
            "https://224.0.0.1/x",
            "https://239.255.255.255/x",
            "https://240.0.0.1/x",
            "https://255.255.255.255/x",
            "https://[::127.0.0.1]/x",
            "https://[::ffff:0:127.0.0.1]/x",
            "https://[64:ff9b::127.0.0.1]/x",
            "https://[64:ff9b:1::1]/x",
            "https://[2002:7f00:0001::1]/x",
            "https://[2001::1]/x",
            "https://[fec0::1]/x",
            "https://[ff02::1]/x",
        )
        for (url in blocked) {
            assertEquals("Expected blocked: $url", "Local network links aren't supported.", invalidReason(url))
        }

        // Adjacent public ranges remain allowed.
        val allowed = listOf(
            "https://100.63.255.255/x",
            "https://100.128.0.1/x",
            "https://198.17.255.255/x",
            "https://198.20.0.1/x",
            "https://223.255.255.254/x",
            "https://[2606:4700:4700::1111]/x",
            "https://[2001:4860:4860::8888]/x",
        )
        for (url in allowed) {
            assertEquals(url, valid(url))
        }
    }

    @Test
    fun `unparseable ipv6 literals and percent-encoded hosts fail closed`() {
        assertTrue(UrlSecurity.isPrivateOrLocalHost("::gggg"))
        assertTrue(UrlSecurity.isPrivateOrLocalHost("1::2::3"))
        assertTrue(UrlSecurity.isPrivateOrLocalHost("1:2:3:4:5:6:7:8:9"))
        assertTrue(UrlSecurity.isPrivateOrLocalHost("%31%32%37.0.0.1"))
        assertTrue(UrlSecurity.isPrivateOrLocalHost("::ffff:%31%32%37.0.0.1"))
        assertEquals(
            "Local network links aren't supported.",
            invalidReason("http://%31%32%37.0.0.1/x"),
        )
    }

    @Test
    fun `signed ipv4 parts are not parsed as numeric addresses`() {
        assertFalse(UrlSecurity.isPrivateOrLocalHost("8.8.8.-1"))
        assertFalse(UrlSecurity.isPrivateOrLocalHost("0x+7f.0.0.1"))
        assertFalse(UrlSecurity.isPrivateOrLocalHost("+127.0.0.1"))
        assertTrue(UrlSecurity.isNonPublicAddress(InetAddress.getByName("100.64.0.1")))
        assertFalse(UrlSecurity.isNonPublicAddress(InetAddress.getByName("8.8.8.8")))
    }

    @Test
    fun `hostnames that merely start with fc or fd stay public`() {
        assertEquals("http://fc2.com/x", valid("http://fc2.com/x"))
        assertEquals("https://fdic.gov/x", valid("https://fdic.gov/x"))
        assertEquals("https://fda.gov/x", valid("https://fda.gov/x"))
    }

    @Test
    fun `firstUrlCandidate returns refused links so the ui can explain why`() {
        assertEquals(
            "http://127.0.0.1/admin",
            UrlSecurity.firstUrlCandidate("try http://127.0.0.1/admin now"),
        )
        assertNull(UrlSecurity.firstUrlCandidate("no links at all"))
        assertNull(UrlSecurity.firstUrlCandidate(null))
    }

    @Test
    fun `over long links are rejected`() {
        val long = "https://example.com/" + "a".repeat(UrlSecurity.MAX_URL_LENGTH)
        assertTrue(long.length > UrlSecurity.MAX_URL_LENGTH)
        assertTrue(invalidReason(long).contains("too long"))
    }

    @Test
    fun `extractFirstUrl pulls the link out of share prose`() {
        assertEquals("https://youtu.be/x", UrlSecurity.extractFirstUrl("Check this out: https://youtu.be/x 😀"))
        assertEquals("https://youtu.be/x", UrlSecurity.extractFirstUrl("Check this out: https://youtu.be/x😀"))
        assertEquals("https://youtu.be/x", UrlSecurity.extractFirstUrl("Love this https://youtu.be/x❤️"))
        assertEquals("https://youtu.be/x", UrlSecurity.extractFirstUrl("(https://youtu.be/x)."))
        assertEquals("https://youtu.be/ok", UrlSecurity.extractFirstUrl("ftp://bad.example/x https://youtu.be/ok"))
        assertEquals("https://youtu.be/ok", UrlSecurity.extractFirstUrl("https://localhost/blocked https://youtu.be/ok"))
        assertNull(UrlSecurity.extractFirstUrl("no links here"))
        assertNull(UrlSecurity.extractFirstUrl(null))
    }

    @Test
    fun `extractFirstUrl preserves trailing non-ascii letters while stripping trailing punctuation and emoji`() {
        assertEquals(
            "https://ja.wikipedia.org/wiki/東京",
            UrlSecurity.extractFirstUrl("見て https://ja.wikipedia.org/wiki/東京。"),
        )
        assertEquals(
            "https://example.com/वीडियो",
            UrlSecurity.extractFirstUrl("लिंक https://example.com/वीडियो！"),
        )
        assertEquals(
            "https://example.com/café",
            UrlSecurity.extractFirstUrl("Visit https://example.com/café…"),
        )
    }
}
