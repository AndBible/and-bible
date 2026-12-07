package net.bible.sharedlogic.platform.desktop.misc

import net.bible.sharedcore.platform.desktop.DesktopDeviceSettings
import net.bible.sharedlogic.platform.NightModeState
import net.bible.sharedlogic.platform.resolveNightMode

/**
 * Desktop [NightModeState]: the `night_mode_pref3` mode (absent = `"system"`) and the manual `night_mode_pref` Boolean
 * from the device settings, resolved by the common [resolveNightMode]. `"system"` follows [systemAppearance], read
 * live on every access (#4283: it used to be hard-wired to light).
 */
class DesktopNightModeState(
    private val settings: DesktopDeviceSettings,
    private val systemAppearance: DesktopSystemAppearance = DesktopSystemAppearance.None,
) : NightModeState {
    val mode: String get() = settings.getString("night_mode_pref3", "system") ?: "system"
    val manual: Boolean get() = mode == "manual"
    override val nightMode: Boolean
        get() = resolveNightMode(mode, settings.getBoolean("night_mode_pref", false), systemAppearance.isDark(), autoReading = null)

    /**
     * Calls [onChange] (any thread) once per real change of [nightMode] or [manual], whether a settings write or a
     * system appearance change caused it. Returns the function that stops both watches.
     */
    fun observeChanges(onChange: () -> Unit): () -> Unit {
        val lock = Any()
        var previous = snapshot()
        val check = {
            val changed = synchronized(lock) { snapshot().let { now -> (now != previous).also { previous = now } } }
            if (changed) onChange()
        }
        val stopSettings = settings.observeChanges(check)
        val stopSystem = systemAppearance.observe(check)
        return {
            stopSettings()
            stopSystem()
        }
    }

    private fun snapshot() = listOf(manual, nightMode)
}
