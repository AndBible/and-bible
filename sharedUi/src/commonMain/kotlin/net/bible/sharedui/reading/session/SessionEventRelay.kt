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

@file:OptIn(kotlin.experimental.ExperimentalObjCRefinement::class)

package net.bible.sharedui.reading.session

import kotlin.concurrent.Volatile
import kotlinx.coroutines.launch
import kotlinx.serialization.serializer
import net.bible.android.common.toV11n
import net.bible.android.control.bookmark.BookmarkChange
import net.bible.android.control.document.DocumentChanges
import net.bible.android.control.page.BibleDocument
import net.bible.android.control.page.ClientAiDocMarker
import net.bible.android.control.page.ClientBibleBookmark
import net.bible.android.control.page.ClientBookmarkLabel
import net.bible.android.control.page.ClientGenericBookmark
import net.bible.android.control.page.Document
import net.bible.android.control.page.MemorizeDocument
import net.bible.android.control.page.MyNotesDocument
import net.bible.android.control.page.StudyPadDocument
import net.bible.android.control.page.window.Window
import net.bible.android.control.page.window.WindowChange
import net.bible.android.control.page.window.WindowStateServiceImpl
import net.bible.android.control.page.window.WorkspaceChange
import net.bible.android.control.page.window.WorkspaceChanges
import net.bible.android.control.progress.ProgressChange
import net.bible.android.control.progress.ProgressControl
import net.bible.android.database.bookmarks.BookmarkEntities
import net.bible.android.database.bookmarks.KJVA
import net.bible.android.database.bookmarks.UNLABELED_LABEL_ID
import net.bible.android.database.json
import net.bible.sharedcore.bibleview.BibleViewEvents
import net.bible.sharedcore.bibleview.JsCall
import net.bible.sharedcore.bibleview.JsExpr
import net.bible.sharedcore.event.Events
import net.bible.sharedcore.event.Subscriptions
import net.bible.sharedcore.platform.OrderedLauncher
import net.bible.service.common.ReadingProgressSettings
import net.bible.service.db.DatabaseContainer
import net.bible.service.sword.SwordDocumentFacade
import net.bible.service.sword.mydocument.MyDocumentBookManager
import net.bible.service.sword.mydocument.MyDocumentChange
import org.crosswire.jsword.book.sword.SwordBook
import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.passage.VerseRange
import org.crosswire.jsword.versification.Versification
import org.koin.mp.KoinPlatform

/** What [SessionEventRelay] needs from the platform view for window changes (WebView, tilt scroll, offsets). */
@kotlin.native.HiddenFromObjC
interface SessionEventRelayPlatform {
    /** This window became (or stopped being) the active one: notifications and tilt scrolling follow it. */
    fun onActiveWindowChanged(isThisWindowActive: Boolean)

    fun updateOffsets(immediate: Boolean)

    /** A window layout configuration change: the next load-time check must re-read the windows. */
    fun markWindowsCheckNeeded()

    fun updateConfig()
}

/**
 * Forwards the controller change streams that concern one reading window (bookmarks, windows,
 * read status, memorization, reading-progress settings, AI document pages, workspace-settings edits, the knowledge
 * graph) to JS. Moved out of Android's `BibleView`; [start] and [stop] are called where `BibleView.listenEvents` flips.
 *
 * Handlers run on the emitter's thread like the subscribers they replace, except knowledge graph changes (main thread);
 * bookmark and AI document page changes are handled in order on [BibleWindowSession.scope]. [stop] cancels the
 * subscriptions only: their jobs already queued keep running until the session is disposed
 * ([BibleWindowSession.dispose] cancels its scope).
 */
@kotlin.native.HiddenFromObjC
class SessionEventRelay(
    private val session: BibleWindowSession,
    private val documentLoader: DocumentLoader,
    private val platform: SessionEventRelayPlatform,
    private val windowChanges: () -> Events<WindowChange> = {
        KoinPlatform.getKoin().get<WindowStateServiceImpl>().windowChanges
    },
    private val progressChanges: Events<ProgressChange> = ProgressControl.changes,
    private val readingProgressSettingsChanged: Events<Unit> = ReadingProgressSettings.changed,
    private val aiDocChanges: Events<MyDocumentChange> = MyDocumentBookManager.changes,
    private val bookmarkChangeEvents: () -> Events<BookmarkChange> = { session.bookmarkControl.changes },
    /** A provider: [WorkspaceChanges.changes] is replaced by its test reset. */
    private val workspaceChanges: () -> Events<WorkspaceChange> = { WorkspaceChanges.changes },
    /** A provider for the same reason: [DocumentChanges] replaces its streams on a test reset. */
    private val knowledgeGraphChanges: () -> Events<Unit> = { DocumentChanges.knowledgeGraphChanged },
) {
    private val subscriptions = Subscriptions()
    private val bookmarkChanges by lazy { OrderedLauncher(session.scope) }
    private val aiDocPageChanges by lazy { OrderedLauncher(session.scope) }
    private val syncedProgress by lazy { OrderedLauncher(session.scope) }
    @Volatile private var started = false

    private val window: Window get() = session.window
    private val firstDocument get() = session.firstDocument
    private fun emit(call: JsCall) = session.emit(call)

    fun start() {
        if (started) return
        started = true
        subscriptions.add(windowChanges().subscribe { change ->
            when (change) {
                is WindowChange.ActiveWindowChanged -> onActiveWindowChanged(change.window)
                WindowChange.WindowsChanged -> onWindowsChanged()
                WindowChange.RestoreButtonsChanged -> platform.updateOffsets(false)
                WindowChange.LayoutConfigurationChanged -> platform.markWindowsCheckNeeded()
            }
        })
        subscriptions.add(progressChanges.subscribe { change ->
            when (change) {
                is ProgressChange.Memorization -> onMemorizationChanged(change)
                is ProgressChange.ChapterReadStatus -> onChapterReadStatusChanged(change)
                is ProgressChange.ActiveCycle -> onActiveCycleChanged()
                is ProgressChange.Synced -> onProgressSynced(change)
            }
        })
        subscriptions.add(readingProgressSettingsChanged.subscribe { onReadingProgressSettingsChanged() })
        subscriptions.add(bookmarkChangeEvents().subscribe { change ->
            documentLoader.favouriteLabels.apply(change)
            sendNowAndAfterLoad { bookmarkChanges.launch("bibleview-bookmarks-${window.id}") { onBookmarkChange(change) } }
        })
        subscriptions.add(aiDocChanges.subscribe {
            if (it is MyDocumentChange.AiDocPages) {
                sendNowAndAfterLoad { aiDocPageChanges.launch("bibleview-ai-docs-${window.id}") { onAiDocPagesChanged(it) } }
            }
        })
        // The config carries workspace settings (StudyPad cursors, recent and auto-assign labels, compare hiding):
        // re-send it after an edit. Until #4285 only Android's BibleView listened, so iOS/desktop never moved the cursor.
        subscriptions.add(workspaceChanges().subscribe { if (it == WorkspaceChange.SettingsEdited) platform.updateConfig() })
        // The config says what the knowledge graph offers. Its change is found on a background thread, and the config
        // reads view state; `started` drops a change that was still on its way when the relay stopped.
        subscriptions.add(knowledgeGraphChanges().subscribeOnMain { if (started) platform.updateConfig() })
    }

    /** A document being loaded may have been read before the change: it is sent again after it ([ChangesDuringLoad]). */
    private fun sendNowAndAfterLoad(queue: () -> Unit) = documentLoader.changesDuringLoad.send(queue)

    fun stop() {
        if (!started) return
        started = false
        subscriptions.cancelAll()
    }

    private fun onActiveWindowChanged(activeWindow: Window) {
        platform.onActiveWindowChanged(window == activeWindow)
        documentLoader.updateActive()
    }

    private fun onWindowsChanged() {
        if (window.isVisible) {
            platform.updateOffsets(true)
            platform.updateConfig()
        }
    }

    private fun onAiDocPagesChanged(change: MyDocumentChange.AiDocPages) {
        // For Bible documents, convert ordinals to target versification.
        // For all other documents, pass markers as-is — Vue.js filters by sourceBookInitials/Key.
        val v11n = (firstDocument as? BibleDocument)?.swordBook?.versification

        if (change.markers.isNotEmpty()) {
            val markerStr = change.markers.map { ClientAiDocMarker(it, v11n).asJson }.joinToString(",", "[", "]")
            emit(BibleViewEvents.addOrUpdateAiDocMarkers(JsExpr(markerStr)))
        }
        if (change.deletedPageIds.isNotEmpty()) {
            emit(BibleViewEvents.deleteAiDocMarkers(change.deletedPageIds.map { it.toString() }))
        }
    }

    /** Emits bookmark changes to the reading view after any required suspend reads. */
    private suspend fun onBookmarkChange(change: BookmarkChange) {
        when (change) {
            is BookmarkChange.BookmarksUpserted -> {
                val document = firstDocument

                val clientBookmarks = change.bookmarks.map {
                    when (it) {
                        is BookmarkEntities.BibleBookmarkWithNotes ->
                            ClientBibleBookmark(
                                it,
                                when (document) {
                                    is BibleDocument -> document.swordBook.versification
                                    is MyNotesDocument -> KJVA
                                    else -> null
                                }
                            )

                        is BookmarkEntities.GenericBookmarkWithNotes -> ClientGenericBookmark(it)
                        else -> throw RuntimeException("Invalid type")
                    }
                }.map { it.asJson }

                val bookmarkStr = clientBookmarks.joinToString(",", "[", "]")
                emit(BibleViewEvents.addOrUpdateBookmarks(JsExpr(bookmarkStr)))
            }
            is BookmarkChange.NoteModified -> {
                emit(BibleViewEvents.bookmarkNoteModified(change.bookmarkId.toString(), change.lastUpdatedOn, change.notes, change.contentType?.name))
            }
            is BookmarkChange.StudyPadOrder -> {
                val doc = firstDocument
                if(doc !is StudyPadDocument || doc.label.id != change.labelId) return
                val studyPadTextEntryJson = json.encodeToString(serializer(), change.newStudyPadTextEntry)
                val bookmarkToLabels = json.encodeToString(serializer(), change.bookmarkToLabelsOrderChanged)
                val genericBookmarkToLabels = json.encodeToString(serializer(), change.genericBookmarkToLabelsOrderChanged)
                val studyPadItems = json.encodeToString(serializer(), change.studyPadOrderChanged)
                emit(BibleViewEvents.addOrUpdateStudyPad(JsExpr(studyPadTextEntryJson), JsExpr(bookmarkToLabels), JsExpr(genericBookmarkToLabels), JsExpr(studyPadItems)))
            }
            is BookmarkChange.BookmarkToLabelUpserted -> {
                val doc = firstDocument
                // A local val: `change.bookmarkToLabel` is a property from another module, so it is never smart-cast,
                // and serializer() would resolve the (unserializable) interface instead of the concrete subclass (#4088).
                val bookmarkToLabel = change.bookmarkToLabel
                if(doc !is StudyPadDocument || doc.label.id != bookmarkToLabel.labelId) return
                val bookmarkToLabelStr = when(bookmarkToLabel) {
                    is BookmarkEntities.BibleBookmarkToLabel -> json.encodeToString(serializer(), bookmarkToLabel)
                    is BookmarkEntities.GenericBookmarkToLabel -> json.encodeToString(serializer(), bookmarkToLabel)
                    else -> throw RuntimeException("Illegal type")
                }
                emit(BibleViewEvents.addOrUpdateBookmarkToLabel(JsExpr(bookmarkToLabelStr)))
            }
            is BookmarkChange.StudyPadTextEntryDeleted -> {
                if(firstDocument !is StudyPadDocument) return
                emit(BibleViewEvents.deleteStudyPadTextEntry(change.studyPadTextEntryId.toString()))
            }
            is BookmarkChange.LabelUpserted -> {
                val workspaceId = session.windowControl.windowRepository.id
                documentLoader.labelOverrides = DatabaseContainer.keepOpen {
                    DatabaseContainer.instance.workspaceDb.workspaceDao().labelOverrides(workspaceId)
                }.associateBy { it.labelId }
                val overriddenLabel = change.label.withStyleOverrides(documentLoader.labelOverrides[change.label.id])
                val labelStr = json.encodeToString(serializer(), ClientBookmarkLabel(overriddenLabel))
                emit(BibleViewEvents.updateLabels(JsExpr("[$labelStr]")))
            }
            is BookmarkChange.BookmarksDeleted -> {
                val bookmarkIds = json.encodeToString(serializer(), change.bookmarkIds)
                emit(BibleViewEvents.deleteBookmarks(JsExpr(bookmarkIds)))
            }
            is BookmarkChange.LabelsDeleted -> {
                val labelIds = json.encodeToString(serializer(), change.labelIds)
                emit(BibleViewEvents.deleteLabels(JsExpr(labelIds), UNLABELED_LABEL_ID.toString()))
            }
        }
    }

    private fun onReadingProgressSettingsChanged() {
        val settingsJson = ReadingProgressSettings.getBundleAsJson()
        emit(BibleViewEvents.updateReadingProgressSettings(JsExpr(settingsJson)))
        platform.updateConfig()
    }

    private fun onMemorizationChanged(event: ProgressChange.Memorization) {
        val doc = firstDocument
        if (doc !is BibleDocument && doc !is MemorizeDocument) return

        // Convert KJV ordinals to document versification
        val v11n = memorizationV11n(doc)
        val addedMemorized = convertOrdinals(v11n, event.addedMemorized)
        val removedMemorized = convertOrdinals(v11n, event.removedMemorized)
        val addedTargets = convertOrdinals(v11n, event.addedTargets)
        val removedTargets = convertOrdinals(v11n, event.removedTargets)
        emit(BibleViewEvents.updateMemorizationData(addedMemorized, removedMemorized, addedTargets, removedTargets))
    }

    private fun memorizationV11n(doc: Document?): Versification? = when (doc) {
        is BibleDocument -> doc.swordBook.versification
        is MemorizeDocument -> doc.bookInitials?.let {
            (SwordDocumentFacade.getDocumentByInitials(it) as? SwordBook)?.versification
        }
        else -> null
    }

    /**
     * A sync changed progress rows (#4356): re-reads only what this window shows and updates it in place, without a
     * document reload, so the scroll position stays.
     */
    private fun onProgressSynced(change: ProgressChange.Synced) {
        if (change.settings) onReadingProgressSettingsChanged()
        val doc = firstDocument
        if (doc !is BibleDocument && doc !is MemorizeDocument) return
        syncedProgress.launch("bibleview-progress-${window.id}") {
            if (change.readStatus && doc is BibleDocument) emitChapterReadCounts(doc)
            if (change.memorization) emitMemorizationState(doc)
        }
    }

    /** Sends the memorized and target marks of the loaded verses in full: every other loaded verse is unmarked. */
    private suspend fun emitMemorizationState(doc: Document) {
        val v11n = memorizationV11n(doc) ?: return
        val shown = when (doc) {
            is BibleDocument -> {
                if (session.minChapter < 0 || session.maxChapter < 0) return
                val book = doc.verseRange.start.book
                // By chapter, as the documents are built: a range over chapters whose verses are ordered differently in KJVA
                // (Synodal Rom 14:24-26 is KJV Rom 16:25-27) would miss marks. From verse 0: a Psalm title can be a verse.
                (session.minChapter..session.maxChapter).map { chapter ->
                    VerseRange(v11n, Verse(v11n, book, chapter, 0), Verse(v11n, book, chapter, v11n.getLastVerse(book, chapter)))
                }
            }
            is MemorizeDocument -> listOf(VerseRange(v11n, Verse(v11n, doc.startOrdinal), Verse(v11n, doc.endOrdinal)))
            else -> return
        }
        val kjvRanges = shown.map { it.toV11n(KJVA) }
        val memorized = convertOrdinals(v11n, kjvRanges.flatMap {
            ProgressControl.getMemorizedOrdinalsInRange(it.start.ordinal, it.end.ordinal) }.distinct())
        val targets = convertOrdinals(v11n, kjvRanges.flatMap {
            ProgressControl.getTargetOrdinalsInRange(it.start.ordinal, it.end.ordinal) }.distinct())
        if (firstDocument !== doc) return // replaced meanwhile
        val all = shown.first().start.ordinal..shown.last().end.ordinal
        emit(BibleViewEvents.updateMemorizationData(memorized, all - memorized.toSet(), targets, all - targets.toSet()))
    }

    private fun onChapterReadStatusChanged(event: ProgressChange.ChapterReadStatus) {
        val doc = firstDocument
        if (doc !is BibleDocument) return
        // Different windows may show the same chapter number across different books, so
        // filter by KJV book ordinal here — the Vue-side tracker only checks chapter number.
        val docKjvBookOrdinal = doc.verseRange.toV11n(KJVA).start.book.ordinal
        if (docKjvBookOrdinal != event.kjvBookOrdinal) return
        emit(BibleViewEvents.updateChapterReadStatus(event.chapter, event.count))
    }

    private fun onActiveCycleChanged() {
        val doc = firstDocument
        if (doc !is BibleDocument) return
        session.scope.launch { emitChapterReadCounts(doc) }
    }

    /** Sends the current cycle's read count of every loaded chapter of [doc]. */
    private suspend fun emitChapterReadCounts(doc: BibleDocument) {
        if (session.minChapter < 0 || session.maxChapter < 0) return
        val v11n = doc.swordBook.versification
        val book = doc.verseRange.start.book
        for (chapter in session.minChapter..session.maxChapter) {
            val count = ProgressControl.getChapterReadCount(v11n, book, chapter)
            if (firstDocument !== doc) return // the page only checks the chapter number, not the book
            emit(BibleViewEvents.updateChapterReadStatus(chapter, count))
        }
    }

    private fun convertOrdinals(v11n: Versification?, kjvOrdinals: List<Int>): List<Int> {
        val converted = if (v11n != null) {
            kjvOrdinals.map { Verse(KJVA, it).toV11n(v11n).ordinal }
        } else {
            kjvOrdinals
        }
        return converted
    }
}
