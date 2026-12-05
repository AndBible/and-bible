/*
 * Copyright (c) 2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
 *
 * This file is part of AndBible: Bible Study (http://github.com/AndBible/and-bible).
 *
 * AndBible is free software: you can redistribute it and/or modify it under the
 * terms of the GNU General Public License as published by the Free Software Foundation,
 * either version 3 of the License, or (at your option) any later version.
 *
 * AndBible is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with AndBible.
 * If not, see http://www.gnu.org/licenses/.
 */

package net.bible.sharedui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import net.bible.service.common.DisplayColorMode
import net.bible.sharedcore.theme.accentArgbFor

// Base accents (colored). Adjust hues later; e-ink polish is not chased in Phase 0.
private val BookmarkBase = Color(0xFFFFC107)
private val ActiveWindowBase = Color(0xFF2196F3)
private val HelperLineBase = Color(0xFF4CAF50)

/** The active [DisplayColorMode], exposed so content (e.g. the passage-grid category palette) can
 *  grey its own non-scheme colors in BW and use ink in MONOCHROME/COLOR_EINK. Defaults to NORMAL
 *  outside an [AbTheme]. */
val LocalDisplayColorMode = staticCompositionLocalOf { DisplayColorMode.NORMAL }

/** Whether [AbTheme] resolved to the dark scheme. Exposed so content can branch on night mode
 *  without re-deriving it from a colour. Defaults to `false` outside an [AbTheme]. */
val LocalIsDarkTheme = staticCompositionLocalOf { false }

/** The host's system-colour opt-in, also used to resolve unset colours of non-active workspaces. */
@OptIn(kotlin.experimental.ExperimentalObjCRefinement::class)
@kotlin.native.HiddenFromObjC
val LocalUseSystemColors = staticCompositionLocalOf { false }

/** The user's "Use the exact workspace color" opt-in (#4260), as passed to [AbTheme]. */
@OptIn(kotlin.experimental.ExperimentalObjCRefinement::class)
@kotlin.native.HiddenFromObjC
val LocalExactWorkspaceColor = staticCompositionLocalOf { false }

/**
 * Whether the host already disables Compose motion through its recomposer (Android, including goldens).
 * Set `true` only when the host's recomposer context carries the app motion-duration scale (Android's
 * `AppMotionDurationScale`): menus then keep Material's transitions. `false` makes menus use the instant
 * Popup path when [LocalDisableAnimations] is on. iOS and desktop leave it `false`. Only menus read it;
 * sheets and navigation use their own [LocalDisableAnimations] fallbacks.
 */
@OptIn(kotlin.experimental.ExperimentalObjCRefinement::class)
@kotlin.native.HiddenFromObjC
val LocalMotionDurationScaleHandledByHost = staticCompositionLocalOf { false }

/**
 * AndBible's Material3 theme for the Compose UI path.
 *
 * @param darkTheme whether to use the dark color scheme. **Hosts MUST supply this from
 *   [net.bible.service.device.ScreenSettings.nightMode]** (the resolved app night boolean —
 *   honours AndBible's auto/sunset/manual/system night setting, the same source the classic
 *   screens read). The [isSystemInDarkTheme] default is only a fallback for `@Preview`s and
 *   tests that have no `ScreenSettings`; a real host that lets it default would wrongly follow
 *   the OS theme instead of AndBible's own night setting. This is the contract every Compose host
 *   follows — thread it exactly like [colorMode]/[disableAnimations] come from `CommonUtils`.
 * @param colorMode NORMAL keeps full color; BW greys the whole base scheme; MONOCHROME and
 *   COLOR_EINK use the ink/paper scheme and ink accents (COLOR_EINK keeps its bookmark label
 *   colours outside the theme, see [DisplayColorMode.keepsBookmarkColors]).
 * @param disableAnimations exposed to content via [LocalDisableAnimations].
 * @param seedArgb the workspace colour used as the Material 3 seed (A/B batch 4b). `null` — the
 *   default -- is the default workspace colour (`#444444`) in NORMAL. `:app` hosts do not pass
 *   this by hand; `AbAppTheme` supplies it.
 * @param useSystemColors the user's opt-in "Use system colors (Material You)"; see [abColorScheme].
 * @param exactWorkspaceColor the user's opt-in "Use the exact workspace color" (#4260); see [abColorScheme].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AbTheme(
    seedArgb: Int? = null,
    darkTheme: Boolean = isSystemInDarkTheme(),
    colorMode: DisplayColorMode = DisplayColorMode.NORMAL,
    disableAnimations: Boolean = false,
    useSystemColors: Boolean = false,
    exactWorkspaceColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    // abColorScheme returns the FINAL scheme: seeding and the BW greyscale pass both happen inside
    // it, so this host cannot fall out of step with the BibleView payload builder, which calls the
    // same function. MONOCHROME and COLOR_EINK share the ink/paper look and ink accents (#4069).
    val scheme = abColorScheme(seedArgb, darkTheme, colorMode, useSystemColors, exactWorkspaceColor)
    val mono = colorMode.isInkBase
    val accents = if (mono) {
        val ink = monoInk(darkTheme)
        AbColors(bookmark = ink, activeWindow = ink, helperLine = ink, monoDisabled = MonoDisabled)
    } else AbColors(
        bookmark = Color(accentArgbFor(BookmarkBase.toArgb(), colorMode)),
        activeWindow = Color(accentArgbFor(ActiveWindowBase.toArgb(), colorMode)),
        helperLine = Color(accentArgbFor(HelperLineBase.toArgb(), colorMode)),
        monoDisabled = scheme.onSurface.copy(alpha = 0.38f),
    )
    CompositionLocalProvider(
        LocalAbColors provides accents,
        LocalDisableAnimations provides disableAnimations,
        LocalDisplayColorMode provides colorMode,
        LocalIsDarkTheme provides darkTheme,
        LocalUseSystemColors provides useSystemColors,
        LocalExactWorkspaceColor provides exactWorkspaceColor,
    ) {
        MaterialTheme(colorScheme = scheme) {
            if (mono) {
                CompositionLocalProvider(LocalRippleConfiguration provides null, content = content)
            } else content()
        }
    }
}
