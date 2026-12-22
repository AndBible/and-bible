package net.bible.sharedui.reading.host.slots

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import net.bible.android.view.activity.navigation.columnMajor
import net.bible.android.view.activity.navigation.layoutGrid
import net.bible.sharedcore.navigation.BookPick
import net.bible.sharedcore.navigation.ChapterPick
import net.bible.sharedcore.navigation.GridButton
import net.bible.sharedcore.navigation.GridChoosePassageController
import net.bible.sharedcore.navigation.GridOptions
import net.bible.sharedcore.navigation.GridStep
import net.bible.sharedcore.navigation.GridUi
import net.bible.sharedui.components.AbQuickSheetTag
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.strings.iosStrings
import net.bible.sharedui.theme.AbTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Issue #4133: the Choose Book quick sheet must size itself to its grid — the book list tall
 * enough for all its rows when the window allows, a chapter grid as tall as its own rows (a
 * one-chapter book is one row, not the earlier step's height), and never more than half the window
 * (#4207: the rows scroll inside the sheet).
 */
@OptIn(ExperimentalTestApi::class)
class GridSheetSizesToContentTest {
    private val strings = iosStrings("en")

    /** Book ids 0..65 -> "Book<n>"; Jude (id 0) has 1 chapter, Psalms (id 1) 150, the rest 21. */
    private fun chapterCount(book: Int) = when (book) { 0 -> 1; 1 -> 150; else -> 21 }

    private fun grid(step: GridStep, title: String, labels: List<String>, isBookGrid: Boolean): GridUi {
        val layout = layoutGrid(labels.size, isPortrait = true, isBookGrid = isBookGrid)
        val buttons = labels.mapIndexed { i, label -> GridButton(i + if (isBookGrid) 0 else 1, label) }
        return GridUi(step, title, layout.columns, showLongNames = false, showProgress = false,
            showDeutToggle = false, buttons = columnMajor(buttons, layout.columns), minRows = layout.rows)
    }

    private fun controller(bookBuilt: CompletableDeferred<Unit>? = null, onBuild: () -> Unit = {}): GridChoosePassageController {
        var book = 0
        return GridChoosePassageController(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            initialOptions = GridOptions(true, false, false, false, false, false),
            buildStep = { step, _ ->
                onBuild()
                if (step == GridStep.BOOK) bookBuilt?.await()
                if (step == GridStep.BOOK) grid(step, "Books", (0 until 66).map { "Book$it" }, isBookGrid = true)
                else grid(step, "Book$book", (1..chapterCount(book)).map { "c$it" }, isBookGrid = false)
            },
            onPersistOptions = {},
            onPickBook = { book = it; BookPick.GoChapter },
            onPickChapter = { ChapterPick.Finish("x") },
            onPickVerse = { "x" },
            onFinish = {},
        )
    }

    @Test
    fun openingSheetBeforeWindowMeasurementDoesNotRebuildTheGrid() = runComposeUiTest {
        val size = mutableStateOf(IntSize.Zero)
        val window = object : WindowInfo {
            override val isWindowFocused = true
            override val containerSize get() = size.value
        }
        var builds = 0
        val controller = controller(onBuild = { builds++ })
        setContent {
            CompositionLocalProvider(LocalStrings provides strings, LocalWindowInfo provides window) {
                AbTheme(darkTheme = false, disableAnimations = true) {
                    GridKeyChooserSheetFor(controller, "Fallback") {}
                }
            }
        }
        onNodeWithTag(AbQuickSheetTag).assertExists()
        runOnIdle { size.value = IntSize(360, 640) }
        runOnIdle { assertEquals(1, builds, "first measurement must not rebuild the open book grid") }
        runOnIdle { size.value = IntSize(0, 640) }
        runOnIdle { assertEquals(1, builds, "a partially measured size must not rebuild the grid") }
        runOnIdle { size.value = IntSize.Zero }
        runOnIdle { assertEquals(1, builds, "unmeasured sizes must not invalidate the last known orientation") }
        runOnIdle { size.value = IntSize(640, 360) }
        runOnIdle { assertEquals(2, builds, "a real rotation must still rebuild the grid") }
    }

    @Test
    fun sheetHeightFollowsTheGridAndIsCapped() = runComposeUiTest {
        val controller = controller()
        setContent {
            CompositionLocalProvider(LocalStrings provides strings) {
                AbTheme(darkTheme = false, disableAnimations = true) {
                    GridKeyChooserSheetFor(controller, "Fallback") {}
                }
            }
        }
        waitForIdle()
        // The sheet is its own root (a popup layer); the window is the tallest root.
        val window = onAllNodes(isRoot()).fetchSemanticsNodes().maxOf { it.size.height }.toFloat()

        // Book list: the sheet is a share of the window and no more than half of it (#4207); the 66 books scroll
        // inside it, down to the last.
        val bookSheet = sheetHeight()
        assertTrue(bookSheet <= window * 0.5f + 1f, "the book sheet $bookSheet is over half of the window $window")
        assertTrue(bookSheet > window * 0.3f, "the book sheet $bookSheet did not use the room it has")
        onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Book65"))
        val last = onNode(hasClickAction() and hasText("Book65")).fetchSemanticsNode()
        assertTrue(last.positionInRoot.y + last.size.height <= window, "Book65 is below the window")
        onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Book0"))

        // A one-chapter book: the sheet shrinks to a single grid row.
        onNode(hasClickAction() and hasText("Book0")).performClick()
        waitForIdle()
        val judeSheet = sheetHeight()
        assertTrue(judeSheet < bookSheet / 2, "one-chapter sheet $judeSheet not much shorter than book sheet $bookSheet")

        // Back, then a 150-chapter book: the sheet grows but stays at half the window at most.
        onNodeWithContentDescription(strings.settingsEditorBack).performClick()
        waitForIdle()
        onNode(hasClickAction() and hasText("Book1")).performClick()
        waitForIdle()
        val psalmsSheet = sheetHeight()
        assertTrue(psalmsSheet > judeSheet, "150-chapter sheet $psalmsSheet not taller than one-chapter $judeSheet")
        assertTrue(psalmsSheet <= window * 0.5f + 1f, "150-chapter sheet $psalmsSheet is over half of the window $window")
    }

    @Test
    fun fittedBookGridLeavesBodySwipeToTheSheetAtFractionalDensity() = runSkikoComposeUiTest(
        size = Size(540f, 1600f), density = Density(1.25f),
    ) {
        val controller = controller()
        var closed = 0
        setContent {
            CompositionLocalProvider(LocalStrings provides strings) {
                AbTheme(darkTheme = false, disableAnimations = true) {
                    GridKeyChooserSheetFor(controller, "Fallback") { closed++ }
                }
            }
        }
        // The 2.dp cell padding is 2.5 px on each side and rounded separately at this density.
        onNode(hasClickAction() and hasText("Book65")).assertIsDisplayed()
        onNode(hasClickAction() and hasText("Book0")).performTouchInput {
            swipeDown(endY = bottom + 730f, durationMillis = 180)
        }
        runOnIdle { assertEquals(1, closed, "a fitting book grid must leave the drag to the sheet") }
    }

    /**
     * The book list builds after the sheet has opened (the empty gap is 0dp tall): with animations
     * off the sheet must still grow to the whole list instead of staying stranded at its first size.
     */
    @Test
    fun sheetGrowsToABookListThatArrivesAfterOpening() = runComposeUiTest {
        val bookBuilt = CompletableDeferred<Unit>()
        val controller = controller(bookBuilt)
        setContent {
            CompositionLocalProvider(LocalStrings provides strings) {
                AbTheme(darkTheme = false, disableAnimations = true) {
                    GridKeyChooserSheetFor(controller, "Fallback") {}
                }
            }
        }
        waitForIdle()
        val emptySheet = sheetHeight()
        bookBuilt.complete(Unit)
        waitForIdle()
        val window = onAllNodes(isRoot()).fetchSemanticsNodes().maxOf { it.size.height }.toFloat()
        assertTrue(sheetHeight() > emptySheet, "the sheet did not grow with the book list")
        onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Book65"))
        val last = onNode(hasClickAction() and hasText("Book65")).fetchSemanticsNode()
        assertTrue(last.positionInRoot.y + last.size.height <= window, "the last book row is below the window")
    }

    private fun ComposeUiTest.sheetHeight(): Float =
        onNodeWithTag(AbQuickSheetTag).fetchSemanticsNode().size.height.toFloat()
}
