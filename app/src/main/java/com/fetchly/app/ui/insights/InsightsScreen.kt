package com.fetchly.app.ui.insights

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.ceil

data class InsightsUiState(
    val totalFetched: Int = 0,
    val dataSaved: String = "0 B",
    val currentStreak: Int = 0,
    val platforms: List<PlatformBreakdownUi> = emptyList(),
    /** Consecutive days in chronological order, ending today. */
    val activity: List<HeatmapCellUi> = emptyList(),
    val cleanupCandidates: List<CleanupCandidateUi> = emptyList(),
)

data class PlatformBreakdownUi(val name: String, val count: Int, val color: Color)

data class HeatmapCellUi(val dateLabel: String, val count: Int)

data class CleanupCandidateUi(val id: String, val fileName: String, val sizeBytes: Long)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InsightsScreen(
    state: InsightsUiState,
    onBack: () -> Unit,
    onCleanupClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text("Vault insights") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { insets ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(insets),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Row(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(8.dp)) {
                        Metric("Total fetched", state.totalFetched.toString())
                        Metric("Data saved", state.dataSaved)
                        Metric("Current streak", if (state.currentStreak == 1) "1 day" else "${state.currentStreak} days")
                    }
                }
            }
            item { PlatformBreakdown(state.platforms) }
            item { ActivityHeatmap(state.activity) }
            item {
                Text("Smart cleanup", style = MaterialTheme.typography.titleLarge)
                Caption(if (state.cleanupCandidates.isEmpty()) "No files to clean up" else "Largest files first")
            }
            items(state.cleanupCandidates.sortedByDescending { it.sizeBytes }, key = { it.id }) { file ->
                val size = android.text.format.Formatter.formatFileSize(
                    androidx.compose.ui.platform.LocalContext.current,
                    file.sizeBytes,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(file.fileName, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Caption(size)
                    }
                    FilledTonalButton(onClick = { onCleanupClick(file.id) }) {
                        Text("Clean up", Modifier.semantics { contentDescription = "Clean up ${file.fileName}" })
                    }
                }
            }
        }
    }
}

@Composable
private fun RowScope.Metric(label: String, value: String) {
    Column(Modifier.weight(1f)) {
        Text(value, style = MaterialTheme.typography.titleLarge)
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun Caption(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun PlatformBreakdown(platforms: List<PlatformBreakdownUi>) {
    val entries = platforms.filter { it.count > 0 }
    val total = entries.sumOf { it.count.toLong() }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), Arrangement.spacedBy(10.dp)) {
        Text("Fetches by platform", style = MaterialTheme.typography.titleLarge)
        if (total == 0L) {
            Caption("Your first fetch will appear here")
            return@Column
        }
        Canvas(Modifier.fillMaxWidth().height(16.dp).clip(CircleShape)) {
            var left = 0f
            entries.forEach { entry ->
                val width = size.width * entry.count / total
                drawRect(entry.color, Offset(left, 0f), Size(width, size.height))
                left += width
            }
        }
        entries.forEach { entry ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(10.dp).background(entry.color, CircleShape))
                Text(entry.name, Modifier.weight(1f))
                Text(entry.count.toString(), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun ActivityHeatmap(activity: List<HeatmapCellUi>) {
    val days = activity.takeLast(28)
    val peak = (days.maxOfOrNull { it.count } ?: 0).coerceAtLeast(1)
    val colors = MaterialTheme.colorScheme
    val shades = List(5) { lerp(colors.surfaceVariant, colors.primary, it / 4f) }
    val shape = RoundedCornerShape(6.dp)
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), Arrangement.spacedBy(6.dp)) {
        Text("Fetch activity", style = MaterialTheme.typography.titleLarge)
        Caption("Last 28 days · ${days.sumOf { it.count.toLong() }} fetches")
        repeat(4) { row ->
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
                repeat(7) { column ->
                    val index = row * 7 + column
                    val day = days.getOrNull(index + days.size - 28)
                    val count = day?.count ?: 0
                    val level = ceil(4.0 * count / peak).toInt().coerceIn(0, 4)
                    val label = day?.dateLabel ?: "${27 - index} days ago"
                    Box(
                        Modifier.weight(1f).height(32.dp).background(shades[level], shape)
                            .semantics { contentDescription = "$label, $count fetches" },
                    )
                }
            }
        }
        Row(
            modifier = Modifier.align(Alignment.End),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Caption("Less")
            shades.forEach { Box(Modifier.size(12.dp).background(it, RoundedCornerShape(3.dp))) }
            Caption("More")
        }
    }
}
