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


package net.bible.android.view.compose

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import net.bible.android.TEST_SDK
import net.bible.sharedcore.reading.ToolbarState
import net.bible.sharedcore.window.WindowLayoutState
import net.bible.sharedcore.window.WindowSnapshot
import net.bible.sharedcore.window.WindowStateValue
import net.bible.sharedcore.window.buildWindowTabBar
import net.bible.sharedui.ProvideAppLocals
import net.bible.sharedui.reading.ReadingToolbar
import net.bible.sharedui.reading.ReadingToolbarCallbacks
import net.bible.sharedui.reading.ReadingToolbarIcons
import net.bible.sharedui.reading.WindowTabBar
import net.bible.sharedui.theme.AbTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #4389 made the title and the window buttons Tab stops on the desktop. On Android they get names and roles only: a new
 * focus stop would change the order a hardware keyboard or a D-pad follows.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [TEST_SDK], application = android.app.Application::class, qualifiers = "land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReadingControlsTouchFocusTest {
    @get:Rule val compose = createComposeRule()

    @Test fun titleAndWindowButtonsAreNamedButtonsButNoFocusStops() {
        val icon = ColorPainter(Color.Gray)
        val windows = listOf("w1", "w2").map {
            WindowSnapshot(it, WindowStateValue.VISIBLE, 1f, true, isPinMode = false, isSynchronised = false, syncGroup = 0, isLinksWindow = it == "w2")
        }
        compose.setContent {
            ProvideAppLocals {
                AbTheme(darkTheme = false, disableAnimations = true) {
                    Column {
                        ReadingToolbar(
                            state = ToolbarState("Gen 1:1", "King James", false, true, true, true, 0, true, true, true),
                            icons = ReadingToolbarIcons(icon, icon, icon, icon, icon, icon, icon, icon, icon),
                            callbacks = ReadingToolbarCallbacks({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}),
                        )
                        WindowTabBar(
                            model = buildWindowTabBar(WindowLayoutState(windows, "w1", null, reverseSplitMode = false, restoreButtonsVisible = true)),
                            onRestore = {}, onWindowLongPress = {}, onAddWindow = {}, onUnMaximise = {}, onToggleCollapse = {},
                            windowLabel = { it.id },
                        )
                    }
                }
            }
        }
        val title = compose.onNodeWithText("Gen 1:1").fetchSemanticsNode().config
        val tab = compose.onNodeWithContentDescription("w2, links window").fetchSemanticsNode().config
        for (control in listOf(title, tab)) {
            assertEquals(Role.Button, control.getOrNull(SemanticsProperties.Role))
            assertNull("no focus stop on touch devices", control.getOrNull(SemanticsProperties.Focused))
        }
        // `selected` would make TalkBack call every other window "not selected".
        assertEquals("active window", compose.onNodeWithText("w1").fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
        assertNull(tab.getOrNull(SemanticsProperties.StateDescription))
        assertNull(tab.getOrNull(SemanticsProperties.Selected))
        // The check can see a focus stop: Material's clickables are ones.
        assertNotNull(compose.onNodeWithContentDescription("Bible").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused))
    }
}
