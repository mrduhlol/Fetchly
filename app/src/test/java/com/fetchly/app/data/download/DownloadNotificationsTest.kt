package com.fetchly.app.data.download

import com.fetchly.app.domain.model.DownloadStatus
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class DownloadNotificationsTest {
    @Test fun `worker cannot repost retry after pause cancel or deletion`() = runTest {
        val posted = mutableListOf<DownloadStatus?>()
        for (status in listOf(DownloadStatus.QUEUED, DownloadStatus.PAUSED, DownloadStatus.CANCELLED, null)) {
            DownloadNotifications.postTerminalIfCurrent({ status == DownloadStatus.QUEUED }) { posted.add(status) }
        }
        assertEquals(listOf(DownloadStatus.QUEUED), posted)
    }

    @Test fun `external messages and URL titles are safe even without error classification`() {
        assertEquals("Fetchly", DownloadErrors.safeMessage("https://cdn.invalid/secret", "Fetchly"))
        assertEquals("The download failed. Try again later.", DownloadErrors.safeMessage("Bearer abc"))
        assertEquals("Try again later.", DownloadErrors.safeMessage("Try again later."))
    }

    /**
     * WorkManager cancels the foreground notification id itself when the work
     * ends; a terminal notification that reused it would be wiped instantly.
     */
    @Test
    fun `terminal notifications use an id WorkManager does not cancel`() {
        assertNotEquals(
            DownloadNotifications.idFor("a-download-id"),
            DownloadNotifications.terminalIdFor("a-download-id"),
        )
    }
}
