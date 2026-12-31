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

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.material3.DrawerState
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalViewConfiguration

/**
 * For a Material component that is itself draggable, such as a slider: a finger on Windows drags it only after the touch
 * slop, as on a phone (#4448). Compose takes that finger for a mouse, whose slop is next to nothing, so the component would
 * win every gesture over the list around it. A mouse keeps its own slop. Android and iOS only call [content].
 *
 * [content] must put the given modifier on the component. Everything in it gets the changed slop; where that is not wanted,
 * provide the outer `LocalViewConfiguration` again. For the content of a sheet use [fingerDragSlop]:
 * a modal sheet is a window of its own, which this does not reach.
 */
@Composable
internal expect fun FingerTouchSlop(content: @Composable (Modifier) -> Unit)

/** Material's [ModalNavigationDrawer], which a finger on Windows drags only after the touch slop, from the menu and from the scrim. */
@Composable
internal fun AbNavigationDrawer(
    drawerState: DrawerState,
    gesturesEnabled: Boolean,
    scrimColor: Color,
    drawerContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val outer = LocalViewConfiguration.current
    FingerTouchSlop { slop ->
        ModalNavigationDrawer(
            modifier = modifier.then(slop),
            drawerState = drawerState,
            gesturesEnabled = gesturesEnabled,
            scrimColor = scrimColor,
            drawerContent = { CompositionLocalProvider(LocalViewConfiguration provides outer, drawerContent) },
        ) { CompositionLocalProvider(LocalViewConfiguration provides outer, content) }
    }
}

/**
 * Compose's `detectVerticalDragGestures`, but a mouse too has the touch slop. For something that is clicked as well as
 * dragged: with the mouse's own slop, a click that moves by one pixel becomes a drag and is lost (#4448).
 */
internal suspend fun PointerInputScope.detectVerticalDragAfterTouchSlop(
    onDragStart: () -> Unit = {},
    onDragEnd: () -> Unit = {},
    onDragCancel: () -> Unit = {},
    onDrag: (Float) -> Unit,
) = awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false)
    var over = 0f
    val drag = awaitVerticalTouchSlopOrCancellation(down.id) { change, by -> change.consume(); over = by } ?: return@awaitEachGesture
    onDragStart()
    onDrag(over)
    val lifted = verticalDrag(drag.id) { onDrag(it.positionChange().y); it.consume() }
    if (lifted) onDragEnd() else onDragCancel()
}
