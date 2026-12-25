package net.bible.sharedui.app.readingplan

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.CoroutineDispatcher
import java.awt.EventQueue
import kotlin.coroutines.CoroutineContext
import net.bible.android.control.bookmark.BookmarkControl
import net.bible.android.control.versification.BibleTraverser
import net.bible.android.control.page.CurrentPageManager
import net.bible.android.control.page.window.Window
import net.bible.android.control.page.window.WindowControl
import net.bible.android.control.page.window.WindowRepository
import net.bible.android.control.page.window.WindowStateServiceImpl
import net.bible.android.control.readingplan.ReadingPlanControl
import net.bible.android.control.speak.AdvancedSpeakSettings
import net.bible.android.control.speak.SpeakControl
import net.bible.android.control.speak.SpeakPlatform
import net.bible.android.database.DbDate
import net.bible.android.database.IdType
import net.bible.android.database.WorkspaceEntities
import net.bible.android.database.readingplan.ReadingPlanDao
import net.bible.android.database.readingplan.ReadingPlanEntities.ReadingPlan
import net.bible.android.database.readingplan.ReadingPlanEntities.ReadingPlanStatus
import net.bible.service.db.readingplan.ReadingPlanRepository
import net.bible.service.download.FakeBookFactory
import net.bible.service.readingplan.DistributedPlanDetails
import net.bible.service.readingplan.ReadingPlanTextFileDao
import net.bible.sharedcore.nav.NavRoutes
import net.bible.sharedcore.platform.AppCoroutineScope
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.platform.OrderedLauncher
import net.bible.sharedcore.platform.UserNotifier
import net.bible.sharedcore.readingplan.ReadingPlanSource
import net.bible.sharedlogic.platform.LocalCalendar
import net.bible.sharedui.app.HostShell
import net.bible.sharedui.app.ports.DocumentPicker
import net.bible.sharedui.app.ports.DocumentRef
import net.bible.sharedui.readingplan.nav.readingPlanNavGraph
import net.bible.sharedui.settings.nav.LocalLiveSettingsLanguage
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.strings.iosStrings
import okio.Path.Companion.toPath
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import java.lang.reflect.Proxy
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class, kotlinx.coroutines.DelicateCoroutinesApi::class)
class ReadingPlanJourneyTest {
    /** Mutable handles the harness exposes to a scenario. */
    private class Journey {
        var host by mutableStateOf<ReadingPlanHost?>(null)
        var generation by mutableStateOf(0)
        var language by mutableStateOf("en")
        val plans = PlanDao()
        val dialogs = net.bible.sharedcore.ui.dialog.AppDialogController()
        var nav: androidx.navigation.NavHostController? = null
        val route get() = nav?.currentBackStackEntry?.destination?.route?.substringBefore('?')
    }

    private fun runJourney(
        withReading: Boolean = false,
        dayCount: Int = 3,
        currentDay: Int? = null,
        /** Non-null makes the plan date-based ("Jan-1" .. ), with "today" the day of this number (may be past the end). */
        calendarToday: Int? = null,
        body: androidx.compose.ui.test.ComposeUiTest.(Journey) -> Unit,
    ) {
        val journey = Journey()
        val main = object : CoroutineDispatcher() {
            override fun isDispatchNeeded(context: CoroutineContext) = !EventQueue.isDispatchThread()
            override fun dispatch(context: CoroutineContext, block: Runnable) = EventQueue.invokeLater(block)
        }
        Dispatchers.setMain(main)
        val appJob = SupervisorJob()
        val windowJob = SupervisorJob()
        var speakToRelease: SpeakControl? = null
        try {
        val values = mutableMapOf<String, String?>()
        val settings = proxy<AppSettings> { method, args ->
            when (method) {
                "getString" -> values[args[0] as String] ?: args.getOrNull(1)
                "setString" -> { values[args[0] as String] = args[1] as String?; Unit }
                "removeString" -> { values.remove(args[0] as String); Unit }
                "getBoolean" -> args[1]
                else -> error("Unexpected settings: $method")
            }
        }
        val strings = proxy<CoreStrings> { method, args ->
            when (method) {
                "readingPlanDay" -> "Day ${args[0]}"
                "getMyNotesDescription", "getMyNotesAbbreviation" -> "My Notes"
                else -> error("Unexpected core string: $method")
            }
        }
        val dayMillis = 86_400_000L
        // date-based plan days are "Jan-<n>"; day n falls (n - today) days from the start of today
        fun planDate(n: Int) = 1_800_000_000_000L + (n - calendarToday!!) * dayMillis
        val calendar = proxy<LocalCalendar> { method, args ->
            when (method) {
                "currentYear" -> 2027
                "parseMonthDayYear" -> planDate((args[0] as String).substringAfter('-').substringBefore('/').toInt())
                "startOfToday" -> 1_800_000_000_000L
                "addDays" -> (args[0] as Long) + (args[1] as Int) * 86_400_000L
                "formatDefaultDate" ->
                    if (calendarToday == null) "date" else "Date ${((args[0] as Long) - planDate(0)) / dayMillis}"
                else -> error("Unexpected calendar: $method")
            }
        }
        val plans = journey.plans
        // a plan already under way: started 7 days ago (so day 8 is due today), the user on [currentDay]
        if (currentDay != null) runBlocking {
            plans.updatePlan("plan", DbDate(1_800_000_000_000L - 7 * 86_400_000L), currentDay, IdType())
        }
        val windowControl = WindowControl()
        val windowRepository = WindowRepository(kotlinx.coroutines.CoroutineScope(main + windowJob))
        val scope = AppCoroutineScope(main + appJob)
        val fakeBooks = FakeBookFactory(strings)
        startKoin { modules(module { single { settings }; single { fakeBooks }; single { WindowStateServiceImpl() } }) }
        val pageManager = CurrentPageManager(blank<BibleTraverser>(), blank<BookmarkControl>(), windowControl)
        pageManager.currentBible.onlySetCurrentDocument(fakeBooks.createFakeRepoBook(
            "TestBible", "[TestBible]\nDescription=TestBible\nCategory=Biblical Texts\nVersification=KJV\nAndBibleSpecial=1", "",
        ))
        val speak = SpeakControl(lazy { blank<net.bible.service.device.speak.TextToSpeechServiceManager>() }, windowControl,
            proxy<SpeakPlatform> { method, _ -> when (method) {
                "isSupported" -> false
                "attachMediaControls" -> Unit
                else -> error(method)
            } },
            proxy<UserNotifier> { method, _ -> error(method) }, strings, settings, scope,
            AdvancedSpeakSettings(settings), OrderedLauncher(scope), fakeBooks)
        speakToRelease = speak
        val repo = ReadingPlanRepository({ plans }, scope, calendar, today = { DbDate(1_800_000_000_000L - 7 * 86_400_000L) })
        val source = object : ReadingPlanSource {
            override fun builtInPlanCodes() = listOf("plan")
            override fun openBuiltInPlan(code: String) =
                "# Plan\n" + (1..dayCount).joinToString("") {
                    "$it=${if (calendarToday == null) "" else "Jan-$it;"}Gen.$it,Matt.$it\n"
                }
        }
        val textDao = ReadingPlanTextFileDao(source, repo, strings, calendar,
            userPlanFolder = { "/nonexistent-reading-plans".toPath() }, providedPlans = { emptyMap() },
            distributedPlans = { listOf(DistributedPlanDetails("plan", if (journey.language == "en") "1-Year through Bible" else "Vuodessa läpi Raamatun", "")) })
        val control = ReadingPlanControl(lazyOf(speak), windowControl, repo, textDao, settings, calendar)
        val window = Window(WorkspaceEntities.Window(IdType(), false, false, windowLayout = WorkspaceEntities.WindowLayout("VISIBLE")), pageManager, windowRepository)
        try {
            windowControl.windowRepository = windowRepository
            windowRepository.activeWindow = window
            runComposeUiTest {
                setContent {
                    val uiScope = rememberCoroutineScope()
                    val nav = rememberNavController()
                    journey.nav = nav
                    val shell = remember { object : HostShell {
                        override val hostScope = uiScope
                        override fun exitHost() = Unit
                        override fun setWindowTitle(title: String) = Unit
                        override fun recreateHost() = Unit
                        override fun openReading() = Unit
                        override fun setHistoryRoute(owner: Any, route: String) = Unit
                        override fun clearHistoryRoute(owner: Any) = Unit
                        override fun goBackInHistory() = false
                        override fun navigate(route: String) { nav.navigate(route) }
                    } }
                    val current = remember(journey.generation) {
                        ReadingPlanHost(shell, iosStrings("en"), object : ReadingPlanHostPlatform {
                            override val isPortrait = true
                            override fun localYmd(epochMs: Long): Triple<Int, Int, Int> = Instant.ofEpochMilli(epochMs).atZone(ZoneOffset.UTC).toLocalDate().let { Triple(it.year, it.monthValue, it.dayOfMonth) }
                            override fun withLocalYmd(epochMs: Long, year: Int, month1to12: Int, day: Int): Long = Instant.ofEpochMilli(epochMs).atZone(ZoneOffset.UTC).withYear(year).withMonth(month1to12).withDayOfMonth(day).toInstant().toEpochMilli()
                        }, { _, _, _ -> }, object : DocumentPicker {
                            override suspend fun openDocuments(mimeTypes: List<String>, multiple: Boolean) = emptyList<DocumentRef>()
                            override suspend fun createDocument(suggestedName: String, mimeType: String): DocumentRef? = null
                            override suspend fun openDocumentTree(): DocumentRef? = null
                        }, { control }, { speak }, { scope }, { journey.dialogs })
                    }
                    journey.host = current
                    val deps = remember(current, nav) { current.navDeps(nav) }
                    CompositionLocalProvider(LocalStrings provides iosStrings(journey.language), LocalLiveSettingsLanguage provides true) {
                        androidx.compose.runtime.key(journey.generation) {
                            NavHost(nav, startDestination = if (withReading) NavRoutes.READING else NavRoutes.dailyReading()) {
                                composable(NavRoutes.READING) { androidx.compose.material3.Text("READING-VIEW") }
                                readingPlanNavGraph(nav, deps)
                            }
                        }
                    }
                }
                body(journey)
                // close the screens above the reader before the scene closes: closing the scene with a list entry
                // still stacked trips the lifecycle check in navigation's own teardown
                if (withReading) { runOnUiThread { journey.nav!!.popBackStack(NavRoutes.READING, inclusive = false) }; waitForIdle() }
            }
        } finally {
            window.destroy()
        }
        } finally {
            runBlocking {
                windowJob.cancelAndJoin()
                appJob.cancelAndJoin()
            }
            speakToRelease?.release()
            stopKoin()
            Dispatchers.resetMain()
        }
    }

    @Test fun selectingTickingAndReopeningUsesHostAndRealServices() = runJourney { journey ->
                waitUntil(timeoutMillis = 10_000) { onAllNodes(androidx.compose.ui.test.hasText("1-Year through Bible")).fetchSemanticsNodes().isNotEmpty() }
                onNodeWithText("1-Year through Bible").performClick()
                waitUntil(timeoutMillis = 10_000) { journey.host?.dayLoaded == 1 }
                onNodeWithText("Day 1").assertExists()
                runOnIdle { journey.language = "fi" }
                waitUntil(timeoutMillis = 10_000) { onAllNodes(androidx.compose.ui.test.hasText("Vuodessa läpi Raamatun")).fetchSemanticsNodes().isNotEmpty() }
                onNodeWithText("1-Year through Bible").assertDoesNotExist()
                onNodeWithText(iosStrings("fi").done).assertIsNotEnabled()
                runOnIdle { journey.language = "en" }
                waitUntil(timeoutMillis = 10_000) { onAllNodes(androidx.compose.ui.test.hasText("1-Year through Bible")).fetchSemanticsNodes().isNotEmpty() }
                onNodeWithText(iosStrings("en").done).assertIsNotEnabled()
                onNodeWithContentDescription("Gen 1").assertIsOff().performClick()
                waitUntil(timeoutMillis = 10_000) { journey.host?.dailyReadingController?.ui?.value?.readings?.firstOrNull()?.isRead == true }
                onNodeWithText(iosStrings("en").done).assertIsNotEnabled()
                val previousHost = journey.host
                runOnIdle { journey.generation++ }
                waitUntil(timeoutMillis = 10_000) { journey.host !== previousHost && journey.host?.dailyReadingController?.ui?.value?.readings?.firstOrNull()?.isRead == true }
                onNodeWithContentDescription("Gen 1").assertIsOn()
                onNodeWithContentDescription("Mat 1").performClick()
                waitUntil(timeoutMillis = 10_000) { journey.host?.dailyReadingController?.ui?.value?.allRead == true }
                onNodeWithText(iosStrings("en").done).assertIsEnabled().performClick()
                waitUntil(timeoutMillis = 10_000) { journey.host?.dayLoaded == 2 }
                onNodeWithText("Day 2").assertExists()
                onNodeWithContentDescription("Gen 2").assertIsOff()
                val secondDayHost = journey.host
                runOnIdle { journey.generation++ }
                waitUntil(timeoutMillis = 10_000) { journey.host !== secondDayHost && journey.host?.dayLoaded == 2 }
                onNodeWithText("Day 2").assertExists()
                onNodeWithContentDescription("Gen 2").assertIsOff()
                assertEquals(2, journey.host!!.dayLoaded)
    }

    private fun androidx.compose.ui.test.ComposeUiTest.openPlanFromReading(journey: Journey, expectedDay: Int = 1) {
        waitUntil(timeoutMillis = 10_000) { journey.nav != null }
        runOnUiThread { journey.nav!!.navigate(NavRoutes.dailyReading()) }
        waitUntil(timeoutMillis = 10_000) { onAllNodes(androidx.compose.ui.test.hasText("1-Year through Bible")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("1-Year through Bible").performClick()
        waitUntil(timeoutMillis = 10_000) { journey.host?.dayLoaded == expectedDay && journey.route == NavRoutes.dailyReading().substringBefore('?') }
    }

    private fun androidx.compose.ui.test.ComposeUiTest.openDayFromList(journey: Journey, day: Int) {
        onNodeWithText("Day ${journey.host!!.dayLoaded}").assertExists()
        // the harness runs a click on the test thread, but navigation must be driven from the UI thread
        runOnUiThread { journey.host!!.dailyReadingController!!.changeDay() }
        waitUntil(timeoutMillis = 10_000) { journey.route == NavRoutes.READING_PLAN_DAY_LIST }
        waitUntil(timeoutMillis = 10_000) { onAllNodes(androidx.compose.ui.test.hasText("Day $day")).fetchSemanticsNodes().isNotEmpty() }
        onAllNodes(androidx.compose.ui.test.hasText("Day $day"))[0].performClick()
        waitUntil(timeoutMillis = 10_000) { journey.host?.dayLoaded == day && journey.route == NavRoutes.dailyReading().substringBefore('?') }
    }

    private fun androidx.compose.ui.test.ComposeUiTest.back(journey: Journey) { runOnUiThread { journey.nav!!.popBackStack() }; waitForIdle() }

    @Test fun backFromDayOpenedViaTheListReturnsToTheList() = runJourney(withReading = true) { journey ->
        openPlanFromReading(journey)
        openDayFromList(journey, 3)
        back(journey)
        assertEquals(NavRoutes.READING_PLAN_DAY_LIST, journey.route)
        waitUntil(timeoutMillis = 10_000) { onAllNodes(androidx.compose.ui.test.hasText("Day 2")).fetchSemanticsNodes().isNotEmpty() } // list settled
    }

    @Test fun backFromPlanChosenInTheSelectorReturnsToTheSelector() = runJourney(withReading = true) { journey ->
        openPlanFromReading(journey)
        back(journey)
        assertEquals(NavRoutes.READING_PLAN_SELECTOR, journey.route)
    }

    @Test fun backFromDayOpenedDirectlyReturnsToTheReader() = runJourney(withReading = true) { journey ->
        openPlanFromReading(journey)
        // reopen the plan with one already selected, as from the reader's menu (nothing plan-internal beneath)
        runOnUiThread { journey.nav!!.popBackStack(NavRoutes.READING, inclusive = false) }
        waitForIdle()
        runOnUiThread { journey.nav!!.navigate(NavRoutes.dailyReading()) }
        waitUntil(timeoutMillis = 10_000) { journey.host?.dayLoaded == 1 && journey.route == NavRoutes.dailyReading().substringBefore('?') }
        back(journey)
        assertEquals(NavRoutes.READING, journey.route)
    }

    @Test fun doneMovesToTheNextDayWithinThePlan() = runJourney(withReading = true) { journey ->
        openPlanFromReading(journey)
        onNodeWithContentDescription("Gen 1").performClick()
        onNodeWithContentDescription("Mat 1").performClick()
        waitUntil(timeoutMillis = 10_000) { journey.host?.dailyReadingController?.ui?.value?.allRead == true }
        onNodeWithText(iosStrings("en").done).performClick()
        waitUntil(timeoutMillis = 10_000) { journey.host?.dayLoaded == 2 }
        assertEquals(NavRoutes.dailyReading().substringBefore('?'), journey.route)
    }

    /** #4372: the copy from the cloud is unfinished, so the plan's real day may be missing: the user decides, once. */
    @Test fun changingAPlanOfAnUnfinishedCopyAsksFirst() = runJourney(withReading = true) { journey ->
        journey.plans.config += net.bible.service.cloudsync.COPY_UNTOLD_KEY
        fun answer(result: net.bible.sharedcore.ui.dialog.AppDialogResult) {
            waitUntil(timeoutMillis = 10_000) { journey.dialogs.pending.value != null }
            val shown = journey.dialogs.pending.value!!
            assertEquals(iosStrings("en").readingPlanUnfinishedCopyChangeLead, (shown.request as net.bible.sharedcore.ui.dialog.AppDialogRequest.Confirm).message)
            runOnUiThread { journey.dialogs.respond(shown.id, result) }
            waitForIdle()
        }
        fun plan() = runBlocking { journey.plans.getPlan("plan") }
        waitUntil(timeoutMillis = 10_000) { journey.nav != null }
        runOnUiThread { journey.nav!!.navigate(NavRoutes.dailyReading()) }
        waitUntil(timeoutMillis = 10_000) { onAllNodes(androidx.compose.ui.test.hasText("1-Year through Bible")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("1-Year through Bible").performClick()
        answer(net.bible.sharedcore.ui.dialog.AppDialogResult.Cancel)
        assertEquals(null, plan(), "cancelled: not started")
        assertEquals(NavRoutes.READING_PLAN_SELECTOR, journey.route)

        onNodeWithText("1-Year through Bible").performClick()
        answer(net.bible.sharedcore.ui.dialog.AppDialogResult.Ok)
        waitUntil(timeoutMillis = 10_000) { journey.host?.dayLoaded == 1 && journey.route == NavRoutes.dailyReading().substringBefore('?') }
        assertEquals(1, plan()?.planCurrentDay)

        // Decided for this plan: Done does not ask again.
        onNodeWithContentDescription("Gen 1").performClick()
        onNodeWithContentDescription("Mat 1").performClick()
        waitUntil(timeoutMillis = 10_000) { journey.host?.dailyReadingController?.ui?.value?.allRead == true }
        onNodeWithText(iosStrings("en").done).performClick()
        waitUntil(timeoutMillis = 10_000) { journey.host?.dayLoaded == 2 }
        assertEquals(null, journey.dialogs.pending.value)
    }

    /** The plan is open on the old day of the cloud's initial file when the user taps Done. */
    @Test fun doneInAnUnfinishedCopyChangesNothingWhenCancelled() = runJourney(currentDay = 2) { journey ->
        waitUntil(timeoutMillis = 10_000) { onAllNodes(androidx.compose.ui.test.hasText("1-Year through Bible")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("1-Year through Bible").performClick() // has progress here: only selected
        waitUntil(timeoutMillis = 10_000) { journey.host?.dayLoaded == 2 }
        journey.plans.config += net.bible.service.cloudsync.COPY_UNTOLD_KEY
        onNodeWithContentDescription("Gen 2").performClick()
        onNodeWithContentDescription("Mat 2").performClick()
        waitUntil(timeoutMillis = 10_000) { journey.host?.dailyReadingController?.ui?.value?.allRead == true }
        for ((answer, day) in listOf(net.bible.sharedcore.ui.dialog.AppDialogResult.Cancel to 2, net.bible.sharedcore.ui.dialog.AppDialogResult.Ok to 3)) {
            onNodeWithText(iosStrings("en").done).performClick()
            waitUntil(timeoutMillis = 10_000) { journey.dialogs.pending.value != null }
            runOnUiThread { journey.dialogs.respond(journey.dialogs.pending.value!!.id, answer) }
            waitUntil(timeoutMillis = 10_000) { journey.host?.dayLoaded == day }
            waitForIdle()
            assertEquals(day, runBlocking { journey.plans.getPlan("plan") }?.planCurrentDay)
        }
    }

    /** A reset deletes the progress on every device, so it asks like the other changes: in the selector and on the day. */
    @Test fun resetInAnUnfinishedCopyAsksFirst() = runJourney(currentDay = 2, withReading = true) { journey ->
        openPlanFromReading(journey, expectedDay = 2)
        journey.plans.config += net.bible.service.cloudsync.COPY_UNTOLD_KEY
        fun answer(result: net.bible.sharedcore.ui.dialog.AppDialogResult) {
            waitUntil(timeoutMillis = 10_000) { journey.dialogs.pending.value != null }
            val shown = journey.dialogs.pending.value!!
            assertEquals(iosStrings("en").readingPlanUnfinishedCopyResetLead, (shown.request as net.bible.sharedcore.ui.dialog.AppDialogRequest.Confirm).message)
            runOnUiThread { journey.dialogs.respond(shown.id, result) }
            waitForIdle()
        }
        fun day() = runBlocking { journey.plans.getPlan("plan") }?.planCurrentDay
        fun resetOnTheDay() = runOnUiThread { journey.host!!.dailyReadingController!!.run { requestReset(); confirm() } }

        runOnUiThread { journey.host!!.onSelectorReset("plan") }
        answer(net.bible.sharedcore.ui.dialog.AppDialogResult.Cancel)
        resetOnTheDay()
        answer(net.bible.sharedcore.ui.dialog.AppDialogResult.Cancel)
        assertEquals(2, day())
        assertEquals("plan", journey.host!!.planCodeLoaded, "the plan stays in use")
        assertEquals(emptySet<String>(), journey.host!!.resetReadingPlanCodes.toSet())
        assertEquals(NavRoutes.dailyReading().substringBefore('?'), journey.route)

        resetOnTheDay()
        answer(net.bible.sharedcore.ui.dialog.AppDialogResult.Ok)
        waitUntil(timeoutMillis = 10_000) { journey.route == NavRoutes.READING }
        waitUntil(timeoutMillis = 10_000) { day() == null }
        assertEquals(setOf("plan"), journey.host!!.resetReadingPlanCodes.toSet())
    }

    /** The copy finishes while the question is open: the answer was about the old day, so nothing is marked. */
    @Test fun continuingAfterTheCopyHasFinishedChangesNothing() = runJourney(currentDay = 1) { journey ->
        waitUntil(timeoutMillis = 10_000) { onAllNodes(androidx.compose.ui.test.hasText("1-Year through Bible")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("1-Year through Bible").performClick()
        waitUntil(timeoutMillis = 10_000) { journey.host?.dayLoaded == 1 }
        journey.plans.config += net.bible.service.cloudsync.COPY_UNTOLD_KEY
        onNodeWithContentDescription("Gen 1").performClick()
        onNodeWithContentDescription("Mat 1").performClick()
        waitUntil(timeoutMillis = 10_000) { journey.host?.dailyReadingController?.ui?.value?.allRead == true }
        onNodeWithText(iosStrings("en").done).performClick()
        waitUntil(timeoutMillis = 10_000) { journey.dialogs.pending.value != null }
        runBlocking { journey.plans.getPlan("plan")!!.let { journey.plans.updatePlan(it.planCode, it.planStartDate, 3, it.id) } }
        journey.plans.config.clear()
        runOnUiThread { journey.dialogs.respond(journey.dialogs.pending.value!!.id, net.bible.sharedcore.ui.dialog.AppDialogResult.Ok) }
        waitUntil(timeoutMillis = 10_000) { journey.host?.dayLoaded == 3 }
        waitForIdle()
        assertEquals(3, runBlocking { journey.plans.getPlan("plan") }?.planCurrentDay)
        assertEquals(emptySet<String>(), journey.plans.config, "no decision is stored")
    }

    @Test fun doneWithoutANextUnreadDayShowsTheDayList() = runJourney(withReading = true) { journey ->
        openPlanFromReading(journey)
        openDayFromList(journey, 3) // the last day, not the plan's current day: Done has no next day
        onNodeWithContentDescription("Gen 3").performClick()
        onNodeWithContentDescription("Mat 3").performClick()
        waitUntil(timeoutMillis = 10_000) { journey.host?.dailyReadingController?.ui?.value?.allRead == true }
        onNodeWithText(iosStrings("en").done).performClick()
        waitUntil(timeoutMillis = 10_000) { journey.route != NavRoutes.dailyReading().substringBefore('?') }
        assertEquals(NavRoutes.READING_PLAN_DAY_LIST, journey.route)
        waitUntil(timeoutMillis = 10_000) { onAllNodes(androidx.compose.ui.test.hasText("Day 2")).fetchSemanticsNodes().isNotEmpty() } // list settled
    }

    @Test fun doneReturningToTheStackedDayListShowsTheNewCurrentDay() =
        runJourney(withReading = true, dayCount = 30, currentDay = 8) { journey ->
            openPlanFromReading(journey, expectedDay = 8)
            runOnUiThread { journey.host!!.dailyReadingController!!.changeDay() }
            waitUntil(timeoutMillis = 10_000) { onAllNodes(androidx.compose.ui.test.hasText("Day 8") and androidx.compose.ui.test.isSelected()).fetchSemanticsNodes().isNotEmpty() }
            // the user browses to the top of the list (day 8 stays on screen) and opens the current day there
            onNode(androidx.compose.ui.test.hasScrollToIndexAction()).performScrollToIndex(0)
            onNode(androidx.compose.ui.test.hasText("Day 8") and androidx.compose.ui.test.isSelected()).performClick()
            waitUntil(timeoutMillis = 10_000) { journey.route == NavRoutes.dailyReading().substringBefore('?') }
            waitUntil(timeoutMillis = 10_000) { onAllNodes(androidx.compose.ui.test.hasContentDescription("Gen 8")).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithContentDescription("Gen 8").performClick()
            onNodeWithContentDescription("Mat 8").performClick()
            waitUntil(timeoutMillis = 10_000) { journey.host?.dailyReadingController?.ui?.value?.allRead == true }
            onNodeWithText(iosStrings("en").done).performClick()
            waitUntil(timeoutMillis = 10_000) { journey.route == NavRoutes.READING_PLAN_DAY_LIST }
            waitUntil(timeoutMillis = 10_000) { onAllNodes(androidx.compose.ui.test.hasText("Day 9") and androidx.compose.ui.test.isSelected()).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Day 9").assertIsDisplayed()
            onNodeWithText("Day 1").assertDoesNotExist()
        }

    /** A row of the day list by its first line: "Day n", or "Date n" for a date-based plan. */
    private fun row(text: String) = androidx.compose.ui.test.hasText(text)

    private fun androidx.compose.ui.test.ComposeUiTest.waitForRow(text: String) =
        waitUntil(timeoutMillis = 10_000) { onAllNodes(row(text)).fetchSemanticsNodes().isNotEmpty() }

    /**
     * Opens the day list at the current day, scrolls it to the end (the current day leaves the screen) and opens the
     * plan's last day from there: a day whose Done has no next day, so it returns to the stacked list.
     */
    private fun androidx.compose.ui.test.ComposeUiTest.openLastDayFromScrolledList(journey: Journey, currentRow: String, lastDay: Int, lastRow: String) {
        runOnUiThread { journey.host!!.dailyReadingController!!.changeDay() }
        waitUntil(timeoutMillis = 10_000) { onAllNodes(row(currentRow) and androidx.compose.ui.test.isSelected()).fetchSemanticsNodes().isNotEmpty() }
        openLastDay(journey, lastDay, lastRow)
    }

    private fun androidx.compose.ui.test.ComposeUiTest.openLastDay(journey: Journey, lastDay: Int, lastRow: String) {
        onNode(androidx.compose.ui.test.hasScrollToIndexAction()).performScrollToIndex(lastDay - 1)
        waitForIdle()
        onNode(androidx.compose.ui.test.isSelected()).assertDoesNotExist()
        onNode(row(lastRow)).performClick()
        waitUntil(timeoutMillis = 10_000) { journey.route == NavRoutes.dailyReading().substringBefore('?') && journey.host?.dayLoaded == lastDay }
        waitUntil(timeoutMillis = 10_000) { onAllNodes(androidx.compose.ui.test.hasContentDescription("Gen $lastDay")).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun androidx.compose.ui.test.ComposeUiTest.done(journey: Journey, day: Int) {
        onNodeWithContentDescription("Gen $day").performClick()
        onNodeWithContentDescription("Mat $day").performClick()
        waitUntil(timeoutMillis = 10_000) { journey.host?.dailyReadingController?.ui?.value?.allRead == true }
        onNodeWithText(iosStrings("en").done).performClick()
        waitUntil(timeoutMillis = 10_000) { journey.route == NavRoutes.READING_PLAN_DAY_LIST }
    }

    @Test fun doneOnAnotherDayReturnsTheStackedListToTheCurrentDay() =
        runJourney(withReading = true, dayCount = 28, currentDay = 14) { journey ->
            openPlanFromReading(journey, expectedDay = 14)
            openLastDayFromScrolledList(journey, "Day 14", 28, "Day 28")
            done(journey, 28)
            waitUntil(timeoutMillis = 10_000) { onAllNodes(row("Day 14") and androidx.compose.ui.test.isSelected()).fetchSemanticsNodes().isNotEmpty() }
            onNode(row("Day 14")).assertIsDisplayed()
            // the request is spent: from now on the list keeps the user's place again
            openLastDay(journey, 28, "Day 28")
            back(journey)
            waitForRow("Day 28")
            onNode(row("Day 14")).assertDoesNotExist()
        }

    @Test fun doneOnAnotherDayReturnsADateBasedPlansListToToday() =
        runJourney(withReading = true, dayCount = 28, calendarToday = 10) { journey ->
            openPlanFromReading(journey, expectedDay = 10)
            openLastDayFromScrolledList(journey, "Date 10", 28, "Date 28")
            done(journey, 28)
            waitUntil(timeoutMillis = 10_000) { onAllNodes(row("Date 10") and androidx.compose.ui.test.isSelected()).fetchSemanticsNodes().isNotEmpty() }
            onNode(row("Date 10")).assertIsDisplayed()
        }

    @Test fun backFromAnotherDayKeepsTheUsersPlaceInTheList() =
        runJourney(withReading = true, dayCount = 28, currentDay = 14) { journey ->
            openPlanFromReading(journey, expectedDay = 14)
            openLastDayFromScrolledList(journey, "Day 14", 28, "Day 28")
            back(journey)
            assertEquals(NavRoutes.READING_PLAN_DAY_LIST, journey.route)
            waitForRow("Day 28")
            onNode(row("Day 14")).assertDoesNotExist()
        }

    /** For a date-based plan the current day is the row dated today, not a stored day number. */
    @Test fun dateBasedPlanMarksTodaysRowInTheList() =
        runJourney(withReading = true, dayCount = 28, calendarToday = 10) { journey ->
            openPlanFromReading(journey, expectedDay = 10)
            runOnUiThread { journey.host!!.dailyReadingController!!.changeDay() }
            waitForRow("Date 10")
            // exactly one row is marked, and it is today's
            onNode(androidx.compose.ui.test.isSelected()).assert(row("Date 10"))
        }

    /** A date-based plan that has no row for today marks nothing and opens at the top, not at a fallback day. */
    @Test fun dateBasedPlanWithoutTodayMarksNoDayInTheList() =
        runJourney(withReading = true, dayCount = 28, calendarToday = 200) { journey ->
            openPlanFromReading(journey)
            runOnUiThread { journey.host!!.dailyReadingController!!.changeDay() }
            waitForRow("Date 2")
            onNode(row("Date 1")).assertIsDisplayed()
            onNode(androidx.compose.ui.test.isSelected()).assertDoesNotExist()
        }

    private inline fun <reified T> proxy(crossinline call: (String, Array<out Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args -> call(method.name, args ?: emptyArray()) } as T

    private inline fun <reified T> blank(): T {
        val type = Class.forName("sun.misc.Unsafe")
        val field = type.getDeclaredField("theUnsafe").apply { isAccessible = true }
        return type.getMethod("allocateInstance", Class::class.java).invoke(field.get(null), T::class.java) as T
    }

    private class PlanDao : ReadingPlanDao {
        /** The sync configuration of the unfinished copy (#4372). */
        val config = mutableSetOf<String>()
        override suspend fun isMarkedWithoutExemption(markKey: String, exemptionKey: String) = markKey in config && exemptionKey !in config
        override suspend fun addExemption(exemptionKey: String) { config += exemptionKey }
        override suspend fun rememberReset(exemptionKey: String, resetAt: Long) = Unit
        private val plans = mutableMapOf<String, ReadingPlan>()
        private val statuses = mutableMapOf<Pair<String, Int>, ReadingPlanStatus>()
        override suspend fun getPlan(planCode: String) = plans[planCode]?.copy()
        override suspend fun getStatus(planCode: String, planDay: Int) = statuses[planCode to planDay]?.copy()
        override suspend fun updatePlan(planCode: String, planStartDate: DbDate, planCurrentDay: Int, id: IdType) {
            plans[planCode] = ReadingPlan(planCode, planStartDate, planCurrentDay, id)
        }
        override suspend fun addPlanStatus(planCode: String, planDay: Int, readingStatus: String, id: IdType) {
            statuses[planCode to planDay] = ReadingPlanStatus(planCode, planDay, readingStatus, id)
        }
        override suspend fun deleteStatusesBeforeDay(planCode: String, planDay: Int) { statuses.keys.removeAll { it.first == planCode && it.second < planDay } }
        override suspend fun deleteStatusesForPlan(planCode: String) { statuses.keys.removeAll { it.first == planCode } }
        override suspend fun deletePlanInfo(planCode: String) { plans.remove(planCode) }
    }
}
