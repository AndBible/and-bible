package net.bible.sharedui.reading.host.slots

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.v2.runComposeUiTest
import net.bible.sharedcore.navigation.KeyRow
import net.bible.sharedui.components.AbQuickSheet
import net.bible.sharedui.components.AbQuickSheetTag
import net.bible.sharedui.navigation.KeyListBody
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.strings.iosStrings
import net.bible.sharedui.theme.AbTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class KeyListSheetScrollTest {
    @Test
    fun draggingAShortKeyListBodyDismissesTheSheet() = runComposeUiTest {
        var dismissed = 0
        val rows = List(3) { KeyRow(it.toString(), "Entry $it") }
        setContent {
            CompositionLocalProvider(LocalStrings provides iosStrings("en")) {
                AbTheme(darkTheme = false) {
                    AbQuickSheet(open = true, title = "Choose an entry", onDismiss = { dismissed++ }) {
                        KeyListBody(rows = rows, currentKeyId = null, onSelect = {})
                    }
                }
            }
        }
        onNodeWithText("Entry 1").performTouchInput { swipeDown(endY = bottom + 120f, durationMillis = 150) }
        runOnIdle { assertEquals(1, dismissed, "a fitting lazy list must leave the drag to the sheet") }
    }

    @Test
    fun dragPastTheTopScrollsKeysWithoutMovingTheSheet() = runComposeUiTest {
        val rows = List(50) { KeyRow(it.toString(), "Entry $it") }
        val list = LazyListState(firstVisibleItemScrollOffset = 32)
        var dismissed = 0
        setContent {
            CompositionLocalProvider(LocalStrings provides iosStrings("en")) {
                AbTheme(darkTheme = false) {
                    AbQuickSheet(open = true, title = "Choose an entry", onDismiss = { dismissed++ },
                        canScrollForward = { list.canScrollForward }) {
                        KeyListBody(rows = rows, currentKeyId = null, onSelect = {}, listState = list)
                    }
                }
            }
        }
        val keys = onNode(hasScrollAction())
        val sheet = onNodeWithTag(AbQuickSheetTag)
        val openOffset = sheet.fetchSemanticsNode().positionInRoot.y
        runOnIdle { assertTrue(list.canScrollBackward && list.canScrollForward) }
        keys.performTouchInput {
            down(Offset(centerX, height * 0.1f))
            moveTo(Offset(centerX, height * 0.4f))
            moveTo(Offset(centerX, height * 0.8f))
        }
        runOnIdle { assertTrue(!list.canScrollBackward, "the list must scroll back to its first entry") }
        assertEquals(openOffset, sheet.fetchSemanticsNode().positionInRoot.y, "the sheet must not take over the drag")
        keys.performTouchInput {
            up()
            // Inject consecutive flicks without waiting for any fling to settle between them.
            repeat(3) { swipeDown(durationMillis = 80) }
        }
        runOnIdle { assertEquals(0, dismissed, "quick list flicks at the top must not dismiss the sheet") }
        assertEquals(openOffset, sheet.fetchSemanticsNode().positionInRoot.y, "the sheet must stay at its open offset")

        onNodeWithText("Choose an entry").performTouchInput { swipeDown(endY = bottom + 180f, durationMillis = 150) }
        runOnIdle { assertEquals(1, dismissed, "dragging the title must still dismiss the sheet") }
    }
}
