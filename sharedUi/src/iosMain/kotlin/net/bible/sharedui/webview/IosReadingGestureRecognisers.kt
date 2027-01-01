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
@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class, kotlin.experimental.ExperimentalObjCRefinement::class)

package net.bible.sharedui.webview

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCAction
import kotlinx.cinterop.useContents
import net.bible.sharedui.host.reading.HostReadingGestures
import platform.Foundation.NSNumber
import platform.Foundation.NSProcessInfo
import platform.Foundation.isiOSAppOnMac
import platform.Foundation.numberWithLong
import platform.Foundation.NSSelectorFromString
import platform.UIKit.UIGestureRecognizer
import platform.UIKit.UIGestureRecognizerDelegateProtocol
import platform.UIKit.UIGestureRecognizerStateBegan
import platform.UIKit.UIGestureRecognizerStateChanged
import platform.UIKit.UILongPressGestureRecognizer
import platform.UIKit.UITouchTypeDirect
import platform.UIKit.UITouchTypeIndirectPointer
import platform.UIKit.UIPanGestureRecognizer
import platform.UIKit.UISwipeGestureRecognizer
import platform.UIKit.UITouch
import platform.UIKit.UIUserInterfaceLayoutDirection
import net.bible.sharedcore.bibleview.BibleViewEvents
import net.bible.sharedcore.bibleview.JsCall
import net.bible.sharedcore.bibleview.PagePoint
import net.bible.sharedui.HostBackDispatcher
import platform.UIKit.UISwipeGestureRecognizerDirectionLeft
import platform.UIKit.UISwipeGestureRecognizerDirectionRight
import platform.UIKit.UITapGestureRecognizer
import platform.WebKit.WKWebView
import platform.darwin.NSObject

/**
 * Attaches the reading gestures to one pane's WKWebView and feeds [HostReadingGestures]: a two-tap recogniser, a non-cancelling tap recogniser that reports touches, left and
 * right swipe recognisers, and an observer of the scroll view's own pan recogniser for the auto-full-screen deltas.
 *
 * Nothing of WebKit is replaced (builder's call: no KVO on `contentOffset` and no scroll-delegate forwarding). The
 * recognisers are added beside WebKit's and this object, their delegate, answers "recognise simultaneously" so text
 * selection, scrolling, links and WebKit's own double-tap handling keep working. The scroll deltas come from a target added
 * to `scrollView.panGestureRecognizer`: it only runs while a finger drags, which is exactly when Android's
 * `GestureDetector.onScroll` runs (programmatic scrolls and fling deceleration produce none), and each call reads the
 * content offset change since the previous one.
 *
 * Main thread only. [detach] removes everything (the pane is being released).
 */
internal class IosReadingGestureRecognisers(
    private val windowId: String,
    private val webView: WKWebView,
    private val gestures: HostReadingGestures,
    private val isEditing: () -> Boolean,
    /** Whether the last press the page has reported landed inside an open modal. */
    private val lastPressInModal: () -> Boolean,
    /** Sends an event to the page through the window's session, the channel of every other native-to-page event. */
    private val emit: (JsCall) -> Unit,
) : NSObject(), UIGestureRecognizerDelegateProtocol {
    private val doubleTap = UITapGestureRecognizer(target = this, action = NSSelectorFromString("doubleTapped:")).apply {
        numberOfTapsRequired = 2u
        delegate = this@IosReadingGestureRecognisers
    }
    /** Reports every tap to the host without consuming it (links, selection and WebKit's own taps still get the touch). */
    private val touch = UITapGestureRecognizer(target = this, action = NSSelectorFromString("touched:")).apply {
        cancelsTouchesInView = false
        delaysTouchesBegan = false
        delaysTouchesEnded = false
        delegate = this@IosReadingGestureRecognisers
    }
    /**
     * Reports a press the moment it lands, for pointer clicks (and, on a Mac, whatever touch type the click arrives as).
     * Compose's tap detector behind the interop view only sees a click that WebKit and Compose's own recogniser leave
     * alone, which on a Mac is not every click; this one does not depend on that. It never consumes or delays the touch.
     * On an iPhone or iPad a finger is not allowed here, so touch behaviour is unchanged.
     */
    private val press = UILongPressGestureRecognizer(target = this, action = NSSelectorFromString("pressed:")).apply {
        minimumPressDuration = 0.0
        allowableMovement = 10_000.0
        cancelsTouchesInView = false
        delaysTouchesBegan = false
        delaysTouchesEnded = false
        val types = mutableListOf(NSNumber.numberWithLong(UITouchTypeIndirectPointer))
        if (NSProcessInfo.processInfo.isiOSAppOnMac()) types += NSNumber.numberWithLong(UITouchTypeDirect)
        allowedTouchTypes = types
        delegate = this@IosReadingGestureRecognisers
    }
    private val swipeLeft = UISwipeGestureRecognizer(target = this, action = NSSelectorFromString("swipedLeft:")).apply {
        direction = UISwipeGestureRecognizerDirectionLeft
        delegate = this@IosReadingGestureRecognisers
    }
    private val swipeRight = UISwipeGestureRecognizer(target = this, action = NSSelectorFromString("swipedRight:")).apply {
        direction = UISwipeGestureRecognizerDirectionRight
        delegate = this@IosReadingGestureRecognisers
    }
    private var lastOffsetY = 0.0
    private var attached = false

    /** Adds the recognisers; a second call does nothing. */
    fun attach() {
        if (attached) return
        attached = true
        webView.addGestureRecognizer(doubleTap)
        webView.addGestureRecognizer(touch)
        webView.addGestureRecognizer(press)
        webView.addGestureRecognizer(swipeLeft)
        webView.addGestureRecognizer(swipeRight)
        webView.scrollView.panGestureRecognizer.addTarget(this, NSSelectorFromString("scrollPanned:"))
    }

    /** Removes the recognisers and the scroll observer. */
    fun detach() {
        if (!attached) return
        attached = false
        webView.removeGestureRecognizer(doubleTap)
        webView.removeGestureRecognizer(touch)
        webView.removeGestureRecognizer(press)
        webView.removeGestureRecognizer(swipeLeft)
        webView.removeGestureRecognizer(swipeRight)
        webView.scrollView.panGestureRecognizer.removeTarget(this, NSSelectorFromString("scrollPanned:"))
    }

    override fun gestureRecognizer(
        gestureRecognizer: UIGestureRecognizer,
        shouldRecognizeSimultaneouslyWithGestureRecognizer: UIGestureRecognizer,
    ): Boolean = true

    /** Whether the touch that the chapter swipes are tracking started in the leading-edge back zone. */
    private var swipeTouchAtScreenEdge = false

    override fun gestureRecognizer(gestureRecognizer: UIGestureRecognizer, shouldReceiveTouch: UITouch): Boolean {
        // By type, not identity: the recogniser UIKit passes back is not `===` to the Kotlin reference. Only this class's
        // own recognisers have it as their delegate, and only the chapter swipes are swipe recognisers.
        if (gestureRecognizer is UISwipeGestureRecognizer) {
            val window = webView.window
            swipeTouchAtScreenEdge = window != null && shouldReceiveTouch.locationInView(window).useContents {
                isInBackEdgeZone(
                    x = x,
                    windowWidth = window.bounds.useContents { size.width },
                    rightToLeft = webView.effectiveUserInterfaceLayoutDirection ==
                        UIUserInterfaceLayoutDirection.UIUserInterfaceLayoutDirectionRightToLeft,
                )
            }
        }
        // UIKit asks this for each of the two touches, before the page gets it; only the double tap needs two.
        if (gestureRecognizer is UITapGestureRecognizer && gestureRecognizer.numberOfTapsRequired == 2uL) {
            gestures.onDoubleTapPress(isEditing(), previousPressInModal = lastPressInModal())
        }
        return true
    }

    /**
     * #4003: a drag from the screen edge while back has something to close (Find, the drawer, a sheet) is the scene's
     * back edge-swipe; it must not also turn the chapter. UIKit let both recognise (seen on the iOS 26.5 simulator: one
     * drag closed Find and turned John 3 to John 2), so the chapter swipe steps aside itself. On the plain
     * reading view nothing is enabled, the back recogniser is off, and an edge drag turns the chapter as before.
     */
    override fun gestureRecognizerShouldBegin(gestureRecognizer: UIGestureRecognizer): Boolean =
        !(gestureRecognizer is UISwipeGestureRecognizer && swipeTouchAtScreenEdge &&
            HostBackDispatcher.hasEnabledHandler())

    /** A double tap that toggled full screen is reported to the page, which undoes its margin page turns (#4083). */
    @ObjCAction
    fun doubleTapped(sender: UIGestureRecognizer) {
        if (gestures.onDoubleTap(isEditing())) emit(BibleViewEvents.doubleTap())
    }

    @ObjCAction
    fun touched(sender: UIGestureRecognizer) {
        gestures.onPanePressed(windowId, "tap")
    }

    @ObjCAction
    fun pressed(sender: UIGestureRecognizer) {
        if (sender.state == UIGestureRecognizerStateBegan) gestures.onPanePressed(windowId, "press")
    }

    @ObjCAction
    fun swipedLeft(sender: UIGestureRecognizer) = gestures.onSwipe(windowId, towardsNext = true, from = startOf(sender))

    @ObjCAction
    fun swipedRight(sender: UIGestureRecognizer) = gestures.onSwipe(windowId, towardsNext = false, from = startOf(sender))

    /**
     * Where a swipe began: that is what UIKit gives as the location of a swipe recogniser. The page does not count what the
     * scroll view keeps free at its edges, such as the status bar.
     */
    private fun startOf(swipe: UIGestureRecognizer): PagePoint {
        val (left, top) = webView.scrollView.adjustedContentInset.useContents { left to top }
        return swipe.locationInView(webView).useContents { PagePoint((x - left).toFloat(), (y - top).toFloat()) }
    }

    @ObjCAction
    fun scrollPanned(sender: UIPanGestureRecognizer) {
        val now = (NSProcessInfo.processInfo.systemUptime * 1000.0).toLong()
        val y = webView.scrollView.contentOffset.useContents { y }
        when (sender.state) {
            UIGestureRecognizerStateBegan -> {
                lastOffsetY = y
                gestures.onScrollGestureBegan(now)
            }
            UIGestureRecognizerStateChanged -> {
                // Content offset grows when the finger moves up; the policy counts finger movement down as positive.
                gestures.onScroll((lastOffsetY - y).toFloat(), now)
                lastOffsetY = y
            }
            else -> {}
        }
    }
}

/** Width of the screen-edge zone where UIKit's back edge-swipe starts (its recogniser takes touches about 20 pt in). */
private const val BACK_EDGE_ZONE_POINTS = 24.0

/**
 * Whether a touch at [x] (window points) lies in the zone where the scene's back edge-swipe starts: the LEADING edge
 * only (left, or right in a right-to-left layout). Compose's end-edge pan is off by default
 * (`EndEdgePanGestureBehavior.Disabled`), so a drag from the trailing edge is never back and stays a chapter swipe.
 */
internal fun isInBackEdgeZone(x: Double, windowWidth: Double, rightToLeft: Boolean): Boolean =
    if (rightToLeft) x > windowWidth - BACK_EDGE_ZONE_POINTS else x < BACK_EDGE_ZONE_POINTS
