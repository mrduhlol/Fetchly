package com.fetchly.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Primary plaque actions use plum and ivory across both palettes. */
object FetchlyButtonColors {
    val container: Color @Composable get() = com.fetchly.app.ui.theme.ApolloActionFill
    val content: Color @Composable get() = com.fetchly.app.ui.theme.ApolloActionInk
}
