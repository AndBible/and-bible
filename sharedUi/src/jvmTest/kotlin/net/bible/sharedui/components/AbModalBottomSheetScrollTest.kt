package net.bible.sharedui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import net.bible.sharedcore.navigation.DocGroupBy
import net.bible.sharedcore.navigation.DocSortCriterion
import net.bible.sharedcore.navigation.DocSortKey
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

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun draggingNonScrollingBodyStillDismissesTheSheet() = runComposeUiTest {
        var dismissed = 0
        setContent {
            AbTheme(darkTheme = false) {
                val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                AbModalBottomSheet(onDismissRequest = { dismissed++ }, sheetState = state, showDragHandle = false) {
                    Box(Modifier.fillMaxWidth().height(96.dp).testTag("static-body"), contentAlignment = Alignment.Center) {
                        Text("Static body")
                    }
                }
            }
        }
        onNodeWithTag("static-body").performTouchInput { swipeDown(endY = bottom + 120f, durationMillis = 150) }
        runOnIdle { assertEquals(1, dismissed) }
    }

    @Test
    fun draggingAShortActionSheetBodyStillDismissesTheSheet() = runComposeUiTest {
        var dismissed = 0
        setContent {
            CompositionLocalProvider(LocalStrings provides iosStrings("en")) {
                AbTheme(darkTheme = false) {
                    AbActionSheet(open = true, title = "Actions", onDismiss = { dismissed++ }) {
                        AbActionSheetRow(label = "An action", onClick = {})
                    }
                }
            }
        }
        onNodeWithText("An action").performTouchInput { swipeDown(endY = bottom + 120f, durationMillis = 150) }
        runOnIdle { assertEquals(1, dismissed, "a body that fits without scrolling still supports direct drags") }
    }

    @Test
    fun draggingAShortChoiceSheetBodyDismissesTheSheet() = runComposeUiTest {
        var dismissed = 0
        setContent {
            CompositionLocalProvider(LocalStrings provides iosStrings("en")) {
                AbTheme(darkTheme = false) {
                    AbChoiceSheet(
                        open = true,
                        title = "Choose an option",
                        choices = List(3) { SettingsItem.Choice("$it", "Option $it") },
                        selectedValue = "0",
                        onSelect = {},
                        onDismiss = { dismissed++ },
                    )
                }
            }
        }
        onNodeWithText("Option 1").performTouchInput { swipeDown(endY = bottom + 120f, durationMillis = 150) }
        runOnIdle { assertEquals(1, dismissed, "dragging a choice in a fitting list must dismiss the sheet") }
    }

    @Test
    fun draggingTheArrangementHeaderDismissesTheSheet() = runComposeUiTest {
        var dismissed = 0
        setContent {
            CompositionLocalProvider(LocalStrings provides iosStrings("en")) {
                AbTheme(darkTheme = false) {
                    AbArrangementSheet(
                        labels = AbArrangementLabels(
                            title = "Arrange documents", repositoryLabel = "Repository", allRepositories = "All",
                            sortLabel = "Sort", groupLabel = "Group", rememberLabel = "Remember", resetLabel = "Reset",
                            reorderLabel = "Reorder", ascending = "Ascending", descending = "Descending",
                            sortKeyLabel = { it.name }, groupKeyLabel = { it.name },
                        ),
                        sort = DocSortKey.entries.map { DocSortCriterion(it) },
                        groupBy = DocGroupBy.NONE,
                        groupKeys = DocGroupBy.entries,
                        repositories = emptyList(),
                        selectedRepository = null,
                        rememberSettings = false,
                        resultCount = "7 documents",
                        onMoveSort = { _, _ -> },
                        onToggleDirection = {},
                        onGroupByChange = {},
                        onRepositoryChange = {},
                        onRememberChange = {},
                        onReset = {},
                        onDismiss = { dismissed++ },
                    )
                }
            }
        }
        onNodeWithText("Arrange documents").performTouchInput { swipeDown(endY = bottom + 240f, durationMillis = 150) }
        runOnIdle { assertEquals(1, dismissed, "the header must be draggable even when the arrangement body scrolls") }
    }

    @Test
    fun tappingOutsideStillDismissesTheSheet() = runComposeUiTest {
        var dismissed = 0
        setContent {
            CompositionLocalProvider(LocalStrings provides iosStrings("en")) {
                AbTheme(darkTheme = false) {
                    AbChoiceSheet(
                        open = true,
                        title = "Choose an option",
                        choices = listOf(SettingsItem.Choice("0", "Option 0")),
                        selectedValue = "0",
                        onSelect = {},
                        onDismiss = { dismissed++ },
                    )
                }
            }
        }
        // Material exposes the scrim as a dismiss affordance separate from the header's close button.
        onNodeWithContentDescription("Close sheet").performTouchInput { click(Offset(10f, 10f)) }
        runOnIdle { assertEquals(1, dismissed) }
    }
}
