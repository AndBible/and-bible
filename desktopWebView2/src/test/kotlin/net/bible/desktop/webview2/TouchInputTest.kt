package net.bible.desktop.webview2

import java.awt.event.MouseEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** #4438: which AWT mouse events of a pane are a finger, and what the page gets for them. */
class TouchInputTest {
    private val route = TouchRoute()

    private fun press(touch: Boolean, button: Int = MouseEvent.BUTTON1) = route.onPress(touch, button)

    @Test fun aFingerIsTouchFromPressToRelease() {
        assertEquals(TouchPhase.DOWN, press(touch = true))
        // Windows does not mark the moves: only the press says that they are a finger's.
        assertEquals(TouchPhase.UPDATE, route.onMove())
        assertEquals(TouchPhase.UPDATE, route.onMove())
        assertEquals(TouchPhase.UP, route.onRelease())
    }

    @Test fun aMouseIsNeverTouch() {
        assertNull(press(touch = false))
        assertNull(route.onMove())
        assertNull(route.onRelease())
        assertNull(route.onCancel())
    }

    @Test fun theMouseIsAMouseAgainAfterATouch() {
        press(touch = true)
        route.onRelease()
        assertNull(route.onMove(), "a hovering mouse")
        assertNull(press(touch = false))
        assertNull(route.onRelease())
    }

    @Test fun aLongPressThatWindowsMadeARightClickIsALongPressForThePage() {
        assertEquals(TouchPhase.LONG_PRESS, press(touch = true, button = MouseEvent.BUTTON3))
        assertEquals(TouchPhase.NOTHING, route.onMove(), "the finger may still move before it is lifted")
        assertEquals(TouchPhase.NOTHING, route.onRelease())
        assertNull(route.onMove())
        assertNull(press(touch = false, button = MouseEvent.BUTTON3), "the mouse's right button")
    }

    @Test fun aPressDuringATouchBelongsToTheTouch() {
        press(touch = true)
        assertEquals(TouchPhase.UPDATE, press(touch = false))
        assertEquals(TouchPhase.UP, route.onRelease())
    }

    @Test fun aGestureThatLosesItsPaneIsCancelledOnce() {
        press(touch = true)
        assertEquals(TouchPhase.CANCEL, route.onCancel())
        assertNull(route.onCancel())
        assertNull(route.onRelease())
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
