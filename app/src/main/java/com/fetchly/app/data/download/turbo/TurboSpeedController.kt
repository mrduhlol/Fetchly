package com.fetchly.app.data.download.turbo

import kotlin.math.abs
import kotlin.math.ceil

data class SegmentLaneState(
    val id: Int,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val bytesPerSecond: Long,
    val stalled: Boolean,
)

data class TurboSpeedSnapshot(
    val recommendedSegments: Int,
    val lanes: List<SegmentLaneState>,
    val speedSamples: List<Long>,
    val smoothedBytesPerSecond: Long,
    val peakBytesPerSecond: Long,
    val averageBytesPerSecond: Long,
    val etaSeconds: Long?,
    val turboMultiplier: Double?,
)

/**
 * One controller per transfer. Register each active lane with zero progress, then
 * report cumulative byte counts from workers. Call sample about once per second,
 * even during silence. The clock returns monotonic milliseconds.
 */
class TurboSpeedController(
    private val totalBytes: Long,
    private val singleStreamBytesPerSecond: Long = 0,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    init {
        require(totalBytes >= 0 && singleStreamBytesPerSecond >= 0)
    }

    private class Lane(val size: Long, var lastProgress: Long) {
        var bytes = 0L
        var sampled = 0L
        var speed = 0L
        var stalled = false
    }

    private val lanes = sortedMapOf<Int, Lane>()
    private val history = LongArray(60)
    private var cursor = 0
    private var count = 0
    private val start = clock()
    private var lastSample = start
    private var lastDecision = start
    private var downloaded = 0L
    private var allocated = 0L
    private var peak = 0L
    private var average = 0L
    private var throughput = 0.0
    private var latency: Double? = null
    private var jitter = 0.0
    private var segments = 2
    private var referenceSpeed = 0.0

    /** Lane sizes are fixed. Delayed reports cannot roll progress back. */
    @Synchronized
    fun updateSegment(id: Int, downloadedBytes: Long, totalBytes: Long) {
        require(downloadedBytes in 0..totalBytes)
        val lane = lanes.getOrPut(id) {
            require(totalBytes <= this.totalBytes - allocated)
            val created = Lane(totalBytes, maxOf(clock(), lastSample))
            allocated += totalBytes
            created
        }
        require(lane.size == totalBytes)
        if (downloadedBytes <= lane.bytes) return
        lane.lastProgress = maxOf(clock(), lastSample, lane.lastProgress)
        downloaded += downloadedBytes - lane.bytes
        lane.bytes = downloadedBytes
        lane.stalled = false
    }

    @Synchronized
    fun sample(latencyMs: Long? = null): TurboSpeedSnapshot {
        require(latencyMs == null || latencyMs >= 0)
        val now = clock()
        if (now <= lastSample) return snapshot()
        val elapsed = now - lastSample
        var delta = 0L
        for (lane in lanes.values) {
            val bytes = lane.bytes - lane.sampled
            delta += bytes
            lane.speed = rate(bytes, elapsed)
            lane.sampled = lane.bytes
            lane.stalled = lane.bytes < lane.size && now - lane.lastProgress >= 3_000
        }
        val speed = rate(delta, elapsed)
        throughput = if (count == 0) speed.toDouble() else throughput + 0.25 * (speed - throughput)
        history[cursor] = speed
        cursor = (cursor + 1) % history.size
        count = minOf(count + 1, history.size)
        peak = maxOf(peak, speed)
        average = rate(downloaded, now - start)
        lastSample = now

        if (latencyMs != null) {
            val previous = latency ?: latencyMs.toDouble()
            jitter += 0.25 * (abs(latencyMs - previous) - jitter)
            latency = previous + 0.25 * (latencyMs - previous)
        }
        if (now - lastDecision >= 2_000 && downloaded < totalBytes) {
            // Probe one lane at a time. Stop probing when extra lanes yield no gain.
            segments = when {
                lanes.values.any { it.stalled } -> maxOf(2, segments / 2)
                jitter > maxOf(20.0, (latency ?: 0.0) * 0.35) ||
                    throughput < referenceSpeed * 0.8 -> maxOf(2, segments - 1)
                speed > 0 && throughput > referenceSpeed * 1.03 -> minOf(16, segments + 1)
                else -> segments
            }
            referenceSpeed = throughput
            lastDecision = now
        }
        return snapshot()
    }

    /** Reads current progress without adding a speed sample. */
    @Synchronized
    fun snapshot(): TurboSpeedSnapshot {
        val remaining = totalBytes - downloaded
        val eta = when {
            remaining == 0L -> 0L
            throughput <= 0 || lanes.values.none { it.bytes < it.size && !it.stalled } -> null
            else -> ceil(remaining / throughput).toLong()
        }
        return TurboSpeedSnapshot(
            recommendedSegments = segments,
            lanes = lanes.map { (id, lane) ->
                SegmentLaneState(id, lane.bytes, lane.size, lane.speed, lane.stalled)
            },
            speedSamples = List(count) { history[(cursor + history.size - count + it) % history.size] },
            smoothedBytesPerSecond = throughput.toLong(),
            peakBytesPerSecond = peak,
            averageBytesPerSecond = average,
            etaSeconds = eta,
            turboMultiplier = if (singleStreamBytesPerSecond > 0) throughput / singleStreamBytesPerSecond else null,
        )
    }

    private fun rate(bytes: Long, millis: Long) = (bytes * 1000.0 / millis).toLong()
}
