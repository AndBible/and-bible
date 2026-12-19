package net.bible.sharedlogic.platform.desktop.misc

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import net.bible.sharedcore.platform.desktop.DesktopDeviceSettings

class DesktopNightModeStateTest {
    @Test fun nightModeChangeNotifiesSignalsOnce() {
        val settings = DesktopDeviceSettings(Files.createTempDirectory("night").resolve("settings"))
        val state = DesktopNightModeState(settings)
        var changes = 0
        val stop = state.observeChanges { changes++ }
        settings.putString("night_mode_pref3", "manual")
        settings.putBoolean("night_mode_pref", true)
        settings.putBoolean("night_mode_pref", true)
        settings.putString("other", "value")
        assertEquals(2, changes)
        stop()
    }

    @Test fun manualNightModePersists() {
        val path = Files.createTempDirectory("night").resolve("settings")
        val settings = DesktopDeviceSettings(path)
        settings.putString("night_mode_pref3", "manual")
        settings.putBoolean("night_mode_pref", true)
        assertTrue(DesktopNightModeState(DesktopDeviceSettings(path)).nightMode)
    }

    /** A system appearance the test flips by hand; [observe] callbacks run synchronously. */
    private class FakeAppearance(var dark: Boolean) : DesktopSystemAppearance {
        val listeners = mutableListOf<() -> Unit>()
        override fun isDark() = dark
        override fun observe(onChange: () -> Unit): () -> Unit {
            listeners += onChange
            return { listeners -= onChange }
        }
        fun flip(to: Boolean) { dark = to; listeners.toList().forEach { it() } }
    }

    private fun settings() = DesktopDeviceSettings(Files.createTempDirectory("night").resolve("settings"))

    @Test fun systemModeFollowsTheSystemAppearance() {
        val appearance = FakeAppearance(dark = true)
        val state = DesktopNightModeState(settings(), appearance)
        assertTrue(state.nightMode, "an absent mode is \"system\", so a dark system means night mode at start")
        appearance.dark = false
        assertFalse(state.nightMode, "read live, not cached")
    }

    @Test fun manualModeIgnoresTheSystemAppearance() {
        val s = settings()
        s.putString("night_mode_pref3", "manual")
        assertFalse(DesktopNightModeState(s, FakeAppearance(dark = true)).nightMode)
    }

    @Test fun aSystemAppearanceChangeNotifiesOnlyInSystemModeAndStopEndsTheWatch() {
        val s = settings()
        val appearance = FakeAppearance(dark = false)
        val state = DesktopNightModeState(s, appearance)
        var changes = 0
        val stop = state.observeChanges { changes++ }
        appearance.flip(true)
        assertEquals(1, changes)
        appearance.flip(true) // no real change
        assertEquals(1, changes)
        s.putString("night_mode_pref3", "manual")
        assertEquals(2, changes)
        appearance.flip(false) // manual: the resolved answer does not move
        assertEquals(2, changes)
        stop()
        assertTrue(appearance.listeners.isEmpty())
    }
}
