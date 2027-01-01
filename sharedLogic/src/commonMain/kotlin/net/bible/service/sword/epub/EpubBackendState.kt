/*
 * Copyright (c) 2023-2026 Martin Denham, Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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
import net.bible.sharedlogic.platform.EpubStoreEdge
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.platform.AppEnvironment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import net.bible.sharedcore.log.Log
import net.bible.sharedcore.platform.AppDirectories
import net.bible.sharedlogic.sync.monitorNotifyAll
import net.bible.sharedlogic.sync.monitorWait
import net.bible.sharedlogic.sync.withMonitor
import net.bible.sharedlogic.util.decodeUrl
import kotlinx.atomicfu.atomic
import okio.FileSystem
import okio.ForwardingSource
import okio.GzipSink
import okio.GzipSource
import okio.Path
import okio.Path.Companion.toPath
import okio.Source
import okio.buffer
import okio.use
import org.crosswire.common.compress.Gzip
import org.crosswire.common.util.KFiles
import org.koin.mp.KoinPlatform
import net.bible.android.control.page.OrdinalRange
import net.bible.android.database.EpubFragment
import net.bible.android.database.EpubMeta
import net.bible.service.common.useKdomBuilder
import net.bible.service.common.XmlQueries
import net.bible.service.sword.BookAndKey
import org.crosswire.common.progress.JobManager
import org.crosswire.common.progress.Progress
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.sword.SwordBookMetaData
import org.crosswire.jsword.book.sword.state.OpenFileState
import org.crosswire.jsword.index.IndexStatus
import net.bible.service.sword.index.isInProgress
import org.crosswire.jsword.passage.DefaultLeafKeyList
import org.crosswire.jsword.passage.Key
import fi.sykero.kdom.Namespace

/** Job id prefix of EPUB index builds (`EPUB_INDEX_JOB_PREFIX + epubDir`); the search-index job predicate matches it. */
const val EPUB_INDEX_JOB_PREFIX = "index-creation-"


private val re = Regex("[^a-zA-z0-9]")
private fun sanitizeModuleName(name: String): String = name.replace(re, "_")

fun epubInitials(dirName: String): String = "Epub-" + sanitizeModuleName(dirName)

private val hrefRe = Regex("""^([^#]+)?#?(.*)$""")
internal fun getFileAndId(href: String): Pair<String, String>? {
    val m = hrefRe.matchEntire(href)?: return null
    return m.groupValues[1] to m.groupValues[2]
}

val xhtmlNamespace: Namespace = Namespace.getNamespace("ns", "http://www.w3.org/1999/xhtml")
val svgNamespace: Namespace = Namespace.getNamespace("svg", "http://www.w3.org/2000/svg")
val xlinkNamespace: Namespace = Namespace.getNamespace("xlink", "http://www.w3.org/1999/xlink");

class KeyAndText(val key: BookAndKey, val text: String)

private val ownerGenerations = atomic(0L)

class EpubBackendState(private val epubDir: Path, internal val strings: CoreStrings, private val env: AppEnvironment): OpenFileState {
    constructor(epubDir: Path, metadata: SwordBookMetaData, strings: CoreStrings, env: AppEnvironment): this(epubDir, strings, env) {
        this._metadata = metadata
    }

    /**
     * Unique per opened module owner. A same-initials replacement gets a new value, so render caches keyed by it
     * cannot hand a late result from the retired owner to its replacement.
     */
    internal val ownerGeneration: Long = ownerGenerations.incrementAndGet()

    private val lifetime = Any()
    private var retired = false
    private var closed = false
    private var activeUsers = 0

    private fun acquireUse() = withMonitor(lifetime) {
        check(!retired) { "EPUB backend has been retired" }
        activeUsers++
    }

    private fun releaseUse() = withMonitor(lifetime) {
        activeUsers--
        monitorNotifyAll(lifetime)
    }

    // A lease spans the whole operation, including suspension and fragment file reads.
    private inline fun <T> withOpen(block: () -> T): T {
        acquireUse()
        try { return block() } finally { releaseUse() }
    }

    override fun close() {
        withMonitor(lifetime) {
            if (retired) {
                while (!closed) monitorWait(lifetime)
                return
            }
            retired = true
            while (activeUsers != 0) monitorWait(lifetime)
        }
        // Retirement excludes new leases. Closing SQLite/Room can block; no lifetime lock is needed here.
        try {
            search.close()
        } finally {
            try {
                readDb.close()
            } finally {
                withMonitor(lifetime) {
                    closed = true
                    monitorNotifyAll(lifetime)
                }
            }
        }
    }

    private var _metadata: SwordBookMetaData? = null

    private val dcNamespace = Namespace.getNamespace("dc", "http://purl.org/dc/elements/1.1/")
    private val epubNamespace = Namespace.getNamespace("ns", "http://www.idpf.org/2007/opf")
    private val containerNamespace = Namespace.getNamespace("ns", "urn:oasis:names:tc:opendocument:xmlns:container")
    private val tocNamespace = Namespace.getNamespace("ns", "http://www.daisy.org/z3986/2005/ncx/")

    private val metaInfoFile = epubDir.child("META-INF/container.xml")
    private val metaInfo = useKdomBuilder {  it.build(KFiles.readBytes(metaInfoFile)) }
    private val contentFileName = XmlQueries.rootfiles(metaInfo, containerNamespace).first().getAttribute("full-path")!!.value

    private val contentXmlFile = epubDir.child(contentFileName)
    val rootFolder: Path = contentXmlFile.parent!!.normalized()

    private val content = useKdomBuilder { it.build(KFiles.readBytes(contentXmlFile)) }
    internal val fileToId = XmlQueries.manifestItems(content, epubNamespace).associate {
        val fileName = decodeUrl(it.getAttribute("href")!!.value)
        fileName to it.getAttribute("id")!!.value
    }

    internal val idToFile = fileToId.entries.associate { it.value to it.key }

    private val tocFile = XmlQueries.tocItem(content, epubNamespace)?.getAttribute("href")?.value?.let { rootFolder.child(it) }

    private val toc = tocFile?.takeIf { KFiles.exists(it) }?.let { file ->
        useKdomBuilder { it.build(KFiles.readBytes(file)) }
    }

    internal val fileToTitle = toc?.let { document ->
        XmlQueries.navPointContents(document, tocNamespace).reversed().mapNotNull {
            val textElem = XmlQueries.navLabelTexts(it, tocNamespace).firstOrNull() ?: return@mapNotNull null
            val src = it.getAttribute("src")?.value ?: return@mapNotNull null
            val fileAndId = getFileAndId(src)
            val fileName = fileAndId?.first?.let { name -> decodeUrl(name) }
            fileName to textElem.text
        }.toMap()
    }

    private fun queryMetadata(key: String): String? = XmlQueries.dcElements(content, key, dcNamespace).firstOrNull()?.value

    private fun fragmentBlocking(key: Key): EpubFragment? = KoinPlatform.getKoin().get<EpubStoreEdge>().fragment(dao, key.getOsisRef().toLong())

    private suspend fun fragment(key: Key): EpubFragment? = dao.getFragment(key.getOsisRef().toLong())

    fun fileForOriginalId(id: String): Path? = idToFile[id]?.let { rootFolder.child(it) }

    suspend fun styleSheetContent(key: Key): String = withOpen {
        val frag = fragment(key) ?: return@withOpen ""
        val file = fileForOriginalId(frag.originalId) ?: return@withOpen ""
        dao.styleSheets(frag.originalId)
            .map { file.parent!!.child(it.styleSheetFile).normalized() }
            .mapNotNull { canonicalInsideBook(it) }
            .joinToString("\n") { KFiles.readUtf8(it) }
    }

    /**
     * The canonical path of [file] when it is a regular file inside the whole extracted EPUB directory (not only the
     * OPF folder: a stylesheet at `/css/x.css` beside `OEBPS/content.opf` is legitimate), else null. Symlinks leaving
     * the EPUB directory are refused. Callers must read the returned path, not [file], so there is no check-then-reopen race.
     */
    private fun canonicalInsideBook(file: Path): Path? = try {
        val root = FileSystem.SYSTEM.canonicalize(epubDir)
        val real = FileSystem.SYSTEM.canonicalize(file)
        real.takeIf {
            FileSystem.SYSTEM.metadataOrNull(it)?.isRegularFile == true && it.root == root.root &&
                it.segments.size > root.segments.size && it.segments.take(root.segments.size) == root.segments
        }
    } catch (_: Exception) {
        null
    }

    /**
     * The verified canonical file of a resource, for engines that serve it by path (no stream lease is held), or null
     * when it is missing, escapes the EPUB directory, or this state is retired.
     */
    fun resourceFile(resourcePath: String): Path? {
        try { acquireUse() } catch (_: IllegalStateException) { return null }
        try { return canonicalInsideBook(rootFolder.child(resourcePath)) } finally { releaseUse() }
    }

    private fun getKey(fragment: EpubFragment, label: String? = null): Key {
        val keyName = label?.takeIf { it.isNotBlank() }
            ?: idToFile[fragment.originalId]?.let { fileToTitle?.get(it) }?.takeIf { it.isNotBlank() }
            ?: fragment.title?.takeIf { it.isNotBlank() }
            ?: strings.namelessTitle
        return DefaultLeafKeyList(keyName, "${fragment.id}")
    }

    private val cachedToc = atomic<List<Key>?>(null)

    suspend fun tocKeys(): List<Key> {
        return withOpen {
            cachedToc.value?.let { return@withOpen it }
            val content = toc?.let { XmlQueries.navPointContents(it, tocNamespace) }.orEmpty()
            val book = Books.installed().getBook(getBookMetaData().initials)
            val coveredIds = mutableSetOf<String>()
            val entries = content.mapNotNull { c ->
                val label = XmlQueries.navLabelTexts(c, tocNamespace).firstOrNull()?.text
                val src = c.getAttribute("src")?.value ?: return@mapNotNull null
                val fileAndId = getFileAndId(src)
                val fileName = fileAndId?.first?.let { decodeUrl(it) }
                val htmlId = fileAndId?.second?.let { it.ifEmpty { null } }
                val id = fileToId[fileName] ?: return@mapNotNull null
                val keyStr: String = if(htmlId == null) {
                    id
                } else {
                    "$id#$htmlId"
                }
                val frag = dao.getFragment(keyStr)
                frag?.let {
                    coveredIds.add(it.originalId)
                    BookAndKey(getKey(it, label = label), book, htmlId = htmlId)
                }
            }
            val fragments = dao.fragments().sortedBy { it.id }
            val firstFragments = fragments.distinctBy { it.originalId }.associateBy { it.originalId }
            val originalByFragment = fragments.associate { it.id.toString() to it.originalId }
            val positions = originalIds.withIndex().associate { it.value to it.index }
            val includeTextless = entries.isEmpty() && linearOriginalIds.none { firstFragments[it]?.hasText == true }
            val result = entries.toMutableList()
            for (id in linearOriginalIds) {
                if (id in coveredIds) continue
                val fragment = firstFragments[id]?.takeIf { it.hasText || includeTextless } ?: continue
                val addition = BookAndKey(getKey(fragment), book)
                val position = positions.getValue(id)
                val next = result.indexOfFirst { entry ->
                    val originalId = originalByFragment[entry.key.getOsisRef()]
                    (positions[originalId] ?: -1) > position
                }
                if (next < 0) result.add(addition) else result.add(next, addition)
                coveredIds.add(id)
            }
            result.toList().also { if (book != null) cachedToc.compareAndSet(null, it) }
        }
    }

    fun read(key: Key): String {
        return withOpen {
            val frag = fragmentBlocking(key)?: return ""
            return readFragment(frag)
        }
    }

    private fun readFragment(frag: EpubFragment): String {
        val sourceFile = fragDir.child(frag.fragFileName)
        if (!KFiles.exists(sourceFile)) {
            // The fragment database and the optimized fragment files can get out of sync
            // (e.g. an orphaned database reused after a failed optimization, or external
            // storage cleaned by the system). A missing fragment file must not crash the
            // app: return empty content and let the caller degrade gracefully.
            Log.e(TAG, "Fragment file missing: $sourceFile (frag ${frag.id}); returning empty content")
            return ""
        }
        return readFragment(sourceFile)
    }

    fun indexOf(key: Key): Int = keys.indexOf(key)

    fun get(index: Int): Key = keys[index]

    val cardinality get() = keys.size

    private val spineItems = XmlQueries.spineItemrefs(content, epubNamespace)
    internal val originalIds: List<String> get() = spineItems.map { it.getAttribute("idref")!!.value }.distinct()
    private val linearOriginalIds: List<String> get() = spineItems.filter { it.getAttributeValue("linear") != "no" }
        .map { it.getAttribute("idref")!!.value }

    val keys: List<Key> get() = withOpen { KoinPlatform.getKoin().get<EpubStoreEdge>().fragments(dao).map { getKey(it) } }

    @VisibleForTesting val fragDir get() = epubDir.child("optimized")
    internal val versionFile = fragDir.child("version.txt")
    internal val optimizeLockFile = epubDir.child("optimize.lock")
    val optimizerVersion get() = try { KFiles.readBytes(versionFile).decodeToString().toLong() } catch (e: Exception) {1}

    private val epubDbFilename = "optimized.sqlite3.gz"
    @VisibleForTesting val appDbFilename = "epub-${getBookMetaData().initials}.sqlite3"
    private val searchDbFilename = "epub-${getBookMetaData().initials}-search.sqlite3"
    private val searchDbFile = epubDir.child(searchDbFilename)
    private val alternativeEpubDbFilename = "${appDbFilename}.gz"

    private val appDbFile = env.databasePath(appDbFilename).toPath()
    init {
        val epubDbFile = epubDir.child(alternativeEpubDbFilename).takeIf { KFiles.exists(it) }
            ?: epubDir.child(epubDbFilename)
        if (KFiles.exists(epubDbFile) && !KFiles.exists(appDbFile)) {
            gunzipFile(epubDbFile, appDbFile)
        }
        // version.txt is written last. Rebuild incomplete output only while every original source still exists.
        val optimizedOutputComplete = KFiles.isDirectory(fragDir) && KFiles.exists(versionFile)
        val sourcesPresent = originalIds.isNotEmpty() && originalIds.all {
            fileForOriginalId(it)?.let { file -> KFiles.exists(file) } == true
        }
        val emptyWithSources = if (KFiles.exists(appDbFile) && sourcesPresent) {
            val existingDb = getEpubDatabase(appDbFilename)
            try {
                KoinPlatform.getKoin().get<EpubStoreEdge>().fragments(existingDb.epubDao()).isEmpty()
            } finally {
                existingDb.close()
            }
        } else false
        if (!KFiles.exists(appDbFile) || emptyWithSources || (!optimizedOutputComplete && sourcesPresent)) {
            // Recreated fragments get new IDs; an existing search index must not keep the old ones.
            if (KFiles.exists(searchDbFile)) {
                val oldSearch = EpubSearch(searchDbFile)
                try { oldSearch.deleteIndex() } finally { oldSearch.close() }
            }
            optimizeEpub()
            gzipFile(appDbFile, epubDbFile)
        }
    }
    private val readDb = getEpubDatabase(appDbFilename)
    private val search = EpubSearch(searchDbFile)
    init {
        getBookMetaData().indexStatus = if(search.isIndexed) IndexStatus.DONE else IndexStatus.UNDONE
    }

    private val dao = readDb.epubDao()

    init { repairOptimizedLinks() }

    /**
     * Corrects chapter links stored by an optimization on Windows before version 4 (#4468), once per installed EPUB. The
     * chapters' sources are deleted after optimization, so they cannot be optimized again. Runs on every platform, because
     * such an EPUB can arrive in a backup or by document sync. A failure leaves the book as it was; the next open retries.
     */
    private fun repairOptimizedLinks() {
        val checked = fragDir.child("links-checked.txt")
        if (optimizerVersion >= 4 || KFiles.exists(checked)) return
        try {
            for (frag in KoinPlatform.getKoin().get<EpubStoreEdge>().fragments(dao)) {
                val file = fragDir.child(frag.fragFileName)
                val parentFolder = fileForOriginalId(frag.originalId)?.parent
                if (parentFolder == null || !KFiles.exists(file)) continue
                val old = readFragment(file)
                val repaired = repairFragmentLinks(old) { linkedOriginalId(it, parentFolder) }
                if (repaired == old) continue
                val temporary = fragDir.child("${frag.fragFileName}.tmp")
                writeFragment(temporary, repaired)
                FileSystem.SYSTEM.atomicMove(temporary, file)
            }
            KFiles.write(checked, byteArrayOf(1))
        } catch (e: Exception) {
            Log.e(TAG, "Could not check the chapter links of $epubDir", e)
        }
    }

    /**
     * Whether the search index is complete and usable. [EpubSearch.isIndexed] reports only a committed build
     * (#3876), but a rebuild may also be pending over an existing index: while a build is scheduled or running
     * (#2632) the index is reported as not done, for every caller (search routing, `documentInfo`,
     * `hasIndex`).
     */
    val isIndexed: Boolean get() {
        val acquired = withMonitor(lifetime) {
            if (retired) false else { activeUsers++; true }
        }
        if (!acquired) return false
        return try {
            !getBookMetaData().indexStatus.isInProgress && search.isIndexed
        } finally {
            releaseUse()
        }
    }

    fun deleteSearchIndex() {
        withOpen { search.deleteIndex() }
    }

    suspend fun buildSearchIndex() = withContext(Dispatchers.IO) {
        withOpen {
            // Not just `return`: an existing index must also be REPORTED as done, so that any caller
            // polling `indexStatus` learns the truth rather than waiting out a timeout.
            //
            // NOTE, because an earlier version of this comment claimed otherwise: this branch is NOT
            // reachable from the reading view's index prompt. `SearchIndexServiceImpl.createIndex:42`
            // calls `SwordDocumentFacade.deleteDocumentIndex` FIRST, which for an EPUB drops the FTS5
            // table outright (`EpubSearch.deleteIndex` is a `DROP TABLE`), so `search.isIndexed` is
            // always false by the time this runs from that path. The branch guards a direct caller that
            // has not deleted first — it is correct and cheap, but it has no test and no device-checklist
            // item, and nothing in the F43 batch exercises it.
            if (search.isIndexed) {
                getBookMetaData().indexStatus = IndexStatus.DONE
                return@withOpen
            }
            getBookMetaData().indexStatus = IndexStatus.CREATING
            // Reset failures so the app-owned index job can be retried; always finish its progress row.
            var job: Progress? = null
            try {
                val jobName = strings.creatingIndexFor(getBookMetaData().name)
                job = JobManager.createJob("$EPUB_INDEX_JOB_PREFIX$epubDir", jobName, null)
                job.isNotifyUser = true
                job.beginJob(jobName)
                search.createTable()
                val frags = dao.fragments()
                job.totalWork = frags.size
                for(i in frags.indices) {
                    currentCoroutineContext().ensureActive()
                    val frag = frags[i]
                    job.work = i
                    val doc = useKdomBuilder { it.build(readFragment(frag)) }
                    val rows = XmlQueries.bvas(doc, xhtmlNamespace).map {
                        EpubSearchRow(it.getAttribute("ordinal")!!.value.toInt(), it.value)
                    }
                    search.addContent(frag.id, rows)
                }
                currentCoroutineContext().ensureActive()
                search.commitIndex()
                getBookMetaData().indexStatus = IndexStatus.DONE
            } catch (e: Exception) {
                Log.e(TAG, "buildSearchIndex failed for ${getBookMetaData().initials}", e)
                // A failed or cancelled build leaves no usable index (the existing one was deleted before a rebuild).
                getBookMetaData().indexStatus = IndexStatus.UNDONE
                try {
                    search.deleteIndex()
                } catch (cleanup: Exception) {
                    e.addSuppressed(cleanup)
                }
                if (e is CancellationException) throw e
            } finally {
                job?.done()
            }
        }
    }

    suspend fun search(search: String): List<KeyAndText> = withContext(Dispatchers.IO) {
        withOpen {
            val book = Books.installed().getBook(getBookMetaData().initials)
            val hits = this@EpubBackendState.search.search(search)
            hits.mapNotNull {
                val frag = dao.getFragment(it.fragId) ?: return@mapNotNull null
                val key = BookAndKey(getKey(frag), book, OrdinalRange(it.ordinal))
                KeyAndText(key, it.text)
            }
        }
    }

    /** The WebView owns the returned stream; retirement waits until it is closed. */
    fun openResource(resourcePath: String): Source? {
        try { acquireUse() } catch (_: IllegalStateException) { return null }
        try {
            val file = canonicalInsideBook(rootFolder.child(resourcePath))
            if (file == null) {
                releaseUse()
                return null
            }
            return object : ForwardingSource(FileSystem.SYSTEM.source(file)) {
                private val released = atomic(false)
                override fun close() {
                    if (released.compareAndSet(false, true)) {
                        try { super.close() } finally { releaseUse() }
                    }
                }
            }
        } catch (e: Exception) {
            releaseUse()
            throw e
        }
    }

    override fun getBookMetaData(): SwordBookMetaData {
        return _metadata?: withMonitor(this) {
            val initials = epubInitials(epubDir.name)
            val title = queryMetadata("title") ?: epubDir.name
            val description = queryMetadata("description")?: epubDir.name //TODO: should de-encode html stuff
            val abbreviation = title //.slice(0 .. min(5, title.length - 1))
            val language = queryMetadata("language") ?: "en"
            val conf = getConfig(
                initials = initials,
                abbreviation = abbreviation,
                description = title,
                about = description,
                language = language,
                version = optimizerVersion,
                path = epubDir.relativeTo(KoinPlatform.getKoin().get<AppDirectories>().modulesDir).toString()
            )
            Log.i(TAG, "Creating EpubBook metadata $initials, $description $language")
            val metadata = SwordBookMetaData(conf.encodeToByteArray(), initials)
            metadata.setDriver(EpubSwordDriver())
            this._metadata = metadata
            return@withMonitor metadata
        }
    }

    // JSword pools this same state after reads, rather than owning a distinct handle.
    // Only module retirement owns its lifetime; pool expiry must not retire a live book.
    override fun releaseResources() {}

    private var _lastAccess: Long  = 0L
    override fun getLastAccess(): Long = _lastAccess
    override fun setLastAccess(lastAccess: Long) {
        _lastAccess = lastAccess
    }

    /** Deletes this module, retiring this state first even when it is not the registered owner (#3947). */
    fun delete() {
        deleteEpubModule(epubDir, retiring = this)
    }

    suspend fun getKey(originalKey: String, htmlId: String): Key? {
        return withOpen {
            val frag = dao.getFragment(if(htmlId.isNotEmpty()) "$originalKey#$htmlId" else originalKey)
            return frag?.let {getKey(it)}
        }
    }

    suspend fun getOrdinalRange(key: Key): IntRange {
        return withOpen {
            val frag = fragment(key) ?: return 0..0
            return frag.ordinalStart .. frag.ordinalEnd
        }
    }

    /** Total ordinal span of the whole book (anchor ordinals restart per spine item). */
    suspend fun bookOrdinalSpan(): Int = withOpen { dao.fragments().sumOf { it.ordinalEnd - it.ordinalStart + 1 } }

    /** Sum of the ordinal spans of all fragments preceding [key] in book order. */
    suspend fun fragmentOffset(key: Key): Int {
        return withOpen {
            val targetId = fragment(key)?.id ?: return 0
            var offset = 0
            for (frag in dao.fragments().sortedBy { it.id }) {
                if (frag.id == targetId) break
                offset += frag.ordinalEnd - frag.ordinalStart + 1
            }
            return offset
        }
    }

    /**
     * Total visible-text character count of the whole book. Computed once from the
     * fragment BVA text and cached in the EpubMeta table; subsequent reads are O(1).
     * This avoids forcing a re-optimization of already-installed EPUBs.
     */
    suspend fun totalCharacters(): Int = withContext(Dispatchers.IO) {
        withOpen {
            dao.getMeta()?.let { return@withOpen it.totalCharacters }
            var total = 0
            var failed = false
            for (frag in dao.fragments()) {
                try {
                    val doc = useKdomBuilder { it.build(readFragment(frag)) }
                    for (bva in XmlQueries.bvas(doc, xhtmlNamespace)) {
                        total += bva.value.length
                    }
                } catch (e: Exception) {
                    // A single unreadable/corrupt fragment must not abort the whole-book
                    // character count (used only for the reading-progress indicator).
                    Log.e(TAG, "Failed to read fragment ${frag.id} while computing totalCharacters; skipping", e)
                    failed = true
                }
            }
            // Only cache the result when every fragment was read successfully; otherwise a
            // transient/repairable inconsistency would freeze an inaccurate count forever.
            if (!failed) {
                dao.insert(EpubMeta(totalCharacters = total))
            }
            total
        }
    }
}

/** `File(parent, child)` semantics for a child that may start with `/`: always relative to [this]. */
internal fun Path.child(relative: String): Path = this / relative.trimStart('/')

/** Reads an optimized fragment file; whole-fragment buffer, gzip as `GZIPOutputStream` wrote it before. */
@VisibleForTesting fun readFragment(path: Path): String = Gzip(KFiles.readBytes(path)).uncompress().decodeToString()

/** Writes an optimized fragment file in the gzip format `GZIPInputStream` reads. */
@VisibleForTesting fun writeFragment(path: Path, content: String) {
    KFiles.write(path, Gzip(content.encodeToByteArray()).compress())
}

private fun gzipFile(source: Path, destination: Path) {
    FileSystem.SYSTEM.source(source).use { input ->
        GzipSink(FileSystem.SYSTEM.sink(destination)).buffer().use { it.writeAll(input) }
    }
}

@VisibleForTesting fun gunzipFile(source: Path, destination: Path) {
    try {
        GzipSource(FileSystem.SYSTEM.source(source)).buffer().use { input ->
            FileSystem.SYSTEM.sink(destination).buffer().use { it.writeAll(input) }
        }
    } catch (e: Throwable) {
        // The old code failed before creating the destination; a leftover empty file would stop a retry.
        KFiles.delete(destination)
        throw e
    }
}
