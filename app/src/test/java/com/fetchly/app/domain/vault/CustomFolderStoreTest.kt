package com.fetchly.app.domain.vault

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CustomFolderStoreTest {

    @Test
    fun inMemoryStorePersistsAndClearsSafUri() = runTest {
        val store = InMemoryCustomFolderStore()
        assertNull(store.customFolderUri.first())
        assertNull(store.customFolderLabel.first())

        val uri = "content://com.android.externalstorage.documents/tree/primary%3ADownload%2FFetchly"
        store.setCustomFolder(uri)

        assertEquals(uri, store.customFolderUri.first())
        assertEquals("Download/Fetchly", store.customFolderLabel.first())

        store.clearCustomFolder()
        assertNull(store.customFolderUri.first())
        assertNull(store.customFolderLabel.first())
    }

    @Test
    fun formatSafFolderLabelHandlesPrimaryAndFallbacks() {
        assertEquals(
            "Download/Fetchly",
            formatSafFolderLabel("content://com.android.externalstorage.documents/tree/primary%3ADownload%2FFetchly"),
        )
        assertEquals(
            "SDCARD:Videos/Clips",
            formatSafFolderLabel("content://com.android.externalstorage.documents/tree/SDCARD%3AVideos%2FClips"),
        )
        assertEquals(DEFAULT_FOLDER_LABEL, formatSafFolderLabel(null))
        assertEquals(DEFAULT_FOLDER_LABEL, formatSafFolderLabel("   "))
    }
}
