package com.fetchly.app.data.db

import com.fetchly.app.domain.model.DownloadStatus
import com.fetchly.app.domain.model.HistoryEntry
import com.fetchly.app.domain.model.MediaType
import com.fetchly.app.domain.model.Platform
import com.fetchly.app.domain.model.QualityKind
import com.fetchly.app.domain.model.QualityOption
import com.fetchly.app.domain.model.StreamRef
import com.fetchly.app.domain.resolve.OptionMatcher
import com.fetchly.app.domain.util.Filenames
import java.io.File
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryMapperTest {

    private val video = StreamRef(
        formatId = "137",
        url = "https://cdn.example.invalid/137",
        ext = "mp4",
        vcodec = "avc1.640028",
        acodec = "none",
        height = 1080,
        abr = null,
        sizeBytes = 80_911_999,
        protocol = "https",
    )

    private val audio = StreamRef(
        formatId = "140",
        url = "https://cdn.example.invalid/140",
        ext = "m4a",
        vcodec = "none",
        acodec = "mp4a.40.2",
        height = null,
        abr = 129,
        sizeBytes = null,
        protocol = null,
    )

    private val entry = HistoryEntry(
        id = "abc-123",
        title = "Some title",
        uploader = "Some uploader",
        sourceUrl = "https://www.youtube.com/watch?v=test123",
        platform = Platform.YOUTUBE,
        mediaType = MediaType.VIDEO,
        thumbnailUrl = "https://i.example.invalid/t.jpg",
        durationSeconds = 213,
        optionLabel = "1080p",
        kind = QualityKind.VIDEO,
        container = "mp4",
        sizeBytes = 84_361_446,
        signature = listOf(video, audio),
        status = DownloadStatus.QUEUED,
        errorMessage = null,
        errorRaw = null,
        outputUri = null,
        outputName = null,
        outputPath = null,
        createdAt = 1_700_000_000_000,
        updatedAt = 1_700_000_000_000,
    )

    @Test
    fun `deletion claims active rows or observes the already published uri`() = runTest {
        val repository = HistoryRepository(MemoryHistory())
        repository.upsert(entry.copy(status = DownloadStatus.RUNNING))
        val claimed = repository.claimForDeletion(entry.id)
        assertEquals(DownloadStatus.CANCELLED, claimed?.status)
        assertEquals(false, repository.setCompleted(entry.id, "uri", "name", "path", 1L, 5L))
        repository.upsert(entry.copy(status = DownloadStatus.RUNNING))
        assertTrue(repository.setCompleted(entry.id, "uri", "name", "path", 1L, 5L))
        assertEquals("uri", repository.claimForDeletion(entry.id)?.outputUri)
    }

    @Test
    fun `clear removes scratch, checkpoints, and stranded pending uris for finished rows only`() = runTest {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        try {
            val deletedUris = mutableListOf<String>()
            val repository = HistoryRepository(MemoryHistory()).apply {
                attachScratchDirectory(dir)
                attachPendingUriCleaner { uri -> deletedUris += uri; true }
            }
            val kept = setOf(DownloadStatus.QUEUED, DownloadStatus.RUNNING, DownloadStatus.PAUSED)
            fun files(id: String) = listOf("_file", "_file.resume.json", "_file.resume.json.tmp")
                .map { File(dir, Filenames.tempPrefix(id) + it) }
            for (status in DownloadStatus.entries) {
                val pending = if (status == DownloadStatus.COMPLETED) null else "content://media/pending/${status.name}"
                val output = if (status == DownloadStatus.COMPLETED) "content://media/completed/1" else null
                repository.upsert(entry.copy(id = status.name, status = status, outputUri = output, pendingUri = pending))
                files(status.name).forEach { it.writeText("scratch") }
            }
            repository.clear()
            for (status in DownloadStatus.entries) {
                assertEquals(status in kept, repository.getById(status.name) != null)
                files(status.name).forEach { assertEquals(status in kept, it.exists()) }
            }
            assertEquals(
                setOf("content://media/pending/FAILED", "content://media/pending/CANCELLED"),
                deletedUris.toSet(),
            )
            val earlyDeleted = mutableListOf<String>()
            val early = HistoryRepository(MemoryHistory())
            early.upsert(entry.copy(status = DownloadStatus.FAILED, pendingUri = "content://media/pending/early"))
            files(entry.id).forEach { it.writeText("scratch") }
            early.clear()
            early.attachScratchDirectory(dir)
            early.attachPendingUriCleaner { uri -> earlyDeleted += uri; true }
            files(entry.id).forEach { assertEquals(false, it.exists()) }
            assertEquals(listOf("content://media/pending/early"), earlyDeleted)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `entry to entity and back is lossless including pendingUri`() {
        assertEquals(entry, entry.toEntity().toDomain())
        val withPending = entry.copy(pendingUri = "content://media/external/video/media/42")
        assertEquals(withPending, withPending.toEntity().toDomain())
    }

    @Test
    fun `pendingUri column matches nullable MIGRATION_2_3 without explicit SQL default mismatch`() {
        val field = DownloadEntity::class.java.getDeclaredField("pendingUri")
        val columnInfo = field.getAnnotation(androidx.room.ColumnInfo::class.java)
        assertEquals(null, columnInfo)
        assertEquals(2, FetchlyDatabase.MIGRATION_2_3.startVersion)
        assertEquals(3, FetchlyDatabase.MIGRATION_2_3.endVersion)
    }

    @Test
    fun `entity carries the work name the queue uses`() {
        assertEquals("fetchly_abc-123", entry.toEntity().workName)
    }

    @Test
    fun `unknown enum names fall back instead of crashing`() {
        val entity = entry.toEntity().copy(
            platform = "MYSPACE",
            mediaType = "HOLOGRAM",
            kind = "MIRAGE",
            status = "EXPLODED",
        )

        val decoded = entity.toDomain()

        assertEquals(Platform.OTHER, decoded.platform)
        assertEquals(MediaType.VIDEO, decoded.mediaType)
        assertEquals(QualityKind.VIDEO, decoded.kind)
        assertEquals(DownloadStatus.FAILED, decoded.status)
    }

    @Test
    fun `corrupt stream json yields an empty signature, not a crash`() {
        val entity = entry.toEntity()
            .copy(signatureJson = "{broken", streamUrlsJson = "[broken")

        assertTrue(entity.toDomain().signature.isEmpty())
    }

    @Test
    fun `stored signature still matches a freshly resolved option`() {
        val stored = entry.toEntity().toDomain().signature

        val freshOption = QualityOption(
            id = "v1080",
            label = "1080p",
            kind = QualityKind.VIDEO,
            container = "mp4",
            streams = listOf(
                video.copy(formatId = "9999", url = "https://cdn.example.invalid/fresh/9999"),
                audio.copy(formatId = "8888", url = "https://cdn.example.invalid/fresh/8888"),
            ),
            needsMerge = true,
            sizeBytes = null,
        )

        assertEquals("v1080", OptionMatcher.match(stored, listOf(freshOption))?.id)
    }
}

private class MemoryHistory : HistoryDao {
    private val rows = mutableMapOf<String, DownloadEntity>()
    override fun observeAll() = flowOf(rows.values.toList())
    override suspend fun getById(id: String) = rows[id]
    override suspend fun upsert(entity: DownloadEntity) { rows[entity.id] = entity }
    override suspend fun delete(id: String) { rows.remove(id) }
    override suspend fun clear() {
        rows.values.removeAll { it.status in listOf("COMPLETED", "FAILED", "CANCELLED") }
    }
    override suspend fun cancelIfActive(id: String, updatedAt: Long): Int {
        val active = rows[id]?.takeIf { it.status in listOf("QUEUED", "RUNNING") } ?: return 0
        upsert(active.copy(status = "CANCELLED"))
        return 1
    }
    override suspend fun setCompleted(id: String, uri: String, name: String, path: String, size: Long?, updatedAt: Long): Int {
        val active = rows[id]?.takeIf { it.status in listOf("QUEUED", "RUNNING") } ?: return 0
        upsert(active.copy(status = "COMPLETED", outputUri = uri, outputName = name, outputPath = path, pendingUri = null))
        return 1
    }
    override suspend fun setPendingUri(id: String, uri: String, updatedAt: Long): Int {
        val active = rows[id]?.takeIf { it.status in listOf("QUEUED", "RUNNING") } ?: return 0
        upsert(active.copy(pendingUri = uri, updatedAt = updatedAt))
        return 1
    }
    override suspend fun clearPendingUri(id: String, uri: String, updatedAt: Long): Int {
        val matched = rows[id]?.takeIf { it.pendingUri == uri } ?: return 0
        upsert(matched.copy(pendingUri = null, updatedAt = updatedAt))
        return 1
    }
    override suspend fun listOrphanedPending(): List<DownloadEntity> =
        rows.values.filter { it.pendingUri != null && it.status in listOf("FAILED", "CANCELLED") }
    override suspend fun claim(id: String, updatedAt: Long): Int = error("unused")
    override suspend fun pauseIfActive(id: String, updatedAt: Long): Int = error("unused")
    override suspend fun saveProgress(id: String, bytes: Long, total: Long) = error("unused")
    override suspend fun setStatus(id: String, status: String, message: String?, raw: String?, updatedAt: Long) = error("unused")
    override suspend fun finish(id: String, status: String, message: String?, raw: String?, updatedAt: Long): Int = error("unused")
}
