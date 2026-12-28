package com.fetchly.app.data.engine

import com.fetchly.app.domain.model.MediaInfo
import com.fetchly.app.domain.model.MediaType
import com.fetchly.app.domain.model.Platform
import com.fetchly.app.domain.model.QualityKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YtDlpMapperTest {

    private val sourceUrl = "https://www.youtube.com/watch?v=test123"
    private val platform = Platform.YOUTUBE

    // ------------------------------------------------------------ helpers

    private fun mapped(json: String): MediaInfo {
        val result = YtDlpMapper.map(json, sourceUrl, platform)
        assertTrue("expected Ok but was $result", result is MapResult.Ok)
        return (result as MapResult.Ok).info
    }

    private fun num(value: Any?): String = value?.toString() ?: "null"

    private fun fmt(
        id: String,
        ext: String = "mp4",
        vcodec: String = "none",
        acodec: String = "none",
        height: Int? = null,
        abr: Double? = null,
        filesize: Long? = null,
        approx: Long? = null,
    ): String =
        """{"id":"$id","url":"https://cdn.example.invalid/$id","ext":"$ext",""" +
            """"vcodec":"$vcodec","acodec":"$acodec","height":${num(height)},""" +
            """"abr":${num(abr)},"filesize":${num(filesize)},""" +
            """"filesize_approx":${num(approx)},"protocol":"https"}"""

    private fun ok(vararg formats: String): String =
        """{"ok":true,"title":"Test video","uploader":"Someone","duration":213,""" +
            """"thumbnail":"https://i.example.invalid/t.jpg","formats":[${formats.joinToString(",")}]}"""

    private fun fail(error: String): String = """{"ok":false,"error":"$error"}"""

    // ------------------------------------------------------------ tests

    @Test
    fun `same quality keeps real mp4 and muxed webm and deduplicates formats`() {
        val info = mapped(ok(
            fmt("mp4", vcodec = "avc1", acodec = "aac", height = 720),
            fmt("webm", ext = "webm", vcodec = "vp9", acodec = "opus", height = 720),
            fmt("webm-duplicate", ext = "webm", vcodec = "vp9", acodec = "opus", height = 720),
            fmt("aac", ext = "m4a", acodec = "aac", abr = 128.0),
            fmt("opus", ext = "webm", acodec = "opus", abr = 160.0),
        ))
        assertEquals(listOf("v720", "v720-webm", "audio-mp3-96", "audio-mp3-128", "audio-mp3-256", "audio-mp3-320"), info.options.map { it.id })
        val webm = info.options.first { it.id == "v720-webm" }
        assertEquals("webm", webm.container)
        assertFalse(webm.needsMerge)
        assertEquals(listOf("webm"), webm.streams.map { it.formatId })
        assertEquals("aac", info.options.first { it.id == "audio-mp3-128" }.streams.single().formatId)
    }

    @Test
    fun `unknown embedded audio pairs with known external audio`() {
        val info = mapped(ok(
            fmt("social", vcodec = "avc1", acodec = "unknown", height = 720),
            fmt("aac", ext = "m4a", acodec = "aac"),
        ))
        val option = info.options.first()
        assertEquals(listOf("social", "aac"), option.streams.map { it.formatId })
        assertEquals("720p", option.label)
        assertTrue(option.needsMerge)
        assertEquals("mp4", option.container)
    }

    @Test
    fun `missing social codec metadata preserves container without asserting silence`() {
        val info = mapped(ok(fmt("hd", vcodec = "unknown", acodec = "unknown", height = 1080)))
        val option = info.options.single()
        assertEquals("1080p", option.label)
        assertEquals("mp4", option.container)
        assertFalse(option.needsMerge)
        assertEquals(1, option.streams.size)
    }

    @Test
    fun `multiple heightless social formats still offer video with original container`() {
        val info = mapped(ok(
            fmt("mp4", vcodec = "unknown", acodec = "unknown"),
            fmt("webm", ext = "webm", vcodec = "unknown", acodec = "unknown"),
        ))
        assertEquals(listOf("video", "video-webm"), info.options.map { it.id })
        val option = info.options.first()
        assertEquals(QualityKind.VIDEO, option.kind)
        assertEquals("Video", option.label)
        assertEquals("mp4", option.container)
        assertFalse(option.needsMerge)
    }

    @Test
    fun `reported height survives unknown video codec`() {
        val info = mapped(ok(fmt("hd", vcodec = "unknown", acodec = "aac", height = 1080)))
        assertEquals(QualityKind.VIDEO, info.options.first().kind)
        assertEquals("1080p", info.options.first().label)
        assertFalse(info.options.first().needsMerge)
    }

    @Test
    fun `split streams pair with the best compatible audio`() {
        val info = mapped(
            ok(
                fmt("137", vcodec = "avc1.640028", height = 1080, filesize = 80_911_999),
                fmt("248", ext = "webm", vcodec = "vp9", height = 1080, filesize = 30_846_580),
                fmt("140", ext = "m4a", acodec = "mp4a.40.2", abr = 129.5, filesize = 3_449_447),
                fmt("251", ext = "webm", acodec = "opus", abr = 128.9, filesize = 3_433_755),
            )
        )
        assertEquals(MediaType.VIDEO, info.mediaType)
        assertEquals(listOf("v1080", "v1080-mkv", "audio-mp3-96", "audio-mp3-128", "audio-mp3-256", "audio-mp3-320"), info.options.map { it.id })

        val video = info.options[0]
        assertEquals("1080p", video.label)
        assertEquals(QualityKind.VIDEO, video.kind)
        assertEquals("mp4", video.container)
        assertTrue(video.needsMerge)
        assertEquals(listOf("137", "140"), video.streams.map { it.formatId })
        assertEquals(80_911_999L + 3_449_447L, video.sizeBytes)

        val audio = info.options.first { it.id == "audio-mp3-128" }
        assertEquals("128 kb/s", audio.label)
        assertEquals(QualityKind.AUDIO, audio.kind)
        assertEquals("mp3", audio.container)
        assertTrue(audio.needsMerge)
        assertEquals("140", audio.streams.single().formatId)
        assertEquals(3_408_000L, audio.sizeBytes)
    }

    @Test
    fun `non avc video with opus audio becomes mkv and webm`() {
        val info = mapped(
            ok(
                fmt("248", ext = "webm", vcodec = "vp9", height = 1080, filesize = 30_000_000),
                fmt("251", ext = "webm", acodec = "opus", abr = 128.9, filesize = 3_300_000),
            )
        )
        val video = info.options.first { it.id == "v1080" }
        assertEquals("mkv", video.container)
        assertEquals(listOf("248", "251"), video.streams.map { it.formatId })
        val audio = info.options.first { it.id == "audio-mp3-128" }
        assertEquals("mp3", audio.container)
    }

    @Test
    fun `muxed stream downloads alone with no merge`() {
        val info = mapped(
            ok(
                fmt("18", vcodec = "avc1.42001E", acodec = "mp4a.40.2", height = 360, filesize = 9_000_000),
                fmt("137", vcodec = "avc1.640028", height = 1080, filesize = 80_000_000),
                fmt("140", ext = "m4a", acodec = "mp4a.40.2", abr = 129.5, filesize = 3_400_000),
            )
        )
        val muxed = info.options.first { it.id == "v360" }
        assertEquals("360p", muxed.label)
        assertEquals(listOf("18"), muxed.streams.map { it.formatId })
        assertFalse(muxed.needsMerge)
        assertEquals("mp4", muxed.container)

        val split = info.options.first { it.id == "v1080" }
        assertTrue(split.needsMerge)
        assertEquals(2, split.streams.size)
    }

    @Test
    fun `muxed beats split at the same height`() {
        val info = mapped(
            ok(
                fmt("137", vcodec = "avc1.640028", height = 360, filesize = 900_000_000),
                fmt("18", vcodec = "avc1.42001E", acodec = "mp4a.40.2", height = 360, filesize = 9_000_000),
                fmt("140", ext = "m4a", acodec = "mp4a.40.2", abr = 129.5, filesize = 3_400_000),
            )
        )
        val option = info.options.first { it.id == "v360" }
        assertEquals("18", option.streams.single().formatId)
        assertFalse(option.needsMerge)
    }

    @Test
    fun `video without any audio gets the no audio label`() {
        val info = mapped(ok(fmt("137", vcodec = "avc1.640028", height = 1080, filesize = 80_000_000)))
        val option = info.options.single()
        assertEquals("1080p (no audio)", option.label)
        assertFalse(option.needsMerge)
        assertEquals("mp4", option.container)
        assertEquals(MediaType.VIDEO, info.mediaType)
    }

    @Test
    fun `sizes are summed only when every stream size is known`() {
        val bothKnown = mapped(
            ok(
                fmt("137", vcodec = "avc1", height = 1080, filesize = 80_000_000),
                fmt("140", ext = "m4a", acodec = "mp4a", abr = 129.0, filesize = 3_000_000),
            )
        ).options.first { it.id == "v1080" }
        assertEquals(83_000_000L, bothKnown.sizeBytes)

        val audioUnknown = mapped(
            ok(
                fmt("137", vcodec = "avc1", height = 1080, filesize = 80_000_000),
                fmt("140", ext = "m4a", acodec = "mp4a", abr = 129.0),
            )
        ).options.first { it.id == "v1080" }
        assertNull(audioUnknown.sizeBytes)

        val approxOnly = mapped(
            ok(
                fmt("137", vcodec = "avc1", height = 1080, approx = 70_000_000),
                fmt("140", ext = "m4a", acodec = "mp4a", abr = 129.0),
            )
        ).options.first { it.id == "v1080" }
        assertNull(approxOnly.sizeBytes)
    }

    @Test
    fun `single stream links degrade to one file option`() {
        val audio = mapped(ok(fmt("0", ext = "mp3", acodec = "mp3")))
        assertEquals(4, audio.options.size)
        assertTrue(audio.options.all { it.kind == QualityKind.AUDIO && it.container == "mp3" })
        assertEquals(MediaType.AUDIO, audio.mediaType)

        val plain = mapped(ok(fmt("hls-1", ext = "mp4")))
        assertEquals("File", plain.options.single().label)
        assertEquals(MediaType.VIDEO, plain.mediaType)
    }

    @Test
    fun `image links become an image file option`() {
        val info = mapped(ok(fmt("0", ext = "jpg", filesize = 250_000)))
        assertEquals(MediaType.IMAGE, info.mediaType)
        assertEquals(listOf("file"), info.options.map { it.id })
        assertEquals("Image", info.options.single().label)
        assertEquals("jpg", info.options.single().container)
        assertEquals(250_000L, info.options.single().sizeBytes)
    }

    @Test
    fun `a video format without a height is still offered`() {
        val info = mapped(
            ok(
                fmt("hls-1080", ext = "mp4", vcodec = "avc1.640028", filesize = 80_000_000),
                fmt("140", ext = "m4a", acodec = "mp4a.40.2", abr = 129.5, filesize = 3_400_000),
            )
        )
        assertEquals(MediaType.VIDEO, info.mediaType)
        val video = info.options.first { it.id == "video" }
        assertEquals("Video", video.label)
        assertEquals(QualityKind.VIDEO, video.kind)
        assertEquals("mp4", video.container)
        assertEquals(listOf("hls-1080", "140"), video.streams.map { it.formatId })
        assertTrue(video.needsMerge)
        assertEquals(80_000_000L + 3_400_000L, video.sizeBytes)
        // the standalone audio option rides along, as with heighted videos
        assertTrue(info.options.any { it.id == "audio-mp3-128" })
    }

    @Test
    fun `portrait dimensions and all four MP3 output estimates survive mapping`() {
        val json = ok(
            fmt("v", vcodec = "avc1", height = 1920),
            fmt("a", ext = "m4a", acodec = "aac", abr = 128.0),
        ).replace("\"ok\":true", "\"ok\":true,\"width\":1080,\"height\":1920")
        val info = mapped(json)
        assertEquals(1080, info.width)
        assertEquals(1920, info.height)
        val audio = info.options.filter { it.kind == QualityKind.AUDIO }
        assertEquals(listOf("96 kb/s", "128 kb/s", "256 kb/s", "320 kb/s"), audio.map { it.label })
        assertTrue(audio.all { it.container == "mp3" && it.needsMerge })
        assertEquals(listOf(2_556_000L, 3_408_000L, 6_816_000L, 8_520_000L), audio.map { it.sizeBytes })
    }

    @Test
    fun `X mixed media exposes a ZIP with distinct video and direct photo streams`() {
        val video = fmt("hd", vcodec = "avc1", acodec = "aac", height = 720, filesize = 1200)
        val image = fmt("photo", ext = "jpg", filesize = 300)
        val json = ok(video).dropLast(1) + ",\"entries\":[{\"formats\":[$video]},{\"formats\":[$image]}]}"
        val info = (YtDlpMapper.map(json, "https://x.com/person/status/123", Platform.TWITTER) as MapResult.Ok).info
        val zip = info.options.first { it.container == "zip" }
        assertEquals(QualityKind.FILE, zip.kind)
        assertEquals(listOf("x-entry-1::hd", "direct"), zip.streams.map { it.formatId })
        assertEquals(1500L, zip.sizeBytes)
    }

    @Test
    fun `X bulk zip caps entries at 50 and prefers video over image in the same entry`() {
        val video = fmt("hd", vcodec = "avc1", acodec = "aac", height = 720, filesize = 1200)
        val poster = fmt("poster", ext = "jpg", filesize = 5000)
        val entryWithBoth = "{\"formats\":[$poster,$video]}"
        val entries = List(60) { entryWithBoth }.joinToString(",")
        val json = ok(video).dropLast(1) + ",\"entries\":[$entries]}"
        val info = (YtDlpMapper.map(json, "https://x.com/person/status/123", Platform.TWITTER) as MapResult.Ok).info
        val zip = info.options.first { it.id == "bulk-zip" }
        assertEquals(50, zip.streams.size)
        assertTrue(zip.streams.all { it.formatId.endsWith("::hd") })
        assertEquals(50, info.items.size)
    }

    @Test
    fun `non-positive filesize and height are ignored instead of emitting zero size or 0p`() {
        val info = mapped(
            ok(
                fmt("bad", vcodec = "avc1", acodec = "aac", height = 0, filesize = 0, approx = -5),
            )
        )
        val option = info.options.first { it.kind == QualityKind.VIDEO }
        assertEquals("video", option.id)
        assertEquals("Video", option.label)
        assertNull(option.sizeBytes)
        assertNull(option.streams.single().height)
    }

    @Test
    fun `confirmed muxed audio ranks above unknown acodec at the same height`() {
        val info = mapped(
            ok(
                fmt("unknown-audio", vcodec = "avc1", acodec = "unknown", height = 720, filesize = 90_000_000),
                fmt("confirmed-muxed", vcodec = "avc1", acodec = "aac", height = 720, filesize = 10_000_000),
            )
        )
        val option = info.options.first { it.id == "v720" }
        assertEquals(listOf("confirmed-muxed"), option.streams.map { it.formatId })
        assertFalse(option.needsMerge)
    }

    @Test
    fun `multiple distinct audio languages append language suffix to audio labels`() {
        val en = fmt("en", ext = "m4a", acodec = "mp4a", abr = 128.0)
            .dropLast(1) + ",\"language\":\"en\",\"language_preference\":10}"
        val hi = fmt("hi", ext = "m4a", acodec = "mp4a", abr = 128.0)
            .dropLast(1) + ",\"language\":\"hi\",\"language_preference\":0}"
        val info = mapped(ok(fmt("v", vcodec = "avc1", height = 720), en, hi))
        val audioLabels = info.options.filter { it.kind == QualityKind.AUDIO }.map { it.label }
        assertTrue("128 kb/s · en" in audioLabels)
        assertTrue("128 kb/s · hi" in audioLabels)
    }

    @Test
    fun `unranked unknown HLS audio does not hide sizes of known original audio`() {
        val video = fmt("v", vcodec = "avc1", height = 1080, filesize = 9000000)
        val unknown = fmt("hls", ext = "mp4", acodec = "unknown")
        val known = fmt("aac", ext = "m4a", acodec = "mp4a", filesize = 1000000)
            .dropLast(1) + ",\"language_preference\":-1}"
        val info = mapped(ok(video, unknown, known))
        val selectedVideo = info.options.first { it.kind == QualityKind.VIDEO }
        assertEquals("aac", selectedVideo.streams.last().formatId)
        assertEquals(10000000L, selectedVideo.sizeBytes)
    }

    @Test
    fun `signin failure keeps the raw yt dlp message`() {
        val raw = "ERROR: [youtube] test123: Sign in to confirm you're not a bot."
        val result = YtDlpMapper.map(fail(raw), sourceUrl, platform)
        assertEquals(MapResult.Fail(raw), result)
    }

    @Test
    fun `malformed json fails cleanly`() {
        val result = YtDlpMapper.map("not json at all", sourceUrl, platform)
        assertTrue("expected Fail but was $result", result is MapResult.Fail)
    }

    @Test
    fun `storyboards alone are not usable media`() {
        val result = YtDlpMapper.map(ok(fmt("sb0", ext = "mhtml")), sourceUrl, platform)
        assertTrue("expected Fail but was $result", result is MapResult.Fail)
    }

    @Test
    fun `real youtube fixture maps to expected options`() {
        val json = checkNotNull(javaClass.classLoader?.getResourceAsStream("extract_sample.json")) {
            "extract_sample.json missing from test resources"
        }.bufferedReader().use { it.readText() }
        val info = mapped(json)

        assertEquals("Rick Astley - Never Gonna Give You Up (Official Video) (4K Remaster)", info.title)
        assertEquals("Rick Astley", info.uploader)
        assertEquals(213, info.durationSeconds)
        assertEquals(MediaType.VIDEO, info.mediaType)

        val videoIds = info.options.filter { it.kind == QualityKind.VIDEO }.map { it.id }
        assertEquals(
            listOf("v2160", "v1440", "v1080", "v1080-mkv", "v720", "v720-mkv", "v480", "v480-mkv", "v360", "v360-mkv", "v240", "v240-mkv", "v144", "v144-mkv"),
            videoIds,
        )
        assertEquals(18, info.options.size) // 14 video choices + four MP3 bitrates

        val v2160 = info.options.first { it.id == "v2160" }
        assertEquals("2160p", v2160.label)
        assertTrue(v2160.needsMerge)
        assertEquals("mkv", v2160.container) // best 2160 codec here is vp9
        assertEquals("313", v2160.streams.first().formatId)
        assertEquals("140", v2160.streams.last().formatId)

        val v1080 = info.options.first { it.id == "v1080" }
        assertEquals("mp4", v1080.container)
        assertEquals("137", v1080.streams.first().formatId)
        assertEquals(80_911_999L + 3_449_447L, v1080.sizeBytes)

        val audio = info.options.first { it.id == "audio-mp3-128" }
        assertEquals("mp3", audio.container)
        assertEquals("140", audio.streams.single().formatId)
        assertEquals(3_408_000L, audio.sizeBytes)
    }
}
