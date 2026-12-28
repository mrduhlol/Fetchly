package com.fetchly.app.data.net.preflight

import com.fetchly.app.data.net.PublicOnlyDns
import java.io.IOException
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class LinkPreflightProbeTest {
    private val url = "https://example.org/file"
    private val redirected = "https://cdn.example.org/file"
    private var now = 0L
    private var calls = 0
    private val counting = PreflightTransport { target, _, _ ->
        calls++
        now += 10
        PreflightResponse(target, 200)
    }

    @Test fun headExtractsMetadataAndMeasuresLatency() {
        val transport = PreflightTransport { target, method, headers ->
            assertEquals(url, target)
            assertEquals("HEAD", method)
            assertEquals(mapOf("Accept-Encoding" to "identity"), headers)
            now += 17
            PreflightResponse(redirected, 200, mapOf(
                "content-type" to "video/mp4",
                "Content-Length" to "3000000",
                "accept-ranges" to "Bytes",
                "ETag" to "\"abc\"",
            ))
        }
        assertEquals(
            PreflightResult(redirected, 200, "video/mp4", 3000000L, true, "\"abc\"", true, 17, false),
            LinkPreflightProbe(transport) { now }.probe(url),
        )
    }

    @Test fun methodNotAllowedUsesOneByteGetAndFullResourceSize() {
        val transport = PreflightTransport { target, method, headers ->
            now += 5
            if (++calls == 1) {
                assertEquals("HEAD", method)
                PreflightResponse(redirected, 405)
            } else {
                assertEquals(redirected, target)
                assertEquals("GET", method)
                assertEquals("bytes=0-0", headers["Range"])
                PreflightResponse(target, 206, mapOf(
                    "Content-Length" to "1",
                    "Content-Range" to "bytes 0-0/5000000",
                    "ETag" to "W/\"abc\"",
                ))
            }
        }
        val probe = LinkPreflightProbe(transport) { now }
        val result = probe.probe(url)
        assertEquals(5000000L, result.contentLengthBytes)
        assertEquals(10L, result.latencyMs)
        assertNull(result.strongEtag)
        assertTrue(result.supportsByteRanges)
        assertTrue(result.turboEligible)
        assertTrue(probe.probe(url).cached)
        assertEquals(2, calls)
    }

    @Test fun unknownPartialTotalDoesNotUseSliceLength() {
        val probe = LinkPreflightProbe(PreflightTransport { target, method, _ ->
            if (method == "HEAD") PreflightResponse(target, 405)
            else PreflightResponse(target, 206, mapOf("Content-Range" to "bytes 0-0/*", "Content-Length" to "1"))
        })
        val result = probe.probe(url)
        assertNull(result.contentLengthBytes)
        assertFalse(result.turboEligible)
    }

    @Test fun turboRequiresRangesAndAtLeastTwoMebibytes() {
        fun checkSize(size: String, ranges: String = "bytes") =
            LinkPreflightProbe(PreflightTransport { target, _, _ ->
                PreflightResponse(target, 200, mapOf("Content-Length" to size, "Accept-Ranges" to ranges))
            }).probe(url)
        assertTrue(checkSize("2097152").turboEligible)
        assertFalse(checkSize("2097151").turboEligible)
        assertFalse(checkSize("2097152", "none").turboEligible)
        assertNull(checkSize("-1").contentLengthBytes)
        assertFalse(checkSize("invalid").turboEligible)
    }

    @Test fun defaultTtlExpiresExactlyFiveMinutesAfterCompletion() {
        val probe = LinkPreflightProbe(counting) { now }
        val first = probe.probe(url)
        now += 299_999
        assertEquals(first.copy(cached = true), probe.probe(url))
        now++
        assertFalse(probe.probe(url).cached)
        assertEquals(2, calls)
    }

    @Test fun invalidateOnlyRemovesOneKeyAndClearRemovesAll() {
        val probe = LinkPreflightProbe(counting) { now }
        probe.probe(url)
        probe.probe(redirected)
        probe.invalidate(url)
        assertFalse(probe.probe(url).cached)
        assertTrue(probe.probe(redirected).cached)
        probe.clear()
        assertFalse(probe.probe(url).cached)
        assertFalse(probe.probe(redirected).cached)
        assertEquals(5, calls)
    }

    @Test fun zeroTtlDisablesCaching() {
        val probe = LinkPreflightProbe(counting, ttlMs = 0) { now }
        repeat(2) { assertFalse(probe.probe(url).cached) }
        assertEquals(2, calls)
    }

    @Test fun boundedLruCacheEvictsLeastRecentlyUsedEntries() {
        val probe = LinkPreflightProbe(counting, maxEntries = 2) { now }
        probe.probe("https://example.org/a")
        probe.probe("https://example.org/b")
        // Touch 'a' so 'b' becomes least recently used.
        assertTrue(probe.probe("https://example.org/a").cached)
        probe.probe("https://example.org/c")

        assertTrue(probe.probe("https://example.org/a").cached)
        assertTrue(probe.probe("https://example.org/c").cached)
        assertFalse(probe.probe("https://example.org/b").cached)
    }

    @Test fun defaultCacheCapsAtSixtyFourEntries() {
        val probe = LinkPreflightProbe(counting) { now }
        for (i in 0 until 65) {
            probe.probe("https://example.org/item/$i")
        }
        assertFalse(probe.probe("https://example.org/item/0").cached)
        assertTrue(probe.probe("https://example.org/item/64").cached)
    }

    @Test fun okHttpTransportUsesPublicOnlyDnsAndCallTimeoutByDefault() {
        val defaultClient = OkHttpPreflightTransport.defaultClient()
        assertSame(PublicOnlyDns, defaultClient.dns)
        assertTrue(defaultClient.callTimeoutMillis > 0)
    }

    @Test fun okHttpTransportThrowsIoExceptionOnNonHttpRedirectTarget() {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .setHeader("Location", "file:///etc/passwd")
            )
            val transport = OkHttpPreflightTransport(OkHttpClient())
            try {
                transport.execute(server.url("/start").toString(), "HEAD", emptyMap())
                fail("Expected IOException for non-HTTP redirect target")
            } catch (_: IOException) {
                // Expected IOException (not IllegalArgumentException).
            }
        } finally {
            server.shutdown()
        }
    }

    @Test fun transportAndHttpFailuresAllowRetryWithoutFallback() {
        val error = IOException("timeout")
        val probe = LinkPreflightProbe(PreflightTransport { target, method, _ ->
            assertEquals("HEAD", method)
            when (++calls) {
                1 -> throw error
                2 -> PreflightResponse(target, 503)
                else -> PreflightResponse(target, 200)
            }
        })
        try {
            probe.probe(url)
            fail("Expected IOException")
        } catch (caught: IOException) {
            assertSame(error, caught)
        }
        assertEquals(503, probe.probe(url).statusCode)
        assertEquals(200, probe.probe(url).statusCode)
        assertTrue(probe.probe(url).cached)
        assertEquals(3, calls)
    }
}
