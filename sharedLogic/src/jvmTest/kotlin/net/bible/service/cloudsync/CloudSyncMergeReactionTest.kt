package net.bible.service.cloudsync

import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import net.bible.android.control.bookmark.BookmarkControl
import net.bible.android.control.bookmark.BookmarkJsActions
import net.bible.android.control.event.UserMessage
import net.bible.android.control.event.UserMessages
import net.bible.android.control.page.CurrentGeneralBookPage
import net.bible.android.control.page.CurrentPageManager
import net.bible.android.control.page.window.WindowControl
import net.bible.android.control.progress.ProgressChange
import net.bible.android.control.progress.ProgressControl
import net.bible.android.control.readingplan.CurrentReadingPlan
import net.bible.android.control.versification.BibleTraverser
import net.bible.android.control.versification.BookInstallWatcher
import net.bible.android.database.DbDate
import net.bible.android.database.IdType
import net.bible.android.database.LogEntry
import net.bible.android.database.LogEntryTypes
import net.bible.android.database.SyncConfiguration
import net.bible.android.database.SyncableRoomDatabase
import net.bible.android.database.WorkspaceEntities
import net.bible.android.database.bookmarks.BookmarkEntities
import net.bible.android.database.bookmarks.TextContentType
import net.bible.android.database.mydocument.MyDocumentDao
import net.bible.android.database.mydocument.MyDocumentDatabase
import net.bible.service.llm.agent.AgentContext
import net.bible.service.llm.agent.AgentExecutor
import net.bible.service.llm.agent.NoteEditorEntityType
import net.bible.android.database.mydocument.MyDocument
import net.bible.android.database.mydocument.MyDocumentContentType
import net.bible.android.database.mydocument.MyDocumentPage
import net.bible.android.database.mydocument.MyDocumentPageContent
import net.bible.android.database.progress.GlobalReadingProgressSettings
import net.bible.android.database.progress.MemorizedVerse
import net.bible.android.database.readingplan.ReadingPlanEntities.ReadingPlan
import net.bible.service.cloudsync.CloudSync.InitialOperation
import net.bible.service.cloudsync.canonical.canonicalReadingPlanId
import net.bible.service.cloudsync.documents.DocumentSync
import net.bible.service.cloudsync.documents.DocumentSyncSettings
import net.bible.service.cloudsync.ios.StubCoreStrings
import net.bible.service.common.ArchiveUtils
import net.bible.service.common.ReadingProgressSettings
import net.bible.service.common.ReadingProgressSettingsStore
import net.bible.service.common.RecentDocumentsStore
import net.bible.service.db.DatabaseContainer
import net.bible.service.db.FakeDatabaseHost
import net.bible.service.db.InterruptedMergeRecovery
import net.bible.service.db.DamagedDatabaseFileException
import net.bible.service.db.MERGE_ORIGINAL_SUFFIX
import net.bible.service.db.MERGE_PARTIAL_SUFFIX
import net.bible.service.db.MergeNote
import net.bible.service.db.sqliteConnectionDecoratorForTest
import net.bible.service.db.exec
import net.bible.service.db.newTestDir
import net.bible.service.db.openSqlite
import net.bible.service.db.queryLong
import net.bible.service.db.readingplan.ReadingPlanRepository
import net.bible.service.db.useWriterConnectionMarked
import net.bible.service.download.FakeBookFactory
import net.bible.service.sword.mydocument.MyDocumentBookManager
import net.bible.service.sword.mydocument.MyDocumentChange
import net.bible.service.sword.mydocument.myDocumentId
import net.bible.sharedcore.cloud.DocumentSyncStarter
import net.bible.sharedcore.event.Subscription
import net.bible.sharedcore.log.Log
import net.bible.sharedcore.platform.AppCoroutineScope
import net.bible.sharedcore.platform.AppEnvironment
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.platform.OrderedLauncher
import net.bible.sharedcore.platform.cloud.CloudFile
import net.bible.sharedcore.platform.cloud.DownloadProgressListener
import net.bible.sharedcore.platform.sync.SyncScheduler
import net.bible.sharedcore.ui.dialog.AppDialogController
import net.bible.sharedcore.ui.dialog.AppDialogRequest
import net.bible.sharedcore.ui.dialog.AppDialogResult
import net.bible.sharedlogic.platform.AddonCatalog
import net.bible.sharedlogic.platform.LocalCalendar
import net.bible.sharedlogic.platform.MyDocumentStoreEdge
import net.bible.sharedlogic.platform.PlatformLocales
import net.bible.sharedlogic.platform.desktop.DesktopPlatformLocales
import net.bible.sharedlogic.platform.host.HostMyDocumentStoreEdge
import net.bible.sharedlogic.settings.DatabaseAppSettings
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.Sink
import okio.buffer
import org.crosswire.jsword.book.Books
import org.koin.core.context.loadKoinModules
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * What a join tells its listeners, and when (#4341): a merge applies the cloud's patches to the swapped-in cloud
 * database before the device's own rows are back, so nothing may react to that intermediate state. The reading-plan
 * reaction cleared the device's selected plan there.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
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

    /** One category's cloud folder ([id]): its initial file and one other device's patches. */
    private class Cloud(val id: String, val initial: Path, val patches: List<Pair<CloudFile, Path>>)

    /** The category folders by their name; a patch in [hiddenIds] is missing from the listings, one in [corruptIds] is damaged. */
    private class Adapter : CloudAdapter {
        val clouds: MutableMap<String, Cloud> = java.util.concurrent.ConcurrentHashMap()
        val corruptIds = mutableSetOf<String>()
        val hiddenIds = mutableSetOf<String>()
        var onListFolders: () -> Unit = {}
        /** Called before a category's initial file ([parentId]: its cloud folder) is downloaded; a throw is a network failure. */
        var beforeInitialDownload: suspend (parentId: String) -> Unit = {}
        /** The cloud folders whose join has begun: a merge asks for the database replace right after this. */
        val joining: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        override val signedIn = true
        override suspend fun signIn() = true
        override suspend fun signOut() {}
        override suspend fun listFiles(parentsIds: List<String>?, name: String?, mimeType: String?, createdTimeAtLeast: Long?): List<CloudFile> = when {
            name != null && clouds.containsKey(name) -> listOf(CloudFile(clouds.getValue(name).id, name, 0L, 1L, "root"))
            name == INITIAL_BACKUP_FILENAME -> clouds.values.filter { parentsIds == null || it.id in parentsIds }.map { CloudFile("initial-${it.id}", name, 1L, 1L, it.id) }
            name != null -> emptyList()
            else -> clouds.values.flatMap { it.patches }.map { it.first }.filter {
                it.id !in hiddenIds && (parentsIds == null || it.parentId in parentsIds) && (createdTimeAtLeast == null || it.createdTime > createdTimeAtLeast)
            }
        }
        override suspend fun getFolders(parentId: String): List<CloudFile> {
            onListFolders()
            return listOf(CloudFile("remote-$parentId", "remote-device", 0L, 1L, parentId))
        }
        override suspend fun download(id: String, sink: Sink, onProgress: DownloadProgressListener?) {
            if (id.startsWith("initial-")) beforeInitialDownload(id.removePrefix("initial-"))
            sink.buffer().use { out ->
                if (id in corruptIds) out.writeUtf8("not a gzip patch")
                else {
                    val file = clouds.values.firstOrNull { "initial-${it.id}" == id }?.initial
                        ?: clouds.values.flatMap { it.patches }.single { it.first.id == id }.second
                    FileSystem.SYSTEM.source(file).use { out.writeAll(it) }
                }
            }
        }
        override suspend fun createNewFolder(name: String, parentId: String?) = CloudFile("new-$name", name, 0L, 1L, parentId ?: "root")
        override suspend fun get(id: String) = CloudFile(id, id.removePrefix("new-"), 0L, 1L, "parent")
        /** Counts the rows of a sync configuration key in the last uploaded initial file. */
        var uploadedInitialConfig: ((key: String) -> Long?)? = null
        override suspend fun upload(name: String, file: Path, parentId: String): CloudFile {
            if (name == INITIAL_BACKUP_FILENAME) {
                val copy = "$file.uploaded".toPath()
                ArchiveUtils.gunzipFile(file, copy)
                uploadedInitialConfig = { key -> openSqlite(copy.toString()).use { it.queryLong("SELECT COUNT(*) FROM SyncConfiguration WHERE keyName = '$key'") } }
            }
            return CloudFile("up-$name", name, 1L, 1L, parentId)
        }
        override suspend fun delete(id: String) {}
        override suspend fun isSyncFolderKnown(dbDef: SyncableDatabaseAccessor<*>, name: String, id: String) = true
        override suspend fun makeSyncFolderKnown(dbDef: SyncableDatabaseAccessor<*>, name: String, id: String) { joining += id }
        override suspend fun getConfigs(dbDef: SyncableDatabaseAccessor<*>) = emptyList<SyncConfiguration>()
    }

    private class Fixture(val cloud: CloudSync, val dialogs: AppDialogController, val scope: CoroutineScope, val adapter: Adapter, val env: AppEnvironment, val settings: DatabaseAppSettings, private val dir: String) {
        val selection = CurrentReadingPlan(settings)
        val container get() = DatabaseContainer.instance
        val documents get() = container.myDocumentDb.myDocumentDao()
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
            val gz = "$dir/cloud-initial-${c.name}.gz".toPath()
            ArchiveUtils.gzipFile(db(c).localDbPath.toPath(), gz)
            val folder = "sync-${c.name}"
            adapter.clouds[cloud.syncFolderName(db(c).categoryName)] = Cloud(folder, gz, patches.mapIndexed { i, (at, edit) ->
                db(c).dao.clearLog()
                edit()
                val n = i + 1
                CloudFile("${c.name}-patch-$n", "$n.${db(c).version()}.sqlite3.gz", 1L, 200L + n, "remote-$folder") to remotePatch(c, at)
            })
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
        val documentScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        Dispatchers.setMain(Dispatchers.Unconfined) // the manager's initializer reads Dispatchers.Main
        val previousDispatcher = MyDocumentBookManager.mainDispatcher
        val previousLauncher = runCatching { MyDocumentBookManager.launcher }.getOrNull()
        try {
            MyDocumentBookManager.mainDispatcher = Dispatchers.Unconfined
            MyDocumentBookManager.launcher = OrderedLauncher(documentScope)
            startKoin { modules(module {
                single<PlatformLocales> { DesktopPlatformLocales() }
                single<MyDocumentStoreEdge> { HostMyDocumentStoreEdge }
                single { ReadingProgressSettingsStore(OrderedLauncher(documentScope), { DatabaseContainer.instance.progressDb.globalReadingProgressSettingsDao() }) }
            }) }
            DatabaseContainer.detachInstanceForTest()
            DatabaseContainer.installHost(FakeDatabaseHost(dir))
            // A replace that fails without putting the data back drops the instance: the next use reopens the files, as in production.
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
            val dialogs = AppDialogController()
            val cloud = CloudSync(dialogs, StubCoreStrings(), env, settings, object : CloudAdapterFactory {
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
            block(Fixture(cloud, dialogs, backgroundScope, adapter, env, settings, dir))
        } finally {
            MyDocumentBookManager.launcher.join(DOCUMENT_KEY)
            MyDocumentBookManager.clear()
            documentScope.cancel()
            MyDocumentBookManager.mainDispatcher = previousDispatcher
            // Without a previous one ours stays: its scope is cancelled, so later events of this JVM do nothing.
            previousLauncher?.let { MyDocumentBookManager.launcher = it }
            stopKoin()
            Dispatchers.resetMain()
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
    private val documents = SyncableDatabaseDefinition.MYDOCUMENTS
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
        f.adapter.corruptIds += "READINGPLANS-patch-2"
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

    /** The pass is cancelled between the finished merge and the notification: the merge stands, so the listeners must hear. */
    @Test fun aPassCancelledRightAfterTheMergeStillTellsTheListeners() = withFixture { f ->
        cloudOfOtherPlans(f)
        lateinit var pass: Job
        f.cloud.mergeStageHookForTest = { if (it == "afterMerge") pass.cancel() }
        val seen = CopyOnWriteArrayList<Any>()
        collecting(f, readingPlans, seen, { it }) {
            pass = CoroutineScope(currentCoroutineContext() + SupervisorJob()).launch { f.join(readingPlans, InitialOperation.MERGE) }
            pass.join()
        }
        assertTrue(pass.isCancelled)
        assertMerged(f)
        assertEquals(1, seen.size)
    }

    /** #4480: databases that are opened during a merge (another thread) do not take it for one that was cut off. */
    @Test fun anOpeningDuringTheMergeLeavesItsCopyAlone() = withFixture { f ->
        for (fails in listOf(true, false)) {
            cloudOfOtherPlans(f)
            val copy = (f.db(readingPlans).localDbPath + MERGE_ORIGINAL_SUFFIX).toPath()
            val copyStayed = mutableMapOf<String, Boolean>()
            f.cloud.mergeStageHookForTest = {
                if (it in listOf("afterPristine", "swapped", "afterPatches", "afterMerge")) {
                    InterruptedMergeRecovery.ofApp().recoverAll()
                    // Only the first "swapped": the second one is the failed merge itself moving its copy back.
                    copyStayed.getOrPut(it) { FileSystem.SYSTEM.exists(copy) }
                }
                if (fails && it == "afterMerge") throw IOException("network down")
            }
            if (fails) assertFailsWith<CancelStartedSync> { f.join(readingPlans, InitialOperation.MERGE) }
            else f.join(readingPlans, InitialOperation.MERGE)
            f.cloud.mergeStageHookForTest = null

            assertEquals(listOf("afterPristine", "swapped", "afterPatches", "afterMerge").associateWith { true }, copyStayed)
            assertFalse(FileSystem.SYSTEM.exists(copy), "the merge deletes its copy itself")
            if (fails) {
                assertEquals(devicePlan, f.plans.getPlan(PLAN))
                assertNull(f.plans.getPlan("patched"), "the cloud's data is out again")
            } else assertMerged(f)
        }
    }

    private fun filesBeside(f: Fixture) = f.db(readingPlans).localDbPath.toPath().let { db ->
        FileSystem.SYSTEM.list(db.parent!!).map { it.name }.filter { it.startsWith(db.name + ".merge-") }
    }

    /** #4480: a copy that is torn has the right size. It must fail the merge while the device's database is still in place. */
    @Test fun aDamagedCopyFailsTheMergeBeforeAnythingIsReplaced() = withFixture { f ->
        cloudOfOtherPlans(f)
        val stages = mutableListOf<String>()
        f.cloud.mergeStageHookForTest = { stage ->
            stages += stage
            if (stage == "copied") FileSystem.SYSTEM.openReadWrite((f.db(readingPlans).localDbPath + MERGE_PARTIAL_SUFFIX).toPath(), mustExist = true).use {
                val size = it.size()
                it.write(4096, ByteArray(4096) { 0x55 }, 0, 4096) // the second page
                assertEquals(size, it.size(), "sanity: the size does not tell")
            }
        }
        val before = f.container
        assertFailsWith<DamagedDatabaseFileException> { f.join(readingPlans, InitialOperation.MERGE) }

        assertEquals("copied", stages.last())
        assertSame(before, f.container)
        assertEquals(devicePlan, f.plans.getPlan(PLAN))
        assertEquals(emptyList(), filesBeside(f))
        assertFalse(readingPlans.isSyncEnabled(f.settings))
    }

    @Test fun theCopyIsTheDatabaseByteForByteWithNothingBesideIt() = withFixture { f ->
        cloudOfOtherPlans(f)
        var checked = false
        f.cloud.mergeStageHookForTest = {
            if (it == "afterPristine") {
                val live = f.db(readingPlans).localDbPath
                assertEquals(FileSystem.SYSTEM.read(live.toPath()) { readByteString() }, FileSystem.SYSTEM.read((live + MERGE_ORIGINAL_SUFFIX).toPath()) { readByteString() })
                assertEquals(listOf(live.toPath().name + MERGE_ORIGINAL_SUFFIX), filesBeside(f))
                checked = true
            }
        }
        f.join(readingPlans, InitialOperation.MERGE)
        assertTrue(checked)
        assertMerged(f)
    }

    /** #4480: bookmarks and reading plans are written during a merge too; a write during the copy would tear it. */
    @Test fun aWriteDuringTheCopyWaitsForItsEnd() = withFixture { f ->
        cloudOfOtherPlans(f)
        var write: Job? = null
        var writtenDuringTheCopy: Boolean? = null
        f.cloud.mergeStageHookForTest = { stage ->
            if (stage == "copying") {
                val dao = f.plans
                write = CoroutineScope(Dispatchers.Default).launch { dao.updatePlan(ReadingPlan("meanwhile", started)) }
                withContext(Dispatchers.Default) { delay(500) }
                writtenDuringTheCopy = write!!.isCompleted
            }
            if (stage == "copied") withContext(Dispatchers.Default) { withTimeout(30_000) { write!!.join() } }
        }
        f.join(readingPlans, InitialOperation.MERGE)
        assertEquals(false, writtenDuringTheCopy)
        assertMerged(f)
    }

    /** #4480: the merge fails and so does putting the data back: the next opening, without a restart of the app, does it. */
    @Test fun dataThatAFailedMergeCouldNotPutBackIsBackAtTheNextOpening() = withFixture { f ->
        cloudOfOtherPlans(f)
        val copy = (f.db(readingPlans).localDbPath + MERGE_ORIGINAL_SUFFIX).toPath()
        var diskFails = false
        var refused = 0
        val previousDecorator = sqliteConnectionDecoratorForTest
        sqliteConnectionDecoratorForTest = { path, connection ->
            if (diskFails && path.toPath() == copy) { refused++; connection.close(); throw IOException("the disk fails") }
            previousDecorator?.invoke(path, connection) ?: connection
        }
        // The sync switch is written while the copy cannot be read: that must not open the databases for good.
        f.cloud.mergeStageHookForTest = { if (it == "afterPatches") { diskFails = true; throw IOException("network down") } }
        val before = f.container
        try { assertFailsWith<CancelStartedSync> { f.join(readingPlans, InitialOperation.MERGE) } } finally { sqliteConnectionDecoratorForTest = previousDecorator }
        assertTrue(refused > 0, "sanity: putting the data back failed")
        assertTrue(FileSystem.SYSTEM.exists(copy), "sanity: the copy waits")

        assertTrue(f.container !== before, "the databases were closed")
        assertEquals(devicePlan, f.plans.getPlan(PLAN))
        assertNull(f.plans.getPlan("patched"), "the cloud's data is out")
        assertFalse(FileSystem.SYSTEM.exists(copy))
        assertFalse(readingPlans.isSyncEnabled(f.settings))
        assertEquals(MergeNote.Kind.PUT_BACK, InterruptedMergeRecovery.ofApp().readNote(f.db(readingPlans).category.filename)?.kind)
    }

    // --- The cloud has only its initial file (#4370) ---

    private suspend fun addDocument(f: Fixture, initials: String, content: String, name: String = initials, id: IdType = IdType(), pageId: IdType = IdType()) = MyDocument(id = id, name = name, initials = initials).also {
        f.documents.insert(it)
        f.documents.insertPageWithContent(
            MyDocumentPage(id = pageId, documentId = it.id, title = "Page", pageKey = "page", contentType = MyDocumentContentType.OSIS, orderNumber = 0), content)
    }

    /** What the document chooser offers and what opening the document's page shows; null when it is not registered. */
    private suspend fun shownContent(initials: String): String? {
        MyDocumentBookManager.launcher.join(DOCUMENT_KEY)
        val book = Books.installed().getBook(initials) ?: return null
        return book.getRawText(book.getKey("page"))
    }

    /** The cloud's initial file has a document of its own and one with the initials of a local one; one is only here. */
    private suspend fun documentsOnBothSides(f: Fixture, vararg patches: Pair<Long, suspend () -> Unit>): MyDocument {
        lateinit var cloudShared: MyDocument
        f.cloudHas(documents, { addDocument(f, "MyDoc_cloud", "cloud text"); cloudShared = addDocument(f, "MyDoc_shared", "cloud shared") }, *patches)
        addDocument(f, "MyDoc_shared", "local shared")
        addDocument(f, "MyDoc_local", "local text")
        MyDocumentBookManager.registerAllDocuments()
        assertEquals("local shared", shownContent("MyDoc_shared"), "sanity")
        assertNull(shownContent("MyDoc_cloud"), "sanity")
        return cloudShared
    }

    @Test fun mergeWithOnlyAnInitialFileRegistersTheCloudsDocuments() = withFixture { f ->
        val cloudShared = documentsOnBothSides(f)
        val updated = CopyOnWriteArrayList<String>()
        val changes = MyDocumentBookManager.changes.subscribe { if (it is MyDocumentChange.DocumentUpdated) updated += it.initials }
        try { f.join(documents, InitialOperation.MERGE) } finally { MyDocumentBookManager.launcher.join(DOCUMENT_KEY); changes.cancel() }

        assertEquals("cloud text", shownContent("MyDoc_cloud"))
        assertEquals("local text", shownContent("MyDoc_local"))
        assertEquals(cloudShared.id, f.documents.documentByInitials("MyDoc_shared")?.id, "sanity: the local document moved to the cloud's id")
        assertEquals(cloudShared.id, Books.installed().getBook("MyDoc_shared")?.myDocumentId)
        assertEquals("local shared", shownContent("MyDoc_shared"), "the merge keeps the device's later page")
        assertEquals(listOf("MyDoc_cloud", "MyDoc_local", "MyDoc_shared"), updated.sorted(), "open views and caches of every document hear once")
    }

    /** The rows of the initial file are not in the list of changes, so a patch about another document must not hide them. */
    private suspend fun documentsOfTheInitialFileAreRefreshed(f: Fixture, operation: InitialOperation) {
        documentsOnBothSides(f, 1000L to { addDocument(f, "MyDoc_patched", "patched text") })
        val updated = CopyOnWriteArrayList<String>()
        val changes = MyDocumentBookManager.changes.subscribe { if (it is MyDocumentChange.DocumentUpdated) updated += it.initials }
        try {
            f.join(documents, operation)
            f.cloud.synchronize()
        } finally { MyDocumentBookManager.launcher.join(DOCUMENT_KEY); changes.cancel() }
        assertEquals("patched text", shownContent("MyDoc_patched"))
        assertEquals(1, updated.count { it == "MyDoc_shared" }, "$updated")
        assertEquals(1, updated.count { it == "MyDoc_patched" }, "$updated")
    }

    @Test fun mergeRefreshesTheInitialFilesDocumentsAlsoWithPatches() = withFixture { documentsOfTheInitialFileAreRefreshed(it, InitialOperation.MERGE) }

    @Test fun copyRefreshesTheInitialFilesDocumentsAlsoWithPatches() = withFixture { documentsOfTheInitialFileAreRefreshed(it, InitialOperation.FETCH_INITIAL) }

    @Test fun copyFromCloudWithOnlyAnInitialFileMatchesTheDocumentsToTheCloud() = withFixture { f ->
        val cloudShared = documentsOnBothSides(f)
        f.join(documents, InitialOperation.FETCH_INITIAL)
        f.cloud.synchronize()

        assertEquals("cloud text", shownContent("MyDoc_cloud"))
        assertEquals(cloudShared.id, Books.installed().getBook("MyDoc_shared")?.myDocumentId)
        assertEquals("cloud shared", shownContent("MyDoc_shared"))
        assertNull(shownContent("MyDoc_local"), "the cloud does not have it")
        assertEquals(setOf("MyDoc_cloud", "MyDoc_shared"), MyDocumentBookManager.registeredInitials)
    }

    @Test fun copyFromCloudWithOnlyAnInitialFileClearsTheSelectionOfAPlanTheCloudLacks() = withFixture { f ->
        f.cloudHas(readingPlans, { f.plans.updatePlan(ReadingPlan("initial", started)) })
        f.plans.updatePlan(devicePlan)
        f.selection.select(PLAN)
        val seen = CopyOnWriteArrayList<String>()
        collecting(f, readingPlans, seen, { f.selection.code }) {
            f.join(readingPlans, InitialOperation.FETCH_INITIAL)
            assertEquals(PLAN, f.selection.code, "the change files are not looked at yet")
            f.cloud.synchronize()
            f.cloud.synchronize()
        }
        assertEquals("", f.selection.code)
        assertEquals(listOf(""), seen, "told once, after the check; an ordinary pass without changes tells nobody")
    }

    /** The read counts depend on the active cycle: whoever re-reads them on the event must see the cloud's cycle. */
    @Test fun theCloudsActiveCycleIsLoadedBeforeTheProgressViewsHearOfAMerge() = withFixture { f ->
        val progress = SyncableDatabaseDefinition.PROGRESS
        f.cloudHas(progress, { f.container.progressDb.globalReadingProgressSettingsDao().set(GlobalReadingProgressSettings(activeCycle = 3)) })
        ReadingProgressSettings.reloadAfterSync()
        assertEquals(0, ReadingProgressSettings.activeCycle, "sanity")
        val seen = CopyOnWriteArrayList<Pair<Int, ProgressChange>>()
        collecting(f, progress, seen, { ReadingProgressSettings.activeCycle to it as ProgressChange }) { f.join(progress, InitialOperation.MERGE) }
        assertEquals(listOf<Pair<Int, ProgressChange>>(3 to ProgressChange.Synced(readStatus = true, memorization = true, settings = true)), seen)
    }

    /** The app is left during the first download after a copy: the next pass tells of the copy, also without any patch. */
    @Test fun aCopyWhoseFirstDownloadWasCancelledIsToldByTheNextPass() = withFixture { f ->
        documentsOnBothSides(f)
        f.join(documents, InitialOperation.FETCH_INITIAL)
        lateinit var pass: Job
        f.adapter.onListFolders = { pass.cancel() }
        val seen = CopyOnWriteArrayList<Any>()
        collecting(f, documents, seen, { it }) {
            pass = CoroutineScope(currentCoroutineContext() + SupervisorJob()).launch { f.cloud.synchronize() }
            pass.join()
            assertTrue(pass.isCancelled)
            assertEquals(emptyList<Any>(), seen, "a cancelled pass tells nobody")
            f.adapter.onListFolders = {}
            f.cloud.synchronize()
        }
        assertEquals("cloud text", shownContent("MyDoc_cloud"))
        assertNull(shownContent("MyDoc_local"))
        assertEquals(1, seen.size)
    }

    @Test fun aMergeUndoneWithOnlyAnInitialFileChangesNothing() = withFixture { f ->
        documentsOnBothSides(f)
        val before = MyDocumentBookManager.registeredInitials
        val book = Books.installed().getBook("MyDoc_shared")
        f.cloud.mergeStageHookForTest = { if (it == "afterMerge") throw IOException("network down") }
        val seen = CopyOnWriteArrayList<Any>()
        collecting(f, documents, seen, { it }) { assertFailsWith<CancelStartedSync> { f.join(documents, InitialOperation.MERGE) } }

        assertEquals(emptyList<Any>(), seen)
        assertEquals(before, MyDocumentBookManager.registeredInitials)
        assertSame(book, Books.installed().getBook("MyDoc_shared"))
        assertEquals("local shared", shownContent("MyDoc_shared"))
    }

    // --- Another category waits while a merge fails (#4371) ---

    /** A label and a reading plan on this device (named "device") and others in the cloud's initial files (named "cloud"). */
    private suspend fun labelsAndPlansOnBothSides(f: Fixture) {
        f.cloudHas(bookmarks, { f.container.bookmarkDb.bookmarkDao().insert(BookmarkEntities.Label(name = "cloud")) })
        f.cloudHas(readingPlans, { f.plans.updatePlan(ReadingPlan("cloud", started)) })
        f.container.bookmarkDb.bookmarkDao().insert(BookmarkEntities.Label(name = "device"))
        f.plans.updatePlan(ReadingPlan("device", started))
    }

    private suspend fun hasRow(f: Fixture, c: SyncableDatabaseDefinition, name: String): Boolean =
        if (c == bookmarks) f.container.bookmarkDb.bookmarkDao().allLabelsSortedByName().any { it.name == name } else f.plans.getPlan(name) != null

    /** A whole pass that joins the categories of [choices] as chosen; returns the errors it showed. */
    private suspend fun passWithChoices(f: Fixture, choices: Map<SyncableDatabaseDefinition, String>): List<UserMessage.ErrorNotification> {
        val messages = CopyOnWriteArrayList<UserMessage>()
        val subscription = UserMessages.messages.subscribe { messages.add(it) }
        val responder = CoroutineScope(Dispatchers.Default).launch {
            f.dialogs.pending.filterNotNull().collect { f.dialogs.respond(it.id, AppDialogResult.SyncJoinChoices(choices.mapKeys { (c, _) -> c.name })) }
        }
        try { withContext(Dispatchers.Default) { withTimeout(60_000) { f.cloud.synchronize() } } }
        finally { responder.cancel(); subscription.cancel() }
        return messages.filterIsInstance<UserMessage.ErrorNotification>()
    }

    private suspend fun assertUndone(f: Fixture, c: SyncableDatabaseDefinition, errors: List<UserMessage.ErrorNotification>) {
        assertEquals(1, errors.size, "the failed merge is told: $errors")
        assertFalse(c.isSyncEnabled(f.settings), "${c.name} is off")
        assertNull(f.db(c).dao.getString(SYNC_FOLDER_FILE_ID_KEY))
        assertTrue(hasRow(f, c, "device"), "${c.name} has its own data back")
        assertFalse(hasRow(f, c, "cloud"), "and nothing of the cloud's")
    }

    private suspend fun assertJoined(f: Fixture, c: SyncableDatabaseDefinition, keepsDeviceRow: Boolean) {
        assertTrue(c.isSyncEnabled(f.settings), "${c.name} stays on")
        assertNotNull(f.db(c).dao.getString(SYNC_DEVICE_FOLDER_FILE_ID_KEY), "${c.name} is joined")
        assertTrue(hasRow(f, c, "cloud"))
        assertEquals(keepsDeviceRow, hasRow(f, c, "device"))
    }

    private suspend fun awaitThat(condition: () -> Boolean) = withTimeout(30_000) { while (!condition()) delay(10) }

    /** Rows in the open databases are in the files too: the app does not go on with a replaced file. */
    private suspend fun assertEditSurvivesAReopen(f: Fixture) {
        f.container.bookmarkDb.bookmarkDao().insert(BookmarkEntities.Label(name = "later"))
        f.plans.updatePlan(ReadingPlan("later", started))
        withContext(NonCancellable) { DatabaseContainer.aiLifetime.replace { DatabaseContainer.dropInstanceWithoutOpeningOwned(it) } }
        assertTrue(hasRow(f, bookmarks, "later"))
        assertTrue(hasRow(f, readingPlans, "later"))
    }

    @Test fun aFailedMergeLeavesAWaitingMergeAlone() = withFixture { f ->
        labelsAndPlansOnBothSides(f)
        val both = listOf(bookmarks, readingPlans)
        val failed = AtomicReference<String?>(null) // the folder of whichever merge came first
        f.adapter.beforeInitialDownload = { folder ->
            if (failed.compareAndSet(null, folder)) {
                awaitThat { f.adapter.joining.size == 2 }
                delay(200) // the other merge reaches the database replace this one holds
                throw IOException("network down")
            }
        }
        val before = f.container
        val errors = passWithChoices(f, both.associateWith { "merge" })

        val (undone, waiting) = both.partition { "sync-${it.name}" == failed.get() }.let { it.first.single() to it.second.single() }
        assertUndone(f, undone, errors)
        assertJoined(f, waiting, keepsDeviceRow = true)
        assertSame(before, f.container, "the databases of the other categories stay open")
        assertEditSurvivesAReopen(f)
    }

    @Test fun aFailedMergeLeavesAWaitingCopyFromCloudAlone() = withFixture { f ->
        labelsAndPlansOnBothSides(f)
        val merging = AtomicBoolean(false)
        val copyDownloaded = AtomicBoolean(false)
        f.adapter.beforeInitialDownload = { folder ->
            if (folder == "sync-${readingPlans.name}") {
                merging.set(true)
                awaitThat { copyDownloaded.get() }
                delay(500) // the copy has its file and waits for the database replace this merge holds
                throw IOException("network down")
            } else {
                awaitThat { merging.get() }
                copyDownloaded.set(true)
            }
        }
        val before = f.container
        val errors = passWithChoices(f, mapOf(readingPlans to "merge", bookmarks to "fetch"))

        assertUndone(f, readingPlans, errors)
        assertJoined(f, bookmarks, keepsDeviceRow = false)
        assertSame(before, f.container, "the databases of the other categories stay open")
        assertEditSurvivesAReopen(f)
    }

    /**
     * The swap inside a merge fails half-way (a full disk): its own replace drops the databases, and the app may open them
     * again before the restore puts this device's file back. Those hold a file that is then gone, so they must be dropped.
     */
    @Test fun databasesReopenedBeforeTheRestoreAreNotKept() = withFixture { f ->
        labelsAndPlansOnBothSides(f)
        val first = AtomicBoolean(true)
        f.cloud.mergeStageHookForTest = { if (it == "swapped" && first.getAndSet(false)) throw IOException("disk full") }
        var reopened: DatabaseContainer? = null
        val before = f.container
        val previousSink = Log.sinkOverride
        Log.sinkOverride = { _, _, message, _ -> if (message.startsWith("Merge failed for")) reopened = f.container }
        try { assertFailsWith<CancelStartedSync> { f.join(readingPlans, InitialOperation.MERGE) } } finally { Log.sinkOverride = previousSink }

        assertTrue(reopened != null && reopened !== before, "sanity: the databases were opened again before the restore")
        assertTrue(hasRow(f, readingPlans, "device"))
        assertFalse(hasRow(f, readingPlans, "cloud"))
        assertEditSurvivesAReopen(f)
    }

    /** The first download after the copy fails part-way: the plan may be in a file not applied yet, so its check waits. */
    @Test fun aFailedFirstDownloadKeepsTheSelectionUntilTheFilesAreApplied() = withFixture { f ->
        f.cloudHas(readingPlans, { f.plans.updatePlan(ReadingPlan("initial", started)) },
            1000L to { f.plans.updatePlan(ReadingPlan("patched", started)) },
            2000L to { f.plans.updatePlan(ReadingPlan(PLAN, started, 12)) })
        f.plans.updatePlan(devicePlan)
        f.selection.select(PLAN)
        f.adapter.corruptIds += "READINGPLANS-patch-2"
        val seen = CopyOnWriteArrayList<Any>()
        collecting(f, readingPlans, seen, { it }) {
            f.join(readingPlans, InitialOperation.FETCH_INITIAL)
            f.cloud.synchronize()
            assertNotNull(f.plans.getPlan("patched"), "sanity: the first patch is applied")
            assertEquals(PLAN, f.selection.code)
            f.adapter.corruptIds.clear()
            f.cloud.synchronize()
        }
        assertEquals(12, f.plans.getPlan(PLAN)?.planCurrentDay)
        assertEquals(PLAN, f.selection.code)
        assertEquals(1, seen.size)
    }

    /**
     * [PLAN] is in the cloud on day 251: only in a change file, or also in the initial file with an older day. The copy's first
     * download fails, [whileIncomplete] runs, then the copy is finished.
     */
    private suspend fun planOfAnIncompleteCopy(f: Fixture, initial: ReadingPlan?, whileIncomplete: suspend (ReadingPlanRepository) -> Unit) {
        f.cloudHas(readingPlans, { f.plans.updatePlan(initial ?: ReadingPlan("initial", started)) },
            1000L to { f.plans.updatePlan(devicePlan.copy(id = canonicalReadingPlanId(PLAN))) })
        f.selection.select(PLAN)
        f.adapter.corruptIds += "READINGPLANS-patch-1"
        f.join(readingPlans, InitialOperation.FETCH_INITIAL)
        f.cloud.synchronize()
        assertEquals(initial?.planCurrentDay, f.plans.getPlan(PLAN)?.planCurrentDay, "sanity: the change file is not applied")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val calendar = Proxy.newProxyInstance(LocalCalendar::class.java.classLoader, arrayOf(LocalCalendar::class.java)) { _, method, args ->
                check(method.name == "addDays") { method.name }
                (args[0] as Long) + (args[1] as Int) * 24L * 60 * 60 * 1000
            } as LocalCalendar
            whileIncomplete(ReadingPlanRepository({ f.plans }, AppCoroutineScope(scope.coroutineContext), calendar, today = { DbDate(1_800_000_000_000L) }))
        } finally { scope.cancel() }
        f.adapter.corruptIds.clear()
        f.cloud.synchronize()
    }

    /** The cloud's plan is here, and this device has no change of its own to send the other devices. */
    private suspend fun assertCloudPlanKept(f: Fixture) {
        assertEquals(devicePlan.copy(id = canonicalReadingPlanId(PLAN)), f.plans.getPlan(PLAN))
        assertEquals(listOf("remote-device"), f.db(readingPlans).dao.allLogEntries().filter { it.tableName == "ReadingPlan" }.map { it.sourceDevice })
    }

    /** #4372: the screen shows day 1 of a plan whose row has not arrived; marking it read made a new plan from today. */
    @Test fun aDayMarkedInAnIncompleteCopyKeepsTheCloudsPlan() = withFixture { f ->
        planOfAnIncompleteCopy(f, initial = null) { it.setCurrentDay(PLAN, 2).join() }
        assertCloudPlanKept(f)
    }

    /** The initial file's row is as old as the file: a day marked on it is no progress either. */
    @Test fun aDayMarkedOnTheInitialFilesPlanKeepsTheCloudsPlan() = withFixture { f ->
        planOfAnIncompleteCopy(f, initial = ReadingPlan(PLAN, started, 3, canonicalReadingPlanId(PLAN))) { it.setCurrentDay(PLAN, 4).join() }
        assertCloudPlanKept(f)
    }

    /** The user's "Continue anyway": the plan can be used, for that plan only, and this device's progress wins. */
    @Test fun aPlanContinuedWithoutTheCopyKeepsThisDevicesProgress() = withFixture { f ->
        planOfAnIncompleteCopy(f, initial = null) {
            it.continueWithoutCopy(PLAN)
            it.startPlan(PLAN)
            it.setCurrentDay(PLAN, 2).join()
            assertTrue(it.awaitsCopy("other plan"))
            f.cloud.uploadInitialForTest(f.db(readingPlans))
            assertEquals(0L, checkNotNull(f.adapter.uploadedInitialConfig)(COPY_CONTINUED_KEY_PREFIX + PLAN), "this device's own")
            // The upload cleared the log: change the day again, as after it.
            it.setCurrentDay(PLAN, 3).join()
        }
        assertEquals(3, f.plans.getPlan(PLAN)?.planCurrentDay)
    }

    /** The initial file's row is here: a reset would delete the real progress on every device. */
    @Test fun aResetInAnIncompleteCopyKeepsTheCloudsPlan() = withFixture { f ->
        planOfAnIncompleteCopy(f, initial = ReadingPlan(PLAN, started, 3, canonicalReadingPlanId(PLAN))) { it.resetPlan(PLAN).join() }
        assertCloudPlanKept(f)
    }

    /** "Continue anyway" on a reset: the plan stays gone, also when its row had not arrived and there was nothing to delete. */
    @Test fun aResetContinuedWithoutTheCopyIsNotUndoneByTheRestOfIt() = withFixture { f ->
        planOfAnIncompleteCopy(f, initial = null) {
            it.continueWithoutCopy(PLAN)
            it.resetPlan(PLAN).join()
        }
        assertNull(f.plans.getPlan(PLAN))
        assertEquals(LogEntryTypes.DELETE, f.db(readingPlans).dao.allLogEntries().single { it.tableName == "ReadingPlan" && it.entityId1 == canonicalReadingPlanId(PLAN) }.type)
    }

    /** Choosing the plan in the selector starts one that has no row. */
    @Test fun startingAPlanInAnIncompleteCopyKeepsTheCloudsPlan() = withFixture { f ->
        planOfAnIncompleteCopy(f, initial = null) { runCatching { it.startPlan(PLAN) } }
        assertCloudPlanKept(f)
    }

    /** Listing the plans heals a corrupt start date (1 ms): nobody asked for that write, so it waits for the copy. */
    @Test fun healingAStartDateInAnIncompleteCopyKeepsTheCloudsPlan() = withFixture { f ->
        planOfAnIncompleteCopy(f, initial = ReadingPlan(PLAN, DbDate(1L), 1, canonicalReadingPlanId(PLAN))) {
            assertEquals(DbDate(1_800_000_000_000L), it.getStartDate(PLAN))
        }
        assertCloudPlanKept(f)
    }

    /** A missing patch holds the change files back, perhaps for long: the documents show at once, the plan check waits. */
    @Test fun aHeldBackCopyShowsTheDocumentsButChecksThePlanOnlyWhenTheHoldEnds() = withFixture { f ->
        documentsOnBothSides(f, 1000L to { addDocument(f, "MyDoc_1", "one") }, 2000L to { addDocument(f, "MyDoc_2", "two") })
        f.cloudHas(readingPlans, { f.plans.updatePlan(ReadingPlan("initial", started)) },
            1000L to { f.plans.updatePlan(ReadingPlan("patched", started)) },
            2000L to { f.plans.updatePlan(ReadingPlan("patched2", started)) })
        f.plans.updatePlan(devicePlan)
        f.selection.select(PLAN)
        f.adapter.hiddenIds += listOf("READINGPLANS-patch-1", "MYDOCUMENTS-patch-1")
        val told = CopyOnWriteArrayList<Any>()
        collecting(f, documents, told, { it }) {
            f.join(documents, InitialOperation.FETCH_INITIAL)
            f.join(readingPlans, InitialOperation.FETCH_INITIAL)
            f.cloud.synchronize()
            assertEquals("cloud text", shownContent("MyDoc_cloud"))
            assertTrue(isOffered("MyDoc_local"), "it may be in a change file still to come")
            assertEquals(PLAN, f.selection.code)
            f.cloud.synchronize()
            assertEquals(1, told.size, "a pass that is still held back tells nothing new")
            f.adapter.hiddenIds.clear()
            f.cloud.synchronize()
        }
        assertEquals("two", shownContent("MyDoc_2"))
        assertNull(shownContent("MyDoc_local"), "the cloud does not have it")
        assertEquals("", f.selection.code)
        assertEquals(2, told.size)
    }

    private suspend fun isOffered(initials: String): Boolean {
        MyDocumentBookManager.launcher.join(DOCUMENT_KEY)
        return Books.installed().getBook(initials) != null
    }

    /**
     * MyDoc_late is on this device, open in a window, and in the cloud only in a change file: after the copy it has no
     * row until that file is applied. [incompletePasses] runs the passes that leave the copy incomplete, then ends the obstacle.
     */
    private suspend fun aDocumentOfAChangeFileStays(f: Fixture, incompletePasses: suspend () -> Unit) {
        val id = IdType()
        documentsOnBothSides(f, 1000L to { addDocument(f, "MyDoc_late", "late cloud text", id = id) }, 2000L to { addDocument(f, "MyDoc_2", "two") })
        addDocument(f, "MyDoc_late", "late local text", id = id)
        MyDocumentBookManager.registerAllDocuments()
        val book = checkNotNull(Books.installed().getBook("MyDoc_late"))
        val page = windowPage(f)
        page.setCurrentDocumentAndKey(book, book.getKey("page"))
        f.join(documents, InitialOperation.FETCH_INITIAL)
        incompletePasses()
        assertEquals("cloud text", shownContent("MyDoc_cloud"), "sanity: told of the initial file")
        assertNull(f.documents.documentByInitials("MyDoc_late"), "sanity: its change file is not applied")
        assertTrue(isOffered("MyDoc_late"))
        assertEquals("MyDoc_late", page.pageEntity.document, "what a workspace save stores")
        f.adapter.corruptIds.clear()
        f.adapter.hiddenIds.clear()
        f.cloud.synchronize()

        assertEquals("late cloud text", shownContent("MyDoc_late"))
        assertEquals("two", shownContent("MyDoc_2"))
        assertSame(book, page.currentDocument)
        assertEquals("page", page.pageEntity.key)
        assertNull(shownContent("MyDoc_local"), "the cloud does not have it")
        assertEquals(setOf("MyDoc_cloud", "MyDoc_shared", "MyDoc_late", "MyDoc_2"), MyDocumentBookManager.registeredInitials)
    }

    /** An instance whose constructor did not run: never called by the page under test. */
    private inline fun <reified T : Any> blank(): T {
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null) as sun.misc.Unsafe
        return unsafe.allocateInstance(T::class.java) as T
    }

    /** The general book page of a window, as a workspace save reads it. */
    private fun windowPage(f: Fixture): CurrentGeneralBookPage {
        loadKoinModules(module {
            single<AppSettings> { f.settings }
            single { RecentDocumentsStore(f.settings) }
            single { FakeBookFactory(StubCoreStrings()) }
        })
        return CurrentPageManager(blank<BibleTraverser>(), blank<BookmarkControl>(), WindowControl()).currentGeneralBook
    }

    @Test fun aDocumentOfAChangeFileStaysThroughAFailedFirstDownload() = withFixture { f ->
        aDocumentOfAChangeFileStays(f) {
            f.adapter.corruptIds += "MYDOCUMENTS-patch-1"
            f.cloud.synchronize()
        }
    }

    @Test fun aDocumentOfAChangeFileStaysThroughAGapHold() = withFixture { f ->
        aDocumentOfAChangeFileStays(f) {
            f.adapter.hiddenIds += "MYDOCUMENTS-patch-1"
            f.cloud.synchronize()
            f.cloud.synchronize()
        }
    }

    /** Saving an AI page during the hold creates the row the copy took away: the registered book must read by its id. */
    @Test fun anAiDocumentCreatedDuringAGapHoldReplacesTheRegisteredOne() = withFixture { f ->
        loadKoinModules(module { single<CoreStrings> { StubCoreStrings() } })
        documentsOnBothSides(f, 1000L to { addDocument(f, "MyDoc_1", "one") }, 2000L to { addDocument(f, "MyDoc_2", "two") })
        val local = addDocument(f, MyDocumentBookManager.AI_DOCUMENTS_INITIALS, "local text")
        MyDocumentBookManager.registerAllDocuments()
        f.adapter.hiddenIds += "MYDOCUMENTS-patch-1"
        f.join(documents, InitialOperation.FETCH_INITIAL)
        f.cloud.synchronize()
        assertTrue(isOffered(local.initials), "sanity")

        val created = MyDocumentBookManager.getOrCreateAIDocument()
        assertTrue(created.id != local.id, "sanity: this device's one had an id of its own")
        assertEquals(created.id, Books.installed().getBook(created.initials)?.myDocumentId)
    }

    /** A deleted page does not name its document, so all are refreshed; in an incomplete copy all that can be shown are listed. */
    @Test fun aPageDeletedInAnIncompleteCopyDoesNotReloadADocumentWithoutARow() = withFixture { f ->
        val document = addDocument(f, "MyDoc_late", "text")
        MyDocumentBookManager.registerAllDocuments()
        f.documents.delete(document)
        val deletion = listOf(LogEntry("MyDocumentPage", IdType(), IdType.empty(), LogEntryTypes.DELETE, 0L, "remote-device"))
        val updated = CopyOnWriteArrayList<String>()
        val changes = MyDocumentBookManager.changes.subscribe { if (it is MyDocumentChange.DocumentUpdated) updated += it.initials }
        try { MyDocumentBookManager.handleSyncEvent(deletion, complete = false) } finally { changes.cancel() }
        assertEquals(emptyList<String>(), updated)
        assertTrue(isOffered("MyDoc_late"))
    }

    private suspend fun allPageTexts(f: Fixture) = f.documents.allDocuments().flatMap { f.documents.pagesWithContentForDocument(it.id) }.map { it.content }

    /** #4375: an editor stays open over the copy, and its page is in a change file not applied yet. */
    @Test fun textOfAnOpenEditorIsKeptWhenItsPageHasNotArrived() = withFixture { f ->
        loadKoinModules(module { single<CoreStrings> { StubCoreStrings() } })
        val id = IdType()
        val pageId = IdType()
        documentsOnBothSides(f, 1000L to { addDocument(f, "MyDoc_late", "late cloud text", id = id, pageId = pageId) })
        addDocument(f, "MyDoc_late", "late local text", id = id, pageId = pageId)
        MyDocumentBookManager.registerAllDocuments()
        assertNotNull(MyDocumentBookManager.getPageRawContent("MyDoc_late", "page", editor = "a")) // the editor opens
        f.adapter.corruptIds += "MYDOCUMENTS-patch-1"
        f.join(documents, InitialOperation.FETCH_INITIAL)
        f.cloud.synchronize()
        assertNull(f.documents.pageById(pageId), "sanity: the copy took the row away")

        MyDocumentBookManager.savePageContent(pageId, "typed", null, editor = "a")
        MyDocumentBookManager.savePageContent(pageId, "typed text", null, editor = "a")
        assertEquals(1, allPageTexts(f).count { it == "typed text" })
        assertEquals(0, allPageTexts(f).count { it == "typed" }, "one page for one editor")

        f.adapter.corruptIds.clear()
        f.cloud.synchronize()
        assertEquals("late cloud text", shownContent("MyDoc_late"))
        assertEquals(1, allPageTexts(f).count { it == "typed text" }, "kept after the copy is finished")

        // Another window shows the arrived page, and somebody shares it, before the editor's last save.
        assertNotNull(MyDocumentBookManager.getPageRawContent("MyDoc_late", "page", editor = "b"))
        assertNotNull(MyDocumentBookManager.getPageRawContent("MyDoc_late", "page"))
        MyDocumentBookManager.savePageContent(pageId, "typed text, more", null, editor = "a")
        MyDocumentBookManager.refreshDocument("MyDoc_late") // a save leaves this to the caller
        assertEquals("late cloud text", shownContent("MyDoc_late"))
        assertEquals(1, allPageTexts(f).count { it == "typed text, more" })
        // The arrived page is opened and edited like any other.
        assertEquals(pageId.toString(), MyDocumentBookManager.getPageRawContent("MyDoc_late", "page", editor = "a")?.pageId)
        MyDocumentBookManager.savePageContent(pageId, "edited", null, editor = "a")
        MyDocumentBookManager.refreshDocument("MyDoc_late")
        assertEquals("edited", shownContent("MyDoc_late"))
        assertEquals(1, allPageTexts(f).count { it == "typed text, more" })
    }

    /**
     * This device is offline and keeps texts in "Unsaved pages" after another device has deleted that document: the user
     * was told that they are safe, so the older delete must not take them away.
     */
    @Suppress("UNCHECKED_CAST")
    @Test fun aKeptTextSurvivesAnOlderDeleteOfItsDocumentOnAnotherDevice() = withFixture { f ->
        loadKoinModules(module { single<CoreStrings> { StubCoreStrings() } })
        val here = f.db(documents) as SyncableDatabaseAccessor<SyncableRoomDatabase>
        createTriggers(here)
        val otherPath = f.env.databasePath("other-device.sqlite3")
        val otherDb = here.dbFactory(otherPath) as MyDocumentDatabase
        try {
            val other = SyncableDatabaseAccessor<SyncableRoomDatabase>(otherDb, here.dbFactory, { error("unused") }, otherPath, documents, deviceId = "other-device")
            createTriggers(other)
            suspend fun sync() {
                Thread.sleep(5) // log times are milliseconds
                val (fromHere, fromOther) = createPatchForDatabase(here, f.env) to createPatchForDatabase(other, f.env)
                applyPatchesForDatabase(here, f.env, fromOther)
                applyPatchesForDatabase(other, f.env, fromHere)
                Thread.sleep(5)
            }
            suspend fun textsOf(dao: MyDocumentDao) = dao.allDocuments().flatMap { dao.pagesWithContentForDocument(it.id) }.map { it.content }
            suspend fun deleteOnTheOther() {
                otherDb.myDocumentDao().let { it.delete(checkNotNull(it.documentByInitials(MyDocumentBookManager.UNSAVED_PAGES_INITIALS))) }
                Thread.sleep(5)
            }
            val page = IdType()
            assertNotNull(MyDocumentBookManager.savePageContent(IdType(), "first", "One", editor = "a"))
            sync()
            assertEquals(listOf<String?>("first"), textsOf(otherDb.myDocumentDao()), "sanity: both devices have the document")

            deleteOnTheOther()
            assertNotNull(MyDocumentBookManager.savePageContent(page, "second", "Two", editor = "b"))
            sync()
            for (dao in listOf(f.documents, otherDb.myDocumentDao())) assertTrue("second" in textsOf(dao), "a new kept page")

            // The same editor goes on writing: its text goes to the kept page.
            deleteOnTheOther()
            MyDocumentBookManager.savePageContent(page, "second, more", null, editor = "b")
            sync()
            for (dao in listOf(f.documents, otherDb.myDocumentDao())) assertTrue("second, more" in textsOf(dao), "a later save")
        } finally { otherDb.close() }
    }

    /** The AI rewrites the text of an open editor whose page has no row: kept like the editor's own text, and told. */
    @Test fun anAiResultForAPageWithoutARowIsKeptAndTold() = withFixture { f ->
        loadKoinModules(module {
            single<CoreStrings> { StubCoreStrings() }
            single { f.dialogs }
        })
        suspend fun save(pageId: IdType, content: String) = AgentExecutor().saveNoteContent(
            AgentContext(promptId = IdType(), noteEditorEntityType = NoteEditorEntityType.MY_DOCUMENT_PAGE, noteEditorEntityId = pageId.toString()), content)

        val arrived = f.documents.pagesForDocument(addDocument(f, "MyDoc_here", "old").id).single()
        assertEquals<Any>(AgentExecutor.NoteSave.Updated, save(arrived.id, "rewritten"))
        assertEquals("rewritten", storedText(f, arrived.id))
        assertNull(f.dialogs.pending.value, "nothing to tell")

        assertEquals<Any>(AgentExecutor.NoteSave.KeptIn(StubCoreStrings().unsavedPagesName), save(IdType(), "AI text"))
        assertEquals(1, allPageTexts(f).count { it == "AI text" })
        val told = assertNotNull(f.dialogs.pending.value).request as AppDialogRequest.Message
        assertTrue(StubCoreStrings().unsavedPagesName in told.message, told.message)
    }

    private suspend fun storedText(f: Fixture, pageId: IdType) = f.documents.pageByIdWithContent(pageId)?.content

    private fun loadPageSaveKoin(f: Fixture) = loadKoinModules(module {
        single<CoreStrings> { StubCoreStrings() }
        single { f.dialogs }
    })

    private fun aiRun(pageId: IdType, madeFrom: String?) =
        AgentContext(promptId = IdType(), noteEditorEntityType = NoteEditorEntityType.MY_DOCUMENT_PAGE, noteEditorEntityId = pageId.toString(), noteEditorContent = madeFrom)

    private suspend fun saveAiText(pageId: IdType, content: String, madeFrom: String?) = AgentExecutor().saveNoteContent(aiRun(pageId, madeFrom), content)

    /** MyDoc_late is open in window "a" and in the cloud only in a change file, which the copy could not apply: its page has no row. */
    private suspend fun aPageStillToArrive(f: Fixture): IdType {
        loadPageSaveKoin(f)
        val id = IdType()
        val pageId = IdType()
        documentsOnBothSides(f, 1000L to { addDocument(f, "MyDoc_late", "late cloud text", id = id, pageId = pageId) })
        addDocument(f, "MyDoc_late", "late local text", id = id, pageId = pageId)
        MyDocumentBookManager.registerAllDocuments()
        assertNotNull(MyDocumentBookManager.getPageRawContent("MyDoc_late", "page", editor = "a"))
        f.adapter.corruptIds += "MYDOCUMENTS-patch-1"
        f.join(documents, InitialOperation.FETCH_INITIAL)
        f.cloud.synchronize()
        assertNull(f.documents.pageById(pageId), "sanity: the copy took the row away")
        return pageId
    }

    private suspend fun finishCopy(f: Fixture) {
        f.adapter.corruptIds.clear()
        f.cloud.synchronize()
    }

    /** The first result was kept elsewhere; run on the page that arrived, the next one is that page's. */
    @Test fun anAiResultForAPageThatArrivedGoesToThePage() = withFixture { f ->
        val pageId = aPageStillToArrive(f)
        saveAiText(pageId, "first AI text", madeFrom = "late local text")
        finishCopy(f)
        assertEquals("late cloud text", storedText(f, pageId), "sanity")
        saveAiText(pageId, "second AI text", madeFrom = "late cloud text")
        assertEquals("second AI text", storedText(f, pageId))
        assertEquals(1, allPageTexts(f).count { it == "first AI text" }, "kept")
    }

    /** The page arrives while the AI works on the text of an editor opened before: that is not the page's text. */
    @Test fun anAiResultMadeFromAnOlderTextDoesNotReplaceTheArrivedPage() = withFixture { f ->
        val pageId = aPageStillToArrive(f)
        MyDocumentBookManager.savePageContent(pageId, "typed", null, editor = "a")
        finishCopy(f)
        MyDocumentBookManager.getPageRawContent("MyDoc_late", "page", editor = "a") // the window shows the arrived page
        saveAiText(pageId, "AI text", madeFrom = "typed")
        assertEquals("late cloud text", storedText(f, pageId))
        assertEquals(1, allPageTexts(f).count { it == "AI text" })
        assertEquals(1, allPageTexts(f).count { it == "typed" })
    }

    /** The agent must not say that the note was updated when its page was deleted meanwhile, or say it too early. */
    @Test fun theAgentHearsWhereItsTextWent() = withFixture { f ->
        loadPageSaveKoin(f)
        createTriggers(f.db(documents))
        val page = f.documents.pagesForDocument(addDocument(f, "MyDoc_here", "old").id).single()
        DatabaseContainer.replacingDatabases {
            assertEquals<Any>(AgentExecutor.NoteSave.Pending, saveAiText(page.id, "new", madeFrom = "old"))
            assertEquals("new", storedText(f, page.id))
        }
        MyDocumentBookManager.launcher.join(MyDocumentBookManager.LATE_SAVES_KEY)
        f.documents.deletePageWithContent(page)
        assertEquals<Any>(AgentExecutor.NoteSave.PageDeleted, saveAiText(page.id, "newer", madeFrom = "new"))
        assertEquals(emptyList<String?>(), allPageTexts(f))
    }

    /** The editor saved nothing while its page was missing, so there is no kept page yet when the page arrives. */
    @Test fun anEditorOpenedBeforeItsPageArrivedDoesNotReplaceIt() = withFixture { f ->
        val pageId = aPageStillToArrive(f)
        finishCopy(f)
        assertNotNull(MyDocumentBookManager.savePageContent(pageId, "typed", null, editor = "a"))
        assertNull(MyDocumentBookManager.savePageContent(pageId, "typed text", null, editor = "a"))
        assertEquals("late cloud text", storedText(f, pageId))
        assertEquals(1, allPageTexts(f).count { it == "typed text" }, "one page for one editor")
        assertEquals(0, allPageTexts(f).count { it == "typed" })
    }

    /** MyDoc_both has the same page on this device ("local text") and in the cloud's initial file ([cloudText]). */
    private suspend fun aPageOnBothSides(f: Fixture, cloudText: String): IdType {
        loadPageSaveKoin(f)
        val id = IdType()
        val pageId = IdType()
        f.cloudHas(documents, { addDocument(f, "MyDoc_both", cloudText, id = id, pageId = pageId) })
        addDocument(f, "MyDoc_both", "local text", id = id, pageId = pageId)
        MyDocumentBookManager.registerAllDocuments()
        assertNotNull(MyDocumentBookManager.getPageRawContent("MyDoc_both", "page", editor = "a"))
        return pageId
    }

    private suspend fun assertTypedTextKeptBesideTheCloudsPage(f: Fixture, pageId: IdType) {
        MyDocumentBookManager.launcher.join(MyDocumentBookManager.LATE_SAVES_KEY)
        assertEquals("cloud text", storedText(f, pageId))
        assertEquals(1, allPageTexts(f).count { it == "typed text" })
        assertEquals(emptyList<LogEntry>(), f.db(documents).dao.allLogEntries().filter { it.entityId1 == pageId }, "nothing to upload over the cloud's page")
    }

    /** "Copy from cloud" means the cloud's data: a text saved just before the swap must not be written over it. */
    @Test fun aSaveDuringACopyDoesNotReplaceTheCloudsPage() = withFixture { f ->
        val pageId = aPageOnBothSides(f, "cloud text")
        val told = CopyOnWriteArrayList<Result<String?>>()
        DatabaseContainer.onWorkspaceDrainEntered = {
            DatabaseContainer.onWorkspaceDrainEntered = null
            runBlocking {
                assertNull(MyDocumentBookManager.savePageContent(pageId, "typed text", null, editor = "a", whenLate = { told += it }))
                assertEquals("typed text", storedText(f, pageId), "sanity: written to the old database")
            }
        }
        f.join(documents, InitialOperation.FETCH_INITIAL)
        assertTypedTextKeptBesideTheCloudsPage(f, pageId)
        assertEquals(listOf(Result.success<String?>(StubCoreStrings().unsavedPagesName)), told.toList(), "the user is told")
        // The same editor goes on in the kept page.
        assertNull(MyDocumentBookManager.savePageContent(pageId, "typed text, more", null, editor = "a"))
        assertEquals("cloud text", storedText(f, pageId))
        assertEquals(1, allPageTexts(f).count { it == "typed text, more" })
    }

    /** The copied database is open, but the swap has not ended. The window may even read the page again there. */
    @Test fun aSaveIntoTheJustCopiedDatabaseDoesNotReplaceTheCloudsPage() = withFixture { f ->
        val pageId = aPageOnBothSides(f, "cloud text")
        var saved = false
        f.cloud.mergeStageHookForTest = { if (it == "swapped") {
            MyDocumentBookManager.savePageContent(pageId, "typed", null, editor = "a")
            assertEquals("typed", MyDocumentBookManager.getPageRawContent("MyDoc_both", "page", editor = "a")?.content, "not stored yet, not lost")
            MyDocumentBookManager.savePageContent(pageId, "typed text", null, editor = "a")
            assertEquals("cloud text", storedText(f, pageId))
            saved = true
        } }
        f.join(documents, InitialOperation.FETCH_INITIAL)
        assertTrue(saved, "sanity")
        assertTypedTextKeptBesideTheCloudsPage(f, pageId)
    }

    /** The cloud has the very text the editor was opened with: once the copy is finished, going on with it is an ordinary edit. */
    @Test fun anEditorWhosePageIsTheSameInTheCloudGoesOnAfterTheCopy() = withFixture { f ->
        val pageId = aPageOnBothSides(f, "local text")
        f.join(documents, InitialOperation.FETCH_INITIAL)
        f.cloud.synchronize()
        assertNull(MyDocumentBookManager.savePageContent(pageId, "typed", null, editor = "a"))
        assertNull(MyDocumentBookManager.savePageContent(pageId, "typed text", null, editor = "a"))
        assertEquals("typed text", storedText(f, pageId))
        assertFalse("UnsavedPages" in MyDocumentBookManager.registeredInitials)
    }

    /** The initial file has the text the AI started from, but a change file with a newer one may still come. */
    @Test fun anAiRunOverACopyDoesNotReplaceThePageBeforeTheCopyIsFinished() = withFixture { f ->
        val pageId = aPageOnBothSides(f, "local text")
        val run = aiRun(pageId, madeFrom = "local text")
        f.join(documents, InitialOperation.FETCH_INITIAL)
        assertEquals<Any>(AgentExecutor.NoteSave.KeptIn(StubCoreStrings().unsavedPagesName), AgentExecutor().saveNoteContent(run, "AI text"))
        assertEquals("local text", storedText(f, pageId))
        assertEquals(1, allPageTexts(f).count { it == "AI text" })
    }

    /** The AI's text is kept in a page of its own; it must not take the place of another window's text still to be stored. */
    @Test fun aKeptTextLeavesAnotherWindowsLateTextAlone() = withFixture { f ->
        val pageId = aPageOnBothSides(f, "cloud text")
        f.cloud.mergeStageHookForTest = { if (it == "swapped") MyDocumentBookManager.savePageContent(pageId, "typed text", null, editor = "a") }
        val launcher = MyDocumentBookManager.launcher
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        launcher.launch(MyDocumentBookManager.LATE_SAVES_KEY) { gate.await() }
        f.join(documents, InitialOperation.FETCH_INITIAL)
        saveAiText(pageId, "AI text", madeFrom = "typed")
        gate.complete(Unit)
        assertTypedTextKeptBesideTheCloudsPage(f, pageId)
        assertEquals(1, allPageTexts(f).count { it == "AI text" })
    }

    /** What a failed merge puts back does not have what was written meanwhile: a save is repeated after the merge. */
    @Test fun aSaveDuringAFailingMergeIsKept() = withFixture { f ->
        documentsOnBothSides(f)
        val pageId = IdType(checkNotNull(MyDocumentBookManager.getPageRawContent("MyDoc_local", "page", editor = "a")).pageId)
        f.cloud.mergeStageHookForTest = { if (it == "afterMerge") {
            MyDocumentBookManager.savePageContent(pageId, "typed", null, editor = "a")
            MyDocumentBookManager.savePageContent(pageId, "typed text", null, editor = "a")
            throw IOException("network down")
        } }
        assertFailsWith<CancelStartedSync> { f.join(documents, InitialOperation.MERGE) }
        MyDocumentBookManager.launcher.join(MyDocumentBookManager.LATE_SAVES_KEY)
        assertEquals("typed text", storedText(f, pageId))
        assertFalse("UnsavedPages" in MyDocumentBookManager.registeredInitials)
    }

    /** A merge of another category lasts as long as its downloads: the text must not wait for it only in memory. */
    @Test fun aSaveDuringAnotherCategorysMergeIsStoredAtOnce() = withFixture { f ->
        val document = addDocument(f, "MyDoc_kept", "kept")
        val pageId = f.documents.pagesForDocument(document.id).single().id
        DatabaseContainer.replacingDatabases {
            MyDocumentBookManager.savePageContent(pageId, "typed text", null, editor = "a")
            assertEquals("typed text", storedText(f, pageId))
        }
        // A later save of another window is not undone by the repeated one.
        MyDocumentBookManager.savePageContent(pageId, "later text", null, editor = "b")
        MyDocumentBookManager.launcher.join(MyDocumentBookManager.LATE_SAVES_KEY)
        assertEquals("later text", storedText(f, pageId))
    }

    /** The kept text's repeated save is still to come when its editor opens the arrived page: each goes to its own page. */
    @Test fun aPageReadWhileAKeptTextIsSavedLateIsEditedItself() = withFixture { f ->
        loadKoinModules(module { single<CoreStrings> { StubCoreStrings() } })
        val document = addDocument(f, "MyDoc_late", "local text")
        val page = f.documents.pagesForDocument(document.id).single()
        assertNotNull(MyDocumentBookManager.getPageRawContent("MyDoc_late", "page", editor = "a"))
        f.db(documents).localDb.useWriterConnectionMarked { it.exec("DELETE FROM MyDocument") }
        f.db(documents).dao.clearLog()
        assertNotNull(MyDocumentBookManager.savePageContent(page.id, "typed", null, editor = "a"))
        f.documents.insert(document)
        f.documents.insertPageWithContent(page, "cloud text")
        DatabaseContainer.replacingDatabases {
            MyDocumentBookManager.savePageContent(page.id, "typed text", null, editor = "a")
            assertEquals("cloud text", MyDocumentBookManager.getPageRawContent("MyDoc_late", "page", editor = "a")?.content)
            MyDocumentBookManager.savePageContent(page.id, "cloud text, edited", null, editor = "a")
        }
        MyDocumentBookManager.launcher.join(MyDocumentBookManager.LATE_SAVES_KEY)
        assertEquals("cloud text, edited", storedText(f, page.id))
        assertEquals(listOf<String?>("cloud text, edited", "typed text"), allPageTexts(f).sortedBy { it })
    }

    /** Two windows save a page whose row a merge has not put back yet: the last one counts, and any reader gets it. */
    @Test fun theLastOfTwoWindowsSavesDuringAMergeIsKept() = withFixture { f ->
        documentsOnBothSides(f)
        val pageId = IdType(checkNotNull(MyDocumentBookManager.getPageRawContent("MyDoc_local", "page", editor = "a")).pageId)
        var saved = false
        f.cloud.mergeStageHookForTest = {
            if (it == "swapped") {
                assertNull(f.documents.pageById(pageId), "sanity")
                MyDocumentBookManager.savePageContent(pageId, "from a", null, editor = "a")
                MyDocumentBookManager.savePageContent(pageId, "from b", null, editor = "b")
                saved = true
            }
            if (it == "afterMerge") assertEquals("from b", MyDocumentBookManager.getPageRawContent("MyDoc_local", "page")?.content)
        }
        f.join(documents, InitialOperation.MERGE)
        assertTrue(saved, "sanity")
        MyDocumentBookManager.launcher.join(MyDocumentBookManager.LATE_SAVES_KEY)
        assertEquals("from b", storedText(f, pageId))
        assertEquals("from b", shownContent("MyDoc_local"))
        assertFalse("UnsavedPages" in MyDocumentBookManager.registeredInitials)
    }

    /** Only a swap of the documents themselves undoes a save: after any other one, a newer change stays. */
    @Test fun aSaveDuringAnotherCategorysMergeIsNotRepeatedOverANewerChange() = withFixture { f ->
        val pageId = f.documents.pagesForDocument(addDocument(f, "MyDoc_kept", "kept").id).single().id
        DatabaseContainer.replacingDatabases {
            MyDocumentBookManager.savePageContent(pageId, "typed text", null, editor = "a")
            f.documents.insertOrUpdateContent(MyDocumentPageContent(pageId = pageId, content = "from another device"))
        }
        MyDocumentBookManager.launcher.join(MyDocumentBookManager.LATE_SAVES_KEY)
        assertEquals("from another device", storedText(f, pageId))
    }

    /** The user can write as soon as the copied file is open: the copy must already show as unfinished then. */
    @Test fun aCopyIsMarkedUnfinishedFromTheMomentItsFileIsOpen() = withFixture { f ->
        f.cloudHas(readingPlans, { f.plans.updatePlan(ReadingPlan("initial", started)) })
        var mark: Long? = null
        f.cloud.mergeStageHookForTest = { if (it == "swapped") mark = f.db(readingPlans).dao.getLong(COPY_UNTOLD_KEY) }
        f.join(readingPlans, InitialOperation.FETCH_INITIAL)
        assertNotNull(mark)
    }

    /** The editor's last save can come after the page was deleted here on purpose: that brings nothing back. */
    @Test fun aSaveAfterThePageWasDeletedHereKeepsNothing() = withFixture { f ->
        loadKoinModules(module { single<CoreStrings> { StubCoreStrings() } })
        createTriggers(f.db(documents))
        val kept = addDocument(f, "MyDoc_kept", "kept")
        val gone = addDocument(f, "MyDoc_gone", "gone")
        MyDocumentBookManager.registerAllDocuments()
        val page = f.documents.pagesForDocument(kept.id).single()
        MyDocumentBookManager.getPageRawContent(kept.initials, "page")
        MyDocumentBookManager.getPageRawContent(gone.initials, "page")
        val pageOfDeletedDocument = f.documents.pagesForDocument(gone.id).single()
        f.documents.deletePageWithContent(page)
        MyDocumentBookManager.unregisterDocument(gone.initials)
        f.documents.delete(gone)
        MyDocumentBookManager.savePageContent(page.id, "typed text", null)
        MyDocumentBookManager.savePageContent(pageOfDeletedDocument.id, "typed text", null)
        assertEquals(emptyList<String?>(), allPageTexts(f))
    }

    /** The mark of a copy whose listeners are still to be told, and the copy's time, are this device's own: they never reach the cloud. */
    @Test fun theMarkOfAnUntoldCopyIsNotUploaded() = withFixture { f ->
        f.cloudHas(readingPlans, { f.plans.updatePlan(ReadingPlan("initial", started)) })
        f.join(readingPlans, InitialOperation.FETCH_INITIAL)
        assertNotNull(f.db(readingPlans).dao.getLong(COPY_UNTOLD_KEY), "sanity")
        assertNotNull(f.db(readingPlans).dao.getLong(COPY_TIME_KEY), "sanity")
        f.cloud.uploadInitialForTest(f.db(readingPlans))
        for (key in listOf(COPY_UNTOLD_KEY, COPY_TIME_KEY)) assertEquals(0L, checkNotNull(f.adapter.uploadedInitialConfig)(key), key)
    }

    @Test fun categoriesJoiningInOnePassAreEachToldOnce() = withFixture { f ->
        for (operation in listOf("merge", "fetch")) {
            for (c in withListeners) {
                f.cloud.applyNamespaceReset(f.db(c))
                f.cloudHas(c, {})
            }
            val asked = CopyOnWriteArrayList<Set<String>>()
            val answers = f.scope.launch {
                f.dialogs.pending.filterNotNull().collect { shown ->
                    val plan = shown.request as? AppDialogRequest.SyncJoinPlan
                    if (plan != null) asked += plan.rows.map { it.key }.toSet()
                    f.dialogs.respond(shown.id, if (plan != null) AppDialogResult.SyncJoinChoices(plan.rows.associate { it.key to operation }) else AppDialogResult.Cancel)
                }
            }
            val seen = withListeners.associateWith { CopyOnWriteArrayList<Any>() }
            suspend fun collectingAll(rest: List<SyncableDatabaseDefinition>, block: suspend () -> Unit) {
                if (rest.isEmpty()) block() else collecting(f, rest.first(), seen.getValue(rest.first()), { it }) { collectingAll(rest.drop(1), block) }
            }
            collectingAll(withListeners) { f.cloud.synchronize() }
            answers.cancel()
            assertEquals(listOf(withListeners.map { it.name }.toSet()), asked, "sanity: joined in one pass")
            for (c in withListeners) {
                assertNotNull(f.db(c).dao.getString(SYNC_DEVICE_FOLDER_FILE_ID_KEY), "sanity: ${c.name} joined ($operation)")
                assertEquals(1, seen.getValue(c).size, "${c.name} ($operation)")
            }
        }
    }

    // --- Texts edited while a "Copy from cloud" is unfinished (#4383, #4384) ---

    /** The initial file has an old text of the page of MyDoc_old; the change file with the newer one is not applied yet. */
    private suspend fun aPageWithANewerTextToCome(f: Fixture): IdType {
        loadPageSaveKoin(f)
        val pageId = IdType()
        f.cloudHas(documents, { addDocument(f, "MyDoc_old", "old text", pageId = pageId) },
            1000L to { f.documents.insertOrUpdateContent(MyDocumentPageContent(pageId = pageId, content = "newer text")) })
        f.adapter.corruptIds += "MYDOCUMENTS-patch-1"
        f.join(documents, InitialOperation.FETCH_INITIAL)
        f.cloud.synchronize()
        assertEquals("old text", storedText(f, pageId), "sanity: the change file is not applied")
        return pageId
    }

    /** Another device that has the newer text gets the changes of this one. Returns all its page texts. */
    @Suppress("UNCHECKED_CAST")
    private suspend fun textsOfAnotherDeviceAfterSync(f: Fixture, pageId: IdType): List<String?> {
        val here = f.db(documents) as SyncableDatabaseAccessor<SyncableRoomDatabase>
        val path = f.env.databasePath("other-device.sqlite3")
        val otherDb = here.dbFactory(path) as MyDocumentDatabase
        try {
            val other = SyncableDatabaseAccessor<SyncableRoomDatabase>(otherDb, here.dbFactory, { error("unused") }, path, documents, deviceId = "remote-device")
            val dao = otherDb.myDocumentDao()
            val page = checkNotNull(f.documents.pageById(pageId))
            dao.insert(checkNotNull(f.documents.documentById(page.documentId)))
            dao.insertPageWithContent(page, "newer text")
            otherDb.syncDao().clearLog()
            otherDb.useWriterConnectionMarked {
                it.exec("INSERT INTO LogEntry (tableName, entityId1, entityId2, type, lastUpdated, sourceDevice) SELECT 'MyDocumentPageContent', pageId, '', 'UPSERT', 1000, 'remote-device' FROM MyDocumentPageContent")
            }
            f.db(documents).dao.setConfig(LAST_PATCH_WRITTEN_KEY, 0L)
            createPatchForDatabase(here, f.env, false)?.let { applyPatchesForDatabase(other, f.env, it) }
            return dao.allDocuments().flatMap { dao.pagesWithContentForDocument(it.id) }.map { it.content }
        } finally { otherDb.close() }
    }

    private suspend fun assertNewerTextKept(f: Fixture, pageId: IdType, typed: String) {
        assertEquals("newer text", storedText(f, pageId))
        assertEquals(1, allPageTexts(f).count { it == typed })
        assertEquals(listOf<String?>("newer text", typed).sortedBy { it }, textsOfAnotherDeviceAfterSync(f, pageId).sortedBy { it })
    }

    /** #4383: the edit of the old text was the newest one, so it replaced the newer text on every device. */
    @Test fun anEditInAnUnfinishedCopyDoesNotReplaceTheNewerText() = withFixture { f ->
        val pageId = aPageWithANewerTextToCome(f)
        assertEquals("old text", MyDocumentBookManager.getPageRawContent("MyDoc_old", "page", editor = "a")?.content)
        assertEquals(StubCoreStrings().unsavedPagesName, MyDocumentBookManager.savePageContent(pageId, "old text, typed", null, editor = "a"), "the user is told")
        assertNull(MyDocumentBookManager.savePageContent(pageId, "old text, typed more", null, editor = "a"), "once")
        assertEquals("old text", storedText(f, pageId))
        finishCopy(f)
        assertEquals("newer text", storedText(f, pageId))
        MyDocumentBookManager.savePageContent(pageId, "old text, typed even more", null, editor = "a")
        assertNewerTextKept(f, pageId, "old text, typed even more")
        // Opened again, the page is edited like any other.
        assertEquals("newer text", MyDocumentBookManager.getPageRawContent("MyDoc_old", "page", editor = "a")?.content)
        assertNull(MyDocumentBookManager.savePageContent(pageId, "newer text, edited", null, editor = "a"))
        assertEquals("newer text, edited", storedText(f, pageId))
    }

    /** After a restart nothing is known of the editor that the window has open. */
    @Test fun anEditorTheAppDoesNotRememberDoesNotReplaceTheNewerText() = withFixture { f ->
        val pageId = aPageWithANewerTextToCome(f)
        assertNotNull(MyDocumentBookManager.savePageContent(pageId, "typed", null, editor = "a"))
        finishCopy(f)
        assertNewerTextKept(f, pageId, "typed")
    }

    /** The late row: the editor was opened on the old text, and the first save comes after the newer one has arrived. */
    @Test fun anEditorOpenedInAnUnfinishedCopyDoesNotReplaceTheTextThatArrived() = withFixture { f ->
        val pageId = aPageWithANewerTextToCome(f)
        assertNotNull(MyDocumentBookManager.getPageRawContent("MyDoc_old", "page", editor = "a"))
        finishCopy(f)
        assertNotNull(MyDocumentBookManager.savePageContent(pageId, "old text, typed", null, editor = "a"))
        assertNewerTextKept(f, pageId, "old text, typed")
    }

    @Test fun anAiResultInAnUnfinishedCopyDoesNotReplaceTheNewerText() = withFixture { f ->
        val pageId = aPageWithANewerTextToCome(f)
        assertNotNull(MyDocumentBookManager.getPageRawContent("MyDoc_old", "page", editor = "a"))
        val run = aiRun(pageId, madeFrom = "old text")
        assertEquals<Any>(AgentExecutor.NoteSave.KeptIn(StubCoreStrings().unsavedPagesName), AgentExecutor().saveNoteContent(run, "AI text"))
        finishCopy(f)
        // The run that ends after the copy started from the old text too.
        assertEquals<Any>(AgentExecutor.NoteSave.KeptIn(StubCoreStrings().unsavedPagesName), AgentExecutor().saveNoteContent(run, "late AI text"))
        assertEquals("newer text", storedText(f, pageId))
        assertEquals(1, allPageTexts(f).count { it == "AI text" })
        assertEquals(1, allPageTexts(f).count { it == "late AI text" })
    }

    /** No newer text can come for a page made on this device after the copy, and none did for a page that is the same. */
    @Test fun pagesWithoutANewerTextAreEditedInPlace() = withFixture { f ->
        val pageId = aPageWithANewerTextToCome(f)
        val own = f.documents.pagesForDocument(addDocument(f, "MyDoc_own", "own text").id).single().id
        assertNotNull(MyDocumentBookManager.getPageRawContent("MyDoc_own", "page", editor = "a"))
        assertNull(MyDocumentBookManager.savePageContent(own, "own text, edited", null, editor = "a"))
        assertEquals("own text, edited", storedText(f, own))
        finishCopy(f)
        assertNull(MyDocumentBookManager.savePageContent(own, "own text, edited again", null, editor = "a"))
        assertEquals("own text, edited again", storedText(f, own))
        assertEquals("newer text", storedText(f, pageId))
        assertFalse("UnsavedPages" in MyDocumentBookManager.registeredInitials)
    }

    /** This device shared the folder before: its old change says nothing about the ones still to come. */
    @Test fun anOldChangeOfThisDeviceDoesNotMakeThePageItsOwn() = withFixture { f ->
        val pageId = aPageWithANewerTextToCome(f)
        f.db(documents).localDb.useWriterConnectionMarked {
            it.exec("INSERT INTO LogEntry (tableName, entityId1, entityId2, type, lastUpdated, sourceDevice) SELECT 'MyDocumentPageContent', pageId, '', 'UPSERT', 500, 'test-device' FROM MyDocumentPageContent")
        }
        assertNotNull(MyDocumentBookManager.savePageContent(pageId, "typed", null, editor = "a"))
        assertEquals("old text", storedText(f, pageId))
    }

    private class LateBookmarks(val bible: IdType, val generic: IdType, val label: IdType, val entry: IdType, val control: BookmarkControl, val actions: BookmarkJsActions)

    /** Bookmarks with notes, and a StudyPad with an entry, are in a change file not applied yet; the window still shows them. */
    private suspend fun bookmarksStillToArrive(f: Fixture): LateBookmarks {
        loadPageSaveKoin(f)
        val dao = { f.container.bookmarkDb.bookmarkDao() }
        val label = BookmarkEntities.Label(name = "late")
        val bible = BookmarkEntities.BibleBookmark(kjvOrdinalStart = 5, kjvOrdinalEnd = 5, ordinalStart = 5, ordinalEnd = 5, startOffset = null, endOffset = null, playbackSettings = null, customIcon = null,
            v11n = checkNotNull(org.crosswire.jsword.versification.system.Versifications.instance().getVersification("KJVA")))
        val generic = BookmarkEntities.GenericBookmark(key = "key", bookInitials = "Book", ordinalStart = 1, ordinalEnd = 1, startOffset = null, endOffset = null, customIcon = null)
        val entry = BookmarkEntities.StudyPadTextEntry(labelId = label.id, orderNumber = 0)
        f.cloudHas(bookmarks, {}, 1000L to {
            dao().insert(label)
            dao().insert(bible)
            dao().saveBookmarkNote(bible.id, "cloud bible", "HTML")
            dao().insert(generic)
            dao().saveGenericBookmarkNote(generic.id, "cloud generic", "HTML")
            dao().insert(entry)
            dao().insert(BookmarkEntities.StudyPadTextEntryText(entry.id, "cloud entry"))
        })
        f.adapter.corruptIds += "BOOKMARKS-patch-1"
        f.join(bookmarks, InitialOperation.FETCH_INITIAL)
        f.cloud.synchronize()
        assertNull(dao().bibleBookmarkById(bible.id), "sanity: the change file is not applied")
        val launcher = OrderedLauncher(f.scope)
        val control = BookmarkControl(WindowControl(), f.settings, StubCoreStrings(), launcher, net.bible.service.format.SaxTextPolicy.entries.first())
        return LateBookmarks(bible.id, generic.id, label.id, entry.id, control, BookmarkJsActions(launcher, control))
    }

    private fun toldTexts(f: Fixture) = listOfNotNull((f.dialogs.pending.value?.request as? AppDialogRequest.Message)?.message)

    private suspend fun LateBookmarks.save(kind: String, text: String, madeFrom: String?, window: String = "w") = when (kind) {
        "bible" -> actions.saveBibleBookmarkNote(window, bible, text, madeFrom)
        "generic" -> actions.saveGenericBookmarkNote(window, generic, text, madeFrom)
        else -> actions.updateStudyPadTextEntryText(window, entry, text, madeFrom)
    }.join()

    private suspend fun LateBookmarks.stored(f: Fixture, kind: String) = f.container.bookmarkDb.bookmarkDao().let {
        when (kind) {
            "bible" -> it.bibleBookmarkById(bible)?.notes
            "generic" -> it.genericBookmarkById(generic)?.notes
            else -> it.studyPadTextEntryById(entry)?.text
        }
    }

    private val kinds = listOf("bible", "entry", "generic")

    /** #4384: these texts were dropped with a log line only. */
    @Test fun textsOfBookmarksAndEntriesThatHaveNotArrivedAreKeptAndTold() = withFixture { f ->
        val late = bookmarksStillToArrive(f)
        for (kind in kinds) {
            late.save(kind, "$kind typed", madeFrom = "shown")
            late.save(kind, "$kind typed text", madeFrom = "$kind typed")
        }
        assertEquals(kinds.map { "$it typed text" as String? }, allPageTexts(f).sortedBy { it }, "one page for each text")
        assertEquals(listOf(StubCoreStrings().myDocumentPageTextKept(StubCoreStrings().unsavedPagesName)), toldTexts(f))
        assertEquals(setOf(MyDocumentContentType.HTML), f.documents.allDocuments().flatMap { f.documents.pagesForDocument(it.id) }.map { it.contentType }.toSet())

        // The rows arrive while the editor is open. Closed and opened again, it still starts from what was typed.
        finishCopy(f)
        for (kind in kinds) {
            late.save(kind, "$kind typed text, more", madeFrom = "$kind typed text")
            assertEquals("cloud $kind", late.stored(f, kind))
        }
        assertEquals(kinds.map { "$it typed text, more" as String? }, allPageTexts(f).sortedBy { it })

        // An editor that shows the arrived text edits it, also when it is opened right after the other one.
        for (kind in kinds) {
            late.save(kind, "cloud $kind, edited", madeFrom = "cloud $kind")
            assertEquals("cloud $kind, edited", late.stored(f, kind))
        }
        assertEquals(kinds.map { "$it typed text, more" as String? }, allPageTexts(f).sortedBy { it })
    }

    /** The editor was opened on a missing row and saves nothing before the row arrives. */
    @Test fun anEditorOpenedBeforeItsBookmarkArrivedDoesNotReplaceTheNote() = withFixture { f ->
        val late = bookmarksStillToArrive(f)
        finishCopy(f)
        for (kind in kinds) {
            late.save(kind, "$kind typed", madeFrom = "shown")
            late.save(kind, "$kind typed text", madeFrom = "$kind typed")
            assertEquals("cloud $kind", late.stored(f, kind))
        }
        assertEquals(kinds.map { "$it typed text" as String? }, allPageTexts(f).sortedBy { it })
    }

    /** #4400: the kept page has the type of the editor that wrote the text, not of the setting; the arrived note stays. */
    @Test fun aTextKeptElsewhereKeepsTheContentTypeOfItsEditor() = withFixture { f ->
        val late = bookmarksStillToArrive(f)
        late.actions.saveBibleBookmarkNote("w", late.bible, "typed before", "shown", TextContentType.MARKDOWN).join()
        finishCopy(f)
        late.actions.saveGenericBookmarkNote("w", late.generic, "typed after", "shown", TextContentType.MARKDOWN).join()
        late.actions.updateStudyPadTextEntryText("w", late.entry, "typed entry", "shown", TextContentType.MARKDOWN).join()
        late.actions.saveBibleBookmarkNote("other", late.bible, "typed html", "shown", TextContentType.HTML).join()
        val types = f.documents.allDocuments().flatMap { f.documents.pagesForDocument(it.id) }.groupingBy { it.contentType }.eachCount()
        assertEquals(mapOf(MyDocumentContentType.MARKDOWN to 3, MyDocumentContentType.HTML to 1), types)
        assertEquals(TextContentType.HTML, f.container.bookmarkDb.bookmarkDao().genericBookmarkById(late.generic)?.notesContentType)
        assertEquals("cloud generic", late.stored(f, "generic"))
    }

    /** Another window of this device changed the text: the last save counts, as always. */
    @Test fun aTextWrittenOnThisDeviceIsReplacedByAnotherWindow() = withFixture { f ->
        val late = bookmarksStillToArrive(f)
        finishCopy(f)
        for (kind in kinds) {
            late.save(kind, "from a", madeFrom = "cloud $kind", window = "a")
            late.save(kind, "from b", madeFrom = "cloud $kind", window = "b")
            assertEquals("from b", late.stored(f, kind))
        }
        assertEquals(emptyList<String?>(), allPageTexts(f))
    }

    /** Opened again on the same missing row, the editor may start from what the window shows: the first text stays. */
    @Test fun aSecondEditorOfAMissingBookmarkKeepsTheFirstText() = withFixture { f ->
        val late = bookmarksStillToArrive(f)
        late.save("bible", "first", madeFrom = "shown")
        late.save("bible", "second", madeFrom = "shown")
        late.save("bible", "third", madeFrom = "shown", window = "other window")
        late.save("bible", " ", madeFrom = "second")
        assertEquals(listOf<String?>("first", "second", "third"), allPageTexts(f).sortedBy { it })
    }

    /** The sync log names only the deleted label. */
    @Test fun aTextOfAnEntryDeletedWithItsLabelIsNotKept() = withFixture { f ->
        val late = bookmarksStillToArrive(f)
        finishCopy(f)
        late.control.deleteLabel(checkNotNull(f.container.bookmarkDb.bookmarkDao().labelById(late.label)))
        late.save("entry", "typed", madeFrom = "cloud entry")
        assertEquals(emptyList<String?>(), allPageTexts(f))
    }

    /** The run started from what the editor showed, and the rows arrived before it ended. */
    @Test fun anAiResultDoesNotReplaceANoteThatArrivedDuringTheRun() = withFixture { f ->
        val late = bookmarksStillToArrive(f)
        loadKoinModules(module { single { late.control } })
        finishCopy(f)
        for ((type, id) in listOf(NoteEditorEntityType.BOOKMARK_NOTE to late.bible, NoteEditorEntityType.BOOKMARK_NOTE to late.generic, NoteEditorEntityType.STUDYPAD_TEXT to late.entry)) {
            val run = AgentContext(promptId = IdType(), noteEditorEntityType = type, noteEditorEntityId = id.toString(), noteEditorContent = "shown")
            assertEquals<Any>(AgentExecutor.NoteSave.KeptIn(StubCoreStrings().unsavedPagesName), AgentExecutor().saveNoteContent(run, "AI text"))
        }
        for (kind in kinds) assertEquals("cloud $kind", late.stored(f, kind))
        assertEquals(3, allPageTexts(f).count { it == "AI text" })
        val seen = AgentContext(promptId = IdType(), noteEditorEntityType = NoteEditorEntityType.BOOKMARK_NOTE, noteEditorEntityId = late.generic.toString(), noteEditorContent = "cloud generic")
        assertEquals<Any>(AgentExecutor.NoteSave.Updated, AgentExecutor().saveNoteContent(seen, "AI text of it"))
        assertEquals("AI text of it", late.stored(f, "generic"))
    }

    /** The web view turns CR LF of a note into LF ([net.bible.android.misc.wrapString]): the user has seen the text. */
    @Test fun aNoteWithOtherLineEndsIsEditedInPlace() = withFixture { f ->
        val late = bookmarksStillToArrive(f)
        finishCopy(f)
        f.db(bookmarks).localDb.useWriterConnectionMarked { it.exec("UPDATE BibleBookmarkNotes SET notes = 'one' || char(13) || char(10) || 'two'") }
        f.db(bookmarks).dao.clearLog()
        assertEquals("one\r\ntwo", late.stored(f, "bible"), "sanity")
        late.save("bible", "one\ntwo, edited", madeFrom = "one\ntwo")
        assertEquals("one\ntwo, edited", late.stored(f, "bible"))
        assertEquals(emptyList<String?>(), allPageTexts(f))
    }

    /** The user opened the kept page and edited it there, while the first editor was still open. */
    @Test fun aKeptPageEditedElsewhereIsNotReplaced() = withFixture { f ->
        val late = bookmarksStillToArrive(f)
        late.save("bible", "typed", madeFrom = "shown")
        val document = checkNotNull(f.documents.documentByInitials(MyDocumentBookManager.UNSAVED_PAGES_INITIALS))
        val page = f.documents.pagesForDocument(document.id).single()
        MyDocumentBookManager.getPageRawContent(document.initials, page.pageKey, editor = "b")
        assertNull(MyDocumentBookManager.savePageContent(page.id, "typed, edited there", null, editor = "b"))
        late.save("bible", "typed on", madeFrom = "typed")
        late.save("bible", "typed on and on", madeFrom = "typed on")
        assertEquals(listOf<String?>("typed on and on", "typed, edited there"), allPageTexts(f).sortedBy { it })
    }

    @Test fun aTextOfABookmarkDeletedHereIsNotKept() = withFixture { f ->
        val late = bookmarksStillToArrive(f)
        finishCopy(f)
        val dao = f.container.bookmarkDb.bookmarkDao()
        dao.deleteBookmarksById(listOf(late.bible))
        late.actions.saveBibleBookmarkNote("w", late.bible, "typed", null).join()
        assertEquals(emptyList<String?>(), allPageTexts(f))
    }

    @Test fun anAiResultForABookmarkOrEntryThatHasNotArrivedIsKept() = withFixture { f ->
        val late = bookmarksStillToArrive(f)
        loadKoinModules(module { single { late.control } })
        for ((type, id) in listOf(NoteEditorEntityType.BOOKMARK_NOTE to late.bible, NoteEditorEntityType.STUDYPAD_TEXT to late.entry)) {
            val run = AgentContext(promptId = IdType(), noteEditorEntityType = type, noteEditorEntityId = id.toString(), noteEditorContent = "shown")
            assertEquals<Any>(AgentExecutor.NoteSave.KeptIn(StubCoreStrings().unsavedPagesName), AgentExecutor().saveNoteContent(run, "AI text for $type"))
        }
        assertEquals(listOf<String?>("AI text for BOOKMARK_NOTE", "AI text for STUDYPAD_TEXT"), allPageTexts(f).sortedBy { it })
    }

    @Test fun anEntryForAStudyPadThatHasNotArrivedIsRefusedAloud() = withFixture { f ->
        val late = bookmarksStillToArrive(f)
        val told = CopyOnWriteArrayList<String>()
        val subscription = net.bible.android.control.event.UserMessages.messages.subscribe { told += it.toString() }
        try {
            late.actions.createStudyPadEntry("w", late.label, "none", null).join()
            late.actions.createStudyPadEntry("w", late.label, "journal", late.entry).join()
        } finally { subscription.cancel() }
        assertEquals(2, told.count { StubCoreStrings().studyPadEntryNotAdded in it }, "$told")
    }

    private val richText = """<div>See <a href="osis://?osis=John.3.16">John 3:16</a> <u>now</u></div>"""

    /** An AI edit of [entity], opened in an editor that writes HTML. */
    private fun aiEditOf(type: NoteEditorEntityType, id: IdType, madeFrom: String, editorType: TextContentType = TextContentType.HTML) = AgentContext(
        promptId = IdType(), noteEditorEntityType = type, noteEditorEntityId = id.toString(), noteEditorContent = madeFrom, noteEditorContentType = editorType.name)

    /** #4422: the text and its type are saved together, whatever the model answered. */
    @Test fun anAiEditOfANoteIsStoredWithTheTypeOfItsText() = withFixture { f ->
        val late = bookmarksStillToArrive(f)
        loadKoinModules(module { single { late.control } })
        finishCopy(f)
        val dao = f.container.bookmarkDb.bookmarkDao()
        val storedType: Map<String, suspend () -> TextContentType?> = mapOf(
            "generic" to { dao.genericBookmarkById(late.generic)?.notesContentType },
            "entry" to { dao.studyPadTextEntryById(late.entry)?.contentType },
        )
        for ((kind, type, id) in listOf(
            Triple("generic", NoteEditorEntityType.BOOKMARK_NOTE, late.generic),
            Triple("entry", NoteEditorEntityType.STUDYPAD_TEXT, late.entry),
        )) {
            suspend fun edit(answer: String, editorType: TextContentType): TextContentType? {
                val context = aiEditOf(type, id, checkNotNull(late.stored(f, kind)), editorType)
                assertEquals<Any>(AgentExecutor.NoteSave.Updated, AgentExecutor().saveNoteContent(context, answer))
                return storedType.getValue(kind)()
            }
            assertEquals(TextContentType.HTML, edit(richText, TextContentType.HTML), kind)
            assertEquals(richText, late.stored(f, kind))
            assertEquals(TextContentType.MARKDOWN, edit("# Title\n\n**bold**", TextContentType.HTML), kind)
            assertEquals("# Title\n\n**bold**", late.stored(f, kind))
            assertEquals(TextContentType.MARKDOWN, edit("plain", TextContentType.MARKDOWN), kind)
        }
    }

    /** #4422, and a page is edited on in the type of the editor that is open. */
    @Test fun anAiEditOfAPageIsStoredWithTheTypeOfItsText() = withFixture { f ->
        loadPageSaveKoin(f)
        val document = addDocument(f, "MyDoc_ai", "<p>old</p>")
        val pageId = f.documents.pagesForDocument(document.id).single().id
        f.documents.update(checkNotNull(f.documents.pageById(pageId)).apply { contentType = MyDocumentContentType.HTML })
        suspend fun stored() = f.documents.pageByIdWithContent(pageId)?.let { it.contentType to it.content }
        suspend fun edit(answer: String) {
            val context = aiEditOf(NoteEditorEntityType.MY_DOCUMENT_PAGE, pageId, checkNotNull(storedText(f, pageId)))
            assertEquals<Any>(AgentExecutor.NoteSave.Updated, AgentExecutor().saveNoteContent(context, answer))
        }
        edit(richText)
        assertEquals<Any?>(MyDocumentContentType.HTML to richText, stored())

        val opened = MyDocumentBookManager.getPageRawContent("MyDoc_ai", "page", editor = "a")
        assertEquals("HTML", opened?.contentType)
        edit("**bold**")
        assertEquals<Any?>(MyDocumentContentType.MARKDOWN to "**bold**", stored())
        MyDocumentBookManager.savePageContent(pageId, "$richText typed", null, editor = "a")
        assertEquals<Any?>(MyDocumentContentType.HTML to "$richText typed", stored(), "the HTML editor that was open")
    }

    /** #4422: OSIS is markup too, and is edited in the HTML editor. */
    @Test fun anAiEditKeepsAnOsisPage() = withFixture { f ->
        loadPageSaveKoin(f)
        val pageId = f.documents.pagesForDocument(addDocument(f, "MyDoc_osis", "<p>old</p>").id).single().id
        AgentExecutor().saveNoteContent(aiEditOf(NoteEditorEntityType.MY_DOCUMENT_PAGE, pageId, "<p>old</p>"), "<p>new</p>")
        assertEquals(MyDocumentContentType.OSIS, f.documents.pageById(pageId)?.contentType)
        AgentExecutor().saveNoteContent(aiEditOf(NoteEditorEntityType.MY_DOCUMENT_PAGE, pageId, "<p>new</p>"), "- one\n- two")
        assertEquals(MyDocumentContentType.MARKDOWN, f.documents.pageById(pageId)?.contentType)
    }

    /** #4422: also when the text has to go to a page of its own. */
    @Test fun anAiTextKeptElsewhereHasTheTypeOfItsText() = withFixture { f ->
        val late = bookmarksStillToArrive(f)
        loadKoinModules(module { single { late.control } })
        AgentExecutor().saveNoteContent(aiEditOf(NoteEditorEntityType.STUDYPAD_TEXT, late.entry, "shown"), richText)
        AgentExecutor().saveNoteContent(aiEditOf(NoteEditorEntityType.MY_DOCUMENT_PAGE, IdType(), "shown"), richText)
        AgentExecutor().saveNoteContent(aiEditOf(NoteEditorEntityType.MY_DOCUMENT_PAGE, IdType(), "shown"), "**bold**")
        val kept = f.documents.allDocuments().flatMap { f.documents.pagesForDocument(it.id) }.map { it.contentType to storedText(f, it.id) }
        assertEquals(setOf(MyDocumentContentType.HTML to richText, MyDocumentContentType.MARKDOWN to "**bold**"), kept.toSet<Any>())
        assertEquals(3, kept.size)
    }

    private companion object {
        const val PLAN = "y1ntpspr"
        const val DOCUMENT_KEY = "mydocument-sync"
    }

    /** A bookmark write that waited for the swap lands in the cloud's copy only when its sync state is ready: it must be uploaded. */
    @Test fun aWriteHeldBackByACopyFromTheCloudIsLoggedForUpload() = withFixture { f ->
        val bookmarks = SyncableDatabaseDefinition.BOOKMARKS
        val dao = { DatabaseContainer.instance.bookmarkDb.bookmarkDao() }
        f.cloudHas(bookmarks, { dao().insert(BookmarkEntities.Label(name = "cloud")) })
        val label = BookmarkEntities.Label(name = "written during the copy")
        var write: kotlinx.coroutines.Deferred<Unit>? = null
        f.cloud.mergeStageHookForTest = { if (it == "swapped") {
            val started = CoroutineScope(SupervisorJob() + Dispatchers.IO).async { DatabaseContainer.keepOpen { dao().insert(label) }; Unit }
            write = started
            // The pause after a write that got in: its time must be clearly below the watermark set next.
            withContext(Dispatchers.Default) { withTimeoutOrNull(1_000) { started.join() }; delay(50) }
        } }
        f.join(bookmarks, InitialOperation.FETCH_INITIAL)
        assertNotNull(write, "sanity").await()
        assertEquals(label.name, dao().labelById(label.id)?.name)
        val entry = f.db(bookmarks).dao.findLogEntries("Label", "UPSERT").singleOrNull { it.entityId1 == label.id }
        assertNotNull(entry, "no log entry: the write would never be uploaded")
        assertTrue(entry.lastUpdated > assertNotNull(f.db(bookmarks).dao.getLong(LAST_PATCH_WRITTEN_KEY)))
    }
}
