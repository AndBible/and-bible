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

package net.bible.android.view.compose.golden

import androidx.compose.runtime.Composable
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeFontScaleOption
import net.bible.android.TEST_SDK
import net.bible.sharedcore.reading.ReadingSearchBarState
import net.bible.sharedcore.reading.ToolbarState
import net.bible.sharedui.reading.ReadingSearchBarCallbacks
import net.bible.sharedui.reading.ReadingToolbar
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The reading toolbar's F6 search mode: a non-null `searchBar` replaces the whole normal row.
 *
 * There is deliberately NO golden for `recentMenuOpen = true` — an expanded `DropdownMenu` hangs
 * Roborazzi. That is why the recent-terms menu state is state-in rather than remembered inside the
 * composable: `ReadingSearchBarStateTest` and the controller's tests cover what cannot be
 * photographed.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [TEST_SDK], application = android.app.Application::class)
class ReadingToolbarSearchGoldenTest {

    private companion object {
        const val SEARCH_WORKSPACE_SEED = 0xFF7B1FA2.toInt()
    }

    private fun bar(
        query: String = "light",
        recentTerms: List<String> = listOf("light", "water"),
        recentMenuOpen: Boolean = false,
    ) = ReadingSearchBarState(query, recentTerms, recentMenuOpen)

    private fun toolbar(
        searchBar: ReadingSearchBarState = bar(),
        state: ToolbarState = ToolbarState.EMPTY.copy(pageTitle = "Genesis 1", searchable = true),
    ): @Composable () -> Unit = {
        ReadingToolbar(
            state = state,
            icons = goldenToolbarIcons(),
            callbacks = goldenToolbarCallbacks(),
            searchBar = searchBar,
            searchBarCallbacks = ReadingSearchBarCallbacks({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}),
        )
    }

    @Test fun search() = captureMatrix("ReadingToolbar", "search", heightDp = 56, content = toolbar())

    @Test
    @Config(sdk = [TEST_SDK], application = android.app.Application::class, qualifiers = "ar")
    fun search_rtl() = captureRtl("ReadingToolbar", "search", heightDp = 56, content = toolbar())

    // An empty query with no history: no clear button, and the search button is dimmed.
    @Test fun searchEmptyQuery() =
        captureGolden(
            "ReadingToolbar", "searchEmpty", EDGE_MODE, heightDp = 56,
            content = toolbar(searchBar = bar(query = "", recentTerms = emptyList())),
        )

    // An empty query with history: the clock face takes the search button's place.
    @Test fun searchHistory() =
        captureGolden(
            "ReadingToolbar", "searchHistory", EDGE_MODE, heightDp = 56,
            content = toolbar(searchBar = bar(query = "")),
        )

    // C5: with results loaded for the text in the field, the button goes back to them.
    @Test fun searchWithResults() =
        captureGolden(
            "ReadingToolbar", "searchWithResults", EDGE_MODE, heightDp = 56,
            content = toolbar(searchBar = bar().copy(resultsAvailable = true)),
        )

    // #4368: typed, not yet searched text shows the search button.
    private val pending = bar(query = "light of the world").copy(resultsAvailable = true, submitPending = true)

    @Test fun searchPending() =
        captureMatrix("ReadingToolbar", "searchPending", heightDp = 56, content = toolbar(searchBar = pending))

    @Test
    @Config(sdk = [TEST_SDK], application = android.app.Application::class, qualifiers = "ar")
    fun searchPending_rtl() =
        captureRtl("ReadingToolbar", "searchPending", heightDp = 56, content = toolbar(searchBar = pending))

    @Test
    fun searchPending_mono() {
        MONO_MODES.forEach { mode ->
            captureGolden("ReadingToolbar", "searchPending", mode, heightDp = 56, content = toolbar(searchBar = pending))
        }
    }

    @OptIn(ExperimentalRoborazziApi::class)
    @Test fun searchPendingLargeFont() =
        captureGolden(
            "ReadingToolbar", "searchPending_font20", EDGE_MODE, heightDp = 56,
            captureOptions = listOf(RoborazziComposeFontScaleOption(2f)), content = toolbar(searchBar = pending),
        )

    // The field, its icons and its placeholder must inherit the toolbar's content colour
    // (onPrimaryContainer) rather than a hard-coded one. The AbTheme is seeded with a workspace colour as
    // production does (currentWorkspaceThemeSeedArgb), so primaryContainer is tinted in light and dark.
    @Test fun searchOnAWorkspaceColouredToolbar() =
        captureGolden(
            "ReadingToolbar", "searchWorkspaceColour", EDGE_MODE, heightDp = 56,
            seedArgb = SEARCH_WORKSPACE_SEED,
            content = toolbar(state = ToolbarState.EMPTY.copy(pageTitle = "Genesis 1", searchable = true)),
        )

    @Test
    fun search_mono() {
        MONO_MODES.forEach { mode -> captureGolden("ReadingToolbar", "search", mode, heightDp = 56, content = toolbar()) }
    }

    @Test
    fun searchEmpty_mono() {
        MONO_MODES.forEach { mode -> captureGolden(
            "ReadingToolbar", "searchEmpty", mode, heightDp = 56,
            content = toolbar(searchBar = bar(query = "", recentTerms = emptyList())),
        ) }
    }

    @Test
    fun searchWithResults_mono() {
        MONO_MODES.forEach { mode -> captureGolden(
            "ReadingToolbar", "searchWithResults", mode, heightDp = 56,
            content = toolbar(searchBar = bar().copy(resultsAvailable = true)),
        ) }
    }

    @Test
    fun searchWorkspaceColour_mono() {
        MONO_MODES.forEach { mode -> captureGolden(
            "ReadingToolbar", "searchWorkspaceColour", mode, heightDp = 56,
            seedArgb = SEARCH_WORKSPACE_SEED,
            content = toolbar(state = ToolbarState.EMPTY.copy(pageTitle = "Genesis 1", searchable = true)),
        ) }
    }
}
