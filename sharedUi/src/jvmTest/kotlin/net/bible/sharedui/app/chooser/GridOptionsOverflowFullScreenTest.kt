package net.bible.sharedui.app.chooser

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import net.bible.service.common.DisplayColorMode
import net.bible.sharedcore.navigation.GridOption
import net.bible.sharedcore.navigation.GridOptions
import net.bible.sharedcore.navigation.GridStep
import net.bible.sharedcore.navigation.GridUi
import net.bible.sharedui.navigation.GridOptionsOverflow
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.strings.iosStrings
import net.bible.sharedui.theme.AbTheme
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class GridOptionsOverflowFullScreenTest {
    @Test
    fun fullScreenItemTogglesTheOption() = runComposeUiTest {
        val strings = iosStrings("en")
        val ui = GridUi(GridStep.BOOK, "Books", 4, false, false, false, emptyList())
        var options by mutableStateOf(GridOptions(true, false, false, false, false, false))
        val toggles = mutableListOf<GridOption>()
        setContent {
            CompositionLocalProvider(LocalStrings provides strings) {
                AbTheme(darkTheme = false) {
                    GridOptionsOverflow(ui, options) { option ->
                        toggles.add(option)
                        options = options.copy(fullScreen = options.fullScreen != true)
                    }
                }
            }
        }

        onNodeWithContentDescription(strings.menu).performClick()
        onNodeWithText("Full screen").assertIsOff().performClick()
        assertEquals(listOf(GridOption.FULL_SCREEN), toggles)
        onNodeWithContentDescription(strings.menu).performClick()
        onNodeWithText("Full screen").assertIsOn()
    }

    @Test
    fun highContrastItemTogglesTheOption() = runComposeUiTest {
        val strings = iosStrings("en")
        val ui = GridUi(GridStep.BOOK, "Books", 4, false, false, false, emptyList())
        var options by mutableStateOf(GridOptions(true, false, false, false, false, false))
        val toggles = mutableListOf<GridOption>()
        setContent {
            CompositionLocalProvider(LocalStrings provides strings) {
                AbTheme(darkTheme = false) {
                    GridOptionsOverflow(ui, options) { option ->
                        toggles.add(option)
                        options = options.copy(highContrast = !options.highContrast)
                    }
                }
            }
        }

        onNodeWithContentDescription(strings.menu).performClick()
        onNodeWithText("High contrast").assertIsOff().performClick()
        assertEquals(listOf(GridOption.HIGH_CONTRAST), toggles)
        onNodeWithContentDescription(strings.menu).performClick()
        onNodeWithText("High contrast").assertIsOn()
    }

    /** These modes have no category colours, so the item would do nothing. */
    @Test
    fun highContrastItemIsMissingInTheGreyModes() {
        for (mode in DisplayColorMode.entries - DisplayColorMode.NORMAL) runComposeUiTest {
            val strings = iosStrings("en")
            val ui = GridUi(GridStep.BOOK, "Books", 4, false, false, false, emptyList())
            setContent {
                CompositionLocalProvider(LocalStrings provides strings) {
                    AbTheme(darkTheme = false, colorMode = mode) {
                        GridOptionsOverflow(ui, GridOptions(true, false, false, false, false, false, highContrast = true)) {}
                    }
                }
            }
            onNodeWithContentDescription(strings.menu).performClick()
            onNodeWithText("Full screen").assertExists()
            onNodeWithText("High contrast").assertDoesNotExist()
        }
    }
}
