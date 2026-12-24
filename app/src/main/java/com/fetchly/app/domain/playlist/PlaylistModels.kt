package com.fetchly.app.domain.playlist

data class PlaylistEntry(
    val id: String,
    val title: String,
    val url: String,
    val durationSeconds: Int,
    val uploader: String,
    val thumbnailUrl: String,
) {
    val formattedDuration: String
        get() {
            if (durationSeconds <= 0) return ""
            val hours = durationSeconds / 3600
            val minutes = (durationSeconds % 3600) / 60
            val seconds = durationSeconds % 60
            return if (hours > 0) {
                "%d:%02d:%02d".format(hours, minutes, seconds)
            } else {
                "%d:%02d".format(minutes, seconds)
            }
        }
}

data class PlaylistSummary(
    val title: String,
    val uploader: String,
    val sourceUrl: String,
    val entries: List<PlaylistEntry>,
    val truncated: Boolean = false,
) {
    val entryCount: Int
        get() = entries.size

    val totalDurationSeconds: Int
        get() = entries.sumOf { it.durationSeconds.coerceAtLeast(0) }
}

data class PlaylistSelectionState(
    val entries: List<PlaylistEntry>,
    val selectedIds: Set<String> = entries.mapTo(linkedSetOf()) { it.id },
) {
    val selectedCount: Int
        get() = entries.count { it.id in selectedIds }

    val allSelected: Boolean
        get() = entries.isNotEmpty() && selectedCount == entries.size

    val noneSelected: Boolean
        get() = selectedCount == 0

    val selectedEntries: List<PlaylistEntry>
        get() = entries.filter { it.id in selectedIds }

    val selectedUrls: List<String>
        get() = selectedEntries.map { it.url }

    fun toggle(entryId: String): PlaylistSelectionState {
        val next = selectedIds.toMutableSet()
        if (!next.add(entryId)) {
            next.remove(entryId)
        }
        return copy(selectedIds = next)
    }

    fun selectAll(): PlaylistSelectionState =
        copy(selectedIds = entries.mapTo(linkedSetOf()) { it.id })

    fun deselectAll(): PlaylistSelectionState =
        copy(selectedIds = emptySet())

    fun invertSelection(): PlaylistSelectionState {
        val inverted = entries.mapNotNull { entry ->
            entry.id.takeIf { it !in selectedIds }
        }.toSet()
        return copy(selectedIds = inverted)
    }

    companion object {
        fun fromSummary(
            summary: PlaylistSummary,
            selectAllByDefault: Boolean = true,
        ): PlaylistSelectionState = PlaylistSelectionState(
            entries = summary.entries,
            selectedIds = if (selectAllByDefault) {
                summary.entries.mapTo(linkedSetOf()) { it.id }
            } else {
                emptySet()
            },
        )
    }
}
