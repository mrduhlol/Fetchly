package com.fetchly.app.domain.smartlink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SmartLinkParserTest {
    @Test fun extractsInPasteOrderAndKeepsBalancedParentheses() {
        val result = SmartLinkParser.parse(
            """
            [10:15] Ana: [watch](https://youtu.be/abc?t=90).
            Ben: <http://example.org/a_(b)>! **https://example.org/c**,
            (https://example.org/d),https://example.org/e…
            """.trimIndent(),
        )
        assertEquals(
            listOf(
                "https://youtu.be/abc?t=90", "http://example.org/a_(b)",
                "https://example.org/c", "https://example.org/d", "https://example.org/e",
            ),
            result.links.map { it.cleanedUrl },
        )
    }

    @Test fun ignoresInvalidLinksAndOtherSchemes() {
        assertEquals(
            SmartParseResult(emptyList(), 0, 0),
            SmartLinkParser.parse("www.example.com ftp://example.com https:///abc http:// https://bad/%xx"),
        )
    }

    @Test fun preservesMediaParametersAndEncodedValuesExactly() {
        val base = "https://youtube.com/watch?v=abc&list=xyz&t=90&index=2&id=3&key=a%2Fb+z&key=b"
        val trackers = "UTM_source=a&utm_custom=b&si=c&igsh=d&fbclid=e&gclid=f&ref=g&feature=h&s=i&pp=j"
        val raw = "$base&$trackers#chapter"
        val result = SmartLinkParser.parse(raw)
        assertEquals(raw, result.links.single().originalUrl)
        assertEquals("$base#chapter", result.links.single().cleanedUrl)
        assertEquals(10, result.trackingParamsRemoved)
    }

    @Test fun deduplicatesAfterCleaningButKeepsDistinctClipTimes() {
        val base = "https://youtu.be/abc"
        val result = SmartLinkParser.parse("$base?si=1 $base?ref=2 $base $base?t=1 $base?t=2")
        assertEquals(listOf(base, "$base?t=1", "$base?t=2"), result.links.map { it.cleanedUrl })
        assertEquals(2, result.trackingParamsRemoved)
        assertEquals(2, result.duplicatesRemoved)
    }

    @Test fun acceptsSecondsUnitsAndFragmentTimes() {
        for ((suffix, expected) in mapOf(
            "?t=1m30s" to 90L, "?t=90" to 90L, "?start=45" to 45L,
            "#t=1h2m3s" to 3723L, "?t=0" to 0L, "?t=bad&start=12" to 12L,
        )) {
            assertEquals(suffix, expected, parse("https://youtu.be/abc$suffix").startSeconds)
        }
    }

    @Test fun invalidOrOverflowingTimesDoNotDiscardTheLink() {
        for (time in listOf("", "-1", "1m2h", "90seconds", "9223372036854775808", "9223372036854775807h")) {
            assertNull(time, parse("https://youtu.be/abc?t=$time").startSeconds)
        }
    }

    @Test fun identifiesPlatformsAndIntents() {
        fun check(url: String, platform: String, intent: LinkIntent) {
            val link = parse("https://$url")
            assertEquals(url, platform, link.platformName)
            assertEquals(url, intent, link.intent)
        }
        check("youtu.be/a", "YouTube", LinkIntent.VIDEO)
        check("www.youtube.com/watch?v=a&list=b", "YouTube", LinkIntent.PLAYLIST)
        check("youtube.com/shorts/a", "YouTube", LinkIntent.SHORT_OR_REEL)
        check("instagram.com/reel/a/", "Instagram", LinkIntent.SHORT_OR_REEL)
        check("instagram.com/p/a/", "Instagram", LinkIntent.GALLERY)
        check("www.tiktok.com/@user/video/123", "TikTok", LinkIntent.SHORT_OR_REEL)
        check("soundcloud.com/artist/song", "SoundCloud", LinkIntent.AUDIO)
        check("cdn.example.com/song.mp3", "Direct file", LinkIntent.AUDIO)
        check("cdn.example.com/file.MP4?token=123", "Direct file", LinkIntent.DIRECT_MEDIA)
        check("notyoutube.com/watch?v=abc", "Link", LinkIntent.UNKNOWN)
    }

    @Test fun linearSeparatorScanHandlesPathologicalCommaRunsAndOversizedInput() {
        val pathological = "See https://example.com/stream" + ",;".repeat(25_000) + " now"
        val result = SmartLinkParser.parse(pathological)
        assertEquals(listOf("https://example.com/stream"), result.links.map { it.cleanedUrl })

        val joined = SmartLinkParser.parse("https://example.com/1,,,;;HTTP://example.com/2;https://example.com/3")
        assertEquals(
            listOf("https://example.com/1", "HTTP://example.com/2", "https://example.com/3"),
            joined.links.map { it.cleanedUrl },
        )

        val huge = "https://example.com/keep " + "x".repeat(SmartLinkParser.MAX_INPUT_LENGTH) + " https://example.com/dropped"
        assertEquals(listOf("https://example.com/keep"), SmartLinkParser.parse(huge).links.map { it.cleanedUrl })
    }

    @Test fun scopesAmbiguousTrackingKeysToKnownPlatformsWithoutFalseCdnDeduplication() {
        val cdn = SmartLinkParser.parse(
            "https://cdn.example.com/video.mp4?s=sigA https://cdn.example.com/video.mp4?s=sigB",
        )
        assertEquals(
            listOf("https://cdn.example.com/video.mp4?s=sigA", "https://cdn.example.com/video.mp4?s=sigB"),
            cdn.links.map { it.cleanedUrl },
        )
        assertEquals(0, cdn.trackingParamsRemoved)
        assertEquals(0, cdn.duplicatesRemoved)

        val genericApi = SmartLinkParser.parse(
            "https://api.example.org/download?s=1&ref=main&feature=hd&si=abc&pp=2&utm_source=feed&fbclid=xyz",
        )
        assertEquals(
            "https://api.example.org/download?s=1&ref=main&feature=hd&si=abc&pp=2",
            genericApi.links.single().cleanedUrl,
        )
        assertEquals(2, genericApi.trackingParamsRemoved)

        val social = SmartLinkParser.parse(
            "https://x.com/u/status/1?s=20&ref=src " +
                "https://www.tiktok.com/@u/video/2?s=1&pp=2 " +
                "https://instagram.com/reel/abc/?igsh=9&si=3",
        )
        assertEquals(
            listOf(
                "https://x.com/u/status/1",
                "https://www.tiktok.com/@u/video/2",
                "https://instagram.com/reel/abc/",
            ),
            social.links.map { it.cleanedUrl },
        )
        assertEquals(6, social.trackingParamsRemoved)
    }

    @Test fun preservesStandaloneAndQueryTrailingPunctuationWhileTrimmingProseWrappers() {
        for (standalone in listOf(
            "https://example.com/watch?title=Hello!",
            "https://example.com/wiki/What?",
            "https://example.com/api?fields=a,b,",
            "https://example.com/token?sig=abc*",
        )) {
            assertEquals(standalone, SmartLinkParser.parse(standalone).links.single().cleanedUrl)
        }

        val prose = SmartLinkParser.parse(
            "Download https://cdn.example.com/clip.mp4?sig=abc* or " +
                "https://example.com/search?q='music'. Also 'https://example.com/wrapped' and " +
                "<https://example.com/exact?v=1!>.",
        )
        assertEquals(
            listOf(
                "https://cdn.example.com/clip.mp4?sig=abc*",
                "https://example.com/search?q='music'",
                "https://example.com/wrapped",
                "https://example.com/exact?v=1!",
            ),
            prose.links.map { it.cleanedUrl },
        )
    }

    private fun parse(url: String) = SmartLinkParser.parse(url).links.single()
}
