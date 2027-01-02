package net.bible.sharedui.reading.host.slots

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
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
import net.bible.sharedui.navigation.GRID_PROGRESS_BAR_TAG
import net.bible.sharedui.navigation.LONG_NAME_MIN_FONT_SIZE_FRACTION
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.strings.iosStrings
import net.bible.sharedui.theme.AbTheme
import net.bible.sharedui.theme.WithTestFont
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontStyle
import org.junit.Assume.assumeTrue
import java.io.File
import java.util.Properties
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `labelSmall` at its long-name floor, as a share of the cell's abbreviation (`labelMedium`, 12sp) in the same scale. */
private const val SMALLEST_NAME_PER_ABBREVIATION = 11f / 12f * LONG_NAME_MIN_FONT_SIZE_FRACTION + 0.001f

/** #4411: the full-screen chooser never scrolls; its buttons fill the room between the title bar and the screen's end. */
@OptIn(ExperimentalTestApi::class)
class GridFillsFullScreenTest {
    private class Case(
        val name: String, val step: GridStep, val count: Int,
        val grouped: Boolean = false, val longNames: Boolean = false, val ltr: Boolean = false,
        /** The books' abbreviations and full names, where they are not the English ones. */
        val localised: Pair<List<String>, List<String>>? = null,
    )

    private val books = listOf(
        "Gen", "Exod", "Lev", "Num", "Deut", "Josh", "Judg", "Ruth", "1Sam", "2Sam", "1Kgs", "2Kgs",
        "1Chr", "2Chr", "Ezra", "Neh", "Esth", "Job", "Ps", "Prov", "Eccl", "Song", "Isa", "Jer",
        "Lam", "Ezek", "Dan", "Hos", "Joel", "Amos", "Obad", "Jonah", "Mic", "Nah", "Hab", "Zeph",
        "Hag", "Zech", "Mal", "Matt", "Mark", "Luke", "John", "Acts", "Rom", "1Cor", "2Cor", "Gal",
        "Eph", "Phil", "Col", "1Thess", "2Thess", "1Tim", "2Tim", "Titus", "Phlm", "Heb", "Jas",
        "1Pet", "2Pet", "1John", "2John", "3John", "Jude", "Rev",
    )
    private val names = listOf(
        "Genesis", "Exodus", "Leviticus", "Numbers", "Deuteronomy", "Joshua", "Judges", "Ruth", "1 Samuel",
        "2 Samuel", "1 Kings", "2 Kings", "1 Chronicles", "2 Chronicles", "Ezra", "Nehemiah", "Esther", "Job",
        "Psalms", "Proverbs", "Ecclesiastes", "Song of Songs", "Isaiah", "Jeremiah", "Lamentations", "Ezekiel",
        "Daniel", "Hosea", "Joel", "Amos", "Obadiah", "Jonah", "Micah", "Nahum", "Habakkuk", "Zephaniah",
        "Haggai", "Zechariah", "Malachi", "Matthew", "Mark", "Luke", "John", "Acts", "Romans", "1 Corinthians",
        "2 Corinthians", "Galatians", "Ephesians", "Philippians", "Colossians", "1 Thessalonians",
        "2 Thessalonians", "1 Timothy", "2 Timothy", "Titus", "Philemon", "Hebrews", "James", "1 Peter",
        "2 Peter", "1 John", "2 John", "3 John", "Jude", "Revelation of John",
    )
    private val categories = listOf(5, 12, 5, 5, 12, 5, 13, 9)

    /** kotlin-sword's own abbreviations and full names of the books in [language]. */
    private fun localisedBooks(language: String): Pair<List<String>, List<String>> {
        val properties = Properties().apply {
            File("../kotlin-sword/src/embeddedResources/BibleNames_$language.properties").reader().use { load(it) }
        }
        fun all(kind: String) = books.map { checkNotNull(properties.getProperty("$it.$kind")) { "$language: $it.$kind" } }
        return all("Short") to all("Full")
    }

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
            if (case.step == GridStep.BOOK) GridButton(it, (case.localised?.first ?: books)[it],
                longLabel = (case.localised?.second ?: names)[it], isCurrent = it == 51,
                readProgress = 0.7f, memProgress = 0.4f)
            else GridButton(it + 1, "${it + 1}", isCurrent = it == 110, readProgress = 0.7f, memProgress = 0.4f)
        }
        val layout = layoutGrid(case.count, portrait, isBookGrid = case.step == GridStep.BOOK)
        var start = 0
        val sections = if (case.grouped) categories.map { n -> buttons.subList(start, start + n).also { start += n } } else null
        return GridUi(case.step, case.name, layout.columns, case.longNames, true, false,
            if (case.grouped) buttons else orderGridButtons(buttons, layout.columns, case.ltr), sections, layout.rows)
    }

    /** The long names [assertFills] last saw cut. */
    private var cutNames = emptySet<String>()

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
                    AbTheme(darkTheme = false, disableAnimations = true) {
                        WithTestFont { GridKeyChooserSheetFor(controller, "Fallback") {} }
                    }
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
        fun abbreviationOf(name: SemanticsNode) = books[names.indexOf(name.text())].let { short ->
            labels.first { it.text() == short }.layout()
        }
        val cut = labels.filter {
            if (it.text() !in names || !case.longNames) !it.layout().fits()
            // A long name may be cut only when not even the smallest readable size shows it whole.
            else !it.layout().showsWholeName() && it.layout().layoutInput.style.fontSize.value >
                abbreviationOf(it).layoutInput.style.fontSize.value * SMALLEST_NAME_PER_ABBREVIATION
        }.map { it.text() }
        assertEquals(emptyList<String>(), cut, "cut labels: $at")
        cutNames = if (!case.longNames) emptySet() else labels
            .filter { it.text() in names && !it.layout().showsWholeName() }.map { it.text() }.toSet()
        assertBars(case, at, density)
    }

    /**
     * Each cell's two bars: both there and seen, below the ink of every text of the cell, and each as thick as the room
     * under the lowest text allows, up to the usual 3dp.
     */
    private fun SkikoComposeUiTest.assertBars(case: Case, at: String, density: Density, veryLowCells: Boolean = false) {
        val cells = cells()
        fun cellAt(x: Float, y: Float) = cells.indexOfFirst { x in it.left..it.right && y in it.top..it.bottom }
        val bars = onAllNodes(hasTestTag(GRID_PROGRESS_BAR_TAG), useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals(case.count * 2, bars.size, "progress bars: $at")
        val barsByCell = bars.groupBy { cellAt(it.positionInRoot.x + 0.5f, it.positionInRoot.y) }
        val labels = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult) and hasAnyAncestor(grid),
            useUnmergedTree = true).fetchSemanticsNodes()
        // By its top: no text may be pushed out of its cell, however low.
        fun cellOf(text: SemanticsNode) =
            cellAt(text.positionInRoot.x + text.size.width / 2f, text.positionInRoot.y + 0.5f)
        val textsByCell = labels.groupBy { cellOf(it) }
        val wrong = mutableListOf<String>()
        cells.forEachIndexed { i, cell ->
            val heights = barsByCell[i].orEmpty().map { it.size.height }
            val inkBottom = textsByCell.getValue(i).maxOf { label ->
                val layout = label.layout()
                val descent = if (label.text().all(Char::isDigit)) 0
                else (0.22f * with(density) { layout.layoutInput.style.fontSize.toPx() }).roundToInt()
                label.positionInRoot.y + layout.lastBaseline + descent
            }
            val room = (cell.bottom - inkBottom - with(density) { 1.dp.roundToPx() }).roundToInt()
            val total = room.coerceIn(2, 2 * with(density) { 3.dp.roundToPx() })
            if (heights.size != 2 || heights.any { it < total / 2 || it > total - total / 2 }) {
                wrong += "${textsByCell.getValue(i).first().text()}: $heights of $total"
            }
        }
        assertTrue(wrong.isEmpty(), "${wrong.size} cells with wrong bars, e.g. ${wrong.take(3)}: $at")
        // A text taller than its own box cannot be moved clear; only the very low cells may have one.
        val (fitting, overflowing) = labels.partition {
            it.layout().run { multiParagraph.height <= layoutInput.constraints.maxHeight + 1f }
        }
        if (!veryLowCells) assertEquals(emptyList<String>(), overflowing.map { it.text() }, "texts taller than their box: $at")
        val covered = fitting.filter { label ->
            val layout = label.layout()
            val descent = if (label.text().all(Char::isDigit)) 0f
            else 0.2f * with(density) { layout.layoutInput.style.fontSize.toPx() }
            val top = barsByCell.getValue(cellOf(label)).minOf { it.positionInRoot.y }
            label.positionInRoot.y + layout.lastBaseline + descent > top + 0.5f
        }.map { it.text() }
        assertEquals(emptyList<String>(), covered, "texts under the progress bars: $at")
    }

    private fun SemanticsNode.layout(): TextLayoutResult = mutableListOf<TextLayoutResult>()
        .also { config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }.single()

    private fun SemanticsNode.text() = config[SemanticsProperties.Text].joinToString()

    /** At most two lines, no ellipsis, no word broken in the middle. */
    private fun TextLayoutResult.showsWholeName(): Boolean {
        val text = layoutInput.text.text
        return lineCount <= 2 && !isLineEllipsized(lineCount - 1) && getLineEnd(lineCount - 1) == text.length &&
            (1 until lineCount).all { line ->
                val start = getLineStart(line)
                text[start - 1] == ' ' || text.wordAt(start).breaksAnywhere()
            } &&
            multiParagraph.height <= layoutInput.constraints.maxHeight + 1f
    }

    private fun String.wordAt(index: Int) =
        substring(lastIndexOf(' ', index) + 1, indexOf(' ', index).takeIf { it >= 0 } ?: length)

    /** The rule of `breaksAnywhere()` in GridFill.kt: these scripts wrap inside what no space divides. */
    private fun String.breaksAnywhere(): Boolean =
        any { it.code >= 0x2E80 || it in '\u0E00'..'\u0EFF' || it in '\u1000'..'\u109F' || it in '\u1780'..'\u17FF' }

    private fun collect(body: ((Case, Int, Int, Density) -> Unit) -> Unit) {
        val failures = mutableListOf<String>()
        body { case, w, h, d -> try { assertFills(case, w, h, d) } catch (e: AssertionError) { failures += e.message.orEmpty() } }
        assertTrue(failures.isEmpty(), "${failures.size} failures:\n" + failures.joinToString("\n"))
    }

    @Test fun everyStepFillsTheScreenWithoutScrolling() {
        collect { check -> for (case in cases) for ((w, h) in phones) check(case, w, h, Density(1f)) }
    }

    /** Pixel rounding must not add up, and a large font must not bring the scroll back. */
    @Test fun alsoAtOddDensitiesAndLargeFonts() {
        collect { check ->
            for (case in cases) for ((w, h) in phones) for (d in listOf(Density(2.625f), Density(2f, 2f))) check(case, w, h, d)
        }
    }

    /** What is left of the smallest phone beside its status bar and three navigation buttons, both ways round. */
    @Test fun alsoInTheRoomASmallPhoneLeaves() {
        collect { check ->
            for (case in cases) for ((w, h) in listOf(320 to 497, 521 to 296)) check(case, w, h, Density(2f, 1.3f))
        }
    }

    /** The names that stay cut at their smallest size, with the test font; every other one shows whole. */
    @Test fun onlyTheLongestNamesAreCutOnASmallPhone() {
        fun cutAt(name: String, width: Int, height: Int): Set<String> {
            assertFills(cases.single { it.name == name }, width, height, Density(1f))
            return cutNames
        }
        assertEquals(setOf("Revelation of John"), cutAt("long names", 320, 569))
        assertEquals(setOf("1 Thessalonians", "2 Thessalonians", "Revelation of John"), cutAt("grouped long names", 320, 569))
        assertEquals(emptySet(), cutAt("long names", 411, 915))
        assertEquals(emptySet(), cutAt("grouped long names", 411, 915))
    }

    /**
     * The full names of the books in [language] that are cut on a small phone. Not by [showsWholeName]: a cut line of a
     * name without spaces does not report its ellipsis.
     */
    private fun cutNamesOnASmallPhone(language: String): Set<String> {
        val localised = localisedBooks(language)
        var cut = emptySet<String>()
        show(Case(language, GridStep.BOOK, 66, longNames = true, localised = localised), 320, 569, Density(2f)) {
            val shown = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult) and hasAnyAncestor(grid),
                useUnmergedTree = true).fetchSemanticsNodes().filter { it.text() in localised.second }
            assertEquals(localised.second.toSet(), shown.map { it.text() }.toSet(), "full names: $language")
            cut = shown.filter { it.layout().multiParagraph.didExceedMaxLines }.map { it.text() }.toSet()
        }
        return cut
    }

    /** Skips the test without a font for [sample]'s script: the widths of missing glyphs say nothing about the names. */
    private fun assumeFontFor(script: String, sample: Char) = assumeTrue("no $script font",
        FontMgr.default.matchFamilyStyleCharacter(null, FontStyle.NORMAL, null, sample.code) != null)

    /** Names without spaces can wrap anywhere, but columns narrower than a whole name cut and shrink more of them. */
    @Test fun noChineseNameIsCutOnASmallPhone() {
        assumeFontFor("Chinese", '创')
        assertEquals(emptySet(), cutNamesOnASmallPhone("zh_CN"))
    }

    @Test fun onlyTheLongestThaiNamesAreCutOnASmallPhone() {
        assumeFontFor("Thai", 'ก')
        assertEquals(emptySet(), cutNamesOnASmallPhone("th") - setOf("เฉลยธรรมบัญญัติ", "กิจการของอัครทูต"))
    }

    /** In the lowest cells both bars keep at least a pixel each, and the text moves up for them. */
    @Test fun bothBarsShowInVeryLowCells() {
        val failures = mutableListOf<String>()
        for (case in cases) for ((w, h) in listOf(320 to 300, 320 to 360, 640 to 220, 640 to 260)) {
            for (d in listOf(Density(1f), Density(2f, 1.3f))) {
                show(case, w, h, d) {
                    try { assertBars(case, "${case.name} at ${w}x$h, $d", d, veryLowCells = true) }
                    catch (e: AssertionError) { failures += e.message.orEmpty() }
                }
            }
        }
        assertTrue(failures.isEmpty(), "${failures.size} failures:\n" + failures.joinToString("\n"))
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
