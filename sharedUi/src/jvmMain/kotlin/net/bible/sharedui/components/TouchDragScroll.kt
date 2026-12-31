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

import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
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
            val released = verticalDrag(drag.id) { change ->
                velocity.addPointerInputChange(change)
                state.dispatchRawDelta(-change.positionChange().y)
                change.consume()
            }
            if (!released) return@awaitEachGesture
            // The lift counts too: after a finger that stopped before it, nothing goes on by itself.
            currentEvent.changes.firstOrNull { it.id == drag.id }?.let(velocity::addPointerInputChange)
            val max = viewConfiguration.maximumFlingVelocity
            val speed = velocity.calculateVelocity(Velocity(max, max)).y
            running[0] = scope.launch { state.scroll { with(fling) { performFling(-speed) } } }
        }
    }
}
