package net.bible.desktop.webview2

import java.awt.event.MouseEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import net.bible.desktop.webview2.TouchPhase.CANCEL
import net.bible.desktop.webview2.TouchPhase.DOWN
import net.bible.desktop.webview2.TouchPhase.LONG_PRESS
import net.bible.desktop.webview2.TouchPhase.UP
import net.bible.desktop.webview2.TouchPhase.UPDATE

/** #4438: which AWT mouse events of a pane are a finger, and what the page gets for them. */
class TouchInputTest {
    private val sent = mutableListOf<TouchPhase>()
    private val route = TouchRoute { sent += it }

    private fun press(touch: Boolean, button: Int = MouseEvent.BUTTON1) = route.onPress(touch, button)
    private fun drag() = route.onMove(buttonDown = true)
    private fun hover() = route.onMove(buttonDown = false)

    @Test fun aFingerIsTouchFromPressToRelease() {
        // Windows does not mark the moves: only the press says that they are a finger's.
        assertTrue(press(touch = true) && drag() && drag() && route.onRelease())
        assertEquals(listOf(DOWN, UPDATE, UPDATE, UP), sent)
    }

    @Test fun aMouseIsNeverTouch() {
        assertFalse(press(touch = false) || drag() || route.onRelease() || hover())
        route.cancel()
        assertEquals(emptyList(), sent)
    }

    @Test fun theMouseIsAMouseAgainAfterATouch() {
        press(touch = true); route.onRelease(); sent.clear()
        assertFalse(hover() || press(touch = false) || drag() || route.onRelease())
        assertEquals(emptyList(), sent)
    }

    @Test fun aLongPressThatWindowsMadeARightClickIsALongPressForThePage() {
        assertTrue(press(touch = true, button = MouseEvent.BUTTON3))
        assertTrue(drag(), "the finger may still move before it is lifted")
        assertTrue(route.onRelease())
        assertFalse(hover() || press(touch = false, button = MouseEvent.BUTTON3), "the mouse's right button")
        assertEquals(listOf(LONG_PRESS), sent)
    }

    @Test fun aHoveringMouseAfterALostReleaseIsAMouse() {
        press(touch = true); drag()
        assertFalse(hover())
        assertFalse(hover())
        assertEquals(listOf(DOWN, UPDATE, CANCEL), sent)
        assertFalse(route.onRelease(), "a release that comes after all")
        assertEquals(3, sent.size)
    }

    @Test fun aHoveringMouseAfterALostReleaseOfALongPressIsAMouse() {
        press(touch = true, button = MouseEvent.BUTTON3)
        assertFalse(hover() || drag())
    }

    @Test fun aNewFingerAfterALostReleaseIsANewTouch() {
        press(touch = true)
        assertTrue(press(touch = true) && drag() && route.onRelease())
        assertEquals(listOf(DOWN, CANCEL, DOWN, UPDATE, UP), sent)
    }

    @Test fun aMousePressAfterALostReleaseIsAMouse() {
        press(touch = true)
        assertFalse(press(touch = false) || drag() || route.onRelease())
        assertEquals(listOf(DOWN, CANCEL), sent)
    }

    @Test fun aGestureThatLosesItsPaneIsCancelledOnce() {
        press(touch = true)
        route.cancel(); route.cancel()
        assertFalse(route.onRelease())
        assertEquals(listOf(DOWN, CANCEL), sent)
    }

    // ---- failures of SendPointerInput ----

    private val given = mutableListOf<String>()
    private var failing = setOf<TouchPhase>()
    private val failures = TouchFailures<Int>(
        send = { phase, _ -> sent += phase; if (phase in failing) throw ComException("SendPointerInput", -1) },
        log = {},
        giveUp = { given += "up" },
    )

    private fun finger() = listOf(DOWN, UPDATE, UPDATE, UP).forEach { failures.step(it, 0) }

    @Test fun aSingleFailureCostsOneFingerOnly() {
        failing = setOf(UPDATE)
        finger()
        assertEquals(listOf(DOWN, UPDATE, CANCEL), sent, "the page does not keep the finger, and gets no more of it")
        failing = emptySet(); sent.clear()
        finger()
        assertEquals(listOf(DOWN, UPDATE, UPDATE, UP), sent)
        assertEquals(emptyList(), given)
    }

    @Test fun onlyFailuresInARowGiveTouchUp() {
        repeat(5) { failing = setOf(DOWN); finger(); finger(); failing = emptySet(); finger() }
        assertEquals(emptyList(), given)
        failing = setOf(DOWN)
        repeat(3) { finger() }
        assertEquals(listOf("up"), given)
        sent.clear(); failing = emptySet()
        finger()
        assertEquals(emptyList(), sent)
        assertEquals(listOf("up"), given, "once")
    }

    // ---- press-and-hold ----

    private val holdOff = mutableSetOf<String>()
    private val hold = PressAndHold<String, String> { frame, enabled -> if (enabled) holdOff -= frame else holdOff += frame }

    @Test fun pressAndHoldIsOffWhileAPaneOfTheFrameHasTheFocus() {
        hold.turnOff("A", "pane 1")
        assertEquals(setOf("A"), holdOff)
        hold.turnOff("A", "pane 2"); hold.turnOn("pane 1")
        assertEquals(setOf("A"), holdOff, "the new pane heard of it first")
        hold.turnOn("pane 2"); hold.turnOff("A", "pane 1")
        assertEquals(setOf("A"), holdOff, "the old pane heard of it first")
        hold.turnOn("pane 1")
        assertEquals(emptySet(), holdOff)
    }

    @Test fun pressAndHoldComesBackInTheFrameThatLostTheFocus() {
        hold.turnOff("A", "pane 1"); hold.turnOff("B", "pane 2"); hold.turnOn("pane 1")
        assertEquals(setOf("B"), holdOff)
        hold.turnOff("C", "pane 2")
        assertEquals(setOf("C"), holdOff, "the pane moved to another frame")
    }

    @Test fun thePointerFlagsAreThoseOfWindows() {
        assertEquals(0x10006 or 0x2000, TouchPhase.DOWN.flags)
        assertEquals(0x20006 or 0x2000, TouchPhase.UPDATE.flags)
        assertEquals(0x40000 or 0x2000, TouchPhase.UP.flags)
        assertEquals(0x48000 or 0x2000, TouchPhase.CANCEL.flags)
    }

    @Test fun aHeldUpEventKeepsItsOwnTime() {
        assertEquals(1000, ticksOf(whenMillis = 50_000, nowMillis = 50_000, nowTicks = 1000))
        assertEquals(700, ticksOf(whenMillis = 49_700, nowMillis = 50_000, nowTicks = 1000))
        assertEquals(1000, ticksOf(whenMillis = 50_010, nowMillis = 50_000, nowTicks = 1000), "never in the future")
        assertEquals(-4000, ticksOf(whenMillis = 0, nowMillis = 50_000, nowTicks = 1000), "the clock was set")
        assertEquals(Int.MAX_VALUE, ticksOf(whenMillis = 49_999, nowMillis = 50_000, nowTicks = Int.MIN_VALUE), "the count wraps")
    }

    @Test fun aPointIsPackedWithXInTheLowHalf() {
        assertEquals(0x0000_0002_0000_0001L, packPoint(1, 2))
        assertEquals(-1L shl 32 or 0xFFFF_FFFFL, packPoint(-1, -1))
        assertEquals(0x0000_0005_FFFF_FFFFL, packPoint(-1, 5))
    }
}
