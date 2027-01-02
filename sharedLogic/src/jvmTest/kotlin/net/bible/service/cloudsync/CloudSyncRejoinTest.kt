package net.bible.service.cloudsync

import org.crosswire.jsword.versification.system.Versifications
import org.crosswire.jsword.passage.VerseRangeFactory
import net.bible.service.db.importDatabaseFile
import net.bible.service.db.KjvaMappingChanges
import net.bible.android.database.IdType
import net.bible.sharedcore.settings.SkipGapResult
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import net.bible.android.control.event.UserMessage
import net.bible.android.control.event.UserMessages
import net.bible.android.control.versification.BookInstallWatcher
import net.bible.android.database.SyncConfiguration
import net.bible.android.database.SyncStatus
import net.bible.android.database.bookmarks.BookmarkEntities
import net.bible.service.cloudsync.documents.DocumentSync
import net.bible.service.cloudsync.documents.DocumentSyncSettings
import net.bible.service.cloudsync.ios.StubCoreStrings
import net.bible.service.common.ArchiveUtils
import net.bible.service.db.DatabaseContainer
import net.bible.service.db.FakeDatabaseHost
import net.bible.service.db.exec
import net.bible.service.db.newTestDir
import net.bible.service.db.openSqlite
import net.bible.service.db.queryRows
import net.bible.service.db.useWriterConnectionMarked
import net.bible.sharedcore.cloud.DocumentSyncStarter
import net.bible.sharedcore.platform.AppEnvironment
import net.bible.sharedcore.platform.OrderedLauncher
import net.bible.sharedcore.platform.cloud.CloudFile
import net.bible.sharedcore.platform.cloud.DownloadProgressListener
import net.bible.sharedcore.platform.sync.SyncScheduler
import net.bible.sharedcore.ui.dialog.AppDialogController
import net.bible.sharedlogic.platform.AddonCatalog
import net.bible.sharedlogic.settings.DatabaseAppSettings
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.Sink
import okio.buffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * #4298: a device that joins a cloud it was part of before (sign out and in, reinstall, restore) must not restart its
 * patch numbering in a device folder that already holds its earlier patches 1..N. On WebDAV the folder is reused
 * (`MKCOL` 405), so new patches 1..k overwrote the old ones; on Google Drive a second folder with the same name was
 * created. In both cases the other devices, which key their loaded count by the folder NAME, skipped the new patches
 * as already loaded.
 *
 * The device under test is "test-device"; another device B is modelled by the folder-name to loaded-count map it
 * keeps (`lastPatchNum` per folder name) and the skip rule of the download (`num > loadedCount`).
 */
class CloudSyncRejoinTest {
    private fun patchNumber(name: String) = name.substringBefore('.').toLong()

    private class Environment(private val dir: String) : AppEnvironment {
        override val isInitialized = true
        /** Mutable: the same database file used by another install (a copy, or a restore under a new identifier). */
        override var deviceIdentifier = "test-device"
        override val isDiscrete = false
        override val isBeta = false
        override val isDebugMode = true
        override val applicationNameMedium = "Test"
        override val packageName = "net.bible.android.activity"
        override val versionNumber = 1L
        override val isMeteredNetwork = false
        override val megabytesFree = 1000L
        override val tmpDir = dir
        override val cacheDir = dir
        override val dbBackupPath = dir
        override val lastCrashTime = 0L
        override val apkPath: String? = null
        override fun databasePath(name: String) = "$dir/$name"
        override fun deleteDatabase(name: String) = false
    }

    /**
     * An in-memory cloud tree. [webDav] semantics: creating an existing folder returns it and an upload replaces a file
     * of the same name in the folder. Google Drive semantics (`webDav = false`): every create and upload makes a new
     * entry, names may repeat.
     */
    private class Cloud(private val dir: Path, private val webDav: Boolean) : CloudAdapter {
        private var nextId = 0
        /** Server time: never behind the device's clock (which sets `LAST_SYNCHRONIZED_KEY`), strictly increasing. */
        private var lastTime = 0L
        private fun tick(): Long = maxOf(System.currentTimeMillis(), lastTime + 1).also { lastTime = it }
        /** Ids passed to [get], in order. */
        val gets = mutableListOf<String>()
        /** Thrown (once) by the next [get]. */
        var getFailure: Throwable? = null
        /** Thrown (once) by the next [upload], after the file is stored when [uploadFailsAfterStoring]. */
        var uploadFailure: Throwable? = null
        /** Runs once at the start of the next upload, before anything is stored: a local edit made meanwhile. */
        var duringUpload: (suspend () -> Unit)? = null
        var uploadFailsAfterStoring = false
        /** The parent ids of every listing of files (not folders), in order. */
        // listPatchFolders lists folders concurrently (Dispatchers.IO): a plain list could lose entries.
        val fileListings = java.util.concurrent.CopyOnWriteArrayList<Pair<List<String>?, Long?>>()
        /** Listings of [folderId] alone from its start (no time bound): the upload's look at its own folder. */
        fun fullListingsOf(folderId: String) = fileListings.count { it == listOf(folderId) to null }
        val entries = java.util.concurrent.CopyOnWriteArrayList<CloudFile>()
        val folderIds: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        private val contents = mutableMapOf<String, Path>()
        /** Every upload in order, with the name of its parent folder. */
        val uploads = mutableListOf<Pair<String, CloudFile>>()
        /** Uploads that replaced an existing file of the same name. */
        val overwritten = mutableListOf<String>()

        fun name(id: String) = entries.first { it.id == id }.name

        /** True: an iCloud-like store, whose folder delete drops files its listing has not shown yet. */
        override var folderDeleteMayDropUnlistedFiles = false
        override val signedIn = true
        override suspend fun signIn() = true
        override suspend fun signOut() {}
        // Strictly after createdTimeAtLeast, as Google Drive's `createdTime >` query.
        override suspend fun listFiles(parentsIds: List<String>?, name: String?, mimeType: String?, createdTimeAtLeast: Long?): List<CloudFile> {
            if (mimeType == null) fileListings += parentsIds to createdTimeAtLeast
            return entries.filter { e ->
                e.id !in hiddenFromListings && (parentsIds == null || e.parentId in parentsIds) && (name == null || e.name == name) &&
                    (mimeType == null || e.id in folderIds) && (createdTimeAtLeast == null || e.createdTime > createdTimeAtLeast) &&
                    (parentsIds == null || mimeType != null || e.id !in folderIds)
            }
        }
        override suspend fun getFolders(parentId: String) = entries.filter { it.parentId == parentId && it.id in folderIds }
        /** Runs once after the next refusal of [uploadNew], before it throws. */
        var onRefusal: (suspend () -> Unit)? = null
        /** Files the listings do not show yet (a server whose listing lags behind its writes). */
        val hiddenFromListings = mutableSetOf<String>()
        /** Runs at the start of every download: a throw there is a download cut off (network, cancellation). */
        var onDownload: (suspend () -> Unit)? = null
        override suspend fun download(id: String, sink: Sink, onProgress: DownloadProgressListener?) {
            onDownload?.invoke()
            sink.buffer().use { out -> FileSystem.SYSTEM.source(checkNotNull(contents[id])).use { out.writeAll(it) } }
        }
        override suspend fun createNewFolder(name: String, parentId: String?): CloudFile {
            val parent = parentId ?: "root"
            if (webDav) entries.firstOrNull { it.parentId == parent && it.name == name && it.id in folderIds }?.let { return it }
            return CloudFile("folder-${nextId++}", name, 0L, tick(), parent).also { entries += it; folderIds += it.id }
        }
        override suspend fun get(id: String): CloudFile {
            gets += id
            getFailure?.let { getFailure = null; throw it }
            return entries.firstOrNull { it.id == id } ?: throw okio.FileNotFoundException("not found: $id")
        }
        /** The stored bytes of the file [id]. */
        fun content(id: String): Path = checkNotNull(contents[id])
        /** The WebDAV adapter's fail-closed refusal: a server whose every look at a path answers "there". */
        var refuseEveryName = false
        /** Names refused by [uploadNew] because a file of that name was there. */
        val refused = mutableListOf<String>()
        override suspend fun uploadNew(name: String, file: Path, parentId: String): CloudFile {
            // WebDAV's If-None-Match: *; Google Drive has no such check (names repeat, nothing is replaced). The adapter
            // throws only for a file that is really there (WebDavCloudAdapter checks a refusal against the path).
            if (refuseEveryName || webDav && entries.any { it.parentId == parentId && it.name == name }) {
                refused += "${name(parentId)}/$name"
                onRefusal?.let { onRefusal = null; it() }
                throw CloudFileExistsException("exists: $name")
            }
            return upload(name, file, parentId)
        }
        override suspend fun upload(name: String, file: Path, parentId: String): CloudFile {
            duringUpload?.let { duringUpload = null; it() }
            uploadFailure?.takeIf { !uploadFailsAfterStoring }?.let { uploadFailure = null; throw it }
            // A PUT into a deleted folder: the WebDAV adapter's PROPFIND of the folder before the PUT answers 404
            // (FileNotFoundException), as Google Drive's upload does.
            if (entries.none { it.id == parentId }) throw okio.FileNotFoundException("parent $parentId")
            val copy = dir / "cloud-${nextId}"
            FileSystem.SYSTEM.copy(file, copy)
            val existing = if (webDav) entries.firstOrNull { it.parentId == parentId && it.name == name } else null
            if (existing != null) {
                overwritten += "${name(parentId)}/$name"
                entries.remove(existing)
            }
            val created = CloudFile(existing?.id ?: "file-${nextId++}", name, FileSystem.SYSTEM.metadata(copy).size ?: 0L, tick(), parentId)
            entries += created
            contents[created.id] = copy
            uploads += name(parentId) to created
            uploadFailure?.let { uploadFailure = null; throw it } // stored, but the answer is lost
            return created
        }
        /** Thrown (once) by the next [delete] or [deleteFolder]. */
        var deleteFailure: Throwable? = null
        /** For files: a folder is refused, as nginx refuses its DELETE without a trailing slash (#4371). */
        override suspend fun delete(id: String) {
            if (id in folderIds) throw okio.IOException("409 Conflict: $id is a folder")
            remove(id)
        }
        override suspend fun deleteFolder(id: String) = remove(id)
        private fun remove(id: String) {
            deleteFailure?.let { deleteFailure = null; throw it }
            val gone = entries.filter { it.id == id || it.parentId == id }.map { it.id }.toSet()
            entries.removeAll { it.id in gone }
        }
        /** Whether a stored sync folder id is still the cloud's; a replaced cloud answers false for the old id. */
        var folderKnown: (id: String) -> Boolean = { true }
        override suspend fun isSyncFolderKnown(dbDef: SyncableDatabaseAccessor<*>, name: String, id: String) = folderKnown(id)
        override suspend fun makeSyncFolderKnown(dbDef: SyncableDatabaseAccessor<*>, name: String, id: String) {}
        override suspend fun getConfigs(dbDef: SyncableDatabaseAccessor<*>) = emptyList<SyncConfiguration>()
    }

    private class Fixture(val cloud: CloudSync, val adapter: Cloud, val db: SyncableDatabaseAccessor<*>, val container: DatabaseContainer, val env: Environment, val settings: DatabaseAppSettings) {
        val dao get() = container.bookmarkDb.bookmarkDao()
        suspend fun labels() = dao.allLabelsSortedByName().map { it.name }.filter { !it.startsWith("__") }.toSet()
    }

    private fun withFixture(webDav: Boolean, block: suspend (Fixture) -> Unit) = runTest {
        val hostField = DatabaseContainer::class.java.getDeclaredField("_host").apply { isAccessible = true }
        val instanceField = DatabaseContainer::class.java.getDeclaredField("_instance").apply { isAccessible = true }
        val previousHost = hostField.get(null)
        val previousInstance = instanceField.get(null)
        val previousReady = DatabaseContainer.ready
        val previousFactory = DatabaseContainer.containerFactory
        val dir = newTestDir()
        var opened: DatabaseContainer? = null
        try {
            DatabaseContainer.detachInstanceForTest()
            DatabaseContainer.installHost(FakeDatabaseHost(dir))
            val container = DatabaseContainer.create().also { opened = it }
            DatabaseContainer.containerFactory = { container }
            DatabaseContainer.ready = true
            val env = Environment(dir)
            val settings = DatabaseAppSettings({ container.settingsStore }, { true })
            val launcher = OrderedLauncher(backgroundScope)
            val docSettings = DocumentSyncSettings({ container.documentSyncDb.documentSyncPreferencesDao() },
                { container.documentSyncDb.cloudListingStateDao() }, { container.documentSyncDb.cloudDocumentSyncTimestampDao() }, launcher, env)
            val starter = object : DocumentSyncStarter {
                override fun pushDocuments(initials: List<String>) {}
                override fun start(push: List<String>, download: List<String>, remove: List<String>, purge: List<String>, uninstall: List<String>) {}
                override fun stop() {}
            }
            val adapter = Cloud("$dir".toPath(), webDav)
            lateinit var documents: DocumentSync
            val provider = DocumentSyncProvider { documents }
            val cloud = CloudSync(AppDialogController(), StubCoreStrings(), env, settings, object : CloudAdapterFactory {
                override val available = listOf("test")
                override fun displayName(id: String) = id
                override fun create(id: String) = adapter
            }, SyncScheduler { error("not scheduled") }, starter, provider, docSettings)
            val watcher = BookInstallWatcher(launcher, starter, provider, docSettings, object : AddonCatalog {
                override fun clearCaches() {}
                override val readingPlans = emptyMap<String, net.bible.sharedlogic.platform.AddonReadingPlan>()
                override val strongsAddons = emptyList<net.bible.sharedlogic.platform.StrongsAddonRef>()
                override val knowledgeGraphLanguages = emptyList<net.bible.sharedlogic.platform.KnowledgeGraphLanguageAddon>()
            })
            documents = DocumentSync(env, CloudSyncProvider { cloud }, starter, watcher, docSettings, { error("no backup") })
            assertEquals(true, cloud.signIn())
            val db = DatabaseContainer.databaseAccessorsByCategory.getValue(SyncableDatabaseDefinition.BOOKMARKS)
            db.category.setSyncEnabled(settings, true)
            block(Fixture(cloud, adapter, db, container, env, settings))
        } finally {
            try {
                DatabaseContainer.detachInstanceForTest()
                withContext(NonCancellable) {
                    opened?.let { container -> DatabaseContainer.aiLifetime.replace { container.closeAllOwned(it) } }
                }
            } finally {
                instanceField.set(null, previousInstance)
                hostField.set(null, previousHost)
                DatabaseContainer.containerFactory = previousFactory
                DatabaseContainer.ready = previousReady
                FileSystem.SYSTEM.deleteRecursively(dir.toPath())
            }
        }
    }

    /**
     * The cloud as this device left it in its previous life: the sync folder with the initial file (an empty database)
     * and this device's folder with its patches 1..[patches], patch n adding the label "old-n". The local database is
     * left without those labels, statuses, sync keys or upload log, as after a sign-out.
     */
    private suspend fun previousLife(f: Fixture, patches: Int = 3): String {
        val db = f.db
        val tmp = f.env.tmpDir.toPath()
        val syncFolder = f.adapter.createNewFolder(f.cloud.syncFolderName(db.categoryName))
        db.dao.clearLog()
        db.localDb.useWriterConnectionMarked { it.exec("VACUUM;") }
        val raw = tmp / "initial.sqlite3"
        val gz = tmp / "initial.sqlite3.gz"
        FileSystem.SYSTEM.copy(db.localDbPath.toPath(), raw)
        ArchiveUtils.gzipFile(raw, gz)
        f.adapter.upload(INITIAL_BACKUP_FILENAME, gz, syncFolder.id)

        val deviceFolder = f.adapter.createNewFolder(f.env.deviceIdentifier, syncFolder.id)
        db.dao.setConfig(LAST_PATCH_WRITTEN_KEY, 0L)
        val labels = (1..patches).map { n ->
            BookmarkEntities.Label(name = "old-$n").also { f.dao.insert(it) }.also {
                val patch = checkNotNull(createPatchForDatabase(db, f.env, false))
                f.adapter.upload("$n.${db.version()}.sqlite3.gz", patch, deviceFolder.id)
                db.dao.clearLog()
            }
        }
        labels.forEach { f.dao.delete(it) }
        db.dao.clearLog()
        db.dao.clearSyncStatus()
        db.dao.clearSyncConfiguration()
        f.adapter.uploads.clear()
        return syncFolder.id
    }

    /** The uploads another device would skip as already loaded, given its loaded count per folder name. */
    private fun skippedByOtherDevice(f: Fixture, loaded: Map<String, Long>) = f.adapter.uploads.filter { (folder, file) ->
        patchNumber(file.name) <= (loaded[folder] ?: 0L)
    }.map { (folder, file) -> "$folder/${file.name}" }

    private suspend fun rejoin(f: Fixture, operation: CloudSync.InitialOperation) {
        val probe = f.cloud.probeJoin(f.db)
        assertTrue(probe.state is JoinState.NeedsDecision, "the cloud folder exists: ${probe.state}")
        f.cloud.executeJoin(f.db, probe, operation, backgroundErrors = true)
    }

    /**
     * A re-joined device whose first pass after the join has a local change (the join's download failed, or the user
     * edited meanwhile) uploads before it has applied its own earlier patches.
     */
    private suspend fun rejoinThenEditAndSync(f: Fixture, operation: CloudSync.InitialOperation) {
        rejoin(f, operation)
        f.dao.insert(BookmarkEntities.Label(name = "new-1"))
        f.cloud.synchronize()
        f.dao.insert(BookmarkEntities.Label(name = "new-2"))
        f.cloud.synchronize()
    }

    private suspend fun assertRejoinedCleanly(f: Fixture) {
        assertEquals(emptyList(), f.adapter.overwritten, "a re-joined device must not overwrite its earlier patches")
        assertEquals(2, f.adapter.uploads.size, "two passes, two patches: ${f.adapter.uploads}")
        // Device B had loaded all three earlier patches of this device (and nothing else from it).
        assertEquals(emptyList(), skippedByOtherDevice(f, mapOf(f.env.deviceIdentifier to 3L)),
            "another device must not skip the new patches as already loaded")
        assertEquals(setOf("old-1", "old-2", "old-3", "new-1", "new-2"), f.labels(),
            "the re-joined device keeps its earlier changes and its new ones")
        // The new patches number on from each other in one folder, so the per-device sequence check of other devices passes.
        val (folders, files) = f.adapter.uploads.unzip()
        assertEquals(1, folders.toSet().size, "both new patches go to the same device folder: $folders")
        assertEquals(listOf(1L, 2L).map { it + patchNumber(files.first().name) - 1 }, files.map { patchNumber(it.name) })
    }

    @Test fun webDavRejoinWithFetchDoesNotReuseOldPatchNumbers() = withFixture(webDav = true) { f ->
        previousLife(f)
        rejoinThenEditAndSync(f, CloudSync.InitialOperation.FETCH_INITIAL)
        assertRejoinedCleanly(f)
    }

    @Test fun driveRejoinWithFetchDoesNotReuseOldPatchNumbers() = withFixture(webDav = false) { f ->
        previousLife(f)
        rejoinThenEditAndSync(f, CloudSync.InitialOperation.FETCH_INITIAL)
        assertRejoinedCleanly(f)
    }

    // ---- #4471: data of a device with the former mapping tables

    private val catholicHosea12 = VerseRangeFactory.fromString(Versifications.instance().getVersification("Catholic")!!, "Hos.12.2")

    /** A bookmark on Catholic Hos 12:2 as an app with the former tables stored it: with the KJVA ordinals of Hos 1:1. */
    private suspend fun insertFormerBookmark(f: Fixture, log: Boolean = true): IdType {
        val bookmark = BookmarkEntities.BibleBookmarkWithNotes(catholicHosea12, null, true, null)
        val former = checkNotNull(KjvaMappingChanges.formerKjvaRange(catholicHosea12))
        bookmark.kjvOrdinalStart = former.start.ordinal
        bookmark.kjvOrdinalEnd = former.end.ordinal
        f.dao.insert(bookmark.bookmarkEntity)
        if (!log) f.db.dao.clearLog()
        return bookmark.id
    }

    private suspend fun kjva(f: Fixture, id: IdType) = f.dao.bibleBookmarkById(id)?.kjvVerseRange?.getOsisRef()

    @Test fun copyFromCloudRepairsTheBookmarksOfTheCloudsFile() = withFixture(webDav = true) { f ->
        val id = insertFormerBookmark(f)
        previousLife(f)
        f.dao.deleteBookmarksById(listOf(id))
        f.db.dao.clearLog()
        rejoin(f, CloudSync.InitialOperation.FETCH_INITIAL)
        assertEquals("Hos.12.1", kjva(f, id))
        f.cloud.synchronize()
        assertEquals("Hos.12.1", kjva(f, id))
        assertEquals(emptyList(), f.adapter.uploads.toList(), "the repair is not a change to send")
    }

    /** "Merge data": one bookmark comes from the cloud's file, the other is this device's own, not repaired yet. */
    @Test fun mergeWithTheCloudRepairsTheBookmarksOfBothSides() = withFixture(webDav = true) { f ->
        val cloud = insertFormerBookmark(f)
        previousLife(f)
        f.dao.deleteBookmarksById(listOf(cloud))
        f.db.dao.clearLog()
        val own = insertFormerBookmark(f)
        rejoin(f, CloudSync.InitialOperation.MERGE)
        assertEquals("Hos.12.1" to "Hos.12.1", kjva(f, cloud) to kjva(f, own))
    }

    /** The copy that an interrupted merge of an older app version left is put back only after the database was opened. */
    @Test fun aSwappedInCopyIsRepaired() = withFixture(webDav = true) { f ->
        val id = insertFormerBookmark(f, log = false)
        val copy = f.env.tmpDir.toPath() / "copy.sqlite3"
        FileSystem.SYSTEM.copy(f.db.localDbPath.toPath(), copy)
        f.cloud.swapInInitialDb(f.db, copy) {}
        assertEquals("Hos.12.1", kjva(f, id))
        assertEquals(emptyList(), f.db.dao.allLogEntries())
    }

    /** App start, and so an app update and a restore, which opens the container again. */
    @Test fun openingTheDatabasesRepairsTheBookmarks() = withFixture(webDav = true) { f ->
        val id = insertFormerBookmark(f, log = false)
        assertEquals("Hos.1.1", kjva(f, id))
        val reopened = DatabaseContainer.create()
        try {
            assertEquals("Hos.12.1", reopened.bookmarkDb.bookmarkDao().bibleBookmarkById(id)?.kjvVerseRange?.getOsisRef())
            assertEquals(emptyList(), reopened.bookmarkDb.syncDao().allLogEntries())
        } finally {
            DatabaseContainer.aiLifetime.replace { reopened.closeAllOwned(it) }
        }
    }

    @Test fun anImportedDatabaseIsRepaired() = withFixture(webDav = true) { f ->
        val id = insertFormerBookmark(f)
        val file = f.env.tmpDir.toPath() / "import.sqlite3"
        FileSystem.SYSTEM.copy(f.db.localDbPath.toPath(), file)
        f.dao.deleteBookmarksById(listOf(id))
        importDatabaseFile(SyncableDatabaseDefinition.BOOKMARKS, file)
        assertEquals("Hos.12.1", kjva(f, id))
    }

    /**
     * The merge variants pass without the #4298 fix too (code review of the fix): they do not reproduce the original
     * bug, they guard the merge path's join (its own device folder) against a regression.
     */
    @Test fun webDavRejoinWithMergeDoesNotReuseOldPatchNumbers() = withFixture(webDav = true) { f ->
        previousLife(f)
        rejoinThenEditAndSync(f, CloudSync.InitialOperation.MERGE)
        assertRejoinedCleanly(f)
    }

    /**
     * #4299 follow-up review B3: a merge join lists the device folders inside the pass, beside the other categories: its
     * listings hold the slots [CloudSync.executeJoin] is given (synchronize passes the pass's shared ones), not a limit of
     * their own.
     */
    @Test fun mergeJoinListsWithTheSlotsOfThePass() = withFixture(webDav = false) { f ->
        previousLife(f)
        val probe = f.cloud.probeJoin(f.db)
        val inner = kotlinx.coroutines.sync.Semaphore(MAX_PARALLEL_FOLDER_LISTINGS)
        val acquired = java.util.concurrent.atomic.AtomicInteger()
        val slots = object : kotlinx.coroutines.sync.Semaphore by inner {
            override suspend fun acquire() { acquired.incrementAndGet(); inner.acquire() }
        }
        f.cloud.executeJoin(f.db, probe, CloudSync.InitialOperation.MERGE, backgroundErrors = true, listingSlots = slots)
        assertEquals("old-1", f.labels().first { it == "old-1" }, "sanity: merged")
        assertTrue(acquired.get() > 0, "the merge's patch listing held none of the slots it was given")
    }

    /** Passes without the #4298 fix too; see [webDavRejoinWithMergeDoesNotReuseOldPatchNumbers]. */
    @Test fun driveRejoinWithMergeDoesNotReuseOldPatchNumbers() = withFixture(webDav = false) { f ->
        previousLife(f)
        rejoinThenEditAndSync(f, CloudSync.InitialOperation.MERGE)
        assertRejoinedCleanly(f)
    }

    /**
     * A device whose earlier folder lost a patch (its patch 1 is gone: a gap, so the device's own earlier patches are held
     * back) must still not number its new patches into the old sequence.
     */
    @Test fun rejoinWithAGapInTheOldFolderDoesNotFillTheGap() = withFixture(webDav = true) { f ->
        val syncFolder = previousLife(f)
        val old = f.adapter.entries.first { it.name == f.env.deviceIdentifier && it.parentId == syncFolder }
        f.adapter.delete(f.adapter.entries.first { it.parentId == old.id && patchNumber(it.name) == 1L }.id)
        rejoin(f, CloudSync.InitialOperation.FETCH_INITIAL)
        f.cloud.synchronize()
        f.dao.insert(BookmarkEntities.Label(name = "new-1"))
        f.cloud.synchronize()

        assertEquals(emptyList(), skippedByOtherDevice(f, mapOf(f.env.deviceIdentifier to 3L)))
        assertTrue(f.adapter.uploads.none { (folder, file) -> folder == f.env.deviceIdentifier && patchNumber(file.name) == 1L },
            "the new patch must not fill the old folder's gap: ${f.adapter.uploads}")
    }

    /**
     * The orchestrator's combined-review case: the earlier folder lost a patch in the middle (2 of 1..3) and another
     * device had loaded all three. Before #4298 the re-joined device, holding 3 back, counted 1 loaded and uploaded the
     * next one as #2 into the old folder, which the other device dropped as already loaded. Now its first upload is #1
     * in a folder of its own, which the other device has not seen and applies.
     */
    @Test fun rejoinWithAMiddleGapInTheOldFolderUploadsNumberOneToANewFolder() = withFixture(webDav = true) { f ->
        val syncFolder = previousLife(f)
        val old = f.adapter.entries.first { it.name == f.env.deviceIdentifier && it.parentId == syncFolder }
        f.adapter.delete(f.adapter.entries.first { it.parentId == old.id && patchNumber(it.name) == 2L }.id)
        rejoin(f, CloudSync.InitialOperation.FETCH_INITIAL)
        f.cloud.synchronize()
        assertTrue(f.db.dao.getString(PATCH_GAP_DEVICES_KEY).orEmpty().split("\n").contains(f.env.deviceIdentifier),
            "the old folder is held back by its gap")
        f.dao.insert(BookmarkEntities.Label(name = "new-1"))
        f.cloud.synchronize()

        val (folder, file) = f.adapter.uploads.single()
        assertTrue(folder.startsWith("${f.env.deviceIdentifier}-"), "a folder of this join: $folder")
        assertEquals("1.${f.db.version()}.sqlite3.gz", file.name)
        assertEquals(emptyList(), skippedByOtherDevice(f, mapOf(f.env.deviceIdentifier to 3L)))
    }

    /**
     * This device's current folder is never held back by the gap check: a patch there above the loaded count (its
     * status row lost) with a number missing below it is applied, not held, and the next upload numbers on past it.
     */
    @Test fun currentDeviceFolderIsNeverHeldBack() = withFixture(webDav = true) { f ->
        f.cloud.executeJoin(f.db, f.cloud.probeJoin(f.db), CloudSync.InitialOperation.CREATE_NEW, backgroundErrors = true)
        f.dao.insert(BookmarkEntities.Label(name = "own-1"))
        f.cloud.synchronize()
        val (own, first) = f.adapter.uploads.last()
        assertEquals("1.${f.db.version()}.sqlite3.gz", first.name)
        val ownId = first.parentId
        // Patch 3 of this folder, its status row lost, and no patch 2: a gap in any other device's folder.
        val label = BookmarkEntities.Label(name = "own-3").also { f.dao.insert(it) }
        val patch = checkNotNull(createPatchForDatabase(f.db, f.env, false))
        f.adapter.upload("3.${f.db.version()}.sqlite3.gz", patch, ownId)
        f.dao.delete(label)
        f.db.dao.clearLog()
        f.db.dao.setConfig(LAST_PATCH_WRITTEN_KEY, Long.MAX_VALUE - 1) // nothing of the above is uploaded again
        f.db.dao.setConfig(LAST_SYNCHRONIZED_KEY, 0L)
        f.cloud.synchronize()

        assertTrue(own !in f.db.dao.getString(PATCH_GAP_DEVICES_KEY).orEmpty().split("\n"), "the current folder is held back")
        assertTrue("own-3" in f.labels(), "the current folder's patch is applied: ${f.labels()}")
        assertEquals(3L, f.db.dao.lastPatchNum(own))
    }

    /** Each join gets its own device folder: a second re-join does not number into the first re-join's folder either. */
    @Test fun secondRejoinUsesAnotherFolderAgain() = withFixture(webDav = true) { f ->
        previousLife(f)
        rejoin(f, CloudSync.InitialOperation.FETCH_INITIAL)
        f.cloud.synchronize()
        f.dao.insert(BookmarkEntities.Label(name = "new-1"))
        f.cloud.synchronize()
        val first = f.adapter.uploads.single().first
        f.adapter.uploads.clear() // device B has loaded the first re-join's patch too

        f.db.dao.clearSyncStatus() // sign-out
        f.db.dao.clearSyncConfiguration()
        rejoin(f, CloudSync.InitialOperation.FETCH_INITIAL)
        f.cloud.synchronize()
        f.dao.insert(BookmarkEntities.Label(name = "new-2"))
        f.cloud.synchronize()

        assertEquals(emptyList(), f.adapter.overwritten)
        val second = f.adapter.uploads.last().first
        assertNotEquals(first, second)
        assertEquals(emptyList(), skippedByOtherDevice(f, mapOf(f.env.deviceIdentifier to 3L, first to 1L)))
        assertTrue(f.labels().containsAll(setOf("old-1", "old-2", "old-3", "new-1", "new-2")), "${f.labels()}")
    }

    /**
     * A device joined before this fix has no stored folder name: it keeps uploading to its device-identifier folder and
     * continues its numbering there, so nothing changes for an existing join.
     */
    @Test fun deviceJoinedBeforeTheFixKeepsItsFolderAndNumbering() = withFixture(webDav = true) { f ->
        val syncFolder = previousLife(f)
        val deviceFolder = f.adapter.entries.first { it.name == f.env.deviceIdentifier && it.parentId == syncFolder }
        f.db.dao.setConfig(SYNC_FOLDER_FILE_ID_KEY, syncFolder)
        f.db.dao.setConfig(SYNC_DEVICE_FOLDER_FILE_ID_KEY, deviceFolder.id)
        f.db.dao.setConfig(SYNC_NAMESPACE_KEY, f.cloud.namespace)
        f.db.dao.addStatus(SyncStatus(f.env.deviceIdentifier, 3L, 1L, 1L))
        f.db.dao.setConfig(LAST_PATCH_WRITTEN_KEY, 0L)
        f.dao.insert(BookmarkEntities.Label(name = "new-1"))
        f.cloud.synchronize()

        assertEquals(listOf(f.env.deviceIdentifier to "4.${f.db.version()}.sqlite3.gz"), f.adapter.uploads.map { it.first to it.second.name })
    }

    /** The keys of the SyncConfiguration rows in the cloud's initial file, unpacked to [raw]. */
    private suspend fun downloadInitial(f: Fixture, raw: Path): List<String> {
        val initial = f.adapter.entries.single { it.name == INITIAL_BACKUP_FILENAME }
        val gz = f.env.tmpDir.toPath() / "downloaded-initial.gz"
        f.adapter.download(initial.id, FileSystem.SYSTEM.sink(gz))
        ArchiveUtils.gunzipFile(gz, raw)
        FileSystem.SYSTEM.delete(gz)
        return openSqlite(raw.toString()).use { c -> c.queryRows("SELECT keyName FROM SyncConfiguration") { it.getText(0) } }
    }

    /**
     * The creator's device folder name and id must not travel in the initial file (#4298 review). A device on an app
     * version from before #4298 fetches the file and, in its swap, sets only the folder ids: the creator's name stayed
     * in its config, and once updated it numbered patches from the creator's count into its own folder and wrote
     * status rows under the creator's name, so it skipped the creator's real patches as already loaded.
     */
    @Test fun createNewInitialFileCarriesNoDeviceFolderName() = withFixture(webDav = true) { f ->
        f.cloud.executeJoin(f.db, f.cloud.probeJoin(f.db), CloudSync.InitialOperation.CREATE_NEW, backgroundErrors = true)
        assertTrue(f.db.dao.getString(SYNC_DEVICE_FOLDER_NAME_KEY)!!.startsWith("${f.env.deviceIdentifier}-"))
        val keys = downloadInitial(f, f.env.tmpDir.toPath() / "initial-check.sqlite3")
        assertTrue(SYNC_DEVICE_FOLDER_NAME_KEY !in keys, "the creator's folder name leaks in the initial file: $keys")
        assertTrue(SYNC_DEVICE_FOLDER_FILE_ID_KEY !in keys, "the creator's folder id leaks in the initial file: $keys")
    }

    /**
     * Second guard: an initial file made by a version that still leaked the name (another device's name in it) and
     * swapped in by a pre-#4298 fetch must not make this device count or record its patches under that name, after it
     * has loaded the creator's patches 1..3 under it.
     */
    @Test fun foreignDeviceFolderNameFromAnOldInitialIsIgnored() = withFixture(webDav = true) { f ->
        f.cloud.executeJoin(f.db, f.cloud.probeJoin(f.db), CloudSync.InitialOperation.CREATE_NEW, backgroundErrors = true)
        val syncFolder = checkNotNull(f.db.dao.getString(SYNC_FOLDER_FILE_ID_KEY))
        val raw = f.env.tmpDir.toPath() / "old-initial.sqlite3"
        downloadInitial(f, raw)
        val creator = "other-device-0123abcd"
        openSqlite(raw.toString()).use { c ->
            c.exec("INSERT OR REPLACE INTO SyncConfiguration (keyName, stringValue) VALUES (?, ?)", SYNC_DEVICE_FOLDER_NAME_KEY, creator)
        }
        // This device, before #4298: its folder is named by its identifier, and the swap sets only the ids.
        f.db.dao.clearSyncStatus()
        f.db.dao.clearSyncConfiguration()
        val ownFolder = f.adapter.createNewFolder(f.env.deviceIdentifier, syncFolder)
        f.cloud.swapInInitialDb(f.db, raw) {
            f.db.dao.setConfig(SYNC_FOLDER_FILE_ID_KEY, syncFolder)
            f.db.dao.setConfig(SYNC_DEVICE_FOLDER_FILE_ID_KEY, ownFolder.id)
            f.db.dao.setConfig(LAST_PATCH_WRITTEN_KEY, 0L)
            f.db.dao.setConfig(SYNC_NAMESPACE_KEY, f.cloud.namespace)
            f.db.dao.addStatus(SyncStatus(f.env.deviceIdentifier, 0, 1L, 1L))
            (1L..3L).forEach { f.db.dao.addStatus(SyncStatus(creator, it, 1L, 1L)) } // the creator's patches, loaded
        }
        f.adapter.uploads.clear()
        f.dao.insert(BookmarkEntities.Label(name = "new-1"))
        f.cloud.synchronize()

        assertEquals(listOf(f.env.deviceIdentifier to "1.${f.db.version()}.sqlite3.gz"), f.adapter.uploads.map { it.first to it.second.name })
        assertEquals(1L, f.db.dao.lastPatchNum(f.env.deviceIdentifier))
        assertEquals(3L, f.db.dao.lastPatchNum(creator), "no status row of this device under the creator's name")
    }

    /**
     * The rows of this device's earlier join, applied from its old folder after a fetch, carry this device's identifier;
     * the listeners must still hear of them (the bookmark list would otherwise not show the restored labels).
     */
    @Test fun rowsFromAnEarlierOwnJoinReachTheListeners() = withFixture(webDav = true) { f ->
        previousLife(f)
        val heard = mutableListOf<net.bible.android.database.LogEntry>()
        val subscription = DatabaseContainer.bookmarksSynced.subscribe { heard += it }
        try {
            rejoin(f, CloudSync.InitialOperation.FETCH_INITIAL)
            f.cloud.synchronize()
        } finally {
            subscription.cancel()
        }
        assertEquals(setOf("old-1", "old-2", "old-3"), f.labels())
        assertEquals(3, heard.count { it.tableName == "Label" && it.sourceDevice == f.env.deviceIdentifier }, "$heard")
    }

    // ---- Patch numbering against the cloud and the folder's owner (#4298 follow-up) ----

    private suspend fun createNew(f: Fixture) =
        f.cloud.executeJoin(f.db, f.cloud.probeJoin(f.db), CloudSync.InitialOperation.CREATE_NEW, backgroundErrors = true)

    /**
     * A local edit, then a pass, in a later millisecond than the edit: an edit stamped in the millisecond its patch is read
     * is sent again with the next patch on purpose (a no-op resend), an upload the tests that count uploads do not expect.
     */
    private suspend fun edit(f: Fixture, label: String) {
        f.dao.insert(BookmarkEntities.Label(name = label))
        Thread.sleep(2)
        f.cloud.synchronize()
    }

    private suspend fun ownFolderId(f: Fixture) = checkNotNull(f.db.dao.getString(SYNC_DEVICE_FOLDER_FILE_ID_KEY))
    private suspend fun ownFolderName(f: Fixture) = checkNotNull(f.db.dao.getString(SYNC_DEVICE_FOLDER_NAME_KEY))
    private fun numbersIn(f: Fixture, folderId: String) =
        f.adapter.entries.filter { it.parentId == folderId }.map { patchNumber(it.name) }.sorted()
    private fun uploadedNumbers(f: Fixture) = f.adapter.uploads.map { patchNumber(it.second.name) }

    /** A copy of the local database file as it is now: an OS backup (Android Auto Backup, iOS or desktop backup). */
    private suspend fun snapshot(f: Fixture, name: String): Path {
        val path = f.env.tmpDir.toPath() / name
        f.db.localDb.useWriterConnectionMarked { it.exec("VACUUM INTO '$path'") }
        return path
    }

    /** Restores [backup] over the local database, as the OS does before the app starts: a new process. */
    private suspend fun restore(f: Fixture, backup: Path) {
        f.cloud.swapInInitialDb(f.db, backup) {}
        f.cloud.forgetDeviceFolderChecksForTest()
    }

    /**
     * Another install's patch [number] in [folderId], adding the label [label]: made from this database, which is left
     * without the label or its log entry. Call it with no local change pending.
     */
    private suspend fun uploadAs(f: Fixture, folderId: String, number: Long, label: String) {
        val lastRow = f.db.localDb.useWriterConnectionMarked { c -> c.queryRows("SELECT IFNULL(MAX(rowid), 0) FROM LogEntry") { it.getLong(0) }.single() }
        val row = BookmarkEntities.Label(name = label).also { f.dao.insert(it) }
        val patch = checkNotNull(createPatchForDatabase(f.db, f.env, false))
        f.adapter.upload("$number.${f.db.version()}.sqlite3.gz", patch, folderId)
        f.db.dao.setConfig(TRIGGERS_DISABLED_KEY, true)
        f.dao.delete(row)
        f.db.dao.setConfig(TRIGGERS_DISABLED_KEY, false)
        f.db.localDb.useWriterConnectionMarked { it.exec("DELETE FROM LogEntry WHERE rowid > $lastRow") }
    }

    /**
     * An OS restore of an older database snapshot on the same device (same identifier): its status rows end at 1 while
     * its folder holds 1..3. Numbering from the status rows alone re-used 2 (WebDAV: overwrote it; Drive: a second "2"),
     * and every other device, having loaded 1..3, skipped it. The next number continues after the folder's highest, and
     * the pass's download applies the folder's 2 and 3, which the snapshot lacks.
     */
    private fun restoredOlderSnapshotNumbersAfterTheFolder(webDav: Boolean) = withFixture(webDav) { f ->
        createNew(f)
        edit(f, "own-1")
        val backup = snapshot(f, "backup.sqlite3")
        edit(f, "own-2")
        edit(f, "own-3")
        val folder = ownFolderId(f)
        val name = ownFolderName(f)
        assertEquals(listOf(1L, 2L, 3L), numbersIn(f, folder))
        restore(f, backup)
        assertEquals(setOf("own-1"), f.labels())
        f.adapter.uploads.clear()
        edit(f, "own-4")

        assertEquals(emptyList(), f.adapter.overwritten)
        assertEquals(listOf(4L), uploadedNumbers(f))
        assertEquals(listOf(1L, 2L, 3L, 4L), numbersIn(f, folder))
        assertEquals(emptyList(), skippedByOtherDevice(f, mapOf(name to 3L)))
        assertEquals(setOf("own-1", "own-2", "own-3", "own-4"), f.labels(), "the folder's patches the snapshot lacks are applied")
        (1L..4L).forEach { assertNotNull(f.db.dao.syncStatus(name, it), "status of $it") }
    }

    @Test fun webDavRestoredOlderSnapshotNumbersAfterTheFolder() = restoredOlderSnapshotNumbersAfterTheFolder(webDav = true)
    @Test fun driveRestoredOlderSnapshotNumbersAfterTheFolder() = restoredOlderSnapshotNumbersAfterTheFolder(webDav = false)

    /**
     * The process died after an upload and before its status row (and the pass's download). The next process numbers
     * after the uploaded patch and records it.
     */
    @Test fun uploadWhoseStatusRowWasLostIsNotNumberedAgain() = withFixture(webDav = true) { f ->
        createNew(f)
        edit(f, "own-1")
        val watermark = checkNotNull(f.db.dao.getLong(LAST_SYNCHRONIZED_KEY))
        edit(f, "own-2")
        val name = ownFolderName(f)
        f.db.localDb.useWriterConnectionMarked { it.exec("DELETE FROM SyncStatus WHERE patchNumber = 2") }
        f.db.dao.setConfig(LAST_SYNCHRONIZED_KEY, watermark)
        f.cloud.forgetDeviceFolderChecksForTest()
        f.adapter.uploads.clear()
        edit(f, "own-3")

        assertEquals(emptyList(), f.adapter.overwritten)
        assertEquals(listOf(3L), uploadedNumbers(f))
        assertNotNull(f.db.dao.syncStatus(name, 2), "the lost status row comes back with the download")
        assertEquals(3L, f.db.dao.lastPatchNum(name))
    }

    /**
     * The database copied to another install Y (a new phone beside the old one, a device-to-device transfer, a desktop
     * profile copy) while X keeps syncing. Y used to adopt X's folder and number into it from the same count as X: two
     * writers, one sequence. Y now gets a folder of its own at its first upload; X's folder becomes another device's
     * history for Y, and X's later patches arrive as such.
     */
    private fun copiedDatabaseGetsItsOwnFolder(webDav: Boolean) = withFixture(webDav) { f ->
        createNew(f)
        edit(f, "x-1")
        val xFolder = ownFolderId(f)
        val xName = ownFolderName(f)
        assertEquals("test-device", f.db.dao.getString(SYNC_DEVICE_FOLDER_OWNER_KEY))

        f.env.deviceIdentifier = "device-y" // the copy, on Y
        f.cloud.forgetDeviceFolderChecksForTest()
        f.adapter.uploads.clear()
        edit(f, "y-1")
        val (yName, yFile) = f.adapter.uploads.single()
        assertTrue(yName.startsWith("device-y-"), "a folder of Y's own: $yName")
        assertNotEquals(xFolder, yFile.parentId)
        assertEquals("1.${f.db.version()}.sqlite3.gz", yFile.name)
        assertEquals(yFile.parentId, ownFolderId(f))
        assertEquals(yName, ownFolderName(f))
        assertEquals("device-y", f.db.dao.getString(SYNC_DEVICE_FOLDER_OWNER_KEY))
        assertEquals(listOf(1L), numbersIn(f, xFolder), "X's folder is left to X")

        uploadAs(f, xFolder, 2, "x-2") // X goes on
        f.cloud.synchronize()
        assertTrue("x-2" in f.labels(), "X's later patch reaches Y: ${f.labels()}")
        assertEquals(2L, f.db.dao.lastPatchNum(xName))
        assertEquals(emptyList(), f.adapter.overwritten)
    }

    @Test fun webDavCopiedDatabaseGetsItsOwnFolder() = copiedDatabaseGetsItsOwnFolder(webDav = true)
    @Test fun driveCopiedDatabaseGetsItsOwnFolder() = copiedDatabaseGetsItsOwnFolder(webDav = false)

    /**
     * Android Auto Backup restored on a new phone (a new identifier) from a snapshot taken when X had uploaded 1; X went
     * on to 3 before it stopped. The restored install gets a folder of its own, and X's folder, already uploaded, is
     * another device's history: its 2 and 3 are applied, not skipped.
     */
    @Test fun restoreUnderANewIdentifierAppliesTheOldFolder() = withFixture(webDav = true) { f ->
        createNew(f)
        edit(f, "x-1")
        val backup = snapshot(f, "backup.sqlite3")
        edit(f, "x-2")
        edit(f, "x-3")
        val xFolder = ownFolderId(f)
        val xName = ownFolderName(f)
        restore(f, backup)
        f.env.deviceIdentifier = "new-phone"
        f.adapter.uploads.clear()
        edit(f, "y-1")

        val (yName, yFile) = f.adapter.uploads.single()
        assertTrue(yName.startsWith("new-phone-"), yName)
        assertNotEquals(xFolder, yFile.parentId)
        assertEquals("1.${f.db.version()}.sqlite3.gz", yFile.name)
        assertEquals(emptyList(), f.adapter.overwritten)
        assertEquals(setOf("x-1", "x-2", "x-3", "y-1"), f.labels())
        assertEquals(3L, f.db.dao.lastPatchNum(xName))
        assertEquals(emptyList(), f.db.dao.getString(PATCH_GAP_DEVICES_KEY).orEmpty().split("\n").filter { it.isNotEmpty() })
    }

    /** A join from before #4298 (no folder name or owner stored) copied to another install: the folder's name is its owner. */
    @Test fun preFixJoinCopiedToAnotherDeviceGetsItsOwnFolder() = withFixture(webDav = true) { f ->
        val syncFolder = previousLife(f)
        val deviceFolder = f.adapter.entries.first { it.name == f.env.deviceIdentifier && it.parentId == syncFolder }
        f.db.dao.setConfig(SYNC_FOLDER_FILE_ID_KEY, syncFolder)
        f.db.dao.setConfig(SYNC_DEVICE_FOLDER_FILE_ID_KEY, deviceFolder.id)
        f.db.dao.setConfig(SYNC_NAMESPACE_KEY, f.cloud.namespace)
        (1L..3L).forEach { f.db.dao.addStatus(SyncStatus(f.env.deviceIdentifier, it, 1L, 1L)) }
        f.db.dao.setConfig(LAST_PATCH_WRITTEN_KEY, 0L)
        f.db.dao.setConfig(LAST_SYNCHRONIZED_KEY, System.currentTimeMillis())
        f.env.deviceIdentifier = "device-y"
        edit(f, "y-1")

        val (yName, yFile) = f.adapter.uploads.single()
        assertTrue(yName.startsWith("device-y-"), yName)
        assertEquals("1.${f.db.version()}.sqlite3.gz", yFile.name)
        assertEquals(listOf(1L, 2L, 3L), numbersIn(f, deviceFolder.id))
    }

    /**
     * A failed folder lookup is no licence to number blind: nothing is uploaded, the failure is reported, the name is
     * kept, the next pass retries.
     */
    private fun failedLookupDefersTheUpload(failure: Throwable) = withFixture(webDav = true) { f ->
        createNew(f)
        edit(f, "own-1")
        val name = ownFolderName(f)
        f.cloud.forgetDeviceFolderChecksForTest()
        f.adapter.getFailure = failure
        f.adapter.uploads.clear()
        val reported = mutableListOf<UserMessage>()
        val subscription = UserMessages.messages.subscribe { reported += it }
        try { edit(f, "own-2") } finally { subscription.cancel() }
        assertEquals(emptyList(), f.adapter.uploads)
        assertTrue(reported.filterIsInstance<UserMessage.ErrorNotification>().any { it.cause?.javaClass == failure.javaClass && it.cause?.message == failure.message }, "the failure is reported: $reported")
        assertEquals(name, ownFolderName(f))

        f.cloud.synchronize()
        assertEquals(listOf(2L), uploadedNumbers(f))
        assertEquals(name, ownFolderName(f))
    }

    @Test fun failedFolderLookupDefersTheUpload() = failedLookupDefersTheUpload(okio.IOException("offline"))
    @Test fun programmingErrorInFolderLookupIsNotSwallowed() = failedLookupDefersTheUpload(IllegalStateException("bug"))

    /** The folder is looked up and listed once per process, and listed again after an upload whose outcome is unknown. */
    @Test fun ownFolderIsListedOncePerProcessAndAfterAFailedUpload() = withFixture(webDav = true) { f ->
        createNew(f)
        edit(f, "own-1")
        edit(f, "own-2")
        edit(f, "own-3")
        val folder = ownFolderId(f)
        assertEquals(1, f.adapter.gets.count { it == folder }, "${f.adapter.gets}")
        // One lookup by the upload, and the first pass after the join, which lists every folder in full (#4294).
        assertEquals(2, f.adapter.fullListingsOf(folder), "${f.adapter.fileListings}")

        f.adapter.uploadFailure = okio.IOException("connection reset")
        f.adapter.uploadFailsAfterStoring = true // stored, the answer lost
        edit(f, "own-4")
        f.adapter.uploadFailsAfterStoring = false
        edit(f, "own-5")

        assertEquals(3, f.adapter.fullListingsOf(folder), "${f.adapter.fileListings}")
        assertEquals(emptyList(), f.adapter.overwritten)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), numbersIn(f, folder))
        assertNotNull(f.db.dao.syncStatus(ownFolderName(f), 4), "the stored patch is recorded by the download")
    }

    /**
     * A copy with no local edit of its own has not moved to a folder of its own yet (that happens at its first upload):
     * the folder it carries is the original install's, still being written to, and must not be exempt from the gap
     * check. X uploads 2 and 3; 2's file time lies below the copy's watermark (a server copy, a search index lag, a clock
     * ahead), so the incremental listing shows 3 alone. Treated as its own folder, 3 was applied and 2 never was.
     */
    @Test fun copyWithoutLocalEditsHoldsTheOriginalsFolderAtAGap() = withFixture(webDav = true) { f ->
        createNew(f)
        edit(f, "x-1")
        val xFolder = ownFolderId(f)
        val xName = ownFolderName(f)
        f.env.deviceIdentifier = "device-y" // the copy, on Y; no local edit follows
        f.cloud.forgetDeviceFolderChecksForTest()
        uploadAs(f, xFolder, 2, "x-2")
        val two = f.adapter.entries.single { it.parentId == xFolder && patchNumber(it.name) == 2L }
        f.adapter.entries[f.adapter.entries.indexOf(two)] = two.copy(createdTime = 1L)
        uploadAs(f, xFolder, 3, "x-3")
        f.cloud.synchronize()

        assertTrue(f.labels().containsAll(setOf("x-2", "x-3")), "${f.labels()}")
        assertEquals(3L, f.db.dao.lastPatchNum(xName))
    }

    /** [currentDeviceFolderIsNeverHeldBack] with an incremental listing (the watermark kept). */
    @Test fun currentDeviceFolderIsNeverHeldBackInAnIncrementalListing() = withFixture(webDav = true) { f ->
        createNew(f)
        edit(f, "own-1")
        val (own, first) = f.adapter.uploads.last()
        val label = BookmarkEntities.Label(name = "own-3").also { f.dao.insert(it) }
        val patch = checkNotNull(createPatchForDatabase(f.db, f.env, false))
        f.adapter.upload("3.${f.db.version()}.sqlite3.gz", patch, first.parentId)
        f.dao.delete(label)
        f.db.dao.clearLog()
        f.db.dao.setConfig(LAST_PATCH_WRITTEN_KEY, Long.MAX_VALUE - 1)
        f.cloud.synchronize()

        assertTrue(own !in f.db.dao.getString(PATCH_GAP_DEVICES_KEY).orEmpty().split("\n"))
        assertTrue("own-3" in f.labels(), "${f.labels()}")
        assertEquals(3L, f.db.dao.lastPatchNum(own))
    }

    /**
     * Legacy Google Drive state: a join from before #4298 left two device folders of the same name, the earlier one A
     * (its patch 3 missing, 4 there) and the current one B (patch 3, its status row lost). A's gap must hold back A's 4
     * whichever folder comes first: B's 3 does not fill A's gap. While the gap holds nothing applies (Q39 a), B's 3
     * included; a skip of A's 3 applies both.
     */
    @Test fun sameNamedEarlierFolderKeepsItsGap() = withFixture(webDav = false) { f ->
        val syncFolder = previousLife(f, patches = 0)
        val a = f.adapter.entries.first { it.name == f.env.deviceIdentifier && it.parentId == syncFolder }
        val b = f.adapter.createNewFolder(f.env.deviceIdentifier, syncFolder)
        assertNotEquals(a.id, b.id)
        f.db.dao.setConfig(SYNC_FOLDER_FILE_ID_KEY, syncFolder)
        f.db.dao.setConfig(SYNC_DEVICE_FOLDER_FILE_ID_KEY, b.id)
        f.db.dao.setConfig(SYNC_NAMESPACE_KEY, f.cloud.namespace)
        f.db.dao.setConfig(LAST_PATCH_WRITTEN_KEY, System.currentTimeMillis() - 1000)
        (1L..2L).forEach { f.db.dao.addStatus(SyncStatus(f.env.deviceIdentifier, it, 1L, 1L)) }
        uploadAs(f, a.id, 4, "a-4")
        uploadAs(f, b.id, 3, "b-3")
        f.db.dao.setConfig(LAST_PATCH_WRITTEN_KEY, Long.MAX_VALUE - 1)
        f.cloud.synchronize()

        val shown = checkNotNull(f.cloud.patchGaps.value[f.db.category])
        assertEquals(listOf(PatchGap(f.env.deviceIdentifier, 2L, listOf(3L))), shown, "B's 3 does not fill A's gap")
        assertTrue("a-4" !in f.labels() && "b-3" !in f.labels(), "everything waits while the gap holds: ${f.labels()}")

        assertEquals(SkipGapResult.SKIPPED, f.cloud.skipPatchGaps(f.db.category, shown))
        assertTrue(f.labels().containsAll(setOf("a-4", "b-3")), "${f.labels()}")
    }

    // ---- Follow-ups of the second #4298 review ----

    /** The Label names in the patch file [file] uploaded to the cloud. */
    private suspend fun labelsInPatch(f: Fixture, file: CloudFile): Set<String> {
        val raw = f.env.tmpDir.toPath() / "inspect-${file.id}.sqlite3"
        ArchiveUtils.gunzipFile(f.adapter.content(file.id), raw)
        return openSqlite(raw.toString()).use { c -> c.queryRows("SELECT name FROM Label") { it.getText(0) } }
            .filter { !it.startsWith("__") }.toSet()
            .also { FileSystem.SYSTEM.delete(raw) }
    }

    private suspend fun reportedErrors(block: suspend () -> Unit): List<UserMessage.ErrorNotification> {
        val reported = mutableListOf<UserMessage>()
        val subscription = UserMessages.messages.subscribe { reported += it }
        try { block() } finally { subscription.cancel() }
        return reported.filterIsInstance<UserMessage.ErrorNotification>()
    }

    /**
     * The user deleted this device's folder on the server. Its lookup's FileNotFoundException used to fail every pass
     * like a network error: nothing uploaded and nothing downloaded, silently in background passes, for ever. The next
     * upload now makes a folder of its own again, numbered from 1, whose first patch carries this device's whole log (a
     * device that joins later would miss the deleted patches; a peer that has them applies them as no-ops). The status
     * rows of the deleted folder stay, and the pass downloads as usual.
     */
    private fun deletedOwnFolderIsMadeAgain(webDav: Boolean) = withFixture(webDav) { f ->
        createNew(f)
        edit(f, "own-1")
        edit(f, "own-2")
        val oldFolder = ownFolderId(f)
        val oldName = ownFolderName(f)
        val syncFolder = checkNotNull(f.db.dao.getString(SYNC_FOLDER_FILE_ID_KEY))
        f.adapter.deleteFolder(oldFolder)
        val other = f.adapter.createNewFolder("other-device", syncFolder)
        uploadAs(f, other.id, 1, "other-1")
        f.cloud.forgetDeviceFolderChecksForTest() // a new process
        f.adapter.uploads.clear()

        val errors = reportedErrors { edit(f, "own-3") }

        assertEquals(emptyList(), errors.map { it.cause }, "no error")
        val (name, file) = f.adapter.uploads.single()
        assertTrue(name.startsWith("${f.env.deviceIdentifier}-") && name != oldName, name)
        assertNotEquals(oldFolder, file.parentId)
        assertEquals(file.parentId, ownFolderId(f))
        assertEquals(name, ownFolderName(f))
        assertEquals("1.${f.db.version()}.sqlite3.gz", file.name)
        assertEquals(setOf("own-1", "own-2", "own-3"), labelsInPatch(f, file), "the first patch carries the whole log")
        assertTrue("other-1" in f.labels(), "the pass downloads: ${f.labels()}")
        assertEquals(2L, f.db.dao.lastPatchNum(oldName), "the old folder's status rows stay")

        f.adapter.uploads.clear()
        edit(f, "own-4")
        val (_, second) = f.adapter.uploads.single()
        assertEquals("2.${f.db.version()}.sqlite3.gz", second.name)
        assertEquals(setOf("own-4"), labelsInPatch(f, second))
    }

    @Test fun webDavDeletedOwnFolderIsMadeAgain() = deletedOwnFolderIsMadeAgain(webDav = true)
    @Test fun driveDeletedOwnFolderIsMadeAgain() = deletedOwnFolderIsMadeAgain(webDav = false)

    /**
     * The folder deleted while this process has it checked: the upload into it fails (not found: WebDAV's look at
     * the folder before the PUT, Drive 404) and that
     * pass reports it; the next pass looks the folder up again and makes a new one, carrying the whole log.
     */
    @Test fun ownFolderDeletedWithinTheProcessIsMadeAgainOnTheNextPass() = withFixture(webDav = true) { f ->
        createNew(f)
        edit(f, "own-1")
        val oldFolder = ownFolderId(f)
        f.adapter.deleteFolder(oldFolder)
        f.adapter.uploads.clear()
        edit(f, "own-2")
        assertEquals(emptyList(), f.adapter.uploads)
        f.cloud.synchronize()

        val (_, file) = f.adapter.uploads.single()
        assertNotEquals(oldFolder, file.parentId)
        assertEquals("1.${f.db.version()}.sqlite3.gz", file.name)
        assertEquals(setOf("own-1", "own-2"), labelsInPatch(f, file))
    }

    /**
     * A database of a join from before #4298 (no folder name or owner stored) copied to another device Y that never
     * edits (a read-only tablet): its stored name fell back to Y's own identifier, so the original's folder counted as
     * Y's own and skipped the gap check until Y's first upload, which never comes. The original's 4, whose file time
     * lies below Y's watermark, was skipped for ever once 5 was applied. The listed folder's real name decides now.
     */
    @Test fun preFixJoinCopiedWithoutEditsHoldsTheOriginalsFolderAtAGap() = withFixture(webDav = true) { f ->
        val syncFolder = previousLife(f)
        val deviceFolder = f.adapter.entries.first { it.name == f.env.deviceIdentifier && it.parentId == syncFolder }
        val original = f.env.deviceIdentifier
        f.db.dao.setConfig(SYNC_FOLDER_FILE_ID_KEY, syncFolder)
        f.db.dao.setConfig(SYNC_DEVICE_FOLDER_FILE_ID_KEY, deviceFolder.id)
        f.db.dao.setConfig(SYNC_NAMESPACE_KEY, f.cloud.namespace)
        (1L..3L).forEach { f.db.dao.addStatus(SyncStatus(original, it, 1L, 1L)) }
        // Earlier than the edits below: a log entry stamped in the same millisecond (SQLite's clock) is not "newer", and
        // uploadAs would find nothing to put in a patch.
        f.db.dao.setConfig(LAST_PATCH_WRITTEN_KEY, System.currentTimeMillis() - 1000)
        f.db.dao.setConfig(LAST_SYNCHRONIZED_KEY, System.currentTimeMillis() - 1000)
        f.env.deviceIdentifier = "device-y" // the copy; no local edit follows
        f.cloud.forgetDeviceFolderChecksForTest()
        uploadAs(f, deviceFolder.id, 4, "x-4")
        val four = f.adapter.entries.single { it.parentId == deviceFolder.id && patchNumber(it.name) == 4L }
        f.adapter.entries[f.adapter.entries.indexOf(four)] = four.copy(createdTime = 1L)
        uploadAs(f, deviceFolder.id, 5, "x-5")
        f.adapter.uploads.clear()
        f.cloud.synchronize()

        assertEquals(emptyList(), f.adapter.uploads, "nothing of Y's own to upload")
        assertTrue(f.labels().containsAll(setOf("x-4", "x-5")), "${f.labels()}")
        assertEquals(5L, f.db.dao.lastPatchNum(original))
        assertEquals(original, f.db.dao.getString(SYNC_DEVICE_FOLDER_OWNER_KEY), "the owner is stored from the listed name")
    }

    /**
     * Another writer took this folder's next number behind this process's back (a copy that carried the identifier
     * along, which cannot be told apart). The upload must not replace it: WebDAV's `If-None-Match: *` refuses, the
     * folder is listed again and the patch numbered after it.
     */
    @Test fun takenPatchNumberIsNotOverwritten() = withFixture(webDav = true) { f ->
        createNew(f)
        edit(f, "own-1")
        val folder = ownFolderId(f)
        uploadAs(f, folder, 2, "twin-2")
        f.adapter.uploads.clear()

        val errors = reportedErrors { edit(f, "own-2") }

        assertEquals(emptyList(), errors.map { it.cause }, "no error")
        assertEquals(emptyList(), f.adapter.overwritten)
        assertEquals(listOf("${ownFolderName(f)}/2.${f.db.version()}.sqlite3.gz"), f.adapter.refused)
        val (_, file) = f.adapter.uploads.single()
        assertEquals("3.${f.db.version()}.sqlite3.gz", file.name)
        assertEquals(setOf("own-2"), labelsInPatch(f, file))
        assertEquals(listOf(1L, 2L, 3L), numbersIn(f, folder))
        assertTrue("twin-2" in f.labels(), "the other writer's patch is applied: ${f.labels()}")
    }

    /**
     * Branch review: a number refused in one folder says nothing about another. The folder is deleted after the refusal,
     * so the next attempt makes a new one: its first patch must be 1, or every other device would hold the category at a
     * gap of 1..N that can never close.
     */
    @Test fun refusalInAFolderThatIsThenMadeAgainDoesNotNumberTheNewFolder() = withFixture(webDav = true) { f ->
        createNew(f)
        edit(f, "own-1")
        val folder = ownFolderId(f)
        uploadAs(f, folder, 2, "twin-2")
        f.adapter.onRefusal = { f.adapter.deleteFolder(folder) }
        f.adapter.uploads.clear()

        val errors = reportedErrors { edit(f, "own-2") }

        assertEquals(emptyList(), errors.map { it.cause }, "no error")
        val (_, file) = f.adapter.uploads.single()
        assertNotEquals(folder, file.parentId)
        assertEquals("1.${f.db.version()}.sqlite3.gz", file.name)
    }

    /**
     * #4298 review: `LAST_PATCH_WRITTEN_KEY` moves to the time taken before the patch's entries were read. An edit made
     * while the patch uploads is newer than that and goes with the next patch; a watermark taken after the upload would
     * leave it out of every patch.
     */
    @Test fun editDuringTheUploadGoesWithTheNextPatch() = withFixture(webDav = true) { f ->
        createNew(f)
        edit(f, "own-1")
        f.adapter.uploads.clear()
        f.adapter.duringUpload = {
            Thread.sleep(2) // a later millisecond than the patch's read, as any real upload takes
            f.dao.insert(BookmarkEntities.Label(name = "during-upload"))
        }

        f.dao.insert(BookmarkEntities.Label(name = "own-2"))
        // A later millisecond than the edit: an edit stamped in the millisecond the patch is read is sent again with the
        // next patch on purpose (a no-op resend), which made this test fail now and then.
        Thread.sleep(2)
        f.cloud.synchronize()
        f.cloud.synchronize()

        assertEquals(2, f.adapter.uploads.size, "the edit made during the upload is not lost: ${f.adapter.uploads}")
        val (first, second) = f.adapter.uploads.map { it.second }
        assertTrue("own-2" in labelsInPatch(f, first))
        // own-2 may be resent when its stamp shares a millisecond with lastWritten (CloudSync stores lastWritten - 1;
        // the KDoc accepts the duplicate), so the second patch is checked for containing the edit, not for its exact set.
        assertTrue("during-upload" in labelsInPatch(f, second), "the edit made during the upload is not lost")
    }

    /**
     * #4298 review: another writer's patch 2 that the folder's listing does not show yet (the listing lags behind the
     * write). The refusal is real (the adapter checked the path): 2 must not be overwritten by a plain upload because
     * the listing ends below it. The patch is numbered after the refused number instead.
     */
    @Test fun refusedNumberHiddenByALaggingListingIsNotOverwritten() = withFixture(webDav = true) { f ->
        createNew(f)
        edit(f, "own-1")
        val folder = ownFolderId(f)
        uploadAs(f, folder, 2, "twin-2")
        f.adapter.hiddenFromListings += f.adapter.entries.single { it.parentId == folder && patchNumber(it.name) == 2L }.id
        f.adapter.uploads.clear()

        val errors = reportedErrors { edit(f, "own-2") }

        assertEquals(emptyList(), errors.map { it.cause }, "no error")
        assertEquals(emptyList(), f.adapter.overwritten)
        val (_, file) = f.adapter.uploads.single()
        assertEquals("3.${f.db.version()}.sqlite3.gz", file.name)
        assertEquals(setOf("own-2"), labelsInPatch(f, file))
    }

    /**
     * The upload into the folder made again fails: the watermark lowered with the folder stays, and the next pass's
     * patch 1 still carries the whole log.
     */
    @Test fun failedUploadIntoTheFolderMadeAgainKeepsTheWholeLog() = withFixture(webDav = true) { f ->
        createNew(f)
        edit(f, "own-1")
        edit(f, "own-2")
        val oldFolder = ownFolderId(f)
        f.adapter.deleteFolder(oldFolder)
        f.cloud.forgetDeviceFolderChecksForTest()
        f.adapter.uploads.clear()
        f.adapter.uploadFailure = okio.IOException("connection reset")
        edit(f, "own-3")
        assertEquals(emptyList(), f.adapter.uploads)
        assertEquals(0L, f.db.dao.getLong(LAST_PATCH_WRITTEN_KEY))

        f.cloud.synchronize()
        val (_, file) = f.adapter.uploads.single()
        assertNotEquals(oldFolder, file.parentId)
        assertEquals("1.${f.db.version()}.sqlite3.gz", file.name)
        assertEquals(setOf("own-1", "own-2", "own-3"), labelsInPatch(f, file))
    }

    // ---- Follow-ups of the round's combined review (#4294, #4298) ----

    /**
     * Legacy Google Drive state (the pre-#4298 rejoin bug, or two installs with one identifier): two device folders of
     * the same name whose numbers overlap, each with its own patch 1. The status row is written in each patch's
     * transaction; a plain insert of the second (name, 1) row broke the primary key and rolled the patch back: a fetch
     * ended in a sync error with the second copy never applied, and a merge failed every time. Both copies pending in
     * one pass are applied, as the release before did.
     */
    private fun sameNamedFoldersWithOverlappingNumbersApplyBoth(operation: CloudSync.InitialOperation) = withFixture(webDav = false) { f ->
        val syncFolder = previousLife(f, patches = 0)
        val a = f.adapter.createNewFolder("twin-device", syncFolder)
        val b = f.adapter.createNewFolder("twin-device", syncFolder)
        assertNotEquals(a.id, b.id)
        uploadAs(f, a.id, 1, "a-1")
        uploadAs(f, b.id, 1, "b-1")
        uploadAs(f, a.id, 2, "a-2")

        val errors = reportedErrors {
            rejoin(f, operation)
            f.cloud.synchronize()
        }

        assertEquals(emptyList(), errors.map { it.cause }, "no error")
        assertTrue(f.labels().containsAll(setOf("a-1", "b-1", "a-2")), "both copies are applied: ${f.labels()}")
        assertEquals(2L, f.db.dao.lastPatchNum("twin-device"))
        assertEquals(null, f.cloud.patchGaps.value[f.db.category]?.takeIf { it.isNotEmpty() }, "no gap")
    }

    @Test fun sameNamedFoldersWithOverlappingNumbersApplyBothOnFetch() =
        sameNamedFoldersWithOverlappingNumbersApplyBoth(CloudSync.InitialOperation.FETCH_INITIAL)
    @Test fun sameNamedFoldersWithOverlappingNumbersApplyBothOnMerge() =
        sameNamedFoldersWithOverlappingNumbersApplyBoth(CloudSync.InitialOperation.MERGE)

    /**
     * A failed upload (the server is full, or the connection broke during the PUT) used to end the category's pass before
     * its download: a device with a full server stopped receiving too. The patch was not uploaded and the local log is
     * intact, so the download still runs; the next pass uploads the change.
     */
    private fun failedUploadStillDownloads(failure: Exception, background: Boolean, expectedError: String?) = withFixture(webDav = true) { f ->
        createNew(f)
        val other = f.adapter.createNewFolder("other-device", checkNotNull(f.db.dao.getString(SYNC_FOLDER_FILE_ID_KEY)))
        uploadAs(f, other.id, 1, "other-1")
        f.adapter.uploads.clear()
        f.adapter.uploadFailure = failure

        val errors = reportedErrors {
            f.dao.insert(BookmarkEntities.Label(name = "own-1"))
            f.cloud.synchronize(allowInteraction = !background)
        }

        assertEquals(emptyList(), f.adapter.uploads)
        assertTrue("other-1" in f.labels(), "the pass downloads after the failed upload: ${f.labels()}")
        assertEquals(listOfNotNull(expectedError), errors.map { it.text })
        f.cloud.synchronize()
        val (_, file) = f.adapter.uploads.single()
        // The patch carries every log entry above the watermark, the applied other-1 too (as any pass after a download
        // does): a resend the other devices apply as a no-op.
        assertTrue("own-1" in labelsInPatch(f, file), "the change goes with the next pass")
    }

    @Test fun storageFullUploadIsShownAndStillDownloadsInTheBackground() =
        failedUploadStillDownloads(CloudSyncUserFacingException("Storage full", requiresReconnect = false), background = true, "Storage full")
    @Test fun storageFullUploadIsShownAndStillDownloadsInAForegroundPass() =
        failedUploadStillDownloads(CloudSyncUserFacingException("Storage full", requiresReconnect = false), background = false, "Storage full")
    @Test fun brokenUploadStillDownloadsInAForegroundPass() =
        failedUploadStillDownloads(okio.IOException("connection reset"), background = false, "syncError")
    @Test fun brokenUploadStillDownloads() =
        failedUploadStillDownloads(okio.IOException("connection reset"), background = true, null)

    /** Item 4: the listing state of the uploader travels in no initial file either, like its device folder keys. */
    @Test fun createNewInitialFileCarriesNoListingState() = withFixture(webDav = true) { f ->
        f.cloud.executeJoin(f.db, f.cloud.probeJoin(f.db), CloudSync.InitialOperation.CREATE_NEW, backgroundErrors = true)
        // Uploaded again with listing state in the local database (a pass of a device that has been syncing).
        f.db.dao.setConfig(PATCH_GAP_DEVICES_KEY, "gone-device")
        f.db.dao.setConfig(PATCH_WATERMARKS_KEY, "folder-x 123")
        f.db.dao.setConfig(PATCH_LISTING_TOKENS_KEY, "folder-x\tmtime:1")
        f.db.dao.setConfig(PATCH_FULL_LISTINGS_KEY, "folder-x\t123")
        f.db.dao.setConfig(PATCH_DEVICE_WATERMARKS_KEY, "folder-x\t123")
        f.db.dao.setConfig(LEGACY_PATCH_WATERMARKS_KEY, "folder-x\t123")
        f.db.dao.setConfig(LAST_SYNCHRONIZED_KEY, 123L)
        f.cloud.uploadInitialForTest(f.db)
        val keys = downloadInitial(f, f.env.tmpDir.toPath() / "initial-listing-check.sqlite3")
        assertTrue(PATCH_GAP_DEVICES_KEY !in keys, "the uploader's held folders leak in the initial file: $keys")
        assertTrue(PATCH_WATERMARKS_KEY !in keys, "the uploader's watermarks leak in the initial file: $keys")
        assertTrue(PATCH_LISTING_TOKENS_KEY !in keys, "the uploader's listing tokens leak in the initial file: $keys")
        assertTrue(PATCH_FULL_LISTINGS_KEY !in keys, "the uploader's full-listing times leak in the initial file: $keys")
        assertTrue(PATCH_DEVICE_WATERMARKS_KEY !in keys, "the uploader's device-clock watermarks leak in the initial file: $keys")
        assertTrue(LEGACY_PATCH_WATERMARKS_KEY !in keys, "the uploader's legacy watermarks leak in the initial file: $keys")
        assertTrue(LAST_SYNCHRONIZED_KEY !in keys, "the uploader's single watermark of old leaks in the initial file: $keys")
    }

    /**
     * Item 5: a server whose every look at a patch's path answers "there" (the WebDAV adapter's fail-closed refusal)
     * stops this device's uploads in every pass. Silent in background passes for ever before; after
     * [UPLOAD_REFUSED_PASSES_BEFORE_REPORT] such passes in a row it is shown once, and once more only after an upload
     * worked in between.
     */
    @Test fun uploadRefusedPassAfterPassIsShownOnce() = withFixture(webDav = true) { f ->
        createNew(f)
        f.adapter.refuseEveryName = true
        f.dao.insert(BookmarkEntities.Label(name = "own-1"))
        val shown = (1..UPLOAD_REFUSED_PASSES_BEFORE_REPORT + 2).map {
            reportedErrors { f.cloud.synchronize(allowInteraction = false) }.map { it.text }
        }
        val text = StubCoreStrings().syncUploadRefused(StubCoreStrings().syncCategoryContents("BOOKMARKS"))
        assertEquals(List(UPLOAD_REFUSED_PASSES_BEFORE_REPORT - 1) { emptyList<String>() } + listOf(listOf(text)) + listOf(emptyList(), emptyList()), shown)

        f.adapter.refuseEveryName = false
        f.cloud.synchronize(allowInteraction = false)
        assertTrue(f.adapter.uploads.isNotEmpty(), "the upload works again")
        f.adapter.refuseEveryName = true
        f.dao.insert(BookmarkEntities.Label(name = "own-2"))
        val again = (1..UPLOAD_REFUSED_PASSES_BEFORE_REPORT).map {
            reportedErrors { f.cloud.synchronize(allowInteraction = false) }.map { it.text }
        }
        assertEquals(listOf(text), again.flatten(), "counted again from the upload that worked")
    }

    /** The refusal is an error the user can report (cause attached), also in a foreground pass, which then shows no generic one beside it. */
    @Test fun uploadRefusalHasTheReportButtonAndNoGenericErrorBesideIt() = withFixture(webDav = true) { f ->
        createNew(f)
        f.adapter.refuseEveryName = true
        f.dao.insert(BookmarkEntities.Label(name = "own-1"))
        val shown = (1..UPLOAD_REFUSED_PASSES_BEFORE_REPORT).map { reportedErrors { f.cloud.synchronize(allowInteraction = true) } }
        val text = StubCoreStrings().syncUploadRefused(StubCoreStrings().syncCategoryContents("BOOKMARKS"))
        val last = shown.last()
        assertEquals(listOf(text), last.map { it.text }, "only the refusal, no generic network error")
        assertTrue(last.single().showReportButton, "the user can report it")
        assertTrue(last.single().cause is CloudFileExistsException, "the cause travels with the report: ${last.single().cause}")
        assertTrue(shown.dropLast(1).all { e -> e.none { it.text == text } })
    }

    /** Shown at the 3rd refused pass and again every [UPLOAD_REFUSED_PASSES_BETWEEN_REPORTS]th refused pass after it, with the refusal's own text. */
    @Test fun uploadRefusalIsShownAgainEveryFiftiethPass() = withFixture(webDav = true) { f ->
        createNew(f)
        f.adapter.refuseEveryName = true
        f.dao.insert(BookmarkEntities.Label(name = "own-1"))
        val text = StubCoreStrings().syncUploadRefused(StubCoreStrings().syncCategoryContents("BOOKMARKS"))
        val passes = UPLOAD_REFUSED_PASSES_BEFORE_REPORT + UPLOAD_REFUSED_PASSES_BETWEEN_REPORTS
        val shownAt = (1..passes).filter { pass ->
            val errors = reportedErrors { f.cloud.synchronize(allowInteraction = false) }
            errors.isNotEmpty().also { if (it) assertEquals(listOf(text), errors.map { e -> e.text }, "pass $pass") }
        }
        assertEquals(listOf(UPLOAD_REFUSED_PASSES_BEFORE_REPORT, passes), shownAt)
    }

    /** A sign-out forgets the count: after signing in again the refusal needs its full number of passes. */
    @Test fun signOutClearsTheRefusalCount() = withFixture(webDav = true) { f ->
        createNew(f)
        f.adapter.refuseEveryName = true
        f.dao.insert(BookmarkEntities.Label(name = "own-1"))
        repeat(UPLOAD_REFUSED_PASSES_BEFORE_REPORT - 1) { f.cloud.synchronize(allowInteraction = false) }
        f.cloud.signOut()
        assertEquals(true, f.cloud.signIn())
        f.db.category.setSyncEnabled(f.settings, true)
        createNew(f)
        f.dao.insert(BookmarkEntities.Label(name = "own-2"))
        val text = StubCoreStrings().syncUploadRefused(StubCoreStrings().syncCategoryContents("BOOKMARKS"))
        val shown = (1..UPLOAD_REFUSED_PASSES_BEFORE_REPORT).map { reportedErrors { f.cloud.synchronize(allowInteraction = false) }.map { it.text } }
        assertEquals(List(UPLOAD_REFUSED_PASSES_BEFORE_REPORT - 1) { emptyList<String>() } + listOf(listOf(text)), shown,
            "not shown before the 3rd refused pass after the sign-in")
    }

    /** A namespace reset drops the category's sync state, the refusal count with it. */
    @Test fun namespaceResetClearsTheRefusalCount() = withFixture(webDav = true) { f ->
        createNew(f)
        f.adapter.refuseEveryName = true
        f.dao.insert(BookmarkEntities.Label(name = "own-1"))
        repeat(UPLOAD_REFUSED_PASSES_BEFORE_REPORT - 1) { f.cloud.synchronize(allowInteraction = false) }
        val counter = f.cloud.refusedUploadPasses
        f.cloud.applyNamespaceReset(f.db)
        repeat(UPLOAD_REFUSED_PASSES_BEFORE_REPORT - 1) { assertFalse(counter.countRefused(f.db.category), "the count started again after the reset") }
        assertTrue(counter.countRefused(f.db.category))
    }

    @Test fun refusalCountsAreIndependentPerCategoryAndOtherFailuresLeaveThemAlone() {
        val counter = UploadRefusalCounter<String>()
        assertFalse(counter.countRefused("a")); assertFalse(counter.countRefused("a"))
        assertFalse(counter.countRefused("b"))
        // "a" is at 2; a pass of another kind of failure never touches the counter, so the next refusal is the 3rd.
        assertTrue(counter.countRefused("a"))
        assertFalse(counter.countRefused("b")); assertTrue(counter.countRefused("b"))
        counter.reset("a")
        assertFalse(counter.countRefused("a"))
    }

    /**
     * Item 6: `LAST_PATCH_WRITTEN_KEY` is stored one millisecond below the time taken before the patch's entries were
     * read. An entry stamped in that same millisecond after the read (an edit during the upload) is then not left out
     * of every patch; at most an entry is sent twice, which applies as a no-op.
     */
    @Test fun entryStampedInTheMillisecondOfThePatchReadIsNotLost() = withFixture(webDav = true) { f ->
        createNew(f)
        edit(f, "own-1")
        f.adapter.uploads.clear()
        val frozen = System.currentTimeMillis() + 10_000
        f.cloud.patchClockForTest = { frozen }
        f.adapter.duringUpload = {
            f.dao.insert(BookmarkEntities.Label(name = "same-millisecond"))
            f.db.localDb.useWriterConnectionMarked { it.exec("UPDATE LogEntry SET lastUpdated = $frozen WHERE rowid = (SELECT MAX(rowid) FROM LogEntry)") }
        }
        edit(f, "own-2")
        f.cloud.patchClockForTest = null
        f.cloud.synchronize()

        assertEquals(2, f.adapter.uploads.size, "the entry of the read's millisecond goes with the next patch: ${f.adapter.uploads}")
        assertTrue("same-millisecond" in labelsInPatch(f, f.adapter.uploads[1].second))
    }

    /** The fetch's initial file leaves `LAST_PATCH_WRITTEN_KEY` 1 ms below the time of the fetch (as after a patch). */
    @Test fun fetchedInitialFileStoresTheWatermarkOneMillisecondBelowNow() = withFixture(webDav = true) { f ->
        previousLife(f)
        val frozen = System.currentTimeMillis() + 10_000
        f.cloud.patchClockForTest = { frozen }
        try {
            rejoin(f, CloudSync.InitialOperation.FETCH_INITIAL)
        } finally {
            f.cloud.patchClockForTest = null
        }
        assertEquals(frozen - 1, f.db.dao.getLong(LAST_PATCH_WRITTEN_KEY))
    }

    /** A failed upload that needs the user to sign in again still ends the pass: the download would fail the same way. */
    @Test fun uploadNeedingANewSignInSkipsTheDownload() = withFixture(webDav = true) { f ->
        createNew(f)
        val other = f.adapter.createNewFolder("other-device", checkNotNull(f.db.dao.getString(SYNC_FOLDER_FILE_ID_KEY)))
        uploadAs(f, other.id, 1, "other-1")
        f.adapter.uploadFailure = CloudSyncUserFacingException("Sign in again", requiresReconnect = true)
        val fileListingsBefore = f.adapter.fileListings.size

        val errors = reportedErrors {
            f.dao.insert(BookmarkEntities.Label(name = "own-1"))
            f.cloud.synchronize(allowInteraction = false)
        }

        assertEquals(listOf("Sign in again"), errors.map { it.text })
        assertTrue("other-1" !in f.labels(), "no download after a failure that needs a new sign-in: ${f.labels()}")
        assertTrue(f.adapter.fileListings.drop(fileListingsBefore).none { it.first?.contains(other.id) == true },
            "the other device's folder is not listed")
    }

    // ---- #4300: own patch files lost on the server ----

    /** Makes every status row old: the uploads happened long before the server lost their files. */
    private suspend fun ageStatusRows(f: Fixture) =
        f.db.localDb.useWriterConnectionMarked { it.exec("UPDATE SyncStatus SET appliedDate = 1") }

    /** The ids of the superseded folders still to delete. */
    private suspend fun supersededIds(f: Fixture) =
        f.db.dao.getString(SUPERSEDED_DEVICE_FOLDER_KEY).orEmpty().split("\n").filter { it.isNotEmpty() }.map { it.substringBefore('\t') }

    /**
     * The grace after a folder was superseded passes (#4300 review I2: the old folder is listed for its delete only by a
     * later pass), and a pass deletes it.
     */
    private suspend fun passSupersededGrace(f: Fixture, sync: Boolean = true) {
        val stored = f.db.dao.getString(SUPERSEDED_DEVICE_FOLDER_KEY) ?: error("nothing superseded")
        val passes = passesAgo(f)
        f.db.dao.setConfig(SUPERSEDED_DEVICE_FOLDER_KEY, stored.split("\n").joinToString("\n") { line ->
            (line.split("\t").take(4) + "1" + "$passes").joinToString("\t")
        })
        if (sync) f.cloud.synchronize()
    }

    /** A [SYNC_PASSES_KEY] count [OWN_PATCH_LOSS_PASSES] passes before now: a #4300 wait's pass count has passed. */
    private suspend fun passesAgo(f: Fixture) = (f.db.dao.getLong(SYNC_PASSES_KEY) ?: 0L) - OWN_PATCH_LOSS_PASSES

    /**
     * A pass that finds own patches missing only suspects the loss (the upload waits, #4300 review A2); the grace then
     * passes. The next pass that finds them still missing makes the folder again.
     */
    private suspend fun suspectLoss(f: Fixture) {
        f.cloud.synchronize()
        val folder = assertNotNull(f.db.dao.getString(OWN_PATCH_SUSPECTED_LOST_KEY), "the first pass only suspects the loss").substringBefore('\t')
        f.db.dao.setConfig(SyncConfiguration(OWN_PATCH_SUSPECTED_LOST_KEY, stringValue = "$folder\t${passesAgo(f)}", longValue = 1L))
    }

    /**
     * What another device sees that had loaded [loaded] (per folder name): no gap in any folder now on the server, and
     * the labels of every patch it applies next.
     */
    private suspend fun otherDeviceView(f: Fixture, loaded: Map<String, Long>): Pair<List<PatchGap>, Set<String>> {
        val gaps = ArrayList<PatchGap>()
        val labels = HashSet<String>()
        val syncFolder = checkNotNull(f.db.dao.getString(SYNC_FOLDER_FILE_ID_KEY))
        for (folder in f.adapter.getFolders(syncFolder)) {
            val files = f.adapter.entries.filter { it.parentId == folder.id }
            val pending = files.map { patchNumber(it.name) }.filter { it > (loaded[folder.name] ?: 0L) }
            val split = splitAtPatchGap(folder.name, loaded[folder.name] ?: 0L, pending)
            split.gap?.let { gaps += it }
            files.filter { patchNumber(it.name) in split.applicable }.forEach { labels += labelsInPatch(f, it) }
        }
        return gaps to labels
    }

    /**
     * #4300: the server lost patches of this device ([lost] of 1..5: a server restored from an older backup, files
     * deleted by hand). Numbering on after the status rows (6) left a gap that held every device that had not loaded the
     * lost ones, for good. The folder is made again, its patch 1 carrying the whole log, and the old folder is deleted:
     * another device that had loaded 1..3 sees no gap and gets every edit.
     */
    private fun lostOwnPatchesAreSentAgain(webDav: Boolean, lost: Set<Long>, otherLoaded: Long) = withFixture(webDav) { f ->
        createNew(f)
        (1..5).forEach { edit(f, "own-$it") }
        val oldFolder = ownFolderId(f)
        val oldName = ownFolderName(f)
        f.adapter.entries.removeAll { it.parentId == oldFolder && patchNumber(it.name) in lost }
        ageStatusRows(f)
        f.cloud.forgetDeviceFolderChecksForTest() // a new process
        f.adapter.uploads.clear()
        suspectLoss(f)
        assertEquals(emptyList(), f.adapter.uploads)
        assertEquals(oldFolder, ownFolderId(f))

        edit(f, "own-6")

        val (name, file) = f.adapter.uploads.single()
        assertNotEquals(oldName, name)
        assertEquals("1.${f.db.version()}.sqlite3.gz", file.name)
        assertEquals((1..6).map { "own-$it" }.toSet(), labelsInPatch(f, file), "the first patch carries the whole log")
        assertTrue(f.adapter.entries.any { it.id == oldFolder }, "kept until a later pass lists it again")
        passSupersededGrace(f)
        assertTrue(f.adapter.entries.none { it.id == oldFolder || it.parentId == oldFolder }, "the old folder is deleted")
        assertNull(f.db.dao.getString(SUPERSEDED_DEVICE_FOLDER_KEY))
        val (gaps, labels) = otherDeviceView(f, mapOf(oldName to otherLoaded))
        assertEquals(emptyList(), gaps, "another device sees no gap")
        assertTrue(labels.containsAll(setOf("own-4", "own-5", "own-6")), "another device gets every edit: $labels")

        f.adapter.uploads.clear()
        edit(f, "own-7")
        assertEquals("2.${f.db.version()}.sqlite3.gz", f.adapter.uploads.single().second.name)
    }

    @Test fun webDavLostLastOwnPatchesAreSentAgain() = lostOwnPatchesAreSentAgain(webDav = true, lost = setOf(4L, 5L), otherLoaded = 3L)
    @Test fun driveLostLastOwnPatchesAreSentAgain() = lostOwnPatchesAreSentAgain(webDav = false, lost = setOf(4L, 5L), otherLoaded = 3L)
    @Test fun webDavLostMiddleOwnPatchesAreSentAgain() = lostOwnPatchesAreSentAgain(webDav = true, lost = setOf(2L, 3L), otherLoaded = 1L)

    /** #4300: the loss is found, and the whole log sent again, also on a pass with no new edit. */
    @Test fun lostOwnPatchesAreSentAgainWithoutANewEdit() = withFixture(webDav = true) { f ->
        createNew(f)
        (1..3).forEach { edit(f, "own-$it") }
        val oldFolder = ownFolderId(f)
        f.adapter.entries.removeAll { it.parentId == oldFolder && patchNumber(it.name) == 3L }
        ageStatusRows(f)
        f.cloud.forgetDeviceFolderChecksForTest()
        f.adapter.uploads.clear()
        suspectLoss(f)

        f.cloud.synchronize()

        val (_, file) = f.adapter.uploads.single()
        assertEquals("1.${f.db.version()}.sqlite3.gz", file.name)
        assertEquals(setOf("own-1", "own-2", "own-3"), labelsInPatch(f, file))
        passSupersededGrace(f)
        assertTrue(f.adapter.entries.none { it.id == oldFolder }, "the old folder is deleted")
    }

    /**
     * #4300 review A2: one listing that misses an own patch (iCloud's container still filling, a listing that lags) is
     * no loss, whatever the upload times say (a device clock far behind the server's made the old time check count it
     * lost at once). The upload waits; the next pass lists the patch and goes on in the same folder.
     */
    @Test fun aSinglePartialListingDoesNotMakeTheFolderAgain() = withFixture(webDav = false) { f ->
        createNew(f)
        (1..2).forEach { edit(f, "own-$it") }
        val folder = ownFolderId(f)
        f.adapter.hiddenFromListings += f.adapter.entries.single { it.parentId == folder && patchNumber(it.name) == 2L }.id
        val dayAhead = System.currentTimeMillis() + 24 * 3600_000L
        f.db.localDb.useWriterConnectionMarked { it.exec("UPDATE SyncStatus SET appliedDate = $dayAhead") }
        f.cloud.forgetDeviceFolderChecksForTest()
        f.adapter.uploads.clear()

        edit(f, "own-3")
        assertEquals(emptyList(), f.adapter.uploads, "the upload waits")
        assertEquals(folder, ownFolderId(f), "no folder made again")
        assertNotNull(f.db.dao.getString(OWN_PATCH_SUSPECTED_LOST_KEY))

        f.adapter.hiddenFromListings.clear()
        f.cloud.synchronize()
        val (_, file) = f.adapter.uploads.single()
        assertEquals(folder, file.parentId)
        assertEquals("3.${f.db.version()}.sqlite3.gz", file.name)
        assertNull(f.db.dao.getString(OWN_PATCH_SUSPECTED_LOST_KEY), "the suspicion is dropped")
    }

    /**
     * A copy of this database on another install carries the superseded folder id: the copy makes a folder of its own,
     * forgets the id and deletes nothing (the original deletes it).
     */
    @Test fun copyCarryingASupersededFolderDeletesNothing() = withFixture(webDav = true) { f ->
        createNew(f)
        edit(f, "x-1")
        val original = ownFolderId(f)
        f.db.dao.setConfig(SUPERSEDED_DEVICE_FOLDER_KEY, original)
        f.env.deviceIdentifier = "device-y"
        f.cloud.forgetDeviceFolderChecksForTest()

        edit(f, "y-1")

        assertTrue(f.adapter.entries.any { it.id == original }, "the original's folder stays")
        assertNotEquals(original, ownFolderId(f))
        assertNull(f.db.dao.getString(SUPERSEDED_DEVICE_FOLDER_KEY))
    }

    /**
     * #4300: an own patch that a lagging listing (Google Drive) does not show yet, uploaded within the grace period, is
     * not taken as lost: no folder is made again and nothing is re-sent. The upload waits until the listing shows it.
     */
    @Test fun laggingListingWithinTheGraceDoesNotResend() = withFixture(webDav = false) { f ->
        createNew(f)
        (1..3).forEach { edit(f, "own-$it") }
        val folder = ownFolderId(f)
        val three = f.adapter.entries.single { it.parentId == folder && patchNumber(it.name) == 3L }
        f.adapter.hiddenFromListings += three.id
        f.cloud.forgetDeviceFolderChecksForTest()
        f.adapter.uploads.clear()

        edit(f, "own-4")
        assertEquals(emptyList(), f.adapter.uploads, "the upload waits")
        assertEquals(folder, ownFolderId(f), "no folder made again")
        assertNull(f.db.dao.getString(SUPERSEDED_DEVICE_FOLDER_KEY))

        f.adapter.hiddenFromListings.clear()
        f.cloud.synchronize()
        val (_, file) = f.adapter.uploads.single()
        assertEquals(folder, file.parentId)
        assertEquals("4.${f.db.version()}.sqlite3.gz", file.name)
        // own-3 may ride along when its stamp shares a millisecond with lastWritten (accepted duplicate, a no-op on apply).
        assertTrue("own-4" in labelsInPatch(f, file))
    }

    /**
     * The old folder's delete fails after the folder made again got its first patch (as after a process death between
     * the two): a later pass, with nothing to upload, deletes it.
     */
    @Test fun supersededFolderIsDeletedOnALaterPass() = withFixture(webDav = true) { f ->
        createNew(f)
        (1..3).forEach { edit(f, "own-$it") }
        val oldFolder = ownFolderId(f)
        f.adapter.entries.removeAll { it.parentId == oldFolder && patchNumber(it.name) == 3L }
        ageStatusRows(f)
        f.cloud.forgetDeviceFolderChecksForTest()
        suspectLoss(f)
        edit(f, "own-4")
        f.adapter.deleteFailure = okio.IOException("offline")
        passSupersededGrace(f)
        assertEquals(listOf(oldFolder), supersededIds(f))
        assertTrue(f.adapter.entries.any { it.id == oldFolder }, "sanity: the delete failed")

        f.cloud.synchronize() // nothing to upload
        assertTrue(f.adapter.entries.none { it.id == oldFolder }, "deleted on a later pass")
        assertNull(f.db.dao.getString(SUPERSEDED_DEVICE_FOLDER_KEY))
    }

    /**
     * #4300, related: device X's folder has a gap, this device holds at it, and the folder is deleted (by X's user to
     * un-stick sync, or by X itself after the loss above). X makes its folder again with its whole log. This device used
     * to hold at X's old name (a gap without numbers) until its user skipped it; it now releases it once X's folder made
     * again is listed, and applies everything.
     */
    private fun deletedGappedFolderReleasesTheHold(heldName: String) = withFixture(webDav = true) { f ->
        createNew(f)
        val syncFolder = checkNotNull(f.db.dao.getString(SYNC_FOLDER_FILE_ID_KEY))
        val x = f.adapter.createNewFolder(heldName, syncFolder)
        uploadAs(f, x.id, 1, "x-1")
        uploadAs(f, x.id, 3, "x-3")
        val other = f.adapter.createNewFolder("other-device", syncFolder)
        uploadAs(f, other.id, 1, "other-1")
        f.cloud.synchronize()
        assertEquals(heldName, f.db.dao.getString(PATCH_GAP_DEVICES_KEY), "sanity: held at X's gap")
        assertTrue("other-1" !in f.labels())

        f.adapter.deleteFolder(x.id)
        f.cloud.synchronize()
        assertEquals(heldName, f.db.dao.getString(PATCH_GAP_DEVICES_KEY), "gone, but not made again yet: still held")

        val again = f.adapter.createNewFolder("device-x-22222222", syncFolder)
        // X's folder made again: its patch 1 carries X's whole log.
        val lastRow = f.db.localDb.useWriterConnectionMarked { c -> c.queryRows("SELECT IFNULL(MAX(rowid), 0) FROM LogEntry") { it.getLong(0) }.single() }
        val rows = listOf("x-1", "x-3", "x-4").map { BookmarkEntities.Label(name = it).also { l -> f.dao.insert(l) } }
        f.adapter.upload("1.${f.db.version()}.sqlite3.gz", checkNotNull(createPatchForDatabase(f.db, f.env, false)), again.id)
        f.db.dao.setConfig(TRIGGERS_DISABLED_KEY, true)
        rows.forEach { f.dao.delete(it) }
        f.db.dao.setConfig(TRIGGERS_DISABLED_KEY, false)
        f.db.localDb.useWriterConnectionMarked { it.exec("DELETE FROM LogEntry WHERE rowid > $lastRow") }
        f.cloud.synchronize()

        assertTrue(f.db.dao.getString(PATCH_GAP_DEVICES_KEY).isNullOrEmpty(), "released: ${f.db.dao.getString(PATCH_GAP_DEVICES_KEY)}")
        assertEquals(emptyMap(), f.cloud.patchGaps.value)
        assertTrue(f.labels().containsAll(setOf("x-1", "x-3", "x-4", "other-1")), "nothing lost: ${f.labels()}")
    }

    @Test fun deletedGappedFolderReleasesTheHold() = deletedGappedFolderReleasesTheHold("device-x-11111111")

    /**
     * An earlier join's folder of the same owner, already applied here, is no replacement: the held folder missing from
     * the listing (a server hiccup, or a delete before the owner made its folder again) stays held.
     */
    @Test fun earlierFolderOfTheSameOwnerDoesNotReleaseTheHold() = withFixture(webDav = true) { f ->
        createNew(f)
        val syncFolder = checkNotNull(f.db.dao.getString(SYNC_FOLDER_FILE_ID_KEY))
        val earlier = f.adapter.createNewFolder("device-x-33333333", syncFolder)
        uploadAs(f, earlier.id, 1, "earlier-1")
        f.cloud.synchronize()
        assertEquals(1L, f.db.dao.lastPatchNum("device-x-33333333"))
        val x = f.adapter.createNewFolder("device-x-11111111", syncFolder)
        uploadAs(f, x.id, 1, "x-1")
        uploadAs(f, x.id, 3, "x-3")
        f.cloud.synchronize()
        assertEquals("device-x-11111111", f.db.dao.getString(PATCH_GAP_DEVICES_KEY), "sanity: held")

        f.adapter.deleteFolder(x.id)
        f.cloud.synchronize()

        assertEquals("device-x-11111111", f.db.dao.getString(PATCH_GAP_DEVICES_KEY), "still held")
    }
    @Test fun deletedGappedLegacyFolderReleasesTheHold() = deletedGappedFolderReleasesTheHold("device-x")

    @Test fun replacementDeviceFolderNames() {
        assertTrue(isReplacementDeviceFolder("dev-11111111", "dev-2222abcd"))
        assertTrue(isReplacementDeviceFolder("dev", "dev-2222abcd"))
        assertTrue(isReplacementDeviceFolder("dev-abcdef12", "dev-abcdef12-01234567"), "a shared-namespace legacy name")
        assertFalse(isReplacementDeviceFolder("dev-11111111", "dev-11111111"))
        assertFalse(isReplacementDeviceFolder("dev-11111111", "other-22222222"))
        assertFalse(isReplacementDeviceFolder("dev", "device-22222222"))
        assertFalse(isReplacementDeviceFolder("dev", "dev-copy"))
    }

    /**
     * #4300 review A1: this device uploaded 6..10, then the OS restored an older snapshot of its database (status rows
     * 1..5), and the server lost patch 3. A folder made again in the upload step, before the download, lacked 6..10, and
     * the old folder, their only copy, was deleted after it. The download applies 6..10 first; the folder is made again
     * on a later pass, its patch 1 carrying them too, and only then is the old folder deleted.
     */
    @Test fun restoredSnapshotWithALostPatchKeepsTheUnappliedOnes() = withFixture(webDav = true) { f ->
        createNew(f)
        (1..5).forEach { edit(f, "own-$it") }
        val backup = snapshot(f, "backup.sqlite3")
        (6..10).forEach { edit(f, "own-$it") }
        val oldFolder = ownFolderId(f)
        val oldName = ownFolderName(f)
        restore(f, backup)
        f.adapter.entries.removeAll { it.parentId == oldFolder && patchNumber(it.name) == 3L }
        // The loss of 3 is already confirmed (a pass before the restore saw it): only the unapplied 6..10 stop the folder
        // being made again now.
        f.db.dao.setConfig(SyncConfiguration(OWN_PATCH_SUSPECTED_LOST_KEY, stringValue = "$oldFolder\t${passesAgo(f)}", longValue = 1L))
        f.adapter.uploads.clear()

        f.cloud.synchronize()

        assertTrue(f.adapter.entries.any { it.id == oldFolder }, "the old folder is kept")
        assertEquals(oldFolder, ownFolderId(f), "no folder made again before 6..10 are applied")
        assertTrue(f.labels().containsAll((6..10).map { "own-$it" }), "6..10 are applied: ${f.labels()}")
        assertEquals(emptyList(), f.adapter.uploads)

        f.cloud.synchronize() // the loss is confirmed already, and nothing is only in the old folder now
        val (_, file) = f.adapter.uploads.single()
        assertEquals("1.${f.db.version()}.sqlite3.gz", file.name)
        assertEquals((1..10).map { "own-$it" }.toSet(), labelsInPatch(f, file), "the first patch carries the whole log")
        passSupersededGrace(f)
        assertTrue(f.adapter.entries.none { it.id == oldFolder }, "the old folder is deleted once nothing is only there")
        val (gaps, labels) = otherDeviceView(f, mapOf(oldName to 2L))
        assertEquals(emptyList(), gaps)
        assertTrue(labels.containsAll((3..10).map { "own-$it" }), "another device gets every edit: $labels")
    }
    /**
     * #4300 review A1, second guard: the old folder holds an own patch that no listing showed when the folder was made
     * again (a listing missing it), so the new folder's patch 1 lacks it. The old folder is not deleted while it holds a
     * patch not applied here; once the download has applied it, the whole log goes again (now with it), and only then is
     * the old folder deleted.
     */
    @Test fun supersededFolderHoldingAnUnappliedPatchIsKept() = withFixture(webDav = true) { f ->
        createNew(f)
        (1..3).forEach { edit(f, "own-$it") }
        val oldFolder = ownFolderId(f)
        val oldName = ownFolderName(f)
        f.adapter.entries.removeAll { it.parentId == oldFolder && patchNumber(it.name) == 3L }
        uploadAs(f, oldFolder, 4, "own-4") // uploaded before an OS restore; no row here
        val four = f.adapter.entries.single { it.parentId == oldFolder && patchNumber(it.name) == 4L }
        f.adapter.hiddenFromListings += four.id
        f.cloud.forgetDeviceFolderChecksForTest()
        suspectLoss(f)
        f.adapter.uploads.clear()

        edit(f, "own-5")
        val (_, first) = f.adapter.uploads.single()
        assertNotEquals(oldFolder, first.parentId)
        assertTrue("own-4" !in labelsInPatch(f, first), "sanity: the new folder's patch 1 lacks own-4")

        f.adapter.hiddenFromListings.clear()
        f.adapter.uploads.clear()
        passSupersededGrace(f)
        assertTrue(f.adapter.entries.any { it.id == oldFolder }, "the old folder is kept: it holds own-4 alone")
        assertTrue("own-4" in f.labels(), "the download applied own-4")

        f.cloud.synchronize()
        val (_, second) = f.adapter.uploads.single()
        assertEquals("2.${f.db.version()}.sqlite3.gz", second.name)
        assertTrue(labelsInPatch(f, second).containsAll(setOf("own-1", "own-2", "own-4", "own-5")), "the whole log again")
        assertTrue(f.adapter.entries.none { it.id == oldFolder }, "deleted once the new folder carries everything")
        assertEquals(emptyList(), supersededIds(f))
        val (gaps, labels) = otherDeviceView(f, mapOf(oldName to 2L))
        assertEquals(emptyList(), gaps)
        assertTrue("own-4" in labels)
    }

    /**
     * #4300 review I1: a patch that turns up in a superseded folder numbered at or below what was applied from it (a
     * listing that missed it while the later ones were applied) is applied all the same, as in the current folder.
     * Before, the download skipped it as loaded, and the second guard kept the folder for good.
     */
    @Test fun supersededFolderPatchBelowTheLoadedCountIsApplied() = withFixture(webDav = true) { f ->
        createNew(f)
        (1..3).forEach { edit(f, "own-$it") }
        val backup = snapshot(f, "backup.sqlite3")
        (4..5).forEach { edit(f, "own-$it") }
        val oldFolder = ownFolderId(f)
        restore(f, backup)
        f.adapter.entries.removeAll { it.parentId == oldFolder && patchNumber(it.name) == 2L }
        f.adapter.hiddenFromListings += f.adapter.entries.single { it.parentId == oldFolder && patchNumber(it.name) == 4L }.id
        f.cloud.synchronize() // applies 5; 4 is not listed
        assertTrue("own-5" in f.labels() && "own-4" !in f.labels(), "sanity: ${f.labels()}")
        suspectLoss(f)
        f.adapter.uploads.clear()
        f.cloud.synchronize()
        assertNotEquals(oldFolder, ownFolderId(f), "sanity: made again")

        f.adapter.hiddenFromListings.clear()
        passSupersededGrace(f)
        assertTrue("own-4" in f.labels(), "own-4 applied: ${f.labels()}")
        f.cloud.synchronize()
        assertTrue(f.adapter.entries.none { it.id == oldFolder }, "deleted once the new folder carries everything")
        assertTrue(f.adapter.uploads.any { "own-4" in labelsInPatch(f, it.second) }, "own-4 sent again")
    }

    /**
     * #4300 review A I-1, data loss: an iOS restore gives this device rows 1..5 of a folder holding 1..10, and the iCloud
     * container fills slowly: the listings show 1, 2, 4, 5, then 1..5, and 6..10 only later. The folder was made again
     * without 6..10 and the old directory deleted, which on iCloud deletes 6..10 too, before this device saw them. Now
     * only the patches listed and applied here are deleted; 6..10 stay, are applied when they arrive, and go out again
     * with the whole log.
     */
    @Test fun restoreWhileTheICloudContainerFillsLosesNoPatch() = withFixture(webDav = true) { f ->
        f.adapter.folderDeleteMayDropUnlistedFiles = true
        createNew(f)
        (1..5).forEach { edit(f, "own-$it") }
        val backup = snapshot(f, "backup.sqlite3")
        (6..10).forEach { edit(f, "own-$it") }
        val oldFolder = ownFolderId(f)
        val oldName = ownFolderName(f)
        restore(f, backup)
        fun idsOf(numbers: IntRange) = f.adapter.entries.filter { it.parentId == oldFolder && patchNumber(it.name).toInt() in numbers }.map { it.id }
        val late = idsOf(6..10).toSet()
        f.adapter.hiddenFromListings += idsOf(3..3) + late // t0: the container lists 1, 2, 4, 5
        suspectLoss(f)
        f.cloud.synchronize() // t0 + 15 min: still 1, 2, 4, 5
        assertNotEquals(oldFolder, ownFolderId(f), "sanity: the folder is made again")

        f.adapter.hiddenFromListings -= idsOf(3..3).toSet() // t0 + 30 min: 1..5, not 6..10 yet
        passSupersededGrace(f)
        assertEquals(late, f.adapter.entries.filter { it.parentId == oldFolder }.map { it.id }.toSet(),
            "6..10 are still in the cloud: only the applied 1..5 are deleted")

        f.adapter.hiddenFromListings.clear() // the container delivers 6..10
        f.cloud.synchronize()
        assertTrue(f.labels().containsAll((6..10).map { "own-$it" }), "6..10 applied: ${f.labels()}")
        edit(f, "own-11")
        edit(f, "own-12")
        f.cloud.synchronize()
        assertTrue(f.adapter.entries.none { it.parentId == oldFolder }, "6..10 deleted once sent again")
        val newFolder = ownFolderId(f)
        val resent = f.adapter.entries.filter { it.parentId == newFolder }.flatMapTo(HashSet()) { labelsInPatch(f, it) }
        assertTrue(resent.containsAll((1..12).map { "own-$it" }), "the new folder carries every edit: $resent")
        val (gaps, labels) = otherDeviceView(f, mapOf(oldName to 2L))
        assertEquals(emptyList(), gaps)
        assertTrue(labels.containsAll((3..12).map { "own-$it" }), "another device gets every edit: $labels")
    }

    /**
     * #4300 review A M-a: a clock set forward between two passes ended both 15-minute waits at once. Each wait now also
     * needs a whole pass between the pass that started it and the one that ends it.
     */
    @Test fun clockSetForwardDoesNotShortenTheWaits() = withFixture(webDav = true) { f ->
        createNew(f)
        (1..3).forEach { edit(f, "own-$it") }
        val oldFolder = ownFolderId(f)
        f.adapter.entries.removeAll { it.parentId == oldFolder && patchNumber(it.name) == 3L }
        f.cloud.forgetDeviceFolderChecksForTest()
        f.cloud.synchronize()
        assertNotNull(f.db.dao.getString(OWN_PATCH_SUSPECTED_LOST_KEY), "sanity: suspected")
        // The clock jumps an hour ahead: the stored first sight lies past the grace.
        f.db.localDb.useWriterConnectionMarked { it.exec("UPDATE SyncConfiguration SET longValue = 1 WHERE keyName = '$OWN_PATCH_SUSPECTED_LOST_KEY'") }
        f.cloud.synchronize()
        assertEquals(oldFolder, ownFolderId(f), "the next pass still waits")
        f.cloud.synchronize()
        assertNotEquals(oldFolder, ownFolderId(f), "made again after a whole pass between")

        f.db.dao.setConfig(SUPERSEDED_DEVICE_FOLDER_KEY, checkNotNull(f.db.dao.getString(SUPERSEDED_DEVICE_FOLDER_KEY)).split("\t")
            .mapIndexed { i, v -> if (i == 4) "1" else v }.joinToString("\t")) // the clock jumps again
        f.cloud.synchronize()
        assertTrue(f.adapter.entries.any { it.id == oldFolder }, "the next pass does not delete the old folder")
        f.cloud.synchronize()
        assertTrue(f.adapter.entries.none { it.id == oldFolder }, "deleted after a whole pass between")
    }

    /** Own folder with patch 3 gone and the loss suspected once; returns its id. */
    private suspend fun suspectedLostFolder(f: Fixture): String {
        createNew(f)
        (1..3).forEach { edit(f, "own-$it") }
        val folder = ownFolderId(f)
        f.adapter.entries.removeAll { it.parentId == folder && patchNumber(it.name) == 3L }
        f.cloud.forgetDeviceFolderChecksForTest()
        f.cloud.synchronize()
        assertNotNull(f.db.dao.getString(OWN_PATCH_SUSPECTED_LOST_KEY), "sanity: suspected")
        return folder
    }

    /** A stored pass count higher than the current one (a restore, a copied database) starts the wait again. */
    @Test fun suspicionWithHigherStoredPassCountRestartsTheWait() = withFixture(webDav = true) { f ->
        val folder = suspectedLostFolder(f)
        val passes = f.db.dao.getLong(SYNC_PASSES_KEY) ?: 0L
        f.db.dao.setConfig(SyncConfiguration(OWN_PATCH_SUSPECTED_LOST_KEY, stringValue = "$folder\t${passes + 100}", longValue = 1L))
        f.cloud.forgetDeviceFolderChecksForTest()

        f.cloud.synchronize()

        assertEquals(folder, ownFolderId(f), "not confirmed on a stored count from the future")
        val stored = checkNotNull(f.db.dao.getString(OWN_PATCH_SUSPECTED_LOST_KEY)).substringAfter('\t').toLong()
        assertTrue(stored <= (f.db.dao.getLong(SYNC_PASSES_KEY) ?: 0L), "the count is restarted at the current one: $stored")
    }

    /** An old-format suspicion value (the folder id alone, no pass count) restarts the pass wait, not the clock wait. */
    @Test fun oldFormatSuspicionValueRestartsThePassWait() = withFixture(webDav = true) { f ->
        val folder = suspectedLostFolder(f)
        f.db.dao.setConfig(SyncConfiguration(OWN_PATCH_SUSPECTED_LOST_KEY, stringValue = folder, longValue = 1L))
        f.cloud.forgetDeviceFolderChecksForTest()

        f.cloud.synchronize()

        assertEquals(folder, ownFolderId(f), "the clock wait is long past, the pass wait starts now")
        assertTrue(checkNotNull(f.db.dao.getString(OWN_PATCH_SUSPECTED_LOST_KEY)).substringAfter('\t', "").toLongOrNull() != null,
            "a pass count is stored")
        assertEquals(1L, f.db.dao.getConfig(OWN_PATCH_SUSPECTED_LOST_KEY)?.longValue, "the first sight's time is kept")
        repeat(OWN_PATCH_LOSS_PASSES.toInt() + 1) { f.cloud.forgetDeviceFolderChecksForTest(); f.cloud.synchronize() }
        assertNotEquals(folder, ownFolderId(f), "made again after the passes")
    }

    /**
     * #4300 review B M-a: a superseded entry of an early #4300 build (the folder id alone) has no row count. Read as 0,
     * every status row of the old folder counted as applied after the replacement's log was sent: one needless upload of
     * the whole log. An unknown count is the current one.
     */
    @Test fun oldFormatSupersededEntrySendsNoWholeLogAgain() = withFixture(webDav = true) { f ->
        createNew(f)
        (1..3).forEach { edit(f, "own-$it") }
        val oldFolder = ownFolderId(f)
        f.adapter.entries.removeAll { it.parentId == oldFolder && patchNumber(it.name) == 3L }
        f.cloud.forgetDeviceFolderChecksForTest()
        suspectLoss(f)
        f.cloud.synchronize()
        assertNotEquals(oldFolder, ownFolderId(f), "sanity: made again")
        f.db.dao.setConfig(SUPERSEDED_DEVICE_FOLDER_KEY, oldFolder)
        f.adapter.uploads.clear()

        repeat(3) { f.cloud.synchronize() }

        assertTrue(f.adapter.entries.none { it.id == oldFolder }, "deleted")
        assertEquals(emptyList(), f.adapter.uploads, "no whole log sent again")
        assertNull(f.db.dao.getString(SUPERSEDED_DEVICE_FOLDER_KEY))
    }

    /**
     * #4300 review B M-a, second case (review M1): an old-format entry carried over to a folder made again keeps an
     * unknown row count (it has no name to count by), so it costs no whole-log upload either.
     */
    @Test fun carriedOldFormatSupersededEntrySendsNoWholeLogAgain() = withFixture(webDav = true) { f ->
        createNew(f)
        (1..3).forEach { edit(f, "own-$it") }
        val first = ownFolderId(f)
        f.adapter.entries.removeAll { it.parentId == first && patchNumber(it.name) == 3L }
        f.cloud.forgetDeviceFolderChecksForTest()
        suspectLoss(f)
        f.cloud.synchronize()
        val second = ownFolderId(f)
        assertNotEquals(first, second, "sanity: made again")
        // As an early #4300 build left it (no name, no row count), superseded just now: kept within the grace.
        f.db.dao.setConfig(SUPERSEDED_DEVICE_FOLDER_KEY, "$first\t\t\t0\t${System.currentTimeMillis()}")
        edit(f, "own-4")
        f.adapter.entries.removeAll { it.parentId == second && patchNumber(it.name) == 1L }
        f.cloud.forgetDeviceFolderChecksForTest()
        suspectLoss(f)
        f.cloud.synchronize()
        assertNotEquals(second, ownFolderId(f), "sanity: made again")
        val carried = checkNotNull(f.db.dao.getString(SUPERSEDED_DEVICE_FOLDER_KEY)).split("\n").single { it.startsWith("$first\t") }
        assertEquals("", carried.split("\t")[2], "the carried entry's row count stays unknown: $carried")

        passSupersededGrace(f)

        assertTrue(f.adapter.entries.none { it.id == first || it.id == second }, "both deleted")
        assertNotEquals(0L, f.db.dao.getLong(LAST_PATCH_WRITTEN_KEY), "no whole log sent again")
    }

    /**
     * #4300 review B M-c: a superseded folder kept for good (here an iCloud one, emptied of its applied patches) was
     * listed in full on every pass. It is now listed in full once per process and hour, incrementally in between.
     */
    @Test fun keptSupersededFolderIsListedInFullOnceAnHour() = withFixture(webDav = true) { f ->
        f.adapter.folderDeleteMayDropUnlistedFiles = true
        createNew(f)
        (1..3).forEach { edit(f, "own-$it") }
        val oldFolder = ownFolderId(f)
        f.adapter.entries.removeAll { it.parentId == oldFolder && patchNumber(it.name) == 3L }
        f.cloud.forgetDeviceFolderChecksForTest()
        suspectLoss(f)
        f.cloud.synchronize()
        passSupersededGrace(f)
        assertEquals(listOf(oldFolder), supersededIds(f), "sanity: kept")
        fun boundedListingsOfOld() = f.adapter.fileListings.count { (parents, bound) -> parents != null && oldFolder in parents && bound != null }

        f.adapter.fileListings.clear()
        f.cloud.synchronize()
        assertTrue(boundedListingsOfOld() > 0, "listed incrementally within the hour: ${f.adapter.fileListings}")

        f.cloud.ageDeviceFolderChecksForTest(OWN_FOLDER_RECHECK_MS)
        f.adapter.fileListings.clear()
        f.cloud.synchronize()
        assertEquals(0, boundedListingsOfOld(), "listed in full after an hour: ${f.adapter.fileListings}")
    }

    /** Device X's gapped folder, held here, and X's folder made again; returns (held folder, sync folder id). */
    private suspend fun heldAtX(f: Fixture, heldName: String = "device-x-11111111"): Pair<CloudFile, String> {
        createNew(f)
        val syncFolder = checkNotNull(f.db.dao.getString(SYNC_FOLDER_FILE_ID_KEY))
        val x = f.adapter.createNewFolder(heldName, syncFolder)
        uploadAs(f, x.id, 1, "x-1")
        uploadAs(f, x.id, 3, "x-3")
        f.cloud.synchronize()
        assertEquals(heldName, f.db.dao.getString(PATCH_GAP_DEVICES_KEY), "sanity: held at X's gap")
        return x to syncFolder
    }

    /** #4300 review A4: X's folder made again but still empty (X's re-send not uploaded yet) releases nothing. */
    @Test fun emptyReplacementDoesNotReleaseTheHold() = withFixture(webDav = true) { f ->
        val (x, syncFolder) = heldAtX(f)
        f.adapter.createNewFolder("device-x-22222222", syncFolder)
        f.adapter.deleteFolder(x.id)
        f.cloud.synchronize()
        assertEquals("device-x-11111111", f.db.dao.getString(PATCH_GAP_DEVICES_KEY), "still held")
    }

    /** The hold stays while X's folder made again is listed but its gapped old folder is still there. */
    @Test fun holdStaysWhileTheOldFolderIsListed() = withFixture(webDav = true) { f ->
        val (_, syncFolder) = heldAtX(f)
        val again = f.adapter.createNewFolder("device-x-22222222", syncFolder)
        uploadAs(f, again.id, 1, "x-again")
        f.cloud.synchronize()
        assertEquals("device-x-11111111", f.db.dao.getString(PATCH_GAP_DEVICES_KEY), "still held")
        assertTrue("x-again" !in f.labels(), "nothing applied while held")
    }

    /**
     * #4300 review B5: this device applied X's folder made again before it held at X's old folder (its patch 1 was
     * applied while the old folder's gap was not seen yet). The old folder's delete still releases the hold: the
     * replacement's patch 1 is newer than every patch applied here from the old folder.
     */
    @Test fun replacementAppliedBeforeTheHoldReleasesIt() = withFixture(webDav = true) { f ->
        createNew(f)
        f.cloud.patchListingOverlapMs = 0L
        val syncFolder = checkNotNull(f.db.dao.getString(SYNC_FOLDER_FILE_ID_KEY))
        val x = f.adapter.createNewFolder("device-x-11111111", syncFolder)
        uploadAs(f, x.id, 1, "x-1")
        f.cloud.synchronize()
        val again = f.adapter.createNewFolder("device-x-22222222", syncFolder)
        uploadAs(f, again.id, 1, "x-again")
        f.cloud.synchronize()
        assertEquals(1L, f.db.dao.lastPatchNum("device-x-22222222"))
        uploadAs(f, x.id, 3, "x-3")
        f.cloud.synchronize()
        assertEquals("device-x-11111111", f.db.dao.getString(PATCH_GAP_DEVICES_KEY), "sanity: held")

        f.adapter.deleteFolder(x.id)
        f.cloud.synchronize()

        assertTrue(f.db.dao.getString(PATCH_GAP_DEVICES_KEY).isNullOrEmpty(), "released: ${f.db.dao.getString(PATCH_GAP_DEVICES_KEY)}")
    }

    /**
     * #4300 review B3: a long-running process (desktop) checks its own folder again after an hour, not only once per
     * process: an OS or server restore meanwhile is found without a restart.
     */
    @Test fun ownFolderIsCheckedAgainAfterAnHour() = withFixture(webDav = true) { f ->
        createNew(f)
        (1..3).forEach { edit(f, "own-$it") }
        val folder = ownFolderId(f)
        f.adapter.entries.removeAll { it.parentId == folder && patchNumber(it.name) == 3L }
        f.cloud.synchronize()
        assertNull(f.db.dao.getString(OWN_PATCH_SUSPECTED_LOST_KEY), "checked within the hour: not listed again")

        f.cloud.ageDeviceFolderChecksForTest(OWN_FOLDER_RECHECK_MS)
        f.cloud.synchronize()
        assertNotNull(f.db.dao.getString(OWN_PATCH_SUSPECTED_LOST_KEY), "listed again after an hour")
    }

    /**
     * #4300 review B4: what a pass with nothing to upload costs in its own folder: one lookup and one full listing in
     * a new process, none in a warm one.
     */
    @Test fun noEditPassLooksAtTheOwnFolderOncePerProcess() = withFixture(webDav = true) { f ->
        createNew(f)
        edit(f, "own-1")
        val folder = ownFolderId(f)
        f.cloud.forgetDeviceFolderChecksForTest()
        val gets = f.adapter.gets.size
        val full = f.adapter.fullListingsOf(folder)
        f.cloud.synchronize()
        assertEquals(1, f.adapter.gets.drop(gets).count { it == folder }, "cold: one lookup")
        assertEquals(1, f.adapter.fullListingsOf(folder) - full, "cold: one full listing")

        f.cloud.synchronize()
        assertEquals(1, f.adapter.gets.drop(gets).count { it == folder }, "warm: no lookup")
        assertEquals(1, f.adapter.fullListingsOf(folder) - full, "warm: no full listing")
    }

    /** #4300 review B4: a failed look at the own folder on a pass with nothing to upload is not reported. */
    @Test fun noEditOwnFolderCheckFailureIsSilent() = withFixture(webDav = true) { f ->
        createNew(f)
        edit(f, "own-1")
        f.cloud.forgetDeviceFolderChecksForTest()
        f.adapter.getFailure = okio.IOException("offline")
        val errors = reportedErrors { f.cloud.synchronize(allowInteraction = true) }
        assertEquals(emptyList(), errors)
    }

    /**
     * #4300 review B7: legacy Drive folders sharing this device's folder name (joins from before #4298) keep their
     * status rows under the one name. Rows of the other folder's numbers are not missing from this one: no re-send.
     */
    @Test fun rowsOfASameNamedFolderAreNotLost() = withFixture(webDav = false) { f ->
        createNew(f)
        (1..3).forEach { edit(f, "own-$it") }
        val folder = ownFolderId(f)
        val name = ownFolderName(f)
        val syncFolder = checkNotNull(f.db.dao.getString(SYNC_FOLDER_FILE_ID_KEY))
        val twin = f.adapter.createNewFolder(name, syncFolder)
        uploadAs(f, twin.id, 4, "twin-4")
        f.db.dao.addStatus(SyncStatus(name, 4, 1, 1))
        ageStatusRows(f)
        f.cloud.forgetDeviceFolderChecksForTest()
        f.adapter.uploads.clear()

        f.cloud.synchronize()
        f.db.localDb.useWriterConnectionMarked { it.exec("UPDATE SyncConfiguration SET longValue = 1 WHERE keyName = '$OWN_PATCH_SUSPECTED_LOST_KEY'") }
        f.cloud.forgetDeviceFolderChecksForTest()
        edit(f, "own-5")

        assertEquals(folder, ownFolderId(f), "no folder made again")
        assertEquals(folder, f.adapter.uploads.single().second.parentId)
        assertNull(f.db.dao.getString(OWN_PATCH_SUSPECTED_LOST_KEY))
    }

    // A join cut off half-way (a network failure, a pass cancelled by the UIKit expiry or a desktop quit) must look
    // unjoined: the next pass asks again. It used to look Ready (both folder ids stored before the initial file was in
    // place), never fetched the cloud's data, and uploaded its whole local log into the new cloud, bringing back the data
    // the device that replaced the cloud meant to overwrite.

    private suspend fun assertLooksUnjoined(f: Fixture, why: String) {
        val probe = f.cloud.probeJoin(f.db)
        assertTrue(probe.state != JoinState.Ready, "$why: the next pass must not see the join as done (${probe.state})")
        assertNull(f.db.dao.getString(SYNC_DEVICE_FOLDER_FILE_ID_KEY), "$why: no device folder recorded")
    }

    /** A local edit and a background pass after the cut-off join: nothing of the local log goes into the cloud. */
    private suspend fun assertNextPassUploadsNothing(f: Fixture) {
        f.adapter.uploads.clear()
        f.dao.insert(BookmarkEntities.Label(name = "local-after-cut-off"))
        f.cloud.synchronize(allowInteraction = false)
        assertEquals(emptyList(), f.adapter.uploads.map { (folder, file) -> "$folder/${file.name}" }, "the local log stays out of the cloud")
    }

    @Test fun fetchJoinWhoseDownloadFailsLooksUnjoined() = withFixture(webDav = false) { f ->
        previousLife(f)
        f.adapter.onDownload = { throw okio.IOException("offline") }
        kotlin.test.assertFailsWith<okio.IOException> { rejoin(f, CloudSync.InitialOperation.FETCH_INITIAL) }
        assertLooksUnjoined(f, "download failed")
        assertNextPassUploadsNothing(f)
    }

    @Test fun fetchJoinCancelledDuringTheDownloadLooksUnjoined() = withFixture(webDav = false) { f ->
        previousLife(f)
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        f.adapter.onDownload = { entered.complete(Unit); kotlinx.coroutines.awaitCancellation() }
        kotlinx.coroutines.coroutineScope {
            val join = launch { rejoin(f, CloudSync.InitialOperation.FETCH_INITIAL) }
            entered.await()
            join.cancel()
            join.join()
        }
        f.adapter.onDownload = null
        assertLooksUnjoined(f, "pass cancelled")
        assertNextPassUploadsNothing(f)
    }

    @Test fun copyToCloudWhoseInitialUploadFailsLooksUnjoinedAndIsAskedAgain() = withFixture(webDav = false) { f ->
        previousLife(f)
        f.adapter.uploadFailure = okio.IOException("connection reset")
        kotlin.test.assertFailsWith<okio.IOException> { rejoin(f, CloudSync.InitialOperation.CREATE_NEW) }
        assertLooksUnjoined(f, "initial upload failed")
        // Its own folder, left without the initial file: the user is asked again, and Copy to cloud finishes the job.
        val again = f.cloud.probeJoin(f.db)
        assertTrue(again.state is JoinState.NeedsDecision, "asked again: ${again.state}")
        f.cloud.executeJoin(f.db, again, CloudSync.InitialOperation.CREATE_NEW, backgroundErrors = true)
        assertEquals(JoinState.Ready, f.cloud.probeJoin(f.db).state)
        val syncFolder = checkNotNull(f.db.dao.getString(SYNC_FOLDER_FILE_ID_KEY))
        assertEquals(listOf(INITIAL_BACKUP_FILENAME), f.adapter.entries.filter { it.parentId == syncFolder && it.id !in f.adapter.folderIds }.map { it.name })
    }

    /**
     * Another device's "Copy to cloud" that has not uploaded its initial file yet (or never will): a device joining
     * the new folder treats it as not ready. No question, nothing joined, no crash; the next pass looks again.
     */
    @Test fun cloudFolderWithoutItsInitialFileIsNotReadyForAJoiner() = withFixture(webDav = false) { f ->
        // This device was joined to a folder that is gone; the replacing device has made the new one, still empty.
        f.db.dao.setConfig(SYNC_FOLDER_FILE_ID_KEY, "old-folder")
        f.db.dao.setConfig(SYNC_DEVICE_FOLDER_FILE_ID_KEY, "old-device-folder")
        f.db.dao.setConfig(SYNC_NAMESPACE_KEY, f.cloud.namespace)
        f.adapter.folderKnown = { id -> f.adapter.entries.any { it.id == id } }
        val incomplete = f.adapter.createNewFolder(f.cloud.syncFolderName(f.db.categoryName))
        val probe = f.cloud.probeJoin(f.db)
        assertEquals(JoinState.CloudIncomplete(incomplete.id), probe.state)

        val errors = reportedErrors { f.cloud.synchronize(allowInteraction = false, askJoins = true) }
        // #4075 follow-up review: only the one background notice that sync of the category waits, no error.
        val strings = StubCoreStrings()
        assertEquals(listOf(strings.syncJoinWaits(strings.syncCategoryContents(f.db.category.name))), errors.map { it.text })
        assertTrue(errors.single().background)
        assertTrue(f.db.category.isSyncEnabled(f.settings), "nothing is turned off")
        assertEquals("old-folder", f.db.dao.getString(SYNC_FOLDER_FILE_ID_KEY), "nothing is changed before the cloud is ready")
        assertEquals(listOf(incomplete.id), f.adapter.entries.map { it.id }, "nothing made in the cloud")
    }

    /** A fetch that meets a cloud folder without its initial file (gone since the probe) fails as a sync error, no crash. */
    @Test fun fetchFromAFolderWithoutItsInitialFileFailsCleanly() = withFixture(webDav = false) { f ->
        previousLife(f)
        val probe = f.cloud.probeJoin(f.db)
        f.adapter.entries.removeAll { it.name == INITIAL_BACKUP_FILENAME }
        kotlin.test.assertFailsWith<okio.IOException> { f.cloud.executeJoin(f.db, probe, CloudSync.InitialOperation.FETCH_INITIAL, backgroundErrors = true) }
        assertLooksUnjoined(f, "no initial file")
    }
}
