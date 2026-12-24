package com.fetchly.app.domain.quickfetch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickFetchPresetStoreTest {
    private class InMemoryStorage : QuickFetchStorage {
        private val map = mutableMapOf<String, String>()
        override fun getString(key: String, default: String?): String? = map[key] ?: default
        override fun putString(key: String, value: String) {
            map[key] = value
        }
    }

    @Test
    fun returnsDefaultPresetsWhenStorageEmpty() {
        val store = QuickFetchPresetStore(InMemoryStorage())
        val presets = store.getPresets()
        assertEquals(3, presets.size)
        assertEquals("Best 1080p MP4", presets[0].label)
        assertEquals("320k MP3 + Cover", presets[1].label)
        assertTrue(presets[1].embedCoverArt)
        assertEquals(320, presets[1].audioBitrateKbps)
        assertEquals("720p Compact", presets[2].label)
        assertEquals(720, presets[2].maxHeight)
        assertEquals(DefaultQuickFetchPresets.BEST_1080P_MP4.id, store.getSelectedPresetId())
    }

    @Test
    fun selectsAndPersistsPresetAcrossReads() {
        val store = QuickFetchPresetStore(InMemoryStorage())
        val selected = store.selectPreset(DefaultQuickFetchPresets.MP3_320K_COVER.id)
        assertNotNull(selected)
        assertEquals(DefaultQuickFetchPresets.MP3_320K_COVER.id, store.getSelectedPresetId())
        assertEquals("320k MP3 + Cover", store.getSelectedPreset().label)
        assertNull(store.selectPreset("nonexistent"))
    }

    @Test
    fun upsertsUpdatesAndRemovesCustomPresets() {
        val store = QuickFetchPresetStore(InMemoryStorage())
        val custom = QuickFetchPreset(
            id = "custom_4k",
            label = "4K Master",
            shortLabel = "4K",
            mode = QuickFetchMediaMode.VIDEO,
            container = "mkv",
            maxHeight = 2160,
        )
        store.upsertPreset(custom)
        assertEquals(4, store.getPresets().size)
        store.selectPreset("custom_4k")
        assertEquals("custom_4k", store.getSelectedPresetId())

        val updated = custom.copy(label = "4K HDR Master")
        store.upsertPreset(updated)
        assertEquals(4, store.getPresets().size)
        assertEquals("4K HDR Master", store.getSelectedPreset().label)

        store.removePreset("custom_4k")
        assertEquals(3, store.getPresets().size)
        assertEquals(DefaultQuickFetchPresets.BEST_1080P_MP4.id, store.getSelectedPresetId())
    }

    @Test
    fun codecRoundTripsAndFallsBackOnMalformedJson() {
        val encoded = QuickFetchPresetCodec.encode(DefaultQuickFetchPresets.all)
        val decoded = QuickFetchPresetCodec.decode(encoded)
        assertEquals(DefaultQuickFetchPresets.all, decoded)

        assertEquals(DefaultQuickFetchPresets.all, QuickFetchPresetCodec.decode("not valid json"))
        assertEquals(DefaultQuickFetchPresets.all, QuickFetchPresetCodec.decode("[]"))
    }

    @Test
    fun resetDefaultsRestoresBuiltInPresetsAndSelection() {
        val store = QuickFetchPresetStore(InMemoryStorage())
        store.upsertPreset(
            QuickFetchPreset(
                id = "custom_opus",
                label = "Opus Audio",
                shortLabel = "Opus",
                mode = QuickFetchMediaMode.AUDIO,
                container = "opus",
                audioBitrateKbps = 160,
            ),
        )
        store.selectPreset("custom_opus")
        val reset = store.resetDefaults()
        assertEquals(DefaultQuickFetchPresets.all, reset)
        assertEquals(DefaultQuickFetchPresets.BEST_1080P_MP4.id, store.getSelectedPresetId())
    }
}
