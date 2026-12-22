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

    private fun parse(url: String) = SmartLinkParser.parse(url).links.single()
}
