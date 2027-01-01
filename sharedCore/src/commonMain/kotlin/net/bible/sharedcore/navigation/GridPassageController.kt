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
package net.bible.sharedcore.navigation

import kotlinx.coroutines.*
import net.bible.sharedcore.readingplan.ReadingPlanError
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class GridStep { BOOK, CHAPTER, VERSE }

/** One grid cell. [colorGroup] 0..9 = OT/NT category (see the screen palette), -1 = neutral. */
data class GridButton(
    val id: Int,
    val label: String,
    val longLabel: String? = null,
    val colorGroup: Int = -1,
    val isCurrent: Boolean = false,
    val readProgress: Float = 0f,
    val memProgress: Float = 0f,
)

/** A whole grid step's view-data (host-built). [sections] non-null = grouped Book view. */
data class GridUi(
    val step: GridStep,
    val title: String,
    val columns: Int,
    val showLongNames: Boolean,
    val showProgress: Boolean,
    val showDeutToggle: Boolean,
    /** Row-major cells; null reserves an empty slot in a column-ordered grid. */
    val buttons: List<GridButton?>,
    val sections: List<List<GridButton>>? = null,
    /**
     * Floor for the row count the screen sizes its cells against — classic's fixed `LayoutDesigner`
     * row count. Without it a short list (Jude: one chapter) computes one row and inflates its one
     * button to the full viewport height.
     */
    val minRows: Int = 1,
)

/**
 * Rows to divide the viewport height by when sizing one grid cell: the content's own row count, but
 * never fewer than the layout designer's [minRows]. See `GridUi.minRows`.
 */
fun gridCellRows(buttonCount: Int, columns: Int, minRows: Int): Int {
    val cols = columns.coerceAtLeast(1)
    val contentRows = ((buttonCount + cols - 1) / cols).coerceAtLeast(1)
    return maxOf(contentRows, minRows)
}

/**
 * Rows to divide the viewport height by when sizing a SECTIONED grid's cells (the grouped-by-
 * category Book view): each section starts its own row — a full-span spacer forces the break, so
 * rows are summed per section rather than across the whole button count — then floored at
 * [minRows], same as [gridCellRows]. See `GridUi.minRows`.
 */
fun gridCellRowsForSections(sectionSizes: List<Int>, columns: Int, minRows: Int): Int {
    val cols = columns.coerceAtLeast(1)
    val contentRows = sectionSizes.sumOf { (it + cols - 1) / cols }.coerceAtLeast(1)
    return maxOf(contentRows, minRows)
}

/** Persisted grid preferences (host maps these to the divergent classic stores). */
data class GridOptions(
    val showScripture: Boolean,
    val alphabetical: Boolean,
    val ltr: Boolean,
    val groupByCategory: Boolean,
    val longNames: Boolean,
    val showProgress: Boolean,
    /** The user's own choice between the full screen and the sheet; null = not chosen, the host picks. */
    val fullScreen: Boolean? = null,
    /** Strong fixed category colours instead of the soft tints of the theme (#4470). */
    val highContrast: Boolean = false,
)

enum class GridOption { DEUTEROCANONICAL, ALPHABETICAL, LTR, GROUP_BY_CATEGORY, LONG_NAMES, SHOW_PROGRESS, HIGH_CONTRAST, FULL_SCREEN }

sealed class BookPick {
    data class Finish(val osisId: String) : BookPick()
    data object GoChapter : BookPick()
    data object GoVerse : BookPick()
}

sealed class ChapterPick {
    data class Finish(val osisId: String) : ChapterPick()
    data object GoVerse : ChapterPick()
}

/**
 * Framework-free controller driving the Book→Chapter→Verse grid flow inside a single host.
 * A hand-rolled step back-stack replaces the classic three-Activity chain (no nav library —
 * Batch Z). [buildStep] produces the whole [GridUi] for a step under the current options (all
 * JSword/versification/progress/color/column logic is host-side). The pick seams reproduce the
 * classic branch logic; [onFinish] sets the result + finishes.
 */
class GridChoosePassageController(
    private val scope: CoroutineScope,
    initialOptions: GridOptions,
    private val buildStep: suspend (GridStep, GridOptions) -> GridUi,
    private val onPersistOptions: (GridOptions) -> Unit,
    private val onPickBook: (Int) -> BookPick,
    private val onPickChapter: (Int) -> ChapterPick,
    private val onPickVerse: (Int) -> String,
    private val onFinish: (String) -> Unit,
    /**
     * The step as far as it is known without waiting: everything but the data that takes time to load. It is shown, and
     * can be picked from, until [buildStep] is ready, so both must give the same cells in the same places. Null when
     * the host has nothing to show in advance.
     */
    private val stepLayout: (GridStep, GridOptions) -> GridUi? = { _, _ -> null },
) {
    private val backStack = ArrayDeque<GridStep>()

    private val _step = MutableStateFlow(GridStep.BOOK)
    val step: StateFlow<GridStep> = _step.asStateFlow()

    private val _options = MutableStateFlow(initialOptions)
    val options: StateFlow<GridOptions> = _options.asStateFlow()

    private val _ui = MutableStateFlow<GridUi?>(null)
    val ui: StateFlow<GridUi?> = _ui.asStateFlow()
    private val _error = MutableStateFlow<ReadingPlanError?>(null)
    val error: StateFlow<ReadingPlanError?> = _error.asStateFlow()
    private var buildJob: Job? = null
    private var buildGeneration = 0L

    /** What this build showed before its result: the user may still be looking at it when they tap. */
    private var shownInAdvance: GridUi? = null

    init { rebuild() }

    private fun rebuild() {
        val generation = ++buildGeneration
        buildJob?.cancel()
        val step = _step.value
        val options = _options.value
        // Never keep a different step's buttons while its replacement is loading.
        val previous = _ui.value?.takeIf { it.step == step }
        val layout = stepLayout(step, options)
        _ui.value = layout?.withProgressOf(previous) ?: previous
        shownInAdvance = if (layout != null) _ui.value else null
        _error.value = null
        buildJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val result = buildStep(step, options)
                if (generation == buildGeneration && isActive) _ui.value = result.copy()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == buildGeneration && isActive) _error.value = ReadingPlanError.FAILED
            }
        }
    }

    /** Keeps the progress already on screen until the new one is loaded, so that a refresh does not blink. */
    private fun GridUi.withProgressOf(previous: GridUi?): GridUi {
        if (previous == null || !showProgress) return this
        val known = previous.buttons.filterNotNull().associateBy { it.id }
        fun GridButton.kept() = known[id]?.let { copy(readProgress = it.readProgress, memProgress = it.memProgress) } ?: this
        return copy(buttons = buttons.map { it?.kept() }, sections = sections?.map { section -> section.map { it.kept() } })
    }

    /** Rebuilds localized/current metadata without resetting the phase, draft or persisted options. */
    fun refresh() = rebuild()

    /** A retained UI callback may belong to a replaced step or build. */
    fun pick(id: Int, rendered: GridUi) {
        if (rendered !== _ui.value && rendered !== shownInAdvance || rendered.step != _step.value) return
        pick(id)
    }

    fun pick(id: Int) {
        when (_step.value) {
            GridStep.BOOK -> when (val p = onPickBook(id)) {
                is BookPick.Finish -> onFinish(p.osisId)
                BookPick.GoChapter -> goTo(GridStep.CHAPTER)
                BookPick.GoVerse -> goTo(GridStep.VERSE)
            }
            GridStep.CHAPTER -> when (val p = onPickChapter(id)) {
                is ChapterPick.Finish -> onFinish(p.osisId)
                ChapterPick.GoVerse -> goTo(GridStep.VERSE)
            }
            GridStep.VERSE -> onFinish(onPickVerse(id))
        }
    }

    private fun goTo(next: GridStep) {
        backStack.addLast(_step.value)
        _step.value = next
        rebuild()
    }

    /** Pops one step. Returns false when already at the root (host then finishes). */
    fun back(): Boolean {
        val prev = backStack.removeLastOrNull() ?: return false
        _step.value = prev
        rebuild()
        return true
    }

    fun toggle(option: GridOption) {
        val o = _options.value
        val n = when (option) {
            GridOption.DEUTEROCANONICAL -> o.copy(showScripture = !o.showScripture)
            GridOption.ALPHABETICAL -> o.copy(alphabetical = !o.alphabetical, groupByCategory = false)
            GridOption.LTR -> o.copy(ltr = !o.ltr, groupByCategory = false)
            GridOption.GROUP_BY_CATEGORY -> o.copy(groupByCategory = !o.groupByCategory, alphabetical = false, ltr = true)
            GridOption.LONG_NAMES -> o.copy(longNames = !o.longNames)
            GridOption.SHOW_PROGRESS -> o.copy(showProgress = !o.showProgress)
            GridOption.HIGH_CONTRAST -> return choosePresentation(o.copy(highContrast = !o.highContrast))
            GridOption.FULL_SCREEN -> return chooseFullScreen(o.fullScreen != true)
        }
        _options.value = n
        onPersistOptions(n)
        rebuild()
    }

    /**
     * Records the user's own choice of presentation. A host that shows a default of its own passes the opposite of
     * what is on screen.
     */
    fun chooseFullScreen(on: Boolean) = choosePresentation(_options.value.copy(fullScreen = on))

    /** An option that changes only how the cells look: stored and shown at once, without rebuilding the step. */
    private fun choosePresentation(n: GridOptions) {
        _options.value = n
        onPersistOptions(n)
    }
}
