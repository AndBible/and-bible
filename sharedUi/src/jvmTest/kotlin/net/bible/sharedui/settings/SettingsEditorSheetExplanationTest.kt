package net.bible.sharedui.settings

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runComposeUiTest
import net.bible.sharedcore.settings.SettingsEditorPage
import net.bible.sharedcore.settings.SettingsEditorStack
import net.bible.sharedcore.settings.SettingsItem
import net.bible.sharedcore.settings.SettingsScreenState
import net.bible.sharedui.strings.iosStrings
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.theme.AbTheme
import kotlin.test.Test

/** A setting that needs explaining does so above its choices, not in its row (#3576). */
@OptIn(ExperimentalTestApi::class)
class SettingsEditorSheetExplanationTest {
    private fun row(summaryInDialog: Boolean) = SettingsItem.ListChoiceRow(
        "k", "Numbering", summary = "What it means", selectedValue = "a", summaryInDialog = summaryInDialog,
        entries = listOf(SettingsItem.Choice("a", "First"), SettingsItem.Choice("b", "Second")),
    )

    private fun sheet(row: SettingsItem.ListChoiceRow, check: androidx.compose.ui.test.ComposeUiTest.() -> Unit) = runComposeUiTest {
        setContent {
            CompositionLocalProvider(LocalStrings provides iosStrings("en")) {
                AbTheme(darkTheme = false, disableAnimations = true) {
                    GenericSettingsEditorSheet(
                        state = SettingsScreenState("S", listOf(row)), editor = SettingsEditorStack(),
                        page = SettingsEditorPage.Row("k"), depth = 1,
                        onListChoice = { _, _ -> }, onTextInput = { _, _ -> }, onMultiSelectChange = { _, _ -> },
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithText("Second").assertIsDisplayed()
        check()
    }

    @Test fun theExplanationIsShownWithTheChoices() = sheet(row(summaryInDialog = true)) {
        onNodeWithText("What it means").assertIsDisplayed()
    }

    @Test fun otherChoiceSettingsKeepTheirSheet() = sheet(row(summaryInDialog = false)) {
        onAllNodesWithText("What it means").assertCountEquals(0)
    }
}
