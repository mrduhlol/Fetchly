package com.fetchly.app.domain.postproc

import com.fetchly.app.ui.components.clip.ClipRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipExportCommandBuilderTest {

    @Test
    fun buildsMp3MetadataArgsWithAlbumArt() {
        val args = ClipExportCommandBuilder.buildAudioMetadataArgs(
            inputPath = "/tmp/in.mp3",
            outputPath = "/tmp/out.mp3",
            config = AudioMetadataConfig(
                title = "Apollo Overture",
                artist = "Fetchly Ensemble",
                album = "Marble Theatre",
                date = "2026",
                albumArtPath = "/tmp/cover.jpg",
                container = AudioContainer.MP3,
            ),
        )

        assertEquals("-y", args.first())
        assertEquals("/tmp/out.mp3", args.last())
        assertTrue(args.contains("/tmp/cover.jpg"))
        assertTrue(args.contains("attached_pic"))
        assertTrue(args.contains("-id3v2_version"))
        assertTrue(args.contains("title=Apollo Overture"))
        assertTrue(args.contains("artist=Fetchly Ensemble"))
        assertTrue(args.contains("album=Marble Theatre"))
        assertTrue(args.contains("date=2026"))
    }

    @Test
    fun buildsM4aMetadataArgsWithoutAlbumArt() {
        val args = ClipExportCommandBuilder.buildAudioMetadataArgs(
            inputPath = "/tmp/in.m4a",
            outputPath = "/tmp/out.m4a",
            config = AudioMetadataConfig(
                title = "Track One",
                artist = "Artist",
                date = "2026-12-24",
                container = AudioContainer.M4A,
            ),
        )

        assertFalse(args.contains("-id3v2_version"))
        assertFalse(args.contains("attached_pic"))
        assertTrue(args.contains("title=Track One"))
        assertTrue(args.contains("artist=Artist"))
        assertTrue(args.contains("date=2026-12-24"))
        assertEquals("/tmp/out.m4a", args.last())
    }

    @Test
    fun buildsGifExportCommandWithPaletteFilter() {
        val range = ClipRange(startSec = 15, endSec = 25, totalDurationSec = 120)
        val args = ClipExportCommandBuilder.buildClipExportArgs(
            inputPath = "/tmp/video.mp4",
            outputPath = "/tmp/clip.gif",
            range = range,
            config = ClipExportConfig(
                format = ClipExportFormat.GIF,
                fps = 12,
                maxWidthPx = 480,
                loopForever = true,
            ),
        )

        assertEquals(listOf("-y", "-ss", "15", "-t", "10", "-i", "/tmp/video.mp4"), args.take(7))
        assertTrue(args.contains("-filter_complex"))
        assertTrue(args.any { it.contains("fps=12,scale=480:-1:flags=lanczos") && it.contains("palettegen") })
        assertTrue(args.contains("-loop"))
        assertEquals("0", args[args.indexOf("-loop") + 1])
        assertEquals("/tmp/clip.gif", args.last())
    }

    @Test
    fun buildsAnimatedWebpExportCommandWithClampedOptions() {
        val range = ClipRange(startSec = 5, endSec = 13, totalDurationSec = 60)
        val args = ClipExportCommandBuilder.buildClipExportArgs(
            inputPath = "/tmp/video.mp4",
            outputPath = "/tmp/clip.webp",
            range = range,
            config = ClipExportConfig(
                format = ClipExportFormat.WEBP,
                fps = 60,          // clamped to 30
                maxWidthPx = 50,   // clamped to 120
                loopForever = false,
                webpQuality = 120, // clamped to 100
            ),
        )

        assertTrue(args.contains("libwebp"))
        assertTrue(args.any { it == "fps=30,scale=120:-1:flags=lanczos" })
        assertEquals("100", args[args.indexOf("-q:v") + 1])
        assertEquals("1", args[args.indexOf("-loop") + 1])
        assertEquals("/tmp/clip.webp", args.last())
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsZeroDurationClipExport() {
        val emptyRange = ClipRange(startSec = 10, endSec = 10, totalDurationSec = 60)
        ClipExportCommandBuilder.buildClipExportArgs(
            inputPath = "/tmp/video.mp4",
            outputPath = "/tmp/clip.gif",
            range = emptyRange,
        )
    }
}
