package com.fetchly.app.ui.postproc

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fetchly.app.domain.postproc.ClipExportConfig
import com.fetchly.app.domain.postproc.ClipExportFormat
import com.fetchly.app.ui.components.clip.ClipRange
import com.fetchly.app.ui.theme.ApolloActionEdge
import com.fetchly.app.ui.theme.ApolloActionFill
import com.fetchly.app.ui.theme.ApolloActionInk
import com.fetchly.app.ui.theme.TheatreStepShape

private val FpsPresets = listOf(10, 15, 24)
private val WidthPresets = listOf(360, 480, 720)

/**
 * Apollo Marble Theatre-styled sheet content for exporting a [ClipRange] as a GIF or animated WebP.
 */
@Composable
fun ClipExportSheet(
    range: ClipRange,
    config: ClipExportConfig,
    onConfigChange: (ClipExportConfig) -> Unit,
    onExportClick: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val canExport = range.durationSec > 0L

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = TheatreStepShape,
        color = colors.surface,
        contentColor = colors.onSurface,
        border = BorderStroke(1.dp, ApolloActionEdge.copy(alpha = 0.7f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Export Animated Clip",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                )
                Text(
                    text = "${range.formattedStart} – ${range.formattedEnd} (${range.formattedDuration})",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.tertiary,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Format",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ClipExportFormat.entries.forEach { format ->
                        FilterChip(
                            selected = config.format == format,
                            onClick = { onConfigChange(config.copy(format = format)) },
                            label = { Text(format.label) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = colors.primaryContainer,
                                selectedLabelColor = colors.onPrimaryContainer,
                            ),
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Frame rate",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FpsPresets.forEach { fps ->
                        FilterChip(
                            selected = config.clampedFps == fps,
                            onClick = { onConfigChange(config.copy(fps = fps)) },
                            label = { Text("$fps fps") },
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Max width",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    WidthPresets.forEach { width ->
                        FilterChip(
                            selected = config.clampedMaxWidthPx == width,
                            onClick = { onConfigChange(config.copy(maxWidthPx = width)) },
                            label = { Text("${width}px") },
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Loop forever",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = colors.onSurface,
                    )
                    Text(
                        text = "Repeat playback continuously",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = config.loopForever,
                    onCheckedChange = { onConfigChange(config.copy(loopForever = it)) },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = ApolloActionInk,
                        checkedTrackColor = ApolloActionFill,
                        checkedBorderColor = ApolloActionEdge,
                    ),
                )
            }

            Spacer(modifier = Modifier.height(2.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, colors.outlineVariant),
                ) {
                    Text("Cancel")
                }
                Button(
                    onClick = onExportClick,
                    enabled = canExport,
                    modifier = Modifier.weight(1.4f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, ApolloActionEdge),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ApolloActionFill,
                        contentColor = ApolloActionInk,
                    ),
                ) {
                    Text("Export ${config.format.extension.uppercase()}")
                }
            }
        }
    }
}
