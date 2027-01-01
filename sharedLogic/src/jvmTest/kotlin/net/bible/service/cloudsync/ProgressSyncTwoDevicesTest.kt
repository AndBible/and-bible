/*
 * Copyright (c) 2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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
package net.bible.service.cloudsync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withTimeoutOrNull
import net.bible.android.control.progress.ProgressChange
import net.bible.android.control.progress.ProgressControl
import net.bible.android.control.versification.BookInstallWatcher
import net.bible.android.database.IdType
import net.bible.android.database.SyncConfiguration
import net.bible.android.database.bookmarks.KJVA
import net.bible.android.database.progress.MemorizedVerse
import net.bible.service.cloudsync.documents.DocumentSync
import net.bible.service.cloudsync.documents.DocumentSyncSettings
import net.bible.service.cloudsync.ios.StubCoreStrings
import net.bible.service.common.ReadingProgressSettings
import net.bible.service.common.ReadingProgressSettingsBundle
import net.bible.service.common.ReadingProgressSettingsStore
import net.bible.service.db.DatabaseContainer
import net.bible.service.db.DatabaseHost
import net.bible.service.db.FakeDatabaseHost
import net.bible.service.db.newTestDir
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
import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.passage.VerseRange
import org.crosswire.jsword.versification.BibleBook
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.koin.mp.KoinPlatform
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * #4356: reading progress between two devices through the real sync ([CloudSync.synchronize] and the join operations)
 * against one in-memory cloud. Each device has its own database directory, identifier, [CloudSync] and settings store;
 * [on] makes one of them the app's current device ([DatabaseContainer] is a singleton).
 */
class ProgressSyncTwoDevicesTest {
    private class Device(val name: String, val dir: String, cloud: Cloud) {
        val host: DatabaseHost = object : DatabaseHost by FakeDatabaseHost(dir) { override val deviceIdentifier = name }
        lateinit var container: DatabaseContainer
        lateinit var sync: CloudSync
        lateinit var store: ReadingProgressSettingsStore
        lateinit var settings: DatabaseAppSettings
        val adapter = cloud
        val env = object : AppEnvironment {
            override val isInitialized = true
            override val deviceIdentifier = name
            override val isDiscrete = false
            override val isBeta = false
            override val isDebugMode = false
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
        val accessor get() = DatabaseContainer.databaseAccessorsByCategory.getValue(SyncableDatabaseDefinition.PROGRESS)
        val dao get() = container.progressDb.progressDao()
    }

    /** An in-memory cloud with server times that only grow; names are unique per folder, as on WebDAV. */
    private class Cloud(private val dir: Path) : CloudAdapter {
        private var nextId = 0
        private var lastTime = 0L
        private fun tick() = maxOf(System.currentTimeMillis(), lastTime + 1).also { lastTime = it }
        private val entries = java.util.concurrent.CopyOnWriteArrayList<CloudFile>()
        private val folders: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        private val contents = java.util.concurrent.ConcurrentHashMap<String, Path>()
        override val signedIn = true
        override suspend fun signIn() = true
        override suspend fun signOut() {}
        override suspend fun listFiles(parentsIds: List<String>?, name: String?, mimeType: String?, createdTimeAtLeast: Long?) =
            entries.filter { e ->
                (parentsIds == null || e.parentId in parentsIds) && (name == null || e.name == name) &&
                    (mimeType == null || e.id in folders) && (createdTimeAtLeast == null || e.createdTime > createdTimeAtLeast) &&
                    (parentsIds == null || mimeType != null || e.id !in folders)
            }
        override suspend fun getFolders(parentId: String) = entries.filter { it.parentId == parentId && it.id in folders }
        override suspend fun download(id: String, sink: Sink, onProgress: DownloadProgressListener?) {
            sink.buffer().use { out -> FileSystem.SYSTEM.source(contents.getValue(id)).use { out.writeAll(it) } }
        }
        override suspend fun createNewFolder(name: String, parentId: String?): CloudFile {
            val parent = parentId ?: "root"
            return entries.firstOrNull { it.parentId == parent && it.name == name && it.id in folders }
                ?: CloudFile("folder-${nextId++}", name, 0L, tick(), parent).also { folders += it.id; entries += it }
        }
        override suspend fun get(id: String) = entries.firstOrNull { it.id == id } ?: throw okio.FileNotFoundException(id)
        override suspend fun upload(name: String, file: Path, parentId: String): CloudFile {
            if (entries.any { it.parentId == parentId && it.name == name }) throw CloudFileExistsException(name)
            val copy = dir / "cloud-$nextId"
            FileSystem.SYSTEM.copy(file, copy)
            return CloudFile("file-${nextId++}", name, FileSystem.SYSTEM.metadata(copy).size ?: 0L, tick(), parentId)
                .also { contents[it.id] = copy; entries += it }
        }
        override suspend fun delete(id: String) { entries.removeAll { it.id == id || it.parentId == id } }
        override suspend fun isSyncFolderKnown(dbDef: SyncableDatabaseAccessor<*>, name: String, id: String) = true
        override suspend fun makeSyncFolderKnown(dbDef: SyncableDatabaseAccessor<*>, name: String, id: String) {}
        override suspend fun getConfigs(dbDef: SyncableDatabaseAccessor<*>) = emptyList<SyncConfiguration>()
    }

    private val hostField = DatabaseContainer::class.java.getDeclaredField("_host").apply { isAccessible = true }
    private val instanceField = DatabaseContainer::class.java.getDeclaredField("_instance").apply { isAccessible = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val launcher = OrderedLauncher(scope)
    private lateinit var restoreGlobals: () -> Unit
    private lateinit var root: String
    private lateinit var a: Device
    private lateinit var b: Device
    private lateinit var current: Device

    @BeforeTest fun setUp() {
        assertNull(KoinPlatform.getKoinOrNull(), "a Koin context leaked into this test")
        val host = hostField.get(null)
        val instance = instanceField.get(null)
        val ready = DatabaseContainer.ready
        val factory = DatabaseContainer.containerFactory
        restoreGlobals = {
            hostField.set(null, host)
            instanceField.set(null, instance)
            DatabaseContainer.ready = ready
            DatabaseContainer.containerFactory = factory
        }
        root = newTestDir()
        startKoin { modules(module { this.factory { current.store } }) }
        val cloud = Cloud(root.toPath())
        runBlocking { a = newDevice("device-a", cloud); b = newDevice("device-b", cloud) }
    }

    @AfterTest fun tearDown() {
        try {
            scope.cancel()
            runBlocking(NonCancellable) {
                for (device in listOf(a, b)) {
                    select(device)
                    DatabaseContainer.aiLifetime.replace { device.container.closeAllOwned(it) }
                }
            }
        } finally {
            stopKoin()
            restoreGlobals()
            FileSystem.SYSTEM.deleteRecursively(root.toPath())
        }
    }

    private fun select(device: Device) {
        current = device
        hostField.set(null, device.host)
        instanceField.set(null, device.container)
        DatabaseContainer.containerFactory = { device.container }
        DatabaseContainer.ready = true
    }

    private suspend fun newDevice(name: String, cloud: Cloud): Device {
        val dir = "$root/$name".also { FileSystem.SYSTEM.createDirectories(it.toPath()) }
        val device = Device(name, dir, cloud)
        hostField.set(null, device.host)
        instanceField.set(null, null)
        device.container = DatabaseContainer.create()
        select(device)
        val container = device.container
        val settings = DatabaseAppSettings({ container.settingsStore }, { true }).also { device.settings = it }
        val docSettings = DocumentSyncSettings({ container.documentSyncDb.documentSyncPreferencesDao() },
            { container.documentSyncDb.cloudListingStateDao() }, { container.documentSyncDb.cloudDocumentSyncTimestampDao() }, launcher, device.env)
        val starter = object : DocumentSyncStarter {
            override fun pushDocuments(initials: List<String>) {}
            override fun start(push: List<String>, download: List<String>, remove: List<String>, purge: List<String>, uninstall: List<String>) {}
            override fun stop() {}
        }
        lateinit var documents: DocumentSync
        val provider = DocumentSyncProvider { documents }
        val sync = CloudSync(AppDialogController(), StubCoreStrings(), device.env, settings, object : CloudAdapterFactory {
            override val available = listOf("test")
            override fun displayName(id: String) = id
            override fun create(id: String) = cloud
        }, SyncScheduler { error("not scheduled") }, starter, provider, docSettings).also { device.sync = it }
        val watcher = BookInstallWatcher(launcher, starter, provider, docSettings, object : AddonCatalog {
            override fun clearCaches() {}
            override val readingPlans = emptyMap<String, net.bible.sharedlogic.platform.AddonReadingPlan>()
            override val strongsAddons = emptyList<net.bible.sharedlogic.platform.StrongsAddonRef>()
            override val knowledgeGraphLanguages = emptyList<net.bible.sharedlogic.platform.KnowledgeGraphLanguageAddon>()
        })
        documents = DocumentSync(device.env, CloudSyncProvider { sync }, starter, watcher, docSettings, { error("no backup") })
        // As SharedBindings builds it: the row is followed through Room's invalidation tracker only.
        device.store = ReadingProgressSettingsStore(OrderedLauncher(scope), { container.progressDb.globalReadingProgressSettingsDao() },
            syncReplacements = sync.workspaceRefreshRequired, appScope = scope,
            invalidations = { container.progressDb.invalidationTracker.createFlow("GlobalReadingProgressSettings").map { } })
        device.store.load()
        assertEquals(true, sync.signIn())
        return device
    }

    /** Runs [block] with [device] as the app's device. */
    private suspend fun <T> on(device: Device, block: suspend Device.() -> T): T {
        select(device)
        return device.block().also { awaitSettingsRow(device) }
    }

    /** The settings snapshot is written and re-read asynchronously: wait until it shows the stored row. */
    private suspend fun awaitSettingsRow(device: Device) {
        var row: Any? = null
        val settled = withTimeoutOrNull(5_000) {
            while (true) {
                row = device.container.progressDb.globalReadingProgressSettingsDao().get()
                if (row == null || row == device.store.current) break
                delay(10)
            }
            true
        }
        assertEquals(true, settled, "${device.name}: snapshot ${device.store.current} never became the row $row")
        delay(5) // the next edit is stamped later than everything before it
    }

    private suspend fun sync(device: Device) = on(device) { assertEquals(true, sync.synchronize(allowInteraction = false), "$name sync pass") }

    private suspend fun join(device: Device, operation: CloudSync.InitialOperation) {
        on(device) {
            SyncableDatabaseDefinition.PROGRESS.setSyncEnabled(settings, true)
            val db = accessor
            sync.executeJoin(db, sync.probeJoin(db), operation, backgroundErrors = true)
        }
        sync(device)
    }

    private suspend fun joinBoth() {
        join(a, CloudSync.InitialOperation.CREATE_NEW)
        join(b, CloudSync.InitialOperation.FETCH_INITIAL)
    }

    private fun verses(start: Int, end: Int) = VerseRange(KJVA, Verse(KJVA, BibleBook.PS, 1, start), Verse(KJVA, BibleBook.PS, 1, end))
    private fun ordinals(range: IntRange) = range.map { Verse(KJVA, BibleBook.PS, 1, it).ordinal }

    private data class Shown(
        val cycle: Int, val readsPerChapter: Map<Int, Int>, val memorized: List<Int>, val targets: Set<Pair<Int, Int>>,
        val fullWords: Boolean,
    )

    /** What the user sees on [device]: Genesis reads of the current cycle, memorized verses, targets. */
    private suspend fun shown(device: Device) = on(device) {
        Shown(
            ProgressControl.getCurrentCycle(), ProgressControl.getChapterReadCountsForBook(BibleBook.GEN),
            dao.allMemorizedVerses().map { it.kjvOrdinal }.sorted(),
            dao.allMemorizationTargets().map { it.kjvOrdinalStart to it.kjvOrdinalEnd }.toSet(),
            ReadingProgressSettings.memorizeTypeFullWords,
        )
    }

    private suspend fun read(chapter: Int) = ProgressControl.recordChapterRead(KJVA, BibleBook.GEN, chapter)

    @Test fun everyTableReachesTheOtherDeviceBothWays() = runBlocking {
        joinBoth()
        on(a) {
            read(1); read(1); read(2)
            ProgressControl.markVerseMemorized(verses(1, 3))
            ProgressControl.addMemorizationTarget(verses(1, 6))
            ReadingProgressSettings.memorizeTypeFullWords = true
        }
        sync(a); sync(b)
        val target = ordinals(1..6).let { it.first() to it.last() }
        val expected = Shown(1, mapOf(1 to 2, 2 to 1), ordinals(1..3), setOf(target), true)
        assertEquals(expected, shown(a))
        assertEquals(expected, shown(b))

        on(b) { read(3); ProgressControl.markVerseMemorized(verses(4, 4)) }
        sync(b); sync(a)
        val both = expected.copy(readsPerChapter = mapOf(1 to 2, 2 to 1, 3 to 1), memorized = ordinals(1..4))
        assertEquals(both, shown(b))
        assertEquals(both, shown(a))
    }

    @Test fun removalsReachTheOtherDevice() = runBlocking {
        on(a) {
            read(1); read(1); read(2)
            ProgressControl.markVerseMemorized(verses(1, 3))
            ProgressControl.addMemorizationTarget(verses(1, 6))
        }
        joinBoth()
        assertEquals(shown(a), shown(b))
        on(b) {
            ProgressControl.deleteReadHistoryEntries(ProgressControl.getReadHistoryForChapter(BibleBook.GEN, 1))
            ProgressControl.unmarkVerseMemorized(verses(2, 3))
            ProgressControl.removeMemorizationTargetByRange(verses(5, 6))
        }
        sync(b); sync(a)
        val expected = Shown(1, mapOf(2 to 1), ordinals(1..1), setOf(ordinals(1..4).let { it.first() to it.last() }), false)
        assertEquals(expected, shown(b))
        assertEquals(expected, shown(a))

        // Memorized again after the removal: the canonical id is the same row.
        on(a) { ProgressControl.markVerseMemorized(verses(2, 2)) }
        sync(a); sync(b)
        assertEquals(ordinals(1..2), shown(b).memorized)
    }

    @Test fun aNewCycleMovesTheOtherDeviceAndLaterReadsLandInIt() = runBlocking {
        joinBoth()
        on(a) { read(1) }
        sync(a); sync(b)
        on(a) { ProgressControl.startNewCycle() }
        sync(a); sync(b)
        assertEquals(2, shown(b).cycle)
        assertEquals(emptyMap(), shown(b).readsPerChapter)
        on(b) { read(5) }
        sync(b); sync(a)
        assertEquals(mapOf(5 to 1), shown(a).readsPerChapter)
        assertEquals(shown(a), shown(b))
    }

    /** B reads (cycle 1) and changes a memorization setting while A, not synced yet, starts cycle 2. */
    @Test fun concurrentNewCycleAndReadsConverge() = runBlocking {
        joinBoth()
        on(a) { read(1); ProgressControl.startNewCycle(); read(2) }
        on(b) { read(3); ReadingProgressSettings.memorizeTypeFullWords = true }
        sync(a); sync(b); sync(a)
        assertEquals(shown(a), shown(b))
        assertEquals(2, shown(a).cycle)
    }

    @Test fun mergeKeepsTheProgressOfBothDevices() = runBlocking {
        on(a) {
            read(1); ProgressControl.startNewCycle(); read(2)
            ProgressControl.markVerseMemorized(verses(1, 2))
            ProgressControl.addMemorizationTarget(verses(1, 3))
        }
        on(b) {
            read(4)
            // A row of an older app version: a random id for the same verse.
            dao.insertMemorizedVerse(MemorizedVerse(id = IdType(), kjvOrdinal = ordinals(2..2).single()))
            ProgressControl.markVerseMemorized(verses(5, 5))
            ProgressControl.addMemorizationTarget(verses(5, 6))
            ReadingProgressSettings.memorizeTypeFullWords = true
        }
        join(a, CloudSync.InitialOperation.CREATE_NEW)
        join(b, CloudSync.InitialOperation.MERGE)
        sync(a); sync(b)
        assertEquals(shown(a), shown(b))
        assertEquals(ordinals(1..2) + ordinals(5..5), shown(a).memorized)
        assertEquals(2, shown(a).targets.size)
        assertEquals(2, shown(a).cycle)
        for (device in listOf(a, b)) on(device) {
            assertEquals(mapOf(1 to 1, 4 to 1), ProgressControl.getChapterReadCountsForBook(BibleBook.GEN, 1), name)
            assertEquals(mapOf(2 to 1), ProgressControl.getChapterReadCountsForBook(BibleBook.GEN, 2), name)
        }
        // A read made after the merge reaches the other device too.
        on(b) { read(7) }
        sync(b); sync(a)
        assertEquals(mapOf(2 to 1, 7 to 1), shown(a).readsPerChapter)
    }

    /** One change per sync pass, after the settings row (the active cycle) is readable, and none when nothing came. */
    @Test fun aSyncPassReportsItsProgressRowsOnce() = runBlocking {
        joinBoth()
        val seen = java.util.concurrent.CopyOnWriteArrayList<Pair<ProgressChange, Int>>()
        val subscription = ProgressControl.changes.subscribe { seen += it to ReadingProgressSettings.activeCycle }
        try {
            on(a) { repeat(20) { read(it + 1) }; ProgressControl.markVerseMemorized(verses(1, 6)) }
            sync(a)
            seen.clear()
            sync(b)
            assertEquals(listOf<Pair<ProgressChange, Int>>(
                ProgressChange.Synced(readStatus = true, memorization = true, settings = false) to 0), seen.toList())
            on(a) { ProgressControl.startNewCycle() }
            sync(a)
            seen.clear()
            sync(b)
            assertEquals(listOf<Pair<ProgressChange, Int>>(
                ProgressChange.Synced(readStatus = true, memorization = false, settings = true) to 2), seen.toList())
            seen.clear()
            sync(b); sync(a)
            assertEquals(emptyList(), seen.toList())
        } finally {
            subscription.cancel()
        }
    }

    private suspend fun settingsEditsOf(device: Device) = device.accessor.localDb.syncDao()
        .findLogEntries("GlobalReadingProgressSettings", "UPSERT").filter { it.sourceDevice == device.name }

    /** An open Memorize document may send back what a sync brought; that is no edit of this device. */
    @Test fun anOpenDocumentEchoingSyncedSettingsLogsNoEdit() = runBlocking {
        joinBoth()
        on(a) { ReadingProgressSettings.memorizeTypeFullWords = true }
        sync(a); sync(b)
        on(b) {
            ReadingProgressSettings.setBundleFromJson(ReadingProgressSettings.getBundleAsJson())
            delay(200) // a write would be asynchronous
            assertEquals(emptyList(), settingsEditsOf(b))
        }
        on(a) { ProgressControl.startNewCycle() }
        sync(a); sync(b); sync(a)
        assertEquals(2, shown(a).cycle)
        assertEquals(shown(a), shown(b))
    }

    /** The page sends the field its user changed: the synced fields it does not know yet stay. */
    @Test fun aChangeMadeInAnOpenDocumentKeepsTheSyncedFields() = runBlocking {
        joinBoth()
        on(a) { ReadingProgressSettings.memorizeTypeFullWords = true }
        on(a) { ReadingProgressSettings.memorizeWordVisibility = "hidden" }
        sync(a); sync(b)
        on(b) {
            ReadingProgressSettings.setBundleFromJson("""{"memorizeErrorHeatmap":false}""")
            withTimeoutOrNull(5_000) { while (settingsEditsOf(b).isEmpty()) delay(10) }
            assertEquals(1, settingsEditsOf(b).size)
        }
        sync(b); sync(a)
        for (device in listOf(a, b)) on(device) {
            assertEquals(ReadingProgressSettingsBundle(
                memorizeTypeFullWords = true, memorizeWordVisibility = "hidden", memorizeErrorHeatmap = false,
            ), ReadingProgressSettings.getBundle(), name)
        }
    }
}
