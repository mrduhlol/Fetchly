package com.fetchly.app.ui.playlist

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.List
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.fetchly.app.domain.batch.BatchQuality
import com.fetchly.app.domain.playlist.PlaylistEntry
import com.fetchly.app.domain.playlist.PlaylistSelectionState
import com.fetchly.app.domain.playlist.PlaylistSummary
import com.fetchly.app.ui.theme.ApolloActionEdge
import com.fetchly.app.ui.theme.ApolloActionFill
import com.fetchly.app.ui.theme.ApolloActionInk
import com.fetchly.app.ui.theme.TheatreStepShape

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistPickerSheet(
    summary: PlaylistSummary,
    initialQuality: BatchQuality = BatchQuality.BEST,
    onDismiss: () -> Unit,
    onQueueSelected: (selectedEntries: List<PlaylistEntry>, quality: BatchQuality) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = TheatreStepShape,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        dragHandle = null,
    ) {
        PlaylistPickerContent(
            summary = summary,
            initialQuality = initialQuality,
            onDismiss = onDismiss,
            onQueueSelected = onQueueSelected,
        )
    }
}

@Composable
fun PlaylistPickerContent(
    summary: PlaylistSummary,
    initialQuality: BatchQuality = BatchQuality.BEST,
    onDismiss: () -> Unit,
    onQueueSelected: (selectedEntries: List<PlaylistEntry>, quality: BatchQuality) -> Unit,
    modifier: Modifier = Modifier,
) {
    var selection by remember(summary) {
        mutableStateOf(PlaylistSelectionState.fromSummary(summary, selectAllByDefault = true))
    }
    var selectedQuality by remember(summary) { mutableStateOf(initialQuality) }
    val colors = MaterialTheme.colorScheme

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.surface)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        // Header bar with Apollo Marble Theatre stepped crest feel
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = CutCornerShape(6.dp),
                color = colors.surfaceContainerHigh,
                border = BorderStroke(1.dp, colors.outlineVariant),
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.List,
                        contentDescription = null,
                        tint = colors.tertiary,
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = summary.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle = buildString {
                    if (summary.uploader.isNotBlank()) {
                        append(summary.uploader)
                        append(" · ")
                    }
                    append("${summary.entryCount} items")
                    if (summary.truncated) {
                        append(" (first ${summary.entryCount})")
                    }
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onDismiss) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "Close playlist picker",
                    tint = colors.onSurfaceVariant,
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        HorizontalDivider(color = colors.outlineVariant)
        Spacer(modifier = Modifier.height(10.dp))

        // Shared quality/format preset selector
        Text(
            text = "Quality preset for selected items",
            style = MaterialTheme.typography.labelMedium,
            color = colors.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(6.dp))
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            items(BatchQuality.entries) { preset ->
                val isSelected = preset == selectedQuality
                FilterChip(
                    selected = isSelected,
                    onClick = { selectedQuality = preset },
                    label = {
                        Text(
                            text = preset.shortLabel(),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    },
                    leadingIcon = if (preset == BatchQuality.AUDIO) {
                        {
                            Icon(
                                imageVector = Icons.Outlined.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    } else {
                        null
                    },
                    shape = CutCornerShape(6.dp),
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = colors.primaryContainer,
                        selectedLabelColor = colors.onPrimaryContainer,
                        selectedLeadingIconColor = colors.onPrimaryContainer,
                        containerColor = colors.surfaceContainerHigh,
                        labelColor = colors.onSurface,
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = isSelected,
                        borderColor = colors.outlineVariant,
                        selectedBorderColor = colors.outline,
                    ),
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Selection controls: Select All / Deselect All / Invert
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "${selection.selectedCount} of ${summary.entryCount} selected",
                style = MaterialTheme.typography.labelLarge,
                color = colors.tertiary,
                fontWeight = FontWeight.Medium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                TextButton(
                    onClick = { selection = selection.selectAll() },
                    enabled = !selection.allSelected,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text("Select All", style = MaterialTheme.typography.labelMedium)
                }
                TextButton(
                    onClick = { selection = selection.deselectAll() },
                    enabled = !selection.noneSelected,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text("Deselect", style = MaterialTheme.typography.labelMedium)
                }
                TextButton(
                    onClick = { selection = selection.invertSelection() },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text("Invert", style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        // Scrollable playlist entries
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 360.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(
                items = selection.entries,
                key = { it.id },
            ) { entry ->
                val checked = entry.id in selection.selectedIds
                PlaylistEntryRow(
                    entry = entry,
                    checked = checked,
                    onToggle = { selection = selection.toggle(entry.id) },
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Primary Apollo Marble Theatre action button
        Button(
            onClick = { onQueueSelected(selection.selectedEntries, selectedQuality) },
            enabled = !selection.noneSelected,
            shape = CutCornerShape(8.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = ApolloActionFill,
                contentColor = ApolloActionInk,
                disabledContainerColor = colors.surfaceContainerHigh,
                disabledContentColor = colors.onSurfaceVariant,
            ),
            border = if (!selection.noneSelected) {
                BorderStroke(1.dp, ApolloActionEdge)
            } else {
                BorderStroke(1.dp, colors.outlineVariant)
            },
            contentPadding = PaddingValues(vertical = 14.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = if (selection.noneSelected) {
                    "Select items to queue"
                } else {
                    "Queue Selected (${selection.selectedCount})"
                },
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun PlaylistEntryRow(
    entry: PlaylistEntry,
    checked: Boolean,
    onToggle: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = CutCornerShape(6.dp),
        color = if (checked) colors.primaryContainer.copy(alpha = 0.55f) else colors.surfaceContainerLow,
        border = BorderStroke(
            width = 1.dp,
            color = if (checked) colors.outline else colors.outlineVariant,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = checked,
                onCheckedChange = { onToggle() },
                colors = CheckboxDefaults.colors(
                    checkedColor = colors.primary,
                    checkmarkColor = colors.onPrimary,
                    uncheckedColor = colors.outline,
                ),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .size(width = 64.dp, height = 40.dp)
                    .clip(CutCornerShape(4.dp))
                    .background(colors.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                if (entry.thumbnailUrl.isNotBlank()) {
                    AsyncImage(
                        model = entry.thumbnailUrl,
                        contentDescription = entry.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.matchParentSize(),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Outlined.PlayArrow,
                        contentDescription = null,
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = buildString {
                    if (entry.uploader.isNotBlank()) append(entry.uploader)
                    if (entry.formattedDuration.isNotBlank()) {
                        if (isNotEmpty()) append(" · ")
                        append(entry.formattedDuration)
                    }
                }
                if (meta.isNotEmpty()) {
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private fun BatchQuality.shortLabel(): String = when (this) {
    BatchQuality.BEST -> "Best"
    BatchQuality.P1080 -> "1080p"
    BatchQuality.P720 -> "720p"
    BatchQuality.AUDIO -> "Audio only"
}
