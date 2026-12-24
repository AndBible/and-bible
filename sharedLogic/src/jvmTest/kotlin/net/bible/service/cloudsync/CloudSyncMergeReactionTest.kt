package net.bible.service.cloudsync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import net.bible.android.control.progress.ProgressChange
import net.bible.android.control.progress.ProgressControl
import net.bible.android.control.readingplan.CurrentReadingPlan
import net.bible.android.control.versification.BookInstallWatcher
import net.bible.android.database.DbDate
import net.bible.android.database.IdType
import net.bible.android.database.LogEntry
import net.bible.android.database.LogEntryTypes
import net.bible.android.database.SyncConfiguration
import net.bible.android.database.SyncableRoomDatabase
import net.bible.android.database.WorkspaceEntities
import net.bible.android.database.bookmarks.BookmarkEntities
import net.bible.android.database.mydocument.MyDocument
import net.bible.android.database.progress.MemorizedVerse
import net.bible.android.database.readingplan.ReadingPlanEntities.ReadingPlan
import net.bible.service.cloudsync.CloudSync.InitialOperation
import net.bible.service.cloudsync.documents.DocumentSync
import net.bible.service.cloudsync.documents.DocumentSyncSettings
import net.bible.service.cloudsync.ios.StubCoreStrings
import net.bible.service.common.ArchiveUtils
import net.bible.service.db.DatabaseContainer
import net.bible.service.db.FakeDatabaseHost
import net.bible.service.db.exec
import net.bible.service.db.newTestDir
import net.bible.service.db.readingplan.ReadingPlanRepository
import net.bible.service.db.useWriterConnectionMarked
import net.bible.sharedcore.cloud.DocumentSyncStarter
import net.bible.sharedcore.event.Subscription
import net.bible.sharedcore.platform.AppCoroutineScope
import net.bible.sharedcore.platform.AppEnvironment
import net.bible.sharedcore.platform.OrderedLauncher
import net.bible.sharedcore.platform.cloud.CloudFile
import net.bible.sharedcore.platform.cloud.DownloadProgressListener
import net.bible.sharedcore.platform.sync.SyncScheduler
import net.bible.sharedcore.ui.dialog.AppDialogController
import net.bible.sharedlogic.platform.AddonCatalog
import net.bible.sharedlogic.platform.LocalCalendar
import net.bible.sharedlogic.settings.DatabaseAppSettings
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.Sink
import okio.buffer
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What a join tells its listeners, and when (#4341): a merge applies the cloud's patches to the swapped-in cloud
 * database before the device's own rows are back, so nothing may react to that intermediate state. The reading-plan
 * reaction cleared the device's selected plan there.
 */
class CloudSyncMergeReactionTest {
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

    /** A cloud with one category folder: its initial file and one other device's patches. */
    private class Adapter : CloudAdapter {
        var folderName = ""
        var initial: Path? = null
        var patches = emptyList<Pair<CloudFile, Path>>()
        val corruptIds = mutableSetOf<String>()
        override val signedIn = true
        override suspend fun signIn() = true
        override suspend fun signOut() {}
        override suspend fun listFiles(parentsIds: List<String>?, name: String?, mimeType: String?, createdTimeAtLeast: Long?): List<CloudFile> = when {
            name == folderName -> listOf(CloudFile("sync-folder", name, 0L, 1L, "root"))
            name == INITIAL_BACKUP_FILENAME -> listOf(CloudFile("initial", name, 1L, 1L, "sync-folder"))
            name != null -> emptyList()
            else -> patches.map { it.first }.filter { (parentsIds == null || it.parentId in parentsIds) && (createdTimeAtLeast == null || it.createdTime > createdTimeAtLeast) }
        }
        override suspend fun getFolders(parentId: String) = listOf(CloudFile("remote-folder", "remote-device", 0L, 1L, "sync-folder"))
        override suspend fun download(id: String, sink: Sink, onProgress: DownloadProgressListener?) {
            sink.buffer().use { out ->
                if (id in corruptIds) out.writeUtf8("not a gzip patch")
                else FileSystem.SYSTEM.source(if (id == "initial") checkNotNull(initial) else patches.single { it.first.id == id }.second).use { out.writeAll(it) }
            }
        }
        override suspend fun createNewFolder(name: String, parentId: String?) = CloudFile("new-$name", name, 0L, 1L, parentId ?: "root")
        override suspend fun get(id: String) = CloudFile(id, id.removePrefix("new-"), 0L, 1L, "sync-folder")
        override suspend fun upload(name: String, file: Path, parentId: String) = CloudFile("up-$name", name, 1L, 1L, parentId)
        override suspend fun delete(id: String) {}
        override suspend fun isSyncFolderKnown(dbDef: SyncableDatabaseAccessor<*>, name: String, id: String) = true
        override suspend fun makeSyncFolderKnown(dbDef: SyncableDatabaseAccessor<*>, name: String, id: String) {}
        override suspend fun getConfigs(dbDef: SyncableDatabaseAccessor<*>) = emptyList<SyncConfiguration>()
    }

    private class Fixture(val cloud: CloudSync, val adapter: Adapter, val env: AppEnvironment, val settings: DatabaseAppSettings, private val dir: String) {
        val selection = CurrentReadingPlan(settings)
        val container get() = DatabaseContainer.instance
        val plans get() = container.readingPlanDb.readingPlanDao()
        fun db(c: SyncableDatabaseDefinition) = DatabaseContainer.databaseAccessorsByCategory.getValue(c)

        /**
         * Fills the cloud of [c] with an initial file holding [initial]'s rows and one patch for each of [patches]
         * (edit time to rows). They are written into the local database and taken from it, which is left empty.
         */
        suspend fun cloudHas(c: SyncableDatabaseDefinition, initial: suspend () -> Unit, vararg patches: Pair<Long, suspend () -> Unit>) {
            c.setSyncEnabled(settings, true)
            initial()
            db(c).dao.clearLog()
            db(c).localDb.useWriterConnectionMarked { it.exec("VACUUM;") }
            val gz = "$dir/cloud-initial.gz".toPath()
            ArchiveUtils.gzipFile(db(c).localDbPath.toPath(), gz)
            adapter.folderName = cloud.syncFolderName(db(c).categoryName)
            adapter.initial = gz
            adapter.patches = patches.mapIndexed { i, (at, edit) ->
                db(c).dao.clearLog()
                edit()
                val n = i + 1
                CloudFile("patch-$n", "$n.${db(c).version()}.sqlite3.gz", 1L, 200L + n, "remote-folder") to remotePatch(c, at)
            }
            db(c).localDb.useWriterConnectionMarked { conn -> c.tables.reversed().forEach { conn.exec("DELETE FROM ${it.tableName}") } }
            db(c).dao.clearLog()
            db(c).dao.removeConfig(LAST_PATCH_WRITTEN_KEY)
        }

        @Suppress("UNCHECKED_CAST")
        private suspend fun remotePatch(c: SyncableDatabaseDefinition, at: Long): Path {
            stampLog(c, at, "remote-device")
            db(c).dao.setConfig(LAST_PATCH_WRITTEN_KEY, 0L)
            val remote = (db(c) as SyncableDatabaseAccessor<SyncableRoomDatabase>).let {
                SyncableDatabaseAccessor(it.localDb, it.dbFactory, { error("unused") }, it.localDbPath, it.category, deviceId = "remote-device")
            }
            return checkNotNull(createPatchForDatabase(remote, env, false))
        }

        suspend fun stampLog(c: SyncableDatabaseDefinition, at: Long, device: String = "test-device") =
            db(c).localDb.useWriterConnectionMarked { it.exec("UPDATE LogEntry SET lastUpdated = $at, sourceDevice = '$device'") }

        suspend fun join(c: SyncableDatabaseDefinition, operation: InitialOperation) =
            db(c).let { cloud.executeJoin(it, cloud.probeJoin(it), operation, backgroundErrors = true) }
    }

    private fun withFixture(block: suspend (Fixture) -> Unit) = runTest {
        val hostField = DatabaseContainer::class.java.getDeclaredField("_host").apply { isAccessible = true }
        val instanceField = DatabaseContainer::class.java.getDeclaredField("_instance").apply { isAccessible = true }
        val previousHost = hostField.get(null)
        val previousInstance = instanceField.get(null)
        val previousReady = DatabaseContainer.ready
        val previousFactory = DatabaseContainer.containerFactory
        val dir = newTestDir()
        try {
            DatabaseContainer.detachInstanceForTest()
            DatabaseContainer.installHost(FakeDatabaseHost(dir))
            // A failed merge drops the instance: the next use reopens the files, as in production.
            DatabaseContainer.containerFactory = { runBlocking { DatabaseContainer.create() } }
            DatabaseContainer.ready = true
            val env = Environment(dir)
            val settings = DatabaseAppSettings({ DatabaseContainer.instance.settingsStore }, { true })
            val launcher = OrderedLauncher(backgroundScope)
            val docDb = { DatabaseContainer.instance.documentSyncDb }
            val docSettings = DocumentSyncSettings({ docDb().documentSyncPreferencesDao() },
                { docDb().cloudListingStateDao() }, { docDb().cloudDocumentSyncTimestampDao() }, launcher, env)
            val starter = object : DocumentSyncStarter {
                override fun pushDocuments(initials: List<String>) {}
                override fun start(push: List<String>, download: List<String>, remove: List<String>, purge: List<String>, uninstall: List<String>) {}
                override fun stop() {}
            }
            val adapter = Adapter()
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
            block(Fixture(cloud, adapter, env, settings, dir))
        } finally {
            try {
                withContext(NonCancellable) { DatabaseContainer.aiLifetime.replace { DatabaseContainer.dropInstanceWithoutOpeningOwned(it) } }
            } finally {
                DatabaseContainer.detachInstanceForTest()
                instanceField.set(null, previousInstance)
                hostField.set(null, previousHost)
                DatabaseContainer.containerFactory = previousFactory
                DatabaseContainer.ready = previousReady
                FileSystem.SYSTEM.deleteRecursively(dir.toPath())
            }
        }
    }

    private val readingPlans = SyncableDatabaseDefinition.READINGPLANS
    private val bookmarks = SyncableDatabaseDefinition.BOOKMARKS
    private val started = DbDate(1_700_000_000_000L)
    private val devicePlan = ReadingPlan(PLAN, started, 251)

    /** The cloud's initial file and its patch hold other plans; this device has [devicePlan] started and selected. */
    private suspend fun cloudOfOtherPlans(f: Fixture) {
        f.cloudHas(readingPlans, { f.plans.updatePlan(ReadingPlan("initial", started, 3)) },
            1000L to { f.plans.updatePlan(ReadingPlan("patched", started, 5)) },
            2000L to { f.plans.updatePlan(ReadingPlan("patched2", started, 7)) })
        f.plans.updatePlan(devicePlan)
        f.selection.select(PLAN)
    }

    private suspend fun <T> collecting(f: Fixture, c: SyncableDatabaseDefinition, seen: MutableList<T>, map: (Any) -> T, block: suspend () -> Unit) {
        val subscription: Subscription = when (c) {
            SyncableDatabaseDefinition.BOOKMARKS -> DatabaseContainer.bookmarksSynced.subscribe { seen += map(it) }
            SyncableDatabaseDefinition.WORKSPACES -> DatabaseContainer.workspacesSynced.subscribe { seen += map(it) }
            SyncableDatabaseDefinition.READINGPLANS -> DatabaseContainer.readingPlansSynced.subscribe { seen += map(it) }
            SyncableDatabaseDefinition.MYDOCUMENTS -> DatabaseContainer.myDocumentsSynced.subscribe { seen += map(it) }
            SyncableDatabaseDefinition.PROGRESS -> ProgressControl.changes.subscribe { if (it is ProgressChange.Synced) seen += map(it) }
            else -> error("${f.db(c).categoryName} has no listeners")
        }
        try { block() } finally { subscription.cancel() }
    }

    @Test fun mergeKeepsTheSelectedPlanItsStartDateAndDay() = withFixture { f ->
        cloudOfOtherPlans(f)

        f.join(readingPlans, InitialOperation.MERGE)

        assertEquals(PLAN, f.selection.code)
        assertEquals(devicePlan, f.plans.getPlan(PLAN))
        assertEquals(listOf(3, 5, 7), listOf("initial", "patched", "patched2").map { f.plans.getPlan(it)?.planCurrentDay }, "the cloud's plans are merged in")
    }

    @Test fun aMergeUndoneAfterThePatchesKeepsTheSelectedPlan() = withFixture { f ->
        for (stage in listOf("afterPatches", "afterMerge")) {
            cloudOfOtherPlans(f)
            var patched = false
            f.cloud.mergeStageHookForTest = {
                if (it == "afterPatches") patched = f.plans.getPlan("patched") != null
                if (it == stage) throw IOException("network down $stage")
            }
            val seen = CopyOnWriteArrayList<Any>()
            collecting(f, readingPlans, seen, { it }) {
                assertFailsWith<CancelStartedSync> { f.join(readingPlans, InitialOperation.MERGE) }
            }

            assertTrue(patched, "sanity: the patches were applied before the failure ($stage)")
            assertEquals(PLAN, f.selection.code, stage)
            assertEquals(devicePlan, f.plans.getPlan(PLAN), stage)
            assertNull(f.plans.getPlan("patched"), "sanity: the merge was undone ($stage)")
            assertEquals(emptyList<Any>(), seen, "an undone merge tells nobody ($stage)")
            f.plans.deletePlanInfo(PLAN)
        }
    }

    /** Patch 1 commits, patch 2 is damaged: the committed one is reported as soon as the apply fails (#4151). */
    @Test fun aMergeThatFailsOnALaterPatchKeepsTheSelectedPlan() = withFixture { f ->
        cloudOfOtherPlans(f)
        f.adapter.corruptIds += "patch-2"
        val seen = CopyOnWriteArrayList<Any>()
        collecting(f, readingPlans, seen, { it }) {
            assertTrue(runCatching { f.join(readingPlans, InitialOperation.MERGE) }.isFailure)
        }

        assertEquals(PLAN, f.selection.code)
        assertEquals(devicePlan, f.plans.getPlan(PLAN))
        assertEquals(emptyList<Any>(), seen)
    }

    /** A row with the start date an old version corrupted (1 ms) is healed when the plan is chosen again after the merge. */
    @Test fun aCorruptStartDateIsHealedFromTheKeptDayAfterAMerge() = withFixture { f ->
        cloudOfOtherPlans(f)
        f.plans.updatePlan(devicePlan.copy(planStartDate = DbDate(1L)))
        f.join(readingPlans, InitialOperation.MERGE)

        val dayMs = 24L * 60 * 60 * 1000
        val today = 1_800_000_000_000L
        val calendar = Proxy.newProxyInstance(LocalCalendar::class.java.classLoader, arrayOf(LocalCalendar::class.java)) { _, method, args ->
            check(method.name == "addDays") { method.name }
            (args[0] as Long) + (args[1] as Int) * dayMs
        } as LocalCalendar
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val repo = ReadingPlanRepository({ f.plans }, AppCoroutineScope(scope.coroutineContext), calendar, today = { DbDate(today) })
            // ReadingPlanControl.startReadingPlan: a plan with a start date is only selected, never restarted.
            assertEquals(DbDate(today - 250 * dayMs), repo.getStartDate(PLAN))
            assertEquals(251, repo.getCurrentDay(PLAN))
        } finally { scope.cancel() }
        assertEquals(DbDate(today - 250 * dayMs), f.plans.getPlan(PLAN)?.planStartDate, "stored")
    }

    /** Another device reset the plan after this device's last change to it: the merged data has no such plan. */
    @Test fun aMergedResetStillClearsTheSelection() = withFixture { f ->
        f.cloudHas(readingPlans, { f.plans.updatePlan(devicePlan) }, 2000L to { f.plans.deletePlanInfo(PLAN) })
        f.plans.updatePlan(devicePlan)
        f.stampLog(readingPlans, 1000L)
        f.selection.select(PLAN)

        val selectedWhenTold = CopyOnWriteArrayList<String>()
        collecting(f, readingPlans, selectedWhenTold, { f.selection.code }) { f.join(readingPlans, InitialOperation.MERGE) }

        assertNull(f.plans.getPlan(PLAN), "sanity: the reset won")
        assertEquals("", f.selection.code)
        assertEquals(listOf(""), selectedWhenTold, "the open reading-plan screens rely on the selection being cleared before they hear")
    }

    /** One row for the cloud's patch in every category that has listeners. */
    private suspend fun cloudWithOneRow(f: Fixture, c: SyncableDatabaseDefinition) = f.cloudHas(c, {}, 1000L to {
        when (c) {
            SyncableDatabaseDefinition.BOOKMARKS -> f.container.bookmarkDb.bookmarkDao().insert(BookmarkEntities.Label(name = "cloud"))
            SyncableDatabaseDefinition.WORKSPACES -> f.container.workspaceDb.workspaceDao().insertWorkspace(WorkspaceEntities.Workspace("cloud"))
            SyncableDatabaseDefinition.READINGPLANS -> f.plans.updatePlan(ReadingPlan("cloud", started))
            SyncableDatabaseDefinition.MYDOCUMENTS -> f.container.myDocumentDb.myDocumentDao().insert(MyDocument(name = "cloud", initials = "MyDoc_cloud"))
            else -> f.container.progressDb.progressDao().insertMemorizedVerse(MemorizedVerse(kjvOrdinal = 5))
        }
    })

    private val withListeners = listOf(bookmarks, SyncableDatabaseDefinition.WORKSPACES, readingPlans,
        SyncableDatabaseDefinition.MYDOCUMENTS, SyncableDatabaseDefinition.PROGRESS)

    @Test fun everyCategoryIsToldOnceAfterTheMerge() = withFixture { f ->
        for (c in withListeners) {
            cloudWithOneRow(f, c)
            var merged = false
            f.cloud.mergeStageHookForTest = { if (it == "afterMerge") merged = true }
            val seen = CopyOnWriteArrayList<Boolean>()
            collecting(f, c, seen, { merged }) { f.join(c, InitialOperation.MERGE) }
            assertEquals(listOf(true), seen, "${c.name}: told once, and only when the merge is complete")
        }
    }

    @Test fun noCategoryIsToldOfAnUndoneMerge() = withFixture { f ->
        for (c in withListeners) for (stage in listOf("afterPatches", "afterMerge")) {
            cloudWithOneRow(f, c)
            var reached = false
            f.cloud.mergeStageHookForTest = { if (it == stage) { reached = true; throw IOException("network down") } }
            val seen = CopyOnWriteArrayList<Any>()
            collecting(f, c, seen, { it }) { assertFailsWith<CancelStartedSync> { f.join(c, InitialOperation.MERGE) } }
            assertTrue(reached, "sanity: ${c.name} got as far as $stage")
            assertEquals(emptyList<Any>(), seen, "${c.name} $stage")
        }
    }

    /** The cloud deleted a label this device edited later: the merge keeps it, so no listener may hear it was deleted. */
    @Test fun aRowTheDeviceWonIsReportedAsItIsAfterTheMerge() = withFixture { f ->
        val dao = { f.container.bookmarkDb.bookmarkDao() }
        val kept = BookmarkEntities.Label(name = "kept")
        val gone = BookmarkEntities.Label(name = "gone")
        f.cloudHas(bookmarks, { dao().insert(kept); dao().insert(gone) }, 2000L to { dao().delete(kept); dao().delete(gone) })
        dao().insert(gone)
        f.stampLog(bookmarks, 1000L)
        dao().insert(kept.copy(name = "edited here"))
        val seen = CopyOnWriteArrayList<List<LogEntry>>()
        @Suppress("UNCHECKED_CAST")
        collecting(f, bookmarks, seen, { it as List<LogEntry> }) { f.join(bookmarks, InitialOperation.MERGE) }

        assertEquals("edited here", dao().labelById(kept.id)?.name)
        assertNull(dao().labelById(gone.id))
        val types = seen.single().filter { it.tableName == "Label" }.associate { it.entityId1 to it.type }
        assertEquals(mapOf<IdType, LogEntryTypes>(kept.id to LogEntryTypes.UPSERT, gone.id to LogEntryTypes.DELETE), types)
    }

    /** The reading-plan accessor with [reaction] in place of the production one. */
    @Suppress("UNCHECKED_CAST")
    private fun reactingWith(f: Fixture, reaction: suspend (List<LogEntry>) -> Unit): SyncableDatabaseAccessor<*> =
        (f.db(readingPlans) as SyncableDatabaseAccessor<SyncableRoomDatabase>).let {
            SyncableDatabaseAccessor(it.localDb, it.dbFactory, { it.resetLocalDb(); it.localDb }, it.localDbPath, it.category, reaction, it.deviceId)
        }

    private suspend fun assertMerged(f: Fixture) {
        assertNotNull(f.plans.getPlan("patched"), "the cloud's plans are there")
        assertEquals(devicePlan, f.plans.getPlan(PLAN))
        assertTrue(readingPlans.isSyncEnabled(f.settings))
        assertNotNull(f.db(readingPlans).dao.getString(SYNC_DEVICE_FOLDER_FILE_ID_KEY), "joined")
    }

    /** A reaction's failure is logged: it must neither undo the finished merge nor fail the join. */
    @Test fun aFailingReactionDoesNotUndoTheMerge() = withFixture { f ->
        cloudOfOtherPlans(f)
        var calls = 0
        val db = reactingWith(f) { calls++; throw IllegalStateException("reaction") }
        f.cloud.executeJoin(db, f.cloud.probeJoin(db), InitialOperation.MERGE, backgroundErrors = true)
        assertEquals(1, calls)
        assertMerged(f)
    }

    /** The pass is cancelled while the listeners are told: the merge they heard of must stand. */
    @Test fun aPassCancelledDuringTheReactionDoesNotUndoTheMerge() = withFixture { f ->
        cloudOfOtherPlans(f)
        lateinit var pass: Job
        var finished = false
        val db = reactingWith(f) { pass.cancel(); yield(); finished = true }
        pass = CoroutineScope(currentCoroutineContext()).launch {
            f.cloud.executeJoin(db, f.cloud.probeJoin(db), InitialOperation.MERGE, backgroundErrors = true)
        }
        pass.join()
        assertTrue(pass.isCancelled && finished)
        assertMerged(f)
    }

    /** "Copy from cloud": the check runs on the cloud's final rows, the plan's row coming only in the last patch. */
    @Test fun copyFromCloudKeepsTheSelectionOfAPlanTheCloudHas() = withFixture { f ->
        f.cloudHas(readingPlans, { f.plans.updatePlan(ReadingPlan("initial", started)) },
            1000L to { f.plans.updatePlan(ReadingPlan("patched", started)) },
            2000L to { f.plans.updatePlan(ReadingPlan(PLAN, started, 12)) })
        f.plans.updatePlan(devicePlan)
        f.selection.select(PLAN)
        val seen = CopyOnWriteArrayList<Any>()
        collecting(f, readingPlans, seen, { it }) {
            f.join(readingPlans, InitialOperation.FETCH_INITIAL)
            f.cloud.synchronize()
        }
        assertEquals(12, f.plans.getPlan(PLAN)?.planCurrentDay, "the cloud's data replaces the device's")
        assertEquals(PLAN, f.selection.code)
        assertEquals(1, seen.size)
    }

    /** "Copy from cloud" replaces the device's plans: one the cloud does not have is gone, and so is its selection. */
    @Test fun copyFromCloudClearsTheSelectionOfAPlanTheCloudLacks() = withFixture { f ->
        cloudOfOtherPlans(f)
        f.join(readingPlans, InitialOperation.FETCH_INITIAL)
        f.cloud.synchronize()
        assertNotNull(f.plans.getPlan("patched2"), "sanity: the patches applied")
        assertNull(f.plans.getPlan(PLAN))
        assertEquals("", f.selection.code)
    }

    private companion object { const val PLAN = "y1ntpspr" }
}
