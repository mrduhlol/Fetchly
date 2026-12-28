package com.fetchly.app.data.engine

import com.fetchly.app.domain.model.MediaInfo
import com.fetchly.app.domain.model.MediaType
import com.fetchly.app.domain.model.Platform
import com.fetchly.app.domain.model.QualityKind
import com.fetchly.app.domain.model.QualityOption
import com.fetchly.app.domain.model.StreamRef
import org.json.JSONObject

sealed interface MapResult {
    data class Ok(val info: MediaInfo) : MapResult
    data class Fail(val rawError: String) : MapResult
}

/**
 * Pure translation from yt-dlp's extract JSON (see fetchly_yt.py) into
 * [MediaInfo]. The pairing rules here are the spec of record:
 *
 * - Keep one preferred stream per real output container at each height.
 *   Confirmed muxed streams rank first, then unknown audio, then split;
 *   within that avc1 > vp9 > av01; preserve alternatives.
 * - Best audio: mp4a/aac > opus > vorbis > other, then higher abr. Keep one
 *   standalone audio choice per available container.
 * - Pair confirmed video-only/unknown-audio streams with known audio when
 *   available. Unknown embedded audio is not advertised as confirmed silence.
 * - Safe merged output is mp4 for AVC/AAC, otherwise mkv. Compatible muxed
 *   WebM and unknown-codec single streams retain their original container.
 * - Sizes are summed only when every stream's size is known — never invented.
 * - No video at all: one stream (plain file) or images degrade to a single
 *   FILE option so best-effort links still offer something honest.
 */
object YtDlpMapper {

    private const val MAX_ENTRIES = 50
    private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp", "gif")
    private val AUDIO_EXTS = setOf("mp3", "m4a", "aac", "ogg", "opus", "wav", "flac")

    fun map(json: String, sourceUrl: String, platform: Platform): MapResult {
        val root = runCatching { JSONObject(json) }.getOrNull()
            ?: return MapResult.Fail("The engine returned unreadable data.")
        if (!root.optBoolean("ok", false)) {
            return MapResult.Fail(
                root.str("error") ?: "yt-dlp reported a failure without a message."
            )
        }
        return mapObject(root, sourceUrl, platform, includeItems = true)
    }

    private fun mapObject(
        root: JSONObject,
        sourceUrl: String,
        platform: Platform,
        includeItems: Boolean,
    ): MapResult {
        val formats = readFormats(root)
        val videos = formats.filter { it.vcodec != "none" && (it.height ?: 0) > 0 }
        val audios = formats.filter { it.acodec != "none" && it.vcodec == "none" }
        val isYoutubeMusic = runCatching {
            java.net.URI(sourceUrl).host.equals("music.youtube.com", ignoreCase = true)
        }.getOrDefault(false)
        val images = formats.filter {
            it.ext in IMAGE_EXTS && it.vcodec == "none" && it.acodec == "none"
        }
        val bestAudio = audios.sortedWith(AUDIO_RANK).firstOrNull()
            ?: formats.filter { it.acodec != "none" && it.acodec != "unknown" }.sortedWith(AUDIO_RANK).firstOrNull()

        val options = mutableListOf<QualityOption>()
        if (includeItems && platform == Platform.TWITTER) {
            val entries = root.optJSONArray("entries")
            if (entries != null && entries.length() > 1) {
                val chosen = (0 until minOf(entries.length(), MAX_ENTRIES)).mapNotNull { index ->
                    val entry = entries.optJSONObject(index) ?: return@mapNotNull null
                    val entryFormats = readFormats(entry)
                    val video = entryFormats.filter { it.vcodec != "none" }
                        .sortedWith(VIDEO_RANK).firstOrNull()
                    val image = entryFormats.filter { it.ext in IMAGE_EXTS && it.vcodec == "none" && it.acodec == "none" }
                        .sortedWith(compareByDescending<StreamRef> { it.sizeBytes ?: 0L }).firstOrNull()
                    video?.let { it.copy(formatId = "x-entry-${index + 1}::${it.formatId}") }
                        ?: image?.copy(formatId = "direct")
                }
                if (chosen.size > 1) {
                    val size = chosen.mapNotNull { it.sizeBytes }.takeIf { it.size == chosen.size }?.sum()
                    options += QualityOption(
                        id = "bulk-zip", label = "Bulk ZIP", kind = QualityKind.FILE,
                        container = "zip", streams = chosen, needsMerge = false, sizeBytes = size,
                    )
                }
            }
        }
        val bestByHeight = if (isYoutubeMusic) emptyMap() else videos.groupBy { it.height!! }
        for ((height, group) in bestByHeight.entries.sortedByDescending { it.key }) {
            options += videoOptions(group, bestAudio, "v$height", "${height}p")
        }

        var degradedType: MediaType? = null
        if (!isYoutubeMusic && videos.isEmpty()) {
            val fallbackVideos = videoOptions(
                formats.filter { it.vcodec != "none" && (it.height ?: 0) <= 0 },
                bestAudio, "video", "Video",
            )
            when {
                fallbackVideos.isNotEmpty() -> options += fallbackVideos
                images.isNotEmpty() -> {
                    degradedType = MediaType.IMAGE
                    options += fileOption(images.first(), label = "Image")
                }
                formats.size == 1 && bestAudio == null -> {
                    val single = formats.first()
                    degradedType = if (single.ext in AUDIO_EXTS) MediaType.AUDIO else MediaType.VIDEO
                    options += fileOption(single, label = "File")
                }
                else -> Unit
            }
        }

        // The standalone audio option rides along with any video option —
        // including the heightless fallback above — but never next to a
        // degraded file/image option (that *is* the stream already).
        val hasDegradedFile = options.any { it.kind != QualityKind.VIDEO }
        if (bestAudio != null && (isYoutubeMusic || platform != Platform.PINTEREST) &&
            (isYoutubeMusic || videos.isNotEmpty() || !hasDegradedFile)) {
            val duration = root.intOrNull("duration")?.takeIf { it > 0 }
            val audioTracks = audios.sortedWith(AUDIO_RANK)
                .distinctBy { it.language?.lowercase() }
                .ifEmpty { listOf(bestAudio) }
            val multiLanguage = audioTracks.mapNotNull { it.language?.lowercase() }.distinct().size > 1
            audioTracks.forEachIndexed { index, audio ->
                val langSuffix = if (multiLanguage) audio.language?.let { " · $it" }.orEmpty() else ""
                for (kbps in listOf(96, 128, 256, 320)) {
                    options += QualityOption(
                        id = "audio-mp3-$kbps" + if (index == 0) "" else "-$index",
                        label = "$kbps kb/s$langSuffix", kind = QualityKind.AUDIO,
                        container = "mp3", streams = listOf(audio), needsMerge = true,
                        sizeBytes = duration?.let { kbps * 1000L / 8 * it },
                    )
                }
            }
        } else if (options.isEmpty()) {
            return MapResult.Fail("yt-dlp returned no usable streams for this link.")
        }
        if (options.isEmpty()) return MapResult.Fail("yt-dlp returned no usable streams for this link.")

        val mediaType = when {
            options.any { it.kind == QualityKind.VIDEO } -> MediaType.VIDEO
            options.any { it.kind == QualityKind.AUDIO } -> MediaType.AUDIO
            degradedType != null -> requireNotNull(degradedType)
            else -> MediaType.VIDEO
        }

        val items = if (!includeItems) emptyList() else root.optJSONArray("entries")?.let { entries ->
            (0 until minOf(entries.length(), MAX_ENTRIES)).mapNotNull { index ->
                val entry = entries.optJSONObject(index) ?: return@mapNotNull null
                val child = (mapObject(entry, sourceUrl, platform, includeItems = false) as? MapResult.Ok)?.info
                    ?: return@mapNotNull null
                if (child.mediaType == MediaType.IMAGE) {
                    val stream = child.options.firstOrNull()?.streams?.firstOrNull()
                        ?: return@mapNotNull null
                    child.copy(
                        sourceUrl = stream.url,
                        platform = Platform.DIRECT,
                        title = "${root.str("title") ?: "Post"} · ${index + 1}",
                        thumbnailUrl = child.thumbnailUrl ?: stream.url,
                    )
                } else {
                    child.copy(
                        title = "${child.title} · ${index + 1}",
                        options = child.options.map { option ->
                            option.copy(
                                streams = option.streams.map { stream ->
                                    stream.copy(formatId = "x-entry-${index + 1}::${stream.formatId}")
                                }
                            )
                        },
                    )
                }
            }
        }.orEmpty()

        return MapResult.Ok(
            MediaInfo(
                sourceUrl = sourceUrl,
                platform = platform,
                title = root.str("title") ?: "Untitled",
                uploader = root.str("uploader"),
                durationSeconds = root.intOrNull("duration")?.takeIf { it > 0 },
                thumbnailUrl = root.str("thumbnail"),
                mediaType = mediaType,
                options = options,
                width = root.intOrNull("width")?.takeIf { it > 0 },
                height = root.intOrNull("height")?.takeIf { it > 0 },
                items = items,
            )
        )
    }

    // ------------------------------------------------------------ options

    private fun audioOption(audio: StreamRef) = QualityOption(
        id = "audio",
        label = audio.language?.let { "Audio · $it" } ?: "Audio",
        kind = QualityKind.AUDIO,
        container = audioContainer(audio.ext),
        streams = listOf(audio),
        needsMerge = false,
        sizeBytes = sumKnownSizes(listOf(audio)),
    )

    /** One real output container per quality; no transcoding choices are invented. */
    private fun videoOptions(
        candidates: List<StreamRef>,
        bestAudio: StreamRef?,
        baseId: String,
        label: String,
    ): List<QualityOption> = candidates.sortedWith(VIDEO_RANK)
        .map { video ->
            val muxed = video.acodec != "none" &&
                (video.acodec != "unknown" || bestAudio == null)
            val audio = if (muxed) null else bestAudio
            val streams = if (muxed) listOf(video) else listOfNotNull(video, audio)
            val hasAudio = muxed || audio != null
            val effectiveAudioCodec = if (muxed) video.acodec else audio?.acodec
            val originalContainer = streams.size == 1 && (
                video.vcodec == "unknown" || video.acodec == "unknown" ||
                    (video.ext == "webm" &&
                        (video.vcodec.startsWith("vp9") || video.vcodec.startsWith("vp09") || video.vcodec.startsWith("av01") || video.vcodec.startsWith("vp8")) &&
                        (effectiveAudioCodec == null || effectiveAudioCodec == "none" || effectiveAudioCodec.startsWith("opus") || effectiveAudioCodec.startsWith("vorbis"))))
            QualityOption(
                id = baseId,
                label = if (hasAudio) label else "$label (no audio)",
                kind = QualityKind.VIDEO,
                container = if (originalContainer) video.ext else videoContainer(video.vcodec, effectiveAudioCodec),
                streams = streams,
                needsMerge = streams.size > 1,
                sizeBytes = sumKnownSizes(streams),
            )
        }
        .distinctBy { it.container }
        .mapIndexed { index, option ->
            option.copy(id = if (index == 0) baseId else "$baseId-${option.container}")
        }

    private fun fileOption(stream: StreamRef, label: String) = QualityOption(
        id = "file",
        label = label,
        kind = QualityKind.FILE,
        container = stream.ext,
        streams = listOf(stream),
        needsMerge = false,
        sizeBytes = sumKnownSizes(listOf(stream)),
    )

    private fun videoContainer(videoCodec: String, audioCodec: String?): String {
        val videoIsMp4 = videoCodec.startsWith("avc")
        val audioIsMp4 = audioCodec == null ||
            audioCodec.startsWith("mp4a") || audioCodec.startsWith("aac")
        return if (videoIsMp4 && audioIsMp4) "mp4" else "mkv"
    }

    private fun audioContainer(ext: String): String = when (ext) {
        "m4a", "mp4" -> "m4a"
        else -> ext
    }

    private fun sumKnownSizes(streams: List<StreamRef>): Long? {
        if (streams.isEmpty()) return null
        var total = 0L
        for (stream in streams) {
            val size = stream.sizeBytes ?: return null
            total += size
        }
        return total
    }

    private fun audioPresenceRank(acodec: String): Int = when (acodec) {
        "none" -> 2
        "unknown" -> 1
        else -> 0 // confirmed muxed audio
    }

    private val VIDEO_RANK = compareBy<StreamRef> { audioPresenceRank(it.acodec) }
        .thenBy { videoCodecRank(it.vcodec) }
        .thenByDescending { it.sizeBytes ?: 0L }

    private val AUDIO_RANK = compareByDescending<StreamRef> { it.languagePreference ?: -1 }
        .thenBy { audioCodecRank(it.acodec) }
        .thenByDescending { it.abr ?: 0 }
        .thenByDescending { it.sizeBytes ?: 0L }

    private fun videoCodecRank(codec: String): Int = when {
        codec.startsWith("avc") -> 0
        codec.startsWith("vp9") || codec.startsWith("vp09") -> 1
        codec.startsWith("av01") -> 2
        else -> 3
    }

    private fun audioCodecRank(codec: String): Int = when {
        codec.startsWith("mp4a") || codec.startsWith("aac") -> 0
        codec.startsWith("opus") -> 1
        codec.startsWith("vorbis") -> 2
        else -> 3
    }

    // ------------------------------------------------------------ parsing

    private fun readFormats(root: JSONObject): List<StreamRef> {
        val array = root.optJSONArray("formats") ?: return emptyList()
        val out = ArrayList<StreamRef>(array.length())
        for (i in 0 until array.length()) {
            val f = array.optJSONObject(i) ?: continue
            val url = f.str("url") ?: continue
            val ext = f.str("ext")?.lowercase() ?: continue
            if (ext == "mhtml") continue // storyboards are not media
            val exactSize = f.longOrNull("filesize")
            val approxSize = f.longOrNull("filesize_approx")
            out += StreamRef(
                formatId = f.str("id").orEmpty(),
                url = url,
                ext = ext,
                vcodec = f.str("vcodec")?.lowercase() ?: "none",
                acodec = f.str("acodec")?.lowercase() ?: "none",
                height = f.intOrNull("height")?.takeIf { it > 0 },
                abr = f.doubleOrNull("abr")?.takeIf { it.isFinite() && it > 0 }?.toInt(),
                sizeBytes = exactSize ?: approxSize,
                protocol = f.str("protocol"),
                language = f.str("language"),
                languagePreference = f.intOrNull("language_preference"),
                sizeIsEstimate = exactSize == null && approxSize != null,
            )
        }
        return out
    }

    private fun JSONObject.str(key: String): String? {
        val value = opt(key) ?: return null
        if (value === JSONObject.NULL) return null
        val text = value.toString().trim()
        return text.ifEmpty { null }
    }

    private fun JSONObject.intOrNull(key: String): Int? =
        (opt(key) as? Number)?.toInt()

    private fun JSONObject.doubleOrNull(key: String): Double? =
        (opt(key) as? Number)?.toDouble()

    private fun JSONObject.longOrNull(key: String): Long? =
        (opt(key) as? Number)?.toLong()?.takeIf { it > 0 }
            ?: str(key)?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }?.toLong()?.takeIf { it > 0 }
}
