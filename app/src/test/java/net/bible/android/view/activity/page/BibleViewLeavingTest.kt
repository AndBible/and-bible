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

package net.bible.android.view.activity.page

import android.widget.FrameLayout
import android.os.Looper
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.bible.android.control.bookmark.BookmarkControl
import net.bible.android.database.bookmarks.BookmarkEntities.BibleBookmarkWithNotes
import net.bible.service.db.DatabaseContainer
import net.bible.sharedui.reading.session.LeavingPages
import org.crosswire.jsword.passage.VerseRangeFactory
import org.crosswire.jsword.versification.system.Versifications
import java.time.Duration
import android.webkit.RenderProcessGoneDetail
import androidx.lifecycle.lifecycleScope
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.cancel
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.control.page.window.Window
import net.bible.android.control.page.window.WindowRepository
import net.bible.android.view.activity.base.CurrentActivityHolder
import net.bible.android.view.activity.nav.NavHostComposeActivity
import net.bible.android.view.activity.page.screen.ComposeReadingViewHost
import net.bible.service.common.CommonUtils
import net.bible.sharedcore.nav.NavRoutes
import net.bible.test.DatabaseResetter
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.mockito.Mockito.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * #4423: a view that a workspace switch leaves over is destroyed only when its page has saved the note editors open in
 * it. Robolectric runs no page: the test plays the page's part (its save through the real bridge, its answer).
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [35]) // note writes use UPSERT, which SDK 33's SQLite lacks
class BibleViewLeavingTest {
    private lateinit var repository: WindowRepository
    private lateinit var activity: NavHostComposeActivity
    private val hostControllers = mutableListOf<org.robolectric.android.controller.ActivityController<NavHostComposeActivity>>()
    private lateinit var readingHost: ComposeReadingViewHost
    private lateinit var window: Window
    private lateinit var factory: BibleViewFactory
    private lateinit var parent: FrameLayout

    @Before fun setup() {
        repository = net.bible.test.testWindowRepository()
        CommonUtils.windowControl.windowRepository = repository
        repository.initializeAtEdge()
        // A real reading-host graph, never .create()d: no Compose rendering or first-run UI.
        activity = Robolectric.buildActivity(
            NavHostComposeActivity::class.java,
            NavHostComposeActivity.intentFor(ApplicationProvider.getApplicationContext(), NavRoutes.READING),
        ).also(hostControllers::add).get()
        activity.readingAppBootstrap.windowRepository = repository
        activity.setNewHistoryTraversal(GlobalContext.get().get())
        CurrentActivityHolder.activate(activity)
        readingHost = net.bible.test.fixtureReadingHost(activity)
        activity.composeReadingViewHost = readingHost
        window = repository.activeWindow
        factory = activity.readingCommands.bibleViewFactory
        parent = FrameLayout(activity)
    }

    @After fun cleanup() {
        if (::parent.isInitialized) parent.removeAllViews()
        if (::factory.isInitialized) factory.clear()
        if (::activity.isInitialized) {
            activity.lifecycleScope.cancel()
            CurrentActivityHolder.deactivate(activity)
        }
        net.bible.test.closeReadingHostsBeforeReset(hostControllers)
    }

    private fun leftOver(ready: Boolean = true): BibleView {
        val view = factory.getOrCreateBibleView(window)
        parent.addView(view)
        if (ready) view.jsChannel.markClientReady()
        factory.retireForReuse()
        factory.releaseSpares()
        return view
    }

    private fun destroyed(view: BibleView) = shadowOf(view).wasDestroyCalled()
    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun answer(view: BibleView) = shadowOf(view).lastEvaluatedJavascriptCallback.onReceiveValue("true")
    private fun post(view: BibleView, method: String, args: String) =
        view.androidBridgeEndpoint!!.postMessage("""{"method":"$method","args":[$args],"documentGeneration":0}""")

    @Test fun aLeftOverPageSavesItsNoteBeforeItIsDestroyed() {
        val control: BookmarkControl = GlobalContext.get().get()
        val bookmark = runBlocking {
            control.addOrUpdateBibleBookmark(BibleBookmarkWithNotes(
                VerseRangeFactory.fromString(Versifications.instance().getVersification("KJV"), "Ps 119:1"), null, true, null,
            ))
        }
        val view = leftOver()
        assertNull("it leaves the screen at once", view.parent)
        assertEquals(LeavingPages.SAVE_JS, shadowOf(view).lastEvaluatedJavascript)
        assertFalse("it waits for the page", destroyed(view))
        val next = factory.getOrCreateBibleView(window) // the same window, shown again meanwhile

        post(view, "saveBookmarkNote", "\"${bookmark.id}\",\"last word\",null,null")
        answer(view)
        idle()

        assertTrue(destroyed(view))
        assertFalse(destroyed(next))
        assertSame(next, window.bibleView)
        val dao = DatabaseContainer.instance.bookmarkDb.bookmarkDao()
        runBlocking { withTimeout(10_000) { while (dao.bibleBookmarkById(bookmark.id)?.notes != "last word") delay(20) } }
    }

    /** Two tests of one JVM save: the write queue of the first one's application must not be left to the second. */
    @Test fun aLeftOverPageSavesItsNoteInASecondTestToo() = aLeftOverPageSavesItsNoteBeforeItIsDestroyed()

    @Test fun aLeavingPageChangesNothingButItsNotes() {
        val view = leftOver()
        val modal = view.session.modalOpen
        post(view, "reportModalState", "true")
        post(view, "setEditing", "true")
        assertEquals(modal, view.session.modalOpen)
        assertFalse(view.session.editingTextInJs)
    }

    @Test fun aHungPageIsDestroyedAfterTheTimeout() {
        val view = leftOver()
        idle(LeavingPages.TIMEOUT_MS - 100)
        assertFalse(destroyed(view))
        idle(200)
        assertTrue(destroyed(view))
    }

    @Test fun aPageThatHasNotStartedIsDestroyedAtOnce() = assertTrue(destroyed(leftOver(ready = false)))

    @Test fun theDeathOfALeavingPageIsNotRecovered() = dieLeaving(answered = false)

    @Test fun theDeathOfAPageThatHasJustAnsweredIsNotRecovered() = dieLeaving(answered = true)

    private fun dieLeaving(answered: Boolean) {
        val view = leftOver()
        val generation = readingHost.generationForTest.state.value
        val loads = window.contentLoadGeneration
        if (answered) answer(view)
        assertTrue(view.webViewClient.onRenderProcessGone(view, mock(RenderProcessGoneDetail::class.java)))
        idle()
        assertTrue(destroyed(view))
        assertEquals(generation, readingHost.generationForTest.state.value)
        assertEquals(loads, window.contentLoadGeneration)
    }

    /** The Activity goes away or the database was replaced: nothing may outlive it, and no save may come any more. */
    @Test fun clearDestroysEveryViewAtOnce() {
        val leaving = leftOver()
        val parked = factory.getOrCreateBibleView(window).also { it.jsChannel.markClientReady() }
        factory.retireForReuse()
        factory.clear()
        for (view in listOf(leaving, parked)) assertTrue(destroyed(view))
        assertNotEquals("the parked page is not asked", LeavingPages.SAVE_JS, shadowOf(parked).lastEvaluatedJavascript)
    }
}
