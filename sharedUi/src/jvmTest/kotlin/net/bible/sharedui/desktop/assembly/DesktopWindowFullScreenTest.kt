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

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DesktopWindowFullScreenTest {
    private class FakeWindow(
        override var placement: WindowPlacement = WindowPlacement.Floating,
        override var position: WindowPosition = WindowPosition(50.dp, 50.dp),
        override var size: DpSize = DpSize(1190.dp, 770.dp),
    ) : WindowPlacementAccess

    private class Rig(start: WindowPlacement = WindowPlacement.Floating) {
        val window = FakeWindow(start)
        var leftByOs = 0
        val controller = DesktopWindowFullScreen(onLeftByOs = { leftByOs++ }).also { it.attach(window) }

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

    @Test fun exitRestoresFloatingBoundsEvenWhenTheWindowMovedWhileFullscreen() {
        val r = Rig()
        r.controller.setFullScreen(true)
        // The window manager reports the fullscreen bounds as the window's position and size.
        r.window.position = WindowPosition(0.dp, 0.dp)
        r.window.size = DpSize(1600.dp, 1000.dp)
        r.controller.setFullScreen(false)
        assertEquals(WindowPosition(50.dp, 50.dp), r.window.position)
        assertEquals(DpSize(1190.dp, 770.dp), r.window.size)
    }

    @Test fun delayedRestoreIsSkippedWhenFullscreenIsEnteredAgainFirst() {
        val queue = mutableListOf<() -> Unit>()
        val window = FakeWindow()
        val c = DesktopWindowFullScreen(later = { queue += it }).also { it.attach(window) }
        c.setFullScreen(true)
        window.position = WindowPosition(0.dp, 0.dp)
        c.setFullScreen(false)
        // Placement is restored at once, the bounds only when the queued action runs.
        assertEquals(WindowPlacement.Floating, window.placement)
        assertEquals(WindowPosition(0.dp, 0.dp), window.position)
        c.setFullScreen(true)
        queue.forEach { it() }
        assertEquals(WindowPosition(0.dp, 0.dp), window.position)
    }

    @Test fun reenteringDuringPendingRestoreKeepsTheOriginalFloatingBounds() {
        val queue = mutableListOf<() -> Unit>()
        val window = FakeWindow()
        val c = DesktopWindowFullScreen(later = { queue += it }).also { it.attach(window) }
        c.setFullScreen(true)
        window.position = WindowPosition(0.dp, 0.dp)
        window.size = DpSize(1600.dp, 1000.dp)
        c.setFullScreen(false)
        // Placement is Floating again but the window still has the fullscreen bounds: entering must not save those.
        c.setFullScreen(true)
        c.setFullScreen(false)
        queue.forEach { it() }
        assertEquals(WindowPosition(50.dp, 50.dp), window.position)
        assertEquals(DpSize(1190.dp, 770.dp), window.size)
    }

    @Test fun fastF11FourTimesEndsWithTheOriginalBounds() {
        val queue = mutableListOf<() -> Unit>()
        val window = FakeWindow()
        val c = DesktopWindowFullScreen(later = { queue += it }).also { it.attach(window) }
        repeat(4) { i ->
            c.setFullScreen(i % 2 == 0)
            if (i % 2 == 0) { window.position = WindowPosition(0.dp, 0.dp); window.size = DpSize(1600.dp, 1000.dp) }
        }
        queue.forEach { it() }
        assertEquals(WindowPlacement.Floating, window.placement)
        assertEquals(WindowPosition(50.dp, 50.dp), window.position)
        assertEquals(DpSize(1190.dp, 770.dp), window.size)
    }

    @Test fun restoreAfterDetachDoesNothing() {
        val queue = mutableListOf<() -> Unit>()
        val window = FakeWindow()
        val c = DesktopWindowFullScreen(later = { queue += it }).also { it.attach(window) }
        c.setFullScreen(true)
        window.position = WindowPosition(0.dp, 0.dp)
        c.setFullScreen(false)
        c.detach()
        queue.forEach { it() }
        assertEquals(WindowPosition(0.dp, 0.dp), window.position)
    }

    @Test fun delayedRestoreAppliesBoundsWhenStillWindowed() {
        val queue = mutableListOf<() -> Unit>()
        val window = FakeWindow()
        val c = DesktopWindowFullScreen(later = { queue += it }).also { it.attach(window) }
        c.setFullScreen(true)
        window.position = WindowPosition(0.dp, 0.dp)
        c.setFullScreen(false)
        queue.forEach { it() }
        assertEquals(WindowPosition(50.dp, 50.dp), window.position)
    }

    @Test fun exitFromMaximizedDoesNotTouchFloatingBounds() {
        val r = Rig(WindowPlacement.Maximized)
        r.controller.setFullScreen(true)
        r.window.position = WindowPosition(0.dp, 0.dp)
        r.controller.setFullScreen(false)
        assertEquals(WindowPosition(0.dp, 0.dp), r.window.position)
    }

    @Test fun unspecifiedPositionIsNotRestored() {
        val r = Rig().also { it.window.position = WindowPosition.PlatformDefault }
        r.controller.setFullScreen(true)
        r.window.position = WindowPosition(0.dp, 0.dp)
        r.controller.setFullScreen(false)
        assertEquals(WindowPosition(0.dp, 0.dp), r.window.position)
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

    @Test fun newWindowCanEnterFullscreenAfterTheOldOneWasDetachedInFullscreen() {
        val r = Rig()
        r.controller.setFullScreen(true)
        r.controller.detach()
        val second = FakeWindow()
        r.controller.attach(second)
        r.controller.setFullScreen(true)
        assertEquals(WindowPlacement.Fullscreen, second.placement)
    }

    @Test fun detachedControllerDoesNothing() {
        val c = DesktopWindowFullScreen()
        c.setFullScreen(true)
        c.setFullScreen(false)
        assertNull(c.savedPlacement)
    }
}
