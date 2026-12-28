package com.fetchly.app.data.download

import com.fetchly.app.data.engine.DownloadProgress
import com.fetchly.app.domain.model.DownloadStatus
import com.fetchly.app.domain.model.QualityKind
import com.fetchly.app.domain.model.QualityOption
import com.fetchly.app.domain.model.StreamRef
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class DownloadWorkerTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun `conversion skips source size but still rejects empty or disguised output`() {
        val source = temp.newFile("source.mp3")
        val output = temp.newFile("converted.mp3")
        val stream = StreamRef("direct", "url", "mp3", "none", "mp3", null, 320, 1000)
        val option = QualityOption("id", "96 kbps", QualityKind.AUDIO, "mp3", listOf(stream), false, 1000)
        fun verify(file: File) = verifyDownload(file, listOf(source), option, null)
        assertNotNull(verify(output))
        output.writeText("<html>Login required</html>")
        assertNotNull(verify(output))
        output.writeBytes("ID3".toByteArray() + ByteArray(100))
        assertNull(verify(output))
        source.writeBytes("ID3".toByteArray() + ByteArray(946))
        assertTrue(verify(source)!!.raw!!.contains("short file"))
        source.appendBytes(byteArrayOf(0))
        assertNull(verify(source))
    }

    @Test fun `only changed byte counts reach history including the final flush`() = runTest {
        val writes = mutableListOf<Pair<Long, Long>>()
        val saved = SavedProgress(10, 100) { bytes, total -> writes += bytes to total }
        saved.update(DownloadProgress(10, 100, 100.0))
        saved.update(DownloadProgress(10, 120, 200.0))
        saved.update(DownloadProgress(11, 120, 200.0))
        saved.update(DownloadProgress(11, 120, 0.0))
        assertEquals(listOf(10L to 120L, 11L to 120L), writes)
    }

    @Test fun `cancelled merge keeps run gate until native completion`() = runTest {
        val finished = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val attempt = launch {
            DownloadRunGate.serial("merge") {
                try {
                    awaitCancellation()
                } finally {
                    cancelAndAwaitMerge(finished) { events += "cancel" }
                }
            }
        }
        runCurrent()
        attempt.cancel()
        launch { DownloadRunGate.serial("merge") { events += "resumed" } }
        runCurrent()
        assertEquals(listOf("cancel"), events)
        finished.complete(Unit)
        runCurrent()
        assertEquals(listOf("cancel", "resumed"), events)
    }

    @Test fun `missing native callback cannot block forever`() = runTest {
        cancelAndAwaitMerge(CompletableDeferred()) {}
        assertEquals(5000L, testScheduler.currentTime)
    }

    @Test fun `terminal cleanup keeps only usable checkpoint pairs and discards rejected bytes`() {
        val valid = temp.newFile("job_video.mp4")
        val state = HttpDownloadState.open(valid, "url", "url", 1024, "\"v1\"", 1)
        RandomAccessFile(valid, "rw").use {
            it.write(ByteArray(64))
            state.checkpoint(0, 64, it)
        }
        val sidecar = HttpDownloadState.sidecar(valid)
        val other = temp.newFile("other_video.mp4")
        for (status in listOf(DownloadStatus.FAILED, DownloadStatus.CANCELLED)) {
            val orphan = temp.newFile("job_merged.mp3")
            val invalid = temp.newFile("job_broken.mp4")
            HttpDownloadState.sidecar(invalid).writeText("broken")
            val empty = temp.newFile("job_empty.mp4")
            HttpDownloadState.open(empty, "url", "url", 1024, "\"v1\"", 1)
            cleanupDownloadFiles(temp.root, "job", status, direct = true)
            assertTrue(valid.exists() && sidecar.exists() && other.exists())
            assertFalse(orphan.exists() || invalid.exists() || HttpDownloadState.sidecar(invalid).exists())
            assertFalse(empty.exists() || HttpDownloadState.sidecar(empty).exists())
        }
        discardRejectedFile(valid)
        assertFalse(valid.exists() || sidecar.exists())
    }
}
