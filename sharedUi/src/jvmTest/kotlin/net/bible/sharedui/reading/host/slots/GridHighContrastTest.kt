package net.bible.sharedui.reading.host.slots

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import net.bible.sharedcore.navigation.BookPick
import net.bible.sharedcore.navigation.ChapterPick
import net.bible.sharedcore.navigation.GridButton
import net.bible.sharedcore.navigation.GridChoosePassageController
import net.bible.sharedcore.navigation.GridOption
import net.bible.sharedcore.navigation.GridOptions
import net.bible.sharedcore.navigation.GridStep
import net.bible.sharedcore.navigation.GridUi
import net.bible.sharedcore.theme.hexOf
import net.bible.sharedui.components.AbQuickSheetTag
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.strings.iosStrings
import net.bible.sharedui.theme.AbTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** #4470: "High contrast" recolours the book, chapter and verse grids of an open chooser, sheet or full screen. */
@OptIn(ExperimentalTestApi::class)
class GridHighContrastTest {
    private val strings = iosStrings("en")

    /** The strong light colour of the Gospels (`CategoryColors.kt`). */
    private val strongGospels = "F8B88C"

    private fun controller(fullScreen: Boolean) = GridChoosePassageController(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        initialOptions = GridOptions(true, false, true, false, false, false, fullScreen = fullScreen),
        buildStep = { step, _ ->
            GridUi(step, "Title-$step", 3, false, false, false, (1..6).map { GridButton(it, "${step.name.first()}$it", colorGroup = 5) })
        },
        onPersistOptions = {},
        onPickBook = { BookPick.GoChapter },
        onPickChapter = { ChapterPick.GoVerse },
        onPickVerse = { "result" },
        onFinish = {},
    )

    private fun DesktopComposeUiTest.cell(label: String) = onNode(hasClickAction() and hasText(label))

    /** Read from another cell than the clicked one, which the pointer still hovers. */
    private fun DesktopComposeUiTest.colorOf(label: String): String {
        waitForIdle()
        val pixels = cell(label).captureToImage().toPixelMap()
        return hexOf(pixels[pixels.width / 6, pixels.height / 2].toArgb())
    }

    private fun check(fullScreen: Boolean) = runDesktopComposeUiTest(width = 360, height = 640) {
        val c = controller(fullScreen)
        setContent {
            CompositionLocalProvider(LocalStrings provides strings) {
                AbTheme(darkTheme = false, disableAnimations = true) { GridKeyChooserSheetFor(c, "Fallback") {} }
            }
        }
        waitForIdle()
        onNodeWithTag(if (fullScreen) "gridKeyChooserFullScreen" else AbQuickSheetTag).assertExists()
        val soft = colorOf("B6")
        assertNotEquals(strongGospels, soft)

        // The user's own way: the three-dot menu, with the chooser staying open.
        onNodeWithContentDescription(strings.menu).performClick()
        onNodeWithText("High contrast").performClick()
        assertEquals(strongGospels, colorOf("B6"), "books")
        cell("B2").performClick()
        assertEquals(strongGospels, colorOf("C6"), "chapters")
        cell("C2").performClick()
        assertEquals(strongGospels, colorOf("V6"), "verses")
        runOnIdle { c.toggle(GridOption.HIGH_CONTRAST) }
        assertEquals(soft, colorOf("V6"), "off again")
    }

    @Test fun inTheSheet() = check(fullScreen = false)

    @Test fun inFullScreen() = check(fullScreen = true)
}
