package com.fetchly.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import com.fetchly.app.data.prefs.SettingsStore

private val DarkColors = apolloTheatreColors(dark = true)
private val LightColors = apolloTheatreColors(dark = false)

internal fun fetchlyColors(dark: Boolean) = if (dark) DarkColors else LightColors

@Composable
fun FetchlyTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    uiScale: UiScale = UiScale.COMPACT,
    content: @Composable () -> Unit,
) {
    ScaledUi(uiScale) {
        MaterialTheme(
            colorScheme = fetchlyColors(darkTheme),
            typography = Typography,
            shapes = Shapes(
                extraSmall = CutCornerShape(4.dp),
                small = CutCornerShape(6.dp),
                medium = CutCornerShape(8.dp),
                large = CutCornerShape(12.dp),
                extraLarge = CutCornerShape(16.dp),
            ),
            content = content,
        )
    }
}

@Composable
fun FetchlyAppTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val settings = androidx.compose.runtime.remember(context) { SettingsStore(context) }
    val uiScale by settings.uiScale.collectAsState(initial = UiScale.COMPACT)
    FetchlyTheme(darkTheme = darkTheme, uiScale = uiScale, content = content)
}
