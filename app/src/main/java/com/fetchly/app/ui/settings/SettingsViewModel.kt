package com.fetchly.app.ui.settings

import com.fetchly.app.data.engine.YtDlpEngine
import org.json.JSONObject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.CancellationException
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fetchly.app.data.db.HistoryRepository
import com.fetchly.app.data.prefs.SettingsStore
import com.fetchly.app.domain.model.DefaultQuality
import com.fetchly.app.domain.model.ThemeChoice
import com.fetchly.app.ui.theme.UiScale
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Settings' brain: appearance and download defaults from the preference
 * store, plus the one history action. There is deliberately nothing else a
 * user can configure — Fetchly runs entirely on this device.
 */
class SettingsViewModel internal constructor(
    themeFlow: Flow<ThemeChoice>,
    defaultQualityFlow: Flow<DefaultQuality>,
    uiScaleFlow: Flow<UiScale>,
    private val writeTheme: suspend (ThemeChoice) -> Unit,
    private val writeDefaultQuality: suspend (DefaultQuality) -> Unit,
    private val writeUiScale: suspend (UiScale) -> Unit,
    private val clearHistoryAction: suspend () -> Unit,
    private val runEngineMaintenance: suspend (String) -> String,
) : ViewModel() {

    constructor(
        settings: SettingsStore,
        history: HistoryRepository,
        engine: YtDlpEngine,
    ) : this(
        themeFlow = settings.theme,
        defaultQualityFlow = settings.defaultQuality,
        uiScaleFlow = settings.uiScale,
        writeTheme = settings::setTheme,
        writeDefaultQuality = settings::setDefaultQuality,
        writeUiScale = settings::setUiScale,
        clearHistoryAction = history::clear,
        runEngineMaintenance = engine::maintenance,
    )

    data class EngineState(
        val message: String = "Checking installed engine…",
        val busy: Boolean = false,
        val available: Boolean = false,
        val restart: Boolean = false,
        val hasOverride: Boolean = false,
    )
    private val _engineState = MutableStateFlow(EngineState())
    val engineState = _engineState.asStateFlow()
    private val _historyMessage = MutableStateFlow<String?>(null)
    val historyMessage = _historyMessage.asStateFlow()
    private val _settingsError = MutableStateFlow<String?>(null)
    val settingsError: StateFlow<String?> = _settingsError.asStateFlow()

    init { maintainEngine("status") }

    fun maintainEngine(action: String) {
        if (_engineState.value.busy) return
        _engineState.value = _engineState.value.copy(busy = true, message = when (action) {
            "install" -> "Downloading and verifying the engine update…"
            "check" -> "Checking for an engine update…"
            else -> "Checking installed engine…"
        })
        viewModelScope.launch {
            try {
                val report = JSONObject(runEngineMaintenance(action))
                _engineState.value = if (report.optBoolean("ok")) EngineState(
                    message = report.optString("message"),
                    available = report.optBoolean("available"),
                    restart = report.optBoolean("restart"),
                    hasOverride = report.optBoolean("override"),
                ) else _engineState.value.copy(busy = false,
                    message = report.optString("message").ifBlank { report.optString("error", "Couldn't update the engine. Try again.") })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _engineState.value = _engineState.value.copy(busy = false, message = "Couldn't update the engine. Check your connection and try again.")
            }
        }
    }

    val theme: StateFlow<ThemeChoice> = themeFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, ThemeChoice.SYSTEM)

    val defaultQuality: StateFlow<DefaultQuality> = defaultQualityFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, DefaultQuality.ASK)

    val uiScale: StateFlow<UiScale> = uiScaleFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, UiScale.COMPACT)

    fun setTheme(choice: ThemeChoice) = savePreference { writeTheme(choice) }

    fun setDefaultQuality(choice: DefaultQuality) = savePreference { writeDefaultQuality(choice) }

    fun setUiScale(choice: UiScale) = savePreference { writeUiScale(choice) }

    fun clearSettingsError() {
        _settingsError.value = null
    }

    private fun savePreference(write: suspend () -> Unit) {
        viewModelScope.launch {
            _settingsError.value = null
            try {
                write()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _settingsError.value = "Couldn't save your setting. Check available storage and try again."
            }
        }
    }

    /** Empties the list; files already published stay in the media library. */
    fun clearHistory() {
        viewModelScope.launch {
            try {
                clearHistoryAction()
                _historyMessage.value = "Finished history cleared. Active downloads and saved files stay."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _historyMessage.value = "Couldn't clear history. Try again."
            }
        }
    }
}
