package com.fetchly.app.ui.components.hud

import com.fetchly.app.ui.theme.ApolloActionEdge
import com.fetchly.app.ui.theme.ApolloActionFill

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.Collections
import java.util.Locale

/** Samples run oldest to newest. The caller supplies the remaining ETA on each tick. */
@Immutable
class SpeedTelemetryUiState(
    val currentBytesPerSec: Long,
    val peakBytesPerSec: Long,
    val etaSeconds: Long?,
    val activeSegments: Int,
    sparklineSamples: List<Long>,
    laneProgress: List<Float>,
    val totalBytesSaved: Long,
) {
    val sparklineSamples: List<Long> = Collections.unmodifiableList(ArrayList(sparklineSamples))
    val laneProgress: List<Float> = Collections.unmodifiableList(ArrayList(laneProgress))
}

@Composable
fun SpeedTelemetryHud(state: SpeedTelemetryUiState, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val count = state.activeSegments.coerceAtLeast(0)
    val peak = maxOf(state.currentBytesPerSec, state.peakBytesPerSec)
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = colors.surfaceContainer,
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "DOWNLOAD",
                    modifier = Modifier.weight(1f),
                    style = type.labelMedium,
                    color = colors.onSurfaceVariant,
                )
                Text(
                    "Peak ${formatBytes(peak)}/s",
                    modifier = Modifier
                        .shadow(8.dp, CircleShape, ambientColor = ApolloActionEdge, spotColor = ApolloActionEdge)
                        .background(ApolloActionEdge, CircleShape)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    color = ApolloActionFill,
                    style = type.labelMedium,
                )
            }
            Text(
                "${formatBytes(state.currentBytesPerSec)}/s",
                style = type.headlineLarge,
                fontWeight = FontWeight.SemiBold,
            )
            ThroughputChart(state.sparklineSamples, state.currentBytesPerSec)
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("ETA ${formatEta(state.etaSeconds)}", style = type.titleSmall)
                    Text(
                        "${formatBytes(state.totalBytesSaved)} saved",
                        style = type.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
                Text(
                    if (count == 1) "1 connection" else "$count connections",
                    modifier = Modifier.background(colors.secondaryContainer, CircleShape)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    color = colors.onSecondaryContainer,
                    style = type.labelMedium,
                )
            }
            if (count > 0) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    repeat(count) { index ->
                        val fraction = state.laneProgress.getOrNull(index)
                            ?.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
                        Box(
                            Modifier.fillMaxWidth().height(4.dp).clip(CircleShape)
                                .background(colors.surfaceContainerHighest)
                                .semantics {
                                    contentDescription = "Segment ${index + 1}"
                                    progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                                },
                        ) {
                            Box(Modifier.fillMaxWidth(fraction).height(4.dp).background(colors.secondary, CircleShape))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ThroughputChart(samples: List<Long>, current: Long) {
    val line = MaterialTheme.colorScheme.secondary
    val target = remember(samples, current) {
        val history = samples.takeLast(60).ifEmpty { listOf(current) }
        val scale = (history.maxOrNull() ?: 0L).coerceAtLeast(1).toFloat()
        List(maxOf(2, history.size)) { i ->
            history.getOrElse(i) { history.last() }.coerceAtLeast(0) / scale
        }
    }
    val animation = remember { Animatable(1f) }
    var start by remember { mutableStateOf(target) }
    var end by remember { mutableStateOf(target) }
    LaunchedEffect(target) {
        if (target == end) return@LaunchedEffect
        // Continue from the visible curve when a new reading interrupts a transition.
        val fraction = animation.value
        start = List(target.size) { i ->
            val j = (i + end.size - target.size).coerceAtLeast(0)
            start[j] + (end[j] - start[j]) * fraction
        }
        end = target
        animation.snapTo(0f)
        animation.animateTo(1f, tween(280))
    }
    Canvas(Modifier.fillMaxWidth().height(72.dp)) {
        val inset = 6.dp.toPx()
        if (size.minDimension <= inset * 2) return@Canvas
        val curve = Path()
        val step = (size.width - 2 * inset) / end.lastIndex
        val fraction = animation.value
        var tip = Offset.Zero
        end.forEachIndexed { i, value ->
            val speed = start[i] + (value - start[i]) * fraction
            tip = Offset(inset + i * step, size.height - inset - speed * (size.height - 2 * inset))
            if (i == 0) curve.moveTo(tip.x, tip.y) else curve.lineTo(tip.x, tip.y)
        }
        val area = Path().apply {
            addPath(curve)
            lineTo(tip.x, size.height)
            lineTo(inset, size.height)
            close()
        }
        drawPath(area, Brush.verticalGradient(listOf(ApolloActionEdge.copy(alpha = 0.35f), Color.Transparent)))
        drawPath(curve, line, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawCircle(ApolloActionEdge.copy(alpha = 0.25f), inset, tip)
        drawCircle(line, 3.dp.toPx(), tip)
    }
}

private val units = listOf("B", "KB", "MB", "GB", "TB", "PB", "EB")

private fun formatBytes(bytes: Long): String {
    var value = bytes.coerceAtLeast(0).toDouble()
    var unit = 0
    while (value >= 1000 && unit < units.lastIndex) {
        value /= 1000
        unit++
    }
    val number = if (unit == 0) value.toInt().toString() else String.format(Locale.getDefault(), "%.1f", value)
    return "$number ${units[unit]}"
}

private fun formatEta(seconds: Long?): String {
    if (seconds == null || seconds < 0) return "—"
    val minutes = seconds / 60
    return if (minutes >= 60) {
        String.format(Locale.getDefault(), "%d:%02d:%02d", minutes / 60, minutes % 60, seconds % 60)
    } else {
        String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds % 60)
    }
}
