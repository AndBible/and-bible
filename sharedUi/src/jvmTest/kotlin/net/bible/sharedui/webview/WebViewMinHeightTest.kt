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

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

/** The rectangles are read as Compose's interop holder on iOS reads them for the frame of the native view. */
@OptIn(ExperimentalTestApi::class)
class WebViewMinHeightTest {

    private fun rects(paneHeight: Int): Pair<Rect, Rect> {
        lateinit var node: LayoutCoordinates
        var result: Pair<Rect, Rect>? = null
        runComposeUiTest {
            // Like the turn of the device: first a normal pane, then the height under test.
            val height = mutableStateOf(300)
            setContent {
                Box(Modifier.size(400.dp, height.value.dp)) {
                    Box(Modifier.matchParentSize().webViewMinHeight().onGloballyPositioned { node = it }.fillMaxSize())
                }
            }
            waitForIdle()
            height.value = paneHeight
            waitForIdle()
            runOnIdle {
                val root = node.findRootCoordinates()
                result = root.localBoundingBoxOf(node, clipBounds = false) to root.localBoundingBoxOf(node, clipBounds = true)
            }
        }
        return result!!
    }

    @Test
    fun aPaneWithoutHeightKeepsTheWebViewsWidthAndShowsNothing() {
        val (view, visible) = rects(paneHeight = 0)
        assertEquals(400f to 64f, view.width to view.height)
        assertEquals(0f, visible.height)
    }

    @Test
    fun aPaneLowerThanTheMinimumClipsTheWebView() {
        val (view, visible) = rects(paneHeight = 20)
        assertEquals(400f to 64f, view.width to view.height)
        assertEquals(400f to 20f, visible.width to visible.height)
    }

    @Test
    fun aNormalPaneIsFilledExactly() {
        val (view, visible) = rects(paneHeight = 200)
        assertEquals(Rect(0f, 0f, 400f, 200f), view)
        assertEquals(view, visible)
    }
}
