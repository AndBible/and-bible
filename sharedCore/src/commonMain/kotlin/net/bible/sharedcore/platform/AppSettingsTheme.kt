package net.bible.sharedcore.platform

import net.bible.service.common.DisplayColorMode

/*
 * The theme-relevant reads over [AppSettings]. They live in common code so the common host theme
 * (`AbHostTheme`) resolves exactly what Android's `CommonUtils.AndBibleSettings` resolves; the
 * only platform input is whether the device is an Onyx e-ink device ([isOnyx]), which changes the
 * defaults.
 */

/** The user's colour mode; unset falls back to [DisplayColorMode.defaultFor]. */
fun AppSettings.resolveDisplayColorMode(isOnyx: Boolean): DisplayColorMode =
    DisplayColorMode.fromValue(getString("display_color_mode", null)) ?: DisplayColorMode.defaultFor(isOnyx)

/** "No animations" setting; unset defaults to true on Onyx devices. */
fun AppSettings.resolveDisableAnimations(isOnyx: Boolean): Boolean = getBoolean("disable_animations", isOnyx)

/** Settings key of the opt-in "Use system colors (Material You)" switch. */
const val USE_SYSTEM_COLORS_KEY = "use_system_colors"

/**
 * Whether the user opted into the platform's dynamic system colours (Material You). Default off.
 * Only a platform that offers them acts on it (see `systemColorSchemeProvider` in `:sharedUi`).
 */
fun AppSettings.resolveUseSystemColors(): Boolean = getBoolean(USE_SYSTEM_COLORS_KEY, false)

/** Settings key of the opt-in "Use the exact workspace color" switch (#4260). */
const val EXACT_WORKSPACE_COLOR_KEY = "exact_workspace_color"

/**
 * Whether the reading toolbar shows the workspace colour exactly as chosen instead of a tone derived
 * from it. Default off; only acts in NORMAL colour mode with a workspace colour set (see `abColorScheme`).
 */
fun AppSettings.resolveExactWorkspaceColor(): Boolean = getBoolean(EXACT_WORKSPACE_COLOR_KEY, false)
