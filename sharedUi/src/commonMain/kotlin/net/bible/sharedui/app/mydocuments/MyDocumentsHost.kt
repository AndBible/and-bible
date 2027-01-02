@file:OptIn(kotlin.experimental.ExperimentalObjCRefinement::class)

package net.bible.sharedui.app.mydocuments

import net.bible.service.cloudsync.canonical.newMyDocumentId
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.bible.android.database.IdType
import net.bible.android.database.mydocument.MyDocument
import net.bible.android.database.mydocument.MyDocumentContentType
import net.bible.android.database.mydocument.MyDocumentPage
import net.bible.android.view.activity.bookmark.MyDocumentPagesValue
import net.bible.android.view.activity.bookmark.MyDocumentsSearchValue
import net.bible.service.db.DatabaseContainer
import net.bible.service.sword.mydocument.MyDocumentBookManager
import net.bible.service.sword.mydocument.MyDocumentChange
import net.bible.sharedcore.log.Log
import net.bible.sharedcore.mydocuments.ContentType
import net.bible.sharedcore.mydocuments.MyDocItem
import net.bible.sharedcore.mydocuments.MyDocPageItem
import net.bible.sharedcore.mydocuments.MyDocumentPagesController
import net.bible.sharedcore.mydocuments.MyDocumentPagesSnapshot
import net.bible.sharedcore.mydocuments.MyDocumentsController
import net.bible.sharedcore.nav.MyDocumentPagesResult
import net.bible.sharedcore.nav.MyDocumentsResult
import net.bible.sharedcore.nav.NavRoutes
import net.bible.sharedcore.platform.UserNotifier
import net.bible.sharedlogic.util.currentTimeMillis
import net.bible.sharedui.app.HostShell
import net.bible.sharedui.app.ports.DocumentFolderExport
import net.bible.sharedui.app.ports.DocumentPicker
import net.bible.sharedui.app.ports.DocumentRef
import net.bible.sharedui.app.ports.MyDocumentFiles
import net.bible.sharedui.mydocuments.nav.MyDocumentPagesDeps
import net.bible.sharedui.mydocuments.nav.MyDocumentsDeps
import net.bible.sharedui.mydocuments.nav.MyDocumentsNavDeps
import net.bible.sharedui.nav.NavResultChannel
import net.bible.sharedui.nav.awaitEntryGone
import net.bible.sharedui.strings.Strings
import okio.IOException
import kotlin.coroutines.cancellation.CancellationException

private const val TAG_MY_DOCUMENT_PAGES = "MyDocPagesNavHost"
private const val TAG_MY_DOCUMENTS = "MyDocumentsNavHost"
private val MY_DOCUMENT_IMPORT_MIME_TYPES = listOf("text/*")
private val FILE_NAME_CHARS = Regex("[^a-zA-Z0-9._\\- ]")

/**
 * The My Documents cluster's deps builder and host baggage: the document list and the pages-within-a-document
 * editor. Ported from classic MyDocumentsComposeActivity / MyDocumentPagesComposeActivity: every Room, SWORD and
 * file side effect stays host-side (the file I/O behind [MyDocumentFiles]).
 *
 * Constructing the host touches no database; the DAO is read only when a screen loads or an export runs.
 */
@kotlin.native.HiddenFromObjC
class MyDocumentsHost(
    private val shell: HostShell,
    private val strings: Strings,
    private val documentPicker: DocumentPicker,
    private val files: MyDocumentFiles,
    private val userNotifierProvider: () -> UserNotifier,
    /** The documents list search the bookmark recreation state carried, applied by the first load of its visit. */
    private val restoredDocumentsSearch: () -> MyDocumentsSearchValue?,
    /** Drops [restoredDocumentsSearch] once applied. */
    private val consumeRestoredDocumentsSearch: () -> Unit,
    /** The pages screen state the bookmark recreation state carried, applied by the first load. */
    private val restoredPages: () -> MyDocumentPagesValue?,
    /** Drops [restoredPages] once applied: later visits to a Pages screen start fresh. */
    private val consumeRestoredPages: () -> Unit,
    restored: MyDocumentsRecreationState? = null,
    /** Seam for tests: replaces the database-backed folder export. Receives the pending ids, kind, batch flag and folder. */
    private val exportSeam: (suspend (ids: List<String>, pages: Boolean, batch: Boolean, tree: DocumentRef) -> Unit)? = null,
) {
    private val userNotifier: UserNotifier by lazy(userNotifierProvider)
    private val myDocumentDao get() = DatabaseContainer.instance.myDocumentDb.myDocumentDao()

    /** What the export waits for while the folder picker is open; saved across recreation. */
    private val pendingExports = PendingMyDocumentExports()

    /** Identifies the newest export pick; an older one that finishes afterwards must not touch [pendingExports]. */
    private var exportTicket = 0

    /** True while the documents import's file picker is open; saved so the name prompt still follows after recreation. */
    private var importPicking = false

    /** The state to persist across recreation. The empty snapshot means "nothing to restore". */
    fun recreationSnapshot() = pendingExports.snapshot().copy(importPicking = importPicking)

    /**
     * Restores what the previous host instance was waiting for and resumes it. The platform redelivers a pick that
     * was open at recreation (see [DocumentPicker.resumeDocumentTree]); an export then runs as if the pick had
     * happened in this instance, and a cancelled pick clears silently. A no-op while this instance already waits for
     * a pick (a live one is open): resuming would complete that live pick with null.
     */
    fun restore(state: MyDocumentsRecreationState?) {
        if (pendingExports.isPending || importPicking) return
        pendingExports.restoreFrom(state)
        importPicking = state?.importPicking ?: false
        if (pendingExports.isPending) {
            val ticket = ++exportTicket
            shell.hostScope.launch { completeExportPick(ticket, documentPicker.resumeDocumentTree()) }
        }
        if (importPicking) {
            shell.hostScope.launch { completeImportPick(documentPicker.resumeOpenDocuments()) }
        }
    }

    // --- Recreation snapshot (read by the bookmark host) -----------------------------------------

    /** The documents list's search state, or null when it is not loaded. */
    fun documentsSearchValue(): MyDocumentsSearchValue? =
        myDocumentsSession?.takeIf { it.loaded }?.let { session ->
            val snapshot = session.controller.searchSnapshot()
            MyDocumentsSearchValue(snapshot.query, snapshot.searchOpen, snapshot.selectedInitials, session.entryId)
        }

    /** The pages screen's state; only while that screen is on top ([onPagesRoute]), a stale session is not saved. */
    fun pagesValue(onPagesRoute: Boolean): MyDocumentPagesValue? =
        myDocumentPagesSession?.takeIf { it.loaded && onPagesRoute }?.let { session ->
            val snapshot = session.controller.snapshot()
            val idByToken = myDocumentPagesEntityByLong.mapValues { it.value.id.toString() }
            MyDocumentPagesValue(
                session.documentId, snapshot.query, snapshot.searchOpen,
                snapshot.selection.mapNotNull { idByToken[it] }.toSet(),
            )
        }

    /**
     * Builds the cluster's deps. The result channels stay with the host: the reading destination's collectors read
     * them. [beforeSwitchDocument] is the pages screen's "switch document" edge, which needs the reading results.
     */
    fun navDeps(
        navController: NavHostController,
        myDocumentPagesResults: NavResultChannel<MyDocumentPagesResult>,
        myDocumentsResults: NavResultChannel<MyDocumentsResult>,
        beforeSwitchDocument: () -> Unit,
    ): MyDocumentsNavDeps {
        // Shared local vals rather than two independent copies of "launch the import picker" / "export this page" /
        // "export these pages": both MyDocumentPagesDeps' own top-level fields AND the MyDocumentPagesController
        // myDocumentPagesControllerFor builds are wired to the SAME instances.
        val onImportMyDocumentPage: () -> Unit = { importMyDocumentPages() }
        val onExportMyDocumentPage: (Long) -> Unit = { id -> exportMyDocumentPage(id) }
        val onExportSelectedMyDocumentPages: (List<Long>) -> Unit = { ids -> launchMyDocumentPagesExport(ids) }
        // Same shape one level up: MyDocumentsDeps' own onImport/onExport/onExportSelected AND the
        // MyDocumentsController myDocumentsControllerFor builds are wired to the SAME instances.
        val onImportMyDocument: () -> Unit = { importMyDocuments() }
        val onExportMyDocument: (Long) -> Unit = { id -> launchMyDocumentsExport(listOf(id), batch = false) }
        val onExportSelectedMyDocuments: (List<Long>) -> Unit = { ids -> launchMyDocumentsExport(ids, batch = true) }
        return MyDocumentsNavDeps(
            exitHost = { shell.exitHost() },
            setWindowTitle = { title -> shell.setWindowTitle(title) },
            myDocumentPagesResults = myDocumentPagesResults,
            myDocumentsResults = myDocumentsResults,
            myDocumentPages = MyDocumentPagesDeps(
                controllerFor = { documentId, documentInitials, onResult ->
                    myDocumentPagesControllerFor(
                        documentId, documentInitials, onResult,
                        onImport = onImportMyDocumentPage,
                        onExport = onExportMyDocumentPage,
                        onExportSelected = onExportSelectedMyDocumentPages,
                    )
                },
                titleFor = { documentName -> strings.myDocumentPagesTitle(documentName) },
                onImport = onImportMyDocumentPage,
                onExportSelected = onExportSelectedMyDocumentPages,
                onExportPage = onExportMyDocumentPage,
                beforeSwitchDocument = beforeSwitchDocument,
            ),
            myDocuments = MyDocumentsDeps(
                controllerFor = { entry, onResult -> myDocumentsControllerFor(navController, entry, onResult) },
                title = strings.myDocumentsTitle,
                onImport = onImportMyDocument,
                onExport = onExportMyDocument,
                onExportSelected = onExportSelectedMyDocuments,
                importNamePrompt = myDocumentImportNamePrompt,
                onConfirmImport = ::confirmImportMyDocument,
                onDismissImport = ::dismissImportMyDocument,
                routeForPages = { id ->
                    myDocumentsSession?.entityByLong?.get(id)?.let { doc ->
                        NavRoutes.myDocumentPages(
                            documentId = doc.id.toString(),
                            documentInitials = doc.initials,
                            documentName = doc.name,
                        )
                    }
                },
            ),
        )
    }

    // --- MyDocumentPages host baggage ------------------------------------------------------------

    /**
     * The bits of the CURRENTLY open `MyDocumentPages` session the file flows need to reach: the stable
     * load-index-Long -> Room-entity map `myDocumentPagesControllerFor` rebuilds on every entry, so imports/exports
     * can resolve the ids the controller hands them back to a real row. Only one `MyDocumentPages` destination is
     * ever composed at a time (it has no child destination of its own), so this single mutable map is exactly
     * classic's per-Activity-instance `entityByLong` field.
     */
    private var myDocumentPagesEntityByLong: Map<Long, MyDocumentPage> = emptyMap()

    /** The `MyDocumentPages` entry currently built; replaced by every [myDocumentPagesControllerFor] call. */
    private class MyDocumentPagesSession(val documentId: String) {
        lateinit var controller: MyDocumentPagesController
        /** True once the first load ran, i.e. the controller holds real state worth snapshotting. */
        var loaded = false
    }
    private var myDocumentPagesSession: MyDocumentPagesSession? = null

    /** Where the imported pages of one pages session go. */
    private class PageImportTarget(
        /** Stores and lists a page without refreshing the book; false when the document takes no pages now. */
        val addPage: (title: String, contentType: MyDocumentContentType, content: String) -> Deferred<Boolean>,
        /** Refreshes the book after the pages added so far, if there are any; it outlives the screen. */
        val refreshBook: () -> Unit,
    )

    /**
     * The current session's own, captured so an imported page, which arrives from a picker coroutine outside the arm's own
     * closures, can be added to the right controller. Refreshed by every [myDocumentPagesControllerFor] call.
     */
    private var pageImportTarget: PageImportTarget? = null

    /**
     * Tells the user that a change to a document or its pages did not reach the database: after an unfinished "Copy from
     * cloud" their rows may still be on their way (#4375).
     */
    private suspend fun reportNotSaved() {
        val waiting = try { MyDocumentBookManager.isCopyIncomplete() } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
        withContext(Dispatchers.Main) {
            userNotifier.showInfo(if (waiting) strings.myDocumentAwaitsSync else strings.errorOccurred, long = true)
        }
    }

    /** Runs a queued write of the My Documents screens; a failure is told to the user, not only logged. */
    private suspend fun reportingFailure(write: suspend () -> Unit) {
        try {
            write()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG_MY_DOCUMENTS, "Saving failed", e)
            reportNotSaved()
        }
    }

    /** Remember the picked pages by PERSISTENT id (see [PendingMyDocumentExports]) and open the folder picker. */
    internal fun launchMyDocumentPagesExport(tokens: List<Long>) {
        val ids = tokens.mapNotNull { myDocumentPagesEntityByLong[it]?.id?.toString() }
        if (ids.isEmpty()) return reportLostMyDocumentExport()
        pendingExports.restoreFrom(null)
        pendingExports.pageIds = ids
        val ticket = ++exportTicket
        shell.hostScope.launch { completeExportPick(ticket, documentPicker.openDocumentTree()) }
    }

    /**
     * Applies a folder pick to the pending export: runs it, or drops it silently when the pick was cancelled. A
     * folder with nothing left to export is reported, never ignored.
     */
    internal fun completeExportPick(ticket: Int, tree: DocumentRef?) {
        // A newer pick took over the pending state: this one was superseded and must leave it alone.
        if (ticket != exportTicket) return
        // Resolved by persistent id from the DB, not through a session: after a recreation (picker still open)
        // the session is rebuilt and may not be loaded.
        val batch = pendingExports.documentsBatch
        val pageIds = pendingExports.takePageIds()
        val documentIds = pendingExports.takeDocumentIds()
        pendingExports.documentsBatch = false
        if (tree == null) return
        when {
            exportSeam != null && (pageIds.isNotEmpty() || documentIds.isNotEmpty()) ->
                shell.hostScope.launch { exportSeam.invoke(pageIds.ifEmpty { documentIds }, pageIds.isNotEmpty(), batch, tree) }
            pageIds.isNotEmpty() -> exportMyDocumentPagesToFolder(pageIds, tree)
            documentIds.isEmpty() -> reportLostMyDocumentExport()
            batch -> exportMyDocumentsToFolder(documentIds, tree)
            else -> exportMyDocumentByIdToFolder(documentIds.first(), tree)
        }
    }

    /** One page per picked file, in filename order, like the documents-side import. */
    private fun importMyDocumentPages() {
        shell.hostScope.launch {
            val refs = documentPicker.openDocuments(MY_DOCUMENT_IMPORT_MIME_TYPES, multiple = true)
            if (refs.isEmpty()) return@launch
            val target = pageImportTarget ?: return@launch
            try {
                for (ref in refs.sortedBy { files.displayName(it) ?: "" }) {
                    // Refused, and the user told: the other files would be refused the same way.
                    if (!importMyDocumentPageFile(ref, target)) break
                }
            } finally {
                target.refreshBook()
            }
        }
    }

    /** Import a single text file as a new page. False when the document takes no pages now. */
    private suspend fun importMyDocumentPageFile(ref: DocumentRef, target: PageImportTarget): Boolean {
        try {
            val page = files.importPageFile(ref) ?: throw IOException("Cannot read the picked file")
            return target.addPage(page.title, page.contentType, page.content).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG_MY_DOCUMENT_PAGES, "Failed to import file", e)
            userNotifier.showInfo(strings.errorOccurred)
            return true
        }
    }

    /** Export one page through the save-or-share flow of [MyDocumentFiles.exportPage]. */
    private fun exportMyDocumentPage(id: Long) {
        val page = myDocumentPagesEntityByLong[id] ?: return
        shell.hostScope.launch {
            try {
                val pageWithContent = withContext(Dispatchers.IO) { myDocumentDao.pageByIdWithContent(page.id) } ?: return@launch
                files.exportPage(pageWithContent)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG_MY_DOCUMENT_PAGES, "Failed to export page", e)
                userNotifier.showInfo(strings.errorOccurred)
            }
        }
    }

    /** Export several pages into one chosen folder. */
    private fun exportMyDocumentPagesToFolder(ids: List<String>, tree: DocumentRef) {
        shell.hostScope.launch {
            try {
                val pages = withContext(Dispatchers.IO) {
                    ids.mapNotNull { myDocumentDao.pageByIdWithContent(IdType.fromString(it)) }
                }
                if (!files.exportPagesToFolder(pages, tree)) return@launch reportUnopenedExportFolder()
                userNotifier.showInfo(strings.myDocumentExportSuccess)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG_MY_DOCUMENT_PAGES, "Failed to export pages", e)
                userNotifier.showInfo(strings.errorOccurred)
            }
        }
    }

    /**
     * Builds the pages-within-a-document editor's controller for one destination entry. Mirror of classic
     * `MyDocumentPagesComposeActivity`'s `onCreate` + `reload` + `applyChanges` + `addPageToList`, all of which
     * needed Room and therefore could not live in the graph.
     *
     * [onImport]/[onExport]/[onExportSelected] are the SAME lambdas [MyDocumentPagesDeps] exposes at the top
     * level, so there is exactly one definition of "launch the import picker" / "export this page" / "export these
     * pages", not two copies that could drift.
     */
    private fun myDocumentPagesControllerFor(
        documentId: String,
        documentInitials: String,
        onResult: (MyDocumentPagesResult) -> Unit,
        onImport: () -> Unit,
        onExport: (id: Long) -> Unit,
        onExportSelected: (ids: List<Long>) -> Unit,
    ): MyDocumentPagesController {
        val docId = IdType(documentId)
        myDocumentPagesEntityByLong = emptyMap()

        lateinit var controller: MyDocumentPagesController
        val session = MyDocumentPagesSession(documentId)
        myDocumentPagesSession = session

        fun nextLongId(): Long = (myDocumentPagesEntityByLong.keys.maxOrNull() ?: -1L) + 1L

        /** The changes are stored already: a book that fails to refresh must not read as "not saved". */
        suspend fun refreshBook() {
            try {
                MyDocumentBookManager.refreshDocument(documentInitials)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG_MY_DOCUMENT_PAGES, "Refreshing the document failed", e)
            }
        }

        /** Imported pages are stored that the book does not show yet. Used only in the document's queue. */
        var bookIsBehind = false

        /**
         * Stores a new page, then lists it: never the other way round, or a page the database refuses (its document has no
         * row while a "Copy from cloud" is unfinished, #4375) would be on the list and lost; the user is told. Answers
         * whether the document takes pages, false when it has no row. Without [refresh] the caller refreshes the book: that
         * rebuilds its key map and reloads every window that shows it.
         */
        fun addPageToList(title: String, contentType: MyDocumentContentType, content: String, refresh: Boolean = true): Deferred<Boolean> {
            val takesPages = CompletableDeferred<Boolean>()
            MyDocumentBookManager.launcher.launch("mydocument-pages-$docId") {
                reportingFailure {
                    if (myDocumentDao.documentById(docId) == null) {
                        takesPages.complete(false)
                        return@reportingFailure reportNotSaved()
                    }
                    val pageId = IdType()
                    val page = MyDocumentPage(
                        id = pageId,
                        documentId = docId,
                        title = title,
                        pageKey = "page_$pageId",
                        contentType = contentType,
                        // The list's count, unless it no longer gets the new pages (left during an import of several files).
                        orderNumber = maxOf(withContext(Dispatchers.Main) { controller.totalCount.value }, (myDocumentDao.maxOrderNumber(docId) ?: -1) + 1),
                    )
                    myDocumentDao.insertPageWithContent(page, content)
                    if (!refresh) bookIsBehind = true
                    takesPages.complete(true)
                    withContext(Dispatchers.Main) {
                        // The list's own load may have read the stored page already.
                        if (myDocumentPagesSession !== session || myDocumentPagesEntityByLong.values.any { it.id == pageId }) return@withContext
                        val id = nextLongId()
                        myDocumentPagesEntityByLong = myDocumentPagesEntityByLong + (id to page)
                        val ct = if (contentType == MyDocumentContentType.HTML) ContentType.HTML else ContentType.MARKDOWN
                        controller.addPage(MyDocPageItem(id, title, ct, isAiGenerated = false))
                    }
                    // The screen may have been left, and its save run, before the page was listed.
                    if (refresh) refreshBook()
                }
            }.invokeOnCompletion { takesPages.complete(true) } // no-op when answered; a failure is of this page only
            return takesPages
        }
        pageImportTarget = PageImportTarget(
            addPage = { title, contentType, content -> addPageToList(title, contentType, content, refresh = false) },
            refreshBook = {
                MyDocumentBookManager.launcher.launch("mydocument-pages-$docId") {
                    if (bookIsBehind) {
                        bookIsBehind = false
                        refreshBook()
                    }
                }
            },
        )

        /**
         * Mirror of classic `applyChanges`: delete removed pages, persist reorders/renames, always refresh the
         * SWORD book, and post `MyDocumentChange.AiDocPages` for the deletions.
         */
        suspend fun applyChanges(ordered: List<MyDocPageItem>, changed: Set<Long>, deleted: Set<Long>, pages: Map<Long, MyDocumentPage>) {
            val removedPages = deleted.mapNotNull { pages[it] }
            val storedRemoved = removedPages.mapNotNull { myDocumentDao.pageById(it.id) }
            storedRemoved.forEach { myDocumentDao.deletePageWithContent(it) }
            val toUpdate = ArrayList<MyDocumentPage>()
            ordered.forEachIndexed { index, item ->
                val p = pages[item.id]?.copy() ?: return@forEachIndexed
                p.orderNumber = index
                p.title = item.name
                if (item.id in changed) { p.updatedAt = currentTimeMillis(); toUpdate.add(p) }
            }
            val updated = if (toUpdate.isEmpty()) 0 else myDocumentDao.updatePages(toUpdate)
            // Classic always refreshes: new pages are inserted directly to the DB in
            // addPageToList() without going through `changed`, so the SWORD book would otherwise be
            // stale.
            refreshBook()
            val deletedIds = deleted.mapNotNull { pages[it]?.id }
            if (deletedIds.isNotEmpty()) MyDocumentBookManager.notifyAiDocPagesChanged(MyDocumentChange.AiDocPages(deletedPageIds = deletedIds))
            // A page without a row took no change; a deleted one comes back when the rest of the copy arrives.
            if (updated < toUpdate.size || storedRemoved.size < removedPages.size && MyDocumentBookManager.isCopyIncomplete()) reportNotSaved()
        }

        controller = MyDocumentPagesController(
            onOpenPage = { id ->
                // Mirror of classic `openPage`/`returnWithPage`: auto-save-on-leave rather than
                // classic's save-changes prompt, then refresh the SWORD book's key map (a snapshot)
                // before the caller resolves the returned pageKey against it.
                myDocumentPagesEntityByLong[id]?.let { page ->
                    if (controller.dirty.value) controller.save()
                    MyDocumentBookManager.launcher.launch("mydocument-pages-$docId") {
                        MyDocumentBookManager.refreshDocument(documentInitials)
                        withContext(Dispatchers.Main) {
                            if (shell.isHostAlive) {
                                onResult(MyDocumentPagesResult.Selected(documentInitials, page.pageKey))
                            }
                        }
                    }
                }
            },
            onImport = onImport,
            onExport = onExport,
            onCreatePage = { name, type ->
                val ct = if (type == ContentType.HTML) MyDocumentContentType.HTML else MyDocumentContentType.MARKDOWN
                addPageToList(name, ct, "")
            },
            onExportSelected = onExportSelected,
            onSave = { ordered, changed, deleted ->
                val pages = myDocumentPagesEntityByLong.mapValues { it.value.copy() }
                MyDocumentBookManager.launcher.launch("mydocument-pages-$docId") {
                    reportingFailure { applyChanges(ordered, changed, deleted, pages) }
                }
            },
        )

        session.controller = controller
        shell.hostScope.launch {
            // The old screen's dispose-time autosave runs under this key; read only after it, or a
            // recreation with unsaved edits loads pre-save rows and a later Save writes them back.
            MyDocumentBookManager.launcher.join("mydocument-pages-$docId")
            val list = withContext(Dispatchers.IO) { myDocumentDao.pagesForDocument(docId) }
            myDocumentPagesEntityByLong = list.mapIndexed { i, p -> i.toLong() to p }.toMap()
            // Selection is saved by persistent page id: the load-order tokens change when pages are reordered or deleted.
            val restoredPagesValue = restoredPages()?.takeIf { it.documentId == documentId }
            val tokenById = list.mapIndexed { i, p -> p.id.toString() to i.toLong() }.toMap()
            controller.setPages(
                list.mapIndexed { i, p ->
                    MyDocPageItem(
                        id = i.toLong(),
                        name = p.title,
                        contentType = if (p.contentType == MyDocumentContentType.HTML) ContentType.HTML else ContentType.MARKDOWN,
                        isAiGenerated = p.sourcePromptId != null,
                    )
                },
                restored = restoredPagesValue?.let { r ->
                    MyDocumentPagesSnapshot(
                        r.query, r.searchOpen, r.selectedPageIds.mapNotNull { tokenById[it] }.toSet(),
                    )
                },
            )
            // Consumed: later visits to a Pages screen of this host start fresh, like classic.
            if (this@MyDocumentsHost.restoredPages() != null) consumeRestoredPages()
            session.loaded = true
        }

        return controller
    }

    // --- MyDocuments host baggage ----------------------------------------------------------------

    /**
     * Classic `MyDocumentsComposeActivity`'s `entityByLong` plus the controller it is memoised alongside -- see
     * [MyDocumentsDeps.controllerFor]'s kdoc for why this whole session must survive `MyDocumentPages` sitting on
     * top of its destination, the same shape the bookmark host's session uses for the label manager.
     */
    private class MyDocumentsSession(
        /** The back-stack entry this visit to the list belongs to; null only for a caller with no entry. */
        val entryId: String?,
    ) {
        lateinit var controller: MyDocumentsController
        var entityByLong: Map<Long, MyDocument> = emptyMap()
        /** True once the first load ran, i.e. the controller holds real state worth snapshotting. */
        var loaded = false
        /** The newest load; an older one must not publish over it. */
        var load: Job? = null
        private var nextToken = 0L

        /** A list id for one more document. Never one used before in this visit: a dialog may still hold it. */
        fun newToken(): Long = nextToken++
    }

    /**
     * The documents list's memoised session: one VISIT to the list, i.e. one back-stack entry. The list opens inside
     * the reading view's graph, so this host serves many visits, and each reads the documents afresh, as every
     * opening of the classic Activity did (issue #4364). The entry stays on the back stack under the pages editor
     * and across an Activity recreation; the session is dropped when it leaves. The bookmark list works the same way
     * (`BookmarkHost.bookmarksSession`).
     */
    private var myDocumentsSession: MyDocumentsSession? = null

    /**
     * Classic `MyDocumentsComposeActivity`'s `controller` plus its `onCreate` `reload()`, memoised on
     * [myDocumentsSession] -- see [MyDocumentsDeps.controllerFor] for why this controller must survive the pages
     * editor sitting on top of its destination.
     *
     * [onResult] is threaded through for shape parity with [myDocumentPagesControllerFor], but nothing below
     * actually calls it: `onOpen` is a no-op here (the arm's own `onOpen`, built from
     * [MyDocumentsDeps.routeForPages], handles the drill-down instead), and the `Selected` result reaches the documents channel through the pages child's own
     * channel rather than through this controller.
     */
    @Suppress("UNUSED_PARAMETER")
    private fun myDocumentsControllerFor(
        navController: NavHostController,
        entry: NavBackStackEntry?,
        onResult: (MyDocumentsResult) -> Unit,
    ): MyDocumentsController {
        myDocumentsSession?.let { if (it.entryId == entry?.id) return it.controller }

        val session = MyDocumentsSession(entry?.id)

        /**
         * Mirror of classic `applyChanges`: delete removed documents (and their pages, CASCADE), persist
         * reorders/renames/descriptions, and post `MyDocumentChange.AiDocPages` for the deletions.
         */
        fun applyMyDocumentsChanges(ordered: List<MyDocItem>, changed: Set<Long>, deleted: Set<Long>) {
            val removedDocs = deleted.mapNotNull { session.entityByLong[it] }
            // The entity edits are in-memory and immediate, so the screen that follows already sees them.
            val toUpdate = ArrayList<MyDocument>()
            ordered.forEachIndexed { index, item ->
                val doc = session.entityByLong[item.id] ?: return@forEachIndexed
                doc.orderNumber = index
                doc.name = item.name
                doc.description = item.description.ifEmpty { null }
                if (item.id in changed) { doc.updatedAt = currentTimeMillis(); toUpdate.add(doc) }
            }
            // Must-complete: the user's Save must reach the database even if this host is destroyed
            // right after it, so it runs in the application scope rather than the host scope.
            // The ordered "mydocument-sync" key keeps two quick Saves in order, and keeps them behind a sync's own writes.
            MyDocumentBookManager.launcher.launch("mydocument-sync") { reportingFailure {
                val deletedPageIds = removedDocs.flatMap { doc -> myDocumentDao.pagesForDocument(doc.id).map { it.id } }
                val freshDocs = removedDocs.mapNotNull { myDocumentDao.documentById(it.id) }
                // JSword's Activator and SwordGenBook are not thread-safe: registration changes stay on Main.
                withContext(Dispatchers.Main) { freshDocs.forEach { MyDocumentBookManager.unregisterDocument(it.initials) } }
                freshDocs.forEach { myDocumentDao.delete(it) }
                var updated = 0
                if (toUpdate.isNotEmpty()) {
                    updated = myDocumentDao.updateDocuments(toUpdate)
                    // A rename must reach the registered books (document chooser, pages title), not just the database.
                    MyDocumentBookManager.refreshRegisteredNames(toUpdate)
                }
                if (deletedPageIds.isNotEmpty()) withContext(Dispatchers.Main) {
                    MyDocumentBookManager.notifyAiDocPagesChanged(MyDocumentChange.AiDocPages(deletedPageIds = deletedPageIds))
                }
                withContext(Dispatchers.Main) { reloadVisitOpenedAfter(session) }
                if (updated < toUpdate.size || freshDocs.size < removedDocs.size && MyDocumentBookManager.isCopyIncomplete()) reportNotSaved()
            } }
        }

        session.controller = MyDocumentsController(
            // See this function's own kdoc: the real "open" handling lives in the arm, not here.
            onOpen = {},
            onImport = { importMyDocuments() },
            onExport = { id -> launchMyDocumentsExport(listOf(id), batch = false, session) },
            onCreate = { name -> createMyDocument(session, name) },
            onExportSelected = { ids -> launchMyDocumentsExport(ids, batch = true, session) },
            onSave = { ordered, changed, deleted -> applyMyDocumentsChanges(ordered, changed, deleted) },
        )
        myDocumentsSession = session
        loadMyDocuments(session)
        if (entry != null) shell.hostScope.launch {
            navController.awaitEntryGone(entry.id)
            if (myDocumentsSession === session) myDocumentsSession = null
        }
        return session.controller
    }

    /** Reads the documents into [session]'s list, which keeps its search and selection; the first load restores the saved ones. */
    private fun loadMyDocuments(session: MyDocumentsSession) {
        session.load?.cancel()
        session.load = shell.hostScope.launch {
            // The old composition queues its must-complete autosave on disposal. Re-read only
            // after that ordered work; replaying old changed/deleted tokens would apply it twice.
            MyDocumentBookManager.launcher.join("mydocument-sync")
            val docs = withContext(Dispatchers.IO) { myDocumentDao.allDocuments() }
            // A reload never discards edits the user has not saved yet.
            if (session.loaded && session.controller.dirty.value) return@launch
            // Only the visit that was saved is resumed; one opened after it starts fresh.
            val saved = restoredDocumentsSearch()?.takeIf { it.entryId == session.entryId }
            // A document keeps its token over a reload: an open rename or delete dialog names its row by it.
            val tokens = session.entityByLong.entries.associate { (token, doc) -> doc.id to token }
            val byToken = docs.associateBy { tokens[it.id] ?: session.newToken() }
            session.entityByLong = byToken
            session.controller.setDocuments(
                byToken.map { (token, d) ->
                    MyDocItem(
                        id = token,
                        initials = d.initials,
                        name = d.name,
                        description = d.description ?: "",
                        isAiGenerated = d.sourcePromptId != null,
                        canDelete = MyDocumentBookManager.canDeleteDocument(d),
                    )
                },
                restored = if (session.loaded) session.controller.searchSnapshot() else saved?.toSnapshot(),
            )
            if (saved != null) consumeRestoredDocumentsSearch()
            session.loaded = true
        }
    }

    /**
     * A write of [session] has ended. When the user has opened the list again meanwhile, that visit may have read the
     * documents before the write: read them again.
     */
    private fun reloadVisitOpenedAfter(session: MyDocumentsSession?) {
        myDocumentsSession?.takeIf { it !== session && shell.isHostAlive }?.let { loadMyDocuments(it) }
    }

    /**
     * Puts [document], just written to the database, on [session]'s list. A reload can get there between the write
     * and this call, and a document listed twice would be deleted by deleting the "extra" row.
     */
    private fun showNewDocument(session: MyDocumentsSession, document: MyDocument) {
        // The first load may have read the documents before the write, and would publish a list without this one:
        // read again. Later loads cannot: adding the row makes the list dirty, and none publishes over that.
        if (!session.loaded) return loadMyDocuments(session)
        if (session.entityByLong.values.any { it.id == document.id }) return
        val id = session.newToken()
        session.entityByLong = session.entityByLong + (id to document)
        session.controller.addDocument(
            MyDocItem(id, document.initials, document.name, "", isAiGenerated = false, canDelete = true),
        )
    }

    /** Mirror of classic `createNewDocument`: insert + register a fresh empty document, then add it to the session's list. */
    private fun createMyDocument(session: MyDocumentsSession, name: String) {
        MyDocumentBookManager.launcher.launch("mydocument-create") {
            val initials = MyDocumentBookManager.generateInitials(name)
            val newDoc = MyDocument(id = myDocumentDao.newMyDocumentId(initials), name = name, initials = initials, orderNumber = withContext(Dispatchers.Main) { session.controller.totalCount.value })
            myDocumentDao.insert(newDoc)
            withContext(Dispatchers.Main) {
                MyDocumentBookManager.registerDocument(newDoc)
                if (!shell.isHostAlive || myDocumentsSession !== session) return@withContext reloadVisitOpenedAfter(session)
                showNewDocument(session, newDoc)
            }
        }
    }

    /** A folder was picked but cannot be opened: a failure, unlike a cancelled pick. */
    private fun reportUnopenedExportFolder() {
        Log.e(TAG_MY_DOCUMENTS, "The picked export folder cannot be opened")
        userNotifier.showInfo(strings.errorOccurred)
    }

    /** A folder was picked but the export target is gone: never drop it silently. */
    private fun reportLostMyDocumentExport() {
        Log.e(TAG_MY_DOCUMENTS, "Export folder picked but no pending export target survived")
        userNotifier.showInfo(strings.errorOccurred)
    }

    /** Picked files awaiting a user-entered name; [myDocumentImportNamePrompt] is shown while non-null. */
    private var pendingMyDocumentImportRefs: List<DocumentRef>? = null

    /**
     * Classic's `importNamePrompt` Compose state as a host flow -- see [MyDocumentsDeps.importNamePrompt]'s kdoc for
     * why it cannot be `remember`ed in the arm.
     */
    internal val myDocumentImportNamePrompt = MutableStateFlow<String?>(null)

    private fun importMyDocuments() {
        importPicking = true
        shell.hostScope.launch { completeImportPick(documentPicker.openDocuments(MY_DOCUMENT_IMPORT_MIME_TYPES, multiple = true)) }
    }

    private fun completeImportPick(refs: List<DocumentRef>) {
        importPicking = false
        // Parity with classic showImportNameDialog: don't import immediately -- stash the files
        // and open the import name dialog pre-filled with the same default name; import runs on
        // the user's confirm.
        if (refs.isNotEmpty()) {
            pendingMyDocumentImportRefs = refs
            myDocumentImportNamePrompt.value =
                strings.newDocumentName((myDocumentsSession?.entityByLong?.size ?: 0) + 1)
        }
    }

    /** Import name dialog confirmed: run the import with the user's chosen name, then clear pending state. */
    private fun confirmImportMyDocument(name: String) {
        val refs = pendingMyDocumentImportRefs
        myDocumentImportNamePrompt.value = null
        pendingMyDocumentImportRefs = null
        if (refs != null) importMyDocumentFromFiles(name, refs)
    }

    /** Import name dialog dismissed: drop the pending files without importing. */
    private fun dismissImportMyDocument() {
        myDocumentImportNamePrompt.value = null
        pendingMyDocumentImportRefs = null
    }

    /**
     * Remember the picked documents by PERSISTENT id (see [PendingMyDocumentExports]) and open the folder picker.
     * [tokens] are list ids of [session]: in another visit the same number names another document.
     */
    internal fun launchMyDocumentsExport(tokens: List<Long>, batch: Boolean) =
        launchMyDocumentsExport(tokens, batch, myDocumentsSession)

    private fun launchMyDocumentsExport(tokens: List<Long>, batch: Boolean, session: MyDocumentsSession?) {
        val ids = tokens.mapNotNull { session?.entityByLong?.get(it)?.id?.toString() }
        if (ids.isEmpty()) return reportLostMyDocumentExport()
        pendingExports.restoreFrom(null)
        pendingExports.documentIds = ids
        pendingExports.documentsBatch = batch
        val ticket = ++exportTicket
        shell.hostScope.launch { completeExportPick(ticket, documentPicker.openDocumentTree()) }
    }

    /**
     * Import selected text files as a new document under the user-entered [documentName]. Ported from classic
     * `MyDocumentsComposeActivity.importFromFiles` (`Dispatchers.IO` body). The name dialog can still be confirmed
     * while the list fades out: with its visit over, the import only lacks a list to add the document to.
     */
    private fun importMyDocumentFromFiles(documentName: String, refs: List<DocumentRef>) {
        val session = myDocumentsSession
        MyDocumentBookManager.launcher.launch("mydocument-create") {
            try {
                val entries = files.readDocumentFiles(refs)

                if (entries.isEmpty()) {
                    withContext(Dispatchers.Main) { userNotifier.showInfo(strings.myDocumentImportEmptySelection) }
                    return@launch
                }

                val initials = MyDocumentBookManager.generateInitials(documentName)
                val newDocument = MyDocument(
                    id = myDocumentDao.newMyDocumentId(initials),
                    name = documentName,
                    initials = initials,
                    orderNumber = session?.controller?.totalCount?.value ?: myDocumentDao.allDocuments().size,
                )
                myDocumentDao.insert(newDocument)

                for ((index, entry) in entries.withIndex()) {
                    val contentType = when {
                        entry.fileName.endsWith(".html", true)
                            || entry.fileName.endsWith(".htm", true) -> MyDocumentContentType.HTML
                        else -> MyDocumentContentType.MARKDOWN
                    }
                    val rawName = entry.fileName.substringBeforeLast(".")
                    val title = rawName.replace(Regex("^\\d+-"), "").trim()
                        .ifEmpty { strings.newPageName(index + 1) }

                    val pageId = IdType()
                    val page = MyDocumentPage(
                        id = pageId,
                        documentId = newDocument.id,
                        title = title,
                        pageKey = "page_$pageId",
                        contentType = contentType,
                        orderNumber = index,
                    )
                    myDocumentDao.insertPageWithContent(page, entry.content)
                }

                withContext(Dispatchers.Main) {
                    MyDocumentBookManager.registerDocument(newDocument)
                    if (session == null || !shell.isHostAlive || myDocumentsSession !== session) {
                        return@withContext reloadVisitOpenedAfter(session)
                    }
                    showNewDocument(session, newDocument)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG_MY_DOCUMENTS, "Failed to import files", e)
                withContext(Dispatchers.Main) { userNotifier.showInfo(strings.errorOccurred) }
            }
        }
    }

    /**
     * Resolve the single pending document by persistent id (the session may not be loaded after a recreate) and
     * export it; an unresolvable id shows the generic error toast.
     */
    private fun exportMyDocumentByIdToFolder(id: String, tree: DocumentRef) {
        shell.hostScope.launch {
            val document = withContext(Dispatchers.IO) { myDocumentDao.documentById(IdType.fromString(id)) }
            if (document == null) reportLostMyDocumentExport()
            else exportMyDocumentToFolder(document, tree)
        }
    }

    /** Export one document's pages to a chosen tree folder. */
    private suspend fun exportMyDocumentToFolder(document: MyDocument, tree: DocumentRef) {
        try {
            val pages = withContext(Dispatchers.IO) { myDocumentDao.pagesWithContentForDocument(document.id) }
            if (pages.isEmpty()) return
            if (!files.exportPagesToFolder(pages, tree)) return reportUnopenedExportFolder()
            userNotifier.showInfo(strings.myDocumentExportSuccess)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG_MY_DOCUMENTS, "Failed to export document", e)
            userNotifier.showInfo(strings.errorOccurred)
        }
    }

    /**
     * Export several documents into one chosen folder, each into its OWN subdirectory -- two documents can hold
     * same-named pages, and a flat batch export would collide.
     */
    private fun exportMyDocumentsToFolder(ids: List<String>, tree: DocumentRef) {
        shell.hostScope.launch {
            try {
                val exports = withContext(Dispatchers.IO) {
                    ids.mapNotNull { id ->
                        val document = myDocumentDao.documentById(IdType.fromString(id)) ?: return@mapNotNull null
                        // Fetch first, and skip a page-less document BEFORE creating its subdirectory --
                        // otherwise a batch containing an empty document leaves a stray empty folder.
                        val pages = myDocumentDao.pagesWithContentForDocument(document.id)
                        if (pages.isEmpty()) return@mapNotNull null
                        val folderName = document.name
                            .replace(FILE_NAME_CHARS, "")
                            .take(50)
                            .ifEmpty { document.initials }
                        DocumentFolderExport(folderName, pages)
                    }
                }
                if (!files.exportDocumentsToFolder(exports, tree)) return@launch reportUnopenedExportFolder()
                userNotifier.showInfo(strings.myDocumentExportSuccess)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG_MY_DOCUMENTS, "Failed to export documents", e)
                userNotifier.showInfo(strings.errorOccurred)
            }
        }
    }

    // Last member on purpose: restoring may resume a pick at once, and that touches every property above.
    init {
        restore(restored)
    }
}
