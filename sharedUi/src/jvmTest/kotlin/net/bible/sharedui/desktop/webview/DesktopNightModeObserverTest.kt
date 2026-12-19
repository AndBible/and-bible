package net.bible.sharedui.desktop.webview

import java.nio.file.Files
import kotlin.test.Test
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import net.bible.sharedcore.platform.EXACT_WORKSPACE_COLOR_KEY
import net.bible.sharedui.MemoryAppSettings
import kotlin.test.assertEquals
import net.bible.sharedcore.platform.desktop.DesktopDeviceSettings
import net.bible.sharedlogic.platform.desktop.misc.DesktopNightModeState
import net.bible.sharedui.desktop.assembly.DesktopNightModeAdapter
import net.bible.sharedui.host.reading.HostNightModeObserver

/** The live night toggle must reach the Compose theme input ([HostNightModeObserver.dark]), through the real desktop sources. */
class DesktopNightModeObserverTest {
    @Test
    fun manualToggleFromTheOverflowMenuFlipsTheThemeInput() {
        val settings = DesktopDeviceSettings(Files.createTempDirectory("night").resolve("prefs.properties"))
        val source = DesktopNightModeAdapter(DesktopNightModeState(settings))
        var changes = 0
        val observer = HostNightModeObserver(source, DesktopDisplayModeSignals(source, runOnMain = { it() }), restored = { null }) { changes++ }
        observer.start()
        try {
            settings.setString("night_mode_pref3", "manual") // Application preferences: Manual
            assertEquals(false, observer.dark.value)
            settings.setBoolean("night_mode_pref", true) // the overflow menu's "Night mode" (HostReadingToolbarHost.setNightMode)
            assertEquals(true, observer.dark.value)
            assertEquals(1, changes)
            settings.setBoolean("night_mode_pref", false)
            assertEquals(false, observer.dark.value)
        } finally {
            observer.stop()
        }
    }

    /**
     * #4260: "Use the exact workspace color" is a display mode of the observer, so a write of its key must make the
     * observer report a change (the reading host then re-pushes the theme); other keys must not.
     */
    @Test
    fun exactWorkspaceColourSettingChangeTriggersRefresh() {
        val device = DesktopDeviceSettings(Files.createTempDirectory("night").resolve("prefs.properties"))
        val source = DesktopNightModeAdapter(DesktopNightModeState(device))
        val app = MemoryAppSettings()
        val changesFlow = MutableSharedFlow<String>(extraBufferCapacity = 8)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var changes = 0
        val observer = HostNightModeObserver(
            source, DesktopDisplayModeSignals(source, runOnMain = { it() }), app, changesFlow, restored = { null },
        ) { changes++ }
        try {
            observer.start(scope)
            app.setBoolean(EXACT_WORKSPACE_COLOR_KEY, true)
            changesFlow.tryEmit(EXACT_WORKSPACE_COLOR_KEY)
            assertEquals(1, changes)
            app.setBoolean("unrelated", true)
            changesFlow.tryEmit("unrelated")
            assertEquals(1, changes)
            app.setBoolean(EXACT_WORKSPACE_COLOR_KEY, false)
            changesFlow.tryEmit(EXACT_WORKSPACE_COLOR_KEY)
            assertEquals(2, changes)
        } finally {
            observer.stop()
            scope.cancel()
        }
    }
}
