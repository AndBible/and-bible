package net.bible.sharedui.reading.host.slots

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.navigationevent.NavigationEventInput
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import net.bible.android.view.activity.navigation.orderGridButtons
import net.bible.android.view.activity.navigation.layoutGrid
import net.bible.sharedcore.navigation.BookPick
import net.bible.sharedcore.navigation.ChapterPick
import net.bible.sharedcore.navigation.GridButton
import net.bible.sharedcore.navigation.GridChoosePassageController
import net.bible.sharedcore.navigation.GridOption
import net.bible.sharedcore.navigation.GridOptions
import net.bible.sharedcore.navigation.GridStep
import net.bible.sharedcore.navigation.GridUi
import net.bible.sharedui.HostBackDispatcher
import net.bible.sharedui.PlatformBackHandler
import net.bible.sharedui.components.AbQuickSheetTag
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.strings.iosStrings
import net.bible.sharedui.theme.AbTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class GridKeyChooserFullScreenTest {
    private val strings = iosStrings("en")

    private class EscapeInput : NavigationEventInput() {
        fun onKeyEvent(key: Key, type: KeyEventType) {
            if (key == Key.Escape && type == KeyEventType.KeyDown) {
                dispatchOnBackCompleted()
            }
        }
    }

    private fun controller(size: () -> IntSize, activeBook: Boolean = false) = GridChoosePassageController(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        initialOptions = GridOptions(true, false, false, false, false, false, fullScreen = true),
        buildStep = { step, options ->
            val count = if (step == GridStep.BOOK) if (options.showScripture) 66 else 73 else 150
            val dimensions = size()
            val layout = layoutGrid(count, isPortrait = dimensions.height > dimensions.width, isBookGrid = step == GridStep.BOOK)
            val buttons = (0 until count).map { GridButton(it, "$step-$it", isCurrent = activeBook && step == GridStep.BOOK && it == 65) }
            GridUi(step, "Title-$step", layout.columns, false, false, true,
                if (step == GridStep.BOOK && options.groupByCategory) buttons
                else orderGridButtons(buttons, layout.columns, options.ltr),
                sections = if (step == GridStep.BOOK && options.groupByCategory && count == 66) {
                    var start = 0
                    listOf(5, 12, 5, 5, 12, 5, 13, 9).map { n ->
                        buttons.subList(start, start + n).also { start += n }
                    }
                } else if (step == GridStep.BOOK && options.groupByCategory) buttons.chunked(22) else null,
                minRows = layout.rows)
        },
        onPersistOptions = {},
        onPickBook = { BookPick.GoChapter },
        onPickChapter = { ChapterPick.GoVerse },
        onPickVerse = { "result" },
        onFinish = {},
    )

    private fun runChooser(activeBook: Boolean = false, width: Int = 360, height: Int = 640, modelSize: IntSize? = null, body: androidx.compose.ui.test.DesktopComposeUiTest.(GridChoosePassageController, () -> Int, () -> Int, (IntSize) -> Unit, () -> Unit) -> Unit) =
        runDesktopComposeUiTest(width = width, height = height) {
            val size = mutableStateOf(IntSize(width, height))
            val c = controller({ modelSize ?: size.value }, activeBook)
            var closed = 0
            var outer = 0
            val backInput = EscapeInput()
            setContent {
                CompositionLocalProvider(
                    LocalStrings provides strings,
                    LocalWindowInfo provides object : WindowInfo {
                        override val isWindowFocused = true
                        override val containerSize get() = size.value
                    },
                ) {
                    AbTheme(darkTheme = false, disableAnimations = true) {
                        HostBackDispatcher.Attach()
                        // Headless scenes do not have Compose Desktop's window-level Escape input.
                        val dispatcher = checkNotNull(HostBackDispatcher.currentDispatcher())
                        DisposableEffect(dispatcher) {
                            dispatcher.addInput(backInput)
                            onDispose { dispatcher.removeInput(backInput) }
                        }
                        PlatformBackHandler(true) { outer++ }
                        GridKeyChooserSheetFor(c, "Fallback") { closed++ }
                    }
                }
            }
            waitForIdle()
            body(c, { closed }, { outer }, { size.value = it }, {
                runOnIdle { backInput.onKeyEvent(Key.Escape, KeyEventType.KeyDown) }
            })
        }

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    @Test fun disabledAnimationsDisableDialogTransition() {
        assertFalse(gridChooserDialogProperties(disableAnimations = true).animateTransition)
    }

    @Test fun optionOnRendersFullScreenWithoutSheet() = runChooser { _, _, _, _, _ ->
        onNodeWithTag("gridKeyChooserFullScreen").assertExists()
        onNodeWithTag(AbQuickSheetTag).assertDoesNotExist()
    }

    @Test fun allBooksFitAt360x640() = runChooser { _, _, _, _, _ ->
        onNodeWithTag("gridKeyChooserFullScreen").assertExists()
        val range = onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        assertEquals(0f, range.maxValue(), "66 books must fit without scrolling")
    }

    @Test fun flatBooksFitInViewportRemainingAfterPhoneInsets() = runChooser(height = 544) { _, _, _, _, _ ->
        val range = onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        assertEquals(0f, range.maxValue(), "66 books must fit after 48dp top and bottom insets")
    }

    @Test fun groupedBooksRemainReadableWhenViewportCannotFitAllRows() = runChooser(width = 240, height = 400) { c, _, _, _, _ ->
        runOnIdle { c.toggle(GridOption.GROUP_BY_CATEGORY) }
        waitForIdle()
        val first = onNode(hasClickAction() and hasText("BOOK-0")).fetchSemanticsNode()
        assertTrue(first.boundsInRoot.width >= 32f, "grouped book cells must remain readable even when scrolling is necessary")
    }

    @Test fun groupedCanonicalBooksFitAt360x640() = runChooser { c, _, _, _, _ ->
        runOnIdle { c.toggle(GridOption.GROUP_BY_CATEGORY) }
        waitForIdle()
        val range = onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        assertEquals(0f, range.maxValue(), "all eight canonical groups must fit without scrolling")
        onNode(hasClickAction() and hasText("BOOK-65")).assertExists()
    }

    @Test fun escapeWorksWithoutMakingTheSurfaceAFocusStop() = runChooser { _, closed, outer, _, pressEscape ->
        val surface = onNodeWithTag("gridKeyChooserFullScreen")
        surface.assertExists()
        assertFalse(SemanticsProperties.Focused in surface.fetchSemanticsNode().config,
            "the chooser surface must not be a keyboard or accessibility focus stop")
        pressEscape()
        waitForIdle()
        assertEquals(1, closed())
        assertEquals(0, outer())
    }

    @Test fun realEscapeInUnfocusedDialogReturnsFromChapterToBooksOnce() =
        runDesktopComposeUiTest(width = 360, height = 640) {
            val c = controller({ IntSize(360, 640) })
            var closed = 0
            var outer = 0
            setContent {
                CompositionLocalProvider(LocalStrings provides strings) {
                    AbTheme(darkTheme = false, disableAnimations = true) {
                        HostBackDispatcher.Attach()
                        PlatformBackHandler(true) { outer++ }
                        GridKeyChooserSheetFor(c, "Fallback") { closed++ }
                    }
                }
            }
            onNode(hasClickAction() and hasText("BOOK-0")).performClick()
            waitForIdle()
            assertEquals(GridStep.CHAPTER, c.step.value)
            assertEquals(0, onAllNodes(isFocused()).fetchSemanticsNodes().size, "no child should hold keyboard focus")

            // Desktop test injection sends key down/up through the dialog's Compose root.
            onNodeWithTag("gridKeyChooserFullScreen").performKeyInput { pressKey(Key.Escape) }
            waitForIdle()
            assertEquals(GridStep.BOOK, c.step.value)
            onNode(hasClickAction() and hasText("BOOK-0")).assertExists()
            assertEquals(0, closed, "one Escape must not close the chooser")
            assertEquals(0, outer, "Escape must not reach the outer back handler")
        }

    @Test fun escapeInDialogPopsStepsBeforeClosing() = runChooser { c, closed, outer, _, pressEscape ->
        onNode(hasClickAction() and hasText("BOOK-0")).performClick()
        onNode(hasClickAction() and hasText("CHAPTER-0")).performClick()
        for (expected in listOf(GridStep.CHAPTER, GridStep.BOOK)) {
            pressEscape()
            waitForIdle()
            assertEquals(expected, c.step.value)
            assertEquals(0, outer())
            assertEquals(0, closed())
        }
        pressEscape()
        waitForIdle()
        assertEquals(1, closed())
        assertEquals(0, outer())
    }

    @Test fun backWalksVerseChapterBookThenCloses() = runChooser { c, closed, _, _, _ ->
        onNode(hasClickAction() and hasText("BOOK-0")).performClick()
        onNode(hasClickAction() and hasText("CHAPTER-0")).performClick()
        assertEquals(GridStep.VERSE, c.step.value)
        for (expected in listOf(GridStep.CHAPTER, GridStep.BOOK)) {
            onNodeWithContentDescription(strings.settingsEditorBack).performClick()
            waitForIdle()
            assertEquals(expected, c.step.value)
        }
        onNodeWithContentDescription(strings.settingsEditorBack).performClick()
        waitForIdle()
        assertEquals(1, closed())
    }

    @Test fun backDoesNotReachOuterHandler() = runChooser { _, closed, outer, _, _ ->
        onNodeWithTag("gridKeyChooserFullScreen").assertExists()
        assertTrue(HostBackDispatcher.back())
        waitForIdle()
        assertEquals(1, closed())
        assertEquals(0, outer())
    }

    @Test fun togglingOffKeepsStepAndController() = runChooser { c, _, _, _, _ ->
        onNode(hasClickAction() and hasText("BOOK-0")).performClick()
        waitForIdle()
        assertEquals("Title-CHAPTER", c.ui.value?.title)
        runOnIdle { c.toggle(GridOption.FULL_SCREEN) }
        waitForIdle()
        onNodeWithTag(AbQuickSheetTag).assertExists()
        onNodeWithTag("gridKeyChooserFullScreen").assertDoesNotExist()
        assertEquals(GridStep.CHAPTER, c.step.value)
        assertEquals("Title-CHAPTER", c.ui.value?.title)
        onNodeWithContentDescription(strings.settingsEditorBack).performClick()
        waitForIdle()
        assertEquals(GridStep.BOOK, c.step.value)
    }

    @Test fun switchingPresentationPreservesGridScrollPosition() = runChooser { c, _, _, _, _ ->
        onNode(hasClickAction() and hasText("BOOK-0")).performClick()
        waitForIdle()
        val grid = onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
        grid.performScrollToIndex(60)
        waitForIdle()
        val before = grid.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        assertTrue(before > 0f)
        runOnIdle { c.toggle(GridOption.FULL_SCREEN) }
        waitForIdle()
        onNodeWithTag(AbQuickSheetTag).assertExists()
        val after = onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        assertTrue(after > 0f, "switching to sheet lost the grid scroll position")
    }

    @Test fun switchingAtTopDoesNotJumpToLateCurrentBook() = runChooser(activeBook = true) { c, _, _, _, _ ->
        val grid = onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
        grid.performScrollToIndex(0)
        waitForIdle()
        assertEquals(0f, grid.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value())
        runOnIdle { c.toggle(GridOption.FULL_SCREEN) }
        waitForIdle()
        val range = onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        assertEquals(0f, range.value(), "switching presentation must not recenter on the current book")
        onNode(hasClickAction() and hasText("BOOK-0")).assertExists()
    }

    @Test fun portraitDialogUsesViewportOrientationWhenModelWasBuiltForLandscapeScreen() =
        runChooser(modelSize = IntSize(1024, 768)) { _, _, _, _, _ ->
            val first = onNode(hasClickAction() and hasText("BOOK-0")).fetchSemanticsNode().boundsInRoot
            val seventh = onNode(hasClickAction() and hasText("BOOK-6")).fetchSemanticsNode().boundsInRoot
            assertEquals(first.left, seventh.left, "portrait has eleven books in its first column, not six")
            assertTrue(seventh.top > first.top, "the seventh book must be below the first")
        }

    @Test fun shortPortraitWindowUsesHostOrientationDespiteAppBar() =
        runChooser(width = 360, height = 420, modelSize = IntSize(1024, 768)) { _, _, _, _, _ ->
            val first = onNode(hasClickAction() and hasText("BOOK-0")).fetchSemanticsNode().boundsInRoot
            val seventh = onNode(hasClickAction() and hasText("BOOK-6")).fetchSemanticsNode().boundsInRoot
            assertEquals(first.left, seventh.left, "six portrait columns have eleven books per column")
            assertTrue(seventh.top > first.top, "the seventh book belongs below the first")
        }

    @Test fun portraitWindowRelayoutsChapterAndVerseFromLandscapeModel() =
        runChooser(modelSize = IntSize(1024, 768)) { _, _, _, _, _ ->
            onNode(hasClickAction() and hasText("BOOK-0")).performClick()
            for (step in listOf("CHAPTER", "VERSE")) {
                waitForIdle()
                onNodeWithTag("gridKeyChooserFullScreen").assertExists()
                val first = onNode(hasClickAction() and hasText("$step-0")).fetchSemanticsNode().boundsInRoot
                val eleventh = onNode(hasClickAction() and hasText("$step-10")).fetchSemanticsNode().boundsInRoot
                val sixteenth = onNode(hasClickAction() and hasText("$step-15")).fetchSemanticsNode().boundsInRoot
                assertEquals(first.left, eleventh.left, "$step needs fifteen portrait rows, not ten landscape rows")
                assertTrue(eleventh.top > first.top)
                assertTrue(sixteenth.left > first.left, "$step-15 starts the second column")
                assertEquals(first.top, sixteenth.top)
                if (step == "CHAPTER") onNode(hasClickAction() and hasText("CHAPTER-0")).performClick()
            }
        }

    @Test fun unmeasuredWindowDoesNotReplacePortraitLayoutWithLandscape() =
        runChooser(modelSize = IntSize(360, 640)) { _, _, _, resize, _ ->
            runOnIdle { resize(IntSize.Zero) }
            waitForIdle()
            val first = onNode(hasClickAction() and hasText("BOOK-0")).fetchSemanticsNode().boundsInRoot
            val seventh = onNode(hasClickAction() and hasText("BOOK-6")).fetchSemanticsNode().boundsInRoot
            assertEquals(first.left, seventh.left, "an empty window size must not reset the last measured orientation")
            assertTrue(seventh.top > first.top)
        }

    @Test fun landscapeViaSquareToPortraitRefreshesColumns() = runChooser { c, _, _, resize, _ ->
        runOnIdle { resize(IntSize(640, 360)) }
        waitForIdle()
        assertEquals(11, c.ui.value?.columns)
        runOnIdle { resize(IntSize(500, 500)) }
        waitForIdle()
        assertEquals(11, c.ui.value?.columns, "desktop treats a square window as landscape")
        runOnIdle { resize(IntSize(360, 640)) }
        waitForIdle()
        assertEquals(6, c.ui.value?.columns)
    }

    @Test fun resizeKeepsFullScreenAndStep() = runChooser { c, _, _, resize, _ ->
        onNode(hasClickAction() and hasText("BOOK-0")).performClick()
        waitForIdle()
        assertEquals(10, c.ui.value?.columns)
        runOnIdle { resize(IntSize(640, 360)) }
        waitForIdle()
        onNodeWithTag("gridKeyChooserFullScreen").assertExists()
        assertEquals(15, c.ui.value?.columns)
        assertEquals(GridStep.CHAPTER, c.step.value)
        onNode(hasClickAction() and hasText("CHAPTER-0")).assertExists()
    }

    @Test fun deutAndGroupedRebuildInFullScreen() = runChooser { c, _, _, _, _ ->
        runOnIdle { c.toggle(GridOption.GROUP_BY_CATEGORY) }
        waitForIdle()
        runOnIdle { c.toggle(GridOption.DEUTEROCANONICAL) }
        waitForIdle()
        assertNull(c.error.value)
        assertFalse(c.options.value.showScripture)
        assertTrue(c.options.value.groupByCategory)
        onNodeWithTag("gridKeyChooserFullScreen").assertExists()
        onNode(hasClickAction() and hasText("BOOK-0")).assertExists()
    }
}
