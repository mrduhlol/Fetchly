package com.fetchly.app.data.download

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.fetchly.app.domain.model.MediaType
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

sealed interface PublishResult {
    data class Ok(val uri: String, val displayName: String) : PublishResult
    data class Failed(val raw: String) : PublishResult
}

internal enum class PublishedEntryState {
    /** Row exists with IS_PENDING = 1 (or empty/corrupt unfinalized placeholder). */
    PENDING,
    /** Row exists with IS_PENDING = 0 and readable non-empty content. */
    FINALIZED,
    /** Row no longer exists in MediaStore. */
    MISSING,
}

internal data class PublishedMetadata(
    val state: PublishedEntryState,
    val displayName: String? = null,
    val sizeBytes: Long? = null,
)

/**
 * Low-level MediaStore publication operations so crash-boundary persistence
 * and reconciliation can be verified deterministically without Android runtime.
 */
internal interface MediaPublishStore {
    fun createPending(displayName: String, mime: String, mediaType: MediaType): String?
    fun writePending(uri: String, file: File)
    fun finalizePending(uri: String, fallbackName: String): PublishResult.Ok
    fun inspect(uri: String): PublishedMetadata
    fun delete(uri: String, reportFailure: Boolean = false): Boolean
}

/**
 * Copies a finished download into the shared media library, one folder per
 * kind: `Movies/Fetchly`, `Music/Fetchly`, `Pictures/Fetchly`.
 *
 * Written with the IS_PENDING handshake (API 29+): the row is invisible until
 * the bytes are fully in place, and a failed copy removes its own pending row
 * instead of leaving a zero-byte ghost in the user's gallery.
 */
object MediaStorePublisher {

    internal fun asStore(context: Context): MediaPublishStore = object : MediaPublishStore {
        private val resolver = context.contentResolver

        override fun createPending(displayName: String, mime: String, mediaType: MediaType): String? {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    if (mime == "application/zip") "Download/Fetchly" else relativeDir(mediaType),
                )
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val target = if (mime == "application/zip") {
                MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            } else {
                collection(mediaType)
            }
            return runCatching { resolver.insert(target, values)?.toString() }.getOrNull()
        }

        override fun writePending(uri: String, file: File) {
            resolver.openOutputStream(Uri.parse(uri))?.use { out ->
                file.inputStream().use { input -> input.copyTo(out) }
            } ?: throw IOException("the media library refused to open the file for writing")
        }

        override fun finalizePending(uri: String, fallbackName: String): PublishResult.Ok {
            val parsed = Uri.parse(uri)
            val updated = resolver.update(
                parsed,
                ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                null,
                null,
            )
            if (updated <= 0) throw IOException("the media library could not finalize the file")
            val actualName = runCatching {
                resolver.query(parsed, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
            }.getOrNull() ?: fallbackName
            return PublishResult.Ok(uri, actualName)
        }

        override fun inspect(uri: String): PublishedMetadata {
            val parsed = Uri.parse(uri)
            val queried = runCatching {
                resolver.query(
                    parsed,
                    arrayOf(
                        MediaStore.MediaColumns.IS_PENDING,
                        MediaStore.MediaColumns.DISPLAY_NAME,
                        MediaStore.MediaColumns.SIZE,
                    ),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (!cursor.moveToFirst()) return@use null
                    val pending = if (cursor.isNull(0)) 0 else cursor.getInt(0)
                    val name = if (cursor.isNull(1)) null else cursor.getString(1)
                    val size = if (cursor.isNull(2)) null else cursor.getLong(2)
                    Triple(pending, name, size)
                }
            }.getOrNull() ?: return PublishedMetadata(PublishedEntryState.MISSING)

            val (pending, name, queriedSize) = queried
            if (pending != 0) {
                return PublishedMetadata(
                    state = PublishedEntryState.PENDING,
                    displayName = name,
                    sizeBytes = queriedSize?.takeIf { it > 0 },
                )
            }
            val fdSize = try {
                resolver.openFileDescriptor(parsed, "r")?.use { it.statSize }
                    ?: return PublishedMetadata(PublishedEntryState.MISSING)
            } catch (_: FileNotFoundException) {
                return PublishedMetadata(PublishedEntryState.MISSING)
            } catch (_: Exception) {
                return PublishedMetadata(PublishedEntryState.MISSING)
            }
            val effectiveSize = queriedSize?.takeIf { it > 0 } ?: fdSize.takeIf { it > 0 }
            if (effectiveSize == null || effectiveSize <= 0L) {
                return PublishedMetadata(
                    state = PublishedEntryState.PENDING,
                    displayName = name,
                    sizeBytes = 0L,
                )
            }
            return PublishedMetadata(
                state = PublishedEntryState.FINALIZED,
                displayName = name,
                sizeBytes = effectiveSize,
            )
        }

        override fun delete(uri: String, reportFailure: Boolean): Boolean =
            MediaStorePublisher.delete(context, uri, reportFailure)
    }

    fun publish(
        context: Context,
        file: File,
        displayName: String,
        mime: String,
        mediaType: MediaType,
    ): PublishResult {
        val store = asStore(context)
        val uri = store.createPending(displayName, mime, mediaType)
            ?: return PublishResult.Failed("the media library refused to create the file")
        return try {
            store.writePending(uri, file)
            store.finalizePending(uri, displayName)
        } catch (exc: Exception) {
            runCatching { store.delete(uri) }
            PublishResult.Failed(exc.message ?: "the media library rejected the file")
        }
    }

    fun exists(context: Context, uri: String?): Boolean {
        if (uri == null) return false
        return runCatching { context.contentResolver.openFileDescriptor(Uri.parse(uri), "r")?.use { true } ?: false }
            .getOrDefault(false)
    }

    /** Removes a previously published file; false when it was already gone. */
    fun delete(context: Context, uri: String, reportFailure: Boolean = false): Boolean {
        val result = runCatching { context.contentResolver.delete(Uri.parse(uri), null, null) > 0 }
        return if (reportFailure) result.getOrThrow() else result.getOrDefault(false)
    }

    private fun collection(mediaType: MediaType): Uri = when (mediaType) {
        MediaType.VIDEO -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        MediaType.AUDIO -> MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        MediaType.IMAGE -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    }

    private fun relativeDir(mediaType: MediaType): String = when (mediaType) {
        MediaType.VIDEO -> "Movies/Fetchly"
        MediaType.AUDIO -> "Music/Fetchly"
        MediaType.IMAGE -> "Pictures/Fetchly"
    }
}
