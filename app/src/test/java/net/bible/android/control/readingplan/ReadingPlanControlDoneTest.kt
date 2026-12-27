package net.bible.android.control.readingplan

import kotlinx.coroutines.Job
import net.bible.sharedcore.platform.AppCoroutineScope
import androidx.room3.Room
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import net.bible.android.database.readingplan.ReadingPlanDao
import net.bible.android.database.readingplan.ReadingPlanEntities
import net.bible.android.BibleApplication.Companion.application
import net.bible.android.TestBibleApplication
import net.bible.android.database.ReadingPlanDatabase
import net.bible.service.cloudsync.COPY_UNTOLD_KEY
import net.bible.service.db.readingplan.ReadingPlanAwaitsCopyException
import net.bible.service.db.readingplan.ReadingPlanRepository
import net.bible.service.db.sqliteDriverFactory
import net.bible.service.readingplan.ReadingPlanTextFileDao
import net.bible.sharedcore.readingplan.ReadingPlanSource
import net.bible.test.testAppSettings
import net.bible.test.testCoreStrings
import net.bible.test.testWindowRepository
import net.bible.android.control.page.window.WindowControl
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.basic.AbstractPassageBook
import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.versification.BibleBook
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import okio.Path.Companion.toPath
import net.bible.android.platform.AndroidLocalCalendar

/** `done` moves the stored current day on and reads it back, so the write must have landed by then. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [35]) // 35: in-memory Room, see ReadingPlanRepositoryStartDateTest
class ReadingPlanControlDoneTest {
    private lateinit var db: ReadingPlanDatabase
    private lateinit var control: ReadingPlanControl
    private val settings = testAppSettings()
    private var originalPlan: String? = null
    private val appScope = AppCoroutineScope()

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(application, ReadingPlanDatabase::class.java)
            .setDriver(sqliteDriverFactory()).build()
        // a slow plan-row write: a caller that reads the day back without waiting for its write sees the old day
        val real = db.readingPlanDao()
        val slow = object : ReadingPlanDao by real {
            override suspend fun updatePlan(plan: ReadingPlanEntities.ReadingPlan) { delay(300); real.updatePlan(plan) }
        }
        val repo = ReadingPlanRepository(daoProvider = { slow }, appScope = appScope, calendar = AndroidLocalCalendar())
        val source = object : ReadingPlanSource {
            override fun builtInPlanCodes() = listOf("three", "dated")
            override fun openBuiltInPlan(code: String) =
                if (code == "dated") "# Dated\n1=Jan-1;Gen.1\n2=Jan-2;Gen.2\n3=Jan-3;Gen.3\n" else "# Three\n1=Gen.1\n2=Gen.2\n3=Gen.3\n"
        }
        val dao = ReadingPlanTextFileDao(source, repo, testCoreStrings(), AndroidLocalCalendar(), userPlanFolder = { "/nonexistent".toPath() }, providedPlans = { emptyMap() })
        val koin = GlobalContext.get()
        control = ReadingPlanControl(lazyOf(koin.get()), koin.get(), repo, dao, settings, AndroidLocalCalendar())
        originalPlan = settings.getString("reading_plan", null)
        control.setReadingPlan("three")
    }

    @After fun tearDown() {
        appScope.coroutineContext[Job]?.cancel()
        settings.setString("reading_plan", originalPlan)
        db.close()
    }

    @Test fun doneOnTheCurrentDayMovesToTheNextDayAndTheNewDayIsReadBack() = runBlocking {
        assertEquals(1, control.currentPlanDay())
        val info = control.getDaysReading(1).readingPlanInfo
        control.done(info, 1, false)
        assertEquals(2, control.currentPlanDay())
        control.done(info, 2, false)
        assertEquals(3, control.currentPlanDay())
    }

    @Test fun displayedDayAndDayListUseTheReadingBiblesVersification() = runBlocking {
        val windowControl = GlobalContext.get().get<WindowControl>()
        val originalRepository = windowControl.windowRepository
        val repository = testWindowRepository()
        val bible = Books.installed().getBook("FinRK") as AbstractPassageBook
        try {
            windowControl.windowRepository = repository
            repository.activeWindow.pageManager.currentBible.setCurrentDocumentAndKey(
                bible, Verse(bible.versification, BibleBook.JOEL, 4, 1),
            )
            control.setReadingPlan("y2ot1ntps2")
            val realControl = GlobalContext.get().get<ReadingPlanControl>()
            assertEquals("Joel 4", realControl.getDaysReading(680, "y2ot1ntps2").getReadingKey(2).getName())
            assertEquals("Joel 4", realControl.currentPlansReadingList().first { it.day == 680 }.getReadingKey(2).getName())
        } finally {
            repository.scope.coroutineContext[Job]?.cancel()
            windowControl.windowRepository = originalRepository
        }
    }

    @Test fun forcedDoneOnALaterDayStoresThatDayFirst() = runBlocking {
        val info = control.getDaysReading(1).readingPlanInfo
        control.done(info, 2, true)
        assertEquals(3, control.currentPlanDay()) // day 2 stored, found current, then advanced
    }

    /** #4372: Done of a date-based plan touches the plan's row only when it resets the plan after its last day. */
    @Test fun doneInAnUnfinishedCopyIsRefusedOnlyWhenItChangesThePlan() = runBlocking {
        db.syncDao().setConfig(COPY_UNTOLD_KEY, 1L)
        val three = control.getDaysReading(1).readingPlanInfo
        assertThrows(ReadingPlanAwaitsCopyException::class.java) { runBlocking { control.done(three, 1, false) } }

        control.setReadingPlan("dated")
        val dated = control.getDaysReading(1).readingPlanInfo
        assertTrue("sanity", dated.isDateBasedPlan)
        control.done(dated, 1, false)
        assertThrows(ReadingPlanAwaitsCopyException::class.java) { runBlocking { control.done(dated, 3, false) } }
        Unit
    }
}
