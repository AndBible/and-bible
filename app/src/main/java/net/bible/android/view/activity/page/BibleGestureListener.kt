/*
 * Copyright (c) 2020-2022 Martin Denham, Tuomas Airaksinen and the AndBible contributors.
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

import android.util.Log
import android.view.GestureDetector.SimpleOnGestureListener
import android.view.MotionEvent
import android.view.ViewConfiguration

import net.bible.android.view.activity.base.SharedActivityState
import net.bible.service.common.CommonUtils
import net.bible.sharedcore.reading.AutoFullscreenTracking
import net.bible.sharedcore.reading.FullscreenAction
import net.bible.sharedcore.reading.autoFullscreenAction
import net.bible.sharedcore.reading.reanchoredTracking
import net.bible.sharedcore.reading.shouldReanchor
import net.bible.sharedcore.bibleview.BibleViewEvents
import net.bible.sharedcore.settings.doubleTapToFullscreen
import kotlin.math.abs

/** Listen for side swipes to change chapter.  This listener class seems to work better that subclassing WebView.
 *
 * @author Martin Denham [mjdenham at gmail dot com]
 *
 * R5 (reading-host re-typing): retyped off `MainBibleActivity` onto the narrow
 * [ReadingHostActivity]. Seven of the nine accesses are `fullScreen`, which the interface exposes
 * directly.
 *
 * R5 fix round 1 (review): `next()`/`previous()` are MainBibleActivity-only navigation methods
 * (they reach `documentViewManager`); the first pass bridged them by casting the field back to the
 * concrete Activity class, which review Important 5 flagged as an
 * avoidable crash risk once `NavHostComposeActivity` builds a real `BibleView` -- a CHAPTER-mode
 * swipe would hit it immediately. Per the review's preferred route, chapter navigation is now two
 * plain callbacks the sole construction site (`BibleView.kt`) already has everything to satisfy
 * without any body movement: `BibleView(...).next()`/`.previous()` on ITS OWN still-
 * `MainBibleActivity`-typed `mainBibleActivity` field become `{ mainBibleActivity.next() }` /
 * `{ mainBibleActivity.previous() }` lambdas passed in at construction.
 */
class BibleGestureListener(
    private val mainBibleActivity: ReadingHostActivity,
    val bibleView: BibleView,
    private val onNext: () -> Unit,
    private val onPrevious: () -> Unit,
) : SimpleOnGestureListener() {
    private val scaledMinimumDistance: Int = CommonUtils.convertDipsToPx(DISTANCE_DIP)
    private val scaledMinimumFullScreenScrollDistance: Int = CommonUtils.convertDipsToPx(SCROLL_DIP)

    private var minScaledVelocity: Int = 0
    private val autoFullScreen: Boolean get() = CommonUtils.settings.getBoolean("auto_fullscreen_pref", false)
    private var lastFullScreenByDoubleTap = false

    private val fullScreenSubscription = SharedActivityState.instance.fullScreenChanged.subscribe { isFullScreen ->
        if (!isFullScreen) lastFullScreenByDoubleTap = false
    }

    private lateinit var flingEv: MotionEvent

    /**
     * Threshold/direction/gating state for the auto-fullscreen decision in [onScroll], carried
     * between calls. Replaces the classic `scrollEv`/`lastDirection` fields (their sole purpose
     * was this decision - see the shared [net.bible.sharedcore.reading.AutoFullscreenPolicy] KDoc
     * for the full derivation against classic).
     */
    private var autoFullscreenTracking = AutoFullscreenTracking()

    /**
     * Event time of the last auto-fullscreen re-anchor point - mirrors classic `scrollEv.eventTime`
     * (`BibleGestureListener.kt:121,124,132,139,145` at `b33072833`). [gestureAnchorInitialized]
     * mirrors `!::scrollEv.isInitialized`. Used only to decide, via
     * [net.bible.sharedcore.reading.shouldReanchor], WHEN to reset [autoFullscreenTracking] to a
     * fresh accumulator before delegating to [autoFullscreenAction] in [onScroll] - restoring
     * classic's gesture-boundary + ~1s rate-limit re-anchors that the Task 6 port dropped (both
     * made fullscreen fire more eagerly than classic: two short same-direction swipes across a
     * finger-lift would stack, and a slow multi-second scroll would accumulate unbounded).
     */
    private var gestureAnchorEventTime: Long = 0L
    private var gestureAnchorInitialized = false

    init {
        minScaledVelocity = ViewConfiguration.get(mainBibleActivity.hostContext).scaledMinimumFlingVelocity
        // make it easier to swipe
        minScaledVelocity = (minScaledVelocity * 0.66).toInt()
    }

    fun destroy() {
        fullScreenSubscription.cancel()
    }

    override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
        e1 ?: return false
        if (!::flingEv.isInitialized || e1.eventTime > flingEv.eventTime) {
            // New fling event
            flingEv = MotionEvent.obtain(e1)
        }
        if (e2.eventTime - flingEv.eventTime > 1000) {
            // Too slow motion
            flingEv = MotionEvent.obtain(e2)
        }

        if(flingEv.isButtonPressed(MotionEvent.BUTTON_PRIMARY)) {
            return false
        }

        // The `if (!TouchOwner.isTouchOwned)` guard that used to wrap this block is gone with
        // TouchOwner itself: its only two callers, `setTouchOwner` and `releaseOwnership`, were
        // the classic split reading area's separator drag, so after the epilogue the property
        // was permanently false and this branch was taken unconditionally (spec 10.3).
        // get distance between points of the fling
        val vertical = abs(flingEv.y - e2.y).toDouble()
        val horizontal = abs(flingEv.x - e2.x).toDouble()

        Log.i(TAG, "onFling vertical:$vertical horizontal:$horizontal VelocityX$velocityX")

        // test vertical distance, make sure it's a swipe
        if (vertical > scaledMinimumDistance) {
            return false
        } else if (horizontal > scaledMinimumDistance && Math.abs(velocityX) > minScaledVelocity) {
            // right to left swipe - sometimes velocity seems to have wrong sign so use raw positions to determine direction
            when (swipeAction(flingEv.x > e2.x, CommonUtils.isRtl, CommonUtils.settings.bibleViewSwipeMode)) {
                SwipeAction.NextChapter -> onNext()
                SwipeAction.PreviousChapter -> onPrevious()
                // Where the finger went down, and not flingEv, which can be a later point of the movement.
                SwipeAction.PageDown -> bibleView.pageSwiped(down = true, e1.x, e1.y)
                SwipeAction.PageUp -> bibleView.pageSwiped(down = false, e1.x, e1.y)
                SwipeAction.None -> {}
            }
            return true
        }
        return false
    }

    override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
        e1 ?: return false

        // Restore classic's gesture-boundary + ~1s rate-limit re-anchors (`:121,124` at
        // `b33072833`), dropped by the Task 6 AutoFullscreenPolicy port. Reset the accumulator to
        // fresh BEFORE delegating whenever a new physical gesture starts or too much time elapsed
        // since the last anchor - without this, two short same-direction swipes across a
        // finger-lift would stack, and a slow multi-second scroll would accumulate unbounded,
        // both making fullscreen fire more eagerly than classic.
        //
        // reanchoredTracking zeroes ONLY the accumulator and PRESERVES lastDirectionUp - mirroring
        // classic re-anchoring the `scrollEv` POSITION while leaving `lastDirection` (genuine
        // persistent cross-gesture state, changed only on an observed flip) untouched. A full
        // `AutoFullscreenTracking()` reset here (fix pass 1) hardcoded `lastDirectionUp = false`,
        // which diverges from classic in the (prev=up, new=down) case - see reanchoredTracking's
        // KDoc for the full trace.
        if (shouldReanchor(gestureAnchorInitialized, e1.eventTime, e2.eventTime, gestureAnchorEventTime)) {
            autoFullscreenTracking = reanchoredTracking(autoFullscreenTracking)
            gestureAnchorEventTime = e2.eventTime
            gestureAnchorInitialized = true
        }

        // Bridge note (Task 6): GestureDetector's distanceY is the NEGATION of the shared policy's
        // "down = positive" deltaY convention - see AutoFullscreenPolicy KDoc.
        val deltaY = -distanceY
        val trackingBeforeCall = autoFullscreenTracking
        val result = autoFullscreenAction(
            deltaY = deltaY,
            isEnabled = autoFullScreen,
            isFullScreen = mainBibleActivity.fullScreen,
            lockedByDoubleTap = lastFullScreenByDoubleTap,
            thresholdPx = scaledMinimumFullScreenScrollDistance.toFloat(),
            tracking = trackingBeforeCall,
        )
        autoFullscreenTracking = result.tracking

        // Classic also re-anchors `scrollEv = e2` whenever it toggles fullscreen (threshold
        // cross, `:139`/`:145` - unconditional regardless of the double-tap-lock/pref gating) or
        // flips direction (`:132`). Both are already reproduced inside autoFullscreenAction's own
        // accumulator math (accumulated resets to 0 in either case) - but the re-anchor TIME must
        // still be tracked here so the next call's ~1s idle check in shouldReanchor restarts from
        // the same points classic used.
        val directionFlipped = (deltaY < 0) != trackingBeforeCall.lastDirectionUp
        if (result.action != FullscreenAction.None || directionFlipped) {
            gestureAnchorEventTime = e2.eventTime
        }

        when (result.action) {
            FullscreenAction.Enter -> mainBibleActivity.fullScreen = true
            FullscreenAction.Exit -> mainBibleActivity.fullScreen = false
            FullscreenAction.None -> {}
        }
        return false
    }

    override fun onSingleTapUp(e: MotionEvent): Boolean {
        mainBibleActivity.onBibleViewTouched()
        return super.onSingleTapUp(e)
    }

    /** Whether text was being edited when the last press landed, see [onDoubleTap]. */
    private var editingAtLastPress = false

    override fun onDown(e: MotionEvent): Boolean {
        editingAtLastPress = bibleView.editingTextInJs
        return super.onDown(e)
    }

    private val doubleTapToFullscreen get() = CommonUtils.settings.doubleTapToFullscreen()

    /**
     * Toggles full screen. When it does, the page is told (`double_tap`): the first tap also reached it as a click, and a
     * page turn it made in a margin must not move the text (#4083).
     *
     * While text is edited, or inside an open modal, both taps are the page's own and nothing happens here (#4367): full
     * screen would move the modal away from under the finger, and the page would miss the second tap. The first press
     * decides ([onDown] and the page's report of the second one come after this call), since its tap may have ended the
     * editing or closed the modal. A modal that is merely open does not count: a tap on any verse opens the verse menu,
     * so a double tap on the text could enter full screen but never leave it.
     */
    override fun onDoubleTap(e: MotionEvent): Boolean {
        if (editingAtLastPress || bibleView.editingTextInJs || bibleView.lastPressInModal) return false
        if (mainBibleActivity.fullScreen) {
            mainBibleActivity.fullScreen = false
        } else if(doubleTapToFullscreen){
            mainBibleActivity.fullScreen = true
            lastFullScreenByDoubleTap = true
        } else {
            return true
        }
        bibleView.emit(BibleViewEvents.doubleTap())
        return true
    }

    companion object {

        // measurements in dips for density independence
        // TODO: final int swipeMinDistance = vc.getScaledTouchSlop();
        // TODO: and other suggestions in http://stackoverflow.com/questions/937313/android-basic-gesture-detection
        private val DISTANCE_DIP = 40
        private val SCROLL_DIP = 56 // should be at least toolbar height

        private val TAG = "BibleGestureListener"
    }
}
