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
package net.bible.sharedcore.search

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Plain view-data for one indexing job row (percent 0..100; indeterminate when 0). */
data class ProgressJob(val id: String, val label: String, val percent: Int, val indeterminate: Boolean)

enum class SearchIndexError {
    FAILED,
    /** The index was built, but the document turned out to have no Strong's numbers to search. */
    NO_STRONGS,
}

/**
 * Framework-free progress-state holder for the search-index screen. The host bridges JSword's
 * JobManager/WorkListener to [setJobs]; the completion/navigation logic stays in the host (JSword +
 * Intent). [onHide] is the "Continue in background" action.
 */
class SearchIndexProgressController(
    private val onHide: () -> Unit,
) {
    private val _jobs = MutableStateFlow<List<ProgressJob>>(emptyList())
    val jobs: StateFlow<List<ProgressJob>> = _jobs.asStateFlow()

    private val _noTasks = MutableStateFlow(false)
    val noTasks: StateFlow<Boolean> = _noTasks.asStateFlow()

    private val _error = MutableStateFlow<SearchIndexError?>(null)
    val error: StateFlow<SearchIndexError?> = _error.asStateFlow()

    fun setJobs(jobs: List<ProgressJob>) {
        _jobs.value = jobs
        // A job hides the no-tasks line immediately, but its absence does NOT reveal the line here:
        // classic parity delays revealing "no tasks running" until [revealNoTasksIfIdle] fires (~4s).
        if (jobs.isNotEmpty()) _noTasks.value = false
    }

    /** Reveal the "no tasks running" line only if still idle (called after the ~4s classic delay). */
    fun revealNoTasksIfIdle() { _noTasks.value = _jobs.value.isEmpty() }

    /**
     * Back to the state a fresh build starts from.
     *
     * The Activity that used to own this controller was created per index build, so nothing had to
     * reset it. The reading-view host owns ONE instance for its whole lifetime, and a failure the
     * user walked away from (instead of dismissing) leaves [error] set — the next index prompt in
     * the same host would then open with the previous build's error dialog over it, and the previous
     * build's job rows still listed. Called from the host's `startSearchIndexing`.
     */
    fun reset() {
        _jobs.value = emptyList()
        _noTasks.value = false
        _error.value = null
    }

    fun showError(error: SearchIndexError = SearchIndexError.FAILED) { _error.value = error }
    fun dismissError() { _error.value = null }

    /**
     * The standalone progress route's dismiss (CR-2): a failed build has nothing left to wait for and
     * nothing to retry from this screen, so acknowledging the error leaves it the way "Continue in
     * background" does. The reading sheet keeps [dismissError], which stays on its error panel.
     */
    fun dismissErrorAndLeave() {
        dismissError()
        onHide()
    }

    fun hide() { onHide() }
}
