package net.bible.sharedui.components

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import net.bible.sharedcore.settings.SettingsItem
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.strings.iosStrings
import net.bible.sharedui.theme.AbTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class AbModalBottomSheetScrollTest {
    @Test
    fun choiceListDragPastTheTopDoesNotMoveTheSheet() = runComposeUiTest {
        var dismissed = 0
        setContent {
            CompositionLocalProvider(LocalStrings provides iosStrings("en")) {
                AbTheme(darkTheme = false) {
                    AbChoiceSheet(
                        open = true,
                        title = "Choose an option",
                        choices = List(30) { SettingsItem.Choice("$it", "Option $it") },
                        selectedValue = "0",
                        onSelect = {},
                        onDismiss = { dismissed++ },
                    )
                }
            }
        }
        val list = onNode(hasScrollAction())
        val header = onNodeWithText("Choose an option")
        list.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 32f) }
        val scroll = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        val openOffset = header.fetchSemanticsNode().positionInRoot.y
        runOnIdle { assertTrue(scroll.value() > 0f, "the list must start away from the top") }

        list.performTouchInput {
            down(Offset(centerX, height * 0.1f))
            moveTo(Offset(centerX, height * 0.4f))
            moveTo(Offset(centerX, height * 0.8f))
        }
        runOnIdle { assertEquals(0f, scroll.value(), "the choices must scroll back to the top") }
        assertEquals(openOffset, header.fetchSemanticsNode().positionInRoot.y, "the sheet must not take over the drag")
        list.performTouchInput { up() }
        runOnIdle { assertEquals(0, dismissed) }
    }
}
