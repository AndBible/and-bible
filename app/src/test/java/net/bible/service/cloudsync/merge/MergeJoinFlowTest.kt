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

package net.bible.service.cloudsync.merge

import net.bible.sharedcore.settings.SkipGapResult
import androidx.room3.Room
import androidx.room3.RoomDatabase
import net.bible.service.db.sqliteDriverFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import net.bible.android.AppDialogControllerResetRule
import net.bible.android.BibleApplication.Companion.application
import net.bible.android.TEST_SDK
import net.bible.android.DurableTestBibleApplication
import net.bible.android.database.BookmarkDatabase
import net.bible.android.database.bookmarks.BookmarkEntities
import net.bible.android.database.migrations.bookmarkMigrations
import net.bible.service.cloudsync.CloudSync
import net.bible.service.cloudsync.INITIAL_BACKUP_FILENAME
import net.bible.service.cloudsync.LAST_PATCH_WRITTEN_KEY
import net.bible.service.cloudsync.LAST_SYNCHRONIZED_KEY
import net.bible.service.cloudsync.SYNC_DEVICE_FOLDER_FILE_ID_KEY
import net.bible.service.cloudsync.SYNC_DEVICE_FOLDER_NAME_KEY
import net.bible.service.cloudsync.SYNC_FOLDER_FILE_ID_KEY
import net.bible.service.cloudsync.SyncableDatabaseAccessor
import net.bible.service.cloudsync.SyncableDatabaseDefinition
import net.bible.service.cloudsync.applyPatchesForDatabase
import net.bible.service.cloudsync.createTriggers
import net.bible.service.cloudsync.documents.DocumentStore
import net.bible.service.cloudsync.webdav.FakeDavServer
import net.bible.service.cloudsync.webdav.*
import net.bible.service.common.ArchiveUtils
import net.bible.service.common.CommonUtils
import net.bible.service.db.DatabaseContainer
import net.bible.service.db.openSqlite
import net.bible.service.db.exec
import net.bible.service.db.useWriterConnectionMarked
import net.bible.sharedcore.platform.AppEnvironment
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.ui.dialog.AppDialogController
import net.bible.service.cloudsync.answerJoinPlan
import net.bible.sharedcore.ui.dialog.AppDialogRequest
import net.bible.sharedcore.ui.dialog.AppDialogResult
import net.bible.sharedcore.webdav.*
import net.bible.test.DatabaseResetter
import okio.Path.Companion.toOkioPath
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.java.KoinJavaComponent.get
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.time.Duration.Companion.seconds

/**
 * The "Merge data" choice end to end through [CloudSync.synchronize], against the in-process WebDAV fake.
 *
 * Device B is the app's own [DatabaseContainer] (the real production path: `replacingDatabases`, the swap, the
 * second read-only connection of the natural-key re-key). Device A is a standalone bookmarks database on the bundled
 * driver whose data is put into the fake cloud by hand (initial file, patches) and which applies B's patch to see B's
 * rows.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = DurableTestBibleApplication::class, sdk = [TEST_SDK])
class MergeJoinFlowTest {
    private val dialogs: AppDialogController get() = get(AppDialogController::class.java)
    @get:Rule val dialogReset = AppDialogControllerResetRule()
    private val testDispatcher = StandardTestDispatcher()

    private val env get() = get<AppEnvironment>(AppEnvironment::class.java)
    private val settings get() = get<AppSettings>(AppSettings::class.java)
    private val cloud get() = get<CloudSync>(CloudSync::class.java)
    private val category = SyncableDatabaseDefinition.BOOKMARKS

    private val server = FakeDavServer(nowServer = System.currentTimeMillis())
    private val davState = object : WebDavStateStore { override var propagation = Propagation.UNKNOWN; override var certPin: CertPin? = null }
    private val davUi = object : WebDavSignInUi {
        override suspend fun confirmCertificate(info: DavCertificateInfo) = true
        override fun message(kind: WebDavMessage) = kind.name
    }
    private fun adapter(deviceId: String) = WebDavCloudAdapter(
        WebDavConfig("https://h/dav/", "me", "pw", "AndBible"), davState, davUi, deviceId = deviceId,
        clientFactory = { c, _ -> WebDavClient(createWebDavHttpClient(server.engine, c.username, c.password), c.serverUrl, c.username, c.password, { server.nowServer }) },
        nowMs = { server.nowServer },
    )

    private val adapterField = CloudSync::class.java.getDeclaredField("_adapter").apply { isAccessible = true }
    private var originalAdapter: Any? = null
    private val files = mutableListOf<File>()
    private val opened = mutableListOf<SyncableDatabaseAccessor<*>>()
    private val seenDialogs = mutableListOf<AppDialogRequest>()

    @Before fun setUp() {
        DatabaseResetter.resetDatabase() // before setMain: the reset itself hops to Main
        Dispatchers.setMain(testDispatcher)
        originalAdapter = adapterField.get(cloud)
        category.setSyncEnabled(settings, true)
    }

    @After fun tearDown() {
        cloud.mergeStageHookForTest = null
        adapterField.set(cloud, originalAdapter)
        category.setSyncEnabled(settings, false)
        dialogs.cancelAll()
        Dispatchers.resetMain()
        opened.forEach { runCatching { it.localDb.close() } }
        files.forEach { File(it.path).delete(); File(it.path + "-journal").delete() }
        DatabaseResetter.resetDatabase()
    }

    private val b: SyncableDatabaseAccessor<*> get() = DatabaseContainer.databaseAccessorsByCategory[category]!!
    private val bDao get() = (b.localDb as BookmarkDatabase).bookmarkDao()

    /** Device A: a standalone bookmarks database (journal mode TRUNCATE, as the other merge tests). */
    private suspend fun deviceA(): SyncableDatabaseAccessor<BookmarkDatabase> {
        val file = File.createTempFile("join-flow-a-", ".sqlite3", CommonUtils.tmpDir).also { files += it }
        fun open(path: String): BookmarkDatabase = Room.databaseBuilder(application, BookmarkDatabase::class.java, path)
            .addMigrations(*bookmarkMigrations)
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .setDriver(sqliteDriverFactory())
            .build()
        var db = open(file.absolutePath)
        val dbDef = SyncableDatabaseAccessor(db, { open(it) }, { db.close(); db = open(file.absolutePath); db },
            file.path, category, deviceId = "device-A")
        createTriggers(dbDef)
        dbDef.localDb.useWriterConnectionMarked { }
        return dbDef.also { opened += it }
    }

    private suspend fun SyncableDatabaseAccessor<BookmarkDatabase>.addLabel(name: String) =
        BookmarkEntities.Label(name = name).also { localDb.bookmarkDao().insert(it) }

    private val folderName get() = "${env.packageName}-sync-${category.name.lowercase()}"

    /** A creates the sync folder as `CREATE_NEW` does: folder, device folder, initial file made from its database with an empty log. */
    private suspend fun publishFromA(a: SyncableDatabaseAccessor<BookmarkDatabase>, adapterA: WebDavCloudAdapter, userVersion: Int? = null): String {
        val folder = adapterA.createNewFolder(folderName).id
        adapterA.createNewFolder("device-A", parentId = folder)
        a.dao.clearLog()
        val raw = File.createTempFile("initial-", ".sqlite3", CommonUtils.tmpDir).also { files += it }
        val gz = File.createTempFile("initial-", ".sqlite3.gz", CommonUtils.tmpDir).also { files += it }
        File(a.localDbPath).copyTo(raw, overwrite = true)
        if (userVersion != null) openSqlite(raw.absolutePath).use { it.exec("PRAGMA user_version = $userVersion") }
        ArchiveUtils.gzipFile(raw.toOkioPath(), gz.toOkioPath())
        adapterA.upload(INITIAL_BACKUP_FILENAME, gz.toOkioPath(), folder)
        return folder
    }

    private suspend fun signedInAdapters(): Pair<WebDavCloudAdapter, WebDavCloudAdapter> {
        val mine = adapter(env.deviceIdentifier)
        check(mine.signIn())
        adapterField.set(cloud, mine)
        val adapterA = adapter("device-A")
        check(adapterA.signIn())
        return mine to adapterA
    }

    /**
     * Runs [CloudSync.synchronize] and answers every dialog it raises: the options question with the choice at
     * [choice] ("merge", "fetch", "create" or "disable"), confirmations with Ok, messages with Ok.
     */
    private suspend fun kotlinx.coroutines.test.TestScope.syncAnswering(
        choice: String,
        pass: suspend () -> Boolean = { cloud.synchronize() },
        answer: (AppDialogRequest) -> AppDialogResult = { AppDialogResult.Ok },
    ) {
        val run = async(Dispatchers.IO) { pass() }
        val deadline = System.currentTimeMillis() + 60_000
        while (!run.isCompleted) {
            advanceUntilIdle()
            dialogs.pending.value?.let { shown ->
                seenDialogs += shown.request
                dialogs.respond(shown.id, when (val r = shown.request) {
                    is AppDialogRequest.SyncJoinPlan -> answerJoinPlan(r, choice)
                    else -> answer(r)
                })
            }
            check(System.currentTimeMillis() < deadline) { "sync did not finish; dialogs seen: $seenDialogs" }
            withContext(Dispatchers.Default) { delay(10) }
        }
        run.await()
    }

    /** Every row of the synced tables plus the sync bookkeeping tables, as sorted text (blobs quoted as hex). */
    private suspend fun dump(db: SyncableDatabaseAccessor<*>): Map<String, List<String>> = db.localDb.useWriterConnectionMarked { c ->
        val tables = db.tableDefinitions.map { it.tableName } + listOf("LogEntry", "SyncConfiguration", "SyncStatus")
        tables.associateWith { table ->
            val columns = c.usePrepared("SELECT name FROM pragma_table_info('$table')") { st -> buildList { while (st.step()) add(st.getText(0)) } }
            val row = columns.joinToString(" || '|' || ") { "quote(\"$it\")" }
            c.usePrepared("SELECT $row FROM \"$table\"") { st -> buildList { while (st.step()) add(st.getText(0)) } }.sorted()
        }
    }

    /** Whether the key is stored at all, whatever its value type (the long keys are invisible to `getString`). */
    /** Merge copies still around: the snapshot in the temp dir and the durable pristine copy next to the database. */
    private fun mergeTempFiles(): List<String> =
        File(env.tmpDir).listFiles { f -> f.name.startsWith("andbible-merge-") }!!.map { it.name } +
            File(b.localDbPath).parentFile!!.listFiles { f -> f.name.startsWith(File(b.localDbPath).name + ".merge-original") }!!.map { it.name }

    private suspend fun config(key: String) = b.dao.getConfig(key)?.let { it.stringValue ?: it.longValue ?: it.booleanValue }

    private suspend fun labelNames(): Set<String> =
        bDao.allLabelsSortedByName().map { it.name }.filter { it.startsWith("t-") }.toSet()

    @Test fun mergeKeepsBothAndUploads() = runTest(testDispatcher, timeout = 120.seconds) {
        val a = deviceA()
        a.addLabel("t-from-a")
        val (mine, adapterA) = signedInAdapters()
        val folder = publishFromA(a, adapterA)
        val deviceLabel = BookmarkEntities.Label(name = "t-from-b").also { bDao.insert(it) }

        syncAnswering(choice = "merge")

        val plan = seenDialogs.filterIsInstance<AppDialogRequest.SyncJoinPlan>().single()
        assertEquals(listOf("merge", "fetch", "create", "disable"), plan.choices.map { it.value })
        assertEquals("merge is the first choice and the default", "merge", plan.defaultChoice)
        assertTrue("both sets are kept on B", labelNames().containsAll(setOf("t-from-a", "t-from-b")))
        assertEquals(folder, config(SYNC_FOLDER_FILE_ID_KEY))
        assertNotNull(config(SYNC_DEVICE_FOLDER_FILE_ID_KEY))
        assertTrue(category.isSyncEnabled(settings))
        assertNotNull(config(LAST_PATCH_WRITTEN_KEY))
        assertEquals("no merge temp file is left", emptyList<String>(), mergeTempFiles())

        // B's device folder holds a patch with B's rows; A applies it and sees them.
        val bFolder = mine.getFolders(folder).single { it.name == config(SYNC_DEVICE_FOLDER_NAME_KEY) }
        val patch = adapterA.listFiles(parentsIds = listOf(bFolder.id)).single { it.name.endsWith(".sqlite3.gz") }
        val local = File.createTempFile("b-patch-", ".sqlite3.gz", CommonUtils.tmpDir).also { files += it }
        adapterA.download(patch.id, okio.FileSystem.SYSTEM.sink(local.toOkioPath()))
        applyPatchesForDatabase(a, env, local.toOkioPath())
        val aNames = a.localDb.bookmarkDao().allLabelsSortedByName().map { it.name }
        assertTrue("A sees B's label: $aNames", "t-from-b" in aNames)
        assertEquals("t-from-b", a.localDb.bookmarkDao().labelById(deviceLabel.id)?.name)
    }

    private suspend fun kotlinx.coroutines.test.TestScope.syncCollectingErrors(
        choice: String,
        answer: (AppDialogRequest) -> AppDialogResult = { AppDialogResult.Ok },
    ): List<net.bible.android.control.event.UserMessage.ErrorNotification> {
        val messages = java.util.concurrent.CopyOnWriteArrayList<net.bible.android.control.event.UserMessage>()
        val subscription = net.bible.android.control.event.UserMessages.messages.subscribe { messages.add(it) }
        try { syncAnswering(choice, answer = answer) } finally { subscription.cancel() }
        return messages.filterIsInstance<net.bible.android.control.event.UserMessage.ErrorNotification>()
    }

    private suspend fun uploadPatchFromA(a: SyncableDatabaseAccessor<BookmarkDatabase>, adapterA: WebDavCloudAdapter, folder: String, number: Int) {
        val aFolder = adapterA.getFolders(folder).single { it.name == "device-A" }
        val patch = checkNotNull(net.bible.service.cloudsync.createPatchForDatabase(a, env))
        adapterA.upload("$number.${a.version()}.sqlite3.gz", patch, aFolder.id)
    }

    /**
     * #4294 review B: A's patch 1 is missing and its patch 2 renames a label that B also has, with an older edit. While
     * the gap holds, no patch applies, so the merge would see the initial file's state: B's older row would win, be
     * stamped with the merge time and uploaded, and overwrite A's newer edit on every device. A gap fails the merge
     * instead: B's data is restored exactly, and the user is asked whether to skip the missing changes and merge. On
     * Cancel sync stays off and nothing is uploaded; the question said why, so no error follows.
     */
    @Test fun mergeWithAPatchGapIsUndoneSoTheHeldEditSurvives() = runTest(testDispatcher, timeout = 120.seconds) {
        val a = deviceA()
        val shared = a.addLabel("t-x-initial")
        val (mine, adapterA) = signedInAdapters()
        val folder = publishFromA(a, adapterA)
        a.localDb.bookmarkDao().update(shared.copy(name = "t-x-from-a"))
        uploadPatchFromA(a, adapterA, folder, 2)
        bDao.insert(shared.copy(name = "t-x-from-b"))
        b.localDb.useWriterConnectionMarked { it.exec("UPDATE LogEntry SET lastUpdated = 1000") }
        val before = dump(b)

        val strings = net.bible.test.testCoreStrings()
        val question = strings.syncMergeSkipGapLead(strings.syncCategoryContents(category.name))
        val errors = syncCollectingErrors(choice = "merge") { r ->
            if (r is AppDialogRequest.Confirm && r.message == question) AppDialogResult.Cancel else AppDialogResult.Ok
        }

        assertTrue("the skip-and-merge question was asked: $seenDialogs", seenDialogs.any { it is AppDialogRequest.Confirm && it.message == question })
        assertEquals(strings.syncMergeSkipGapDetail, seenDialogs.filterIsInstance<AppDialogRequest.Confirm>().single { it.message == question }.detail)
        assertEquals("rows, LogEntry, SyncConfiguration and SyncStatus equal to before", before, dump(b))
        assertFalse("category sync is off", category.isSyncEnabled(settings))
        assertNull(config(SYNC_FOLDER_FILE_ID_KEY))
        assertNull(cloud.patchGaps.value[category])
        assertEquals(emptyList<String>(), errors.map { it.text })
        assertEquals("no merge temp file is left", emptyList<String>(), mergeTempFiles())
        // Nothing of B reached the cloud: A's edit stays.
        val bFolders = mine.getFolders(folder).filter { it.name != "device-A" }
        val bPatches = bFolders.flatMap { f -> adapterA.listFiles(parentsIds = listOf(f.id)).filter { it.name.endsWith(".sqlite3.gz") } }
        assertEquals(emptyList<String>(), bPatches.map { it.name })
        assertEquals("t-x-from-a", a.localDb.bookmarkDao().labelById(shared.id)?.name)
    }

    /**
     * #4075: iOS and desktop run their foreground passes without interaction (errors stay quiet) but ask the join plan.
     * A merge the user chose in that dialog is present to answer its patch-gap question too, instead of getting a quiet
     * background error with the category turned off.
     */
    @Test fun mergeChosenInAnAutomaticForegroundPassAsksTheGapQuestion() = runTest(testDispatcher, timeout = 120.seconds) {
        val a = deviceA()
        val shared = a.addLabel("t-x-initial")
        val (_, adapterA) = signedInAdapters()
        val folder = publishFromA(a, adapterA)
        a.localDb.bookmarkDao().update(shared.copy(name = "t-x-from-a"))
        uploadPatchFromA(a, adapterA, folder, 2)

        val strings = net.bible.test.testCoreStrings()
        val question = strings.syncMergeSkipGapLead(strings.syncCategoryContents(category.name))
        syncAnswering(choice = "merge", pass = { cloud.synchronize(allowInteraction = false, askJoins = true) }) { r ->
            if (r is AppDialogRequest.Confirm && r.message == question) AppDialogResult.Cancel else AppDialogResult.Ok
        }

        assertTrue("the join plan was asked: $seenDialogs", seenDialogs.any { it is AppDialogRequest.SyncJoinPlan })
        assertTrue("the skip-and-merge question was asked: $seenDialogs", seenDialogs.any { it is AppDialogRequest.Confirm && it.message == question })
    }

    /**
     * #4075 review: the user leaves the iOS app (or closes the desktop window) while the merge's patch-gap question waits;
     * the pass is cancelled. Nothing was decided: the merge is undone and the category stays on and undecided (asked
     * again by the next pass that may ask), without a message about sync being off.
     */
    @Test fun leavingDuringTheGapQuestionKeepsTheCategoryOnAndUndecided() = runTest(testDispatcher, timeout = 120.seconds) {
        val a = deviceA()
        val shared = a.addLabel("t-x-initial")
        val (_, adapterA) = signedInAdapters()
        val folder = publishFromA(a, adapterA)
        a.localDb.bookmarkDao().update(shared.copy(name = "t-x-from-a"))
        uploadPatchFromA(a, adapterA, folder, 2)
        val strings = net.bible.test.testCoreStrings()
        val contents = strings.syncCategoryContents(category.name)
        val question = strings.syncMergeSkipGapLead(contents)

        val messages = java.util.concurrent.CopyOnWriteArrayList<net.bible.android.control.event.UserMessage>()
        val subscription = net.bible.android.control.event.UserMessages.messages.subscribe { messages.add(it) }
        try {
            val run = async(Dispatchers.IO) { cloud.synchronize(allowInteraction = false, askJoins = true) }
            val deadline = System.currentTimeMillis() + 60_000
            while (!run.isCompleted) {
                advanceUntilIdle()
                dialogs.pending.value?.let { shown ->
                    seenDialogs += shown.request
                    val r = shown.request
                    if (r is AppDialogRequest.SyncJoinPlan) dialogs.respond(shown.id, answerJoinPlan(r, "merge"))
                    else if (r is AppDialogRequest.Confirm && r.message == question) run.cancel() // the user left the app
                    else dialogs.respond(shown.id, AppDialogResult.Ok)
                }
                check(System.currentTimeMillis() < deadline) { "sync did not finish; dialogs seen: $seenDialogs" }
                withContext(Dispatchers.Default) { delay(10) }
            }
        } finally { subscription.cancel() }

        assertTrue("the question was shown: $seenDialogs", seenDialogs.any { it is AppDialogRequest.Confirm && it.message == question })
        assertTrue("the category stays on", category.isSyncEnabled(settings))
        assertNull("the merge was undone: not joined", config(SYNC_FOLDER_FILE_ID_KEY))
        assertNull(config(SYNC_DEVICE_FOLDER_FILE_ID_KEY))
        val notices = messages.filterIsInstance<net.bible.android.control.event.UserMessage.ErrorNotification>()
        assertEquals("nothing is reported: nothing was decided", emptyList<String>(), notices.map { it.text })
    }

    /**
     * #4294 rework: a gap that will never close must not make Merge impossible. The user confirms the skip: the merge
     * runs again without the missing patch, every later patch applies (A's patch 3 too), B's own rows are kept and
     * uploaded, and the category syncs.
     */
    @Test fun mergeWithAPermanentGapMergesAfterTheSkip() = runTest(testDispatcher, timeout = 120.seconds) {
        val a = deviceA()
        a.addLabel("t-from-a")
        val (_, adapterA) = signedInAdapters()
        val folder = publishFromA(a, adapterA)
        a.addLabel("t-a-patch-1")
        uploadPatchFromA(a, adapterA, folder, 1)
        a.addLabel("t-a-patch-3")
        uploadPatchFromA(a, adapterA, folder, 3)
        bDao.insert(BookmarkEntities.Label(name = "t-from-b"))

        val errors = syncCollectingErrors(choice = "merge")

        assertEquals(emptyList<String>(), errors.map { it.text })
        assertTrue("the join went through", category.isSyncEnabled(settings))
        assertEquals(setOf("t-from-a", "t-a-patch-1", "t-a-patch-3", "t-from-b"), labelNames())
        assertEquals(3L, b.dao.lastPatchNum("device-A"))
        assertNull(cloud.patchGaps.value[category])
        assertTrue(b.dao.getString(net.bible.service.cloudsync.PATCH_GAP_DEVICES_KEY).isNullOrEmpty())
        assertEquals("no merge temp file is left", emptyList<String>(), mergeTempFiles())
    }

    /** A fetch join that ends in a hold asks at once whether to skip; on Skip the held patches apply in the same pass. */
    @Test fun fetchJoinThatEndsInAHoldOffersTheSkip() = runTest(testDispatcher, timeout = 120.seconds) {
        val a = deviceA()
        a.addLabel("t-from-a")
        val (_, adapterA) = signedInAdapters()
        val folder = publishFromA(a, adapterA)
        a.addLabel("t-a-patch-1")
        uploadPatchFromA(a, adapterA, folder, 1)
        a.addLabel("t-a-patch-3")
        uploadPatchFromA(a, adapterA, folder, 3)

        syncAnswering(choice = "fetch")

        val strings = net.bible.test.testCoreStrings()
        val question = strings.syncFetchSkipGapLead(strings.syncCategoryContents(category.name))
        assertTrue("asked: $seenDialogs", seenDialogs.any { it is AppDialogRequest.Confirm && it.message == question })
        // #4294 review: a short lead, the consequences in the detail, and no "Cancel": nothing is cancelled.
        val asked = seenDialogs.filterIsInstance<AppDialogRequest.Confirm>().single { it.message == question }
        assertEquals(strings.syncFetchSkipGapDetail, asked.detail)
        assertEquals(strings.syncSkipGapNotNow, asked.dismissText)
        assertEquals(setOf("t-from-a", "t-a-patch-1", "t-a-patch-3"), labelNames())
        assertNull(cloud.patchGaps.value[category])
    }

    /** After a failed merge the user can still fetch: the join goes through and the category is held until the skip. */
    @Test fun afterAMergeFailedOnAGapFetchJoinsAndTheSkipAppliesTheHeldPatches() = runTest(testDispatcher, timeout = 120.seconds) {
        val a = deviceA()
        a.addLabel("t-from-a")
        val (_, adapterA) = signedInAdapters()
        val folder = publishFromA(a, adapterA)
        a.addLabel("t-a-patch-1")
        uploadPatchFromA(a, adapterA, folder, 1)
        a.addLabel("t-a-patch-3")
        uploadPatchFromA(a, adapterA, folder, 3)
        bDao.insert(BookmarkEntities.Label(name = "t-from-b"))

        syncAnswering(choice = "merge") { AppDialogResult.Cancel }
        assertFalse(category.isSyncEnabled(settings))
        assertEquals(setOf("t-from-b"), labelNames())

        category.setSyncEnabled(settings, true)
        syncAnswering(choice = "fetch") { AppDialogResult.Cancel } // not now: skip later from the sync settings

        assertTrue("the join went through", category.isSyncEnabled(settings))
        assertEquals("every patch waits while the gap holds", setOf("t-from-a"), labelNames())
        assertEquals("device-A", b.dao.getString(net.bible.service.cloudsync.PATCH_GAP_DEVICES_KEY))
        val shown = cloud.patchGaps.value.getValue(category)
        assertEquals(listOf(net.bible.service.cloudsync.PatchGap("device-A", 1L, listOf(2L))), shown)

        assertEquals(SkipGapResult.SKIPPED, withContext(Dispatchers.IO) { cloud.skipPatchGaps(category, shown) })
        assertEquals(setOf("t-from-a", "t-a-patch-1", "t-a-patch-3"), labelNames())
        assertEquals(3L, b.dao.lastPatchNum("device-A"))
        assertNull(cloud.patchGaps.value[category])
    }

    /** Review Focus 2 and 4: a failure after the merge (or after the patches) puts the device back exactly. */
    private suspend fun kotlinx.coroutines.test.TestScope.failingMergeRestoresDevice(stage: String) {
        val a = deviceA()
        a.addLabel("t-from-a")
        val (_, adapterA) = signedInAdapters()
        publishFromA(a, adapterA)
        bDao.insert(BookmarkEntities.Label(name = "t-from-b"))
        val before = dump(b)
        assertTrue("the device has rows to lose", before.getValue("Label").any { it.contains("t-from-b") })
        cloud.mergeStageHookForTest = { s -> if (s == stage) throw IllegalStateException("injected at $s") }

        syncAnswering(choice = "merge")

        assertEquals("rows, LogEntry, SyncConfiguration and SyncStatus equal to before", before, dump(b))
        assertNull(config(SYNC_FOLDER_FILE_ID_KEY))
        assertNull(config(SYNC_DEVICE_FOLDER_FILE_ID_KEY))
        assertNull(config(LAST_SYNCHRONIZED_KEY))
        assertNull(config(LAST_PATCH_WRITTEN_KEY))
        assertFalse("category sync is off", category.isSyncEnabled(settings))
        assertEquals(setOf("t-from-b"), labelNames())
        assertTrue("the failure was reached", seenDialogs.any { it is AppDialogRequest.SyncJoinPlan })
        assertEquals("no merge temp file is left", emptyList<String>(), mergeTempFiles())
    }

    /** The pristine copy is a 0-byte file until copied: a failure before it is complete must leave the live database alone. */
    @Test fun failureBeforeThePristineCopyLeavesLiveDbUntouched() = runTest(testDispatcher, timeout = 120.seconds) { failingMergeRestoresDevice("beforePristine") }

    @Test fun failureAfterVacuumBeforeTheCopyLeavesLiveDbUntouched() = runTest(testDispatcher, timeout = 120.seconds) { failingMergeRestoresDevice("afterVacuum") }

    /** The snapshot step comes after the pristine copy is ready, so a failure there restores the pristine copy. */
    @Test fun failureRightAfterThePristineCopyRestoresIt() = runTest(testDispatcher, timeout = 120.seconds) { failingMergeRestoresDevice("afterPristine") }

    @Test fun newerSchemaInitialFileDuringMergeLeavesDeviceUntouchedAndAsksForUpdate() = runTest(testDispatcher, timeout = 120.seconds) {
        val a = deviceA()
        a.addLabel("t-from-a")
        val (_, adapterA) = signedInAdapters()
        publishFromA(a, adapterA, userVersion = 9999)
        bDao.insert(BookmarkEntities.Label(name = "t-from-b"))
        val before = dump(b)

        syncAnswering(choice = "merge")

        assertEquals(before, dump(b))
        assertNull(config(SYNC_FOLDER_FILE_ID_KEY))
        assertNull(config(SYNC_DEVICE_FOLDER_FILE_ID_KEY))
        assertNull(config(LAST_PATCH_WRITTEN_KEY))
        assertFalse(category.isSyncEnabled(settings))
        val messages = seenDialogs.filterIsInstance<AppDialogRequest.Message>()
        assertEquals("exactly one 'update the app' message", 1, messages.size)
        assertTrue(messages.single().detail!!.contains(net.bible.test.testCoreStrings().syncTooOldDetail))
        assertEquals(emptyList<String>(), mergeTempFiles())
    }

    /**
     * A merge cut off by a cancelled pass AFTER the cloud's data went live (the swap is done, the device folder recorded):
     * the device's data is restored, the category stays on and undecided, and the next pass uploads nothing. [failure] is
     * what surfaces out of the merge: the cancellation itself, or an IO error the cancel provoked (#4075 follow-up review).
     */
    private suspend fun kotlinx.coroutines.test.TestScope.cancelledAfterTheSwapKeepsTheCategoryOn(failure: () -> Throwable) {
        val a = deviceA()
        a.addLabel("t-from-a")
        val (_, adapterA) = signedInAdapters()
        publishFromA(a, adapterA)
        bDao.insert(BookmarkEntities.Label(name = "t-from-b"))
        val before = dump(b)
        lateinit var run: kotlinx.coroutines.Deferred<Boolean>
        cloud.mergeStageHookForTest = { s -> if (s == "afterPatches") { run.cancel(); throw failure() } }

        run = async(Dispatchers.IO) { cloud.synchronize(allowInteraction = false, askJoins = true) }
        val deadline = System.currentTimeMillis() + 60_000
        while (!run.isCompleted) {
            advanceUntilIdle()
            dialogs.pending.value?.let { shown ->
                seenDialogs += shown.request
                val r = shown.request
                dialogs.respond(shown.id, if (r is AppDialogRequest.SyncJoinPlan) answerJoinPlan(r, "merge") else AppDialogResult.Ok)
            }
            check(System.currentTimeMillis() < deadline) { "sync did not finish; dialogs seen: $seenDialogs" }
            withContext(Dispatchers.Default) { delay(10) }
        }
        cloud.mergeStageHookForTest = null

        assertTrue("the merge was reached", seenDialogs.any { it is AppDialogRequest.SyncJoinPlan })
        assertEquals("the device's data is back", before, dump(b))
        assertTrue("the category stays on", category.isSyncEnabled(settings))
        assertNull(config(SYNC_FOLDER_FILE_ID_KEY))
        assertNull(config(SYNC_DEVICE_FOLDER_FILE_ID_KEY))
        assertEquals("no merge temp file is left", emptyList<String>(), mergeTempFiles())
        // Undecided: a pass that may not ask leaves it alone and uploads nothing.
        withContext(Dispatchers.IO) { cloud.synchronize(allowInteraction = false, askJoins = false) }
        assertTrue(category.isSyncEnabled(settings))
        assertNull("nothing was joined, so nothing is uploaded", config(SYNC_DEVICE_FOLDER_FILE_ID_KEY))
        assertEquals(before, dump(b))
    }

    @Test fun aMergeCancelledAfterTheSwapKeepsTheCategoryOnAndUndecided() = runTest(testDispatcher, timeout = 120.seconds) {
        cancelledAfterTheSwapKeepsTheCategoryOn { kotlinx.coroutines.CancellationException("left the app") }
    }

    /** The cancel can break the merge's IO first: the exception type says "failure", the pass says "cancelled". */
    @Test fun aCancelledMergeThatFailsWithAnIoErrorKeepsTheCategoryOn() = runTest(testDispatcher, timeout = 120.seconds) {
        cancelledAfterTheSwapKeepsTheCategoryOn { okio.IOException("closed by the cancel") }
    }

    @Test fun failureAfterPatchesRestoresDevice() = runTest(testDispatcher, timeout = 120.seconds) { failingMergeRestoresDevice("afterPatches") }

    @Test fun failureAfterTheMergeRestoresDevice() = runTest(testDispatcher, timeout = 120.seconds) { failingMergeRestoresDevice("afterMerge") }

    @Test fun newerSchemaPatchDuringMergeRestoresAndAsksForUpdate() = runTest(testDispatcher, timeout = 120.seconds) {
        val a = deviceA()
        a.addLabel("t-from-a")
        val (_, adapterA) = signedInAdapters()
        val folder = publishFromA(a, adapterA)
        val aFolder = adapterA.getFolders(folder).single { it.name == "device-A" }
        val tmp = File.createTempFile("future-patch-", ".gz", CommonUtils.tmpDir).also { it.writeBytes(byteArrayOf(1)); files += it }
        adapterA.upload("1.9999.sqlite3.gz", tmp.toOkioPath(), aFolder.id)
        bDao.insert(BookmarkEntities.Label(name = "t-from-b"))
        val before = dump(b)

        syncAnswering(choice = "merge")

        assertEquals(before, dump(b))
        assertNull(config(SYNC_FOLDER_FILE_ID_KEY))
        assertNull(config(SYNC_DEVICE_FOLDER_FILE_ID_KEY))
        assertNull(config(LAST_SYNCHRONIZED_KEY))
        assertNull(config(LAST_PATCH_WRITTEN_KEY))
        assertFalse(category.isSyncEnabled(settings))
        val messages = seenDialogs.filterIsInstance<AppDialogRequest.Message>()
        assertEquals("exactly one 'update the app' message", 1, messages.size)
        assertTrue(messages.single().message, messages.single().detail!!.contains(net.bible.test.testCoreStrings().syncTooOldDetail))
    }

    @Test fun noCloudFolderNoQuestion() = runTest(testDispatcher, timeout = 120.seconds) {
        val (_, adapterA) = signedInAdapters()
        bDao.insert(BookmarkEntities.Label(name = "t-from-b"))

        syncAnswering(choice = "merge")

        assertTrue("no dialog: $seenDialogs", seenDialogs.isEmpty())
        assertEquals(setOf("t-from-b"), labelNames())
        assertNotNull(config(SYNC_FOLDER_FILE_ID_KEY))
        assertEquals(1, adapterA.listFiles(name = folderName).size)
        val folder = adapterA.listFiles(name = folderName).single().id
        assertEquals("the initial file was uploaded", 1, adapterA.listFiles(parentsIds = listOf(folder), name = INITIAL_BACKUP_FILENAME).size)
        assertTrue(category.isSyncEnabled(settings))
    }

    /**
     * #4420: [FakeDavServer] (strictUrls) answers 400 to a PROPFIND of a file with a trailing slash. The first sync kept its uploads,
     * but every later one failed on this device's marker file.
     */
    @Test fun theSyncAfterTheFirstOneWorksOnAServerStrictAboutFileUrls() = runTest(testDispatcher, timeout = 120.seconds) {
        val (_, adapterA) = signedInAdapters()
        bDao.insert(BookmarkEntities.Label(name = "t-first"))
        assertEquals(emptyList<Any>(), syncCollectingErrors(choice = "merge"))
        val marker = config("webDavSecretFile")
        val deviceFolder = config(SYNC_DEVICE_FOLDER_FILE_ID_KEY) as String
        assertNotNull("the first sync stored its marker", marker)

        createTriggers(b) // DatabaseContainer.create() skips them in tests: the edit would not be logged
        bDao.insert(BookmarkEntities.Label(name = "t-second"))
        assertEquals(emptyList<Any>(), syncCollectingErrors(choice = "merge"))

        assertEquals("the edit made after the first sync was uploaded", 1, adapterA.listFiles(parentsIds = listOf(deviceFolder)).size)
        assertEquals("still joined: the marker was found", marker, config("webDavSecretFile"))
        assertTrue("no question: $seenDialogs", seenDialogs.isEmpty())
    }

    /** #4371: "Copy to cloud" first deletes the folder that is there; a strict server wants that DELETE with a slash. */
    @Test fun copyToCloudReplacesTheFolderOnAStrictServer() = runTest(testDispatcher, timeout = 120.seconds) {
        val a = deviceA()
        a.addLabel("t-from-a")
        val (_, adapterA) = signedInAdapters()
        val folder = publishFromA(a, adapterA)
        bDao.insert(BookmarkEntities.Label(name = "t-from-b"))

        assertEquals(emptyList<Any>(), syncCollectingErrors(choice = "create"))

        assertEquals(setOf("t-from-b"), labelNames())
        assertTrue(category.isSyncEnabled(settings))
        assertEquals("only this device's folder is left: A's went with the old sync folder",
            listOf(config(SYNC_DEVICE_FOLDER_NAME_KEY)), adapterA.getFolders(folder).map { it.name })
    }

    /** #4371: the purge of a deleted document removes its files, then its folder. */
    @Test fun purgingADocumentRemovesItsFolderOnAStrictServer() = runTest(testDispatcher, timeout = 120.seconds) {
        val (mine, _) = signedInAdapters()
        val documents = mine.createNewFolder("documents")
        val folder = mine.createNewFolder("KJV", documents.id)
        val meta = File.createTempFile("meta-", ".json", CommonUtils.tmpDir).also { files += it }
        mine.upload("meta.json", meta.toOkioPath(), folder.id)

        DocumentStore(mine, documents.id, env).deleteDocument("KJV")

        assertEquals(emptyList<String>(), mine.getFolders(documents.id).map { it.name })
    }

    /** The files of the bookmarks database, which the end of the process leaves as they are. */
    private fun bookmarkFiles(): List<File> = File(b.localDbPath).let { db -> db.parentFile!!.listFiles { f -> f.isFile && f.name.startsWith(db.name) }!!.toList() }

    /**
     * Joins with "Merge data" and ends the process at [stage]: the files of that moment are what the next start finds.
     * The category is on, as nothing in the dead process could turn it off.
     */
    private suspend fun kotlinx.coroutines.test.TestScope.mergeKilledAt(stage: String) {
        var atDeath: Map<String, ByteArray>? = null
        cloud.mergeStageHookForTest = { s ->
            if (s == stage && atDeath == null) {
                atDeath = bookmarkFiles().associate { it.name to it.readBytes() }
                throw IllegalStateException("the process ends at $stage")
            }
        }
        val dbDir = File(b.localDbPath).parentFile!!
        syncAnswering(choice = "merge")
        cloud.mergeStageHookForTest = null
        reopen {
            for (f in dbDir.listFiles { f -> f.isFile && f.name.startsWith(category.filename) }!!) f.delete()
            for ((name, bytes) in checkNotNull(atDeath) { "the merge never got to $stage" }) File(dbDir, name).writeBytes(bytes)
        }
        category.setSyncEnabled(settings, true)
    }

    /** The next start of the app, with [whileClosed] done to the files before it. */
    private suspend fun reopen(whileClosed: () -> Unit = {}) {
        DatabaseContainer.aiLifetime.replace { DatabaseContainer.dropInstanceWithoutOpeningOwned(it, whileClosed) }
        DatabaseContainer.instance
    }

    /** #4480: the main timeline, at each point of the merge after the cloud's file took the place of the device's. */
    private fun whatIsSavedAfterAnInterruptedMergeStays(stage: String) = runTest(testDispatcher, timeout = 120.seconds) {
        val (_, adapterA) = signedInAdapters()
        val a = deviceA()
        a.addLabel("t-from-a")
        publishFromA(a, adapterA)
        bDao.insert(BookmarkEntities.Label(name = "t-from-b"))
        mergeKilledAt(stage)

        reopen()
        val atTheStart = labelNames()
        bDao.insert(BookmarkEntities.Label(name = "t-saved-after-the-start"))
        syncAnswering(choice = "merge")

        assertTrue("$stage: what was saved after the start is lost: ${labelNames()}", "t-saved-after-the-start" in labelNames())
        assertEquals("the device's own data is back before anything can be edited", setOf("t-from-b"), atTheStart)
    }
    @Test fun whatIsSavedAfterAMergeCutOffAtTheSwapStays() = whatIsSavedAfterAnInterruptedMergeStays("swapped")
    @Test fun whatIsSavedAfterAMergeCutOffAfterThePatchesStays() = whatIsSavedAfterAnInterruptedMergeStays("afterPatches")
    @Test fun whatIsSavedAfterAMergeCutOffBeforeItsEndStays() = whatIsSavedAfterAnInterruptedMergeStays("afterMerge")

    /** #4480: the merge is complete then, and only its copy is left: the copy is not put back over the merged data. */
    @Test fun aMergeThatEndedBeforeItsCopyWasDeletedStays() = runTest(testDispatcher, timeout = 120.seconds) {
        val (_, adapterA) = signedInAdapters()
        val a = deviceA()
        a.addLabel("t-from-a")
        publishFromA(a, adapterA)
        bDao.insert(BookmarkEntities.Label(name = "t-from-b"))
        mergeKilledAt("finished")
        assertEquals(setOf("t-from-a", "t-from-b"), labelNames())

        syncAnswering(choice = "merge")

        assertEquals(setOf("t-from-a", "t-from-b"), labelNames())
        assertTrue(category.isSyncEnabled(settings))
        assertEquals(emptyList<String>(), mergeTempFiles())
    }

    /** Puts the device's database into the state a process death leaves after the swap-in: cloud rows, folder keys, enabled. */
    private suspend fun simulateCloudStateAfterSwap() {
        b.localDb.useWriterConnectionMarked { it.exec("DELETE FROM Label WHERE name = 't-from-b'") }
        b.dao.setConfig(SYNC_FOLDER_FILE_ID_KEY, "AndBible/stale")
        b.dao.setConfig(SYNC_DEVICE_FOLDER_FILE_ID_KEY, "AndBible/stale/dev")
        b.dao.setConfig(LAST_PATCH_WRITTEN_KEY, 123L)
        b.dao.setConfig("webDavSecretFile", "device-known-stale")
        bDao.insert(BookmarkEntities.Label(name = "t-cloud"))
        category.setSyncEnabled(settings, true)
    }

    @Test fun recoversTheDeviceDataWhenTheProcessDiedAfterTheSwapIn() = runTest(testDispatcher, timeout = 120.seconds) {
        signedInAdapters()
        bDao.insert(BookmarkEntities.Label(name = "t-from-b"))
        val before = dump(b)
        // What the merge leaves behind when the process dies: the durable pristine copy, and the cloud database in place.
        b.localDb.useWriterConnectionMarked { it.exec("VACUUM;") }
        File(b.localDbPath).copyTo(File(b.localDbPath + ".merge-original"), overwrite = true)
        simulateCloudStateAfterSwap()
        b.dao.setConfig(net.bible.android.database.SyncConfiguration("mergeState", stringValue = "running", longValue = System.currentTimeMillis()))
        assertTrue(labelNames().contains("t-cloud"))

        reopen()

        assertEquals(before - "SyncConfiguration" - "SyncStatus", dump(b) - "SyncConfiguration" - "SyncStatus")
        assertNull(config(SYNC_FOLDER_FILE_ID_KEY))
        assertNull(config(SYNC_DEVICE_FOLDER_FILE_ID_KEY))
        assertNull(config(LAST_PATCH_WRITTEN_KEY))
        assertNull(config("webDavSecretFile"))
        assertFalse(category.isSyncEnabled(settings))
        assertEquals(emptyList<String>(), mergeTempFiles())
    }

    /** #4480: an opening that could not end the merge leaves it to the next one; a pass neither syncs nor replaces anything. */
    @Test fun aPassDoesNotTouchADatabaseWhoseMergeIsUnfinished() = runTest(testDispatcher, timeout = 120.seconds) {
        signedInAdapters()
        bDao.insert(BookmarkEntities.Label(name = "t-from-b"))
        val copy = File(b.localDbPath + ".merge-original")
        File(b.localDbPath).copyTo(copy, overwrite = true)
        simulateCloudStateAfterSwap()

        syncAnswering(choice = "merge")

        assertEquals(setOf("t-cloud"), labelNames())
        assertTrue(copy.delete())
        assertFalse(category.isSyncEnabled(settings))
    }

    @Test fun aLonePartialCopyIsDeletedAndTheLiveDbIsLeftAlone() = runTest(testDispatcher, timeout = 120.seconds) {
        signedInAdapters()
        bDao.insert(BookmarkEntities.Label(name = "t-from-b"))
        val before = dump(b)
        File(b.localDbPath + ".merge-original.partial").writeBytes(byteArrayOf(1, 2, 3))
        category.setSyncEnabled(settings, true)

        reopen()

        assertEquals(before, dump(b))
        assertTrue("nothing was replaced: the category is asked again", category.isSyncEnabled(settings))
        assertEquals(emptyList<String>(), mergeTempFiles())
        assertEquals(setOf("t-from-b"), labelNames())
    }

    /** M4: the fetch swap itself fails (the downloaded file cannot be migrated): the device is restored exactly. */
    @Test fun anUnmigratableCloudInitialFileRestoresTheDevice() = runTest(testDispatcher, timeout = 120.seconds) {
        val (_, adapterA) = signedInAdapters()
        val folder = adapterA.createNewFolder(folderName).id
        adapterA.createNewFolder("device-A", parentId = folder)
        val raw = File.createTempFile("bad-initial-", ".sqlite3", CommonUtils.tmpDir).also { files += it }
        openSqlite(raw.absolutePath).use { it.exec("PRAGMA user_version = 3"); it.exec("CREATE TABLE Unrelated (a)") }
        val gz = File.createTempFile("bad-initial-", ".sqlite3.gz", CommonUtils.tmpDir).also { files += it }
        ArchiveUtils.gzipFile(raw.toOkioPath(), gz.toOkioPath())
        adapterA.upload(INITIAL_BACKUP_FILENAME, gz.toOkioPath(), folder)
        bDao.insert(BookmarkEntities.Label(name = "t-from-b"))
        val before = dump(b)

        syncAnswering(choice = "merge")

        assertEquals(before, dump(b))
        assertNull(config(SYNC_FOLDER_FILE_ID_KEY))
        assertNull(config(SYNC_DEVICE_FOLDER_FILE_ID_KEY))
        assertNull(config(LAST_PATCH_WRITTEN_KEY))
        assertFalse(category.isSyncEnabled(settings))
        assertEquals(setOf("t-from-b"), labelNames())
        assertEquals(emptyList<String>(), mergeTempFiles())
    }

    /** #4488: while the merge runs, the live file holds the cloud's data only. A backup made then lacked this device's rows. */
    @Test fun aBackupAskedForDuringAMergeHasThisDevicesData() = runTest(testDispatcher, timeout = 120.seconds) {
        val (_, adapterA) = signedInAdapters()
        val a = deviceA()
        a.addLabel("t-from-a")
        publishFromA(a, adapterA)
        bDao.insert(BookmarkEntities.Label(name = "t-from-b"))
        val backup = get<net.bible.android.control.backup.BackupControl>(net.bible.android.control.backup.BackupControl::class.java)
        var made: kotlinx.coroutines.Deferred<okio.Path?>? = null
        cloud.mergeStageHookForTest = { s ->
            if (s == "afterPatches") {
                val started = kotlinx.coroutines.CoroutineScope(Dispatchers.IO).async { backup.makeDatabaseBackupFile() }
                made = started
                withContext(Dispatchers.Default) { kotlinx.coroutines.withTimeoutOrNull(3_000) { started.join() } }
            }
        }
        syncAnswering(choice = "merge")
        val run = checkNotNull(made) { "sanity: the merge never got there" }
        while (!run.isCompleted) { advanceUntilIdle(); withContext(Dispatchers.Default) { delay(10) } }
        val zip = checkNotNull(run.await()).toFile()
        val copy = File.createTempFile("from-backup-", ".sqlite3", CommonUtils.tmpDir).also { files += it }
        java.util.zip.ZipFile(zip).use { z -> z.getInputStream(z.getEntry("db/${category.filename}")).use { input -> copy.outputStream().use { input.copyTo(it) } } }
        val names = openSqlite(copy.absolutePath).use { c -> c.prepare("SELECT name FROM Label WHERE name LIKE 't-%'").use { st -> buildSet { while (st.step()) add(st.getText(0)) } } }
        assertEquals(setOf("t-from-a", "t-from-b"), names)
        zip.delete()
    }
}
