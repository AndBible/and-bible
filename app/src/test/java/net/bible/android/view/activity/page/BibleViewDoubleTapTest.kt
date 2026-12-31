package net.bible.android.view.activity.page

import android.os.SystemClock
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.control.page.window.WindowRepository
import net.bible.android.view.activity.base.CurrentActivityHolder
import net.bible.android.view.activity.nav.NavHostComposeActivity
import net.bible.service.common.CommonUtils
import net.bible.sharedcore.nav.NavRoutes
import net.bible.test.DatabaseResetter
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A double tap toggles full screen only on the text itself. While a note is edited, or inside an open modal, both taps
 * belong to the page: two quick taps on the note editor's toolbar used to enter full screen, which moved the toolbar away
 * from under the finger, and the second tap never reached the page (#4367). A modal that is merely open does not count:
 * the first tap on any verse opens the verse menu, and the menu stays open in full screen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class BibleViewDoubleTapTest {
    private lateinit var repository: WindowRepository
    private lateinit var activity: NavHostComposeActivity
    private val controllers = mutableListOf<org.robolectric.android.controller.ActivityController<NavHostComposeActivity>>()
    private lateinit var factory: BibleViewFactory
    private lateinit var parent: FrameLayout
    private lateinit var bibleView: BibleView

    @Before fun setup() {
        repository = net.bible.test.testWindowRepository()
        CommonUtils.windowControl.windowRepository = repository
        repository.initializeAtEdge()
        val controller = Robolectric.buildActivity(
            NavHostComposeActivity::class.java,
            NavHostComposeActivity.intentFor(ApplicationProvider.getApplicationContext(), NavRoutes.READING),
        )
        controllers.add(controller)
        activity = controller.get()
        activity.readingAppBootstrap.windowRepository = repository
        activity.setNewHistoryTraversal(GlobalContext.get().get())
        CurrentActivityHolder.activate(activity)
        activity.composeReadingViewHost = net.bible.test.fixtureReadingHost(activity)
        factory = activity.readingCommands.bibleViewFactory
        parent = FrameLayout(activity)
        bibleView = factory.getOrCreateBibleView(repository.activeWindow)
        parent.addView(bibleView)
        assertFalse("precondition", activity.fullScreen)
    }

    @After fun cleanup() {
        if (::activity.isInitialized) activity.fullScreen = false
        if (::parent.isInitialized) parent.removeAllViews()
        if (::factory.isInitialized) factory.clear()
        net.bible.test.closeReadingHostsBeforeReset(
            controllers,
            afterClose = { if (::activity.isInitialized) CurrentActivityHolder.deactivate(activity) },
            reset = { if (::repository.isInitialized) DatabaseResetter.resetDatabase(repository.scope) },
        )
    }

    /**
     * Two quick taps, the first one [inModal] or on the text; [afterFirst] is what the page does with it. Returns whether
     * any event was consumed.
     */
    private fun doubleTap(inModal: Boolean = false, afterFirst: () -> Unit = {}): Boolean {
        val listener = shadowOf(bibleView).onTouchListener
        val start = SystemClock.uptimeMillis()
        fun touch(down: Long, at: Long, action: Int) =
            listener.onTouch(bibleView, MotionEvent.obtain(start + down, start + at, action, 300f, 500f, 0))
        var consumed = touch(0, 0, MotionEvent.ACTION_DOWN)
        consumed = touch(0, 40, MotionEvent.ACTION_UP) || consumed
        bibleView.lastPressInModal = inModal // the page's report of the first press
        afterFirst()
        consumed = touch(150, 150, MotionEvent.ACTION_DOWN) || consumed
        return touch(150, 190, MotionEvent.ACTION_UP) || consumed
    }

    /** Leaves the double tap's own time window: the next one is a new gesture. */
    private fun pause() = org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(2))

    @Test fun togglesFullScreenOnTheText() {
        doubleTap()
        assertTrue(activity.fullScreen)
        pause()
        doubleTap()
        assertFalse(activity.fullScreen)
    }

    @Test fun leavesFullScreenWhileTheVerseMenuItsFirstTapOpenedIsStillOpen() {
        repeat(2) {
            // The page misses the second tap, so the menu stays open in full screen ...
            doubleTap(afterFirst = { bibleView.modalOpen = true })
            assertTrue("enters, round $it", activity.fullScreen)
            pause()
            // ... and the first tap of the next double tap closes it.
            doubleTap(afterFirst = { bibleView.modalOpen = false })
            assertFalse("leaves, round $it", activity.fullScreen)
            pause()
        }
    }

    @Test fun togglesFullScreenOnTheTextBesideAnOpenPanel() {
        bibleView.modalOpen = true // the panel of a highlight, opened by an earlier single tap
        doubleTap()
        assertTrue(activity.fullScreen)
        pause()
        doubleTap()
        assertFalse(activity.fullScreen)
    }

    @Test fun bothTapsReachThePageWhileANoteIsEdited() {
        bibleView.editingTextInJs = true
        assertFalse("no tap may be kept from the page", doubleTap())
        assertFalse(activity.fullScreen)
    }

    @Test fun bothTapsReachThePageWhenTheFirstOneStartsEditing() {
        assertFalse("no tap may be kept from the page", doubleTap(afterFirst = { bibleView.editingTextInJs = true }))
        assertFalse(activity.fullScreen)
    }

    @Test fun bothTapsReachThePageWhenTheFirstOneEndsTheEditing() {
        bibleView.editingTextInJs = true
        assertFalse("no tap may be kept from the page", doubleTap(afterFirst = { bibleView.editingTextInJs = false }))
        assertFalse(activity.fullScreen)
    }

    @Test fun bothTapsReachThePageInsideAModal() {
        bibleView.modalOpen = true
        assertFalse("no tap may be kept from the page", doubleTap(inModal = true))
        assertFalse(activity.fullScreen)
    }

    @Test fun bothTapsReachThePageWhenTheFirstOneClosesTheModalItIsIn() {
        bibleView.modalOpen = true
        assertFalse("no tap may be kept from the page", doubleTap(inModal = true, afterFirst = { bibleView.modalOpen = false }))
        assertFalse(activity.fullScreen)
    }

    @Test fun doesNotLeaveFullScreenWhileANoteIsEdited() {
        activity.fullScreen = true
        bibleView.editingTextInJs = true
        doubleTap()
        assertTrue(activity.fullScreen)
    }
}
