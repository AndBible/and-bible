package net.bible.service.cloudsync

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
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
import kotlin.test.assertNotEquals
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

    /**
     * An in-memory cloud tree. [webDav] semantics: creating an existing folder returns it and an upload replaces a file
     * of the same name in the folder. Google Drive semantics (`webDav = false`): every create and upload makes a new
     * entry, names may repeat.
     */
    private class Cloud(private val dir: Path, private val webDav: Boolean) : CloudAdapter {
        private var nextId = 0
        private var clock = System.currentTimeMillis()
        val entries = mutableListOf<CloudFile>()
        val folderIds = mutableSetOf<String>()
        private val contents = mutableMapOf<String, Path>()
        /** Every upload in order, with the name of its parent folder. */
        val uploads = mutableListOf<Pair<String, CloudFile>>()
        /** Uploads that replaced an existing file of the same name. */
        val overwritten = mutableListOf<String>()

        fun name(id: String) = entries.first { it.id == id }.name

        override val signedIn = true
        override suspend fun signIn() = true
        override suspend fun signOut() {}
        override suspend fun listFiles(parentsIds: List<String>?, name: String?, mimeType: String?, createdTimeAtLeast: Long?): List<CloudFile> =
            entries.filter { e ->
                (parentsIds == null || e.parentId in parentsIds) && (name == null || e.name == name) &&
                    (mimeType == null || e.id in folderIds) && e.createdTime >= (createdTimeAtLeast ?: 0L) &&
                    (parentsIds == null || mimeType != null || e.id !in folderIds)
            }
        override suspend fun getFolders(parentId: String) = entries.filter { it.parentId == parentId && it.id in folderIds }
        override suspend fun download(id: String, sink: Sink, onProgress: DownloadProgressListener?) {
            sink.buffer().use { out -> FileSystem.SYSTEM.source(checkNotNull(contents[id])).use { out.writeAll(it) } }
        }
        override suspend fun createNewFolder(name: String, parentId: String?): CloudFile {
            val parent = parentId ?: "root"
            if (webDav) entries.firstOrNull { it.parentId == parent && it.name == name && it.id in folderIds }?.let { return it }
            return CloudFile("folder-${nextId++}", name, 0L, clock++, parent).also { entries += it; folderIds += it.id }
        }
        override suspend fun get(id: String): CloudFile = entries.first { it.id == id }
        override suspend fun upload(name: String, file: Path, parentId: String): CloudFile {
            val copy = dir / "cloud-${nextId}"
            FileSystem.SYSTEM.copy(file, copy)
            val existing = if (webDav) entries.firstOrNull { it.parentId == parentId && it.name == name } else null
            if (existing != null) {
                overwritten += "${name(parentId)}/$name"
                entries.remove(existing)
            }
            val created = CloudFile(existing?.id ?: "file-${nextId++}", name, FileSystem.SYSTEM.metadata(copy).size ?: 0L, clock++, parentId)
            entries += created
            contents[created.id] = copy
            uploads += name(parentId) to created
            return created
        }
        override suspend fun delete(id: String) {
            val gone = entries.filter { it.id == id || it.parentId == id }.map { it.id }.toSet()
            entries.removeAll { it.id in gone }
        }
        override suspend fun isSyncFolderKnown(dbDef: SyncableDatabaseAccessor<*>, name: String, id: String) = true
        override suspend fun makeSyncFolderKnown(dbDef: SyncableDatabaseAccessor<*>, name: String, id: String) {}
        override suspend fun getConfigs(dbDef: SyncableDatabaseAccessor<*>) = emptyList<SyncConfiguration>()
    }

    private class Fixture(val cloud: CloudSync, val adapter: Cloud, val db: SyncableDatabaseAccessor<*>, val container: DatabaseContainer, val env: AppEnvironment) {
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
            })
            documents = DocumentSync(env, CloudSyncProvider { cloud }, starter, watcher, docSettings, { error("no backup") })
            assertEquals(true, cloud.signIn())
            val db = DatabaseContainer.databaseAccessorsByCategory.getValue(SyncableDatabaseDefinition.BOOKMARKS)
            db.category.setSyncEnabled(settings, true)
            block(Fixture(cloud, adapter, db, container, env))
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

    /**
     * The merge variants pass without the #4298 fix too (code review of the fix): they do not reproduce the original
     * bug, they guard the merge path's join (its own device folder) against a regression.
     */
    @Test fun webDavRejoinWithMergeDoesNotReuseOldPatchNumbers() = withFixture(webDav = true) { f ->
        previousLife(f)
        rejoinThenEditAndSync(f, CloudSync.InitialOperation.MERGE)
        assertRejoinedCleanly(f)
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
     * A database restored on another phone (Android Auto Backup keeps the databases, the device identifier changes)
     * keeps its folder name and id: they, not the new identifier, decide where and from which number it uploads.
     */
    @Test fun restoredDatabaseKeepsItsFolderNameUnderANewIdentifier() = withFixture(webDav = true) { f ->
        f.cloud.executeJoin(f.db, f.cloud.probeJoin(f.db), CloudSync.InitialOperation.CREATE_NEW, backgroundErrors = true)
        val syncFolder = checkNotNull(f.db.dao.getString(SYNC_FOLDER_FILE_ID_KEY))
        val previous = "previous-phone-0123abcd"
        val folder = f.adapter.createNewFolder(previous, syncFolder)
        f.db.dao.clearSyncStatus()
        f.db.dao.setConfig(SYNC_DEVICE_FOLDER_NAME_KEY, previous)
        f.db.dao.setConfig(SYNC_DEVICE_FOLDER_FILE_ID_KEY, folder.id)
        (1L..3L).forEach { f.db.dao.addStatus(SyncStatus(previous, it, 1L, 1L)) }
        f.adapter.uploads.clear()
        f.dao.insert(BookmarkEntities.Label(name = "new-1"))
        f.cloud.synchronize()

        assertEquals(listOf(previous to "4.${f.db.version()}.sqlite3.gz"), f.adapter.uploads.map { it.first to it.second.name })
        assertEquals(previous, f.db.dao.getString(SYNC_DEVICE_FOLDER_NAME_KEY))
        assertNull(f.db.dao.lastPatchNum(f.env.deviceIdentifier))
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
}
