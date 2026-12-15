package com.fetchly.app.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fetchly.app.domain.model.Platform
import com.fetchly.app.domain.platform.Capability
import com.fetchly.app.domain.platform.PlatformDetector
import com.fetchly.app.ui.components.*
import com.fetchly.app.ui.theme.DisplayFontFamily

@Composable
fun HomeScreen(
    viewModel: HomeViewModel,
    onOpenResult: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenBatch: () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val fetch = { keyboard?.hide(); viewModel.fetch() }

    LifecycleResumeEffect(Unit) {
        viewModel.offerClipboard(clipboard.getText()?.text)
        onPauseOrDispose { }
    }
    LaunchedEffect(state.success) {
        if (state.success) {
            viewModel.consumeSuccess()
            onOpenResult()
        }
    }

    LaunchedEffect(state.batchReady) {
        if (state.batchReady) { viewModel.consumeBatchReady(); onOpenBatch() }
    }
    var menu by remember { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.width(maxWidth.coerceAtMost(640.dp)).fillMaxHeight()
                .verticalScroll(rememberScrollState()).padding(horizontal = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Box(Modifier.align(Alignment.CenterStart)) {
                    IconButton(onClick = { menu = true }) {
                        Icon(Icons.Filled.Menu, "Menu", tint = MaterialTheme.colorScheme.secondary)
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Downloads") }, onClick = { menu = false; onOpenDownloads() })
                        DropdownMenuItem(text = { Text("Add multiple links") }, enabled = !state.analyzing,
                            onClick = { menu = false; viewModel.openBatch() })
                    }
                }
                TempleSeal()
                IconButton(onClick = onOpenSettings, modifier = Modifier.align(Alignment.CenterEnd)) {
                    Icon(Icons.Filled.Settings, "Settings", tint = MaterialTheme.colorScheme.secondary)
                }
            }
            Text("FETCHLY", style = MaterialTheme.typography.headlineLarge, letterSpacing = 5.sp)
            Text("MEDIA UTILITY", style = MaterialTheme.typography.labelMedium,
                letterSpacing = 3.sp, color = MaterialTheme.colorScheme.secondary)
            Spacer(Modifier.height(12.dp))
            OlympusHero()
            Meander()
            Spacer(Modifier.height(12.dp))
            Surface(
                modifier = Modifier.fillMaxWidth().engravedCorners(MaterialTheme.colorScheme.secondary),
                shape = CutCornerShape(0.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.65f)),
            ) {
                Column(Modifier.heightIn(min = 280.dp).padding(horizontal = 18.dp, vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("FETCH MEDIA", fontFamily = DisplayFontFamily, letterSpacing = 1.sp, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        TextButton(
                            enabled = !state.analyzing,
                            onClick = { clipboard.getText()?.text?.let(viewModel::onInputChange) },
                        ) {
                            Icon(Icons.Filled.Add, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Paste")
                        }
                    }
                    UrlInput(state.input, viewModel::onInputChange, !state.analyzing, fetch)
                    state.detected?.let {
                        Text(detectedLine(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    state.suggestion?.let {
                        ClipboardSuggestion(it, viewModel::acceptSuggestion, viewModel::dismissSuggestion)
                    }
                    FetchButton(loading = state.analyzing, enabled = state.canFetch, onClick = fetch)
                    TextButton(onClick = viewModel::openBatch, enabled = !state.analyzing, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Add multiple links") }
                    state.status?.let { StatusCard(it, isError = false) }
                    if (state.analyzing) TextButton(onClick = viewModel::cancelFetch) { Text("Cancel") }
                    state.error?.let {
                        StatusCard(it, isError = true)
                        if (com.fetchly.app.domain.security.UrlSecurity.validate(state.input) is com.fetchly.app.domain.security.UrlValidation.Valid) RecoveryActions(
                            raw = state.errorRaw ?: it,
                            sourceUrl = state.input,
                            onRetry = { viewModel.fetch() },
                            onOpenSettings = onOpenSettings,
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            SupportedApps()
            Text("© mrduhlol", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 16.dp))
        }
    }
}

@Composable
private fun ClipboardSuggestion(
    url: String,
    onAccept: () -> Unit,
    onDismiss: () -> Unit,
) {
    Surface(
        onClick = onAccept,
        modifier = Modifier.fillMaxWidth(),
        shape = CutCornerShape(6.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Filled.Add,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "Paste from clipboard",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                Text(
                    url,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onDismiss) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = "Dismiss the clipboard suggestion",
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        }
    }
}

private fun detectedLine(platform: Platform): String = when (PlatformDetector.capability(platform)) {
    Capability.SUPPORTED -> "${PlatformDetector.label(platform)} link detected"
    Capability.BEST_EFFORT -> "${PlatformDetector.label(platform)} · availability varies by link"
}
