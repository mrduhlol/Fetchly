package com.fetchly.app.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

private val Plum = Color(0xFF4D1230)
private val Ivory = Color(0xFFFDF5E8)

internal fun apolloTheatreColors(dark: Boolean): ColorScheme {
    val canvas = if (dark) Color(0xFF23151F) else Ivory
    val stone = if (dark) Color(0xFF32212C) else Color(0xFFF7E8D3)
    val ink = if (dark) Ivory else Plum
    val brass = if (dark) Color(0xFFD7B37E) else Color(0xFF91662E)
    val accent = if (dark) Color(0xFFFFB8D8) else Plum
    val raised = if (dark) Color(0xFF412B39) else Color(0xFFF1DFCA)
    val selection = if (dark) Color(0xFF57354B) else Color(0xFFF0DACD)
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        background = canvas,
        onBackground = ink,
        surface = stone,
        onSurface = ink,
        surfaceTint = accent,
        surfaceVariant = raised,
        surfaceDim = canvas,
        surfaceBright = stone,
        surfaceContainerLowest = canvas,
        surfaceContainerLow = stone,
        surfaceContainer = stone,
        surfaceContainerHigh = raised,
        surfaceContainerHighest = selection,
        onSurfaceVariant = if (dark) Color(0xFFE1C9C9) else Color(0xFF654D46),
        primary = accent,
        onPrimary = if (dark) Plum else Ivory,
        primaryContainer = selection,
        onPrimaryContainer = ink,
        secondary = ink,
        onSecondary = canvas,
        secondaryContainer = selection,
        onSecondaryContainer = ink,
        tertiary = brass,
        onTertiary = if (dark) Plum else Ivory,
        tertiaryContainer = raised,
        onTertiaryContainer = ink,
        inverseSurface = ink,
        inverseOnSurface = canvas,
        inversePrimary = if (dark) Plum else Color(0xFFFFB8D8),
        outline = brass,
        outlineVariant = brass.copy(alpha = 0.45f),
    )
}

internal val ApolloActionFill = Plum
internal val ApolloActionInk = Ivory
internal val ApolloActionEdge = Color(0xFFC39355)

internal object TheatreStepShape : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val step = with(density) { 5.dp.toPx() }.coerceAtMost(minOf(size.width, size.height) / 5f)
        val right = size.width
        val bottom = size.height
        return Outline.Generic(Path().apply {
            moveTo(step * 2, 0f)
            lineTo(right - step * 2, 0f)
            lineTo(right - step * 2, step)
            lineTo(right - step, step)
            lineTo(right - step, step * 2)
            lineTo(right, step * 2)
            lineTo(right, bottom)
            lineTo(0f, bottom)
            lineTo(0f, step * 2)
            lineTo(step, step * 2)
            lineTo(step, step)
            lineTo(step * 2, step)
            close()
        })
    }
}
