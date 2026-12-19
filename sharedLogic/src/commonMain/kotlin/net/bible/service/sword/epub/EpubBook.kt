/*
 * Copyright (c) 2022-2026 Martin Denham, Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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

package net.bible.service.sword.epub

import androidx.annotation.VisibleForTesting
import net.bible.sharedcore.log.Log
import net.bible.sharedcore.platform.AppDirectories
import net.bible.sharedlogic.sync.withMonitor
import org.crosswire.common.util.KFiles
import net.bible.sharedlogic.platform.EpubStoreEdge
import org.koin.mp.KoinPlatform
import net.bible.android.database.EpubDatabase
import net.bible.android.database.epubMigrations
import net.bible.service.db.buildAppDatabase
import net.bible.service.db.deleteAppDatabase
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.BookCategory
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.KeyType
import org.crosswire.jsword.book.basic.AbstractBookDriver
import org.crosswire.jsword.book.sword.AbstractKeyBackend
import org.crosswire.jsword.book.sword.Backend
import org.crosswire.jsword.book.sword.BookType
import org.crosswire.jsword.book.sword.SwordBookMetaData
import org.crosswire.jsword.book.sword.SwordGenBook
import org.crosswire.jsword.passage.DefaultKeyList
import org.crosswire.jsword.passage.Key
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.platform.AppEnvironment
import okio.Path
import okio.Path.Companion.toPath
import org.crosswire.common.util.NetUtil
import okio.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext

fun getConfig(
    initials: String,
    abbreviation: String,
    description: String,
    language: String,
    version: Long,
    about: String,
    path: String,
): String = """
[$initials]
Description=$description
Abbreviation=$abbreviation
Category=${BookCategory.GENERAL_BOOK.name}
AndBibleEpubModule=1
AndBibleEpubDir=$path
Lang=$language
Version=$version
Encoding=UTF-8
SourceType=OSIS
ModDrv=RawGenBook
DistributionLicense=Unknown
About=$about
"""

const val TAG = "EpubBook"

/** A regenerable cache; a corrupt file is moved aside and recreated empty like every app database ([buildAppDatabase]). */
fun getEpubDatabase(name: String): EpubDatabase = buildAppDatabase<EpubDatabase>(name, *epubMigrations)

class EpubSwordDriver: AbstractBookDriver() {
    override fun getBooks(): Array<Book> {
        return emptyArray()
    }

    override fun getDriverName(): String {
        return "EpubSwordDriver"
    }

    override fun isDeletable(book: Book): Boolean {
        return true
    }

    override fun delete(book: Book) {
        val backend = (book as? SwordGenBook)?.backend as? EpubBackend
        if (backend != null) backend.delete() else Books.installed().removeBook(book)
    }
}

class EpubBackend(private val createState: () -> EpubBackendState, metadata: SwordBookMetaData): AbstractKeyBackend<EpubBackendState>(metadata) {
    /** An already opened state (manual installs): it counts as built, so delete() and closeIfOpened() reach it. */
    constructor(state: EpubBackendState, metadata: SwordBookMetaData): this({ state }, metadata) {
        built = Result.success(state)
    }

    private val stateLock = Any()
    /** Outcome of the first build, success or failure: a broken module must not be re-parsed on every access. */
    private var built: Result<EpubBackendState>? = null

    /**
     * Built on first use because JSword discovers books before Koin and the database host exist on every platform.
     * The first outcome is cached: a failed build rethrows the same failure on every later access without re-parsing.
     */
    val state: EpubBackendState get() {
        val result = withMonitor(stateLock) {
            built ?: (try { Result.success(createState()) } catch (e: Exception) {
                Log.e(TAG, "Could not initialize EPUB ${bookMetaData.initials}; leaving its files installed", e)
                Result.failure(e)
            }).also { built = it }
        }
        return result.getOrThrow()
    }

    /** The state if it was built successfully; null when it failed to build. Builds it (once) when untouched. */
    val stateOrNull: EpubBackendState? get() = try { state } catch (_: Exception) { null }

    /** The state only if it has already been built successfully; never builds it. */
    val openedStateOrNull: EpubBackendState? get() = withMonitor(stateLock) { built?.getOrNull() }

    /** Closes the state if it was ever opened. Never builds it, so a broken module can always be retired. */
    fun closeIfOpened() { openedStateOrNull?.close() }

    /** Tolerant of a module that cannot be opened: such a module is simply not indexed. */
    val isIndexed: Boolean get() = stateOrNull?.isIndexed == true
    override fun initState(): EpubBackendState = state
    override fun readIndex(): Key {
        val key = DefaultKeyList(null, bookMetaData.name)
        for(i in iterator()) {
            key.addAll(i)
        }
        return key
    }
    override fun getCardinality(): Int = state.cardinality

    override fun iterator(): MutableIterator<Key> =
        state.keys
            .toMutableList()
            .iterator()
    suspend fun getKey(originalKey: String, htmlId: String): Key? = state.getKey(originalKey, htmlId)
    override fun get(index: Int): Key = state.get(index)
    override fun indexOf(that: Key?): Int = state.indexOf(that!!)

    suspend fun tocKeys(): List<Key> = state.tocKeys()

    fun openResource(resourcePath: String) = state.openResource(resourcePath)
    fun resourceFile(resourcePath: String) = state.resourceFile(resourcePath)
    suspend fun styleSheetContent(key: Key) = state.styleSheetContent(key)
    override fun readRawContent(state: EpubBackendState, key: Key?): String = state.read(key!!)
    /** Deletes the module without building its state: a module that cannot be opened must still be removable. */
    fun delete() {
        val opened = openedStateOrNull
        if (opened != null) opened.delete() else deleteEpubModule(epubDirOf(bookMetaData as SwordBookMetaData))
    }
    suspend fun getOrdinalRange(key: Key) = state.getOrdinalRange(key)
    suspend fun bookOrdinalSpan() = state.bookOrdinalSpan()
    suspend fun fragmentOffset(key: Key) = state.fragmentOffset(key)
    suspend fun totalCharacters() = state.totalCharacters()
}

private fun epubDirOf(sbmd: SwordBookMetaData): Path = NetUtil.toPath(sbmd.location!!)

val epubBookType = object: BookType("EpubBook", BookCategory.GENERAL_BOOK, KeyType.TREE) {
    override fun getBook(sbmd: SwordBookMetaData, backend: Backend<*>): Book =
        SwordGenBook(sbmd, backend)
    override fun getBackend(sbmd: SwordBookMetaData): Backend<*> {
        return EpubBackend({
            val koin = KoinPlatform.getKoin()
            EpubBackendState(epubDirOf(sbmd), sbmd, koin.get<CoreStrings>(), koin.get<AppEnvironment>())
        }, sbmd)
    }
}

/** Per-module ownership, independent of registry membership while an old owner drains. */
private val epubModuleOwners = mutableMapOf<String, kotlinx.coroutines.sync.Mutex>()
private fun moduleOwner(dir: Path) = withMonitor(epubModuleOwners) {
    epubModuleOwners.getOrPut(epubInitials(dir.name)) {
        kotlinx.coroutines.sync.Mutex()
    }
}

/** Initials whose install or same-name replacement currently owns the module, possibly with no registered Book. */
private val pendingEpubInstalls = mutableSetOf<String>()

/**
 * True while an install of [initials] is in progress. A replaced module is briefly absent from the registry while
 * its old owner drains; this distinguishes that gap from a permanent deletion.
 */
fun isEpubInstallPending(initials: String): Boolean = withMonitor(pendingEpubInstalls) { initials in pendingEpubInstalls }

/**
 * Runs [block] (the install or replacement) while holding the module owner lock and marking the install pending.
 * Do not call [deleteEpubModule] from inside [block]: it takes the same lock and would deadlock.
 */
suspend fun installEpubModule(dir: Path, block: () -> Boolean): Boolean = withContext(Dispatchers.IO) {
    val owner = moduleOwner(dir)
    val initials = epubInitials(dir.name)
    owner.lock()
    withMonitor(pendingEpubInstalls) { pendingEpubInstalls.add(initials) }
    try { block() } finally {
        withMonitor(pendingEpubInstalls) { pendingEpubInstalls.remove(initials) }
        owner.unlock()
    }
}

/** Retire the registered owner before removing external files and the internal metadata cache. */
fun deleteEpubModule(epubDir: Path) = deleteEpubModule(epubDir, retiring = null)

/**
 * Deletes the module; [retiring] is a state of this module that may not be the registered one (never
 * registered, or already replaced). It is closed, waiting for its leases, before the database it holds open is
 * deleted: a live connection to an unlinked file fails its next write with SQLite 1032 or recreates it empty.
 */
internal fun deleteEpubModule(epubDir: Path, retiring: EpubBackendState?) {
    val owner = moduleOwner(epubDir)
    KoinPlatform.getKoin().get<EpubStoreEdge>().lockOwner(owner)
    try {
        retiring?.close()
        deleteOwnedEpubModule(epubDir)
    } finally { owner.unlock() }
}

/** Deletes the module's files and retires its owner; the caller must already hold the module owner lock. */
internal fun deleteOwnedEpubModule(epubDir: Path) {
    retireOwnedEpubModule(epubDir)
    KFiles.deleteRecursively(epubDir)
}

/**
 * Unregisters and closes the module's owner and drops its internal metadata cache, but leaves the files on disk.
 * The caller must already hold the module owner lock.
 */
internal fun retireOwnedEpubModule(epubDir: Path) {
    val oldBook = Books.installed().getBook(epubInitials(epubDir.name))
    oldBook?.epubBackend?.let { backend ->
        Books.installed().removeBook(oldBook)
        backend.closeIfOpened() // never builds the state: a never-opened or broken module is retired as is
    }
    val appDbFilename = "epub-${epubInitials(epubDir.name)}.sqlite3"
    deleteAppDatabase(appDbFilename)
}

fun addEpubBook(epubDir: Path, strings: CoreStrings, environment: AppEnvironment, startupDiscovery: Boolean = false) {
    val owner = moduleOwner(epubDir)
    if (!owner.tryLock()) return // Discovery must not reopen a retiring or partially extracted module.
    try {
        // Discovery/read errors must not remove an installed book. The installer owns rollback of new files.
        addOwnedEpubBook(epubDir, strings, environment, startupDiscovery)
    } finally {
        owner.unlock()
    }
}

internal fun addOwnedEpubBook(epubDir: Path, strings: CoreStrings, environment: AppEnvironment, startupDiscovery: Boolean = false) {
    if(!KFiles.isDirectory(epubDir)) return

    val optimizeLockFile = epubDir / "optimize.lock"
    if(KFiles.exists(optimizeLockFile)) {
        // Optimization has failed, better we remove module so that
        // it does crash every time. Hoping user also sends bug report about crash...
        deleteOwnedEpubModule(epubDir)
        return
    }

    if (Books.installed().getBook(epubInitials(epubDir.name)) != null) return
    val state = EpubBackendState(epubDir, strings, environment)
    val metadata = state.getBookMetaData()
    val backend = EpubBackend(state, metadata)
    val book = SwordGenBook(metadata, backend)

    // NO indexStatus re-derivation here. `EpubBackendState`'s init (:254-256) has already set it from
    // the FTS5 table, which is the only index an EPUB ever has; the LUCENE check that used to run here
    // can never be true for an EPUB, so it forced UNDONE onto every manually-installed EPUB and made
    // its search silently unreachable (finding F43).
    //
    // This fixes the MANUALLY-INSTALLED path only. The SWORD-installed (repo-downloaded) path
    // `epubBookType.getBackend` never had this overwrite, but is NOT therefore correct: it reaches
    // `EpubBackendState`'s SECONDARY constructor (`EpubBackendState.kt:66-68`), whose body assigns
    // `_metadata` only AFTER the primary constructor's initializers and both `init` blocks have run
    // — so the FTS5-derived assignment at `EpubBackendState.kt:255` writes `indexStatus` onto a
    // throwaway lazily-built `SwordBookMetaData` that is then discarded when the real sbmd arrives.
    // A repo-installed EPUB therefore still reads UNDONE regardless of its FTS5 index. That is a
    // real, still-OPEN defect (initialization ORDER, not this hunk); fixing it means reordering that
    // constructor, which is its own round — see `docs/superpowers/status/compose-port-status.md`.

    net.bible.service.sword.registerBook(book, startupDiscovery)
}

/** The `epub` module folder, resolved through the [AppDirectories] port at call time. */
@VisibleForTesting fun epubModulesDir(): Path = KoinPlatform.getKoin().get<AppDirectories>().modulesDir / "epub"

private val failedEpubDiscoveries = mutableSetOf<Path>()

fun addManuallyInstalledEpubBooks(strings: CoreStrings, environment: AppEnvironment, startupDiscovery: Boolean = false): Boolean {
    val dir = epubModulesDir()
    // Put back an old module that an interrupted replacement left set aside, before the scan registers what is there.
    sweepStaleEpubStagingDirs(dir.parent!!)
    try { KFiles.createDirectories(dir) } catch (e: IOException) { Log.w(TAG, "Could not create $dir", e) } // File.mkdirs returned false
    if(!KFiles.isDirectory(dir)) return false
    var ok = true

    for(f in KFiles.list(dir).map { dir / it }) {
        try {
            addEpubBook(f, strings, environment, startupDiscovery)
            withMonitor(failedEpubDiscoveries) { failedEpubDiscoveries.remove(f) }
        } catch (e: Exception) {
            if (withMonitor(failedEpubDiscoveries) { failedEpubDiscoveries.add(f) }) {
                Log.e(TAG, "Could not initialize EPUB $f; leaving its files installed", e)
            }
            ok = false
        }
    }
    return ok
}

val Book.isManuallyInstalledEpub get() = bookMetaData.getProperty("AndBibleEpubModule") != null
val Book.isEpub get() = isManuallyInstalledEpub || ((bookMetaData as? SwordBookMetaData)?.bookType == epubBookType)
val Book.epubBackend get() = (this as? SwordGenBook)?.backend as? EpubBackend
val Book.epubDir get() = bookMetaData.getProperty("AndBibleEpubDir")
