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
package net.bible.sharedui.desktop.webengine.kcef

import androidx.compose.foundation.focusable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import net.bible.sharedui.desktop.webengine.PaneFocus

/**
 * [PaneFocus] of an off-screen pane, with the keys that follow it: gaining focus gives CEF its keyboard focus. Keys reach
 * [onKey] only through the focus chain, so none arrive while something else (the drawer, a dialog) has focus.
 */
internal class OsrFocus(private val sink: OsrKeyboardSink, onFocusChange: (Boolean) -> Unit = {}) :
    PaneFocus(setPageFocus = { sink.setFocus(it) }, onFocusChange = onFocusChange) {
    /** Forwards a key to the page and consumes it, Tab included: the page steps through its links, and [onPageTabbedOut] leaves it. */
    fun onKey(e: KeyEvent): Boolean = isFocused && OsrKeys.forward(e, sink)
}

/**
 * Makes a node the off-screen pane's keyboard target: focusable, reporting focus changes to [focus], forwarding every key
 * in the preview pass (before ancestors' bubbling handlers and Compose's own Tab traversal) and feeding the IME bridge.
 */
internal fun Modifier.osrKeyboard(focus: OsrFocus, ime: OsrIme? = null): Modifier =
    focusRequester(focus.requester)
        .onFocusChanged { focus.onFocusChanged(it.isFocused) }
        .onPreviewKeyEvent { focus.onKey(it) }
        .let { if (ime != null) it.then(OsrImeElement(ime)) else it }
        .focusable()
