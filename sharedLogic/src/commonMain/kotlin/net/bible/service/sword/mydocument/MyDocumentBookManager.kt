/*
 * Copyright (c) 2020-2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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

package net.bible.service.sword.mydocument

import net.bible.service.cloudsync.COPY_TIME_KEY
import net.bible.service.cloudsync.COPY_UNTOLD_KEY
import net.bible.service.cloudsync.canonical.newMyDocumentId
import net.bible.sharedcore.log.Log
import androidx.annotation.VisibleForTesting
import kotlinx.serialization.Serializable
import net.bible.android.database.LogEntry
import net.bible.android.database.IdType
import net.bible.android.database.LogEntryTypes
import net.bible.android.database.mydocument.AiDocMarkerInfo
import net.bible.android.database.mydocument.AiPageCacheEntry
import net.bible.android.database.mydocument.MyDocument
import net.bible.android.database.mydocument.MyDocumentContentType
import net.bible.android.database.mydocument.MyDocumentDatabase
import net.bible.android.database.mydocument.MyDocumentPage
import net.bible.android.database.mydocument.MyDocumentPageContent
import net.bible.service.db.DatabaseContainer
import net.bible.sharedcore.event.EventSource
import net.bible.sharedcore.event.Events
import net.bible.service.llm.agent.CacheableContext
import net.bible.service.sword.SwordContentFacade
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8
import org.crosswire.jsword.book.Book
import org.crosswire.common.activate.Activator
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.sword.SwordGenBook
import net.bible.sharedlogic.util.currentTimeMillis
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.platform.OrderedLauncher
import org.koin.mp.KoinPlatform

private const val TAG = "MyDocumentBookManager"

/**
 * Extension property to check if a book is a MyDocument.
 */
val Book.isMyDocument: Boolean
    get() = bookMetaData.getProperty("AndBibleMyDocument") != null

/**
 * Runs [read], which reads the text or the keys of [book]. A My Document's text is in a database, which must stay open meanwhile
 * ([DatabaseContainer.keepOpen], #4460); another book is read without it, so that a long read delays no close.
 */
suspend fun <T> keepOpenForText(book: Book?, read: suspend () -> T): T =
    if (book?.isMyDocument == true) DatabaseContainer.keepOpen(read) else read()

/**
 * Extension property to get the MyDocument ID for a book.
 */
val Book.myDocumentId: IdType?
    get() = bookMetaData.getProperty("AndBibleMyDocumentId")?.let { IdType(it) }

/**
 * Extension property to check if a MyDocument is the AI Documents.
 */
val MyDocument.isAIDocument: Boolean
    get() = initials == MyDocumentBookManager.AI_DOCUMENTS_INITIALS

/** One change to MyDocuments, emitted by [MyDocumentBookManager.changes] in emission order, on the emitter's thread. */
sealed interface MyDocumentChange {
    /** A MyDocument's pages changed: caches that depend on its key list are stale. */
    data class DocumentUpdated(val initials: String) : MyDocumentChange
    /**
     * AI document pages were created, updated or deleted. For adds/updates [markers] holds the current
     * markers of the affected range; for deletes [deletedPageIds] the removed pages.
     */
    data class AiDocPages(
        val markers: List<AiDocMarkerInfo> = emptyList(),
        val deletedPageIds: List<IdType> = emptyList(),
        /** Source book initials for non-Bible page markers (commentary, etc.) */
        val sourceBookInitials: String? = null,
        /** Source book key for non-Bible page markers */
        val sourceBookKey: String? = null,
    ) : MyDocumentChange
}

/**
 * Singleton manager for MyDocument books.
 * Handles registration/unregistration with JSword's Books.
 */
object MyDocumentBookManager {
    @VisibleForTesting var mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate
    @VisibleForTesting lateinit var launcher: OrderedLauncher

    private val registeredBooks = mutableMapOf<String, SwordGenBook>()

    /** Special initials for the AI Documents default document */
    const val AI_DOCUMENTS_INITIALS = "AIDocuments"

    /** Initials of the document that keeps the texts [savePageContent] could not store in their own page. */
    const val UNSAVED_PAGES_INITIALS = "UnsavedPages"

    /** Key of the [launcher] queue of the saves that met a database being replaced, see [savePageContent]. */
    @VisibleForTesting const val LATE_SAVES_KEY = "mydocument-late-saves"
    /** The editor of the texts of [keepText]: each has an id of its own. */
    private const val KEPT_TEXT_EDITOR = "kept-text"
    private const val REPLACE_POLL_MS = 200L

    /** Page ids per `IN (...)` query, below SQLite's bound-variable limit. */
    private const val SQL_VARIABLE_CHUNK = 500

    val registeredInitials: Set<String>
        get() = registeredBooks.keys.toSet()

    private var changeSource = EventSource<MyDocumentChange>()
    val changes: Events<MyDocumentChange> get() = changeSource

    /** For callers that change AI document pages without going through this object (agent tools, the pages screen). */
    fun notifyAiDocPagesChanged(change: MyDocumentChange.AiDocPages) {
        changeSource.emit(change)
    }

    @VisibleForTesting fun emitForTest(change: MyDocumentChange) = changeSource.emit(change)

    @VisibleForTesting fun resetSubscribersForTest() { changeSource = EventSource() }

    init {
        DatabaseContainer.myDocumentsSynced.subscribe { updated ->
            launcher.launch("mydocument-sync") { handleSyncEvent(updated.entries, updated.complete) }
        }
    }

    /**
     * Handle sync event: bring registrations in line with the database and
     * refresh only the BibleView windows that display documents affected by
     * the sync.
     *
     * Registration runs on [mainDispatcher] because
     * SwordGenBook and the JSword Activator are not thread-safe. Running the
     * registration refresh on a background thread causes a race condition where
     * the main thread sees a newly registered book whose internal key map hasn't
     * been activated yet, leading to NPE in getKey().
     *
     * While a "Copy from cloud" is not [complete], a document without a row stays registered: it may be in a change file
     * not applied yet, and a window showing it would fall back to the default book (#4370).
     *
     * Internal rather than a lambda body so tests can drive it directly instead
     * of going through the ordered `myDocumentsSynced` subscription.
     */
    @VisibleForTesting suspend fun handleSyncEvent(updated: List<LogEntry>, complete: Boolean = true) {
        val dao = DatabaseContainer.instance.myDocumentDb.myDocumentDao()
        val affectedInitials = mutableSetOf<String>()
        var refreshAll = false

        val documentIds = mutableListOf<IdType>()
        val pageIds = mutableListOf<IdType>()

        for (entry in updated) {
            when (entry.tableName) {
                "MyDocument" -> documentIds.add(entry.entityId1)
                "MyDocumentPage" -> {
                    pageIds.add(entry.entityId1)
                    // Deleted pages are already gone from DB — can't resolve parent document
                    if (entry.type == LogEntryTypes.DELETE) refreshAll = true
                }
                "MyDocumentPageContent", "AiPageCacheEntry" -> {
                    pageIds.add(entry.entityId1)
                }
            }
        }

        // AI document markers shown in open reading views (#4061): pages the sync deleted, and the
        // current markers of the pages it created or changed. Read before switching to main.
        val deletedPageIds = updated.filter {
            it.type == LogEntryTypes.DELETE && (it.tableName == "MyDocumentPage" || it.tableName == "AiPageCacheEntry")
        }.map { it.entityId1 }.distinct()
        val aiDocMarkers = pageIds.distinct().chunked(SQL_VARIABLE_CHUNK).flatMap { dao.aiDocMarkersForPageIds(it) }
        val stillMarkedIds = aiDocMarkers.map { it.pageId }.toSet()
        val aiDocChange = MyDocumentChange.AiDocPages(
            markers = aiDocMarkers,
            deletedPageIds = deletedPageIds.filter { it !in stillMarkedIds },
        )

        run {
            if (documentIds.isNotEmpty()) {
                affectedInitials.addAll(dao.initialsByIds(documentIds))
            }
            if (pageIds.isNotEmpty()) {
                affectedInitials.addAll(dao.initialsByPageIds(pageIds))
            }
        }

        refreshRegistrations(unregisterMissing = complete)

        withContext(mainDispatcher) {
            // An incomplete copy lists every document that has a row; the others have nothing to show yet.
            val initialsToRefresh = if (refreshAll && complete) registeredInitials else affectedInitials
            for (initials in initialsToRefresh) {
                SwordContentFacade.evictBook(initials)
                changeSource.emit(MyDocumentChange.DocumentUpdated(initials))
            }
            if (aiDocChange.markers.isNotEmpty() || aiDocChange.deletedPageIds.isNotEmpty()) {
                changeSource.emit(aiDocChange)
            }
            Log.i(TAG, "Sync update: refreshed ${initialsToRefresh.size} MyDocuments (refreshAll=$refreshAll, complete=$complete)")
        }
    }

    /**
     * Register all MyDocuments from the database.
     * Called at app startup.
     */
    suspend fun registerAllDocuments() {
        Log.i(TAG, "Registering all MyDocuments")
        val dao = DatabaseContainer.instance.myDocumentDb.myDocumentDao()
        val documents = dao.allDocuments()

        withContext(mainDispatcher) {
            for (document in documents) {
                registerDocument(document)
            }
        }
        Log.i(TAG, "Registered ${documents.size} MyDocuments")
    }

    /**
     * Bring the registered books in line with the database after an external
     * change (currently: cloud sync).
     *
     * Books that are still present are re-activated in place rather than
     * replaced. Windows, the history stack and CurrentPage all hold direct
     * references to the SwordGenBook instance they were opened with, so
     * swapping in a fresh instance leaves those references pointing at a book
     * that has been removed from Books.installed() and deactivated. Keeping
     * the instance and refreshing its key map keeps every existing reference
     * valid. This mirrors what [refreshDocument] does for local edits.
     *
     * A registered document without a row is removed only when [unregisterMissing].
     *
     * A document whose name changed cannot be refreshed in place because the
     * name is baked into the SWORD conf, so those are re-created.
     */
    private suspend fun refreshRegistrations(unregisterMissing: Boolean) {
        val dao = DatabaseContainer.instance.myDocumentDb.myDocumentDao()
        val documents = dao.allDocuments()
        withContext(mainDispatcher) {
            val currentInitials = documents.map { it.initials }.toSet()

            if (unregisterMissing) for (initials in registeredBooks.keys.toList()) {
                if (initials !in currentInitials) {
                    unregisterDocument(initials)
                }
            }

            for (document in documents) {
                val book = registeredBooks[document.initials]
                when {
                    book == null -> registerDocument(document)
                    // A merge re-keys a local document to the cloud's id: the registered book reads pages by its id.
                    book.bookMetaData.name != document.name || book.myDocumentId != document.id ->
                        replaceRegistration(document)
                    else -> reactivate(book)
                }
            }
            Log.i(TAG, "Refreshed registrations: ${documents.size} MyDocuments")
        }
    }

    /** Replace [document]'s registered book with a freshly created one; returns null if re-registration failed. Main only. */
    private fun replaceRegistration(document: MyDocument): SwordGenBook? {
        unregisterDocument(document.initials)
        return registerDocument(document)
    }

    /**
     * Rebuild a book's internal key map from the current database contents.
     *
     * The map is built once in SwordGenBook.activate() and cached until the
     * book is deactivated, so it must be explicitly rebuilt whenever pages are
     * added, removed or renamed. Otherwise getKey() throws NoSuchKeyException
     * for pages that do exist.
     */
    private fun reactivate(book: SwordGenBook) {
        Activator.deactivate(book)
        Activator.activate(book)
    }

    /**
     * Register a single MyDocument with JSword.
     */
    fun registerDocument(document: MyDocument): SwordGenBook? {
        // Check if already registered
        if (registeredBooks.containsKey(document.initials)) {
            Log.d(TAG, "Document already registered: ${document.initials}")
            return registeredBooks[document.initials]
        }

        // Check if already in Books.installed()
        val existing = Books.installed().getBook(document.initials)
        if (existing != null) {
            Log.d(TAG, "Document already in Books.installed(): ${document.initials}")
            return existing as? SwordGenBook
        }

        try {
            val book = createMyDocumentBook(document)
            Books.installed().addBook(book)
            registeredBooks[document.initials] = book
            Log.i(TAG, "Registered MyDocument: ${document.initials}")
            return book
        } catch (e: Exception) {
            Log.e(TAG, "Failed to register MyDocument: ${document.initials}", e)
            return null
        }
    }

    /**
     * Unregister a MyDocument from JSword.
     */
    fun unregisterDocument(initials: String) {
        val book = registeredBooks.remove(initials)
        if (book != null) {
            try {
                // Deactivate before removing so that Activator's internal set
                // doesn't retain a stale entry. Without this, a newly registered
                // book with the same initials would match via equals/hashCode,
                // causing Activator.activate() to skip activation and leaving
                // SwordGenBook's internal map null.
                Activator.deactivate(book)
                Books.installed().removeBook(book)
                Log.i(TAG, "Unregistered MyDocument: $initials")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to unregister MyDocument: $initials", e)
            }
        }
    }

    /**
     * Refresh a MyDocument's registration (e.g., after adding/removing pages).
     * This re-creates the book with updated TOC.
     */
    suspend fun refreshDocument(initials: String) {
        val dao = DatabaseContainer.instance.myDocumentDb.myDocumentDao()
        val document = dao.documentByInitials(initials)
        withContext(mainDispatcher) {
            val book = registeredBooks[initials]
            if (book != null) {
                reactivate(book)
            } else {
                registerDocument(document ?: return@withContext)
            }
            changeSource.emit(MyDocumentChange.DocumentUpdated(initials))
        }
    }

    /**
     * Bring the registered books' names in line with [documents] after a local rename (My Documents Save).
     *
     * The name is baked into the book's SWORD conf (`Description`), so a renamed document's book is replaced
     * rather than refreshed in place; without this the document chooser and the pages title keep the old
     * name until the next app start. Must be called after the new names are persisted.
     */
    suspend fun refreshRegisteredNames(documents: List<MyDocument>) {
        withContext(mainDispatcher) {
            for (document in documents) {
                val book = registeredBooks[document.initials] ?: continue
                if (book.bookMetaData.name == document.name) continue
                // A failed re-registration leaves nothing to announce.
                if (replaceRegistration(document) == null) continue
                SwordContentFacade.evictBook(document.initials)
                changeSource.emit(MyDocumentChange.DocumentUpdated(document.initials))
            }
        }
    }

    /**
     * Get a registered MyDocument book by initials.
     */
    fun getBook(initials: String): SwordGenBook? {
        return registeredBooks[initials]
    }

    /**
     * Generate unique initials for a new MyDocument.
     * Checks Books.installed(), registeredBooks, and the database.
     */
    suspend fun generateInitials(baseName: String): String {
        val dao = DatabaseContainer.instance.myDocumentDb.myDocumentDao()
        val sanitized = baseName
            .replace(Regex("[^a-zA-Z0-9]"), "")
            .take(10)
            .ifEmpty { "MyDoc" }

        return run {
            var initials = "MyDoc_$sanitized"
            var counter = 1

            suspend fun exists(initials: String): Boolean =
                withContext(mainDispatcher) {
                    Books.installed().getBook(initials) != null || registeredBooks.containsKey(initials)
                } ||
                dao.documentByInitials(initials) != null

            while (exists(initials)) {
                initials = "MyDoc_${sanitized}_$counter"
                counter++
            }

            initials
        }
    }

    /**
     * Clear all registered books (for testing).
     */
    fun clear() {
        for (initials in registeredBooks.keys.toList()) {
            unregisterDocument(initials)
        }
    }

    /**
     * Get or create the AI Documents default document.
     * This document is automatically created when AI-generated content needs to be saved.
     */
    suspend fun getOrCreateAIDocument(): MyDocument {
        val dao = DatabaseContainer.instance.myDocumentDb.myDocumentDao()

        // Check if AI Documents already exists
        val existing = dao.documentByInitials(AI_DOCUMENTS_INITIALS)
        if (existing != null) {
            return existing
        }

        // Create new AI Documents
        val strings = KoinPlatform.getKoin().get<CoreStrings>()
        val aiDocument = MyDocument(
            id = dao.newMyDocumentId(AI_DOCUMENTS_INITIALS),
            name = strings.aiDocumentsName,
            description = strings.aiDocumentsDescription,
            initials = AI_DOCUMENTS_INITIALS,
            orderNumber = 0  // Always first in the list
        )
        insertAndRegister(aiDocument)

        // Shift other documents' order numbers
        val otherDocs = dao.allDocuments().filter { it.id != aiDocument.id }
        otherDocs.forEachIndexed { index, doc -> doc.orderNumber = index + 1 }
        dao.updateDocuments(otherDocs)

        Log.i(TAG, "Created AI Documents: $AI_DOCUMENTS_INITIALS")
        return aiDocument
    }

    private suspend fun insertAndRegister(document: MyDocument) {
        DatabaseContainer.instance.myDocumentDb.myDocumentDao().insert(document)
        withContext(mainDispatcher) {
            // One without a row may still be registered (an incomplete copy, see [handleSyncEvent]), with another id.
            if (registeredBooks[document.initials]?.myDocumentId != document.id) replaceRegistration(document)
        }
    }

    /**
     * Whether a "Copy from cloud" of the documents is unfinished ([COPY_UNTOLD_KEY]): a document or page without a row
     * may still arrive.
     */
    suspend fun isCopyIncomplete(): Boolean =
        isCopyUnfinished(DatabaseContainer.instance.myDocumentDb)

    /**
     * Check if a document can be deleted.
     * AI Documents cannot be deleted if it contains pages.
     */
    suspend fun canDeleteDocument(document: MyDocument): Boolean {
        if (!document.isAIDocument) {
            return true
        }
        val dao = DatabaseContainer.instance.myDocumentDb.myDocumentDao()
        return dao.pageCount(document.id) == 0
    }

    /**
     * Get an AI document page by ID.
     */
    suspend fun getAIDocumentPage(pageId: IdType): MyDocumentPage? {
        val dao = DatabaseContainer.instance.myDocumentDb.myDocumentDao()
        return dao.pageById(pageId)
    }

    /**
     * Delete an AI document page.
     *
     * @param pageId ID of the page to delete
     * @return true if the page was deleted, false if not found
     */
    suspend fun deleteAIDocumentPage(pageId: IdType): Boolean {
        val dao = DatabaseContainer.instance.myDocumentDb.myDocumentDao()
        dao.pageById(pageId)?.also { dao.deletePageWithContent(it) } ?: return false
        afterAIDocumentPageDeleted(pageId)
        return true
    }

    private suspend fun afterAIDocumentPageDeleted(pageId: IdType) {
        refreshDocument(AI_DOCUMENTS_INITIALS)
        notifyAiDocPagesChanged(MyDocumentChange.AiDocPages(deletedPageIds = listOf(pageId)))
        Log.i(TAG, "Deleted AI document page: $pageId")
    }

    @Serializable
    data class PageRawContent(
        val pageId: String,
        val contentType: String,
        val content: String,
        val title: String,
        val sourcePromptId: String?
    )

    /**
     * Get raw content for a page (for editing in WebView).
     *
     * @param editor the window the content is read for when it may be edited there, as in [savePageContent]; null for a
     *   reader that never saves (share, copy).
     */
    suspend fun getPageRawContent(initials: String, pageKey: String, editor: String? = null): PageRawContent? = savesLock.withLock {
        val copies = DatabaseContainer.myDocumentsCopies // before the database, see [storeText]
        val db = DatabaseContainer.instance.myDocumentDb
        val dao = db.myDocumentDao()
        // The mark before the text: a copy that finishes in between has brought the newer text, or none.
        val unfinished = isCopyUnfinished(db)
        val page = dao.documentByInitials(initials)?.let { dao.pageByKeyWithContent(it.id, pageKey) }
            ?: return null
        val late = lateSaves[page.id]?.takeIf { it.storedIn !== db }
        val content = late?.content ?: page.content ?: ""
        val contentType = late?.contentType ?: page.contentType
        pageOrigins[page.id] = PageOrigin(page.documentId, page.title, contentType)
        // Read again: an editor opened now edits the page itself. Only this window's: another one's editor may still be open.
        // A text still to be stored is no newer than what it was made from. One that may get a newer text from an
        // unfinished copy counts as read before the copy, also when that text has arrived by the first save.
        if (editor != null) openPages[EditorKey(editor, page.id)] = when {
            late != null -> OpenPage(page.id, late.copies, late.madeFrom, contentType)
            unfinished && !isWrittenHere(db, page.id) -> OpenPage(page.id, copies - 1, content.hash(), contentType)
            else -> OpenPage(page.id, copies, content.hash(), contentType)
        }
        PageRawContent(
            pageId = page.id.toString(),
            contentType = contentType.name,
            content = content,
            title = page.title,
            sourcePromptId = page.sourcePromptId?.toString()
        )
    }

    /** What a page was when its content was handed to an editor. */
    private class PageOrigin(val documentId: IdType?, val title: String?, val contentType: MyDocumentContentType)

    /**
     * Saves and reads of pages go one at a time: a reader never misses a text on its way to the database, and only one save
     * makes the document of [keepTextElsewhere]. Guards the three maps below.
     */
    private val savesLock = Mutex()

    /** The pages handed out by [getPageRawContent] in this process: an open editor may outlive its page's row. */
    private val pageOrigins = HashMap<IdType, PageOrigin>()

    /** The [editor] (window) that has the page [pageId] open. */
    private data class EditorKey(val editor: String, val pageId: IdType)

    /**
     * Where the saves of an editor go: its own page, or the one that keeps its text instead ([keepTextElsewhere]). [text] is
     * the hash of what the editor and that page had in common last, at the time of [copies] ([DatabaseContainer.myDocumentsCopies]).
     * [contentType] is what the editor writes until it is opened again, also when an AI edit has given the page another type (#4422).
     */
    private class OpenPage(val pageId: IdType, val copies: Long, val text: ByteString?, val contentType: MyDocumentContentType)

    private val openPages = HashMap<EditorKey, OpenPage>()

    private fun String.hash(): ByteString = encodeUtf8().sha256()

    /**
     * A text on its way to the page [pageId], from the editor [key] or from a caller without one; [copies], [madeFrom]: see
     * [OpenPage]. [contentType] is that of the text; null when not known: the page keeps its own.
     */
    private class LateSave(
        val pageId: IdType, val key: EditorKey?, val content: String, val title: String?, val copies: Long, val madeFrom: ByteString?,
        val contentType: MyDocumentContentType?,
        val whenLate: suspend (Result<String?>) -> Unit,
    ) {
        /** The open database that has the text; a swap puts another one in its place. */
        var storedIn: MyDocumentDatabase? = null
        /** The name of the document the text was kept in, until the user is told. */
        var keptIn: String? = null
    }

    /** The last such text of each page (its own or a kept one), whichever window it came from, until it is stored for good. */
    private val lateSaves = HashMap<IdType, LateSave>()

    /**
     * Save page content without refreshing the document registration.
     * Call refreshDocument separately after editing is complete.
     *
     * An editor can be open on a page that has no row: a "Copy from cloud" replaced the database meanwhile, and the page is
     * in a change file still to come, or not in the cloud at all (#4375). The text is then kept as a page of its own in
     * [UNSAVED_PAGES_INITIALS], a document like any other: it survives a restart and is there however the copy ends, and the
     * page that arrives later is not overwritten by it. That editor's later saves go to the same kept page, also when its own
     * page has arrived meanwhile, until the same [editor] reads the page again. A page deleted on this device stays deleted.
     *
     * The text is kept there also when the page has a row, but with another text than the one the new text was made from,
     * since a "Copy from cloud" or the page's arrival put it there ([isOfAnotherText]): the cloud's text is neither
     * overwritten nor is the user's lost. So an editor opened before the copy, or a save that met it, never replaces it.
     *
     * While a copy is unfinished, the same goes for every page that came with it, whatever text it has ([isWrittenHere]):
     * an edit of it would be newer than the text still to come, and replace that on all devices (#4383).
     *
     * While a copy, merge or restore of any database runs, the text is written to its page at once when the page is there.
     * It is written again afterwards if the documents were swapped or opened again: a merge that fails puts the old database back, without
     * what was written meanwhile. The caller is not held up by that (a merge lasts as long as its downloads). A text whose
     * page a running merge has not put back yet is only in memory until the merge ends.
     *
     * @param editor the window the text was edited in, as in [getPageRawContent]. Null for a text from elsewhere (the AI):
     *   each such text is kept in a page of its own, and the next one goes to the real page if that has arrived.
     * @param madeFrom without an [editor]: the page's text that the new one was made from, read when
     *   [DatabaseContainer.myDocumentsCopies] was [madeAtCopies].
     * @param contentType the type of [content], stored with it. Null is what the open [editor] writes, or else the type of the page.
     * @param whenLate hears how the save after a replace went; it is not called for a save superseded by a later one.
     * @return the name of the document the text is kept in, the first time only: the user must be told. Null otherwise.
     */
    suspend fun savePageContent(
        pageId: IdType, content: String, title: String?, editor: String? = null, madeFrom: String? = null,
        madeAtCopies: Long = DatabaseContainer.myDocumentsCopies, contentType: MyDocumentContentType? = null,
        whenLate: suspend (Result<String?>) -> Unit = {},
    ): String? = savesLock.withLock {
        val key = editor?.let { EditorKey(it, pageId) }
        val open = openPages[key]
        val target = open?.pageId ?: pageId
        val previous = lateSaves[target]
        val save = LateSave(pageId, key, content, title ?: previous?.title, open?.copies ?: madeAtCopies,
            if (open != null) open.text else madeFrom?.hash(),
            contentType ?: open?.contentType ?: previous?.contentType, whenLate)
        val epoch = DatabaseContainer.replaceEpoch
        val replacing = DatabaseContainer.replacing
        val storedAs = try {
            storeText(save, target, mayKeep = !replacing)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!replacing && noReplaceSince(epoch)) throw e
            Log.w(TAG, "The database was replaced during a write: trying again", e)
            target
        }
        // Superseded, unless this text went to a page of its own and that one is somebody else's.
        if (previous != null && (storedAs == target || key != null && previous.key == key)) {
            lateSaves -= target
            save.keptIn = save.keptIn ?: previous.keptIn
        }
        if (replacing || !noReplaceSince(epoch)) {
            lateSaves[storedAs] = save
            launcher.launch(LATE_SAVES_KEY) { storeLate(save) }
        }
        save.keptIn.also { save.keptIn = null }
    }

    /**
     * Keeps a text that is not a page's and has no place to go (a note of a bookmark without a row, #4384) as
     * [savePageContent] keeps a page's. [id] stands for the text: the next one with the same id replaces it.
     */
    suspend fun keepText(
        id: IdType, content: String, contentType: MyDocumentContentType, whenLate: suspend (Result<String?>) -> Unit = {},
    ): String? {
        savesLock.withLock { pageOrigins[id] = PageOrigin(null, null, contentType) }
        return savePageContent(id, content, null, editor = KEPT_TEXT_EDITOR, contentType = contentType, whenLate = whenLate)
    }

    private fun noReplaceSince(epoch: Long) = !DatabaseContainer.replacing && DatabaseContainer.replaceEpoch == epoch

    /** Finishes a [save] that met a replace: writes it again when the documents were swapped after it was written. */
    private suspend fun storeLate(save: LateSave) {
        var changed: IdType? = null
        while (true) {
            while (DatabaseContainer.replacing) delay(REPLACE_POLL_MS)
            val result = savesLock.withLock {
                var target = lateSaves.entries.firstOrNull { it.value === save }?.key ?: return // a later save took over
                val epoch = DatabaseContainer.replaceEpoch
                var failure: Exception? = null
                try {
                    if (DatabaseContainer.instance.myDocumentDb !== save.storedIn) {
                        val storedAs = storeText(save, target, mayKeep = true)
                        lateSaves -= target
                        lateSaves[storedAs] = save
                        target = storedAs
                        changed = storedAs
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failure = e
                }
                if (noReplaceSince(epoch)) {
                    lateSaves -= target
                    failure?.let { Result.failure(it) } ?: Result.success(save.keptIn)
                } else null
            }
            if (result != null) {
                changed?.let { refreshDocumentOfPage(it) }
                return save.whenLate(result)
            }
            delay(REPLACE_POLL_MS)
        }
    }

    /** What was put back is what open views show: they must get the text written after it. */
    private suspend fun refreshDocumentOfPage(pageId: IdType) {
        try {
            val dao = DatabaseContainer.instance.myDocumentDb.myDocumentDao()
            dao.pageById(pageId)?.let { dao.documentById(it.documentId) }?.let { refreshDocument(it.initials) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Refreshing the document of page $pageId failed", e) // the text is stored all the same
        }
    }

    /**
     * Writes the text to the page [target]. When that has no row, or [isOfAnotherText], the text is kept in a page of its
     * own, but only when [mayKeep]: while the database is being replaced, the row may be back in a moment.
     *
     * @return the page that has the text, [target] also when it was not written.
     */
    private suspend fun storeText(save: LateSave, target: IdType, mayKeep: Boolean): IdType {
        // Before the database: a text written into the one a copy is about to replace must not count as made after the copy.
        val copies = DatabaseContainer.myDocumentsCopies
        val db = DatabaseContainer.instance.myDocumentDb
        val dao = db.myDocumentDao()
        val unfinished = isCopyUnfinished(db) // before the text, as in [getPageRawContent]
        val page = dao.pageByIdWithContent(target)
        val open = openPages[save.key]
        val storedAs = when {
            page != null && !isOfAnotherText(db, save, target, unfinished, page.content ?: "", copies) -> {
                // A kept page: see insertPageRenewingDocument. First, so that no sync comes between.
                if (target != save.pageId && page.content != save.content) dao.renewDocument(page.documentId)
                val newType = save.contentType?.takeIf { it != page.contentType }
                val row = if (save.title != null || newType != null) dao.pageById(target) else null
                row?.apply {
                    save.title?.let { title = it }
                    newType?.let { contentType = it }
                    updatedAt = currentTimeMillis()
                }
                when {
                    row == null -> if (page.content != save.content) dao.insertOrUpdateContent(MyDocumentPageContent(pageId = target, content = save.content))
                    page.content == save.content -> dao.update(row)
                    else -> dao.updatePageWithContent(row, save.content)
                }
                if (save.key != null && open?.pageId == target) openPages[save.key] = OpenPage(target, copies, save.content.hash(), save.contentType ?: open.contentType)
                target
            }
            page != null && page.content == save.content -> target // the same text already: nothing to write or keep
            !mayKeep -> return target
            // Also when a kept page is gone (deleted, or with another copy): never to the page that arrived meanwhile.
            page == null && wasPageDeletedHere(save.pageId) -> {
                Log.i(TAG, "Not saving the content of page ${save.pageId}: it was deleted")
                target
            }
            else -> keepTextElsewhere(save, target, copies)
        }
        save.storedIn = db
        return storedAs
    }

    /**
     * Whether the page has another text than the one [save] was made from, because of a "Copy from cloud" ([copies]: how many
     * there have been now) or because it arrived later. While the copy is unfinished, a page that has the same text may
     * still get a newer one from a change file.
     */
    private suspend fun isOfAnotherText(db: MyDocumentDatabase, save: LateSave, target: IdType, unfinished: Boolean, pageText: String, copies: Long): Boolean {
        val differs = pageText.hash() != save.madeFrom
        if (save.copies < copies) return differs || unfinished
        // The user opened the page of a kept text in My Documents and changed it there.
        if (save.key?.editor == KEPT_TEXT_EDITOR && differs) return true
        // Also for an editor this process does not know. A kept page is this device's own.
        if (unfinished && target == save.pageId && !isWrittenHere(db, target)) return true
        // An editor has read the page since; another caller may have worked on an editor's text from before.
        if (save.key != null || !differs) return false
        if (save.madeFrom != null && openPages.any { (key, open) -> key.pageId == save.pageId && open.copies < copies }) return true
        return save.madeFrom != null && copies > 0 || openPages.any { (key, open) -> key.pageId == save.pageId && open.pageId != save.pageId }
    }

    private suspend fun isCopyUnfinished(db: MyDocumentDatabase) = db.syncDao().getLong(COPY_UNTOLD_KEY) != null

    /**
     * Whether the page's text was written on this device after the last "Copy from cloud". While the copy is unfinished, a
     * change file still to come may have a newer text for every other page.
     */
    private suspend fun isWrittenHere(db: MyDocumentDatabase, pageId: IdType): Boolean {
        val dao = db.syncDao()
        val copiedAt = dao.getLong(COPY_TIME_KEY) ?: 0L // none: copied by an older version of the app
        return dao.findLogEntries("MyDocumentPageContent", LogEntryTypes.UPSERT.name)
            .any { it.entityId1 == pageId && it.sourceDevice == DatabaseContainer.host.deviceIdentifier && it.lastUpdated >= copiedAt }
    }

    private suspend fun keepTextElsewhere(save: LateSave, target: IdType, copies: Long): IdType {
        val origin = pageOrigins[save.pageId]
        val dao = DatabaseContainer.instance.myDocumentDb.myDocumentDao()
        val document = getOrCreateUnsavedPagesDocument()
        // Markup from a caller that could not know that the page was OSIS, as it has no row.
        val wasOsis = origin?.contentType == MyDocumentContentType.OSIS && save.contentType == MyDocumentContentType.HTML
        val typeOfText = (if (wasOsis) null else save.contentType) ?: origin?.contentType ?: MyDocumentContentType.MARKDOWN
        // An id and key of its own: a text kept earlier, or on another device, is never replaced.
        val keptId = IdType()
        dao.insertPageRenewingDocument(MyDocumentPage(
            id = keptId,
            documentId = document.id,
            title = save.title ?: origin?.title ?: document.name,
            pageKey = "unsaved_$keptId",
            contentType = typeOfText,
            orderNumber = (dao.maxOrderNumber(document.id) ?: -1) + 1,
        ), save.content)
        Log.w(TAG, "Page ${save.pageId} has no row, or another text: the new content is kept in ${document.initials}")
        // Not when the editor has read its arrived page meanwhile.
        if (save.key != null && (openPages[save.key]?.pageId ?: save.pageId) == target) openPages[save.key] = OpenPage(keptId, copies, save.content.hash(), typeOfText)
        save.keptIn = document.name
        try {
            refreshDocument(document.initials)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Refreshing ${document.initials} failed", e) // the text is stored: the user must hear where
        }
        return keptId
    }

    /** Whether the page, or the document it was in, was deleted on this device: [savePageContent] stores nothing then. */
    suspend fun wasPageDeletedHere(pageId: IdType): Boolean =
        wasDeletedHere("MyDocumentPage", pageId) || pageOrigins[pageId]?.documentId?.let { wasDeletedHere("MyDocument", it) } == true

    private suspend fun wasDeletedHere(tableName: String, id: IdType): Boolean =
        DatabaseContainer.instance.myDocumentDb.syncDao().findLogEntries(tableName, LogEntryTypes.DELETE.name)
            .any { it.entityId1 == id && it.sourceDevice == DatabaseContainer.host.deviceIdentifier }

    private suspend fun getOrCreateUnsavedPagesDocument(): MyDocument {
        val dao = DatabaseContainer.instance.myDocumentDb.myDocumentDao()
        dao.documentByInitials(UNSAVED_PAGES_INITIALS)?.let { return it }
        val document = MyDocument(
            id = dao.newMyDocumentId(UNSAVED_PAGES_INITIALS),
            name = KoinPlatform.getKoin().get<CoreStrings>().unsavedPagesName,
            initials = UNSAVED_PAGES_INITIALS,
            orderNumber = (dao.maxDocumentOrderNumber() ?: -1) + 1,
        )
        insertAndRegister(document)
        return document
    }

    /**
     * Data class containing information about a saved AI response page.
     */
    data class SavedPageInfo(
        val documentInitials: String,
        val pageKey: String
    )

    /**
     * Save an AI response as a new page in the AI Documents.
     *
     * @param response The LLM response content (markdown)
     * @param title Title for the page
     * @param sourcePromptId ID of the prompt that generated this response
     * @param cacheableContext Context data for cache key computation
     * @param usedWriteTools Whether the agent used write tools (bookmarks, notes, etc.)
     * @return Information about the saved page
     */
    suspend fun saveAIResponse(
        response: String,
        title: String,
        sourcePromptId: IdType,
        cacheableContext: CacheableContext,
        usedWriteTools: Boolean = false,
        sourceModelName: String? = null
    ): SavedPageInfo {
        val dao = DatabaseContainer.instance.myDocumentDb.myDocumentDao()
        val aiDocument = getOrCreateAIDocument()

        val pageId = IdType()
        val page = MyDocumentPage(
            id = pageId,
            documentId = aiDocument.id,
            title = title,
            pageKey = "ai_${pageId}",
            contentType = MyDocumentContentType.MARKDOWN,
            orderNumber = (dao.maxOrderNumber(aiDocument.id) ?: -1) + 1,
            sourcePromptId = sourcePromptId,
            languageCode = defaultLanguageCode()
        )

        val cacheEntry = AiPageCacheEntry(
            pageId = pageId,
            sourcePromptId = sourcePromptId,
            sourceContext = cacheableContext.toJson(),
            kjvOrdinalStart = cacheableContext.kjvOrdinalStart,
            kjvOrdinalEnd = cacheableContext.kjvOrdinalEnd,
            contextHash = cacheableContext.computeHash(),
            usedWriteTools = usedWriteTools,
            sourceModelName = sourceModelName,
            sourceBookInitials = cacheableContext.activeDocumentInitials,
            sourceBookKey = cacheableContext.sourceBookKey
        )

        // Save clean content - footer is rendered by Vue.js based on sourcePromptId
        dao.insertPageWithCacheEntry(page, response, cacheEntry)
        refreshDocument(aiDocument.initials)
        val start = cacheableContext.kjvOrdinalStart
        val end = cacheableContext.kjvOrdinalEnd
        val bookInitials = cacheableContext.activeDocumentInitials
        val bookKey = cacheableContext.sourceBookKey
        if (start != null && end != null) {
            val markers = dao.aiDocMarkersForRange(start, end)
            notifyAiDocPagesChanged(MyDocumentChange.AiDocPages(markers))
        } else if (bookInitials != null && bookKey != null) {
            val markers = dao.aiDocMarkersForPage(bookInitials, bookKey)
            notifyAiDocPagesChanged(MyDocumentChange.AiDocPages(markers, sourceBookInitials = bookInitials, sourceBookKey = bookKey))
        }

        Log.i(TAG, "Saved AI response as page: ${aiDocument.initials}/${page.pageKey}")
        return SavedPageInfo(aiDocument.initials, page.pageKey)
    }
}
