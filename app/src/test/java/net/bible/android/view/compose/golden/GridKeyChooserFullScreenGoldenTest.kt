package net.bible.android.view.compose.golden

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import net.bible.android.TEST_SDK
import net.bible.android.view.activity.navigation.columnMajor
import net.bible.android.view.activity.navigation.layoutGrid
import net.bible.service.common.DisplayColorMode
import net.bible.sharedcore.navigation.BookPick
import net.bible.sharedcore.navigation.ChapterPick
import net.bible.sharedcore.navigation.GridButton
import net.bible.sharedcore.navigation.GridChoosePassageController
import net.bible.sharedcore.navigation.GridOptions
import net.bible.sharedcore.navigation.GridStep
import net.bible.sharedcore.navigation.GridUi
import net.bible.sharedui.ProvideAppLocals
import net.bible.sharedui.reading.host.slots.GridKeyChooserSheetFor
import net.bible.sharedui.theme.AbTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [TEST_SDK], application = android.app.Application::class, qualifiers = "w360dp-h640dp-mdpi")
class GridKeyChooserFullScreenGoldenTest {
    @get:Rule val compose = createComposeRule()

    private val abbreviations = listOf(
        "Gen", "Exod", "Lev", "Num", "Deut", "Josh", "Judg", "Ruth", "1Sam", "2Sam", "1Kgs", "2Kgs",
        "1Chr", "2Chr", "Ezra", "Neh", "Esth", "Job", "Ps", "Prov", "Eccl", "Song", "Isa", "Jer",
        "Lam", "Ezek", "Dan", "Hos", "Joel", "Amos", "Obad", "Jonah", "Mic", "Nah", "Hab", "Zeph",
        "Hag", "Zech", "Mal", "Matt", "Mark", "Luke", "John", "Acts", "Rom", "1Cor", "2Cor", "Gal",
        "Eph", "Phil", "Col", "1Thess", "2Thess", "1Tim", "2Tim", "Titus", "Phlm", "Heb", "Jas",
        "1Pet", "2Pet", "1John", "2John", "3John", "Jude", "Rev",
    )

    /** [progress] gives every book both progress bars, at varying lengths. */
    private fun controller(highContrast: Boolean, progress: Boolean) = GridChoosePassageController(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        initialOptions = GridOptions(true, false, false, false, false, true, fullScreen = true, highContrast = highContrast),
        buildStep = { step, _ ->
            val buttons = if (step == GridStep.BOOK) abbreviations.mapIndexed { i, label ->
                val group = when (i) {
                    in 0..4 -> 0; in 5..16 -> 1; in 17..21 -> 2; in 22..26 -> 3; in 27..38 -> 4
                    in 39..42 -> 5; 43 -> 6; in 44..56 -> 7; in 57..64 -> 8; else -> 9
                }
                GridButton(i, label, colorGroup = group, isCurrent = i == 0,
                    readProgress = if (progress) 1f - i % 3 * 0.3f else 0f, memProgress = if (progress) 0.4f + i % 4 * 0.2f else 0f)
            } else (1..50).map { GridButton(it, it.toString(), colorGroup = 0, isCurrent = it == 1) }
            val layout = layoutGrid(buttons.size, isPortrait = true, isBookGrid = step == GridStep.BOOK)
            GridUi(step, if (step == GridStep.BOOK) "Choose Book (Workspace 1)" else "Genesis",
                layout.columns, false, true, step == GridStep.BOOK, columnMajor(buttons, layout.columns),
                minRows = layout.rows)
        },
        onPersistOptions = {},
        onPickBook = { BookPick.GoChapter },
        onPickChapter = { ChapterPick.GoVerse },
        onPickVerse = { "result" },
        onFinish = {},
    )

    private fun show(
        dark: Boolean = false, mode: DisplayColorMode = DisplayColorMode.NORMAL,
        highContrast: Boolean = false, progress: Boolean = false,
    ) {
        val controller = controller(highContrast, progress)
        compose.setContent {
            ProvideAppLocals {
                AbTheme(darkTheme = dark, colorMode = mode, disableAnimations = true) {
                    GridKeyChooserSheetFor(controller, "Choose Book") {}
                }
            }
        }
        compose.waitForIdle()
    }

    private fun book(dark: Boolean, mode: DisplayColorMode, tag: String, highContrast: Boolean = false, progress: Boolean = false) {
        show(dark, mode, highContrast, progress)
        abbreviations.forEach { compose.onNodeWithText(it).assertIsDisplayed() }
        compose.onNode(isDialog()).captureRoboImage("src/test/roborazzi/GridKeyChooserFullScreen_book_$tag.png")
    }

    // captureMatrix captures the activity, not the dialog; explicit cases capture the real dialog node.
    @Test fun book_light() = book(false, DisplayColorMode.NORMAL, "light")
    @Test fun book_dark() = book(true, DisplayColorMode.NORMAL, "dark")
    @Test fun book_bw() = book(false, DisplayColorMode.BW, "bw")
    @Test fun book_eink() = book(false, DisplayColorMode.COLOR_EINK, "eink")
    @Test fun book_monochrome() = book(false, DisplayColorMode.MONOCHROME, "mono")
    @Test fun book_monochrome_dark() = book(true, DisplayColorMode.MONOCHROME, "mono_dark")

    @Test fun book_highContrast_light() = book(false, DisplayColorMode.NORMAL, "highContrast_light", highContrast = true, progress = true)
    @Test fun book_highContrast_dark() = book(true, DisplayColorMode.NORMAL, "highContrast_dark", highContrast = true, progress = true)

    @Test fun chapter_light() {
        show()
        compose.onNodeWithText("Gen").performClick()
        compose.onNodeWithText("50").assertIsDisplayed()
        compose.onNode(isDialog()).captureRoboImage("src/test/roborazzi/GridKeyChooserFullScreen_chapter_light.png")
    }

    @Test fun menu_fullScreen_checked() {
        show()
        compose.onNodeWithContentDescription("Menu").performClick()
        compose.onNodeWithText("Full screen").assertIsDisplayed()
        compose.onNode(isPopup()).captureRoboImage("src/test/roborazzi/GridKeyChooserFullScreen_menu_checked_light.png")
    }

    private fun menuWithHighContrast(dark: Boolean, tag: String) {
        show(dark, highContrast = true)
        compose.onNodeWithContentDescription("Menu").performClick()
        compose.onNodeWithText("High contrast").assertIsDisplayed()
        compose.onNode(isPopup()).captureRoboImage("src/test/roborazzi/GridKeyChooserFullScreen_menu_highContrast_$tag.png")
    }

    @Test fun menu_highContrast_light() = menuWithHighContrast(false, "light")
    @Test fun menu_highContrast_dark() = menuWithHighContrast(true, "dark")
}
