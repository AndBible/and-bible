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
package net.bible.sharedui.reading

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import net.bible.sharedcore.reading.DrawerGroup
import net.bible.sharedcore.reading.DrawerItem
import net.bible.sharedcore.reading.DrawerMenuState
import net.bible.sharedui.theme.AbTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** #4355: the desktop main menu with the keyboard, in the state a mouse click leaves behind (touch input mode). */
@OptIn(ExperimentalTestApi::class)
class ReadingDrawerKeyboardTest {
    private val scroll = ScrollState(0)
    private var open by mutableStateOf(true)
    private val opened = mutableListOf<String>()
    private val outside = FocusRequester()
    private lateinit var inputMode: InputModeManager

    /** Items 0..19, where 1 is disabled, below a 124dp header in a 400dp high menu. */
    private fun ComposeUiTest.menu(initiallyOpen: Boolean = true) {
        open = initiallyOpen
        setContent {
            inputMode = LocalInputModeManager.current
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                AbTheme(darkTheme = false) {
                    Column {
                        Box(Modifier.size(10.dp).testTag("before").focusRequester(outside).focusable())
                        ReadingDrawerContent(
                            state = DrawerMenuState(
                                appName = "AndBible",
                                groups = (0..19).chunked(5).mapIndexed { g, ids ->
                                    DrawerGroup(if (g == 0) null else "Group $g", ids.map { DrawerItem("i$it", "Item $it", "k", enabled = it != 1) })
                                },
                                versionText = "v",
                            ),
                            icon = { null },
                            onItemClick = { opened += it },
                            modifier = Modifier.width(300.dp).height(400.dp),
                            scrollState = scroll,
                            open = open,
                        )
                    }
                }
            }
        }
        runOnIdle { inputMode.requestInputMode(InputMode.Touch) }
    }

    private fun ComposeUiTest.press(key: Key) {
        onRoot().performKeyInput { pressKey(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.item(i: Int) = onNode(hasClickAction() and hasAnyDescendant(hasText("Item $i")), useUnmergedTree = true)

    @Test
    fun downSkipsDisabledItemsAndEnterOpensTheFocusedOne() = runComposeUiTest {
        menu()
        press(Key.DirectionDown)
        item(0).assertIsFocused()
        press(Key.DirectionDown)
        item(2).assertIsFocused()
        press(Key.DirectionUp)
        press(Key.DirectionUp)
        press(Key.DirectionUp)
        item(0).assertIsFocused()
        press(Key.DirectionDown)
        press(Key.Enter)
        assertEquals(listOf("i2"), opened)
    }

    @Test
    fun downScrollsToTheLastItemAndStaysInTheMenu() = runComposeUiTest {
        menu()
        repeat(25) { press(Key.DirectionDown) }
        item(19).assertIsFocused()
        assertEquals(scroll.maxValue, runOnIdle { scroll.value })
    }

    @Test
    fun pageKeysScrollTheJustOpenedMenuAndDownContinuesFromWhatIsShown() = runComposeUiTest {
        menu()
        press(Key.MoveEnd)
        assertTrue(runOnIdle { scroll.value > 0 && scroll.value == scroll.maxValue })
        val before = scroll.value
        press(Key.DirectionDown)
        assertEquals(before, runOnIdle { scroll.value }, "the first visible item takes the focus, not the menu's first")
        press(Key.MoveHome)
        assertEquals(0, runOnIdle { scroll.value })
    }

    @Test
    fun aClosedMenuTakesNoFocusAndReleasesItWhenClosed() = runComposeUiTest {
        menu(initiallyOpen = false)
        runOnIdle { outside.requestFocus() }
        onNodeWithTag("before").assertIsFocused()
        runOnIdle { open = true }
        waitForIdle()
        onNodeWithTag("before").assertIsNotFocused()
        press(Key.DirectionDown)
        runOnIdle { open = false }
        waitForIdle()
        item(0).assertIsNotFocused()
        press(Key.Enter)
        assertEquals(emptyList(), opened)
    }
}
