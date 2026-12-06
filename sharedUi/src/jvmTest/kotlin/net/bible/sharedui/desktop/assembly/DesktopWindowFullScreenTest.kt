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
package net.bible.sharedui.desktop.assembly

import androidx.compose.ui.window.WindowPlacement
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DesktopWindowFullScreenTest {
    private class FakeWindow(override var placement: WindowPlacement = WindowPlacement.Floating) : WindowPlacementAccess

    private class Rig(start: WindowPlacement = WindowPlacement.Floating) {
        val window = FakeWindow(start)
        var leftByOs = 0
        val controller = DesktopWindowFullScreen { leftByOs++ }.also { it.attach(window) }

        /** The OS/window manager changes the placement, then Compose reports it. */
        fun osSets(p: WindowPlacement) { window.placement = p; controller.onPlacementChanged(p) }
    }

    @Test fun enterSetsFullscreenAndExitRestoresFloating() {
        val r = Rig()
        r.controller.setFullScreen(true)
        assertEquals(WindowPlacement.Fullscreen, r.window.placement)
        r.controller.onPlacementChanged(r.window.placement)
        r.controller.setFullScreen(false)
        assertEquals(WindowPlacement.Floating, r.window.placement)
        r.controller.onPlacementChanged(r.window.placement)
        assertEquals(0, r.leftByOs)
    }

    @Test fun exitRestoresMaximized() {
        val r = Rig(WindowPlacement.Maximized)
        r.controller.setFullScreen(true)
        r.controller.setFullScreen(false)
        assertEquals(WindowPlacement.Maximized, r.window.placement)
    }

    @Test fun repeatedEnterKeepsFirstSavedPlacement() {
        val r = Rig(WindowPlacement.Maximized)
        r.controller.setFullScreen(true)
        r.controller.setFullScreen(true)
        r.controller.setFullScreen(false)
        assertEquals(WindowPlacement.Maximized, r.window.placement)
    }

    @Test fun exitWithoutEnterLeavesPlacementAlone() {
        val r = Rig(WindowPlacement.Maximized)
        r.controller.setFullScreen(false)
        assertEquals(WindowPlacement.Maximized, r.window.placement)
    }

    @Test fun osLeavingFullscreenLeavesTheAppFullscreenOnce() {
        val r = Rig()
        r.controller.setFullScreen(true)
        r.controller.onPlacementChanged(WindowPlacement.Fullscreen)
        r.osSets(WindowPlacement.Floating)
        assertEquals(1, r.leftByOs)
        // The app's own reaction (setFullScreen(false)) must not touch the window or loop.
        r.controller.setFullScreen(false)
        assertEquals(WindowPlacement.Floating, r.window.placement)
        r.osSets(WindowPlacement.Floating)
        assertEquals(1, r.leftByOs)
    }

    @Test fun osLeavingToMaximizedIsRespected() {
        val r = Rig()
        r.controller.setFullScreen(true)
        r.osSets(WindowPlacement.Maximized)
        r.controller.setFullScreen(false)
        assertEquals(WindowPlacement.Maximized, r.window.placement)
    }

    @Test fun placementChangesOutsideFullscreenAreIgnored() {
        val r = Rig()
        r.osSets(WindowPlacement.Maximized)
        r.osSets(WindowPlacement.Floating)
        assertEquals(0, r.leftByOs)
    }

    @Test fun osEnteringFullscreenByItselfDoesNotCallBack() {
        val r = Rig()
        r.osSets(WindowPlacement.Fullscreen)
        assertEquals(0, r.leftByOs)
    }

    @Test fun staleNotificationBeforeEnterTakesEffectDoesNotCancel() {
        // Compose reports the old Floating placement once after setFullScreen(true) already requested Fullscreen.
        val r = Rig()
        r.controller.setFullScreen(true)
        r.controller.onPlacementChanged(WindowPlacement.Floating)
        assertEquals(0, r.leftByOs)
        r.controller.onPlacementChanged(WindowPlacement.Fullscreen)
        r.controller.onPlacementChanged(WindowPlacement.Floating)
        assertEquals(1, r.leftByOs)
    }

    @Test fun detachedControllerDoesNothing() {
        val c = DesktopWindowFullScreen {}
        c.setFullScreen(true)
        c.setFullScreen(false)
        assertNull(c.savedPlacement)
    }
}
