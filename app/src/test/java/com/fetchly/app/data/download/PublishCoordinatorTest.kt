package com.fetchly.app.data.download

import com.fetchly.app.data.db.DownloadEntity
import com.fetchly.app.data.db.HistoryDao
import com.fetchly.app.data.db.HistoryRepository
import com.fetchly.app.domain.model.DownloadStatus
import com.fetchly.app.domain.model.HistoryEntry
import com.fetchly.app.domain.model.MediaType
import com.fetchly.app.domain.model.Platform
import com.fetchly.app.domain.model.QualityKind
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Verifies crash-atomic MediaStore IS_PENDING persistence, restart
 * reconciliation, cancellation/deletion races, and decoupled orphan cleanup
 * using synthetic in-memory MediaStore and Room doubles.
 */
class PublishCoordinatorTest {

    @get:Rule
    val temp = TemporaryFolder()

    private class SimulatedProcessDeath : Error("SIGKILL")

    private data class StoredMedia(
        val uri: String,
        val displayName: String,
        var pending: Boolean,
        var bytes: ByteArray,
    )

    private class SyntheticMediaStore {
        private var nextId = 1
        val entries = linkedMapOf<String, StoredMedia>()
        var createCalls = 0
        var finalizeCalls = 0
        var deleteCalls = 0

        fun openProcessView(
            onWrite: ((String) -> Unit)? = null,
            onBeforeFinalize: ((String) -> Unit)? = null,
            onAfterFinalize: ((String) -> Unit)? = null,
            failDelete: Boolean = false,
        ): ProcessStoreView = ProcessStoreView(onWrite, onBeforeFinalize, onAfterFinalize, failDelete)

        inner class ProcessStoreView(
            private val onWrite: ((String) -> Unit)?,
            private val onBeforeFinalize: ((String) -> Unit)?,
            private val onAfterFinalize: ((String) -> Unit)?,
            private val failDelete: Boolean,
        ) : MediaPublishStore {
            /** Once true, simulates OS SIGKILL: no subsequent calls from the dead process take effect. */
            var dead = false

            override fun createPending(displayName: String, mime: String, mediaType: MediaType): String {
                check(!dead)
                createCalls++
                val uri = "content://synthetic.mediastore/video/${nextId++}"
                entries[uri] = StoredMedia(uri, displayName, pending = true, bytes = ByteArray(0))
                return uri
            }

            override fun writePending(uri: String, file: File) {
                check(!dead)
                onWrite?.invoke(uri)
                if (dead) throw SimulatedProcessDeath()
                val row = entries[uri] ?: throw IOException("missing pending row")
                row.bytes = file.readBytes()
            }

            override fun finalizePending(uri: String, fallbackName: String): PublishResult.Ok {
                check(!dead)
                onBeforeFinalize?.invoke(uri)
                if (dead) throw SimulatedProcessDeath()
                val row = entries[uri] ?: throw IOException("missing pending row")
                row.pending = false
                finalizeCalls++
                val result = PublishResult.Ok(uri, row.displayName.ifBlank { fallbackName })
                onAfterFinalize?.invoke(uri)
                if (dead) throw SimulatedProcessDeath()
                return result
            }

            override fun inspect(uri: String): PublishedMetadata {
                if (dead) return PublishedMetadata(PublishedEntryState.MISSING)
                val row = entries[uri] ?: return PublishedMetadata(PublishedEntryState.MISSING)
                if (row.pending || row.bytes.isEmpty()) {
                    return PublishedMetadata(
                        state = PublishedEntryState.PENDING,
                        displayName = row.displayName,
                        sizeBytes = row.bytes.size.toLong(),
                    )
                }
                return PublishedMetadata(
                    state = PublishedEntryState.FINALIZED,
                    displayName = row.displayName,
                    sizeBytes = row.bytes.size.toLong(),
                )
            }

            override fun delete(uri: String, reportFailure: Boolean): Boolean {
                if (dead) return false
                deleteCalls++
                if (failDelete) {
                    if (reportFailure) throw IOException("storage unavailable")
                    return false
                }
                return entries.remove(uri) != null
            }
        }
    }

    private class SyntheticHistoryDao : HistoryDao {
        val rows = linkedMapOf<String, DownloadEntity>()
        var onBeforeSetCompleted: ((String) -> Unit)? = null
        var dead = false

        override fun observeAll(): Flow<List<DownloadEntity>> = flowOf(rows.values.toList())
        override suspend fun getById(id: String): DownloadEntity? = rows[id]
        override suspend fun upsert(entity: DownloadEntity) { rows[entity.id] = entity }
        override suspend fun claim(id: String, updatedAt: Long): Int {
            val row = rows[id]?.takeIf { it.status in listOf("QUEUED", "RUNNING") } ?: return 0
            rows[id] = row.copy(status = "RUNNING", updatedAt = updatedAt)
            return 1
        }
        override suspend fun setStatus(id: String, status: String, message: String?, raw: String?, updatedAt: Long) {
            rows[id] = rows[id]!!.copy(status = status, errorMessage = message, errorRaw = raw, updatedAt = updatedAt)
        }
        override suspend fun finish(id: String, status: String, message: String?, raw: String?, updatedAt: Long): Int {
            val row = rows[id]?.takeIf { it.status in listOf("QUEUED", "RUNNING") } ?: return 0
            rows[id] = row.copy(status = status, errorMessage = message, errorRaw = raw, updatedAt = updatedAt)
            return 1
        }
        override suspend fun setCompleted(id: String, uri: String, name: String, path: String, size: Long?, updatedAt: Long): Int {
            onBeforeSetCompleted?.invoke(id)
            if (dead) throw SimulatedProcessDeath()
            val row = rows[id]?.takeIf { it.status in listOf("QUEUED", "RUNNING") } ?: return 0
            rows[id] = row.copy(
                status = "COMPLETED",
                outputUri = uri,
                outputName = name,
                outputPath = path,
                pendingUri = null,
                sizeBytes = size ?: row.sizeBytes,
                updatedAt = updatedAt,
            )
            return 1
        }
        override suspend fun setPendingUri(id: String, uri: String, updatedAt: Long): Int {
            if (dead) throw SimulatedProcessDeath()
            val row = rows[id]?.takeIf { it.status in listOf("QUEUED", "RUNNING") } ?: return 0
            rows[id] = row.copy(pendingUri = uri, updatedAt = updatedAt)
            return 1
        }
        override suspend fun clearPendingUri(id: String, uri: String, updatedAt: Long): Int {
            if (dead) return 0
            val row = rows[id]?.takeIf { it.pendingUri == uri } ?: return 0
            rows[id] = row.copy(pendingUri = null, updatedAt = updatedAt)
            return 1
        }
        override suspend fun listOrphanedPending(): List<DownloadEntity> =
            rows.values.filter { it.pendingUri != null && it.status in listOf("FAILED", "CANCELLED") }
        override suspend fun cancelIfActive(id: String, updatedAt: Long): Int {
            val row = rows[id]?.takeIf { it.status in listOf("QUEUED", "RUNNING") } ?: return 0
            rows[id] = row.copy(status = "CANCELLED", updatedAt = updatedAt)
            return 1
        }
        override suspend fun pauseIfActive(id: String, updatedAt: Long): Int {
            val row = rows[id]?.takeIf { it.status in listOf("QUEUED", "RUNNING") } ?: return 0
            rows[id] = row.copy(status = "PAUSED", updatedAt = updatedAt)
            return 1
        }
        override suspend fun saveProgress(id: String, bytes: Long, total: Long) {}
        override suspend fun delete(id: String) { rows.remove(id) }
        override suspend fun clear() {
            rows.values.removeAll { it.status in listOf("COMPLETED", "FAILED", "CANCELLED") }
        }
    }

    private fun sampleEntry(id: String = "job-1", status: DownloadStatus = DownloadStatus.RUNNING) = HistoryEntry(
        id = id,
        title = "Synthetic Clip",
        uploader = "Test",
        sourceUrl = "https://example.invalid/clip",
        platform = Platform.DIRECT,
        mediaType = MediaType.VIDEO,
        thumbnailUrl = null,
        durationSeconds = 10,
        optionLabel = "720p",
        kind = QualityKind.VIDEO,
        container = "mp4",
        sizeBytes = 64L,
        signature = emptyList(),
        status = status,
        errorMessage = null,
        errorRaw = null,
        outputUri = null,
        outputName = null,
        outputPath = null,
        createdAt = 100L,
        updatedAt = 100L,
    )

    private fun sampleArtifact(): File = temp.newFile("artifact.mp4").apply {
        writeBytes(ByteArray(64) { (it + 1).toByte() })
    }

    @Test
    fun `happy path publishes once and clears pendingUri on completion`() = runTest {
        val store = SyntheticMediaStore()
        val dao = SyntheticHistoryDao()
        val history = HistoryRepository(dao)
        val entry = sampleEntry()
        history.upsert(entry)

        val outcome = PublishCoordinator.publishAtomically(
            entry, sampleArtifact(), "Synthetic Clip.mp4", "video/mp4", MediaType.VIDEO,
            store.openProcessView(), history, now = { 200L },
        )

        assertTrue(outcome is PublishCoordinator.Outcome.Completed)
        val completed = outcome as PublishCoordinator.Outcome.Completed
        assertEquals(1, store.entries.size)
        assertFalse(store.entries.getValue(completed.uri).pending)
        val stored = history.getById(entry.id)!!
        assertEquals(DownloadStatus.COMPLETED, stored.status)
        assertEquals(completed.uri, stored.outputUri)
        assertNull(stored.pendingUri)
    }

    @Test
    fun `crash during copy leaves IS_PENDING row that restart deletes before publishing once`() = runTest {
        val store = SyntheticMediaStore()
        val dao = SyntheticHistoryDao()
        val history = HistoryRepository(dao)
        val entry = sampleEntry()
        val artifact = sampleArtifact()
        history.upsert(entry)

        lateinit var firstView: SyntheticMediaStore.ProcessStoreView
        firstView = store.openProcessView(onWrite = { uri ->
            // Write partial bytes, then simulate OS SIGKILL mid-copy.
            store.entries.getValue(uri).bytes = ByteArray(16) { 9 }
            firstView.dead = true
            dao.dead = true
        })

        var crashed = false
        try {
            PublishCoordinator.publishAtomically(
                entry, artifact, "Synthetic Clip.mp4", "video/mp4", MediaType.VIDEO,
                firstView, history, now = { 200L },
            )
        } catch (_: SimulatedProcessDeath) {
            crashed = true
        }
        assertTrue(crashed)

        // Prove post-crash state: 1 stale IS_PENDING=1 row tracked via pendingUri, still RUNNING.
        val crashedRow = history.getById(entry.id)!!
        assertEquals(DownloadStatus.RUNNING, crashedRow.status)
        assertNull(crashedRow.outputUri)
        val staleUri = crashedRow.pendingUri!!
        assertEquals(1, store.entries.size)
        assertTrue(store.entries.getValue(staleUri).pending)

        // New process starts: reconcile removes stale IS_PENDING=1 row, then publish succeeds once.
        dao.dead = false
        val restartedView = store.openProcessView()
        assertNull(PublishCoordinator.reconcilePending(crashedRow, "video/mp4", restartedView, history, now = { 300L }))
        assertFalse(staleUri in store.entries)
        assertNull(history.getById(entry.id)!!.pendingUri)

        val second = PublishCoordinator.publishAtomically(
            history.getById(entry.id)!!, artifact, "Synthetic Clip.mp4", "video/mp4", MediaType.VIDEO,
            restartedView, history, now = { 301L },
        )
        assertTrue(second is PublishCoordinator.Outcome.Completed)
        assertEquals(1, store.entries.size)
        val finalUri = (second as PublishCoordinator.Outcome.Completed).uri
        assertFalse(store.entries.getValue(finalUri).pending)
        assertEquals(64, store.entries.getValue(finalUri).bytes.size)
    }

    @Test
    fun `crash after IS_PENDING=0 and before setCompleted reconciles on restart without duplicate file`() = runTest {
        val store = SyntheticMediaStore()
        val dao = SyntheticHistoryDao()
        val history = HistoryRepository(dao)
        val entry = sampleEntry()
        val artifact = sampleArtifact()
        history.upsert(entry)

        lateinit var firstView: SyntheticMediaStore.ProcessStoreView
        firstView = store.openProcessView(onAfterFinalize = {
            // Simulate OS SIGKILL immediately after IS_PENDING=0 succeeds, before setCompleted().
            firstView.dead = true
            dao.dead = true
        })

        var crashed = false
        try {
            PublishCoordinator.publishAtomically(
                entry, artifact, "Synthetic Clip.mp4", "video/mp4", MediaType.VIDEO,
                firstView, history, now = { 200L },
            )
        } catch (_: SimulatedProcessDeath) {
            crashed = true
        }
        assertTrue(crashed)

        // Prove post-crash state: file is ALREADY visible (pending=false), Room is still RUNNING.
        val crashedRow = history.getById(entry.id)!!
        assertEquals(DownloadStatus.RUNNING, crashedRow.status)
        assertNull(crashedRow.outputUri)
        val finalizedUri = crashedRow.pendingUri!!
        assertEquals(1, store.entries.size)
        assertFalse(store.entries.getValue(finalizedUri).pending)
        assertEquals(1, store.createCalls)

        // Restarted worker reconciles directly to COMPLETED with zero duplicate publication.
        dao.dead = false
        val restartedView = store.openProcessView()
        val recovered = PublishCoordinator.reconcilePending(
            crashedRow, "video/mp4", restartedView, history, now = { 300L },
        )
        assertTrue(recovered is PublishCoordinator.Outcome.Completed)
        val completed = recovered as PublishCoordinator.Outcome.Completed
        assertEquals(finalizedUri, completed.uri)
        assertEquals(64L, completed.size)
        assertEquals(1, store.entries.size)
        assertEquals(1, store.createCalls)
        val finalRow = history.getById(entry.id)!!
        assertEquals(DownloadStatus.COMPLETED, finalRow.status)
        assertEquals(finalizedUri, finalRow.outputUri)
        assertNull(finalRow.pendingUri)
    }

    @Test
    fun `zero-byte finalized ghost is rejected and cleaned up instead of falsely completing`() = runTest {
        val store = SyntheticMediaStore()
        val dao = SyntheticHistoryDao()
        val history = HistoryRepository(dao)
        val ghostUri = "content://synthetic.mediastore/video/ghost"
        store.entries[ghostUri] = StoredMedia(ghostUri, "Empty.mp4", pending = false, bytes = ByteArray(0))
        val entry = sampleEntry().copy(pendingUri = ghostUri)
        history.upsert(entry)

        val result = PublishCoordinator.reconcilePending(
            entry, "video/mp4", store.openProcessView(), history, now = { 300L },
        )
        assertNull(result)
        assertFalse(ghostUri in store.entries)
        assertNull(history.getById(entry.id)!!.pendingUri)
        assertEquals(DownloadStatus.RUNNING, history.getById(entry.id)!!.status)
    }

    @Test
    fun `cancel during copy deletes pending row before it ever becomes visible`() = runTest {
        val store = SyntheticMediaStore()
        val dao = SyntheticHistoryDao()
        val history = HistoryRepository(dao)
        val entry = sampleEntry()
        history.upsert(entry)

        val view = store.openProcessView(onWrite = {
            // Simulate user tapping Cancel while bytes are being copied.
            dao.rows[entry.id] = dao.rows.getValue(entry.id).copy(status = "CANCELLED")
        })

        val outcome = PublishCoordinator.publishAtomically(
            entry, sampleArtifact(), "Synthetic Clip.mp4", "video/mp4", MediaType.VIDEO,
            view, history, now = { 200L },
        )

        assertEquals(PublishCoordinator.Outcome.Cancelled, outcome)
        assertEquals(0, store.finalizeCalls)
        assertTrue(store.entries.isEmpty())
        assertNull(history.getById(entry.id)!!.pendingUri)
    }

    @Test
    fun `cancel racing setCompleted rolls back finalized file cleanly`() = runTest {
        val store = SyntheticMediaStore()
        val dao = SyntheticHistoryDao()
        val history = HistoryRepository(dao)
        val entry = sampleEntry()
        history.upsert(entry)

        dao.onBeforeSetCompleted = { id ->
            dao.rows[id] = dao.rows.getValue(id).copy(status = "CANCELLED")
        }

        val outcome = PublishCoordinator.publishAtomically(
            entry, sampleArtifact(), "Synthetic Clip.mp4", "video/mp4", MediaType.VIDEO,
            store.openProcessView(), history, now = { 200L },
        )

        assertEquals(PublishCoordinator.Outcome.Cancelled, outcome)
        assertTrue(store.entries.isEmpty())
        assertNull(history.getById(entry.id)!!.pendingUri)
        assertNull(history.getById(entry.id)!!.outputUri)
    }

    @Test
    fun `pause cleans incomplete pending row but preserves finalized file for resume reconciliation`() = runTest {
        val store = SyntheticMediaStore()
        val dao = SyntheticHistoryDao()
        val history = HistoryRepository(dao)

        // Case 1: Incomplete IS_PENDING=1 row -> deleted on pause.
        val pendingUri = "content://synthetic.mediastore/video/p1"
        store.entries[pendingUri] = StoredMedia(pendingUri, "a.mp4", pending = true, bytes = ByteArray(10))
        history.upsert(sampleEntry("j1", DownloadStatus.PAUSED).copy(pendingUri = pendingUri))
        assertTrue(
            PublishCoordinator.cleanupPending(
                "j1", pendingUri, store.openProcessView(), history, onlyIfPending = true, now = { 200L },
            ),
        )
        assertFalse(pendingUri in store.entries)
        assertNull(history.getById("j1")!!.pendingUri)

        // Case 2: Already finalized row -> retained on pause so resume reconciles without duplicate.
        val finUri = "content://synthetic.mediastore/video/f2"
        store.entries[finUri] = StoredMedia(finUri, "b.mp4", pending = false, bytes = ByteArray(64) { 1 })
        history.upsert(sampleEntry("j2", DownloadStatus.PAUSED).copy(pendingUri = finUri))
        assertFalse(
            PublishCoordinator.cleanupPending(
                "j2", finUri, store.openProcessView(), history, onlyIfPending = true, now = { 200L },
            ),
        )
        assertTrue(finUri in store.entries)
        assertEquals(finUri, history.getById("j2")!!.pendingUri)
    }

    @Test
    fun `decoupled startup sweep removes orphaned pending uris on terminal rows and retries transient failures`() = runTest {
        val store = SyntheticMediaStore()
        val dao = SyntheticHistoryDao()
        val history = HistoryRepository(dao)

        val cancelledUri = "content://synthetic.mediastore/video/orphan-cancel"
        val failedUri = "content://synthetic.mediastore/video/orphan-fail"
        val activeUri = "content://synthetic.mediastore/video/active"
        val completedUri = "content://synthetic.mediastore/video/done"

        store.entries[cancelledUri] = StoredMedia(cancelledUri, "c.mp4", pending = false, bytes = ByteArray(32))
        store.entries[failedUri] = StoredMedia(failedUri, "f.mp4", pending = true, bytes = ByteArray(12))
        store.entries[activeUri] = StoredMedia(activeUri, "a.mp4", pending = true, bytes = ByteArray(12))
        store.entries[completedUri] = StoredMedia(completedUri, "d.mp4", pending = false, bytes = ByteArray(64))

        history.upsert(sampleEntry("c", DownloadStatus.CANCELLED).copy(pendingUri = cancelledUri))
        history.upsert(sampleEntry("f", DownloadStatus.FAILED).copy(pendingUri = failedUri))
        history.upsert(sampleEntry("a", DownloadStatus.RUNNING).copy(pendingUri = activeUri))
        history.upsert(sampleEntry("d", DownloadStatus.COMPLETED).copy(outputUri = completedUri))

        // First sweep fails transiently: pendingUris must stay recorded for retry.
        val failingView = store.openProcessView(failDelete = true)
        assertEquals(0, history.sweepOrphanedPending({ uri -> failingView.delete(uri, reportFailure = true) }, now = { 300L }))
        assertEquals(cancelledUri, history.getById("c")!!.pendingUri)
        assertEquals(failedUri, history.getById("f")!!.pendingUri)

        // Second sweep succeeds: terminal orphans deleted & cleared; active & completed untouched.
        val healthyView = store.openProcessView()
        assertEquals(2, history.sweepOrphanedPending({ uri -> healthyView.delete(uri, reportFailure = true) }, now = { 400L }))
        assertFalse(cancelledUri in store.entries)
        assertFalse(failedUri in store.entries)
        assertNull(history.getById("c")!!.pendingUri)
        assertNull(history.getById("f")!!.pendingUri)
        assertTrue(activeUri in store.entries)
        assertEquals(activeUri, history.getById("a")!!.pendingUri)
        assertTrue(completedUri in store.entries)
        assertEquals(completedUri, history.getById("d")!!.outputUri)
    }

    @Test
    fun `legacy non-WAL crash after IS_PENDING=0 proves duplicate gallery file without pendingUri tracking`() = runTest {
        val store = SyntheticMediaStore()
        val dao = SyntheticHistoryDao()
        val history = HistoryRepository(dao)
        val entry = sampleEntry("legacy-1")
        val artifact = sampleArtifact()
        history.upsert(entry)

        // Simulate legacy flow: createPending -> write -> finalize (IS_PENDING=0) -> SIGKILL before setCompleted.
        val view = store.openProcessView()
        val firstUri = view.createPending("Clip.mp4", "video/mp4", MediaType.VIDEO)
        view.writePending(firstUri, artifact)
        view.finalizePending(firstUri, "Clip.mp4")
        // Process died before Room wrote outputUri (and legacy flow wrote no pendingUri).
        val afterCrash = history.getById(entry.id)!!
        assertEquals(DownloadStatus.RUNNING, afterCrash.status)
        assertNull(afterCrash.outputUri)
        assertNull(afterCrash.pendingUri)

        // Restarted worker sees no pendingUri and publishes a second duplicate file into MediaStore.
        val second = PublishCoordinator.publishAtomically(
            afterCrash, artifact, "Clip.mp4", "video/mp4", MediaType.VIDEO,
            store.openProcessView(), history, now = { 300L },
        )
        assertTrue(second is PublishCoordinator.Outcome.Completed)
        assertEquals(2, store.entries.size)
    }

    @Test
    fun `transient delete failure on stale pending row fails safely without overwriting pendingUri`() = runTest {
        val store = SyntheticMediaStore()
        val dao = SyntheticHistoryDao()
        val history = HistoryRepository(dao)
        val staleUri = "content://synthetic.mediastore/video/stale-locked"
        store.entries[staleUri] = StoredMedia(staleUri, "Locked.mp4", pending = true, bytes = ByteArray(16))
        val entry = sampleEntry("locked-1").copy(pendingUri = staleUri)
        history.upsert(entry)

        val failingView = store.openProcessView(failDelete = true)
        val outcome = PublishCoordinator.publishAtomically(
            entry, sampleArtifact(), "Locked.mp4", "video/mp4", MediaType.VIDEO,
            failingView, history, now = { 300L },
        )

        assertTrue(outcome is PublishCoordinator.Outcome.Failed)
        assertEquals(0, store.createCalls)
        assertEquals(staleUri, history.getById(entry.id)!!.pendingUri)
        assertTrue(staleUri in store.entries)
    }

    @Test
    fun `claimForDeletion returns crashed pendingUri even when outputUri is null`() = runTest {
        val dao = SyntheticHistoryDao()
        val history = HistoryRepository(dao)
        val uri = "content://synthetic.mediastore/video/crashed"
        history.upsert(sampleEntry("del-1", DownloadStatus.RUNNING).copy(pendingUri = uri))

        val claimed = history.claimForDeletion("del-1")!!
        assertEquals(DownloadStatus.CANCELLED, claimed.status)
        assertNull(claimed.outputUri)
        assertEquals(uri, claimed.pendingUri)
    }
}
