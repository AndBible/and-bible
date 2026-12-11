package net.bible.sharedui.reading

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import net.bible.sharedcore.window.WindowLayoutState
import net.bible.sharedcore.window.WindowSnapshot
import net.bible.sharedcore.window.WindowStateValue
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * #4291: on desktop only the rightmost window's scrollbar could be dragged. Every non-last pane of a side-by-side split
 * had a transparent separator grab strip laid over its END edge, exactly where the hosted web view draws its vertical
 * scrollbar, so the strip took the pointer before the web view.
 */
@OptIn(ExperimentalTestApi::class)
class SplitContentPaneEdgeHitTest {
    private fun window(id: String) = WindowSnapshot(
        id = id, state = WindowStateValue.VISIBLE, weight = 1f, isVisible = true,
        isPinMode = true, isSynchronised = false, syncGroup = 0, isLinksWindow = false,
    )

    @Test fun scrollbarColumnOfANonLastSideBySidePaneReceivesThePointer() = runComposeUiTest {
        val downs = mutableListOf<Offset>()
        setContent {
            Box(Modifier.testTag("host").fillMaxSize()) {
                SplitContent(
                    layout = WindowLayoutState(listOf(window("a"), window("b"), window("c")), "a", null, false, true),
                    onWindowActivated = {}, onSeparatorCommitted = { _, _, _, _ -> },
                    pane = { id ->
                        Box(Modifier.testTag(id).fillMaxSize().pointerInput(id) {
                            awaitPointerEventScope {
                                while (true) {
                                    val e = awaitPointerEvent()
                                    if (e.changes.any { it.pressed }) downs += e.changes.first().position
                                }
                            }
                        })
                    },
                )
            }
        }
        waitForIdle()
        // The web view's scrollbar is the rightmost ~8px of the pane; press 4dp inside the pane's right edge.
        onNodeWithTag("a").performMouseInput {
            moveTo(Offset(width - 4.dp.toPx(), height / 2f))
            press()
            release()
        }
        waitForIdle()
        assertTrue(downs.isNotEmpty(), "a press on the right-edge scrollbar column of a non-last pane must reach the pane content")
    }
}
