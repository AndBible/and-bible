package net.bible.sharedcore.navigation

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.assertNull
import kotlin.test.assertSame
import net.bible.sharedcore.readingplan.ReadingPlanError
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class GridChoosePassageControllerTest {
    private fun ui(s: GridStep) = GridUi(s, "t", 6, false, false, true, emptyList())
    private val opts = GridOptions(showScripture = true, alphabetical = false, ltr = false, groupByCategory = false, longNames = false, showProgress = true)

    private var bookPick: BookPick = BookPick.GoChapter
    private var chapterPick: ChapterPick = ChapterPick.GoVerse
    private var finished: String? = null
    private var persisted: GridOptions? = null
    private val builtSteps = mutableListOf<GridStep>()

    private fun CoroutineScope.make() = GridChoosePassageController(
        scope = this,
        initialOptions = opts,
        buildStep = { s, _ -> builtSteps.add(s); ui(s) },
        onPersistOptions = { persisted = it },
        onPickBook = { bookPick },
        onPickChapter = { chapterPick },
        onPickVerse = { id -> "Gen.1.$id" },
        onFinish = { finished = it },
    )

    @Test fun refreshRebuildsLabelsWithoutChangingDraftBackStackOrPreferences() = runTest {
        var language = "en"
        var selectedBook = 0
        var selectedChapter = 1
        var writes = 0
        var result = ""
        val c = GridChoosePassageController(this, opts,
            { step, _ -> ui(step).copy(title = "$language:$step:$selectedBook:$selectedChapter") },
            { writes++ },
            { selectedBook = it; BookPick.GoChapter },
            { selectedChapter = it; ChapterPick.GoVerse },
            { "$selectedBook.$selectedChapter.$it" }, { result = it })
        language = "fi"
        c.refresh()
        assertEquals("fi:BOOK:0:1", c.ui.value?.title)
        assertEquals(GridStep.BOOK, c.step.value)
        c.pick(43)
        c.pick(3)
        language = "en"
        c.refresh()
        assertEquals("en:VERSE:43:3", c.ui.value?.title)
        assertEquals(GridStep.VERSE, c.step.value)
        assertEquals(opts, c.options.value)
        assertEquals(0, writes)
        assertTrue(c.back())
        assertEquals(GridStep.CHAPTER, c.step.value)
        c.pick(4)
        c.pick(16)
        assertEquals("43.4.16", result)
        assertTrue(c.back())
        assertTrue(c.back())
        assertFalse(c.back())
    }

    @Test fun starts_on_book() = runTest {
        val c = make()
        assertEquals(GridStep.BOOK, c.step.value)
        assertEquals(GridStep.BOOK, c.ui.value?.step)
    }

    @Test fun book_goChapter_then_chapter_goVerse_then_verse_finishes() = runTest {
        val c = make()
        bookPick = BookPick.GoChapter
        c.pick(1)
        assertEquals(GridStep.CHAPTER, c.step.value)
        chapterPick = ChapterPick.GoVerse
        c.pick(3)
        assertEquals(GridStep.VERSE, c.step.value)
        c.pick(5)
        assertEquals("Gen.1.5", finished)
    }

    @Test fun book_finish_short_circuits() = runTest {
        val c = make()
        bookPick = BookPick.Finish("Phlm.1.1")
        c.pick(57)
        assertEquals("Phlm.1.1", finished)
        assertEquals(GridStep.BOOK, c.step.value) // no step change
    }

    @Test fun book_goVerse_skips_chapter() = runTest {
        val c = make()
        bookPick = BookPick.GoVerse
        c.pick(19) // e.g. Obadiah (single chapter) with navigateToVerse
        assertEquals(GridStep.VERSE, c.step.value)
    }

    @Test fun back_pops_stack_and_returns_false_at_root() = runTest {
        val c = make()
        bookPick = BookPick.GoChapter
        c.pick(1)
        assertEquals(GridStep.CHAPTER, c.step.value)
        assertTrue(c.back())
        assertEquals(GridStep.BOOK, c.step.value)
        assertFalse(c.back()) // empty stack at root
    }

    @Test fun toggle_flips_option_persists_and_rebuilds() = runTest {
        val c = make()
        c.toggle(GridOption.LONG_NAMES)
        assertTrue(c.options.value.longNames)
        assertEquals(opts.copy(longNames = true), persisted)
        // rebuilt the current (BOOK) step
        assertEquals(GridStep.BOOK, builtSteps.last())
    }

    @Test fun toggle_full_screen_persists_without_rebuilding() = runTest {
        val c = make()
        runCurrent()
        assertEquals(GridStep.BOOK, c.ui.value?.step)
        val originalUi = c.ui.value!!
        val buildCount = builtSteps.size

        c.toggle(GridOption.FULL_SCREEN)
        runCurrent()
        assertEquals(true, c.options.value.fullScreen)
        assertEquals(true, persisted?.fullScreen)
        assertEquals(buildCount, builtSteps.size)
        assertSame(originalUi, c.ui.value)

        c.toggle(GridOption.FULL_SCREEN)
        runCurrent()
        assertEquals(false, c.options.value.fullScreen)
        assertEquals(false, persisted?.fullScreen)
        assertEquals(buildCount, builtSteps.size)
        assertSame(originalUi, c.ui.value)
    }

    @Test fun toggle_high_contrast_persists_without_rebuilding() = runTest {
        val c = make()
        runCurrent()
        val originalUi = c.ui.value!!
        val buildCount = builtSteps.size
        assertEquals(false, c.options.value.highContrast)
        for (on in listOf(true, false)) {
            c.toggle(GridOption.HIGH_CONTRAST)
            runCurrent()
            assertEquals(on, c.options.value.highContrast)
            assertEquals(opts.copy(highContrast = on), persisted)
            assertEquals(buildCount, builtSteps.size)
            assertSame(originalUi, c.ui.value)
        }
    }

    @Test fun another_option_does_not_choose_a_presentation() = runTest {
        val c = make()
        c.toggle(GridOption.LONG_NAMES)
        assertNull(persisted?.fullScreen)
        // The host showed the full screen by default and the user left it.
        c.chooseFullScreen(false)
        assertEquals(false, persisted?.fullScreen)
        assertEquals(true, persisted?.longNames)
    }

    @Test fun toggle_group_by_category_forces_ltr_and_clears_alphabetical() = runTest {
        val c = make()
        c.toggle(GridOption.ALPHABETICAL)      // set alphabetical
        c.toggle(GridOption.GROUP_BY_CATEGORY) // must clear alphabetical, force ltr
        assertTrue(c.options.value.groupByCategory)
        assertTrue(c.options.value.ltr)
        assertFalse(c.options.value.alphabetical)
    }

    private fun CoroutineScope.withSource(source: suspend (GridStep, GridOptions) -> GridUi) =
        GridChoosePassageController(this, opts, source, {}, { BookPick.GoChapter },
            { ChapterPick.GoVerse }, { "Gen.1.$it" }, {})

    @Test fun suspended_initial_build_has_no_ui_until_completed() = runTest {
        val gate = CompletableDeferred<GridUi>()
        val c = withSource { _, _ -> gate.await() }
        assertNull(c.ui.value)
        gate.complete(ui(GridStep.BOOK))
        runCurrent()
        assertEquals(GridStep.BOOK, c.ui.value?.step)
    }

    @Test fun throwing_source_sets_failed() = runTest {
        val c = withSource { _, _ -> error("boom") }
        assertEquals(ReadingPlanError.FAILED, c.error.value)
    }

    @Test fun cancelled_source_is_not_failed() = runTest {
        val c = withSource { _, _ -> throw CancellationException("screen closed") }
        assertNull(c.error.value)
    }

    @Test fun newer_toggle_wins_even_when_older_build_ignores_cancellation() = runTest {
        val old = CompletableDeferred<Unit>()
        val c = withSource { step, options ->
            if (options.longNames) withContext(NonCancellable) { old.await() }
            ui(step).copy(title = if (options.longNames) "old" else "new")
        }
        c.toggle(GridOption.LONG_NAMES)
        c.toggle(GridOption.LONG_NAMES)
        assertEquals("new", c.ui.value?.title)
        old.complete(Unit)
        runCurrent()
        assertEquals("new", c.ui.value?.title)
        assertNull(c.error.value)
    }

    @Test fun old_step_buttons_are_hidden_until_new_step_finishes() = runTest {
        val gate = CompletableDeferred<Unit>()
        val c = withSource { step, _ ->
            if (step == GridStep.CHAPTER) gate.await()
            ui(step)
        }
        c.pick(1)
        assertEquals(GridStep.CHAPTER, c.step.value)
        assertNull(c.ui.value)
        gate.complete(Unit)
        runCurrent()
        assertEquals(GridStep.CHAPTER, c.ui.value?.step)
    }

    @Test fun stale_failure_cannot_replace_newer_success() = runTest {
        val old = CompletableDeferred<Unit>()
        val c = withSource { step, options ->
            if (options.longNames) {
                withContext(NonCancellable) { old.await() }
                error("obsolete failure")
            }
            ui(step)
        }
        c.toggle(GridOption.LONG_NAMES)
        c.toggle(GridOption.LONG_NAMES)
        old.complete(Unit)
        runCurrent()
        assertNull(c.error.value)
        assertEquals(GridStep.BOOK, c.ui.value?.step)
    }

    @Test fun stale_book_callback_cannot_pick_a_chapter_while_build_is_held() = runTest {
        val held = CompletableDeferred<Unit>()
        var chapterPicks = 0
        val c = GridChoosePassageController(this, opts, { step, _ ->
            if (step == GridStep.CHAPTER) held.await()
            ui(step)
        }, {}, { BookPick.GoChapter }, { chapterPicks++; ChapterPick.GoVerse }, { "Gen.1.$it" }, {})
        val rendered = c.ui.value!!
        c.pick(1, rendered)
        c.pick(2, rendered)
        assertEquals(0, chapterPicks)
        assertEquals(GridStep.CHAPTER, c.step.value)
        held.complete(Unit)
        runCurrent()
        c.pick(2, rendered)
        assertEquals(0, chapterPicks)
    }

    // ---- the step is shown before its progress bars are loaded (#4411) ----

    private fun layout(s: GridStep, vararg ids: Int) =
        GridUi(s, "$s", 6, false, true, true, ids.map { GridButton(it, "$it") })

    private fun GridUi.withBars(value: Float) = copy(buttons = buttons.map { it?.copy(readProgress = value) })

    private fun CoroutineScope.withLayout(bars: suspend (GridStep) -> Float, onChapter: (Int) -> Unit = {}) =
        GridChoosePassageController(this, opts, { step, _ -> layout(step, 1, 2).withBars(bars(step)) }, {},
            { BookPick.GoChapter }, { onChapter(it); ChapterPick.GoVerse }, { "Gen.1.$it" }, {},
            stepLayout = { step, _ -> layout(step, 1, 2) })

    private fun GridChoosePassageController.bars() = ui.value?.buttons?.map { it?.readProgress }

    @Test fun every_step_is_shown_without_bars_until_they_are_loaded() = runTest {
        var gate = CompletableDeferred<Unit>()
        val c = withLayout({ gate.await(); 0.5f })
        for (step in GridStep.entries) {
            assertEquals(step, c.ui.value?.step)
            assertEquals(listOf<Float?>(0f, 0f), c.bars())
            gate.complete(Unit)
            runCurrent()
            assertEquals(listOf<Float?>(0.5f, 0.5f), c.bars())
            gate = CompletableDeferred()
            if (step != GridStep.VERSE) c.pick(1)
        }
    }

    @Test fun a_tap_before_the_bars_works_and_the_late_bars_do_not_undo_it() = runTest {
        val gate = CompletableDeferred<Unit>()
        val c = withLayout({ if (it == GridStep.BOOK) withContext(NonCancellable) { gate.await() }; 0.5f })
        // Released on a failure too: runTest cannot cancel this build.
        try { c.pick(1, checkNotNull(c.ui.value)) } finally { gate.complete(Unit) }
        assertEquals(GridStep.CHAPTER, c.step.value)
        runCurrent()
        assertEquals(GridStep.CHAPTER, c.ui.value?.step)
    }

    /** The bars can replace the buttons between the frame the user sees and the tap. */
    @Test fun a_tap_on_the_buttons_without_bars_works_just_after_the_bars_arrive() = runTest {
        val gate = CompletableDeferred<Unit>()
        val picked = mutableListOf<Int>()
        val c = withLayout({ gate.await(); 0.5f }, onChapter = { picked += it })
        val books = c.ui.value!!
        gate.complete(Unit)
        runCurrent()
        c.pick(1, books)
        assertEquals(GridStep.CHAPTER, c.step.value)
        c.pick(2, books)
        assertEquals(emptyList<Int>(), picked, "the book buttons must not pick a chapter")
    }

    @Test fun failed_bars_leave_the_buttons_usable() = runTest {
        val c = withLayout({ error("progress database") })
        assertEquals(listOf<Float?>(0f, 0f), c.bars())
        c.pick(1, c.ui.value!!)
        assertEquals(GridStep.CHAPTER, c.ui.value?.step)
    }

    @Test fun a_refresh_keeps_the_bars_until_the_new_ones_are_loaded() = runTest {
        var gate = CompletableDeferred(Unit)
        var value = 0.5f
        val c = withLayout({ gate.await(); value })
        gate = CompletableDeferred()
        value = 0.7f
        c.refresh()
        assertEquals(listOf<Float?>(0.5f, 0.5f), c.bars())
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf<Float?>(0.7f, 0.7f), c.bars())
    }
}
