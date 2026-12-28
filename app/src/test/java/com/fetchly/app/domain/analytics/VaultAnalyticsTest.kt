package com.fetchly.app.domain.analytics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultAnalyticsTest {
    private val day = 86_400_000L
    private val now = 100 * day

    private fun item(daysAgo: Int, size: Long = 10L, id: String = daysAgo.toString()) =
        VaultMediaRecord(id, "File $id", "A", "video", size, now - daysAgo * day)

    private fun analyze(vararg items: VaultMediaRecord) =
        VaultAnalyticsEngine.analyze(items.toList(), now)

    @Test
    fun emptyVaultIncludesEveryDay() {
        assertEquals(
            VaultInsights(
                0L, 0, 0L, emptyList(), emptyList(),
                (73L..100L).map { DailyActivity(it, 0, 0L) },
                0, 0, 0L, emptyList(),
            ),
            analyze(),
        )
    }

    @Test
    fun logicalTotalsIncludeReusesAndGroupByBytesThenName() {
        val original = item(2, 3_000_000_000L).copy(durationSeconds = 90)
        val reused = original.copy(id = "reuse", wasDuplicateReused = true)
        val audio = item(1, 6_000_000_000L).copy(platform = "B", mediaType = "audio")
        val result = analyze(audio, reused, original)
        assertEquals(3, result.totalItems)
        assertEquals(12_000_000_000L, result.totalBytesFetched)
        assertEquals(180L, result.totalDurationSeconds)
        assertEquals(3_000_000_000L, result.estimatedBytesSaved)
        assertEquals(listOf(audio, original), result.largestFiles)
        assertEquals(
            listOf(PlatformShare("A", 2, 6_000_000_000L), PlatformShare("B", 1, 6_000_000_000L)),
            result.platformShares,
        )
        assertEquals(
            listOf(MediaTypeShare("audio", 1, 6_000_000_000L), MediaTypeShare("video", 2, 6_000_000_000L)),
            result.mediaTypeShares,
        )
    }

    @Test
    fun windowIncludesTodayAndPrevious27DaysOnly() {
        val result = analyze(
            item(28), item(27), item(0), item(0, 20, "yesterday").copy(createdAtMillis = now - 1),
            item(1, 30), item(0, 100).copy(createdAtMillis = now + 1),
        )
        assertEquals(5, result.totalItems)
        assertEquals(80L, result.totalBytesFetched)
        assertEquals(28, result.dailyActivity.size)
        assertEquals(DailyActivity(73, 1, 10), result.dailyActivity.first())
        assertEquals(DailyActivity(99, 2, 50), result.dailyActivity[26])
        assertEquals(DailyActivity(100, 1, 10), result.dailyActivity.last())
        assertEquals(2, result.currentStreakDays)
    }

    @Test
    fun streaksUseDistinctDaysAcrossAllHistory() {
        val history = (40..74).map { item(it) }
        val result = VaultAnalyticsEngine.analyze(
            listOf(item(2), item(1), item(2, id = "another"), item(3)) + history, now,
        )
        assertEquals(35, result.longestStreakDays)
        assertEquals(3, result.currentStreakDays)
        assertEquals(0, analyze(item(2), item(3)).currentStreakDays)
        assertEquals(35, VaultAnalyticsEngine.analyze(history, now - 40 * day).currentStreakDays)
    }

    @Test
    fun cleanupKeepsFiveLargestWithStableTieBreak() {
        val files = (1..7).map { item(it, it.toLong()) } + item(8, 3, "a")
        val result = VaultAnalyticsEngine.analyze(files.reversed(), now)
        assertEquals(listOf("7", "6", "5", "4", "3"), result.largestFiles.map { it.id })
        assertEquals(result, VaultAnalyticsEngine.analyze(files, now))
    }

    @Test
    fun unknownMeasurementsCannotReduceTotals() {
        val result = analyze(item(0, -1).copy(durationSeconds = -1, wasDuplicateReused = true))
        assertEquals(0L, result.totalBytesFetched)
        assertEquals(0L, result.totalDurationSeconds)
        assertEquals(0L, result.estimatedBytesSaved)
        assertEquals(DailyActivity(100, 1, 0), result.dailyActivity.last())
        assertTrue(result.largestFiles.isEmpty())
    }

    @Test
    fun midnightBeforeEpochBelongsToPreviousDay() {
        val result = VaultAnalyticsEngine.analyze(listOf(item(0).copy(createdAtMillis = -1)), 0)
        assertEquals(DailyActivity(-1, 1, 10), result.dailyActivity[26])
        assertEquals(DailyActivity(0, 0, 0), result.dailyActivity.last())
    }

    @Test
    fun saturatingAdditionPreventsLongOverflowAcrossTotalsGroupsDaysDurationAndSavedBytes() {
        val first = item(0, Long.MAX_VALUE, "first").copy(
            durationSeconds = Long.MAX_VALUE,
            wasDuplicateReused = true,
        )
        val second = item(0, 100L, "second").copy(
            durationSeconds = 100L,
            wasDuplicateReused = true,
        )
        val result = analyze(first, second)
        assertEquals(Long.MAX_VALUE, result.totalBytesFetched)
        assertEquals(Long.MAX_VALUE, result.totalDurationSeconds)
        assertEquals(Long.MAX_VALUE, result.estimatedBytesSaved)
        assertEquals(Long.MAX_VALUE, result.platformShares.single().bytes)
        assertEquals(Long.MAX_VALUE, result.mediaTypeShares.single().bytes)
        assertEquals(Long.MAX_VALUE, result.dailyActivity.last().bytes)
    }
}
