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

import androidx.compose.ui.focus.FocusRequester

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

    fun onFocusChanged(focused: Boolean) {
        if (focused == isFocused) return
        isFocused = focused
        if (focused) DesktopWebPaneKeys.focusGained(this) else DesktopWebPaneKeys.focusLost(this)
        setPageFocus(focused)
        onFocusChange(focused)
    }

    /** Moves Compose focus into the pane (on the EDT); a pane that has no focus target in the composition yet ignores it. */
    override fun requestFocus() {
        if (isFocused) setPageFocus(true) else runCatching { requester.requestFocus() }
    }

    /** Drops Compose focus from the pane; set by the pane's composition (`LocalFocusManager.clearFocus(force = true)`). */
    @Volatile
    var clearFocus: () -> Unit = {}

    /** Moves Compose focus on from the pane, forward or back; set by the pane's composition. */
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
