package com.fetchly.app.ui.quickfetch

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fetchly.app.domain.quickfetch.QuickFetchMediaMode
import com.fetchly.app.domain.quickfetch.QuickFetchPreset
import com.fetchly.app.ui.theme.ApolloActionEdge
import com.fetchly.app.ui.theme.ApolloActionFill
import com.fetchly.app.ui.theme.ApolloActionInk

/**
 * Apollo Marble Theatre-styled horizontal bar of one-tap Quick Fetch preset chips.
 * Suitable for both Home (full labels) and Share-to-Fetchly sheets ([compact] = true).
 */
@Composable
fun QuickFetchPresetBar(
    presets: List<QuickFetchPreset>,
    selectedPresetId: String?,
    onSelectPreset: (QuickFetchPreset) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    if (presets.isEmpty()) return

    LazyRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = if (compact) 4.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items(presets, key = { it.id }) { preset ->
            val selected = preset.id == selectedPresetId
            QuickFetchPresetChip(
                preset = preset,
                selected = selected,
                compact = compact,
                onClick = { onSelectPreset(preset) },
            )
        }
    }
}

@Composable
private fun QuickFetchPresetChip(
    preset: QuickFetchPreset,
    selected: Boolean,
    compact: Boolean,
    onClick: () -> Unit,
) {
    val containerColor = if (selected) {
        ApolloActionFill
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val contentColor = if (selected) {
        ApolloActionInk
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val borderColor = if (selected) {
        ApolloActionEdge
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }
    val icon = when {
        selected -> Icons.Rounded.Star
        preset.mode == QuickFetchMediaMode.AUDIO -> Icons.Rounded.PlayArrow
        else -> Icons.Rounded.PlayArrow
    }

    Surface(
        onClick = onClick,
        shape = CutCornerShape(6.dp),
        color = containerColor,
        contentColor = contentColor,
        border = BorderStroke(1.dp, borderColor),
        tonalElevation = if (selected) 2.dp else 0.dp,
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = if (compact) 10.dp else 12.dp,
                vertical = if (compact) 6.dp else 8.dp,
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(if (compact) 14.dp else 16.dp),
                tint = if (selected) ApolloActionEdge else MaterialTheme.colorScheme.tertiary,
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = if (compact) preset.shortLabel else preset.label,
                style = if (compact) {
                    MaterialTheme.typography.labelMedium
                } else {
                    MaterialTheme.typography.labelLarge
                },
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
