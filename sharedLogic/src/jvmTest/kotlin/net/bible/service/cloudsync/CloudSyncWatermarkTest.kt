package net.bible.service.cloudsync

import net.bible.sharedcore.settings.SkipGapResult
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import net.bible.android.control.versification.BookInstallWatcher
import net.bible.android.database.SyncConfiguration
import net.bible.android.database.SyncStatus
import net.bible.android.database.bookmarks.BookmarkEntities
import net.bible.service.cloudsync.documents.DocumentSync
import net.bible.service.cloudsync.documents.DocumentSyncSettings
import net.bible.service.cloudsync.ios.StubCoreStrings
import net.bible.service.db.DatabaseContainer
import net.bible.service.db.FakeDatabaseHost
import net.bible.service.db.newTestDir
import net.bible.service.db.exec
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
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.Sink
import okio.buffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CloudSyncWatermarkTest {
    private class Environment(private val dir: String) : AppEnvironment {
        override val isInitialized = true
        override val deviceIdentifier = "test-device"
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

    private class Adapter : CloudAdapter {
        var folders = listOf(CloudFile("remote-folder", "remote-device", 0L, 1L, "sync-folder"))
        var files = emptyList<CloudFile>()
        var patch: Path? = null
        val patches = mutableMapOf<String, Path>()
        var failDownload = false
        var corruptPatch = false
        var onList: () -> Unit = {}
        /** Each listing's folders and lower time bound (null: a full listing), in call order. */
        val listings = java.util.concurrent.CopyOnWriteArrayList<Pair<Set<String>, Long?>>()
        /** The number of files each listing returned, in call order. */
        val listingSizes = java.util.concurrent.CopyOnWriteArrayList<Int>()
        /** Every [listPatchFolders] call's folders. */
        val patchQueries = java.util.concurrent.CopyOnWriteArrayList<List<PatchFolderQuery>>()
        /**
         * The token each folder has now ([CloudAdapter.listPatchFolders]): a query carrying it is left out. Empty: no
         * tokens, as Google Drive and Nextcloud.
         */
        val folderTokens = java.util.concurrent.ConcurrentHashMap<String, String>()
        /**
         * Like Nextcloud's SEARCH without a limit (#4294 review): a listing with a lower time bound returns only the
         * oldest [incrementalCap] matches, also from time 0. A full listing (no bound) is complete.
         */
        var incrementalCap: Int? = null
        /** Patch ids whose download yields a damaged file (the apply of that patch fails). */
        val corruptIds = mutableSetOf<String>()
        // Patches download in parallel (asyncMap): a plain list could lose entries.
        val downloads = java.util.concurrent.CopyOnWriteArrayList<String>()
        override val signedIn = true
        override suspend fun signIn() = true
        override suspend fun signOut() {}
        /** How long each listing takes (real time); with [mostListingsAtOnce] it shows how many run at once. */
        @Volatile var listDelayMs = 0L
        private val listingsNow = java.util.concurrent.atomic.AtomicInteger()
        val mostListingsAtOnce = java.util.concurrent.atomic.AtomicInteger()
        override suspend fun listFiles(parentsIds: List<String>?, name: String?, mimeType: String?, createdTimeAtLeast: Long?): List<CloudFile> {
            val snapshot = files
            listings += (parentsIds.orEmpty().toSet()) to createdTimeAtLeast
            onList()
            if (listDelayMs > 0) {
                mostListingsAtOnce.accumulateAndGet(listingsNow.incrementAndGet(), ::maxOf)
                try { kotlinx.coroutines.delay(listDelayMs) } finally { listingsNow.decrementAndGet() }
            }
            // Strictly after the bound, as Nextcloud's `d:gt` and Google Drive's `createdTime >` (#4299).
            val found = snapshot.filter { (createdTimeAtLeast == null || it.createdTime > createdTimeAtLeast) && (parentsIds == null || it.parentId in parentsIds) }
            val cap = incrementalCap
            return (if (createdTimeAtLeast == null || cap == null) found else found.sortedBy { it.createdTime }.take(cap))
                .also { listingSizes += it.size }
        }
        override suspend fun listPatchFolders(folders: List<PatchFolderQuery>, slots: kotlinx.coroutines.sync.Semaphore): PatchFolderListing {
            patchQueries += folders
            val tokens = folderTokens.toMap()
            val listed = folders.filter { it.unchangedToken == null || it.unchangedToken != tokens[it.folderId] }
            return PatchFolderListing(super.listPatchFolders(listed, slots).files,
                folders.mapNotNull { q -> tokens[q.folderId]?.let { q.folderId to it } }.toMap())
        }
        override suspend fun getFolders(parentId: String) = folders
        override suspend fun download(id: String, sink: Sink, onProgress: DownloadProgressListener?) {
            downloads += id
            sink.buffer().use { output ->
                if (failDownload) throw IOException("Interrupted download")
                if (corruptPatch || id in corruptIds) output.writeUtf8("not a gzip patch")
                else FileSystem.SYSTEM.source(checkNotNull(patches[id] ?: patch)).use { output.writeAll(it) }
            }
        }
        override suspend fun createNewFolder(name: String, parentId: String?): CloudFile = error("already initialized")
        override suspend fun get(id: String): CloudFile = folders.first { it.id == id }
        override suspend fun upload(name: String, file: Path, parentId: String): CloudFile = error("no local changes")
        override suspend fun delete(id: String) = error("unused")
        override suspend fun isSyncFolderKnown(dbDef: SyncableDatabaseAccessor<*>, name: String, id: String) = true
        override suspend fun makeSyncFolderKnown(dbDef: SyncableDatabaseAccessor<*>, name: String, id: String) {}
        override suspend fun getConfigs(dbDef: SyncableDatabaseAccessor<*>) = emptyList<SyncConfiguration>()
    }

    private data class Fixture(
        val cloud: CloudSync,
        val adapter: Adapter,
        val db: SyncableDatabaseAccessor<*>,
        val container: DatabaseContainer,
        val documentSyncCalls: java.util.concurrent.atomic.AtomicInteger,
        val env: AppEnvironment,
        /** A new [CloudSync] on the same databases and adapter, as after an app restart. */
        val restart: suspend () -> CloudSync,
        /** Makes [restart] create its [CloudSync] on this adapter instead of the fake [adapter]. */
        val useAdapter: (CloudAdapter) -> Unit,
        val settings: DatabaseAppSettings,
    )

    // Reuse the real-container setup and exact global restoration from CloudSyncSignOutTest.
    private fun withFixture(block: suspend (Fixture) -> Unit) = runTest {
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
            val adapter = Adapter()
            var current: CloudAdapter = adapter
            val documentSyncCalls = java.util.concurrent.atomic.AtomicInteger()
            suspend fun newCloud(): CloudSync {
                lateinit var documents: DocumentSync
                val provider = DocumentSyncProvider { documentSyncCalls.incrementAndGet(); documents }
                val cloud = CloudSync(AppDialogController(), StubCoreStrings(), env, settings, object : CloudAdapterFactory {
                    override val available = listOf("test")
                    override fun displayName(id: String) = id
                    override fun create(id: String) = current
                }, SyncScheduler { error("not scheduled") }, starter, provider, docSettings)
                val watcher = BookInstallWatcher(launcher, starter, provider, docSettings, object : AddonCatalog {
                    override fun clearCaches() {}
                    override val readingPlans = emptyMap<String, net.bible.sharedlogic.platform.AddonReadingPlan>()
                    override val strongsAddons = emptyList<net.bible.sharedlogic.platform.StrongsAddonRef>()
                    override val knowledgeGraphLanguages = emptyList<net.bible.sharedlogic.platform.KnowledgeGraphLanguageAddon>()
                })
                documents = DocumentSync(env, CloudSyncProvider { cloud }, starter, watcher, docSettings, { error("no backup") })
                // The fixture's file times are tiny: no overlap below a folder's watermark, so a time below it is hidden.
                cloud.patchListingOverlapMs = 0L
                assertEquals(true, cloud.signIn())
                return cloud
            }
            val cloud = newCloud()
            val db = DatabaseContainer.databaseAccessorsByCategory.getValue(SyncableDatabaseDefinition.BOOKMARKS)
            db.category.setSyncEnabled(settings, true)
            db.dao.setConfig(SYNC_FOLDER_FILE_ID_KEY, "sync-folder")
            db.dao.setConfig(SYNC_DEVICE_FOLDER_FILE_ID_KEY, "device-folder")
            db.dao.setConfig(LAST_SYNCHRONIZED_KEY, 100L)
            // A device that has synced since the per-folder watermarks came (#4294): without them the first pass lists
            // every folder in full (#4299).
            db.dao.setConfig(PATCH_WATERMARKS_KEY, formatPatchWatermarks(mapOf("remote-folder" to 100L)))
            // Listed in full just now: no daily full listing is due (#4299 follow-up) for the folders the tests use.
            db.dao.setConfig(PATCH_FULL_LISTINGS_KEY, formatPatchWatermarks(
                listOf("remote-folder", "other-folder", "third-folder", "fourth-folder", "device-folder")
                    .associateWith { System.currentTimeMillis() }))

            // Build a genuine remote patch, then leave the local database without its row or upload log.
            val label = BookmarkEntities.Label(name = "missed patch")
            container.bookmarkDb.bookmarkDao().insert(label)
            adapter.patch = checkNotNull(createPatchForDatabase(db, env))
            container.bookmarkDb.bookmarkDao().delete(label)
            db.dao.clearLog()
            adapter.files = listOf(CloudFile("pending", "1.${db.version()}.sqlite3.gz", 1L, 200L, "remote-folder"))
            block(Fixture(cloud, adapter, db, container, documentSyncCalls, env, ::newCloud, { current = it }, settings))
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

    private suspend fun retryInterruptedSync(f: Fixture) {
        f.cloud.synchronize()
        assertEquals(emptyList(), f.container.bookmarkDb.bookmarkDao().allLabelsSortedByName())
        assertNull(f.db.dao.syncStatus("remote-device", 1L))
        f.adapter.failDownload = false
        f.adapter.corruptPatch = false

        f.cloud.synchronize()

        assertEquals(listOf("missed patch"), f.container.bookmarkDb.bookmarkDao().allLabelsSortedByName().map { it.name })
        assertEquals(listOf("pending", "pending"), f.adapter.downloads)
        assertEquals(1L, f.db.dao.lastPatchNum("remote-device"))
        assertTrue(checkNotNull(f.db.dao.getLong(LAST_SYNCHRONIZED_KEY)) > 200L)
    }

    @Test fun failedApplyDoesNotHideTheMissedPatchOnRetry() = withFixture { f ->
        f.adapter.corruptPatch = true
        retryInterruptedSync(f)
    }

    @Test fun failedDownloadDoesNotHideTheMissedPatchOnRetry() = withFixture { f ->
        f.adapter.failDownload = true
        retryInterruptedSync(f)
    }

    @Test fun retryDoesNotDownloadAlreadyLoadedPatches() = withFixture { f ->
        // Patch 1 has no individual status, but the folder's loadedCount is already 2.
        f.db.dao.addStatus(SyncStatus("remote-device", 2L, 1L, 200L))
        val version = f.db.version()
        f.adapter.files = listOf(
            CloudFile("old-1", "1.$version.sqlite3.gz", 1L, 200L, "remote-folder"),
            CloudFile("old-2", "2.$version.sqlite3.gz", 1L, 200L, "remote-folder"),
            CloudFile("pending", "3.$version.sqlite3.gz", 1L, 200L, "remote-folder"),
        )
        f.adapter.failDownload = true
        f.cloud.synchronize()
        f.adapter.failDownload = false
        f.cloud.synchronize()
        assertEquals(listOf("missed patch"), f.container.bookmarkDb.bookmarkDao().allLabelsSortedByName().map { it.name })
        assertEquals(listOf("pending", "pending"), f.adapter.downloads)
        assertEquals(listOf(2L, 3L), f.db.dao.allSyncStatus().map { it.patchNumber }.sorted())

        // Force the same listing again: a completed patch must not be downloaded or reapplied.
        f.db.dao.setConfig(LAST_SYNCHRONIZED_KEY, 100L)
        f.cloud.synchronize()
        assertEquals(listOf("pending", "pending"), f.adapter.downloads)
    }

    @Test fun distinctPatchesApplyInModificationOrderAndRecordTheirTimestamps() = withFixture { f ->
        val dao = f.container.bookmarkDb.bookmarkDao()
        val label = BookmarkEntities.Label(name = "first")
        f.db.dao.setConfig(LAST_PATCH_WRITTEN_KEY, 0L)
        dao.insert(label)
        f.db.localDb.useWriterConnectionMarked { it.exec("UPDATE LogEntry SET lastUpdated = 1000") }
        f.adapter.patches["first"] = checkNotNull(createPatchForDatabase(f.db, f.env, false))
        dao.update(label.copy(name = "second"))
        f.db.localDb.useWriterConnectionMarked { it.exec("UPDATE LogEntry SET lastUpdated = 1000") }
        f.adapter.patches["second"] = checkNotNull(createPatchForDatabase(f.db, f.env, false))
        dao.delete(label)
        f.db.dao.clearLog()
        val version = f.db.version()
        f.adapter.files = listOf(
            CloudFile("second", "2.$version.sqlite3.gz", 1L, 300L, "remote-folder"),
            CloudFile("first", "1.$version.sqlite3.gz", 1L, 200L, "remote-folder"),
        )
        f.cloud.synchronize()
        assertEquals(listOf("first"), dao.allLabelsSortedByName().map { it.name })
        assertEquals(200L, f.db.dao.syncStatus("remote-device", 1L)?.appliedDate)
        assertEquals(300L, f.db.dao.syncStatus("remote-device", 2L)?.appliedDate)
    }

    /**
     * #4294: one device's patches 1..7 carry later server times than 8..12 (a WebDAV server reports the modification
     * time, which a restore or copy on the server can change). Every number is there, so the sync must apply them all
     * instead of failing with a gap because the earliest listed patch is not number 1.
     */
    @Test fun patchesWithTimestampsOutOfNumberOrderAllApply() = withFixture { f ->
        val version = f.db.version()
        f.adapter.files = (1L..12L).map { n ->
            CloudFile("p$n", "$n.$version.sqlite3.gz", 1L, if (n <= 7L) 1000L + n else 200L + n, "remote-folder")
        }
        f.cloud.synchronize()

        assertEquals((1L..12L).toList(), f.db.dao.allSyncStatus().map { it.patchNumber }.sorted())
        assertEquals(12L, f.db.dao.lastPatchNum("remote-device"))
        assertEquals((1L..12L).map { "p$it" }.toSet(), f.adapter.downloads.toSet())
        assertEquals(12, f.adapter.downloads.size)
        assertEquals(1007L, f.db.dao.syncStatus("remote-device", 7L)?.appliedDate, "each status keeps its own file time")
    }

    /**
     * #4294 follow-up (maintainer decision Q39 a): a real gap (patch 3 missing) holds back every downloaded patch, also
     * patches 1 and 2 before it: a patch applied while a device is held may reference a row of a held patch, and the
     * foreign key clean-up would drop it for good. Nothing is downloaded; the gap is published for the sync settings.
     * The watermark still moves (it is the "Last updated" time of the sync settings and the base of the desktop's exit
     * check): the held device is remembered instead, and its folder is listed in full on the next pass.
     */
    @Test fun gapHoldsBackEveryPatch() = withFixture { f ->
        val version = f.db.version()
        f.adapter.files = listOf(1L, 2L, 4L).map { n -> CloudFile("p$n", "$n.$version.sqlite3.gz", 1L, 200L + n, "remote-folder") }
        f.cloud.synchronize()

        assertEquals(emptyList(), f.adapter.downloads.sorted(), "nothing is downloaded while a device is held")
        assertEquals(emptyList(), f.db.dao.allSyncStatus().map { it.patchNumber })
        assertTrue(checkNotNull(f.db.dao.getLong(LAST_SYNCHRONIZED_KEY)) > 200L, "the watermark moves although a device is held back")
        assertEquals("remote-device", f.db.dao.getString(PATCH_GAP_DEVICES_KEY), "the held device is remembered")
        assertEquals(
            mapOf(SyncableDatabaseDefinition.BOOKMARKS to listOf(PatchGap("remote-device", 2L, listOf(3L)))),
            f.cloud.patchGaps.value,
        )
    }

    /**
     * #4294: patches 1..3 are loaded; patch 5 is listed, but patch 4's time is below the watermark, so the incremental
     * listing hides it. The gap makes the sync list everything again, and both apply instead of 4 being skipped.
     */
    @Test fun patchHiddenByTheWatermarkIsFoundByTheFullListingRetry() = withFixture { f ->
        f.db.dao.addStatus(SyncStatus("remote-device", 3L, 1L, 90L))
        val version = f.db.version()
        f.adapter.files = listOf(
            CloudFile("p4", "4.$version.sqlite3.gz", 1L, 50L, "remote-folder"),
            CloudFile("p5", "5.$version.sqlite3.gz", 1L, 200L, "remote-folder"),
        )
        val errors = errorsDuring { f.cloud.synchronize(allowInteraction = true) }
        assertEquals(emptyList(), errors, "a gap the full listing closes is not reported")
        assertEquals(emptyMap(), f.cloud.patchGaps.value)

        assertEquals(listOf(3L, 4L, 5L), f.db.dao.allSyncStatus().map { it.patchNumber }.sorted())
        assertEquals(listOf("p4", "p5"), f.adapter.downloads.sorted())
        assertTrue(checkNotNull(f.db.dao.getLong(LAST_SYNCHRONIZED_KEY)) > 200L)
    }

    /**
     * #4294 follow-up (Q39 a): a leading gap of one device (its patch 1 is missing) holds back every device: the other
     * device's patch waits too. No folder's watermark moves during the hold; a second pass lists the held folder in full
     * and the other one from its unchanged watermark, and still applies nothing.
     */
    @Test fun gapInOneDeviceHoldsBackEveryDevice() = withFixture { f ->
        val version = f.db.version()
        f.adapter.folders += CloudFile("other-folder", "other-device", 0L, 1L, "sync-folder")
        f.adapter.files = listOf(
            CloudFile("remote-1", "1.$version.sqlite3.gz", 1L, 200L, "remote-folder"),
            CloudFile("other-2", "2.$version.sqlite3.gz", 1L, 150L, "other-folder"),
        )
        f.cloud.synchronize()

        assertEquals(emptyList(), f.container.bookmarkDb.bookmarkDao().allLabelsSortedByName().map { it.name }, "the other device's patch waits too")
        assertEquals(emptyList(), f.adapter.downloads.toList())
        assertEquals(emptyList(), f.db.dao.allSyncStatus().map { it.sourceDevice to it.patchNumber })
        assertNull(f.db.dao.lastPatchNum("other-device"), "the held device's sequence must not move")
        val watermark = checkNotNull(f.db.dao.getLong(LAST_SYNCHRONIZED_KEY))
        assertTrue(watermark > 200L, "the watermark moves")
        assertEquals(listOf(PatchGap("other-device", 0L, listOf(1L))), f.cloud.patchGaps.value[SyncableDatabaseDefinition.BOOKMARKS])

        f.adapter.listings.clear()
        f.cloud.synchronize()
        assertEquals(emptyList(), f.adapter.downloads.toList(), "everything stays held")
        assertEquals(listOf(PatchGap("other-device", 0L, listOf(1L))), f.cloud.patchGaps.value[SyncableDatabaseDefinition.BOOKMARKS])
        // Only the held device's folder is listed in full; the other one from its own watermark, which no pass moved
        // during the hold.
        assertEquals(setOf(setOf("remote-folder") to 100L, setOf("other-folder") to null), f.adapter.listings.toSet())
    }

    /** The held device's missing patch arrives: the gap closes by itself, everything applies and the watermark moves. */
    @Test fun gapClosesWhenTheMissingPatchArrives() = withFixture { f ->
        val version = f.db.version()
        f.adapter.files = listOf(1L, 3L).map { n -> CloudFile("p$n", "$n.$version.sqlite3.gz", 1L, 200L + n, "remote-folder") }
        f.cloud.synchronize()
        assertEquals(emptyList(), f.db.dao.allSyncStatus().map { it.patchNumber })

        f.adapter.files += CloudFile("p2", "2.$version.sqlite3.gz", 1L, 210L, "remote-folder")
        f.cloud.synchronize()

        assertEquals(listOf(1L, 2L, 3L), f.db.dao.allSyncStatus().map { it.patchNumber }.sorted())
        assertEquals(emptyMap(), f.cloud.patchGaps.value)
        assertTrue(checkNotNull(f.db.dao.getLong(LAST_SYNCHRONIZED_KEY)) > 200L)
    }

    private val heldFolder = CloudFile("other-folder", "other-device", 0L, 1L, "sync-folder")

    /**
     * Q39 a: device "other" is held (its patch 1 is missing). Meanwhile "remote" uploads its patch 1, with a file time
     * that the pass during the hold lists incrementally; that pass applies nothing and moves the watermark past it. When
     * the gap closes, the remote patch must still be found and applied, although an incremental listing from the moved
     * watermark no longer shows it.
     */
    private suspend fun nonHeldPatchUploadedDuringAHold(f: Fixture, restartDuringTheHold: Boolean, endHold: suspend (CloudSync) -> Unit) {
        val version = f.db.version()
        f.adapter.folders += heldFolder
        f.adapter.files = listOf(CloudFile("other-2", "2.$version.sqlite3.gz", 1L, 150L, "other-folder"))
        f.cloud.synchronize()
        assertEquals("other-device", f.db.dao.getString(PATCH_GAP_DEVICES_KEY), "sanity: held")
        val cloud = if (restartDuringTheHold) f.restart() else f.cloud

        val uploadedAt = System.currentTimeMillis()
        f.adapter.files += CloudFile("remote-1", "1.$version.sqlite3.gz", 1L, uploadedAt, "remote-folder")
        Thread.sleep(5)
        f.adapter.listings.clear()
        cloud.synchronize()
        assertTrue(f.adapter.listings.any { "remote-folder" in it.first && (it.second ?: 0L) <= uploadedAt }, "sanity: this pass listed the remote patch: ${f.adapter.listings}")
        assertEquals(emptyList(), f.adapter.downloads.toList(), "sanity: still held")
        assertTrue(checkNotNull(f.db.dao.getLong(LAST_SYNCHRONIZED_KEY)) > uploadedAt, "sanity: the watermark moved past the remote patch")

        endHold(cloud)

        assertEquals(1L, f.db.dao.lastPatchNum("remote-device"), "the remote patch applies when the hold ends")
        assertEquals(emptyMap(), cloud.patchGaps.value)
        assertTrue(f.db.dao.getString(PATCH_GAP_DEVICES_KEY).isNullOrEmpty())
    }

    private suspend fun Fixture.closeHeldGap(cloud: CloudSync) {
        adapter.files += CloudFile("other-1", "1.${db.version()}.sqlite3.gz", 1L, System.currentTimeMillis(), "other-folder")
        cloud.synchronize()
        assertEquals(2L, db.dao.lastPatchNum("other-device"))
    }

    @Test fun nonHeldPatchUploadedDuringAHoldAppliesWhenTheGapCloses() = withFixture { f ->
        nonHeldPatchUploadedDuringAHold(f, restartDuringTheHold = false) { f.closeHeldGap(it) }
    }

    @Test fun nonHeldPatchUploadedDuringAHoldAppliesAfterASkip() = withFixture { f ->
        nonHeldPatchUploadedDuringAHold(f, restartDuringTheHold = false) { cloud ->
            assertEquals(SkipGapResult.SKIPPED, cloud.skipPatchGaps(SyncableDatabaseDefinition.BOOKMARKS, cloud.patchGaps.value.getValue(SyncableDatabaseDefinition.BOOKMARKS)))
            assertEquals(2L, f.db.dao.lastPatchNum("other-device"))
        }
    }

    @Test fun nonHeldPatchUploadedDuringAHoldAppliesAfterARestart() = withFixture { f ->
        nonHeldPatchUploadedDuringAHold(f, restartDuringTheHold = true) { f.closeHeldGap(it) }
    }

    /**
     * Q39 a, full-listing variant: the non-held device's patch carries a file time below every watermark (a server
     * restore) and is uploaded during the hold. No incremental listing ever shows it, and its device uploads nothing
     * more: the pass that ends the hold must list every folder in full.
     */
    @Test fun nonHeldPatchWithAnOldTimeUploadedDuringAHoldAppliesWhenTheGapCloses() = withFixture { f ->
        val version = f.db.version()
        f.adapter.folders += heldFolder
        f.adapter.files = listOf(CloudFile("other-2", "2.$version.sqlite3.gz", 1L, 150L, "other-folder"))
        f.cloud.synchronize()
        f.adapter.files += CloudFile("remote-1", "1.$version.sqlite3.gz", 1L, 50L, "remote-folder")
        f.cloud.synchronize()

        f.closeHeldGap(f.cloud)

        assertEquals(1L, f.db.dao.lastPatchNum("remote-device"))
        // After the hold, listings are incremental again.
        f.adapter.listings.clear()
        f.cloud.synchronize()
        val watermark = checkNotNull(f.db.dao.getLong(LAST_SYNCHRONIZED_KEY))
        assertTrue(f.adapter.listings.all { it.second != null && it.second!! > 0L && it.second!! <= watermark }, "${f.adapter.listings}")
    }

    /**
     * Q39 a, three devices: B creates a label in its patch 8, held on this device because B's patch 7 is missing. C got
     * B8 and links a bookmark to that label in its patch 5. If C5 applied during the hold, the foreign key clean-up
     * would drop the link and take its log entry over, so it would never come back when B8 applies. Every device is
     * held until the gap closes ([closeGap]), so C5 applies after B8 and the link survives.
     */
    private suspend fun childOfAHeldParentSurvives(f: Fixture, closeGap: suspend (Fixture) -> Unit) {
        val dao = f.container.bookmarkDb.bookmarkDao()
        f.adapter.folders = listOf(
            CloudFile("b-folder", "device-B", 0L, 1L, "sync-folder"),
            CloudFile("c-folder", "device-C", 0L, 1L, "sync-folder"),
        )
        f.db.dao.addStatus(SyncStatus("device-B", 6L, 1L, 90L))
        f.db.dao.addStatus(SyncStatus("device-C", 4L, 1L, 90L))
        f.db.dao.clearLog()
        val other = BookmarkEntities.Label(name = "b7 label")
        dao.insert(other)
        f.adapter.patches["b7"] = remotePatch(f, f.db, 900L, device = "device-B")
        f.db.dao.clearLog()
        val label = BookmarkEntities.Label(name = "b8 parent")
        dao.insert(label)
        f.adapter.patches["b8"] = remotePatch(f, f.db, 1000L, device = "device-B")
        f.db.dao.clearLog()
        val bookmark = BookmarkEntities.BibleBookmarkWithNotes(
            org.crosswire.jsword.passage.VerseRangeFactory.fromString(
                org.crosswire.jsword.versification.system.Versifications.instance().getVersification("KJV"), "Ps.33.7",
            ), null, true, null,
        )
        dao.insert(bookmark.bookmarkEntity)
        dao.insert(BookmarkEntities.BibleBookmarkToLabel(bookmark.id, label.id))
        f.adapter.patches["c5"] = remotePatch(f, f.db, 2000L, device = "device-C")
        dao.delete(bookmark)
        dao.delete(label)
        dao.delete(other)
        f.db.dao.clearLog()
        val version = f.db.version()
        f.adapter.files = listOf(
            CloudFile("b8", "8.$version.sqlite3.gz", 1L, 300L, "b-folder"),
            CloudFile("c5", "5.$version.sqlite3.gz", 1L, 400L, "c-folder"),
        )
        f.cloud.synchronize()
        assertEquals(listOf(PatchGap("device-B", 6L, listOf(7L))), f.cloud.patchGaps.value[SyncableDatabaseDefinition.BOOKMARKS], "sanity: B is held")

        closeGap(f)

        assertEquals(emptyMap(), f.cloud.patchGaps.value)
        assertEquals(8L, f.db.dao.lastPatchNum("device-B"))
        assertEquals(5L, f.db.dao.lastPatchNum("device-C"))
        assertEquals(listOf(label.id), dao.labelsForBookmark(bookmark.id).map { it.id }, "C's link under B's held label must survive")
    }

    @Test fun childOfAHeldParentSurvivesWhenTheGapCloses() = withFixture { f ->
        childOfAHeldParentSurvives(f) {
            it.adapter.files += CloudFile("b7", "7.${it.db.version()}.sqlite3.gz", 1L, 250L, "b-folder")
            it.cloud.synchronize()
            assertEquals(listOf("b7 label", "b8 parent"), it.container.bookmarkDb.bookmarkDao().allLabelsSortedByName().map { l -> l.name })
        }
    }

    /** #4294 review: the missing patch reappears through a server restore, stamped later than C's patch. */
    @Test fun childOfAHeldParentSurvivesWhenTheGapClosesWithALateStampedPatch() = withFixture { f ->
        childOfAHeldParentSurvives(f) {
            it.adapter.files += CloudFile("b7", "7.${it.db.version()}.sqlite3.gz", 1L, 500L, "b-folder")
            it.cloud.synchronize()
        }
    }

    @Test fun childOfAHeldParentSurvivesASkip() = withFixture { f ->
        childOfAHeldParentSurvives(f) {
            assertEquals(SkipGapResult.SKIPPED, it.cloud.skipPatchGaps(SyncableDatabaseDefinition.BOOKMARKS, it.cloud.patchGaps.value.getValue(SyncableDatabaseDefinition.BOOKMARKS)))
            assertEquals(listOf("b8 parent"), it.container.bookmarkDb.bookmarkDao().allLabelsSortedByName().map { l -> l.name })
        }
    }

    private suspend fun errorsDuring(block: suspend () -> Unit): List<net.bible.android.control.event.UserMessage.ErrorNotification> {
        val messages = java.util.concurrent.CopyOnWriteArrayList<net.bible.android.control.event.UserMessage>()
        val subscription = net.bible.android.control.event.UserMessages.messages.subscribe { messages.add(it) }
        try { block() } finally { subscription.cancel() }
        return messages.filterIsInstance<net.bible.android.control.event.UserMessage.ErrorNotification>()
    }

    /**
     * #4294 follow-up: a gap that the full listing still shows is reported with its own message, naming the category,
     * instead of the generic sync error.
     */
    @Test fun persistentGapIsReportedWithItsCategory() = withFixture { f ->
        val version = f.db.version()
        f.adapter.files = listOf(1L, 3L).map { n -> CloudFile("p$n", "$n.$version.sqlite3.gz", 1L, 200L + n, "remote-folder") }
        val errors = errorsDuring { f.cloud.synchronize(allowInteraction = true) }

        val strings = StubCoreStrings()
        assertEquals(listOf(strings.syncPatchGap(strings.syncCategoryContents("BOOKMARKS"))), errors.map { it.text })
        assertEquals(false, errors.single().showReportButton, "a specific message, not a crash report")
        assertEquals(net.bible.android.control.activity.ActivityKind.SYNC, errors.single().kind)
    }

    /**
     * #4294 follow-up: nothing is skipped without the user's action, however often the sync runs. After
     * [CloudSync.skipPatchGaps] the skip is logged with the device folder and the missing numbers, the held patch is
     * applied, the device's sequence continues after the gap and its next patch applies normally.
     */
    @Test fun gapIsSkippedOnlyByTheUsersAction() = withFixture { f ->
        val version = f.db.version()
        f.adapter.files = listOf(1L, 2L, 4L).map { n -> CloudFile("p$n", "$n.$version.sqlite3.gz", 1L, 200L + n, "remote-folder") }
        repeat(3) { f.cloud.synchronize(allowInteraction = false) }
        assertTrue("p4" !in f.adapter.downloads, "no automatic skip")
        assertNull(f.db.dao.lastPatchNum("remote-device"))

        val logged = java.util.concurrent.CopyOnWriteArrayList<String>()
        net.bible.sharedcore.log.Log.sinkOverride = { _, _, msg, _ -> logged += msg }
        val shown = f.cloud.patchGaps.value.getValue(SyncableDatabaseDefinition.BOOKMARKS)
        val skipped = try { f.cloud.skipPatchGaps(SyncableDatabaseDefinition.BOOKMARKS, shown) } finally { net.bible.sharedcore.log.Log.sinkOverride = null }

        assertEquals(SkipGapResult.SKIPPED, skipped)
        assertTrue(logged.any { "skipped" in it && "remote-device" in it && "[3]" in it }, "the skip must be logged: $logged")
        assertEquals(listOf(1L, 2L, 4L), f.db.dao.allSyncStatus().map { it.patchNumber }.sorted())
        assertEquals(4L, f.db.dao.lastPatchNum("remote-device"))
        assertEquals(emptyMap(), f.cloud.patchGaps.value)
        assertTrue(checkNotNull(f.db.dao.getLong(LAST_SYNCHRONIZED_KEY)) > 200L, "nothing held back: the watermark moves again")

        f.adapter.files += CloudFile("p5", "5.$version.sqlite3.gz", 1L, Long.MAX_VALUE / 2, "remote-folder")
        f.cloud.synchronize()
        assertEquals(5L, f.db.dao.lastPatchNum("remote-device"))
        assertEquals(SkipGapResult.GAP_CHANGED, f.cloud.skipPatchGaps(SyncableDatabaseDefinition.BOOKMARKS, shown), "no gap left to skip")
    }

    /**
     * The skip covers only the numbers the user was shown: a hole that a pass found while the dialog was open (patch 5
     * missing, patch 6 uploaded) is held back again, though the published gap already names it. With a gap left nothing
     * applies (Q39 a), so nothing is skipped either: the whole gap is offered again.
     */
    @Test fun skipCoversOnlyTheConfirmedNumbers() = withFixture { f ->
        val version = f.db.version()
        f.adapter.files = listOf(1L, 2L, 4L).map { n -> CloudFile("p$n", "$n.$version.sqlite3.gz", 1L, 200L + n, "remote-folder") }
        f.cloud.synchronize()
        val shown = f.cloud.patchGaps.value.getValue(SyncableDatabaseDefinition.BOOKMARKS)
        f.adapter.files += CloudFile("p6", "6.$version.sqlite3.gz", 1L, 206L, "remote-folder")
        f.cloud.synchronize()
        assertEquals(listOf(PatchGap("remote-device", 2L, listOf(3L, 5L))), f.cloud.patchGaps.value[SyncableDatabaseDefinition.BOOKMARKS])

        val (_, logged) = logsDuring { assertEquals(SkipGapResult.GAP_CHANGED, f.cloud.skipPatchGaps(SyncableDatabaseDefinition.BOOKMARKS, shown), "nothing was skipped") }

        assertEquals(emptyList(), f.db.dao.allSyncStatus().map { it.patchNumber }.sorted())
        assertEquals(listOf(PatchGap("remote-device", 2L, listOf(3L, 5L))), f.cloud.patchGaps.value[SyncableDatabaseDefinition.BOOKMARKS])
        assertEquals("remote-device", f.db.dao.getString(PATCH_GAP_DEVICES_KEY))
        assertTrue(logged.none { "skipped at the user's request" in it }, "no skip took effect: $logged")

        // The user skips the whole gap now offered: everything after it applies.
        assertEquals(SkipGapResult.SKIPPED, f.cloud.skipPatchGaps(SyncableDatabaseDefinition.BOOKMARKS, f.cloud.patchGaps.value.getValue(SyncableDatabaseDefinition.BOOKMARKS)))
        assertEquals(listOf(1L, 2L, 4L, 6L), f.db.dao.allSyncStatus().map { it.patchNumber }.sorted())
        assertEquals(emptyMap(), f.cloud.patchGaps.value)
    }

    /** A failed apply during the skip logs no skip: the log only claims a skip that took effect. */
    @Test fun failedSkipLogsNoSkip() = withFixture { f ->
        val version = f.db.version()
        f.adapter.files = listOf(1L, 3L).map { n -> CloudFile("p$n", "$n.$version.sqlite3.gz", 1L, 200L + n, "remote-folder") }
        f.cloud.synchronize()
        val shown = f.cloud.patchGaps.value.getValue(SyncableDatabaseDefinition.BOOKMARKS)
        f.adapter.failDownload = true
        val logged = java.util.concurrent.CopyOnWriteArrayList<String>()
        net.bible.sharedcore.log.Log.sinkOverride = { _, _, msg, _ -> logged += msg }
        val errors = try {
            errorsDuring { assertEquals(SkipGapResult.FAILED, f.cloud.skipPatchGaps(SyncableDatabaseDefinition.BOOKMARKS, shown)) }
        } finally { net.bible.sharedcore.log.Log.sinkOverride = null }
        assertTrue(logged.none { "skipped at the user's request" in it }, "$logged")
        assertEquals(1, errors.size, "the failure is reported")
        assertNull(f.db.dao.lastPatchNum("remote-device"))
        assertEquals(shown, f.cloud.patchGaps.value[SyncableDatabaseDefinition.BOOKMARKS], "the gap stays offered")
    }

    private fun Fixture.remoteFiles(vararg numbers: Long, version: Int, time: (Long) -> Long = { 200L + it }) =
        numbers.map { n -> CloudFile("p$n", "$n.$version.sqlite3.gz", 1L, time(n), "remote-folder") }

    private suspend fun <T> logsDuring(block: suspend () -> T): Pair<T, List<String>> {
        val logged = java.util.concurrent.CopyOnWriteArrayList<String>()
        net.bible.sharedcore.log.Log.sinkOverride = { _, _, msg, _ -> logged += msg }
        val result = try { block() } finally { net.bible.sharedcore.log.Log.sinkOverride = null }
        return result to logged
    }

    /**
     * #4294 review: a held device must not reset the watermark. It is the "Last updated" time the sync settings show
     * (1970 at 0) and the base of [CloudSync.hasChanges], so the desktop synced on every close while a gap persisted.
     */
    @Test fun gapPassKeepsTheLastUpdatedTimeAndReportsNoOwnChanges() = withFixture { f ->
        f.db.dao.setConfig(ID_ALIAS_RESEND_DONE_KEY, true)
        // The applied patch must really come from the other device (the fixture's patch carries this device's entries).
        val remoteLabel = BookmarkEntities.Label(name = "remote")
        f.container.bookmarkDb.bookmarkDao().insert(remoteLabel)
        f.adapter.patch = remotePatch(f, f.db, 70L)
        f.container.bookmarkDb.bookmarkDao().delete(remoteLabel)
        f.db.dao.clearLog()
        f.container.bookmarkDb.bookmarkDao().insert(BookmarkEntities.Label(name = "own, uploaded long ago"))
        f.db.localDb.useWriterConnectionMarked { it.exec("UPDATE LogEntry SET lastUpdated = 50") }
        f.db.dao.setConfig(LAST_PATCH_WRITTEN_KEY, 60L)
        assertFalse(f.cloud.hasChanges(), "sanity: the own edit was uploaded")
        f.adapter.files = f.remoteFiles(1L, 3L, version = f.db.version())

        f.cloud.synchronize()

        assertEquals(1, f.cloud.patchGaps.value.size, "sanity: a device is held back")
        assertTrue(checkNotNull(f.db.dao.getLong(LAST_SYNCHRONIZED_KEY)) > 200L, "Last updated shows this pass")
        assertFalse(f.cloud.hasChanges(), "a held device must not make every exit sync")
    }

    /**
     * #4294 review: patches 1..3 are loaded and the watermark is above 0; patch 5 is listed, patch 4 is missing for
     * real. The incremental gap makes the sync list that folder in full, which still shows the gap: the device is held
     * back. Patch 4 then appears with a file time BELOW the watermark (a restore): the held folder is listed in full,
     * so it is found and 4 and 5 apply.
     */
    @Test fun incrementalGapConfirmedByTheFullListingIsHeldUntilAnOldTimedPatchCloses() = withFixture { f ->
        f.db.dao.addStatus(SyncStatus("remote-device", 3L, 1L, 90L))
        val version = f.db.version()
        f.adapter.files = f.remoteFiles(5L, version = version)
        f.cloud.synchronize()

        assertEquals(listOf(PatchGap("remote-device", 3L, listOf(4L))), f.cloud.patchGaps.value[SyncableDatabaseDefinition.BOOKMARKS])
        assertEquals(listOf(setOf("remote-folder") to 100L, setOf("remote-folder") to null), f.adapter.listings.toList(), "incremental, then in full")
        assertTrue(f.adapter.downloads.isEmpty())
        assertTrue(checkNotNull(f.db.dao.getLong(LAST_SYNCHRONIZED_KEY)) > 200L)

        f.adapter.files += f.remoteFiles(4L, version = version, time = { 50L })
        f.cloud.synchronize()

        assertEquals(listOf(3L, 4L, 5L), f.db.dao.allSyncStatus().map { it.patchNumber }.sorted())
        assertEquals(emptyMap(), f.cloud.patchGaps.value)
        assertTrue(f.db.dao.getString(PATCH_GAP_DEVICES_KEY).isNullOrEmpty(), "nothing held any more")
    }

    /** The held device is stored: after a restart its held patches are still found although the watermark moved. */
    @Test fun heldDeviceSurvivesARestart() = withFixture { f ->
        val version = f.db.version()
        f.adapter.files = f.remoteFiles(1L, 3L, version = version)
        f.cloud.synchronize()

        val restarted = f.restart()
        restarted.synchronize()
        assertEquals(listOf(PatchGap("remote-device", 1L, listOf(2L))), restarted.patchGaps.value[SyncableDatabaseDefinition.BOOKMARKS])

        f.adapter.files += f.remoteFiles(2L, version = version, time = { 150L })
        restarted.synchronize()
        assertEquals(listOf(1L, 2L, 3L), f.db.dao.allSyncStatus().map { it.patchNumber }.sorted())
        assertEquals(emptyMap(), restarted.patchGaps.value)
    }

    /**
     * #4294 review: a listing that misses the held device's folder (a server hiccup) must not forget it. Otherwise the
     * moved watermark hides its held patches (their file times are old) for as long as that device uploads nothing.
     */
    @Test fun heldDeviceStaysHeldWhenItsFolderIsMissingFromAListing() = withFixture { f ->
        val version = f.db.version()
        f.adapter.files = f.remoteFiles(1L, 3L, version = version)
        f.cloud.synchronize()
        val folders = f.adapter.folders

        f.adapter.folders = listOf(CloudFile("other-folder", "other-device", 0L, 1L, "sync-folder"))
        f.cloud.synchronize()
        assertEquals("remote-device", f.db.dao.getString(PATCH_GAP_DEVICES_KEY), "not listed: still held")
        f.adapter.folders = emptyList()
        f.cloud.synchronize()
        assertEquals("remote-device", f.db.dao.getString(PATCH_GAP_DEVICES_KEY), "no folders listed: still held")
        assertEquals(listOf(PatchGap("remote-device", 0L, emptyList())), f.cloud.patchGaps.value[SyncableDatabaseDefinition.BOOKMARKS], "still offered")

        f.adapter.folders = folders
        f.adapter.files += f.remoteFiles(2L, version = version, time = { 150L })
        f.cloud.synchronize()
        assertEquals(listOf(1L, 2L, 3L), f.db.dao.allSyncStatus().map { it.patchNumber }.sorted())
        assertTrue(f.db.dao.getString(PATCH_GAP_DEVICES_KEY).isNullOrEmpty())
    }

    /**
     * Q39 a: a held device whose folder is gone for good (the user deleted an old device's folder on the server) must not
     * hold every other device silently forever. It stays offered as a gap without numbers; skipping it releases it, and
     * the pass that does so lists every folder in full and applies the other device's waiting patch.
     */
    @Test fun heldDeviceWhoseFolderIsGoneCanBeSkipped() = withFixture { f ->
        val version = f.db.version()
        f.adapter.folders += heldFolder
        f.adapter.files = listOf(CloudFile("other-2", "2.$version.sqlite3.gz", 1L, 150L, "other-folder"))
        f.cloud.synchronize()
        f.adapter.folders = f.adapter.folders.filter { it.id != "other-folder" }
        f.adapter.files = f.remoteFiles(1L, version = version, time = { 50L })
        f.cloud.synchronize()
        val shown = f.cloud.patchGaps.value.getValue(SyncableDatabaseDefinition.BOOKMARKS)
        assertEquals(listOf(PatchGap("other-device", 0L, emptyList())), shown)
        assertNull(f.db.dao.lastPatchNum("remote-device"), "still held")

        assertEquals(SkipGapResult.SKIPPED, f.cloud.skipPatchGaps(SyncableDatabaseDefinition.BOOKMARKS, shown))

        assertEquals(1L, f.db.dao.lastPatchNum("remote-device"))
        assertEquals(emptyMap(), f.cloud.patchGaps.value)
        assertTrue(f.db.dao.getString(PATCH_GAP_DEVICES_KEY).isNullOrEmpty())
    }

    /** #4294 review: after a skip and a restart the gap is not offered again and nothing is applied a second time. */
    @Test fun restartAfterASkipNeitherOffersTheGapAgainNorReapplies() = withFixture { f ->
        f.adapter.files = f.remoteFiles(1L, 2L, 4L, version = f.db.version())
        f.cloud.synchronize()
        assertEquals(SkipGapResult.SKIPPED, f.cloud.skipPatchGaps(SyncableDatabaseDefinition.BOOKMARKS, f.cloud.patchGaps.value.getValue(SyncableDatabaseDefinition.BOOKMARKS)))
        val downloads = f.adapter.downloads.toList()

        val restarted = f.restart()
        restarted.synchronize()

        assertEquals(emptyMap(), restarted.patchGaps.value)
        assertEquals(downloads, f.adapter.downloads.toList(), "nothing downloaded or applied again")
        assertEquals(listOf(1L, 2L, 4L), f.db.dao.allSyncStatus().map { it.patchNumber }.sorted())
    }

    /** A skipped patch that turns up later is not applied (its device went on after it), but it leaves a log line. */
    @Test fun skippedPatchThatTurnsUpLaterIsLoggedAndNotApplied() = withFixture { f ->
        val version = f.db.version()
        f.adapter.files = f.remoteFiles(1L, 3L, version = version)
        f.cloud.synchronize()
        assertEquals(SkipGapResult.SKIPPED, f.cloud.skipPatchGaps(SyncableDatabaseDefinition.BOOKMARKS, f.cloud.patchGaps.value.getValue(SyncableDatabaseDefinition.BOOKMARKS)))

        f.adapter.files += f.remoteFiles(2L, version = version, time = { Long.MAX_VALUE / 2 })
        val (_, logged) = logsDuring { f.cloud.synchronize() }

        assertTrue(logged.any { "remote-device" in it && "patch 2" in it && "skipped" in it }, "$logged")
        assertTrue("p2" !in f.adapter.downloads)
        assertEquals(listOf(1L, 3L), f.db.dao.allSyncStatus().map { it.patchNumber }.sorted())
    }

    /**
     * #4294 review: a pass with a held device and a real error shows both. The gap message used to win as the pass's one
     * specific message, hiding the error, and made every pass count as failed.
     */
    @Test fun gapAndAGenericErrorOfTheSamePassAreBothReported() = withFixture { f ->
        f.db.dao.setConfig(ID_ALIAS_RESEND_DONE_KEY, true)
        f.db.dao.setConfig(LAST_PATCH_WRITTEN_KEY, 0L)
        f.container.bookmarkDb.bookmarkDao().insert(BookmarkEntities.Label(name = "own, upload fails"))
        f.adapter.files = f.remoteFiles(1L, 3L, version = f.db.version())

        val errors = errorsDuring { f.cloud.synchronize(allowInteraction = true) }

        val strings = StubCoreStrings()
        assertEquals(setOf(strings.syncError, strings.syncPatchGap(strings.syncCategoryContents("BOOKMARKS"))), errors.map { it.text }.toSet())
        assertEquals(2, errors.size)
    }

    /** A patch from a newer app version met during a skip gives the "update the app" message and disables, as a pass does. */
    @Test fun skipMeetingANewerPatchAsksForAnAppUpdate() = withFixture { f ->
        val version = f.db.version()
        f.adapter.files = f.remoteFiles(1L, 3L, version = version)
        f.cloud.synchronize()
        val shown = f.cloud.patchGaps.value.getValue(SyncableDatabaseDefinition.BOOKMARKS)
        f.adapter.files += CloudFile("future", "4.${version + 1}.sqlite3.gz", 1L, 300L, "remote-folder")

        val errors = errorsDuring { assertEquals(SkipGapResult.FAILED, f.cloud.skipPatchGaps(SyncableDatabaseDefinition.BOOKMARKS, shown)) }

        val strings = StubCoreStrings()
        assertEquals(listOf("${strings.syncTooOldLead(strings.syncCategoryContents("BOOKMARKS"))} ${strings.syncTooOldDetail}"), errors.map { it.text })
        assertEquals(false, errors.single().showReportButton)
        assertEquals(version.toLong(), f.db.dao.getLong("disabledForVersion"))
    }

    /**
     * #4294 review: a skip that cannot run now (the category's sync was turned off meanwhile) is FAILED, not GAP_CHANGED:
     * the sync settings must not tell the user that the gap changed. Nothing is skipped.
     */
    @Test fun skipWithTheCategorySyncOffFailsWithoutClaimingTheGapChanged() = withFixture { f ->
        f.adapter.files = f.remoteFiles(1L, 3L, version = f.db.version())
        f.cloud.synchronize()
        val shown = f.cloud.patchGaps.value.getValue(SyncableDatabaseDefinition.BOOKMARKS)
        f.db.category.setSyncEnabled(DatabaseAppSettings({ f.container.settingsStore }, { true }), false)

        assertEquals(SkipGapResult.FAILED, f.cloud.skipPatchGaps(SyncableDatabaseDefinition.BOOKMARKS, shown))
        assertNull(f.db.dao.lastPatchNum("remote-device"))
    }

    /** A category whose folder ids went missing (it rejoins on the next pass) is not skipped and shows no crash report. */
    @Test fun skipWithoutFolderIdsDoesNothingQuietly() = withFixture { f ->
        f.adapter.files = f.remoteFiles(1L, 3L, version = f.db.version())
        f.cloud.synchronize()
        val shown = f.cloud.patchGaps.value.getValue(SyncableDatabaseDefinition.BOOKMARKS)
        f.db.dao.removeConfig(SYNC_DEVICE_FOLDER_FILE_ID_KEY)

        val errors = errorsDuring { assertEquals(SkipGapResult.FAILED, f.cloud.skipPatchGaps(SyncableDatabaseDefinition.BOOKMARKS, shown)) }

        assertEquals(emptyList(), errors)
        assertNull(f.db.dao.lastPatchNum("remote-device"))
    }

    /**
     * A sync asked for while a skip holds the sync lock waits for it and then runs, instead of returning at once as if a
     * pass had run.
     */
    @Test fun synchronizeDuringASkipRunsAPassAfterIt() = withFixture { f ->
        f.adapter.files = f.remoteFiles(1L, 3L, version = f.db.version())
        f.cloud.synchronize()
        val shown = f.cloud.patchGaps.value.getValue(SyncableDatabaseDefinition.BOOKMARKS)
        kotlinx.coroutines.coroutineScope {
            var during: kotlinx.coroutines.Deferred<Boolean>? = null
            val waiting = java.util.concurrent.CountDownLatch(1)
            net.bible.sharedcore.log.Log.sinkOverride = { _, _, msg, _ ->
                if ("waiting for it" in msg || "Already synchronizing" in msg) waiting.countDown()
            }
            try {
                f.adapter.onList = {
                    if (during == null) {
                        during = async(kotlinx.coroutines.Dispatchers.Default) { f.cloud.synchronize() }
                        assertTrue(waiting.await(10, java.util.concurrent.TimeUnit.SECONDS), "the second sync reached the lock")
                    }
                }
                f.adapter.listings.clear()
                assertEquals(SkipGapResult.SKIPPED, f.cloud.skipPatchGaps(SyncableDatabaseDefinition.BOOKMARKS, shown))
                f.adapter.onList = {}
                assertTrue(checkNotNull(during).await())
            } finally { net.bible.sharedcore.log.Log.sinkOverride = null }
            assertTrue(f.adapter.listings.size >= 2, "a pass ran after the skip: ${f.adapter.listings}")
        }
    }

    @Test fun patchSequenceSplitsAtItsFirstGap() {
        fun split(loaded: Long, pending: List<Long>, skipped: Set<Long> = emptySet()) =
            splitAtPatchGap("d", loaded, pending, skipped).let { it.applicable.toList() to it.gap }
        assertEquals(listOf(4L, 5L) to null, split(3, listOf(5, 4)))
        assertEquals(listOf(1L, 2L) to PatchGap("d", 2, listOf(3, 5)), split(0, listOf(2, 1, 4, 6)))
        assertEquals(emptyList<Long>() to PatchGap("d", 0, listOf(1)), split(0, listOf(2)))
        assertEquals(listOf(1L, 2L, 4L) to PatchGap("d", 4, listOf(5)), split(0, listOf(1, 2, 4, 6), skipped = setOf(3)))
        assertEquals(listOf(2L, 4L) to null, split(0, listOf(4, 2), skipped = setOf(1, 3)))
    }

    /**
     * #4294: one device's patch builds on its earlier ones. Patch 1 creates a label, patch 2 links a new bookmark to
     * it; patch 2 carries the earlier server time. Applied in time order, the link meets no label, is removed by the
     * foreign key clean-up and is lost for good, as its log entry is taken over. One device's patches apply in number
     * order.
     */
    @Test fun oneDevicesPatchesApplyInNumberOrderWhenTimesDisagree() = withFixture { f ->
        val dao = f.container.bookmarkDb.bookmarkDao()
        val label = BookmarkEntities.Label(name = "synced label")
        dao.insert(label)
        f.adapter.patches["label"] = remotePatch(f, f.db, 1000L)
        f.db.dao.clearLog()
        val bookmark = BookmarkEntities.BibleBookmarkWithNotes(
            org.crosswire.jsword.passage.VerseRangeFactory.fromString(
                org.crosswire.jsword.versification.system.Versifications.instance().getVersification("KJV"), "Ps.33.7",
            ), null, true, null,
        )
        dao.insert(bookmark.bookmarkEntity)
        dao.insert(BookmarkEntities.BibleBookmarkToLabel(bookmark.id, label.id))
        f.adapter.patches["link"] = remotePatch(f, f.db, 2000L)
        dao.delete(bookmark)
        dao.delete(label)
        f.db.dao.clearLog()
        val version = f.db.version()
        f.adapter.files = listOf(
            CloudFile("label", "1.$version.sqlite3.gz", 1L, 300L, "remote-folder"),
            CloudFile("link", "2.$version.sqlite3.gz", 1L, 200L, "remote-folder"),
        )
        f.cloud.synchronize()

        assertEquals(listOf(1L, 2L), f.db.dao.allSyncStatus().map { it.patchNumber }.sorted(), "sanity: both applied")
        assertEquals(listOf(label.id), dao.labelsForBookmark(bookmark.id).map { it.id }, "the link to the label must survive")
    }

    /**
     * Number order inside a device; between devices each patch goes by its effective time, the smallest time among
     * itself and its device's later patches (a patch was made before them; a copied file gets a later stamp). With equal
     * effective times the listing order decides.
     */
    @Test fun patchesApplyInNumberOrderByTheirEffectiveTimes() {
        data class P(val device: String, val number: Long, val time: Long)
        fun order(vararg listed: P) = patchesInApplyOrder(listed.toList(), device = { it.device }, number = { it.number }, time = { it.time })
        assertEquals(
            listOf(P("a", 1, 50), P("a", 2, 10), P("b", 7, 20), P("b", 8, 30), P("a", 3, 40)),
            order(P("a", 1, 50), P("a", 2, 10), P("b", 7, 20), P("a", 3, 40), P("b", 8, 30)),
        )
        // B7 reappeared with a late stamp (500); C5 (400) builds on B8 (300): B7 and B8 both go at 300.
        assertEquals(
            listOf(P("b", 7, 500), P("b", 8, 300), P("c", 5, 400)),
            order(P("c", 5, 400), P("b", 8, 300), P("b", 7, 500)),
        )
        // Ties keep the listing order.
        assertEquals(listOf(P("c", 1, 5), P("b", 1, 5)), order(P("c", 1, 5), P("b", 1, 5)))
    }

    private class LateHighlight(val bookmark: BookmarkEntities.BibleBookmarkWithNotes, val label: BookmarkEntities.Label)

    /**
     * Stages, as patch "late" (uploaded at 2000), a highlight with a note and a label that the other device made at
     * 500, while this device's last download started at 1000; the local database has neither the bookmark nor a log.
     */
    private suspend fun stageLateHighlightPatch(f: Fixture): LateHighlight {
        val dao = f.container.bookmarkDb.bookmarkDao()
        val label = BookmarkEntities.Label(name = "synced label")
        dao.insert(label)
        f.db.dao.setConfig(LAST_PATCH_WRITTEN_KEY, 0L)
        val bookmark = BookmarkEntities.BibleBookmarkWithNotes(
            org.crosswire.jsword.passage.VerseRangeFactory.fromString(
                org.crosswire.jsword.versification.system.Versifications.instance().getVersification("KJV"), "Ps.33.7",
            ), null, true, null,
        ).apply { notes = "synced note" }
        dao.insert(bookmark.bookmarkEntity)
        dao.insert(bookmark.noteEntity!!)
        dao.insert(BookmarkEntities.BibleBookmarkToLabel(bookmark.id, label.id))
        f.db.localDb.useWriterConnectionMarked { it.exec("UPDATE LogEntry SET lastUpdated = 500, sourceDevice = 'remote-device'") }
        @Suppress("UNCHECKED_CAST")
        val remote = (f.db as SyncableDatabaseAccessor<net.bible.android.database.SyncableRoomDatabase>).let {
            SyncableDatabaseAccessor(it.localDb, it.dbFactory, { error("unused") }, it.localDbPath, it.category, deviceId = "remote-device")
        }
        f.adapter.patches["late"] = checkNotNull(createPatchForDatabase(remote, f.env, false))
        dao.delete(bookmark)
        f.db.dao.clearLog()
        f.db.dao.setConfig(LAST_SYNCHRONIZED_KEY, 1000L)
        f.adapter.files = listOf(CloudFile("late", "1.${f.db.version()}.sqlite3.gz", 1L, 2000L, "remote-folder"))
        return LateHighlight(bookmark, label)
    }

    private suspend fun reportedDuring(block: suspend () -> Unit): List<net.bible.android.database.LogEntry> {
        val reported = java.util.concurrent.CopyOnWriteArrayList<net.bible.android.database.LogEntry>()
        val subscription = DatabaseContainer.bookmarksSynced.subscribe { reported.addAll(it) }
        try { block() } finally { subscription.cancel() }
        return reported
    }

    private fun assertHighlightReported(h: LateHighlight, reported: List<net.bible.android.database.LogEntry>) {
        assertEquals(
            setOf("BibleBookmark" to h.bookmark.id, "BibleBookmarkNotes" to h.bookmark.id, "BibleBookmarkToLabel" to h.bookmark.id),
            reported.filter { it.tableName != "Label" }.map { it.tableName to it.entityId1 }.toSet(),
            "every row the patch applied must be reported: $reported",
        )
        assertEquals(h.label.id, reported.single { it.tableName == "BibleBookmarkToLabel" }.entityId2)
    }

    /**
     * #4151: the other device edited before this device's last download started, but uploaded its patch only after
     * it (or its clock is behind). The patch is applied, so the open views must hear about every row it took over;
     * the author's edit time must not be compared with this device's watermark.
     */
    @Test fun appliedPatchIsReportedAlthoughItsEditsPredateTheWatermark() = withFixture { f ->
        val h = stageLateHighlightPatch(f)
        val reported = reportedDuring { f.cloud.synchronize() }
        val dao = f.container.bookmarkDb.bookmarkDao()
        assertEquals(h.bookmark.id, dao.bibleBookmarksByIds(listOf(h.bookmark.id)).single().id, "sanity: the patch was applied")
        assertHighlightReported(h, reported)

        // Applied again (a lost status), the patch changes nothing and reports nothing.
        f.db.dao.setConfig(LAST_SYNCHRONIZED_KEY, 1000L)
        f.db.localDb.useWriterConnectionMarked { it.exec("DELETE FROM SyncStatus") }
        assertEquals(emptyList(), reportedDuring { f.cloud.synchronize() })
    }

    /** A later patch fails: the committed earlier one is reported now, since its retry re-applies it as a no-op. */
    @Test fun committedPatchIsReportedAlthoughALaterPatchFails() = withFixture { f ->
        val h = stageLateHighlightPatch(f)
        val broken = "${f.env.tmpDir}/broken.sqlite3.gz".toPath()
        FileSystem.SYSTEM.write(broken) { writeUtf8("not a gzip patch") }
        f.adapter.patches["broken"] = broken
        f.adapter.files += CloudFile("broken", "2.${f.db.version()}.sqlite3.gz", 1L, 3000L, "remote-folder")
        val reported = reportedDuring { f.cloud.synchronize() }
        assertEquals(1, f.container.bookmarkDb.bookmarkDao().bibleBookmarksByIds(listOf(h.bookmark.id)).size, "sanity: patch 1 committed")
        assertNull(f.db.dao.syncStatus("remote-device", 2L), "sanity: patch 2 failed")
        assertHighlightReported(h, reported)
    }

    /** [db]'s rows as the other device would send them: every log entry stamped [at] by [device]. */
    private suspend fun remotePatch(f: Fixture, db: SyncableDatabaseAccessor<*>, at: Long, device: String = "remote-device"): Path {
        db.localDb.useWriterConnectionMarked { it.exec("UPDATE LogEntry SET lastUpdated = $at, sourceDevice = '$device'") }
        db.dao.setConfig(LAST_PATCH_WRITTEN_KEY, 0L)
        @Suppress("UNCHECKED_CAST")
        val remote = (db as SyncableDatabaseAccessor<net.bible.android.database.SyncableRoomDatabase>).let {
            SyncableDatabaseAccessor(it.localDb, it.dbFactory, { error("unused") }, it.localDbPath, it.category, deviceId = device)
        }
        return checkNotNull(createPatchForDatabase(remote, f.env, false))
    }

    /**
     * A device that missed many patches applies them in one sync: the listeners (an Android workspace switch rebuilds
     * every window) hear once per category, with the union of the rows and the last entry of a row named twice.
     */
    @Test fun patchesOfOneSyncAreReportedOnceWithTheLastEntryPerRow() = withFixture { f ->
        val dao = f.container.bookmarkDb.bookmarkDao()
        val first = BookmarkEntities.Label(name = "first")
        val other = BookmarkEntities.Label(name = "other")
        dao.insert(first)
        f.adapter.patches["p1"] = remotePatch(f, f.db, 1000L)
        dao.update(first.copy(name = "renamed"))
        dao.insert(other)
        f.adapter.patches["p2"] = remotePatch(f, f.db, 2000L)
        dao.delete(first)
        dao.delete(other)
        f.db.dao.clearLog()
        val version = f.db.version()
        f.adapter.files = listOf(
            CloudFile("p1", "1.$version.sqlite3.gz", 1L, 200L, "remote-folder"),
            CloudFile("p2", "2.$version.sqlite3.gz", 1L, 300L, "remote-folder"),
        )
        val calls = java.util.concurrent.CopyOnWriteArrayList<List<net.bible.android.database.LogEntry>>()
        val subscription = DatabaseContainer.bookmarksSynced.subscribe { calls.add(it) }
        try { f.cloud.synchronize() } finally { subscription.cancel() }

        assertEquals(listOf("other", "renamed"), dao.allLabelsSortedByName().map { it.name }, "sanity: both patches applied")
        assertEquals(1, calls.size, "one report per category and sync: $calls")
        val labels = calls.single().filter { it.tableName == "Label" }
        assertEquals(setOf(first.id, other.id), labels.map { it.entityId1 }.toSet())
        assertEquals(2, labels.size, "one entry per row: $labels")
        assertEquals(2000L, labels.single { it.entityId1 == first.id }.lastUpdated, "the later patch's entry wins")
    }

    /**
     * Patch 1 resets the selected reading plan, patch 2 restarts it. The selection check must see the final rows,
     * after all patches of the sync, or patch 1 alone clears the selection of a plan that is still there.
     */
    @Test fun readingPlanResetAndRestartInTwoPatchesKeepsTheSelection() = withFixture { f ->
        val settings = DatabaseAppSettings({ f.container.settingsStore }, { true })
        f.db.category.setSyncEnabled(settings, false)
        val rp = DatabaseContainer.databaseAccessorsByCategory.getValue(SyncableDatabaseDefinition.READINGPLANS)
        rp.category.setSyncEnabled(settings, true)
        rp.dao.setConfig(SYNC_FOLDER_FILE_ID_KEY, "sync-folder")
        rp.dao.setConfig(SYNC_DEVICE_FOLDER_FILE_ID_KEY, "device-folder")
        rp.dao.setConfig(LAST_SYNCHRONIZED_KEY, 100L)
        val dao = f.container.readingPlanDb.readingPlanDao()
        val original = net.bible.android.database.readingplan.ReadingPlanEntities.ReadingPlan(
            "plan", net.bible.android.database.DbDate(1_000_000_000L))
        dao.updatePlan(original)
        dao.deletePlanInfo("plan")
        f.adapter.patches["reset"] = remotePatch(f, rp, 1000L)
        val restarted = original.copy(planStartDate = net.bible.android.database.DbDate(2_000_000_000L),
            id = net.bible.android.database.IdType())
        dao.updatePlan(restarted)
        f.adapter.patches["restart"] = remotePatch(f, rp, 2000L)
        // Back to this device's state before the sync: the original plan, started and selected here.
        dao.deletePlanInfo("plan")
        dao.updatePlan(original)
        rp.dao.clearLog()
        val selection = net.bible.android.control.readingplan.CurrentReadingPlan(settings)
        selection.select("plan")
        val version = rp.version()
        f.adapter.files = listOf(
            CloudFile("reset", "1.$version.sqlite3.gz", 1L, 200L, "remote-folder"),
            CloudFile("restart", "2.$version.sqlite3.gz", 1L, 300L, "remote-folder"),
        )
        f.cloud.synchronize()

        assertEquals(restarted.id, dao.getPlan("plan")?.id, "sanity: reset and restart both applied")
        assertEquals("plan", selection.code)
    }

    /** [f]'s accessor whose schema factory runs [onOpen] with the 1-based number of the patch file being opened. */
    @Suppress("UNCHECKED_CAST")
    private fun accessorOpening(f: Fixture, onOpen: (Int) -> Unit): SyncableDatabaseAccessor<net.bible.android.database.SyncableRoomDatabase> {
        val it = f.db as SyncableDatabaseAccessor<net.bible.android.database.SyncableRoomDatabase>
        var opened = 0
        return SyncableDatabaseAccessor(
            it.localDb, { name -> onOpen(++opened); it.dbFactory(name) }, { error("unused") }, it.localDbPath, it.category,
            deviceId = it.deviceId,
        )
    }

    /** Two applicable patches with the labels "one" and "two"; the local database holds neither. */
    private suspend fun twoLabelPatches(f: Fixture): Pair<Path, Path> {
        val dao = f.container.bookmarkDb.bookmarkDao()
        val one = BookmarkEntities.Label(name = "one")
        val two = BookmarkEntities.Label(name = "two")
        dao.insert(one)
        val p1 = remotePatch(f, f.db, 1000L)
        dao.insert(two)
        val p2 = remotePatch(f, f.db, 2000L)
        dao.delete(one)
        dao.delete(two)
        f.db.dao.clearLog()
        return p1 to p2
    }

    /**
     * A sync cancelled after a committed patch (a database reset or restore under way) must not notify: listeners
     * start reads in their own scopes, on databases that are about to close.
     */
    @Test fun cancelledSyncDoesNotNotifyListeners() = withFixture { f ->
        val (p1, p2) = twoLabelPatches(f)
        lateinit var job: kotlinx.coroutines.Job
        val accessor = accessorOpening(f) { n ->
            if (n == 2) { job.cancel(); throw kotlinx.coroutines.CancellationException("restore") }
        }
        var notified: List<net.bible.android.database.LogEntry>? = null
        job = kotlinx.coroutines.CoroutineScope(kotlin.coroutines.coroutineContext).launch {
            try { applyPatchesForDatabase(accessor, f.env, p1, p2, onApplied = { notified = it }) }
            catch (_: kotlinx.coroutines.CancellationException) {}
        }
        job.join()
        assertTrue(f.container.bookmarkDb.bookmarkDao().allLabelsSortedByName().isNotEmpty(), "sanity: patch 1 committed")
        assertNull(notified, "a cancelled sync must not call the listeners")
    }

    /**
     * A timed-out cleanup statement throws a CancellationException although nothing is cancelled: the committed
     * patch must still be reported.
     */
    @Test fun timeoutCancellationAfterACommitStillReports() = withFixture { f ->
        val (p1, p2) = twoLabelPatches(f)
        val accessor = accessorOpening(f) { n ->
            if (n == 2) kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeout(1) { kotlinx.coroutines.awaitCancellation() } }
        }
        var notified: List<net.bible.android.database.LogEntry>? = null
        assertFailsWith<kotlinx.coroutines.TimeoutCancellationException> {
            applyPatchesForDatabase(accessor, f.env, p1, p2, onApplied = { notified = it })
        }
        assertEquals(1, notified?.size, "the committed patch is reported")
    }

    /** A cancelled job whose failure is not a CancellationException (a closing database) must not notify either. */
    @Test fun cancelledJobWithAnOrdinaryFailureDoesNotNotify() = withFixture { f ->
        val (p1, p2) = twoLabelPatches(f)
        lateinit var job: kotlinx.coroutines.Job
        val accessor = accessorOpening(f) { n -> if (n == 2) { job.cancel(); throw IOException("database closed") } }
        var notified: List<net.bible.android.database.LogEntry>? = null
        job = kotlinx.coroutines.CoroutineScope(kotlin.coroutines.coroutineContext).launch {
            try { applyPatchesForDatabase(accessor, f.env, p1, p2, onApplied = { notified = it }) } catch (_: IOException) {}
        }
        job.join()
        assertTrue(f.container.bookmarkDb.bookmarkDao().allLabelsSortedByName().isNotEmpty(), "sanity: patch 1 committed")
        assertNull(notified, "a cancelled sync must not call the listeners")
    }

    /** A failing patch still reports the committed one, and a failing listener is attached, not substituted. */
    @Test fun listenerFailureIsSuppressedUnderAPatchFailure() = withFixture { f ->
        val (p1, p2) = twoLabelPatches(f)
        val accessor = accessorOpening(f) { n -> if (n == 2) throw IOException("patch 2 broken") }
        val e = assertFailsWith<IOException> {
            applyPatchesForDatabase(accessor, f.env, p1, p2, onApplied = { throw IllegalStateException("listener") })
        }
        assertEquals("patch 2 broken", e.message)
        assertEquals(listOf("listener"), e.suppressed.map { it.message })
    }

    /** Without a patch failure the listener's own error surfaces ([CloudSync] catches it); the patches stay committed. */
    @Test fun listenerFailureAfterAllPatchesSurfacesWithPatchesCommitted() = withFixture { f ->
        val (p1, p2) = twoLabelPatches(f)
        val e = assertFailsWith<IllegalStateException> {
            applyPatchesForDatabase(f.db, f.env, p1, p2, onApplied = { throw IllegalStateException("listener") })
        }
        assertEquals("listener", e.message)
        assertEquals(listOf("one", "two"), f.container.bookmarkDb.bookmarkDao().allLabelsSortedByName().map { it.name })
    }

    @Test fun foregroundTransportFailureReportsOneSyncError() = withFixture { f ->
        val messages = java.util.concurrent.CopyOnWriteArrayList<net.bible.android.control.event.UserMessage>()
        val subscription = net.bible.android.control.event.UserMessages.messages.subscribe { messages.add(it) }
        try {
            f.adapter.onList = { throw IOException("connection refused") }
            f.cloud.synchronize(allowInteraction = true)
            val errors = messages.filterIsInstance<net.bible.android.control.event.UserMessage.ErrorNotification>()
            assertEquals(1, errors.size)
            assertEquals(false, errors.single().background)
            assertEquals(net.bible.android.control.activity.ActivityKind.SYNC, errors.single().kind)
        } finally { subscription.cancel() }
    }

    @Test fun interactiveAutomaticRunKeepsTransportFailureSilent() = withFixture { f ->
        val messages = java.util.concurrent.CopyOnWriteArrayList<net.bible.android.control.event.UserMessage>()
        val subscription = net.bible.android.control.event.UserMessages.messages.subscribe { messages.add(it) }
        try {
            f.adapter.onList = { throw IOException("connection refused") }
            f.cloud.synchronize(allowInteraction = true, backgroundErrors = true, reportTransportErrors = false)
            assertTrue(messages.filterIsInstance<net.bible.android.control.event.UserMessage.ErrorNotification>().isEmpty())
        } finally { subscription.cancel() }
    }

    @Test fun concurrentCategoryTransportFailuresProduceOneNotification() = withFixture { f ->
        val messages = java.util.concurrent.CopyOnWriteArrayList<net.bible.android.control.event.UserMessage>()
        val subscription = net.bible.android.control.event.UserMessages.messages.subscribe { messages.add(it) }
        try {
            val settings = DatabaseAppSettings({ f.container.settingsStore }, { true })
            val other = DatabaseContainer.databaseAccessorsByCategory.getValue(SyncableDatabaseDefinition.WORKSPACES)
            other.category.setSyncEnabled(settings, true)
            other.dao.setConfig(SYNC_FOLDER_FILE_ID_KEY, "sync-folder")
            other.dao.setConfig(SYNC_DEVICE_FOLDER_FILE_ID_KEY, "device-folder")
            other.dao.setConfig(LAST_SYNCHRONIZED_KEY, 100L)
            val attempts = java.util.concurrent.atomic.AtomicInteger()
            f.adapter.onList = { attempts.incrementAndGet(); throw IOException("connection refused") }
            f.cloud.synchronize(allowInteraction = true)
            assertTrue(attempts.get() >= 2, "both enabled categories must reach the failing listing")
            assertEquals(1, messages.filterIsInstance<net.bible.android.control.event.UserMessage.ErrorNotification>().size)
        } finally { subscription.cancel() }
    }

    @Test fun backgroundTransportFailureRemainsSilent() = withFixture { f ->
        val messages = java.util.concurrent.CopyOnWriteArrayList<net.bible.android.control.event.UserMessage>()
        val subscription = net.bible.android.control.event.UserMessages.messages.subscribe { messages.add(it) }
        try {
            f.adapter.onList = { throw IOException("connection refused") }
            f.cloud.synchronize(allowInteraction = false)
            assertTrue(messages.filterIsInstance<net.bible.android.control.event.UserMessage.ErrorNotification>().isEmpty())
        } finally { subscription.cancel() }
    }

    @Test fun failedListingKeepsTheMissedPatchVisibleOnRetry() = withFixture { f ->
        f.adapter.onList = { throw IOException("Interrupted listing") }
        f.cloud.synchronize()
        assertEquals(100L, f.db.dao.getLong(LAST_SYNCHRONIZED_KEY))
        f.adapter.onList = {}
        f.cloud.synchronize()
        assertEquals(listOf("missed patch"), f.container.bookmarkDb.bookmarkDao().allLabelsSortedByName().map { it.name })
        assertEquals(1L, f.db.dao.lastPatchNum("remote-device"))
    }

    @Test fun aPatchCreatedDuringListingRemainsVisibleOnTheNextSync() = withFixture { f ->
        f.adapter.files = emptyList()
        f.adapter.onList = {
            val createdAt = System.currentTimeMillis()
            f.adapter.files = listOf(CloudFile("pending", "1.1.sqlite3.gz", 1L, createdAt, "remote-folder"))
            // End the listing in a later millisecond: storing completion time would skip the new patch.
            val deadline = System.nanoTime() + 1_000_000_000L
            while (System.currentTimeMillis() <= createdAt && System.nanoTime() < deadline) Thread.sleep(1)
            check(System.currentTimeMillis() > createdAt) { "Clock did not advance during listing" }
        }
        f.cloud.synchronize()
        assertEquals(emptyList(), f.container.bookmarkDb.bookmarkDao().allLabelsSortedByName())
        f.adapter.onList = {}
        f.cloud.synchronize()
        assertEquals(listOf("missed patch"), f.container.bookmarkDb.bookmarkDao().allLabelsSortedByName().map { it.name })
        assertEquals(1L, f.db.dao.lastPatchNum("remote-device"))
    }

    @Test fun incompatiblePatchKeepsWatermarkForAnAppUpdate() = withFixture { f ->
        f.adapter.files = listOf(CloudFile("future", "1.${f.db.version() + 1}.sqlite3.gz", 1L, 200L, "remote-folder"))
        f.cloud.synchronize()
        assertEquals(100L, f.db.dao.getLong(LAST_SYNCHRONIZED_KEY))
        assertNull(f.db.dao.syncStatus("remote-device", 1L))
        assertTrue(f.adapter.downloads.isEmpty())
    }

    @Test fun emptyPatchListingAdvancesWatermark() = withFixture { f ->
        f.adapter.files = emptyList()
        f.cloud.synchronize()
        assertTrue(checkNotNull(f.db.dao.getLong(LAST_SYNCHRONIZED_KEY)) > 200L)
    }

    @Test fun emptyFolderListingAdvancesWatermark() = withFixture { f ->
        f.adapter.folders = emptyList()
        f.cloud.synchronize()
        assertTrue(checkNotNull(f.db.dao.getLong(LAST_SYNCHRONIZED_KEY)) > 200L)
    }

    @Test fun normalSynchronizeRunsTheDocumentStep() = withFixture { f ->
        f.cloud.synchronize()
        assertEquals(1, f.documentSyncCalls.get())
    }

    @Test fun synchronizeWithoutDocumentsSkipsTheDocumentStepButStillSyncsDatabases() = withFixture { f ->
        f.cloud.synchronize(includeDocuments = false)
        assertEquals(0, f.documentSyncCalls.get())
        assertEquals(listOf("missed patch"), f.container.bookmarkDb.bookmarkDao().allLabelsSortedByName().map { it.name })
    }

    // ---- #4294 rework: complete listings, a watermark per device folder, a safe hold ----

    private suspend fun Fixture.filesOf(folder: String, numbers: LongRange, time: (Long) -> Long) =
        numbers.map { n -> CloudFile("$folder-$n", "$n.${db.version()}.sqlite3.gz", 1L, time(n), folder) }

    /** Holds the category on [heldFolder]: its patch 2 is listed, its patch 1 is missing. */
    private suspend fun Fixture.holdOnOtherDevice() {
        adapter.folders += heldFolder
        adapter.files += CloudFile("other-folder-2", "2.${db.version()}.sqlite3.gz", 1L, 150L, "other-folder")
        cloud.synchronize()
        assertEquals("other-device", db.dao.getString(PATCH_GAP_DEVICES_KEY), "sanity: held")
    }

    /**
     * #4294 review (critical): Nextcloud returns at most 100 SEARCH results when no limit is sent, oldest first. A full
     * listing must therefore ask for no lower time bound (the adapters then list the folder completely), or the first
     * pass after a fetch join would apply patches 1-100 and lose the rest for good.
     */
    @Test fun fullListingOfAFreshJoinIsCompleteWithMoreThanAHundredPatches() = withFixture { f ->
        f.db.dao.removeConfig(LAST_SYNCHRONIZED_KEY)
        f.adapter.incrementalCap = 100
        f.adapter.files = f.filesOf("remote-folder", 1L..103L) { 200L + it }

        f.cloud.synchronize()

        assertEquals(103L, f.db.dao.lastPatchNum("remote-device"))
        assertTrue(f.adapter.listings.all { it.second == null }, "${f.adapter.listings}")
    }

    /** As above, for the pass that ends a hold: the non-held device uploaded 103 patches (old file times) meanwhile. */
    @Test fun holdEndingListingIsCompleteWithMoreThanAHundredPatches() = withFixture { f ->
        f.adapter.files = emptyList()
        f.holdOnOtherDevice()
        f.adapter.incrementalCap = 100
        f.adapter.files += f.filesOf("remote-folder", 1L..103L) { 50L }

        f.closeHeldGap(f.cloud)

        assertEquals(103L, f.db.dao.lastPatchNum("remote-device"))
    }

    /**
     * #4294 review: a folder left out of the folder list of the pass that ends a hold (file-tree stores deliver folders
     * late) must keep its patches uploaded during the hold. With one watermark for all folders they fell below it for
     * good; each folder's own watermark moves only when that folder is listed, so the next pass finds them.
     * This device's own folder is not listed in full when the hold ends. The fixture stores no folder owner (a join from
     * before #4298): the listed name decides, so the own folder carries this install's name.
     */
    @Test fun folderLeftOutOfTheHoldEndingPassKeepsItsPatches() = withFixture { f ->
        f.adapter.files = emptyList()
        val own = CloudFile("device-folder", f.cloud.syncDeviceName, 0L, 1L, "sync-folder")
        f.adapter.folders += own
        f.db.dao.setConfig(PATCH_WATERMARKS_KEY, formatPatchWatermarks(mapOf("remote-folder" to 100L, "device-folder" to 100L)))
        f.holdOnOtherDevice()
        f.adapter.files += CloudFile("remote-folder-1", "1.${f.db.version()}.sqlite3.gz", 1L, System.currentTimeMillis(), "remote-folder")
        Thread.sleep(5)
        f.cloud.synchronize()
        assertNull(f.db.dao.lastPatchNum("remote-device"), "sanity: still held")

        val allFolders = f.adapter.folders
        f.adapter.folders = allFolders.filter { it.id != "remote-folder" }
        f.adapter.listings.clear()
        f.closeHeldGap(f.cloud)
        assertTrue(f.adapter.listings.none { "device-folder" in it.first && it.second == null }, "own folder listed in full: ${f.adapter.listings}")
        assertNull(f.db.dao.lastPatchNum("remote-device"), "sanity: its folder was not listed")

        f.adapter.folders = allFolders
        f.cloud.synchronize()

        assertEquals(1L, f.db.dao.lastPatchNum("remote-device"))
    }

    /**
     * #4294 + #4298: the stored device folder of a copied database (a join from before #4298, the listed folder named
     * after another install) is that install's, not this one's: the pass that ends a hold lists it in full like any other.
     */
    @Test fun carriedFolderOfAnotherInstallIsListedInFullWhenTheHoldEnds() = withFixture { f ->
        f.adapter.files = emptyList()
        f.adapter.folders += CloudFile("device-folder", "original-install", 0L, 1L, "sync-folder")
        f.holdOnOtherDevice()
        f.adapter.listings.clear()
        f.closeHeldGap(f.cloud)
        assertTrue(f.adapter.listings.any { "device-folder" in it.first && it.second == null }, "carried folder listed in full: ${f.adapter.listings}")
    }

    /**
     * #4294 review: a skip pass whose folder list comes back empty (a server hiccup) must not release the held device
     * nor move any watermark: it never listed a folder. Nothing is skipped; the gap stays offered.
     */
    @Test fun skipPassWithAnEmptyFolderListSkipsNothing() = withFixture { f ->
        f.db.dao.addStatus(SyncStatus("own-device", 0L, 1L, 1L)) // the initial file's row, as after any join
        f.adapter.files = f.remoteFiles(1L, 3L, version = f.db.version())
        f.cloud.synchronize()
        val shown = f.cloud.patchGaps.value.getValue(SyncableDatabaseDefinition.BOOKMARKS)
        val lastUpdated = f.db.dao.getLong(LAST_SYNCHRONIZED_KEY)
        val folders = f.adapter.folders
        f.adapter.folders = emptyList()

        assertEquals(SkipGapResult.GAP_CHANGED, f.cloud.skipPatchGaps(SyncableDatabaseDefinition.BOOKMARKS, shown), "nothing was skipped")

        assertEquals("remote-device", f.db.dao.getString(PATCH_GAP_DEVICES_KEY), "still held")
        assertEquals(lastUpdated, f.db.dao.getLong(LAST_SYNCHRONIZED_KEY), "nothing committed")
        assertEquals(shown.map { it.deviceFolder }, f.cloud.patchGaps.value.getValue(SyncableDatabaseDefinition.BOOKMARKS).map { it.deviceFolder })
        f.adapter.folders = folders
        f.cloud.synchronize()
        assertEquals(shown, f.cloud.patchGaps.value[SyncableDatabaseDefinition.BOOKMARKS], "the gap is still there")
        assertEquals(SkipGapResult.SKIPPED, f.cloud.skipPatchGaps(SyncableDatabaseDefinition.BOOKMARKS, shown))
        assertEquals(3L, f.db.dao.lastPatchNum("remote-device"))
    }

    /**
     * #4294 review: the user confirmed skipping the other device's numbered gap (its patch 1). A skip pass whose folder
     * list leaves that folder out (file-tree stores deliver folders late) must not release it: the user did not agree to
     * apply every other device's patches ahead of its waiting patch 2, which they may depend on. Only a gap shown without
     * numbers (a folder that was not listed) is released by its skip.
     */
    @Test fun skipOfANumberedGapWhoseFolderIsNotListedSkipsNothing() = withFixture { f ->
        f.adapter.files = emptyList()
        f.holdOnOtherDevice()
        val shown = f.cloud.patchGaps.value.getValue(SyncableDatabaseDefinition.BOOKMARKS)
        assertEquals(listOf(1L), shown.single().missing, "sanity: a numbered gap")
        f.adapter.files += CloudFile("remote-folder-1", "1.${f.db.version()}.sqlite3.gz", 1L, System.currentTimeMillis(), "remote-folder")
        val allFolders = f.adapter.folders
        f.adapter.folders = allFolders.filter { it.id != "other-folder" }

        assertEquals(SkipGapResult.GAP_CHANGED, f.cloud.skipPatchGaps(SyncableDatabaseDefinition.BOOKMARKS, shown), "nothing was skipped")

        assertEquals("other-device", f.db.dao.getString(PATCH_GAP_DEVICES_KEY), "still held")
        assertNull(f.db.dao.lastPatchNum("remote-device"), "nothing applied ahead of the held device")

        f.adapter.folders = allFolders
        f.cloud.synchronize()
        assertEquals(SkipGapResult.SKIPPED, f.cloud.skipPatchGaps(SyncableDatabaseDefinition.BOOKMARKS, f.cloud.patchGaps.value.getValue(SyncableDatabaseDefinition.BOOKMARKS)))
        assertEquals(2L, f.db.dao.lastPatchNum("other-device"))
        assertEquals(1L, f.db.dao.lastPatchNum("remote-device"))
    }

    /** A plain pass with an empty folder list after a join commits nothing either. */
    @Test fun emptyFolderListAfterAJoinCommitsNothing() = withFixture { f ->
        f.db.dao.addStatus(SyncStatus("own-device", 0L, 1L, 1L))
        f.adapter.folders = emptyList()
        f.cloud.synchronize()
        assertEquals(100L, f.db.dao.getLong(LAST_SYNCHRONIZED_KEY))
        assertEquals(formatPatchWatermarks(mapOf("remote-folder" to 100L)), f.db.dao.getString(PATCH_WATERMARKS_KEY))
    }

    /**
     * A folder's watermark moves only when it is listed (to the newest file time listed there, #4299), also across a
     * restart.
     */
    @Test fun perFolderWatermarksMoveOnlyWhenListedAndSurviveARestart() = withFixture { f ->
        f.adapter.files = emptyList()
        f.adapter.folders += CloudFile("third-folder", "third-device", 0L, 1L, "sync-folder")
        f.db.dao.setConfig(PATCH_WATERMARKS_KEY, formatPatchWatermarks(mapOf("remote-folder" to 100L, "third-folder" to 100L)))
        f.cloud.synchronize()
        assertEquals(listOf(setOf("remote-folder", "third-folder") to 100L), f.adapter.listings.toList(), "one query for one bound")

        val folders = f.adapter.folders
        f.adapter.folders = folders.filter { it.id != "third-folder" }
        f.adapter.files = f.remoteFiles(1L, version = f.db.version(), time = { 300L })
        f.cloud.synchronize()
        assertEquals(1L, f.db.dao.lastPatchNum("remote-device"))

        val restarted = f.restart()
        f.adapter.folders = folders
        f.adapter.listings.clear()
        restarted.synchronize()
        assertEquals(setOf(setOf("remote-folder") to 300L, setOf("third-folder") to 100L), f.adapter.listings.toSet())
    }

    /**
     * #4299 follow-up review B6: the listing state of a folder that is gone is pruned, but only once that costs nothing: a
     * folder missing from a pass's folder list whose daily full listing is overdue (it would be listed in full on its
     * return anyway) loses its watermarks, token and full-listing time. One missing for less than a day keeps them all,
     * so a folder a file-tree store delivers late is still listed incrementally.
     */
    @Test fun listingStateOfAFolderGoneForADayIsPruned() = withFixture { f ->
        val now = System.currentTimeMillis()
        val ids = listOf("remote-folder", "late-folder", "gone-folder")
        f.db.dao.setConfig(PATCH_WATERMARKS_KEY, formatPatchWatermarks(ids.associateWith { 100L }))
        f.db.dao.setConfig(PATCH_DEVICE_WATERMARKS_KEY, formatPatchWatermarks(ids.associateWith { 100L }))
        f.db.dao.setConfig(PATCH_LISTING_TOKENS_KEY, formatPatchListingTokens(ids.associateWith { "t-$it" }))
        f.db.dao.setConfig(PATCH_FULL_LISTINGS_KEY, formatPatchWatermarks(mapOf("remote-folder" to now, "late-folder" to now - 60_000L,
            "gone-folder" to now - PATCH_FULL_LISTING_INTERVAL_MS - 60_000L)))
        f.cloud.synchronize()
        assertEquals(1L, f.db.dao.lastPatchNum("remote-device"), "sanity: an applied pass")
        for (key in listOf(PATCH_WATERMARKS_KEY, PATCH_DEVICE_WATERMARKS_KEY, PATCH_FULL_LISTINGS_KEY)) {
            assertEquals(setOf("remote-folder", "late-folder"), parsePatchWatermarks(checkNotNull(f.db.dao.getString(key))).keys, key)
        }
        assertEquals(setOf("late-folder"), parsePatchListingTokens(checkNotNull(f.db.dao.getString(PATCH_LISTING_TOKENS_KEY))).keys,
            "the listed folder's token is replaced by the pass's (none here)")
    }

    /**
     * #4299 follow-up review B6 (outcome): a folder whose listing state was pruned returns with a new patch whose time
     * lies below its old watermark. It is listed in full and the patch is applied, not only listed.
     */
    @Test fun folderWhoseListingStateWasPrunedReturnsAndItsNewPatchApplies() = withFixture { f ->
        val now = System.currentTimeMillis()
        f.db.dao.setConfig(PATCH_WATERMARKS_KEY, formatPatchWatermarks(mapOf("remote-folder" to 100L, "gone-folder" to 100L)))
        f.db.dao.setConfig(PATCH_DEVICE_WATERMARKS_KEY, formatPatchWatermarks(mapOf("remote-folder" to 100L, "gone-folder" to 100L)))
        f.db.dao.setConfig(PATCH_FULL_LISTINGS_KEY, formatPatchWatermarks(mapOf("remote-folder" to now,
            "gone-folder" to now - PATCH_FULL_LISTING_INTERVAL_MS - 60_000L)))
        f.adapter.files = emptyList()
        f.cloud.synchronize()
        assertEquals(setOf("remote-folder"), parsePatchWatermarks(checkNotNull(f.db.dao.getString(PATCH_WATERMARKS_KEY))).keys, "sanity: pruned")

        f.adapter.folders += CloudFile("gone-folder", "gone-device", 0L, 1L, "sync-folder")
        f.adapter.files = f.filesOf("gone-folder", 1L..1L) { 50L }
        f.adapter.listings.clear()
        f.cloud.synchronize()
        assertTrue(f.adapter.listings.any { "gone-folder" in it.first && it.second == null }, "listed in full: ${f.adapter.listings}")
        assertEquals(1L, f.db.dao.lastPatchNum("gone-device"))
        assertEquals(listOf("missed patch"), f.container.bookmarkDb.bookmarkDao().allLabelsSortedByName().map { it.name })
    }

    /**
     * Q39 a, outcome of the full-listing variant: the pass that ends a long hold lists every folder in full, and the
     * patch of a non-held folder that was uploaded during the hold with a file time below that folder's watermark is
     * applied (its label is there), not only listed.
     */
    @Test fun holdEndingPassAppliesAnOldTimedPatchOfANonHeldFolder() = withFixture { f ->
        val version = f.db.version()
        f.adapter.folders += heldFolder
        f.adapter.files = listOf(CloudFile("other-2", "2.$version.sqlite3.gz", 1L, 150L, "other-folder"))
        f.cloud.synchronize()
        f.adapter.files += CloudFile("remote-1", "1.$version.sqlite3.gz", 1L, 50L, "remote-folder")
        f.cloud.synchronize()
        assertNull(f.db.dao.lastPatchNum("remote-device"), "sanity: still held")

        f.adapter.listings.clear()
        f.closeHeldGap(f.cloud)

        // The pass may list a folder incrementally first, then lists each one in full when the hold ends.
        for (folder in listOf("remote-folder", "other-folder")) {
            assertTrue(f.adapter.listings.any { folder in it.first && it.second == null }, "$folder in full: ${f.adapter.listings}")
        }
        assertEquals(1L, f.db.dao.lastPatchNum("remote-device"))
        assertEquals(listOf("missed patch"), f.container.bookmarkDb.bookmarkDao().allLabelsSortedByName().map { it.name })
    }

    /**
     * #4299 follow-up review B8: a folder's full-listing time says "listed in full and everything found applied", so only
     * a pass that applied everything writes it: neither a failed pass nor a holding one, though both listed in full.
     */
    @Test fun fullListingTimesAreWrittenOnlyByAPassThatAppliedEverything() = withFixture { f ->
        val stored = checkNotNull(f.db.dao.getString(PATCH_FULL_LISTINGS_KEY))
        f.cloud.listingClockForTest = { System.currentTimeMillis() + 60 * 60_000L }
        f.db.dao.removeConfig(PATCH_WATERMARKS_KEY) // every folder is listed in full

        f.adapter.failDownload = true
        runCatching { f.cloud.synchronize() }
        assertNull(f.db.dao.lastPatchNum("remote-device"), "sanity: the pass failed")
        assertTrue(f.adapter.listings.isNotEmpty() && f.adapter.listings.all { it.second == null }, "sanity: in full: ${f.adapter.listings}")
        assertEquals(stored, f.db.dao.getString(PATCH_FULL_LISTINGS_KEY), "a failed pass")

        f.adapter.failDownload = false
        f.adapter.listings.clear()
        f.holdOnOtherDevice()
        assertTrue(f.adapter.listings.isNotEmpty() && f.adapter.listings.all { it.second == null }, "sanity: in full: ${f.adapter.listings}")
        assertEquals(stored, f.db.dao.getString(PATCH_FULL_LISTINGS_KEY), "a holding pass")
    }

    /** A reset that removed the single watermark lists every folder in full, whatever per-folder watermarks are left. */
    @Test fun removedSingleWatermarkListsEveryFolderInFull() = withFixture { f ->
        f.cloud.synchronize()
        assertTrue(f.db.dao.getString(PATCH_WATERMARKS_KEY)!!.isNotEmpty())
        f.db.dao.removeConfig(LAST_SYNCHRONIZED_KEY)
        f.adapter.listings.clear()
        f.cloud.synchronize()
        assertTrue(f.adapter.listings.all { it.second == null }, "${f.adapter.listings}")
    }

    /**
     * #4294 review: during a hold, a device that uploads twice used to look gapped (its loaded count is frozen while a
     * single watermark moved), so its folder was listed in full on every pass and its gap logged. Its own watermark is
     * frozen too now: both patches show, it is not held, and each pass lists each folder once.
     */
    @Test fun nonHeldDeviceUploadingTwiceDuringAHoldIsNotRelisted() = withFixture { f ->
        f.adapter.files = emptyList()
        f.holdOnOtherDevice()
        f.adapter.files += CloudFile("remote-folder-1", "1.${f.db.version()}.sqlite3.gz", 1L, System.currentTimeMillis(), "remote-folder")
        Thread.sleep(5)
        f.cloud.synchronize()
        Thread.sleep(5)
        f.adapter.files += CloudFile("remote-folder-2", "2.${f.db.version()}.sqlite3.gz", 1L, System.currentTimeMillis(), "remote-folder")
        Thread.sleep(5)
        f.adapter.listings.clear()
        f.cloud.synchronize()

        assertEquals(2, f.adapter.listings.size, "${f.adapter.listings}")
        assertEquals("other-device", f.db.dao.getString(PATCH_GAP_DEVICES_KEY))
        assertEquals(listOf("other-device"), f.cloud.patchGaps.value.getValue(SyncableDatabaseDefinition.BOOKMARKS).map { it.deviceFolder })
        f.closeHeldGap(f.cloud)
        assertEquals(2L, f.db.dao.lastPatchNum("remote-device"))
    }

    /**
     * Once a held device's gap is confirmed (its folder was listed in full), another device's apparent gap in an
     * incremental listing is neither listed again in full nor stored or offered: nothing applies anyway, and the pass
     * that ends the hold lists that folder in full.
     */
    @Test fun apparentGapOfAnotherDeviceIsLeftAloneWhileAHoldIsConfirmed() = withFixture { f ->
        f.adapter.folders += heldFolder
        f.db.dao.setConfig(PATCH_GAP_DEVICES_KEY, "other-device")
        f.db.dao.addStatus(SyncStatus("remote-device", 3L, 1L, 90L))
        val version = f.db.version()
        f.adapter.files = listOf(
            CloudFile("p4", "4.$version.sqlite3.gz", 1L, 50L, "remote-folder"),
            CloudFile("p5", "5.$version.sqlite3.gz", 1L, 200L, "remote-folder"),
            CloudFile("other-folder-2", "2.$version.sqlite3.gz", 1L, 150L, "other-folder"),
        )
        f.cloud.synchronize()

        assertEquals(setOf(setOf("remote-folder") to 100L, setOf("other-folder") to null), f.adapter.listings.toSet())
        assertEquals("other-device", f.db.dao.getString(PATCH_GAP_DEVICES_KEY))
        assertEquals(listOf(PatchGap("other-device", 0L, listOf(1L))), f.cloud.patchGaps.value[SyncableDatabaseDefinition.BOOKMARKS])

        f.closeHeldGap(f.cloud)
        assertEquals(5L, f.db.dao.lastPatchNum("remote-device"))
    }

    /** The pass that ends a hold fails while downloading: the next pass is still complete (the hold is still stored). */
    @Test fun holdEndingPassThatFailsIsCompletedByTheNextPass() = withFixture { f ->
        f.adapter.files = emptyList()
        f.holdOnOtherDevice()
        f.adapter.files += CloudFile("remote-folder-1", "1.${f.db.version()}.sqlite3.gz", 1L, 50L, "remote-folder")
        f.cloud.synchronize()
        f.adapter.files += CloudFile("other-1", "1.${f.db.version()}.sqlite3.gz", 1L, System.currentTimeMillis(), "other-folder")
        f.adapter.failDownload = true
        f.cloud.synchronize()
        assertNull(f.db.dao.lastPatchNum("remote-device"))
        assertEquals("other-device", f.db.dao.getString(PATCH_GAP_DEVICES_KEY), "still stored")

        f.adapter.failDownload = false
        f.cloud.synchronize()
        assertEquals(1L, f.db.dao.lastPatchNum("remote-device"))
        assertEquals(2L, f.db.dao.lastPatchNum("other-device"))
    }

    /**
     * #4294 review: a skip that fails part-way (a crash, or a damaged patch) has committed the patches after the gap.
     * Each patch's status row is written with it, so the device's sequence has moved past the skipped number: the next
     * pass neither offers the gap again nor applies the missing patch out of order should it turn up.
     */
    @Test fun skipThatFailsPartWayKeepsWhatItApplied() = withFixture { f ->
        f.adapter.files = f.remoteFiles(1L, 3L, 4L, version = f.db.version())
        f.cloud.synchronize()
        f.adapter.corruptIds += "p4"
        assertEquals(SkipGapResult.FAILED, f.cloud.skipPatchGaps(SyncableDatabaseDefinition.BOOKMARKS, f.cloud.patchGaps.value.getValue(SyncableDatabaseDefinition.BOOKMARKS)))
        assertEquals(3L, f.db.dao.lastPatchNum("remote-device"), "patch 3 is committed with its status")

        f.adapter.corruptIds.clear()
        f.adapter.files += f.remoteFiles(2L, version = f.db.version(), time = { 300L })
        val restarted = f.restart()
        f.adapter.downloads.clear()
        restarted.synchronize()

        assertEquals(emptyMap(), restarted.patchGaps.value)
        assertEquals(listOf("p4"), f.adapter.downloads.toList(), "patch 2 never applies")
        assertEquals(4L, f.db.dao.lastPatchNum("remote-device"))
        assertTrue(f.db.dao.getString(PATCH_GAP_DEVICES_KEY).isNullOrEmpty())
    }

    /**
     * An upload stamped just before the newest one listed (Nextcloud keeps the uploader's clock, in whole seconds, taken
     * before an upload that may end after the pass listed the folder) is found: a folder is listed from a margin below
     * its watermark.
     */
    @Test fun folderIsListedFromAMarginBelowItsWatermark() = withFixture { f ->
        f.cloud.patchListingOverlapMs = PATCH_LISTING_OVERLAP_MS
        val watermark = System.currentTimeMillis()
        f.adapter.files = f.remoteFiles(1L, version = f.db.version(), time = { watermark })
        f.cloud.synchronize()
        f.adapter.files += f.remoteFiles(2L, version = f.db.version(), time = { watermark - 1_000L })
        f.adapter.listings.clear()
        f.cloud.synchronize()
        assertEquals(listOf(setOf("remote-folder") to watermark - PATCH_LISTING_OVERLAP_MS), f.adapter.listings.toList())
        assertEquals(2L, f.db.dao.lastPatchNum("remote-device"))
    }

    /**
     * #4299: this device's clock runs an hour ahead of the server. Another device uploads a patch after this device's
     * pass, at a server time still below this device's clock less the overlap. A watermark taken from this device's
     * clock hid it for good (it is that device's last patch, so no gap reveals it); the folder's own listed times do not.
     */
    @Test fun deviceClockAheadOfTheServerDoesNotHideALaterUpload() = withFixture { f ->
        f.cloud.patchListingOverlapMs = PATCH_LISTING_OVERLAP_MS
        val server = System.currentTimeMillis() - 60 * 60_000L
        f.adapter.files = f.remoteFiles(1L, version = f.db.version(), time = { server })
        f.cloud.synchronize()
        assertEquals(1L, f.db.dao.lastPatchNum("remote-device"), "sanity: the first patch applies")

        f.adapter.files += f.remoteFiles(2L, version = f.db.version(), time = { server + 1_000L })
        f.cloud.synchronize()
        assertEquals(2L, f.db.dao.lastPatchNum("remote-device"))
    }

    /**
     * #4299: Nextcloud stamps a file with the uploader's clock. An uploader running more than the overlap behind this
     * device (whose clock is right) uploads its next patch after this device's pass: it is still found, because that
     * folder's watermark comes from that uploader's own earlier stamps.
     */
    @Test fun uploaderClockBehindByMoreThanTheOverlapStillFindsItsPatch() = withFixture { f ->
        f.cloud.patchListingOverlapMs = PATCH_LISTING_OVERLAP_MS
        val now = System.currentTimeMillis()
        val behind = now - 2 * PATCH_LISTING_OVERLAP_MS
        f.adapter.folders += CloudFile("other-folder", "other-device", 0L, 1L, "sync-folder")
        val version = f.db.version()
        f.adapter.files = f.remoteFiles(1L, version = version, time = { now }) +
            CloudFile("other-1", "1.$version.sqlite3.gz", 1L, behind, "other-folder")
        f.cloud.synchronize()
        assertEquals(1L, f.db.dao.lastPatchNum("other-device"), "sanity: the first patch applies")

        f.adapter.files += CloudFile("other-2", "2.$version.sqlite3.gz", 1L, behind + 5_000L, "other-folder")
        f.cloud.synchronize()
        assertEquals(2L, f.db.dao.lastPatchNum("other-device"))
        assertTrue(f.db.dao.getString(PATCH_GAP_DEVICES_KEY).isNullOrEmpty())
    }

    /**
     * #4299: a watermark stored while the clock was set a day ahead (then corrected) no longer hides every later patch
     * until the clock catches up: it is read as no later than the pass, and the next stored one comes from listed times.
     */
    @Test fun watermarkInTheFutureRecoversOnceTheClockIsCorrected() = withFixture { f ->
        f.cloud.patchListingOverlapMs = PATCH_LISTING_OVERLAP_MS
        val now = System.currentTimeMillis()
        val future = now + 24 * 60 * 60_000L
        f.db.dao.setConfig(LAST_SYNCHRONIZED_KEY, future)
        f.db.dao.setConfig(PATCH_WATERMARKS_KEY, formatPatchWatermarks(mapOf("remote-folder" to future)))
        f.adapter.files = f.remoteFiles(1L, version = f.db.version(), time = { now - 1_000L })
        f.cloud.synchronize()
        assertEquals(1L, f.db.dao.lastPatchNum("remote-device"))
        val stored = parsePatchWatermarks(checkNotNull(f.db.dao.getString(PATCH_WATERMARKS_KEY))).getValue("remote-folder")
        assertTrue(stored <= System.currentTimeMillis(), "stored watermark $stored is not in the future")

        f.adapter.files += f.remoteFiles(2L, version = f.db.version(), time = { now })
        f.cloud.synchronize()
        assertEquals(2L, f.db.dao.lastPatchNum("remote-device"))
    }

    /**
     * #4299 review F1: a watermark later than the pass (stored while the clock was set a day ahead) is not trusted at
     * all: its folder is listed in full. Read as the pass's start, it hid a patch uploaded between the bad pass and
     * the overlap below now, for good.
     */
    @Test fun watermarkInTheFutureListsItsFolderInFull() = withFixture { f ->
        f.cloud.patchListingOverlapMs = PATCH_LISTING_OVERLAP_MS
        val now = System.currentTimeMillis()
        val future = now + 24 * 60 * 60_000L
        f.db.dao.setConfig(LAST_SYNCHRONIZED_KEY, now - 2 * 60 * 60_000L)
        f.db.dao.setConfig(PATCH_WATERMARKS_KEY, formatPatchWatermarks(mapOf("remote-folder" to future)))
        f.adapter.files = f.remoteFiles(1L, version = f.db.version(), time = { now - 60 * 60_000L })
        f.cloud.synchronize()
        assertEquals(listOf(setOf("remote-folder") to null), f.adapter.listings.toList())
        assertEquals(1L, f.db.dao.lastPatchNum("remote-device"))
    }

    /**
     * #4299 review (minor): the device-clock check alone. The folder's listing-clock watermark is fine but its watermark
     * in this device's clock lies later than the pass (this device's clock was set back since): the folder is listed in
     * full and its token is not passed.
     */
    @Test fun deviceClockWatermarkInTheFutureListsItsFolderInFullWithoutAToken() = withFixture { f ->
        val future = System.currentTimeMillis() + 24 * 60 * 60_000L
        f.db.dao.setConfig(PATCH_WATERMARKS_KEY, formatPatchWatermarks(mapOf("remote-folder" to 100L)))
        f.db.dao.setConfig(PATCH_DEVICE_WATERMARKS_KEY, formatPatchWatermarks(mapOf("remote-folder" to future)))
        f.db.dao.setConfig(PATCH_LISTING_TOKENS_KEY, "remote-folder\tv1")
        f.adapter.folderTokens["remote-folder"] = "v1"
        f.cloud.synchronize()
        assertEquals(listOf(setOf("remote-folder") to null), f.adapter.listings.toList())
        assertEquals(listOf<String?>(null), f.adapter.patchQueries.single().map { it.unchangedToken })
        assertEquals(1L, f.db.dao.lastPatchNum("remote-device"))
    }

    /**
     * #4299 review (minor): the update from the build before the device-clock key. Only the listing watermark is stored:
     * the folder is listed from it less the overlap (converted with the listing clock's offset), and the pass then stores
     * the device-clock watermark too.
     */
    @Test fun listingWatermarkWithoutADeviceClockWatermarkIsTrustedAndTheDeviceOneIsStored() = withFixture { f ->
        f.cloud.patchListingOverlapMs = PATCH_LISTING_OVERLAP_MS
        val now = System.currentTimeMillis()
        val watermark = now - 60 * 60_000L
        val patchTime = now - 30 * 60_000L
        f.db.dao.setConfig(LAST_SYNCHRONIZED_KEY, now - 2 * 60 * 60_000L)
        f.db.dao.setConfig(PATCH_WATERMARKS_KEY, formatPatchWatermarks(mapOf("remote-folder" to watermark)))
        f.db.dao.removeConfig(PATCH_DEVICE_WATERMARKS_KEY)
        f.adapter.files = f.remoteFiles(1L, version = f.db.version(), time = { patchTime })
        f.cloud.synchronize()
        assertEquals(listOf(setOf("remote-folder") to watermark - f.adapter.listingClockOffsetMs - PATCH_LISTING_OVERLAP_MS), f.adapter.listings.toList())
        assertEquals(1L, f.db.dao.lastPatchNum("remote-device"))
        assertEquals(patchTime, parsePatchWatermarks(checkNotNull(f.db.dao.getString(PATCH_DEVICE_WATERMARKS_KEY))).getValue("remote-folder"))
    }

    /**
     * #4299 review: an uploader whose clock runs ahead stamps files later than this pass (Nextcloud keeps the uploader's
     * clock). The stored watermark is capped at the pass, so the next pass still lists that folder incrementally (a
     * watermark later than the pass would be listed in full on every pass) and finds the uploader's next patch once its
     * clock is corrected.
     */
    @Test fun watermarkFromAnUploaderClockAheadIsStoredCappedAtThePass() = withFixture { f ->
        f.cloud.patchListingOverlapMs = PATCH_LISTING_OVERLAP_MS
        val now = System.currentTimeMillis()
        f.adapter.files = f.remoteFiles(1L, version = f.db.version(), time = { now + 2 * 60 * 60_000L })
        f.cloud.synchronize()
        assertEquals(1L, f.db.dao.lastPatchNum("remote-device"), "sanity: the first patch applies")
        val stored = parsePatchWatermarks(checkNotNull(f.db.dao.getString(PATCH_WATERMARKS_KEY))).getValue("remote-folder")
        val synchronizedAt = checkNotNull(f.db.dao.getLong(LAST_SYNCHRONIZED_KEY))
        assertEquals(synchronizedAt, stored, "capped at the pass")

        f.adapter.files += f.remoteFiles(2L, version = f.db.version(), time = { System.currentTimeMillis() })
        f.adapter.listings.clear()
        f.cloud.synchronize()
        assertTrue(f.adapter.listings.none { it.second == null }, "listed incrementally: ${f.adapter.listings}")
        assertEquals(2L, f.db.dao.lastPatchNum("remote-device"))
    }

    /**
     * #4299 review F3: the first pass after the update (only the single watermark of old, taken from this device's
     * clock, is stored) lists every folder in full once, so a patch the old watermark hid is applied now.
     */
    @Test fun firstPassAfterTheUpdateListsEveryFolderInFullOnce() = withFixture { f ->
        f.db.dao.removeConfig(PATCH_WATERMARKS_KEY)
        f.adapter.folders += CloudFile("third-folder", "third-device", 0L, 1L, "sync-folder")
        f.adapter.files = f.remoteFiles(1L, version = f.db.version(), time = { 50L })
        f.cloud.synchronize()
        assertEquals(listOf(setOf("remote-folder", "third-folder") to null), f.adapter.listings.toList())
        assertEquals(1L, f.db.dao.lastPatchNum("remote-device"))

        f.adapter.listings.clear()
        f.cloud.synchronize()
        assertEquals(setOf(setOf("remote-folder") to 50L, setOf("third-folder") to null), f.adapter.listings.toSet(),
            "afterwards incremental where a file was listed")
    }

    /**
     * #4299 rework: each folder is listed from exactly its own watermark less the overlap (no grid: a grid made quiet
     * folders list older files, and Nextcloud's SEARCH then fell back to a full listing). Folders with different bounds
     * are separate listings; folders sharing one share a listing.
     */
    @Test fun eachFolderIsListedFromExactlyItsOwnBound() = withFixture { f ->
        f.cloud.patchListingOverlapMs = PATCH_LISTING_OVERLAP_MS
        val now = System.currentTimeMillis()
        f.adapter.folders += listOf("third-folder", "fourth-folder").map { CloudFile(it, "$it-device", 0L, 1L, "sync-folder") }
        val a = now - 60 * 60_000L + 7_001L
        val b = now - 30 * 60_000L + 3_003L
        f.db.dao.setConfig(LAST_SYNCHRONIZED_KEY, now - 1_000L)
        f.db.dao.setConfig(PATCH_WATERMARKS_KEY, formatPatchWatermarks(mapOf("remote-folder" to a, "third-folder" to b, "fourth-folder" to b)))
        f.adapter.files = emptyList()
        f.cloud.synchronize()
        assertEquals(setOf(
            setOf("remote-folder") to a - PATCH_LISTING_OVERLAP_MS,
            setOf("third-folder", "fourth-folder") to b - PATCH_LISTING_OVERLAP_MS,
        ), f.adapter.listings.toSet())
        assertEquals(2, f.adapter.listings.size)
    }

    /**
     * #4299 rework (Nextcloud cost): a quiet folder's listing returns only its newest patch (the one its watermark came
     * from), not its history, so Nextcloud's SEARCH stays one small request (no fallback at 100 results). An active
     * folder returns the new patch besides.
     */
    @Test fun quietFolderListsOnlyItsNewestPatch() = withFixture { f ->
        f.cloud.patchListingOverlapMs = PATCH_LISTING_OVERLAP_MS
        val now = System.currentTimeMillis()
        val step = 20 * 60_000L
        f.adapter.files = f.filesOf("remote-folder", 1L..150L) { now - (151 - it) * step }
        f.db.dao.removeConfig(PATCH_WATERMARKS_KEY)
        f.cloud.synchronize()
        assertEquals(150L, f.db.dao.lastPatchNum("remote-device"), "sanity: listed in full once")

        f.adapter.listings.clear()
        f.adapter.listingSizes.clear()
        f.cloud.synchronize()
        assertEquals(1, f.adapter.listings.size, "${f.adapter.listings}")
        assertEquals(listOf(1), f.adapter.listingSizes.toList(), "a quiet folder lists only its newest patch")

        f.adapter.files += f.filesOf("remote-folder", 151L..151L) { now }
        f.adapter.listingSizes.clear()
        f.cloud.synchronize()
        assertEquals(listOf(2), f.adapter.listingSizes.toList(), "an active folder lists the new patch and its newest")
        assertEquals(151L, f.db.dao.lastPatchNum("remote-device"))
    }

    /**
     * #4299 rework (WebDAV cost): an adapter that can tell a folder has not changed since a listing whose patches were
     * all applied gets that listing's token back and lists nothing there; the token survives a restart. A change (a new
     * token) is listed and applied.
     */
    @Test fun unchangedFolderIsLeftOutOnceItsListingIsApplied() = withFixture { f ->
        f.adapter.folderTokens["remote-folder"] = "v1"
        f.cloud.synchronize()
        assertEquals(1L, f.db.dao.lastPatchNum("remote-device"))
        assertNull(f.adapter.patchQueries.last().single().unchangedToken, "no token stored yet")

        val restarted = f.restart()
        f.adapter.listings.clear()
        restarted.synchronize()
        assertEquals("v1", f.adapter.patchQueries.last().single().unchangedToken)
        assertEquals(emptyList(), f.adapter.listings.toList(), "an unchanged folder is not listed")

        f.adapter.files += f.remoteFiles(2L, version = f.db.version(), time = { 300L })
        f.adapter.folderTokens["remote-folder"] = "v2"
        restarted.synchronize()
        assertEquals(2L, f.db.dao.lastPatchNum("remote-device"))
        restarted.synchronize()
        assertEquals("v2", f.adapter.patchQueries.last().single().unchangedToken)
    }

    /** A token is stored only by a pass that applied everything: a failed pass leaves the folder to be listed again. */
    @Test fun folderTokenIsStoredOnlyWhenThePassAppliesEverything() = withFixture { f ->
        f.adapter.folderTokens["remote-folder"] = "v1"
        f.adapter.failDownload = true
        runCatching { f.cloud.synchronize() }
        assertNull(f.db.dao.lastPatchNum("remote-device"), "sanity: the pass failed")
        f.adapter.failDownload = false
        f.cloud.synchronize()
        assertNull(f.adapter.patchQueries.last().single().unchangedToken, "nothing stored by the failed pass")
        assertEquals(1L, f.db.dao.lastPatchNum("remote-device"))
    }

    /** A token is not passed for a folder that must be listed in full: held, or the first pass after the update. */
    @Test fun folderTokenIsNotPassedWhenTheFolderMustBeListedInFull() = withFixture { f ->
        f.db.dao.setConfig(PATCH_LISTING_TOKENS_KEY, "remote-folder\tv1")
        f.adapter.folderTokens["remote-folder"] = "v1"
        f.db.dao.setConfig(PATCH_GAP_DEVICES_KEY, "remote-device")
        f.cloud.synchronize()
        assertEquals(listOf(null), f.adapter.patchQueries.first().map { it.unchangedToken }, "held")
        assertEquals(1L, f.db.dao.lastPatchNum("remote-device"))

        f.db.dao.removeConfig(PATCH_WATERMARKS_KEY)
        f.adapter.patchQueries.clear()
        f.cloud.synchronize()
        assertEquals(listOf(null), f.adapter.patchQueries.first().map { it.unchangedToken }, "first pass after the update")
    }

    /** A held pass stores no tokens: the other folders keep the ones stored before the hold. */
    @Test fun heldPassKeepsTheStoredTokens() = withFixture { f ->
        f.adapter.folderTokens["remote-folder"] = "v1"
        f.cloud.synchronize()
        assertEquals("remote-folder\tv1", f.db.dao.getString(PATCH_LISTING_TOKENS_KEY), "sanity: stored")
        f.adapter.folderTokens["remote-folder"] = "v2"
        f.adapter.folderTokens["other-folder"] = "o1"
        f.holdOnOtherDevice()
        assertEquals("remote-folder\tv1", f.db.dao.getString(PATCH_LISTING_TOKENS_KEY))
    }

    /** A folder listed again in full to confirm a gap is listed whatever its token: a hidden patch must show. */
    @Test fun gapConfirmationRelistsWithoutAToken() = withFixture { f ->
        f.db.dao.addStatus(SyncStatus("remote-device", 3L, 1L, 90L))
        f.db.dao.setConfig(PATCH_LISTING_TOKENS_KEY, "remote-folder\tv0")
        f.adapter.folderTokens["remote-folder"] = "v1"
        val version = f.db.version()
        f.adapter.files = listOf(
            CloudFile("p4", "4.$version.sqlite3.gz", 1L, 50L, "remote-folder"),
            CloudFile("p5", "5.$version.sqlite3.gz", 1L, 200L, "remote-folder"),
        )
        f.cloud.synchronize()
        assertEquals(listOf("v0", null), f.adapter.patchQueries.map { it.single().unchangedToken })
        assertEquals(listOf(100L, null), f.adapter.patchQueries.map { it.single().createdTimeAtLeast })
        assertEquals(5L, f.db.dao.lastPatchNum("remote-device"))
    }

    /** A folder whose watermark is later than the pass is not trusted: its token is neither passed nor kept. */
    @Test fun folderWithAWatermarkInTheFutureGetsNoToken() = withFixture { f ->
        val future = System.currentTimeMillis() + 24 * 60 * 60_000L
        f.db.dao.setConfig(PATCH_WATERMARKS_KEY, formatPatchWatermarks(mapOf("remote-folder" to future, "gone-folder" to future)))
        f.db.dao.setConfig(PATCH_LISTING_TOKENS_KEY, "gone-folder\tg1\nremote-folder\tv1")
        f.cloud.synchronize()
        assertEquals(listOf<String?>(null), f.adapter.patchQueries.single().map { it.unchangedToken })
        assertEquals(null, f.db.dao.getString(PATCH_LISTING_TOKENS_KEY)?.takeIf { it.isNotEmpty() },
            "neither the listed folder's old token nor the unlisted untrusted one is kept")
    }

    /**
     * #4299 follow-up review: a holding pass keeps the stored tokens, but not that of a folder whose watermark it drops as
     * later than the pass: the next pass would no longer see that folder as untrusted and would hand its token back.
     */
    @Test fun holdingPassDropsTheTokenOfAFolderWithAWatermarkInTheFuture() = withFixture { f ->
        val future = System.currentTimeMillis() + 24 * 60 * 60_000L
        f.db.dao.setConfig(PATCH_WATERMARKS_KEY, formatPatchWatermarks(mapOf("remote-folder" to future)))
        f.db.dao.setConfig(PATCH_LISTING_TOKENS_KEY, "remote-folder\tv1")
        f.holdOnOtherDevice()
        assertEquals(null, f.db.dao.getString(PATCH_LISTING_TOKENS_KEY)?.takeIf { it.isNotEmpty() })
    }

    /** #4299 rework: a stored watermark at or below 0 is not a bound (it would list from the epoch): listed in full. */
    @Test fun nonPositiveStoredWatermarksAreIgnored() {
        assertEquals(mapOf("a" to 5L), parsePatchWatermarks("a\t5\nb\t0\nc\t-3\nd\tx"))
    }

    // ---- #4299 follow-up: watermarks in the listing's clock, the daily full listing, WebDAV end to end ----

    /**
     * A WebDAV server with one sync folder `sync` of device folders. It propagates every change below a folder into the
     * folder's mtime and etag; [nowMs] is its clock (the `Date` header, and an upload's mtime in whole seconds). Every
     * file serves [patch].
     */
    private class DavServer(private val patch: () -> ByteArray) {
        @Volatile var nowMs = 0L
        @Volatile var failGets = false
        /** Paths answered without a `Date` header: the client's offset stays as the last response with one set it. */
        val noDate: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        /** Added to the `Date` header of the sync folder's listing: a proxy or node whose clock differs. */
        @Volatile var syncFolderDateSkewMs = 0L
        /** Device folder name to its files (name to mtime millis). */
        val folders = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.ConcurrentHashMap<String, Long>>()
        private val folderMtimes = java.util.concurrent.ConcurrentHashMap<String, Long>()
        /** Every request: `PROPFIND <depth> <path>` or `GET <path>`. */
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()

        fun folder(name: String) {
            folders.getOrPut(name) { java.util.concurrent.ConcurrentHashMap() }
            folderMtimes.putIfAbsent(name, nowMs / 1000 * 1000)
        }
        fun upload(folder: String, name: String) {
            folder(folder)
            val t = nowMs / 1000 * 1000
            folders.getValue(folder)[name] = t
            folderMtimes[folder] = t
        }
        fun mtime(folder: String) = folderMtimes.getValue(folder)
        fun etag(folder: String) = "\"${folders.getValue(folder).size}-${mtime(folder)}\""

        private fun date(ms: Long) = java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME
            .format(java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneOffset.UTC))
        private fun entry(href: String, mtime: Long, collection: Boolean, etag: String? = null) = """
            <d:response><d:href>$href</d:href><d:propstat><d:prop>
            <d:resourcetype>${if (collection) "<d:collection/>" else ""}</d:resourcetype>
            ${etag?.let { "<d:getetag>$it</d:getetag>" } ?: ""}
            ${if (collection) "" else "<d:getcontentlength>10</d:getcontentlength>"}
            <d:getlastmodified>${date(mtime)}</d:getlastmodified>
            </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"""

        val engine = io.ktor.client.engine.mock.MockEngine { request ->
            val path = request.url.encodedPath.trimEnd('/')
            val dateHeader = io.ktor.http.HttpHeaders.Date to
                (if (path in noDate) emptyList() else listOf(date(nowMs + if (path == "/dav/sync") syncFolderDateSkewMs else 0L)))
            if (request.method.value == "GET") {
                requests += "GET $path"
                return@MockEngine if (failGets) respond("oops", io.ktor.http.HttpStatusCode.InternalServerError, io.ktor.http.headersOf(dateHeader))
                else respond(patch(), io.ktor.http.HttpStatusCode.OK, io.ktor.http.headersOf(dateHeader))
            }
            val depth = request.headers["Depth"]
            requests += "PROPFIND $depth $path"
            val children = depth != "0"
            val body = when (path) {
                "/dav" -> entry("/dav/", 1_000L, true)
                "/dav/sync" -> entry("/dav/sync/", 1_000L, true) + (if (!children) "" else
                    folders.keys.joinToString("") { entry("/dav/sync/$it/", mtime(it), true, etag(it)) })
                // The secret file that makes the sync folder known to this device (isSyncFolderKnown).
                "/dav/sync/secret" -> entry(path, 1_000L, false)
                else -> {
                    val name = path.removePrefix("/dav/sync/")
                    val files = folders[name] ?: return@MockEngine respond("", io.ktor.http.HttpStatusCode.NotFound, io.ktor.http.headersOf(dateHeader))
                    entry("$path/", mtime(name), true, etag(name)) + (if (!children) "" else
                        files.entries.joinToString("") { (n, t) -> entry("$path/$n", t, false) })
                }
            }
            respond("""<?xml version="1.0" encoding="utf-8"?><d:multistatus xmlns:d="DAV:">$body</d:multistatus>""",
                io.ktor.http.HttpStatusCode.MultiStatus,
                io.ktor.http.headersOf(io.ktor.http.HttpHeaders.ContentType to listOf("application/xml; charset=utf-8"), dateHeader))
        }
    }

    /**
     * Moves this fixture onto the real [net.bible.service.cloudsync.webdav.WebDavCloudAdapter] over [server], with
     * [deviceNow] as this device's clock (CloudSync's pass time, the WebDAV client's and the adapter's). The device
     * folders are `sync/remote-device` and this device's own `sync/test-device`; nothing is stored yet, so the first pass
     * lists everything.
     */
    private suspend fun Fixture.onWebDav(server: DavServer, deviceNow: () -> Long): CloudSync {
        server.folder("remote-device")
        server.folder("test-device")
        val state = object : net.bible.service.cloudsync.webdav.WebDavStateStore {
            override var propagation = net.bible.service.cloudsync.webdav.Propagation.YES
            override var certPin: net.bible.service.cloudsync.webdav.CertPin? = null
        }
        val ui = object : net.bible.service.cloudsync.webdav.WebDavSignInUi {
            override suspend fun confirmCertificate(info: net.bible.sharedcore.webdav.DavCertificateInfo) = true
            override fun message(kind: net.bible.service.cloudsync.webdav.WebDavMessage) = kind.name
        }
        useAdapter(net.bible.service.cloudsync.webdav.WebDavCloudAdapter(
            net.bible.service.cloudsync.webdav.WebDavConfig("https://h/dav/", "me", "pw", ""), state, ui, "test-device", { c, _ ->
                net.bible.sharedcore.webdav.WebDavClient(net.bible.sharedcore.webdav.createWebDavHttpClient(server.engine, c.username, c.password),
                    c.serverUrl, c.username, c.password, deviceNow)
            }, nowMs = deviceNow))
        db.dao.setConfig(SYNC_FOLDER_FILE_ID_KEY, "sync")
        db.dao.setConfig(net.bible.service.cloudsync.webdav.WEBDAV_SECRET_FILE_NAME_KEY, "secret")
        db.dao.setConfig(SYNC_DEVICE_FOLDER_FILE_ID_KEY, "sync/test-device")
        db.dao.removeConfig(PATCH_WATERMARKS_KEY)
        db.dao.removeConfig(PATCH_FULL_LISTINGS_KEY)
        return restart().also {
            it.patchListingOverlapMs = PATCH_LISTING_OVERLAP_MS
            it.listingClockForTest = deviceNow
        }
    }

    private fun Fixture.patchBytes() = FileSystem.SYSTEM.read(checkNotNull(adapter.patch)) { readByteArray() }

    /**
     * #4299 follow-up (data loss): this device's clock runs an hour ahead of the WebDAV server, and the first pass stores
     * the watermark of another device's patch. That device uploads again; then this device's clock is corrected. A
     * watermark kept in this device's clock (the server time plus the hour) is still not later than the next pass, so it
     * was trusted and listed from 17 minutes below it: from 38 minutes after the patch, which hid it (it is that device's
     * last patch, so no gap shows it). Kept in the server's clock, it lists the patch.
     */
    @Test fun deviceClockCorrectionBetweenPassesDoesNotHideAWebDavPatch() = withFixture { f ->
        val version = f.db.version()
        val server = DavServer { f.patchBytes() }
        val t = 1_790_000_000_000L
        var device = t + 60 * 60_000L
        server.nowMs = t - 5 * 60_000L
        server.upload("remote-device", "1.$version.sqlite3.gz")
        server.nowMs = t
        val cloud = f.onWebDav(server) { device }
        cloud.synchronize()
        assertEquals(1L, f.db.dao.lastPatchNum("remote-device"), "sanity: the first patch applies")

        server.nowMs = t + 20 * 60_000L
        device = server.nowMs + 60 * 60_000L
        server.upload("remote-device", "2.$version.sqlite3.gz")

        server.nowMs = t + 150 * 60_000L
        device = server.nowMs // corrected
        cloud.synchronize()
        assertEquals(2L, f.db.dao.lastPatchNum("remote-device"), "requests: ${server.requests}")
    }

    /**
     * #4299 follow-up review B9: a pass reads the listing clock's offset after the folder list has refreshed it. Here no
     * response before the folder list carries a `Date` (the sync folder's secret file is checked first), so an offset
     * read before it is the last pass's, from before this device's clock was corrected: the watermark converted with it
     * lies an hour past the second patch, as in [deviceClockCorrectionBetweenPassesDoesNotHideAWebDavPatch].
     */
    @Test fun listingClockOffsetIsReadAfterTheFolderListRefreshedIt() = withFixture { f ->
        val version = f.db.version()
        val server = DavServer { f.patchBytes() }
        server.noDate += "/dav/sync/secret"
        val t = 1_790_000_000_000L
        var device = t + 60 * 60_000L
        server.nowMs = t - 5 * 60_000L
        server.upload("remote-device", "1.$version.sqlite3.gz")
        server.nowMs = t
        val cloud = f.onWebDav(server) { device }
        cloud.synchronize()
        assertEquals(1L, f.db.dao.lastPatchNum("remote-device"), "sanity: the first patch applies")

        server.nowMs = t + 20 * 60_000L
        server.upload("remote-device", "2.$version.sqlite3.gz")

        server.nowMs = t + 150 * 60_000L
        device = server.nowMs // corrected
        cloud.synchronize()
        assertEquals(2L, f.db.dao.lastPatchNum("remote-device"), "requests: ${server.requests}")
    }

    /**
     * #4299 follow-up review F1 (data loss), the mirror of [deviceClockCorrectionBetweenPassesDoesNotHideAWebDavPatch]:
     * the WebDAV server's clock runs an hour ahead and is then corrected. The first patch is stamped an hour late, so a
     * watermark kept only in the server's clock lies past the second patch, uploaded after the correction; that patch
     * (its device's last) was hidden by the bound, and its folder was left out by its mtime. The watermark also kept in
     * this device's clock, whose clock did not move, lists it.
     */
    @Test fun serverClockCorrectionBetweenPassesDoesNotHideAWebDavPatch() = withFixture { f ->
        val version = f.db.version()
        val server = DavServer { f.patchBytes() }
        val t = 1_790_000_000_000L
        var device = t
        server.nowMs = t + 55 * 60_000L
        server.upload("remote-device", "1.$version.sqlite3.gz")
        server.nowMs = t + 60 * 60_000L
        val cloud = f.onWebDav(server) { device }
        cloud.synchronize()
        assertEquals(1L, f.db.dao.lastPatchNum("remote-device"), "sanity: the first patch applies")

        device = t + 30 * 60_000L
        server.nowMs = device // corrected
        server.upload("remote-device", "2.$version.sqlite3.gz")

        device = t + 150 * 60_000L
        server.nowMs = device
        cloud.synchronize()
        assertEquals(2L, f.db.dao.lastPatchNum("remote-device"), "requests: ${server.requests}")
    }

    /**
     * #4299 follow-up review F2: the watermark in the listing's clock is the server's own file time, not one converted to
     * this device's clock with one response's offset and back with another's. Here the folder list comes from a node whose
     * clock is an hour ahead (its `Date` sets the pass's offset) and the folder's listing from one in step: converted
     * twice, the watermark was stored an hour past the file.
     */
    @Test fun listingWatermarkIsTheServersFileTimeWhateverTheOffsetsOfTheResponses() = withFixture { f ->
        val version = f.db.version()
        val server = DavServer { f.patchBytes() }
        val t = 1_790_000_000_000L
        val device = t
        server.nowMs = t - 5 * 60_000L
        server.upload("remote-device", "1.$version.sqlite3.gz")
        val mtime = server.mtime("remote-device")
        server.nowMs = t
        server.syncFolderDateSkewMs = 60 * 60_000L
        val cloud = f.onWebDav(server) { device }
        cloud.synchronize()
        assertEquals(1L, f.db.dao.lastPatchNum("remote-device"), "sanity: the first patch applies")
        assertEquals(mtime, parsePatchWatermarks(checkNotNull(f.db.dao.getString(PATCH_WATERMARKS_KEY)))["sync/remote-device"])
    }

    /**
     * #4299 follow-up, end to end on the real WebDAV adapter: the folder token comes from the listing's PROPFIND, is stored
     * only by a pass that applied everything, round-trips through the stored format as the adapter wrote it, and then
     * leaves the quiet folder out (no request for it beyond the folder list). A new patch changes the folder: listed,
     * applied, and a new token.
     */
    @Test fun webDavFolderTokenIsMintedByTheListingAndStoredOnlyAfterTheFullApply() = withFixture { f ->
        val version = f.db.version()
        val server = DavServer { f.patchBytes() }
        val t = 1_790_000_000_000L
        var device = t
        server.nowMs = t - 60 * 60_000L
        server.upload("remote-device", "1.$version.sqlite3.gz")
        server.nowMs = t
        val cloud = f.onWebDav(server) { device }

        server.failGets = true
        runCatching { cloud.synchronize() }
        assertNull(f.db.dao.lastPatchNum("remote-device"), "sanity: the pass failed")
        assertTrue(server.requests.contains("PROPFIND 1 /dav/sync/remote-device"), "listed: ${server.requests}")
        assertNull(f.db.dao.getString(PATCH_LISTING_TOKENS_KEY)?.takeIf { it.isNotEmpty() }, "no token stored by a failed pass")

        server.failGets = false
        device += 10 * 60_000L; server.nowMs += 10 * 60_000L
        cloud.synchronize()
        assertEquals(1L, f.db.dao.lastPatchNum("remote-device"))
        val stored = checkNotNull(f.db.dao.getString(PATCH_LISTING_TOKENS_KEY))
        val token = "mtime:${server.mtime("remote-device")} etag:${server.etag("remote-device")}"
        assertEquals(mapOf("sync/remote-device" to token, "sync/test-device" to "mtime:${server.mtime("test-device")} etag:${server.etag("test-device")}"),
            parsePatchListingTokens(stored))
        assertEquals(stored, formatPatchListingTokens(parsePatchListingTokens(stored)), "the real token strings round-trip")

        device += 10 * 60_000L; server.nowMs += 10 * 60_000L
        server.requests.clear()
        cloud.synchronize()
        assertEquals(listOf("PROPFIND 1 /dav/sync"), server.requests.filter { "/dav/sync" in it && "secret" !in it },
            "a quiet folder costs no request")

        server.upload("remote-device", "2.$version.sqlite3.gz")
        device += 10 * 60_000L; server.nowMs += 10 * 60_000L
        server.requests.clear()
        cloud.synchronize()
        assertEquals(2L, f.db.dao.lastPatchNum("remote-device"))
        assertTrue(server.requests.contains("PROPFIND 1 /dav/sync/remote-device"), "${server.requests}")
        val newToken = parsePatchListingTokens(checkNotNull(f.db.dao.getString(PATCH_LISTING_TOKENS_KEY)))["sync/remote-device"]
        assertEquals("mtime:${server.mtime("remote-device")} etag:${server.etag("remote-device")}", newToken)
        assertTrue(newToken != token)
    }

    /**
     * #4299 follow-up (safety net): a patch stamped below its folder's bound (here: an uploader whose clock was set back)
     * is that device's last one, so no gap reveals it. An incremental listing hides it; the folder's daily full listing
     * finds it.
     */
    @Test fun hiddenLastPatchIsFoundByTheDailyFullListing() = withFixture { f ->
        val base = System.currentTimeMillis()
        var now = base
        f.cloud.listingClockForTest = { now }
        f.cloud.synchronize()
        assertEquals(1L, f.db.dao.lastPatchNum("remote-device"), "sanity: the first patch applies")
        f.adapter.files += f.remoteFiles(2L, version = f.db.version(), time = { 150L })

        now = base + 60 * 60_000L
        f.adapter.listings.clear()
        f.cloud.synchronize()
        assertTrue(f.adapter.listings.none { it.second == null }, "not due yet: ${f.adapter.listings}")
        assertEquals(1L, f.db.dao.lastPatchNum("remote-device"), "sanity: the incremental listing hides it")

        now = base + PATCH_FULL_LISTING_INTERVAL_MS + 1_000L
        f.adapter.listings.clear()
        f.cloud.synchronize()
        assertEquals(listOf(setOf("remote-folder") to null), f.adapter.listings.toList())
        assertEquals(2L, f.db.dao.lastPatchNum("remote-device"))
    }

    /**
     * The daily full listing happens once a day per folder, with no token, and is remembered across a restart: the
     * passes in between list incrementally. A full-listing time later than the pass (a clock set back) is due at once.
     */
    @Test fun dailyFullListingHappensOnceADayAndSurvivesARestart() = withFixture { f ->
        val base = System.currentTimeMillis()
        var now = base
        f.cloud.listingClockForTest = { now }
        f.adapter.folderTokens["remote-folder"] = "v1"
        f.cloud.synchronize()
        assertEquals(1L, f.db.dao.lastPatchNum("remote-device"))

        now = base + PATCH_FULL_LISTING_INTERVAL_MS + 1_000L
        f.adapter.patchQueries.clear()
        f.cloud.synchronize()
        assertEquals(listOf(PatchFolderQuery("remote-folder", null, null)).map { it.folderId to (it.createdTimeAtLeast to it.unchangedToken) },
            f.adapter.patchQueries.single().map { it.folderId to (it.createdTimeAtLeast to it.unchangedToken) }, "due: in full, no token")

        val restarted = f.restart().also { it.listingClockForTest = { now } }
        now += 60 * 60_000L
        f.adapter.patchQueries.clear()
        restarted.synchronize()
        assertEquals(listOf("v1"), f.adapter.patchQueries.single().map { it.unchangedToken }, "not due again within the day")
        assertTrue(f.adapter.patchQueries.single().single().createdTimeAtLeast != null)

        now = base - 60 * 60_000L // set back before the stored full-listing time
        f.adapter.patchQueries.clear()
        restarted.synchronize()
        assertEquals(listOf<Long?>(null), f.adapter.patchQueries.single().map { it.createdTimeAtLeast }, "a full-listing time in the future is due")
    }

    /**
     * #4299 follow-up review B1: a hold commits no full-listing times, so once it lasted a day every folder's daily full
     * listing was due on every pass until it ended (a WebDAV category: a Depth-1 PROPFIND per folder per pass, for weeks).
     * While a hold lasts only the held folders are listed in full; the pass that ends it lists every folder in full and
     * records it, so the next pass lists incrementally again.
     */
    @Test fun holdLongerThanADayDoesNotListTheOtherFoldersInFullOnEveryPass() = withFixture { f ->
        val base = System.currentTimeMillis()
        var now = base
        f.cloud.listingClockForTest = { now }
        f.holdOnOtherDevice()
        for (hours in listOf(25L, 26L)) {
            now = base + hours * 60 * 60_000L
            f.adapter.listings.clear()
            f.cloud.synchronize()
            assertEquals("other-device", f.db.dao.getString(PATCH_GAP_DEVICES_KEY), "sanity: still held")
            assertEquals(setOf(setOf("other-folder") to null, setOf("remote-folder") to 100L), f.adapter.listings.toSet(),
                "after $hours h of the hold")
        }

        f.adapter.files += CloudFile("other-folder-1", "1.${f.db.version()}.sqlite3.gz", 1L, 140L, "other-folder")
        now += 60_000L
        f.adapter.listings.clear()
        f.cloud.synchronize()
        assertEquals("", f.db.dao.getString(PATCH_GAP_DEVICES_KEY), "sanity: the hold ends")
        assertTrue(f.adapter.listings.containsAll(listOf(setOf("other-folder") to null, setOf("remote-folder") to null)),
            "the pass that ends the hold lists everything in full: ${f.adapter.listings}")

        now += 60 * 60_000L
        f.adapter.listings.clear()
        f.cloud.synchronize()
        assertTrue(f.adapter.listings.none { it.second == null }, "listed in full by the pass that ended the hold: ${f.adapter.listings}")
    }

    /**
     * #4299 follow-up: the per-folder watermarks of the versions before were kept in this device's clock (WebDAV times
     * converted to it); read in the listing's clock they could hide patches. They are never read: the first pass lists
     * in full, and they are removed.
     */
    @Test fun legacyDeviceClockWatermarksAreNotReadAndAreRemoved() = withFixture { f ->
        f.db.dao.removeConfig(PATCH_WATERMARKS_KEY)
        f.db.dao.setConfig(LEGACY_PATCH_WATERMARKS_KEY, formatPatchWatermarks(mapOf("remote-folder" to 100L)))
        f.cloud.synchronize()
        assertEquals(listOf(setOf("remote-folder") to null), f.adapter.listings.toList())
        assertNull(f.db.dao.getString(LEGACY_PATCH_WATERMARKS_KEY))
        assertEquals(1L, f.db.dao.lastPatchNum("remote-device"))
    }

    /**
     * #4299 follow-up: the categories sync at once, and each lists its device folders with at most
     * [MAX_PARALLEL_FOLDER_LISTINGS] listings in flight. The limit is one for the whole pass, not one per category
     * (Google Drive used to run one query per category).
     */
    @Test fun folderListingsOfAllCategoriesShareOneLimit() = withFixture { f ->
        val ids = (1..12).map { "f$it" }
        f.adapter.folders = ids.map { CloudFile(it, "$it-device", 0L, 1L, "sync-folder") }
        f.adapter.files = emptyList()
        val now = System.currentTimeMillis()
        val plans = DatabaseContainer.databaseAccessorsByCategory.getValue(SyncableDatabaseDefinition.READINGPLANS)
        plans.category.setSyncEnabled(f.settings, true)
        for (db in listOf(f.db, plans)) {
            db.dao.setConfig(SYNC_FOLDER_FILE_ID_KEY, "sync-folder")
            db.dao.setConfig(SYNC_DEVICE_FOLDER_FILE_ID_KEY, "device-folder")
            db.dao.setConfig(LAST_SYNCHRONIZED_KEY, now - 1_000L)
            // A bound of its own per folder: one listing each.
            db.dao.setConfig(PATCH_WATERMARKS_KEY, formatPatchWatermarks(ids.withIndex().associate { (i, id) -> id to 1_000L + i }))
            db.dao.setConfig(PATCH_FULL_LISTINGS_KEY, formatPatchWatermarks(ids.associateWith { now }))
            db.dao.clearLog()
        }
        f.adapter.listDelayMs = 100
        f.cloud.synchronize()
        assertEquals(24, f.adapter.listings.size, "both categories listed every folder: ${f.adapter.listings}")
        // At least 2: the listings do run at once (a limit of one, or listings run one by one, would also pass the cap).
        assertTrue(f.adapter.mostListingsAtOnce.get() in 2..MAX_PARALLEL_FOLDER_LISTINGS,
            "at most $MAX_PARALLEL_FOLDER_LISTINGS listings at once in the pass, was ${f.adapter.mostListingsAtOnce.get()}")
    }

    /**
     * #4299 follow-up review: a folder with no watermark (no patch listed there yet) is left out by its token, not
     * listed. That must not count as its daily full listing: otherwise each pass within the day pushed the due time on,
     * and a folder whose token never changes (an etag that does not propagate) was never listed again.
     */
    @Test fun folderLeftOutByItsTokenDoesNotCountAsListedInFull() = withFixture { f ->
        val base = System.currentTimeMillis()
        var now = base
        f.cloud.listingClockForTest = { now }
        f.adapter.folders += CloudFile("third-folder", "third-device", 0L, 1L, "sync-folder")
        f.adapter.folderTokens["third-folder"] = "t1"
        f.cloud.synchronize()
        now = base + 20 * 60 * 60_000L
        f.cloud.synchronize()
        assertEquals("t1", f.adapter.patchQueries.last().single { it.folderId == "third-folder" }.unchangedToken, "sanity: left out")

        now = base + 40 * 60 * 60_000L
        f.adapter.patchQueries.clear()
        f.cloud.synchronize()
        val q = f.adapter.patchQueries.first().single { it.folderId == "third-folder" }
        assertEquals(null to null, q.createdTimeAtLeast to q.unchangedToken, "due a day after its last real full listing")
    }
}
