/*
 * Copyright (c) 2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
 *
 * This file is part of AndBible: Bible Study (http://github.com/AndBible/and-bible).
 *
 * AndBible is free software: you can redistribute it and/or modify it under the
 * terms of the GNU General Public License as published by the Free Software Foundation,
 * either version 3 of the License, or (at your option) any later version.
 *
 * AndBible is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with AndBible.
 * If not, see http://www.gnu.org/licenses/.
 */
package net.bible.sharedui.reading

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import net.bible.sharedcore.reading.ReadingSearchBarState
import net.bible.sharedcore.reading.ToolbarState
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.strings.iosStrings
import net.bible.sharedui.theme.AbTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The reading toolbar on a 320 dp wide window with large system fonts (#4368, #4369). No host font cap, as on Android. */
@OptIn(ExperimentalTestApi::class)
class ReadingToolbarNarrowBarTest {
    private val strings = iosStrings("en")
    private var submits = 0
    private var resultsShown = 0

    /** What the bar shows now; the callbacks of a search and of an edit update it, as the host does. */
    private var liveBar by mutableStateOf<ReadingSearchBarState?>(null)

    private fun ComposeUiTest.show(
        fontScale: Float, searchBar: ReadingSearchBarState? = null, direction: LayoutDirection = LayoutDirection.Ltr,
    ) = setContent {
        CompositionLocalProvider(
            LocalDensity provides Density(1f, fontScale = fontScale), LocalLayoutDirection provides direction,
        ) {
            AbTheme {
                CompositionLocalProvider(LocalStrings provides strings) {
                    Box(Modifier.width(320.dp)) {
                        ReadingToolbar(
                            state = ToolbarState(
                                "Col 3:22", "Version 1933/1953", false, true, true, false, 0, true, false, true, false,
                            ),
                            icons = icons(),
                            callbacks = callbacks(),
                            searchBar = liveBar ?: searchBar,
                            searchBarCallbacks = searchBar?.let { searchCallbacks() },
                        )
                    }
                }
            }
        }
    }

    @Test
    fun bothTitleRowsFitTheBarAtLargeFontScales() {
        for (scale in listOf(1f, 1.4f, 1.6f, 2f, 3.1f)) runComposeUiTest {
            show(scale)
            waitForIdle()
            for (text in listOf("Col 3:22", "Version 1933/1953")) {
                val node = onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
                // The Column squeezes a row that does not fit, so its bounds never leave the bar: compare the height
                // the text needs with the height it got.
                val layouts = mutableListOf<TextLayoutResult>()
                node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
                val needed = layouts.single().multiParagraph.height
                assertTrue(needed <= node.size.height + 0.5f, "'$text' needs $needed, got ${node.size.height} at font scale $scale")
                assertTrue(node.positionInRoot.y >= 0f, "'$text' starts above the bar at $scale")
                assertTrue(node.positionInRoot.y + node.size.height <= 56f, "'$text' ends below the bar at $scale")
            }
        }
    }

    @Test
    fun theSearchButtonFitsANarrowBarAndStartsTheSearch() {
        for (scale in listOf(1f, 2f)) runComposeUiTest {
            submits = 0
            show(scale, ReadingSearchBarState("light", listOf("water"), resultsAvailable = true, submitPending = true))
            val button = onNodeWithContentDescription(strings.searchSubmit)
            button.assertIsDisplayed()
            for (other in listOf(strings.searchClose, strings.searchClear, strings.searchOptions, strings.menu)) {
                onNodeWithContentDescription(other).assertIsDisplayed()
            }
            val text = onNodeWithTag(SEARCH_FIELD_TAG).fetchSemanticsNode().size.width - 48
            assertTrue(text >= 80, "room left for the text: $text dp")
            button.performClick()
            assertEquals(1, submits)
        }
    }

    @Test
    fun theSearchButtonGivesItsPlaceToTheResultsOrTheHistory() {
        for (bar in listOf(
            ReadingSearchBarState("light", resultsAvailable = true),
            ReadingSearchBarState("", listOf("water")),
        )) runComposeUiTest {
            show(1f, bar)
            onNodeWithContentDescription(strings.searchSubmit).assertDoesNotExist()
        }
    }

    /**
     * The first tap searches, which changes what the row offers; the second tap at the same place must then not hit
     * Clear. The text field and Clear keep their places too.
     */
    @Test
    fun aDoubleTapOnSearchKeepsTheTextAndNothingInTheRowMoves() {
        for (scale in listOf(1f, 2f)) for (direction in LayoutDirection.entries) runComposeUiTest {
            submits = 0
            liveBar = ReadingSearchBarState("light", listOf("water"), submitPending = true)
            show(scale, liveBar, direction)
            fun bounds() = listOf(strings.searchClose, strings.searchClear, strings.searchOptions, strings.menu)
                .map { onNodeWithContentDescription(it).fetchSemanticsNode().boundsInRoot } +
                onNodeWithTag(SEARCH_FIELD_TAG).fetchSemanticsNode().boundsInRoot
            val before = bounds()
            val spot = onNodeWithContentDescription(strings.searchSubmit).fetchSemanticsNode().boundsInRoot.center
            repeat(2) {
                onRoot().performTouchInput { click(spot) }
                waitForIdle()
            }
            assertEquals("light", liveBar?.query, "scale $scale, $direction")
            assertEquals(1, submits)
            assertEquals(before, bounds(), "scale $scale, $direction")
        }
    }

    @Test
    fun aBlankFieldWithoutHistoryShowsADisabledSearchButton() = runComposeUiTest {
        submits = 0
        show(1f, ReadingSearchBarState(""))
        onNodeWithContentDescription(strings.searchSubmit).assertIsDisplayed().performClick()
        assertEquals(0, submits)
    }

    @Test
    fun earlierResultsStayReachableFromTheMenuWhileTheRowHasNoButtonForThem() {
        for (bar in listOf(
            ReadingSearchBarState("lights", resultsAvailable = true, submitPending = true),
            ReadingSearchBarState("", resultsAvailable = true),
        )) runComposeUiTest {
            resultsShown = 0
            show(1f, bar)
            onNodeWithContentDescription(strings.menu).performClick()
            onNodeWithText(strings.searchShowResults).performClick()
            assertEquals(1, resultsShown)
        }
    }

    @Composable
    private fun icons() = ColorPainter(Color.Gray).let { p -> ReadingToolbarIcons(p, p, p, p, p, p, p, p, p) }

    private fun searchCallbacks() = ReadingSearchBarCallbacks(
        onQueryChange = { liveBar = liveBar?.copy(query = it) },
        onSubmit = { submits++; liveBar = liveBar?.copy(submitPending = false, resultsAvailable = true) }, onRecentTermsOpen = {}, onRecentTermsDismiss = {},
        onRecentTermSelected = {}, onOpenSettings = {}, onClose = {}, onImeRequestHandled = {},
        onFieldFocusChanged = {}, onRebuildIndex = {}, onShowResults = { resultsShown++ },
    )

    private fun callbacks() = ReadingToolbarCallbacks(
        onHome = {}, onTitleTap = {}, onTitleLongPress = {}, onTitleFlingVertical = {},
        onTitleFlingHorizontal = {}, onBible = {}, onBibleLong = {}, onCommentary = {},
        onCommentaryLong = {}, onStrongs = {}, onStrongsLong = {}, onSearch = {}, onSpeak = {},
        onSpeakLong = {}, onWorkspace = {}, onOverflow = {},
    )
}
