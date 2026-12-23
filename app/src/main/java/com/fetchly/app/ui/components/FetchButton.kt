package com.fetchly.app.ui.components

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import com.fetchly.app.R
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.fetchly.app.ui.theme.ApolloActionEdge
import com.fetchly.app.ui.theme.ApolloActionFill
import com.fetchly.app.ui.theme.ApolloActionInk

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
        fill = ApolloActionFill,
        ink = ApolloActionInk,
        edge = ApolloActionEdge,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = ApolloActionInk,
            )
            Spacer(Modifier.width(10.dp))
            Text("Fetching…")
        } else {
            Icon(painterResource(R.drawable.ic_stat_download), null, Modifier.size(22.dp))
            Spacer(Modifier.width(10.dp))
            Text("Fetch")
        }
    }
}
