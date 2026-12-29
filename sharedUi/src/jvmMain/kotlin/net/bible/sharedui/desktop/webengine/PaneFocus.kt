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

package net.bible.sharedui.desktop.webengine

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager

/**
 * Compose focus of one web pane, whatever engine draws it, and the page focus that follows it. Gaining focus claims the
 * pane in [DesktopWebPaneKeys] and calls [setPageFocus] with true; losing it (or [release]) undoes both. Event thread only.
 *
 * @param forwardsKeys see [FocusRestorable.forwardsKeys]
 */
open class PaneFocus(
    override val forwardsKeys: Boolean = true,
    private val setPageFocus: (Boolean) -> Unit,
    private val onFocusChange: (Boolean) -> Unit = {},
) : FocusRestorable {
    val requester = FocusRequester()

    @Volatile
    var isFocused = false
        private set

    /** True while an open overlay has the keys although the pane is still [isFocused]; see [lendKeys]. */
    @Volatile
    var keysLent = false
        private set

    fun onFocusChanged(focused: Boolean) {
        if (focused == isFocused) return
        keysLent = false
        isFocused = focused
        if (focused) DesktopWebPaneKeys.focusGained(this) else DesktopWebPaneKeys.focusLost(this)
        setPageFocus(focused)
        onFocusChange(focused)
    }

    /** Moves Compose focus into the pane (on the EDT); a pane that has no focus target in the composition yet ignores it. */
    override fun requestFocus() {
        keysLent = false
        DesktopWebPaneKeys.lentKeysTaken(this)
        if (isFocused) setPageFocus(true) else runCatching { requester.requestFocus() }
    }

    override fun lendKeys() {
        if (!isFocused || keysLent) return
        keysLent = true
        setPageFocus(false)
    }

    /** The window got the keyboard back, from another application say: on to the page, if the pane is what has the focus. */
    fun onWindowFocused() {
        if (isFocused && !keysLent) setPageFocus(true)
    }

    /** Connects the pane to the focus of the composition it is in. */
    @Composable
    fun BindToComposition() {
        val focusManager = LocalFocusManager.current
        val inputMode = LocalInputModeManager.current
        SideEffect {
            clearFocus = { focusManager.clearFocus(force = true) }
            moveFocus = { forward ->
                // The page got the Tab key, so Compose may still be in the touch mode of the last click, in which buttons
                // refuse the focus and show no mark.
                inputMode.requestInputMode(InputMode.Keyboard)
                focusManager.moveFocus(if (forward) FocusDirection.Next else FocusDirection.Previous)
            }
        }
    }

    /** Drops Compose focus from the pane; set by [BindToComposition]. */
    @Volatile
    var clearFocus: () -> Unit = {}

    /** Moves Compose focus on from the pane, forward or back; set by [BindToComposition]. */
    @Volatile
    var moveFocus: (forward: Boolean) -> Unit = {}

    /** Tab went past the page's last link, or Shift+Tab past its first (on the EDT). */
    fun onPageTabbedOut(forward: Boolean) {
        if (isFocused) moveFocus(forward)
    }

    /**
     * A primary press somewhere in the pane's window ([inside] the pane or not). A press outside while the pane has focus
     * takes the focus away, as the windowed pane lost X focus to such a click: otherwise a drawer or toolbar opened over the
     * pane would leave the keys going to the page behind it.
     */
    fun onWindowPress(inside: Boolean) {
        if (inside) return
        if (isFocused) {
            DesktopWebPaneKeys.pressTookFocus(this)
            clearFocus()
        } else {
            DesktopWebPaneKeys.pressElsewhere()
        }
    }

    /** The pane leaves the composition or is disposed: give the keys back. */
    fun release() {
        onFocusChanged(false)
        DesktopWebPaneKeys.forget(this)
    }
}
