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
import net.bible.android.database.mydocument.MyDocumentPage
import net.bible.android.database.mydocument.MyDocumentPageContent
import net.bible.service.db.DatabaseContainer
import net.bible.sharedcore.event.EventSource
import net.bible.sharedcore.event.Events
import net.bible.service.llm.agent.CacheableContext
import net.bible.service.sword.SwordContentFacade
import org.crosswire.jsword.book.Book
import org.crosswire.common.activate.Activator
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.sword.SwordGenBook
import net.bible.sharedlogic.util.currentTimeMillis
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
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
        dao.insert(aiDocument)
        withContext(mainDispatcher) {
            // One without a row may still be registered (an incomplete copy, see [handleSyncEvent]), with another id.
            if (registeredBooks[AI_DOCUMENTS_INITIALS]?.myDocumentId != aiDocument.id) replaceRegistration(aiDocument)
        }

        // Shift other documents' order numbers
        val otherDocs = dao.allDocuments().filter { it.id != aiDocument.id }
        otherDocs.forEachIndexed { index, doc -> doc.orderNumber = index + 1 }
        dao.updateDocuments(otherDocs)

        Log.i(TAG, "Created AI Documents: $AI_DOCUMENTS_INITIALS")
        return aiDocument
    }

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
     */
    suspend fun getPageRawContent(initials: String, pageKey: String): PageRawContent? {
        val dao = DatabaseContainer.instance.myDocumentDb.myDocumentDao()
        val page = dao.documentByInitials(initials)?.let { dao.pageByKeyWithContent(it.id, pageKey) }
            ?: return null
        return PageRawContent(
            pageId = page.id.toString(),
            contentType = page.contentType.name,
            content = page.content ?: "",
            title = page.title,
            sourcePromptId = page.sourcePromptId?.toString()
        )
    }

    /**
     * Save page content without refreshing the document registration.
     * Call refreshDocument separately after editing is complete.
     */
    suspend fun savePageContent(pageId: IdType, content: String, title: String?) {
        val dao = DatabaseContainer.instance.myDocumentDb.myDocumentDao()
        val page = dao.pageById(pageId) ?: return
        if (title != null) {
            page.title = title
            page.updatedAt = currentTimeMillis()
            dao.update(page)
        }
        dao.insertOrUpdateContent(MyDocumentPageContent(pageId = pageId, content = content))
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
