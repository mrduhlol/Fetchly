package com.fetchly.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Primary actions keep the ivory plaque treatment in both palettes. */
object FetchlyButtonColors {
    val container: Color @Composable get() = com.fetchly.app.ui.theme.ActionStone
    val content: Color @Composable get() = com.fetchly.app.ui.theme.OnActionStone
}
