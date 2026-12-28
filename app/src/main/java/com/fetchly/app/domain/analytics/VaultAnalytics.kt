package com.fetchly.app.domain.analytics

data class VaultMediaRecord(
    val id: String,
    val title: String,
    val platform: String,
    val mediaType: String,
    val sizeBytes: Long,
    val createdAtMillis: Long,
    val wasDuplicateReused: Boolean = false,
    val durationSeconds: Long? = null,
)

data class PlatformShare(val platform: String, val count: Int, val bytes: Long)

data class MediaTypeShare(val mediaType: String, val count: Int, val bytes: Long)

data class DailyActivity(val epochDay: Long, val count: Int, val bytes: Long)

data class VaultInsights(
    val totalBytesFetched: Long,
    val totalItems: Int,
    val totalDurationSeconds: Long,
    val platformShares: List<PlatformShare>,
    val mediaTypeShares: List<MediaTypeShare>,
    val dailyActivity: List<DailyActivity>,
    val currentStreakDays: Int,
    val longestStreakDays: Int,
    val estimatedBytesSaved: Long,
    val largestFiles: List<VaultMediaRecord>,
)

object VaultAnalyticsEngine {
    private const val DAY_MILLIS = 86_400_000L
    private const val WINDOW_DAYS = 28

    private fun saturatingAdd(a: Long, b: Long): Long {
        if (b <= 0L) return a
        return if (a > Long.MAX_VALUE - b) Long.MAX_VALUE else a + b
    }

    private class Totals(var count: Int = 0, var bytes: Long = 0) {
        fun add(size: Long) {
            if (count < Int.MAX_VALUE) count++
            bytes = saturatingAdd(bytes, size)
        }
    }

    private fun <K> MutableMap<K, Totals>.record(key: K, size: Long) {
        getOrPut(key) { Totals() }.add(size)
    }

    /**
     * Counts logical fetches through now, including reuse. Reuse saves the reported
     * size and creates no additional cleanup candidate. Negative measurements count
     * as zero. Days use UTC, oldest first, and a streak stays live through today
     * if yesterday was active.
     */
    fun analyze(records: List<VaultMediaRecord>, nowMillis: Long): VaultInsights {
        val today = nowMillis.floorDiv(DAY_MILLIS)
        val total = Totals()
        val platforms = mutableMapOf<String, Totals>()
        val types = mutableMapOf<String, Totals>()
        val days = mutableMapOf<Long, Totals>()
        val largest = mutableListOf<VaultMediaRecord>()
        val bySize = compareByDescending<VaultMediaRecord> { it.sizeBytes }.thenBy { it.id }
        var duration = 0L
        var saved = 0L

        for (record in records) {
            if (record.createdAtMillis > nowMillis) continue
            val size = record.sizeBytes.coerceAtLeast(0)
            total.add(size)
            duration = saturatingAdd(duration, record.durationSeconds?.coerceAtLeast(0) ?: 0L)
            platforms.record(record.platform, size)
            types.record(record.mediaType, size)
            days.record(record.createdAtMillis.floorDiv(DAY_MILLIS), size)
            if (record.wasDuplicateReused) {
                saved = saturatingAdd(saved, size)
            } else if (size > 0) {
                largest.add(record)
                largest.sortWith(bySize)
                if (largest.size > 5) largest.removeAt(5)
            }
        }

        var longest = 0
        var current = 0
        for (start in days.keys) {
            if (start - 1 in days) continue
            var end = start
            while (end + 1 in days) end++
            val length = (end - start + 1).toInt()
            longest = maxOf(longest, length)
            if (end >= today - 1) current = length
        }

        val byBytes = compareByDescending<Map.Entry<String, Totals>> { it.value.bytes }
            .thenBy { it.key }
        return VaultInsights(
            totalBytesFetched = total.bytes,
            totalItems = total.count,
            totalDurationSeconds = duration,
            platformShares = platforms.entries.sortedWith(byBytes).map { (name, stats) ->
                PlatformShare(name, stats.count, stats.bytes)
            },
            mediaTypeShares = types.entries.sortedWith(byBytes).map { (name, stats) ->
                MediaTypeShare(name, stats.count, stats.bytes)
            },
            dailyActivity = List(WINDOW_DAYS) { index ->
                val day = today - WINDOW_DAYS + 1 + index
                val stats = days[day]
                DailyActivity(day, stats?.count ?: 0, stats?.bytes ?: 0L)
            },
            currentStreakDays = current,
            longestStreakDays = longest,
            estimatedBytesSaved = saved,
            largestFiles = largest,
        )
    }
}
