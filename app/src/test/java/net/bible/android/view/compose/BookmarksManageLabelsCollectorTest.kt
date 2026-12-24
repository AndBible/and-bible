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
package net.bible.android.view.compose

import android.os.Looper
import androidx.navigation.NavHostController
import androidx.test.core.app.ApplicationProvider
import java.time.Duration
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.database.IdType
import net.bible.android.view.activity.base.firstTime
import net.bible.android.view.activity.bookmark.ManageLabelsContract
import net.bible.android.view.activity.nav.NavHostComposeActivity
import net.bible.sharedcore.nav.ManageLabelsResult
import net.bible.sharedcore.nav.NavRoutes
import net.bible.sharedui.nav.NavResultChannel
import net.bible.test.DatabaseResetter
import net.bible.test.resetComposeUiDispatcher
import org.junit.After
import org.koin.core.context.GlobalContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import net.bible.sharedui.app.bookmark.BookmarkHost

/**
 * CR-5 fix round 1. The bookmark list and the text-display-settings arm share `manageLabelsResults`,
 * and navigation-compose disposes whichever arm is NOT the resumed destination. An arm-local consume
 * gate therefore misses an answer the bookmark list asked for when the settings arm happens to be the
 * resumed destination when it arrives: the answer stays pending, and the next time the bookmark list
 * composes its effect applies that stale payload through `applyBookmarksManageLabelsResult`, whose
 * else branch writes `autoAssignLabels` into the workspace settings -- the write CR-5 exists to stop.
 *
 * The claim therefore has to be made by whoever asked, from a composition that outlives every
 * destination. This drives the REAL host's collector the way `InstallZipReturnHostTest` drives
 * `InstallZipHost.Overlays`: a focused test of the collector itself rather than two real arms in one
 * host, because putting the settings arm on the stack needs a workspace, a window and a settings
 * bundle that have nothing to do with who consumes the channel.
 *
 * The host starts on `backup/restore`, a destination with no label-manager consumer, and the answer is
 * delivered the way a popped label manager delivers it (`deliver` with a parent entry). Starting on
 * `bookmarks` would not do: the bookmark arm is composed there, which would put a second composition
 * next to the host-level collector under test. The only thing that can consume the answer here is the
 * host-level collector.
 *
 * The last two tests start from the REAL request paths (`requestManageLabels`, `requestAssignLabels`,
 * reached through the real `BookmarksController` that `bookmarksControllerFor` builds) rather than
 * writing the session flag by hand, so deleting `session.awaitingManageLabels = true` from either
 * path fails them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class BookmarksManageLabelsCollectorTest {

    private val controllers = mutableListOf<ActivityController<NavHostComposeActivity>>()

    @After
    fun tearDown() {
        controllers.forEach { it.close() }
        controllers.clear()
        DatabaseResetter.resetDatabase()
        // WindowControl is a Koin singleton, so the workspace settings one test wrote survive into
        // the next. Reset them, or "wrote nothing" reads the previous test's write.
        GlobalContext.get().get<net.bible.android.control.page.window.WindowControl>()
            .windowRepository.workspaceSettings.autoAssignLabels = emptySet()
    }

    private fun host(): NavHostComposeActivity {
        // The collector is a LaunchedEffect, so the destination must be COMPOSED, not only routed:
        // see resetComposeUiDispatcher for what an earlier host test leaves behind in the same JVM.
        resetComposeUiDispatcher()
        firstTime = false
        return Robolectric.buildActivity(
            NavHostComposeActivity::class.java,
            NavHostComposeActivity.intentFor(ApplicationProvider.getApplicationContext(), NavRoutes.BACKUP),
        ).also { controllers += it }.create().start().resume().visible().get()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))

    private fun navController(activity: NavHostComposeActivity): NavHostController {
        val field = NavHostComposeActivity::class.java.getDeclaredField("navController")
        field.isAccessible = true
        return field.get(activity) as NavHostController
    }

    private fun channel(activity: NavHostComposeActivity): NavResultChannel<ManageLabelsResult> {
        val field = NavHostComposeActivity::class.java.getDeclaredField("manageLabelsResults")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        return field.get(activity) as NavResultChannel<ManageLabelsResult>
    }

    /** The real `bookmarksControllerFor`, which is what opening the list does to seed the session. */
    private fun seedBookmarksSession(activity: NavHostComposeActivity) {
        val method = BookmarkHost::class.java.declaredMethods
            .single { it.name == "bookmarksControllerFor" }
        method.isAccessible = true
        method.invoke(activity.appHosts.bookmark, null, 0, { _: Any? -> }, { _: String -> })
    }

    private fun bookmarksSession(activity: NavHostComposeActivity): Any {
        // `by mutableStateOf`, so the value is reached through the property's getter, not a field.
        val pair = BookmarkHost::class.java.declaredMethods
            .single { it.name == "getBookmarksSession" }
            .apply { isAccessible = true }
            .invoke(activity.appHosts.bookmark) as Pair<*, *>?
        return requireNotNull(pair?.second) { "bookmarksControllerFor did not seed bookmarksSession" }
    }

    /**
     * `awaitingManageLabels` is `by mutableStateOf`. Its accessor methods are unreachable: the session
     * class is private, so the JVM refuses a reflective call on them even after `setAccessible`. The
     * generated delegate field is a `MutableState`, and writing it is exactly what the setter does.
     */
    private fun awaitingState(session: Any): androidx.compose.runtime.MutableState<Boolean> {
        val field = session.javaClass.declaredFields
            .single { it.name.startsWith("awaitingManageLabels") }
            .apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        return field.get(session) as androidx.compose.runtime.MutableState<Boolean>
    }

    private fun setAwaiting(session: Any, awaiting: Boolean) {
        awaitingState(session).value = awaiting
    }

    private fun isAwaiting(session: Any): Boolean = awaitingState(session).value

    /**
     * What a popped label manager does: publish into the channel and pop. Navigating to the label
     * manager first gives `deliver` a parent entry, so it takes the in-graph branch instead of
     * exiting the host. `publishForTest` is `internal` to `:sharedUi` and unreachable from `:app`.
     */
    private fun deliverAsTheLabelManagerWould(activity: NavHostComposeActivity, result: ManageLabelsResult) {
        val nav = navController(activity)
        nav.navigate(NavRoutes.manageLabels("""{"mode":"WORKSPACE"}"""))
        idle()
        channel(activity).deliver(nav, nav.currentBackStackEntry, result)
        idle()
    }

    /**
     * The workspace settings `applyBookmarksManageLabelsResult` writes. The activity is final and the
     * method is private, and `windowControl` is a `by inject()` delegate whose backing field a
     * plain-name lookup cannot see, so the write is observed through the Koin singleton the activity
     * itself injects -- the same object, since `singleOf(::WindowControl)` is the only provider.
     */
    private fun autoAssignLabels(): Set<IdType> =
        GlobalContext.get().get<net.bible.android.control.page.window.WindowControl>()
            .windowRepository.workspaceSettings.autoAssignLabels

    /** The real controller the list's own screen would drive, with a recording navigate lambda. */
    private fun realController(
        activity: NavHostComposeActivity,
        navigated: MutableList<String>,
    ): net.bible.sharedcore.bookmark.BookmarksController {
        val method = BookmarkHost::class.java.declaredMethods
            .single { it.name == "bookmarksControllerFor" }
        method.isAccessible = true
        return method.invoke(activity.appHosts.bookmark, null, 0, { _: Any? -> }, { payload: String -> navigated += payload })
            as net.bible.sharedcore.bookmark.BookmarksController
    }

    /** Idles the main looper until [condition] holds; `requestAssignLabels` hops through Dispatchers.IO. */
    private fun idleUntil(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos()
        while (!condition()) {
            check(System.nanoTime() < deadline) { "timed out waiting for $what" }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            Thread.sleep(20)
        }
    }

    /**
     * WORKSPACE mode through the real `requestManageLabels`: the controller's own `manageLabels()`
     * must arm the gate, so the collector applies the answer without any test-side flag.
     */
    @Test
    fun theRealManageLabelsRequestArmsTheCollector() {
        val activity = host()
        idle()
        val navigated = mutableListOf<String>()
        val controller = realController(activity, navigated)

        controller.manageLabels()
        idleUntil("requestManageLabels to navigate") { navigated.isNotEmpty() }
        assertTrue("requestManageLabels must arm the gate", isAwaiting(bookmarksSession(activity)))

        val marker = IdType()
        val payload = ManageLabelsContract.ManageLabelsData(
            mode = ManageLabelsContract.Mode.WORKSPACE,
            autoAssignLabels = mutableSetOf(marker),
        ).toJSON()
        deliverAsTheLabelManagerWould(activity, ManageLabelsResult(payload))

        assertEquals(null, channel(activity).pending.value)
        assertEquals(setOf(marker), autoAssignLabels())
    }

    /** A bookmark and a label in Room, and the list's rows loaded, as `requestAssignLabels` needs them. */
    private fun bookmarkAndLabel(): Pair<net.bible.android.database.bookmarks.BookmarkEntities.BaseBookmarkWithNotes,
        net.bible.android.database.bookmarks.BookmarkEntities.Label> {
        val control: net.bible.android.control.bookmark.BookmarkControl = GlobalContext.get().get()
        val bookmark = kotlinx.coroutines.runBlocking { control.addOrUpdateBibleBookmark(
            net.bible.android.database.bookmarks.BookmarkEntities.BibleBookmarkWithNotes(
                org.crosswire.jsword.passage.VerseRangeFactory.fromString(
                    org.crosswire.jsword.versification.system.Versifications.instance().getVersification("KJV"),
                    "Psalms 119:1",
                ),
                null, true, null,
            ),
            null,
        ) }
        val label = kotlinx.coroutines.runBlocking { control.insertOrUpdateLabel(
            net.bible.android.database.bookmarks.BookmarkEntities.Label(new = true).apply { name = "X" },
        ) }
        // `bookmarksByIds` resolves against what the list's `loadRows` loaded, as in production.
        val service: net.bible.android.view.activity.bookmark.BookmarksServiceImpl = GlobalContext.get().get()
        kotlinx.coroutines.runBlocking {
            service.loadRows(
                filterIndex = 0,
                sort = net.bible.sharedcore.bookmark.BookmarkSortMode.BIBLE_ORDER,
                search = null,
                showNotes = false,
            )
        }
        return bookmark to label
    }

    private fun labelsOf(bookmark: net.bible.android.database.bookmarks.BookmarkEntities.BaseBookmarkWithNotes): List<IdType> {
        val control: net.bible.android.control.bookmark.BookmarkControl = GlobalContext.get().get()
        return kotlinx.coroutines.runBlocking { control.labelsForBookmark(bookmark) }.map { it.id }
    }

    /**
     * Issue #4201, ASSIGN mode through the real `requestAssignLabels` (Dispatchers.IO, then Main): it opens
     * the assign SHEET, not the full-screen route, and the selected ids the sheet answers with end up on
     * the selected bookmark.
     */
    @Test
    fun theRealAssignLabelsRequestOpensTheSheetAndItsAnswerReachesTheBookmark() {
        val activity = host()
        idle()
        val (bookmark, label) = bookmarkAndLabel()
        val navigated = mutableListOf<String>()
        val controller = realController(activity, navigated)
        val sheets = activity.appHosts.bookmark.labelAssignSheets

        idleUntil("the list to load") { !controller.loading.value }
        controller.enterSelection(bookmark.id.toString())
        controller.assignSelected()
        idleUntil("requestAssignLabels to open the assign sheet") { sheets.current != null }
        assertTrue("the sheet replaces the full-screen route", navigated.isEmpty())
        assertTrue("the sheet answers directly, not through the channel", !isAwaiting(bookmarksSession(activity)))
        val request = sheets.current!!
        assertEquals(ManageLabelsContract.Mode.ASSIGN, ManageLabelsContract.ManageLabelsData.fromJSON(request.data).mode)

        val payload = ManageLabelsContract.ManageLabelsData(
            mode = ManageLabelsContract.Mode.ASSIGN,
            selectedLabels = mutableSetOf(label.id),
        ).toJSON()
        request.finish(net.bible.sharedui.app.bookmark.LabelAssignOutcome.Assigned(payload))

        // applyBookmarksManageLabelsResult writes on Dispatchers.IO.
        idleUntil("the assigned label to reach the bookmark") { labelsOf(bookmark) == listOf(label.id) }
        assertEquals(null, sheets.current)
    }

    /**
     * The request hops through Dispatchers.IO before it opens the sheet. A selection that changed meanwhile must
     * not get a sheet for the bookmarks it was asked about (issue #4365).
     */
    @Test
    fun anAssignRequestWhoseSelectionChangedOpensNoSheet() {
        val activity = host()
        idle()
        val (bookmark, _) = bookmarkAndLabel()
        val controller = realController(activity, mutableListOf())
        idleUntil("the list to load") { !controller.loading.value }
        controller.enterSelection(bookmark.id.toString())

        controller.assignSelected()
        // The Main looper is paused, so the request cannot have come back yet.
        controller.clearSelection()

        assertNoAssignSheet(activity)
    }

    /** The same with a filter change: the bookmark asked about has no labels, so it leaves the list. */
    @Test
    fun anAssignRequestOvertakenByAFilterChangeOpensNoSheet() {
        val activity = host()
        idle()
        val (bookmark, _) = bookmarkAndLabel()
        val controller = realController(activity, mutableListOf())
        idleUntil("the list to load") { !controller.loading.value }
        controller.enterSelection(bookmark.id.toString())
        val labelled = controller.filterLabels.value.indexOfFirst { it.displayName == "X" }
        assertTrue("fixture: the empty label is a filter", labelled >= 0)

        controller.assignSelected()
        controller.setFilter(labelled)

        assertNoAssignSheet(activity)
    }

    /**
     * A reload that keeps the selected row, still under way when the request comes back: the selection alone does not
     * show it, so `loading` is raised directly (a real load cannot be held here).
     */
    @Test
    fun anAssignRequestReturningDuringALoadOpensNoSheet() {
        val activity = host()
        idle()
        val (bookmark, _) = bookmarkAndLabel()
        val controller = realController(activity, mutableListOf())
        idleUntil("the list to load") { !controller.loading.value }
        controller.enterSelection(bookmark.id.toString())

        controller.assignSelected()
        setLoading(controller)

        assertNoAssignSheet(activity)
    }

    @Suppress("UNCHECKED_CAST")
    private fun setLoading(controller: net.bible.sharedcore.bookmark.BookmarksController) {
        val field = controller.javaClass.getDeclaredField("_loading").apply { isAccessible = true }
        (field.get(controller) as kotlinx.coroutines.flow.MutableStateFlow<Boolean>).value = true
    }

    /** Idles for long enough for the request to have opened its sheet, had it not been dropped. */
    private fun assertNoAssignSheet(activity: NavHostComposeActivity) {
        val end = System.nanoTime() + Duration.ofMillis(3000).toNanos()
        while (System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            Thread.sleep(20)
            assertEquals(null, activity.appHosts.bookmark.labelAssignSheets.current)
        }
    }

    /**
     * The sheet's "Edit labels": the full-screen ASSIGN list opens with the sheet's state, the gate is armed
     * as before, and the full screen's answer reaches the bookmark.
     */
    @Test
    fun editLabelsFromTheSheetOpensTheFullScreenWhoseAnswerReachesTheBookmark() {
        val activity = host()
        idle()
        val (bookmark, label) = bookmarkAndLabel()
        val navigated = mutableListOf<String>()
        val controller = realController(activity, navigated)
        val sheets = activity.appHosts.bookmark.labelAssignSheets

        idleUntil("the list to load") { !controller.loading.value }
        controller.enterSelection(bookmark.id.toString())
        controller.assignSelected()
        idleUntil("requestAssignLabels to open the assign sheet") { sheets.current != null }
        val sheetState = ManageLabelsContract.ManageLabelsData(
            mode = ManageLabelsContract.Mode.ASSIGN,
            selectedLabels = mutableSetOf(label.id),
        ).toJSON()
        sheets.current!!.finish(net.bible.sharedui.app.bookmark.LabelAssignOutcome.Expand(sheetState))
        idleUntil("the full-screen list to be requested") { navigated.isNotEmpty() }
        assertEquals(listOf(sheetState), navigated)
        assertTrue("the expanded request arms the gate", isAwaiting(bookmarksSession(activity)))

        deliverAsTheLabelManagerWould(activity, ManageLabelsResult(sheetState))

        assertEquals(null, channel(activity).pending.value)
        idleUntil("the assigned label to reach the bookmark") { labelsOf(bookmark) == listOf(label.id) }
    }

    /**
     * The answer the list asked for must be claimed and applied exactly once even though no bookmark
     * arm is composed to see it.
     */
    @Test
    fun anAnswerTheBookmarkListAskedForIsAppliedExactlyOnceWhileNoBookmarkArmIsComposed() {
        val activity = host()
        idle()
        seedBookmarksSession(activity)
        val session = bookmarksSession(activity)
        setAwaiting(session, true)
        assertTrue("fixture: nothing is auto-assigned yet", autoAssignLabels().isEmpty())

        val marker = IdType()
        val payload = ManageLabelsContract.ManageLabelsData(
            mode = ManageLabelsContract.Mode.WORKSPACE,
            autoAssignLabels = mutableSetOf(marker),
        ).toJSON()
        deliverAsTheLabelManagerWould(activity, ManageLabelsResult(payload))

        assertEquals("the claimed answer must leave the channel", null, channel(activity).pending.value)
        assertTrue("applying the answer clears the request", !isAwaiting(session))
        assertEquals("the answer is applied exactly once", setOf(marker), autoAssignLabels())

        // A second tick is a recomposition's worth of opportunity to apply again.
        idle()
        assertEquals("a recomposition must not re-apply a consumed answer", setOf(marker), autoAssignLabels())
        assertEquals(null, channel(activity).pending.value)
    }

    /**
     * A WORKSPACE-mode label manager has no business with the active window. It read it anyway (for a
     * STUDYPAD-only highlight), so composing it while the window repository could not answer
     * `activeWindow` (here: mid-load) threw in composition: the collector never ran and the answer stayed
     * pending. (This class's order-dependent full-suite failures had another cause: see
     * [aWorkspaceAnswerSurvivesTheFirstLoadOfTheWorkspace].)
     */
    @Test
    fun aWorkspaceAnswerIsAppliedWhileTheWindowRepositoryCannotNameAnActiveWindow() {
        val activity = host()
        idle()
        val windowControl: net.bible.android.control.page.window.WindowControl = GlobalContext.get().get()
        val previous = windowControl.windowRepository
        val midLoad = net.bible.android.control.page.window.WindowRepository(
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main),
        )
        net.bible.android.control.page.window.WindowRepository::class.java.getDeclaredField("loadingFromDb")
            .apply { isAccessible = true }.setBoolean(midLoad, true)
        windowControl.windowRepository = midLoad
        try {
            seedBookmarksSession(activity)
            setAwaiting(bookmarksSession(activity), true)
            val marker = IdType()
            val payload = ManageLabelsContract.ManageLabelsData(
                mode = ManageLabelsContract.Mode.WORKSPACE,
                autoAssignLabels = mutableSetOf(marker),
            ).toJSON()
            deliverAsTheLabelManagerWould(activity, ManageLabelsResult(payload))

            assertEquals("the claimed answer must leave the channel", null, channel(activity).pending.value)
            assertEquals(setOf(marker), midLoad.workspaceSettings.autoAssignLabels)
        } finally {
            windowControl.windowRepository = previous
        }
    }

    /**
     * Swaps an UNLOADED repository in as the shared one for [block], the state a host is in before anything
     * read `activeWindow`: `WindowControl`'s lazy fallback (a host that started off the reading route). The list's
     * own first load is awaited first, so nothing of the controller's is still on its way to the repository.
     */
    private fun withUnloadedRepository(
        controller: net.bible.sharedcore.bookmark.BookmarksController,
        block: (net.bible.android.control.page.window.WindowRepository) -> Unit,
    ) {
        idleUntil("the list's first load") { !controller.loading.value }
        val windowControl: net.bible.android.control.page.window.WindowControl = GlobalContext.get().get()
        val previous = windowControl.windowRepository
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main)
        val unloaded = net.bible.android.control.page.window.WindowRepository(scope)
        windowControl.windowRepository = unloaded
        try {
            assertTrue("fixture: the swapped-in repository is not loaded", !unloaded.initialized)
            block(unloaded)
        } finally {
            windowControl.windowRepository = previous
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }

    /**
     * The flake behind this class's order-dependent failures, made deterministic. A WORKSPACE answer written
     * into a repository that has not loaded its workspace yet went into the placeholder settings; the first
     * `activeWindow` read afterwards (in the suite: the list's own first `loadRows`, finishing its IO hop
     * just after the answer) loaded the workspace and replaced those settings wholesale, dropping the answer.
     */
    @Test
    fun aWorkspaceAnswerSurvivesTheFirstLoadOfTheWorkspace() {
        val activity = host()
        idle()
        val controller = realController(activity, mutableListOf())
        withUnloadedRepository(controller) { repository ->
            setAwaiting(bookmarksSession(activity), true)
            val marker = IdType()
            val payload = ManageLabelsContract.ManageLabelsData(
                mode = ManageLabelsContract.Mode.WORKSPACE,
                autoAssignLabels = mutableSetOf(marker),
            ).toJSON()
            deliverAsTheLabelManagerWould(activity, ManageLabelsResult(payload))
            assertEquals("the claimed answer must leave the channel", null, channel(activity).pending.value)

            repository.activeWindow // whatever reads it first loads the workspace
            assertEquals("the load must not drop the answer", setOf(marker), repository.workspaceSettings.autoAssignLabels)
        }
    }

    /**
     * The ASSIGN answer's workspace half (recent labels, auto-assign) for an assignment restored after process
     * death: the host is recreated on the lazy fallback, and the restored ids take the background branch. Its
     * writes into the placeholder settings were dropped by the first load the same way.
     */
    @Test
    fun aRestoredAssignAnswerKeepsItsWorkspaceSettingsAcrossTheFirstLoad() {
        val activity = host()
        idle()
        val control: net.bible.android.control.bookmark.BookmarkControl = GlobalContext.get().get()
        val bookmark = kotlinx.coroutines.runBlocking { control.addOrUpdateBibleBookmark(
            net.bible.android.database.bookmarks.BookmarkEntities.BibleBookmarkWithNotes(
                org.crosswire.jsword.passage.VerseRangeFactory.fromString(
                    org.crosswire.jsword.versification.system.Versifications.instance().getVersification("KJV"),
                    "Psalms 119:1",
                ),
                // Its own book: reading its text then does not reach for the active window's (which would load the
                // workspace before the answer's settings write, hiding the defect).
                null, true, org.crosswire.jsword.book.Books.installed().getBook("KJV") as org.crosswire.jsword.book.sword.SwordBook,
            ),
            null,
        ) }
        val label = kotlinx.coroutines.runBlocking { control.insertOrUpdateLabel(
            net.bible.android.database.bookmarks.BookmarkEntities.Label(new = true).apply { name = "X" },
        ) }
        val controller = realController(activity, mutableListOf())
        withUnloadedRepository(controller) { repository ->
            val session = bookmarksSession(activity)
            session.javaClass.getDeclaredField("restoredAssignIds").apply { isAccessible = true }
                .set(session, listOf(bookmark.id.toString()))
            setAwaiting(session, true)
            val marker = IdType()
            val payload = ManageLabelsContract.ManageLabelsData(
                mode = ManageLabelsContract.Mode.ASSIGN,
                selectedLabels = mutableSetOf(label.id),
                autoAssignLabels = mutableSetOf(marker),
            ).toJSON()
            deliverAsTheLabelManagerWould(activity, ManageLabelsResult(payload))
            idleUntil("the assigned label to reach the bookmark") {
                kotlinx.coroutines.runBlocking { control.labelsForBookmark(bookmark) }.map { it.id } == listOf(label.id)
            }
            // The workspace half follows the bookmark write; let it land.
            idleUntil("the workspace settings to be written") { repository.initialized || marker in repository.workspaceSettings.autoAssignLabels }
            idle()

            repository.activeWindow // whatever reads it first loads the workspace
            assertEquals("the load must not drop the answer", setOf(marker), repository.workspaceSettings.autoAssignLabels)
            assertTrue(
                "the assigned label is recent",
                repository.workspaceSettings.recentLabels.any { it.labelId == label.id },
            )
        }
    }

    /**
     * The other end of the same defect: the label manager is opened with the workspace's STORED settings, not
     * with the placeholder an unloaded repository holds.
     */
    @Test
    fun theManageLabelsRequestCarriesTheStoredWorkspaceSettings() {
        val activity = host()
        idle()
        val marker = IdType()
        val windowControl: net.bible.android.control.page.window.WindowControl = GlobalContext.get().get()
        windowControl.windowRepository.apply {
            activeWindow // loaded, so the save below writes the workspace
            workspaceSettings.autoAssignLabels = mutableSetOf(marker)
            saveIntoDb(stopSpeak = false)
        }
        val navigated = mutableListOf<String>()
        val controller = realController(activity, navigated)
        withUnloadedRepository(controller) {
            controller.manageLabels()
            idleUntil("requestManageLabels to navigate") { navigated.isNotEmpty() }
            val sent = ManageLabelsContract.ManageLabelsData.fromJSON(navigated.single())
            assertEquals(setOf(marker), sent.autoAssignLabels)
        }
    }

    /**
     * The other half of the ruling: an answer nobody asked for stays in the channel, for whoever did,
     * and writes nothing. This is what keeps
     * `aLabelAnswerTheBookmarkListDidNotAskForIsLeftInTheChannel` true once the graph arm no longer
     * consumes.
     */
    @Test
    fun anAnswerTheBookmarkListDidNotAskForIsLeftPending() {
        val activity = host()
        idle()
        seedBookmarksSession(activity)
        setAwaiting(bookmarksSession(activity), false)

        val marker = IdType()
        val payload = ManageLabelsContract.ManageLabelsData(
            mode = ManageLabelsContract.Mode.WORKSPACE,
            autoAssignLabels = mutableSetOf(marker),
        ).toJSON()
        deliverAsTheLabelManagerWould(activity, ManageLabelsResult(payload))

        assertEquals("an unrequested answer stays for whoever asked", payload, channel(activity).pending.value?.data)
        assertTrue("an unrequested answer writes nothing", autoAssignLabels().isEmpty())
    }
}
