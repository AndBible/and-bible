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

import android.content.Intent
import android.os.Looper
import androidx.activity.result.ActivityResult
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavHostController
import androidx.test.core.app.ApplicationProvider
import java.time.Duration
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.control.bookmark.BookmarkControl
import net.bible.android.control.page.window.Window
import net.bible.android.activity.R
import net.bible.android.database.mydocument.MyDocument
import net.bible.android.database.mydocument.MyDocumentContentType
import net.bible.android.database.mydocument.MyDocumentPage
import net.bible.android.platform.AndroidKeyChooserLauncher
import net.bible.android.view.activity.base.ActivityBase
import net.bible.android.view.activity.base.ErrorActivity
import net.bible.android.view.activity.base.firstTime
import net.bible.android.view.activity.nav.NavHostComposeActivity
import net.bible.service.common.CommonUtils
import net.bible.service.db.DatabaseContainer
import net.bible.service.download.FakeBookFactory
import net.bible.service.history.HistoryManager
import net.bible.service.history.IntentHistoryItem
import net.bible.service.sword.BookAndKey
import net.bible.service.sword.BookAndKeyList
import net.bible.service.sword.knowledgegraph.KnowledgeGraphBookKey
import net.bible.service.sword.knowledgegraph.KnowledgeGraphBookManager
import net.bible.service.sword.mydocument.MyDocumentBookManager
import net.bible.sharedcore.nav.BookmarkResult
import net.bible.sharedcore.nav.DocumentResult
import net.bible.sharedcore.nav.KeyChooserResult
import net.bible.sharedcore.nav.MyDocumentPagesResult
import net.bible.sharedcore.nav.MyDocumentsResult
import net.bible.sharedcore.nav.NavRoutes
import net.bible.sharedcore.nav.ReadingProgressResult
import net.bible.sharedlogic.knowledgegraph.KgKey
import net.bible.sharedui.nav.NavResultChannel
import net.bible.test.ReadingFixtureOwners
import net.bible.test.awaitHostRoute
import net.bible.test.awaitReadingGraph
import net.bible.test.closeReadingHostsBeforeReset
import net.bible.test.resetComposeUiDispatcher
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.versification.BibleBook
import org.crosswire.jsword.versification.system.Versifications
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/**
 * A key chooser that is open while the host is recreated (dark mode switched, a foldable folded): what is chosen
 * afterwards, or Back, must reach the window that asked. The chooser is always opened from the second of two windows,
 * because a recreated host starts with the first one active.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class ReadingChooserRecreationTest {
    /** Lets the host's own content recompose, see `ReadingChooserInGraphResultTest`. */
    @get:Rule val compose = createEmptyComposeRule()

    private val controllers = mutableListOf<ActivityController<NavHostComposeActivity>>()
    private val controller get() = controllers.single()
    private val activity get() = controller.get()
    private val alef = KgKey.Entity("person:alef")
    private val history: HistoryManager get() = GlobalContext.get().get()

    @After fun tearDown() {
        closeReadingHostsBeforeReset(controllers)
        MyDocumentBookManager.unregisterDocument(MY_DOCUMENT)
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        compose.waitForIdle()
    }

    private fun book(initials: String) = requireNotNull(Books.installed().getBook(initials)) { "$initials must be installed" }

    private fun psalm(chapter: Int) =
        Verse(Versifications.instance().getVersification("KJV"), BibleBook.PS, chapter, 1)

    /** A host with two windows at Psalm 1; the second one is active and returned. */
    private fun openHost(): Window {
        firstTime = false
        // Up front on this thread: two loads at once would both create them.
        GlobalContext.get().get<BookmarkControl>().apply { runBlocking { labelUnlabelled(); speakLabel(); paragraphBreakLabel() } }
        controllers += Robolectric.buildActivity(
            NavHostComposeActivity::class.java,
            NavHostComposeActivity.intentFor(ApplicationProvider.getApplicationContext(), NavRoutes.READING),
        ).create().start().resume().visible()
        awaitReadingGraph(activity) { compose.waitForIdle() }
        val repository = activity.hostWindowRepository
        val first = repository.activeWindow
        first.pageManager.setCurrentDocumentAndKey(book("KJV"), psalm(1))
        val second = repository.addNewWindow(first)
        repository.activeWindow = second
        idle()
        return second
    }

    private fun recreate() {
        val old = activity
        ReadingFixtureOwners.retain(old)
        resetComposeUiDispatcher()
        controller.recreate()
        assertNotSame(old, activity)
        idle()
    }

    private fun window(of: Window): Window = requireNotNull(activity.hostWindowRepository.getWindow(of.id))

    private fun documentOf(window: Window) = window.pageManager.currentPage.currentDocument?.initials

    private fun assertTheOtherWindowIsUntouched(asked: Window) {
        val other = activity.hostWindowRepository.windowList.single { it.id != asked.id }
        assertEquals("the answer went to a window that did not ask", "KJV", documentOf(other))
        assertEquals(psalm(1), other.pageManager.currentPage.singleKey)
    }

    private val navController: NavHostController
        get() = NavHostComposeActivity::class.java.getDeclaredField("navController")
            .apply { isAccessible = true }.get(activity) as NavHostController

    @Suppress("UNCHECKED_CAST")
    private fun <T> choose(channel: String, result: T) {
        val results = NavHostComposeActivity::class.java.getDeclaredField(channel)
            .apply { isAccessible = true }.get(activity) as NavResultChannel<T>
        results.deliver(navController, navController.currentBackStackEntry, result)
        idle()
        assertEquals(NavRoutes.READING, activity.currentRouteForTest())
    }

    private fun chooseAlef() =
        choose("keyChooserResults", KeyChooserResult(key = KnowledgeGraphBookKey(alef).getOsisRef(), book = KnowledgeGraphBookManager.INITIALS))

    private fun openKnowledgeGraphChooser(window: Window) {
        window.pageManager.setCurrentDocumentAndKey(KnowledgeGraphBookManager.book, KnowledgeGraphBookKey(KgKey.Start))
        idle()
        openChooser(window, NavRoutes.KNOWLEDGE_GRAPH_CHOOSER)
    }

    private fun openChooser(window: Window, route: String) {
        val host = activity
        AndroidKeyChooserLauncher { host }.startKeyChooser(window.pageManager.currentPage)
        awaitHostRoute(activity, route) { compose.waitForIdle() }
        idle()
    }

    private fun assertShowsAlef(window: Window) {
        assertEquals(KnowledgeGraphBookManager.INITIALS, documentOf(window))
        assertEquals(KnowledgeGraphBookKey(alef), window.pageManager.currentPage.key)
    }

    @Test fun anEntityChosenAfterTheRecreationOpensInTheWindowThatAsked() {
        val asked = openHost()
        openKnowledgeGraphChooser(asked)

        recreate()
        assertEquals("the chooser comes back", NavRoutes.KNOWLEDGE_GRAPH_CHOOSER, activity.currentRouteForTest())
        chooseAlef()

        assertShowsAlef(window(asked))
        assertTheOtherWindowIsUntouched(asked)
    }

    @Test fun theRequestSurvivesASecondRecreationAndIsSpentOnce() {
        val asked = openHost()
        openKnowledgeGraphChooser(asked)

        recreate()
        recreate()
        chooseAlef()
        assertShowsAlef(window(asked))

        // Nothing is open any more: a further recreation must not bring the request back.
        window(asked).pageManager.setCurrentDocumentAndKey(book("KJV"), psalm(23))
        idle()
        recreate()
        navController.navigate(NavRoutes.AI_TOOL_INFO)
        idle()
        chooseAlef()
        for (window in activity.hostWindowRepository.windowList) assertEquals("KJV", documentOf(window))
    }

    /** The dictionary's chooser is launched at STD_REQUEST_CODE, the knowledge graph's is awaited. */
    @Test fun aDictionaryWordChosenAfterTheRecreationOpensInTheWindowThatAsked() {
        val asked = openHost()
        val dictionary = book("StrongsGreek")
        val word = requireNotNull(dictionary.getGlobalKeyList().get(5))
        asked.pageManager.setCurrentDocument(dictionary) // without a key, so it opens its chooser
        awaitHostRoute(activity, NavRoutes.CHOOSE_DICTIONARY_WORD) { compose.waitForIdle() }

        recreate()
        choose("keyChooserResults", KeyChooserResult(key = word.getOsisRef(), book = "StrongsGreek"))

        assertEquals("StrongsGreek", documentOf(window(asked)))
        assertEquals(word.getOsisRef(), window(asked).pageManager.currentPage.key?.getOsisRef())
        assertTheOtherWindowIsUntouched(asked)
    }

    @Test fun aDocumentChosenForAGeneralBookPageAfterTheRecreationOpensInTheWindowThatAsked() {
        val asked = openHost()
        val multiDocument = GlobalContext.get().get<FakeBookFactory>().multiDocument
        asked.pageManager.setCurrentDocumentAndKey(multiDocument, BookAndKeyList().apply { addAll(BookAndKey(psalm(1), book("KJV"))) })
        val host = activity
        AndroidKeyChooserLauncher { host }.startKeyChooser(asked.pageManager.currentGeneralBook)
        awaitHostRoute(activity, NavRoutes.chooseDocument()) { compose.waitForIdle() }

        recreate()
        choose("documentResults", DocumentResult("ESV2011"))

        assertEquals("ESV2011", documentOf(window(asked)))
        assertTheOtherWindowIsUntouched(asked)
    }

    @Test fun backAfterTheRecreationGoesBackInTheWindowThatAskedWhenItHasNothingToShow() {
        val asked = openHost()
        asked.pageManager.setCurrentDocumentAndKey(book("KJV"), psalm(139))
        history.addHistoryItem(asked)
        asked.pageManager.setCurrentDocument(book("StrongsGreek"))
        awaitHostRoute(activity, NavRoutes.CHOOSE_DICTIONARY_WORD) { compose.waitForIdle() }
        assertNull(asked.pageManager.currentPage.key)

        recreate()
        navController.popBackStack()
        idle()

        assertFalse(activity.isFinishing)
        assertEquals(NavRoutes.READING, activity.currentRouteForTest())
        assertEquals("KJV", documentOf(window(asked)))
        assertEquals(psalm(139), window(asked).pageManager.currentPage.singleKey)
        assertTheOtherWindowIsUntouched(asked)
    }

    @Test fun backAfterTheRecreationLeavesAPageThatHasAKeyAndSpendsTheRequest() {
        val asked = openHost()
        openKnowledgeGraphChooser(asked)
        recreate()
        val before = history.getEntities(asked.id).size
        navController.popBackStack()
        idle()
        assertEquals("nothing was gone back to", before, history.getEntities(asked.id).size)

        window(asked).pageManager.setCurrentDocumentAndKey(book("KJV"), psalm(23))
        navController.navigate(NavRoutes.AI_TOOL_INFO)
        idle()
        chooseAlef()
        assertEquals("the request was answered by Back", "KJV", documentOf(window(asked)))
    }

    /** A sync can bring changes of the workspace while the chooser is open. */
    @Test fun theWindowThatAskedIsRememberedWhenTheWorkspaceIsLoadedAgain() {
        val asked = openHost()
        openKnowledgeGraphChooser(asked)
        recreate()
        val repository = activity.hostWindowRepository
        runBlocking { repository.loadFromDb(repository.id) }
        idle()
        assertNotEquals("fixture: another window is active", asked.id, repository.activeWindow.id)
        recreate()

        chooseAlef()

        assertShowsAlef(window(asked))
        assertTheOtherWindowIsUntouched(asked)
    }

    /** Opens a my document without a key in [window], and with it the list of its pages. */
    private fun openMyDocument(window: Window) {
        val document = MyDocument(name = "Recreation", initials = MY_DOCUMENT)
        val opened = runBlocking {
            val dao = DatabaseContainer.instance.myDocumentDb.myDocumentDao()
            dao.insert(document)
            dao.insertPageWithContent(
                MyDocumentPage(documentId = document.id, title = "Page", pageKey = "page", contentType = MyDocumentContentType.MARKDOWN, orderNumber = 0),
                "content",
            )
            MyDocumentBookManager.registerDocument(document)!!
        }
        window.pageManager.setCurrentDocument(opened)
        awaitHostRoute(activity, NavRoutes.MY_DOCUMENT_PAGES_PATTERN) { compose.waitForIdle() }
        idle()
        assertNull(window.pageManager.currentPage.key)
    }

    @Test fun aMyDocumentPageChosenAfterTheRecreationOpensInTheWindowThatAsked() {
        val asked = openHost()
        openMyDocument(asked)
        recreate()
        choose("myDocumentPagesResults", MyDocumentPagesResult.Selected(MY_DOCUMENT, "page"))
        assertEquals(MY_DOCUMENT, documentOf(window(asked)))
        assertEquals("page", window(asked).pageManager.currentPage.key?.getOsisRef())
        assertTheOtherWindowIsUntouched(asked)
    }

    /** The list of pages delivers a cancel when it is left, unlike the other choosers. */
    @Test fun aCancelDeliveredAfterTheRecreationGoesBackInTheWindowThatAskedWhenItHasNothingToShow() {
        val asked = openHost()
        asked.pageManager.setCurrentDocumentAndKey(book("KJV"), psalm(139))
        history.addHistoryItem(asked)
        openMyDocument(asked)

        recreate()
        choose("myDocumentPagesResults", MyDocumentPagesResult.Cancelled)

        assertEquals("KJV", documentOf(window(asked)))
        assertEquals(psalm(139), window(asked).pageManager.currentPage.singleKey)
        assertTheOtherWindowIsUntouched(asked)
    }

    /** The list of bookmarks is no key chooser, but is kept in the same way. It records itself in the history. */
    @Test fun aBookmarkChosenAfterTheRecreationOpensInTheWindowThatAskedAndIsInItsHistory() {
        val asked = openHost()
        activity.startActivityForResult(NavHostComposeActivity.intentFor(activity, NavRoutes.bookmarks()), ActivityBase.STD_REQUEST_CODE)
        awaitHostRoute(activity, NavRoutes.BOOKMARKS_PATTERN) { compose.waitForIdle() }
        recreate()
        fun lists(window: Window) = history.getHistory(window.id).count { it is IntentHistoryItem }

        choose("bookmarkResults", BookmarkResult(verse = "Ps.139.1", description = "Bookmarks", labelNo = 0, listPosition = 0))

        assertEquals(psalm(139), window(asked).pageManager.currentPage.singleKey)
        val other = activity.hostWindowRepository.windowList.single { it.id != asked.id }
        assertEquals(1, lists(window(asked)))
        assertEquals(0, lists(other))
    }

    /** The codes of awaited launches start again in the new host, so a restored one would be somebody else's. */
    @Test fun theAnswerDoesNotReachWhatTheNewHostAwaits() {
        val asked = openHost()
        openKnowledgeGraphChooser(asked)
        recreate()
        var other: ActivityResult? = null
        val host = activity
        val waiting = host.lifecycleScope.launch { other = host.awaitIntent(Intent(host, ErrorActivity::class.java)) }
        idle()
        assertNotEquals(null, shadowOf(host).nextStartedActivityForResult)

        chooseAlef()

        assertTrue("the answer was spent on another request", waiting.isActive)
        assertNull(other)
        assertShowsAlef(window(asked))
        waiting.cancel()
    }

    /** "Switch document" in the list of pages: the list of documents takes over the request. */
    private fun switchDocument() {
        compose.onNodeWithContentDescription(activity.getString(R.string.my_documents_switch_document)).performClick()
        awaitHostRoute(activity, NavRoutes.MY_DOCUMENTS_PATTERN) { compose.waitForIdle() }
        idle()
    }

    @Test fun aDocumentSwitchedToAfterTheRecreationOpensInTheWindowThatAsked() {
        val asked = openHost()
        openMyDocument(asked)
        recreate()
        switchDocument()
        choose("myDocumentsResults", MyDocumentsResult.Selected(MY_DOCUMENT, "page"))
        assertEquals(MY_DOCUMENT, documentOf(window(asked)))
        assertEquals("page", window(asked).pageManager.currentPage.key?.getOsisRef())
        assertTheOtherWindowIsUntouched(asked)
    }

    @Test fun aSwitchOfDocumentCancelledAfterTheRecreationGoesBackInTheWindowThatAsked() {
        val asked = openHost()
        asked.pageManager.setCurrentDocumentAndKey(book("KJV"), psalm(139))
        history.addHistoryItem(asked)
        openMyDocument(asked)
        recreate()
        switchDocument()
        choose("myDocumentsResults", MyDocumentsResult.Cancelled)
        assertEquals("KJV", documentOf(window(asked)))
        assertEquals(psalm(139), window(asked).pageManager.currentPage.singleKey)
        assertTheOtherWindowIsUntouched(asked)
    }

    /**
     * System Back leaves the list of pages without an answer, so its request is still there after a recreation. A switch of
     * document that did not begin there must not answer it: that made the window that had asked the active one.
     */
    @Test fun aDocumentSwitchedToFromTheMenuOpensInTheActiveWindowWhenAListOfPagesWasLeftBefore() {
        val left = openHost()
        openMyDocument(left)
        activity.onBackPressedDispatcher.onBackPressed()
        idle()
        assertEquals(NavRoutes.READING, activity.currentRouteForTest())
        recreate()
        val active = activity.hostWindowRepository.activeWindow
        assertNotEquals("fixture: another window is active", left.id, active.id)

        launch(NavRoutes.myDocuments(), NavRoutes.MY_DOCUMENTS_PATTERN)
        navController.navigate(NavRoutes.myDocumentPages("1", MY_DOCUMENT, "Recreation"))
        awaitHostRoute(activity, NavRoutes.MY_DOCUMENT_PAGES_PATTERN) { compose.waitForIdle() }
        idle()
        switchDocument()
        assertEquals("the switch answered the old request", active.id, activity.hostWindowRepository.activeWindow.id)
        choose("myDocumentsResults", MyDocumentsResult.Selected(MY_DOCUMENT, "page"))

        assertEquals(active.id, activity.hostWindowRepository.activeWindow.id)
        assertEquals(MY_DOCUMENT, documentOf(active))
        assertEquals("page", active.pageManager.currentPage.key?.getOsisRef())
        assertNull("the window of the old request is as it was", window(left).pageManager.currentPage.key)
    }

    private fun launch(route: String, pattern: String) {
        activity.startActivityForResult(NavHostComposeActivity.intentFor(activity, route), ActivityBase.STD_REQUEST_CODE)
        awaitHostRoute(activity, pattern) { compose.waitForIdle() }
        idle()
    }

    private fun bookmarkLists(window: Window) = history.getHistory(window.id).count { it is IntentHistoryItem }

    private fun chooseBookmark() =
        choose("bookmarkResults", BookmarkResult(verse = "Ps.139.1", description = "Bookmarks", labelNo = 0, listPosition = 0))

    private fun closeTheWindow(asked: Window): Window {
        activity.hostWindowRepository.close(window(asked))
        idle()
        return activity.hostWindowRepository.windowList.single()
    }

    /** Any window can show a bookmark: with the one that asked gone, the active one does, and has the list in its history. */
    @Test fun aBookmarkChosenAfterTheWindowThatAskedWasClosedOpensInTheActiveWindow() {
        val asked = openHost()
        launch(NavRoutes.bookmarks(), NavRoutes.BOOKMARKS_PATTERN)
        recreate()
        val left = closeTheWindow(asked)
        chooseBookmark()
        assertEquals(psalm(139), left.pageManager.currentPage.singleKey)
        assertEquals(1, bookmarkLists(left))
    }

    @Test fun aReadingProgressChapterChosenAfterTheWindowThatAskedWasClosedOpensInTheActiveWindow() {
        val asked = openHost()
        launch(NavRoutes.readingProgress(0), NavRoutes.READING_PROGRESS_PATTERN)
        recreate()
        val left = closeTheWindow(asked)
        choose("readingProgressResults", ReadingProgressResult.Chapter("PS", 139))
        assertEquals(psalm(139), left.pageManager.currentPage.singleKey)
    }

    @Test fun aMyDocumentChosenAfterTheWindowThatAskedWasClosedOpensInTheActiveWindow() {
        val asked = openHost()
        openMyDocument(asked)
        recreate()
        switchDocument()
        val left = closeTheWindow(asked)
        choose("myDocumentsResults", MyDocumentsResult.Selected(MY_DOCUMENT, "page"))
        assertEquals(MY_DOCUMENT, documentOf(left))
    }

    /** A key is chosen for the page of one window, so nothing opens in another. */
    @Test fun anEntityChosenAfterTheWindowThatAskedWasClosedOpensNowhere() {
        val asked = openHost()
        openKnowledgeGraphChooser(asked)
        recreate()
        val left = closeTheWindow(asked)
        chooseAlef()
        assertEquals("KJV", documentOf(left))
        assertEquals(psalm(1), left.pageManager.currentPage.singleKey)
    }

    private fun assertABookmarkOfAHiddenWindowOpensInTheActiveOne(isRecreated: Boolean) {
        val asked = openHost()
        launch(NavRoutes.bookmarks(), NavRoutes.BOOKMARKS_PATTERN)
        if (isRecreated) recreate()
        activity.hostWindowRepository.minimise(window(asked))
        idle()
        val other = activity.hostWindowRepository.windowList.single { it.id != asked.id }
        chooseBookmark()
        assertEquals(other.id, activity.hostWindowRepository.activeWindow.id)
        assertEquals(psalm(139), other.pageManager.currentPage.singleKey)
        assertEquals(1, bookmarkLists(other))
        assertEquals(psalm(1), window(asked).pageManager.currentPage.singleKey)
        assertEquals(0, bookmarkLists(window(asked)))
    }

    @Test fun aBookmarkChosenAfterTheWindowThatAskedWasHiddenOpensInTheActiveWindow() =
        assertABookmarkOfAHiddenWindowOpensInTheActiveOne(isRecreated = false)

    @Test fun aBookmarkChosenAfterTheRecreationAndAHiddenWindowThatAskedOpensInTheActiveWindow() =
        assertABookmarkOfAHiddenWindowOpensInTheActiveOne(isRecreated = true)

    /** A key goes to the page it was chosen for, also when that is not on screen. */
    @Test fun anEntityChosenAfterTheWindowThatAskedWasHiddenOpensInThatWindow() {
        val asked = openHost()
        openKnowledgeGraphChooser(asked)
        recreate()
        activity.hostWindowRepository.minimise(window(asked))
        idle()
        chooseAlef()
        assertShowsAlef(window(asked))
        assertTheOtherWindowIsUntouched(asked)
    }

    private companion object {
        const val MY_DOCUMENT = "MyDoc_recreation"
    }
}
