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

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.bible.sharedcore.log.Log
import net.bible.android.database.IdType
import net.bible.android.database.bookmarks.BookmarkEntities
import net.bible.android.database.bookmarks.BookmarkEntities.EditAction
import net.bible.android.database.bookmarks.TextContentType
import net.bible.android.database.bookmarks.isAddonId
import net.bible.sharedcore.platform.OrderedLauncher
import net.bible.service.sword.mydocument.MyDocumentBookManager
import net.bible.service.sword.mydocument.reportPageSave

/**
 * Fire-and-forget bookmark writes from BibleView JS, serialized per window (spec L1a §4): two calls for
 * the same window run in call order (save note, then delete), different windows run concurrently.
 * Everything runs on the launcher's application scope, so a write survives its screen closing.
 */
class BookmarkJsActions(
    private val launcher: OrderedLauncher,
    private val bookmarkControl: BookmarkControl,
) {
    /** Runs a compound write (read, modify, write, follow-up) in this window's order. */
    fun launch(windowId: Any, block: suspend () -> Unit): Job = launcher.launch(windowId) {
        // A refused write to add-on content is told to the user, never a silent no-op.
        try { block() } catch (e: AddonReadOnlyException) { bookmarkControl.reportAddonReadOnly(e) }
    }

    /**
     * Runs [after] in [callerScope] once every write already queued for [windowId] has finished, e.g.
     * opening a StudyPad right after a note save so the opened document reads the saved note. [after]
     * runs outside the window's queue (it may itself queue writes for the window), and cancelling
     * [callerScope] never cancels a queued write.
     */
    fun afterQueuedWrites(
        windowId: Any,
        callerScope: CoroutineScope,
        callerContext: CoroutineContext,
        after: suspend () -> Unit,
    ): Job {
        val marker = launch(windowId) {}
        return callerScope.launch(callerContext) {
            marker.join()
            after()
        }
    }

    /** A JS write naming an entry that no longer exists (deleted meanwhile) is skipped, not an error. */
    private fun <T> T?.orSkip(what: String, id: IdType): T? {
        if (this == null) Log.w(TAG, "Skipping JS write: $what $id no longer exists")
        return this
    }

    private fun normalize(note: String?) = if (note?.trim()?.isEmpty() == true) null else note

    /** A text of the row [id], edited in a window. */
    private data class EditedText(val windowId: Any, val id: IdType)

    /** Where the last such text was kept in My Documents ([MyDocumentBookManager.keepText]), and what it was. */
    private class KeptText(val keptId: IdType, val text: String)

    private val keptTexts = HashMap<EditedText, KeptText>()
    private val keptTextsLock = Mutex()

    /**
     * Saves a [text] the user wrote for the row [id] of [tableName] with [save]. It is kept in My Documents instead, and
     * the user is told (#4384), when
     * - the row is not there ([current] is null): it can be in a change file of a "Copy from cloud" still to come, or was
     *   deleted on another device;
     * - the row has a text from another device that the editor has not shown ([BookmarkControl.isUnseenText]), as when the
     *   row arrives while the editor is open;
     * - the save fails.
     *
     * A text made from the last kept one replaces that. A row deleted on this device takes its text with it.
     *
     * @param textTable the table that has the row's text.
     * @param madeFrom the text the editor started from, or saved last; null when not known.
     * @param contentType what the editor writes; null when not known.
     * @param current the row's text, as `Result`; null without a row.
     */
    private suspend fun saveText(
        windowId: Any, tableName: String, textTable: String, id: IdType, text: String?, madeFrom: String?, contentType: TextContentType?,
        current: suspend () -> Result<String?>?, save: suspend () -> Unit,
    ) {
        val edited = EditedText(windowId, id)
        val kept = keptTextsLock.withLock { keptTexts[edited] }?.takeIf { it.text == madeFrom }
        try {
            val row = current()
            if (row != null) {
                val stored = row.getOrNull()
                val belongsToKept = kept != null && !stored.isNullOrBlank() && !isSameNoteText(stored, madeFrom)
                if (!belongsToKept && !bookmarkControl.isUnseenText(textTable, id, stored, madeFrom)) return save()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: AddonReadOnlyException) {
            throw e
        } catch (e: Exception) {
            if (text == null || isStored(text, current)) throw e
            Log.e(TAG, "Saving a text of $tableName $id failed", e)
        }
        if (text.isNullOrBlank() || id.isAddonId || wasDeletedHere(tableName, id)) {
            Log.w(TAG, "Skipping JS write: $tableName $id no longer exists, or has another text")
            return
        }
        val keptId = kept?.keptId ?: IdType()
        Log.w(TAG, "$tableName $id is not here, or has another text: the new one is kept in My Documents")
        val result = try {
            Result.success(MyDocumentBookManager.keepText(keptId, text, bookmarkControl.textPageType(contentType), whenLate = { reportPageSave(it) }))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
        if (result.isSuccess) keptTextsLock.withLock { keptTexts[edited] = KeptText(keptId, text) }
        reportPageSave(result)
    }

    /** Whether the row got [text] although the save failed, in what follows the write. */
    private suspend fun isStored(text: String, current: suspend () -> Result<String?>?): Boolean = try {
        current()?.getOrNull() == text
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    private suspend fun wasDeletedHere(tableName: String, id: IdType): Boolean = try {
        bookmarkControl.wasDeletedHere(tableName, id)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(TAG, "Reading the deletions of $tableName failed", e)
        false
    }

    fun saveBibleBookmarkNote(windowId: Any, id: IdType, note: String?, madeFrom: String?, contentType: TextContentType? = null) = launch(windowId) {
        saveText(windowId, "BibleBookmark", "BibleBookmarkNotes", id, normalize(note), madeFrom, contentType, { bookmarkControl.bibleBookmarkById(id)?.let { Result.success(it.notes) } }) {
            bookmarkControl.saveBibleBookmarkNote(id, normalize(note), contentType)
        }
    }

    fun saveGenericBookmarkNote(windowId: Any, id: IdType, note: String?, madeFrom: String?, contentType: TextContentType? = null) = launch(windowId) {
        saveText(windowId, "GenericBookmark", "GenericBookmarkNotes", id, normalize(note), madeFrom, contentType, { bookmarkControl.genericBookmarkById(id)?.let { Result.success(it.notes) } }) {
            bookmarkControl.saveGenericBookmarkNote(id, normalize(note), contentType)
        }
    }

    fun deleteBibleBookmarks(windowId: Any, ids: List<IdType>) =
        launch(windowId) { bookmarkControl.deleteBibleBookmarksById(ids) }

    fun deleteGenericBookmarks(windowId: Any, ids: List<IdType>) =
        launch(windowId) { bookmarkControl.deleteGenericBookmarksById(ids) }

    fun updateBookmarkEditAction(windowId: Any, id: IdType, editAction: EditAction) =
        launch(windowId) { bookmarkControl.updateBookmarkEditAction(id, editAction) }

    /** [entryType] is the JS entry type of the entry the new one goes after ("none" puts it first). */
    fun createStudyPadEntry(windowId: Any, labelId: IdType, entryType: String, afterEntryId: IdType?) =
        launch(windowId) {
            val orderNumber: Int? = when (entryType) {
                "bookmark" -> bookmarkControl.getBibleBookmarkToLabel(afterEntryId!!, labelId)
                    .orSkip("bookmark-to-label", afterEntryId)?.orderNumber
                "generic-bookmark" -> bookmarkControl.getGenericBookmarkToLabel(afterEntryId!!, labelId)
                    .orSkip("generic-bookmark-to-label", afterEntryId)?.orderNumber
                "journal" -> bookmarkControl.getStudyPadById(afterEntryId!!)
                    .orSkip("study pad entry", afterEntryId)?.orderNumber
                "none" -> -1
                else -> throw RuntimeException("Illegal entry type")
            }
            // Not made silently: the user is about to write into it. The label can be in a change file still to come.
            if (orderNumber == null || bookmarkControl.labelById(labelId).orSkip("label", labelId) == null) {
                return@launch bookmarkControl.reportStudyPadEntryNotAdded()
            }
            bookmarkControl.createStudyPadEntry(labelId, orderNumber)
        }

    fun deleteStudyPadEntry(windowId: Any, id: IdType) =
        launch(windowId) { bookmarkControl.deleteStudyPadTextEntry(id) }

    fun removeBibleBookmarkLabel(windowId: Any, bookmarkId: IdType, labelId: IdType) =
        launch(windowId) { bookmarkControl.removeBibleBookmarkLabel(bookmarkId, labelId) }

    fun removeGenericBookmarkLabel(windowId: Any, bookmarkId: IdType, labelId: IdType) =
        launch(windowId) { bookmarkControl.removeGenericBookmarkLabel(bookmarkId, labelId) }

    /** Each pair is (entry id, new order number). */
    fun updateOrderNumbers(
        windowId: Any,
        labelId: IdType,
        studyPadItems: List<Pair<String, Int>>,
        bookmarkItems: List<Pair<String, Int>>,
        genericBookmarkItems: List<Pair<String, Int>>,
    ) = launch(windowId) {
        // An entry deleted meanwhile is left out; the rest are still renumbered.
        val studyPadTextItems = studyPadItems.mapNotNull { (id, order) ->
            bookmarkControl.getStudyPadById(IdType(id)).orSkip("study pad entry", IdType(id))?.apply { orderNumber = order }
        }
        val bookmarksToLabels = bookmarkItems.mapNotNull { (id, order) ->
            bookmarkControl.getBibleBookmarkToLabel(IdType(id), labelId).orSkip("bookmark-to-label", IdType(id))?.apply { orderNumber = order }
        }
        val genericToLabels = genericBookmarkItems.mapNotNull { (id, order) ->
            bookmarkControl.getGenericBookmarkToLabel(IdType(id), labelId).orSkip("generic-bookmark-to-label", IdType(id))?.apply { orderNumber = order }
        }
        bookmarkControl.updateOrderNumbers(labelId, bookmarksToLabels, genericToLabels, studyPadTextItems)
    }

    fun updateStudyPadTextEntry(windowId: Any, entry: BookmarkEntities.StudyPadTextEntryWithText) =
        launch(windowId) { bookmarkControl.updateStudyPadTextEntry(entry.studyPadTextEntryEntity) }

    /**
     * [contentType] is only for a text that is kept elsewhere ([saveText]). An entry has its own in a row that stays when
     * the text is emptied; an old entry without one always follows the setting.
     */
    fun updateStudyPadTextEntryText(windowId: Any, id: IdType, text: String, madeFrom: String?, contentType: TextContentType? = null) =
        launch(windowId) {
            saveText(windowId, "StudyPadTextEntry", "StudyPadTextEntryText", id, text, madeFrom, contentType, { bookmarkControl.getStudyPadById(id)?.let { Result.success(it.text) } }) {
                bookmarkControl.updateStudyPadTextEntryText(id, text)
            }
        }

    fun updateBibleBookmarkToLabel(windowId: Any, entry: BookmarkEntities.BibleBookmarkToLabel) = launch(windowId) {
        bookmarkControl.updateBibleBookmarkTimestamp(entry.bookmarkId)
        bookmarkControl.updateBookmarkToLabel(entry)
    }

    fun updateGenericBookmarkToLabel(windowId: Any, entry: BookmarkEntities.GenericBookmarkToLabel) = launch(windowId) {
        bookmarkControl.updateGenericBookmarkTimestamp(entry.bookmarkId)
        bookmarkControl.updateBookmarkToLabel(entry)
    }

    /** Makes [labelId] the primary label (unless it is the Unlabeled label); [onSet] runs after the write. */
    fun setAsPrimaryLabel(windowId: Any, bookmarkId: IdType, labelId: IdType, generic: Boolean, onSet: () -> Unit) =
        launch(windowId) {
            val label = bookmarkControl.labelById(labelId).orSkip("label", labelId) ?: return@launch
            if (label.isUnlabeledLabel) return@launch
            if (generic) bookmarkControl.setAsPrimaryLabelForGeneric(bookmarkId, labelId)
            else bookmarkControl.setAsPrimaryLabelForBible(bookmarkId, labelId)
            onSet()
        }

    fun toggleBibleBookmarkLabel(windowId: Any, bookmarkId: IdType, labelId: String) = launch(windowId) {
        val bookmark = bookmarkControl.bibleBookmarkById(bookmarkId).orSkip("bookmark", bookmarkId) ?: return@launch
        bookmarkControl.toggleBookmarkLabel(bookmark, labelId)
    }

    fun toggleGenericBookmarkLabel(windowId: Any, bookmarkId: IdType, labelId: String) = launch(windowId) {
        val bookmark = bookmarkControl.genericBookmarkById(bookmarkId).orSkip("generic bookmark", bookmarkId) ?: return@launch
        bookmarkControl.toggleBookmarkLabel(bookmark, labelId)
    }

    fun setBibleBookmarkCustomIcon(windowId: Any, bookmarkId: IdType, icon: String?) = launch(windowId) {
        val bookmark = bookmarkControl.bibleBookmarkById(bookmarkId).orSkip("bookmark", bookmarkId) ?: return@launch
        bookmark.customIcon = icon
        bookmarkControl.addOrUpdateBibleBookmark(bookmark)
    }

    fun setGenericBookmarkCustomIcon(windowId: Any, bookmarkId: IdType, icon: String?) = launch(windowId) {
        val bookmark = bookmarkControl.genericBookmarkById(bookmarkId).orSkip("generic bookmark", bookmarkId) ?: return@launch
        bookmark.customIcon = icon
        bookmarkControl.addOrUpdateGenericBookmark(bookmark)
    }

    /** [onRefused] runs instead of the write when whole-verse is turned off on a bookmark without a text range. */
    fun setBibleBookmarkWholeVerse(windowId: Any, bookmarkId: IdType, value: Boolean, onRefused: () -> Unit, onTurnedOn: () -> Unit) =
        launch(windowId) {
            val bookmark = bookmarkControl.bibleBookmarkById(bookmarkId).orSkip("bookmark", bookmarkId) ?: return@launch
            if (!value && bookmark.textRange == null) { onRefused(); return@launch }
            bookmark.wholeVerse = value
            bookmarkControl.addOrUpdateBibleBookmark(bookmark)
            if (value) onTurnedOn()
        }

    fun setGenericBookmarkWholeVerse(windowId: Any, bookmarkId: IdType, value: Boolean, onRefused: () -> Unit, onTurnedOn: () -> Unit) =
        launch(windowId) {
            val bookmark = bookmarkControl.genericBookmarkById(bookmarkId).orSkip("generic bookmark", bookmarkId) ?: return@launch
            if (!value && bookmark.textRange == null) { onRefused(); return@launch }
            bookmark.wholeVerse = value
            bookmarkControl.addOrUpdateGenericBookmark(bookmark)
            if (value) onTurnedOn()
        }

    private companion object {
        const val TAG = "BookmarkJsActions"
    }
}
