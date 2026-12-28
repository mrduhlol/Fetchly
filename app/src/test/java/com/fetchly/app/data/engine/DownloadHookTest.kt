package com.fetchly.app.data.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadHookTest {

    @Test
    fun `update clamps non-finite and negative speeds to zero`() {
        val seen = mutableListOf<DownloadProgress>()
        val hook = DownloadHook { seen += it }

        hook.update(100L, 1000L, Double.NaN)
        hook.update(200L, 1000L, Double.POSITIVE_INFINITY)
        hook.update(300L, 1000L, Double.NEGATIVE_INFINITY)
        hook.update(-5L, -10L, -42.5)
        hook.update(400L, 1000L, 1234.5)

        assertEquals(5, seen.size)
        assertEquals(0.0, seen[0].speedBytesPerSecond, 0.0)
        assertEquals(0.0, seen[1].speedBytesPerSecond, 0.0)
        assertEquals(0.0, seen[2].speedBytesPerSecond, 0.0)
        assertEquals(0L, seen[3].downloadedBytes)
        assertEquals(0L, seen[3].totalBytes)
        assertEquals(0.0, seen[3].speedBytesPerSecond, 0.0)
        assertEquals(1234.5, seen[4].speedBytesPerSecond, 0.0)
    }

    @Test
    fun `requestCancel stops subsequent progress callbacks`() {
        val seen = mutableListOf<DownloadProgress>()
        val hook = DownloadHook { seen += it }

        hook.requestCancel()
        hook.update(500L, 1000L, 100.0)

        assertTrue(hook.shouldCancel())
        assertTrue(seen.isEmpty())
    }
}
