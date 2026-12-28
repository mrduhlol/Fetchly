package com.fetchly.app.data.direct

import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DirectMediaResolverTest {

    private lateinit var server: MockWebServer
    private lateinit var resolver: DirectMediaResolver

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        resolver = DirectMediaResolver(OkHttpClient())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun enqueue(
        code: Int = 200,
        mime: String? = null,
        bodyBytes: Int = 0,
        disposition: String? = null,
        contentRange: String? = null,
    ) {
        val response = MockResponse().setResponseCode(code)
        if (bodyBytes > 0) response.setBody("x".repeat(bodyBytes))
        mime?.let { response.setHeader("Content-Type", it) }
        disposition?.let { response.setHeader("Content-Disposition", it) }
        contentRange?.let { response.setHeader("Content-Range", it) }
        server.enqueue(response)
    }

    @Test
    fun `head response with media type resolves the file and its size`() = runBlocking {
        enqueue(mime = "video/mp4", bodyBytes = 123_456)
        val url = server.url("/videos/clip.mp4").toString()

        val file = resolver.resolve(url) as DirectResult.File

        assertEquals(url, file.url)
        assertEquals("video/mp4", file.mime)
        assertEquals(123_456L, file.sizeBytes)
        assertEquals("clip.mp4", file.filename)
        assertEquals("HEAD", server.takeRequest().method)
    }

    @Test
    fun `redirect returns final url and derives filename from redirected path`() = runBlocking {
        val finalUrl = server.url("/cdn/final-movie.mp4").toString()
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", finalUrl))
        enqueue(mime = "video/mp4", bodyBytes = 2048)

        val file = resolver.resolve(server.url("/share/short").toString()) as DirectResult.File

        assertEquals(finalUrl, file.url)
        assertEquals("final-movie.mp4", file.filename)
        assertEquals(2048L, file.sizeBytes)
    }

    @Test
    fun `head 405 falls back to a ranged get and reads the content range total`() = runBlocking {
        enqueue(code = 405)
        enqueue(code = 206, mime = "video/webm", bodyBytes = 1, contentRange = "bytes 0-0/9999")
        val url = server.url("/movie.webm").toString()

        val file = resolver.resolve(url) as DirectResult.File

        assertEquals("video/webm", file.mime)
        assertEquals(9999L, file.sizeBytes)
        assertEquals("HEAD", server.takeRequest().method)
        assertEquals("bytes=0-0", server.takeRequest().headers["Range"])
    }

    @Test
    fun `partial response with wildcard or zero total does not report slice length`() = runBlocking {
        enqueue(code = 405)
        enqueue(code = 206, mime = "video/mp4", bodyBytes = 1, contentRange = "bytes 0-0/*")

        val wildcard = resolver.resolve(server.url("/a.mp4").toString()) as DirectResult.File
        assertNull(wildcard.sizeBytes)

        enqueue(code = 405)
        enqueue(code = 206, mime = "video/mp4", bodyBytes = 1, contentRange = "bytes 0-0/0")

        val zero = resolver.resolve(server.url("/b.mp4").toString()) as DirectResult.File
        assertNull(zero.sizeBytes)
    }

    @Test
    fun `html pages are not direct media`() = runBlocking {
        enqueue(mime = "text/html; charset=utf-8", bodyBytes = 100)

        val result = resolver.resolve(server.url("/watch").toString())

        assertEquals(DirectResult.NotDirect, result)
        assertEquals(1, server.requestCount) // HEAD already answered; no ranged retry
    }

    @Test
    fun `json payloads are not direct media`() = runBlocking {
        enqueue(mime = "application/json", bodyBytes = 50)

        assertEquals(DirectResult.NotDirect, resolver.resolve(server.url("/api/info").toString()))
    }

    @Test
    fun `octet stream is accepted as a direct file`() = runBlocking {
        enqueue(mime = "application/octet-stream", bodyBytes = 512)

        val file = resolver.resolve(server.url("/download").toString()) as DirectResult.File

        assertEquals("application/octet-stream", file.mime)
        assertEquals(512L, file.sizeBytes)
        assertEquals("download", file.filename)
    }

    @Test
    fun `content disposition filename wins over the url path`() = runBlocking {
        enqueue(mime = "video/mp4", bodyBytes = 10, disposition = "attachment; filename=\"My Video.mp4\"")

        val file = resolver.resolve(server.url("/download?id=42").toString()) as DirectResult.File

        assertEquals("My Video.mp4", file.filename)
    }

    @Test
    fun `content disposition sanitizes traversal, handles rfc5987 plus, parameter boundaries, and semicolons`() = runBlocking {
        enqueue(
            mime = "video/mp4",
            bodyBytes = 10,
            disposition = "attachment; filename*=UTF-8''a+b%20c%2Bd.mp4",
        )
        val plusFile = resolver.resolve(server.url("/1").toString()) as DirectResult.File
        assertEquals("a+b c+d.mp4", plusFile.filename)

        enqueue(
            mime = "video/mp4",
            bodyBytes = 10,
            disposition = "attachment; myfilename=\"wrong.mp4\"; filename=\"part1;part2.mp4\"",
        )
        val boundaryFile = resolver.resolve(server.url("/2").toString()) as DirectResult.File
        assertEquals("part1;part2.mp4", boundaryFile.filename)

        enqueue(
            mime = "video/mp4",
            bodyBytes = 10,
            disposition = "attachment; filename=\"../../etc/evil.mp4\"",
        )
        val traversalFile = resolver.resolve(server.url("/3").toString()) as DirectResult.File
        assertEquals("evil.mp4", traversalFile.filename)

        enqueue(
            mime = "video/mp4",
            bodyBytes = 10,
            disposition = "attachment; filename=\"../..\"",
        )
        val fallbackFile = resolver.resolve(server.url("/fallback.mp4").toString()) as DirectResult.File
        assertEquals("fallback.mp4", fallbackFile.filename)

        enqueue(
            mime = "video/mp4",
            bodyBytes = 10,
            disposition = "attachment; filename*=UTF-8''..%2F..%2Fbad%0D%0A%00clip.mp4",
        )
        val ctrlFile = resolver.resolve(server.url("/4").toString()) as DirectResult.File
        assertEquals("badclip.mp4", ctrlFile.filename)
    }

    @Test
    fun `head dns or ssl failure does not fire a fallback ranged get`() = runBlocking {
        val dnsAttempts = AtomicInteger(0)
        val dnsFailClient = OkHttpClient.Builder()
            .addInterceptor {
                dnsAttempts.incrementAndGet()
                throw UnknownHostException("blocked")
            }
            .build()
        assertEquals(
            DirectResult.NotDirect,
            DirectMediaResolver(dnsFailClient).resolve("https://example.invalid/a.mp4"),
        )
        assertEquals(1, dnsAttempts.get())

        val sslAttempts = AtomicInteger(0)
        val sslFailClient = OkHttpClient.Builder()
            .addInterceptor {
                sslAttempts.incrementAndGet()
                throw SSLHandshakeException("bad cert")
            }
            .build()
        assertEquals(
            DirectResult.NotDirect,
            DirectMediaResolver(sslFailClient).resolve("https://example.invalid/b.mp4"),
        )
        assertEquals(1, sslAttempts.get())
    }

    @Test
    fun `cancelling coroutine cancels the in-flight okhttp call`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val slowProbe = DirectMediaResolver(
            OkHttpClient.Builder()
                .addInterceptor { chain ->
                    entered.complete(Unit)
                    chain.proceed(chain.request())
                }
                .build(),
            timeoutMillis = 10_000,
        )
        var sawCancellation = false
        val startedAt = System.nanoTime()
        val job = launch {
            try {
                slowProbe.resolve(server.url("/stall").toString())
            } catch (cancelled: CancellationException) {
                sawCancellation = true
                throw cancelled
            }
        }
        entered.await()
        job.cancelAndJoin()
        val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000
        assertTrue(sawCancellation)
        assertTrue("Expected prompt cancellation, took ${elapsedMs}ms", elapsedMs < 3_000)
    }

    @Test
    fun `browser headers with a server error are not direct`() = runBlocking {
        enqueue(code = 404, mime = "text/html", bodyBytes = 5)
        enqueue(code = 404, mime = "text/html", bodyBytes = 5)

        assertEquals(DirectResult.NotDirect, resolver.resolve(server.url("/gone.mp4").toString()))
    }

    @Test
    fun `connection failures are not direct`() = runBlocking {
        val result = resolver.resolve("http://127.0.0.1:1/none.mp4")

        assertEquals(DirectResult.NotDirect, result)
    }

    @Test
    fun `stalled head does not start a second probe after its budget expires`() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val quickProbe = DirectMediaResolver(OkHttpClient(), timeoutMillis = 250)

        assertEquals(DirectResult.NotDirect, quickProbe.resolve(server.url("/shared-link").toString()))
        assertEquals(1, server.requestCount)
    }
}
