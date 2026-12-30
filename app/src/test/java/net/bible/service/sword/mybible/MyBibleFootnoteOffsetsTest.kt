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
package net.bible.service.sword.mybible

import kotlinx.coroutines.runBlocking
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.control.bookmark.BookmarkControl
import net.bible.android.control.page.window.WindowControl
import net.bible.android.database.bookmarks.BookmarkEntities.BibleBookmarkWithNotes
import net.bible.android.database.bookmarks.BookmarkEntities.TextRange
import net.bible.service.db.exec
import net.bible.service.db.openSqlite
import net.bible.service.sword.ShareSelection
import net.bible.service.sword.SwordContentFacade
import net.bible.sharedcore.reading.ShareVersesOptions
import net.bible.test.DatabaseResetter.resetDatabase
import net.bible.test.testAppSettings
import net.bible.test.testCoreStrings
import net.bible.test.testOrderedLauncher
import net.bible.test.testSwordContentFacade
import okio.Path.Companion.toOkioPath
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.sword.SwordBook
import org.crosswire.jsword.passage.VerseRange
import org.crosswire.jsword.passage.VerseRangeFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

/**
 * #4425: selection offsets come from the page, which shows no text for a MyBible footnote marker (`<f>`) and does not
 * count it. The text they are applied to must not hold the markers either.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class MyBibleFootnoteOffsetsTest {
    private lateinit var dir: File
    private lateinit var book: SwordBook

    private val selected = "The king of that far land has closed the gates"
    private val rest = " of the city, so that none may enter."

    @Before fun setUp() {
        dir = Files.createTempDirectory("mybible-footnotes").toFile()
        val file = File(dir, "footnotes.SQLite3")
        openSqlite(file.path).use { db ->
            db.exec("CREATE TABLE info (name TEXT, value TEXT)")
            db.exec("INSERT INTO info VALUES ('language', 'en')")
            db.exec("CREATE TABLE verses (book_number INTEGER, chapter INTEGER, verse INTEGER, text TEXT)")
            for (verse in listOf(1, 3)) {
                db.exec("INSERT INTO verses VALUES (10, 1, $verse, 'The king<f>①</f> of that far land<f>②</f> has closed the gates$rest')")
            }
            // The same words with Strong's numbers: the page counts two characters before each number.
            db.exec("INSERT INTO verses VALUES (10, 1, 4, 'The king<S>4428</S> of that far land<S>776</S> has closed the gates<S>8179</S>.')")
            db.exec("INSERT INTO verses VALUES (10, 1, 2, '$selected$rest')")
        }
        addMyBibleBook(file.toOkioPath())
        book = Books.installed().getBook("MyBible-footnotes") as SwordBook
    }

    @After fun tearDown() {
        SwordContentFacade.evictBook(book.initials)
        Books.installed().removeBook(book)
        resetDatabase()
        dir.deleteRecursively()
    }

    private fun range(osisRef: String): VerseRange = VerseRangeFactory.fromString(book.versification, osisRef)

    private fun selection(osisRef: String, start: Int, end: Int) = object : ShareSelection {
        override val bookInitials = book.initials
        override val verseRange = range(osisRef)
        override val startOffset = start
        override val endOffset = end
        override val notes: String? = null
    }

    private fun copied(osisRef: String, start: Int, end: Int) = testSwordContentFacade().getSelectionText(
        selection(osisRef, start, end), showVerseNumbers = false, advertiseApp = false, showReference = false,
    )

    @Test fun copiedTextEndsWhereTheSelectionEndsAfterTwoFootnotes() =
        assertEquals("“$selected...”", copied("Gen.1.1", 0, selected.length))

    @Test fun copiedTextStartsWhereTheSelectionStartsAfterTwoFootnotes() =
        assertEquals("“...closed the gates...”", copied("Gen.1.1", selected.indexOf("closed"), selected.length))

    @Test fun copiedTextOverTwoVersesEndsWhereTheSelectionEnds() {
        val start = selected.indexOf("closed")
        val expected = "“...closed the gates$rest $selected...”"
        assertEquals("notes in the first verse", expected, copied("Gen.1.1-Gen.1.2", start, selected.length))
        assertEquals("notes in the last verse", expected, copied("Gen.1.2-Gen.1.3", start, selected.length))
    }

    @Test fun copiedTextOfAVerseWithoutNotesIsUnchanged() =
        assertEquals("“$selected...”", copied("Gen.1.2", 0, selected.length))

    @Test fun strongsNumbersAndTheirGapsAreNotCopied() {
        assertEquals("“$selected...”", copied("Gen.1.4", 0, selected.length + 4))
        assertEquals("“$selected.”", copied("Gen.1.4", 0, selected.length + 7))
        val shared = ShareVersesOptions(showReference = false, advertiseApp = false)
            .buildText(testSwordContentFacade().buildShareVersesInput(selection("Gen.1.4", 0, selected.length + 4)))
        assertEquals("$selected...", shared)
    }

    @Test fun shareSheetGetsTheSameTextForAVerseWithAndWithoutFootnotes() {
        val texts = testSwordContentFacade().buildShareVersesInput(selection("Gen.1.1-Gen.1.2", 0, selected.length)).verses.map { it.rawText }
        assertEquals(listOf(selected + rest, selected + rest), texts)
    }

    @Test fun bookmarkOnPartOfAVerseWithFootnotesHasTheSelectedText(): Unit = runBlocking {
        val control = BookmarkControl(Mockito.mock(WindowControl::class.java), testAppSettings(), testCoreStrings(),
            testOrderedLauncher(), net.bible.android.platform.androidSaxTextPolicy())
        for (ref in listOf("Gen.1.1", "Gen.1.2")) {
            val start = selected.indexOf("far")
            val bookmark = control.addOrUpdateBibleBookmark(
                BibleBookmarkWithNotes(range(ref), TextRange(start, selected.length), false, book),
                null,
            )
            assertEquals(ref, "far land has closed the gates", bookmark.text)
            assertEquals(ref, selected.substring(0, start), bookmark.startText)
            assertEquals(ref, rest, bookmark.endText?.trimEnd())
        }
        val numbered = control.addOrUpdateBibleBookmark(
            BibleBookmarkWithNotes(range("Gen.1.4"), TextRange(selected.indexOf("far") + 2, selected.length + 4), false, book), null,
        )
        assertEquals("far land has closed the gates", numbered.text)
        assertEquals("The king of that ", numbered.startText)
    }
}
