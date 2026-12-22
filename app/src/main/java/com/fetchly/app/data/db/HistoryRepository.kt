package com.fetchly.app.data.db

import com.fetchly.app.domain.model.DownloadStatus
import com.fetchly.app.domain.model.HistoryEntry
import com.fetchly.app.domain.model.MediaType
import com.fetchly.app.domain.model.Platform
import com.fetchly.app.domain.model.QualityKind
import com.fetchly.app.domain.model.StreamRef
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

/**
 * Domain-facing history: database rows in, [HistoryEntry] out.
 *
 * The signature and its last-known stream URLs are stored separately because
 * they age at different rates — a retry keeps the signature for matching and
 * can refresh the URLs after re-resolving.
 */
class HistoryRepository(private val dao: HistoryDao) {

    fun observeAll(): Flow<List<HistoryEntry>> =
        dao.observeAll().map { rows -> rows.map { it.toDomain() } }

    suspend fun getById(id: String): HistoryEntry? = dao.getById(id)?.toDomain()

    suspend fun upsert(entry: HistoryEntry) = dao.upsert(entry.toEntity())

    /** QUEUED → RUNNING, atomically; false when a cancel (or completion) already won. */
    suspend fun claim(id: String, at: Long): Boolean = dao.claim(id, at) > 0

    /** Terminal/non-terminal worker writes; refused (false) on a CANCELLED row. */
    suspend fun finish(id: String, status: DownloadStatus, message: String?, raw: String?, at: Long): Boolean =
        dao.finish(id, status.name, message, raw, at) > 0

    suspend fun setStatus(id: String, status: DownloadStatus, message: String?, raw: String?, at: Long) =
        dao.setStatus(id, status.name, message, raw, at)

    /** Publishes a completed download; false when the user cancelled mid-verify. */
    suspend fun setCompleted(id: String, uri: String, name: String, path: String, size: Long?, at: Long): Boolean =
        dao.setCompleted(id, uri, name, path, size, at) > 0

    /** QUEUED/RUNNING → CANCELLED; false when nothing was running. */
    suspend fun cancelIfActive(id: String, at: Long): Boolean = dao.cancelIfActive(id, at) > 0

    suspend fun saveProgress(id: String, bytes: Long, total: Long) = dao.saveProgress(id, bytes.coerceAtLeast(0), total.coerceAtLeast(0))

    suspend fun pauseIfActive(id: String, at: Long): Boolean = dao.pauseIfActive(id, at) > 0

    suspend fun delete(id: String) = dao.delete(id)

    suspend fun clear() = dao.clear()

    companion object {
        fun workNameOf(id: String) = "fetchly_$id"
    }
}

internal fun DownloadEntity.toDomain(): HistoryEntry = HistoryEntry(
    id = id,
    title = title,
    uploader = uploader,
    sourceUrl = sourceUrl,
    platform = runCatching { Platform.valueOf(platform) }.getOrDefault(Platform.OTHER),
    mediaType = runCatching { MediaType.valueOf(mediaType) }.getOrDefault(MediaType.VIDEO),
    thumbnailUrl = thumbnailUrl,
    durationSeconds = durationSeconds,
    optionLabel = optionLabel,
    kind = runCatching { QualityKind.valueOf(kind) }.getOrDefault(QualityKind.VIDEO),
    container = container,
    sizeBytes = sizeBytes,
    signature = Signatures.decode(signatureJson, streamUrlsJson),
    status = runCatching { DownloadStatus.valueOf(status) }.getOrDefault(DownloadStatus.FAILED),
    errorMessage = errorMessage,
    errorRaw = errorRaw,
    outputUri = outputUri,
    outputName = outputName,
    outputPath = outputPath,
    createdAt = createdAt,
    updatedAt = updatedAt,
    progressBytes = progressBytes,
    progressTotal = progressTotal,
)

internal fun HistoryEntry.toEntity(): DownloadEntity = DownloadEntity(
    id = id,
    title = title,
    uploader = uploader,
    sourceUrl = sourceUrl,
    platform = platform.name,
    mediaType = mediaType.name,
    thumbnailUrl = thumbnailUrl,
    durationSeconds = durationSeconds,
    optionLabel = optionLabel,
    kind = kind.name,
    container = container,
    sizeBytes = sizeBytes,
    signatureJson = Signatures.encodeSignature(signature),
    streamUrlsJson = Signatures.encodeUrls(signature),
    workName = HistoryRepository.workNameOf(id),
    status = status.name,
    errorMessage = errorMessage,
    errorRaw = errorRaw,
    outputUri = outputUri,
    outputName = outputName,
    outputPath = outputPath,
    createdAt = createdAt,
    updatedAt = updatedAt,
    progressBytes = progressBytes,
    progressTotal = progressTotal,
)

/**
 * org.json codec for the stored stream signature and its last-known URLs.
 *
 * JSON nulls are handled explicitly: `optString` can return the literal
 * "null" for them, and that must never leak into a [StreamRef].
 */
internal object Signatures {

    /** Structural part used for matching — everything but the URL. */
    fun encodeSignature(streams: List<StreamRef>): String {
        val array = JSONArray()
        streams.forEach { stream ->
            array.put(
                JSONObject().apply {
                    put("formatId", stream.formatId)
                    put("ext", stream.ext)
                    put("vcodec", stream.vcodec)
                    put("acodec", stream.acodec)
                    putOpt("height", stream.height)
                    putOpt("abr", stream.abr)
                    putOpt("sizeBytes", stream.sizeBytes)
                    putOpt("protocol", stream.protocol)
                    putOpt("language", stream.language)
                    putOpt("languagePreference", stream.languagePreference)
                    put("sizeIsEstimate", stream.sizeIsEstimate)
                }
            )
        }
        return array.toString()
    }

    /** Last-known URLs stored positionally — a cache that a retry may refresh. */
    fun encodeUrls(streams: List<StreamRef>): String {
        val urls = JSONArray()
        streams.forEach { urls.put(it.url) }
        return urls.toString()
    }

    fun decode(signatureJson: String?, urlsJson: String?): List<StreamRef> {
        val raw = signatureJson?.takeIf { it.isNotBlank() } ?: return emptyList()
        val trimmedUrls = urlsJson?.trim()?.takeIf { it.isNotEmpty() }
        val urlArray = trimmedUrls?.takeIf { it.startsWith("[") }
            ?.let { runCatching { JSONArray(it) }.getOrNull() }
        val urlObject = if (urlArray == null && trimmedUrls != null) {
            runCatching { JSONObject(trimmedUrls) }.getOrNull()
        } else null
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val entry = array.optJSONObject(index) ?: return@mapNotNull null
                val formatId = entry.optString("formatId", "")
                val url = when {
                    urlArray != null -> (urlArray.opt(index) as? String).orEmpty()
                    else -> (urlObject?.opt(formatId) as? String).orEmpty()
                }
                StreamRef(
                    formatId = formatId,
                    url = url,
                    ext = entry.optString("ext", ""),
                    vcodec = entry.optString("vcodec", "none"),
                    acodec = entry.optString("acodec", "none"),
                    height = entry.intOrNull("height"),
                    abr = entry.intOrNull("abr"),
                    sizeBytes = entry.longOrNull("sizeBytes"),
                    protocol = entry.stringOrNull("protocol"),
                    language = entry.stringOrNull("language"),
                    languagePreference = entry.intOrNull("languagePreference"),
                    sizeIsEstimate = entry.optBoolean("sizeIsEstimate", true),
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun JSONObject.intOrNull(key: String): Int? = if (isNull(key)) null else optInt(key)

    private fun JSONObject.longOrNull(key: String): Long? = if (isNull(key)) null else optLong(key)

    private fun JSONObject.stringOrNull(key: String): String? = if (isNull(key)) null else optString(key)
}
