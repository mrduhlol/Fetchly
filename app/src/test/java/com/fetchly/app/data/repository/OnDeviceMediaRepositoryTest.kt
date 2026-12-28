package com.fetchly.app.data.repository

import com.fetchly.app.data.direct.DirectProbe
import com.fetchly.app.data.direct.DirectResult
import com.fetchly.app.data.engine.LinkExtractor
import com.fetchly.app.domain.model.MediaType
import com.fetchly.app.domain.model.QualityKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OnDeviceMediaRepositoryTest {

    private class FakeProbe(private val result: DirectResult) : DirectProbe {
        var calls = 0
        override suspend fun resolve(url: String): DirectResult {
            calls++
            return result
        }
    }

    private class FakeEngine(
        private val json: String,
        private val entered: CompletableDeferred<Unit>? = null,
        private val release: CompletableDeferred<Unit>? = null,
        private val cancelled: CompletableDeferred<Unit>? = null,
    ) : LinkExtractor {
        var calls = 0
        override suspend fun extract(url: String): String {
            calls++
            entered?.complete(Unit)
            try {
                release?.await()
            } catch (exc: CancellationException) {
                cancelled?.complete(Unit)
                throw exc
            }
            return json
        }
    }

    private val engineOk =
        """{"ok":true,"title":"Engine title","uploader":"Someone","duration":10,"thumbnail":null,""" +
            """"formats":[{"id":"18","url":"https://cdn.invalid/18","ext":"mp4","vcodec":"avc1.42001E",""" +
            """"acodec":"mp4a.40.2","height":360,"abr":null,"filesize":1000,"filesize_approx":null,""" +
            """"protocol":"https"}]}"""

    @Test
    fun `social links skip the probe and go to the engine`() = runBlocking {
        val probe = FakeProbe(DirectResult.NotDirect)
        val engine = FakeEngine(engineOk)
        val repository = OnDeviceMediaRepository(probe, engine)

        val outcome = repository.analyze("https://www.youtube.com/watch?v=test123")

        assertTrue(outcome is ResolveOutcome.Success)
        assertEquals(0, probe.calls)
        assertEquals(1, engine.calls)
    }

    @Test
    fun `shared X short links bypass the file probe`() = runBlocking {
        val probe = object : DirectProbe {
            override suspend fun resolve(url: String): DirectResult =
                error("A social redirect must go straight to extraction")
        }
        val engine = FakeEngine(engineOk)
        val outcome = OnDeviceMediaRepository(probe, engine).analyze("https://t.co/shared123")
        assertTrue(outcome is ResolveOutcome.Success)
        assertEquals(1, engine.calls)
    }

    @Test
    fun `direct probe hit becomes a single file option and never calls the engine`() = runBlocking {
        val probe = FakeProbe(
            DirectResult.File(
                url = "https://cdn.invalid/clip.mp4",
                mime = "video/mp4",
                sizeBytes = 1234L,
                filename = "clip.mp4",
            )
        )
        val engine = FakeEngine(engineOk)
        val repository = OnDeviceMediaRepository(probe, engine)

        val outcome = repository.analyze("https://cdn.invalid/clip.mp4") as ResolveOutcome.Success

        assertEquals(1, probe.calls)
        assertEquals(0, engine.calls)
        assertEquals(MediaType.VIDEO, outcome.info.mediaType)
        assertEquals("clip", outcome.info.title)
        val option = outcome.info.options.single()
        assertEquals(QualityKind.FILE, option.kind)
        assertEquals("mp4", option.container)
        assertEquals("https://cdn.invalid/clip.mp4", option.streams.single().url)
        assertEquals("https", option.streams.single().protocol)
        assertEquals(1234L, option.sizeBytes)
    }

    @Test
    fun `probe miss falls through to the engine`() = runBlocking {
        val probe = FakeProbe(DirectResult.NotDirect)
        val engine = FakeEngine(engineOk)
        val repository = OnDeviceMediaRepository(probe, engine)

        val outcome = repository.analyze("https://example.invalid/page")

        assertTrue(outcome is ResolveOutcome.Success)
        assertEquals(1, probe.calls)
        assertEquals(1, engine.calls)
    }

    @Test
    fun `engine failure is classified with the raw message kept`() = runBlocking {
        val probe = FakeProbe(DirectResult.NotDirect)
        val engine = FakeEngine("""{"ok":false,"error":"ERROR: [youtube] x: Video unavailable"}""")
        val repository = OnDeviceMediaRepository(probe, engine)

        val outcome = repository.analyze("https://www.youtube.com/watch?v=x") as ResolveOutcome.Failed

        assertEquals("The source says this media doesn't exist or has been removed.", outcome.message)
        assertEquals("ERROR: [youtube] x: Video unavailable", outcome.raw)
    }

    @Test
    fun `overlapping analysis of the same URL shares metadata extraction`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val engine = FakeEngine(engineOk, entered, release)
        val repository = OnDeviceMediaRepository(FakeProbe(DirectResult.NotDirect), engine)

        val first = async { repository.analyze("https://www.youtube.com/watch?v=same123") }
        entered.await()
        val second = async { repository.analyze("https://www.youtube.com/watch?v=same123") }
        release.complete(Unit)

        assertTrue(first.await() is ResolveOutcome.Success)
        assertTrue(second.await() is ResolveOutcome.Success)
        assertEquals(1, engine.calls)
    }

    @Test
    fun `cancelling first caller does not abort second caller awaiting the same URL`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val secondEntered = CompletableDeferred<Unit>()
        val engine = FakeEngine(engineOk, entered, release)
        val repository = OnDeviceMediaRepository(FakeProbe(DirectResult.NotDirect), engine)

        val first = async { repository.analyze("https://www.youtube.com/watch?v=shared123") }
        entered.await()
        val second = async {
            repository.analyze("https://www.youtube.com/watch?v=shared123") {
                secondEntered.complete(Unit)
            }
        }
        secondEntered.await()
        yield()
        first.cancelAndJoin()
        release.complete(Unit)

        assertTrue(second.await() is ResolveOutcome.Success)
        assertEquals(1, engine.calls)
    }

    @Test
    fun `cancelling the sole caller cancels the underlying extraction`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val engine = FakeEngine(engineOk, entered, release, cancelled)
        val repository = OnDeviceMediaRepository(FakeProbe(DirectResult.NotDirect), engine)

        val sole = async { repository.analyze("https://www.youtube.com/watch?v=sole123") }
        entered.await()
        sole.cancelAndJoin()
        cancelled.await()
        assertEquals(1, engine.calls)
    }

    @Test
    fun `media endpoint extension does not override its real container`() = runBlocking {
        val probe = FakeProbe(DirectResult.File("https://cdn.invalid/download.php", "video/mp4", 123L, "download.php"))
        val repository = OnDeviceMediaRepository(probe, FakeEngine(engineOk))
        val result = repository.analyze("https://cdn.invalid/download.php") as ResolveOutcome.Success
        assertEquals("mp4", result.info.options.single().container)
    }

    @Test
    fun `direct info prefers media mime ext over mismatched container ext, derives protocol, and sanitizes title`() = runBlocking {
        val probe = FakeProbe(
            DirectResult.File(
                url = "http://cdn.invalid/archive.zip",
                mime = "video/mp4",
                sizeBytes = 4096L,
                filename = "../../bad:title*?.zip",
            )
        )
        val repository = OnDeviceMediaRepository(probe, FakeEngine(engineOk))
        val result = repository.analyze("http://cdn.invalid/archive.zip") as ResolveOutcome.Success
        val option = result.info.options.single()

        assertEquals("mp4", option.container)
        assertEquals("mp4", option.streams.single().ext)
        assertEquals("http", option.streams.single().protocol)
        assertEquals("bad title", result.info.title)
    }

    @Test
    fun `direct image offers its own URL as thumbnail`() = runBlocking {
        val url = "https://cdn.invalid/photo.jpg"
        val repository = OnDeviceMediaRepository(
            FakeProbe(DirectResult.File(url, "image/jpeg", 123L, "photo.jpg")), FakeEngine(engineOk),
        )
        val result = repository.analyze(url) as ResolveOutcome.Success
        assertEquals(MediaType.IMAGE, result.info.mediaType)
        assertEquals(url, result.info.thumbnailUrl)
    }

    @Test
    fun `unmapped media types preserve their source extension`() = runBlocking {
        val url = "https://cdn.invalid/photo.avif"
        val repository = OnDeviceMediaRepository(
            FakeProbe(DirectResult.File(url, "image/avif", 123L, "photo.avif")), FakeEngine(engineOk),
        )
        val result = repository.analyze(url) as ResolveOutcome.Success
        assertEquals("avif", result.info.options.single().container)
    }
}
