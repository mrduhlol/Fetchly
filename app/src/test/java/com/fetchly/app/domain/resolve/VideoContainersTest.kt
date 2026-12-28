package com.fetchly.app.domain.resolve

import com.fetchly.app.domain.model.*
import org.junit.Assert.*
import org.junit.Test

class VideoContainersTest {
    @Test fun `MKV-only source gains a real MP4 remux choice without losing source streams`() {
        val stream = StreamRef("v", "https://example.com/v", "webm", "vp9", "opus", 1080, null, 123L)
        val source = QualityOption("v1080", "1080p", QualityKind.VIDEO, "mkv", listOf(stream), false, 123L)
        val media = MediaInfo("https://example.com", Platform.YOUTUBE, "title", null, 10, null, MediaType.VIDEO, listOf(source))
        val options = VideoContainers.apply(media).options
        assertEquals(listOf("mp4", "mkv"), options.map { it.container })
        assertTrue(options.first().needsMerge)
        assertEquals(source.streams, options.first().streams)
        assertEquals(123L, options.first().sizeBytes)
        assertEquals(2, options.map { it.id }.distinct().size)
        assertEquals(options, VideoContainers.apply(VideoContainers.apply(media)).options)
    }

    @Test fun `silent stream never hides audible stream with the same display label`() {
        val silentStream = StreamRef("v-silent", "https://example.com/vs", "mp4", "avc1", "none", 1080, null, 100L)
        val videoStream = StreamRef("v-vp9", "https://example.com/vv", "webm", "vp9", "none", 1080, null, 90L)
        val audioStream = StreamRef("a-opus", "https://example.com/ao", "webm", "none", "opus", null, 160, 30L)

        val silentMp4 = QualityOption("v1080-silent", "1080p", QualityKind.VIDEO, "mp4", listOf(silentStream), false, 100L)
        val audibleMkv = QualityOption("v1080", "1080p", QualityKind.VIDEO, "mkv", listOf(videoStream, audioStream), true, 120L)
        val media = MediaInfo(
            "https://example.com", Platform.YOUTUBE, "title", null, 10, null, MediaType.VIDEO,
            listOf(silentMp4, audibleMkv),
        )

        val applied = VideoContainers.apply(media)
        val audibleOptions = applied.options.filter { !it.silentVideo }
        val silentOptions = applied.options.filter { it.silentVideo }

        assertEquals(listOf("mp4", "mkv"), audibleOptions.map { it.container })
        assertEquals(listOf("mp4", "mkv"), silentOptions.map { it.container })
        assertFalse(applied.options.first { it.container == "mp4" }.silentVideo)
        assertEquals(applied.options.size, applied.options.map { it.id }.distinct().size)
        assertEquals(applied.options, VideoContainers.apply(applied).options)
    }

    @Test fun `distinct language video options with the same label remain separate and idempotent`() {
        val video = StreamRef("v", "https://example.com/v", "webm", "vp9", "none", 1080, null, 100L)
        val enAudio = StreamRef("a-en", "https://example.com/en", "m4a", "none", "mp4a", null, 128, 20L, language = "en")
        val esAudio = StreamRef("a-es", "https://example.com/es", "m4a", "none", "mp4a", null, 128, 20L, language = "es")

        val enMkv = QualityOption("v1080-en", "1080p", QualityKind.VIDEO, "mkv", listOf(video, enAudio), true, 120L)
        val esMkv = QualityOption("v1080-es", "1080p", QualityKind.VIDEO, "mkv", listOf(video, esAudio), true, 120L)
        val media = MediaInfo("https://example.com", Platform.YOUTUBE, "title", null, 10, null, MediaType.VIDEO, listOf(enMkv, esMkv))

        val applied = VideoContainers.apply(media)
        assertEquals(4, applied.options.size)
        assertEquals(setOf("en", "es"), applied.options.flatMap { it.streams }.mapNotNull { it.language }.toSet())
        assertEquals(4, applied.options.map { it.id }.distinct().size)
        assertEquals(applied.options, VideoContainers.apply(applied).options)
    }
}
