package net.bible.sharedui.webview

import platform.CoreGraphics.CGSizeMake
import platform.UIKit.UIEdgeInsetsMake
import platform.UIKit.UIScrollView
import platform.UIKit.UIView
import platform.CoreGraphics.CGPointMake
import kotlinx.cinterop.useContents
import kotlinx.cinterop.ExperimentalForeignApi
import net.bible.sharedui.components.IosAppOnMac
import platform.CoreGraphics.CGRectMake
import platform.WebKit.WKWebViewConfiguration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

@OptIn(ExperimentalForeignApi::class)
class ReadingWkWebViewScrollTest {
    /**
     * UIKit's scroll-to-top moved the iPad reading page to the top of the loaded window; infinite scroll then
     * prepended chapters and the position notifier saved the first verse of the book. The gesture cannot be
     * driven from a unit test, so this pins the opt-out from construction on (not only once attached); the
     * behavior proof is the iPad UI run of `EndToEndUITests.testRestoreKeepsLiveSettings`.
     */
    @Test
    fun readingWebViewOptsOutOfScrollToTop() {
        val webView = ReadingWkWebView(CGRectMake(0.0, 0.0, 320.0, 480.0), WKWebViewConfiguration())

        assertFalse(webView.scrollView.scrollsToTop, "scroll-to-top must not move the saved reading position")
    }

    /**
     * BibleView-JS draws the scrollbar itself only for fine pointers (OverlayScrollbar.vue, issue #4137), so the native
     * indicator is hidden only for the iOS app on a Mac (two bars otherwise); iPhone and iPad keep it for touch.
     */
    @Test
    fun readingWebViewHidesNativeVerticalIndicatorOnlyOnMac() {
        val webView = ReadingWkWebView(CGRectMake(0.0, 0.0, 320.0, 480.0), WKWebViewConfiguration())

        assertEquals(!IosAppOnMac.isMac, webView.scrollView.showsVerticalScrollIndicator)
    }

    /**
     * #4436: WebKit answers the focus of a note's editor by scrolling the page to it (`_zoomToRevealFocusedElement`), inside a
     * UIKit animation. The page's own scrolling and the user's finger are never inside one.
     */
    @Test
    fun aScrollInsideAnAnimationIsUndoneAndAPlainOneIsNot() {
        val view = ReadingWkWebView(CGRectMake(0.0, 0.0, 400.0, 800.0), WKWebViewConfiguration())
        view.scrollView.setContentSize(CGSizeMake(400.0, 3700.0))
        fun y() = view.scrollView.contentOffset.useContents { y }
        view.scrollView.setContentOffset(CGPointMake(0.0, 808.0), animated = false)
        assertEquals(808.0, y())
        view.focusScrollGuard.arm(view.scrollView)
        UIView.animateWithDuration(0.25) { view.scrollView.setContentOffset(CGPointMake(0.0, 1144.0), animated = false) }
        assertEquals(808.0, y(), "WebKit scrolled the text away from the verse of the note")
        view.scrollView.setContentOffset(CGPointMake(0.0, 900.0), animated = false)
        assertEquals(900.0, y())
    }

    /** A resize that leaves the page shorter moves the offset too; going back would show the empty space below the page. */
    @Test
    fun aScrollInsideAnAnimationStaysWhenTheOldOffsetIsPastTheEnd() {
        val view = ReadingWkWebView(CGRectMake(0.0, 0.0, 400.0, 800.0), WKWebViewConfiguration())
        val scrollView = view.scrollView
        scrollView.setContentSize(CGSizeMake(400.0, 3700.0))
        scrollView.setContentOffset(CGPointMake(0.0, 2900.0), animated = false)
        view.focusScrollGuard.arm(view.scrollView)
        UIView.animateWithDuration(0.25) {
            scrollView.setContentSize(CGSizeMake(400.0, 2000.0))
            scrollView.setContentOffset(CGPointMake(0.0, 1200.0), animated = false)
        }
        assertEquals(1200.0, scrollView.contentOffset.useContents { y })
        // Also keeps the view, and with it the guard, alive to this point.
        assertNotNull(view.scrollView.delegate)
    }

    /** Turning the device moves the page into the landscape safe area; that step is not WebKit's scroll to an editor. */
    @Test
    fun theSidewaysStepOfARotationIsNotUndone() {
        val view = ReadingWkWebView(CGRectMake(0.0, 0.0, 400.0, 800.0), WKWebViewConfiguration())
        view.scrollView.setContentSize(CGSizeMake(400.0, 3700.0))
        view.scrollView.setContentOffset(CGPointMake(0.0, 808.0), animated = false)
        view.focusScrollGuard.arm(view.scrollView)
        UIView.animateWithDuration(0.3) { view.scrollView.setContentOffset(CGPointMake(-62.0, 808.0), animated = false) }
        assertEquals(-62.0, view.scrollView.contentOffset.useContents { x })
    }

    private class Guarded(start: Double = 808.0) {
        var now = 100.0
        val guard = FocusScrollGuard { now }
        val scrollView = UIScrollView(CGRectMake(0.0, 0.0, 400.0, 800.0)).also {
            it.setContentSize(CGSizeMake(400.0, 3700.0))
            it.delegate = guard
            it.setContentOffset(CGPointMake(0.0, start), animated = false)
        }

        fun animatedScrollTo(y: Double): Double {
            UIView.animateWithDuration(0.25) { scrollView.setContentOffset(CGPointMake(0.0, y), animated = false) }
            return scrollView.contentOffset.useContents { this.y }
        }
    }

    /** The guard is only for WebKit's scroll to an editor: any other animated scroll of the system has to stay. */
    @Test
    fun anAnimatedScrollIsOnlyUndoneShortlyAfterAnEditorGotTheFocus() {
        val view = Guarded()
        assertEquals(900.0, view.animatedScrollTo(900.0), "before any focus")
        view.guard.arm(view.scrollView)
        view.now += 0.5
        assertEquals(900.0, view.animatedScrollTo(1100.0), "just after the focus")
        view.now += 0.6
        assertEquals(1100.0, view.animatedScrollTo(1100.0), "a second later")
    }

    @Test
    fun theFingerOfTheUserEndsTheGuard() {
        val view = Guarded()
        view.guard.arm(view.scrollView)
        view.guard.scrollViewWillBeginDragging(view.scrollView)
        assertEquals(1100.0, view.animatedScrollTo(1100.0))
    }

    /** The keyboard changes the height of the view right after the focus, turning the device its width. */
    @Test
    fun anotherWidthEndsTheGuardAndAnotherHeightDoesNot() {
        val view = Guarded()
        view.guard.arm(view.scrollView)
        assertEquals(808.0, view.animatedScrollTo(1100.0))
        view.scrollView.setFrame(CGRectMake(0.0, 0.0, 400.0, 400.0))
        assertEquals(808.0, view.animatedScrollTo(1100.0), "another height")
        view.scrollView.setFrame(CGRectMake(0.0, 0.0, 800.0, 400.0))
        assertEquals(1100.0, view.animatedScrollTo(1100.0), "another width")
    }

    /** The turn can come before the first scroll. */
    @Test
    fun anotherWidthEndsTheGuardWithoutAScrollBefore() {
        val view = Guarded()
        view.guard.arm(view.scrollView)
        view.scrollView.setFrame(CGRectMake(0.0, 0.0, 800.0, 400.0))
        assertEquals(1100.0, view.animatedScrollTo(1100.0))
    }

    /** UIKit itself moves the page when its inset goes; the old offset would show the empty space above the page. */
    @Test
    fun aScrollStaysWhenTheOldOffsetIsAboveTheStart() {
        val view = Guarded()
        fun y() = view.scrollView.contentOffset.useContents { y }
        view.scrollView.setContentInset(UIEdgeInsetsMake(50.0, 0.0, 0.0, 0.0))
        view.scrollView.setContentOffset(CGPointMake(0.0, -50.0), animated = false)
        assertEquals(-50.0, y())
        view.guard.arm(view.scrollView)
        UIView.animateWithDuration(0.25) { view.scrollView.setContentInset(UIEdgeInsetsMake(0.0, 0.0, 0.0, 0.0)) }
        assertEquals(0.0, y())
    }
}
