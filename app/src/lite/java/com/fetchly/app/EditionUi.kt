package com.fetchly.app

import com.fetchly.app.ui.components.PlaqueButton
import com.fetchly.app.ui.components.PlaqueOutlinedButton
import com.fetchly.app.ui.components.TheatreBackdrop
import com.fetchly.app.ui.navigation.FetchlyNavigationDock
import com.fetchly.app.ui.theme.FetchlyTheme
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.fetchly.app.data.AppGraph
import com.fetchly.app.domain.batch.BatchLinks
import com.fetchly.app.domain.session.IncomingLinks
import com.fetchly.app.lite.*
import com.fetchly.app.ui.downloads.DownloadsViewModel
import com.fetchly.app.ui.settings.SettingsViewModel
import com.fetchly.app.ui.theme.UiScale
import com.fetchly.app.ui.welcome.WelcomeViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Edition boundary: full and Lite share download services, but have separate screens. */
object EditionUi {
    @Composable
    fun Root(graph: AppGraph, incoming: IncomingLinks, requestNotifications: (() -> Unit) -> Unit) {
        val welcomeVm: WelcomeViewModel = viewModel { WelcomeViewModel(graph.settings) }
        val welcome by welcomeVm.state.collectAsStateWithLifecycle()
        val uiScale by graph.settings.uiScale.collectAsStateWithLifecycle(initialValue = UiScale.COMPACT)
        FetchlyTheme(darkTheme = false, uiScale = uiScale) {
            Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                    when (welcome.completed) {
                        null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                        false -> Welcome(welcome.saving, welcome.error, welcomeVm::getStarted)
                        true -> Main(graph, incoming, requestNotifications)
                    }
                }
            }
        }
    }

    @Composable
    private fun Welcome(saving: Boolean, error: String?, start: () -> Unit) {
        val context = LocalContext.current
        val reducedMotion = remember { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
        var textVisible by remember { mutableStateOf(reducedMotion) }
        var buttonVisible by rememberSaveable { mutableStateOf(reducedMotion) }
        LaunchedEffect(Unit) { textVisible = true; if (!reducedMotion) delay(2500); buttonVisible = true }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val canvasHeight = maxHeight
            val contentTop = maxHeight * 0.22f
            Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                Box(Modifier.fillMaxWidth().heightIn(min = canvasHeight)) {
                    TheatreBackdrop(Modifier.matchParentSize())
                    Column(Modifier.align(Alignment.TopCenter).widthIn(max = 480.dp).fillMaxWidth()
                        .padding(top = contentTop, start = 28.dp, end = 28.dp, bottom = 150.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(18.dp)) {
                        AnimatedVisibility(textVisible, enter = fadeIn(tween(1100))) {
                            LitePanel {
                                Column(Modifier.padding(22.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                    Text("FETCHLY LITE", style = MaterialTheme.typography.headlineMedium)
                                    Text("Paste. Choose. Fetch.", style = MaterialTheme.typography.titleLarge)
                                    Text("Your favorite moments, ready to keep.\nPaste or share a public media link, choose your format, and download.",
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                                }
                            }
                        }
                        AnimatedVisibility(buttonVisible, enter = fadeIn(tween(800))) {
                            PlaqueButton(onClick = start, enabled = !saving, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)) {
                                Text(if (saving) "Starting…" else "Get started")
                            }
                        }
                        error?.let { Surface(color = MaterialTheme.colorScheme.surface) { Text(it, Modifier.padding(12.dp), color = MaterialTheme.colorScheme.error) } }
                    }
                }
            }
        }
    }

    @Composable
    private fun Main(graph: AppGraph, incomingLinks: IncomingLinks, requestNotifications: (() -> Unit) -> Unit) {
        var route by rememberSaveable { mutableStateOf("home") }
        var settingsOpen by rememberSaveable { mutableStateOf(false) }
        val tabState = rememberSaveableStateHolder()
        val vm: LiteResolveViewModel = viewModel { LiteResolveViewModel(graph.resolver, graph.queue, graph.settings.defaultQuality) }
        val state by vm.state.collectAsStateWithLifecycle()
        val downloadsVm: DownloadsViewModel = viewModel { DownloadsViewModel(graph.history, graph.queue, graph.downloadWorks) }
        val context = LocalContext.current
        val incoming by incomingLinks.pending.collectAsStateWithLifecycle()
        LaunchedEffect(incoming, state.adding, state.complete) {
            val entry = incoming ?: return@LaunchedEffect
            if (state.adding || state.complete) return@LaunchedEffect
            if (vm.resolve(entry.text)) {
                settingsOpen = false
                route = "home"
                incomingLinks.consume(entry.id)
            }
        }
        LaunchedEffect(state.complete) {
            if (state.complete) {
                val target = if (state.openLibrary) "library" else "downloads"
                state.notice?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
                route = target
                vm.dismiss()
            }
        }
        BackHandler(settingsOpen || route != "home") {
            if (settingsOpen) settingsOpen = false else route = "home"
        }
        Column(Modifier.fillMaxSize()) {
            if (settingsOpen) {
                val settingsVm: SettingsViewModel = viewModel { SettingsViewModel(graph.settings, graph.history, graph.engine) }
                Box(Modifier.weight(1f).background(MaterialTheme.colorScheme.background)) { LiteSettings(settingsVm) { settingsOpen = false } }
            } else {
                Box(Modifier.weight(1f)) {
                    tabState.SaveableStateProvider(route) {
                        if (route == "home") Home(state, vm) { settingsOpen = true }
                        else Box(Modifier.fillMaxSize()) {
                            TheatreBackdrop(Modifier.matchParentSize())
                            Column {
                                Header { settingsOpen = true }
                                LiteDownloads(downloadsVm, route == "library") { route = "home" }
                            }
                        }
                    }
                }
                FetchlyNavigationDock(route = route) { route = it }
            }
        }
        if (state.loading || state.items.isNotEmpty() || state.error != null) LiteFormatDialog(state, vm,
            download = { requestNotifications(vm::download) }, close = vm::dismiss)
    }

    @Composable
    private fun Header(settings: () -> Unit) {
        LitePanel(Modifier.fillMaxWidth().padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(painterResource(R.drawable.fetchly_logo), "Fetchly Lite Hermes logo", Modifier.size(44.dp))
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text("FETCHLY", style = MaterialTheme.typography.titleLarge)
                    Text("LITE", style = MaterialTheme.typography.labelSmall)
                }
                IconButton(onClick = settings) { Icon(Icons.Default.Settings, "Settings") }
            }
        }
    }

    @Composable
    private fun Home(state: LiteResolveState, vm: LiteResolveViewModel, settings: () -> Unit) {
        val clipboard = LocalClipboardManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        val snackbar = remember { SnackbarHostState() }
        val scope = rememberCoroutineScope()
        LaunchedEffect(state.input, state.autoFetchPending) {
            if (!state.autoFetchPending) return@LaunchedEffect
            delay(650)
            val current = vm.state.value
            if (current.autoFetchPending && current.input.isNotBlank() &&
                BatchLinks.parse(current.input).urls.size == 1) { keyboard?.hide(); vm.resolve() }
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val height = maxHeight
            Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                Box(Modifier.fillMaxWidth().heightIn(min = height)) {
                    TheatreBackdrop(Modifier.matchParentSize())
                    Column(Modifier.fillMaxWidth()) {
                        Header(settings)
                        LitePanel(Modifier.fillMaxWidth().padding(18.dp)) {
                            Text("Find it.\nKeep it.", style = MaterialTheme.typography.headlineLarge)
                            Text("Your links. Your media.\nSaved right to your phone.")
                            OutlinedTextField(state.input, vm::input, label = { Text("Media link") }, modifier = Modifier.fillMaxWidth(),
                                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                                keyboardActions = KeyboardActions(onGo = { keyboard?.hide(); vm.resolve() }))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                PlaqueOutlinedButton(onClick = {
                                    val pasted = clipboard.getText()?.text
                                    if (pasted.isNullOrBlank()) {
                                        scope.launch {
                                            snackbar.currentSnackbarData?.dismiss()
                                            snackbar.showSnackbar("Clipboard is empty.")
                                        }
                                    } else {
                                        vm.resolve(pasted)
                                        keyboard?.hide()
                                    }
                                }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("Paste") }
                                PlaqueButton(onClick = { keyboard?.hide(); vm.resolve() }, enabled = state.input.isNotBlank(), modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("Fetch") }
                            }
                            Text("Formats appear automatically when you paste.", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(16.dp))
        }
    }

    @Composable
    fun Share(graph: AppGraph, text: String, requestNotifications: (() -> Unit) -> Unit, close: () -> Unit) {
        val vm: LiteResolveViewModel = viewModel { LiteResolveViewModel(graph.resolver, graph.queue, graph.settings.defaultQuality) }
        val state by vm.state.collectAsStateWithLifecycle()
        val context = LocalContext.current
        val uiScale by graph.settings.uiScale.collectAsStateWithLifecycle(initialValue = UiScale.COMPACT)
        LaunchedEffect(text, state.adding) { if (!state.adding) vm.initializeShare(text) }
        BackHandler { if (!state.adding) close() }
        LaunchedEffect(state.adding) { (context as? android.app.Activity)?.setFinishOnTouchOutside(!state.adding) }
        LaunchedEffect(state.complete) { if (state.complete) {
            Toast.makeText(context, state.notice ?: "Added to downloads.", Toast.LENGTH_SHORT).show(); close()
        } }
        FetchlyTheme(darkTheme = false, uiScale = uiScale) { LiteFormatDialog(state, vm, { requestNotifications(vm::download) }, close, floating = true) }
    }
}
