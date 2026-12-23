package net.bible.android.view.compose

import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.navigation.NavHostController
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.database.mydocument.MyDocument
import net.bible.android.database.mydocument.MyDocumentPage
import net.bible.android.view.activity.base.firstTime
import net.bible.android.view.activity.comingFromStartupActivity
import net.bible.android.view.activity.nav.NavHostComposeActivity
import net.bible.service.db.DatabaseContainer
import net.bible.service.sword.mydocument.MyDocumentBookManager
import net.bible.sharedcore.mydocuments.MyDocumentPagesController
import net.bible.sharedcore.mydocuments.MyDocumentsController
import net.bible.sharedcore.nav.NavRoutes
import net.bible.sharedui.app.ports.DocumentRef
import net.bible.sharedui.strings.Strings
import net.bible.test.ReadingFixtureOwners
import net.bible.test.awaitHostCondition
import net.bible.test.awaitHostRoute
import net.bible.test.awaitReadingGraph
import net.bible.test.closeReadingHostsBeforeReset
import net.bible.test.resetComposeUiDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory

/**
 * Issue #4364: the My Documents list opens inside the reading view's own graph, so one host serves many visits. Every
 * visit reads the documents again and starts without the last one's search and selection, while the pages editor on
 * top of the list and an Activity recreation still belong to the same visit. The bookmark list's twin is
 * [BookmarkListVisitTest].
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MyDocumentsListVisitTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val hosts = mutableListOf<ActivityController<NavHostComposeActivity>>()
    private var originalFirstTime = false
    private var originalStartup = false
    private val dao get() = DatabaseContainer.instance.myDocumentDb.myDocumentDao()

    @Before fun prepare() {
        originalFirstTime = firstTime
        originalStartup = comingFromStartupActivity
        firstTime = false
        comingFromStartupActivity = false
        resetComposeUiDispatcher()
    }

    @After fun cleanup() {
        closeReadingHostsBeforeReset(hosts, restoreBeforeReset = {
            firstTime = originalFirstTime
            comingFromStartupActivity = originalStartup
        })
    }

    private fun advance() { compose.mainClock.advanceTimeBy(32) }

    private fun await(what: String, ready: () -> Boolean) = awaitHostCondition(what, ::advance, timeoutMs = 20_000, ready = ready)

    /** Lets the crossfade finish: only then is the arm of a covered or popped entry disposed. */
    private fun finishTransition() = repeat(40) { advance(); compose.waitForIdle() }

    private fun readingHost(): NavHostComposeActivity = Robolectric.buildActivity(
        NavHostComposeActivity::class.java,
        NavHostComposeActivity.intentFor(ApplicationProvider.getApplicationContext(), NavRoutes.READING),
    ).also { hosts += it }.create().start().resume().visible().get().also { awaitReadingGraph(it, ::advance) }

    private fun field(owner: Any, name: String): Any? =
        owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)

    private fun nav(activity: NavHostComposeActivity) = field(activity, "navController") as NavHostController

    private fun listOrNull(activity: NavHostComposeActivity): MyDocumentsController? =
        field(activity.appHosts.myDocuments, "myDocumentsSession")?.let { field(it, "controller") as MyDocumentsController }

    private fun loadJob(activity: NavHostComposeActivity): Job =
        field(field(activity.appHosts.myDocuments, "myDocumentsSession")!!, "load") as Job

    private fun pagesOrNull(activity: NavHostComposeActivity): MyDocumentPagesController? =
        field(activity.appHosts.myDocuments, "myDocumentPagesSession")?.let { field(it, "controller") as MyDocumentPagesController }

    /** Opens the list as the menu does and waits until it shows [names] (and nothing else), in order. */
    private fun openList(activity: NavHostComposeActivity, vararg names: String): MyDocumentsController {
        activity.runOnUiThread { nav(activity).navigate(NavRoutes.myDocuments()) }
        awaitHostRoute(activity, NavRoutes.MY_DOCUMENTS_PATTERN, ::advance)
        return awaitNames(activity, *names)
    }

    private fun awaitNames(activity: NavHostComposeActivity, vararg names: String): MyDocumentsController {
        awaitHostCondition("the list shows exactly the current documents", ::advance, timeoutMs = 20_000, describe = {
            "expected=${names.toList()} shown=${listOrNull(activity)?.documents?.value?.map { it.name }}"
        }) { listOrNull(activity)?.documents?.value?.map { it.name } == names.toList() }
        return listOrNull(activity)!!
    }

    private fun leave(activity: NavHostComposeActivity) {
        activity.runOnUiThread { nav(activity).popBackStack(NavRoutes.READING, inclusive = false) }
        awaitReadingGraph(activity, ::advance)
    }

    private fun openPages(activity: NavHostComposeActivity, list: MyDocumentsController, name: String) {
        val id = list.documents.value.single { it.name == name }.id
        val route = NavRoutes.myDocumentPages(document(name).id.toString(), list.documents.value.single { it.id == id }.initials, name)
        activity.runOnUiThread { nav(activity).navigate(route) }
        awaitHostRoute(activity, NavRoutes.MY_DOCUMENT_PAGES_PATTERN, ::advance)
    }

    private fun recreate(activity: NavHostComposeActivity, route: String): NavHostComposeActivity {
        ReadingFixtureOwners.retain(activity)
        resetComposeUiDispatcher()
        return hosts.last().recreate().get().also {
            assertNotSame("must cross the actual Activity recreation boundary", activity, it)
            awaitHostRoute(it, route, ::advance)
        }
    }

    private fun insert(name: String, order: Int): MyDocument = runBlocking {
        MyDocument(name = name, initials = "MyDoc_${name.replace(" ", "")}", orderNumber = order).also { dao.insert(it) }
    }

    private fun document(name: String): MyDocument = runBlocking { dao.allDocuments().single { it.name == name } }

    @Test fun changesMadeElsewhereAreInTheNextVisit() {
        insert("Kept", 0)
        val renamed = insert("Before the rename", 1)
        val deleted = insert("Deleted", 2)
        val activity = readingHost()
        openList(activity, "Kept", "Before the rename", "Deleted")
        activity.onBackPressedDispatcher.onBackPressed()
        awaitReadingGraph(activity, ::advance)

        runBlocking {
            dao.updateDocuments(listOf(renamed.copy(name = "After the rename")))
            dao.delete(deleted)
        }
        insert("Created", 3)

        openList(activity, "Kept", "After the rename", "Created")
    }

    @Test fun aNewVisitStartsWithoutTheLastVisitsSearchAndSelection() {
        insert("Alpha", 0)
        insert("Beta", 1)
        val activity = readingHost()
        val old = openList(activity, "Alpha", "Beta")
        old.openSearch()
        old.setQuery("Beta")
        old.toggleSelect(old.documents.value.single().id)
        leave(activity)

        val fresh = openList(activity, "Alpha", "Beta")

        assertNotSame(old, fresh)
        assertEquals("", fresh.query.value)
        assertFalse(fresh.searchModeActive.value)
        assertEquals(emptySet<Long>(), fresh.selection.value)
    }

    /** The list's composition is gone while the pages editor is on top, but the visit goes on. */
    @Test fun theListKeepsItsStateUnderThePagesEditor() {
        insert("Alpha", 0)
        insert("Beta", 1)
        val activity = readingHost()
        val list = openList(activity, "Alpha", "Beta")
        list.openSearch()
        list.setQuery("Beta")
        openPages(activity, list, "Beta")
        finishTransition()

        assertSame(list, listOrNull(activity))
        activity.runOnUiThread { nav(activity).popBackStack() }
        awaitHostRoute(activity, NavRoutes.MY_DOCUMENTS_PATTERN, ::advance)
        finishTransition()

        assertSame("the same visit resumes", list, listOrNull(activity))
        assertEquals("Beta", list.query.value)
        assertTrue(list.searchModeActive.value)
    }

    /** A page picked in the editor goes through the list back to the reading view, and ends the visit. */
    @Test fun aPagePickedInTheEditorEndsTheVisit() {
        val document = insert("Alpha", 0)
        runBlocking {
            dao.insertPageWithContent(MyDocumentPage(documentId = document.id, title = "Page", pageKey = "p0", orderNumber = 0), "text")
        }
        val activity = readingHost()
        openPages(activity, openList(activity, "Alpha"), "Alpha")
        await("the pages load") { pagesOrNull(activity)?.pages?.value?.size == 1 }
        pagesOrNull(activity)!!.let { it.openPage(it.pages.value.single().id) }
        awaitReadingGraph(activity, ::advance)

        insert("Beta", 1)

        openList(activity, "Alpha", "Beta")
    }

    /** The unsaved edits of the visit are written as the list goes away, and the next visit reads them. */
    @Test fun anEditSavedByLeavingIsInTheNextVisit() {
        insert("Alpha", 0)
        insert("Beta", 1)
        val activity = readingHost()
        val old = openList(activity, "Alpha", "Beta")
        old.rename(old.documents.value.first().id, "Renamed")
        old.delete(old.documents.value.last().id)
        leave(activity)
        finishTransition()

        assertFalse(openList(activity, "Renamed").dirty.value)
        await("the edits reach the database") { runBlocking { dao.allDocuments() }.map { it.name } == listOf("Renamed") }
    }

    /** The old list writes its edits when its exit transition ends, which can be after the next one has loaded. */
    @Test fun anEditSavedAfterTheListWasReopenedShowsInTheNewVisit() {
        insert("Alpha", 0)
        val activity = readingHost()
        val old = openList(activity, "Alpha")
        leave(activity)
        val reopened = openList(activity, "Alpha")

        old.rename(old.documents.value.single().id, "Renamed")
        old.save()

        awaitNames(activity, "Renamed")
        assertSame(reopened, listOrNull(activity))
    }

    /** Creating a document runs in the application scope: it may end when another visit is open. */
    @Test fun aDocumentCreatedAfterTheListWasReopenedShowsInTheNewVisitAndKeepsItsSelection() {
        insert("Alpha", 0)
        insert("Beta", 1)
        val activity = readingHost()
        val gate = CompletableDeferred<Unit>()
        try {
            val old = openList(activity, "Alpha", "Beta")
            MyDocumentBookManager.launcher.launch("mydocument-create") { gate.await() }
            old.create("Gamma")
            leave(activity)
            val reopened = openList(activity, "Alpha", "Beta")
            reopened.toggleSelect(reopened.documents.value.last().id)

            gate.complete(Unit)

            awaitNames(activity, "Alpha", "Beta", "Gamma")
            assertSame(reopened, listOrNull(activity))
            assertEquals(listOf("Beta"), reopened.documents.value.filter { it.id in reopened.selection.value }.map { it.name })
        } finally { gate.complete(Unit) }
    }

    /** An open rename dialog names its row by the row's id: a reload that moves the rows must not move the ids. */
    @Test fun aReloadKeepsTheIdsOfTheRowsItMoves() {
        insert("Alpha", 0)
        insert("Beta", 1)
        val activity = readingHost()
        val old = openList(activity, "Alpha", "Beta")
        leave(activity)
        val reopened = openList(activity, "Alpha", "Beta")
        val betaId = reopened.documents.value.last().id

        old.moveItem(1, 0)
        old.save()

        awaitNames(activity, "Beta", "Alpha")
        assertEquals(betaId, reopened.documents.value.first().id)
        reopened.rename(betaId, "Gamma")
        reopened.save()
        await("the right document is renamed") { runBlocking { dao.allDocuments() }.map { it.initials to it.name } ==
            listOf("MyDoc_Beta" to "Gamma", "MyDoc_Alpha" to "Alpha") }
    }

    /** A dialog left open on a deleted document must not come to mean the next document that is created. */
    @Test fun aNewDocumentDoesNotTakeTheIdOfADeletedOne() {
        insert("Alpha", 0)
        insert("Beta", 1)
        val activity = readingHost()
        val old = openList(activity, "Alpha", "Beta")
        leave(activity)
        val reopened = openList(activity, "Alpha", "Beta")
        val betaId = reopened.documents.value.last().id
        old.delete(old.documents.value.last().id)
        old.save()
        awaitNames(activity, "Alpha")

        reopened.create("Gamma")

        awaitNames(activity, "Alpha", "Gamma")
        assertNotEquals(betaId, reopened.documents.value.last().id)
    }

    /** The name dialog is still drawn while the list fades out: confirming it there imports the picked files. */
    @Test fun anImportConfirmedAfterTheListWasLeftIsStillDone() {
        insert("Alpha", 0)
        val activity = readingHost()
        openList(activity, "Alpha")
        leave(activity)
        await("the visit has ended") { listOrNull(activity) == null }
        val file = File.createTempFile("page", ".md").apply { writeText("text"); deleteOnExit() }

        val host = activity.appHosts.myDocuments
        host.javaClass.getDeclaredMethod("importMyDocumentFromFiles", String::class.java, List::class.java)
            .apply { isAccessible = true }
            .invoke(host, "Imported", listOf(DocumentRef(file.toURI().toString())))

        await("the document is imported") { runBlocking { dao.allDocuments() }.map { it.name } == listOf("Alpha", "Imported") }
        openList(activity, "Alpha", "Imported")
    }

    /** The reload for an older visit's write can publish the new document before the import adds its row. */
    @Test fun anImportWhoseDocumentAReloadAlreadyShowsAddsNoSecondRow() {
        insert("Alpha", 0)
        val activity = readingHost()
        val old = openList(activity, "Alpha")
        leave(activity)
        val reopened = openList(activity, "Alpha")
        // "1-.md" leaves no title of its own, so the import asks for a page name after the document is inserted.
        val directory = createTempDirectory().toFile().apply { deleteOnExit() }
        val file = File(directory, "1-.md").apply { writeText("text"); deleteOnExit() }
        val inserted = CountDownLatch(1)
        val release = CountDownLatch(1)
        val host = activity.appHosts.myDocuments
        val stringsField = host.javaClass.getDeclaredField("strings").apply { isAccessible = true }
        val strings = stringsField.get(host) as Strings
        stringsField.set(host, Proxy.newProxyInstance(Strings::class.java.classLoader, arrayOf(Strings::class.java)) { _, method, args ->
            if (method.name == "newPageName") {
                inserted.countDown()
                release.await(60, TimeUnit.SECONDS)
            }
            method.invoke(strings, *(args ?: emptyArray()))
        })
        try {
            host.javaClass.getDeclaredMethod("importMyDocumentFromFiles", String::class.java, List::class.java)
                .apply { isAccessible = true }
                .invoke(host, "Imported", listOf(DocumentRef(file.toURI().toString())))
            await("the import has inserted the document") { inserted.count == 0L }

            old.rename(old.documents.value.single().id, "Renamed")
            old.save()
            awaitNames(activity, "Renamed", "Imported")
            release.countDown()

            val ended = CompletableDeferred<Unit>()
            MyDocumentBookManager.launcher.launch("mydocument-create") { ended.complete(Unit) }
            await("the import has ended") { ended.isCompleted }
            assertEquals(listOf("Renamed", "Imported"), reopened.documents.value.map { it.name })
        } finally { release.countDown() }
    }

    /** A row tapped while the list fades out must not open, in the next visit, the document with the same row id. */
    @Test fun aRowTappedOnAListThatIsFadingOutOpensNothing() {
        val alpha = insert("Alpha", 0)
        val activity = readingHost()
        openList(activity, "Alpha")
        finishTransition()
        compose.mainClock.autoAdvance = false
        activity.runOnUiThread { nav(activity).popBackStack() }
        advance()
        runBlocking { dao.updateDocuments(listOf(alpha.copy(name = "Omega"))) }
        activity.runOnUiThread { nav(activity).navigate(NavRoutes.myDocuments()) }
        advance()
        awaitHostCondition("the next visit has loaded", {}, timeoutMs = 20_000) {
            listOrNull(activity)?.documents?.value?.map { it.name } == listOf("Omega")
        }

        // The row's own click action, not a touch: what covers a fading list is not the subject here.
        compose.onNodeWithText("Alpha").performSemanticsAction(SemanticsActions.OnClick)
        compose.mainClock.autoAdvance = true
        finishTransition()

        assertEquals(NavRoutes.MY_DOCUMENTS_PATTERN, nav(activity).currentDestination?.route)
    }

    /** Row ids are per visit: an export asked for in one visit is of that visit's document. */
    @Test fun anExportAskedForByAnEarlierVisitExportsItsDocument() {
        val alpha = insert("Alpha", 0)
        insert("Beta", 1)
        val activity = readingHost()
        val old = openList(activity, "Alpha", "Beta")
        val alphaRow = old.documents.value.first().id
        leave(activity)
        runBlocking { dao.delete(alpha) }
        val reopened = openList(activity, "Beta")
        assertEquals("the same number names another document now", alphaRow, reopened.documents.value.single().id)

        activity.runOnUiThread { old.export(alphaRow) }

        val pending = field(activity.appHosts.myDocuments, "pendingExports")!!
        assertEquals(listOf(alpha.id.toString()), field(pending, "documentIds"))
    }

    /** A reload for the last visit's work must not throw away what the user is editing now. */
    @Test fun aDocumentCreatedAfterTheListWasReopenedDoesNotDiscardUnsavedEdits() {
        insert("Alpha", 0)
        val activity = readingHost()
        val gate = CompletableDeferred<Unit>()
        try {
            val old = openList(activity, "Alpha")
            MyDocumentBookManager.launcher.launch("mydocument-create") { gate.await() }
            old.create("Gamma")
            leave(activity)
            val reopened = openList(activity, "Alpha")
            reopened.rename(reopened.documents.value.single().id, "Edited")
            val firstLoad = loadJob(activity)

            gate.complete(Unit)
            await("the document is created") { runBlocking { dao.allDocuments() }.any { it.name == "Gamma" } }
            await("the reload has ended") { loadJob(activity).let { it !== firstLoad && it.isCompleted } }

            assertTrue(reopened.dirty.value)
            assertTrue("${reopened.documents.value}", reopened.documents.value.any { it.name == "Edited" })
        } finally { gate.complete(Unit) }
    }

    @Test fun recreationKeepsTheOpenVisitButNotTheOneAfterIt() {
        insert("Alpha", 0)
        insert("Beta", 1)
        val activity = readingHost()
        openList(activity, "Alpha", "Beta").apply {
            openSearch(); setQuery("Beta"); toggleSelect(documents.value.single().id)
        }

        val recreated = recreate(activity, NavRoutes.MY_DOCUMENTS_PATTERN)
        val restored = awaitNames(recreated, "Beta")
        assertEquals(1, restored.selection.value.size)
        leave(recreated)

        val fresh = openList(recreated, "Alpha", "Beta")
        assertEquals("the restored search belongs to the visit that ended", "", fresh.query.value)
        assertFalse(fresh.searchModeActive.value)
        assertEquals(emptySet<Long>(), fresh.selection.value)
    }

    @Test fun recreationUnderThePagesEditorKeepsTheVisit() {
        insert("Alpha", 0)
        insert("Beta", 1)
        val activity = readingHost()
        val list = openList(activity, "Alpha", "Beta")
        list.openSearch()
        list.setQuery("Beta")
        openPages(activity, list, "Beta")

        val recreated = recreate(activity, NavRoutes.MY_DOCUMENT_PAGES_PATTERN)
        // A second recreation saves again while the list has not been shown yet.
        val again = recreate(recreated, NavRoutes.MY_DOCUMENT_PAGES_PATTERN)
        again.runOnUiThread { nav(again).popBackStack() }
        awaitHostRoute(again, NavRoutes.MY_DOCUMENTS_PATTERN, ::advance)

        val restored = awaitNames(again, "Beta")
        assertEquals("Beta", restored.query.value)
        assertTrue(restored.searchModeActive.value)
    }

    /** The saved search names its visit: covered at the recreation and popped unseen, it is not given to the next. */
    @Test fun aSavedVisitPoppedBeforeItWasShownAgainIsNotGivenToTheNext() {
        insert("Alpha", 0)
        insert("Beta", 1)
        val activity = readingHost()
        val list = openList(activity, "Alpha", "Beta")
        list.openSearch()
        list.setQuery("Beta")
        openPages(activity, list, "Beta")

        val recreated = recreate(activity, NavRoutes.MY_DOCUMENT_PAGES_PATTERN)
        leave(recreated)

        assertEquals("", openList(recreated, "Alpha", "Beta").query.value)
    }
}
