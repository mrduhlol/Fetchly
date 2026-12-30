package com.fetchly.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.viewmodel.compose.viewModel
import com.fetchly.app.ui.welcome.WelcomeViewModel
import com.fetchly.app.ui.welcome.WelcomeScreen
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.fetchly.app.ui.splash.FetchlySplash
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.rememberNavController
import com.fetchly.app.data.AppGraph
import com.fetchly.app.domain.model.ThemeChoice
import com.fetchly.app.ui.navigation.FetchlyNav
import com.fetchly.app.ui.navigation.Routes
import com.fetchly.app.ui.theme.FetchlyAppTheme
import com.fetchly.app.ui.theme.FetchlyTheme

class MainActivity : ComponentActivity() {

    private val graph: AppGraph get() = (application as FetchlyApp).graph
    private val activitySession: ActivitySessionViewModel by lazy {
        ViewModelProvider(this)[ActivitySessionViewModel::class.java]
    }
    private var pendingViewLink by mutableStateOf<String?>(null)

    /** Notification permission prompt; the ask happens once, quietly. */
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (redirectSharedIntent(intent, finishMain = true)) return
        enableEdgeToEdge()
        val sessionOwner = activitySession
        if (savedInstanceState == null) {
            handleIncoming(intent)
        } else {
            val restored = savedInstanceState.getString(STATE_PENDING_VIEW_LINK)
            if (sessionOwner.shouldRestorePendingLink(restored)) {
                deliverViewLink(restored!!)
            }
        }
        if (BuildConfig.IS_LITE) {
            enableEdgeToEdge(statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
                navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT))
            setContent { EditionUi.Root(graph, sessionOwner.incoming) { action ->
                requestNotificationPermissionIfNeeded()
                action()
            } }
            return
        }
        setContent {
            val welcomeViewModel: WelcomeViewModel = viewModel { WelcomeViewModel(graph.settings) }
            val welcome by welcomeViewModel.state.collectAsStateWithLifecycle()
            val choice by graph.settings.theme
                .collectAsStateWithLifecycle(initialValue = null)
            var splashVisible by remember { mutableStateOf(savedInstanceState == null) }
            val startupReady = welcome.completed != null && choice != null
            // The welcome page uses the dark Apollo presentation from the design board.
            val dark = if (welcome.completed != true) true else when (choice) {
                ThemeChoice.SYSTEM -> isSystemInDarkTheme()
                ThemeChoice.LIGHT -> false
                ThemeChoice.DARK -> true
                null -> true
            }
            // Status-bar icon lightness follows the in-app theme, not just
            // the system one.
            val darkSystemBars = dark || splashVisible
            LaunchedEffect(darkSystemBars) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { darkSystemBars },
                    navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { darkSystemBars },
                )
            }
            LaunchedEffect(welcome.completed, splashVisible) {
                if (welcome.completed == true && !splashVisible) requestNotificationPermissionIfNeeded()
            }
            FetchlyAppTheme(darkTheme = dark) {
                Surface(modifier = Modifier.fillMaxSize(), color = androidx.compose.material3.MaterialTheme.colorScheme.background) {
                    Box(Modifier.fillMaxSize()) {
                        Box(modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
                            when (welcome.completed) {
                                null -> Unit
                                false -> WelcomeScreen(welcome, welcomeViewModel::getStarted)
                                true -> {
                                    val navigation = rememberNavController()
                                    FetchlyNav(graph, sessionOwner.session, sessionOwner.incoming, navigation)
                                    LaunchedEffect(pendingViewLink) {
                                        val link = pendingViewLink ?: return@LaunchedEffect
                                        navigation.popBackStack(Routes.HOME, inclusive = false)
                                        sessionOwner.incoming.share(link)
                                        pendingViewLink = null
                                    }
                                }
                            }
                        }
                        if (splashVisible) {
                            FetchlySplash(ready = startupReady, onFinished = { splashVisible = false })
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (redirectSharedIntent(intent)) return
        setIntent(intent)
        handleIncoming(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val pending = pendingViewLink ?: activitySession.incoming.text.value
        outState.putString(STATE_PENDING_VIEW_LINK, pending)
    }

    private fun redirectSharedIntent(incoming: Intent?, finishMain: Boolean = false): Boolean {
        if (incoming?.action != Intent.ACTION_SEND && incoming?.action != Intent.ACTION_SEND_MULTIPLE) return false
        startActivity(Intent(incoming).setClass(this, ShareDownloadActivity::class.java)
            .setFlags(0))
        // A legacy explicit share can create MainActivity on top of the caller.
        if (finishMain) finish()
        return true
    }

    private fun handleIncoming(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        intent.dataString?.let { deliverViewLink(it) }
    }

    private fun deliverViewLink(link: String) {
        if (BuildConfig.IS_LITE) activitySession.incoming.share(link)
        else pendingViewLink = link.take(128 * 1024 + 1)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) return

        val preferences = getSharedPreferences("share_download", MODE_PRIVATE)
        if (preferences.getBoolean("asked_for_notifications", false)) return
        preferences.edit().putBoolean("asked_for_notifications", true).apply()
        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private companion object {
        const val STATE_PENDING_VIEW_LINK = "pendingViewLink"
    }
}
