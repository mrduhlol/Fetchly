package com.fetchly.app.domain.extras

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaExtrasTest {

    @Test
    fun `default config has nothing enabled`() {
        val config = MediaExtrasConfig.DEFAULT
        assertFalse(config.hasAnyEnabled)
        assertEquals(SubtitleMode.NONE, config.effectiveSubtitleMode)
        assertEquals("en", config.normalizedLanguage)
        assertTrue(MediaExtrasOptionBuilder.toYtDlpCliFlags(config).isEmpty())
    }

    @Test
    fun `language sanitization handles valid lists and rejects garbage`() {
        assertEquals("en,es", MediaExtrasConfig.sanitizeLanguageCode(" en , es , en "))
        assertEquals("en-US", MediaExtrasConfig.sanitizeLanguageCode("en-US"))
        assertEquals("all", MediaExtrasConfig.sanitizeLanguageCode("ALL"))
        assertEquals("en", MediaExtrasConfig.sanitizeLanguageCode("!!!"))
        assertEquals("en", MediaExtrasConfig.sanitizeLanguageCode("   "))
    }

    @Test
    fun `json round trip preserves all fields`() {
        val original = MediaExtrasConfig(
            subtitlesEnabled = true,
            subtitleLanguage = "ja,en",
            subtitleMode = SubtitleMode.SRT,
            embedChapters = true,
            sponsorBlockCategories = setOf(
                SponsorBlockCategory.OUTRO,
                SponsorBlockCategory.SPONSOR,
            ),
        )
        val json = MediaExtrasOptionBuilder.toJson(original)
        val parsed = MediaExtrasOptionBuilder.fromJson(json)
        assertEquals(original, parsed)
    }

    @Test
    fun `malformed json falls back to default`() {
        assertEquals(MediaExtrasConfig.DEFAULT, MediaExtrasOptionBuilder.fromJson("{broken"))
        assertEquals(MediaExtrasConfig.DEFAULT, MediaExtrasOptionBuilder.fromJson(null))
        assertEquals(MediaExtrasConfig.DEFAULT, MediaExtrasOptionBuilder.fromJson(""))
    }

    @Test
    fun `python args map orders sponsorblock categories canonically`() {
        val config = MediaExtrasConfig(
            subtitlesEnabled = true,
            subtitleLanguage = "fr",
            subtitleMode = SubtitleMode.EMBED,
            embedChapters = true,
            sponsorBlockCategories = setOf(
                SponsorBlockCategory.SELF_PROMO,
                SponsorBlockCategory.INTRO,
                SponsorBlockCategory.SPONSOR,
            ),
        )
        val map = MediaExtrasOptionBuilder.toPythonArgsMap(config)
        assertEquals(true, map["subtitles_enabled"])
        assertEquals("fr", map["subtitle_lang"])
        assertEquals("embed", map["subtitle_mode"])
        assertEquals(true, map["embed_chapters"])
        assertEquals(listOf("sponsor", "intro", "selfpromo"), map["sponsorblock_categories"])
    }

    @Test
    fun `cli flags reflect embed subtitles chapters and sponsorblock`() {
        val config = MediaExtrasConfig(
            subtitlesEnabled = true,
            subtitleLanguage = "de",
            subtitleMode = SubtitleMode.VTT,
            embedChapters = true,
            sponsorBlockCategories = setOf(SponsorBlockCategory.SPONSOR, SponsorBlockCategory.OUTRO),
        )
        val flags = MediaExtrasOptionBuilder.toYtDlpCliFlags(config)
        assertEquals(
            listOf(
                "--write-subs",
                "--write-auto-subs",
                "--sub-langs",
                "de",
                "--sub-format",
                "vtt",
                "--convert-subs",
                "vtt",
                "--embed-chapters",
                "--sponsorblock-remove",
                "sponsor,outro",
            ),
            flags,
        )
    }

    @Test
    fun `wire enum parsers handle unknown values safely`() {
        assertEquals(SubtitleMode.EMBED, SubtitleMode.fromWire("unknown"))
        assertEquals(SubtitleMode.VTT, SubtitleMode.fromWire("VTT"))
        assertNull(SponsorBlockCategory.fromWire("unknown"))
        assertEquals(SponsorBlockCategory.SELF_PROMO, SponsorBlockCategory.fromWire("selfpromo"))
    }
}
