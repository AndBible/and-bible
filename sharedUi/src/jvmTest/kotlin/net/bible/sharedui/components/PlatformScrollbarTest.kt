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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import net.bible.service.common.DisplayColorMode
import net.bible.sharedui.theme.AbTheme
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** #4355: the desktop scrollbar and page keys every shared scroll container gets from [platformScrollbar]. */
@OptIn(ExperimentalTestApi::class, androidx.compose.ui.InternalComposeUiApi::class)
class PlatformScrollbarTest {
    @AfterTest
    fun tearDown() = OverlayPresence.resetForTests()

    private var clicks = 0

    /** A 200x200 viewport at density 1; the window's unhandled-key hook is the root handler, as in `Main.kt`. */
    private fun ComposeUiTest.show(rtl: Boolean = false, dark: Boolean = false, mono: Boolean = false, content: @Composable () -> Unit) = setContent {
        CompositionLocalProvider(
            LocalDensity provides Density(1f),
            LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
        ) {
            AbTheme(darkTheme = dark, colorMode = if (mono) DisplayColorMode.MONOCHROME else DisplayColorMode.NORMAL) {
                Box(Modifier.size(200.dp).background(MaterialTheme.colorScheme.surface).testTag("view")) { content() }
            }
        }
    }

    @Composable
    private fun Rows(state: ScrollState, count: Int) {
        Column(Modifier.size(200.dp).abVerticalScroll(state)) {
            repeat(count) { Box(Modifier.fillMaxWidth().height(50.dp).clickable { clicks++ }) }
        }
    }

    private fun ComposeUiTest.drag(from: Offset, to: Offset) = onNodeWithTag("view").performMouseInput {
        moveTo(from); press(); moveTo((from + to) / 2f); moveTo(to); release()
    }

    /** The columns of the view that hold anything else than the background, at the height [y]. */
    private fun ComposeUiTest.inkedColumns(y: Int): List<Int> {
        val map = onNodeWithTag("view").captureToImage().toPixelMap()
        val paper = map[100, y]
        return (0 until map.width).filter { map[it, y] != paper }
    }

    @Test
    fun draggingTheThumbToTheBottomScrollsAColumnToItsEnd() = runComposeUiTest {
        val state = ScrollState(0)
        show { Rows(state, 20) }
        drag(Offset(194f, 10f), Offset(194f, 199f))
        assertEquals(state.maxValue, runOnIdle { state.value })
        assertEquals(0, clicks, "the row under the scrollbar was clicked")
    }

    @Test
    fun draggingTheThumbScrollsALazyListToItsEnd() = runComposeUiTest {
        val state = LazyListState()
        show {
            LazyColumn(Modifier.size(200.dp).volumeScrollTarget(state), state) {
                items(100) { Box(Modifier.fillMaxWidth().height(if (it % 3 == 0) 30.dp else 60.dp)) }
            }
        }
        drag(Offset(194f, 5f), Offset(194f, 199f))
        assertTrue(runOnIdle { !state.canScrollForward && state.canScrollBackward })
    }

    @Test
    fun aPressOnTheTrackScrollsOnePage() = runComposeUiTest {
        val state = ScrollState(0)
        show { Rows(state, 20) }
        onNodeWithTag("view").performMouseInput { moveTo(Offset(194f, 190f)); press(); release() }
        assertEquals(180, runOnIdle { state.value })
        assertEquals(0, clicks)
    }

    @Test
    fun theScrollbarIsOnTheEndSideAndRtlDragsItOnTheLeft() = runComposeUiTest {
        val state = ScrollState(0)
        show(rtl = true) { Rows(state, 20) }
        val inked = inkedColumns(10)
        assertTrue(inked.isNotEmpty() && inked.all { it < 12 }, "$inked")
        drag(Offset(6f, 10f), Offset(6f, 199f))
        assertEquals(state.maxValue, runOnIdle { state.value })
    }

    @Test
    fun contentThatFitsHasNoScrollbarAndKeepsItsClicks() = runComposeUiTest {
        val state = ScrollState(0)
        show { Rows(state, 4) }
        assertEquals(emptyList(), inkedColumns(10))
        onNodeWithTag("view").performMouseInput { moveTo(Offset(194f, 10f)); press(); release() }
        assertEquals(1, runOnIdle { clicks })
    }

    @Test
    fun theThumbIsVisibleInTheDarkTheme() = runComposeUiTest {
        show(dark = true) { Rows(ScrollState(0), 20) }
        val inked = inkedColumns(10)
        assertTrue(inked.isNotEmpty() && inked.all { it >= 188 }, "$inked")
    }

    @Test
    fun pageKeysScrollTheListThatHoldsTheFocus() = runComposeUiTest {
        val state = ScrollState(0)
        val focus = FocusRequester()
        show {
            Column(Modifier.size(200.dp).abVerticalScroll(state)) {
                Box(Modifier.size(50.dp).focusRequester(focus).focusable())
                repeat(19) { Box(Modifier.size(50.dp)) }
            }
        }
        runOnIdle { focus.requestFocus() }
        fun press(key: Key): Int {
            onNodeWithTag("view").performKeyInput { pressKey(key) }
            return runOnIdle { state.value }
        }
        // Compose's own scrollable already pages by the whole viewport when the focus is inside it.
        assertEquals(200, press(Key.PageDown))
        assertEquals(0, press(Key.PageUp))
        assertEquals(state.maxValue, press(Key.MoveEnd))
        assertEquals(0, press(Key.MoveHome))
    }

    @Test
    fun aTextFieldInTheListKeepsHomeAndEnd() = runComposeUiTest {
        val state = ScrollState(0)
        val focus = FocusRequester()
        show {
            Column(Modifier.size(200.dp).abVerticalScroll(state)) {
                BasicTextField("query", {}, Modifier.focusRequester(focus))
                repeat(19) { Box(Modifier.size(50.dp)) }
            }
        }
        runOnIdle { focus.requestFocus() }
        onNodeWithTag("view").performKeyInput { pressKey(Key.MoveEnd); pressKey(Key.PageDown) }
        assertEquals(0, runOnIdle { state.value })
    }

    /** What the window does with a key no element consumed (`DesktopReadingInputImpl.onKeyEvent`). */
    private fun ComposeUiTest.unhandled(focus: FocusRequester, key: Key) {
        runOnIdle { focus.requestFocus() }
        onNodeWithTag("outside").performKeyInput { pressKey(key) }
        waitForIdle()
    }

    @Composable
    private fun Outside(focus: FocusRequester) =
        Box(Modifier.size(1.dp).testTag("outside").onKeyEvent(DesktopScrollKeys::onUnhandledKey).focusRequester(focus).focusable())

    @Test
    fun unhandledPageKeysGoToTheListOfTheTopmostOverlay() = runComposeUiTest {
        val screen = ScrollState(0)
        val sheet = ScrollState(0)
        val focus = FocusRequester()
        var overlay by mutableStateOf(false)
        var overlayRows by mutableStateOf(20)
        show {
            Outside(focus)
            Rows(screen, 20)
            if (overlay) {
                TrackOverlay()
                Rows(sheet, overlayRows)
            }
        }
        unhandled(focus, Key.PageDown)
        assertEquals(180 to 0, screen.value to sheet.value)
        runOnIdle { overlay = true }
        unhandled(focus, Key.PageDown)
        assertEquals(180 to 180, screen.value to sheet.value)
        // A sheet whose content fits still covers the list behind it.
        runOnIdle { overlayRows = 1 }
        unhandled(focus, Key.PageDown)
        assertEquals(180, screen.value)
        runOnIdle { overlay = false }
        unhandled(focus, Key.PageDown)
        assertEquals(360, screen.value)
    }

    private fun ComposeUiTest.unhandledPageDown(): Boolean = runOnIdle {
        DesktopScrollKeys.onUnhandledKey(KeyEvent(Key.PageDown, KeyEventType.KeyDown))
    }.also { waitForIdle() }

    @Test
    fun aShortMenuKeepsThePageKeysFromTheListBehindIt() = runComposeUiTest {
        val screen = ScrollState(0)
        var open by mutableStateOf(true)
        show {
            Rows(screen, 20)
            AbDropdownMenu(expanded = open, onDismissRequest = {}) { Text("Only item") }
        }
        waitForIdle()
        assertEquals(false, unhandledPageDown())
        assertEquals(0, screen.value)
        runOnIdle { open = false }
        waitForIdle()
        assertEquals(true, unhandledPageDown())
        assertEquals(180, screen.value)
    }

    @Test
    fun aListOpenedUnderAClosingMenuIsStillCoveredByTheNextDialog() = runComposeUiTest {
        val screen = ScrollState(0)
        var menu by mutableStateOf(true)
        var list by mutableStateOf(false)
        var dialog by mutableStateOf(false)
        show {
            if (menu) TrackOverlay()
            if (list) Rows(screen, 20)
            if (dialog) TrackOverlay()
        }
        for (step in listOf({ list = true }, { menu = false }, { dialog = true })) {
            runOnIdle(step)
            waitForIdle()
        }
        assertEquals(false, unhandledPageDown())
        assertEquals(0, screen.value)
    }

    @Test
    fun aLongDropdownFieldScrollsWithThePageKeys() = runComposeUiTest {
        show { AbDropdownField("Field", 0, (0..60).toList(), { "Option $it" }, {}) }
        onNodeWithTag("view").performMouseInput { moveTo(Offset(60f, 40f)); press(); release() }
        waitForIdle()
        onNodeWithText("Option 60").assertIsNotDisplayed()
        runOnIdle { DesktopScrollKeys.onUnhandledKey(KeyEvent(Key.MoveEnd, KeyEventType.KeyDown)) }
        waitForIdle()
        onNodeWithText("Option 60").assertIsDisplayed()
    }

    @Test
    fun theMonochromeThumbIsPlainInk() = runComposeUiTest {
        show(mono = true) { Rows(ScrollState(0), 20) }
        val map = onNodeWithTag("view").captureToImage().toPixelMap()
        assertEquals(Color.Black, map[194, 20])
    }

    @Test
    fun anOpenDropdownMenuScrollsWithTheThumbAndThePageKeys() = runComposeUiTest {
        val state = ScrollState(0)
        show {
            AbDropdownMenu(expanded = true, onDismissRequest = {}, modifier = Modifier.testTag("menu"), scrollState = state) {
                repeat(60) { Text("Item $it", Modifier.height(48.dp)) }
            }
        }
        waitForIdle()
        // Nothing inside a menu opened with the mouse has the focus, so the window offers it the key.
        assertTrue(runOnIdle { DesktopScrollKeys.onUnhandledKey(KeyEvent(Key.PageDown, KeyEventType.KeyDown)) })
        assertTrue(runOnIdle { state.value } > 0)
        onNodeWithTag("menu").performMouseInput {
            moveTo(Offset(width - 6f, height - 20f)); press(); release()
        }
        val paged = runOnIdle { state.value }
        assertTrue(paged > 200, "$paged")
    }
}
