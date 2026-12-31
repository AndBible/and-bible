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

package net.bible.sharedui.reading.session

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The pages that are off the screen for good and still save the note editors open in them (#4423): an editor saves by
 * itself only after a pause in the typing, so a page dropped before that lost the last text. Each page lives on until
 * it has answered, for [timeoutMs] at most (a hung page never answers). A save names its note, not the window, so it
 * needs neither the window nor its workspace; the caller disposes the page's session first, so nothing else the page
 * sends has an effect.
 *
 * Main thread only; [mainScope] runs on it. The desktop has its own (`DesktopReadingPaneEngine.release`), tied to the
 * saves that the app's exit waits for.
 */
@OptIn(kotlin.experimental.ExperimentalObjCRefinement::class)
@kotlin.native.HiddenFromObjC
class LeavingPages<P : Any>(
    private val mainScope: CoroutineScope,
    private val timeoutMs: Long = TIMEOUT_MS,
    private val log: (String) -> Unit,
) {
    private class Leaving(val timeout: Job, val dispose: () -> Unit)

    private val pages = mutableMapOf<P, Leaving>()

    /** [ask] makes the page save and calls `answered` when it has, or when the page is gone; [dispose] runs once then. */
    fun leave(page: P, ask: (answered: () -> Unit) -> Unit, dispose: () -> Unit) {
        val timeout = mainScope.launch {
            delay(timeoutMs)
            log("a page was dropped without an answer to the save of its open notes")
            finish(page)
        }
        pages[page] = Leaving(timeout, dispose)
        try {
            // Not inside the web engine's callback: a web view must not be destroyed there.
            ask { mainScope.launch { finish(page) } }
        } catch (e: Exception) {
            log("asking a page to save its open notes failed: $e")
            finish(page)
        }
    }

    /** Disposes every page now, without waiting for its save. */
    fun disposeAll() = pages.keys.toList().forEach(::finish)

    private fun finish(page: P) {
        val leaving = pages.remove(page) ?: return
        leaving.dispose()
        leaving.timeout.cancel()
    }

    companion object {
        const val TIMEOUT_MS = 2_000L

        /** Makes a page save its open editors: they save on `pagehide` (`note-save.ts`, `OsisDocument.vue`). */
        const val SAVE_JS = "window.dispatchEvent(new Event('pagehide'));"
    }
}
