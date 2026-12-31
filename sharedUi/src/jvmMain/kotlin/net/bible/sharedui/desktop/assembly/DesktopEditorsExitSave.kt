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

import net.bible.sharedcore.log.Log
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.swing.SwingUtilities
import javax.swing.Timer

/**
 * Saves the open note editors once before the app exits (#4401): they save by themselves only after a pause in the
 * typing. [save] asks the pages and calls back when they have answered
 * ([net.bible.sharedui.desktop.webview.DesktopReadingPaneEngine.saveOpenEditors]); a page that hangs holds the exit up
 * for [timeoutMs] at most.
 */
class DesktopEditorsExitSave(private val timeoutMs: Int = 2_000, private val save: (onDone: () -> Unit) -> Unit) {
    private val finished = CompletableFuture<Unit>()
    private var started = false

    /** Starts the save, unless it was started before, and calls [onDone] when it has ended. Swing thread, [onDone] too. */
    fun start(onDone: () -> Unit) {
        finished.thenRun(onDone)
        if (started) return
        started = true
        val timer = Timer(timeoutMs) {
            if (finished.complete(Unit)) Log.w(TAG, "The open notes were not saved within $timeoutMs ms before exit")
        }.apply { isRepeats = false; start() }
        try {
            save { timer.stop(); finished.complete(Unit) }
        } catch (e: Throwable) {
            Log.e(TAG, "Saving the open notes before exit failed", e)
            timer.stop()
            finished.complete(Unit)
        }
    }

    /** The same for an exit that no window close came before (SIGTERM, the end of the session). Not on the Swing thread. */
    fun await() {
        if (finished.isDone) return
        SwingUtilities.invokeLater { start {} }
        try {
            // The Swing thread itself can be blocked, and with it the timer.
            finished.get(timeoutMs + 500L, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            Log.w(TAG, "The open notes were not saved before exit: the Swing thread is busy")
        }
    }

    private companion object { const val TAG = "DesktopEditorsExitSave" }
}
