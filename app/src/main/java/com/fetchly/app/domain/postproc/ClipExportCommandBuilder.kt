package com.fetchly.app.domain.postproc

import com.fetchly.app.ui.components.clip.ClipRange

/**
 * Supported audio container formats for ID3/metadata and album-art embedding.
 */
enum class AudioContainer(val extension: String) {
    MP3("mp3"),
    M4A("m4a"),
}

/**
 * Metadata and cover-art configuration for post-processing downloaded audio files.
 */
data class AudioMetadataConfig(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val date: String? = null,
    val albumArtPath: String? = null,
    val container: AudioContainer = AudioContainer.MP3,
) {
    val hasAlbumArt: Boolean
        get() = !albumArtPath.isNullOrBlank()

    val hasAnyMetadata: Boolean
        get() = !title.isNullOrBlank() ||
            !artist.isNullOrBlank() ||
            !album.isNullOrBlank() ||
            !date.isNullOrBlank() ||
            hasAlbumArt
}

/**
 * Animated clip export formats supported by [ClipExportCommandBuilder].
 */
enum class ClipExportFormat(val label: String, val extension: String) {
    GIF("GIF", "gif"),
    WEBP("Animated WebP", "webp"),
}

/**
 * Configuration for exporting a [ClipRange] to GIF or animated WebP.
 */
data class ClipExportConfig(
    val format: ClipExportFormat = ClipExportFormat.GIF,
    val fps: Int = 15,
    val maxWidthPx: Int = 480,
    val loopForever: Boolean = true,
    val webpQuality: Int = 75,
) {
    val clampedFps: Int
        get() = fps.coerceIn(1, 30)

    val clampedMaxWidthPx: Int
        get() = maxWidthPx.coerceIn(120, 1920)

    val clampedWebpQuality: Int
        get() = webpQuality.coerceIn(1, 100)
}

/**
 * Builds FFmpeg argument lists for audio metadata/album-art embedding and animated clip exports.
 */
object ClipExportCommandBuilder {

    /**
     * Builds FFmpeg arguments to embed ID3/MP4 tags (title, artist, album, date) and optional
     * album art into an MP3 or M4A file without re-encoding the audio stream.
     */
    fun buildAudioMetadataArgs(
        inputPath: String,
        outputPath: String,
        config: AudioMetadataConfig,
    ): List<String> {
        require(inputPath.isNotBlank()) { "inputPath must not be blank" }
        require(outputPath.isNotBlank()) { "outputPath must not be blank" }

        val args = mutableListOf("-y", "-i", inputPath)

        val artPath = config.albumArtPath?.takeIf { it.isNotBlank() }
        if (artPath != null) {
            args += listOf(
                "-i", artPath,
                "-map", "0:a",
                "-map", "1:v",
                "-c:a", "copy",
                "-c:v", "mjpeg",
                "-disposition:v:0", "attached_pic",
            )
            when (config.container) {
                AudioContainer.MP3 -> {
                    args += listOf(
                        "-id3v2_version", "3",
                        "-metadata:s:v", "title=Album cover",
                        "-metadata:s:v", "comment=Cover (front)",
                    )
                }
                AudioContainer.M4A -> {
                    args += listOf("-movflags", "+faststart")
                }
            }
        } else {
            args += listOf(
                "-map", "0:a",
                "-c:a", "copy",
            )
            if (config.container == AudioContainer.MP3) {
                args += listOf("-id3v2_version", "3")
            }
        }

        config.title?.takeIf { it.isNotBlank() }?.let {
            args += listOf("-metadata", "title=$it")
        }
        config.artist?.takeIf { it.isNotBlank() }?.let {
            args += listOf("-metadata", "artist=$it")
        }
        config.album?.takeIf { it.isNotBlank() }?.let {
            args += listOf("-metadata", "album=$it")
        }
        config.date?.takeIf { it.isNotBlank() }?.let {
            args += listOf("-metadata", "date=$it")
        }

        args += outputPath
        return args
    }

    /**
     * Builds FFmpeg arguments to export [range] from [inputPath] as a GIF or animated WebP.
     */
    fun buildClipExportArgs(
        inputPath: String,
        outputPath: String,
        range: ClipRange,
        config: ClipExportConfig = ClipExportConfig(),
    ): List<String> {
        require(inputPath.isNotBlank()) { "inputPath must not be blank" }
        require(outputPath.isNotBlank()) { "outputPath must not be blank" }
        require(range.durationSec > 0L) {
            "ClipRange duration must be > 0s, was ${range.durationSec}s"
        }

        val fps = config.clampedFps
        val width = config.clampedMaxWidthPx
        val loopArg = if (config.loopForever) "0" else "1"

        val args = mutableListOf(
            "-y",
            "-ss", range.startSec.toString(),
            "-t", range.durationSec.toString(),
            "-i", inputPath,
        )

        when (config.format) {
            ClipExportFormat.GIF -> {
                val filterComplex =
                    "fps=$fps,scale=$width:-1:flags=lanczos,split[s0][s1];[s0]palettegen[p];[s1][p]paletteuse"
                args += listOf(
                    "-filter_complex", filterComplex,
                    "-loop", loopArg,
                )
            }
            ClipExportFormat.WEBP -> {
                args += listOf(
                    "-vf", "fps=$fps,scale=$width:-1:flags=lanczos",
                    "-vcodec", "libwebp",
                    "-lossless", "0",
                    "-compression_level", "4",
                    "-q:v", config.clampedWebpQuality.toString(),
                    "-loop", loopArg,
                    "-an",
                    "-vsync", "0",
                )
            }
        }

        args += outputPath
        return args
    }
}
