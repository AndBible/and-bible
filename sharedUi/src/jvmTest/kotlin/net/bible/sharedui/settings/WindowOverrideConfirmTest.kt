package net.bible.sharedui.settings

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.v2.runComposeUiTest
import net.bible.sharedcore.settings.InheritedFrom
import net.bible.sharedcore.settings.SettingsItem
import net.bible.sharedcore.settings.TextDisplaySettingsScreenState
import net.bible.sharedcore.settings.TextSettingRow
import net.bible.sharedcore.settings.TextSettingRowValue
import net.bible.sharedcore.settings.TextSettingType
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.strings.iosStrings
import net.bible.sharedui.theme.AbTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * #4296: the "own value in this window" chip is a button that opens a confirm dialog, long-press is the
 * secondary path, and confirming hands the setting to `onUseWorkspaceValueInActiveWindow`.
 */
@OptIn(ExperimentalTestApi::class)
class WindowOverrideConfirmTest {
    private val key = TextSettingType.REDLETTERS.name
    private val chip = "Own value in this window"
    private val lead = "Use the workspace’s “Red letters” in this window?"

    private val labels = TextDisplaySettingsScreenLabels(
        resetContentDescription = "Reset all", resetConfirmMessage = "Reset?", revertMessage = "Revert?",
        revertLabel = "Revert", fontSizeDialogTitle = "Font size", topMarginDialogTitle = "Top margin",
        lineSpacingDialogTitle = "Line spacing", marginSizeDialogTitle = "Margins",
        marginLeftLabelFormat = "Left %d", marginRightLabelFormat = "Right %d", marginMaxWidthLabelFormat = "Max %d",
        resetToInheritedLabel = "Inherit", badgeWorkspace = "Workspace", badgeGlobal = "Global",
        windowOverrideBadge = chip, windowOverrideNote = "Note", useInWindowLabel = "Use for this window too",
        windowOverrideConfirm = "Use the workspace’s “%s” in this window?",
        windowOverrideConfirmDetail = "The window’s own value is removed.",
        okLabel = "OK", resetLabel = "Reset", cancelLabel = "Cancel",
    )

    private fun state(overridden: Boolean) = TextDisplaySettingsScreenState(
        title = "Text options",
        items = listOf(SettingsItem.SwitchRow(key = key, title = "Red letters", checked = true)),
        rows = mapOf(
            TextSettingType.REDLETTERS to TextSettingRow(
                TextSettingType.REDLETTERS, TextSettingRowValue.Bool(true), InheritedFrom.NONE,
                enabled = true, visible = true, overriddenInActiveWindow = overridden,
            ),
        ),
    )

    private fun ComposeUiTest.mount(overridden: Boolean, used: MutableList<String>, reverted: MutableList<String> = mutableListOf()) =
        setContent {
            CompositionLocalProvider(LocalStrings provides iosStrings("en")) {
                AbTheme(darkTheme = false) {
                    val st = state(overridden)
                    TextDisplaySettingsScreen(
                        state = st, dialogLabels = labels,
                        badgeFor = { if (overridden && it == key) chip else null },
                        onUp = {}, onSwitch = { _, _ -> }, onListChoice = { _, _ -> }, onNumericChange = { _, _ -> },
                        onMarginsChange = { _, _, _, _ -> }, onRevert = { reverted += it }, onReset = {}, onNavigate = {},
                        onUseWorkspaceValueInActiveWindow = { used += it },
                    )
                }
            }
        }

    @Test fun tappingTheChipOpensTheDialogAndConfirmUsesTheWorkspaceValue() = runComposeUiTest {
        val used = mutableListOf<String>()
        mount(true, used)
        onNodeWithText(chip).performClick()
        onNodeWithText(lead).assertExists()
        onNodeWithText("The window’s own value is removed.").assertExists()
        onNodeWithTag("dialog-confirm").performClick()
        assertEquals(listOf(key), used)
        onNodeWithText(lead).assertDoesNotExist()
    }

    @Test fun longPressingTheRowOpensTheSameDialog() = runComposeUiTest {
        val used = mutableListOf<String>()
        mount(true, used)
        onNodeWithTag("settings-row-$key").performTouchInput { longClick() }
        onNodeWithText(lead).assertExists()
        onNodeWithTag("dialog-confirm").performClick()
        assertEquals(listOf(key), used)
    }

    @Test fun cancelChangesNothingAndTheDialogHasNoWorkspaceReset() = runComposeUiTest {
        val used = mutableListOf<String>(); val reverted = mutableListOf<String>()
        mount(true, used, reverted)
        onNodeWithText(chip).performClick()
        onNodeWithText("Revert").assertDoesNotExist()
        onNodeWithText("Cancel").performClick()
        assertEquals(emptyList(), used); assertEquals(emptyList(), reverted)
        onNodeWithText(lead).assertDoesNotExist()
    }

    @Test fun rowWithoutOverrideHasNoChip() = runComposeUiTest {
        mount(false, mutableListOf())
        onNodeWithText(chip).assertDoesNotExist()
    }
}
