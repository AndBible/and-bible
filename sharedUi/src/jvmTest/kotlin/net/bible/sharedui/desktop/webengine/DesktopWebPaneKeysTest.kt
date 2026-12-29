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

import net.bible.sharedui.components.OverlayPresence
import javax.swing.SwingUtilities
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopWebPaneKeysTest {
    private val a = Any()
    private val b = Any()

    /** As in the app: nothing posted to the event thread can run in the middle of [block]. */
    private fun onEventThread(block: () -> Unit) = SwingUtilities.invokeAndWait(block)

    /** Waits for what the calls before it posted to the event thread. */
    private fun settle() = onEventThread {}

    @AfterTest fun clear() { DesktopWebPaneKeys.focusLost(a); DesktopWebPaneKeys.focusLost(b) }

    @Test fun ownsKeysWhileAPaneHoldsFocus() {
        assertFalse(DesktopWebPaneKeys.ownsKeys)
        DesktopWebPaneKeys.focusGained(a)
        assertTrue(DesktopWebPaneKeys.ownsKeys)
        DesktopWebPaneKeys.focusLost(a)
        assertFalse(DesktopWebPaneKeys.ownsKeys)
    }

    @Test fun blurOfAnotherPaneDoesNotClearTheCurrentOwner() {
        DesktopWebPaneKeys.focusGained(a)
        DesktopWebPaneKeys.focusGained(b) // focus moved a -> b; a's blur arrives after b's gain
        DesktopWebPaneKeys.focusLost(a)
        assertTrue(DesktopWebPaneKeys.ownsKeys)
        DesktopWebPaneKeys.focusLost(b)
        assertFalse(DesktopWebPaneKeys.ownsKeys)
    }

    /** WebView2: the page's own window has the keys, so a key that Compose sees belongs to the window's shortcuts. */
    @Test fun aPaneThatForwardsNoKeysLeavesThemToTheWindow() {
        val pane = PaneFocus(forwardsKeys = false, setPageFocus = {})
        pane.onFocusChanged(true)
        assertTrue(DesktopWebPaneKeys.paneFocused)
        assertFalse(DesktopWebPaneKeys.ownsKeys)
        pane.release()
        assertFalse(DesktopWebPaneKeys.paneFocused)
    }

    /** The search row stays open under a sheet: the sheet's end borrows nothing, and a click takes borrowed keys back (#4389). */
    @Test fun onlyAnOverlayThatOpensBorrowsTheKeys() {
        val page = mutableListOf<Boolean>()
        val pane = PaneFocus(forwardsKeys = false, setPageFocus = { page += it })
        try {
            DesktopWebPaneKeys.resetForTests()
            OverlayPresence.opened(); OverlayPresence.opened()
            pane.onFocusChanged(true)
            OverlayPresence.closed(); settle()
            assertEquals(listOf(true), page)

            OverlayPresence.opened()
            pane.requestFocus()
            assertEquals(listOf(true, false, true), page)
            OverlayPresence.opened()
            assertEquals(listOf(true, false, true, false), page, "the next menu gets the keys too")
        } finally {
            pane.release()
            DesktopWebPaneKeys.resetForTests()
        }
    }

    /** A menu is a layer that takes no focus from the pane, so the page's own window has to let go of the keys (#4389). */
    @Test fun aPaneThatForwardsNoKeysLendsThemToAnOverlay() {
        val page = mutableListOf<Boolean>()
        val pane = PaneFocus(forwardsKeys = false, setPageFocus = { page += it })
        try {
            DesktopWebPaneKeys.resetForTests()
            OverlayPresence.opened() // the search row: the pane is used beside it
            pane.onFocusChanged(true)
            OverlayPresence.opened()
            assertEquals(listOf(true, false), page)
            pane.onWindowFocused()
            assertEquals(listOf(true, false), page, "the menu keeps the keys")
            onEventThread { OverlayPresence.closed(); OverlayPresence.opened() }; settle() // on to another overlay
            assertEquals(listOf(true, false), page)
            OverlayPresence.closed(); settle()
            assertEquals(listOf(true, false, true), page)
            pane.onWindowFocused()
            assertEquals(listOf(true, false, true, true), page)

            OverlayPresence.opened()
            pane.onFocusChanged(false) // a sheet that takes the focus itself
            OverlayPresence.closed(); settle()
            assertEquals(listOf(true, false, true, true, false, false), page)
        } finally {
            pane.release()
            DesktopWebPaneKeys.resetForTests()
        }
    }

    @Test fun windowHandlerRunsOnlyWhenNoPaneOwnsKeys() {
        var calls = 0
        assertTrue(DesktopWebPaneKeys.windowKey { calls++; true })
        assertEquals(1, calls)
        DesktopWebPaneKeys.focusGained(a)
        assertFalse(DesktopWebPaneKeys.windowKey { calls++; true })
        assertEquals(1, calls)
    }
}
