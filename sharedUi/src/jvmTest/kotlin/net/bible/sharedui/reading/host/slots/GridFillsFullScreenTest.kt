package net.bible.sharedui.reading.host.slots

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import net.bible.android.view.activity.navigation.layoutGrid
import net.bible.android.view.activity.navigation.orderGridButtons
import net.bible.sharedcore.navigation.BookPick
import net.bible.sharedcore.navigation.ChapterPick
import net.bible.sharedcore.navigation.GridButton
import net.bible.sharedcore.navigation.GridChoosePassageController
import net.bible.sharedcore.navigation.GridOptions
import net.bible.sharedcore.navigation.GridStep
import net.bible.sharedcore.navigation.GridUi
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.strings.iosStrings
import net.bible.sharedui.theme.AbTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** #4411: the full-screen chooser never scrolls; its buttons fill the room between the title bar and the screen's end. */
@OptIn(ExperimentalTestApi::class)
class GridFillsFullScreenTest {
    private class Case(
        val name: String, val step: GridStep, val count: Int,
        val grouped: Boolean = false, val longNames: Boolean = false, val ltr: Boolean = false,
    )

    private val books = listOf(
        "Gen", "Exod", "Lev", "Num", "Deut", "Josh", "Judg", "Ruth", "1Sam", "2Sam", "1Kgs", "2Kgs",
        "1Chr", "2Chr", "Ezra", "Neh", "Esth", "Job", "Ps", "Prov", "Eccl", "Song", "Isa", "Jer",
        "Lam", "Ezek", "Dan", "Hos", "Joel", "Amos", "Obad", "Jonah", "Mic", "Nah", "Hab", "Zeph",
        "Hag", "Zech", "Mal", "Matt", "Mark", "Luke", "John", "Acts", "Rom", "1Cor", "2Cor", "Gal",
        "Eph", "Phil", "Col", "1Thess", "2Thess", "1Tim", "2Tim", "Titus", "Phlm", "Heb", "Jas",
        "1Pet", "2Pet", "1John", "2John", "3John", "Jude", "Rev",
    )
    private val categories = listOf(5, 12, 5, 5, 12, 5, 13, 9)

    private val cases = listOf(
        Case("books", GridStep.BOOK, 66),
        Case("books by row", GridStep.BOOK, 66, ltr = true),
        Case("grouped books", GridStep.BOOK, 66, grouped = true, ltr = true),
        Case("long names", GridStep.BOOK, 66, longNames = true),
        Case("grouped long names", GridStep.BOOK, 66, grouped = true, longNames = true, ltr = true),
        Case("Psalms", GridStep.CHAPTER, 150),
        Case("Psalm 119", GridStep.VERSE, 176),
    )
    private val phones = listOf(320 to 569, 360 to 640, 411 to 915, 640 to 360)

    private fun ui(case: Case, portrait: Boolean): GridUi {
        val buttons = (0 until case.count).map {
            if (case.step == GridStep.BOOK) GridButton(it, books[it], longLabel = "Long ${books[it]}onians", isCurrent = it == 51)
            else GridButton(it + 1, "${it + 1}", isCurrent = it == 110)
        }
        val layout = layoutGrid(case.count, portrait, isBookGrid = case.step == GridStep.BOOK)
        var start = 0
        val sections = if (case.grouped) categories.map { n -> buttons.subList(start, start + n).also { start += n } } else null
        return GridUi(case.step, case.name, layout.columns, case.longNames, true, false,
            if (case.grouped) buttons else orderGridButtons(buttons, layout.columns, case.ltr), sections, layout.rows)
    }

    private fun show(case: Case, width: Int, height: Int, density: Density, body: SkikoComposeUiTest.() -> Unit) {
        val px = IntSize((width * density.density).toInt(), (height * density.density).toInt())
        runSkikoComposeUiTest(Size(px.width.toFloat(), px.height.toFloat()), density) {
            val controller = GridChoosePassageController(
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
                initialOptions = GridOptions(true, false, case.ltr, case.grouped, case.longNames, false, fullScreen = true),
                buildStep = { _, _ -> ui(case, height > width) },
                onPersistOptions = {}, onPickBook = { BookPick.GoChapter }, onPickChapter = { ChapterPick.GoVerse },
                onPickVerse = { "x" }, onFinish = {},
            )
            setContent {
                CompositionLocalProvider(
                    LocalStrings provides iosStrings("en"),
                    LocalWindowInfo provides object : WindowInfo {
                        override val isWindowFocused = true
                        override val containerSize = px
                    },
                ) {
                    AbTheme(darkTheme = false, disableAnimations = true) { GridKeyChooserSheetFor(controller, "Fallback") {} }
                }
            }
            waitForIdle()
            body()
        }
    }

    private val grid = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)

    private class Box(val left: Float, val top: Float, val right: Float, val bottom: Float)

    private fun SkikoComposeUiTest.cells() = onAllNodes(hasClickAction() and hasAnyAncestor(grid)).fetchSemanticsNodes()
        .map { Box(it.positionInRoot.x, it.positionInRoot.y, it.positionInRoot.x + it.size.width, it.positionInRoot.y + it.size.height) }

    /** One whole line inside the cell. `hasVisualOverflow` also reports the sub-pixel overhang of a line that fits. */
    private fun TextLayoutResult.fits() = lineCount == 1 &&
        multiParagraph.intrinsics.maxIntrinsicWidth <= layoutInput.constraints.maxWidth + 1f &&
        multiParagraph.height <= layoutInput.constraints.maxHeight + 1f

    private fun assertFills(case: Case, width: Int, height: Int, density: Density) = show(case, width, height, density) {
        val at = "${case.name} at ${width}x$height, $density"
        val node = onNode(grid).fetchSemanticsNode()
        assertEquals(0f, node.config[SemanticsProperties.VerticalScrollAxisRange].maxValue(), "scrolls: $at")
        val cells = cells()
        assertEquals(case.count, cells.size, "buttons: $at")
        val top = cells.minOf { it.top } - node.positionInRoot.y
        val bottom = node.positionInRoot.y + node.size.height - cells.maxOf { it.bottom }
        val side = cells.minOf { it.left } - node.positionInRoot.x
        assertEquals(side, top, 1f, "margin above the first row: $at")
        assertEquals(side, bottom, 1f, "margin below the last row: $at")
        assertTrue(side <= 6 * density.density, "margin $side: $at")
        val labels = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult) and hasAnyAncestor(grid),
            useUnmergedTree = true).fetchSemanticsNodes()
        val cut = labels.filter { label ->
            val text = label.config[SemanticsProperties.Text].joinToString()
            val results = mutableListOf<TextLayoutResult>()
            label.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
            !text.startsWith("Long ") && results.none { it.fits() }
        }.map { it.config[SemanticsProperties.Text].joinToString() }
        assertEquals(emptyList<String>(), cut, "cut labels: $at")
        // The two progress bars are 6dp high at the bottom of the cell.
        val covered = labels.filter { label ->
            val x = label.positionInRoot.x + label.size.width / 2f
            val y = label.positionInRoot.y
            val cell = cells.single { x in it.left..it.right && y in it.top..it.bottom }
            case.longNames && y + label.size.height > cell.bottom - 6 * density.density + 1f
        }.map { it.config[SemanticsProperties.Text].joinToString() }
        assertEquals(emptyList<String>(), covered, "names under the progress bars: $at")
    }

    @Test fun everyStepFillsTheScreenWithoutScrolling() {
        for (case in cases) for ((w, h) in phones) assertFills(case, w, h, Density(1f))
    }

    /** Pixel rounding must not add up, and a large font must not bring the scroll back. */
    @Test fun alsoAtOddDensitiesAndLargeFonts() {
        for (case in cases) for ((w, h) in phones) for (d in listOf(Density(2.625f), Density(2f, 2f))) assertFills(case, w, h, d)
    }

    /** What is left of the smallest phone beside its status bar and three navigation buttons, both ways round. */
    @Test fun alsoInTheRoomASmallPhoneLeaves() {
        for (case in cases) for ((w, h) in listOf(320 to 497, 521 to 296)) assertFills(case, w, h, Density(2f, 1.3f))
    }

    /** One chapter is one normal button, not a screen-high one. */
    @Test fun aShortListKeepsNormalButtons() = show(Case("Jude", GridStep.CHAPTER, 1), 360, 640, Density(1f)) {
        val cell = cells().single()
        assertTrue(cell.bottom - cell.top in 40f..70f, "height ${cell.bottom - cell.top}")
    }

    /** Few books in a large font: the rows get the height the text needs, as most of the screen is free. */
    @Test fun aShortListKeepsItsTextSize() =
        show(Case("few long names", GridStep.BOOK, 7, longNames = true), 360, 640, Density(1f, 2f)) {
            val style = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult) and hasAnyAncestor(grid),
                useUnmergedTree = true).fetchSemanticsNodes().first { it.config[SemanticsProperties.Text].single().text == "Gen" }
            val results = mutableListOf<TextLayoutResult>()
            style.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
            assertEquals(12f, results.single().layoutInput.style.fontSize.value)
        }
}
