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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlinx.coroutines.cancel
import net.bible.sharedcore.search.MultiSearchResults
import net.bible.sharedcore.search.StyledText
import net.bible.sharedcore.search.SwordResultRow
import net.bible.sharedcore.search.TranslationMatchVd

/** "Open results in a window" puts a limited number of passages in the document and says what it left out (#4434). */
class ResultsWindowLimitTest {
    private fun rows(count: Int, vararg translations: String) = List(count) { i ->
        SwordResultRow("Gen.1.$i", translations.map { TranslationMatchVd(it, it, StyledText.plain("x")) }, StyledText.plain("x"))
    }

    /** Opens [rows] in a window; returns the passages it got and the pending message. */
    private fun open(rows: List<SwordResultRow>): Pair<Int, ResultsWindowLimit?> {
        val f = SearchFixture()
        try {
            for (id in listOf("KJV", "ESV")) f.platform.documents[id] = fakeSearchBook(id)
            f.bible.search = { MultiSearchResults(rows, emptyList(), rows.size) }
            f.state.openSearch("light")
            assertEquals(rows.size, f.state.searchResults.displayed.value.size, "sanity")
            f.state.openSearchResultsInWindow()
            assertFalse(f.state.searchSheetVisible.value)
            val limit = f.state.windowLimit.value
            f.state.windowLimitMessageShown()
            assertNull(f.state.windowLimit.value, "told once")
            return f.platform.linkWindows.single().getCardinality() to limit
        } finally {
            f.state.dispose()
            f.scope.cancel()
        }
    }

    @Test
    fun asManyAsFitAreAllShownWithoutAMessage() =
        assertEquals(MAX_ENTRIES_IN_WINDOW to null, open(rows(MAX_ENTRIES_IN_WINDOW, "KJV")))

    @Test
    fun oneTooManyIsLeftOutAndTold() = assertEquals(
        MAX_ENTRIES_IN_WINDOW to ResultsWindowLimit(MAX_ENTRIES_IN_WINDOW, MAX_ENTRIES_IN_WINDOW + 1),
        open(rows(MAX_ENTRIES_IN_WINDOW + 1, "KJV")),
    )

    @Test
    fun everyTranslationOfAVerseCountsAndTheMessageCountsVerses() {
        val half = MAX_ENTRIES_IN_WINDOW / 2
        assertEquals(half * 2 to ResultsWindowLimit(half, half + 5), open(rows(half + 5, "KJV", "ESV")))
    }

    /** Only the shown half (Bible text or the other books) goes to the window, so only it is counted. */
    @Test
    fun theMessageCountsTheShownHalfWhenBothHaveHits() {
        val scripture = rows(MAX_ENTRIES_IN_WINDOW + 3, "KJV")
        val other = rows(MAX_ENTRIES_IN_WINDOW + 7, "KJV")
        for ((toggle, total) in listOf(false to scripture.size, true to other.size)) {
            val f = SearchFixture()
            try {
                f.platform.documents["KJV"] = fakeSearchBook("KJV")
                f.bible.search = { MultiSearchResults(scripture, other, scripture.size + other.size) }
                f.state.openSearch("light")
                if (toggle) f.state.searchResults.toggleScripture()
                f.state.openSearchResultsInWindow()
                assertEquals(ResultsWindowLimit(MAX_ENTRIES_IN_WINDOW, total), f.state.windowLimit.value, "toggled=$toggle")
            } finally {
                f.state.dispose()
                f.scope.cancel()
            }
        }
    }

    @Test
    fun rowsStayWhole() {
        assertEquals(2, rowsWithinWindowLimit(listOf(2, 2, 2), limit = 5))
        assertEquals(1, rowsWithinWindowLimit(listOf(9, 1), limit = 5), "never an empty window")
        assertEquals(0, rowsWithinWindowLimit(emptyList(), limit = 5))
    }
}
