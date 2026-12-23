package com.fetchly.app.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

private val Plum = Color(0xFF4D1230)
private val Ivory = Color(0xFFFDF5E8)

internal fun ColorScheme.apolloTheatre(): ColorScheme {
    val dark = background.luminance() < 0.5f
    val canvas = if (dark) Color(0xFF23151F) else Ivory
    val stone = if (dark) Color(0xFF32212C) else Color(0xFFF7E8D3)
    val ink = if (dark) Ivory else Plum
    val brass = if (dark) Color(0xFFD7B37E) else Color(0xFF91662E)
    return copy(
        background = canvas,
        onBackground = ink,
        surface = stone,
        onSurface = ink,
        surfaceContainerLow = stone,
        onSurfaceVariant = if (dark) Color(0xFFE1C9C9) else Color(0xFF654D46),
        primary = if (dark) Color(0xFFFFB8D8) else Plum,
        onPrimary = if (dark) Plum else Ivory,
        secondary = ink,
        secondaryContainer = if (dark) Color(0xFF57354B) else Color(0xFFF0DACD),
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
