package net.bible.sharedui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import net.bible.sharedui.navigation.LocalCategoryIcon
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.LayoutDirection
import net.bible.sharedcore.cloud.CloudDocItem
import net.bible.sharedui.cloud.CloudDocRow
import net.bible.sharedui.search.SearchSheetContent
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.strings.iosStrings
import net.bible.sharedui.theme.AbTheme
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/** A three-dot menu opens next to its button, not at the edge of the row the button is in (#4434). */
@OptIn(ExperimentalTestApi::class)
class OverflowMenuAnchorTest {
    private val strings = iosStrings("en")

    /** The menu is anchored to the 48 dp touch target, the button's semantics bounds are the 40 dp icon button. */
    private val TouchTargetSlack = 5f

    @Composable
    private fun Menu() = AbOverflowMenu {
        DropdownMenuItem(text = { Text("Option") }, onClick = {}, modifier = Modifier.testTag("item"))
    }

    private fun checkNextToButton(direction: LayoutDirection, content: @Composable () -> Unit) = runComposeUiTest {
        setContent {
            CompositionLocalProvider(LocalStrings provides strings, LocalLayoutDirection provides direction) {
                AbTheme(darkTheme = false, disableAnimations = true) { content() }
            }
        }
        assertMenuAtButton(direction)
    }

    /** The menu's end edge lines up with the button's, as the menu of a button near the end edge should. */
    private fun ComposeUiTest.assertMenuAtButton(direction: LayoutDirection) {
        val button = onNodeWithContentDescription(strings.menu).fetchSemanticsNode().boundsInWindow
        onNodeWithContentDescription(strings.menu).performClick()
        waitForIdle()
        val item = onNodeWithTag("item").fetchSemanticsNode()
        val menu = item.boundsInWindow
        val gap = if (direction == LayoutDirection.Ltr) abs(menu.right - button.right) else abs(menu.left - button.left)
        assertTrue(gap <= TouchTargetSlack, "menu $menu does not sit at its button $button ($direction)")
    }

    private fun resultsHeader(direction: LayoutDirection) = checkNextToButton(direction) {
        SearchSheetContent(
            countLabel = "12 results", loading = false, error = null, empty = false,
            listState = rememberLazyListState(), onDismissError = {}, onClose = {},
            requestResultsFocus = false, actions = { Menu() },
        ) {}
    }

    /** The button is not the last action, so a menu anchored to the actions row would line up with the row's end. */
    private fun topBar(direction: LayoutDirection) = checkNextToButton(direction) {
        AbTopAppBar(
            title = { Text("Title") },
            actions = {
                Menu()
                AbActionIcon(Icons.Filled.Add, "a") {}
                AbActionIcon(Icons.Filled.Add, "b") {}
            },
        )
    }

    private fun cloudRow(direction: LayoutDirection) = runComposeUiTest {
        setContent {
            CompositionLocalProvider(LocalStrings provides strings, LocalLayoutDirection provides direction) {
                AbTheme(darkTheme = false, disableAnimations = true) {
                    CompositionLocalProvider(LocalCategoryIcon provides { ColorPainter(Color.Gray) }) {
                    CloudDocRow(
                        item = CloudDocItem(
                            initials = "KJV", name = "King James", category = null, cloudVersion = "1",
                            localVersion = null, cloudOnly = true, localOnly = false, updateAvailable = false,
                            localNewer = false, blocked = false, canDeleteLocal = false, cloudDeleted = false,
                            sizeLabel = null,
                        ),
                        selectionMode = false, selected = false, syncEnabled = true,
                        onClick = {}, onLongClick = {}, onAction = {},
                    )
                    }
                }
            }
        }
        val button = onNodeWithContentDescription(strings.menu).fetchSemanticsNode().boundsInWindow
        onNodeWithContentDescription(strings.menu).performClick()
        waitForIdle()
        val items = onAllNodes(androidx.compose.ui.test.hasClickAction()).fetchSemanticsNodes()
            .filter { it.root != onNodeWithContentDescription(strings.menu).fetchSemanticsNode().root }
        assertTrue(items.isNotEmpty(), "no menu items")
        val menu = items.first().boundsInWindow
        val gap = if (direction == LayoutDirection.Ltr) abs(menu.right - button.right) else abs(menu.left - button.left)
        assertTrue(gap <= TouchTargetSlack, "menu $menu does not sit at its button $button ($direction)")
    }

    @Test fun resultsHeaderLeftToRight() = resultsHeader(LayoutDirection.Ltr)
    @Test fun resultsHeaderRightToLeft() = resultsHeader(LayoutDirection.Rtl)
    @Test fun topBarLeftToRight() = topBar(LayoutDirection.Ltr)
    @Test fun topBarRightToLeft() = topBar(LayoutDirection.Rtl)
    @Test fun cloudDocumentRowLeftToRight() = cloudRow(LayoutDirection.Ltr)
    @Test fun cloudDocumentRowRightToLeft() = cloudRow(LayoutDirection.Rtl)
}
