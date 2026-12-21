package net.bible.sharedui.reading.host.slots

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.v2.runComposeUiTest
import net.bible.sharedcore.navigation.KeyRow
import net.bible.sharedui.components.AbQuickSheet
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
        runOnIdle { assertTrue(list.canScrollBackward && list.canScrollForward) }
        keys.performTouchInput { swipeDown(durationMillis = 100) }
        runOnIdle {
            assertEquals(0, list.firstVisibleItemScrollOffset, "the list must scroll back to its first entry")
            assertEquals(0, dismissed, "the sheet must not take over the drag")
        }
        onNodeWithText("Choose an entry").performTouchInput { swipeDown(endY = bottom + 180f, durationMillis = 150) }
        runOnIdle { assertEquals(1, dismissed, "dragging the title must still dismiss the sheet") }
    }
}
