package net.bible.android.view.compose

import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.navigation.NavHostController
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.control.bookmark.BookmarkChange
import net.bible.android.control.bookmark.BookmarkControl
import net.bible.android.database.bookmarks.BookmarkEntities
import net.bible.android.view.activity.base.firstTime
import net.bible.android.view.activity.bookmark.ManageLabelsContract
import net.bible.android.view.activity.comingFromStartupActivity
import net.bible.android.view.activity.nav.NavHostComposeActivity
import net.bible.service.common.CommonUtils
import net.bible.sharedcore.bookmark.BookmarksController
import net.bible.sharedcore.bookmark.ManageLabelsController
import net.bible.sharedcore.nav.NavRoutes
import net.bible.sharedui.app.bookmark.LabelAssignOutcome
import net.bible.test.ReadingFixtureOwners
import net.bible.test.awaitHostCondition
import net.bible.test.awaitHostRoute
import net.bible.test.awaitReadingGraph
import net.bible.test.closeReadingHostsBeforeReset
import net.bible.test.resetComposeUiDispatcher
import org.crosswire.jsword.passage.VerseRangeFactory
import org.crosswire.jsword.versification.system.Versifications
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Issue #4362: the bookmark list opens inside the reading view's own graph, so one host serves many visits. Every
 * visit starts fresh (rows, labels, filter, search, selection), as each opening of the classic Activity did, while
 * the label manager on top of the list and an Activity recreation still belong to the same visit.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BookmarkListVisitTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val hosts = mutableListOf<ActivityController<NavHostComposeActivity>>()
    private var originalFirstTime = false
    private var originalStartup = false
    private val control: BookmarkControl get() = GlobalContext.get().get()

    @Before fun prepare() {
        originalFirstTime = firstTime
        originalStartup = comingFromStartupActivity
        firstTime = false
        comingFromStartupActivity = false
        resetComposeUiDispatcher()
        // The filter is an index into the sorted labels: the lazily created special labels would shift it mid-test.
        runBlocking { control.labelUnlabelled(); control.speakLabel(); control.paragraphBreakLabel(); control.aiLabel() }
    }

    @After fun cleanup() {
        closeReadingHostsBeforeReset(hosts, restoreBeforeReset = {
            firstTime = originalFirstTime
            comingFromStartupActivity = originalStartup
        })
    }

    private fun advance() { compose.mainClock.advanceTimeBy(32) }

    private fun await(what: String, ready: () -> Boolean) = awaitHostCondition(what, ::advance, ready = ready)

    private fun readingHost(): NavHostComposeActivity = Robolectric.buildActivity(
        NavHostComposeActivity::class.java,
        NavHostComposeActivity.intentFor(ApplicationProvider.getApplicationContext(), NavRoutes.READING),
    ).also { hosts += it }.create().start().resume().visible().get().also { awaitReadingGraph(it, ::advance) }

    private fun nav(activity: NavHostComposeActivity) = NavHostComposeActivity::class.java
        .getDeclaredField("navController").apply { isAccessible = true }.get(activity) as NavHostController

    private fun listOrNull(activity: NavHostComposeActivity): BookmarksController? =
        activity.appHosts.bookmark.bookmarksSession?.second?.controller

    /** Opens the list as the menu does and waits until it shows [expected] (and nothing else). */
    private fun openList(
        activity: NavHostComposeActivity,
        vararg expected: BookmarkEntities.BaseBookmarkWithNotes,
    ): BookmarksController {
        val previous = listOrNull(activity)
        activity.runOnUiThread { nav(activity).navigate(NavRoutes.bookmarks()) }
        awaitHostRoute(activity, NavRoutes.BOOKMARKS_PATTERN, ::advance)
        // The route is published before the arm builds its controller; an ended visit may still be held by a request.
        await("the new visit gets its own controller") { listOrNull(activity).let { it != null && it !== previous } }
        return awaitRows(activity, *expected)
    }

    private fun awaitRows(
        activity: NavHostComposeActivity,
        vararg expected: BookmarkEntities.BaseBookmarkWithNotes,
    ): BookmarksController {
        val ids = expected.map { it.id.toString() }.toSet()
        awaitHostCondition("the list shows exactly the current bookmarks", ::advance, timeoutMs = 20_000, describe = {
            "expected=$ids shown=${listOrNull(activity)?.rows?.value?.map { it.id }}"
        }) {
            listOrNull(activity)?.let { list -> !list.loading.value && list.rows.value.map { it.id }.toSet() == ids } == true
        }
        return listOrNull(activity)!!
    }

    private fun leaveByBack(activity: NavHostComposeActivity) {
        activity.onBackPressedDispatcher.onBackPressed()
        awaitReadingGraph(activity, ::advance)
    }

    private fun recreate(activity: NavHostComposeActivity, route: String): NavHostComposeActivity {
        ReadingFixtureOwners.retain(activity)
        resetComposeUiDispatcher()
        return hosts.last().recreate().get().also {
            assertNotSame("must cross the actual Activity recreation boundary", activity, it)
            awaitHostRoute(it, route, ::advance)
        }
    }

    private fun bookmark(reference: String, vararg labels: BookmarkEntities.Label): BookmarkEntities.BaseBookmarkWithNotes =
        runBlocking {
            control.addOrUpdateBookmark(
                BookmarkEntities.BibleBookmarkWithNotes(
                    VerseRangeFactory.fromString(Versifications.instance().getVersification("KJV"), reference), null, true, null,
                ), labels.map { it.id }.toSet().takeIf { it.isNotEmpty() },
            )
        }

    private fun label(name: String, color: Int? = null): BookmarkEntities.Label = runBlocking {
        control.insertOrUpdateLabel(BookmarkEntities.Label(new = true).apply { this.name = name; color?.let { this.color = it } })
    }

    private fun labelsOf(bookmark: BookmarkEntities.BaseBookmarkWithNotes): Set<String> =
        runBlocking { control.labelsForBookmark(bookmark) }.map { it.name }.toSet()

    @Test fun aBookmarkAddedAfterLeavingByBackIsInTheNextVisit() {
        val first = bookmark("Psalms 119:1")
        val activity = readingHost()
        openList(activity, first)
        leaveByBack(activity)

        val second = bookmark("John 3:16")

        openList(activity, first, second)
    }

    @Test fun aBookmarkAddedAfterPickingOneIsInTheNextVisit() {
        val first = bookmark("Psalms 119:1")
        val activity = readingHost()
        openList(activity, first).selectRow(first.id.toString(), 0)
        awaitReadingGraph(activity, ::advance)

        val second = bookmark("John 3:16")

        openList(activity, first, second)
    }

    @Test fun aDeletionAndALabelEditMadeOutsideTheListAreInTheNextVisit() {
        val kept = bookmark("Psalms 119:1")
        val deleted = bookmark("John 3:16")
        val label = label("Before the edit")
        val activity = readingHost()
        val before = openList(activity, kept, deleted)
        assertTrue(before.filterLabels.value.any { it.displayName == "Before the edit" })
        leaveByBack(activity)

        runBlocking {
            control.deleteBookmark(deleted)
            control.insertOrUpdateLabel(label.apply { name = "After the edit" })
        }

        val names = openList(activity, kept).filterLabels.value.map { it.displayName }
        assertTrue("$names", "After the edit" in names && "Before the edit" !in names)
    }

    @Test fun aNewVisitStartsWithoutTheLastVisitsFilterSearchAndSelection() {
        val all = bookmark("Psalms 119:1")
        val labelled = bookmark("John 3:16", label("Grace"))
        val activity = readingHost()
        val old = openList(activity, all, labelled)
        old.setFilter(old.filterLabels.value.single { it.displayName == "Grace" }.index)
        old.openSearch()
        old.toggleExpanded(labelled.id.toString())
        awaitRows(activity, labelled)
        old.enterSelection(labelled.id.toString())
        activity.runOnUiThread { nav(activity).popBackStack() }
        awaitReadingGraph(activity, ::advance)
        CommonUtils.settings.setLong("bookmarks-last-used", 0L)

        val fresh = openList(activity, all, labelled)

        assertNotSame(old, fresh)
        assertEquals(0, fresh.selectedFilterIndex.value)
        assertFalse(fresh.searchModeActive.value)
        assertEquals(emptySet<String>(), fresh.selection.value)
        assertEquals(emptySet<String>(), fresh.expandedIds.value)
        assertTrue("each opening is recorded, as in classic", CommonUtils.settings.getLong("bookmarks-last-used", 0L) > 0L)
    }

    /** The list's composition is gone while the label manager is on top, but the visit goes on. */
    @Test fun theListKeepsItsStateUnderTheLabelManager() {
        val target = bookmark("Psalms 119:1")
        val grace = label("Grace")
        val activity = readingHost()
        val list = openList(activity, target)
        list.openSearch()
        list.enterSelection(target.id.toString())
        assignThroughTheFullScreen(activity)
        // Let the crossfade finish: only then is the list's arm really disposed.
        repeat(40) { advance(); compose.waitForIdle() }

        assertSame(list, listOrNull(activity))
        assertEquals(setOf(target.id.toString()), list.selection.value)

        tickAndSave(activity, grace)
        awaitHostRoute(activity, NavRoutes.BOOKMARKS_PATTERN, ::advance)
        await("the assignment reaches the bookmark") { labelsOf(target) == setOf("Grace") }
        assertSame("the same visit resumes", list, listOrNull(activity))
        assertTrue(list.searchModeActive.value)
    }

    private fun assignThroughTheFullScreen(activity: NavHostComposeActivity) {
        listOrNull(activity)!!.assignSelected()
        val sheets = activity.appHosts.bookmark.labelAssignSheets
        await("the assign sheet opens") { sheets.current != null }
        sheets.current!!.let { it.finish(LabelAssignOutcome.Expand(it.data)) }
        awaitHostRoute(activity, NavRoutes.MANAGE_LABELS_PATTERN, ::advance)
    }

    private fun managerOrNull(activity: NavHostComposeActivity): ManageLabelsController? {
        val pair = activity.appHosts.bookmark.javaClass.declaredFields.single { it.name == "manageLabelsSession" }
            .apply { isAccessible = true }.get(activity.appHosts.bookmark) as Pair<*, *>?
        return (pair?.second as net.bible.sharedui.app.bookmark.ManageLabelsSession?)?.controller
    }

    private fun tickAndSave(activity: NavHostComposeActivity, label: BookmarkEntities.Label) {
        await("the label manager loads") { managerOrNull(activity)?.currentLabelItems()?.any { it.name == label.name } == true }
        managerOrNull(activity)!!.apply { toggleChecked(label.id.toString()); save() }
    }

    /**
     * Two bookmarks with a label each: [inSheet] in the assign sheet, then "Edit labels", then [inFullScreen] in the
     * full-screen list, then Back. Returns the labels of both and how many bookmarks were announced as changed.
     */
    private fun assignMixedSelection(
        inSheet: ManageLabelsController.() -> Unit = {},
        inFullScreen: ManageLabelsController.() -> Unit = {},
    ): Triple<Set<String>, Set<String>, Int> {
        val a = bookmark("Psalms 119:1", label("Red"))
        val b = bookmark("John 3:16", label("Blue"))
        label("Green")
        val activity = readingHost()
        val list = openList(activity, a, b)
        list.enterSelection(a.id.toString())
        list.toggleSelection(b.id.toString())
        var written = 0
        val subscription = control.changes.subscribe { if (it is BookmarkChange.BookmarksUpserted) written += it.bookmarks.size }
        try {
            list.assignSelected()
            val host = activity.appHosts.bookmark
            fun loaded() = managerOrNull(activity)?.takeIf { it.currentLabelItems().size >= 2 }
            await("the assign sheet loads") { host.assignSheet != null && loaded() != null }
            val inSheetController = loaded()!!
            inSheetController.inSheet()
            host.assignSheet!!.editLabels()
            awaitHostRoute(activity, NavRoutes.MANAGE_LABELS_PATTERN, ::advance)
            await("the full-screen list loads") { loaded().let { it != null && it !== inSheetController } }
            loaded()!!.inFullScreen()
            activity.onBackPressedDispatcher.onBackPressed()
            awaitHostRoute(activity, NavRoutes.BOOKMARKS_PATTERN, ::advance)
            await("the answer is applied and the list reloaded") { list.selection.value.isEmpty() && !list.loading.value }
        } finally {
            subscription.cancel()
        }
        return Triple(labelsOf(a), labelsOf(b), written)
    }

    private fun ManageLabelsController.toggle(name: String) =
        toggleChecked(currentLabelItems().single { it.name == name }.id)

    /** Issue #4424: the lists start from the labels of the whole selection; that alone is no change to any bookmark. */
    @Test fun editLabelsThenBackLeavesAMixedSelectionAsItWas() =
        assertEquals(Triple(setOf("Red"), setOf("Blue"), 0), assignMixedSelection())

    @Test fun aTickTakenBackInTheFullScreenLeavesAMixedSelectionAsItWas() =
        assertEquals(Triple(setOf("Red"), setOf("Blue"), 0), assignMixedSelection({ toggle("Green") }, { toggle("Green") }))

    @Test fun aLabelDeletedInTheSheetIsNoChangeToTheOtherBookmarks() = assertEquals(
        Triple(setOf("Red"), emptySet<String>(), 0),
        assignMixedSelection({ applyLabelDeleted(currentLabelItems().single { it.name == "Blue" }.id, orphaned = false) }),
    )

    @Test fun aTickInTheFullScreenReachesEveryBookmarkOfAMixedSelection() {
        val all = setOf("Red", "Blue", "Green")
        assertEquals(Triple(all, all, 2), assignMixedSelection(inFullScreen = { toggle("Green") }))
    }

    /** The full screen starts from the sheet's ticks: it must not take them for the labels the bookmarks have. */
    @Test fun aTickInTheSheetSurvivesEditLabelsAndBack() {
        val all = setOf("Red", "Blue", "Green")
        assertEquals(Triple(all, all, 2), assignMixedSelection(inSheet = { toggle("Green") }))
    }

    /** An assignment confirmed in the sheet is written even if the list is gone by then. */
    @Test fun anAssignmentConfirmedAfterTheListWasLeftIsStillWritten() {
        val target = bookmark("Psalms 119:1")
        val grace = label("Grace")
        val activity = readingHost()
        openList(activity, target).apply { enterSelection(target.id.toString()); assignSelected() }
        val sheets = activity.appHosts.bookmark.labelAssignSheets
        await("the assign sheet opens") { sheets.current != null }
        val request = sheets.current!!
        activity.runOnUiThread { nav(activity).popBackStack() }
        awaitReadingGraph(activity, ::advance)
        repeat(40) { advance(); compose.waitForIdle() }

        val data = ManageLabelsContract.ManageLabelsData.fromJSON(request.data).apply { selectedLabels.add(grace.id) }
        request.finish(LabelAssignOutcome.Assigned(data.toJSON()))

        await("the assignment reaches the bookmark") { labelsOf(target) == setOf("Grace") }
        await("the finished visit is dropped") { listOrNull(activity) == null }
    }

    @Test fun recreationKeepsTheOpenVisitButNotTheOneAfterIt() {
        val first = bookmark("Psalms 119:1")
        val activity = readingHost()
        openList(activity, first).enterSelection(first.id.toString())

        val recreated = recreate(activity, NavRoutes.BOOKMARKS_PATTERN)
        assertEquals(setOf(first.id.toString()), awaitRows(recreated, first).selection.value)

        recreated.runOnUiThread { nav(recreated).popBackStack() }
        awaitReadingGraph(recreated, ::advance)
        val second = bookmark("John 3:16")
        assertEquals("the restored selection belongs to the visit that ended", emptySet<String>(),
            openList(recreated, first, second).selection.value)
    }

    @Test fun recreationUnderTheLabelManagerKeepsTheVisitAndItsAssignment() {
        val target = bookmark("Psalms 119:1")
        val grace = label("Grace")
        val activity = readingHost()
        openList(activity, target).enterSelection(target.id.toString())
        assignThroughTheFullScreen(activity)

        val recreated = recreate(activity, NavRoutes.MANAGE_LABELS_PATTERN)
        await("the list under the manager is restored") { listOrNull(recreated) != null }
        assertEquals(setOf(target.id.toString()), listOrNull(recreated)!!.selection.value)
        tickAndSave(recreated, grace)
        awaitHostRoute(recreated, NavRoutes.BOOKMARKS_PATTERN, ::advance)
        await("the restored assignment reaches the bookmark") { labelsOf(target) == setOf("Grace") }

        await("the answered request clears the selection, so Back leaves") { listOrNull(recreated)!!.selection.value.isEmpty() }
        compose.waitForIdle()
        leaveByBack(recreated)
        val second = bookmark("John 3:16")
        openList(recreated, target, second)
    }

    /** A list left before the recreation must not come back, nor claim a label manager opened from elsewhere. */
    @Test fun aVisitThatEndedIsNotRestored() {
        val first = bookmark("Psalms 119:1")
        val activity = readingHost()
        openList(activity, first).enterSelection(first.id.toString())
        activity.runOnUiThread { nav(activity).popBackStack() }
        awaitReadingGraph(activity, ::advance)
        repeat(40) { advance(); compose.waitForIdle() }

        val recreated = recreate(activity, NavRoutes.READING)
        awaitReadingGraph(recreated, ::advance)
        val data = ManageLabelsContract.ManageLabelsData(mode = ManageLabelsContract.Mode.WORKSPACE).toJSON()
        recreated.runOnUiThread { nav(recreated).navigate(NavRoutes.manageLabels(data)) }
        awaitHostRoute(recreated, NavRoutes.MANAGE_LABELS_PATTERN, ::advance)
        await("the label manager is built") { managerOrNull(recreated) != null }
        assertNull("no list is open under this label manager", listOrNull(recreated))
        recreated.runOnUiThread { nav(recreated).popBackStack() }
        awaitReadingGraph(recreated, ::advance)

        assertEquals(emptySet<String>(), openList(recreated, first).selection.value)
    }

    /** Work of the last visit that ends after the list was opened again must show in the list the user sees. */
    @Test fun anAssignmentThatEndsAfterTheListWasReopenedShowsInTheNewVisit() {
        val target = bookmark("Psalms 119:1")
        val grace = label("Grace", color = 0xFF123456.toInt())
        val activity = readingHost()
        openList(activity, target).apply { enterSelection(target.id.toString()); assignSelected() }
        val sheets = activity.appHosts.bookmark.labelAssignSheets
        await("the assign sheet opens") { sheets.current != null }
        val request = sheets.current!!
        activity.runOnUiThread { nav(activity).popBackStack() }
        awaitReadingGraph(activity, ::advance)
        val reopened = openList(activity, target)

        val data = ManageLabelsContract.ManageLabelsData.fromJSON(request.data).apply { selectedLabels.add(grace.id) }
        request.finish(LabelAssignOutcome.Assigned(data.toJSON()))

        awaitHostCondition("the visible list shows the new label", ::advance, timeoutMs = 20_000) {
            reopened.rows.value.singleOrNull()?.labelColors == listOf(grace.color)
        }
        assertSame(reopened, listOrNull(activity))
    }

    /** The bookmarks behind the rows are one map in a singleton service: an ended visit must not replace it. */
    @Test fun anEndedVisitDoesNotReloadOverTheOpenOne() {
        val plain = bookmark("Psalms 119:1")
        val labelled = bookmark("John 3:16", label("Grace"))
        val activity = readingHost()
        val old = openList(activity, plain, labelled)
        old.setFilter(old.filterLabels.value.single { it.displayName == "Grace" }.index)
        awaitRows(activity, labelled)
        activity.runOnUiThread { nav(activity).popBackStack() }
        awaitReadingGraph(activity, ::advance)
        openList(activity, plain, labelled)

        activity.runOnUiThread { old.refresh() }
        val settleUntil = System.nanoTime() + 1_000_000_000L
        while (System.nanoTime() < settleUntil) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).runOneTask(); Thread.sleep(10)
        }

        val service: net.bible.android.view.activity.bookmark.BookmarksServiceImpl = GlobalContext.get().get()
        assertEquals(setOf(plain.id, labelled.id), service.loadedBookmarks().map { it.id }.toSet())
    }

    /** The saved list state names its visit: covered at the recreation and popped unseen, it is not given to the next. */
    @Test fun aSavedVisitPoppedBeforeItWasShownAgainIsNotGivenToTheNext() {
        val first = bookmark("Psalms 119:1")
        val activity = readingHost()
        openList(activity, first).enterSelection(first.id.toString())
        activity.runOnUiThread { nav(activity).navigate(NavRoutes.AI_TOOL_INFO) }
        awaitHostRoute(activity, NavRoutes.AI_TOOL_INFO, ::advance)

        val recreated = recreate(activity, NavRoutes.AI_TOOL_INFO)
        recreated.runOnUiThread { nav(recreated).popBackStack(NavRoutes.READING, inclusive = false) }
        awaitReadingGraph(recreated, ::advance)

        assertEquals(emptySet<String>(), openList(recreated, first).selection.value)
    }

    /** Opens the assign sheet for [target] and has the list removed from under it; returns the open request. */
    private fun assignSheetWhoseListIsGone(
        activity: NavHostComposeActivity,
        target: BookmarkEntities.BaseBookmarkWithNotes,
    ): net.bible.sharedui.app.bookmark.LabelAssignSheetRequests.Request {
        openList(activity, target).apply { enterSelection(target.id.toString()); assignSelected() }
        val sheets = activity.appHosts.bookmark.labelAssignSheets
        await("the assign sheet opens") { sheets.current != null }
        val request = sheets.current!!
        activity.runOnUiThread { nav(activity).popBackStack() }
        awaitReadingGraph(activity, ::advance)
        repeat(40) { advance(); compose.waitForIdle() }
        return request
    }

    /** Runs the main looper and the frame clock for [ms] of real time, for work that must NOT have an effect. */
    private fun pumpFor(ms: Long) {
        val until = System.nanoTime() + ms * 1_000_000L
        await("$ms ms have passed") { System.nanoTime() > until }
    }

    private fun expand(activity: NavHostComposeActivity, request: net.bible.sharedui.app.bookmark.LabelAssignSheetRequests.Request) {
        request.finish(LabelAssignOutcome.Expand(request.data))
        awaitHostRoute(activity, NavRoutes.MANAGE_LABELS_PATTERN, ::advance)
    }

    /** "Edit labels" in a sheet whose list is gone: the label manager's answer still belongs to the bookmarks. */
    @Test fun editLabelsAfterTheListWasLeftStillWritesTheAssignment() {
        val target = bookmark("Psalms 119:1")
        val grace = label("Grace")
        val activity = readingHost()
        expand(activity, assignSheetWhoseListIsGone(activity, target))

        tickAndSave(activity, grace)

        await("the assignment reaches the bookmark") { labelsOf(target) == setOf("Grace") }
        await("the finished visit is dropped") { listOrNull(activity) == null }
    }

    @Test fun editLabelsAfterTheListWasReopenedStillWritesTheAssignment() {
        val target = bookmark("Psalms 119:1")
        val grace = label("Grace", color = 0xFF123456.toInt())
        val activity = readingHost()
        val request = assignSheetWhoseListIsGone(activity, target)
        val reopened = openList(activity, target)
        expand(activity, request)

        tickAndSave(activity, grace)

        await("the assignment reaches the bookmark") { labelsOf(target) == setOf("Grace") }
        awaitHostCondition("the visible list shows the new label", ::advance, timeoutMs = 20_000) {
            reopened.rows.value.singleOrNull()?.labelColors == listOf(grace.color)
        }
        assertSame(reopened, listOrNull(activity))
    }

    /** A label manager that was removed without an answer leaves no claim on the answer to a later request. */
    @Test fun aLaterLabelManagerAnswerIsNotWrittenToTheEndedVisitsSelection() {
        val target = bookmark("Psalms 119:1")
        val grace = label("Grace")
        val activity = readingHost()
        expand(activity, assignSheetWhoseListIsGone(activity, target))
        await("the label manager is built") { managerOrNull(activity) != null }
        val abandoned = managerOrNull(activity)
        activity.runOnUiThread { nav(activity).popBackStack(NavRoutes.READING, inclusive = false) }
        awaitReadingGraph(activity, ::advance)
        pumpFor(2_000)

        // Asked from another screen than the reading view, whose own collector would take an unclaimed answer.
        activity.runOnUiThread { nav(activity).navigate(NavRoutes.AI_TOOL_INFO) }
        awaitHostRoute(activity, NavRoutes.AI_TOOL_INFO, ::advance)
        pumpFor(2_000) // the reading view's collector is gone once its fade ends
        val data = ManageLabelsContract.ManageLabelsData(mode = ManageLabelsContract.Mode.ASSIGN).toJSON()
        activity.runOnUiThread { nav(activity).navigate(NavRoutes.manageLabels(data)) }
        awaitHostRoute(activity, NavRoutes.MANAGE_LABELS_PATTERN, ::advance)
        await("the later request gets its own label manager") { managerOrNull(activity) !== abandoned }
        tickAndSave(activity, grace)
        awaitHostRoute(activity, NavRoutes.AI_TOOL_INFO, ::advance)
        // The labels are written off the main thread: give a wrong write the time to land.
        pumpFor(3_000)

        assertEquals(emptySet<String>(), labelsOf(target))
        assertNull("the ended visit is forgotten", listOrNull(activity))
    }

    /** Runs [block] with the application scope's work held until it completes the gate it is given. */
    private fun withHeldAppScope(block: (gate: kotlinx.coroutines.CompletableDeferred<Unit>) -> Unit) {
        val snapshot = net.bible.test.KoinFactorySnapshot.of<net.bible.sharedcore.platform.AppCoroutineScope>()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val held = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                gate.invokeOnCompletion { kotlinx.coroutines.Dispatchers.Default.dispatch(context, block) }
            }
        }
        org.koin.core.context.loadKoinModules(org.koin.dsl.module {
            single { net.bible.sharedcore.platform.AppCoroutineScope(kotlinx.coroutines.SupervisorJob() + held) }
        })
        try { block(gate) } finally { gate.complete(Unit); snapshot.restore() }
    }

    private fun deleteSelected(list: BookmarksController, target: BookmarkEntities.BaseBookmarkWithNotes) {
        list.enterSelection(target.id.toString())
        list.requestDelete()
        list.confirmDialog()
    }

    @Test fun aDeleteThatEndsAfterTheListWasLeftIsStillDone() {
        val kept = bookmark("Psalms 119:1")
        val deleted = bookmark("John 3:16")
        withHeldAppScope { gate ->
            val activity = readingHost()
            deleteSelected(openList(activity, kept, deleted), deleted)
            leaveListFromOutside(activity)
            assertTrue("the delete is still held", runBlocking { control.bibleBookmarkById(deleted.id) } != null)

            gate.complete(Unit)

            await("the bookmark is deleted") { runBlocking { control.bibleBookmarkById(deleted.id) } == null }
            assertNull(listOrNull(activity))
            openList(activity, kept)
        }
    }

    /** The new visit shows the result, and the user's selection there stays, but for the row that is gone. */
    @Test fun aDeleteThatEndsAfterTheListWasReopenedKeepsTheNewVisitsSelection() {
        val kept = bookmark("Psalms 119:1")
        val deleted = bookmark("John 3:16")
        withHeldAppScope { gate ->
            val activity = readingHost()
            deleteSelected(openList(activity, kept, deleted), deleted)
            leaveListFromOutside(activity)
            val reopened = openList(activity, kept, deleted)
            reopened.enterSelection(kept.id.toString())
            reopened.enterSelection(deleted.id.toString())

            gate.complete(Unit)

            assertSame(reopened, awaitRows(activity, kept))
            assertEquals(setOf(kept.id.toString()), reopened.selection.value)
        }
    }

    private fun leaveListFromOutside(activity: NavHostComposeActivity) {
        activity.runOnUiThread { nav(activity).popBackStack(NavRoutes.READING, inclusive = false) }
        awaitReadingGraph(activity, ::advance)
        repeat(40) { advance(); compose.waitForIdle() }
    }
}
