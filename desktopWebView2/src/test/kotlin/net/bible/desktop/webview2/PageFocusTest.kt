package net.bible.desktop.webview2

import kotlin.test.Test
import kotlin.test.assertEquals

/** #4389: who gets the keyboard, with WebView2's focus events coming late or on their own. */
class PageFocusTest {
    private val moves = mutableListOf<String>()
    private val posted = ArrayDeque<() -> Unit>()
    private val focus = PageFocus<String>({ moves += "page" }, { moves += it }, posted::addLast)

    private fun settle() {
        while (posted.isNotEmpty()) posted.removeFirst()()
    }

    @Test
    fun theKeysGoToTheFrameOnlyWhenThePageHasThem() {
        focus.attached("frame")
        focus.want()
        focus.gotFocus()
        focus.lostFocus() // another application's window
        focus.giveUp(toFrame = true)
        assertEquals(listOf("page"), moves)
        focus.want()
        focus.gotFocus()
        focus.giveUp(toFrame = true)
        assertEquals(listOf("page", "page", "frame"), moves)
    }

    @Test
    fun anotherPaneTakesTheKeysItself() {
        focus.attached("frame")
        focus.want()
        focus.gotFocus()
        focus.giveUp(toFrame = false)
        assertEquals(listOf("page"), moves)
    }

    @Test
    fun aFocusThatArrivesAfterItWasGivenUpGoesBackToTheFrame() {
        focus.attached("frame")
        focus.want()
        focus.giveUp(toFrame = true)
        focus.gotFocus()
        settle()
        assertEquals(listOf("page", "frame"), moves)
    }

    @Test
    fun aFocusThatIsWantedAgainByThenStays() {
        focus.attached("frame")
        focus.gotFocus()
        focus.want()
        settle()
        assertEquals(listOf("page"), moves)
    }

    @Test
    fun parkingThePageGivesTheKeysBackAlsoWhenItsFocusArrivesLate() {
        focus.attached("frame")
        focus.want()
        focus.detached()
        assertEquals(listOf("page"), moves)
        focus.gotFocus()
        settle()
        assertEquals(listOf("page", "frame"), moves)
    }

    @Test
    fun aFocusAskedForBeforeTheControllerExistsIsAskedForAgain() {
        focus.controllerReady()
        assertEquals(emptyList(), moves)
        focus.want()
        focus.controllerReady()
        assertEquals(listOf("page", "page"), moves)
    }
}
