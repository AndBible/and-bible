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

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import net.bible.sharedcore.ai.reading.AgentLogUiState
import net.bible.sharedui.ai.reading.AGENT_LOG_DRAG_HANDLE_TAG
import net.bible.sharedui.ai.reading.AgentLogPanel
import net.bible.sharedui.reading.WindowButton
import net.bible.sharedui.reading.WindowButtonMode
import net.bible.sharedui.reading.host.paneButtonDrag
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.strings.iosStrings
import net.bible.sharedui.theme.AbTheme
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * #4448: things that are both clicked and dragged up or down, the window button of a pane and the handle of the agent log. A
 * click that moves by a pixel is still a click, also with a mouse, and also where a finger arrives as a mouse.
 */
@OptIn(ExperimentalTestApi::class)
class TouchClickAndDragTest {
    @AfterTest
    fun tearDown() = OverlayPresence.resetForTests()

    private val calls = mutableListOf<String>()

    private fun ComposeUiTest.show(content: @Composable () -> Unit) {
        calls.clear()
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f), LocalStrings provides iosStrings("en")) {
                AbTheme { Box(Modifier.size(400.dp), Alignment.Center) { content() } }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.showButton() = show {
        WindowButton(
            label = "☰", isActive = true, isMinimised = false, isPinned = false, isLinks = false, syncGroup = 0,
            mode = WindowButtonMode.Pane, onClick = { calls += "click" }, onLongPress = { calls += "long" },
            modifier = Modifier.testTag("button").paneButtonDrag("1") { calls += it.name },
        )
    }

    private fun ComposeUiTest.showHandle() = show {
        AgentLogPanel(
            state = AgentLogUiState(visible = true, expanded = true), animateStatus = false,
            statusIcon = rememberVectorPainter(Icons.Default.Build), panelHeightDp = 300f,
            onHeightDragStarted = { calls += "start" }, onHeightDrag = { calls += if (it > 0) "up" else "down" },
            onCollapsedHeightMeasured = {}, onToggleExpanded = { calls += "click" }, onStop = {}, onClose = {},
            onModelSelectorClick = {}, onModelChosen = {}, onModelPickerDismiss = {}, onRawLogClick = {},
        )
    }

    private fun ComposeUiTest.mouse(tag: String, moves: List<Offset>) {
        onNodeWithTag(tag).performMouseInput { moveTo(center); press(); moves.forEach { moveBy(it, 16) }; release() }
        waitForIdle()
    }

    private val trembles = listOf(Offset(0f, 1f), Offset(0f, -1f), Offset(2f, 5f), Offset(-3f, -6f))

    @Test
    fun aClickOnTheWindowButtonMayTremble() = runComposeUiTest {
        showButton()
        trembles.forEach { mouse("button", listOf(it)) }
        assertEquals(List(trembles.size) { "click" }, calls)
    }

    @Test
    fun aDragOnTheWindowButtonMaximisesAndMinimises() = runComposeUiTest {
        showButton()
        mouse("button", List(12) { Offset(0f, -5f) })
        assertEquals(listOf("Maximise"), calls)
        mouse("button", List(12) { Offset(0f, 5f) })
        assertEquals(listOf("Maximise", "Minimise"), calls)
        mouse("button", List(5) { Offset(0f, 5f) })
        assertEquals(listOf("Maximise", "Minimise"), calls, "too short for either, and no click")
    }

    @Test
    fun aRealTouchDragOnTheWindowButtonWorksToo() = runComposeUiTest {
        showButton()
        for (by in listOf(-5f, 5f)) onNodeWithTag("button").performTouchInput { down(center); repeat(12) { moveBy(Offset(0f, by)) }; up() }
        waitForIdle()
        assertEquals(listOf("Maximise", "Minimise"), calls)
    }

    @Test
    fun aClickOnTheLogHandleMayTremble() = runComposeUiTest {
        showHandle()
        trembles.forEach { mouse(AGENT_LOG_DRAG_HANDLE_TAG, listOf(it)) }
        assertEquals(List(trembles.size) { "click" }, calls)
    }

    @Test
    fun aDragOnTheLogHandleStillResizes() = runComposeUiTest {
        showHandle()
        mouse(AGENT_LOG_DRAG_HANDLE_TAG, List(12) { Offset(0f, -5f) })
        assertEquals("start", calls.first())
        assertTrue(calls.size > 5 && calls.drop(1).all { it == "up" }, "$calls")
    }
}
