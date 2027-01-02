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

import okio.use
import kotlinx.coroutines.IO
import net.bible.sharedcore.log.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.bible.android.common.toV11n
import net.bible.android.database.IdType
import net.bible.android.database.bookmarks.BookmarkEntities
import net.bible.android.database.bookmarks.KJVA
import net.bible.android.database.bookmarks.isAddonId
import net.bible.android.database.bookmarks.defaultLabelColor
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.basic.AbstractPassageBook
import org.crosswire.jsword.passage.PassageKeyFactory
import org.crosswire.jsword.passage.RestrictionType
import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.passage.VerseRange
import org.crosswire.jsword.passage.VerseRangeFactory
import org.crosswire.jsword.versification.Versification
import org.crosswire.jsword.versification.system.Versifications
import net.bible.android.database.DbDate
import net.bible.service.db.KjvaMappingChanges
import net.bible.sharedlogic.text.IsoUtcTimestamps
import okio.BufferedSource
import okio.ByteString.Companion.encodeUtf8
import okio.IOException
import okio.Sink
import okio.Source
import okio.buffer
import kotlin.math.max

private const val TAG = "BookmarkCsvUtils"

/**
 * The user-visible title of each [BookmarkCsvUtils.CsvColumn], shown in the export column chooser
 * (the CSV header row itself carries the column keys). Android: `AndroidCsvColumnTitles`.
 */
fun interface CsvColumnTitles {
    fun title(column: BookmarkCsvUtils.CsvColumn): String
}

/**
 * CSV Import/Export utilities for Bible bookmarks
 * Uses semicolon (;) as separator to handle commas in notes
 */
object BookmarkCsvUtils {

    // CSV column headers
    const val HEADER_OSIS_REF = "osisRef"
    const val HEADER_BIBLE_REF = "bibleRef"
    const val HEADER_DOCUMENT = "document"
    const val HEADER_BOOK = "book"
    const val HEADER_CHAPTER_START = "chapterStart"
    const val HEADER_VERSE_START = "verseStart"
    const val HEADER_CHAPTER_END = "chapterEnd"
    const val HEADER_VERSE_END = "verseEnd"
    const val HEADER_ID = "id"
    const val HEADER_ORDINAL_START = "ordinalStart"
    const val HEADER_ORDINAL_END = "ordinalEnd"
    const val HEADER_CREATED_AT = "createdAt"
    const val HEADER_LAST_UPDATED = "lastUpdatedOn"
    const val HEADER_START_OFFSET = "startOffset"
    const val HEADER_END_OFFSET = "endOffset"
    const val HEADER_LABELS = "labels"
    const val HEADER_NOTES = "notes"
    const val HEADER_CUSTOM_ICON = "customIcon"
    const val HEADER_WHOLE_VERSE = "wholeVerse"
    const val HEADER_VERSIFICATION = "versification"

    /** One exportable column. [key] is both the header-row text and what import matches on. */
    data class CsvColumn(
        val key: String,
        val defaultSelected: Boolean = true
    ) {
        val header get() = key
    }

    val availableColumns = listOf(
        CsvColumn(HEADER_OSIS_REF),
        CsvColumn(HEADER_BIBLE_REF),
        CsvColumn(HEADER_DOCUMENT),
        CsvColumn(HEADER_BOOK),
        CsvColumn(HEADER_CHAPTER_START),
        CsvColumn(HEADER_VERSE_START),
        CsvColumn(HEADER_CHAPTER_END),
        CsvColumn(HEADER_VERSE_END),
        CsvColumn(HEADER_ID),
        CsvColumn(HEADER_ORDINAL_START),
        CsvColumn(HEADER_ORDINAL_END),
        CsvColumn(HEADER_CREATED_AT),
        CsvColumn(HEADER_LAST_UPDATED),
        CsvColumn(HEADER_START_OFFSET),
        CsvColumn(HEADER_END_OFFSET),
        CsvColumn(HEADER_LABELS),
        CsvColumn(HEADER_NOTES),
        CsvColumn(HEADER_CUSTOM_ICON),
        // New columns go last: tools that read an export by position keep working, and older
        // app versions match columns by name and ignore the ones they do not know.
        CsvColumn(HEADER_WHOLE_VERSE),
        CsvColumn(HEADER_VERSIFICATION)
    )

    private const val CSV_SEPARATOR = ";"

    /**
     * Export Bible bookmarks to CSV format
     */
    suspend fun exportBookmarksToCsv(
        sink: Sink,
        bookmarks: List<BookmarkEntities.BibleBookmarkWithNotes>,
        bookmarkControl: BookmarkControl,
        selectedColumns: List<String> = availableColumns.map { it.key }
    ) = withContext(Dispatchers.IO) {
        try {
            sink.buffer().use { writer ->
                // Write header - only selected columns
                val headers = availableColumns.filter { it.key in selectedColumns }.map { it.header }
                writer.writeUtf8(headers.joinToString(CSV_SEPARATOR))
                writer.writeUtf8("\n")

                // Write bookmark data
                for (bookmark in bookmarks) {
                    val allValues = csvValues(bookmark, labelsPrimaryFirst(bookmark, bookmarkControl))

                    // Write only selected columns
                    val values = availableColumns.filter { it.key in selectedColumns }.map { escapeField(allValues.getValue(it.key)) }
                    writer.writeUtf8(values.joinToString(CSV_SEPARATOR))
                    writer.writeUtf8("\n")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error exporting bookmarks to CSV", e)
            throw e
        }
    }

    /** Primary label first: the import makes the first label primary. */
    private suspend fun labelsPrimaryFirst(bookmark: BookmarkEntities.BibleBookmarkWithNotes, bookmarkControl: BookmarkControl) =
        bookmarkControl.labelsForBookmark(bookmark).sortedByDescending { it.id == bookmark.primaryLabelId }

    /** The value of every column for [bookmark], as the import reads it back (not yet quoted). */
    private fun csvValues(bookmark: BookmarkEntities.BibleBookmarkWithNotes, labels: List<BookmarkEntities.Label>): Map<String, String> {
        val verseRange = bookmark.verseRange
        val start = verseRange.start
        val end = verseRange.end
        return mapOf(
            HEADER_OSIS_REF to verseRange.getOsisRef(),
            HEADER_BIBLE_REF to verseRange.getName(),
            HEADER_DOCUMENT to (bookmark.book?.initials ?: ""),
            HEADER_BOOK to start.book.osis,
            HEADER_CHAPTER_START to start.chapter.toString(),
            HEADER_VERSE_START to start.verse.toString(),
            HEADER_CHAPTER_END to end.chapter.toString(),
            HEADER_VERSE_END to end.verse.toString(),
            HEADER_ID to bookmark.id.toString(),
            HEADER_ORDINAL_START to bookmark.kjvOrdinalStart.toString(),
            HEADER_ORDINAL_END to bookmark.kjvOrdinalEnd.toString(),
            HEADER_CREATED_AT to IsoUtcTimestamps.format(bookmark.createdAt.getTime()),
            HEADER_LAST_UPDATED to IsoUtcTimestamps.format(bookmark.lastUpdatedOn.getTime()),
            HEADER_START_OFFSET to (bookmark.startOffset?.toString() ?: ""),
            HEADER_END_OFFSET to (bookmark.endOffset?.toString() ?: ""),
            HEADER_LABELS to labels.joinToString(";") { it.name },
            HEADER_NOTES to (bookmark.notes ?: ""),
            HEADER_CUSTOM_ICON to (bookmark.customIcon ?: ""),
            HEADER_WHOLE_VERSE to bookmark.wholeVerse.toString(),
            HEADER_VERSIFICATION to verseRange.versification.name
        )
    }

    /**
     * Import Bible bookmarks from CSV format. A row whose id is in the database changes only what the file holds
     * ([updateFromRow]); any other row creates a bookmark.
     */
    suspend fun importBookmarksFromCsv(
        source: Source,
        bookmarkControl: BookmarkControl
    ): ImportResult = withContext(Dispatchers.IO) {
        var created = 0
        var updated = 0
        val errorMessages = mutableListOf<String>()

        try {
            source.buffer().use { reader ->
                val headerRecord = readCsvRecord(reader) ?: throw IOException("Empty CSV file")
                // Spreadsheets start a UTF-8 file with a byte order mark.
                val headers = headerRecord.map { it.removePrefix("\uFEFF") }
                val headerMap = headers.withIndex().associate { it.value to it.index }

                var recordNumber = 2 // Start from 2 since header is 1
                while (true) {
                    val record = readCsvRecord(reader) ?: break
                    
                    try {
                        if (record.all { it.trim().isEmpty() }) {
                            recordNumber++
                            continue
                        }
                        
                        // A row exported from an add-on collection becomes the user's own bookmark (new id): the
                        // collection itself is read-only and comes only from its module.
                        val existingBookmark = getValueOrNull(record, headerMap, HEADER_ID)?.ifEmpty { null }
                            ?.let { IdType(it) }?.takeUnless { it.isAddonId || it.isEmpty }
                            ?.let { bookmarkControl.bibleBookmarkById(it) }
                        if (existingBookmark != null) {
                            if (updateFromRow(existingBookmark, record, headerMap, bookmarkControl)) updated++
                            recordNumber++
                            continue
                        }

                        val bookmarkData = parseCsvRowToBookmark(record, headerMap, recordNumber)

                        if (bookmarkData != null) {
                            val (bookmark, labelNames) = bookmarkData
                            // An id that is not a UUID is read as the empty one.
                            if (bookmark.id.isAddonId || bookmark.id.isEmpty) bookmark.id = IdType()

                            // Resolved before the save, so that a row is saved (and its verse text read) only once.
                            val labelIds = resolveLabels(labelNames, bookmarkControl)
                            bookmark.primaryLabelId = labelIds?.first()
                            bookmark.new = true
                            bookmarkControl.addOrUpdateBibleBookmark(bookmark, replaceLabelLinks = labelIds)
                            created++
                        } else {
                            errorMessages.add("Record $recordNumber: Invalid bookmark data")
                        }
                    } catch (e: Exception) {
                        errorMessages.add("Record $recordNumber: ${e.message}")
                        Log.w(TAG, "Error importing bookmark from record $recordNumber", e)
                    }
                    recordNumber++
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error importing bookmarks from CSV", e)
            throw e
        }

        ImportResult(created, updated, errorMessages)
    }

    /**
     * Changes [stored] by the cells of one row and saves it. A cell counts only when it differs from what the export
     * writes for [stored]: the text form loses detail (milliseconds, the versification, a document that is not
     * installed), so an unchanged cell must leave its field alone just like a missing column.
     *
     * Returns false when the row changes nothing. Then nothing is written: an UPDATE would restamp the bookmark in the
     * sync log, and the import would win over a newer change of another device.
     */
    private suspend fun updateFromRow(
        stored: BookmarkEntities.BibleBookmarkWithNotes,
        values: List<String>,
        headerMap: Map<String, Int>,
        bookmarkControl: BookmarkControl
    ): Boolean {
        val storedEntity = stored.bookmarkEntity
        val storedNote = stored.noteEntity
        val labels = labelsPrimaryFirst(stored, bookmarkControl)
        val exported = csvValues(stored, labels)
        @Suppress("NAME_SHADOWING")
        val values = withCurrentOrdinals(values, headerMap, exported, stored.verseRange)
        fun changed(header: String): String? =
            getValueOrNull(values, headerMap, header)?.takeUnless { isSameNoteText(it, exported.getValue(header)) }

        val verseRange = changedVerseRange(values, headerMap, exported, stored.v11n)
        verseRange?.let { stored.verseRange = it }
        // The stored offsets count characters of the old verse.
        val selectionLost = verseRange != null && HEADER_START_OFFSET !in headerMap && HEADER_END_OFFSET !in headerMap
        if (selectionLost) stored.textRange = null
        changed(HEADER_CREATED_AT)?.ifBlank { null }?.let { stored.createdAt = DbDate(IsoUtcTimestamps.parseLenient(it)) }
        changed(HEADER_LAST_UPDATED)?.ifBlank { null }?.let { stored.lastUpdatedOn = DbDate(IsoUtcTimestamps.parseLenient(it)) }
        changed(HEADER_CUSTOM_ICON)?.let { stored.customIcon = it.ifEmpty { null } }

        // Only an installed document can be set. An empty cell does not remove the stored one: the export writes it
        // also for a document that was not installed at that time.
        val document = changed(HEADER_DOCUMENT)?.ifEmpty { null }?.let { Books.installed().getBook(it) } as? AbstractPassageBook
        document?.let { stored.book = it }

        val startCell = changed(HEADER_START_OFFSET)
        val endCell = changed(HEADER_END_OFFSET)
        val wholeVerseCell = changed(HEADER_WHOLE_VERSE)
        startCell?.let { stored.startOffset = if (it.isBlank()) null else it.toIntOrNull() ?: stored.startOffset }
        endCell?.let { stored.endOffset = if (it.isBlank()) null else it.toIntOrNull() ?: stored.endOffset }
        // Offsets alone do not contradict a stored whole-verse flag: such a bookmark may have them too.
        wholeVerseCell?.trim()?.lowercase()?.toBooleanStrictOrNull()?.let { stored.wholeVerse = it }
        if ((selectionLost || (startCell ?: endCell ?: wholeVerseCell) != null) && stored.textRange == null) {
            stored.textRange = null // not half a selection either
            stored.wholeVerse = true
        }

        val notesCell = changed(HEADER_NOTES)
        notesCell?.let { stored.notes = it.ifEmpty { null } }

        val storedLabelIds = labels.map { it.id }.toSet()
        val labelIds = changed(HEADER_LABELS)?.let { cell ->
            resolveLabels(splitLabelNames(cell, labels.map { it.name.trim() }.toSet()), bookmarkControl, labels)
        }
        // A file without the wholeVerse column may be from before the export wrote the primary label first: its order
        // then says nothing about the primary label.
        labelIds?.let { if (HEADER_WHOLE_VERSE in headerMap || stored.primaryLabelId !in it) stored.primaryLabelId = it.first() }

        val sameLabels = labelIds == null || labelIds.toSet() == storedLabelIds
        if (sameLabels && stored.bookmarkEntity == storedEntity && stored.noteEntity == storedNote) return false

        bookmarkControl.addOrUpdateBibleBookmark(
            stored, updateNotes = notesCell != null, replaceLabelLinks = labelIds, keepStoredDocument = document == null
        )
        return true
    }

    /**
     * The row with the ordinals that [exported] has now, when its own are those of [stored] from before a correction of the
     * mapping tables ([KjvaMappingChanges]): an old export of an unchanged bookmark. Taken literally, they would move the
     * bookmark to another verse, and into KJVA. A row that names its versification is not old: only apps with the corrected
     * tables write that column, so there these ordinals are a change the user made.
     */
    private fun withCurrentOrdinals(
        values: List<String>,
        headerMap: Map<String, Int>,
        exported: Map<String, String>,
        stored: VerseRange
    ): List<String> {
        if (rowVersification(values, headerMap) != null) return values
        val former = KjvaMappingChanges.formerKjvaRange(stored) ?: return values
        val start = getValueOrNull(values, headerMap, HEADER_ORDINAL_START)?.toIntOrNull() ?: return values
        val end = getValueOrNull(values, headerMap, HEADER_ORDINAL_END)?.toIntOrNull()
        if (start != former.start.ordinal || (end != null && end != former.end.ordinal)) return values
        return values.toMutableList().also { row ->
            row[headerMap.getValue(HEADER_ORDINAL_START)] = exported.getValue(HEADER_ORDINAL_START)
            if (end != null) row[headerMap.getValue(HEADER_ORDINAL_END)] = exported.getValue(HEADER_ORDINAL_END)
        }
    }

    /**
     * The row's reference, in its own versification, when its ordinals say the same. They alone give a KJVA verse, and lose the
     * verse where several verses share a KJVA one or where it is a psalm title (KJVA verse 0, which is then taken as verse 1).
     * Null when the two disagree: the ordinals count then. A missing end ordinal does not
     * disagree when the row names its versification; without that it means the start, as everywhere.
     *
     * The reference is in the versification the row names, and the ordinals must be what it is mapped to, or with [orFormer]
     * what it was mapped to before a correction of the mapping tables ([KjvaMappingChanges]). For a new bookmark that is safe
     * with a named versification too: there is no stored verse that the user could have meant to change. Files from before that column do
     * not name one. The versification of [document] is then assumed, but only for the former ordinals. That is wrong for a
     * KJVA bookmark with such a document (the AI tools and the CSV import make them), and on 25 of the changed verses, such as
     * Synodal Ps 12:6, nothing in the file tells the two apart.
     */
    private fun verseRangeOfReference(
        values: List<String>,
        headerMap: Map<String, Int>,
        document: AbstractPassageBook?,
        orFormer: Boolean
    ): VerseRange? {
        val named = rowVersification(values, headerMap)
        val v11n = named ?: document?.versification ?: return null
        val start = getValueOrNull(values, headerMap, HEADER_ORDINAL_START)?.toIntOrNull() ?: return null
        val end = getValueOrNull(values, headerMap, HEADER_ORDINAL_END)?.toIntOrNull() ?: if (named == null) start else null
        val reference = getVerseRange(values, headerMap - ORDINAL_HEADERS, v11n)?.let { fromVerseOne(it, values, headerMap) } ?: return null
        val places = listOfNotNull(
            if (named != null) reference.toV11n(KJVA) else null,
            if (orFormer) KjvaMappingChanges.formerKjvaRange(reference) else null
        )
        return reference.takeIf { places.any { start == it.start.ordinal && (end == null || end == it.end.ordinal) } }
    }

    /**
     * [reference] from verse 1 when it was read from verse 0: a range from the start of a chapter is written without its verse
     * number ("Ps.51"). Left alone when it is only that verse, or when the row's own verse column says 0.
     */
    private fun fromVerseOne(reference: VerseRange, values: List<String>, headerMap: Map<String, Int>): VerseRange {
        val start = reference.start
        val end = reference.end
        if (start.verse != 0 || start == end || getValueOrNull(values, headerMap, HEADER_VERSE_START)?.toIntOrNull() == 0) return reference
        return VerseRange(start.versification, Verse(start.versification, start.book, max(start.chapter, 1), 1), end)
    }

    /** The versification that the row names for its references, or null when it names none or an unknown one. */
    private fun rowVersification(values: List<String>, headerMap: Map<String, Int>): Versification? =
        getValueOrNull(values, headerMap, HEADER_VERSIFICATION)?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { Versifications.instance().getVersification(it) }

    /**
     * The verse range of the row, or null when it is the one an export with the same cells filled gives. The two are
     * compared as the import reads them. References are read in [v11n], the bookmark's own versification, in which the
     * export writes them (ordinals are always KJVA). When both changed together, to the same verse in the versification that
     * the row names, the bookmark moves to that reference.
     */
    private fun changedVerseRange(
        values: List<String>,
        headerMap: Map<String, Int>,
        exported: Map<String, String>,
        v11n: Versification
    ): VerseRange? {
        val exportedRow = values.toMutableList()
        for (header in REFERENCE_HEADERS) {
            val index = headerMap[header] ?: continue
            if (index < values.size && values[index].isNotBlank()) exportedRow[index] = exported.getValue(header)
        }
        if (exportedRow == values) return null
        val range = getVerseRange(values, headerMap, v11n)
            ?: throw IllegalArgumentException("Could not determine verse range from available data")
        if (range == getVerseRange(exportedRow, headerMap, v11n)) return null
        return verseRangeOfReference(values, headerMap, document = null, orFormer = false) ?: range
    }

    private val ORDINAL_HEADERS = setOf(HEADER_ORDINAL_START, HEADER_ORDINAL_END)

    private val REFERENCE_HEADERS = listOf(
        HEADER_ORDINAL_START, HEADER_ORDINAL_END, HEADER_OSIS_REF, HEADER_BOOK, HEADER_CHAPTER_START,
        HEADER_VERSE_START, HEADER_CHAPTER_END, HEADER_VERSE_END, HEADER_BIBLE_REF
    )

    /** Splits a labels cell at `;`, except inside a name in [ownNames] (the longest such name wins). */
    private fun splitLabelNames(cell: String, ownNames: Set<String>): List<String> {
        val parts = cell.split(";")
        val names = mutableListOf<String>()
        var i = 0
        while (i < parts.size) {
            fun nameUntil(end: Int) = parts.subList(i, end).joinToString(";").trim()
            val end = (parts.size downTo i + 1).firstOrNull { nameUntil(it) in ownNames } ?: (i + 1)
            names.add(nameUntil(end))
            i = end
        }
        return names.filter { it.isNotEmpty() }
    }

    /**
     * The ids of the labels named [labelNames], in order and without repeats, creating the missing ones. A name of
     * one or more of [ownLabels] (those the bookmark already has) means all of these. Null when there are none or
     * they cannot be resolved: the bookmark's labels are then left alone.
     */
    private suspend fun resolveLabels(
        labelNames: List<String>,
        bookmarkControl: BookmarkControl,
        ownLabels: List<BookmarkEntities.Label> = emptyList()
    ): List<IdType>? {
        if (labelNames.isEmpty()) return null
        return try {
            // Own labels only: an add-on collection label is never put on the user's bookmarks, so a CSV label of the
            // same name becomes (or matches) an own label. The pseudo-label "All" (empty id) is no label to link to.
            val allLabels = bookmarkControl.allLabels().filterNot { it.id.isAddonId || it.id.isEmpty }.associateBy { it.name.trim() }
            val labelIds = mutableListOf<IdType>()

            for (labelName in labelNames) {
                if (labelName.trim().isEmpty()) continue
                val linked = ownLabels.filter { it.name.trim() == labelName.trim() }
                if (linked.isNotEmpty()) {
                    labelIds.addAll(linked.map { it.id })
                    continue
                }

                // Find existing label or create new one
                val existingLabel = allLabels.get(labelName.trim())
                if (existingLabel != null) {
                    labelIds.add(existingLabel.id)
                } else {
                    // Create new label
                    val newLabel = BookmarkEntities.Label(
                        name = labelName.trim(),
                        color = defaultLabelColor
                    ).apply {
                        new = true
                    }
                    bookmarkControl.insertOrUpdateLabel(newLabel)
                    labelIds.add(newLabel.id)
                }
            }
            labelIds.distinct().ifEmpty { null }
        } catch (e: Exception) {
            Log.w(TAG, "Error resolving labels of a bookmark: ${e.message}")
            null
        }
    }

    private fun parseCsvRowToBookmark(
        values: List<String>,
        headerMap: Map<String, Int>,
        lineNumber: Int
    ): Pair<BookmarkEntities.BibleBookmarkWithNotes, List<String>>? {
        try {
            val document = getValueOrNull(values, headerMap, HEADER_DOCUMENT)?.let {
                if (it.isNotEmpty() ) Books.installed().getBook(it) else null
            } as? AbstractPassageBook

            // Try to get verse range from different sources
            val verseRange = verseRangeOfReference(values, headerMap, document, orFormer = true)
                ?: getVerseRange(values, headerMap, rowVersification(values, headerMap) ?: KJVA)
                ?: throw IllegalArgumentException("Could not determine verse range from available data")

            val id = getValueOrNull(values, headerMap, HEADER_ID)?.let { 
                if (it.isNotEmpty()) IdType(it) else IdType()
            } ?: IdType()

            val createdAt = getValueOrNull(values, headerMap, HEADER_CREATED_AT)?.let {
                if (it.isNotEmpty()) DbDate(IsoUtcTimestamps.parseLenient(it)) else DbDate()
            } ?: DbDate()

            val lastUpdatedOn = getValueOrNull(values, headerMap, HEADER_LAST_UPDATED)?.let {
                if (it.isNotEmpty()) DbDate(IsoUtcTimestamps.parseLenient(it)) else DbDate()
            } ?: DbDate()

            val startOffset = getValueOrNull(values, headerMap, HEADER_START_OFFSET)?.let {
                if (it.isNotEmpty()) it.toIntOrNull() else null
            }

            val endOffset = getValueOrNull(values, headerMap, HEADER_END_OFFSET)?.let {
                if (it.isNotEmpty()) it.toIntOrNull() else null
            }

            val notes = getValueOrNull(values, headerMap, HEADER_NOTES)?.let {
                it.ifEmpty { null }
            }

            val customIcon = getValueOrNull(values, headerMap, HEADER_CUSTOM_ICON)?.let {
                it.ifEmpty { null }
            }

            // Parse labels
            val labels = getValueOrNull(values, headerMap, HEADER_LABELS)?.let { labelsStr ->
                if (labelsStr.isNotEmpty()) {
                    labelsStr.split(";").map { it.trim() }.filter { it.isNotEmpty() }
                } else {
                    emptyList()
                }
            } ?: emptyList()

            val textRange = if (startOffset != null && endOffset != null) {
                BookmarkEntities.TextRange(startOffset, endOffset)
            } else null

            val bookmark = BookmarkEntities.BibleBookmarkWithNotes(
                verseRange = verseRange,
                textRange = textRange,
                // Without a text selection only a whole-verse bookmark is possible, whatever the row says. With one,
                // files without the column (or with an empty or unknown value) mean a text selection.
                wholeVerse = textRange == null || getValueOrNull(values, headerMap, HEADER_WHOLE_VERSE)
                    ?.trim()?.lowercase()?.toBooleanStrictOrNull() == true,
                book = document
            ).apply {
                this.id = id
                this.createdAt = createdAt
                this.lastUpdatedOn = lastUpdatedOn
                this.notes = notes
                this.customIcon = customIcon
            }

            return bookmark to labels

        } catch (e: Exception) {
            Log.w(TAG, "Error parsing CSV row $lineNumber: ${e.message}")
            return null
        }
    }

    private fun getVerseRange(values: List<String>, headerMap: Map<String, Int>, referenceV11n: Versification = KJVA): VerseRange? {
        // Try ordinals
        val ordinalStart = getValueOrNull(values, headerMap, HEADER_ORDINAL_START)?.toIntOrNull()
        val ordinalEnd = getValueOrNull(values, headerMap, HEADER_ORDINAL_END)?.toIntOrNull() ?: ordinalStart
        if (ordinalStart != null && ordinalEnd != null) {
            try {
                val v11n = KJVA
                val startVerse = Verse(v11n, ordinalStart)
                val endVerse = Verse(v11n, ordinalEnd)
                return VerseRange(v11n, startVerse, endVerse)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to create verse range from ordinals: $ordinalStart-$ordinalEnd", e)
            }
        }

        // Try OSIS reference first
        getValueOrNull(values, headerMap, HEADER_OSIS_REF)?.let { osisRef ->
            if (osisRef.isNotEmpty()) {
                try {
                    return VerseRangeFactory.fromString(referenceV11n, osisRef)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to parse OSIS reference: $osisRef", e)
                }
            }
        }

        // Try discrete book/chapter/verse
        val book = getValueOrNull(values, headerMap, HEADER_BOOK)
        val chapterStart = getValueOrNull(values, headerMap, HEADER_CHAPTER_START)?.toIntOrNull()
        val verseStart = getValueOrNull(values, headerMap, HEADER_VERSE_START)?.toIntOrNull()
        if (book != null && chapterStart != null && verseStart != null) {
            try {
                val chapterEnd = getValueOrNull(values, headerMap, HEADER_CHAPTER_END)?.toIntOrNull() ?: chapterStart
                val verseEnd = getValueOrNull(values, headerMap, HEADER_VERSE_END)?.toIntOrNull() ?: verseStart
                
                val osisRef = if (chapterStart == chapterEnd && verseStart == verseEnd) {
                    "$book.$chapterStart.$verseStart"
                } else {
                    "$book.$chapterStart.$verseStart-$book.$chapterEnd.$verseEnd"
                }
                
                return VerseRangeFactory.fromString(referenceV11n, osisRef)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to create verse range from discrete values: $book $chapterStart:$verseStart", e)
            }
        }

        // Lastly, try general bible ref reference
        getValueOrNull(values, headerMap, HEADER_BIBLE_REF)?.let { bibleRef ->
            if (bibleRef.isNotEmpty()) {
                try {
                    return PassageKeyFactory.instance().getKey(referenceV11n, bibleRef).getRangeAt(0, RestrictionType.NONE)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to parse bible reference: $bibleRef", e)
                }
            }
        }

        return null
    }

    private fun getValueOrNull(values: List<String>, headerMap: Map<String, Int>, header: String): String? {
        val index = headerMap[header] ?: return null
        return if (index < values.size) values[index] else null
    }

    private fun escapeField(field: String): String {
        return if (field.contains(CSV_SEPARATOR) || field.contains("\"") || field.contains("\n") || field.contains("\r")) {
            "\"${field.replace("\"", "\"\"")}\"" 
        } else {
            field
        }
    }

    /**
     * Reads one line the way `java.io.BufferedReader.readLine` does: a line ends at `\n`, `\r` or `\r\n`
     * (okio's `readUtf8Line` does not treat a lone `\r` as an end). Returns null at the end of the input.
     */
    private fun BufferedSource.readLineLikeJava(): String? {
        if (exhausted()) return null
        val end = indexOfElement(LINE_ENDS)
        if (end < 0) return readUtf8()
        val line = readUtf8(end)
        if (readByte() == '\r'.code.toByte() && request(1) && buffer[0] == '\n'.code.toByte()) skip(1)
        return line
    }

    private val LINE_ENDS = "\r\n".encodeUtf8()

    /**
     * Reads a complete CSV record that may span multiple lines
     */
    private fun readCsvRecord(reader: BufferedSource): List<String>? {
        val result = mutableListOf<String>()
        var current = StringBuilder()
        var inQuotes = false
        
        while (true) {
            val line = reader.readLineLikeJava() ?: break
            
            var i = 0
            while (i < line.length) {
                val char = line[i]
                when {
                    char == '"' && inQuotes && i + 1 < line.length && line[i + 1] == '"' -> {
                        // Escaped quote
                        current.append('"')
                        i += 2
                        continue
                    }
                    char == '"' -> {
                        inQuotes = !inQuotes
                    }
                    char == ';' && !inQuotes -> {
                        result.add(current.toString())
                        current = StringBuilder()
                    }
                    else -> {
                        current.append(char)
                    }
                }
                i++
            }
            
            if (inQuotes) {
                // We're inside quotes and hit end of line - add newline and continue reading
                current.append('\n')
            } else {
                // Not in quotes, record is complete
                break
            }
        }
        
        if (result.isEmpty() && current.isEmpty()) {
            return null // End of file
        }
        
        // Add the last field
        result.add(current.toString())
        return result
    }

    data class ImportResult(
        val created: Int,
        val updated: Int,
        val errorMessages: List<String>,
    ) {
        val errors: Int get() = errorMessages.size
    }
}
