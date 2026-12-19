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

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition

/** Read/write access to a window's [WindowPlacement]; `WindowState` in the app, a fake in tests. */
interface WindowPlacementAccess {
    var placement: WindowPlacement
    var position: WindowPosition
    var size: DpSize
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
 * Known limit (Linux, checked with openbox): a window manager that takes the window out of full screen by its own keys
 * is not seen by Compose (its `placement` stays Fullscreen, AWT sends no resize), so the app stays in full screen until
 * the next F11/Esc, which then also restores the bounds.
 *
 * Main thread only.
 */
class DesktopWindowFullScreen(
    private val onLeftByOs: () -> Unit = {},
    /**
     * Runs the floating-bounds restore after the window manager has finished leaving full screen: it moves the window
     * itself at that point, so bounds written at once are overridden (seen with openbox: the window ended at the origin).
     * Immediate by default; the app passes [swingLater].
     */
    private val later: (() -> Unit) -> Unit = { it() },
) {
    private var window: WindowPlacementAccess? = null

    /** The placement to restore on exit; null while not in our full screen. Visible for tests. */
    internal var savedPlacement: WindowPlacement? = null
        private set

    /** A floating-bounds restore that is queued with [later] and has not run yet. */
    private class PendingRestore(val position: WindowPosition, val size: DpSize)

    private var pendingRestore: PendingRestore? = null

    /** Identifies the newest queued restore; an older timer that fires later sees another value and does nothing. */
    private var generation = 0

    private var savedPosition: WindowPosition? = null
    private var savedSize: DpSize? = null

    /** The app wants full screen. */
    private var wanted = false

    /** The window has been seen in [WindowPlacement.Fullscreen] since we asked for it (guards a stale report). */
    private var confirmed = false

    fun attach(window: WindowPlacementAccess) { this.window = window }

    /** The window is gone: forget the full-screen request too, so a new window can be put into full screen. */
    fun detach() {
        window = null
        wanted = false
        confirmed = false
        savedPlacement = null
        savedPosition = null
        savedSize = null
        pendingRestore = null
        generation++
    }

    fun setFullScreen(on: Boolean) {
        val w = window ?: return
        if (on) {
            if (wanted) return
            wanted = true
            confirmed = w.placement == WindowPlacement.Fullscreen
            if (!confirmed) {
                savedPlacement = w.placement
                val pending = pendingRestore
                if (pending != null) {
                    // Entered again before the queued restore ran: the window still has the fullscreen bounds, so keep
                    // the ones saved earlier and drop the queued restore (the next exit queues a new one).
                    savedPosition = pending.position
                    savedSize = pending.size
                    pendingRestore = null
                    generation++
                } else if (w.placement == WindowPlacement.Floating && w.position.isSpecified) {
                    // The window manager reports the fullscreen bounds as the window's own while it is full screen, so the
                    // floating bounds are kept here (a window left at the origin otherwise).
                    savedPosition = w.position
                    savedSize = w.size
                }
                w.placement = WindowPlacement.Fullscreen
            }
        } else {
            if (!wanted) return
            leave(w)
        }
    }

    /** Ends our full screen and puts the window back: placement now, floating bounds once the window manager is done. */
    private fun leave(w: WindowPlacementAccess) {
        wanted = false
        confirmed = false
        val restore = savedPlacement
        val position = savedPosition
        val size = savedSize
        savedPlacement = null
        savedPosition = null
        savedSize = null
        if (w.placement == WindowPlacement.Fullscreen) w.placement = restore ?: WindowPlacement.Floating
        if (restore == WindowPlacement.Floating && position != null && size != null) {
            val mine = ++generation
            pendingRestore = PendingRestore(position, size)
            later {
                // Skipped when full screen was entered again meanwhile (the generation moved on) or the window is gone.
                if (generation == mine && !wanted && window === w) {
                    pendingRestore = null
                    w.size = size
                    w.position = position
                }
            }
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
            savedPosition = null
            savedSize = null
            onLeftByOs()
        }
    }

    companion object {
        /** [later] for the app: a one-shot Swing timer on the AWT thread. */
        fun swingLater(delayMs: Int = 300): (() -> Unit) -> Unit = { action ->
            javax.swing.Timer(delayMs) { action() }.apply { isRepeats = false }.start()
        }
    }
}
