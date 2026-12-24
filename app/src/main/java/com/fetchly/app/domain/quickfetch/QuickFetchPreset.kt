package com.fetchly.app.domain.quickfetch

enum class QuickFetchMediaMode {
    VIDEO,
    AUDIO,
}

data class QuickFetchPreset(
    val id: String,
    val label: String,
    val shortLabel: String,
    val mode: QuickFetchMediaMode,
    val container: String,
    val maxHeight: Int? = null,
    val audioBitrateKbps: Int? = null,
    val embedCoverArt: Boolean = false,
    val isBuiltIn: Boolean = false,
)

object DefaultQuickFetchPresets {
    val BEST_1080P_MP4 = QuickFetchPreset(
        id = "preset_1080p_mp4",
        label = "Best 1080p MP4",
        shortLabel = "1080p MP4",
        mode = QuickFetchMediaMode.VIDEO,
        container = "mp4",
        maxHeight = 1080,
        audioBitrateKbps = null,
        embedCoverArt = false,
        isBuiltIn = true,
    )

    val MP3_320K_COVER = QuickFetchPreset(
        id = "preset_320k_mp3_cover",
        label = "320k MP3 + Cover",
        shortLabel = "320k MP3",
        mode = QuickFetchMediaMode.AUDIO,
        container = "mp3",
        maxHeight = null,
        audioBitrateKbps = 320,
        embedCoverArt = true,
        isBuiltIn = true,
    )

    val COMPACT_720P = QuickFetchPreset(
        id = "preset_720p_compact",
        label = "720p Compact",
        shortLabel = "720p",
        mode = QuickFetchMediaMode.VIDEO,
        container = "mp4",
        maxHeight = 720,
        audioBitrateKbps = 128,
        embedCoverArt = false,
        isBuiltIn = true,
    )

    val all: List<QuickFetchPreset> = listOf(
        BEST_1080P_MP4,
        MP3_320K_COVER,
        COMPACT_720P,
    )
}
