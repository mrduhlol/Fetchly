package com.fetchly.app.data.download

import com.fetchly.app.data.db.HistoryRepository
import com.fetchly.app.domain.model.DownloadStatus
import com.fetchly.app.domain.model.HistoryEntry
import com.fetchly.app.domain.model.MediaType
import com.fetchly.app.domain.util.Filenames
import java.io.File

/**
 * Write-ahead MediaStore publication and crash-recovery coordinator.
 *
 * Persists the MediaStore `IS_PENDING` URI in Room *before* copying bytes or
 * flipping `IS_PENDING = 0`. If the process dies at any point:
 * - Before finalization (`IS_PENDING = 1`): restart, cancel, delete, retry, or
 *   startup housekeeping deletes the incomplete pending row and clears it.
 * - After finalization (`IS_PENDING = 0`) and before `setCompleted()`:
 *   restarting the worker reconciles the already-visible file into `COMPLETED`
 *   without publishing a duplicate copy; cancelling or deleting removes it.
 */
internal object PublishCoordinator {

    sealed interface Outcome {
        data class Completed(
            val uri: String,
            val name: String,
            val mime: String,
            val size: Long,
        ) : Outcome

        data object Cancelled : Outcome

        data class Failed(val message: String, val raw: String?) : Outcome
    }

    private val ACTIVE_STATUSES = setOf(DownloadStatus.QUEUED, DownloadStatus.RUNNING)

    /**
     * Reconciles a previously persisted `pendingUri` before starting download
     * work or publishing a new file.
     *
     * Returns `Completed` or `Cancelled` when the download is already resolved,
     * or `null` when normal download/publication should proceed.
     */
    suspend fun reconcilePending(
        entry: HistoryEntry,
        mime: String,
        store: MediaPublishStore,
        history: HistoryRepository,
        now: () -> Long = System::currentTimeMillis,
    ): Outcome? {
        val pendingUri = entry.pendingUri ?: return null
        val inspected = store.inspect(pendingUri)
        return when (inspected.state) {
            PublishedEntryState.FINALIZED -> {
                val fallbackName = Filenames.displayName(entry.title, entry.optionLabel, entry.container)
                val finalName = inspected.displayName?.takeIf { it.isNotBlank() } ?: fallbackName
                val finalSize = inspected.sizeBytes ?: entry.sizeBytes ?: 0L
                var recorded = false
                try {
                    recorded = history.setCompleted(
                        id = entry.id,
                        uri = pendingUri,
                        name = finalName,
                        path = pendingUri,
                        size = finalSize.takeIf { it > 0L },
                        at = now(),
                    )
                    if (recorded) {
                        Outcome.Completed(pendingUri, finalName, mime, finalSize)
                    } else {
                        Outcome.Cancelled
                    }
                } finally {
                    if (!recorded) {
                        val deletedOrGone = runCatching { store.delete(pendingUri, reportFailure = true) }.isSuccess
                        if (deletedOrGone) {
                            runCatching { history.clearPendingUri(entry.id, pendingUri, now()) }
                        }
                    }
                }
            }

            PublishedEntryState.PENDING -> {
                val deleteResult = runCatching { store.delete(pendingUri, reportFailure = true) }
                if (deleteResult.isFailure) {
                    return Outcome.Failed(
                        SAVE_FAILED_MESSAGE,
                        deleteResult.exceptionOrNull()?.message
                            ?: "could not clean up the previous interrupted save",
                    )
                }
                history.clearPendingUri(entry.id, pendingUri, now())
                null
            }

            PublishedEntryState.MISSING -> {
                history.clearPendingUri(entry.id, pendingUri, now())
                null
            }
        }
    }

    /**
     * Publishes [artifact] using write-ahead `pendingUri` persistence so
     * cancellation, deletion, and process death cannot leave untracked files.
     */
    suspend fun publishAtomically(
        entry: HistoryEntry,
        artifact: File,
        displayName: String,
        mime: String,
        mediaType: MediaType,
        store: MediaPublishStore,
        history: HistoryRepository,
        now: () -> Long = System::currentTimeMillis,
    ): Outcome {
        val fresh = history.getById(entry.id) ?: return Outcome.Cancelled
        if (fresh.status !in ACTIVE_STATUSES) return Outcome.Cancelled
        reconcilePending(fresh, mime, store, history, now)?.let { return it }

        val uri = store.createPending(displayName, mime, mediaType)
            ?: return Outcome.Failed(SAVE_FAILED_MESSAGE, "the media library refused to create the file")

        if (!history.setPendingUri(entry.id, uri, now())) {
            runCatching { store.delete(uri) }
            return Outcome.Cancelled
        }

        try {
            store.writePending(uri, artifact)
        } catch (exc: Exception) {
            val deletedOrGone = runCatching { store.delete(uri, reportFailure = true) }.isSuccess
            if (deletedOrGone) {
                runCatching { history.clearPendingUri(entry.id, uri, now()) }
            }
            return Outcome.Failed(SAVE_FAILED_MESSAGE, exc.message ?: "the media library rejected the file")
        }

        // Re-check row state before making the file visible in the gallery so a
        // cancel/delete/pause that landed during the copy never flashes a file.
        val beforeFinalize = history.getById(entry.id)
        if (beforeFinalize == null || beforeFinalize.status !in ACTIVE_STATUSES || beforeFinalize.pendingUri != uri) {
            val deletedOrGone = runCatching { store.delete(uri, reportFailure = true) }.isSuccess
            if (deletedOrGone) {
                runCatching { history.clearPendingUri(entry.id, uri, now()) }
            }
            return Outcome.Cancelled
        }

        val finalized = try {
            store.finalizePending(uri, displayName)
        } catch (exc: Exception) {
            val state = runCatching { store.inspect(uri).state }.getOrDefault(PublishedEntryState.PENDING)
            if (state != PublishedEntryState.FINALIZED) {
                val deletedOrGone = runCatching { store.delete(uri, reportFailure = true) }.isSuccess
                if (deletedOrGone) {
                    runCatching { history.clearPendingUri(entry.id, uri, now()) }
                }
            }
            return Outcome.Failed(SAVE_FAILED_MESSAGE, exc.message ?: "the media library could not finalize the file")
        }

        var recorded = false
        try {
            recorded = history.setCompleted(
                id = entry.id,
                uri = finalized.uri,
                name = finalized.displayName,
                path = finalized.uri,
                size = artifact.length(),
                at = now(),
            )
            return if (recorded) {
                Outcome.Completed(finalized.uri, finalized.displayName, mime, artifact.length())
            } else {
                Outcome.Cancelled
            }
        } finally {
            if (!recorded) {
                val deletedOrGone = runCatching { store.delete(finalized.uri, reportFailure = true) }.isSuccess
                if (deletedOrGone) {
                    runCatching { history.clearPendingUri(entry.id, finalized.uri, now()) }
                }
            }
        }
    }

    /**
     * Cleans up a `pendingUri` on explicit cancel/retry/delete transitions.
     * For [onlyIfPending] = true (pause), already-finalized files are left
     * intact for resume reconciliation while incomplete `IS_PENDING=1` rows
     * are deleted immediately.
     */
    suspend fun cleanupPending(
        id: String,
        pendingUri: String?,
        store: MediaPublishStore,
        history: HistoryRepository,
        onlyIfPending: Boolean = false,
        now: () -> Long = System::currentTimeMillis,
    ): Boolean {
        val uri = pendingUri ?: return false
        if (onlyIfPending && store.inspect(uri).state == PublishedEntryState.FINALIZED) {
            return false
        }
        val deletedOrGone = runCatching { store.delete(uri, reportFailure = true) }.isSuccess
        if (deletedOrGone) {
            history.clearPendingUri(id, uri, now())
        }
        return deletedOrGone
    }

    private const val SAVE_FAILED_MESSAGE =
        "The download finished but couldn't be saved to your media library."
}
