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
package net.bible.sharedui.desktop.reading

import net.bible.sharedui.host.reading.HostReadingGestures
import net.bible.sharedui.host.reading.HostReadingWindows
import kotlin.math.abs

/**
 * Maps the page's wheel, touch and click messages onto the hoisted [HostReadingGestures] (full screen on scroll, pane touched,
 * swipe mode), the desktop's stand-in for the finger gestures of iOS. Chromium scrolls the page itself; this only
 * mirrors the movement for the gesture rules.
 *
 * A wheel gesture is a run of wheel frames with gaps of at most [GESTURE_GAP_MILLIS]. Vertical movement goes to
 * [HostReadingGestures.onScroll] as a Float, never rounded, so fractional wheel deltas add up. Horizontal movement is
 * summed per gesture; it becomes at most one swipe per gesture, and only when it is clearly horizontal.
 *
 * A finger ([onTouch], Windows only, #4438) decides its direction once, where it leaves the touch slop: a vertical drag
 * scrolls and never swipes, a horizontal one can become a swipe when the finger is lifted (Android's distances), and a
 * finger that first rested is selecting text and is neither.
 *
 * Swing thread only.
 *
 * @param gestures the gestures of a window, null when no reading host is bound
 */
class DesktopReadingGestures(
    private val gestures: (windowId: String) -> HostReadingGestures? = { HostReadingWindows.gesturesFor(it) },
) {
    private class Gesture(var lastMillis: Long, var sumX: Double = 0.0, var sumY: Double = 0.0, var swiped: Boolean = false)

    private val state = mutableMapOf<String, Gesture>()

    /** The steps of a finger's gesture, as the page's touch events name them. */
    enum class TouchStep { START, MOVE, END, CANCEL }

    private enum class TouchKind { UNDECIDED, VERTICAL, HORIZONTAL, RESTED }

    private class Touch(val startX: Double, val startY: Double, val startMillis: Long) {
        var kind = TouchKind.UNDECIDED
        var reportedY = startY
    }

    private val touches = mutableMapOf<String, Touch>()

    /** A coalesced wheel frame of [windowId]: pixel deltas [dx], [dy] (positive = content moves towards its end/right) at [timeMillis]. */
    fun onWheel(windowId: String, dx: Double, dy: Double, timeMillis: Long) {
        val g = gestures(windowId) ?: return
        var s = state[windowId]
        if (s == null || timeMillis - s.lastMillis > GESTURE_GAP_MILLIS || timeMillis < s.lastMillis) {
            s = Gesture(timeMillis)
            state[windowId] = s
            g.onScrollGestureBegan(timeMillis)
        }
        s.lastMillis = timeMillis
        s.sumX += dx
        s.sumY += dy
        if (dy != 0.0) g.onScroll(-dy.toFloat(), timeMillis)
        if (!s.swiped && abs(s.sumX) >= SWIPE_MIN_PX && abs(s.sumX) > 2 * abs(s.sumY)) {
            s.swiped = true
            g.onSwipe(windowId, towardsNext = s.sumX > 0)
        }
    }

    /** A finger on the page of [windowId] at [x], [y] (CSS pixels of the viewport). Chromium scrolls the page itself. */
    fun onTouch(windowId: String, step: TouchStep, x: Double, y: Double, timeMillis: Long) {
        val g = gestures(windowId) ?: return
        if (step == TouchStep.START) {
            touches[windowId] = Touch(x, y, timeMillis)
            g.onPanePressed(windowId, "desktop-touch")
            g.onScrollGestureBegan(timeMillis)
            return
        }
        val t = touches[windowId] ?: return
        if (step == TouchStep.CANCEL) {
            touches.remove(windowId)
            return
        }
        val dx = x - t.startX
        val dy = y - t.startY
        if (t.kind == TouchKind.UNDECIDED && maxOf(abs(dx), abs(dy)) > TOUCH_SLOP_PX) {
            t.kind = when {
                timeMillis - t.startMillis >= LONG_PRESS_MILLIS -> TouchKind.RESTED
                abs(dx) > abs(dy) -> TouchKind.HORIZONTAL
                else -> TouchKind.VERTICAL
            }
        }
        if (t.kind == TouchKind.VERTICAL && y != t.reportedY) {
            g.onScroll((y - t.reportedY).toFloat(), timeMillis)
            t.reportedY = y
        }
        if (step != TouchStep.END) return
        touches.remove(windowId)
        val swiped = t.kind == TouchKind.HORIZONTAL && abs(dx) > TOUCH_SWIPE_MIN_PX && abs(dy) <= TOUCH_SWIPE_MIN_PX &&
            timeMillis - t.startMillis <= TOUCH_SWIPE_MAX_MILLIS
        if (swiped) g.onSwipe(windowId, towardsNext = dx < 0)
    }

    /**
     * A click in the page: activates the window (as a touch does on Android) and restarts the window buttons timer.
     * The click itself is the page's.
     */
    fun onClick(windowId: String) {
        gestures(windowId)?.onPanePressed(windowId, "desktop-click")
    }

    /** Forgets the window's gesture state. */
    fun forget(windowId: String) {
        state.remove(windowId)
        touches.remove(windowId)
    }

    companion object {
        const val GESTURE_GAP_MILLIS = 250L
        const val SWIPE_MIN_PX = 150.0

        /** Chromium's own slop for touch. */
        const val TOUCH_SLOP_PX = 15.0
        const val LONG_PRESS_MILLIS = 500L

        /** Android's `DISTANCE_DIP` and time limit (`BibleGestureListener.onFling`); a CSS pixel is a dp here. */
        const val TOUCH_SWIPE_MIN_PX = 40.0
        const val TOUCH_SWIPE_MAX_MILLIS = 1000L
    }
}
