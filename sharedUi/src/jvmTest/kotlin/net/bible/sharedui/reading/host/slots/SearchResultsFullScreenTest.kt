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

package net.bible.sharedui.reading.host.slots

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.cancel
import net.bible.sharedcore.search.SearchDocumentCategory
import net.bible.sharedcore.search.SearchDocumentInfo
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.strings.iosStrings

/** The remembered "Full screen" choice of the search results (#4434), in each kind of result list. */
@OptIn(ExperimentalTestApi::class)
class SearchResultsFullScreenTest {
    private val strings = iosStrings("en")

    private fun fixture(settings: MapSearchSettings) = SearchFixture(settings = settings).apply {
        platform.documents["KJV"] = platform.current!!
    }

    private fun SearchFixture.close() {
        state.dispose()
        scope.cancel()
    }

    /** [search] shows a list whose menu has the item, off at first; ticking it is remembered by a later state. */
    private fun ComposeUiTest.checkMenuItem(search: SearchFixture.() -> Unit) {
        val settings = MapSearchSettings()
        val first = fixture(settings)
        try {
            first.search()
            val fills = mutableListOf<Boolean>()
            setContent {
                CompositionLocalProvider(LocalStrings provides strings) {
                    MaterialTheme {
                        fills += first.state.sheetFillsScreen()
                        SearchSheetSlotContent(first.state.composedSession, strings)
                    }
                }
            }
            onNodeWithContentDescription(strings.menu).performClick()
            onNodeWithText("Full screen").assertIsOff().performClick()
            waitForIdle()
            assertFalse(fills.first(), "the sheet is the default")
            assertTrue(fills.last())
            onNodeWithContentDescription(strings.menu).performClick()
            onNodeWithText("Full screen").assertIsOn()
        } finally { first.close() }
        val second = fixture(settings)
        try {
            assertTrue(second.state.resultsFullScreen.on.value, "remembered after a restart")
        } finally { second.close() }
    }

    @Test fun bibleSearchList() = runComposeUiTest { checkMenuItem { state.openSearch("light") } }

    @Test fun strongsList() = runComposeUiTest { checkMenuItem { state.openSearchStrongs("H430", listOf("KJV")) } }

    @Test fun epubSearchList() = runComposeUiTest {
        checkMenuItem {
            platform.info = SearchDocumentInfo("KJV", SearchDocumentCategory.GENERAL_BOOK, isEpub = true, indexDone = true)
            state.openSearch("light")
        }
    }

    @Test
    fun anIndexPromptStaysASmallSheet() = runComposeUiTest {
        val f = fixture(MapSearchSettings())
        try {
            f.state.resultsFullScreen.set(true)
            f.platform.info = f.platform.info!!.copy(indexDone = false)
            f.state.openSearch("light")
            var fills = true
            setContent { fills = f.state.sheetFillsScreen() }
            waitForIdle()
            assertTrue(f.state.searchSheetVisible.value)
            assertFalse(fills)
        } finally { f.close() }
    }

    // The same three steps as from the sheet: a result hides the list, Back brings it back, Back closes it, Back leaves.
    @Test
    fun backStepsAreTheSameAsFromTheSheet() {
        val f = fixture(MapSearchSettings())
        try {
            f.state.resultsFullScreen.set(true)
            f.state.openSearch("light")
            f.state.onSearchResultSelected("Gen.1.3", "KJV")
            assertEquals(1, f.platform.shown.size)
            assertFalse(f.state.searchSheetVisible.value)
            assertTrue(f.state.closeSearchIfOpen())
            assertTrue(f.state.searchSheetVisible.value, "the first Back reopens the list")
            assertTrue(f.state.closeSearchIfOpen())
            assertFalse(f.state.searchSheetVisible.value)
            assertTrue(f.state.closeSearchIfOpen())
            assertFalse(f.state.controller.searchModeActive.value)
            assertTrue(f.state.resultsFullScreen.on.value, "leaving search keeps the choice")
        } finally { f.close() }
    }

    @Test
    fun theFullScreenListGivesWayToItsQueryField() {
        val f = fixture(MapSearchSettings())
        try {
            f.state.openSearch("light")
            f.state.controller.editQuery()
            assertTrue(f.state.searchSheetVisible.value, "a sheet leaves the field visible")
            f.state.resultsFullScreen.set(true)
            f.state.controller.editQuery("a")
            assertFalse(f.state.searchSheetVisible.value)
        } finally { f.close() }
    }
}
