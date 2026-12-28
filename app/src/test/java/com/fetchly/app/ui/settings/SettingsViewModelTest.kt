package com.fetchly.app.ui.settings

import com.fetchly.app.MainDispatcherRule
import com.fetchly.app.domain.model.DefaultQuality
import com.fetchly.app.domain.model.ThemeChoice
import com.fetchly.app.ui.theme.UiScale
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private fun createViewModel(
        writeTheme: suspend (ThemeChoice) -> Unit = {},
        writeDefaultQuality: suspend (DefaultQuality) -> Unit = {},
        writeUiScale: suspend (UiScale) -> Unit = {},
        clearHistory: suspend () -> Unit = {},
    ): SettingsViewModel = SettingsViewModel(
        themeFlow = MutableStateFlow(ThemeChoice.SYSTEM),
        defaultQualityFlow = MutableStateFlow(DefaultQuality.ASK),
        uiScaleFlow = MutableStateFlow(UiScale.COMPACT),
        writeTheme = writeTheme,
        writeDefaultQuality = writeDefaultQuality,
        writeUiScale = writeUiScale,
        clearHistoryAction = clearHistory,
        runEngineMaintenance = { """{"ok":true,"message":"Bundled engine ready."}""" },
    )

    @Test
    fun `preference write IOExceptions expose a visible settings error and recover on success`() =
        runTest(main.dispatcher) {
            var failTheme = true
            var failQuality = true
            var failScale = true
            val vm = createViewModel(
                writeTheme = { if (failTheme) throw IOException("disk full") },
                writeDefaultQuality = { if (failQuality) throw IOException("disk full") },
                writeUiScale = { if (failScale) throw IOException("disk full") },
            )
            advanceUntilIdle()
            assertNull(vm.settingsError.value)

            vm.setTheme(ThemeChoice.DARK)
            advanceUntilIdle()
            assertNotNull(vm.settingsError.value)

            failTheme = false
            vm.setTheme(ThemeChoice.LIGHT)
            advanceUntilIdle()
            assertNull(vm.settingsError.value)

            vm.setDefaultQuality(DefaultQuality.BEST)
            advanceUntilIdle()
            assertNotNull(vm.settingsError.value)

            failQuality = false
            vm.setDefaultQuality(DefaultQuality.ASK)
            advanceUntilIdle()
            assertNull(vm.settingsError.value)

            vm.setUiScale(UiScale.LARGE)
            advanceUntilIdle()
            assertNotNull(vm.settingsError.value)

            failScale = false
            vm.setUiScale(UiScale.STANDARD)
            advanceUntilIdle()
            assertNull(vm.settingsError.value)
        }

    @Test
    fun `preference write CancellationException is rethrown without reporting a storage error`() =
        runTest(main.dispatcher) {
            val vm = createViewModel(
                writeTheme = { throw CancellationException("cancelled") },
                writeDefaultQuality = { throw CancellationException("cancelled") },
                writeUiScale = { throw CancellationException("cancelled") },
            )
            advanceUntilIdle()

            vm.setTheme(ThemeChoice.DARK)
            vm.setDefaultQuality(DefaultQuality.BEST)
            vm.setUiScale(UiScale.LARGE)
            advanceUntilIdle()

            assertNull(vm.settingsError.value)
        }

    @Test
    fun `clearSettingsError dismisses an active settings error`() = runTest(main.dispatcher) {
        val vm = createViewModel(writeTheme = { throw IOException("read-only") })
        advanceUntilIdle()

        vm.setTheme(ThemeChoice.DARK)
        advanceUntilIdle()
        assertNotNull(vm.settingsError.value)

        vm.clearSettingsError()
        assertEquals(null, vm.settingsError.value)
    }
}
