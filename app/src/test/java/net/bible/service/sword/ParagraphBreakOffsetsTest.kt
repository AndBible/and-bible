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
package net.bible.service.sword

import kotlinx.coroutines.runBlocking
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.control.bookmark.BookmarkControl
import net.bible.android.control.page.window.WindowControl
import net.bible.android.database.bookmarks.BookmarkEntities.BibleBookmarkWithNotes
import net.bible.android.database.bookmarks.BookmarkEntities.TextRange
import net.bible.sharedcore.reading.ShareVersesOptions
import net.bible.test.DatabaseResetter.resetDatabase
import net.bible.test.testAppSettings
import net.bible.test.testCoreStrings
import net.bible.test.testOrderedLauncher
import net.bible.test.testSwordContentFacade
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.sword.SwordBook
import org.crosswire.jsword.passage.VerseRange
import org.crosswire.jsword.passage.VerseRangeFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #4429: the page counts one character for a paragraph break inside a verse (Div.vue). ESV2011's Genesis 3:1 has
 * `made</w>. <div eID type="paragraph"/> <div sID type="paragraph"/>He said`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class ParagraphBreakOffsetsTest {
    private val book = Books.installed().getBook("ESV2011") as SwordBook
    private val before = "Now the serpent was more crafty than any other beast of the field that the Lord God had made."
    private val selected = "He said to the woman"
    /** The start of the verse as the page counts it. */
    private val page = "$before  \u00a0$selected"
    private val start = page.indexOf(selected)

    @After fun tearDown() = resetDatabase()

    private fun range(osisRef: String): VerseRange = VerseRangeFactory.fromString(book.versification, osisRef)

    private fun selection(osisRef: String, start: Int?, end: Int?) = object : ShareSelection {
        override val bookInitials = book.initials
        override val verseRange = range(osisRef)
        override val startOffset = start
        override val endOffset = end
        override val notes: String? = null
    }

    /** The text from the copy command and from the share sheet, which must be the same. */
    private fun copied(osisRef: String, start: Int?, end: Int?, selectionOnly: Boolean = true, newlines: Boolean = false): String {
        val facade = testSwordContentFacade()
        val copy = facade.getSelectionText(
            selection(osisRef, start, end), showVerseNumbers = false, advertiseApp = false, showReference = false,
            showQuotes = false, showSelectionOnly = selectionOnly, separateVersesWithNewlines = newlines,
        )
        val shared = ShareVersesOptions(
            showVerseNumbers = false, advertiseApp = false, showReference = false,
            showSelectionOnly = selectionOnly, separateVersesWithNewlines = newlines,
        ).buildText(facade.buildShareVersesInput(selection(osisRef, start, end)))
        assertEquals("share sheet", copy, shared)
        return copy
    }

    @Test fun copiedTextAfterAParagraphBreakIsTheSelectedText() =
        assertEquals("...$selected...", copied("Gen.3.1", start, page.length))

    @Test fun copiedTextIsTheSelectedTextWithVersesOnTheirOwnLines() =
        assertEquals("...$selected...", copied("Gen.3.1", start, page.length, newlines = true))

    @Test fun copiedTextOverAParagraphBreakHasOneSpaceThere() {
        for (newlines in listOf(false, true)) {
            assertEquals("...God had made. He said...",
                copied("Gen.3.1", page.indexOf("God had"), page.indexOf(" to the woman"), newlines = newlines))
        }
    }

    @Test fun selectionFromTheParagraphBreakHasNoSpaceForIt() =
        assertEquals("...$selected...", copied("Gen.3.1", start - 1, page.length))

    @Test fun wholeVerseHasOneSpaceAtTheParagraphBreak() {
        val whole = copied("Gen.3.1", null, null)
        assertEquals("$before $selected, “", whole.take(before.length + selected.length + 4))
        assertEquals("cut between the break and the words", whole, copied("Gen.3.1", start, page.length, selectionOnly = false))
        assertEquals("cut before the break", whole, copied("Gen.3.1", 0, before.length, selectionOnly = false))
    }

    @Test fun copiedTextOverTwoVersesStartsAndEndsWhereTheSelectionDoes() {
        val text = copied("Gen.3.1-Gen.3.2", start, "And the woman".length)
        assertEquals("...$selected, “", text.take(selected.length + 6))
        assertEquals("garden’?” And the woman...", text.takeLast(26))
    }

    @Test fun bookmarkAfterAParagraphBreakHasTheSelectedText(): Unit = runBlocking {
        val control = BookmarkControl(Mockito.mock(WindowControl::class.java), testAppSettings(), testCoreStrings(),
            testOrderedLauncher(), net.bible.android.platform.androidSaxTextPolicy())
        val bookmark = control.addOrUpdateBibleBookmark(
            BibleBookmarkWithNotes(range("Gen.3.1"), TextRange(start, page.length), false, book), null,
        )
        assertEquals(selected, bookmark.text)
        assertEquals("$before ", bookmark.startText)
        val whole = control.addOrUpdateBibleBookmark(BibleBookmarkWithNotes(range("Gen.3.1"), null, true, book), null)
        assertEquals("$before $selected", whole.text?.take(before.length + 1 + selected.length))
    }
}
