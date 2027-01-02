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
package net.bible.android.control.versification

import androidx.annotation.VisibleForTesting
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import net.bible.sharedcore.cloud.DocumentSyncStarter
import net.bible.sharedcore.log.Log
import net.bible.sharedcore.platform.OrderedLauncher
import net.bible.sharedlogic.addons.StrongsAddonProvider
import net.bible.sharedlogic.knowledgegraph.KnowledgeGraphService
import net.bible.sharedlogic.platform.AddonCatalog
import net.bible.sharedlogic.platform.STRONGS_TARGET_KEY
import net.bible.sharedlogic.sync.withMonitor
import kotlin.concurrent.Volatile
import net.bible.android.control.document.DocumentChanges
import net.bible.android.control.search.ftsIndexManager
import net.bible.android.database.SwordDocumentInfo
import net.bible.service.cloudsync.documents.DocumentSync
import net.bible.service.cloudsync.documents.DocumentSyncSettings
import net.bible.service.cloudsync.documents.isSyncableDocument
import net.bible.service.cloudsync.documents.shouldAutoUpload
import net.bible.service.db.DatabaseContainer
import net.bible.service.download.DownloadManager
import net.bible.service.sword.SwordContentFacade
import net.bible.service.sword.knowledgegraph.KnowledgeGraphBookManager
import net.bible.service.sword.knowledgegraph.KnowledgeGraphNames
import net.bible.service.sword.knowledgegraph.isKnowledgeGraph
import org.crosswire.common.activate.Activator
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.BookCategory
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.BooksEvent
import org.crosswire.jsword.book.BooksListener
import org.crosswire.jsword.book.basic.AbstractBook
import org.crosswire.jsword.book.strongs.StrongsOverlays
import org.crosswire.jsword.book.sword.SwordBook
import org.crosswire.jsword.book.sword.ZVerseBackend
import org.crosswire.jsword.book.sword.state.OpenFileStateManager
import org.crosswire.jsword.versification.VersificationsMapper

/**
 * @author Martin Denham [mjdenham at gmail dot com]
 */
class BookInstallWatcher(
    private val launcher: OrderedLauncher,
    private val syncStarter: DocumentSyncStarter,
    private val documentSync: net.bible.service.cloudsync.DocumentSyncProvider,
    private val documentSettings: DocumentSyncSettings,
    private val addonCatalog: AddonCatalog,
    private val knowledgeGraph: KnowledgeGraphService? = null,
    private val knowledgeGraphNames: KnowledgeGraphNames? = null,
) {
    /** For tests only: runs at the start of every backup-db write, inside the ordered launch. */
    @VisibleForTesting
    var beforeWrite: suspend () -> Unit = {}

    /** For tests only: runs after the Strong's add-ons are cleared and before the texts rendered with them are. */
    @VisibleForTesting
    var betweenStrongsClears: () -> Unit = {}

    private val strongsAddons = StrongsAddonProvider(catalog = { addonCatalog.strongsAddons })

    private val strongsTargetsLock = SynchronizedObject()

    /**
     * The Bible that each installed Strong's add-on serves, both by initials. JSword reports a replacement only as the
     * new book, when the conf that named the previous Bible is gone.
     */
    private val strongsTargets = HashMap<String, String>()

    private val docDao get() = DatabaseContainer.instance.repoDb.swordDocumentInfoDao()

    /**
     * Idempotent per PROCESS: JSword's installed-books list is static, while a Koin restart builds a new
     * watcher instance. The previously registered listener (of any instance) is removed first, so exactly
     * one watcher listener, the latest, stays registered.
     *
     * Also gives JSword the installed Strong's add-ons. They are registered here because what they cache is right only
     * while this watcher clears it. The installed knowledge graph is looked up before this returns, so that it is known
     * when the windows are restored.
     */
    fun startListening() {
        // Before and after: an update between adding the listener and the second pass has replaced the conf already.
        rememberStrongsTargets()
        withMonitor(Companion) {
            registered?.let { Books.installed().removeBooksListener(it) }
            Books.installed().removeBooksListener(listener)
            Books.installed().addBooksListener(listener)
            registered = listener
            strongsAddons.clear() // books that were registered before anyone listened
            StrongsOverlays.provider = strongsAddons
        }
        rememberStrongsTargets()
        // Not in the monitor, because the list of add-ons takes the lock of [Books].
        try {
            if (lookForKnowledgeGraph()) {
                DocumentChanges.notifyKnowledgeGraphChanged()
                // Names are known already only when this is not the start of the app. They read a file, so not here.
                launcher.launch(KNOWLEDGE_GRAPH_KEY) {
                    if (knowledgeGraphNames?.load(emptyList()) == true) DocumentChanges.notifyKnowledgeGraphChanged()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e(TAG, "Looking for a knowledge graph failed", e)
        }
    }

    /** True when the graph is another one than before. The windows are not told. */
    private fun lookForKnowledgeGraph(): Boolean {
        val graph = knowledgeGraph ?: return false
        val changed = graph.refresh()
        KnowledgeGraphBookManager.syncRegistration { graph.availability.value }
        if (changed) knowledgeGraphNames?.graphChanged()
        return changed
    }

    private suspend fun refreshKnowledgeGraph() {
        if (!lookForKnowledgeGraph()) return
        // Before the windows are told. Names that are not read in time are asked for again when a list shows them.
        knowledgeGraphNames?.load(emptyList())
        DocumentChanges.notifyKnowledgeGraphChanged()
    }

    /**
     * After the caches are cleared: looks for the knowledge graph again when [book] is an add-on. Any add-on, because a
     * replacement may no longer name the graph that it had. Launched, for the reason given at [launchStrongsChange].
     */
    private fun launchKnowledgeGraphChange(book: Book) {
        if (book.bookCategory != BookCategory.AND_BIBLE) return
        launcher.launch(KNOWLEDGE_GRAPH_KEY) { refreshKnowledgeGraph() }
    }

    /**
     * Adds the installed add-ons that no event has told about; what an event told is newer than this list. Not to be
     * called in the monitor of [startListening], because the list takes the lock of [Books]. The confs are in memory.
     */
    private fun rememberStrongsTargets() {
        for (book in Books.installed().getBooks()) {
            val target = book.bookMetaData.getProperty(STRONGS_TARGET_KEY) ?: continue
            synchronized(strongsTargetsLock) { strongsTargets.getOrPut(book.initials) { target } }
        }
    }

    /**
     * Install/uninstall events fire in quick succession (e.g. replace = remove + add); the backup-db writes
     * are launched under one key so they land in event order (add then remove leaves the book absent).
     */
    @VisibleForTesting val listener: BooksListener = object : BooksListener {
        override fun bookAdded(ev: BooksEvent) {
            val book = ev.book!!
            // Made by the app: no module to back up, upload or cache.
            if (book.isKnowledgeGraph) return
            Activator.deactivate(book)
            initialiseRequiredMapping(book)
            launcher.launch(DB_KEY) { DatabaseContainer.writeGate.pass { addBookToDb(book) } }
            // Suppress the echo: a module installed *by* a sync download must not immediately
            // be auto-pushed back to the cloud it just came from.
            //
            // isSyncableDocument is essential here, not merely defensive: this listener fires for
            // *every* book registered into JSword, including the MyDocument pseudo-books that
            // MyDocumentBookManager registers at startup. Those have no configFile, so packaging
            // them threw an NPE and raised a user-facing error notification (OSTicket 3392).
            // Capture the install origin while JSword is still inside the sync install callback;
            // the guard may be removed before the deferred preferences load completes.
            val installedFromSync = book.isSyncableDocument && documentSync.get().isInstallingFromSync(book.initials)
            // Capture the event's origin now: deferred work must not mistake startup discovery for an install.
            val startupDiscovery = ev.startupDiscovery
            launcher.launch("book-install-auto-upload") {
                DatabaseContainer.writeGate.pass {
                    documentSettings.ensureLoaded()
                    if (book.isSyncableDocument
                        && !startupDiscovery
                        && !installedFromSync
                        && shouldAutoUpload(
                            documentSettings.enabled,
                            documentSettings.autoUpload,
                            documentSettings.blockList.isBlocked(book.initials),
                            documentSettings.isAutoTransferAllowed,
                        )
                    ) {
                        syncStarter.pushDocuments(listOf(book.initials))
                    }
                }
            }
            clearAddonCaches()
            val targets = changedStrongsTargets(book, installed = true)
            if (!startupDiscovery) launchStrongsChange(targets)
            launchKnowledgeGraphChange(book)
        }

        override fun bookRemoved(ev: BooksEvent) {
            // Document sync: local uninstall does NOT propagate to the cloud by default.
            // "Remove from sync" (tombstone) is an explicit action in CloudDocumentsActivity.
            if (ev.book!!.isKnowledgeGraph) {
                // Registering the Sword driver again drops the app-made book: bring it back while there is a graph.
                launcher.launch(KNOWLEDGE_GRAPH_KEY) { refreshKnowledgeGraph() }
                return
            }
            clearAddonCaches()
            val book = ev.book!!
            launcher.launch(DB_KEY) { DatabaseContainer.writeGate.pass { removeBookFromDb(book) } }
            launchStrongsChange(changedStrongsTargets(book, installed = false))
            launchKnowledgeGraphChange(book)
        }
    }

    /**
     * What is made from other caches goes last. In another order a window that reads in between would cache its chapter
     * again with the old numbers. A render that is under way during this does not cache its chapter.
     */
    private fun clearAddonCaches() {
        addonCatalog.clearCaches()
        strongsAddons.clear()
        betweenStrongsClears()
        SwordContentFacade.clearCaches()
    }

    /**
     * The Bibles whose numbers change when [addon] is installed or removed: the one it names (a removed add-on still
     * does, in memory) and the one it served until now. Empty for any other book.
     */
    private fun changedStrongsTargets(addon: Book, installed: Boolean): List<String> {
        val target = addon.bookMetaData.getProperty(STRONGS_TARGET_KEY)
        val previous = synchronized(strongsTargetsLock) {
            if (installed && target != null) strongsTargets.put(addon.initials, target) else strongsTargets.remove(addon.initials)
        }
        return listOfNotNull(previous, target).distinctBy { it.lowercase() }
    }

    /**
     * After the caches are cleared: checks the search indexes of the Bibles [targets] and tells the open windows.
     * Launched, because [Books] calls its listeners under its own lock, on the main thread too.
     */
    private fun launchStrongsChange(targets: List<String>) {
        if (targets.isEmpty()) return
        launcher.launch(STRONGS_KEY) {
            try {
                val bibles = Books.installed().getBooks().filter { book -> targets.any { it.equals(book.initials, ignoreCase = true) } }
                ftsIndexManager()?.revalidateIndexStatuses(bibles)
            } finally {
                targets.forEach(DocumentChanges::notifyStrongsAddonChanged)
            }
        }
    }

    private suspend fun addBookToDb(book: Book) {
        beforeWrite()
        Log.i(DownloadManager.TAG, "Adding ${book.name} to document backup database")
        // Replacement emits only bookAdded: keep app-owned fields, not the old module description.
        // A genuine preceding bookRemoved has already deleted the row under this same ordered key.
        val previous = docDao.getBook(book.initials)
        // The user's retained key wins over the archive's own key, but only when it actually works:
        // a failed unlock clears the key, so fall back to a working archive key rather than lose it.
        var retainedKey = previous?.cipherKey
        if (book.isEnciphered && !retainedKey.isNullOrEmpty()) {
            val archiveKey = book.unlockKey
            if (!tryCipherKey(book, retainedKey)
                && !archiveKey.isNullOrEmpty() && archiveKey != retainedKey && tryCipherKey(book, archiveKey)) {
                retainedKey = archiveKey
            }
        }
        docDao.insert(SwordDocumentInfo(
            book.initials,
            book.name,
            book.abbreviation,
            book.language.name,
            previous?.repository ?: "",
            retainedKey,
        ))
    }

    /**
     * Unlocks [book] with [key] and checks that [key] really decodes the module; a rejected key leaves
     * the book locked. JSword's own check in [Book.unlock] is not enough on its own: the pooled
     * zText/zCom file state (shared by every Book of the same name) caches the last decoded block,
     * so after the previous installation was read it "verifies" any key against stale plaintext.
     */
    private fun tryCipherKey(book: Book, key: String): Boolean {
        if (!book.unlock(key)) return false
        if (decodesWithoutBlockCache(book)) return true
        book.bookMetaData.resetLock()
        return false
    }

    /**
     * Deciphers and decompresses the first populated block from disk, bypassing the block cache.
     * Only [ZVerseBackend] modules (zText/zCom) can be probed; other backends (raw, zLD, GenBook)
     * return true and rely on JSword's own [Book.unlock] check.
     */
    private fun decodesWithoutBlockCache(book: Book): Boolean {
        val backend = (book as? AbstractBook)?.backend as? ZVerseBackend ?: return true
        val keys = book.getGlobalKeyList()
        if (keys.getCardinality() == 0) return true
        // Opening the module files can fail for an unreadable archive; that must read as "does not decode",
        // not abort the whole row write (which would also drop the retained repository and key).
        val state = try { backend.initState() } catch (e: Exception) {
            Log.w(TAG, "Cannot open ${book.initials} to probe the cipher key: ${e.message}")
            return false
        }
        return try {
            state.lastBlockNum = -1
            state.lastTestament = null
            state.lastUncompressed = null
            backend.readRawContent(state, keys.get(0))
            true
        } catch (e: Exception) {
            Log.w(TAG, "Cipher key does not decode ${book.initials}: ${e.message}")
            false
        } finally {
            OpenFileStateManager.instance().release(state)
        }
    }

    /**
     * Suspends until every install/uninstall row write queued so far (including retained cipher key
     * restoration) has run. Must not be called from inside the watcher's own ordered writes.
     */
    suspend fun awaitPendingInstalls() = launcher.join(DB_KEY)

    /**
     * Changes the backup-db row of [initials] AFTER every install/uninstall write already queued.
     *
     * JSword fires [BooksListener.bookAdded] synchronously inside `install()`, but the row insert it causes is
     * queued under [DB_KEY]. Code that amends the row right after an install (the repository name in
     * `DownloadManager.installBook`, the cipher key in `DocumentSync`) must therefore queue behind it:
     * a direct DAO read/update could run before the insert (row missing: change lost) or race its snapshot
     * of the retained app-owned fields during reinstall.
     *
     * [update] gets the current row (null when there is none) and returns the row to store, or null to leave
     * the table unchanged. The write runs in the application scope, so cancelling a caller cannot skip it.
     */
    fun launchRowUpdate(initials: String, update: (SwordDocumentInfo?) -> SwordDocumentInfo?): Job =
        launcher.launch(DB_KEY) {
            DatabaseContainer.writeGate.pass {
                val updated = update(docDao.getBook(initials)) ?: return@pass
                docDao.insert(updated) // REPLACE: updates an existing row, inserts a missing one
            }
        }

    /** [launchRowUpdate], suspending until the row write has run. */
    suspend fun updateRow(initials: String, update: (SwordDocumentInfo?) -> SwordDocumentInfo?) {
        launchRowUpdate(initials, update).join()
    }

    private suspend fun removeBookFromDb(book: Book) {
        beforeWrite()
        docDao.deleteByOsisId(book.initials)
    }

    /**
     * pre-initialise mappings to prevent pauses during interaction
     */
    private fun initialiseRequiredMapping(book: Book) {
        if (book is SwordBook) {
            val versification = book.versification
            // initialise in the background to allow normal startup to continue
            launcher.launch("v11n-mapping") {
                withContext(Dispatchers.Default) {
                    Log.i(TAG, "AVMAP Initialise v11n mappings for " + versification.name)
                    VersificationsMapper.instance().ensureMappingDataLoaded(versification)
                }
            }
        }
    }

    private companion object {
        /** Listener most recently registered by any instance; guarded by withMonitor(Companion). */
        @Volatile
        var registered: BooksListener? = null

        const val TAG = "BookInstallWatcher"
        const val DB_KEY = "book-install"
        const val STRONGS_KEY = "strongs-addon"
        const val KNOWLEDGE_GRAPH_KEY = "knowledge-graph-addon"
    }
}
