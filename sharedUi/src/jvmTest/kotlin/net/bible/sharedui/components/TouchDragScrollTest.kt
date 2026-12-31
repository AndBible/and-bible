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

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import net.bible.sharedui.desktop.input.LocalTouchPress
import net.bible.sharedui.theme.AbTheme
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * #4438: Windows delivers a finger as mouse events, which Compose's scroll containers ignore. The events are the same
 * here for a finger and a mouse, as on Windows; only [LocalTouchPress] tells them apart.
 */
@OptIn(ExperimentalTestApi::class)
class TouchDragScrollTest {
    @AfterTest
    fun tearDown() = OverlayPresence.resetForTests()

    private var clicks = 0

    private fun ComposeUiTest.show(touch: Boolean = true, content: @Composable () -> Unit) = setContent {
        CompositionLocalProvider(LocalDensity provides Density(1f), LocalTouchPress provides { touch }) {
            AbTheme { Box(Modifier.size(200.dp).testTag("view")) { content() } }
        }
    }

    @Composable
    private fun Rows(state: ScrollState, count: Int = 20) {
        Column(Modifier.size(200.dp).abVerticalScroll(state)) {
            repeat(count) { Box(Modifier.fillMaxWidth().height(50.dp).clickable { clicks++ }) }
        }
    }

    /** Ends with a pause under the finger, so that no fling follows. */
    private fun ComposeUiTest.drag(from: Offset, to: Offset) = onNodeWithTag("view").performMouseInput {
        moveTo(from); press()
        for (i in 1..10) moveTo(from + (to - from) * (i / 10f), 16)
        advanceEventTime(500); moveTo(to); release()
    }

    @Test
    fun aFingerDragScrollsAColumnAndDoesNotClickTheRow() = runComposeUiTest {
        val state = ScrollState(0)
        show { Rows(state) }
        drag(Offset(100f, 180f), Offset(100f, 60f))
        assertTrue(runOnIdle { state.value } in 90..120, "scrolled to ${state.value}")
        assertEquals(0, clicks)
        drag(Offset(100f, 20f), Offset(100f, 190f))
        assertEquals(0, runOnIdle { state.value })
        assertEquals(0, clicks)
    }

    @Test
    fun aFingerDragScrollsALazyList() = runComposeUiTest {
        val state = LazyListState()
        show {
            LazyColumn(Modifier.size(200.dp).volumeScrollTarget(state), state) {
                items(100) { Box(Modifier.fillMaxWidth().height(50.dp).clickable { clicks++ }) }
            }
        }
        drag(Offset(100f, 180f), Offset(100f, 30f))
        assertTrue(runOnIdle { state.firstVisibleItemIndex } >= 2)
        assertEquals(0, clicks)
    }

    @Test
    fun aTapAndASmallTrembleStillClick() = runComposeUiTest {
        val state = ScrollState(0)
        show { Rows(state) }
        onNodeWithTag("view").performMouseInput { moveTo(Offset(100f, 100f)); press(); moveTo(Offset(103f, 106f)); release() }
        assertEquals(1, runOnIdle { clicks })
        assertEquals(0, state.value)
    }

    @Test
    fun aSidewaysDragDoesNotScroll() = runComposeUiTest {
        val state = ScrollState(0)
        show { Rows(state) }
        drag(Offset(20f, 100f), Offset(150f, 110f))
        assertEquals(0, runOnIdle { state.value })
    }

    @Test
    fun aQuickFlickKeepsScrolling() = runComposeUiTest {
        val state = ScrollState(0)
        show { Rows(state, 200) }
        onNodeWithTag("view").performMouseInput {
            moveTo(Offset(100f, 190f)); press()
            for (i in 1..10) moveTo(Offset(100f, 190f - 15f * i), 10)
            release()
        }
        assertTrue(runOnIdle { state.value } > 200, "no fling: ${state.value}")
        assertEquals(0, clicks)
    }

    @Test
    fun aMouseDragStillDoesNotScroll() = runComposeUiTest {
        val state = ScrollState(0)
        show(touch = false) { Rows(state) }
        drag(Offset(100f, 180f), Offset(100f, 60f))
        assertEquals(0, runOnIdle { state.value })
    }

    @Test
    fun theInnerOfTwoNestedContainersScrolls() = runComposeUiTest {
        val outer = ScrollState(0)
        val inner = ScrollState(0)
        show {
            Column(Modifier.size(200.dp).abVerticalScroll(outer)) {
                Column(Modifier.size(150.dp).abVerticalScroll(inner)) { repeat(20) { Box(Modifier.size(50.dp)) } }
                repeat(20) { Box(Modifier.size(50.dp)) }
            }
        }
        drag(Offset(50f, 140f), Offset(50f, 40f))
        assertTrue(runOnIdle { inner.value } > 50)
        assertEquals(0, outer.value)
    }

    @Test
    fun contentThatFitsLeavesTheDragToItsParent() = runComposeUiTest {
        val outer = ScrollState(0)
        val inner = ScrollState(0)
        show {
            Column(Modifier.size(200.dp).abVerticalScroll(outer)) {
                Column(Modifier.size(150.dp).abVerticalScroll(inner)) { Box(Modifier.size(50.dp)) }
                repeat(20) { Box(Modifier.size(50.dp)) }
            }
        }
        drag(Offset(50f, 140f), Offset(50f, 40f))
        assertTrue(runOnIdle { outer.value } > 50)
    }
}
