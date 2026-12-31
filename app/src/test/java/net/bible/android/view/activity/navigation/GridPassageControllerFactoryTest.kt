package net.bible.android.view.activity.navigation

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import net.bible.android.TEST_SDK
import net.bible.android.control.navigation.NavigationControl
import net.bible.android.control.page.window.WindowControl
import net.bible.android.database.progress.ChapterReadHistory
import net.bible.service.db.DatabaseContainer
import net.bible.sharedcore.navigation.GridChoosePassageController
import net.bible.sharedcore.navigation.GridStep
import net.bible.sharedcore.navigation.GridUi
import net.bible.sharedcore.platform.AppSettings
import net.bible.test.DatabaseResetter
import net.bible.test.testWindowRepository
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.basic.AbstractPassageBook
import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.versification.BibleBook
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #4411: the chooser that the app really builds shows its buttons before the progress bars are loaded. The queries
 * resume on a dispatcher that runs only when the test says so, so until [loadProgress] they are held at the first one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [TEST_SDK], application = net.bible.android.TestBibleApplication::class)
class GridPassageControllerFactoryTest {
    private val koin = GlobalContext.get()
    private val windowControl = koin.get<WindowControl>()
    private val settings = koin.get<AppSettings>()
    private val originalRepository = windowControl.windowRepository
    private val repository = testWindowRepository()
    private val scope = TestScope(StandardTestDispatcher())
    private var portrait = true

    @Before fun setUp() {
        windowControl.windowRepository = repository
        val bible = Books.installed().getBook("FinRK") as AbstractPassageBook
        repository.activeWindow.pageManager.currentBible.setCurrentDocumentAndKey(
            bible, Verse(bible.versification, BibleBook.GEN, 1, 1))
        runBlocking {
            DatabaseContainer.instance.progressDb.progressDao()
                .insertChapterReadHistory(ChapterReadHistory(kjvBookOrdinal = BibleBook.GEN.ordinal, chapter = 1))
        }
    }

    @After fun tearDown() {
        scope.cancel()
        try {
            DatabaseResetter.resetDatabase(repository.scope)
        } finally {
            windowControl.windowRepository = originalRepository
        }
    }

    private fun create(): GridChoosePassageController =
        GridPassageControllerFactory(koin.get<NavigationControl>(), windowControl, settings, { "ws" }, { portrait })
            .create(scope, "Books", isScripture = true, navigateToVerse = true, onFinish = {})

    private fun GridUi.hasBars() = buttons.any { (it?.readProgress ?: 0f) > 0f }

    private fun loadProgress(controller: GridChoosePassageController): GridUi {
        val end = System.currentTimeMillis() + 30_000
        while (controller.ui.value?.hasBars() != true && System.currentTimeMillis() < end) {
            scope.runCurrent()
            Thread.sleep(5)
        }
        return controller.ui.value!!.also { assertTrue("the progress was never loaded", it.hasBars()) }
    }

    /** What decides where a button is, and what it says. */
    private fun GridUi.cells() = listOf(step, title, columns, minRows, showLongNames, showProgress, showDeutToggle,
        buttons.map { it?.copy(readProgress = 0f, memProgress = 0f) },
        sections?.map { section -> section.map { it.copy(readProgress = 0f, memProgress = 0f) } })

    private fun assertShownBeforeItsProgress(controller: GridChoosePassageController, what: String) {
        val early = controller.ui.value
        assertNotNull("$what: nothing is shown while the progress loads", early)
        assertTrue("$what: the progress was not held back", !early!!.hasBars())
        assertEquals(what, early.cells(), loadProgress(controller).cells())
    }

    @Test fun booksChaptersAndVersesAreShownWhileTheProgressLoads() {
        val controller = create()
        assertShownBeforeItsProgress(controller, "books")
        controller.pick(BibleBook.GEN.ordinal)
        assertEquals(GridStep.CHAPTER, controller.ui.value?.step)
        assertShownBeforeItsProgress(controller, "chapters")
        controller.pick(1)
        assertEquals(GridStep.VERSE, controller.ui.value?.step)
        assertShownBeforeItsProgress(controller, "verses")
    }

    @Test fun theEarlyBooksHaveTheSamePlacesInEveryOrder() {
        val names = listOf("book_grid_ltr", "book_grid_group_by_category")
        val stored = names.associateWith { settings.getBoolean(it, false) }
        try {
            for (landscape in listOf(false, true)) for ((ltr, grouped) in listOf(false to false, true to false, true to true)) {
                portrait = !landscape
                settings.setBoolean("book_grid_ltr", ltr)
                settings.setBoolean("book_grid_group_by_category", grouped)
                val controller = create()
                assertEquals(grouped, controller.ui.value?.sections != null)
                assertShownBeforeItsProgress(controller, "ltr=$ltr grouped=$grouped landscape=$landscape")
            }
        } finally {
            stored.forEach { (name, value) -> settings.setBoolean(name, value) }
        }
    }
}
