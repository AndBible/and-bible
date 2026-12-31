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

package net.bible.sharedui.webview

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.dp

/** Low enough for every pane one can read in; WebKit keeps the reading position at such a height. */
internal val WEB_VIEW_MIN_HEIGHT = 64.dp

/**
 * Lays a native web view out at least [WEB_VIEW_MIN_HEIGHT] high, whatever is left for its pane; the part that does not
 * fit is clipped.
 *
 * Compose gives a native view whose node is empty the size 0 x 0, not only the height 0. WebKit then lays the page out
 * for no width, one word per line, and its scroll anchoring moves the page tens of thousands of pixels, where infinite
 * scroll loads chapter after chapter. That happened when an iPhone was turned with the keyboard up: for one frame the
 * landscape pane still had the bottom padding of the portrait keyboard (#4436).
 */
internal fun Modifier.webViewMinHeight(): Modifier = clipToBounds().layout { measurable, constraints ->
    val height = maxOf(constraints.maxHeight, WEB_VIEW_MIN_HEIGHT.roundToPx())
    val placeable = measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
    layout(placeable.width, constraints.maxHeight) { placeable.place(0, 0) }
}
