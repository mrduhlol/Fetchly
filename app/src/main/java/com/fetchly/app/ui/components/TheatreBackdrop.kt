package com.fetchly.app.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import com.fetchly.app.R

@Composable
internal fun TheatreBackdrop(modifier: Modifier = Modifier) {
    val background = MaterialTheme.colorScheme.background
    Box(modifier.background(background)) {
        Image(
            painter = painterResource(R.drawable.fetchly_apollo_theatre),
            contentDescription = null,
            modifier = Modifier.matchParentSize(),
            contentScale = ContentScale.Crop,
            alignment = Alignment.BottomCenter,
            alpha = if (background.luminance() < 0.5f) 0.17f else 0.24f,
        )
        Box(
            Modifier.matchParentSize().background(
                Brush.verticalGradient(0f to background, 0.24f to background, 0.88f to Color.Transparent),
            ),
        )
    }
}
