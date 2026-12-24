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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import net.bible.sharedui.components.dialog.AbDialogShell
import net.bible.sharedui.theme.AbTheme
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** #4355: the desktop scrollbar of a dialog, and the page keys under one. */
@OptIn(ExperimentalTestApi::class, androidx.compose.ui.InternalComposeUiApi::class)
class DialogScrollbarTest {
    @AfterTest
    fun tearDown() = OverlayPresence.resetForTests()

    private var clicks = 0

    private fun ComposeUiTest.dialog(direction: LayoutDirection) = setContent {
        CompositionLocalProvider(LocalDensity provides Density(1f), LocalLayoutDirection provides direction) {
            AbTheme(darkTheme = false) {
                AbDialogShell(onDismissRequest = {}, buttons = {}, content = {
                    repeat(40) { Box(Modifier.fillMaxWidth().height(40.dp).testTag("row$it").clickable { clicks++ }) }
                })
            }
        }
    }

    /** Presses [outward] dp past (negative: short of) the end edge of the first full-width row. */
    private fun ComposeUiTest.pressAtEndEdge(direction: LayoutDirection, outward: Float) =
        onNodeWithTag("row0").performMouseInput {
            val x = if (direction == LayoutDirection.Ltr) width + outward else -outward
            // Low in the viewport: below the thumb, where a press on the track pages down.
            moveTo(Offset(x, 400f)); press(); release()
        }

    private fun ComposeUiTest.rowTop() = onNodeWithTag("row0").getUnclippedBoundsInRoot().top

    private fun theTrackLeavesTheContentAlone(direction: LayoutDirection) = runComposeUiTest {
        dialog(direction)
        val top = rowTop()
        onNodeWithTag("row0").performMouseInput {
            val x = if (direction == LayoutDirection.Ltr) width - 2f else 2f
            moveTo(Offset(x, 20f)); press(); release()
        }
        assertEquals(1, runOnIdle { clicks }, "a control at the end edge did not get its click")
        assertEquals(top, rowTop())
        pressAtEndEdge(direction, outward = 6f)
        waitForIdle()
        assertTrue(rowTop() < top, "no track in the dialog's side padding")
        assertEquals(1, runOnIdle { clicks })
    }

    @Test
    fun theTrackIsBesideTheContent() = theTrackLeavesTheContentAlone(LayoutDirection.Ltr)

    @Test
    fun theTrackIsBesideTheContentRightToLeft() = theTrackLeavesTheContentAlone(LayoutDirection.Rtl)

    @Test
    fun theDatePickerKeepsThePageKeysFromTheListBehindIt() = runComposeUiTest {
        var open by mutableStateOf(false)
        setContent {
            AbTheme(darkTheme = false) {
                Column(Modifier.size(200.dp).abVerticalScroll(rememberScrollState())) {
                    repeat(40) { Text("Row $it", Modifier.height(40.dp)) }
                }
                if (open) AbDatePickerDialog(0L, 0L, "OK", "Cancel", { _, _, _ -> }, {})
            }
        }
        waitForIdle()
        runOnIdle { open = true }
        waitForIdle()
        assertEquals(false, runOnIdle { DesktopScrollKeys.onUnhandledKey(KeyEvent(Key.PageDown, KeyEventType.KeyDown)) })
    }
}
