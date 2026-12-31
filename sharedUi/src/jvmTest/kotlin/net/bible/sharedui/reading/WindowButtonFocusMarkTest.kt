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

import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertTrue
import net.bible.service.common.DisplayColorMode
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.strings.iosStrings
import net.bible.sharedui.theme.AbTheme

/** #4389: the focused window button must not look like the active one, whose own sign in monochrome is a heavier border. */
@OptIn(ExperimentalTestApi::class)
class WindowButtonFocusMarkTest {
    /** The active window's button without the focus, and another window's button with it. */
    private fun ComposeUiTest.buttons(dark: Boolean) {
        setContent {
            CompositionLocalProvider(LocalStrings provides iosStrings("en")) {
                AbTheme(darkTheme = dark, colorMode = DisplayColorMode.MONOCHROME) {
                    Row {
                        for (active in listOf(false, true)) WindowButton(
                            label = "KJV", isActive = active, isMinimised = false, isPinned = false, isLinks = false, syncGroup = 0,
                            mode = WindowButtonMode.Rail, onClick = {}, onLongPress = {}, modifier = Modifier.testTag("$active"),
                        )
                    }
                }
            }
        }
        onNode(isRoot()).performKeyInput { pressKey(Key.Tab) }
        waitForIdle()
        onNodeWithTag("false").assertIsFocused()
    }

    /** With the exact workspace color the active button may be as dark as the light theme's text. */
    @Test fun theMarkShowsOnAnActiveButtonOfAnyColor() = runComposeUiTest {
        val navy = 0xFF000050.toInt()
        setContent {
            CompositionLocalProvider(LocalStrings provides iosStrings("en")) {
                AbTheme(seedArgb = navy, darkTheme = false, exactWorkspaceColor = true) {
                    WindowButton(
                        label = "", isActive = true, isMinimised = false, isPinned = false, isLinks = false, syncGroup = 0,
                        mode = WindowButtonMode.Rail, onClick = {}, onLongPress = {}, modifier = Modifier.testTag("button"),
                    )
                }
            }
        }
        val before = lightness("button")
        onNode(isRoot()).performKeyInput { pressKey(Key.Tab) }
        waitForIdle()
        onNodeWithTag("button").assertIsFocused()
        val after = lightness("button")
        assertTrue(after > before + 0.03f, "before=$before after=$after")
    }

    private fun ComposeUiTest.lightness(tag: String): Float {
        val pixels = onNodeWithTag(tag).captureToImage().toPixelMap()
        var sum = 0f
        for (x in 0 until pixels.width) for (y in 0 until pixels.height) sum += pixels[x, y].luminance()
        return sum / (pixels.width * pixels.height)
    }

    @Test fun monochromeSwapsInkAndPaperOfTheFocusedButton() {
        for (dark in listOf(false, true)) runComposeUiTest {
            buttons(dark)
            val focused = lightness("false")
            val active = lightness("true")
            assertTrue(if (dark) focused > 0.6f && active < 0.4f else focused < 0.4f && active > 0.6f, "dark=$dark focused=$focused active=$active")
        }
    }
}
