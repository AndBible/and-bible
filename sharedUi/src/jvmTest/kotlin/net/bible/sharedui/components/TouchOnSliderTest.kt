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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import net.bible.sharedui.desktop.input.LocalTouchPress
import net.bible.sharedui.theme.AbTheme
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * #4448: a finger on Windows arrives as a mouse, and a mouse drags Material's slider after an eighth of a dp. The slider here
 * is the settings' own row in a list that scrolls. Only [LocalTouchPress] tells a finger from a mouse.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalMaterial3Api::class)
class TouchOnSliderTest {
    @AfterTest
    fun tearDown() = OverlayPresence.resetForTests()

    private var value by mutableIntStateOf(50)
    private var changes = 0

    private val slider = SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)

    @Composable
    private fun SliderRow() = AbSliderRow(
        label = "Size", value = value, valueRange = 0f..100f, valueLabel = "",
        onValueChange = { value = it; changes++ }, onPreviewValueChange = { changes++ },
    )

    private fun ComposeUiTest.show(touch: Boolean = true, content: @Composable () -> Unit) {
        value = 50
        changes = 0
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f), LocalTouchPress provides { touch }) {
                AbTheme { Box(Modifier.size(400.dp)) { content() } }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.showColumn(touch: Boolean = true) = ScrollState(300).also { state ->
        show(touch) {
            Column(Modifier.size(400.dp).abVerticalScroll(state)) {
                Box(Modifier.size(450.dp))
                SliderRow()
                Box(Modifier.size(1000.dp))
            }
        }
    }

    /** From [x] on the slider by [by] in small steps, with up to [wobble] sideways, then [after], then a rest and the lift. */
    private fun ComposeUiTest.drag(by: Offset, wobble: Float = 0f, after: Offset = Offset.Zero, x: Float = 0.25f) {
        onNode(slider).performMouseInput {
            val from = Offset(width * x, height / 2f)
            val across = if (by.x == 0f) Offset(wobble, 0f) else Offset(0f, wobble)
            // The list moves the slider under the finger, so the finger's place is counted in its steps.
            var at = Offset.Zero
            moveTo(from); press()
            fun to(next: Offset) { moveBy(next - at, 12); at = next }
            for (i in 1..40) to(by * (i / 40f) + across * (if (i % 4 < 2) 1f else 0.5f))
            for (i in 1..10) to(by + across + after * (i / 10f))
            advanceEventTime(500); release()
        }
        waitForIdle()
    }

    private val wobbles = listOf(0f, 1f, 3f)

    @Test
    fun aFingerDragOnTheSliderScrollsTheColumn() = wobbles.forEach { wobble ->
        listOf(1, -1).forEach { side ->
            runComposeUiTest {
                val state = showColumn()
                drag(Offset(0f, -120f), wobble * side)
                assertTrue(state.value - 300 in 90..120, "up, wobble ${wobble * side}: ${state.value}")
                drag(Offset(0f, 120f), wobble * side)
                assertTrue(state.value - 300 in -30..30, "down, wobble ${wobble * side}: ${state.value}")
                assertEquals(50, value)
                assertEquals(0, changes)
            }
        }
    }

    @Test
    fun aFingerDragOnTheSliderScrollsALazyList() = wobbles.forEach { wobble ->
        runComposeUiTest {
            val state = LazyListState(3)
            show {
                LazyColumn(Modifier.size(400.dp).volumeScrollTarget(state), state) {
                    items(5) { Box(Modifier.fillMaxWidth().height(100.dp)) }
                    item { SliderRow() }
                    items(20) { Box(Modifier.fillMaxWidth().height(100.dp)) }
                }
            }
            drag(Offset(0f, -150f), wobble)
            assertTrue(state.firstVisibleItemIndex >= 4, "wobble $wobble: ${state.firstVisibleItemIndex}")
            assertEquals(0, changes)
        }
    }

    @Test
    fun aFingerDragOnTheSliderScrollsASheet() = wobbles.forEach { wobble ->
        runComposeUiTest {
            val state = ScrollState(200)
            var dismissed = 0
            show {
                AbModalBottomSheet(onDismissRequest = { dismissed++ }, showDragHandle = false) {
                    Column(Modifier.fillMaxWidth().sheetScroll(state)) {
                        Box(Modifier.size(400.dp))
                        SliderRow()
                        Box(Modifier.size(1000.dp))
                    }
                }
            }
            drag(Offset(0f, -80f), wobble)
            assertTrue(state.value - 200 in 50..80, "wobble $wobble: ${state.value}")
            assertEquals(0, changes)
            drag(Offset(120f, 0f), wobble, x = 0.5f)
            assertTrue(value in 60..80, "sideways, wobble $wobble: $value")
            assertEquals(0, dismissed)
        }
    }

    @Test
    fun aScrollThatTurnsSidewaysStaysAScroll() = runComposeUiTest {
        val state = showColumn()
        drag(Offset(0f, -100f), 1f, after = Offset(120f, 0f))
        assertTrue(state.value - 300 in 70..100, "${state.value}")
        assertEquals(0, changes)
    }

    @Test
    fun aSidewaysMouseDragMovesTheSlider() = runComposeUiTest {
        val state = showColumn(touch = false)
        drag(Offset(180f, 0f), 3f)
        assertTrue(value in 70..80, "$value")
        assertEquals(300, state.value)
    }

    /** As on a phone, the touch slop's part of the way is lost. */
    @Test
    fun aSidewaysFingerDragMovesTheSliderAsFarAsOnAPhone() {
        var phone = 0
        runComposeUiTest {
            showColumn(touch = false)
            onNode(slider).performTouchInput {
                down(Offset(width * 0.25f, height / 2f)); repeat(40) { moveBy(Offset(4.5f, 0f), 12) }; up()
            }
            waitForIdle()
            phone = value
        }
        assertTrue(phone in 60..75, "phone: $phone")
        wobbles.forEach { wobble ->
            runComposeUiTest {
                val state = showColumn()
                drag(Offset(180f, 0f), wobble)
                assertTrue(abs(value - phone) <= 1, "wobble $wobble: $value, on a phone $phone")
                assertEquals(300, state.value)
            }
        }
    }

    @Test
    fun aTapSetsTheSliderAlsoWhenItTrembles() = listOf(true, false).forEach { touch ->
        listOf(Offset.Zero, Offset(2f, 1f), Offset(-3f, 5f), Offset(0f, -6f)).forEach { tremble ->
            runComposeUiTest {
                val state = showColumn(touch)
                onNode(slider).performMouseInput {
                    moveTo(Offset(width * 0.25f, height / 2f)); press()
                    if (tremble != Offset.Zero) { moveBy(tremble / 2f, 16); moveBy(tremble / 2f, 16) }
                    advanceEventTime(30); release()
                }
                waitForIdle()
                assertTrue(abs(value - 24) <= 2, "touch $touch, tremble $tremble: $value")
                assertEquals(300, state.value)
            }
        }
    }

    @Test
    fun aMouseStillDragsTheSliderAtOnce() = runComposeUiTest {
        val state = showColumn(touch = false)
        onNode(slider).performMouseInput {
            moveTo(Offset(width * 0.25f, height / 2f)); press(); moveBy(Offset(1f, 0f), 16); moveBy(Offset(0f, -100f), 16)
        }
        waitForIdle()
        assertTrue(changes > 0, "one pixel is a drag")
        onNode(slider).performMouseInput { release() }
        waitForIdle()
        assertTrue(abs(value - 24) <= 2, "$value")
        assertEquals(300, state.value)
    }

    /** A finger must not leave its slop behind for the mouse. */
    @Test
    fun aMouseAfterAFingerHasItsOwnSlop() = runComposeUiTest {
        var touch = true
        val state = ScrollState(300)
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f), LocalTouchPress provides { touch }) {
                AbTheme {
                    Column(Modifier.size(400.dp).abVerticalScroll(state)) {
                        Box(Modifier.size(450.dp)); SliderRow(); Box(Modifier.size(1000.dp))
                    }
                }
            }
        }
        drag(Offset(0f, -40f), 1f)
        assertEquals(0, changes)
        touch = false
        drag(Offset(8f, 0f), 0f)
        assertTrue(changes > 1, "a drag shorter than the touch slop: $changes changes")
    }
}
