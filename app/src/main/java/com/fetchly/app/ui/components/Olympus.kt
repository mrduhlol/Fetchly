package com.fetchly.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.fetchly.app.R

// Keep the sculpture and roof in frame while removing sky and foreground.
@Composable
fun OlympusHero() {
    val surface = MaterialTheme.colorScheme.background
    val dark = surface.luminance() < 0.5f
    Image(
        painterResource(if (dark) R.drawable.fetchly_home_dark_monument else R.drawable.fetchly_home_light_monument),
        contentDescription = null,
        contentScale = ContentScale.Crop,
        alignment = BiasAlignment(0f, -0.37f),
        colorFilter = if (dark) ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(
            .56f, .73f, .08f, 0f, -34f,
            .35f, .82f, .08f, 0f, -32f,
            .28f, .65f, .16f, 0f, -27f,
            0f, 0f, 0f, 1f, 0f,
        ))) else null,
        modifier = Modifier.fillMaxWidth().aspectRatio(1.85f).drawWithContent {
            drawContent()
            drawRect(Brush.verticalGradient(0f to surface, .17f to Color.Transparent,
                .81f to Color.Transparent, 1f to surface))
            drawRect(Brush.horizontalGradient(0f to surface, .1f to Color.Transparent,
                .87f to Color.Transparent, 1f to surface))
        },
    )
}

fun Modifier.medallion(gold: Color, outerRadius: Dp = 19.dp) = drawWithContent {
    val radius = outerRadius.toPx()
    drawCircle(gold.copy(alpha = .6f), radius, style = Stroke(1.dp.toPx()))
    drawCircle(gold.copy(alpha = .35f), radius - 3.dp.toPx(), style = Stroke(.6.dp.toPx()))
    drawContent()
}

fun Modifier.engravedCorners(gold: Color) = drawWithContent {
    drawContent()
    val inset = 5.dp.toPx()
    val arm = 26.dp.toPx()
    for (x in listOf(-1f, 1f)) for (y in listOf(-1f, 1f)) {
        scale(x, y, center) {
            val joint = Offset(inset, inset)
            drawLine(gold, joint, Offset(arm, inset), 1.dp.toPx())
            drawLine(gold, joint, Offset(inset, arm), 1.dp.toPx())
            drawCircle(gold, 1.5.dp.toPx(), joint * 2f)
        }
    }
}

@Composable
fun Laurel(mirrored: Boolean = false, color: Color = LocalContentColor.current) {
    Canvas(Modifier.size(20.dp, 32.dp).scale(if (mirrored) -1f else 1f, 1f)) {
        val u = size.width / 20
        val stem = Path().apply {
            moveTo(19*u, 31*u)
            quadraticBezierTo(-2*u, 18*u, 9*u, 2*u)
        }
        drawPath(stem, color, style = Stroke(u))
        for (i in 0..4) {
            val t = i / 5f
            val base = Offset((19 - 42*t + 32*t*t)*u, (31 - 26*t - 3*t*t)*u)
            for (side in listOf(-1, 1)) {
                rotate(-56f + i*19f + side*36f, base) {
                    drawPath(Path().apply {
                        moveTo(base.x, base.y)
                        relativeQuadraticBezierTo(-3.6f*u, -4*u, 0f, -8*u)
                        relativeQuadraticBezierTo(3.6f*u, 4*u, 0f, 8*u)
                    }, color)
                }
            }
        }
    }
}

@Composable
fun TempleSeal() {
    val gold = MaterialTheme.colorScheme.secondary
    Row(verticalAlignment = Alignment.CenterVertically) {
        Laurel(color = gold)
        Canvas(Modifier.size(32.dp)) {
            val u = size.width / 32
            drawPath(Path().apply {
                moveTo(u, 11*u); lineTo(16*u, 3*u); lineTo(31*u, 11*u); close()
            }, gold, style = Stroke(1.5f*u))
            // Palmette above four fluted shafts.
            for (angle in -45..45 step 45) rotate(angle.toFloat(), Offset(16*u, 10*u)) {
                drawLine(gold, Offset(16*u, 10*u), Offset(16*u, 6*u), u)
            }
            for (x in 5..26 step 7) for (dx in listOf(0, 2)) {
                drawLine(gold, Offset((x+dx)*u, 13*u), Offset((x+dx)*u, 25*u), u)
            }
            for (y in listOf(13, 25, 28)) {
                drawLine(gold, Offset(2*u, y*u), Offset(30*u, y*u), 1.5f*u)
            }
        }
        Laurel(mirrored = true, color = gold)
    }
}

@Composable
fun Meander() {
    val gold = MaterialTheme.colorScheme.secondary.copy(alpha = .72f)
    Canvas(Modifier.fillMaxWidth().height(12.dp)) {
        val count = (size.width / 20.dp.toPx()).toInt().coerceAtLeast(1)
        val u = size.width / count / 10
        val h = size.height / 6
        val key = Path().apply {
            moveTo(0f, 5*h)
            repeat(count) { i ->
                val x = i*10*u
                lineTo(x+7*u, 5*h); lineTo(x+7*u, 2*h)
                lineTo(x+4*u, 2*h); lineTo(x+4*u, 3.5f*h)
                moveTo(x+2*u, 3*h); lineTo(x+2*u, .5f*h)
                lineTo(x+9*u, .5f*h); lineTo(x+9*u, 5*h); lineTo(x+10*u, 5*h)
            }
        }
        drawPath(key, gold, style = Stroke(1.dp.toPx()))
    }
}
