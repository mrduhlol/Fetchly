package com.fetchly.app.ui.components.palette

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog

data class CommandAction(
    val id: String,
    val title: String,
    val subtitle: String,
    val category: String,
    val keywords: List<String> = emptyList(),
)

@Composable
fun FetchlyCommandPalette(
    visible: Boolean,
    actions: List<CommandAction>,
    onDismiss: () -> Unit,
    onSelect: (CommandAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!visible) return

    Dialog(onDismissRequest = onDismiss) {
        var query by rememberSaveable { mutableStateOf("") }
        val focus = remember { FocusRequester() }
        val groups = remember(actions, query) {
            val terms = query.trim().lowercase().split(Regex("\\s+"))
            actions.filter { action ->
                query.isBlank() || action.matches(terms)
            }.groupBy { it.category }
        }
        val colors = MaterialTheme.colorScheme
        val typography = MaterialTheme.typography

        Surface(
            modifier = modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
            color = colors.surface,
            tonalElevation = 3.dp,
        ) {
            Column {
                TextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    singleLine = true,
                    placeholder = { Text("Search quick actions") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        IconButton(onClick = { if (query.isEmpty()) onDismiss() else query = "" }) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = if (query.isEmpty()) "Close" else "Clear search",
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(
                        onSearch = { groups.values.firstOrNull()?.firstOrNull()?.let(onSelect) },
                    ),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                    ),
                )
                HorizontalDivider(color = colors.outline.copy(alpha = 0.2f))
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 440.dp)) {
                    if (groups.isEmpty()) {
                        item {
                            Text(
                                "No matching actions",
                                modifier = Modifier.padding(24.dp),
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                    groups.forEach { (category, commands) ->
                        item {
                            Text(
                                category,
                                modifier = Modifier.padding(start = 20.dp, top = 16.dp, bottom = 4.dp)
                                    .semantics { heading() },
                                style = typography.labelLarge,
                                color = colors.secondary,
                            )
                        }
                        items(commands, key = { it.id }) { command ->
                            Column(
                                Modifier.fillMaxWidth().clickable { onSelect(command) }
                                    .padding(horizontal = 20.dp, vertical = 12.dp),
                            ) {
                                Text(command.title, style = typography.titleSmall)
                                Text(
                                    command.subtitle,
                                    style = typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
        LaunchedEffect(focus) { focus.requestFocus() }
    }
}

private fun CommandAction.matches(terms: List<String>): Boolean {
    val fields = (listOf(title, subtitle, category) + keywords).map { it.lowercase() }
    return terms.all { term ->
        fields.any { term in it } || (term.length >= 3 && title.lowercase().containsInOrder(term))
    }
}

private fun String.containsInOrder(term: String): Boolean {
    var start = 0
    for (character in term) {
        val index = indexOf(character, start)
        if (index < 0) return false
        start = index + 1
    }
    return true
}

fun defaultFetchlyCommands(): List<CommandAction> = listOf(
    CommandAction(
        "paste_turbo_fetch", "Paste & Turbo Fetch", "Start a download from a copied link.",
        "Downloads", listOf("clipboard", "url"),
    ),
    CommandAction(
        "batch_extract_clipboard", "Batch Extract Clipboard", "Find all links in copied text.",
        "Downloads", listOf("bulk", "multiple", "urls"),
    ),
    CommandAction(
        "vault_insights", "Vault Insights", "View library statistics and storage usage.",
        "Library", listOf("analytics", "stats"),
    ),
    CommandAction(
        "export_library_backup", "Export Library Backup", "Save a backup of your library.",
        "Library", listOf("archive"),
    ),
    CommandAction(
        "clear_temp_cache", "Clear Temp Cache", "Free up space by removing temporary files.",
        "Maintenance", listOf("cleanup", "storage"),
    ),
    CommandAction(
        "toggle_wifi_only", "Toggle Wi-Fi Only", "Switch the Wi-Fi requirement for downloads.",
        "Settings", listOf("wifi", "network", "mobile data"),
    ),
)
