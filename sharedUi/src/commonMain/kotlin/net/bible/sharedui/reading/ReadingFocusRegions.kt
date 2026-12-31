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
package net.bible.sharedui.reading

import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import net.bible.sharedui.components.platformDesktopScrolling

/**
 * The parts of the reading view that F6 steps through on the desktop (#4389): the toolbar, the active window's text and
 * the window buttons at the bottom. The text pane keeps Tab for the page's own links and scrolls without an end, so a
 * key is needed that leaves it. It also knows whether the main menu was opened from its button, which gets the focus back.
 *
 * Main (composition) thread only.
 */
internal class ReadingFocusRegions(private val inputMode: InputModeManager) {
    private class Region {
        val requester = FocusRequester()
        var hasFocus = false

        /** A pane's ☰ button. */
        var buttonHasFocus = false
    }

    private val toolbar = Region()
    private val rail = Region()
    private val panes = mutableMapOf<String, Region>()
    private val menuButton = Region()
    private var menuButtonOpened = false

    private var activeWindowId = ""

    /** True while something lies over the reading view, whose focus must stay in it. */
    var covered: () -> Boolean = { false }

    val toolbarModifier: Modifier = Modifier.region(toolbar).focusGroup()
    val railModifier: Modifier = Modifier.region(rail).focusGroup()
    val menuButtonModifier: Modifier = Modifier.region(menuButton)

    /** The windows on screen; a closed one takes its last known focus with it. */
    fun windowsShown(ids: Collection<String>, active: String) {
        panes.keys.retainAll(ids.toSet())
        activeWindowId = active
    }

    /** For the modifier the pane itself puts before its focus target. */
    fun paneModifier(windowId: String): Modifier = Modifier.region(panes.getOrPut(windowId) { Region() })

    /** The pane's ☰ button counts as its window's text: F6 goes on from there. */
    fun paneButtonModifier(windowId: String): Modifier {
        val region = panes.getOrPut(windowId) { Region() }
        return Modifier.onFocusChanged { region.buttonHasFocus = it.hasFocus }
    }

    private fun Modifier.region(region: Region): Modifier =
        focusRequester(region.requester).onFocusChanged { region.hasFocus = it.hasFocus }

    /**
     * Moves the focus to the next part, or the previous one, skipping parts that are not shown. From nowhere, forward is
     * the toolbar. Returns false when nothing took the focus or an overlay is open.
     */
    fun cycle(forward: Boolean): Boolean {
        if (covered()) return false
        val order = listOfNotNull(toolbar, panes[activeWindowId], rail)
        val current = when {
            toolbar.hasFocus -> 0
            rail.hasFocus -> order.lastIndex
            panes.values.any { it.hasFocus || it.buttonHasFocus } -> 1
            else -> if (forward) -1 else order.size
        }
        // A click leaves touch mode behind, in which the buttons refuse the focus.
        val modeBefore = inputMode.inputMode
        inputMode.requestInputMode(InputMode.Keyboard)
        for (step in 1..order.size) {
            val target = order[(current + if (forward) step else -step).mod(order.size)]
            if (!target.hasFocus && runCatching { target.requester.requestFocus() }.getOrDefault(false)) return true
        }
        inputMode.requestInputMode(modeBefore)
        return false
    }

    /** The main menu opens: remembers whether its button had the keyboard focus, which the menu is about to take. */
    fun menuOpening() {
        menuButtonOpened = menuButton.hasFocus && inputMode.inputMode == InputMode.Keyboard
    }

    /** The main menu closes: gives the focus back to its button if the keyboard opened it there. */
    fun returnToMenuButton(): Boolean {
        if (!menuButtonOpened) return false
        menuButtonOpened = false
        inputMode.requestInputMode(InputMode.Keyboard)
        return runCatching { menuButton.requester.requestFocus() }.getOrDefault(false)
    }

    companion object {
        /** The reading view on screen, for the shortcut table; null elsewhere and on Android and iOS. */
        var current: ReadingFocusRegions? = null
            internal set
    }
}

/** Null on Android and iOS, and in a toolbar or rail composed on its own. */
internal val LocalReadingFocusRegions = staticCompositionLocalOf<ReadingFocusRegions?> { null }

@Composable
internal fun rememberReadingFocusRegions(): ReadingFocusRegions? {
    if (!platformDesktopScrolling) return null
    val inputMode = LocalInputModeManager.current
    val regions = remember(inputMode) { ReadingFocusRegions(inputMode) }
    DisposableEffect(regions) {
        ReadingFocusRegions.current = regions
        onDispose { if (ReadingFocusRegions.current === regions) ReadingFocusRegions.current = null }
    }
    return regions
}
