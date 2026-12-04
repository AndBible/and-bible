package net.bible.android.view.activity.navigation

import kotlinx.coroutines.runBlocking
import net.bible.android.TEST_SDK
import net.bible.android.control.navigation.NavigationControl
import net.bible.android.control.page.window.WindowControl
import net.bible.sharedcore.navigation.GridOptions
import net.bible.sharedcore.navigation.GridStep
import net.bible.sharedcore.navigation.GridUi
import kotlinx.coroutines.Job
import net.bible.test.testWindowRepository
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.basic.AbstractPassageBook
import org.crosswire.jsword.passage.Verse
import org.junit.After
import org.junit.Before
import org.koin.core.context.GlobalContext
import org.crosswire.jsword.versification.BibleBook
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Call-site test for "Order books horizontally" (#4263): [buildGridStep] must honour `ltr` in every
 * orientation. helper-only tests (`GridColumnOrderTest`) cannot catch a call site that still gates
 * the option on `isPortrait`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [TEST_SDK], application = net.bible.android.TestBibleApplication::class)
class GridPassageHostSupportOrderTest {
    private val koin = GlobalContext.get()
    private val windowControl = koin.get<WindowControl>()
    private val navigationControl = koin.get<NavigationControl>()
    private val originalRepository = windowControl.windowRepository
    private val repository = testWindowRepository()

    @Before fun setUp() {
        windowControl.windowRepository = repository
        val bible = Books.installed().getBook("FinRK") as AbstractPassageBook
        repository.activeWindow.pageManager.currentBible.setCurrentDocumentAndKey(
            bible, Verse(bible.versification, BibleBook.GEN, 1, 1))
    }

    @After fun tearDown() {
        repository.scope.coroutineContext[Job]?.cancel()
        windowControl.windowRepository = originalRepository
    }

    private fun opts(ltr: Boolean) = GridOptions(
        showScripture = true, alphabetical = false, ltr = ltr, groupByCategory = false,
        longNames = false, showProgress = false,
    )

    private fun step(step: GridStep, ltr: Boolean, isPortrait: Boolean): GridUi = runBlocking {
        buildGridStep(step, opts(ltr), "Books", "ws", selectedBookNo = BibleBook.GEN.ordinal, selectedChapter = 1,
            navigationControl = navigationControl, windowControl = windowControl, isPortrait = isPortrait)
    }

    /** Ids in cell order; the cell grid is padded to full rows when column-major. */
    private fun ids(ui: GridUi) = ui.buttons.map { it?.id }

    private fun assertOrderFollowsLtr(gridStep: GridStep, isPortrait: Boolean) {
        val horizontal = step(gridStep, ltr = true, isPortrait = isPortrait)
        val vertical = step(gridStep, ltr = false, isPortrait = isPortrait)
        val rowMajor = horizontal.buttons.map { it!!.id }
        assertEquals("ltr on keeps row-major order", rowMajor.sorted(), rowMajor)
        val columns = vertical.columns
        val sortedIds = rowMajor.sorted()
        // column-major: the second cell of the first row is the first id of the second column, not id 2
        assertEquals("ltr off fills columns top to bottom ($gridStep, portrait=$isPortrait)",
            sortedIds.size.let { n ->
                val rows = (n + columns - 1) / columns
                List(rows * columns) { i -> sortedIds.getOrNull((i % columns) * rows + i / columns) }
            },
            ids(vertical))
    }

    @Test fun bookStepHonoursLtrInLandscape() = assertOrderFollowsLtr(GridStep.BOOK, isPortrait = false)
    @Test fun chapterStepHonoursLtrInLandscape() = assertOrderFollowsLtr(GridStep.CHAPTER, isPortrait = false)
    @Test fun verseStepHonoursLtrInLandscape() = assertOrderFollowsLtr(GridStep.VERSE, isPortrait = false)
    @Test fun bookStepHonoursLtrInPortrait() = assertOrderFollowsLtr(GridStep.BOOK, isPortrait = true)
}
