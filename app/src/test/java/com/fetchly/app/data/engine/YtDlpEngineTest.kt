package com.fetchly.app.data.engine

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class YtDlpEngineTest {

    private lateinit var tempRoot: File
    private lateinit var destDir: File

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("fetchly-ytdlp-test").toFile()
        destDir = File(tempRoot, "dest").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        tempRoot.deleteRecursively()
    }

    @Test
    fun `parseDownloadResult accepts regular file inside destination directory`() {
        val output = File(destDir, "clip.mp4").apply { writeText("ok") }
        val raw = JSONObject().put("ok", true).put("path", output.absolutePath).toString()

        val result = YtDlpEngine.parseDownloadResult(raw, destDir)

        assertTrue(result is EngineDownload.Ok)
        assertEquals(output.canonicalFile, (result as EngineDownload.Ok).file)
    }

    @Test
    fun `parseDownloadResult rejects traversal, sibling prefix, and directory paths`() {
        val outside = File(tempRoot, "outside.mp4").apply { writeText("escape") }
        val traversalPath = File(destDir, "../outside.mp4").path
        val traversalJson = JSONObject().put("ok", true).put("path", traversalPath).toString()
        assertTrue(YtDlpEngine.parseDownloadResult(traversalJson, destDir) is EngineDownload.Failed)

        val siblingDir = File(tempRoot, "dest2").apply { mkdirs() }
        val siblingFile = File(siblingDir, "clip.mp4").apply { writeText("sibling") }
        val siblingJson = JSONObject().put("ok", true).put("path", siblingFile.absolutePath).toString()
        assertTrue(YtDlpEngine.parseDownloadResult(siblingJson, destDir) is EngineDownload.Failed)

        val nestedDir = File(destDir, "subdir").apply { mkdirs() }
        val dirJson = JSONObject().put("ok", true).put("path", nestedDir.absolutePath).toString()
        assertTrue(YtDlpEngine.parseDownloadResult(dirJson, destDir) is EngineDownload.Failed)
    }

    @Test
    fun `runMaintenance propagates real startup errors instead of masking them`() {
        val raw = YtDlpEngine.runMaintenance(
            action = "status",
            updatesDir = destDir.absolutePath,
            loadVersion = { throw IllegalStateException("Chaquopy native init failed") },
            invokeUpdates = { _, _, _ -> error("should not invoke updates after startup failure") },
        )
        val parsed = JSONObject(raw)
        assertFalse(parsed.getBoolean("ok"))
        assertEquals("Chaquopy native init failed", parsed.getString("error"))
    }

    @Test
    fun `runMaintenance rejects invalid actions and rethrows cancellation`() {
        try {
            YtDlpEngine.runMaintenance(
                action = "invalid",
                updatesDir = destDir.absolutePath,
                loadVersion = { "2026.10.26" },
                invokeUpdates = { _, _, _ -> "{}" },
            )
            fail("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
            // Expected
        }

        try {
            YtDlpEngine.runMaintenance(
                action = "check",
                updatesDir = destDir.absolutePath,
                loadVersion = { throw CancellationException("cancelled") },
                invokeUpdates = { _, _, _ -> "{}" },
            )
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            // Expected
        }
    }
}
