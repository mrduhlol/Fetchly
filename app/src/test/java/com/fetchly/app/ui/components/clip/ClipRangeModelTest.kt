package com.fetchly.app.ui.components.clip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipRangeModelTest {

    @Test
    fun formatTimestamp_formatsMinutesSecondsAndHours() {
        assertEquals("00:00", formatTimestamp(-5L))
        assertEquals("00:00", formatTimestamp(0L))
        assertEquals("00:15", formatTimestamp(15L))
        assertEquals("01:05", formatTimestamp(65L))
        assertEquals("59:59", formatTimestamp(3599L))
        assertEquals("01:00:00", formatTimestamp(3600L))
        assertEquals("02:03:04", formatTimestamp(7384L))
    }

    @Test
    fun clamped_enforcesBoundsAndOrdering() {
        val range = ClipRange.clamped(startSec = -10L, endSec = 500L, totalDurationSec = 120L)
        assertEquals(0L, range.startSec)
        assertEquals(120L, range.endSec)
        assertEquals(120L, range.totalDurationSec)
        assertEquals(120L, range.durationSec)
        assertTrue(range.isFullRange)

        val inverted = ClipRange.clamped(startSec = 80L, endSec = 40L, totalDurationSec = 120L)
        assertEquals(80L, inverted.startSec)
        assertEquals(80L, inverted.endSec)
        assertEquals(0L, inverted.durationSec)
        assertFalse(inverted.isFullRange)

        val negativeTotal = ClipRange.clamped(startSec = 10L, endSec = 20L, totalDurationSec = -5L)
        assertEquals(ClipRange(0L, 0L, 0L), negativeTotal)
    }

    @Test(expected = IllegalArgumentException::class)
    fun constructor_rejectsNegativeTotalDuration() {
        ClipRange(startSec = 0L, endSec = 0L, totalDurationSec = -1L)
    }

    @Test(expected = IllegalArgumentException::class)
    fun constructor_rejectsStartAfterEnd() {
        ClipRange(startSec = 50L, endSec = 30L, totalDurationSec = 100L)
    }

    @Test(expected = IllegalArgumentException::class)
    fun constructor_rejectsEndPastTotalDuration() {
        ClipRange(startSec = 10L, endSec = 101L, totalDurationSec = 100L)
    }

    @Test
    fun presets_computeExpectedRangesForStandardDuration() {
        val total = 180L
        assertEquals(ClipRange(0L, 30L, total), ClipRange.first30s(total))
        assertEquals(ClipRange(150L, 180L, total), ClipRange.last30s(total))
        assertEquals(ClipRange(60L, 120L, total), ClipRange.middle60s(total))
        assertEquals(ClipRange(0L, 180L, total), ClipRange.full(total))
    }

    @Test
    fun presets_clampGracefullyForShortVideos() {
        val shortTotal = 20L
        assertEquals(ClipRange(0L, 20L, shortTotal), ClipRange.first30s(shortTotal))
        assertEquals(ClipRange(0L, 20L, shortTotal), ClipRange.last30s(shortTotal))
        assertEquals(ClipRange(0L, 20L, shortTotal), ClipRange.middle60s(shortTotal))
        assertEquals(ClipRange(0L, 20L, shortTotal), ClipRange.full(shortTotal))
    }

    @Test
    fun toDownloadSectionsArg_formatsYtDlpSectionString() {
        val clip = ClipRange(startSec = 15L, endSec = 45L, totalDurationSec = 180L)
        assertEquals("*00:15-00:45", clip.toDownloadSectionsArg())
        assertEquals("*00:15-00:45", clip.toDownloadSectionsArgOrNull())

        val longClip = ClipRange(startSec = 3723L, endSec = 3900L, totalDurationSec = 7200L)
        assertEquals("*01:02:03-01:05:00", longClip.toDownloadSectionsArg())

        val full = ClipRange.full(180L)
        assertEquals("*00:00-03:00", full.toDownloadSectionsArg())
        assertNull(full.toDownloadSectionsArgOrNull())

        val zeroDuration = ClipRange(startSec = 45L, endSec = 45L, totalDurationSec = 180L)
        assertNull(zeroDuration.toDownloadSectionsArgOrNull())

        val invertedClamped = ClipRange.clamped(startSec = 80L, endSec = 40L, totalDurationSec = 120L)
        assertNull(invertedClamped.toDownloadSectionsArgOrNull())
    }

    @Test
    fun presetMatching_selectsAtMostOneChipEvenForShortMedia() {
        assertEquals(ClipPreset.FULL, ClipPreset.matching(ClipRange.full(20L)))
        assertEquals(ClipPreset.FULL, ClipPreset.matching(ClipRange.first30s(20L)))
        assertEquals(ClipPreset.FULL, ClipPreset.matching(ClipRange.full(60L)))
        assertEquals(ClipPreset.FIRST_30S, ClipPreset.matching(ClipRange.first30s(180L)))
        assertEquals(ClipPreset.MIDDLE_60S, ClipPreset.matching(ClipRange.middle60s(180L)))
        assertEquals(ClipPreset.LAST_30S, ClipPreset.matching(ClipRange.last30s(180L)))
        assertNull(ClipPreset.matching(ClipRange(15L, 45L, 180L)))
        assertNull(ClipPreset.matching(ClipRange.full(0L)))
    }
}
