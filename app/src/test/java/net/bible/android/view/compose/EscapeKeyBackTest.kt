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

import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ApplicationProvider
import net.bible.android.TestBibleApplication
import net.bible.android.view.activity.base.firstTime
import net.bible.android.view.activity.nav.NavHostComposeActivity
import net.bible.android.view.activity.page.androidBibleView
import net.bible.service.common.CommonUtils
import net.bible.service.history.HistoryManager
import net.bible.sharedcore.nav.NavRoutes
import net.bible.sharedcore.reading.ReadingViewVisibility
import net.bible.test.resetComposeUiDispatcher
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.versification.BibleBook
import org.crosswire.jsword.versification.system.Versifications
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Issue #4196 on Android: a hardware Esc closes the reading view's layers (find mode here) as Back does. Android 16's
 * `Generic.kcm` maps ESCAPE to nothing (older releases sent a fallback BACK when the app left Esc unhandled), so the host
 * answers an Esc that no view consumed itself.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class)
class EscapeKeyBackTest {
    @get:org.junit.Rule
    val compose = createEmptyComposeRule()

    private val hostControllers = mutableListOf<ActivityController<NavHostComposeActivity>>()

    private fun host(): NavHostComposeActivity {
        firstTime = false
        resetComposeUiDispatcher()
        val activity = Robolectric.buildActivity(
            NavHostComposeActivity::class.java,
            NavHostComposeActivity.intentFor(ApplicationProvider.getApplicationContext(), NavRoutes.READING),
        ).also { hostControllers += it }.setup().get()
        net.bible.test.awaitReadingGraph(activity) { compose.waitForIdle() }
        if (activity.composeReadingViewHost == null) {
            activity.composeReadingViewHost = net.bible.test.fixtureReadingHost(activity)
        }
        return activity
    }

    @Before fun readingViewIsWhatTheUserSees() = ReadingViewVisibility.setVisible(true)

    @After fun closeHosts() {
        net.bible.test.closeReadingHostsBeforeReset(hostControllers)
        ReadingViewVisibility.setVisible(false)
    }

    private fun NavHostComposeActivity.searchModeActive() =
        composeReadingViewHost!!.searchController.searchModeActive.value

    private fun NavHostComposeActivity.openFind() {
        assertTrue(readingCommands.composeSearchIfHosted(), "sanity: find opens")
        compose.waitForIdle()
        assertTrue(searchModeActive(), "sanity: find mode is on")
    }

    /** One hardware Esc press through the Activity's key dispatch, as the input dispatcher delivers it. */
    private fun NavHostComposeActivity.pressEscape(metaState: Int = 0): Boolean {
        val down = dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE, 0, metaState))
        val up = dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ESCAPE, 0, metaState))
        compose.waitForIdle()
        return down && up
    }

    @Test
    fun escapeClosesTheSearchSheetThenFindMode() {
        val activity = host()
        val search = activity.composeReadingViewHost!!.searchController
        activity.composeReadingViewHost!!.openSearch("light")
        compose.waitForIdle()
        assertTrue(search.searchModeActive.value, "sanity: find mode is on")
        assertTrue(search.sheetVisible.value, "sanity: its sheet is up")

        assertTrue(activity.pressEscape(), "the host answers an Esc no view consumed")
        assertFalse(search.sheetVisible.value, "the first Esc closes the sheet")
        assertTrue(search.searchModeActive.value, "and only the sheet")

        activity.pressEscape()
        assertFalse(search.searchModeActive.value, "the second Esc closes find mode, as Back does")
    }

    @Test
    fun escapeOnPlainReadingNeitherWarnsNorExits() {
        val activity = host()
        ShadowToast.reset()

        activity.pressEscape()
        activity.pressEscape()

        assertFalse(activity.isFinishing, "Esc must never exit the app from the plain Bible text")
        assertNull(ShadowToast.getLatestToast(), "nor show Back's 'press again to exit' warning")

        // Control: Back through the same dispatcher does warn here, so the Esc above really reached the chain's end.
        activity.onBackPressedDispatcher.onBackPressed()
        assertNotNull(ShadowToast.getLatestToast(), "control: Back warns on plain reading")
    }

    /**
     * A screen the host was started on, with nothing below it: Back finishes the Activity (the platform default), Esc
     * must not. The press goes through that destination's own pass-through handling to the end of the dispatcher.
     */
    @Test
    fun escapeOnANonReadingStartScreenDoesNotExit() {
        firstTime = false
        resetComposeUiDispatcher()
        val controller = Robolectric.buildActivity(
            NavHostComposeActivity::class.java,
            NavHostComposeActivity.intentFor(ApplicationProvider.getApplicationContext(), NavRoutes.HELP),
        ).also { hostControllers += it }.setup()
        val activity = controller.get()
        compose.waitForIdle()

        activity.pressEscape()
        assertFalse(activity.isFinishing, "Esc must not finish the host from its start screen")

        activity.onBackPressedDispatcher.onBackPressed()
        assertTrue(activity.isFinishing, "control: Back does finish it there")
    }

    @Test
    fun escapeWithAModifierIsNotBack() {
        val activity = host()
        activity.openFind()

        activity.pressEscape(KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON)
        activity.pressEscape(KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)

        assertTrue(activity.searchModeActive(), "Alt+Esc / Ctrl+Esc are the platform's HOME / MENU fallbacks, not Back")
    }

    /**
     * A view that uses Esc itself (the note editors in the BibleView, a Compose field) consumes it in the view tree;
     * the host must not also go back for it. Only the unconsumed key reaches the Activity's `onKeyDown`/`onKeyUp`.
     */
    @Test
    fun escapeConsumedByTheFocusedViewIsNotAlsoBack() {
        val activity = host()
        activity.openFind()
        val consumed = mutableListOf<Int>()
        val focused = View(activity).apply {
            isFocusable = true
            setOnKeyListener { _, _, event -> consumed += event.action; true }
        }
        activity.addContentView(focused, ViewGroup.LayoutParams(10, 10))
        // Key dispatch only descends into laid-out (bounded) views.
        activity.window.decorView.apply {
            measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
            )
            layout(0, 0, 1080, 1920)
        }
        assertTrue(focused.requestFocus(), "sanity: stand-in holds focus")

        activity.pressEscape()

        assertTrue(consumed.isNotEmpty(), "sanity: the focused view received the Esc")
        assertTrue(activity.searchModeActive(), "a consumed Esc is not a second Back")
    }

    private fun historyDepth(): Int =
        GlobalContext.get().get<HistoryManager>().getEntities(CommonUtils.windowControl.activeWindow.id).size

    /** Two reading positions in the host's own window, as `ReadingHostBackChainTest.pushTwoReadingPositions` does. */
    private fun pushTwoReadingPositions() {
        val kjv = requireNotNull(Books.installed().getBook("KJV")) { "KJV test module must be installed" }
        val versification = Versifications.instance().getVersification("KJV")
        val manager = GlobalContext.get().get<HistoryManager>()
        val window = CommonUtils.windowControl.activeWindow
        window.pageManager.currentBible.setCurrentDocumentAndKey(kjv, Verse(versification, BibleBook.PS, 139, 2))
        manager.addHistoryItem(window)
        window.pageManager.currentBible.setCurrentDocumentAndKey(kjv, Verse(versification, BibleBook.PS, 23, 1))
        manager.addHistoryItem(window)
    }

    /**
     * Issue #4203: after a tap in the Bible text the WebView holds the focus and consumes the key, so the host's key
     * handling never runs; the page reports the Esc it did not use through `androidEscape`. That report is Esc-Back.
     */
    @Test
    fun anEscapeReportedByThePageClosesFindLikeTheKey() {
        val activity = host()
        activity.composeReadingViewHost!!.openSearch("light")
        compose.waitForIdle()
        assertTrue(activity.searchModeActive(), "sanity: find mode is on")
        val endpoint = net.bible.android.view.activity.page.ReadingEscapeEndpoint({ activity }, runOnMain = { it() })

        endpoint.escape() // closes the search sheet first, as the key does
        compose.waitForIdle()
        endpoint.escape()
        compose.waitForIdle()

        assertFalse(activity.searchModeActive(), "a page-reported Esc closes find")
        assertFalse(activity.isFinishing)
    }

    @Test
    fun aPageReportedEscapeOnPlainReadingNeitherWarnsNorExits() {
        val activity = host()
        ShadowToast.reset()
        val endpoint = net.bible.android.view.activity.page.ReadingEscapeEndpoint({ activity }, runOnMain = { it() })

        endpoint.escape()
        endpoint.escape()

        assertFalse(activity.isFinishing)
        assertNull(ShadowToast.getLatestToast(), "no 'press again to exit' warning")
    }

    @Test
    fun aPageReportedEscapeWithNoHostIsHarmless() {
        net.bible.android.view.activity.page.ReadingEscapeEndpoint({ null }, runOnMain = { it() }).escape()
    }

    /** Back walks the reading history on plain reading; Esc only closes layers, like desktop's Esc. */
    @Test
    fun escapeDoesNotWalkTheReadingHistory() {
        val activity = host()
        pushTwoReadingPositions()
        val depth = historyDepth()
        assertTrue(depth >= 2, "sanity: history to walk")

        activity.pressEscape()

        assertEquals(depth, historyDepth(), "Esc must not step back in the reading history")
        assertFalse(activity.isFinishing)

        activity.onBackPressedDispatcher.onBackPressed()
        assertTrue(historyDepth() < depth, "control: Back does walk the history in this fixture")
    }

    /**
     * Issue #4196, the reported case: find is open with its field focused, the user goes to another app and comes back,
     * presses Esc. The host's resume handed the key focus to the active window's BibleView unconditionally (classic's
     * tilt-scroll resume), so the WebView swallowed the Esc (seen on the API 36 emulator: after the round trip the
     * BibleView, not the Compose view, held view focus). Robolectric's WebView never takes focus, so the test records
     * the host's resume focus request instead of the focus move itself.
     */
    @Test
    fun theResumeDoesNotTakeTheKeysFromAnOpenFindField() {
        val controller = run { host(); hostControllers.last() }
        val activity = controller.get()
        activity.openFind()
        val requests = mutableListOf<Unit>()
        activity.requestPaneFocusOnResume = { requests += Unit }

        controller.pause().stop()
        controller.restart().start().resume()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        compose.waitForIdle()

        assertTrue(requests.isEmpty(), "the resume must not hand the keys to the Bible pane while find is open")
        assertTrue(activity.searchModeActive(), "sanity: find is still open")
    }

    /** Without find open, the resume still gives the pane the focus (the tilt-to-scroll resume needs it). */
    @Test
    fun theResumeStillFocusesThePaneWhenFindIsClosed() {
        val controller = run { host(); hostControllers.last() }
        val activity = controller.get()
        val requests = mutableListOf<Unit>()
        activity.requestPaneFocusOnResume = { requests += Unit }

        controller.pause().stop()
        controller.restart().start().resume()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        compose.waitForIdle()

        assertEquals(1, requests.size, "the resume focuses the pane once")
    }

    private fun NavHostComposeActivity.openFindWithSheet() = run {
        composeReadingViewHost!!.openSearch("light")
        compose.waitForIdle()
        val search = composeReadingViewHost!!.searchController
        assertTrue(search.searchModeActive.value && search.sheetVisible.value, "sanity: find mode and its sheet are up")
        search
    }

    private fun key(action: Int, repeat: Int = 0, flags: Int = 0) =
        KeyEvent(0, 0, action, KeyEvent.KEYCODE_ESCAPE, repeat, 0, 0, 0, flags)

    /** A key-up whose key-down went elsewhere (the focused view took it) is not an Esc press of ours (#4203). */
    @Test
    fun anEscapeKeyUpWithoutItsKeyDownIsNotBack() {
        val activity = host()
        val search = activity.openFindWithSheet()

        activity.dispatchKeyEvent(key(KeyEvent.ACTION_UP))
        compose.waitForIdle()

        assertTrue(search.sheetVisible.value, "an orphan key-up must not close anything")
    }

    /** Holding Esc repeats the key-down; the whole hold is one Back (#4203). */
    @Test
    fun aHeldEscapeIsOneAction() {
        val activity = host()
        val search = activity.openFindWithSheet()

        activity.dispatchKeyEvent(key(KeyEvent.ACTION_DOWN))
        repeat(5) { activity.dispatchKeyEvent(key(KeyEvent.ACTION_DOWN, repeat = it + 1)) }
        activity.dispatchKeyEvent(key(KeyEvent.ACTION_UP))
        compose.waitForIdle()

        assertFalse(search.sheetVisible.value, "the hold closes the sheet")
        assertTrue(search.searchModeActive.value, "and only the sheet: repeats are not more Backs")
    }

    @Test
    fun aCancelledEscapeKeyUpIsNotBack() {
        val activity = host()
        val search = activity.openFindWithSheet()

        activity.dispatchKeyEvent(key(KeyEvent.ACTION_DOWN))
        activity.dispatchKeyEvent(key(KeyEvent.ACTION_UP, flags = KeyEvent.FLAG_CANCELED))
        compose.waitForIdle()

        assertTrue(search.sheetVisible.value, "a cancelled key-up is not a completed press")
    }

    /** An Esc press after a pause/resume round trip still works (the key state must not stick across it). */
    @Test
    fun anEscapeAfterPauseAndResumeIsOneBack() {
        val controller = run { host(); hostControllers.last() }
        val activity = controller.get()
        val search = activity.openFindWithSheet()

        controller.pause().stop()
        controller.restart().start().resume()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        compose.waitForIdle()
        activity.pressEscape()

        assertFalse(search.sheetVisible.value, "the first Esc after the round trip closes the sheet")
        assertTrue(search.searchModeActive.value, "and only the sheet")
    }
}
