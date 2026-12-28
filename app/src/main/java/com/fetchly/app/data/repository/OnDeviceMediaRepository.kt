package com.fetchly.app.data.repository

import com.fetchly.app.data.direct.DirectProbe
import com.fetchly.app.data.direct.DirectResult
import com.fetchly.app.data.engine.LinkExtractor
import com.fetchly.app.data.engine.MapResult
import com.fetchly.app.data.engine.YtDlpMapper
import com.fetchly.app.domain.model.MediaInfo
import com.fetchly.app.domain.model.MediaType
import com.fetchly.app.domain.model.Platform
import com.fetchly.app.domain.model.QualityKind
import com.fetchly.app.domain.model.QualityOption
import com.fetchly.app.domain.model.StreamRef
import com.fetchly.app.domain.platform.PlatformDetector
import com.fetchly.app.domain.util.Filenames
import com.fetchly.app.domain.util.MimeTypes
import java.net.URI
import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext

/**
 * Routing: YouTube and known social hosts go straight to the engine; DIRECT
 * and OTHER links are probed first (a plain file needs no extractor) and fall
 * through to the engine when the probe doesn't claim them.
 *
 * A failed analysis keeps both the honest sentence and the engine's raw
 * message, so history rows and bug reports retain the truth.
 */
class OnDeviceMediaRepository(
    private val probe: DirectProbe,
    private val engine: LinkExtractor,
) : MediaRepository {

    private class InFlightExtraction(
        val deferred: Deferred<String>,
        var waiters: Int = 0,
    )

    /** Share only overlapping extraction work; extracted stream URLs can expire. */
    private val extractionsLock = Any()
    private val extractions = HashMap<String, InFlightExtraction>()
    private val extractionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override suspend fun analyze(url: String, onStage: (String) -> Unit): ResolveOutcome {
        val platform = PlatformDetector.detect(url)
        if (platform == Platform.DIRECT || platform == Platform.OTHER) {
            onStage("Checking the link…")
            val direct = probe.resolve(url)
            if (direct is DirectResult.File) {
                return ResolveOutcome.Success(directInfo(url, platform, direct))
            }
        }
        return analyzeWithEngine(url, platform, onStage)
    }

    private suspend fun analyzeWithEngine(
        url: String,
        platform: Platform,
        onStage: (String) -> Unit,
    ): ResolveOutcome {
        onStage("Finding the good stuff…")
        return when (val mapped = YtDlpMapper.map(extractCoalesced(url), url, platform)) {
            is MapResult.Ok -> ResolveOutcome.Success(com.fetchly.app.domain.resolve.VideoContainers.apply(mapped.info))
            is MapResult.Fail -> ResolveOutcome.Failed(
                message = ResolveErrors.messageFor(mapped.rawError),
                raw = mapped.rawError,
            )
        }
    }

    /**
     * Coalesces concurrent extractions for the same URL without cancellation
     * contagion: cancelling one caller stops only its own wait, and cancels
     * the shared extraction only when the last waiter leaves.
     */
    private suspend fun extractCoalesced(url: String): String {
        val callerDispatcher = currentCoroutineContext()[ContinuationInterceptor] ?: Dispatchers.IO
        var startedEntry: InFlightExtraction? = null
        val entry = synchronized(extractionsLock) {
            val existing = extractions[url]?.takeIf { !it.deferred.isCancelled }
            if (existing != null) {
                existing.waiters++
                existing
            } else {
                lateinit var created: InFlightExtraction
                val deferred = extractionScope.async(context = callerDispatcher, start = CoroutineStart.LAZY) {
                    try {
                        engine.extract(url)
                    } finally {
                        synchronized(extractionsLock) {
                            if (extractions[url] === created) {
                                extractions.remove(url)
                            }
                        }
                    }
                }
                created = InFlightExtraction(deferred, waiters = 1)
                extractions[url] = created
                startedEntry = created
                created
            }
        }
        startedEntry?.deferred?.start()
        return try {
            entry.deferred.await()
        } finally {
            var jobToCancel: Deferred<String>? = null
            synchronized(extractionsLock) {
                entry.waiters--
                if (entry.waiters == 0 && !entry.deferred.isCompleted) {
                    if (extractions[url] === entry) {
                        extractions.remove(url)
                    }
                    jobToCancel = entry.deferred
                }
            }
            jobToCancel?.cancel()
        }
    }

    private fun directInfo(url: String, platform: Platform, file: DirectResult.File): MediaInfo {
        val baseFilename = file.filename
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
            ?.trim()
        val namedExt = baseFilename
            ?.takeIf { '.' in it }
            ?.substringAfterLast('.')
            ?.lowercase()
            ?.takeIf { SAFE_EXT.matches(it) }
            .orEmpty()
        val normalizedMime = file.mime?.substringBefore(';')?.trim()?.lowercase()
        val mimeExt = extensionForMime(normalizedMime)
        val namedMatchesMime = namedExt.isNotEmpty() && normalizedMime != null &&
            MimeTypes.forContainer(namedExt, audio = normalizedMime.startsWith("audio/")) == normalizedMime
        val ext = when {
            namedMatchesMime -> namedExt
            mimeExt.isNotEmpty() -> mimeExt
            namedExt.isNotEmpty() -> namedExt
            else -> ""
        }
        val protocol = schemeProtocol(file.url) ?: schemeProtocol(url) ?: "https"
        val stream = StreamRef(
            formatId = "direct",
            url = file.url,
            ext = ext,
            vcodec = "none",
            acodec = "none",
            height = null,
            abr = null,
            sizeBytes = file.sizeBytes,
            protocol = protocol,
        )
        val rawStem = baseFilename
            ?.let { name -> if ('.' in name) name.substringBeforeLast('.') else name }
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val title = rawStem?.let { stem ->
            val sanitized = Filenames.sanitize(stem)
            if (sanitized == Filenames.FALLBACK_STEM && stem != Filenames.FALLBACK_STEM) null else sanitized
        } ?: "Direct file"
        val type = mediaTypeFor(normalizedMime, ext)
        return MediaInfo(
            sourceUrl = url,
            platform = platform,
            title = title,
            uploader = null,
            durationSeconds = null,
            thumbnailUrl = file.url.takeIf { type == MediaType.IMAGE },
            mediaType = type,
            options = listOf(
                QualityOption(
                    id = "file",
                    label = "File",
                    kind = QualityKind.FILE,
                    container = ext.ifEmpty { "bin" },
                    streams = listOf(stream),
                    needsMerge = false,
                    sizeBytes = file.sizeBytes,
                )
            ),
        )
    }

    private fun schemeProtocol(rawUrl: String): String? =
        runCatching { URI(rawUrl).scheme?.lowercase() }
            .getOrNull()
            ?.takeIf { it == "http" || it == "https" }

    private fun mediaTypeFor(mime: String?, ext: String): MediaType = when {
        mime?.startsWith("video/") == true -> MediaType.VIDEO
        mime?.startsWith("audio/") == true -> MediaType.AUDIO
        mime?.startsWith("image/") == true -> MediaType.IMAGE
        ext in IMAGE_EXTS -> MediaType.IMAGE
        ext in AUDIO_EXTS -> MediaType.AUDIO
        else -> MediaType.VIDEO
    }

    private fun extensionForMime(mime: String?): String = when (mime) {
        "video/mp4" -> "mp4"
        "video/webm" -> "webm"
        "video/x-matroska" -> "mkv"
        "video/quicktime" -> "mov"
        "audio/mp4" -> "m4a"
        "audio/webm" -> "webm"
        "audio/mpeg" -> "mp3"
        "audio/aac" -> "aac"
        "audio/ogg" -> "ogg"
        "audio/wav" -> "wav"
        "audio/flac" -> "flac"
        "image/jpeg" -> "jpg"
        "image/png" -> "png"
        "image/gif" -> "gif"
        "image/webp" -> "webp"
        else -> ""
    }

    private companion object {
        val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "gif", "webp")
        val AUDIO_EXTS = setOf("mp3", "m4a", "aac", "ogg", "opus", "wav", "flac")
        val SAFE_EXT = Regex("[a-z0-9]{1,10}")
    }
}
