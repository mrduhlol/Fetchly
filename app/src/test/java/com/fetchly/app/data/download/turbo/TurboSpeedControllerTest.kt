package com.fetchly.app.data.download.turbo

import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TurboSpeedControllerTest {
    private var now = 0L
    private val controller = TurboSpeedController(100_000, 100) { now }
    private var bytes = 0L

    private fun tick(delta: Long, latency: Long = 40, millis: Long = 1_000): TurboSpeedSnapshot {
        now += millis
        bytes += delta
        controller.updateSegment(1, bytes, 100_000)
        return controller.sample(latency)
    }

    @Test
    fun increasingThroughputRampsUpWithinBounds() {
        assertEquals(2, controller.snapshot().recommendedSegments)
        for (i in 1..40) {
            assertEquals(minOf(16, 2 + i / 2), tick(i * 10L).recommendedSegments)
        }
    }

    @Test
    fun flatThroughputStopsProbingAndJitterReducesConcurrency() {
        repeat(8) { tick(100) }
        assertEquals(3, controller.snapshot().recommendedSegments)
        tick(100, 800)
        assertEquals(2, tick(100, 40).recommendedSegments)
    }

    @Test
    fun sustainedSlowdownBacksOffBeforeStall() {
        repeat(4) { tick(100) }
        tick(10)
        val result = tick(10)
        assertEquals(2, result.recommendedSegments)
        assertFalse(result.lanes.single().stalled)
    }

    @Test
    fun silenceHalvesConcurrencyAndProgressRestoresEta() {
        for (i in 1..12) tick(i * 10L)
        assertEquals(8, controller.snapshot().recommendedSegments)
        now += 3_000
        val stalled = controller.sample()
        assertEquals(4, stalled.recommendedSegments)
        assertTrue(stalled.lanes.single().stalled)
        assertNull(stalled.etaSeconds)
        repeat(4) { tick(0) }
        assertEquals(2, controller.snapshot().recommendedSegments)
        val resumed = tick(100)
        assertFalse(resumed.lanes.single().stalled)
        assertTrue(resumed.etaSeconds!! > 0)
    }

    @Test
    fun historyWrapsTwiceAndEarlierSnapshotsRemainIndependent() {
        val first = tick(1)
        for (i in 2..135) tick(i.toLong())
        assertEquals((76L..135L).toList(), controller.snapshot().speedSamples)
        assertEquals(listOf(1L), first.speedSamples)
        assertEquals(1L, first.lanes.single().downloadedBytes)
    }

    @Test
    fun etaUsesSmoothedRateAndAverageWeightsElapsedTime() {
        assertNull(controller.snapshot().etaSeconds)
        assertEquals(999L, tick(100).etaSeconds)
        val result = tick(600, millis = 2_000)
        assertEquals(150L, result.smoothedBytesPerSecond)
        assertEquals(662L, result.etaSeconds)
        assertEquals(300L, result.peakBytesPerSecond)
        assertEquals(233L, result.averageBytesPerSecond)
        assertEquals(1.5, result.turboMultiplier!!, 0.0)
        assertEquals(0L, tick(99_300).etaSeconds)
    }

    @Test
    fun stalledAndCompletedLanesAreDistinguishedWhileAnotherLaneMoves() {
        controller.updateSegment(2, 50, 50)
        controller.updateSegment(1, 0, 50)
        now = 3_000
        controller.updateSegment(3, 300, 99_900)
        val result = controller.sample()
        assertEquals(
            listOf(
                SegmentLaneState(1, 0, 50, 0, true),
                SegmentLaneState(2, 50, 50, 16, false),
                SegmentLaneState(3, 300, 99_900, 100, false),
            ),
            result.lanes,
        )
        assertEquals(listOf(116L), result.speedSamples)
        assertTrue(result.etaSeconds!! > 0)
    }

    @Test
    fun nonAdvancingClockAndStaleReportsPreserveUnsampledBytes() {
        controller.updateSegment(1, 100, 100_000)
        assertTrue(controller.sample().speedSamples.isEmpty())
        now = -1
        controller.updateSegment(1, 50, 100_000)
        assertTrue(controller.sample().speedSamples.isEmpty())
        now = 500
        assertEquals(listOf(200L), controller.sample().speedSamples)
    }

    @Test
    fun emptyDownloadAndMissingBaseline() {
        val empty = TurboSpeedController(0) { now }.snapshot()
        assertEquals(0L, empty.etaSeconds)
        assertNull(empty.turboMultiplier)
        assertEquals(0L, empty.averageBytesPerSecond)
    }

    @Test
    fun concurrentWorkersCannotDoubleCountOverlappingReports() {
        val workers = List(8) {
            thread {
                for (i in 1L..500L) controller.updateSegment(1, i, 100_000)
            }
        }
        workers.forEach { it.join() }
        now = 1_000
        assertEquals(listOf(500L), controller.sample().speedSamples)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsProgressBeyondLaneSize() {
        controller.updateSegment(1, 51, 50)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsOverallocatedLanesWithoutOverflow() {
        controller.updateSegment(1, 0, 1)
        controller.updateSegment(2, 0, Long.MAX_VALUE)
    }
}
