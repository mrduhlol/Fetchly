package com.fetchly.app.ui.components.clip

import androidx.compose.runtime.Immutable
import java.util.Locale

/**
 * Formats a duration in seconds as `MM:SS` (for durations under 1 hour) or `HH:MM:SS`.
 * Negative values are clamped to `00:00`.
 */
fun formatTimestamp(sec: Long): String {
    val safeSec = sec.coerceAtLeast(0L)
    val hours = safeSec / 3600L
    val minutes = (safeSec % 3600L) / 60L
    val seconds = safeSec % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}

/**
 * Quick trim presets for [ClipRange].
 */
enum class ClipPreset(val label: String) {
    FULL("Full"),
    FIRST_30S("First 30s"),
    MIDDLE_60S("Middle 60s"),
    LAST_30S("Last 30s");

    fun apply(totalDurationSec: Long): ClipRange = when (this) {
        FULL -> ClipRange.full(totalDurationSec)
        FIRST_30S -> ClipRange.first30s(totalDurationSec)
        MIDDLE_60S -> ClipRange.middle60s(totalDurationSec)
        LAST_30S -> ClipRange.last30s(totalDurationSec)
    }

    companion object {
        /**
         * Returns the single preset matching [range], or `null` when disabled or custom.
         * Enum declaration order gives [FULL] precedence when short media collapses presets.
         */
        fun matching(range: ClipRange): ClipPreset? {
            if (range.totalDurationSec <= 0L) return null
            return entries.firstOrNull { it.apply(range.totalDurationSec) == range }
        }
    }
}

/**
 * Immutable clip/trim range over a media item of [totalDurationSec] seconds.
 *
 * Invariants enforced on construction:
 * - `totalDurationSec >= 0`
 * - `0 <= startSec <= endSec <= totalDurationSec`
 *
 * Use [ClipRange.clamped] when constructing from untrusted or slider-driven values.
 */
@Immutable
data class ClipRange(
    val startSec: Long,
    val endSec: Long,
    val totalDurationSec: Long,
) {
    init {
        require(totalDurationSec >= 0L) {
            "totalDurationSec must be >= 0, was $totalDurationSec"
        }
        require(startSec in 0L..totalDurationSec) {
            "startSec ($startSec) must be within 0..$totalDurationSec"
        }
        require(endSec in startSec..totalDurationSec) {
            "endSec ($endSec) must be within $startSec..$totalDurationSec"
        }
    }

    val durationSec: Long
        get() = endSec - startSec

    val isFullRange: Boolean
        get() = startSec == 0L && endSec == totalDurationSec

    val formattedStart: String
        get() = formatTimestamp(startSec)

    val formattedEnd: String
        get() = formatTimestamp(endSec)

    val formattedDuration: String
        get() = formatTimestamp(durationSec)

    /**
     * Returns a new [ClipRange] with [newStartSec] and [newEndSec] clamped to [totalDurationSec].
     */
    fun withClampedRange(newStartSec: Long, newEndSec: Long): ClipRange =
        clamped(newStartSec, newEndSec, totalDurationSec)

    /**
     * Formats this range as a yt-dlp `--download-sections` argument, e.g. `*00:15-00:45`.
     */
    fun toDownloadSectionsArg(): String =
        "*${formatTimestamp(startSec)}-${formatTimestamp(endSec)}"

    /**
     * Returns the yt-dlp `--download-sections` argument, or `null` if the full media is selected,
     * [totalDurationSec] is `0`, or the range has zero duration (`startSec >= endSec`).
     */
    fun toDownloadSectionsArgOrNull(): String? =
        if (isFullRange || totalDurationSec <= 0L || startSec >= endSec) null else toDownloadSectionsArg()

    fun first30s(): ClipRange = first30s(totalDurationSec)
    fun last30s(): ClipRange = last30s(totalDurationSec)
    fun middle60s(): ClipRange = middle60s(totalDurationSec)
    fun full(): ClipRange = full(totalDurationSec)

    companion object {
        /**
         * Creates a valid [ClipRange] by clamping [totalDurationSec], [startSec], and [endSec].
         * If the clamped [startSec] exceeds the clamped [endSec], [endSec] is raised to [startSec].
         */
        fun clamped(
            startSec: Long,
            endSec: Long,
            totalDurationSec: Long,
        ): ClipRange {
            val safeTotal = totalDurationSec.coerceAtLeast(0L)
            val clampedStart = startSec.coerceIn(0L, safeTotal)
            val clampedEnd = endSec.coerceIn(clampedStart, safeTotal)
            return ClipRange(
                startSec = clampedStart,
                endSec = clampedEnd,
                totalDurationSec = safeTotal,
            )
        }

        fun full(totalDurationSec: Long): ClipRange =
            clamped(startSec = 0L, endSec = totalDurationSec, totalDurationSec = totalDurationSec)

        fun first30s(totalDurationSec: Long): ClipRange {
            val safeTotal = totalDurationSec.coerceAtLeast(0L)
            return clamped(
                startSec = 0L,
                endSec = minOf(30L, safeTotal),
                totalDurationSec = safeTotal,
            )
        }

        fun last30s(totalDurationSec: Long): ClipRange {
            val safeTotal = totalDurationSec.coerceAtLeast(0L)
            return clamped(
                startSec = (safeTotal - 30L).coerceAtLeast(0L),
                endSec = safeTotal,
                totalDurationSec = safeTotal,
            )
        }

        fun middle60s(totalDurationSec: Long): ClipRange {
            val safeTotal = totalDurationSec.coerceAtLeast(0L)
            if (safeTotal <= 60L) {
                return full(safeTotal)
            }
            val start = (safeTotal - 60L) / 2L
            return clamped(
                startSec = start,
                endSec = start + 60L,
                totalDurationSec = safeTotal,
            )
        }
    }
}
