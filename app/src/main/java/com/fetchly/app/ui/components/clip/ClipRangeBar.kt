package com.fetchly.app.ui.components.clip

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlin.math.roundToLong

/**
 * Interactive clip & trim range selector with a Material 3 [RangeSlider],
 * live start/end/duration chips, and quick preset filter chips.
 */
@Composable
fun ClipRangeBar(
    range: ClipRange,
    onRangeChange: (ClipRange) -> Unit,
    modifier: Modifier = Modifier,
) {
    val enabled = range.totalDurationSec > 0L
    val sliderMax = range.totalDurationSec.coerceAtLeast(1L).toFloat()
    val sliderValue = range.startSec.toFloat()..range.endSec.toFloat()

    Column(
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TimestampChip(
                label = "Start",
                value = range.formattedStart,
                modifier = Modifier.weight(1f),
            )
            TimestampChip(
                label = "End",
                value = range.formattedEnd,
                modifier = Modifier.weight(1f),
            )
            TimestampChip(
                label = "Duration",
                value = range.formattedDuration,
                highlighted = !range.isFullRange,
                modifier = Modifier.weight(1f),
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        RangeSlider(
            value = sliderValue,
            onValueChange = { updated ->
                val newStart = updated.start.roundToLong()
                val newEnd = updated.endInclusive.roundToLong()
                onRangeChange(range.withClampedRange(newStart, newEnd))
            },
            valueRange = 0f..sliderMax,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(modifier = Modifier.height(4.dp))

        val selectedPreset = ClipPreset.matching(range)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ClipPreset.entries.forEach { preset ->
                val presetRange = preset.apply(range.totalDurationSec)
                FilterChip(
                    selected = preset == selectedPreset,
                    onClick = { onRangeChange(presetRange) },
                    enabled = enabled,
                    label = {
                        Text(
                            text = preset.label,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun TimestampChip(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
) {
    val containerColor = if (highlighted) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val contentColor = if (highlighted) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = containerColor,
        contentColor = contentColor,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}
