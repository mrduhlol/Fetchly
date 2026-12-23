package com.fetchly.app.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.fetchly.app.ui.components.PlatformIcon

@Composable
internal fun SupportedApps() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val colors = MaterialTheme.colorScheme
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            HorizontalDivider(Modifier.weight(1f), color = colors.outlineVariant)
            Text("Supported apps", style = MaterialTheme.typography.titleMedium, color = colors.onBackground)
            HorizontalDivider(Modifier.weight(1f), color = colors.outlineVariant)
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val columns = ((maxWidth + 10.dp) / 80.dp).toInt().coerceIn(1, 4)
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SupportedApp.entries.chunked(columns).forEach { apps ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        apps.forEach { app ->
                            Column(
                                modifier = Modifier.weight(1f),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    modifier = Modifier.size(52.dp)
                                        .background(colors.surfaceContainerLow, MaterialTheme.shapes.small)
                                        .border(1.dp, colors.outlineVariant, MaterialTheme.shapes.small),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    PlatformIcon(
                                        app.platform,
                                        large = true,
                                        music = app == SupportedApp.YOUTUBE_MUSIC,
                                        modifier = Modifier.size(40.dp),
                                    )
                                }
                                Text(
                                    app.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    textAlign = TextAlign.Center,
                                    color = colors.onBackground,
                                )
                            }
                        }
                        repeat(columns - apps.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}
