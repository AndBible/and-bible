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
package net.bible.sharedui.components

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import net.bible.sharedui.desktop.input.LocalTouchPress

/**
 * Scrolls [state] with a finger on Windows (#4438). Compose's own scroll containers do it for `PointerType.Touch` only,
 * and on the desktop a finger arrives as a mouse ([net.bible.sharedui.desktop.input.AwtTouch]). A mouse press is left
 * alone from the start, so a mouse drag still does nothing.
 *
 * As in Compose's scroll containers: a drag past the touch slop is consumed, which cancels the click of the row under it;
 * the innermost container that can scroll gets the drag; a flick goes on by itself, and the next touch stops it.
 */
internal fun Modifier.touchDragScroll(state: ScrollableState): Modifier = composed {
    val isTouch = LocalTouchPress.current
    val scope = rememberCoroutineScope()
    val fling = ScrollableDefaults.flingBehavior()
    val running = remember(state) { arrayOfNulls<Job>(1) }
    pointerInput(state, isTouch, fling) {
        awaitEachGesture {
            // Initial pass, before the row: a touch that stops a fling is not a tap on the row that happens to be there.
            val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (!isTouch(currentEvent)) return@awaitEachGesture
            if (running[0]?.isActive == true) {
                running[0]?.cancel()
                first.consume()
            }
            if (!state.canScrollForward && !state.canScrollBackward) return@awaitEachGesture
            // The same press once more, after the row: a row consumes the press it may click on, which is no reason to give up.
            awaitFirstDown(requireUnconsumed = false)
            val velocity = VelocityTracker()
            velocity.addPointerInputChange(first)
            val drag = awaitVerticalTouchSlopOrCancellation(first.id) { change, over ->
                change.consume()
                state.dispatchRawDelta(-over)
            } ?: return@awaitEachGesture
            velocity.addPointerInputChange(drag)
            // Every move up to the lift, unlike `verticalDrag`, which leaves the ones that are not vertical: a sheet around the
            // list would take the whole drag over with two of them.
            while (true) {
                val change = awaitPointerEvent().changes.firstOrNull { it.id == drag.id } ?: return@awaitEachGesture
                if (change.isConsumed) return@awaitEachGesture
                if (!change.pressed) break
                velocity.addPointerInputChange(change)
                state.dispatchRawDelta(-change.positionChange().y)
                change.consume()
            }
            // The lift counts too: after a finger that stopped before it, nothing goes on by itself.
            currentEvent.changes.firstOrNull { it.id == drag.id }?.let(velocity::addPointerInputChange)
            val max = viewConfiguration.maximumFlingVelocity
            val speed = velocity.calculateVelocity(Velocity(max, max)).y
            running[0] = scope.launch { state.scroll { with(fling) { performFling(-speed) } } }
        }
    }
}

/**
 * Compose's draggables take a mouse's drag over after an eighth of a dp, and on Windows they take a finger for a mouse. As
 * their slop cannot be set for the modal sheets, which are windows with their own composition locals, the moves are hidden from
 * them instead: consumed on the way up (Main pass) from the content to the draggable, and given back on the way down again
 * (Final pass), before the content looks whether its press was taken from it. So a tap that trembles still clicks.
 *
 * Whatever in the content consumes a move itself (a list that scrolls, a slider) has the drag, and the hiding ends. It also
 * ends where the finger leaves the slop, and the draggable then takes the drag over.
 */
internal actual fun Modifier.fingerDragSlop(orientation: Orientation): Modifier = composed {
    val isTouch = LocalTouchPress.current
    pointerInput(orientation, isTouch) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (!isTouch(currentEvent)) return@awaitEachGesture
            while (true) {
                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed || change.isConsumed) break
                val moved = change.position - down.position
                if (abs(if (orientation == Orientation.Vertical) moved.y else moved.x) > viewConfiguration.touchSlop) break
                change.consume()
                awaitPointerEvent(PointerEventPass.Final)
                change.giveBack()
            }
        }
    }
}

/** Undoes [PointerInputChange.consume]. Compose has only this deprecated way. */
@Suppress("DEPRECATION")
private fun PointerInputChange.giveBack() {
    consumed.positionChange = false
    consumed.downChange = false
}

/**
 * Compose's draggables use `touchSlop * 0.125 / 18` for a mouse (`mouseToTouchSlopRatio` in its `DragGestureDetector.kt`,
 * internal there). `TouchOnSliderTest` fails if that changes.
 */
private const val TouchToMouseSlop = 18f / 0.125f

/** Gives a finger that arrives as a mouse the touch slop. Read at every move, so a press can set [finger] in time. */
private class FingerSlopConfiguration(private val outer: ViewConfiguration) : ViewConfiguration by outer {
    var finger = false
    override val touchSlop: Float get() = if (finger) outer.touchSlop * TouchToMouseSlop else outer.touchSlop
}

@Composable
internal actual fun FingerTouchSlop(content: @Composable (Modifier) -> Unit) {
    val isTouch = LocalTouchPress.current
    val outer = LocalViewConfiguration.current
    val configuration = remember(outer) { FingerSlopConfiguration(outer) }
    CompositionLocalProvider(LocalViewConfiguration provides configuration) {
        content(
            Modifier.pointerInput(configuration, isTouch) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    configuration.finger = isTouch(currentEvent)
                }
            },
        )
    }
}
