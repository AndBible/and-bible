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

package net.bible.sharedui.desktop.webengine

import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class PaneFocusTest {
    @AfterTest fun reset() = DesktopWebPaneKeys.resetForTests()

    /** The click that focused the page leaves touch mode behind, in which no focus mark shows (#4389). */
    @OptIn(ExperimentalTestApi::class)
    @Test fun tabPastThePagesEndReachesTheNextButtonAlsoAfterAClick() = runComposeUiTest {
        val pane = PaneFocus(setPageFocus = {})
        lateinit var inputMode: InputModeManager
        setContent {
            inputMode = LocalInputModeManager.current
            pane.BindToComposition()
            Row {
                Box(Modifier.size(10.dp).testTag("before").clickable {})
                Box(Modifier.size(10.dp).focusRequester(pane.requester).onFocusChanged { pane.onFocusChanged(it.isFocused) }.focusable())
                Box(Modifier.size(10.dp).testTag("after").clickable {})
            }
        }
        for ((forward, target) in listOf(true to "after", false to "before")) {
            runOnIdle { pane.requestFocus(); inputMode.requestInputMode(InputMode.Touch) }
            runOnIdle { assertEquals(InputMode.Touch, inputMode.inputMode); pane.onPageTabbedOut(forward) }
            onNodeWithTag(target).assertIsFocused()
            assertEquals(InputMode.Keyboard, inputMode.inputMode, "the focus mark shows")
        }
    }

    /** The page has blurred itself. With nothing else to go to, Compose comes round to the pane, which must focus it again. */
    @OptIn(ExperimentalTestApi::class)
    @Test fun tabPastTheEndOfTheOnlyControlGivesThePageTheKeysBack() = runComposeUiTest {
        val page = mutableListOf<Boolean>()
        val pane = PaneFocus(setPageFocus = { page += it })
        setContent {
            pane.BindToComposition()
            Box(Modifier.size(10.dp).focusRequester(pane.requester).onFocusChanged { pane.onFocusChanged(it.isFocused) }.focusable())
        }
        for (forward in listOf(true, false)) {
            runOnIdle { pane.requestFocus(); page.clear(); pane.onPageTabbedOut(forward) }
            runOnIdle { assertEquals(true, page.lastOrNull(), "forward: $forward, calls: $page") }
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun tabToAnotherControlDoesNotGiveThePageTheKeysBack() = runComposeUiTest {
        val page = mutableListOf<Boolean>()
        val pane = PaneFocus(setPageFocus = { page += it })
        setContent {
            pane.BindToComposition()
            Row {
                Box(Modifier.size(10.dp).focusRequester(pane.requester).onFocusChanged { pane.onFocusChanged(it.isFocused) }.focusable())
                Box(Modifier.size(10.dp).clickable {})
            }
        }
        runOnIdle { pane.requestFocus(); pane.onPageTabbedOut(forward = true) }
        runOnIdle { assertEquals(listOf(true, false), page) }
    }
}
