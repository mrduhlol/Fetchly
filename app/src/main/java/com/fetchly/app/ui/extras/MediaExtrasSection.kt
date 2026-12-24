package com.fetchly.app.ui.extras

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.fetchly.app.domain.extras.MediaExtrasConfig
import com.fetchly.app.domain.extras.SponsorBlockCategory
import com.fetchly.app.domain.extras.SubtitleMode
import com.fetchly.app.ui.components.SectionHeader
import com.fetchly.app.ui.theme.TheatreStepShape

/**
 * Apollo Marble Theatre-styled controls for Subtitles, Chapters, and SponsorBlock.
 *
 * Designed for reuse in both SettingsScreen (`compact = false`) and the
 * per-download Format Dialog (`compact = true`).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MediaExtrasSection(
    config: MediaExtrasConfig,
    onConfigChange: (MediaExtrasConfig) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val outerPadding = if (compact) 8.dp else 16.dp
    val cardPadding = if (compact) 12.dp else 16.dp

    Column(modifier = modifier.fillMaxWidth()) {
        if (!compact) {
            SectionHeader("Media extras")
        }

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = outerPadding, vertical = 4.dp),
            shape = TheatreStepShape,
            color = colors.surfaceContainerLow,
            border = BorderStroke(1.dp, colors.outlineVariant),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(cardPadding),
                verticalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 14.dp),
            ) {
                // --- Subtitles ---
                ExtrasToggleRow(
                    title = "Subtitles",
                    subtitle = if (config.subtitlesEnabled) {
                        "${config.subtitleMode.label} · ${config.normalizedLanguage}"
                    } else {
                        "Download captions alongside or inside video"
                    },
                    checked = config.subtitlesEnabled,
                    onCheckedChange = { enabled ->
                        onConfigChange(config.copy(subtitlesEnabled = enabled))
                    },
                )

                if (config.subtitlesEnabled) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Delivery format",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            listOf(SubtitleMode.EMBED, SubtitleMode.SRT, SubtitleMode.VTT).forEach { mode ->
                                TheatreChoiceChip(
                                    label = mode.label,
                                    selected = config.subtitleMode == mode,
                                    onClick = { onConfigChange(config.copy(subtitleMode = mode)) },
                                )
                            }
                        }

                        OutlinedTextField(
                            value = config.subtitleLanguage,
                            onValueChange = { value ->
                                onConfigChange(config.copy(subtitleLanguage = value))
                            },
                            label = { Text("Language code (e.g. en, es, ja)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        if (!compact) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                MediaExtrasConfig.COMMON_LANGUAGES.take(6).forEach { code ->
                                    TheatreChoiceChip(
                                        label = code.uppercase(),
                                        selected = config.subtitleLanguage.equals(code, ignoreCase = true),
                                        onClick = { onConfigChange(config.copy(subtitleLanguage = code)) },
                                    )
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = colors.outlineVariant)

                // --- Chapters ---
                ExtrasToggleRow(
                    title = "Embed chapters",
                    subtitle = "Include chapter markers in the downloaded file",
                    checked = config.embedChapters,
                    onCheckedChange = { enabled ->
                        onConfigChange(config.copy(embedChapters = enabled))
                    },
                )

                HorizontalDivider(color = colors.outlineVariant)

                // --- SponsorBlock ---
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "SponsorBlock removal",
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.onSurface,
                    )
                    Text(
                        text = "Strip selected segments automatically when supported",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(2.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        SponsorBlockCategory.entries.forEach { category ->
                            val selected = category in config.sponsorBlockCategories
                            TheatreChoiceChip(
                                label = category.label,
                                selected = selected,
                                onClick = {
                                    val updated = if (selected) {
                                        config.sponsorBlockCategories - category
                                    } else {
                                        config.sponsorBlockCategories + category
                                    }
                                    onConfigChange(config.copy(sponsorBlockCategories = updated))
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExtrasToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = colors.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = colors.onPrimary,
                checkedTrackColor = colors.primary,
                uncheckedThumbColor = colors.outline,
                uncheckedTrackColor = colors.surfaceContainerHigh,
            ),
        )
    }
}

@Composable
private fun TheatreChoiceChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, style = MaterialTheme.typography.labelMedium) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = colors.primaryContainer,
            selectedLabelColor = colors.onPrimaryContainer,
            containerColor = colors.surfaceContainerHigh,
            labelColor = colors.onSurfaceVariant,
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = selected,
            borderColor = colors.outlineVariant,
            selectedBorderColor = colors.outline,
        ),
    )
}
