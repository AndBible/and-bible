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
package net.bible.sharedui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect

/**
 * Counts the Compose overlays (modal sheets, dialogs, the navigation drawer) that are in the composition, so a platform
 * can react when the last one is gone. Desktop uses it to give the keyboard back to the web pane that had it
 * (`DesktopWebPaneKeys.restoreAfterOverlay`): an overlay takes Compose focus away, and nothing hands it back.
 *
 * Main (composition) thread only; the counter is not synchronized.
 */
object OverlayPresence {
    /** Called when the count rises from zero to one (the first overlay opens). */
    var onFirstOpened: (() -> Unit)? = null

    /** Called when the count drops to zero; the platform's restore consults [restoreAllowed] itself. */
    var onAllClosed: (() -> Unit)? = null

    /** Asked by the platform's restore after [onAllClosed]; false vetoes the platform's focus restore (e.g. while the search field keeps the focus). */
    var restoreAllowed: () -> Boolean = { true }

    /** Called when a control outside the web panes takes the keyboard focus: closing an overlay must not give it to a pane. */
    internal var onControlFocused: (() -> Unit)? = null

    /** Called after every open and close with the new [count], after the other listeners. */
    internal var onCountChanged: ((Int) -> Unit)? = null

    /** Called after every close with the new [count]. */
    internal var onCountDropped: ((Int) -> Unit)? = null

    var count: Int = 0
        private set

    fun opened() {
        if (count == 0) onFirstOpened?.invoke()
        count++
        onCountChanged?.invoke(count)
    }

    /** Test hook: back to the initial state (no overlays, no listener). */
    fun resetForTests() {
        count = 0
        onAllClosed = null
        onFirstOpened = null
        onControlFocused = null
        onCountChanged = null
        restoreAllowed = { true }
    }

    fun closed() {
        if (count == 0) return
        count--
        onCountDropped?.invoke(count)
        if (count == 0) onAllClosed?.invoke()
        onCountChanged?.invoke(count)
    }
}

/** Registers an overlay with [OverlayPresence] while this call is in the composition (and [active]). */
@Composable
fun TrackOverlay(active: Boolean = true) {
    DisposableEffect(active) {
        if (active) OverlayPresence.opened()
        onDispose { if (active) OverlayPresence.closed() }
    }
}
