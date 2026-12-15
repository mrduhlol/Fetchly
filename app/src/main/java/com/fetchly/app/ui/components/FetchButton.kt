package com.fetchly.app.ui.components

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fetchly.app.ui.theme.AntiqueGold

/** The one big button; shows a spinner and honest "Fetching…" while busy. */
@Composable
fun FetchButton(
    loading: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PlaqueButton(
        onClick = onClick,
        enabled = enabled && !loading,
        obsidian = true,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp),
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = AntiqueGold,
            )
            Spacer(Modifier.width(10.dp))
            Text("Fetching…")
        } else {
            Laurel()
            Spacer(Modifier.width(16.dp))
            Text("FETCH", letterSpacing = 3.sp)
            Spacer(Modifier.width(16.dp))
            Laurel(mirrored = true)
        }
    }
}
