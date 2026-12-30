package com.fetchly.app.data.db

import com.fetchly.app.data.download.TempFiles
import com.fetchly.app.domain.model.DownloadStatus
import com.fetchly.app.domain.model.HistoryEntry
import com.fetchly.app.domain.model.MediaType
import com.fetchly.app.domain.model.Platform
import com.fetchly.app.domain.model.QualityKind
import com.fetchly.app.domain.model.StreamRef
import com.fetchly.app.domain.util.Filenames
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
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

    // The queue is lazy. A clear during startup must survive until it supplies the directory/cleaner.
    private val pendingCleanup = mutableSetOf<String>()
    private val pendingUriCleanup = mutableSetOf<String>()
    private var scratchDirectory: File? = null
    private var pendingUriCleaner: ((String) -> Boolean)? = null

    internal fun attachScratchDirectory(dir: File) {
        val pending = synchronized(pendingCleanup) {
            scratchDirectory = dir
            pendingCleanup.toList().also { pendingCleanup.clear() }
        }
        pending.forEach { TempFiles.deleteFor(dir, Filenames.tempPrefix(it)) }
    }

    internal fun attachPendingUriCleaner(cleaner: (String) -> Boolean) {
        val pending = synchronized(pendingUriCleanup) {
            pendingUriCleaner = cleaner
            pendingUriCleanup.toList().also { pendingUriCleanup.clear() }
        }
        pending.forEach { uri -> runCatching { cleaner(uri) } }
    }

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

    /** Durably records a MediaStore IS_PENDING URI before writing/finalizing; false if no longer active. */
    suspend fun setPendingUri(id: String, uri: String, at: Long): Boolean =
        dao.setPendingUri(id, uri, at) > 0

    /** Clears a previously tracked pending MediaStore URI once deleted or missing. */
    suspend fun clearPendingUri(id: String, uri: String, at: Long): Boolean =
        dao.clearPendingUri(id, uri, at) > 0

    /** Removes orphaned pending MediaStore URIs left behind on terminal rows after process death. */
    suspend fun sweepOrphanedPending(
        deleteUri: (String) -> Boolean,
        now: () -> Long = System::currentTimeMillis,
    ): Int = withContext(NonCancellable + Dispatchers.IO) {
        var cleaned = 0
        for (row in dao.listOrphanedPending()) {
            val uri = row.pendingUri ?: continue
            val deletedOrGone = runCatching { deleteUri(uri) }.isSuccess
            if (deletedOrGone) {
                dao.clearPendingUri(row.id, uri, now())
                cleaned++
            }
        }
        cleaned
    }

    /** QUEUED/RUNNING → CANCELLED; false when nothing was running. */
    suspend fun cancelIfActive(id: String, at: Long): Boolean = dao.cancelIfActive(id, at) > 0

    suspend fun saveProgress(id: String, bytes: Long, total: Long) = dao.saveProgress(id, bytes.coerceAtLeast(0), total.coerceAtLeast(0))

    suspend fun pauseIfActive(id: String, at: Long): Boolean = dao.pauseIfActive(id, at) > 0

    suspend fun delete(id: String) = dao.delete(id)

    internal suspend fun claimForDeletion(id: String): HistoryEntry? =
        dao.claimForDeletion(id, System.currentTimeMillis())?.toDomain()

    suspend fun clear(): Unit = withContext(NonCancellable + Dispatchers.IO) {
        val cleared = dao.clearAndReturnCleared()
        val ids = cleared.map { it.id }
        val uris = cleared.mapNotNull { it.pendingUri }
        val dir = synchronized(pendingCleanup) {
            scratchDirectory.also { if (it == null) pendingCleanup.addAll(ids) }
        }
        if (dir != null) {
            ids.forEach { TempFiles.deleteFor(dir, Filenames.tempPrefix(it)) }
        }
        if (uris.isNotEmpty()) {
            val cleaner = synchronized(pendingUriCleanup) {
                pendingUriCleaner.also { if (it == null) pendingUriCleanup.addAll(uris) }
            }
            if (cleaner != null) {
                uris.forEach { uri -> runCatching { cleaner(uri) } }
            }
        }
    }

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
    pendingUri = pendingUri,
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
    pendingUri = pendingUri,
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

    /** Keep unique IDs order-independent and repeated IDs in occurrence order. */
    fun encodeUrls(streams: List<StreamRef>): String {
        val urls = JSONObject()
        streams.groupBy({ it.formatId }, { it.url }).forEach { (formatId, values) ->
            urls.put(formatId, values.singleOrNull() ?: JSONArray(values))
        }
        return urls.toString()
    }

    fun decode(signatureJson: String?, urlsJson: String?): List<StreamRef> {
        val raw = signatureJson?.takeIf { it.isNotBlank() } ?: return emptyList()
        val urls = urlsJson?.takeIf { it.isNotBlank() }
            ?.let { runCatching { JSONObject(it) }.getOrNull() }
        val occurrences = mutableMapOf<String, Int>()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val entry = array.optJSONObject(index) ?: return@mapNotNull null
                val formatId = entry.optString("formatId", "")
                val url = when (val value = urls?.opt(formatId)) {
                    is String -> value // Includes legacy maps, even for repeated IDs.
                    is JSONArray -> {
                        val occurrence = occurrences[formatId] ?: 0
                        occurrences[formatId] = occurrence + 1
                        value.opt(occurrence) as? String
                    }
                    else -> null
                }
                StreamRef(
                    formatId = formatId,
                    url = url.orEmpty(),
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
