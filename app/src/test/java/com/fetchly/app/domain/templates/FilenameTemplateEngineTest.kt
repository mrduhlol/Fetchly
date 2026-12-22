package com.fetchly.app.domain.templates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FilenameTemplateEngineTest {

    private val engine = FilenameTemplateEngine()

    private val sampleMetadata = FilenameMetadata(
        title = "Summer Vibes Mix",
        creator = "DJ Nova",
        platform = "YouTube",
        quality = "1080p",
        date = "2026-12-19",
        ext = "mp4",
        duration = "04m12s",
        index = 3
    )

    // --- Preset Rendering ---

    @Test
    fun `render CLEAN preset produces title and extension`() {
        val result = engine.render(TemplatePreset.CLEAN, sampleMetadata)
        assertEquals("Summer Vibes Mix.mp4", result)
    }

    @Test
    fun `render CREATOR_FIRST preset produces creator dash title`() {
        val result = engine.render(TemplatePreset.CREATOR_FIRST, sampleMetadata)
        assertEquals("DJ Nova - Summer Vibes Mix.mp4", result)
    }

    @Test
    fun `render ARCHIVE_ISO preset produces date platform creator title quality`() {
        val result = engine.render(TemplatePreset.ARCHIVE_ISO, sampleMetadata)
        assertEquals("2026-12-19_YouTube_DJ Nova_Summer Vibes Mix_1080p.mp4", result)
    }

    @Test
    fun `render MUSIC_TRACK preset produces creator title and duration`() {
        val result = engine.render(TemplatePreset.MUSIC_TRACK, sampleMetadata)
        assertEquals("DJ Nova - Summer Vibes Mix (04m12s).mp4", result)
    }

    @Test
    fun `render BATCH_NUMBERED preset produces index dash title`() {
        val result = engine.render(TemplatePreset.BATCH_NUMBERED, sampleMetadata)
        assertEquals("3 - Summer Vibes Mix.mp4", result)
    }

    // --- Missing Tokens & Cleanup ---

    @Test
    fun `render omits missing optional tokens and cleans empty parentheses and dangling separators`() {
        val partial = FilenameMetadata(
            title = "Solo Track",
            creator = null,
            duration = "",
            ext = ".mp3"
        )
        val result = engine.render(TemplatePreset.MUSIC_TRACK, partial)
        assertEquals("Solo Track.mp3", result)
    }

    @Test
    fun `render collapses repeated underscores when middle archive tokens are missing`() {
        val partial = FilenameMetadata(
            date = "2026-12-19",
            title = "Clip",
            ext = "mkv"
        )
        val result = engine.render(TemplatePreset.ARCHIVE_ISO, partial)
        assertEquals("2026-12-19_Clip.mkv", result)
    }

    @Test
    fun `render falls back to default basename when all metadata fields are empty`() {
        val empty = FilenameMetadata(ext = "mp4")
        val result = engine.render(TemplatePreset.CLEAN, empty)
        assertEquals("download.mp4", result)
    }

    // --- Filesystem Sanitization ---

    @Test
    fun `sanitizeFilename strips illegal Android FAT32 exFAT characters and control chars`() {
        val raw = "My\\Video/Title:Best*Clip?\"2026\"<HD>|Live\u0000\u0007.mp4"
        val result = engine.sanitizeFilename(raw)
        assertEquals("MyVideoTitleBestClip2026HDLive.mp4", result)
    }

    @Test
    fun `sanitizeFilename collapses consecutive whitespace and trims dots`() {
        val raw = "  ...Hello   \t\n  World... .mp4"
        val result = engine.sanitizeFilename(raw)
        assertEquals("Hello World.mp4", result)
    }

    @Test
    fun `sanitizeFilename avoids reserved device names`() {
        assertEquals("CON_.mp4", engine.sanitizeFilename("CON.mp4"))
        assertEquals("nul_.txt", engine.sanitizeFilename("nul.txt"))
        assertEquals("COM1_", engine.sanitizeFilename("COM1"))
    }

    @Test
    fun `sanitizeFilename enforces maxChars while preserving extension`() {
        val longBase = "a".repeat(100)
        val result = engine.sanitizeFilename("$longBase.mp4", maxChars = 20, maxBytes = 255)
        assertEquals(20, result.length)
        assertTrue(result.endsWith(".mp4"))
        assertEquals("a".repeat(16) + ".mp4", result)
    }

    @Test
    fun `sanitizeFilename enforces maxBytes for multi-byte UTF-8 and emoji without breaking surrogates`() {
        // Each emoji is 2 UTF-16 chars and 4 UTF-8 bytes
        val emojis = "🎵".repeat(20)
        val result = engine.sanitizeFilename("$emojis.mp3", maxChars = 100, maxBytes = 20)
        val bytes = result.toByteArray(Charsets.UTF_8)
        assertTrue("Expected <= 20 bytes, got ${bytes.size}", bytes.size <= 20)
        assertTrue(result.endsWith(".mp3"))
        // ".mp3" is 4 bytes -> 16 bytes left -> 4 emojis (16 bytes)
        assertEquals("🎵🎵🎵🎵.mp3", result)
    }

    // --- Collision Resolution ---

    @Test
    fun `resolveCollision returns desired name when no collision exists`() {
        val result = engine.resolveCollision("video.mp4", listOf("other.mp4", "clip.mp4"))
        assertEquals("video.mp4", result)
    }

    @Test
    fun `resolveCollision appends incrementing counter before extension`() {
        val existing = listOf("video.mp4", "video (2).mp4", "video (3).mp4")
        val result = engine.resolveCollision("video.mp4", existing)
        assertEquals("video (4).mp4", result)
    }

    @Test
    fun `resolveCollision is case-insensitive by default`() {
        val existing = listOf("Video.MP4")
        val result = engine.resolveCollision("video.mp4", existing)
        assertEquals("video (2).mp4", result)
    }

    @Test
    fun `resolveCollision supports case-sensitive mode`() {
        val existing = listOf("Video.MP4")
        val result = engine.resolveCollision("video.mp4", existing, caseInsensitive = false)
        assertEquals("video.mp4", result)
    }

    @Test
    fun `resolveCollision handles filenames without extension`() {
        val existing = listOf("README", "README (2)")
        val result = engine.resolveCollision("README", existing)
        assertEquals("README (3)", result)
    }

    @Test
    fun `resolveCollision respects maxChars while appending counter and preserving extension`() {
        val base = "a".repeat(16)
        val desired = "$base.mp4" // 20 chars
        val result = engine.resolveCollision(
            desiredName = desired,
            existingNames = listOf(desired),
            maxChars = 20,
            maxBytes = 255
        )
        assertEquals(20, result.length)
        assertTrue(result.endsWith(" (2).mp4"))
    }

    // --- Template Validation ---

    @Test
    fun `validate accepts all built-in presets`() {
        for (preset in TemplatePreset.values()) {
            val result = engine.validate(preset.template)
            assertTrue("Preset ${preset.name} should be valid", result.isValid)
            assertTrue(result.unknownTokens.isEmpty())
            assertTrue(result.syntaxErrors.isEmpty())
        }
    }

    @Test
    fun `validate accepts custom template using all supported tokens`() {
        val template = "{index}_{date}_{platform}_{creator}_{title}_{quality}_{duration}.{ext}"
        val result = engine.validate(template)
        assertTrue(result.isValid)
    }

    @Test
    fun `validate rejects blank template`() {
        val result = engine.validate("   ")
        assertFalse(result.isValid)
        assertTrue(result.syntaxErrors.isNotEmpty())
    }

    @Test
    fun `validate reports unknown tokens in order without duplicates`() {
        val result = engine.validate("{title}_{bitrate}_{unknown}_{bitrate}.{ext}")
        assertFalse(result.isValid)
        assertEquals(listOf("bitrate", "unknown"), result.unknownTokens)
        assertTrue(result.syntaxErrors.isEmpty())
    }

    @Test
    fun `validate reports unclosed, unmatched, nested, empty, and whitespace braces`() {
        assertFalse(engine.validate("{title.{ext}").isValid)
        assertFalse(engine.validate("title}.{ext}").isValid)
        assertFalse(engine.validate("{{title}}.{ext}").isValid)
        assertFalse(engine.validate("{}.{ext}").isValid)
        assertFalse(engine.validate("{my title}.{ext}").isValid)
    }
}
