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
package net.bible.sharedui.desktop.assembly

import androidx.compose.ui.window.WindowPlacement

/** Read/write access to a window's [WindowPlacement]; `WindowState` in the app, a fake in tests. */
interface WindowPlacementAccess {
    var placement: WindowPlacement
}

/**
 * Keeps the reading full screen and the OS window's real full screen together (#4287).
 *
 * [setFullScreen] is the app → window direction: entering remembers the current placement (Floating or Maximized) and
 * asks for [WindowPlacement.Fullscreen]; leaving restores it. [onPlacementChanged] is the window → app direction: when the
 * OS leaves full screen by itself (macOS Ctrl+Cmd+F, the window manager) [onLeftByOs] is called once so the app leaves
 * full screen too. Loops are impossible: the app's own exit clears [wanted] before it touches the window, and the OS
 * leaving clears it before calling back.
 *
 * Main thread only.
 */
class DesktopWindowFullScreen(private val onLeftByOs: () -> Unit = {}) {
    private var window: WindowPlacementAccess? = null

    /** The placement to restore on exit; null while not in our full screen. */
    var savedPlacement: WindowPlacement? = null
        private set

    /** The app wants full screen. */
    private var wanted = false

    /** The window has been seen in [WindowPlacement.Fullscreen] since we asked for it (guards a stale report). */
    private var confirmed = false

    fun attach(window: WindowPlacementAccess) { this.window = window }

    fun detach() { window = null }

    fun setFullScreen(on: Boolean) {
        val w = window ?: return
        if (on) {
            if (wanted) return
            wanted = true
            confirmed = w.placement == WindowPlacement.Fullscreen
            if (!confirmed) {
                savedPlacement = w.placement
                w.placement = WindowPlacement.Fullscreen
            }
        } else {
            if (!wanted) return
            wanted = false
            confirmed = false
            val restore = savedPlacement
            savedPlacement = null
            if (w.placement == WindowPlacement.Fullscreen) w.placement = restore ?: WindowPlacement.Floating
        }
    }

    /** Call with every new `placement` of the window. */
    fun onPlacementChanged(placement: WindowPlacement) {
        if (!wanted) return
        if (placement == WindowPlacement.Fullscreen) {
            confirmed = true
        } else if (confirmed) {
            wanted = false
            confirmed = false
            savedPlacement = null
            onLeftByOs()
        }
    }
}
