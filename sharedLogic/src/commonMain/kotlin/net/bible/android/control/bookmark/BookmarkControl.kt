/*
 * Copyright (c) 2020-2026 Martin Denham, Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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

import androidx.annotation.VisibleForTesting
import net.bible.sharedcore.reading.withoutPageGaps
import net.bible.sharedcore.reading.withoutPageGapsAfterText
import net.bible.sharedcore.reading.withoutPageGapsBeforeText
import net.bible.sharedcore.log.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import net.bible.android.database.LogEntry
import net.bible.android.common.toV11n
import net.bible.android.control.page.DocumentCategory
import net.bible.android.control.page.window.WindowControl
import net.bible.android.control.page.window.WorkspaceChanges
import net.bible.android.control.page.window.setStudyPadCursor
import net.bible.android.control.page.window.updateStudyPadCursor
import net.bible.android.database.IdType
import net.bible.android.database.DbDate
import net.bible.android.database.bookmarks.AddonCollectionEntities.AddonLabelLocalState
import net.bible.android.database.bookmarks.AddonCollectionEntities.AddonLinkLocalState
import net.bible.android.database.bookmarks.isAddonId
import net.bible.android.database.bookmarks.newParagraphBreakLabel
import net.bible.android.database.bookmarks.newUnlabeledLabel
import net.bible.android.database.LogEntryTypes
import net.bible.android.database.bookmarks.BookmarkEntities.BaseBookmarkToLabel
import net.bible.android.database.bookmarks.BookmarkEntities.BaseBookmarkWithNotes
import net.bible.android.database.bookmarks.BookmarkEntities.BibleBookmark
import net.bible.android.database.bookmarks.BookmarkEntities.BibleBookmarkToLabel
import net.bible.android.database.bookmarks.BookmarkEntities.BibleBookmarkWithNotes
import net.bible.android.database.bookmarks.BookmarkEntities.EditAction
import net.bible.android.database.bookmarks.BookmarkEntities.GenericBookmarkToLabel
import net.bible.android.database.bookmarks.BookmarkEntities.GenericBookmarkWithNotes
import net.bible.android.database.bookmarks.BookmarkEntities.Label
import net.bible.android.database.bookmarks.BookmarkEntities.StudyPadTextEntry
import net.bible.android.database.bookmarks.BookmarkEntities.StudyPadTextEntryText
import net.bible.android.database.bookmarks.BookmarkEntities.StudyPadTextEntryWithText
import net.bible.android.database.bookmarks.BookmarkSortOrder
import net.bible.android.database.bookmarks.BookmarkStyle
import net.bible.android.database.bookmarks.PARAGRAH_BREAK_LABEL_NAME
import net.bible.android.database.bookmarks.PARAGRAPH_BREAK_LABEL_ID
import net.bible.android.database.bookmarks.TextContentType
import net.bible.android.database.bookmarks.PlaybackSettings
import net.bible.android.database.bookmarks.SPEAK_LABEL_ID
import net.bible.android.database.bookmarks.SPEAK_LABEL_NAME
import net.bible.android.database.bookmarks.UNLABELED_LABEL_ID
import net.bible.android.database.bookmarks.UNLABELED_NAME
import net.bible.android.database.bookmarks.AI_LABEL_ID
import net.bible.android.database.bookmarks.AI_LABEL_NAME
import net.bible.android.database.mydocument.MyDocumentContentType
import net.bible.android.misc.OsisFragment
import net.bible.service.cloudsync.COPY_TIME_KEY
import net.bible.service.db.DatabaseContainer
import net.bible.service.sword.mydocument.keepOpenForText
import net.bible.service.db.inTransaction
import net.bible.service.db.useWriterConnectionMarked
import net.bible.service.sword.BookAndKey
import net.bible.service.sword.OsisError
import net.bible.service.sword.SwordContentFacade
import net.bible.sharedcore.event.EventSource
import net.bible.sharedcore.event.Events
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.BookCategory
import org.crosswire.jsword.book.basic.AbstractPassageBook
import org.crosswire.jsword.book.sword.SwordBook
import org.crosswire.jsword.passage.Key
import org.crosswire.jsword.passage.NoSuchKeyException
import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.passage.VerseRange
import org.crosswire.common.util.KswordLocale
import org.crosswire.common.util.lowercase
import net.bible.sharedcore.bookmark.BookmarkDisplayStyle
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.platform.OrderedLauncher

val LABEL_ALL_ID = IdType.empty()

/** Whether two texts are the same for the web view, which turns every line end of a note into LF. */
internal fun isSameNoteText(a: String?, b: String?): Boolean = a?.withLf() == b?.withLf()

private fun String.withLf() = replace("\r\n", "\n").replace('\r', '\n')

/**
 * Side effects queued while a [BookmarkControl] bridge runs, flushed by the bridge in order once it
 * has returned. Carried in the coroutine context so the suspend twins need no extra parameter.
 */
private class PendingSideEffects : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<PendingSideEffects>
    val effects = mutableListOf<() -> Unit>()
}

open class BookmarkControl constructor(
    val windowControl: WindowControl,
    private val settings: AppSettings,
    private val strings: CoreStrings,
    private val launcher: OrderedLauncher,
    private val saxTextPolicy: net.bible.service.format.SaxTextPolicy,
) {
    private val _changes = EventSource<BookmarkChange>()
    /** Every bookmark/label/StudyPad change, in emission order, on the emitter's thread. */
    val changes: Events<BookmarkChange> get() = _changes

    init {
        DatabaseContainer.bookmarksSynced.subscribe { updated ->
            launcher.launch("bookmark-sync") { deferringEffects { onBookmarksSynced(updated) } }
        }
    }

    /**
     * Turns the rows a sync applied into [BookmarkChange]s. Runs as one unit (see [deferringEffects]);
     * the events are posted after the DAO reads are done.
     */
    private suspend fun onBookmarksSynced(updated: List<LogEntry>) {
        val labelUpserts = updated.filter { it.type == LogEntryTypes.UPSERT && it.tableName == "Label" }.map { it.entityId1 }
        val labels = DatabaseContainer.keepOpen { dao.labelsById(labelUpserts) }
        for(l in labels) {
            emitChange(BookmarkChange.LabelUpserted(l))
        }

        val bookmarksDeletes = updated.filter { it.type == LogEntryTypes.DELETE && it.tableName == "BibleBookmark" }.map { it.entityId1 }
        emitChange(BookmarkChange.BookmarksDeleted(bookmarksDeletes))

        val bookmarkUpserts = updated.filter {
            (it.type == LogEntryTypes.UPSERT && it.tableName == "BibleBookmark") || it.tableName == "BibleBookmarkNotes"
        }.map { it.entityId1 }.toMutableSet()

        val genericBookmarksDeletes = updated.filter { it.type == LogEntryTypes.DELETE && it.tableName == "GenericBookmark" }.map { it.entityId1 }
        emitChange(BookmarkChange.BookmarksDeleted(genericBookmarksDeletes))

        val genericBookmarkUpserts = updated.filter {
            (it.type == LogEntryTypes.UPSERT && it.tableName == "GenericBookmark") || it.tableName == "GenericBookmarkNotes"
        }.map { it.entityId1 }.toMutableSet()

        val studyPadTextEntryDeletes = updated.filter {
            (it.type == LogEntryTypes.DELETE && it.tableName == "StudyPadTextEntry")
        }.map { it.entityId1 }

        for (studyPadTextEntryId in studyPadTextEntryDeletes) {
            emitChange(BookmarkChange.StudyPadTextEntryDeleted(studyPadTextEntryId))
        }

        val studyPadTextEntryTextUpserts = updated.filter {
            it.type == LogEntryTypes.UPSERT && it.tableName == "StudyPadTextEntryText"
        }.map { it.entityId1 }

        for(studyPadTextEntryId in studyPadTextEntryTextUpserts) {
            // Its entry may be deleted here (a text without its entry is dropped by the apply).
            val withText = DatabaseContainer.keepOpen { dao.studyPadTextEntryById(studyPadTextEntryId) }
            if (withText == null) {
                Log.w(TAG, "Synced StudyPad text $studyPadTextEntryId has no entry here: not shown")
                continue
            }
            emitChange(BookmarkChange.StudyPadOrder(withText.labelId, withText, emptyList(), emptyList(), emptyList()))
        }

        val studyPadTextEntryUpserts = updated.filter {
            it.type == LogEntryTypes.UPSERT && it.tableName == "StudyPadTextEntry"
        }.map { it.entityId1 }

        val labelIds = mutableSetOf<IdType>()

        for(studyPadTextEntryId in studyPadTextEntryUpserts) {
            val withText = DatabaseContainer.keepOpen { dao.studyPadTextEntryById(studyPadTextEntryId) } ?: continue
            emitChange(BookmarkChange.StudyPadOrder(withText.labelId, withText, emptyList(), emptyList(), emptyList()))
            labelIds.add(withText.labelId)
        }

        val bookmarkToLabelUpserts = updated.filter {
            it.type == LogEntryTypes.UPSERT && it.tableName == "BibleBookmarkToLabel"
        }.map { Pair(it.entityId1, it.entityId2) }

        for(ids in bookmarkToLabelUpserts) {
            labelIds.add(ids.second)
            bookmarkUpserts.add(ids.first)
        }

        val genericBookmarkToLabelUpserts = updated.filter {
            it.type == LogEntryTypes.UPSERT && it.tableName == "GenericBookmarkToLabel"
        }.map { Pair(it.entityId1, it.entityId2) }

        for(ids in genericBookmarkToLabelUpserts) {
            labelIds.add(ids.second)
            genericBookmarkUpserts.add(ids.first)
        }

        for(labelId in labelIds) {
            DatabaseContainer.keepOpen { sanitizeStudyPadOrder(labelId, true) }
        }

        for(b in DatabaseContainer.keepOpen { dao.bibleBookmarksByIds(bookmarkUpserts.toList()).onEach { addLabels(it) } }) {
            addText(b)
            emitChange(BookmarkChange.BookmarksUpserted(listOf(b)))
        }
        for(b in DatabaseContainer.keepOpen { dao.genericBookmarksByIds(genericBookmarkUpserts.toList()).onEach { addLabels(it) } }) {
            addText(b)
            emitChange(BookmarkChange.BookmarksUpserted(listOf(b)))
        }
    }

    /**
     * Add-on collection rows changed (a collection module was installed, updated or removed; [changes] as the
     * reconciler reports them, never written to the log): open views refresh as after a sync.
     */
    fun notifyAddonRowsChanged(changes: List<LogEntry>) {
        launcher.launch("bookmark-addons") {
            deferringEffects {
                fun ids(table: String, type: LogEntryTypes) = changes.filter { it.tableName == table && it.type == type }.map { it.entityId1 }.distinct()
                val deletedLabels = ids("Label", LogEntryTypes.DELETE)
                val deletedBookmarks = ids("BibleBookmark", LogEntryTypes.DELETE) + ids("GenericBookmark", LogEntryTypes.DELETE)
                if (deletedBookmarks.isNotEmpty()) emitChange(BookmarkChange.BookmarksDeleted(deletedBookmarks))
                if (deletedLabels.isNotEmpty()) emitChange(BookmarkChange.LabelsDeleted(deletedLabels))
                val labels = DatabaseContainer.keepOpen { dao.labelsById(ids("Label", LogEntryTypes.UPSERT)).map { it to withAddonLocalState(it) } }
                for ((_, shown) in labels) emitChange(BookmarkChange.LabelUpserted(shown))
                // One batch per kind, not one event per row: a collection can have thousands of verses.
                val shown: List<BaseBookmarkWithNotes> = DatabaseContainer.keepOpen {
                    val bible = ids("BibleBookmark", LogEntryTypes.UPSERT).chunked(500).flatMap { dao.bibleBookmarksByIds(it) }
                    val generic = ids("GenericBookmark", LogEntryTypes.UPSERT).chunked(500).flatMap { dao.genericBookmarksByIds(it) }
                    (bible + generic).onEach { addLabels(it) }
                }
                for (b in shown) addText(b)
                if (shown.isNotEmpty()) emitChange(BookmarkChange.BookmarksUpserted(shown))
                for ((label, _) in labels) DatabaseContainer.keepOpen { sanitizeStudyPadOrder(label.id, updateAllInUi = true) }
            }
        }
    }

    /** Favourite labels: the user's own, and add-on labels marked favourite on this device ([AddonLabelLocalState]). */
    suspend fun favouriteLabels(): List<Label> {
        val addonFavourites = addonDao.favouriteAddonLabelIds()
        val addon = if (addonFavourites.isEmpty()) emptyList() else dao.labelsById(addonFavourites).map { it.copy(favourite = true) }
        return dao.favouriteLabels().filterNot { it.id.isAddonId } + addon
    }

    // Dummy labels for all / unlabelled
    private val labelAll = Label(LABEL_ALL_ID, strings.labelAll, color = BookmarkStyle.GREEN_HIGHLIGHT.backgroundColor)

    private val bookmarkDb get() = DatabaseContainer.instance.bookmarkDb
    /** The content type new notes and StudyPad entries get (same key and default as `AndBibleSettings.notesContentType`). */
    private val notesContentType: String get() = settings.getString("notes_content_type", "HTML") ?: "HTML"
    private val dao get() = bookmarkDb.bookmarkDao()

    /**
     * The public API of this class is `suspend`. Everything with an observable side effect beyond the database
     * (a [BookmarkChange], a workspace notification) goes through [emitChange]/[afterBridge]. Those are queued and
     * run when the OUTERMOST public call returns, in their original order: a subscriber that itself bridges
     * (for example BibleView's `LabelUpserted` handler) must never run inside the call's own database work.
     * A public function called from another one joins the outer call's queue.
     *
     * Every public function with such an effect wraps its body in [deferringEffects].
     */
    @VisibleForTesting
    suspend fun <T> deferringEffects(core: suspend () -> T): T {
        if (coroutineContext[PendingSideEffects] != null) return core()
        val pending = PendingSideEffects()
        try {
            return withContext(pending) { core() }
        } finally {
            // Every queued effect runs, even when one throws or the core failed: an effect's failure is logged (it must
            // not mask the core's exception nor drop the effects after it); cancellation is the one thing not swallowed.
            pending.effects.forEach {
                try { it() } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.e(TAG, "Side effect failed", e) }
            }
        }
    }

    /** Posts [change] now, or, inside [deferringEffects], once the outermost call has returned. */
    private suspend fun emitChange(change: BookmarkChange) = afterBridge { _changes.emit(change) }

    /** Runs [effect] now, or, inside [deferringEffects], once the outermost call has returned (in call order). */
    @VisibleForTesting
    suspend fun afterBridge(effect: () -> Unit) {
        val pending = coroutineContext[PendingSideEffects]
        if (pending != null) pending.effects.add(effect) else effect()
    }

	suspend fun updateBookmarkPlaybackSettings(settings: PlaybackSettings) {
        val pageManager = windowControl.activeWindowPageManager
        if (pageManager.currentPage.documentCategory == DocumentCategory.BIBLE) {
            updateBookmarkPlaybackSettings(pageManager.currentBible.singleKey, settings)
        }
    }

    suspend fun updateBookmarkPlaybackSettings(v: Verse, settings: PlaybackSettings) = deferringEffects {
        val verse = if (v.verse == 0) Verse(v.versification, v.book, v.chapter, 1) else v

        val bookmark = speakBookmarkForVerse(verse)
        if (bookmark?.playbackSettings != null) {
            bookmark.playbackSettings = settings
            addOrUpdateBookmark(bookmark)
            Log.i("SpeakBookmark", "Updated bookmark settings " + bookmark + settings.speed)
        }
    }

    suspend fun allBibleBookmarks(): List<BibleBookmarkWithNotes> = dao.allBookmarks()

    /**
     * Whether [stored], the text that the row [id] has in [textTable], came from another device and is not the one that a
     * new text was [madeFrom]: the user has not seen it, and the new text must not replace it. A text written on this
     * device after the last "Copy from cloud" is one that this device's edits may replace, from whichever window.
     */
    suspend fun isUnseenText(textTable: String, id: IdType, stored: String?, madeFrom: String?): Boolean {
        if (madeFrom == null || stored.isNullOrBlank() || isSameNoteText(stored, madeFrom)) return false
        val syncDao = bookmarkDb.syncDao()
        val copiedAt = syncDao.getLong(COPY_TIME_KEY) ?: 0L
        return syncDao.findLogEntries(textTable, LogEntryTypes.UPSERT.name)
            .none { it.entityId1 == id && it.sourceDevice == DatabaseContainer.host.deviceIdentifier && it.lastUpdated >= copiedAt }
    }

    /** StudyPad entries deleted with their label in this process: the sync log names only the label. */
    private val entriesDeletedWithLabels = MutableStateFlow(emptySet<IdType>())

    private suspend fun rememberEntriesOf(labelIds: List<IdType>) {
        val ids = labelIds.flatMap { labelId -> dao.studyPadTextEntriesByLabelId(labelId).map { it.id } }
        entriesDeletedWithLabels.update { it + ids }
    }

    /** Whether the row [id] of [tableName] was deleted on this device: a late text of it is not wanted any more. */
    suspend fun wasDeletedHere(tableName: String, id: IdType): Boolean = id in entriesDeletedWithLabels.value ||
        bookmarkDb.syncDao().findLogEntries(tableName, LogEntryTypes.DELETE.name)
            .any { it.entityId1 == id && it.sourceDevice == DatabaseContainer.host.deviceIdentifier }

    /** [contentType] as that of a page of My Documents; null is the type of a new note or StudyPad entry. */
    fun textPageType(contentType: TextContentType?): MyDocumentContentType =
        if ((contentType?.name ?: notesContentType) == TextContentType.MARKDOWN.name) MyDocumentContentType.MARKDOWN else MyDocumentContentType.HTML

    /** Tells the user that a StudyPad entry was not made: its label, or the entry it goes after, is not here. */
    fun reportStudyPadEntryNotAdded() = net.bible.android.control.event.UserMessages.toast(strings.studyPadEntryNotAdded, long = true)

    suspend fun isBookmarkPersisted(id: IdType): Boolean =
        DatabaseContainer.keepOpen { dao.bibleBookmarkById(id) != null || dao.genericBookmarkById(id) != null }

    suspend fun addOrUpdateBibleBookmark(bookmark: BibleBookmarkWithNotes, labels: Set<IdType>?=null, updateNotes: Boolean = false, replaceLabelLinks: List<IdType>? = null, keepStoredDocument: Boolean = false): BibleBookmarkWithNotes =
        addOrUpdateBookmark(bookmark, labels, updateNotes, replaceLabelLinks, keepStoredDocument) as BibleBookmarkWithNotes

    suspend fun addOrUpdateGenericBookmark(bookmark: GenericBookmarkWithNotes, labels: Set<IdType>?=null, updateNotes: Boolean = false): GenericBookmarkWithNotes =
        addOrUpdateBookmark(bookmark, labels, updateNotes) as GenericBookmarkWithNotes

    /**
     * Saves [bookmark] and announces it. [labels] changes its labels as an edit by the user does (new links go to the
     * end of their StudyPad, recent labels are updated). [replaceLabelLinks] is the bulk import's way: only the links
     * that differ are written ([writeLabelLinkChanges]), in the same save, so the announced bookmark already has them.
     * [keepStoredDocument]: the document of a stored Bible bookmark stays as it is in the database. Without it, a
     * document that is not installed now is lost, because it was read as null.
     */
    suspend fun addOrUpdateBookmark(bookmark: BaseBookmarkWithNotes, labels: Set<IdType>?=null, updateNotes: Boolean = false, replaceLabelLinks: List<IdType>? = null, keepStoredDocument: Boolean = false): BaseBookmarkWithNotes = deferringEffects {
        storeBookmark(bookmark, labels, updateNotes, replaceLabelLinks, keepStoredDocument)
        announceStored(bookmark)
        bookmark
    }

    /** Reads the text of the stored [bookmark], never inside [DatabaseContainer.keepOpen] ([addText]), and announces it. */
    private suspend fun announceStored(bookmark: BaseBookmarkWithNotes) {
        addText(bookmark)
        emitChange(BookmarkChange.BookmarksUpserted(listOf(bookmark)))
    }

    /** The database part of [addOrUpdateBookmark]; may run inside [DatabaseContainer.keepOpen]. */
    private suspend fun storeBookmark(
        bookmark: BaseBookmarkWithNotes, labels: Set<IdType>? = null, updateNotes: Boolean = false,
        replaceLabelLinks: List<IdType>? = null, keepStoredDocument: Boolean = false,
    ) {
        // An add-on collection bookmark is read-only: nothing about it changes (a user who wants to study the verse
        // makes an own bookmark on it).
        requireOwn(bookmark.id)
        val wasNew = bookmark.new
        // Auto-assigned labels never include add-on labels (they are not assignable); drop them from a new bookmark.
        val labels = if (!wasNew) labels else labels?.let { requested ->
            requested.filterNot { it.isAddonId }.toSet().also { kept ->
                if (kept.size != requested.size) Log.i(TAG, "New bookmark: dropped add-on labels ${requested - kept} (not assignable)")
            }
        }
        // A user bookmark never carries an add-on label, nor has one as its primary label. Checked before anything is
        // written.
        labels?.let { requireNoAddonLabel(it) }
        requireOwn(bookmark.primaryLabelId)
        // Speech saves its bookmark at any time, also while a restore closes the databases (#4388).
        DatabaseContainer.keepOpen {
            val notes = bookmark.noteEntity
            if(bookmark.new) {
                dao.insert(bookmark.bookmarkEntity)
                if(notes != null) {
                    dao.insert(notes)
                }
                bookmark.new = false
            } else {
                val entity = bookmark.bookmarkEntity
                if (keepStoredDocument && entity is BibleBookmark) dao.updateKeepingDocument(entity) else dao.update(entity)
                if(updateNotes) {
                    if (notes != null) {
                        dao.upsert(notes)
                    } else {
                        dao.deleteBookmarkNotes(bookmark)
                    }
                }
            }

            replaceLabelLinks?.let { writeLabelLinkChanges(bookmark, it) }

            val labelIdsInDb = labels?.mapNotNull {dao.labelById(it)?.id }

            if(labelIdsInDb != null) {
                val existingLabels = dao.labelsForBookmark(bookmark).map { it.id }.toSet()
                val toBeDeleted = existingLabels.filterNot { labelIdsInDb.contains(it) }
                val toBeAdded = labelIdsInDb.filterNot { existingLabels.contains(it) }

                dao.deleteLabelsFromBookmark(bookmark, toBeDeleted.map {it})
                val workspaceSettings = windowControl.windowRepository?.workspaceSettings // for tests "?."
                when(bookmark) {
                    is BibleBookmarkWithNotes -> {
                        val addBookmarkToLabels = toBeAdded.filter { !it.isEmpty }.map { labelId ->
                            val cursor = workspaceSettings?.studyPadCursors[labelId]
                            // The cursor is a display position: legacy `-1` orders must be real positions first.
                            if (cursor != null) sanitizeStudyPadOrder(labelId)
                            val maxOrder = dao.countStudyPadEntities(labelId)
                            val orderNumber = cursor?.coerceAtMost(maxOrder) ?: maxOrder
                            if (cursor != null) {
                                incrementOrderNumbersFrom(labelId, orderNumber)
                                workspaceSettings.setStudyPadCursor(labelId, orderNumber + 1)
                            }
                            BibleBookmarkToLabel(bookmark.id, labelId, orderNumber = orderNumber)
                        }
                        dao.insertBookmarkToLabels(addBookmarkToLabels)
                    }
                    is GenericBookmarkWithNotes -> {
                        val addBookmarkToLabels = toBeAdded.filter { !it.isEmpty }.map { labelId ->
                            val cursor = workspaceSettings?.studyPadCursors[labelId]
                            // The cursor is a display position: legacy `-1` orders must be real positions first.
                            if (cursor != null) sanitizeStudyPadOrder(labelId)
                            val maxOrder = dao.countStudyPadEntities(labelId)
                            val orderNumber = cursor?.coerceAtMost(maxOrder) ?: maxOrder
                            if (cursor != null) {
                                incrementOrderNumbersFrom(labelId, orderNumber)
                                workspaceSettings.setStudyPadCursor(labelId, orderNumber + 1)
                            }
                            GenericBookmarkToLabel(bookmark.id, labelId, orderNumber = orderNumber)
                        }
                        dao.insertGenericBookmarkToLabels(addBookmarkToLabels)
                    }
                }

                if (toBeAdded.any { workspaceSettings?.studyPadCursors?.containsKey(it) == true}) {
                    afterBridge { WorkspaceChanges.notifySettingsEdited() }
                }

                if(labelIdsInDb.find { it == bookmark.primaryLabelId } == null) {
                    bookmark.primaryLabelId = labelIdsInDb.firstOrNull()
                    dao.update(bookmark.bookmarkEntity)
                }
                afterBridge { windowControl.windowRepository?.updateRecentLabels(toBeAdded.union(toBeDeleted).toList()) } // for tests "?."
            }
            addLabels(bookmark)
        }
    }

    /**
     * Saves the playback settings of speech's [bookmark], which another device or a restore may have removed: then it is
     * added again. The look and the save are one use of the database, so no replace comes in between (#4388).
     */
    suspend fun addOrUpdateSpeakBookmark(bookmark: BaseBookmarkWithNotes) = deferringEffects {
        DatabaseContainer.keepOpen {
            bookmark.new = !isBookmarkPersisted(bookmark.id)
            storeBookmark(bookmark)
        }
        announceStored(bookmark)
    }

    /**
     * Moves speech's bookmark from [previous] to [target]. [previous] loses the Speak label, or is deleted when speech
     * made it and it has no other label. [target] is saved with the label when [autoBookmark] is on or [previous] had it;
     * null saves none. All of it is one use of the database: a replace in between would leave a bookmark without its
     * label, or a label for a bookmark that is not there (#4388).
     */
    suspend fun moveSpeakBookmark(previous: BaseBookmarkWithNotes?, target: BaseBookmarkWithNotes?, autoBookmark: Boolean) = deferringEffects {
        if (previous == null && (target == null || !autoBookmark)) return@deferringEffects
        var deleted = false
        val stored = DatabaseContainer.keepOpen {
            val speakLabel = speakLabel()
            val previousLabels = previous?.let { dao.labelsForBookmark(it) }.orEmpty()
            val hadLabel = previousLabels.any { it.id == speakLabel.id }
            val kept = if (previous != null && hadLabel && (previousLabels.size > 1 || previous.playbackSettings?.bookmarkWasCreated == false)) previous else null
            if (kept != null) {
                kept.playbackSettings = null
                kept.new = !isBookmarkPersisted(kept.id)
                storeBookmark(kept, previousLabels.map { it.id }.toSet() - speakLabel.id)
            } else if (previous != null && hadLabel) {
                deleteStored(previous)
                deleted = true
            }
            val saved = target?.takeIf { autoBookmark || hadLabel }?.also { storeBookmark(it, setOf(speakLabel.id)) }
            listOfNotNull(kept, saved)
        }
        if (deleted) emitChange(BookmarkChange.BookmarksDeleted(listOf(previous!!.id)))
        for (bookmark in stored) announceStored(bookmark)
    }

    suspend fun updateBookmarkEditAction(bookmarkId: IdType, editAction: EditAction) = deferringEffects {
        val bookmark = dao.bibleBookmarkById(bookmarkId) ?: dao.genericBookmarkById(bookmarkId) ?: return@deferringEffects
        bookmark.editAction = editAction
        addOrUpdateBookmark(bookmark)
        Unit
    }

    suspend fun toggleBookmarkLabel(bookmark: BaseBookmarkWithNotes, labelId: String) = deferringEffects {
        val labels = dao.labelsForBookmark(bookmark).toMutableList()
        val foundLabel = labels.find { it.id == IdType(labelId) }
        if(foundLabel != null) {
            labels.remove(foundLabel)
        } else {
            labels.add(dao.labelById(IdType(labelId))!!)
        }
        addOrUpdateBookmark(bookmark, labels.map { it.id }.toSet())
        Unit
    }

    suspend fun bibleBookmarksByIds(ids: List<IdType>): List<BibleBookmarkWithNotes> = dao.bibleBookmarksByIds(ids)

    suspend fun bibleBookmarkById(id: IdType): BibleBookmarkWithNotes? = dao.bibleBookmarkById(id)

    suspend fun genericBookmarkById(id: IdType): GenericBookmarkWithNotes? = dao.genericBookmarkById(id)

    suspend fun hasBookmarksForVerse(verse: Verse): Boolean = dao.hasBookmarksForVerse(verse)

    suspend fun bibleBookmarkStartingAtVerse(key: Verse): List<BibleBookmarkWithNotes> = dao.bookmarksStartingAtVerse(key)

    suspend fun deleteBookmark(bookmark: BaseBookmarkWithNotes) = deferringEffects {
        DatabaseContainer.keepOpen { deleteStored(bookmark) }
        emitChange(BookmarkChange.BookmarksDeleted(listOf(bookmark.id)))
    }

    private suspend fun deleteStored(bookmark: BaseBookmarkWithNotes) {
        requireOwn(bookmark.id)
        dao.delete(bookmark)
        sanitizeStudyPadOrder(bookmark)
    }

    private suspend fun deleteBookmarks(bookmarks: List<BaseBookmarkWithNotes>) {
        requireOwn(*bookmarks.map { it.id }.toTypedArray())
        val labels = mutableSetOf<IdType>()
        for(b in bookmarks) {
            labels.addAll(dao.labelsForBookmark(b).map { it.id })
        }
        dao.deleteBookmarks(bookmarks)
        for (l in labels) {
            sanitizeStudyPadOrder(l)
        }
        emitChange(BookmarkChange.BookmarksDeleted(bookmarks.map { it.id }))
    }

    suspend fun deleteBibleBookmarksById(bookmarkIds: List<IdType>) = deferringEffects { deleteBookmarks(dao.bibleBookmarksByIds(bookmarkIds)) }

    suspend fun deleteGenericBookmarksById(bookmarkIds: List<IdType>) = deferringEffects { deleteBookmarks(dao.genericBookmarksByIds(bookmarkIds)) }

    suspend fun getBibleBookmarksWithLabel(label: Label, orderBy: BookmarkSortOrder = BookmarkSortOrder.BIBLE_ORDER, addData: Boolean = false, search:String? = null): List<BibleBookmarkWithNotes> = deferringEffects {
        val bookmarks = DatabaseContainer.keepOpen {
            val found = when {
                labelAll == label ->
                    if (search == null) dao.allBookmarks(orderBy)
                    else dao.searchAllBookmarks(orderBy, search)
                labelUnlabelled() == label ->
                    if (search == null) dao.unlabelledBookmarks(orderBy)
                    else dao.searchUnlabelledBookmarks(orderBy, search)
                else ->
                    if (search == null) dao.bookmarksWithLabel(label, orderBy)
                    else dao.searchBookmarksWithLabel(label, orderBy, search)
            }
            if (addData) for (b in found) addLabels(b)
            found
        }
        if (addData) for (b in bookmarks) addText(b)
        bookmarks
    }

    suspend fun getGenericBookmarksWithLabel(label: Label, addData: Boolean = false, search:String? = null): List<GenericBookmarkWithNotes> = deferringEffects {
        val bookmarks = DatabaseContainer.keepOpen {
            val found = when {
                labelAll == label ->
                    if (search == null) dao.allGenericBookmarks()
                    else dao.searchAllGenericBookmarks(search)
                labelUnlabelled() == label ->
                    if (search == null) dao.unlabelledGenericBookmarks()
                    else dao.searchUnlabelledGenericBookmarks(search)
                else ->
                    if (search == null) dao.genericBookmarksWithLabel(label)
                    else dao.searchGenericBookmarksWithLabel(label, search)
            }
            if (addData) for (b in found) addLabels(b)
            found
        }
        if (addData) for (b in bookmarks) addText(b)
        bookmarks
    }

    /**
     * Search for study pads that contain the given search text in their text entries or bookmark notes.
     * Returns a list of StudyPadSearchResult objects, each containing the matching label and list of matches.
     */
    suspend fun searchStudyPadsByContent(searchText: String): List<StudyPadSearchResult> {
        val searchPattern = "%$searchText%"
        val results = mutableMapOf<IdType, MutableList<ContentMatch>>()

        // Search in study pad text entries
        val textEntries = dao.searchStudyPadTextEntriesByContent(searchPattern)
        for (entry in textEntries) {
            val matches = results.getOrPut(entry.labelId) { mutableListOf() }
            val snippet = generateTextSnippet(entry.text, searchText)
            matches.add(ContentMatch(
                entryId = entry.id,
                entryType = EntryType.TEXT_ENTRY,
                textSnippet = snippet.text,
                matchStart = snippet.matchStart,
                matchEnd = snippet.matchEnd
            ))
        }

        // Search in Bible bookmark notes
        val bibleBookmarks = dao.searchBibleBookmarkNotesByContent(searchPattern)
        for (bookmark in bibleBookmarks) {
            val labels = dao.labelsForBookmark(bookmark)
            for (label in labels) {
                val matches = results.getOrPut(label.id) { mutableListOf() }
                val snippet = generateTextSnippet(bookmark.notes ?: "", searchText)
                matches.add(ContentMatch(
                    entryId = bookmark.id,
                    entryType = EntryType.BOOKMARK_NOTE,
                    textSnippet = snippet.text,
                    matchStart = snippet.matchStart,
                    matchEnd = snippet.matchEnd
                ))
            }
        }

        // Search in generic bookmark notes
        val genericBookmarks = dao.searchGenericBookmarkNotesByContent(searchPattern)
        for (bookmark in genericBookmarks) {
            val labels = dao.labelsForBookmark(bookmark)
            for (label in labels) {
                val matches = results.getOrPut(label.id) { mutableListOf() }
                val snippet = generateTextSnippet(bookmark.notes ?: "", searchText)
                matches.add(ContentMatch(
                    entryId = bookmark.id,
                    entryType = EntryType.BOOKMARK_NOTE,
                    textSnippet = snippet.text,
                    matchStart = snippet.matchStart,
                    matchEnd = snippet.matchEnd
                ))
            }
        }

        // Create StudyPadSearchResult objects
        val searchResults = mutableListOf<StudyPadSearchResult>()
        for ((labelId, matches) in results) {
            val label = dao.labelById(labelId) ?: continue
            if (label.isSpecialLabel) continue // Skip special labels

            searchResults.add(StudyPadSearchResult(
                label = label,
                matchCount = matches.size,
                matches = matches
            ))
        }

        // Sort by match count (descending), then by label name (ascending)
        return searchResults.sortedWith(
            compareByDescending<StudyPadSearchResult> { it.matchCount }
                .thenBy { it.label.name.lowercase() }
        )
    }

    @VisibleForTesting
    fun generateTextSnippet(fullText: String, searchText: String, contextChars: Int = 50): StudyPadSearchResultTextSnippet {
        val searchLower = searchText.lowercase()
        val fullTextLower = fullText.lowercase()
        val matchIndex = fullTextLower.indexOf(searchLower)

        if (matchIndex == -1) {
            // No match found (shouldn't happen), return beginning of text
            val snippet = fullText.take(contextChars * 2)
            return StudyPadSearchResultTextSnippet(snippet, 0, 0)
        }

        // Calculate snippet start and end positions
        val snippetStart = maxOf(0, matchIndex - contextChars)
        val snippetEnd = minOf(fullText.length, matchIndex + searchText.length + contextChars)

        // Extract snippet
        var snippet = fullText.substring(snippetStart, snippetEnd)

        // Add ellipsis if needed
        val prefix = if (snippetStart > 0) "..." else ""
        val suffix = if (snippetEnd < fullText.length) "..." else ""

        // Calculate match position in snippet
        val matchStartInSnippet = prefix.length + (matchIndex - snippetStart)
        val matchEndInSnippet = matchStartInSnippet + searchText.length

        snippet = prefix + snippet + suffix

        return StudyPadSearchResultTextSnippet(snippet, matchStartInSnippet, matchEndInSnippet)
    }

    suspend fun labelsForBookmark(bookmark: BaseBookmarkWithNotes): List<Label> = DatabaseContainer.keepOpen { dao.labelsForBookmark(bookmark) }

    suspend fun setLabelsForBookmark(bookmark: BaseBookmarkWithNotes, labels: List<Label>) =
        addOrUpdateBookmark(bookmark, labels.map { it.id }.toSet())

    suspend fun insertOrUpdateLabel(label: Label): Label = deferringEffects {
        if (label.id.isAddonId) return@deferringEffects updateAddonLabelLocalState(label)
        label.name = label.name.trim()
        if(label.id.isEmpty) throw RuntimeException("Illegal empty label.id")
        if(label.new) {
            dao.insert(label)
            label.new = false
        } else {
            dao.update(label)
        }
        emitChange(BookmarkChange.LabelUpserted(label))
        label
    }

    suspend fun deleteLabel(label: Label) { requireOwn(label.id); rememberEntriesOf(listOf(label.id)); dao.delete(label) }

    // add special label that is automatically associated with all-bookmarks
    suspend fun allLabels(): List<Label> = deferringEffects {
        val labelList = withAddonLocalState(dao.allLabelsSortedByName()).toMutableList()
        labelList.sortBy { it.name.lowercase(KswordLocale.default()) }
        // add special label that is automatically associated with all-bookmarks
        labelList.add(0, labelUnlabelled())
        labelList.add(0, labelAll)
        labelList
    }

    suspend fun assignableLabels(): List<Label> = withAddonLocalState(dao.allLabelsSortedByName())

    /**
     * Backs [speakLabel], [labelUnlabelled], [paragraphBreakLabel] and [aiLabel]. Takes
     * [SPECIAL_LABEL_LOCK], so **never call those getters inside a database transaction**: another
     * coroutine may hold the lock while waiting for that transaction's write lock.
     */
    private suspend fun getOrCreateSpecialLabel(
        canonicalId: IdType,
        create: () -> Label
    ): Label = deferringEffects {
        // The check and the insert must be one step: every caller (BibleView.loadDocument runs for
        // several windows at once, on Dispatchers.IO) would otherwise both see "no label" on a fresh
        // database and the loser's insert dies with UNIQUE constraint failed: Label.id. The lock is
        // process-wide (not per instance) because the database is. It is a Mutex, not `synchronized`:
        // the DAO calls inside suspend, and a monitor must not be held across a suspension point.
        // The event is posted outside it.
        var created: Label? = null
        // keepOpen outside the lock: a caller inside keepOpen may wait for the lock, so its holder must not wait for a close.
        val label = DatabaseContainer.keepOpen {
            SPECIAL_LABEL_LOCK.withLock {
                dao.labelById(canonicalId) ?: create().also {
                    dao.insert(it)
                    created = it
                }
            }
        }
        created?.let {
            emitChange(BookmarkChange.LabelUpserted(it))
        }
        label
    }

    suspend fun speakLabel(): Label = getOrCreateSpecialLabel(SPEAK_LABEL_ID) {
        Label(id = SPEAK_LABEL_ID, name = SPEAK_LABEL_NAME, color = BookmarkStyle.SPEAK.backgroundColor)
    }

    /**
     * The bookmarks with the Speak label: those in Bibles in canonical order, then the others. For reads on the app scope
     * or a tap, which can come at any time: a restore waits for this read, because closing a database under it crashes
     * the process.
     */
    suspend fun speakBookmarks(): List<BaseBookmarkWithNotes> = DatabaseContainer.aiLifetime.useOffCaller {
        val label = speakLabel()
        getBibleBookmarksWithLabel(label).sortedWith { a, b -> a.verseRange.start.compareTo(b.verseRange.start) } +
            getGenericBookmarksWithLabel(label)
    }

    suspend fun labelUnlabelled(): Label = getOrCreateSpecialLabel(UNLABELED_LABEL_ID) { newUnlabeledLabel() }

    suspend fun paragraphBreakLabel(): Label = getOrCreateSpecialLabel(PARAGRAPH_BREAK_LABEL_ID) { newParagraphBreakLabel() }

    /**
     * Creates the special labels among [ids] (paragraph break, unlabeled) this device does not have yet: an add-on
     * collection's links to them are kept only when they exist. Never inside a transaction ([getOrCreateSpecialLabel]).
     */
    suspend fun ensureSpecialLabels(ids: Set<IdType>) {
        if (PARAGRAPH_BREAK_LABEL_ID in ids) paragraphBreakLabel()
        if (UNLABELED_LABEL_ID in ids) labelUnlabelled()
    }

    suspend fun aiLabel(): Label = getOrCreateSpecialLabel(AI_LABEL_ID) {
        Label(
            id = AI_LABEL_ID,
            name = AI_LABEL_NAME,
            color = 0xFF6464FF.toInt(),
            displayStyle = BookmarkDisplayStyle.MARKER,
            displayStyleWholeVerse = null,
            customIcon = "robot"
        )
    }

    fun reset() {}

    suspend fun isSpeakBookmark(bookmark: BaseBookmarkWithNotes): Boolean = deferringEffects { dao.labelsForBookmark(bookmark).contains(speakLabel()) }
    suspend fun speakBookmarkForVerse(verse: Verse) = deferringEffects {
        DatabaseContainer.keepOpen { dao.bookmarksForVerseStartWithLabel(verse, speakLabel()).firstOrNull { !it.id.isAddonId } }
    }
    suspend fun speakBookmarkForKey(key: BookAndKey): GenericBookmarkWithNotes? = deferringEffects {
        DatabaseContainer.keepOpen {
            dao.bookmarksForKeyStartWithLabel(key.document!!.initials, key.key.getOsisRef(), key.ordinal!!.start, speakLabel().id).firstOrNull()
        }
    }

    /**
     * Links [bookmark] to exactly [labelIds]; a link that stays keeps its place, indent and expanded state in the
     * StudyPad. Returns whether any link was added or removed.
     */
    private suspend fun writeLabelLinkChanges(bookmark: BaseBookmarkWithNotes, labelIds: List<IdType>): Boolean {
        requireNoAddonLabel(labelIds)
        val linked = dao.getBookmarkToLabelsForBookmark(bookmark).map { it.labelId }
        val removed = linked - labelIds.toSet()
        val added = labelIds - linked.toSet()
        dao.deleteLabelsFromBookmark(bookmark, removed)
        when(bookmark) {
            is BibleBookmarkWithNotes -> dao.insertBookmarkToLabels(added.map { BibleBookmarkToLabel(bookmark.id, it) })
            is GenericBookmarkWithNotes -> dao.insertGenericBookmarkToLabels(added.map { GenericBookmarkToLabel(bookmark.id, it) })
        }
        return removed.isNotEmpty() || added.isNotEmpty()
    }

    /**
     * Sets [labelIds] on every bookmark in [bookmarks] and announces those that changed ONCE. A bookmark that has
     * exactly these labels already is not written. A primary label that is not among [labelIds] is replaced by the
     * first of them.
     *
     * The bookmarks list hands over objects loaded with `addData = false` (`labelIds == null`), so the changed ones
     * are refreshed in place before they are announced (F54, [refreshTextAndLabels]).
     */
    suspend fun changeLabelsForBookmarks(bookmarks: List<BaseBookmarkWithNotes>, labelIds: List<IdType>) = deferringEffects {
        requireOwn(*bookmarks.map { it.id }.toTypedArray())
        requireNoAddonLabel(labelIds) // all or nothing
        val changed = bookmarks.filter { writeLabelLinkChanges(it, labelIds) }
        for (bookmark in changed) {
            // The list's object may be older than its row.
            bookmark.primaryLabelId = (dao.bibleBookmarkById(bookmark.id) ?: dao.genericBookmarkById(bookmark.id))?.primaryLabelId
            if (bookmark.primaryLabelId !in labelIds) {
                bookmark.primaryLabelId = labelIds.firstOrNull()
                dao.setPrimaryLabel(bookmark, bookmark.primaryLabelId)
            }
            refreshTextAndLabels(bookmark)
        }
        if (changed.isNotEmpty()) emitChange(BookmarkChange.BookmarksUpserted(changed))
    }

    /** Announces [label] again after something outside this class changed how it renders (a workspace override). */
    fun notifyLabelChanged(label: Label) {
        _changes.emit(BookmarkChange.LabelUpserted(label))
    }

    /**
     * F54: a bare DAO write of label links never touches the in-memory
     * [BaseBookmarkWithNotes] -- `labelIds`/`bookmarkToLabels`/`text` stay whatever they
     * were when the object was loaded (often unset, `addData = false`). A caller that posts
     * [BookmarkChange.BookmarksUpserted] with that same object afterwards (so an open reading view's
     * `ClientBibleBookmark`/`ClientGenericBookmark` serialisation can pick up the new labels) must
     * refresh it first. Mirrors the `addText`/`addLabels` pair [addOrUpdateBookmark] runs on its own
     * bookmark right before its own emission.
     */
    suspend fun refreshTextAndLabels(bookmark: BaseBookmarkWithNotes) {
        addText(bookmark)
        addLabels(bookmark)
    }

    /**
     * A null [note] deletes the note's row, and its content type with it. So an editor gives the [contentType] of the text
     * it writes (#4400). Null keeps the type of the note; a new one gets that of the setting.
     */
    suspend fun saveBibleBookmarkNote(bookmarkId: IdType, note: String?, contentType: TextContentType? = null): Unit = deferringEffects {
        requireOwn(bookmarkId)
        if(note == null) {
            dao.deleteBookmarkNotes(bookmarkId)
        } else {
            val type = contentType ?: dao.bibleBookmarkById(bookmarkId)?.notesContentType
            dao.saveBookmarkNote(bookmarkId, note, type?.name ?: notesContentType)
        }
        val bookmark = dao.bibleBookmarkById(bookmarkId)!!
        addLabels(bookmark)
        addText(bookmark)
        emitChange(BookmarkChange.NoteModified(bookmark.id, bookmark.notes, bookmark.notesContentType, bookmark.lastUpdatedOn.getTime()))
    }

    /** See [saveBibleBookmarkNote]. */
    suspend fun saveGenericBookmarkNote(bookmarkId: IdType, note: String?, contentType: TextContentType? = null): Unit = deferringEffects {
        requireOwn(bookmarkId)
        if(note == null) {
            dao.deleteGenericBookmarkNotes(bookmarkId)
        } else {
            val type = contentType ?: dao.genericBookmarkById(bookmarkId)?.notesContentType
            dao.saveGenericBookmarkNote(bookmarkId, note, type?.name ?: notesContentType)
        }
        val bookmark = dao.genericBookmarkById(bookmarkId)!!
        addLabels(bookmark)
        addText(bookmark)
        emitChange(BookmarkChange.NoteModified(bookmark.id, bookmark.notes, bookmark.notesContentType, bookmark.lastUpdatedOn.getTime()))
    }

    /**
     * Find bookmarks that would become orphaned (have no labels) when the specified labels are deleted
     */
    suspend fun findOrphanedBookmarks(labelIdsToDelete: List<IdType>): List<BaseBookmarkWithNotes> {
        val bookmarksToDelete = mutableListOf<BaseBookmarkWithNotes>()
        
        for (labelId in labelIdsToDelete) {
            val bibleBookmarks = dao.bookmarksWithLabel(labelId)
            for (bookmark in bibleBookmarks) {
                val allLabels = dao.labelsForBookmark(bookmark.id).map { it.id }
                if (allLabels.all { it in labelIdsToDelete }) {
                    bookmarksToDelete.add(bookmark)
                }
            }
            
            val genericBookmarks = dao.genericBookmarksWithLabel(labelId)
            for (bookmark in genericBookmarks) {
                val allLabels = dao.labelsForGenericBookmark(bookmark.id).map { it.id }
                if (allLabels.all { it in labelIdsToDelete }) {
                    bookmarksToDelete.add(bookmark)
                }
            }
        }
        
        return bookmarksToDelete.distinct()
    }

    suspend fun deleteLabels(labelIdList: List<IdType>, deleteOrphanedBookmarks: Boolean = false) = deferringEffects {
        requireOwn(*labelIdList.toTypedArray())
        if (deleteOrphanedBookmarks) {
            val bookmarksToDelete = findOrphanedBookmarks(labelIdList)
            if (bookmarksToDelete.isNotEmpty()) {
                deleteBookmarks(bookmarksToDelete)
            }
        }
        // Foreign keys clear the primary label and remove its links. The reader can apply the
        // same deletion to its cached bookmarks without fetching verse text for affected rows.
        rememberEntriesOf(labelIdList)
        dao.deleteLabelsByIds(labelIdList)
        val workspaceDao = DatabaseContainer.instance.workspaceDb.workspaceDao()
        for (labelId in labelIdList) {
            workspaceDao.deleteOverridesByLabelId(labelId)
        }
        emitChange(BookmarkChange.LabelsDeleted(labelIdList))
    }

    suspend fun bookmarksForVerseRange(verseRange: VerseRange, withLabels: Boolean = false, withText: Boolean = true): List<BibleBookmarkWithNotes> {
        val bookmarks = DatabaseContainer.keepOpen {
            dao.bookmarksForVerseRange(verseRange).also { if (withLabels) for (b in it) addLabels(b) }
        }
        if(withText) for (b in bookmarks) {
            addText(b)
        }
        return bookmarks
    }
    suspend fun genericBookmarksFor(document: Book, key: Key, withLabels: Boolean = false, withText: Boolean = true): List<GenericBookmarkWithNotes> {
        if (document.bookCategory == BookCategory.BIBLE) return emptyList()
        val bookmarks = DatabaseContainer.keepOpen {
            dao.genericBookmarksFor(document, key).also { if (withLabels) for (b in it) addLabels(b) }
        }
        if(withText) for (b in bookmarks) {
            addText(b)
        }
        return bookmarks
    }

    private suspend fun addLabels(b: BaseBookmarkWithNotes) {
        val bookmarkToLabels = dao.getBookmarkToLabelsForBookmark(b)
        if (b.id.isAddonId) for (link in bookmarkToLabels) {
            addonDao.linkLocalState(link.bookmarkId, link.labelId)?.let { link.expandContent = it.expandContent }
        }
        b.setBaseBookmarkToLabels(bookmarkToLabels)
        b.labelIds = bookmarkToLabels.map { it.labelId }
    }

    /** Never inside [DatabaseContainer.keepOpen]: the cipher unlock may wait for a replace, which may wait for that block. */
    internal suspend fun addText(b: BaseBookmarkWithNotes) = run {
        // Bookmark text reads the book: wait for the startup cipher unlock (no-op once unlocked).
        net.bible.service.startup.ReadingAppInit.awaitCipherUnlock()
        addTextUnlocked(b)
    }

    private suspend fun addTextUnlocked(b: BaseBookmarkWithNotes) = when(b) {
        is BibleBookmarkWithNotes -> addText(b)
        is GenericBookmarkWithNotes -> keepOpenForText(b.book) { addText(b) }
        else -> throw RuntimeException("Illegal type")
    }
    private suspend fun addText(b: GenericBookmarkWithNotes) {
        val book = b.book?: return
        try {
            val key = b.bookKey ?: book.getKey(b.key)
            val isWholePage = b.ordinalStart == null || b.ordinalEnd == null

            if (isWholePage) {
                // Whole-page bookmark: get full OSIS fragment for rendering
                b.osisFragment = OsisFragment(SwordContentFacade.readOsisFragment(book, key, strings = strings), key, book)
                // For oneliner preview, get text from beginning of page
                val ordinalRange = SwordContentFacade.ordinalRangeFor(book, key, strings = strings)
                val allTexts = SwordContentFacade.getTextWithinOrdinalsAsString(book, key, ordinalRange, strings = strings)
                // Use first text element as preview
                b.text = allTexts.firstOrNull()?.take(200)?.trim() ?: ""
                b.fullText = b.text
                b.startText = ""
                b.endText = ""
            } else {
                // Regular bookmark with ordinal range
                val verseTexts = SwordContentFacade.getTextWithinOrdinalsAsString(book, key, b.ordinalStart!!..b.ordinalEnd!!, strings = strings)
                addText(b, verseTexts, b.wholeVerse)
            }
        } catch (e: OsisError) {
            b.text = e.stringMsg
            return
        } catch (e: NoSuchKeyException) {
            b.text = e.message
            return
        }
    }

    private fun addText(b: BaseBookmarkWithNotes, texts: List<String>, wholeVerse: Boolean = false) {
        val result = computeBookmarkTexts(texts, b.startOffset, b.endOffset, wholeVerse) ?: run {
            b.startText = ""
            b.endText = ""
            b.text = strings.errorOccurred
            b.fullText = b.text
            return
        }
        b.startText = result.startText
        b.text = result.text
        b.endText = result.endText
        b.fullText = result.fullText
    }

    private fun addText(b: BibleBookmarkWithNotes) {
        val book = b.book ?: windowControl.defaultBibleDoc(false) as SwordBook? ?: return // last ?: return is needed for tests
        b.osisFragment =
            try {
                OsisFragment(SwordContentFacade.readOsisFragment(book, b.verseRange.toV11n(book.versification), strings = strings), b.verseRange, book)
            }
            catch (e: OsisError) {
                Log.e(TAG, "Error in getting content from $book for ${b.verseRange}")
                null
            }
        val verseTexts = b.verseRange.map {  SwordContentFacade.getCanonicalText(book, it, true, strings = strings, saxTextPolicy = saxTextPolicy) }
        val wholeVerse = b.wholeVerse || b.book == null
        addText(b, verseTexts, wholeVerse)
    }

    suspend fun labelById(id: IdType): Label? = dao.labelById(id)?.let { withAddonLocalState(it) }

    suspend fun getStudyPadTextEntriesForLabel(label: Label): List<StudyPadTextEntryWithText> =
        dao.studyPadTextEntriesByLabelId(label.id)

    suspend fun updateStudyPadTextEntry(entry: StudyPadTextEntry) = deferringEffects {
        requireOwn(entry.id, entry.labelId)
        dao.update(entry)
        val withText = dao.studyPadTextEntryById(entry.id)
        emitChange(BookmarkChange.StudyPadOrder(entry.labelId, withText, emptyList(), emptyList(), emptyList()))
    }

    /** Inserts a new bookmark-to-label link and announces it after the write succeeds. */
    suspend fun insertBookmarkToLabel(bookmarkToLabel: BaseBookmarkToLabel): Unit = deferringEffects {
        // Nothing is added to an add-on label, and an add-on bookmark is put into no label.
        requireOwn(bookmarkToLabel.labelId, bookmarkToLabel.bookmarkId)
        when (bookmarkToLabel) {
            is BibleBookmarkToLabel -> dao.insert(bookmarkToLabel)
            is GenericBookmarkToLabel -> dao.insertGenericBookmarkToLabels(listOf(bookmarkToLabel))
            else -> throw RuntimeException("Illegal type")
        }
        emitChange(BookmarkChange.BookmarkToLabelUpserted(bookmarkToLabel))
    }

    suspend fun updateBookmarkToLabel(bookmarkToLabel: BaseBookmarkToLabel) = deferringEffects {
        if (bookmarkToLabel.bookmarkId.isAddonId) {
            // Only the StudyPad expand state of an add-on link may change, and it is kept per device.
            val stored = getBookmarkToLabelRow(bookmarkToLabel) ?: refuseAddonWrite(bookmarkToLabel.bookmarkId)
            if (stored.orderNumber != bookmarkToLabel.orderNumber || stored.indentLevel != bookmarkToLabel.indentLevel) {
                refuseAddonWrite(bookmarkToLabel.bookmarkId)
            }
            addonDao.upsertLinkLocalState(AddonLinkLocalState(bookmarkToLabel.bookmarkId, bookmarkToLabel.labelId, bookmarkToLabel.expandContent))
            emitChange(BookmarkChange.BookmarkToLabelUpserted(bookmarkToLabel))
            return@deferringEffects
        }
        dao.update(bookmarkToLabel)
        emitChange(BookmarkChange.BookmarkToLabelUpserted(bookmarkToLabel))
    }

    suspend fun updateBibleBookmarkTimestamp(bookmarkId: IdType) {
        if (bookmarkId.isAddonId) return // read-only: its time stamp does not move
        dao.updateBibleBookmarkDate(dao.bibleBookmarkById(bookmarkId)!!.id)
    }

    suspend fun updateGenericBookmarkTimestamp(bookmarkId: IdType) {
        if (bookmarkId.isAddonId) return // read-only: its time stamp does not move
        dao.updateGenericBookmarkDate(dao.genericBookmarkById(bookmarkId)!!.id)
    }

    suspend fun getBibleBookmarkToLabel(bookmarkId: IdType, labelId: IdType): BibleBookmarkToLabel? = dao.getBibleBookmarkToLabel(bookmarkId, labelId)

    suspend fun getGenericBookmarkToLabel(bookmarkId: IdType, labelId: IdType): GenericBookmarkToLabel? = dao.getGenericBookmarkToLabel(bookmarkId, labelId)

    suspend fun getBookmarkToLabel(bookmark: BaseBookmarkWithNotes, labelId: IdType): BaseBookmarkToLabel? = dao.getBookmarkToLabel(bookmark, labelId)

    suspend fun getStudyPadById(journalTextEntryId: IdType): StudyPadTextEntryWithText? = dao.studyPadTextEntryById(journalTextEntryId)

    private suspend fun updateStudyPadTextEntries(studyPadTextEntries: List<StudyPadTextEntryWithText>) = dao.updateStudyPadTextEntries(studyPadTextEntries.map { it.studyPadTextEntryEntity })
    suspend fun deleteStudyPadTextEntry(textEntryId: IdType) = deferringEffects {
        requireOwn(textEntryId)
        val entry = dao.studyPadTextEntryById(textEntryId)!!
        dao.delete(entry.studyPadTextEntryEntity)
        emitChange(BookmarkChange.StudyPadTextEntryDeleted(textEntryId))
        sanitizeStudyPadOrder(entry.labelId)
    }

    private suspend fun sanitizeStudyPadOrder(labelId: IdType, updateAllInUi: Boolean = false) {
        // An add-on StudyPad keeps its module's order (read-only).
        if (labelId.isAddonId) {
            if (updateAllInUi) {
                // The expand state shown on this device ([AddonLinkLocalState]), as in the bookmark lists.
                val expand = addonDao.linkLocalStates(labelId).associate { it.bookmarkId to it.expandContent }
                val bible = dao.getBookmarkToLabelsForLabel(labelId).onEach { l -> expand[l.bookmarkId]?.let { l.expandContent = it } }
                val generic = dao.getGenericBookmarkToLabelsForLabel(labelId).onEach { l -> expand[l.bookmarkId]?.let { l.expandContent = it } }
                emitChange(BookmarkChange.StudyPadOrder(labelId, null, bible, generic, dao.studyPadTextEntriesByLabelId(labelId)))
            }
            return
        }
        // An own label an add-on collection links to (the device's paragraph-break label): its add-on links are not
        // renumbered (read-only, and they are not shown in an own StudyPad).
        val bookmarkToLabels = dao.getBookmarkToLabelsForLabel(labelId).filterNot { it.bookmarkId.isAddonId }
        val genericBookmarkToLabels = dao.getGenericBookmarkToLabelsForLabel(labelId).filterNot { it.bookmarkId.isAddonId }
        val studyPadTextEntries = dao.studyPadTextEntriesByLabelId(labelId)
        // Equal order numbers (legacy -1) are tied the way the StudyPad view shows them (StudyPadDocument.vue):
        // Bible bookmarks in the document's bookmark order, then generic bookmarks, then journal entries in
        // query order. Renumbering must not reorder the pad, since the cursor is a display index.
        val bibleRank = dao.bookmarksWithLabel(labelId).withIndex().associate { (i, b) -> b.id to i }
        val genericRank = dao.genericBookmarksWithLabel(labelId).withIndex().associate { (i, b) -> b.id to i }
        val journalRank = studyPadTextEntries.withIndex().associate { (i, e) -> e.id to i }
        val all = ArrayList<Any>()
        all.addAll(studyPadTextEntries)
        all.addAll(bookmarkToLabels)
        all.addAll(genericBookmarkToLabels)
        all.sortWith(
            compareBy<Any>(
                {
                    when (it) {
                        is BaseBookmarkToLabel -> it.orderNumber
                        is StudyPadTextEntryWithText -> it.orderNumber
                        else -> 0
                    }
                },
                {
                    when (it) {
                        is BibleBookmarkToLabel -> 0
                        is GenericBookmarkToLabel -> 1
                        else -> 2
                    }
                },
                {
                    when (it) {
                        is BibleBookmarkToLabel -> bibleRank[it.bookmarkId] ?: Int.MAX_VALUE
                        is GenericBookmarkToLabel -> genericRank[it.bookmarkId] ?: Int.MAX_VALUE
                        is StudyPadTextEntryWithText -> journalRank[it.id] ?: Int.MAX_VALUE
                        else -> 0
                    }
                },
            )
        )
        val changedBookmarkToLabels = mutableListOf<BibleBookmarkToLabel>()
        val changedGenericBookmarkToLabels = mutableListOf<GenericBookmarkToLabel>()
        val changedJournalTextEntries = mutableListOf<StudyPadTextEntryWithText>()

        for ((count, it) in all.withIndex()) {
            when (it) {
                is BibleBookmarkToLabel -> {
                    if(it.orderNumber != count) {
                        it.orderNumber = count
                        changedBookmarkToLabels.add(it)
                    }
                }
                is GenericBookmarkToLabel -> {
                    if(it.orderNumber != count) {
                        it.orderNumber = count
                        changedGenericBookmarkToLabels.add(it)
                    }
                }
                is StudyPadTextEntryWithText -> {
                    if(it.orderNumber != count) {
                        it.orderNumber = count
                        changedJournalTextEntries.add(it)
                    }
                }
            }
        }
        dao.updateBibleBookmarkToLabels(changedBookmarkToLabels)
        dao.updateGenericBookmarkToLabels(changedGenericBookmarkToLabels)
        dao.updateStudyPadTextEntries(changedJournalTextEntries.map { it.studyPadTextEntryEntity })
        if(updateAllInUi || changedBookmarkToLabels.size > 0 || changedGenericBookmarkToLabels.size > 0 || changedJournalTextEntries.size > 0) {
            emitChange(BookmarkChange.StudyPadOrder(
                    labelId,
                    null,
                    if(updateAllInUi) bookmarkToLabels else changedBookmarkToLabels,
                    if(updateAllInUi) genericBookmarkToLabels else changedGenericBookmarkToLabels,
                    if(updateAllInUi) studyPadTextEntries else changedJournalTextEntries
                ))
        }
    }

    private suspend fun sanitizeStudyPadOrder(bookmark: BaseBookmarkWithNotes) {
        for (it in dao.labelsForBookmark(bookmark)) {
            sanitizeStudyPadOrder(it.id)
        }
    }

    private suspend fun incrementOrderNumbersFrom(labelId: IdType, fromOrder: Int, newStudyPadTextEntry: StudyPadTextEntryWithText? = null) {
        // Add-on links (to the device's paragraph-break label) are read-only, as in [sanitizeStudyPadOrder].
        val bookmarkToLabels = dao.getBookmarkToLabelsForLabel(labelId).filter { it.orderNumber >= fromOrder && !it.bookmarkId.isAddonId }.onEach { it.orderNumber++ }
        val genericBookmarkToLabels = dao.getGenericBookmarkToLabelsForLabel(labelId).filter { it.orderNumber >= fromOrder && !it.bookmarkId.isAddonId }.onEach { it.orderNumber++ }
        val studyPadTextEntries = dao.studyPadTextEntriesByLabelId(labelId)
            .filter { it.orderNumber >= fromOrder && it.id != newStudyPadTextEntry?.id }
            .onEach { it.orderNumber++ }

        dao.updateBibleBookmarkToLabels(bookmarkToLabels)
        dao.updateGenericBookmarkToLabels(genericBookmarkToLabels)
        updateStudyPadTextEntries(studyPadTextEntries)

        if (newStudyPadTextEntry != null || bookmarkToLabels.isNotEmpty() || genericBookmarkToLabels.isNotEmpty() || studyPadTextEntries.isNotEmpty()) {
            emitChange(BookmarkChange.StudyPadOrder(
                labelId = labelId,
                newStudyPadTextEntry = newStudyPadTextEntry,
                bookmarkToLabelsOrderChanged = bookmarkToLabels,
                genericBookmarkToLabelsOrderChanged = genericBookmarkToLabels,
                studyPadOrderChanged = studyPadTextEntries
            ))
        }
    }

    private suspend fun updateStudyPadCursorIfNeeded(labelId: IdType, orderNumber: Int) {
        val workspaceSettings = windowControl.windowRepository?.workspaceSettings ?: return
        val changed = workspaceSettings.updateStudyPadCursor(labelId) { cursor ->
            if (cursor != null && cursor >= orderNumber) cursor + 1 else null
        }
        if (changed) {
            afterBridge { WorkspaceChanges.notifySettingsEdited() }
        }
    }

    suspend fun createStudyPadEntry(labelId: IdType, entryOrderNumber: Int) = deferringEffects {
        requireOwn(labelId)
        val entry = StudyPadTextEntryWithText(labelId = labelId, orderNumber = entryOrderNumber + 1, contentType = TextContentType.valueOf(notesContentType))

        dao.insert(entry.studyPadTextEntryEntity)
        dao.insert(entry.studyPadTextEntryTextEntity)

        incrementOrderNumbersFrom(labelId, entryOrderNumber + 1, newStudyPadTextEntry = entry)
        updateStudyPadCursorIfNeeded(labelId, entryOrderNumber + 1)
    }

    suspend fun createStudyPadEntryWithText(
        labelId: IdType,
        orderNumber: Int? = null,
        text: String,
        contentType: TextContentType? = null,
        sourcePromptId: IdType? = null,
        indentLevel: Int = 0
    ): StudyPadTextEntryWithText = deferringEffects {
        requireOwn(labelId)
        val actualOrderNumber = orderNumber ?: dao.countStudyPadEntities(labelId)

        val entry = StudyPadTextEntryWithText(
            labelId = labelId,
            orderNumber = actualOrderNumber,
            indentLevel = indentLevel,
            text = text,
            contentType = contentType,
            sourcePromptId = sourcePromptId
        )

        dao.insert(entry.studyPadTextEntryEntity)
        dao.insert(entry.studyPadTextEntryTextEntity)

        incrementOrderNumbersFrom(labelId, actualOrderNumber, newStudyPadTextEntry = entry)
        updateStudyPadCursorIfNeeded(labelId, actualOrderNumber)

        entry
    }

    suspend fun removeBibleBookmarkLabel(bookmarkId: IdType, labelId: IdType) = deferringEffects {
        val bookmark = dao.bibleBookmarkById(bookmarkId)!!
        val labels = dao.labelsForBookmark(bookmark).filter { it.id != labelId }
        addOrUpdateBookmark(bookmark, labels.map { it.id }.toSet())
        Unit
    }

    suspend fun removeGenericBookmarkLabel(bookmarkId: IdType, labelId: IdType) = deferringEffects {
        val bookmark = dao.genericBookmarkById(bookmarkId)!!
        val labels = dao.labelsForBookmark(bookmark).filter { it.id != labelId }
        addOrUpdateBookmark(bookmark, labels.map { it.id }.toSet())
        Unit
    }

    suspend fun getNextLabel(label: Label): Label {
        val allLabels = dao.allLabelsSortedByName().filter { !it.isSpecialLabel }
        val thisIndex = allLabels.indexOf(label)
        return try {allLabels[thisIndex+1]} catch (e: IndexOutOfBoundsException) {allLabels[0]}
    }

    suspend fun getPrevLabel(label: Label): Label {
        val allLabels = dao.allLabelsSortedByName().filter { !it.isSpecialLabel }
        val thisIndex = allLabels.indexOf(label)
        return try {allLabels[thisIndex-1]} catch (e: IndexOutOfBoundsException) {allLabels[allLabels.size - 1]}
    }

    suspend fun updateOrderNumbers(
        labelId: IdType,
        bookmarksToLabels: List<BibleBookmarkToLabel>,
        genericBookmarksToLabels: List<GenericBookmarkToLabel>,
        studyPadTextEntries: List<StudyPadTextEntryWithText>
    ) = deferringEffects {
        requireOwn(labelId, *(bookmarksToLabels.map { it.bookmarkId } + genericBookmarksToLabels.map { it.bookmarkId } +
            studyPadTextEntries.map { it.id }).toTypedArray())
        dao.updateStudyPadTextEntries(studyPadTextEntries.map { it.studyPadTextEntryEntity })
        dao.updateBibleBookmarkToLabels(bookmarksToLabels)
        dao.updateGenericBookmarkToLabels(genericBookmarksToLabels)
        emitChange(BookmarkChange.StudyPadOrder(labelId, null, bookmarksToLabels, genericBookmarksToLabels, studyPadTextEntries))
    }

    suspend fun setAsPrimaryLabelForBible(bookmarkId: IdType, labelId: IdType) = deferringEffects {
        requireOwn(bookmarkId, labelId)
        val bookmark = dao.bibleBookmarkById(bookmarkId)?: return@deferringEffects
        bookmark.primaryLabelId = labelId
        addOrUpdateBookmark(bookmark)
        Unit
    }

    suspend fun setAsPrimaryLabelForGeneric(bookmarkId: IdType, labelId: IdType) = deferringEffects {
        requireOwn(bookmarkId, labelId)
        val bookmark = dao.genericBookmarkById(bookmarkId)?: return@deferringEffects
        bookmark.primaryLabelId = labelId
        addOrUpdateBookmark(bookmark)
        Unit
    }

    /** [contentType] is the type of [text]; null keeps that of the entry. An AI edit may have changed it since an editor was opened (#4422). */
    suspend fun updateStudyPadTextEntryText(id: IdType, text: String, contentType: TextContentType? = null) = deferringEffects {
        requireOwn(id)
        val textEntry = StudyPadTextEntryText(id, text)
        if (contentType == null || dao.studyPadTextEntryById(id)?.contentType == contentType) dao.update(textEntry)
        else dao.updateStudyPadTextEntryText(textEntry, contentType)
        val withText = dao.studyPadTextEntryById(id)!!
        emitChange(BookmarkChange.StudyPadOrder(withText.labelId, withText, emptyList(), emptyList(), emptyList()))
    }

    // ---- Add-on bookmark collections (#4162) ----------------------------------------------------------------------
    // Rows imported from an AND_BIBLE add-on module carry the add-on id tag ([isAddonId]) and are strictly read-only:
    // every write entry above refuses to change them or to make any new association with them ([requireOwn],
    // [requireNoAddonLabel], [AddonReadOnlyException]): no label, note, StudyPad entry or primary label on an add-on
    // bookmark, and no add-on label on a user bookmark. So no user row ever references an add-on row, and add-on rows
    // never leave the device (see AddonRowsExclusion). Only favourite and StudyPad expand state of add-on rows can be
    // changed; they are kept per device, outside the synced tables. "Copy to my labels" ([copyAddonLabel]) makes new
    // user rows that reference nothing of the add-on.

    private val addonDao get() = bookmarkDb.addonCollectionDao()

    /** Whether [id] is a label provided by an add-on collection module. */
    suspend fun isAddonLabel(id: IdType): Boolean = id.isAddonId && addonDao.isAddonLabel(id)

    /** Whether [id] is a (Bible or generic) bookmark provided by an add-on collection module. */
    suspend fun isAddonBookmark(id: IdType): Boolean = id.isAddonId && addonDao.isAddonBookmark(id)

    /** The initials of the add-on module that provides label [id], or null for the user's own labels. */
    suspend fun addonModuleOfLabel(id: IdType): String? = if (id.isAddonId) addonDao.moduleOfLabel(id) else null

    /** The display name of add-on module [initials] (its description), or the initials when it is not installed. */
    fun addonModuleName(initials: String): String =
        org.crosswire.jsword.book.Books.installed().getBook(initials)?.name?.takeIf { it.isNotBlank() } ?: initials

    /** Module display names of every add-on label by label id, for label lists ("Name · Module"). */
    suspend fun addonLabelModuleNames(): Map<IdType, String> =
        addonDao.addonLabelModules().associate { it.labelId to addonModuleName(it.moduleInitials) }

    /** Tells the user that a write to add-on content was refused (never a silent no-op): the `addon_read_only` toast. */
    fun reportAddonReadOnly(e: AddonReadOnlyException) {
        val module = e.moduleInitials.takeIf { it.isNotEmpty() }
        net.bible.android.control.event.UserMessages.toast(
            if (module == null) strings.addonReadOnlyUnknown else strings.addonReadOnly(addonModuleName(module))
        )
    }

    /** Tells the user that "Copy to my labels" failed. */
    fun reportAddonCopyFailed() {
        net.bible.android.control.event.UserMessages.toast(strings.addonLabelCopyFailed)
    }

    private suspend fun refuseAddonWrite(id: IdType): Nothing {
        val module = addonDao.moduleOfLabel(id) ?: addonDao.moduleOfBookmark(id) ?: ""
        Log.w(TAG, "Refused a write to add-on collection row $id ($module)")
        throw AddonReadOnlyException(module)
    }

    /** Throws [AddonReadOnlyException] when [labelIds] contains an add-on label (it is never put on a user bookmark). */
    private suspend fun requireNoAddonLabel(labelIds: Collection<IdType>) {
        labelIds.firstOrNull { it.isAddonId }?.let { refuseAddonWrite(it) }
    }

    /**
     * Throws [AddonReadOnlyException] when any of [ids] is an add-on collection row: for a UI that is about to offer an
     * edit (the label chooser) and refuses up front instead of after the user's choice.
     */
    suspend fun requireOwnRows(vararg ids: IdType) = requireOwn(*ids)

    /** Throws [AddonReadOnlyException] when any of [ids] is an add-on collection row. */
    private suspend fun requireOwn(vararg ids: IdType?) {
        ids.firstOrNull { it != null && it.isAddonId }?.let { refuseAddonWrite(it) }
    }

    private suspend fun withAddonLocalState(labels: List<Label>): List<Label> {
        if (labels.none { it.id.isAddonId }) return labels
        val favourites = addonDao.favouriteAddonLabelIds().toSet()
        return labels.map { if (it.id.isAddonId) it.copy(favourite = it.id in favourites) else it }
    }

    private suspend fun withAddonLocalState(label: Label): Label =
        if (!label.id.isAddonId) label else label.copy(favourite = addonDao.labelLocalState(label.id)?.favourite == true)

    /** An "update" of an add-on label: only its favourite flag may change, and it is stored on this device only. */
    private suspend fun updateAddonLabelLocalState(label: Label): Label {
        val stored = dao.labelById(label.id) ?: refuseAddonWrite(label.id)
        if (label.new || stored.copy(favourite = label.favourite) != label.copy(name = label.name, new = false)) {
            refuseAddonWrite(label.id)
        }
        addonDao.upsertLabelLocalState(AddonLabelLocalState(label.id, label.favourite))
        val updated = stored.copy(favourite = label.favourite)
        emitChange(BookmarkChange.LabelUpserted(updated))
        return updated
    }

    private suspend fun getBookmarkToLabelRow(link: BaseBookmarkToLabel): BaseBookmarkToLabel? = when (link) {
        is BibleBookmarkToLabel -> dao.getBibleBookmarkToLabel(link.bookmarkId, link.labelId)
        is GenericBookmarkToLabel -> dao.getGenericBookmarkToLabel(link.bookmarkId, link.labelId)
        else -> null
    }

    /**
     * "Bookmark this verse" on add-on bookmark [addonBookmarkId]: a new, unsaved own bookmark of exactly its range
     * (verses, offsets, whole-verse flag and document), with nothing else of it (no note, label, icon or edit action).
     * The add-on bookmark stays as it is; both are shown, as any two bookmarks of one verse are. The caller saves it
     * (with the workspace's auto-assign labels). Null when [addonBookmarkId] is not an add-on bookmark here.
     *
     * A Bible bookmark's document is [windowBible] (the Bible of the window the user tapped in, like any new
     * bookmark), else the add-on row's own book, else none. Callers pass `pageManager.currentBible` (the window's last
     * Bible, also when it shows a commentary), intentionally unlike a text-selection bookmark. Generic bookmarks keep the row's document.
     */
    suspend fun newOwnBookmarkLike(addonBookmarkId: IdType, windowBible: AbstractPassageBook? = null): BaseBookmarkWithNotes? {
        if (!addonBookmarkId.isAddonId) return null
        val now = DbDate(kotlin.time.Clock.System.now().toEpochMilliseconds())
        dao.bibleBookmarkById(addonBookmarkId)?.let { addon ->
            return ownBibleBookmarkLike(addon, windowBible, now)
        }
        dao.genericBookmarkById(addonBookmarkId)?.let { addon ->
            return addon.copy(id = IdType(), createdAt = now, lastUpdatedOn = now, primaryLabelId = null, notes = null,
                playbackSettings = null, customIcon = null, editAction = null, sourcePromptId = null,
                notesContentType = null, notesSourcePromptId = null, new = true)
        }
        return null
    }

    /**
     * "Copy to my labels": a new ordinary label (synced, editable) with the add-on label [labelId]'s name (made
     * unique with [CoreStrings.addonLabelCopyName]; the add-on label's own name counts as taken), colour, styles, type
     * and icon, and new copies (new ids) of its bookmarks with their notes, StudyPad positions and the expand state
     * shown on this device, and of its StudyPad text entries. The author's AI provenance (prompt ids) is not copied.
     * The add-on label stays. Throws [IllegalArgumentException] for a label that is not an add-on label.
     */
    suspend fun copyAddonLabel(labelId: IdType): Label = deferringEffects {
        if (!isAddonLabel(labelId)) throw IllegalArgumentException("Not an add-on label: $labelId")
        val source = dao.labelById(labelId) ?: throw IllegalArgumentException("No label $labelId")
        val taken = dao.allLabelsSortedByName().map { it.name }.toSet()
        // Bounded: a translation that does not change the name must not loop forever.
        val name = generateSequence(source.name) { strings.addonLabelCopyName(it) }.take(50).firstOrNull { it !in taken }
            ?: generateSequence(2) { it + 1 }.map { "${source.name} $it" }.first { it !in taken }
        val label = source.copy(id = IdType(), name = name, favourite = false)
        // One transaction: a failure leaves no half-made (synced) label.
        val newBookmarks = bookmarkDb.useWriterConnectionMarked { conn -> conn.inTransaction { copyAddonLabelRows(labelId, label) } }
        emitChange(BookmarkChange.LabelUpserted(label))
        for (b in newBookmarks) { addText(b); addLabels(b) }
        if (newBookmarks.isNotEmpty()) emitChange(BookmarkChange.BookmarksUpserted(newBookmarks))
        label
    }

    private suspend fun copyAddonLabelRows(labelId: IdType, label: Label): List<BaseBookmarkWithNotes> {
        dao.insert(label)
        val now = DbDate(kotlin.time.Clock.System.now().toEpochMilliseconds())
        val newBookmarks = mutableListOf<BaseBookmarkWithNotes>()
        suspend fun shownExpand(link: BaseBookmarkToLabel) = addonDao.linkLocalState(link.bookmarkId, link.labelId)?.expandContent ?: link.expandContent
        for (b in dao.bookmarksWithLabel(labelId)) {
            val copy = b.copy(id = IdType(), createdAt = now, lastUpdatedOn = now, primaryLabelId = label.id, playbackSettings = null,
                sourcePromptId = null, notesSourcePromptId = null)
            dao.insert(copy.bookmarkEntity)
            copy.noteEntity?.let { dao.insert(it) }
            val links = dao.getBookmarkToLabelsForBookmark(b.id)
            dao.insertBookmarkToLabels(links.filter { it.labelId == labelId || it.labelId == PARAGRAPH_BREAK_LABEL_ID }.map {
                BibleBookmarkToLabel(copy.id, if (it.labelId == labelId) label.id else it.labelId, it.orderNumber, it.indentLevel, shownExpand(it))
            })
            newBookmarks += copy
        }
        for (b in dao.genericBookmarksWithLabel(labelId)) {
            val copy = b.copy(id = IdType(), createdAt = now, lastUpdatedOn = now, primaryLabelId = label.id, playbackSettings = null,
                sourcePromptId = null, notesSourcePromptId = null)
            dao.insert(copy.bookmarkEntity)
            copy.noteEntity?.let { dao.insert(it) }
            val links = dao.getGenericBookmarkToLabelsForBookmark(b.id)
            dao.insertGenericBookmarkToLabels(links.filter { it.labelId == labelId || it.labelId == PARAGRAPH_BREAK_LABEL_ID }.map {
                GenericBookmarkToLabel(copy.id, if (it.labelId == labelId) label.id else it.labelId, it.orderNumber, it.indentLevel, shownExpand(it))
            })
            newBookmarks += copy
        }
        for (entry in dao.studyPadTextEntriesByLabelId(labelId)) {
            val copy = entry.copy(id = IdType(), labelId = label.id)
            dao.insert(copy.studyPadTextEntryEntity)
            dao.insert(copy.studyPadTextEntryTextEntity)
        }
        return newBookmarks
    }

    companion object {
        const val LABEL_NO_EXTRA = "labelNo"
        private const val TAG = "BookmarkControl"
        private val SPECIAL_LABEL_LOCK = Mutex()
    }

}

/** Display texts computed for a bookmark: the unselected prefix, the selected text, the
 *  unselected suffix, and the combined full text. */
@VisibleForTesting
data class BookmarkTexts(
    val startText: String,
    val text: String,
    val endText: String,
    val fullText: String,
)

/**
 * Splits the given verse [texts] into the unselected prefix ([BookmarkTexts.startText]), the
 * selected text ([BookmarkTexts.text]) and the unselected suffix ([BookmarkTexts.endText]) using
 * the bookmark's character offsets.
 *
 * [startOffset]/[endOffset] originate from the WebView text selection (or imported/synced data) and
 * may be out of range relative to the current verse text — e.g. when the bookmark was created against
 * a different module revision, or from invalid stored data (a negative offset has been observed in
 * the wild, causing StringIndexOutOfBoundsException). The offsets are therefore clamped to valid
 * bounds so rendering never throws. For in-range offsets the result is identical to slicing directly.
 *
 * Returns `null` when there is no verse text to render (caller substitutes an error message).
 */
@VisibleForTesting
fun computeBookmarkTexts(
    texts: List<String>,
    startOffset: Int?,
    endOffset: Int?,
    wholeVerse: Boolean,
): BookmarkTexts? {
    val firstVerse = texts.firstOrNull() ?: return null
    val start0 = (if (wholeVerse) 0 else startOffset ?: 0).coerceIn(0, firstVerse.length)
    return if (texts.size == 1) {
        val end0 = (if (wholeVerse) firstVerse.length else endOffset ?: firstVerse.length)
            .coerceIn(start0, firstVerse.length)
        bookmarkTexts(firstVerse.substring(0, start0), firstVerse.substring(start0, end0), firstVerse.substring(end0))
    } else {
        val startSelection = firstVerse.substring(start0)
        val lastVerse = texts.last()
        val end0 = (if (wholeVerse) lastVerse.length else endOffset ?: lastVerse.length)
            .coerceIn(0, lastVerse.length)
        val endSelection = lastVerse.substring(0, end0)
        val middleVerses = if (texts.size > 2) texts.slice(1 until texts.size - 1).joinToString(" ") else ""
        bookmarkTexts(firstVerse.substring(0, start0), "$startSelection$middleVerses$endSelection", lastVerse.substring(end0))
    }
}

/** The texts to show for the parts of the verse text, which are cut with the page's offsets and can still hold its gaps. */
private fun bookmarkTexts(start: String, selection: String, end: String): BookmarkTexts {
    val startText = start.withoutPageGapsBeforeText()
    val text = selection.withoutPageGaps().trim()
    val endText = end.withoutPageGapsAfterText()
    return BookmarkTexts(startText, text, endText, "$start$selection$end".withoutPageGaps().trim())
}


/**
 * The new own copy of add-on Bible bookmark [addon] for "Bookmark this verse": same range, none of its note, label,
 * icon or edit action. Its document is [windowBible] (the Bible of the window where the user tapped), else the add-on
 * row's own book, else none.
 */
internal fun ownBibleBookmarkLike(addon: BibleBookmarkWithNotes, windowBible: AbstractPassageBook?, now: DbDate): BibleBookmarkWithNotes =
    addon.copy(id = IdType(), createdAt = now, lastUpdatedOn = now, primaryLabelId = null, notes = null,
        playbackSettings = null, customIcon = null, editAction = null, sourcePromptId = null,
        notesContentType = null, notesSourcePromptId = null, type = null, new = true,
        book = windowBible ?: addon.book)
