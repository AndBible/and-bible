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
import net.bible.android.database.DbDate
import net.bible.sharedlogic.text.IsoUtcTimestamps
import okio.BufferedSource
import okio.ByteString.Companion.encodeUtf8
import okio.IOException
import okio.Sink
import okio.Source
import okio.buffer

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
        CsvColumn(HEADER_WHOLE_VERSE)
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
                    val verseRange = bookmark.verseRange
                    val start = verseRange.start
                    val end = verseRange.end

                    // Primary label first: the import makes the first label primary.
                    val labels = bookmarkControl.labelsForBookmark(bookmark)
                        .sortedByDescending { it.id == bookmark.primaryLabelId }
                    val labelNames = labels.joinToString(";") { it.name }

                    // Create map of all possible values
                    val allValues = mapOf(
                        HEADER_OSIS_REF to verseRange.getOsisRef(),
                        HEADER_BIBLE_REF to escapeField(verseRange.getName()),
                        HEADER_DOCUMENT to escapeField(bookmark.book?.initials ?: ""),
                        HEADER_BOOK to escapeField(start.book.osis),
                        HEADER_CHAPTER_START to start.chapter.toString(),
                        HEADER_VERSE_START to start.verse.toString(),
                        HEADER_CHAPTER_END to end.chapter.toString(),
                        HEADER_VERSE_END to end.verse.toString(),
                        HEADER_ID to bookmark.id.toString(),
                        HEADER_ORDINAL_START to bookmark.kjvOrdinalStart.toString(),
                        HEADER_ORDINAL_END to bookmark.kjvOrdinalEnd.toString(),
                        HEADER_CREATED_AT to bookmark.createdAt.let { IsoUtcTimestamps.format(it.getTime()) },
                        HEADER_LAST_UPDATED to bookmark.lastUpdatedOn.let { IsoUtcTimestamps.format(it.getTime()) },
                        HEADER_START_OFFSET to (bookmark.startOffset?.toString() ?: ""),
                        HEADER_END_OFFSET to (bookmark.endOffset?.toString() ?: ""),
                        HEADER_LABELS to escapeField(labelNames),
                        HEADER_NOTES to escapeField(bookmark.notes ?: ""),
                        HEADER_CUSTOM_ICON to (bookmark.customIcon ?: ""),
                        HEADER_WHOLE_VERSE to bookmark.wholeVerse.toString()
                    )

                    // Write only selected columns
                    val values = availableColumns.filter { it.key in selectedColumns }.map { allValues[it.key] ?: "" }
                    writer.writeUtf8(values.joinToString(CSV_SEPARATOR))
                    writer.writeUtf8("\n")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error exporting bookmarks to CSV", e)
            throw e
        }
    }

    /**
     * Import Bible bookmarks from CSV format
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
                val headers = headerRecord
                val headerMap = headers.withIndex().associate { it.value to it.index }

                var recordNumber = 2 // Start from 2 since header is 1
                while (true) {
                    val record = readCsvRecord(reader) ?: break
                    
                    try {
                        if (record.all { it.trim().isEmpty() }) {
                            recordNumber++
                            continue
                        }
                        
                        val bookmarkData = parseCsvRowToBookmark(record, headerMap, recordNumber)
                        
                        if (bookmarkData != null) {
                            val (bookmark, labelNames) = bookmarkData
                            // A row exported from an add-on collection becomes the user's own bookmark (new id): the
                            // collection itself is read-only and comes only from its module.
                            if (bookmark.id.isAddonId) bookmark.id = IdType()

                            // Check if bookmark exists (by ID if provided, or by verse range)
                            val existingBookmark = if (bookmark.id.toString().isNotEmpty()) {
                                bookmarkControl.bibleBookmarkById(bookmark.id)
                            } else {
                                null
                            }

                            // Resolved before the save, so that a row is saved (and its verse text read) only once.
                            val labelIds = resolveLabels(labelNames, bookmarkControl)
                            // The first label is the primary one. The primary label is not a CSV column of its own: an
                            // existing bookmark keeps it unless the row has labels.
                            bookmark.primaryLabelId = labelIds?.first() ?: existingBookmark?.primaryLabelId

                            if (existingBookmark != null) {
                                // Update existing bookmark
                                bookmark.new = false
                                bookmarkControl.addOrUpdateBibleBookmark(bookmark, updateNotes = true, replaceLabelLinks = labelIds)
                                updated++
                            } else {
                                // Create new bookmark
                                bookmark.new = true
                                if (bookmark.id.toString().isEmpty()) {
                                    bookmark.id = IdType()
                                }
                                bookmarkControl.addOrUpdateBibleBookmark(bookmark, replaceLabelLinks = labelIds)
                                created++
                            }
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
     * The ids of the labels named [labelNames], in order and without repeats, creating the missing ones. Null when
     * there are none or they cannot be resolved: the bookmark's labels are then left alone.
     */
    private suspend fun resolveLabels(
        labelNames: List<String>,
        bookmarkControl: BookmarkControl
    ): List<IdType>? {
        if (labelNames.isEmpty()) return null
        return try {
            // Own labels only: an add-on collection label is never put on the user's bookmarks, so a CSV label of the
            // same name becomes (or matches) an own label.
            val allLabels = bookmarkControl.allLabels().filterNot { it.id.isAddonId }.associateBy { it.name.trim() }
            val labelIds = mutableListOf<IdType>()

            for (labelName in labelNames) {
                if (labelName.trim().isEmpty()) continue
                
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
            // Try to get verse range from different sources
            val verseRange = getVerseRange(values, headerMap) 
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

            val document = getValueOrNull(values, headerMap, HEADER_DOCUMENT)?.let {
                if (it.isNotEmpty() ) Books.installed().getBook(it) else null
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
                book = document as? AbstractPassageBook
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

    private fun getVerseRange(values: List<String>, headerMap: Map<String, Int>): VerseRange? {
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
                    return VerseRangeFactory.fromString(KJVA, osisRef)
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
                
                return VerseRangeFactory.fromString(KJVA, osisRef)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to create verse range from discrete values: $book $chapterStart:$verseStart", e)
            }
        }

        // Lastly, try general bible ref reference
        getValueOrNull(values, headerMap, HEADER_BIBLE_REF)?.let { bibleRef ->
            if (bibleRef.isNotEmpty()) {
                try {
                    return PassageKeyFactory.instance().getKey(KJVA, bibleRef).getRangeAt(0, RestrictionType.NONE)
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
        return if (field.contains(CSV_SEPARATOR) || field.contains("\"") || field.contains("\n")) {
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
