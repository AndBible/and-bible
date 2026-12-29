package net.bible.sharedui.reading.host.slots

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import net.bible.android.view.activity.navigation.layoutGrid
import net.bible.android.view.activity.navigation.orderGridButtons
import net.bible.sharedcore.navigation.BookPick
import net.bible.sharedcore.navigation.ChapterPick
import net.bible.sharedcore.navigation.GridButton
import net.bible.sharedcore.navigation.GridChoosePassageController
import net.bible.sharedcore.navigation.GridOption
import net.bible.sharedcore.navigation.GridOptions
import net.bible.sharedcore.navigation.GridStep
import net.bible.sharedcore.navigation.GridUi
import net.bible.sharedui.components.AbQuickSheetTag
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.strings.iosStrings
import net.bible.sharedui.theme.AbTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/** #4411: on a phone whose sheet cannot show all the books at once, the chooser opens on the full screen by default. */
@OptIn(ExperimentalTestApi::class)
class GridChooserDefaultPresentationTest {
    private val strings = iosStrings("en")
    private val categories = listOf(5, 12, 5, 5, 12, 5, 13, 9)
    private var persisted: GridOptions? = null

    private fun controller(
        portrait: Boolean, books: Int, chosen: Boolean?, grouped: Boolean, built: CompletableDeferred<Unit>?, layoutKnown: Boolean,
    ) = GridChoosePassageController(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        initialOptions = GridOptions(true, false, grouped, grouped, false, false, fullScreen = chosen),
        buildStep = { step, options ->
            built?.await()
            stepUi(step, options, portrait, books).let { ui ->
                ui.copy(showProgress = true, buttons = ui.buttons.map { it?.copy(readProgress = 0.5f) })
            }
        },
        onPersistOptions = { persisted = it },
        onPickBook = { BookPick.GoChapter },
        onPickChapter = { ChapterPick.GoVerse },
        onPickVerse = { "x" },
        onFinish = {},
        stepLayout = { step, options -> if (layoutKnown) stepUi(step, options, portrait, books) else null },
    )

    private fun stepUi(step: GridStep, options: GridOptions, portrait: Boolean, books: Int): GridUi {
        val count = if (step == GridStep.BOOK) books else 3
        val layout = layoutGrid(count, portrait, isBookGrid = step == GridStep.BOOK)
        val buttons = (0 until count).map { GridButton(it, "$step-$it") }
        var start = 0
        val sections = if (step == GridStep.BOOK && options.groupByCategory) {
            categories.map { n -> buttons.subList(start, start + n).also { start += n } }
        } else null
        return GridUi(step, "Title-$step", layout.columns, options.longNames, false, false,
            orderGridButtons(buttons, layout.columns, options.ltr), sections, layout.rows)
    }

    private fun open(
        width: Int, height: Int, books: Int = 66, phone: Boolean = true, chosen: Boolean? = null,
        grouped: Boolean = false, density: Density = Density(1f), built: CompletableDeferred<Unit>? = null,
        layoutKnown: Boolean = false,
        body: SkikoComposeUiTest.(GridChoosePassageController, (IntSize) -> Unit) -> Unit,
    ) = runSkikoComposeUiTest(Size(width * density.density, height * density.density), density) {
        val c = controller(height > width, books, chosen, grouped, built, layoutKnown)
        val size = mutableStateOf(IntSize((width * density.density).toInt(), (height * density.density).toInt()))
        setContent {
            CompositionLocalProvider(
                LocalStrings provides strings,
                LocalWindowInfo provides object : WindowInfo {
                    override val isWindowFocused = true
                    override val containerSize get() = size.value
                },
            ) {
                AbTheme(darkTheme = false, disableAnimations = true) {
                    GridKeyChooserSheetFor(c, "Fallback", phoneScreen = phone) {}
                }
            }
        }
        waitForIdle()
        body(c) { size.value = it }
    }

    private fun SkikoComposeUiTest.assertFullScreen(expected: Boolean, message: String = "") {
        waitForIdle()
        assertEquals(if (expected) 1 to 0 else 0 to 1, shown(), "full screen to sheet $message")
    }

    private fun SkikoComposeUiTest.shown() =
        onAllNodes(hasTestTag("gridKeyChooserFullScreen")).fetchSemanticsNodes().size to
            onAllNodes(hasTestTag(AbQuickSheetTag)).fetchSemanticsNodes().size

    private fun SkikoComposeUiTest.scrolls(): Boolean =
        onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].maxValue() > 0f

    /** The prediction against the real sheet: it stays the default only where it really shows every book. */
    @Test fun theDefaultSheetNeverScrolls() {
        // 556dp of sheet for 66 books in 11 rows: 0.7 of 795dp. At 1.3x font the header stays at 48dp.
        val cases = listOf(
            Triple(320, 569, true), Triple(360, 640, true), Triple(411, 793, true), Triple(411, 795, false),
            Triple(411, 914, false), Triple(480, 1200, false), Triple(914, 411, true),
        )
        for ((width, height, full) in cases) for (density in listOf(Density(1f), Density(2f, 1.3f))) {
            open(width, height, density = density) { _, _ ->
                assertFullScreen(full, "at ${width}x$height, $density")
                if (!full) assertEquals(false, scrolls(), "the default sheet scrolls at ${width}x$height, $density")
            }
        }
    }

    @Test fun categoryGroupsCountTheirRowsAndGaps() {
        // 13 rows and seven gaps: 572 + 56 + 8 + 64 = 700dp, 0.7 of 1000dp.
        open(480, 998, grouped = true) { _, _ -> assertFullScreen(true) }
        open(480, 1000, grouped = true) { _, _ ->
            assertFullScreen(false)
            assertEquals(false, scrolls())
        }
    }

    @Test fun theSheetIsTallerThanHalfOnlyWhereThatShowsEveryBook() {
        // 11 rows at the preferred 48dp pitch.
        open(411, 914, chosen = false) { _, _ -> assertEquals(600f, sheetHeight()) }
        open(360, 640, chosen = false) { _, _ -> assertEquals(320f, sheetHeight()) }
        open(800, 1000, phone = false) { _, _ -> assertEquals(500f, sheetHeight()) }
    }

    private fun SkikoComposeUiTest.sheetHeight() =
        onNode(hasTestTag(AbQuickSheetTag)).fetchSemanticsNode().size.height.toFloat()

    @Test fun aSmallPhoneOpensTheFullScreenByDefault() = open(360, 640) { _, _ -> assertFullScreen(true) }

    @Test fun aShortBookListStaysInTheSheet() = open(411, 914, books = 27) { _, _ -> assertFullScreen(false) }

    @Test fun aTabletKeepsTheSheetEvenWhenTheBooksDoNotFit() = open(800, 600, phone = false) { _, _ ->
        assertEquals(true, scrolls())
        assertFullScreen(false)
    }

    @Test fun theUsersChoiceWinsBothWays() {
        open(360, 640, chosen = false) { _, _ -> assertFullScreen(false) }
        open(411, 914, chosen = true) { _, _ -> assertFullScreen(true) }
        open(800, 600, phone = false, chosen = true) { _, _ -> assertFullScreen(true) }
    }

    @Test fun uncheckingTheDefaultFullScreenStoresTheSheet() = open(360, 640) { _, _ ->
        onNodeWithContentDescription(strings.menu).performClick()
        onNodeWithText("Full screen").assertIsOn().performClick()
        assertFullScreen(false)
        assertEquals(false, persisted?.fullScreen)
    }

    @Test fun nothingIsShownBeforeTheBookListDecides() {
        val built = CompletableDeferred<Unit>()
        open(360, 640, built = built) { _, _ ->
            assertEquals(0 to 0, shown())
            built.complete(Unit)
            assertFullScreen(true)
        }
    }

    /** The book list can take seconds on a slow phone: the known layout opens the right container at once. */
    @Test fun theKnownLayoutDecidesWhileTheBookListLoads() {
        open(360, 640, built = CompletableDeferred(), layoutKnown = true) { _, _ -> assertFullScreen(true) }
        open(411, 914, built = CompletableDeferred(), layoutKnown = true) { _, _ -> assertFullScreen(false) }
    }

    @Test fun aTabletDoesNotWaitForTheBookList() =
        open(800, 1200, phone = false, built = CompletableDeferred()) { _, _ -> assertFullScreen(false) }

    @Test fun theDefaultIsKeptForTheWholeOpening() = open(411, 780) { c, resize ->
        assertFullScreen(true)
        onNode(hasClickAction() and hasText("BOOK-0")).performClick()
        assertFullScreen(true, "at the three-chapter step, which would fit in the sheet")
        runOnIdle { resize(IntSize(411, 1600)) }
        assertFullScreen(true, "after the window grew")
        runOnIdle { c.back() }
        assertFullScreen(true, "back at the books")
    }

    @Test fun theSheetIsKeptWhenAnOptionMakesTheListTaller() = open(411, 914) { c, resize ->
        assertFullScreen(false)
        runOnIdle { c.toggle(GridOption.GROUP_BY_CATEGORY) }
        assertFullScreen(false, "grouped")
        assertEquals(true, scrolls(), "the grouped list must be the taller one")
        runOnIdle { resize(IntSize(1200, 480)) }
        assertFullScreen(false, "rotated")
        assertEquals(null, persisted?.fullScreen)
    }

    private fun SkikoComposeUiTest.bookBounds() = onAllNodes(hasClickAction() and hasText("BOOK-", substring = true))
        .fetchSemanticsNodes().map { it.positionInRoot to it.size }

    /** Both containers: the books and the options menu are there and usable while the progress bars load. */
    @Test fun theBooksAreUsableBeforeTheirProgressIsLoadedAndDoNotMove() {
        for (height in listOf(640, 914)) {
            val built = CompletableDeferred<Unit>()
            open(360, height, built = built, layoutKnown = true) { c, _ ->
                assertEquals("Title-BOOK", c.ui.value?.title)
                onNodeWithContentDescription(strings.menu).assertExists()
                val before = bookBounds()
                assertEquals(66, before.size, "books shown at $height")
                built.complete(Unit)
                waitForIdle()
                assertEquals(0.5f, c.ui.value?.buttons?.first()?.readProgress)
                assertEquals(before, bookBounds(), "the late bars moved the books at $height")
            }
            val late = CompletableDeferred<Unit>()
            open(360, height, built = late, layoutKnown = true) { c, _ ->
                onNode(hasClickAction() and hasText("BOOK-0")).performClick()
                late.complete(Unit)
                waitForIdle()
                assertEquals(GridStep.CHAPTER, c.step.value)
                onNode(hasClickAction() and hasText("CHAPTER-0")).assertExists()
            }
        }
    }

    @Test fun failedProgressStillShowsTheBooks() {
        for (height in listOf(640, 914)) {
            val failed = CompletableDeferred<Unit>().apply { completeExceptionally(IllegalStateException("progress database")) }
            open(360, height, built = failed, layoutKnown = true) { _, _ ->
                assertFullScreen(height == 640)
                assertEquals(66, bookBounds().size, "books shown at $height")
            }
        }
    }
}
