package net.bible.sharedui.reading

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import net.bible.sharedcore.window.WindowLayoutState
import net.bible.sharedcore.window.WindowSnapshot
import net.bible.sharedcore.window.WindowStateValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * #4291: on desktop only the rightmost window's scrollbar could be dragged. A transparent separator grab strip
 * ([DragStrip]) laid over a pane's edge takes the pointer before the hosted web view, and the desktop (CEF) web view
 * draws its pointer-draggable vertical scrollbar along the pane's PHYSICAL right edge -- also for an RTL Bible, because
 * BibleView puts `dir` on an inner element and the document root stays LTR (verified live, see the #4291 status note).
 *
 * These tests pin the placement rule: with such a scrollbar the strip on a pane's physical right edge is dropped
 * (whichever logical edge that is in the current UI layout direction), every seam keeps one strip on its other side,
 * and touch platforms (overlay scrollbars) and stacked splits keep both strips.
 */
@OptIn(ExperimentalTestApi::class)
class SplitContentPaneEdgeHitTest {
    private fun window(id: String) = WindowSnapshot(
        id = id, state = WindowStateValue.VISIBLE, weight = 1f, isVisible = true,
        isPinMode = true, isSynchronised = false, syncGroup = 0, isLinksWindow = false,
    )

    private class Recorder {
        /** Window ids whose pane CONTENT (the web view stand-in) saw a press. */
        val contentPresses = mutableListOf<String>()
        val commits = mutableListOf<Pair<String, String>>()
        /** Per commit: whether the first window of the pair (`id1`) ended up wider than the second. */
        val firstGrew = mutableListOf<Boolean>()
    }

    private fun ComposeUiTest.split(
        recorder: Recorder,
        rightEdgeScrollbar: Boolean,
        direction: LayoutDirection = LayoutDirection.Ltr,
        stacked: Boolean = false,
    ) {
        setContent {
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                Box(Modifier.fillMaxSize()) {
                    SplitContent(
                        layout = WindowLayoutState(listOf(window("a"), window("b"), window("c")), "a", null, stacked, true),
                        onWindowActivated = {},
                        onSeparatorCommitted = { id1, w1, id2, w2 ->
                            recorder.commits += id1 to id2
                            recorder.firstGrew += w1 > w2
                        },
                        pane = { id ->
                            Box(Modifier.testTag(id).fillMaxSize().pointerInput(id) {
                                awaitPointerEventScope {
                                    while (true) {
                                        val e = awaitPointerEvent()
                                        if (e.changes.any { it.pressed }) recorder.contentPresses += id
                                    }
                                }
                            })
                        },
                        paneRightEdgeScrollbar = rightEdgeScrollbar,
                    )
                }
            }
        }
        waitForIdle()
    }

    /** Press (mouse) 4dp inside pane [id]'s physical right edge, where the desktop web view draws its scrollbar. */
    private fun ComposeUiTest.pressRightEdge(id: String) {
        onNodeWithTag(id).performMouseInput {
            moveTo(Offset(width - 4.dp.toPx(), height / 2f))
            press()
            release()
        }
        waitForIdle()
    }

    /** Mouse-drag 60dp physically rightwards ([towardsRight]) or leftwards from 4dp inside pane [id]'s physical left edge. */
    private fun ComposeUiTest.mouseDragFromEdge(id: String, left: Boolean, towardsRight: Boolean = true) {
        onNodeWithTag(id).performMouseInput {
            moveTo(Offset(if (left) 4.dp.toPx() else width - 4.dp.toPx(), height / 2f))
            press()
            repeat(6) { moveBy(Offset((if (towardsRight) 10 else -10).dp.toPx(), 0f)) }
            release()
        }
        waitForIdle()
    }

    @Test fun desktopLtrScrollbarColumnOfEveryPaneReceivesThePointer() = runComposeUiTest {
        val r = Recorder()
        split(r, rightEdgeScrollbar = true)
        listOf("a", "b", "c").forEach { pressRightEdge(it) }
        assertEquals(listOf("a", "b", "c"), r.contentPresses.distinct(), "every pane's right-edge scrollbar column must reach its web view")
    }

    @Test fun desktopLtrSeamStillDraggableFromTheNextPanesLeftEdge() = runComposeUiTest {
        val r = Recorder()
        split(r, rightEdgeScrollbar = true)
        mouseDragFromEdge("b", left = true)
        mouseDragFromEdge("c", left = true)
        assertEquals(listOf("a" to "b", "b" to "c"), r.commits, "each seam keeps a grab strip in the pane to its right")
        assertEquals(listOf(true, true), r.firstGrew, "dragging a seam right widens the pane on its left")
        assertTrue(r.contentPresses.isEmpty(), "the kept strip takes the press at the pane's left edge")
    }

    /** RTL UI: the Row lays a (index 0) out physically rightmost, so a pane's START edge is its physical right. */
    @Test fun desktopRtlUiScrollbarColumnOfEveryPaneReceivesThePointer() = runComposeUiTest {
        val r = Recorder()
        split(r, rightEdgeScrollbar = true, direction = LayoutDirection.Rtl)
        listOf("a", "b", "c").forEach { pressRightEdge(it) }
        assertEquals(listOf("a", "b", "c"), r.contentPresses.distinct(), "the strip must avoid the PHYSICAL right edge in an RTL UI")
    }

    @Test fun desktopRtlUiSeamStillDraggableFromThePhysicallyLeftPane() = runComposeUiTest {
        val r = Recorder()
        split(r, rightEdgeScrollbar = true, direction = LayoutDirection.Rtl)
        // Physically: c | b | a. The seam a|b is grabbed from a's physical left edge, b|c from b's. Dragging a seam
        // LEFT widens the pane on its right, which in RTL is the first window of the pair.
        mouseDragFromEdge("a", left = true, towardsRight = false)
        mouseDragFromEdge("b", left = true, towardsRight = false)
        assertEquals(listOf("a" to "b", "b" to "c"), r.commits)
        assertEquals(listOf(true, true), r.firstGrew, "an RTL seam follows the pointer: dragged left, the right-hand pane grows")
        assertTrue(r.contentPresses.isEmpty(), "the kept strip takes the press at the pane's left edge")
    }

    /** Touch web views use overlay scrollbars: the seam keeps its full grab area, a strip on BOTH sides. */
    @Test fun touchKeepsTheStripOnBothSidesOfTheSeam() = runComposeUiTest {
        val r = Recorder()
        split(r, rightEdgeScrollbar = false)
        onNodeWithTag("a").performTouchInput {
            down(Offset(width - 4.dp.toPx(), height / 2f))
            repeat(6) { moveBy(Offset(-10.dp.toPx(), 0f)) }
            up()
        }
        waitForIdle()
        onNodeWithTag("b").performTouchInput {
            down(Offset(4.dp.toPx(), height / 2f))
            repeat(6) { moveBy(Offset(10.dp.toPx(), 0f)) }
            up()
        }
        waitForIdle()
        assertEquals(listOf("a" to "b", "a" to "b"), r.commits, "both the end strip of a and the start strip of b drag seam a|b")
        assertTrue(r.contentPresses.isEmpty(), "a strip takes the press before the pane content")
    }

    /**
     * Drag the painted 4dp separator bar of seam a|b (it lies outside both pane nodes, [SEPARATOR_THICKNESS] wide) by
     * pressing 2dp past pane a's [aSideRight] physical edge, so the strips inside the panes are not involved.
     */
    private fun ComposeUiTest.dragSeamBar(aSideRight: Boolean, towardsRight: Boolean, touch: Boolean) {
        val dir = if (towardsRight) 1 else -1
        onNodeWithTag("a").let { node ->
            if (touch) node.performTouchInput {
                down(Offset(if (aSideRight) width + 2.dp.toPx() else -2.dp.toPx(), height / 2f))
                repeat(6) { moveBy(Offset(dir * 10.dp.toPx(), 0f)) }
                up()
            } else node.performMouseInput {
                moveTo(Offset(if (aSideRight) width + 2.dp.toPx() else -2.dp.toPx(), height / 2f))
                press()
                repeat(6) { moveBy(Offset(dir * 10.dp.toPx(), 0f)) }
                release()
            }
        }
        waitForIdle()
    }

    /** RTL UI, desktop: physically c | b | a, so seam a|b is a's physical LEFT edge; dragging left widens a. */
    @Test fun desktopRtlPaintedSeparatorBarDrags() = runComposeUiTest {
        val r = Recorder()
        split(r, rightEdgeScrollbar = true, direction = LayoutDirection.Rtl)
        dragSeamBar(aSideRight = false, towardsRight = false, touch = false)
        assertEquals(listOf("a" to "b"), r.commits)
        assertEquals(listOf(true), r.firstGrew, "dragged left, the right-hand pane (a) grows")
        assertTrue(r.contentPresses.isEmpty(), "the bar takes the press, not the pane content")
    }

    /** RTL UI, touch platform (no right-edge scrollbar): the painted bar drags the same way. */
    @Test fun touchRtlPaintedSeparatorBarDrags() = runComposeUiTest {
        val r = Recorder()
        split(r, rightEdgeScrollbar = false, direction = LayoutDirection.Rtl)
        dragSeamBar(aSideRight = false, towardsRight = false, touch = true)
        assertEquals(listOf("a" to "b"), r.commits)
        assertEquals(listOf(true), r.firstGrew, "dragged left, the right-hand pane (a) grows")
        assertTrue(r.contentPresses.isEmpty(), "the bar takes the press, not the pane content")
    }

    @Test fun paneEdgeStripsTable() {
        val ltr = LayoutDirection.Ltr
        val rtl = LayoutDirection.Rtl
        fun strips(horizontal: Boolean, index: Int, last: Int, dir: LayoutDirection, scrollbar: Boolean) =
            paneEdgeStrips(horizontal, index, last, dir, scrollbar).let { it.start to it.end }
        // A lone pane has no seam.
        assertEquals(false to false, strips(true, 0, 0, ltr, true))
        assertEquals(false to false, strips(true, 0, 0, ltr, false))
        // Touch, side by side: both inner edges of a middle pane.
        assertEquals(true to true, strips(true, 1, 2, ltr, false))
        assertEquals(true to true, strips(true, 1, 2, rtl, false))
        // Desktop, two panes: LTR keeps the right pane's start strip, RTL the right pane's (index 0) end strip.
        assertEquals(false to false, strips(true, 0, 1, ltr, true))
        assertEquals(true to false, strips(true, 1, 1, ltr, true))
        assertEquals(false to true, strips(true, 0, 1, rtl, true))
        assertEquals(false to false, strips(true, 1, 1, rtl, true))
        // Stacked: unchanged on desktop too.
        assertEquals(true to true, strips(false, 1, 2, ltr, true))
        assertEquals(true to true, strips(false, 1, 2, rtl, true))
    }

    /** Stacked panes have no side scrollbar conflict: both the bottom strip of a and the top strip of b stay. */
    @Test fun stackedSplitKeepsBothStripsOnDesktop() = runComposeUiTest {
        val r = Recorder()
        split(r, rightEdgeScrollbar = true, stacked = true)
        onNodeWithTag("a").performMouseInput {
            moveTo(Offset(width / 2f, height - 4.dp.toPx()))
            press()
            repeat(4) { moveBy(Offset(0f, -10.dp.toPx())) }
            release()
        }
        waitForIdle()
        onNodeWithTag("b").performMouseInput {
            moveTo(Offset(width / 2f, 4.dp.toPx()))
            press()
            repeat(4) { moveBy(Offset(0f, 10.dp.toPx())) }
            release()
        }
        waitForIdle()
        assertEquals(listOf("a" to "b", "a" to "b"), r.commits)
    }
}
