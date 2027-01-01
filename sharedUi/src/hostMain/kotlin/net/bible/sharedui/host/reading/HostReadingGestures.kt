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
@file:OptIn(kotlin.experimental.ExperimentalObjCRefinement::class)

package net.bible.sharedui.host.reading

import net.bible.android.view.activity.page.SwipeAction
import net.bible.android.view.activity.page.swipeAction
import net.bible.service.common.BibleViewSwipeMode
import net.bible.sharedcore.bibleview.PagePoint
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.settings.doubleTapToFullscreen
import net.bible.sharedcore.reading.AutoFullscreenTracking
import net.bible.sharedcore.reading.FullscreenAction
import net.bible.sharedcore.reading.autoFullscreenAction
import net.bible.sharedcore.reading.reanchoredTracking
import net.bible.sharedcore.log.nsLog
import net.bible.sharedcore.reading.shouldReanchor
import net.bible.sharedui.reading.host.ReadingFullScreen

/**
 * The reading view's gesture rules on iOS: double tap, auto full screen and swipe mode. The decisions are Android's
 * `BibleGestureListener` (`onDoubleTap`, `onScroll`, `onFling`) through the same common functions ([autoFullscreenAction],
 * [shouldReanchor], [reanchoredTracking], [swipeAction]); only the touch plumbing differs. No UIKit in here, so the rules
 * are testable; `IosReadingGestureRecognisers` feeds it from the pane's recognisers and scroll view.
 *
 * One instance serves all panes (full screen is one state for the whole reading view). Main thread only.
 *
 * @param setFullScreen how a full-screen change is applied. The default only changes [fullScreen]; the host passes its own
 *   function so the status bar follows too (builder's call: a trailing parameter with a default keeps the planned
 *   constructor shape).
 * @param onPaneTouched a finger touched a pane (a tap, or the start of a scroll drag): the host restarts the window buttons
 *   timer, as Android's `BibleGestureListener` does through `onBibleViewTouched`.
 * @param onPaneActivated a press landed on the pane of this window: the host makes it the active window.
 * @param onPaneScrolled actual scroll movement: reveals the full-screen reference independently of taps.
 * @param onSwipe receives the window the swipe was on and the decided action (never [SwipeAction.None]), and where
 *   a finger began it.
 */
@kotlin.native.HiddenFromObjC
class HostReadingGestures(
    private val fullScreen: ReadingFullScreen,
    private val settings: AppSettings,
    private val isRtl: () -> Boolean,
    private val onSwipe: (windowId: String, SwipeAction, from: PagePoint?) -> Unit,
    private val onPaneTouched: () -> Unit = {},
    private val onPaneScrolled: () -> Unit = {},
    private val onPaneActivated: (windowId: String) -> Unit = {},
    private val setFullScreen: (value: Boolean, byDoubleTap: Boolean) -> Unit = { value, byDoubleTap -> fullScreen.set(value, byDoubleTap) },
) {
    private var tracking = AutoFullscreenTracking()
    private var anchorTime = 0L
    private var anchorInitialized = false
    private var gestureStartTime = 0L
    private var editingAtLastPress = false
    private var doubleTapIsThePages = false

    private val doubleTapToFullscreen: Boolean get() = settings.doubleTapToFullscreen()
    private val autoFullScreen: Boolean get() = settings.getBoolean(AUTO_FULLSCREEN_KEY, false)

    /**
     * A press landed that may be the second one of a double tap. The page has not seen it yet: [previousPressInModal] is
     * its report of the press before, whether that one landed inside an open modal.
     */
    fun onDoubleTapPress(isEditing: Boolean, previousPressInModal: Boolean) {
        doubleTapIsThePages = editingAtLastPress || previousPressInModal
        editingAtLastPress = isEditing
    }

    /**
     * A double tap on a pane: leaves full screen when in it, otherwise enters it (locked, so scrolling does not undo it)
     * unless the "double tap to full screen" setting is off. Same as Android's `onDoubleTap`, also in that it does
     * nothing when the first of the two presses ([onDoubleTapPress]) landed while text was edited or inside an open modal,
     * or when the page [isEditing] now (#4367).
     *
     * @return whether it toggled full screen; the pane then tells its page (`double_tap`), which undoes the margin page
     *   turns the two taps made as clicks (#4083)
     */
    fun onDoubleTap(isEditing: Boolean = false): Boolean {
        if (doubleTapIsThePages || isEditing) return false
        if (fullScreen.state.value) {
            setFullScreen(false, false)
        } else if (doubleTapToFullscreen) {
            setFullScreen(true, true)
        } else {
            return false
        }
        return true
    }

    /** A finger touched a pane (tap or start of a drag). Never consumes the touch. */
    fun onTouched() = onPaneTouched()

    /**
     * A press (a finger, or a pointer click on a Mac) landed on the pane of [windowId]; [source] names the native path that
     * saw it, for the `MAC-ACTIVATE` log. Activates the window and counts as a touch for the window buttons. Activating an
     * already active window is a no-op for the window repository.
     */
    fun onPanePressed(windowId: String, source: String) {
        nsLog("MAC-ACTIVATE: native $source window=$windowId")
        onPaneActivated(windowId)
        onPaneTouched()
    }

    /** A finger went down on the pane's scroll view: the next [onScroll] calls belong to a new gesture (Android's `e1`). */
    fun onScrollGestureBegan(timestampMillis: Long) {
        gestureStartTime = timestampMillis
        onPaneTouched()
    }

    /**
     * The finger moved by [deltaY] points on the pane's scroll view; [timestampMillis] is any monotonic clock in
     * milliseconds. Convention of [autoFullscreenAction]: moving down is positive, so a reader scrolling forward (finger
     * up, content offset growing) passes a negative value. Mirrors Android's `onScroll` including the re-anchor
     * bookkeeping; with auto full screen off it only tracks, never changes full screen.
     */
    fun onScroll(deltaY: Float, timestampMillis: Long) {
        if (deltaY != 0f) onPaneScrolled()
        if (shouldReanchor(anchorInitialized, gestureStartTime, timestampMillis, anchorTime)) {
            tracking = reanchoredTracking(tracking)
            anchorTime = timestampMillis
            anchorInitialized = true
        }
        val before = tracking
        val result = autoFullscreenAction(
            deltaY = deltaY,
            isEnabled = autoFullScreen,
            isFullScreen = fullScreen.state.value,
            lockedByDoubleTap = fullScreen.lockedByDoubleTap,
            thresholdPx = SCROLL_THRESHOLD_POINTS,
            tracking = before,
        )
        tracking = result.tracking
        val directionFlipped = (deltaY < 0) != before.lastDirectionUp
        if (result.action != FullscreenAction.None || directionFlipped) anchorTime = timestampMillis
        when (result.action) {
            FullscreenAction.Enter -> setFullScreen(true, false)
            FullscreenAction.Exit -> setFullScreen(false, false)
            FullscreenAction.None -> {}
        }
    }

    /**
     * A horizontal swipe on [windowId]'s pane. [towardsNext] is the swipe that reads on: the finger moving right to left.
     * [from] is where a finger began it; null when there was none (the two-finger swipe of a trackpad).
     * The setting is read now; an unknown stored value counts as chapter mode (Android would throw).
     */
    fun onSwipe(windowId: String, towardsNext: Boolean, from: PagePoint? = null) {
        val mode = runCatching { BibleViewSwipeMode.valueOf(settings.getString(SWIPE_MODE_KEY, "CHAPTER") ?: "CHAPTER") }
            .getOrDefault(BibleViewSwipeMode.CHAPTER)
        val action = swipeAction(towardsNext, isRtl(), mode)
        if (action != SwipeAction.None) onSwipe(windowId, action, from)
    }

    internal companion object {
        const val AUTO_FULLSCREEN_KEY = "auto_fullscreen_pref"
        const val SWIPE_MODE_KEY = "bible_view_swipe_mode"

        /** Android's `SCROLL_DIP` (56 dp, "at least toolbar height"); a point is the iOS dp. */
        const val SCROLL_THRESHOLD_POINTS = 56f
    }
}
