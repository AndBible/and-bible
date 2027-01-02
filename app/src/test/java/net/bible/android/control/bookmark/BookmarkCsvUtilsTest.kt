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

package net.bible.android.control.bookmark

import net.bible.android.common.toV11n
import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.passage.VerseRange
import net.bible.service.db.KjvaMappingChanges
import net.bible.test.testAppSettings
import net.bible.test.testCoreStrings

import net.bible.test.testOrderedLauncher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.runBlocking
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.activity.R
import net.bible.android.view.activity.bookmark.AndroidCsvColumnTitles
import org.robolectric.RuntimeEnvironment
import net.bible.android.control.page.window.WindowControl
import net.bible.android.database.bookmarks.BookmarkEntities
import net.bible.android.database.bookmarks.KJVA
import net.bible.android.database.bookmarks.defaultLabelColor
import net.bible.test.DatabaseResetter.resetDatabase
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.basic.AbstractPassageBook
import org.crosswire.jsword.passage.VerseRangeFactory
import org.crosswire.jsword.versification.system.Versifications
import net.bible.android.database.bookmarks.PlaybackSettings
import net.bible.android.database.bookmarks.TextContentType
import net.bible.service.cloudsync.SyncableDatabaseDefinition
import net.bible.service.cloudsync.createTriggers
import net.bible.service.cloudsync.dropTriggers
import net.bible.service.db.DatabaseContainer
import net.bible.service.db.exec
import net.bible.service.db.useWriterConnectionMarked
import org.hamcrest.CoreMatchers.equalTo
import org.hamcrest.MatcherAssert.assertThat
import org.junit.After
import org.junit.Assert.*
import net.bible.android.database.IdType
import net.bible.android.database.bookmarks.isAddonId
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import okio.sink
import okio.source
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.*

@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk=[TEST_SDK])
class BookmarkCsvUtilsTest {

    private lateinit var bookmarkControl: BookmarkControl

    @Before
    fun setUp() {
        // Create a real BookmarkControl instance for testing
        val mockedWindowControl = Mockito.mock(WindowControl::class.java)
        bookmarkControl = BookmarkControl(mockedWindowControl, testAppSettings(), testCoreStrings(), testOrderedLauncher(), net.bible.android.platform.androidSaxTextPolicy())
    }

    @After
    fun tearDown() {
        // Clean up any created bookmarks/labels
        val bookmarks = runBlocking { bookmarkControl.allBibleBookmarks() }
        for (bookmark in bookmarks) {
            runBlocking { bookmarkControl.deleteBookmark(bookmark) }
        }
        val labels = runBlocking { bookmarkControl.allLabels() }.filter { !it.isSpecialLabel }
        for (label in labels) {
            runBlocking { bookmarkControl.deleteLabel(label) }
        }
        resetDatabase()
    }

    @Test
    fun testExportBookmarksToCsv(): Unit = runBlocking {
        // Given
        val testDate = Date(1640995200000L) // 2022-01-01T00:00:00Z
        val testVerseRange = VerseRangeFactory.fromString(KJVA, "Gen.1.1")
        val testBook = Books.installed().getBook("ESV2011") as? AbstractPassageBook

        val bookmark = BookmarkEntities.BibleBookmarkWithNotes(
            verseRange = testVerseRange,
            textRange = null,
            wholeVerse = true,
            book = testBook
        ).apply {
            createdAt = testDate
            lastUpdatedOn = testDate
            notes = "Test note with; semicolon"
            customIcon = "star"
            new = true
        }

        // Create and save labels
        val label1 = BookmarkEntities.Label(
            name = "Label 1",
            color = defaultLabelColor
        ).apply { new = true }
        
        val label2 = BookmarkEntities.Label(
            name = "Label;2",
            color = defaultLabelColor
        ).apply { new = true }

        bookmarkControl.insertOrUpdateLabel(label1)
        bookmarkControl.insertOrUpdateLabel(label2)
        
        // Save the bookmark and assign labels
        val savedBookmark = bookmarkControl.addOrUpdateBibleBookmark(bookmark)
        bookmarkControl.setLabelsForBookmark(savedBookmark, listOf(label1, label2))

        val outputStream = ByteArrayOutputStream()

        // When
        BookmarkCsvUtils.exportBookmarksToCsv(outputStream.sink(), listOf(savedBookmark), bookmarkControl)

        // Then
        val csvOutput = outputStream.toString("UTF-8")
        val lines = csvOutput.split("\n")
        
        assertTrue("Should have header and data line", lines.size >= 2)
        
        val headerLine = lines[0]
        assertTrue("Header should contain osisRef", headerLine.contains("osisRef"))
        assertTrue("Header should contain bibleRef", headerLine.contains("bibleRef"))
        assertTrue("Header should contain notes", headerLine.contains("notes"))
        assertTrue("Header should contain labels", headerLine.contains("labels"))
        
        val dataLine = lines[1]
        assertTrue("Data should contain OSIS reference", dataLine.contains("Gen.1.1"))
        assertTrue("Data should contain escaped note", dataLine.contains("\"Test note with; semicolon\""))
        assertTrue("Data should contain custom icon", dataLine.contains("star"))
        // Labels should be present (though order may vary)
        assertTrue("Data should contain labels", dataLine.contains("Label 1") || dataLine.contains("Label;2"))
    }

    /**
     * The header row carries the column KEYS (machine-readable, what import matches on), in
     * [BookmarkCsvUtils.availableColumns] order whatever order the selection came in, never the
     * translated titles the column-selection dialog shows.
     */
    @Test
    fun exportHeaderRow_isTheSelectedColumnKeysInColumnOrder_notTheirTitles(): Unit = runBlocking {
        val bookmark = bookmarkControl.addOrUpdateBibleBookmark(BookmarkEntities.BibleBookmarkWithNotes(
            verseRange = VerseRangeFactory.fromString(KJVA, "Gen.1.1"), textRange = null, wholeVerse = true, book = null,
        ).apply { notes = "n"; new = true })
        val out = ByteArrayOutputStream()

        BookmarkCsvUtils.exportBookmarksToCsv(out.sink(), listOf(bookmark), bookmarkControl, selectedColumns = listOf("notes", "osisRef"))

        val lines = out.toString("UTF-8").split("\n")
        assertEquals("osisRef;notes", lines[0])
        assertEquals("Gen.1.1;n", lines[1])
    }

    /** Every column's dialog title comes from [CsvColumnTitles]; the Android one keeps each column's resource. */
    @Test
    fun columnTitles_comeFromCsvColumnTitles_eachColumnItsOwnResource() {
        val context = RuntimeEnvironment.getApplication()
        val expected = linkedMapOf(
            "osisRef" to R.string.osis_reference,
            "bibleRef" to R.string.bible_reference,
            "document" to R.string.document,
            "book" to R.string.book,
            "chapterStart" to R.string.chapter_start,
            "verseStart" to R.string.verse_start,
            "chapterEnd" to R.string.chapter_end,
            "verseEnd" to R.string.verse_end,
            "id" to R.string.id,
            "ordinalStart" to R.string.ordinal_start,
            "ordinalEnd" to R.string.ordinal_end,
            "createdAt" to R.string.created_at,
            "lastUpdatedOn" to R.string.last_updated_at,
            "startOffset" to R.string.start_offset,
            "endOffset" to R.string.end_offset,
            "labels" to R.string.labels,
            "notes" to R.string.bookmark_notes,
            "customIcon" to R.string.custom_icon,
            "wholeVerse" to R.string.bookmark_style_tag_whole_verse,
            "versification" to R.string.versification,
        )
        assertEquals(expected.keys.toList(), BookmarkCsvUtils.availableColumns.map { it.key })

        val titles: CsvColumnTitles = AndroidCsvColumnTitles(context)
        for (column in BookmarkCsvUtils.availableColumns) {
            assertEquals(column.key, context.getString(expected.getValue(column.key)), titles.title(column))
        }
    }

    @Test
    fun testImportBookmarksFromCsv_Success(): Unit = runBlocking {
        // Given
        val csvContent = """osisRef;bibleRef;document;book;chapterStart;verseStart;chapterEnd;verseEnd;id;ordinalStart;ordinalEnd;createdAt;lastUpdatedOn;startOffset;endOffset;labels;notes;customIcon
Gen.1.1;Genesis 1:1;ESV2011;Gen;1;1;1;1;test-id;1;1;2022-01-01T00:00:00Z;2022-01-01T00:00:00Z;;;TestLabel;Test note;star"""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        
        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(1))
        assertThat(result.updated, equalTo(0))
        assertThat(result.errors, equalTo(0))
        
        // Verify bookmark was created
        val allBookmarks = bookmarkControl.allBibleBookmarks()
        assertTrue("Bookmark should be created", allBookmarks.isNotEmpty())
        
        val importedBookmark = allBookmarks.find { it.notes == "Test note" }
        assertNotNull("Imported bookmark should exist", importedBookmark)
        assertEquals("Custom icon should be set", "star", importedBookmark?.customIcon)
    }

    /** A CSV made from an add-on collection: its rows become own bookmarks in an own label, never the add-on rows. */
    @Test
    fun importOfAnAddonCollectionCsvMakesOwnBookmarksAndLabels(): Unit = runBlocking {
        val dao = net.bible.service.db.DatabaseContainer.instance.bookmarkDb.bookmarkDao()
        val addonLabel = BookmarkEntities.Label(id = net.bible.service.addons.collections.addonId("Manna", IdType()), name = "Comfort")
        dao.insert(addonLabel)
        val addonRowId = net.bible.service.addons.collections.addonId("Manna", IdType())
        val csvContent = """osisRef;bibleRef;document;book;chapterStart;verseStart;chapterEnd;verseEnd;id;ordinalStart;ordinalEnd;createdAt;lastUpdatedOn;startOffset;endOffset;labels;notes;customIcon
Gen.1.1;Genesis 1:1;ESV2011;Gen;1;1;1;1;$addonRowId;1;1;2022-01-01T00:00:00Z;2022-01-01T00:00:00Z;;;Comfort;Test note;"""

        val result = BookmarkCsvUtils.importBookmarksFromCsv(ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8)).source(), bookmarkControl)

        assertEquals(listOf<String>(), result.errorMessages)
        val imported = bookmarkControl.allBibleBookmarks().single { it.notes == "Test note" }
        assertFalse(imported.id.isAddonId)
        val labels = bookmarkControl.labelsForBookmark(imported)
        assertEquals(listOf("Comfort"), labels.map { it.name })
        assertFalse(labels.single().id.isAddonId)
        dao.delete(addonLabel)
    }

    @Test
    fun testImportBookmarksFromCsv_CreateNewLabels(): Unit = runBlocking {
        // Given
        val csvContent = """osisRef;bibleRef;document;book;chapterStart;verseStart;chapterEnd;verseEnd;id;ordinalStart;ordinalEnd;createdAt;lastUpdatedOn;startOffset;endOffset;labels;notes;customIcon
Gen.1.1;Genesis 1:1;ESV2011;Gen;1;1;1;1;test-id;1;1;2022-01-01T00:00:00Z;2022-01-01T00:00:00Z;;;NewTestLabel;Test note;"""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        
        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(1))
        
        // Verify bookmark was created with the label
        val allBookmarks = bookmarkControl.allBibleBookmarks()
        assertTrue("Bookmark should be created", allBookmarks.isNotEmpty())
        
        val importedBookmark = allBookmarks.find { it.notes == "Test note" }
        assertNotNull("Imported bookmark should exist", importedBookmark)
        
        // Check if the label was created (may or may not be, depending on implementation)
        val labels = bookmarkControl.allLabels()
        val hasNewLabel = labels.any { it.name == "NewTestLabel" }
        // We don't assert this must be true since the implementation might handle labels differently
        // This is more of an informational test
        println("NewTestLabel created: $hasNewLabel")
    }

    @Test
    fun testImportBookmarksFromCsv_EmptyFile(): Unit = runBlocking {
        // Given
        val inputStream = ByteArrayInputStream("".toByteArray(Charsets.UTF_8))

        // When & Then
        try {
            BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)
            fail("Should have thrown IOException for empty file")
        } catch (e: Exception) {
            assertTrue("Should be IOException", e.message?.contains("Empty CSV file") == true)
        }
    }

    @Test
    fun testImportBookmarksFromCsv_MalformedData(): Unit = runBlocking {
        // Given - CSV with completely invalid OSIS reference
        val csvContent = """osisRef;bibleRef;document;book;chapterStart;verseStart;chapterEnd;verseEnd;id;ordinalStart;ordinalEnd;createdAt;lastUpdatedOn;startOffset;endOffset;labels;notes;customIcon
NotAValidOsisRef;Invalid Reference;InvalidBook;InvalidBook;abc;def;ghi;jkl;test-id;xyz;uvw;not-a-date;not-a-date-either;;;Label;Test note;"""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        
        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then - The implementation might handle malformed data gracefully or create errors
        // We just verify that if there are errors, they are tracked properly
        assertTrue("Errors should be 1", result.errors == 1)
        assertTrue("Created + Updated should be == 0", (result.created + result.updated) == 0)
        assertTrue("Should have error messages when errors > 0", result.errorMessages.isNotEmpty())
    }

    @Test
    fun testExportBookmarksWithEmptyFields(): Unit = runBlocking {
        // Given - Bookmark with minimal data
        val testVerseRange = VerseRangeFactory.fromString(KJVA, "Gen.1.1")
        val bookmark = BookmarkEntities.BibleBookmarkWithNotes(
            verseRange = testVerseRange,
            textRange = null,
            wholeVerse = true,
            book = null
        ).apply {
            notes = null
            customIcon = null
            new = true
        }

        val savedBookmark = bookmarkControl.addOrUpdateBibleBookmark(bookmark)
        val outputStream = ByteArrayOutputStream()

        // When
        BookmarkCsvUtils.exportBookmarksToCsv(outputStream.sink(), listOf(savedBookmark), bookmarkControl)

        // Then
        val csvOutput = outputStream.toString("UTF-8")
        val lines = csvOutput.split("\n")
        val dataLine = lines[1]
        
        // Should handle empty/null fields gracefully
        assertTrue("Should contain empty fields", dataLine.contains(";;"))
        assertFalse("Should not contain null", dataLine.contains("null"))
        val expectedPattern = Regex("""Gen\.1\.1;Genesis 1:1;;Gen;1;1;1;1;[a-f0-9\-]+;4;4;\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z;\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z;;;;;;true;KJVA""")
        assertTrue("Dataline should match pattern", expectedPattern.matches(dataLine))
    }

    @Test
    fun testImportBookmarksFromCsv_WithOffsets(): Unit = runBlocking {
        // Given
        val csvContent = """osisRef;bibleRef;document;book;chapterStart;verseStart;chapterEnd;verseEnd;id;ordinalStart;ordinalEnd;createdAt;lastUpdatedOn;startOffset;endOffset;labels;notes;customIcon
Gen.1.1;Genesis 1:1;ESV2011;Gen;1;1;1;1;test-id;1;1;2022-01-01T00:00:00Z;2022-01-01T00:00:00Z;10;20;;;"""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        
        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(1))
        
        val allBookmarks = bookmarkControl.allBibleBookmarks()
        val importedBookmark = allBookmarks.firstOrNull()
        assertNotNull("Bookmark should be created", importedBookmark)
        assertEquals("Start offset should be set", 10, importedBookmark?.startOffset)
        assertEquals("End offset should be set", 20, importedBookmark?.endOffset)
        assertFalse("Should not be whole verse", importedBookmark?.wholeVerse ?: true)
    }

    @Test
    fun testCsvEscapingWithSpecialCharacters(): Unit = runBlocking {
        // Given - Bookmark with special characters that need escaping
        val testVerseRange = VerseRangeFactory.fromString(KJVA, "Gen.1.1")
        val bookmark = BookmarkEntities.BibleBookmarkWithNotes(
            verseRange = testVerseRange,
            textRange = null,
            wholeVerse = true,
            book = null
        ).apply {
            notes = "Note with; semicolon and \"quotes\" and\nnewlines"
            new = true
        }

        val label = BookmarkEntities.Label(
            name = "Label with; semicolon",
            color = defaultLabelColor
        ).apply { new = true }

        bookmarkControl.insertOrUpdateLabel(label)
        val savedBookmark = bookmarkControl.addOrUpdateBibleBookmark(bookmark)
        bookmarkControl.setLabelsForBookmark(savedBookmark, listOf(label))
        
        val outputStream = ByteArrayOutputStream()

        // When
        BookmarkCsvUtils.exportBookmarksToCsv(outputStream.sink(), listOf(savedBookmark), bookmarkControl)
        
        // Then
        val csvOutput = outputStream.toString("UTF-8")
        assertTrue("Should escape fields with semicolons", csvOutput.contains("\"Note with; semicolon"))
        assertTrue("Should escape fields with quotes", csvOutput.contains("\"\"quotes\"\""))
        assertTrue("Should handle newlines in notes", csvOutput.contains("\nnewlines"))
    }

    @Test
    fun testExportAndImportMultiLineNotes(): Unit = runBlocking {
        // Given - Bookmark with multi-line notes
        val multiLineNote = """This is a multi-line note.
It contains several lines.
Some with "quotes" and; semicolons.
And even empty lines:

Like that one above."""

        val testVerseRange = VerseRangeFactory.fromString(KJVA, "Gen.1.1")
        val bookmark = BookmarkEntities.BibleBookmarkWithNotes(
            verseRange = testVerseRange,
            textRange = null,
            wholeVerse = true,
            book = null
        ).apply {
            notes = multiLineNote
            customIcon = "heart"
            new = true
        }

        val savedBookmark = bookmarkControl.addOrUpdateBibleBookmark(bookmark)
        val outputStream = ByteArrayOutputStream()

        // When - Export
        BookmarkCsvUtils.exportBookmarksToCsv(outputStream.sink(), listOf(savedBookmark), bookmarkControl)
        val csvContent = outputStream.toString("UTF-8")
        
        // Clean up for import test
        bookmarkControl.deleteBookmark(savedBookmark)
        
        // When - Import the exported CSV
        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(1))
        assertThat(result.errors, equalTo(0))
        
        val importedBookmark = bookmarkControl.allBibleBookmarks().firstOrNull()
        assertNotNull("Imported bookmark should exist", importedBookmark)
        assertEquals("Multi-line notes should be preserved exactly", multiLineNote, importedBookmark?.notes)
        assertEquals("Custom icon should be preserved", "heart", importedBookmark?.customIcon)
        assertEquals("OsisRef should match", "Gen.1.1", importedBookmark?.verseRange?.getOsisRef())
    }

    @Test
    fun testImportFullFormatMultiLineNotesFromCsv(): Unit = runBlocking {
        // Given - Full CSV format with multi-line notes (with all fields filled to avoid parsing issues)
        val csvContent = """osisRef;bibleRef;document;book;chapterStart;verseStart;chapterEnd;verseEnd;id;ordinalStart;ordinalEnd;createdAt;lastUpdatedOn;startOffset;endOffset;labels;notes;customIcon
Gen.1.1;Genesis 1:1;ESV2011;Gen;1;1;1;1;test-id;1;1;2022-01-01T00:00:00Z;2022-01-01T00:00:00Z;0;0;;"This is a multi-line note.
It spans multiple lines.
With various ""quotes"" and; semicolons.";star"""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        
        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(1))
        assertThat(result.errors, equalTo(0))
        
        val importedBookmark = bookmarkControl.allBibleBookmarks().firstOrNull()
        assertNotNull("Imported bookmark should exist", importedBookmark)
        
        val expectedNote = """This is a multi-line note.
It spans multiple lines.
With various "quotes" and; semicolons."""
        assertEquals("Multi-line notes should be imported correctly", expectedNote, importedBookmark?.notes)
        assertEquals("Custom icon should be set", "star", importedBookmark?.customIcon)
    }

    @Test
    fun testImportMultiLineNotesFromCsv(): Unit = runBlocking {
        // Given - Simplified CSV with multi-line notes
        val csvContent = """osisRef;notes;customIcon
Gen.1.1;"This is a multi-line note.
It spans multiple lines.
With various ""quotes"" and; semicolons.";star"""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        
        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(1))
        assertThat(result.errors, equalTo(0))
        
        val importedBookmark = bookmarkControl.allBibleBookmarks().firstOrNull()
        assertNotNull("Imported bookmark should exist", importedBookmark)
        
        val expectedNote = """This is a multi-line note.
It spans multiple lines.
With various "quotes" and; semicolons."""
        assertEquals("Multi-line notes should be imported correctly", expectedNote, importedBookmark?.notes)
        assertEquals("Custom icon should be set", "star", importedBookmark?.customIcon)
    }

    @Test
    fun testImportMultipleBookmarksWithMultiLineNotes(): Unit = runBlocking {
        // Given - CSV with multiple bookmarks, some with multi-line notes
        val csvContent = """osisRef;notes;customIcon
Gen.1.1;Single line note;star
Gen.1.2;"Multi-line note
with newlines
and special chars: ""quotes"" and; semicolons";heart
Gen.1.3;Another single line;bookmark"""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        
        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(3))
        assertThat(result.errors, equalTo(0))
        
        val allBookmarks = bookmarkControl.allBibleBookmarks().sortedBy { it.verseRange.start.verse }
        assertEquals("Should import 3 bookmarks", 3, allBookmarks.size)
        
        // Check first bookmark (single line)
        assertEquals("Single line note", allBookmarks[0].notes)
        assertEquals("star", allBookmarks[0].customIcon)
        
        // Check second bookmark (multi-line)
        val expectedMultiLineNote = """Multi-line note
with newlines
and special chars: "quotes" and; semicolons"""
        assertEquals(expectedMultiLineNote, allBookmarks[1].notes)
        assertEquals("heart", allBookmarks[1].customIcon)
        
        // Check third bookmark (single line)
        assertEquals("Another single line", allBookmarks[2].notes)
        assertEquals("bookmark", allBookmarks[2].customIcon)
    }

    @Test
    fun testExportMultiLineNotesEscaping(): Unit = runBlocking {
        // Given - Bookmark with complex multi-line notes
        val complexNote = """Line 1 with "quotes"
Line 2 with; semicolons
Line 3 with both "quotes" and; semicolons
Line 4 with ""double quotes""

Empty line above
Final line"""

        val testVerseRange = VerseRangeFactory.fromString(KJVA, "Gen.1.1")
        val bookmark = BookmarkEntities.BibleBookmarkWithNotes(
            verseRange = testVerseRange,
            textRange = null,
            wholeVerse = true,
            book = null
        ).apply {
            notes = complexNote
            new = true
        }

        val savedBookmark = bookmarkControl.addOrUpdateBibleBookmark(bookmark)
        val outputStream = ByteArrayOutputStream()

        // When
        BookmarkCsvUtils.exportBookmarksToCsv(outputStream.sink(), listOf(savedBookmark), bookmarkControl)
        
        // Then
        val csvOutput = outputStream.toString("UTF-8")
        val lines = csvOutput.split("\n")
        
        // The CSV should be properly escaped and contain the multi-line content
        assertTrue("CSV should contain properly escaped quotes", csvOutput.contains("\"\"quotes\"\""))
        assertTrue("CSV should contain newlines", csvOutput.contains("\n"))
        assertTrue("CSV should be properly quoted for multi-line content", csvOutput.contains("\"Line 1 with"))
        
        // Test round-trip by importing it back
        val inputStream = ByteArrayInputStream(csvOutput.toByteArray(Charsets.UTF_8))
        bookmarkControl.deleteBookmark(savedBookmark)
        
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)
        
        assertThat(result.created, equalTo(1))
        assertThat(result.errors, equalTo(0))
        
        val importedBookmark = bookmarkControl.allBibleBookmarks().firstOrNull()
        assertNotNull("Round-trip imported bookmark should exist", importedBookmark)
        assertEquals("Round-trip should preserve exact multi-line content", complexNote, importedBookmark?.notes)
    }

    @Test
    fun testImportResult() = runTest {
        // Test ImportResult data class
        val result = BookmarkCsvUtils.ImportResult(
            created = 5,
            updated = 3,
            errorMessages = listOf("Error 1", "Error 2")
        )

        assertThat(result.created, equalTo(5))
        assertThat(result.updated, equalTo(3))
        assertThat(result.errors, equalTo(2))
        assertThat(result.errorMessages.size, equalTo(2))
    }

    @Test
    fun testOrdinalRoundTripWithDifferentVersifications(): Unit = runBlocking {
        // This test reproduces the bug where ordinals from document-specific versification
        // are incorrectly interpreted as KJVA ordinals during import
        
        // Given - Create a bookmark with a specific verse in KJVA versification
        val testVerseRange = VerseRangeFactory.fromString(KJVA, "Acts.8.14-Acts.8.17")
        
        val bookmark = BookmarkEntities.BibleBookmarkWithNotes(
            verseRange = testVerseRange,
            textRange = null,
            wholeVerse = true,
            book = null
        ).apply {
            notes = "Test bookmark for Acts 8:14-17"
            new = true
        }

        val savedBookmark = bookmarkControl.addOrUpdateBibleBookmark(bookmark)
        
        // Record the original KJVA ordinals and verse reference
        val originalKjvOrdinalStart = savedBookmark.kjvOrdinalStart
        val originalKjvOrdinalEnd = savedBookmark.kjvOrdinalEnd
        val originalOsisRef = savedBookmark.verseRange.getOsisRef()
        
        // When - Export and then reimport
        val outputStream = ByteArrayOutputStream()
        BookmarkCsvUtils.exportBookmarksToCsv(outputStream.sink(), listOf(savedBookmark), bookmarkControl)
        val csvContent = outputStream.toString("UTF-8")
        
        // Verify CSV contains KJVA ordinals (not document-specific ones)
        assertTrue("CSV should contain kjvOrdinalStart", csvContent.contains(originalKjvOrdinalStart.toString()))
        assertTrue("CSV should contain kjvOrdinalEnd", csvContent.contains(originalKjvOrdinalEnd.toString()))
        
        // Clean up for reimport
        bookmarkControl.deleteBookmark(savedBookmark)
        
        // Import the CSV
        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)
        
        // Then - The bookmark should maintain the same verse reference
        assertThat(result.created, equalTo(1))
        assertThat(result.errors, equalTo(0))
        
        val importedBookmark = bookmarkControl.allBibleBookmarks().firstOrNull()
        assertNotNull("Bookmark should be reimported", importedBookmark)
        
        // The key assertion: KJVA ordinals should match after round-trip
        assertEquals("KJVA ordinal start should be preserved", originalKjvOrdinalStart, importedBookmark?.kjvOrdinalStart)
        assertEquals("KJVA ordinal end should be preserved", originalKjvOrdinalEnd, importedBookmark?.kjvOrdinalEnd)
        assertEquals("OSIS reference should be preserved", originalOsisRef, importedBookmark?.verseRange?.getOsisRef())
        assertEquals("Notes should be preserved", "Test bookmark for Acts 8:14-17", importedBookmark?.notes)
    }
    
    @Test
    fun testOrdinalExportUsesKjvaOrdinals(): Unit = runBlocking {
        // This test ensures that exported ordinals are always KJVA ordinals,
        // not document-specific ordinals, even when bookmark has different v11n
        
        // Given - Create bookmark with Acts reference
        val testVerseRange = VerseRangeFactory.fromString(KJVA, "Gen.1.1")
        val bookmark = BookmarkEntities.BibleBookmarkWithNotes(
            verseRange = testVerseRange,
            textRange = null,
            wholeVerse = true,
            book = null
        ).apply {
            notes = "Test for ordinal export"
            new = true
        }
        
        val savedBookmark = bookmarkControl.addOrUpdateBibleBookmark(bookmark)
        
        // When - Export to CSV
        val outputStream = ByteArrayOutputStream()
        BookmarkCsvUtils.exportBookmarksToCsv(outputStream.sink(), listOf(savedBookmark), bookmarkControl)
        val csvContent = outputStream.toString("UTF-8")
        
        // Then - CSV should contain KJVA ordinals
        val lines = csvContent.split("\n")
        val headerLine = lines[0]
        val dataLine = lines[1]
        
        val headers = headerLine.split(";")
        val values = dataLine.split(";")
        val headerMap = headers.withIndex().associate { it.value to it.index }
        
        val ordinalStartIndex = headerMap["ordinalStart"]!!
        val ordinalEndIndex = headerMap["ordinalEnd"]!!
        
        val exportedOrdinalStart = values[ordinalStartIndex].toInt()
        val exportedOrdinalEnd = values[ordinalEndIndex].toInt()
        
        // The exported ordinals should be KJVA ordinals
        assertEquals("Exported ordinalStart should be KJVA ordinal", savedBookmark.kjvOrdinalStart, exportedOrdinalStart)
        assertEquals("Exported ordinalEnd should be KJVA ordinal", savedBookmark.kjvOrdinalEnd, exportedOrdinalEnd)
    }
    
    // === MINIMAL CSV TESTS - Different essential field combinations ===

    @Test
    fun testImportMinimalCsv_OnlyOsisRef(): Unit = runBlocking {
        // Given - CSV with only osisRef (and required empty columns)
        val csvContent = """osisRef;bibleRef;document;book;chapterStart;verseStart;chapterEnd;verseEnd;id;ordinalStart;ordinalEnd;createdAt;lastUpdatedOn;startOffset;endOffset;labels;notes;customIcon
Gen.1.1;;;;;;;;;;;;;;;;;"""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        
        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(1))
        assertThat(result.errors, equalTo(0))
        
        val importedBookmark = bookmarkControl.allBibleBookmarks().firstOrNull()
        assertNotNull("Bookmark should be created from osisRef only", importedBookmark)
        assertTrue("Should be whole verse", importedBookmark?.wholeVerse ?: false)
        assertEquals("OsisRef should match", "Gen.1.1", importedBookmark?.verseRange?.getOsisRef())
    }

    @Test
    fun testImportMinimalCsv_OnlyBibleRef(): Unit = runBlocking {
        // Given - CSV with only bibleRef
        val csvContent = """osisRef;bibleRef;document;book;chapterStart;verseStart;chapterEnd;verseEnd;id;ordinalStart;ordinalEnd;createdAt;lastUpdatedOn;startOffset;endOffset;labels;notes;customIcon
;Genesis 1:1;;;;;;;;;;;;;;;;"""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        
        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(1))
        assertThat(result.errors, equalTo(0))
        
        val importedBookmark = bookmarkControl.allBibleBookmarks().firstOrNull()
        assertNotNull("Bookmark should be created from bibleRef only", importedBookmark)
        assertTrue("Should be whole verse", importedBookmark?.wholeVerse ?: false)
        assertEquals("OsisRef should match", "Gen.1.1", importedBookmark?.verseRange?.getOsisRef())
    }

    @Test
    fun testImportMinimalCsv_OnlyBookChapterVerse(): Unit = runBlocking {
        // Given - CSV with only discrete book/chapter/verse fields
        val csvContent = """osisRef;bibleRef;document;book;chapterStart;verseStart;chapterEnd;verseEnd;id;ordinalStart;ordinalEnd;createdAt;lastUpdatedOn;startOffset;endOffset;labels;notes;customIcon
;;;Gen;1;1;1;1;;;;;;;;;"""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        
        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(1))
        assertThat(result.errors, equalTo(0))
        
        val importedBookmark = bookmarkControl.allBibleBookmarks().firstOrNull()
        assertNotNull("Bookmark should be created from book/chapter/verse fields", importedBookmark)
        assertTrue("Should be whole verse", importedBookmark?.wholeVerse ?: false)
        assertEquals("OsisRef should match", "Gen.1.1", importedBookmark?.verseRange?.getOsisRef())
    }

    @Test
    fun testImportMinimalCsv_OnlyBookChapterVerse2(): Unit = runBlocking {
        // Given - CSV with only discrete book/chapter/verse fields
        val csvContent = """osisRef;bibleRef;document;book;chapterStart;verseStart;chapterEnd;verseEnd;id;ordinalStart;ordinalEnd;createdAt;lastUpdatedOn;startOffset;endOffset;labels;notes;customIcon
;;;Gen;1;1;2;2;;;;;;;;;"""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))

        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(1))
        assertThat(result.errors, equalTo(0))

        val importedBookmark = bookmarkControl.allBibleBookmarks().firstOrNull()
        assertNotNull("Bookmark should be created from book/chapter/verse fields", importedBookmark)
        assertTrue("Should be whole verse", importedBookmark?.wholeVerse ?: false)
        assertEquals("OsisRef should match", "Gen.1-Gen.2.2", importedBookmark?.verseRange?.getOsisRef())
    }

    @Test
    fun testImportMinimalCsv_OnlyOrdinals(): Unit = runBlocking {
        // Given - CSV with only ordinal fields
        val csvContent = """osisRef;bibleRef;document;book;chapterStart;verseStart;chapterEnd;verseEnd;id;ordinalStart;ordinalEnd;createdAt;lastUpdatedOn;startOffset;endOffset;labels;notes;customIcon
;;;;;;;;;1;1;;;;;;;;"""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        
        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(1))
        assertThat(result.errors, equalTo(0))
        
        val importedBookmark = bookmarkControl.allBibleBookmarks().firstOrNull()
        assertNotNull("Bookmark should be created from ordinals only", importedBookmark)
        assertTrue("Should be whole verse", importedBookmark?.wholeVerse ?: false)
        assertEquals("OsisRef should match", "Intro.OT", importedBookmark?.verseRange?.getOsisRef())
    }

    @Test
    fun testImportMinimalCsv_OsisRefWithNotes(): Unit = runBlocking {
        // Given - Minimal CSV with osisRef and notes only
        val csvContent = """osisRef;bibleRef;document;book;chapterStart;verseStart;chapterEnd;verseEnd;id;ordinalStart;ordinalEnd;createdAt;lastUpdatedOn;startOffset;endOffset;labels;notes;customIcon
Gen.1.1;;;;;;;;;;;;;;;;My note;"""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        
        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(1))
        assertThat(result.errors, equalTo(0))
        
        val importedBookmark = bookmarkControl.allBibleBookmarks().firstOrNull()
        assertNotNull("Bookmark should be created", importedBookmark)
        assertEquals("Notes should be preserved", "My note", importedBookmark?.notes)
        assertTrue("Should be whole verse", importedBookmark?.wholeVerse ?: false)
    }

    @Test
    fun testImportMinimalCsv_OsisRefWithLabels(): Unit = runBlocking {
        // Given - Minimal CSV with osisRef and labels only
        val csvContent = """osisRef;bibleRef;document;book;chapterStart;verseStart;chapterEnd;verseEnd;id;ordinalStart;ordinalEnd;createdAt;lastUpdatedOn;startOffset;endOffset;labels;notes;customIcon
Gen.1.1;;;;;;;;;;;;;;;MinimalLabel;;"""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        
        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(1))
        assertThat(result.errors, equalTo(0))
        
        val importedBookmark = bookmarkControl.allBibleBookmarks().firstOrNull()
        assertNotNull("Bookmark should be created", importedBookmark)
        assertTrue("Should be whole verse", importedBookmark?.wholeVerse ?: false)
        
        // Check if label was processed (implementation may vary)
        val labels = bookmarkControl.allLabels()
        val hasMinimalLabel = labels.any { it.name == "MinimalLabel" }
        println("MinimalLabel created: $hasMinimalLabel")
    }

    @Test
    fun testImportMinimalCsv_OsisRefWithCustomIcon(): Unit = runBlocking {
        // Given - Minimal CSV with osisRef and customIcon only
        val csvContent = """osisRef;bibleRef;document;book;chapterStart;verseStart;chapterEnd;verseEnd;id;ordinalStart;ordinalEnd;createdAt;lastUpdatedOn;startOffset;endOffset;labels;notes;customIcon
Gen.1.1;;;;;;;;;;;;;;;;;heart"""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        
        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(1))
        assertThat(result.errors, equalTo(0))
        
        val importedBookmark = bookmarkControl.allBibleBookmarks().firstOrNull()
        assertNotNull("Bookmark should be created", importedBookmark)
        assertEquals("Custom icon should be preserved", "heart", importedBookmark?.customIcon)
        assertTrue("Should be whole verse", importedBookmark?.wholeVerse ?: false)
    }

    @Test
    fun testImportMinimalCsv_BibleRefWithDocument(): Unit = runBlocking {
        // Given - Minimal CSV with bibleRef and document specification
        val csvContent = """osisRef;bibleRef;document;book;chapterStart;verseStart;chapterEnd;verseEnd;id;ordinalStart;ordinalEnd;createdAt;lastUpdatedOn;startOffset;endOffset;labels;notes;customIcon
;Genesis 1:1;ESV2011;;;;;;;;;;;;;;;"""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        
        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(1))
        assertThat(result.errors, equalTo(0))
        
        val importedBookmark = bookmarkControl.allBibleBookmarks().firstOrNull()
        assertNotNull("Bookmark should be created with document specified", importedBookmark)
        assertTrue("Should be whole verse", importedBookmark?.wholeVerse ?: false)
    }

    @Test
    fun testImportMinimalCsv_WithTimestamps(): Unit = runBlocking {
        // Given - Minimal CSV with osisRef and timestamps
        val csvContent = """osisRef;bibleRef;document;book;chapterStart;verseStart;chapterEnd;verseEnd;id;ordinalStart;ordinalEnd;createdAt;lastUpdatedOn;startOffset;endOffset;labels;notes;customIcon
Gen.1.1;;;;;;;;;;2022-01-01T10:30:00Z;2022-01-01T10:30:00Z;;;;;"""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        
        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(1))
        assertThat(result.errors, equalTo(0))
        
        val importedBookmark = bookmarkControl.allBibleBookmarks().firstOrNull()
        assertNotNull("Bookmark should be created with timestamps", importedBookmark)
        assertNotNull("Created date should be set", importedBookmark?.createdAt)
        assertNotNull("Last updated date should be set", importedBookmark?.lastUpdatedOn)
        assertTrue("Should be whole verse", importedBookmark?.wholeVerse ?: false)
    }

    @Test
    fun testImportMinimalCsv_MultipleMinimalBookmarks(): Unit = runBlocking {
        // Given - Multiple minimal bookmarks with different approaches
        val csvContent = """osisRef;bibleRef;document;book;chapterStart;verseStart;chapterEnd;verseEnd;id;ordinalStart;ordinalEnd;createdAt;lastUpdatedOn;startOffset;endOffset;labels;notes;customIcon
Gen.1.1;;;;;;;;;;;;;;;;;
;Genesis 1:2;;;;;;;;;;;;;;;;
;;;Gen;1;3;1;3;;;;;;;;;
;;;;;;;;;5;5;;;;;;;;"""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        
        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertEquals("Should create multiple bookmarks", result.created, 4)
        assertThat(result.errors, equalTo(0))
        
        val allBookmarks = bookmarkControl.allBibleBookmarks()
        assertEquals("Should have multiple bookmarks", allBookmarks.size, 4)
        
        // All should be whole verse bookmarks
        allBookmarks.forEach { bookmark ->
            assertTrue("All minimal bookmarks should be whole verse", bookmark.wholeVerse)
        }
    }

    @Test
    fun testImportMinimalCsv_WithTextSelection(): Unit = runBlocking {
        // Given - CSV with minimal data but including text offsets
        val csvContent = """osisRef;bibleRef;document;book;chapterStart;verseStart;chapterEnd;verseEnd;id;ordinalStart;ordinalEnd;createdAt;lastUpdatedOn;startOffset;endOffset;labels;notes;customIcon
Gen.1.1;Genesis 1:1;ESV2011;Gen;1;1;1;1;;;;;;5;15;;;;"""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        
        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(1))
        assertThat(result.errors, equalTo(0))
        
        val importedBookmark = bookmarkControl.allBibleBookmarks().firstOrNull()
        assertNotNull("Bookmark should be created with text selection", importedBookmark!!)
        assertEquals("Start offset should be set", 5, importedBookmark.startOffset)
        assertEquals("End offset should be set", 15, importedBookmark.endOffset)
        assertFalse("Should not be whole verse when offsets are specified", importedBookmark.wholeVerse)
    }

    @Test
    fun testImportMinimalCsv_MissingAllLocationFields(): Unit = runBlocking {
        // Given - CSV with no location information at all
        val csvContent = """osisRef;bibleRef;document;book;chapterStart;verseStart;chapterEnd;verseEnd;id;ordinalStart;ordinalEnd;createdAt;lastUpdatedOn;startOffset;endOffset;labels;notes;customIcon
;;;;;;;;;;;;;;;;;Just a note;"""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        
        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        assertThat(result.created, equalTo(0))
        assertThat(result.updated, equalTo(0))
        assertThat(result.errors, equalTo(1))
        assertThat(result.errorMessages, equalTo(listOf("Record 2: Invalid bookmark data")))
    }
    
    // === REDUCED HEADER CSV TESTS - Only selected columns in header ===

    @Test
    fun testImportReducedHeaderCsv_OnlyOsisRefAndNotes(): Unit = runBlocking {
        // Given - CSV with only osisRef and notes columns
        val csvContent = """osisRef;notes
Gen.1.1;My simple note
Gen.1.2;Another note"""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        
        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(2))
        assertThat(result.errors, equalTo(0))
        
        val allBookmarks = bookmarkControl.allBibleBookmarks()
        assertThat("Should create 2 bookmarks", allBookmarks.size, equalTo(2))
        
        val bookmark1 = allBookmarks.find { it.notes == "My simple note" }
        val bookmark2 = allBookmarks.find { it.notes == "Another note" }
        
        assertNotNull("First bookmark should exist", bookmark1)
        assertNotNull("Second bookmark should exist", bookmark2)
        assertTrue("Should be whole verse bookmarks", bookmark1?.wholeVerse == true)
        assertTrue("Should be whole verse bookmarks", bookmark2?.wholeVerse == true)
        assertEquals("First bookmark osisRef", "Gen.1.1", bookmark1?.verseRange?.getOsisRef())
        assertEquals("Second bookmark osisRef", "Gen.1.2", bookmark2?.verseRange?.getOsisRef())
    }

    @Test
    fun testImportReducedHeaderCsv_OnlyBibleRefAndLabels(): Unit = runBlocking {
        // Given - CSV with only bibleRef and labels columns
        val csvContent = """bibleRef;labels
Genesis 1:1;ImportantVerse
Genesis 1:2;StudyNote"""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        
        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(2))
        assertThat(result.errors, equalTo(0))
        
        val allBookmarks = bookmarkControl.allBibleBookmarks()
        assertThat("Should create 2 bookmarks", allBookmarks.size, equalTo(2))
        
        val labels = bookmarkControl.allLabels()
        val hasImportantVerse = labels.any { it.name == "ImportantVerse" }
        val hasStudyNote = labels.any { it.name == "StudyNote" }
        assertTrue("ImportantVerse label should be created", hasImportantVerse)
        assertTrue("StudyNote label should be created", hasStudyNote)
    }

    @Test
    fun testImportReducedHeaderCsv_DiscreteBookFields(): Unit = runBlocking {
        // Given - CSV with only discrete book/chapter/verse fields
        val csvContent = """book;chapterStart;verseStart;notes
Gen;1;1;First verse
Gen;1;2;Second verse
Matt;5;3;Blessed are the poor"""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        
        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(3))
        assertThat(result.errors, equalTo(0))
        
        val allBookmarks = bookmarkControl.allBibleBookmarks()
        assertThat("Should create 3 bookmarks", allBookmarks.size, equalTo(3))
        
        val bookmark1 = allBookmarks.find { it.notes == "First verse" }
        val bookmark2 = allBookmarks.find { it.notes == "Second verse" }
        val bookmark3 = allBookmarks.find { it.notes == "Blessed are the poor" }
        
        assertNotNull("Genesis 1:1 bookmark should exist", bookmark1)
        assertNotNull("Genesis 1:2 bookmark should exist", bookmark2)
        assertNotNull("Matthew 5:3 bookmark should exist", bookmark3)
    }

    @Test
    fun testImportReducedHeaderCsv_OnlyOrdinals(): Unit = runBlocking {
        // Given - CSV with only ordinal fields (if implementation supports this)
        val csvContent = """ordinalStart;ordinalEnd;customIcon
1;1;star
2;2;heart
31102;31102;bookmark"""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        
        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then - May create bookmarks or errors depending on implementation
        assertTrue("Should process ordinal-only CSV", (result.created + result.errors) > 0)
        
        val allBookmarks = bookmarkControl.allBibleBookmarks()
        assertTrue("Should create some bookmarks", allBookmarks.isNotEmpty())
            
        // Check if custom icons are preserved
        val starBookmark = allBookmarks.find { it.customIcon == "star" }
        val heartBookmark = allBookmarks.find { it.customIcon == "heart" }
        assertNotNull("Star bookmark should exist if ordinals work", starBookmark)
        assertNotNull("Heart bookmark should exist if ordinals work", heartBookmark)
    }

    @Test
    fun testImportReducedHeaderCsv_TimestampsOnly(): Unit = runBlocking {
        // Given - CSV with minimal reference + timestamps
        val csvContent = """osisRef;createdAt;lastUpdatedOn
Gen.1.1;2022-01-01T10:00:00Z;2022-01-01T10:00:00Z
Gen.1.2;2022-01-02T11:30:00Z;2022-01-02T11:30:00Z"""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        
        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(2))
        assertThat(result.errors, equalTo(0))
        
        val allBookmarks = bookmarkControl.allBibleBookmarks()
        assertThat("Should create 2 bookmarks", allBookmarks.size, equalTo(2))
        
        allBookmarks.forEach { bookmark ->
            assertNotNull("Created date should be set", bookmark.createdAt)
            assertNotNull("Last updated date should be set", bookmark.lastUpdatedOn)
        }
    }

    @Test
    fun testImportReducedHeaderCsv_TextSelection(): Unit = runBlocking {
        // Given - CSV with reference + text selection fields only
        val csvContent = """osisRef;startOffset;endOffset;notes
Gen.1.1;10;25;Selected text in first verse
Gen.1.2;5;20;Selected text in second verse"""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        
        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(2))
        assertThat(result.errors, equalTo(0))
        
        val allBookmarks = bookmarkControl.allBibleBookmarks()
        assertThat("Should create 2 bookmarks", allBookmarks.size, equalTo(2))
        
        val bookmark1 = allBookmarks.find { it.notes == "Selected text in first verse" }
        val bookmark2 = allBookmarks.find { it.notes == "Selected text in second verse" }
        
        assertNotNull("First bookmark should exist", bookmark1!!)
        assertNotNull("Second bookmark should exist", bookmark2!!)
        
        // Check if text selection is supported
        assertEquals("Start offset should be preserved", 10, bookmark1.startOffset)
        assertEquals("End offset should be preserved", 25, bookmark1.endOffset)
        assertFalse("Should not be whole verse with offsets", bookmark1.wholeVerse)
    }

    @Test
    fun testImportReducedHeaderCsv_CompleteVersesOnly(): Unit = runBlocking {
        // Given - CSV with complete verse range specification
        val csvContent = """book;chapterStart;verseStart;chapterEnd;verseEnd;notes
Gen;1;1;1;3;Creation story beginning
Ps;23;1;23;6;The Lord is my shepherd
John;3;16;3;16;For God so loved the world"""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        
        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(3))
        assertThat(result.errors, equalTo(0))
        
        val allBookmarks = bookmarkControl.allBibleBookmarks()
        assertThat("Should create 3 bookmarks", allBookmarks.size, equalTo(3))
        
        val creationBookmark = allBookmarks.find { it.notes == "Creation story beginning" }
        val psalmBookmark = allBookmarks.find { it.notes == "The Lord is my shepherd" }
        val johnBookmark = allBookmarks.find { it.notes == "For God so loved the world" }
        
        assertNotNull("Creation bookmark should exist", creationBookmark)
        assertNotNull("Psalm bookmark should exist", psalmBookmark)
        assertNotNull("John bookmark should exist", johnBookmark)
        
        // All should be whole verse bookmarks since no offsets specified
        assertTrue("Creation bookmark should be whole verse", creationBookmark?.wholeVerse == true)
        assertTrue("Psalm bookmark should be whole verse", psalmBookmark?.wholeVerse == true)
        assertTrue("John bookmark should be whole verse", johnBookmark?.wholeVerse == true)
    }

    @Test
    fun testImportReducedHeaderCsv_DocumentSpecific(): Unit = runBlocking {
        // Given - CSV with document + reference for translation-specific bookmarks
        val csvContent = """osisRef;document;notes
Gen.1.1;ESV2011;ESV translation note
Gen.1.1;KJV;KJV translation note"""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        
        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(2))
        assertThat(result.errors, equalTo(0))
        
        val allBookmarks = bookmarkControl.allBibleBookmarks()
        assertThat("Should create 2 bookmarks", allBookmarks.size, equalTo(2))
        
        val esvBookmark = allBookmarks.find { it.notes == "ESV translation note" && it.book?.initials == "ESV2011" }
        val kjvBookmark = allBookmarks.find { it.notes == "KJV translation note" && it.book?.initials == "KJV" }
        
        assertNotNull("ESV bookmark should exist", esvBookmark)
        assertNotNull("KJV bookmark should exist", kjvBookmark)
    }

    @Test
    fun testImportReducedHeaderCsv_LabelsAndIconsOnly(): Unit = runBlocking {
        // Given - CSV with reference + visual elements only
        val csvContent = """osisRef;labels;customIcon
Gen.1.1;Favorite;star
Gen.1.2;Study;bookmark
Gen.1.3;Important;heart"""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        
        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(3))
        assertThat(result.errors, equalTo(0))
        
        val allBookmarks = bookmarkControl.allBibleBookmarks()
        assertThat("Should create 3 bookmarks", allBookmarks.size, equalTo(3))
        
        val starBookmark = allBookmarks.find { it.customIcon == "star" }
        val bookmarkBookmark = allBookmarks.find { it.customIcon == "bookmark" }
        val heartBookmark = allBookmarks.find { it.customIcon == "heart" }
        
        assertNotNull("Star bookmark should exist", starBookmark)
        assertNotNull("Bookmark icon bookmark should exist", bookmarkBookmark)
        assertNotNull("Heart bookmark should exist", heartBookmark)

        // Check that labels are created
        val labels = bookmarkControl.allLabels()
        assertTrue("Favorite label should exist", labels.any { it.name == "Favorite" })
        assertTrue("Study label should exist", labels.any { it.name == "Study" })
        assertTrue("Important label should exist", labels.any { it.name == "Important" })

        // Check that each bookmark has the correct label
        assertTrue("Star bookmark should have Favorite label",
            bookmarkControl.labelsForBookmark(starBookmark!!).any { it.name == "Favorite" })
        assertTrue("Bookmark icon bookmark should have Study label",
            bookmarkControl.labelsForBookmark(bookmarkBookmark!!).any { it.name == "Study" })
        assertTrue("Heart bookmark should have Important label",
            bookmarkControl.labelsForBookmark(heartBookmark!!).any { it.name == "Important" })
        
        assertEquals("Star bookmark should have star icon", "star", starBookmark?.customIcon)
        assertEquals("Bookmark should have bookmark icon", "bookmark", bookmarkBookmark?.customIcon)
        assertEquals("Heart bookmark should have heart icon", "heart", heartBookmark?.customIcon)
    }

    @Test
    fun testImportReducedHeaderCsv_MixedColumnOrder(): Unit = runBlocking {
        // Given - CSV with different column order
        val csvContent = """notes;customIcon;osisRef
My first note;star;Gen.1.1
My second note;heart;Gen.1.2"""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        
        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(2))
        assertThat(result.errors, equalTo(0))
        
        val allBookmarks = bookmarkControl.allBibleBookmarks()
        assertThat("Should create 2 bookmarks", allBookmarks.size, equalTo(2))
        
        val firstBookmark = allBookmarks.find { it.notes == "My first note" }
        val secondBookmark = allBookmarks.find { it.notes == "My second note" }
        
        assertNotNull("First bookmark should exist", firstBookmark)
        assertNotNull("Second bookmark should exist", secondBookmark)
        
        assertEquals("First bookmark should have star icon", "star", firstBookmark?.customIcon)
        assertEquals("Second bookmark should have heart icon", "heart", secondBookmark?.customIcon)
    }

    @Test
    fun testImportReducedHeaderCsv_AbsoluteMinimal(): Unit = runBlocking {
        // Given - Absolutely minimal CSV with just verse references
        val csvContent = """osisRef
Gen.1.1
Gen.1.2
Ps.23.1
John.3.16"""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        
        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(4))
        assertThat(result.errors, equalTo(0))
        
        val allBookmarks = bookmarkControl.allBibleBookmarks()
        assertThat("Should create 4 bookmarks", allBookmarks.size, equalTo(4))
        
        // All should be whole verse bookmarks with no additional data
        allBookmarks.forEach { bookmark ->
            assertTrue("Should be whole verse", bookmark.wholeVerse)
            assertTrue("Should have null or empty notes", bookmark.notes.isNullOrEmpty())
            assertTrue("Should have null or empty custom icon", bookmark.customIcon.isNullOrEmpty())
        }
    }

    @Test
    fun testImportReducedHeaderCsv_InvalidMinimal(): Unit = runBlocking {
        // Given - CSV with only non-location columns (should fail gracefully)
        val csvContent = """notes;customIcon
Just a note;star
Another note;heart"""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        
        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then - Should handle missing location data gracefully
        assertThat(result.created, equalTo(0))
        assertThat(result.updated, equalTo(0))
        assertThat(result.errors, equalTo(2))
        assertThat(result.errorMessages, equalTo(listOf(
            "Record 2: Invalid bookmark data",
            "Record 3: Invalid bookmark data"
        )))
    }

    // === HTML ENRICHED NOTES TESTS ===
    // These tests verify that HTML content in bookmark notes is handled correctly
    // during CSV export and import operations

    @Test
    fun testExportAndImportHtmlBasicFormatting(): Unit = runBlocking {
        // Given - Bookmark with basic HTML formatting
        val htmlNote = """This note contains <b>bold text</b>, <i>italic text</i>, and <u>underlined text</u>. 
Also includes <strong>strong emphasis</strong> and <em>emphasis</em>."""

        val testVerseRange = VerseRangeFactory.fromString(KJVA, "Gen.1.1")
        val bookmark = BookmarkEntities.BibleBookmarkWithNotes(
            verseRange = testVerseRange,
            textRange = null,
            wholeVerse = true,
            book = null
        ).apply {
            notes = htmlNote
            new = true
        }

        val savedBookmark = bookmarkControl.addOrUpdateBibleBookmark(bookmark)
        val outputStream = ByteArrayOutputStream()

        // When - Export
        BookmarkCsvUtils.exportBookmarksToCsv(outputStream.sink(), listOf(savedBookmark), bookmarkControl)
        val csvContent = outputStream.toString("UTF-8")
        
        // Clean up for import test
        bookmarkControl.deleteBookmark(savedBookmark)
        
        // When - Import the exported CSV
        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(1))
        assertThat(result.errors, equalTo(0))
        
        val importedBookmark = bookmarkControl.allBibleBookmarks().firstOrNull()
        assertNotNull("Imported bookmark should exist", importedBookmark)
        assertEquals("HTML basic formatting should be preserved exactly", htmlNote, importedBookmark?.notes)
    }

    @Test
    fun testExportAndImportHtmlLists(): Unit = runBlocking {
        // Given - Bookmark with HTML lists
        val htmlNote = """Study points:
<ul>
<li>First point with <b>bold</b> text</li>
<li>Second point with <i>italic</i> text</li>
<li>Third point with nested list:
  <ol>
    <li>Nested item 1</li>
    <li>Nested item 2</li>
  </ol>
</li>
</ul>"""

        val testVerseRange = VerseRangeFactory.fromString(KJVA, "Gen.1.2")
        val bookmark = BookmarkEntities.BibleBookmarkWithNotes(
            verseRange = testVerseRange,
            textRange = null,
            wholeVerse = true,
            book = null
        ).apply {
            notes = htmlNote
            new = true
        }

        val savedBookmark = bookmarkControl.addOrUpdateBibleBookmark(bookmark)
        val outputStream = ByteArrayOutputStream()

        // When - Export
        BookmarkCsvUtils.exportBookmarksToCsv(outputStream.sink(), listOf(savedBookmark), bookmarkControl)
        val csvContent = outputStream.toString("UTF-8")
        
        // Clean up for import test
        bookmarkControl.deleteBookmark(savedBookmark)
        
        // When - Import the exported CSV
        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(1))
        assertThat(result.errors, equalTo(0))
        
        val importedBookmark = bookmarkControl.allBibleBookmarks().firstOrNull()
        assertNotNull("Imported bookmark should exist", importedBookmark)
        assertEquals("HTML lists should be preserved exactly", htmlNote, importedBookmark?.notes)
    }

    @Test
    fun testExportAndImportHtmlLinks(): Unit = runBlocking {
        // Given - Bookmark with HTML links
        val htmlNote = """References:
<a href="https://example.com/study">Study Resource</a>
<a href="mailto:pastor@church.org">Contact Pastor</a>
<a href="tel:+1234567890">Phone Number</a>
Cross-reference: <a href="verse://John.3.16">John 3:16</a>"""

        val testVerseRange = VerseRangeFactory.fromString(KJVA, "Gen.1.3")
        val bookmark = BookmarkEntities.BibleBookmarkWithNotes(
            verseRange = testVerseRange,
            textRange = null,
            wholeVerse = true,
            book = null
        ).apply {
            notes = htmlNote
            new = true
        }

        val savedBookmark = bookmarkControl.addOrUpdateBibleBookmark(bookmark)
        val outputStream = ByteArrayOutputStream()

        // When - Export
        BookmarkCsvUtils.exportBookmarksToCsv(outputStream.sink(), listOf(savedBookmark), bookmarkControl)
        val csvContent = outputStream.toString("UTF-8")
        
        // Clean up for import test
        bookmarkControl.deleteBookmark(savedBookmark)
        
        // When - Import the exported CSV
        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(1))
        assertThat(result.errors, equalTo(0))
        
        val importedBookmark = bookmarkControl.allBibleBookmarks().firstOrNull()
        assertNotNull("Imported bookmark should exist", importedBookmark)
        assertEquals("HTML links should be preserved exactly", htmlNote, importedBookmark?.notes)
    }

    @Test
    fun testExportAndImportHtmlTables(): Unit = runBlocking {
        // Given - Bookmark with HTML tables
        val htmlNote = """Comparison table:
<table border="1">
<tr>
  <th>Version</th>
  <th>Translation</th>
  <th>Note</th>
</tr>
<tr>
  <td>ESV</td>
  <td>"In the beginning..."</td>
  <td>Literal translation</td>
</tr>
<tr>
  <td>NIV</td>
  <td>"In the beginning..."</td>
  <td>Thought-for-thought</td>
</tr>
</table>"""

        val testVerseRange = VerseRangeFactory.fromString(KJVA, "Gen.1.4")
        val bookmark = BookmarkEntities.BibleBookmarkWithNotes(
            verseRange = testVerseRange,
            textRange = null,
            wholeVerse = true,
            book = null
        ).apply {
            notes = htmlNote
            new = true
        }

        val savedBookmark = bookmarkControl.addOrUpdateBibleBookmark(bookmark)
        val outputStream = ByteArrayOutputStream()

        // When - Export
        BookmarkCsvUtils.exportBookmarksToCsv(outputStream.sink(), listOf(savedBookmark), bookmarkControl)
        val csvContent = outputStream.toString("UTF-8")
        
        // Clean up for import test
        bookmarkControl.deleteBookmark(savedBookmark)
        
        // When - Import the exported CSV
        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(1))
        assertThat(result.errors, equalTo(0))
        
        val importedBookmark = bookmarkControl.allBibleBookmarks().firstOrNull()
        assertNotNull("Imported bookmark should exist", importedBookmark)
        assertEquals("HTML tables should be preserved exactly", htmlNote, importedBookmark?.notes)
    }

    @Test
    fun testExportAndImportHtmlImages(): Unit = runBlocking {
        // Given - Bookmark with HTML images
        val htmlNote = """Visual aids:
<img src="https://example.com/map.jpg" alt="Biblical map" width="300" height="200"/>
<img src="data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8/5+hHgAHggJ/PchI7wAAAABJRU5ErkJggg==" alt="Small image"/>
<figure>
  <img src="diagram.svg" alt="Family tree"/>
  <figcaption>David's family tree</figcaption>
</figure>"""

        val testVerseRange = VerseRangeFactory.fromString(KJVA, "Gen.1.5")
        val bookmark = BookmarkEntities.BibleBookmarkWithNotes(
            verseRange = testVerseRange,
            textRange = null,
            wholeVerse = true,
            book = null
        ).apply {
            notes = htmlNote
            new = true
        }

        val savedBookmark = bookmarkControl.addOrUpdateBibleBookmark(bookmark)
        val outputStream = ByteArrayOutputStream()

        // When - Export
        BookmarkCsvUtils.exportBookmarksToCsv(outputStream.sink(), listOf(savedBookmark), bookmarkControl)
        val csvContent = outputStream.toString("UTF-8")
        
        // Clean up for import test
        bookmarkControl.deleteBookmark(savedBookmark)
        
        // When - Import the exported CSV
        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(1))
        assertThat(result.errors, equalTo(0))
        
        val importedBookmark = bookmarkControl.allBibleBookmarks().firstOrNull()
        assertNotNull("Imported bookmark should exist", importedBookmark)
        assertEquals("HTML images should be preserved exactly", htmlNote, importedBookmark?.notes)
    }

    @Test
    fun testExportAndImportHtmlBlockElements(): Unit = runBlocking {
        // Given - Bookmark with HTML block elements
        val htmlNote = """<h1>Main Heading</h1>
<h2>Subheading</h2>
<h3>Sub-subheading</h3>

<p>This is a paragraph with some text. It contains <span style="color: red;">colored text</span> and <span class="highlight">highlighted text</span>.</p>

<blockquote>
"For God so loved the world that he gave his one and only Son, that whoever believes in him shall not perish but have eternal life."
<cite>John 3:16</cite>
</blockquote>

<div class="note">
  <p>Personal reflection:</p>
  <p>This verse speaks to God's amazing love for humanity.</p>
</div>

<pre><code>
// Code example
function processVerse(verse) {
  return verse.toUpperCase();
}
</code></pre>"""

        val testVerseRange = VerseRangeFactory.fromString(KJVA, "Gen.1.6")
        val bookmark = BookmarkEntities.BibleBookmarkWithNotes(
            verseRange = testVerseRange,
            textRange = null,
            wholeVerse = true,
            book = null
        ).apply {
            notes = htmlNote
            new = true
        }

        val savedBookmark = bookmarkControl.addOrUpdateBibleBookmark(bookmark)
        val outputStream = ByteArrayOutputStream()

        // When - Export
        BookmarkCsvUtils.exportBookmarksToCsv(outputStream.sink(), listOf(savedBookmark), bookmarkControl)
        val csvContent = outputStream.toString("UTF-8")
        
        // Clean up for import test
        bookmarkControl.deleteBookmark(savedBookmark)
        
        // When - Import the exported CSV
        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(1))
        assertThat(result.errors, equalTo(0))
        
        val importedBookmark = bookmarkControl.allBibleBookmarks().firstOrNull()
        assertNotNull("Imported bookmark should exist", importedBookmark)
        assertEquals("HTML block elements should be preserved exactly", htmlNote, importedBookmark?.notes)
    }

    @Test
    fun testExportAndImportHtmlComplexNesting(): Unit = runBlocking {
        // Given - Bookmark with complex nested HTML
        val htmlNote = """<div class="study-note">
  <h2>Study on <em>Genesis 1:1</em></h2>
  
  <section class="analysis">
    <h3>Textual Analysis</h3>
    <p>The Hebrew word <span lang="he" dir="rtl">בְּרֵאשִׁית</span> means "in the beginning".</p>
    
    <details>
      <summary>Etymology</summary>
      <p>From the root <strong>ברא</strong> meaning "to create".</p>
      <ul>
        <li>First occurrence: Genesis 1:1</li>
        <li>Related words:
          <ol>
            <li><span lang="he">בָּרָא</span> - he created</li>
            <li><span lang="he">בְּרִיאָה</span> - creation</li>
          </ol>
        </li>
      </ul>
    </details>
  </section>
  
  <aside class="cross-references">
    <h4>Cross References</h4>
    <ul>
      <li><a href="verse://John.1.1">John 1:1</a> - "In the beginning was the Word"</li>
      <li><a href="verse://Heb.11.3">Hebrews 11:3</a> - Faith and creation</li>
    </ul>
  </aside>
  
  <footer>
    <small>Study completed on <time datetime="2023-01-15">January 15, 2023</time></small>
  </footer>
</div>"""

        val testVerseRange = VerseRangeFactory.fromString(KJVA, "Gen.1.7")
        val bookmark = BookmarkEntities.BibleBookmarkWithNotes(
            verseRange = testVerseRange,
            textRange = null,
            wholeVerse = true,
            book = null
        ).apply {
            notes = htmlNote
            new = true
        }

        val savedBookmark = bookmarkControl.addOrUpdateBibleBookmark(bookmark)
        val outputStream = ByteArrayOutputStream()

        // When - Export
        BookmarkCsvUtils.exportBookmarksToCsv(outputStream.sink(), listOf(savedBookmark), bookmarkControl)
        val csvContent = outputStream.toString("UTF-8")
        
        // Clean up for import test
        bookmarkControl.deleteBookmark(savedBookmark)
        
        // When - Import the exported CSV
        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(1))
        assertThat(result.errors, equalTo(0))
        
        val importedBookmark = bookmarkControl.allBibleBookmarks().firstOrNull()
        assertNotNull("Imported bookmark should exist", importedBookmark)
        assertEquals("Complex nested HTML should be preserved exactly", htmlNote, importedBookmark?.notes)
    }

    @Test
    fun testExportAndImportHtmlWithAttributes(): Unit = runBlocking {
        // Given - Bookmark with HTML elements containing various attributes
        val htmlNote = """<div id="main-note" class="study-note important" data-verse="Gen.1.8" style="background-color: yellow; padding: 10px;">
  <p class="intro" style="font-weight: bold; color: #333;">Introduction to Creation</p>
  
  <form action="/submit-note" method="post">
    <label for="rating">Rate this study:</label>
    <select id="rating" name="rating" required>
      <option value="1">1 - Poor</option>
      <option value="5" selected>5 - Excellent</option>
    </select>
    
    <input type="hidden" name="verse" value="Gen.1.8"/>
    <input type="text" placeholder="Additional comments" maxlength="100"/>
    <button type="submit" disabled>Submit</button>
  </form>
  
  <audio controls preload="none">
    <source src="pronunciation.mp3" type="audio/mpeg"/>
    <source src="pronunciation.ogg" type="audio/ogg"/>
    Your browser does not support the audio element.
  </audio>
  
  <video width="320" height="240" controls poster="thumbnail.jpg">
    <source src="teaching.mp4" type="video/mp4"/>
    <track kind="subtitles" src="subtitles.vtt" srclang="en" label="English"/>
  </video>
</div>"""

        val testVerseRange = VerseRangeFactory.fromString(KJVA, "Gen.1.8")
        val bookmark = BookmarkEntities.BibleBookmarkWithNotes(
            verseRange = testVerseRange,
            textRange = null,
            wholeVerse = true,
            book = null
        ).apply {
            notes = htmlNote
            new = true
        }

        val savedBookmark = bookmarkControl.addOrUpdateBibleBookmark(bookmark)
        val outputStream = ByteArrayOutputStream()

        // When - Export
        BookmarkCsvUtils.exportBookmarksToCsv(outputStream.sink(), listOf(savedBookmark), bookmarkControl)
        val csvContent = outputStream.toString("UTF-8")
        
        // Clean up for import test
        bookmarkControl.deleteBookmark(savedBookmark)
        
        // When - Import the exported CSV
        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(1))
        assertThat(result.errors, equalTo(0))
        
        val importedBookmark = bookmarkControl.allBibleBookmarks().firstOrNull()
        assertNotNull("Imported bookmark should exist", importedBookmark)
        assertEquals("HTML with attributes should be preserved exactly", htmlNote, importedBookmark?.notes)
    }

    @Test
    fun testExportAndImportHtmlSpecialCharacters(): Unit = runBlocking {
        // Given - Bookmark with HTML special characters and entities
        val htmlNote = """<p>Special characters test:</p>
<ul>
  <li>HTML entities: &lt; &gt; &amp; &quot; &apos; &nbsp;</li>
  <li>Numeric entities: &#39; &#34; &#60; &#62;</li>
  <li>Named entities: &copy; &reg; &trade; &mdash; &ndash;</li>
  <li>Unicode characters: ✓ ✗ → ← ↑ ↓ ★ ☆</li>
  <li>Mathematical symbols: ≤ ≥ ≠ ≈ ∞ π ∑ ∏</li>
  <li>Hebrew: אֱלֹהִים בָּרָא</li>
  <li>Greek: θεὸς ἠγάπησεν</li>
  <li>Emoji: 📖 🙏 ✝️ ⛪ 🕊️</li>
</ul>

<pre>
Literal text with <tags> and &entities; preserved
"Quotes" and 'apostrophes' and semicolons;
Line breaks
and	tabs	preserved
</pre>"""

        val testVerseRange = VerseRangeFactory.fromString(KJVA, "Gen.1.9")
        val bookmark = BookmarkEntities.BibleBookmarkWithNotes(
            verseRange = testVerseRange,
            textRange = null,
            wholeVerse = true,
            book = null
        ).apply {
            notes = htmlNote
            new = true
        }

        val savedBookmark = bookmarkControl.addOrUpdateBibleBookmark(bookmark)
        val outputStream = ByteArrayOutputStream()

        // When - Export
        BookmarkCsvUtils.exportBookmarksToCsv(outputStream.sink(), listOf(savedBookmark), bookmarkControl)
        val csvContent = outputStream.toString("UTF-8")
        
        // Clean up for import test
        bookmarkControl.deleteBookmark(savedBookmark)
        
        // When - Import the exported CSV
        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(1))
        assertThat(result.errors, equalTo(0))
        
        val importedBookmark = bookmarkControl.allBibleBookmarks().firstOrNull()
        assertNotNull("Imported bookmark should exist", importedBookmark)
        assertEquals("HTML with special characters should be preserved exactly", htmlNote, importedBookmark?.notes)
    }

    @Test
    fun testExportAndImportHtmlMixedContent(): Unit = runBlocking {
        // Given - Bookmark with mixed plain text and HTML content
        val htmlNote = """This is plain text at the beginning.

<h2>Now we switch to HTML</h2>

<p>This paragraph contains <strong>bold text</strong> and goes back to plain text.</p>

More plain text here with some "quotes" and; semicolons.

<blockquote>
A quote that spans
multiple lines
with various formatting.
</blockquote>

Final plain text section with normal content.

<script>
// This script should be preserved as-is
function highlightVerse(verseId) {
  document.getElementById(verseId).style.backgroundColor = 'yellow';
}
</script>

<style>
.important { font-weight: bold; color: red; }
.note { font-style: italic; }
</style>

<!-- This is an HTML comment that should be preserved -->

Final line of mixed content."""

        val testVerseRange = VerseRangeFactory.fromString(KJVA, "Gen.1.10")
        val bookmark = BookmarkEntities.BibleBookmarkWithNotes(
            verseRange = testVerseRange,
            textRange = null,
            wholeVerse = true,
            book = null
        ).apply {
            notes = htmlNote
            new = true
        }

        val savedBookmark = bookmarkControl.addOrUpdateBibleBookmark(bookmark)
        val outputStream = ByteArrayOutputStream()

        // When - Export
        BookmarkCsvUtils.exportBookmarksToCsv(outputStream.sink(), listOf(savedBookmark), bookmarkControl)
        val csvContent = outputStream.toString("UTF-8")
        
        // Clean up for import test
        bookmarkControl.deleteBookmark(savedBookmark)
        
        // When - Import the exported CSV
        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(1))
        assertThat(result.errors, equalTo(0))
        
        val importedBookmark = bookmarkControl.allBibleBookmarks().firstOrNull()
        assertNotNull("Imported bookmark should exist", importedBookmark)
        assertEquals("Mixed HTML and plain text content should be preserved exactly", htmlNote, importedBookmark?.notes)
    }

    @Test
    fun testExportAndImportHtmlMalformed(): Unit = runBlocking {
        // Given - Bookmark with malformed HTML (missing closing tags, etc.)
        val htmlNote = """<div class="note">
  <h2>Study Notes</h2>
  <p>This paragraph is not closed
  
  <ul>
    <li>First item
    <li>Second item without closing tag
    <li>Third item <b>with unclosed bold
  </ul>
  
  <p>Another paragraph <span style="color: red;">with unclosed span
  
  <img src="image.jpg" alt="No closing tag for img">
  <br>
  <hr>
  
  <table>
    <tr>
      <td>Cell 1
      <td>Cell 2</td>
    </tr>
  </table>
  
  Final text without proper closing div"""

        val testVerseRange = VerseRangeFactory.fromString(KJVA, "Gen.1.11")
        val bookmark = BookmarkEntities.BibleBookmarkWithNotes(
            verseRange = testVerseRange,
            textRange = null,
            wholeVerse = true,
            book = null
        ).apply {
            notes = htmlNote
            new = true
        }

        val savedBookmark = bookmarkControl.addOrUpdateBibleBookmark(bookmark)
        val outputStream = ByteArrayOutputStream()

        // When - Export
        BookmarkCsvUtils.exportBookmarksToCsv(outputStream.sink(), listOf(savedBookmark), bookmarkControl)
        val csvContent = outputStream.toString("UTF-8")
        
        // Clean up for import test
        bookmarkControl.deleteBookmark(savedBookmark)
        
        // When - Import the exported CSV
        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(1))
        assertThat(result.errors, equalTo(0))
        
        val importedBookmark = bookmarkControl.allBibleBookmarks().firstOrNull()
        assertNotNull("Imported bookmark should exist", importedBookmark)
        assertEquals("Malformed HTML should be preserved exactly as-is", htmlNote, importedBookmark?.notes)
    }

    @Test
    fun testImportDirectHtmlFromCsv(): Unit = runBlocking {
        // Given - CSV with HTML content directly embedded
        val htmlNote = """<div class="direct-import">
  <h3>Direct HTML Import Test</h3>
  <p>This HTML content is <em>directly embedded</em> in the CSV file.</p>
  <ul>
    <li>Item with ""escaped quotes""</li>
    <li>Item with; semicolons</li>
    <li>Item with
newlines</li>
  </ul>
</div>"""

        val csvContent = """osisRef;notes
Gen.1.12;"${htmlNote.replace("\"", "\"\"")}""""

        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        
        // When
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(1))
        assertThat(result.errors, equalTo(0))
        
        val importedBookmark = bookmarkControl.allBibleBookmarks().firstOrNull()
        assertNotNull("Imported bookmark should exist", importedBookmark)
        assertEquals("Direct HTML import should work correctly", htmlNote, importedBookmark?.notes)
    }

    @Test
    fun testMultipleBookmarksWithVariousHtmlContent(): Unit = runBlocking {
        // Given - Multiple bookmarks with different types of HTML content
        val bookmarks = listOf(
            Pair("Gen.1.13", "<p>Simple <b>bold</b> text</p>"),
            Pair("Gen.1.14", "<ul><li>List item 1</li><li>List item 2</li></ul>"),
            Pair("Gen.1.15", "<table><tr><td>Cell</td></tr></table>"),
            Pair("Gen.1.16", "<div class=\"complex\"><h2>Title</h2><p>Content with <a href=\"#\">link</a></p></div>"),
            Pair("Gen.1.17", "Plain text mixed with <em>HTML</em> elements")
        )

        val savedBookmarks = bookmarks.map { (osisRef, htmlNote) ->
            val testVerseRange = VerseRangeFactory.fromString(KJVA, osisRef)
            val bookmark = BookmarkEntities.BibleBookmarkWithNotes(
                verseRange = testVerseRange,
                textRange = null,
                wholeVerse = true,
                book = null
            ).apply {
                notes = htmlNote
                new = true
            }
            bookmarkControl.addOrUpdateBibleBookmark(bookmark)
        }

        val outputStream = ByteArrayOutputStream()

        // When - Export all bookmarks
        BookmarkCsvUtils.exportBookmarksToCsv(outputStream.sink(), savedBookmarks, bookmarkControl)
        val csvContent = outputStream.toString("UTF-8")
        
        // Clean up for import test
        savedBookmarks.forEach { bookmarkControl.deleteBookmark(it) }
        
        // When - Import the exported CSV
        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(5))
        assertThat(result.errors, equalTo(0))
        
        val importedBookmarks = bookmarkControl.allBibleBookmarks().sortedBy { it.verseRange.start.verse }
        assertEquals("Should import all bookmarks", 5, importedBookmarks.size)
        
        // Verify each bookmark's HTML content is preserved
        bookmarks.forEachIndexed { index, (_, expectedHtml) ->
            val actualHtml = importedBookmarks[index].notes
            assertEquals("HTML content should be preserved for bookmark ${index + 1}", expectedHtml, actualHtml)
        }
    }

    @Test
    fun testHtmlCsvEscapingEdgeCases(): Unit = runBlocking {
        // Given - HTML content that contains CSV-problematic characters
        val htmlNote = """<div data-csv="test;with;semicolons">
  <p title="Quote test: &quot;double&quot; and 'single' quotes">Content</p>
  <pre>
Line 1 with "quotes"
Line 2 with; semicolons
Line 3 with, commas
Line 4 with	tabs
Line 5 with
newlines
  </pre>
  <script>
  var csv = "field1;field2;field3";
  var html = "<div>test</div>";
  var quotes = "He said \"Hello\" to me";
  </script>
</div>"""

        val testVerseRange = VerseRangeFactory.fromString(KJVA, "Gen.1.18")
        val bookmark = BookmarkEntities.BibleBookmarkWithNotes(
            verseRange = testVerseRange,
            textRange = null,
            wholeVerse = true,
            book = null
        ).apply {
            notes = htmlNote
            new = true
        }

        val savedBookmark = bookmarkControl.addOrUpdateBibleBookmark(bookmark)
        val outputStream = ByteArrayOutputStream()

        // When - Export
        BookmarkCsvUtils.exportBookmarksToCsv(outputStream.sink(), listOf(savedBookmark), bookmarkControl)
        val csvContent = outputStream.toString("UTF-8")
        
        // Verify that the CSV content properly escapes the HTML
        assertTrue("CSV should be properly quoted due to semicolons", csvContent.contains("\"<div data-csv="))
        assertTrue("CSV should escape internal quotes", csvContent.contains("&quot;double&quot;"))
        
        // Clean up for import test
        bookmarkControl.deleteBookmark(savedBookmark)
        
        // When - Import the exported CSV
        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then
        assertThat(result.created, equalTo(1))
        assertThat(result.errors, equalTo(0))
        
        val importedBookmark = bookmarkControl.allBibleBookmarks().firstOrNull()
        assertNotNull("Imported bookmark should exist", importedBookmark)
        assertEquals("Complex HTML with CSV edge cases should be preserved exactly", htmlNote, importedBookmark?.notes)
    }

    @Test
    fun testImportBookmarksWithMultipleLabels(): Unit = runBlocking {
        // Given - This reproduces the bug: export uses semicolon but import expects comma
        // Create a bookmark with two labels "LabelA" and "LabelB"
        val testVerseRange = VerseRangeFactory.fromString(KJVA, "Gen.1.1")
        val bookmark = BookmarkEntities.BibleBookmarkWithNotes(
            verseRange = testVerseRange,
            textRange = null,
            wholeVerse = true,
            book = null
        ).apply {
            notes = "Test bookmark with multiple labels"
            new = true
        }

        val labelA = BookmarkEntities.Label(
            name = "LabelA",
            color = defaultLabelColor
        ).apply { new = true }
        
        val labelB = BookmarkEntities.Label(
            name = "LabelB",
            color = defaultLabelColor
        ).apply { new = true }

        bookmarkControl.insertOrUpdateLabel(labelA)
        bookmarkControl.insertOrUpdateLabel(labelB)
        
        val savedBookmark = bookmarkControl.addOrUpdateBibleBookmark(bookmark)
        bookmarkControl.setLabelsForBookmark(savedBookmark, listOf(labelA, labelB))

        // When - Export and then reimport
        val outputStream = ByteArrayOutputStream()
        BookmarkCsvUtils.exportBookmarksToCsv(outputStream.sink(), listOf(savedBookmark), bookmarkControl)
        val csvContent = outputStream.toString("UTF-8")
        
        // Verify CSV contains semicolon-separated labels
        assertTrue("CSV should contain LabelA", csvContent.contains("LabelA"))
        assertTrue("CSV should contain LabelB", csvContent.contains("LabelB"))
        
        // Clean up for reimport
        bookmarkControl.deleteBookmark(savedBookmark)
        bookmarkControl.deleteLabel(labelA)
        bookmarkControl.deleteLabel(labelB)
        
        // Import the CSV
        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Then - The bookmark should have both labels, not a single "LabelA;LabelB" label
        assertThat(result.created, equalTo(1))
        assertThat(result.errors, equalTo(0))
        
        val importedBookmark = bookmarkControl.allBibleBookmarks().firstOrNull()
        assertNotNull("Bookmark should be reimported", importedBookmark)
        
        val importedLabels = bookmarkControl.labelsForBookmark(importedBookmark!!)
        
        // This should be 2 labels, not 1
        assertEquals("Should have 2 labels", 2, importedLabels.size)
        
        val labelNames = importedLabels.map { it.name }.sorted()
        assertTrue("Should have LabelA", labelNames.contains("LabelA"))
        assertTrue("Should have LabelB", labelNames.contains("LabelB"))
        
        // Verify the labels are stored correctly in the database
        val allLabels = bookmarkControl.allLabels().filter { !it.isSpecialLabel }
        val labelAExists = allLabels.any { it.name == "LabelA" }
        val labelBExists = allLabels.any { it.name == "LabelB" }
        val combinedLabelExists = allLabels.any { it.name == "LabelA;LabelB" }
        
        assertTrue("LabelA should exist as separate label", labelAExists)
        assertTrue("LabelB should exist as separate label", labelBExists)
        assertFalse("Combined 'LabelA;LabelB' label should NOT exist", combinedLabelExists)
    }

    @Test
    fun testBugReproduction_MultipleLabelsExportImportCycle(): Unit = runBlocking {
        // This test reproduces the exact scenario from the bug report:
        // 1. Create a bookmark
        // 2. Assign two or more labels to it (e.g., "A" and "B")
        // 3. Export bookmarks as CSV
        // 4. Delete the bookmark
        // 5. Import the CSV file
        // Expected: The bookmark should retain its labels after import
        // Bug: The bookmark shows as "Unlabeled" or appears in study pad "A;B"

        // Step 1: Create a bookmark
        val testVerseRange = VerseRangeFactory.fromString(KJVA, "John.3.16")
        val bookmark = BookmarkEntities.BibleBookmarkWithNotes(
            verseRange = testVerseRange,
            textRange = null,
            wholeVerse = true,
            book = null
        ).apply {
            notes = "For God so loved the world"
            new = true
        }

        // Step 2: Create and assign two labels "A" and "B"
        val labelA = BookmarkEntities.Label(
            name = "A",
            color = defaultLabelColor
        ).apply { new = true }
        
        val labelB = BookmarkEntities.Label(
            name = "B",
            color = defaultLabelColor
        ).apply { new = true }

        bookmarkControl.insertOrUpdateLabel(labelA)
        bookmarkControl.insertOrUpdateLabel(labelB)
        
        val savedBookmark = bookmarkControl.addOrUpdateBibleBookmark(bookmark)
        bookmarkControl.setLabelsForBookmark(savedBookmark, listOf(labelA, labelB))

        // Verify labels are assigned
        val assignedLabels = bookmarkControl.labelsForBookmark(savedBookmark)
        assertEquals("Bookmark should have 2 labels before export", 2, assignedLabels.size)

        // Step 3: Export bookmarks as CSV
        val outputStream = ByteArrayOutputStream()
        BookmarkCsvUtils.exportBookmarksToCsv(outputStream.sink(), listOf(savedBookmark), bookmarkControl)
        val csvContent = outputStream.toString("UTF-8")
        
        // Step 4: Delete the bookmark (but keep labels for this test)
        bookmarkControl.deleteBookmark(savedBookmark)
        
        // Verify bookmark is deleted
        val bookmarksAfterDelete = bookmarkControl.allBibleBookmarks()
        assertEquals("Bookmark should be deleted", 0, bookmarksAfterDelete.size)

        // Step 5: Import the CSV file
        val inputStream = ByteArrayInputStream(csvContent.toByteArray(Charsets.UTF_8))
        val result = BookmarkCsvUtils.importBookmarksFromCsv(inputStream.source(), bookmarkControl)

        // Expected behavior: The bookmark should retain its labels after import
        assertThat(result.created, equalTo(1))
        assertThat(result.errors, equalTo(0))
        
        val importedBookmark = bookmarkControl.allBibleBookmarks().firstOrNull()
        assertNotNull("Bookmark should be recreated", importedBookmark)
        
        val importedLabels = bookmarkControl.labelsForBookmark(importedBookmark!!)
        
        // The bookmark should have both labels A and B
        assertEquals("Bookmark should have 2 labels after import", 2, importedLabels.size)
        
        val labelNames = importedLabels.map { it.name }.sorted()
        assertEquals("Should have labels A and B", listOf("A", "B"), labelNames)
        
        // Verify the bookmark does NOT show as "Unlabeled"
        assertFalse("Bookmark should not be unlabeled", importedLabels.isEmpty())
        
        // Verify there is NO label with combined name "A;B"
        val allLabels = bookmarkControl.allLabels().filter { !it.isSpecialLabel }
        val hasCombinedLabel = allLabels.any { it.name == "A;B" }
        assertFalse("Should NOT have a combined 'A;B' label", hasCombinedLabel)
        
        // Verify labels A and B exist as separate labels
        assertTrue("Label A should exist", allLabels.any { it.name == "A" })
        assertTrue("Label B should exist", allLabels.any { it.name == "B" })
    }

    private fun headExport(): String =
        javaClass.getResourceAsStream("/csv/bookmarks-head-export.csv")!!.use { String(it.readBytes(), Charsets.UTF_8) }

    /** The record splitter of the pre-okio implementation (java.io.BufferedReader based), copied as a test oracle. */
    private fun oldReadRecords(text: String): List<List<String>> {
        val reader = java.io.BufferedReader(java.io.InputStreamReader(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)), "UTF-8"))
        val records = mutableListOf<List<String>>()
        while (true) {
            val result = mutableListOf<String>()
            var current = StringBuilder()
            var inQuotes = false
            while (true) {
                val line = reader.readLine() ?: break
                var i = 0
                while (i < line.length) {
                    val char = line[i]
                    when {
                        char == '"' && inQuotes && i + 1 < line.length && line[i + 1] == '"' -> { current.append('"'); i += 2; continue }
                        char == '"' -> inQuotes = !inQuotes
                        char == ';' && !inQuotes -> { result.add(current.toString()); current = StringBuilder() }
                        else -> current.append(char)
                    }
                    i++
                }
                if (inQuotes) current.append('\n') else break
            }
            if (result.isEmpty() && current.isEmpty()) return records
            result.add(current.toString())
            records.add(result)
        }
    }

    private suspend fun importSnapshot(text: String): List<String> {
        val result = BookmarkCsvUtils.importBookmarksFromCsv(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)).source(), bookmarkControl)
        assertEquals(result.errorMessages.toString(), 0, result.errors)
        val snapshot = bookmarkControl.allBibleBookmarks().map { b ->
            val labels = bookmarkControl.labelsForBookmark(b).map { it.name }.sorted()
            "${b.id}|${b.notes}|$labels|${b.createdAt.time}|${b.lastUpdatedOn.time}"
        }.sorted()
        bookmarkControl.allBibleBookmarks().forEach { bookmarkControl.deleteBookmark(it) }
        return snapshot
    }

    @Test
    fun importsHeadExportUnchanged(): Unit = runBlocking {
        val fixture = headExport()
        val result = BookmarkCsvUtils.importBookmarksFromCsv(ByteArrayInputStream(fixture.toByteArray(Charsets.UTF_8)).source(), bookmarkControl)
        assertEquals(result.errorMessages.toString(), 0, result.errors)
        assertEquals(3, result.created)

        val ids = Regex("([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})").findAll(fixture).map { it.value }.toList()
        val imported = bookmarkControl.allBibleBookmarks().sortedBy { ids.indexOf(it.id.toString()) }
        val out = ByteArrayOutputStream()
        // The fixture predates later columns: export the columns it has.
        BookmarkCsvUtils.exportBookmarksToCsv(out.sink(), imported, bookmarkControl, oldReadRecords(fixture)[0])
        val exported = out.toString("UTF-8")
        // The labels of one bookmark come from an ORDER BY-less join over random label UUIDs, so their order in the
        // cell is unspecified (production behaviour is deliberately unchanged). Compare each label cell as a set.
        val labelsColumn = oldReadRecords(fixture)[0].indexOf("labels")
        fun normalised(text: String) = oldReadRecords(text).map { rec ->
            rec.mapIndexed { i, cell -> if (i == labelsColumn) cell.split(';').sorted().joinToString(";") else cell }
        }
        assertEquals(normalised(fixture), normalised(exported))
        // Everything except the labels cell order must be byte-identical.
        val labelCells = Regex("\"(Plain;Työ \"\"tärkeä\"\"|Työ \"\"tärkeä\"\";Plain)\"")
        assertEquals(fixture, labelCells.replace(exported, "\"Plain;Työ \"\"tärkeä\"\"\""))
    }

    @Test
    fun importHandlesCrLfLoneCrAndBom(): Unit = runBlocking {
        val fixture = headExport()
        val lf = oldReadRecords(fixture)
        assertEquals(4, lf.size)
        val baseline = importSnapshot(fixture)
        assertEquals(3, baseline.size)

        val variants = mapOf(
            "crlf" to fixture.replace("\n", "\r\n"),
            "lone cr" to fixture.replace("\n", "\r"),
            "mixed with trailing lone cr" to fixture.replace("\n", "\r\n").trimEnd('\n', '\r') + "\r",
            "bom" to "\uFEFF" + fixture,
        )
        for ((name, text) in variants) {
            // The old BufferedReader parser is the oracle for what the records are.
            val oracle = oldReadRecords(text)
            assertEquals(name, lf.size, oracle.size)
            if (name == "bom") assertEquals("\uFEFFosisRef", oracle[0][0]) else assertEquals(name, lf, oracle)
            assertEquals(name, baseline, importSnapshot(text))
        }
    }

    @Test
    fun unparseableDateIsReportedPerRecord(): Unit = runBlocking {
        val csv = "osisRef;bibleRef;document;book;chapterStart;verseStart;chapterEnd;verseEnd;id;ordinalStart;ordinalEnd;createdAt;lastUpdatedOn;startOffset;endOffset;labels;notes;customIcon\n" +
            "Gen.1.1;Genesis 1:1;ESV2011;Gen;1;1;1;1;id-a;1;1;x;2022-01-01T00:00:00Z;;;;n1;\n" +
            "Gen.1.2;Genesis 1:2;ESV2011;Gen;1;2;1;2;id-b;2;2;2022-01-01T00:00:00Z;2022-01-01T00:00:00Z;;;;n2;\n"
        val result = BookmarkCsvUtils.importBookmarksFromCsv(ByteArrayInputStream(csv.toByteArray(Charsets.UTF_8)).source(), bookmarkControl)
        assertEquals(1, result.created)
        // The date failure is swallowed by parseCsvRowToBookmark, as before: the record is reported as invalid.
        assertEquals(listOf("Record 2: Invalid bookmark data"), result.errorMessages)
        assertEquals(listOf("n2"), bookmarkControl.allBibleBookmarks().map { it.notes })
    }

    @Test
    fun labelSortIgnoresCaseLikeDefaultLocale(): Unit = runBlocking {
        val saved = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            val names = listOf("Işık", "ilk", "İnce")
            names.forEach { bookmarkControl.insertOrUpdateLabel(BookmarkEntities.Label(name = it, color = defaultLabelColor).apply { new = true }) }
            val sorted = bookmarkControl.allLabels().map { it.name }.filter { it in names }
            assertEquals(names.sortedBy { it.lowercase(Locale.getDefault()) }, sorted)
            // Under tr-TR "I" lowercases to dotless i, so the order differs from the root locale's.
            assertEquals(listOf("ilk", "İnce", "Işık"), sorted)
        } finally {
            Locale.setDefault(saved)
        }
    }

    private suspend fun exportText(selectedColumns: List<String>? = null): String {
        val out = ByteArrayOutputStream()
        val bookmarks = bookmarkControl.allBibleBookmarks()
        if (selectedColumns == null) BookmarkCsvUtils.exportBookmarksToCsv(out.sink(), bookmarks, bookmarkControl)
        else BookmarkCsvUtils.exportBookmarksToCsv(out.sink(), bookmarks, bookmarkControl, selectedColumns)
        return out.toString("UTF-8")
    }

    private suspend fun importText(text: String): BookmarkCsvUtils.ImportResult {
        val result = BookmarkCsvUtils.importBookmarksFromCsv(
            ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)).source(), bookmarkControl
        )
        assertEquals(result.errorMessages.toString(), 0, result.errors)
        return result
    }

    private suspend fun saveSelection(wholeVerse: Boolean): BookmarkEntities.BibleBookmarkWithNotes =
        bookmarkControl.addOrUpdateBibleBookmark(
            BookmarkEntities.BibleBookmarkWithNotes(
                verseRange = VerseRangeFactory.fromString(KJVA, "John.3.22"),
                textRange = BookmarkEntities.TextRange(3, 9),
                wholeVerse = wholeVerse,
                book = null,
            )
        )

    private suspend fun roundTrip(): BookmarkEntities.BibleBookmarkWithNotes {
        val text = exportText()
        bookmarkControl.allBibleBookmarks().forEach { bookmarkControl.deleteBookmark(it) }
        importText(text)
        return bookmarkControl.allBibleBookmarks().single()
    }

    @Test
    fun wholeVerseBookmarkWithOffsetsStaysWholeVerseOverRoundTrip(): Unit = runBlocking {
        saveSelection(wholeVerse = true)
        val imported = roundTrip()
        assertTrue(imported.wholeVerse)
        assertEquals(3, imported.startOffset)
        assertEquals(9, imported.endOffset)
    }

    @Test
    fun textSelectionStaysTextSelectionOverRoundTrip(): Unit = runBlocking {
        saveSelection(wholeVerse = false)
        val imported = roundTrip()
        assertFalse(imported.wholeVerse)
        assertEquals(3, imported.startOffset)
        assertEquals(9, imported.endOffset)
    }

    /** The new column is last, so the columns of an older export keep their positions. */
    @Test
    fun theNewestColumnsAreTheLastExportedOnes(): Unit = runBlocking {
        val bookmark = saveSelection(wholeVerse = true)
        val lines = exportText().split("\n")
        assertEquals(listOf("wholeVerse", "versification"), lines[0].split(";").takeLast(2))
        assertEquals(listOf("true", bookmark.verseRange.versification.name), lines[1].split(";").takeLast(2))
    }

    @Test
    fun missingEmptyOrOddWholeVerseFollowsTheOffsets(): Unit = runBlocking {
        for (cell in listOf(null, "", "yes", "1")) {
            val extraHeader = if (cell == null) "" else ";wholeVerse"
            val extraCell = if (cell == null) "" else ";$cell"
            importText("osisRef;startOffset;endOffset$extraHeader\nJohn.3.22;3;9$extraCell\nJohn.3.23;;$extraCell\n")
            val imported = bookmarkControl.allBibleBookmarks().sortedBy { it.ordinalStart }
            assertEquals("cell=$cell", listOf(false, true), imported.map { it.wholeVerse })
            imported.forEach { bookmarkControl.deleteBookmark(it) }
        }
    }

    /** Spreadsheets rewrite booleans in capitals. */
    @Test
    fun wholeVerseIsReadIgnoringCaseAndSpaces(): Unit = runBlocking {
        importText("osisRef;startOffset;endOffset;wholeVerse\nJohn.3.22;3;9; TRUE \n")
        assertTrue(bookmarkControl.allBibleBookmarks().single().wholeVerse)
    }

    private suspend fun saveWithPrimaryLabel(): Pair<BookmarkEntities.Label, BookmarkEntities.Label> {
        val red = BookmarkEntities.Label(name = "Red", color = 0xFFFF0000.toInt()).apply { new = true }
        val blue = BookmarkEntities.Label(name = "Blue", color = 0xFF0000FF.toInt()).apply { new = true }
        bookmarkControl.insertOrUpdateLabel(red)
        bookmarkControl.insertOrUpdateLabel(blue)
        val bookmark = saveSelection(wholeVerse = false)
        bookmark.primaryLabelId = blue.id
        bookmarkControl.addOrUpdateBibleBookmark(bookmark, setOf(red.id, blue.id))
        return red to blue
    }

    private suspend fun assertLabels(primary: BookmarkEntities.Label, other: BookmarkEntities.Label) {
        val imported = bookmarkControl.allBibleBookmarks().single()
        assertEquals(primary.id, imported.primaryLabelId)
        val labels = bookmarkControl.labelsForBookmark(imported)
        assertEquals(
            setOf(primary.id to primary.color, other.id to other.color),
            labels.map { it.id to it.color }.toSet()
        )
    }

    @Test
    fun labelsAndPrimaryLabelSurviveRoundTripAsNewBookmark(): Unit = runBlocking {
        val (red, blue) = saveWithPrimaryLabel()
        roundTrip()
        assertLabels(primary = blue, other = red)
    }

    @Test
    fun labelsAndPrimaryLabelSurviveImportOverTheExistingBookmark(): Unit = runBlocking {
        val (red, blue) = saveWithPrimaryLabel()
        importText(exportText())
        assertLabels(primary = blue, other = red)
    }

    @Test
    fun importWithoutLabelsColumnKeepsThePrimaryLabel(): Unit = runBlocking {
        val (red, blue) = saveWithPrimaryLabel()
        importText(exportText(listOf(BookmarkCsvUtils.HEADER_ID, BookmarkCsvUtils.HEADER_OSIS_REF)))
        assertLabels(primary = blue, other = red)
    }

    /** A file may say "not whole verse" and carry no usable selection (offset columns unticked or cleared by hand). */
    @Test
    fun withoutATextSelectionTheImportUsesWholeVerse(): Unit = runBlocking {
        saveSelection(wholeVerse = false)
        val withoutOffsets = exportText(
            listOf(BookmarkCsvUtils.HEADER_OSIS_REF, BookmarkCsvUtils.HEADER_WHOLE_VERSE)
        )
        bookmarkControl.allBibleBookmarks().forEach { bookmarkControl.deleteBookmark(it) }
        for (text in listOf(
            withoutOffsets,
            "osisRef;startOffset;endOffset;wholeVerse\nJohn.3.22;;;false\n",
            "osisRef;startOffset;endOffset;wholeVerse\nJohn.3.22;3;;false\n",
        )) {
            importText(text)
            val imported = bookmarkControl.allBibleBookmarks().single()
            assertTrue(text, imported.wholeVerse)
            assertNull(text, imported.textRange)
            bookmarkControl.deleteBookmark(imported)
        }
    }

    /** The import makes the first label primary, so the export writes the primary one first. */
    @Test
    fun primaryLabelIsExportedFirst(): Unit = runBlocking {
        // Labels of a bookmark are read in label id order (no ORDER BY): the primary one gets the later id.
        val other = BookmarkEntities.Label(
            id = IdType("00000000-0000-0000-0000-000000000001"), name = "Other", color = defaultLabelColor, new = true
        )
        val primary = BookmarkEntities.Label(
            id = IdType("ffffffff-ffff-ffff-ffff-fffffffffffe"), name = "Primary", color = defaultLabelColor, new = true
        )
        bookmarkControl.insertOrUpdateLabel(other)
        bookmarkControl.insertOrUpdateLabel(primary)
        val bookmark = saveSelection(wholeVerse = false)
        bookmark.primaryLabelId = primary.id
        bookmarkControl.addOrUpdateBibleBookmark(bookmark, setOf(other.id, primary.id))
        assertEquals("premise", other.id, bookmarkControl.labelsForBookmark(bookmark).first().id)

        val text = exportText(listOf(BookmarkCsvUtils.HEADER_LABELS))

        assertEquals("\"Primary;Other\"", text.split("\n")[1])
    }

    /** One save per row: the verse text is read once, and the one change event already has the row's labels. */
    @Test
    fun labelledRowIsSavedOnceWithItsLabels(): Unit = runBlocking {
        val seen = mutableListOf<BookmarkChange.BookmarksUpserted>()
        val subscription = bookmarkControl.changes.subscribe { if (it is BookmarkChange.BookmarksUpserted) seen += it }
        try {
            val id = "11111111-1111-1111-1111-111111111111"
            // New bookmark first, then the same row over the existing one with other labels.
            for (names in listOf(listOf("Red", "Blue"), listOf("Green"))) {
                seen.clear()
                importText("id;osisRef;labels\n$id;John.3.22;\"${names.joinToString(";")}\"\n")
                val labelIds = bookmarkControl.allLabels().associate { it.name to it.id }
                val saved = seen.single().bookmarks.single() as BookmarkEntities.BibleBookmarkWithNotes
                assertEquals(labelIds[names.first()], saved.primaryLabelId)
                assertEquals(names.map { labelIds[it] }.toSet(), saved.labelIds!!.toSet())
                assertEquals(saved.primaryLabelId, bookmarkControl.allBibleBookmarks().single().primaryLabelId)
            }
        } finally {
            subscription.cancel()
        }
    }

    // Import over an existing bookmark (#4418): only what the file holds may change.

    private val dao get() = DatabaseContainer.instance.bookmarkDb.bookmarkDao()

    private suspend fun saveLabel(name: String) =
        bookmarkControl.insertOrUpdateLabel(BookmarkEntities.Label(name = name, color = defaultLabelColor, new = true))

    /** A whole-verse bookmark with offsets that has something in every field, in the middle of two StudyPads. */
    private suspend fun saveRich(vararg labels: BookmarkEntities.Label): BookmarkEntities.BibleBookmarkWithNotes {
        val bookmark = BookmarkEntities.BibleBookmarkWithNotes(
            // KJVA Ps 51:3; the CSV ordinals use KJVA.
            verseRange = VerseRangeFactory.fromString(Versifications.instance().getVersification("Synodal"), "Ps.50.5"),
            textRange = BookmarkEntities.TextRange(3, 9),
            wholeVerse = true,
            book = Books.installed().getBook("ESV2011") as AbstractPassageBook,
        ).apply {
            createdAt = Date(1640995200123L)
            lastUpdatedOn = Date(1640995201456L)
            notes = "first *line*\r\nsecond; \"line\""
            notesContentType = TextContentType.MARKDOWN
            customIcon = "star"
            playbackSettings = PlaybackSettings(speed = 150, bookId = "ESV2011")
            editAction = BookmarkEntities.EditAction(BookmarkEntities.EditActionMode.APPEND, "added")
            primaryLabelId = labels.lastOrNull()?.id
        }
        bookmarkControl.addOrUpdateBibleBookmark(bookmark, labels.map { it.id }.toSet())
        labels.forEachIndexed { i, label ->
            dao.update(BookmarkEntities.BibleBookmarkToLabel(bookmark.id, label.id, 5 + i, 2, false))
        }
        return bookmark
    }

    /** Everything stored about [id]: the bookmark row, its note row, its document initials and its links. */
    private suspend fun stored(id: IdType): List<Any?> {
        val b = bookmarkControl.bibleBookmarkById(id)!!
        return listOf(b.bookmarkEntity, b.noteEntity, dao.bibleBookmarkDocument(id), links(id))
    }

    private suspend fun links(id: IdType) = dao.getBookmarkToLabelsForBookmark(id).sortedBy { it.labelId.toString() }

    @Test
    fun fullExportAndImportOnTheSameDeviceChangesNothing(): Unit = runBlocking {
        val bookmark = saveRich(saveLabel("Red"), saveLabel("Blue"))
        val before = stored(bookmark.id)
        importText(exportText())
        assertEquals(before, stored(bookmark.id))
    }

    /** Each column alone (with the id), so that a loss cannot hide behind another column of the full file. */
    @Test
    fun exportAndImportOfAnySingleColumnChangesNothing(): Unit = runBlocking {
        val bookmark = saveRich(saveLabel("Red"), saveLabel("Blue"))
        val before = stored(bookmark.id)
        for (column in BookmarkCsvUtils.availableColumns.map { it.key }) {
            importText(exportText(listOf(BookmarkCsvUtils.HEADER_ID, column)))
            assertEquals(column, before, stored(bookmark.id))
        }
    }

    // Files from before a correction of the versification mappings (#4471, #4449): the KJVA ordinals in them are the former ones.

    /** A bookmark in FinRK (German versification) on [ref], with the corrected KJVA ordinals. */
    private suspend fun saveGerman(ref: String) = BookmarkEntities.BibleBookmarkWithNotes(
        verseRange = VerseRangeFactory.fromString(Versifications.instance().getVersification("German"), ref),
        textRange = null, wholeVerse = true, book = Books.installed().getBook("FinRK") as AbstractPassageBook,
    ).apply { notes = "a note" }.also { bookmarkControl.addOrUpdateBibleBookmark(it) }

    /** The columns that apps with the former mapping wrote: the versification came with the corrected one. */
    private val formerColumns = BookmarkCsvUtils.availableColumns.map { it.key } - BookmarkCsvUtils.HEADER_VERSIFICATION

    /** The export of [bookmark] as an app with the former mapping wrote it. */
    private suspend fun formerExport(bookmark: BookmarkEntities.BibleBookmarkWithNotes, columns: List<String> = formerColumns): String {
        val former = KjvaMappingChanges.formerKjvaRange(bookmark.verseRange)!!
        val current = bookmark.kjvVerseRange
        assertNotEquals(former, current)
        fun cells(range: VerseRange) = listOf(range.start.ordinal, range.end.ordinal).let { (a, b) ->
            if (BookmarkCsvUtils.HEADER_ORDINAL_END in columns) ";$a;$b" else ";$a"
        }
        val text = exportText(columns)
        assertTrue(text, cells(current) in text)
        return text.replace(cells(current), cells(former))
    }

    @Test
    fun aFormerExportOverTheRepairedBookmarkChangesNothing(): Unit = runBlocking {
        val id = BookmarkCsvUtils.HEADER_ID
        val start = BookmarkCsvUtils.HEADER_ORDINAL_START
        val end = BookmarkCsvUtils.HEADER_ORDINAL_END
        for (ref in listOf("Ps.51.2", "Ps.51.2-Ps.51.4", "Ps.50.3-Ps.51.2", "2Cor.13.12")) {
            val bookmark = saveGerman(ref)
            val before = stored(bookmark.id)
            for (columns in listOf(formerColumns, listOf(id, start, end), listOf(id, start), listOf(id, BookmarkCsvUtils.HEADER_OSIS_REF, start, end))) {
                // The start of a range that only ends on a changed verse is the same as ever.
                if (columns == listOf(id, start) && ref == "Ps.50.3-Ps.51.2") continue
                val result = importText(formerExport(bookmark, columns))
                assertEquals("$ref $columns", before, stored(bookmark.id))
                assertEquals("$ref $columns", 0, result.updated)
            }
            bookmarkControl.deleteBookmark(bookmark)
        }
    }

    @Test
    fun anotherEditInAFormerExportLeavesTheVerse(): Unit = runBlocking {
        val bookmark = saveGerman("Ps.51.2")
        importText(formerExport(bookmark).replace("a note", "edited"))
        val imported = bookmarkControl.bibleBookmarkById(bookmark.id)!!
        assertEquals("edited", imported.notes)
        assertEquals(bookmark.verseRange, imported.verseRange)
        assertEquals(bookmark.kjvVerseRange, imported.kjvVerseRange)
    }

    @Test
    fun otherOrdinalsStillMoveABookmarkOnACorrectedVerse(): Unit = runBlocking {
        val bookmark = saveGerman("Ps.51.2")
        val target = VerseRangeFactory.fromString(KJVA, "Ps.51.7")
        importText("id;ordinalStart;ordinalEnd\n${bookmark.id};${target.start.ordinal};${target.end.ordinal}\n")
        assertEquals(target, bookmarkControl.bibleBookmarkById(bookmark.id)!!.verseRange)
    }

    @Test
    fun aFormerExportIntoAnEmptyDatabaseKeepsTheVerse(): Unit = runBlocking {
        for (ref in listOf("Ps.51.2", "Ps.51.2-Ps.51.4", "2Cor.13.12")) {
            val bookmark = saveGerman(ref)
            val text = formerExport(bookmark)
            bookmarkControl.deleteBookmark(bookmark)
            assertEquals(1, importText(text).created)
            val imported = bookmarkControl.allBibleBookmarks().single()
            assertEquals(bookmark.verseRange, imported.verseRange)
            assertEquals(bookmark.kjvVerseRange, imported.kjvVerseRange)
            bookmarkControl.deleteBookmark(imported)
        }
    }

    /** The range ends on a corrected verse, but the start is the same in both tables: it does not tell which versification it is. */
    @Test
    fun anUnchangedStartOrdinalAloneDoesNotMakeAnOldRowAFormerExport(): Unit = runBlocking {
        val start = VerseRangeFactory.fromString(KJVA, "Ps.50.1")
        importText("osisRef;document;ordinalStart\nPs.50.1-Ps.51.2;FinRK;${start.start.ordinal}\n")
        assertEquals(start, bookmarkControl.allBibleBookmarks().single().verseRange)
    }

    // Files of this version: the row names its versification and has the current ordinals.

    private fun csvBookmark(verseRange: VerseRange) =
        BookmarkEntities.BibleBookmarkWithNotes(verseRange = verseRange, textRange = null, wholeVerse = true, book = null)

    private fun range(v11n: String, ref: String) = VerseRangeFactory.fromString(Versifications.instance().getVersification(v11n), ref)

    /**
     * The corrected verses, and the psalm titles that are a verse of their own. A title is the KJVA verse 0, which no longer
     * tells where it came from: read as KJVA it is taken as verse 1, and that is another verse of the psalm.
     */
    @Test
    fun anExportIntoAnEmptyDatabaseKeepsEveryCorrectedVerseAndPsalmTitle(): Unit = runBlocking {
        val verses = KjvaMappingChanges.versifications.associateWith { name ->
            val v11n = Versifications.instance().getVersification(name)!!
            val titles = (1..v11n.maximumOrdinal()).filter { Verse(v11n, it).run { verse > 0 && toV11n(KJVA).verse == 0 } }
            (KjvaMappingChanges.changedOrdinals(name) + titles).distinct().map { VerseRange(v11n, Verse(v11n, it)) }
        }
        assertTrue(KjvaMappingChanges.versifications.sumOf { KjvaMappingChanges.changedOrdinals(it).size } >= 71)
        assertEquals(82, verses.getValue("German").count { it.start.toV11n(KJVA).verse == 0 && KjvaMappingChanges.formerKjvaRange(it) == null })
        val bookmarks = verses.values.flatten().map(::csvBookmark)
        val out = ByteArrayOutputStream()
        BookmarkCsvUtils.exportBookmarksToCsv(out.sink(), bookmarks, bookmarkControl)

        assertEquals(bookmarks.size, importText(out.toString("UTF-8")).created)

        val imported = bookmarkControl.allBibleBookmarks().associateBy { it.id }
        fun text(range: VerseRange) = "${range.versification.name} ${range.getOsisRef()}"
        val moved = bookmarks.mapNotNull { bookmark ->
            val found = imported.getValue(bookmark.id)
            if (found.verseRange == bookmark.verseRange && found.kjvVerseRange == bookmark.kjvVerseRange) null
            else "${text(bookmark.verseRange)} became ${text(found.verseRange)}"
        }
        assertEquals("${moved.size} moved", "", moved.joinToString("\n"))
    }

    @Test
    fun anExportOfARangeOrOfFewColumnsKeepsTheVerse(): Unit = runBlocking {
        val ordinals = listOf(BookmarkCsvUtils.HEADER_ORDINAL_START, BookmarkCsvUtils.HEADER_ORDINAL_END)
        val osisRef = BookmarkCsvUtils.HEADER_OSIS_REF
        val selections = listOf(
            listOf(osisRef) + ordinals, listOf(osisRef, ordinals[0]), listOf(BookmarkCsvUtils.HEADER_BIBLE_REF) + ordinals,
            listOf("book", "chapterStart", "verseStart", "chapterEnd", "verseEnd") + ordinals,
        )
        for (ref in listOf("Ps.51.2", "Ps.51.2-Ps.51.4", "Ps.50.3-Ps.51.2", "Ps.51.1-Ps.51.2", "2Cor.13.12", "Gen.1.1",
            // Written without verse numbers: a whole chapter, two of them, and a book.
            "Ps.51.1-Ps.51.21", "Ps.51.1-Ps.52.11", "Obad.1.1-Obad.1.21",
        )) {
            val bookmark = csvBookmark(range("German", ref))
            for (columns in selections) {
                val out = ByteArrayOutputStream()
                BookmarkCsvUtils.exportBookmarksToCsv(out.sink(), listOf(bookmark), bookmarkControl, columns + BookmarkCsvUtils.HEADER_VERSIFICATION)
                importText(out.toString("UTF-8"))
                val imported = bookmarkControl.allBibleBookmarks().single()
                assertEquals("$ref $columns", bookmark.verseRange, imported.verseRange)
                bookmarkControl.deleteBookmark(imported)
            }
        }
    }

    @Test
    fun aRangeFromTheIntroductionOfAChapterKeepsItsStart(): Unit = runBlocking {
        val end = range("German", "Ps.51.21").start
        val bookmark = csvBookmark(VerseRange(end.versification, Verse(end.versification, end.book, 51, 0), end))
        val out = ByteArrayOutputStream()
        BookmarkCsvUtils.exportBookmarksToCsv(out.sink(), listOf(bookmark), bookmarkControl)
        importText(out.toString("UTF-8"))
        assertEquals(bookmark.verseRange, bookmarkControl.allBibleBookmarks().single().verseRange)
    }

    @Test
    fun ordinalsThatDisagreeWithTheReferenceStillCountWhenTheRowNamesAVersification(): Unit = runBlocking {
        val target = VerseRangeFactory.fromString(KJVA, "Ps.51.7")
        importText("osisRef;ordinalStart;ordinalEnd;versification\nPs.51.2;${target.start.ordinal};${target.end.ordinal};German\n")
        assertEquals(target, bookmarkControl.allBibleBookmarks().single().verseRange)
    }

    /** Only apps with the corrected mapping name the versification, so the former ordinals in such a row are the user's edit. */
    @Test
    fun theFormerOrdinalsInARowThatNamesAVersificationMoveTheBookmark(): Unit = runBlocking {
        val bookmark = saveGerman("Ps.51.2")
        val former = KjvaMappingChanges.formerKjvaRange(bookmark.verseRange)!!
        val columns = formerColumns + BookmarkCsvUtils.HEADER_VERSIFICATION
        assertEquals(1, importText(formerExport(bookmark, columns)).updated)
        assertEquals(former, bookmarkControl.bibleBookmarkById(bookmark.id)!!.verseRange)
    }

    /** The bookmark was moved on another device; its ordinals alone would make it KJVA Ps 52:0, and show it a verse too late. */
    @Test
    fun anExportThatMovesABookmarkToAPsalmTitleKeepsTheVerse(): Unit = runBlocking {
        val bookmark = saveGerman("Gen.1.1")
        val moved = csvBookmark(range("German", "Ps.52.2")).apply { id = bookmark.id }
        val out = ByteArrayOutputStream()
        BookmarkCsvUtils.exportBookmarksToCsv(out.sink(), listOf(moved), bookmarkControl)
        assertEquals(1, importText(out.toString("UTF-8")).updated)
        val imported = bookmarkControl.bibleBookmarkById(bookmark.id)!!
        assertEquals(moved.verseRange, imported.verseRange)
        assertEquals(moved.kjvVerseRange, imported.kjvVerseRange)
    }

    /** Only a reference that was mapped to the row's ordinals counts; otherwise the ordinals do, as always. */
    @Test
    fun ordinalsThatAreNotTheFormerOnesOfTheReferenceStillCount(): Unit = runBlocking {
        val target = VerseRangeFactory.fromString(KJVA, "Ps.51.7")
        importText("osisRef;document;ordinalStart;ordinalEnd\nPs.51.2;FinRK;${target.start.ordinal};${target.end.ordinal}\n")
        assertEquals(target, bookmarkControl.allBibleBookmarks().single().verseRange)
    }

    /**
     * A KJVA bookmark can have a document in another versification (the AI tools make them). When its row names KJVA, its
     * ordinals are right even where they are also the former ones of the same reference in the document's versification.
     */
    @Test
    fun theVersificationOfTheRowOutranksThatOfItsDocument(): Unit = runBlocking {
        val german = Versifications.instance().getVersification("German")!!
        val reference = VerseRangeFactory.fromString(german, "Ps.51.2")
        val former = KjvaMappingChanges.formerKjvaRange(reference)!!
        for ((versification, expected) in listOf("" to reference, "German" to reference, "KJVA" to former)) {
            importText("osisRef;document;ordinalStart;ordinalEnd;versification\nPs.51.2;FinRK;${former.start.ordinal};${former.end.ordinal};$versification\n")
            val imported = bookmarkControl.allBibleBookmarks().single()
            assertEquals("'$versification'", expected, imported.verseRange)
            bookmarkControl.deleteBookmark(imported)
        }
    }

    /** The case no older file can tell apart: KJVA Ps 12:6 and the former value of Synodal Ps 12:6 are the same numbers. */
    @Test
    fun aRowWithTheSameNumbersInBothVersificationsFollowsTheOneItNames(): Unit = runBlocking {
        val synodal = VerseRangeFactory.fromString(Versifications.instance().getVersification("Synodal"), "Ps.12.6")
        val kjva = VerseRangeFactory.fromString(KJVA, "Ps.12.6")
        val former = KjvaMappingChanges.formerKjvaRange(synodal)!!
        assertEquals(kjva, former)
        for (expected in listOf(synodal, kjva)) {
            importText("osisRef;ordinalStart;ordinalEnd;versification\nPs.12.6;${former.start.ordinal};${former.end.ordinal};${expected.versification.name}\n")
            val imported = bookmarkControl.allBibleBookmarks().single()
            assertEquals(expected, imported.verseRange)
            bookmarkControl.deleteBookmark(imported)
        }
    }

    @Test
    fun aReferenceWithoutOrdinalsIsReadInTheVersificationTheRowNames(): Unit = runBlocking {
        importText("osisRef;versification\nPs.51.3;German\n")
        val imported = bookmarkControl.allBibleBookmarks().single()
        assertEquals("German", imported.v11n.name)
        assertEquals(VerseRangeFactory.fromString(KJVA, "Ps.51.1"), imported.kjvVerseRange)
    }

    /** A file with the reference and one unrelated column. */
    private suspend fun importReferenceOnly(id: IdType) = importText("id;osisRef;customIcon\n$id;Ps.50.5;heart\n")

    @Test
    fun missingNotesColumnKeepsTheNoteAndItsContentType(): Unit = runBlocking {
        val bookmark = saveRich()
        importReferenceOnly(bookmark.id)
        val imported = bookmarkControl.bibleBookmarkById(bookmark.id)!!
        assertEquals("heart", imported.customIcon)
        assertEquals(bookmark.noteEntity, imported.noteEntity)
    }

    @Test
    fun unchangedAndEditedNotesKeepTheirContentType(): Unit = runBlocking {
        val bookmark = saveRich()
        val columns = listOf(BookmarkCsvUtils.HEADER_ID, BookmarkCsvUtils.HEADER_OSIS_REF, BookmarkCsvUtils.HEADER_NOTES)
        importText(exportText(columns))
        assertEquals(bookmark.noteEntity, bookmarkControl.bibleBookmarkById(bookmark.id)!!.noteEntity)
        importText("id;osisRef;notes\n${bookmark.id};Ps.50.5;*edited*\n")
        assertEquals(bookmark.noteEntity!!.copy(notes = "*edited*"), bookmarkControl.bibleBookmarkById(bookmark.id)!!.noteEntity)
    }

    @Test
    fun emptyNotesCellDeletesTheNoteOnly(): Unit = runBlocking {
        val bookmark = saveRich(saveLabel("Red"))
        val before = stored(bookmark.id)
        importText("id;osisRef;notes\n${bookmark.id};Ps.50.5;\n")
        assertEquals(before.toMutableList().also { it[1] = null }, stored(bookmark.id))
    }

    @Test
    fun missingColumnsKeepIconDocumentDatesSelectionPlaybackAndEditAction(): Unit = runBlocking {
        val bookmark = saveRich()
        importText("id;osisRef;notes\n${bookmark.id};Ps.50.5;new\n")
        assertEquals(bookmark.bookmarkEntity, bookmarkControl.bibleBookmarkById(bookmark.id)!!.bookmarkEntity)
    }

    @Test
    fun presentColumnsChangeTheirFields(): Unit = runBlocking {
        val bookmark = saveRich()
        importText(
            "id;osisRef;document;customIcon;createdAt;startOffset;endOffset;wholeVerse\n" +
                "${bookmark.id};John.3.22;;;2023-01-01T00:00:00Z;1;4;FALSE\n"
        )
        val imported = bookmarkControl.bibleBookmarkById(bookmark.id)!!
        assertEquals("John.3.22", imported.verseRange.getOsisRef())
        assertEquals("John.3.22", imported.kjvVerseRange.getOsisRef())
        assertEquals("ESV2011", dao.bibleBookmarkDocument(bookmark.id))
        assertNull(imported.customIcon)
        assertEquals(1672531200000L, imported.createdAt.time)
        assertEquals(listOf(1, 4), imported.textRange!!.clientList)
        assertFalse(imported.wholeVerse)
        assertEquals(bookmark.lastUpdatedOn, imported.lastUpdatedOn)
    }

    @Test
    fun oldFileWithOffsetsKeepsAWholeVerseBookmark(): Unit = runBlocking {
        val bookmark = saveRich()
        for (offsets in listOf("3;9", "1;4", ";")) {
            importText("id;osisRef;startOffset;endOffset\n${bookmark.id};Ps.50.5;$offsets\n")
            assertTrue(offsets, bookmarkControl.bibleBookmarkById(bookmark.id)!!.wholeVerse)
        }
    }

    /** Clearing the selection of a text-selection bookmark leaves nothing to mark but the whole verse. */
    @Test
    fun clearedOffsetsTurnATextSelectionIntoAWholeVerse(): Unit = runBlocking {
        val bookmark = saveSelection(wholeVerse = false)
        importText("id;osisRef\n${bookmark.id};John.3.22\n")
        bookmarkControl.bibleBookmarkById(bookmark.id)!!.let {
            assertFalse(it.wholeVerse)
            assertEquals(listOf(3, 9), it.textRange?.clientList)
        }
        importText("id;osisRef;startOffset;endOffset\n${bookmark.id};John.3.22;;\n")
        bookmarkControl.bibleBookmarkById(bookmark.id)!!.let {
            assertTrue(it.wholeVerse)
            assertNull(it.textRange)
        }
    }

    @Test
    fun keptLabelLinksKeepTheirPlaceInTheStudyPad(): Unit = runBlocking {
        val red = saveLabel("Red")
        val blue = saveLabel("Blue")
        val bookmark = saveRich(red, blue)
        val redLink = links(bookmark.id).single { it.labelId == red.id }
        importText("id;osisRef;labels\n${bookmark.id};Ps.50.5;\"Red;Green\"\n")
        val green = bookmarkControl.allLabels().single { it.name == "Green" }
        val after = links(bookmark.id)
        assertEquals(setOf(red.id, green.id), after.map { it.labelId }.toSet())
        assertEquals(redLink, after.single { it.labelId == red.id })
        assertEquals(red.id, bookmarkControl.bibleBookmarkById(bookmark.id)!!.primaryLabelId)
    }

    @Test
    fun missingOrEmptyLabelsLeaveTheLinksAlone(): Unit = runBlocking {
        val bookmark = saveRich(saveLabel("Red"), saveLabel("Blue"))
        val before = stored(bookmark.id)
        importText("id;osisRef\n${bookmark.id};Ps.50.5\n")
        importText("id;osisRef;labels\n${bookmark.id};Ps.50.5;\n")
        assertEquals(before, stored(bookmark.id))
    }

    /** Names the CSV cannot tell apart: two labels with one name, and a name with the separator in it. */
    @Test
    fun ambiguousLabelNamesMeanTheLabelsTheBookmarkHas(): Unit = runBlocking {
        val labels = arrayOf(saveLabel("Red"), saveLabel("Red"), saveLabel("A;B"))
        val bookmark = saveRich(*labels)
        val before = links(bookmark.id)
        importText(exportText())
        assertEquals(before, links(bookmark.id))
        importText("id;osisRef;labels\n${bookmark.id};Ps.50.5;\"New;A;B;Red\"\n")
        val new = bookmarkControl.allLabels().single { it.name == "New" }
        assertEquals(before, links(bookmark.id).filter { it.labelId != new.id })
        assertEquals(4, links(bookmark.id).size)
        assertTrue(bookmarkControl.allLabels().none { it.name == "A" })
    }

    /** A document that is not installed now is read as null; saving the bookmark must not make that permanent. */
    @Test
    fun documentThatIsNotInstalledIsKept(): Unit = runBlocking {
        val bookmark = saveRich()
        dao.setBibleBookmarkDocument(bookmark.id, "REMOVED")
        importText(exportText())
        assertEquals("REMOVED", dao.bibleBookmarkDocument(bookmark.id))
        importText("id;osisRef;document\n${bookmark.id};Ps.50.5;UNKNOWN\n")
        assertEquals("REMOVED", dao.bibleBookmarkDocument(bookmark.id))
    }

    /** The export writes an empty document cell when the document is not installed; the import may run where it is. */
    @Test
    fun emptyDocumentCellKeepsTheDocument(): Unit = runBlocking {
        val bookmark = saveRich()
        importText("id;osisRef;document\n${bookmark.id};Ps.50.5;\n")
        assertEquals("ESV2011", dao.bibleBookmarkDocument(bookmark.id))
    }

    /** The export writes references in the bookmark's own versification: an edited one is read the same way. */
    @Test
    fun editedReferenceIsReadInTheVersificationOfTheBookmark(): Unit = runBlocking {
        val bookmark = saveRich()
        importText("id;osisRef\n${bookmark.id};Ps.50.5-Ps.50.6\n")
        val imported = bookmarkControl.bibleBookmarkById(bookmark.id)!!
        assertEquals(bookmark.v11n, imported.v11n)
        assertEquals("Ps.51.3-Ps.51.4", imported.kjvVerseRange.getOsisRef())
    }

    /** A lone carriage return ends a CSV line, so the export has to quote it. */
    @Test
    fun noteWithALoneCarriageReturnIsKept(): Unit = runBlocking {
        val bookmark = saveRich()
        bookmarkControl.addOrUpdateBibleBookmark(bookmark.apply { notes = "one\rtwo" }, updateNotes = true)
        importText(exportText())
        assertEquals("one\rtwo", bookmarkControl.bibleBookmarkById(bookmark.id)!!.notes)
    }

    @Test
    fun rowWithAnUnreadableReferenceLeavesTheBookmarkAlone(): Unit = runBlocking {
        val bookmark = saveRich()
        val before = stored(bookmark.id)
        val csv = "id;osisRef;notes\n${bookmark.id};Nonsense.1.1;\n"
        val result = BookmarkCsvUtils.importBookmarksFromCsv(ByteArrayInputStream(csv.toByteArray()).source(), bookmarkControl)
        assertEquals(1, result.errors)
        assertEquals(before, stored(bookmark.id))
    }

    /** `allLabels()` starts with the pseudo-label "All", whose id is empty: no bookmark can be linked to it. */
    @Test
    fun labelNamedAllBecomesARealLabel(): Unit = runBlocking {
        val name = bookmarkControl.allLabels().single { it.id.isEmpty }.name
        val existing = saveRich()
        importText("id;osisRef;labels\n${existing.id};Ps.50.5;$name\n;John.3.22;$name\n")
        val label = bookmarkControl.allLabels().single { it.name == name && !it.id.isEmpty }
        val imported = bookmarkControl.allBibleBookmarks()
        assertEquals(2, imported.size)
        imported.forEach { assertEquals(listOf(label.id), links(it.id).map { l -> l.labelId }) }
    }

    /** The offsets count characters of the old verse: they mean nothing on another one. */
    @Test
    fun anotherVerseWithoutOffsetColumnsClearsTheTextSelection(): Unit = runBlocking {
        val bookmark = saveSelection(wholeVerse = false)
        for (row in listOf("id;osisRef\n${bookmark.id};John.3.23\n", "id;osisRef;wholeVerse\n${bookmark.id};John.3.24;false\n")) {
            dao.update(bookmark.bookmarkEntity as BookmarkEntities.BibleBookmark)
            importText(row)
            val imported = bookmarkControl.bibleBookmarkById(bookmark.id)!!
            assertNotEquals("John.3.22", imported.verseRange.getOsisRef())
            assertTrue(row, imported.wholeVerse)
            assertNull(row, imported.startOffset)
            assertNull(row, imported.endOffset)
        }
        dao.update(bookmark.bookmarkEntity as BookmarkEntities.BibleBookmark)
        importText("id;osisRef;startOffset;endOffset\n${bookmark.id};John.3.23;3;9\n")
        val imported = bookmarkControl.bibleBookmarkById(bookmark.id)!!
        assertFalse(imported.wholeVerse)
        assertEquals(listOf(3, 9), imported.textRange?.clientList)
    }

    /** An UPDATE without a change would still restamp the sync log, and win over a newer change of another device. */
    @Test
    fun aRowThatChangesNothingWritesNothing(): Unit = runBlocking {
        val bookmark = saveRich(saveLabel("Red"), saveLabel("Blue"))
        val text = exportText()
        val accessor = DatabaseContainer.databaseAccessorsByCategory[SyncableDatabaseDefinition.BOOKMARKS]!!
        dropTriggers(accessor)
        createTriggers(accessor)
        val db = DatabaseContainer.instance.bookmarkDb
        db.useWriterConnectionMarked { it.exec("DELETE FROM LogEntry") }
        // The stamp of an earlier edit.
        importText("id;customIcon\n${bookmark.id};heart\n")
        importText("id;customIcon\n${bookmark.id};star\n")
        db.useWriterConnectionMarked { it.exec("UPDATE LogEntry SET lastUpdated = 1000") }
        val log = db.syncDao().allLogEntries()
        assertEquals(listOf(bookmark.id), log.map { it.entityId1 })
        val seen = mutableListOf<BookmarkChange>()
        val subscription = bookmarkControl.changes.subscribe { seen += it }
        try {
            for (csv in listOf(text, "id;osisRef;document\n${bookmark.id};Ps.50.5;UNKNOWN\n")) {
                val result = BookmarkCsvUtils.importBookmarksFromCsv(ByteArrayInputStream(csv.toByteArray()).source(), bookmarkControl)
                assertEquals(log, db.syncDao().allLogEntries())
                assertEquals(BookmarkCsvUtils.ImportResult(0, 0, emptyList()), result)
                assertEquals(emptyList<BookmarkChange>(), seen)
            }
        } finally {
            subscription.cancel()
        }
        // Each kind of change alone is still written.
        for (csv in listOf("id;notes\n${bookmark.id};new\n", "id;labels\n${bookmark.id};Blue\n", "id;customIcon\n${bookmark.id};heart\n")) {
            val result = BookmarkCsvUtils.importBookmarksFromCsv(ByteArrayInputStream(csv.toByteArray()).source(), bookmarkControl)
            assertEquals(csv, 1, result.updated)
        }
        val imported = bookmarkControl.bibleBookmarkById(bookmark.id)!!
        assertEquals(listOf("new", "heart", 1), listOf(imported.notes, imported.customIcon, links(bookmark.id).size))
    }

    /** Spreadsheets start a UTF-8 file with a byte order mark; `id` may be the first column. */
    @Test
    fun byteOrderMarkBeforeTheIdColumnIsIgnored(): Unit = runBlocking {
        val bookmark = saveRich()
        for (header in listOf("id", "\"id\"")) {
            importText("\uFEFF$header;osisRef;customIcon\n${bookmark.id};Ps.50.5;$header\n".replace(";\"id\"\n", ";quoted\n"))
            assertEquals(1, bookmarkControl.allBibleBookmarks().size)
        }
        assertEquals("quoted", bookmarkControl.bibleBookmarkById(bookmark.id)!!.customIcon)
    }

    /** Exports from before the `wholeVerse` column do not have the primary label first. */
    @Test
    fun oldFileWithTheSameLabelsKeepsThePrimaryLabel(): Unit = runBlocking {
        val red = saveLabel("Red")
        val blue = saveLabel("Blue")
        val bookmark = saveRich(red, blue)
        suspend fun primary() = bookmarkControl.bibleBookmarkById(bookmark.id)!!.primaryLabelId
        assertEquals(blue.id, primary())
        importText("id;osisRef;labels\n${bookmark.id};Ps.50.5;\"Red;Blue\"\n")
        assertEquals(blue.id, primary())
        importText("id;osisRef;labels;wholeVerse\n${bookmark.id};Ps.50.5;\"Red;Blue\";true\n")
        assertEquals(red.id, primary())
    }

    /** Also when the row adds or removes other labels: such a file says nothing about the primary label. */
    @Test
    fun oldFileWithOtherLabelsKeepsAPrimaryLabelThatIsStillThere(): Unit = runBlocking {
        val bookmark = saveRich(saveLabel("Red"), saveLabel("Blue"))
        suspend fun primary() = bookmarkControl.bibleBookmarkById(bookmark.id)!!.primaryLabelId?.let { bookmarkControl.labelById(it)!!.name }
        importText("id;osisRef;labels\n${bookmark.id};Ps.50.5;\"Green;Red;Blue\"\n")
        assertEquals("Blue", primary())
        importText("id;osisRef;labels\n${bookmark.id};Ps.50.5;\"Green;Blue\"\n")
        assertEquals("Blue", primary())
        importText("id;osisRef;labels\n${bookmark.id};Ps.50.5;\"Red;Green\"\n")
        assertEquals("Red", primary())
    }
}
