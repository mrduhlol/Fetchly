package com.fetchly.app.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

@Dao
interface HistoryDao {

    @Query("SELECT * FROM downloads ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads WHERE id = :id")
    suspend fun getById(id: String): DownloadEntity?

    @Upsert
    suspend fun upsert(entity: DownloadEntity)

    /**
     * QUEUED → RUNNING, atomically. Returns 0 when the row is already
     * CANCELLED (a cancel that raced the worker start must win) or COMPLETED.
     * RUNNING is accepted so a crash-restarted job can continue.
     */
    @Query(
        "UPDATE downloads SET status = 'RUNNING', updatedAt = :updatedAt " +
            "WHERE id = :id AND status IN ('QUEUED', 'RUNNING')"
    )
    suspend fun claim(id: String, updatedAt: Long): Int

    /**
     * Unconditional status write, by row id. Used by queue transitions
     * (retry: FAILED/CANCELLED → QUEUED) where the caller has already made
     * the state decision; worker transitions use the guarded queries above.
     */
    @Query(
        "UPDATE downloads SET status = :status, errorMessage = :message, errorRaw = :raw, " +
            "updatedAt = :updatedAt WHERE id = :id"
    )
    suspend fun setStatus(id: String, status: String, message: String?, raw: String?, updatedAt: Long)

    @Query(
        "UPDATE downloads SET status = :status, errorMessage = :message, errorRaw = :raw, " +
            "updatedAt = :updatedAt WHERE id = :id AND status IN ('QUEUED', 'RUNNING')"
    )
    suspend fun finish(id: String, status: String, message: String?, raw: String?, updatedAt: Long): Int

    @Query(
        "UPDATE downloads SET status = 'COMPLETED', outputUri = :uri, outputName = :name, " +
            "outputPath = :path, pendingUri = NULL, sizeBytes = COALESCE(:size, sizeBytes), errorMessage = NULL, " +
            "errorRaw = NULL, updatedAt = :updatedAt WHERE id = :id AND status IN ('QUEUED', 'RUNNING')"
    )
    suspend fun setCompleted(id: String, uri: String, name: String, path: String, size: Long?, updatedAt: Long): Int

    @Query(
        "UPDATE downloads SET pendingUri = :uri, updatedAt = :updatedAt " +
            "WHERE id = :id AND status IN ('QUEUED', 'RUNNING')"
    )
    suspend fun setPendingUri(id: String, uri: String, updatedAt: Long): Int

    @Query(
        "UPDATE downloads SET pendingUri = NULL, updatedAt = :updatedAt " +
            "WHERE id = :id AND pendingUri = :uri"
    )
    suspend fun clearPendingUri(id: String, uri: String, updatedAt: Long): Int

    @Query("SELECT * FROM downloads WHERE pendingUri IS NOT NULL AND status IN ('FAILED', 'CANCELLED')")
    suspend fun listOrphanedPending(): List<DownloadEntity>

    @Query(
        "UPDATE downloads SET status = 'CANCELLED', errorMessage = NULL, errorRaw = NULL, " +
            "updatedAt = :updatedAt WHERE id = :id AND status IN ('QUEUED', 'RUNNING')"
    )
    suspend fun cancelIfActive(id: String, updatedAt: Long): Int

    @Query("UPDATE downloads SET status = 'PAUSED', errorMessage = NULL, errorRaw = NULL, updatedAt = :updatedAt WHERE id = :id AND status IN ('QUEUED', 'RUNNING')")
    suspend fun pauseIfActive(id: String, updatedAt: Long): Int

    @Query("UPDATE downloads SET progressBytes = :bytes, progressTotal = :total WHERE id = :id AND status IN ('QUEUED', 'RUNNING', 'PAUSED')")
    suspend fun saveProgress(id: String, bytes: Long, total: Long)

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun delete(id: String)

    /** Either block setCompleted, or read the URI it already committed. */
    @Transaction
    suspend fun claimForDeletion(id: String, at: Long): DownloadEntity? {
        cancelIfActive(id, at)
        return getById(id)
    }

    @Transaction
    suspend fun clearAndReturnCleared(): List<DownloadEntity> {
        val cleared = observeAll().first().filterNot {
            it.status == "QUEUED" || it.status == "RUNNING" || it.status == "PAUSED"
        }
        clear()
        return cleared
    }

    @Transaction
    suspend fun clearAndReturnIds(): List<String> = clearAndReturnCleared().map { it.id }

    @Query("DELETE FROM downloads WHERE status NOT IN ('QUEUED', 'RUNNING', 'PAUSED')")
    suspend fun clear()
}
