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

package net.bible.android.control.backup

import android.database.sqlite.SQLiteDatabase
import android.os.Looper
import kotlinx.coroutines.async
import org.robolectric.Shadows.shadowOf
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import net.bible.android.BibleApplication
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.database.BookmarkDatabase
import net.bible.android.database.WorkspaceDatabase
import net.bible.android.database.WorkspaceEntities
import net.bible.android.database.bookmarks.BookmarkEntities
import net.bible.service.cloudsync.SyncableDatabaseDefinition
import net.bible.service.db.DatabaseContainer
import net.bible.service.db.reset
import net.bible.test.DatabaseResetter
import okio.IOException
import okio.Path.Companion.toOkioPath
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * #4421: a zip restore that fails, wherever it fails, leaves every live database with its old content and nothing of its
 * own on the disk. The backup holds `backup-label` and `backup-ws`; the live data `live-label` and `live-ws` as well.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class FailedRestoreKeepsDataTest {
    private val backup by lazy { net.bible.test.testBackupControl() }
    private val app get() = BibleApplication.application
    private val unzipFolder get() = File(app.cacheDir, "failed-restore-test")
    private val dbDir get() = app.getDatabasePath(BookmarkDatabase.dbFileName).parentFile!!
    private val selection = listOf(BookmarkDatabase.dbFileName, WorkspaceDatabase.dbFileName)
    private var wasReady = false
    private lateinit var filesBefore: Set<String>
    private lateinit var foldersBefore: Set<String>

    private val labelNames get() = runBlocking {
        DatabaseContainer.instance.bookmarkDb.bookmarkDao().allLabelsSortedByName().map { it.name }.toSet()
    }
    private val workspaceNames get() = runBlocking {
        DatabaseContainer.instance.workspaceDb.workspaceDao().allWorkspaces().map { it.name }.toSet()
    }
    private fun source(name: String) = File(unzipFolder, "db/$name")
    private fun databaseFiles() = dbDir.list()!!.filterNot { it.endsWith(".lck") || it.endsWith("-journal") }.toSet()
    private fun folders() = dbDir.parentFile!!.list()!!.toSet()

    @Before fun setUp() {
        DatabaseResetter.resetDatabase()
        wasReady = DatabaseContainer.ready
        DatabaseContainer.ready = true
        runBlocking {
            DatabaseContainer.instance.bookmarkDb.bookmarkDao().insert(BookmarkEntities.Label(name = "backup-label"))
            DatabaseContainer.instance.workspaceDb.workspaceDao().insertWorkspace(WorkspaceEntities.Workspace(name = "backup-ws"))
            DatabaseContainer.sync() // every database file exists
        }
        DatabaseContainer.reset()
        source("x").parentFile!!.mkdirs()
        for (name in selection) app.getDatabasePath(name).copyTo(source(name), overwrite = true)
        runBlocking {
            DatabaseContainer.instance.bookmarkDb.bookmarkDao().insert(BookmarkEntities.Label(name = "live-label"))
            DatabaseContainer.instance.workspaceDb.workspaceDao().insertWorkspace(WorkspaceEntities.Workspace(name = "live-ws"))
        }
        filesBefore = databaseFiles()
        foldersBefore = folders()
    }

    @After fun tearDown() {
        DatabaseResetter.resetDatabase()
        DatabaseContainer.ready = wasReady
        unzipFolder.deleteRecursively()
        // Only what a failing test left behind.
        (folders() - foldersBefore).forEach { File(dbDir.parentFile, it).deleteRecursively() }
    }

    private fun restore(import: SyncableDatabaseDefinition? = null, afterLastAnswer: () -> Unit = {}): Throwable? = runCatching {
        runBlocking {
            backup.restoreSelectedFiles(selection, unzipFolder.toOkioPath(), object : BackupControl.RestorePrompts {
                override suspend fun restoreOrImport(category: SyncableDatabaseDefinition, backupFile: okio.Path): Boolean {
                    if (category == import) afterLastAnswer()
                    return category != import
                }
                override suspend fun confirmOverwrite(category: SyncableDatabaseDefinition): Boolean {
                    if (category == SyncableDatabaseDefinition.WORKSPACES) afterLastAnswer()
                    return true
                }
            })
        }
    }.exceptionOrNull()

    private fun assertFailedWithTheOldData(error: Throwable?) {
        assertNotNull("the restore must fail", error)
        assertTrue("bookmarks lost: $labelNames", "live-label" in labelNames)
        assertTrue("workspaces lost: $workspaceNames", "live-ws" in workspaceNames)
        assertEquals("leftover files", filesBefore, databaseFiles())
        assertEquals("leftover folders", foldersBefore, folders())
    }

    @Test fun theCopyOfTheSecondSectionFails() =
        assertFailedWithTheOldData(restore { assertTrue(source(WorkspaceDatabase.dbFileName).delete()) })

    @Test fun puttingTheSecondSectionInPlaceFails() {
        val real = backup.atomicMove
        var failed = false
        try {
            backup.atomicMove = { from, to ->
                // Once: the put-back of the old file has the same target.
                if (!failed && to == app.getDatabasePath(WorkspaceDatabase.dbFileName).toOkioPath()) {
                    failed = true
                    throw IOException("cannot move")
                }
                real(from, to)
            }
            assertFailedWithTheOldData(restore())
        } finally { backup.atomicMove = real }
    }

    @Test fun theRestoredDatabasesCannotBeOpened() {
        val real = DatabaseContainer.containerFactory
        var opens = 0
        val error = try {
            DatabaseContainer.containerFactory = { if (opens++ == 0) error("open failed") else real() }
            restore()
        } finally { DatabaseContainer.containerFactory = real }
        assertFailedWithTheOldData(error)
    }

    /** Room migrates a database on its first access, after the container has opened. */
    @Test fun theMigrationOfARestoredDatabaseFails() {
        makeTheMigrationFail()
        assertFailedWithTheOldData(restore())
    }

    @Test fun anImportAfterTheRestoreFails() =
        assertFailedWithTheOldData(restore(import = SyncableDatabaseDefinition.WORKSPACES) {
            source(WorkspaceDatabase.dbFileName).writeText("not a database")
        })

    private fun makeTheMigrationFail() =
        SQLiteDatabase.openDatabase(source(WorkspaceDatabase.dbFileName).path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.version = 1 // the migrations from version 1 cannot run on today's schema
        }

    private val settings get() = net.bible.test.testAppSettings()

    /** As when the user is signed in to a cloud: a restore then waits for a running sync pass. */
    private fun <T> whileSignedIn(body: () -> T): T {
        val cloud = org.koin.core.context.GlobalContext.get().get<net.bible.service.cloudsync.CloudSync>()
        val field = cloud.javaClass.getDeclaredField("_adapter").apply { isAccessible = true }
        val original = field.get(cloud)
        val type = net.bible.service.cloudsync.CloudAdapter::class.java
        field.set(cloud, java.lang.reflect.Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, _ ->
            if (method.name == "getSignedIn") true else error("no cloud access in a restore: ${method.name}")
        })
        try { return body() } finally { field.set(cloud, original) }
    }

    /** #4421 review: the data is as before, so its synchronization is too; a category that was off stays off. */
    @Test fun aFailedAndUndoneRestoreTurnsTheSynchronizationOnAgain() {
        SyncableDatabaseDefinition.BOOKMARKS.setSyncEnabled(settings, true)
        SyncableDatabaseDefinition.WORKSPACES.setSyncEnabled(settings, false)
        val real = DatabaseContainer.containerFactory
        val duringTheRestore = mutableListOf<Boolean>()
        try {
            DatabaseContainer.containerFactory = {
                real().also { duringTheRestore += it.settingsStore.getBoolean("sync_enable_bookmarks", false) }
            }
            assertFailedWithTheOldData(whileSignedIn { restore { makeTheMigrationFail() } })
        } finally { DatabaseContainer.containerFactory = real }
        assertTrue(duringTheRestore.isNotEmpty())
        assertTrue(SyncableDatabaseDefinition.BOOKMARKS.isSyncEnabled(settings))
        assertEquals(false, SyncableDatabaseDefinition.WORKSPACES.isSyncEnabled(settings))
        assertTrue("no database may open with it on before the undo is complete: $duringTheRestore", true !in duringTheRestore)
    }

    /** The last step of all: the sync state is already cleared and the switch off. */
    @Test fun theCommitFails() {
        SyncableDatabaseDefinition.BOOKMARKS.setSyncEnabled(settings, true)
        val real = backup.atomicMove
        var duringTheRestore: Boolean? = null
        try {
            backup.atomicMove = { from, to ->
                if (to.name == "finished" && duringTheRestore == null) {
                    duringTheRestore = SyncableDatabaseDefinition.BOOKMARKS.isSyncEnabled(settings)
                    throw IOException("cannot commit")
                }
                real(from, to)
            }
            assertFailedWithTheOldData(restore())
        } finally { backup.atomicMove = real }
        assertEquals("no sync pass may see the restored data", false, duringTheRestore)
        assertTrue(SyncableDatabaseDefinition.BOOKMARKS.isSyncEnabled(settings))
    }

    /** The restored files may still be in place then: nothing of them may be uploaded. */
    @Test fun aRestoreThatCannotBeUndoneLeavesTheSynchronizationOff() {
        SyncableDatabaseDefinition.BOOKMARKS.setSyncEnabled(settings, true)
        val real = backup.atomicMove
        var error: Throwable? = null
        try {
            backup.atomicMove = { from, to ->
                if (from.parent?.name?.endsWith("-restore-rollback") == true) throw IOException("cannot put back")
                real(from, to)
            }
            error = restore { makeTheMigrationFail() }
        } finally { backup.atomicMove = real }
        assertNotNull(error)
        assertTrue(error!!.message.orEmpty(), net.bible.test.testCoreStrings().restoreNotUndone in error.message.orEmpty())
        // The next opening of the databases puts everything back.
        assertTrue("live-label" in labelNames)
        assertEquals(false, SyncableDatabaseDefinition.BOOKMARKS.isSyncEnabled(settings))
    }

    @Test fun aRestoreCancelledAtAQuestionTurnsTheSynchronizationOnAgain() {
        SyncableDatabaseDefinition.BOOKMARKS.setSyncEnabled(settings, true)
        whileSignedIn { restore { throw kotlin.coroutines.cancellation.CancellationException("the screen is gone") } }
        assertTrue(SyncableDatabaseDefinition.BOOKMARKS.isSyncEnabled(settings))
    }

    @Test fun aRestoreThatSucceedsLeavesTheSynchronizationOff() {
        SyncableDatabaseDefinition.BOOKMARKS.setSyncEnabled(settings, true)
        assertEquals(null, restore())
        assertEquals(false, SyncableDatabaseDefinition.BOOKMARKS.isSyncEnabled(settings))
    }

    /** The error says which section to leave out, and that nothing was lost. */
    @Test fun theErrorNamesTheSectionThatFailed() {
        makeTheMigrationFail()
        val message = restore()!!.message.orEmpty()
        val strings = net.bible.test.testCoreStrings()
        assertTrue(message, strings.databaseTitle(WorkspaceDatabase.dbFileName) in message)
        assertTrue(message, strings.databaseTitle(BookmarkDatabase.dbFileName) !in message)
    }

    /** What a question sees and what the restore must keep of a category. */
    private class Answers(val confirm: Map<SyncableDatabaseDefinition, Boolean>, val onQuestion: () -> Unit = {}) : BackupControl.RestorePrompts {
        override suspend fun restoreOrImport(category: SyncableDatabaseDefinition, backupFile: okio.Path): Boolean { onQuestion(); return true }
        override suspend fun confirmOverwrite(category: SyncableDatabaseDefinition): Boolean { onQuestion(); return confirm.getValue(category) }
    }

    private fun restore(prompts: BackupControl.RestorePrompts) =
        runBlocking { backup.restoreSelectedFiles(selection, unzipFolder.toOkioPath(), prompts) }

    private var workspaceSyncState: String?
        get() = runBlocking { DatabaseContainer.instance.workspaceDb.syncDao().getConfig("sync-state")?.stringValue }
        set(value) = runBlocking { DatabaseContainer.instance.workspaceDb.syncDao().setConfig("sync-state", value!!) }
    private var bookmarkSyncState: String?
        get() = runBlocking { DatabaseContainer.instance.bookmarkDb.syncDao().getConfig("sync-state")?.stringValue }
        set(value) = runBlocking { DatabaseContainer.instance.bookmarkDb.syncDao().setConfig("sync-state", value!!) }

    /** #4421 second review: "Restore", then "No" at the "are you sure": nothing of that category is touched. */
    @Test fun aCategoryThatIsNotConfirmedKeepsItsSynchronization() {
        for (c in listOf(SyncableDatabaseDefinition.BOOKMARKS, SyncableDatabaseDefinition.WORKSPACES)) c.setSyncEnabled(settings, true)
        workspaceSyncState = "live"
        restore(Answers(mapOf(SyncableDatabaseDefinition.BOOKMARKS to true, SyncableDatabaseDefinition.WORKSPACES to false)))
        assertTrue("backup-label" in labelNames)
        assertTrue("live-ws" in workspaceNames)
        assertEquals("the confirmed one", false, SyncableDatabaseDefinition.BOOKMARKS.isSyncEnabled(settings))
        assertEquals("the declined one", true, SyncableDatabaseDefinition.WORKSPACES.isSyncEnabled(settings))
        assertEquals("live", workspaceSyncState)
    }

    /** The end of the process while a question is open must not leave the synchronization off. */
    @Test fun noSwitchChangesWhileAQuestionIsOpen() {
        val both = listOf(SyncableDatabaseDefinition.BOOKMARKS, SyncableDatabaseDefinition.WORKSPACES)
        for (c in both) c.setSyncEnabled(settings, true)
        val seen = mutableListOf<List<Boolean>>()
        whileSignedIn { restore(Answers(both.associateWith { true }) { seen += both.map { it.isSyncEnabled(settings) } }) }
        assertEquals(List(4) { listOf(true, true) }, seen)
        assertEquals(listOf(false, false), both.map { it.isSyncEnabled(settings) })
    }

    @Test fun aConfirmedRestoreClearsTheSyncStateOfTheBackup() {
        bookmarkSyncState = "of the backup"
        runBlocking { DatabaseContainer.sync() }
        DatabaseContainer.reset()
        app.getDatabasePath(BookmarkDatabase.dbFileName).copyTo(source(BookmarkDatabase.dbFileName), overwrite = true)
        assertEquals(null, restore())
        assertEquals(null, bookmarkSyncState)
    }

    /** Runs [body] with a sync pass under way that ends, after [duringThePass], once somebody waits for it; another one follows. */
    private fun <T> whileASyncPassRuns(duringThePass: () -> Unit, duringTheNextPass: () -> Unit = {}, body: () -> T): T {
        val cloud = org.koin.core.context.GlobalContext.get().get<net.bible.service.cloudsync.CloudSync>()
        val field = cloud.javaClass.getDeclaredField("syncStarted").apply { isAccessible = true }
        val original = field.get(cloud)
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Job() + kotlinx.coroutines.Dispatchers.IO)
        fun pass(work: () -> Unit) = scope.async(start = kotlinx.coroutines.CoroutineStart.LAZY) { work(); true }
        field.set(cloud, pass {
            duringThePass()
            field.set(cloud, pass(duringTheNextPass))
        })
        try { return whileSignedIn(body) } finally { scope.cancel(); field.set(cloud, original) }
    }

    /** A failed merge turns a category off and a join turns one on: an undone restore goes back to that, not before it. */
    @Test fun anUndoneRestoreKeepsWhatTheLastSyncPassDecided() {
        SyncableDatabaseDefinition.BOOKMARKS.setSyncEnabled(settings, true)
        SyncableDatabaseDefinition.WORKSPACES.setSyncEnabled(settings, false)
        makeTheMigrationFail()
        val error = whileASyncPassRuns(duringThePass = {
            SyncableDatabaseDefinition.BOOKMARKS.setSyncEnabled(settings, false)
            SyncableDatabaseDefinition.WORKSPACES.setSyncEnabled(settings, true)
        }) { restore() }
        assertFailedWithTheOldData(error)
        assertEquals("turned off by the pass", false, SyncableDatabaseDefinition.BOOKMARKS.isSyncEnabled(settings))
        assertEquals("turned on by the pass", true, SyncableDatabaseDefinition.WORKSPACES.isSyncEnabled(settings))
    }

    /** A pass that starts between the wait for the last one and the switches going off can still join a category. */
    @Test fun aCategoryJoinedByALatePassIsOffDuringTheRestoreAndOnAfterItsUndo() {
        SyncableDatabaseDefinition.WORKSPACES.setSyncEnabled(settings, false)
        makeTheMigrationFail()
        val real = backup.atomicMove
        val duringTheRestore = mutableListOf<Boolean>()
        val error = try {
            backup.atomicMove = { from, to ->
                if (from.parent?.name == "db") duringTheRestore += SyncableDatabaseDefinition.WORKSPACES.isSyncEnabled(settings)
                real(from, to)
            }
            whileASyncPassRuns(duringThePass = {}, duringTheNextPass = { SyncableDatabaseDefinition.WORKSPACES.setSyncEnabled(settings, true) }) { restore() }
        } finally { backup.atomicMove = real }
        assertFailedWithTheOldData(error)
        assertEquals(listOf(false, false), duringTheRestore)
        assertTrue(SyncableDatabaseDefinition.WORKSPACES.isSyncEnabled(settings))
    }

    /** Cancelled after the last answer, while it waits for its turn to replace files. */
    @Test fun aRestoreCancelledBeforeTheReplacementTurnsTheSynchronizationOnAgain() {
        val both = listOf(SyncableDatabaseDefinition.BOOKMARKS, SyncableDatabaseDefinition.WORKSPACES)
        for (c in both) c.setSyncEnabled(settings, true)
        runBlocking {
            kotlinx.coroutines.withTimeout(60_000) {
                DatabaseContainer.replacingDatabases {
                    val restore = launch(kotlinx.coroutines.Dispatchers.IO) {
                        backup.restoreSelectedFiles(selection, unzipFolder.toOkioPath(), Answers(both.associateWith { true }))
                    }
                    while (both.any { it.isSyncEnabled(settings) }) delay(10)
                    restore.cancel()
                    restore.join()
                }
            }
        }
        assertTrue("live-label" in labelNames)
        assertTrue("live-ws" in workspaceNames)
        assertEquals(listOf(true, true), both.map { it.isSyncEnabled(settings) })
    }

    /** Trying again without the only section is no advice. */
    @Test fun theErrorOfASingleSectionDoesNotSuggestLeavingItOut() {
        makeTheMigrationFail()
        val message = runCatching {
            runBlocking {
                backup.restoreSelectedFiles(listOf(WorkspaceDatabase.dbFileName), unzipFolder.toOkioPath(), Answers(mapOf(SyncableDatabaseDefinition.WORKSPACES to true)))
            }
        }.exceptionOrNull()!!.message.orEmpty()
        val strings = net.bible.test.testCoreStrings()
        assertTrue(message, strings.restoreFailedUnchanged in message)
        assertTrue(message, strings.restoreFailedSection(strings.databaseTitle(WorkspaceDatabase.dbFileName)) !in message)
    }

    /** No section is at fault when the storage is full. */
    @Test fun theErrorOfAFullDiskNamesNoSection() {
        val real = backup.atomicMove
        val message = try {
            backup.atomicMove = { from, to ->
                if (to == app.getDatabasePath(WorkspaceDatabase.dbFileName).toOkioPath() && from.parent?.name == "staged") throw IOException("No space left on device")
                real(from, to)
            }
            restore()!!.message.orEmpty()
        } finally { backup.atomicMove = real }
        val strings = net.bible.test.testCoreStrings()
        assertTrue(message, strings.restoreFailedUnchanged in message)
        assertTrue(message, strings.storageFullMessage in message)
        assertTrue("no raw error: $message", "No space left" !in message)
        assertTrue(message, strings.databaseTitle(WorkspaceDatabase.dbFileName) !in message)
    }

    @Test fun aFullDiskThatCannotBeUndoneDoesNotCallTheDataUnchanged() {
        val real = backup.atomicMove
        val message = try {
            backup.atomicMove = { from, to ->
                if (to == app.getDatabasePath(WorkspaceDatabase.dbFileName).toOkioPath() && from.parent?.name == "staged") throw IOException("No space left on device")
                if (from.parent?.name?.endsWith("-restore-rollback") == true) throw IOException("cannot put back")
                real(from, to)
            }
            restore()!!.message.orEmpty()
        } finally { backup.atomicMove = real }
        val strings = net.bible.test.testCoreStrings()
        assertTrue(message, strings.restoreNotUndone in message)
        assertTrue(message, strings.storageFullMessage in message)
        assertTrue(message, strings.restoreFailedUnchanged !in message)
        assertTrue(message, "No space left" !in message)
    }

    /** Nothing for the developers to fix: the plain message instead of an error or the report dialog. */
    @Test fun aBackupThatFillsTheDiskGivesThePlainMessage() {
        val real = backup.openSink
        val host = RecordingHost()
        val dialogs = org.koin.core.context.GlobalContext.get().get<net.bible.sharedcore.ui.dialog.AppDialogController>()
        val strings = net.bible.test.testCoreStrings()
        try {
            backup.openSink = { throw IOException("write failed: ENOSPC (No space left on device)") }
            val shown = runBlocking {
                val job = async(kotlinx.coroutines.Dispatchers.IO) { backup.startBackupAppDatabase(host) }
                val pending = kotlinx.coroutines.withTimeout(60_000) {
                    while (dialogs.pending.value == null && !job.isCompleted) { shadowOf(Looper.getMainLooper()).idle(); delay(10) }
                    dialogs.pending.value
                } ?: run { job.await(); error("no dialog") }
                dialogs.respond(pending.id, net.bible.sharedcore.ui.dialog.AppDialogResult.Ok)
                while (!job.isCompleted) { shadowOf(Looper.getMainLooper()).idle(); delay(10) }
                job.await()
                pending.request as net.bible.sharedcore.ui.dialog.AppDialogRequest.Message
            }
            assertEquals(strings.storageFullTitle, shown.title)
            assertEquals(strings.storageFullMessage, shown.message)
            assertEquals(emptyList<String>(), host.errors)
        } finally { backup.openSink = real; dialogs.cancelAll() }
    }

    private class RecordingHost : BackupHost {
        val errors = mutableListOf<String>()
        override suspend fun deliver(file: String, fileName: String, mode: net.bible.sharedcore.platform.files.SaveOrShare, shareMimeType: String, saveMimeType: String, subject: String?, message: String?, chooserTitle: String) = error("unused")
        override suspend fun pickBackupFile(mime: String): net.bible.sharedcore.platform.files.PickedSource? = error("unused")
        override suspend fun openInput(source: net.bible.sharedcore.platform.files.PickedSource): okio.Source = error("unused")
        override suspend fun restoreModules() = Unit
        override suspend fun showErrorReport(message: String, cause: Throwable?) { errors += message }
    }

    /** Cancelled while it waits for its turn to replace files: nothing was deleted, so the synchronization goes on. */
    @Test fun aResetCancelledBeforeTheDeleteTurnsTheSynchronizationOnAgain() {
        SyncableDatabaseDefinition.BOOKMARKS.setSyncEnabled(settings, true)
        val dialogs = net.bible.sharedcore.ui.dialog.AppDialogController()
        val koin = org.koin.core.context.GlobalContext.get()
        val resetter = BackupControl(
            dialogs, net.bible.test.testCoreStrings(), net.bible.android.platform.AndroidAppEnvironment(app), settings, koin.get(), koin.get(), koin.get(),
        )
        runBlocking {
            kotlinx.coroutines.withTimeout(60_000) {
                DatabaseContainer.replacingDatabases {
                    val reset = launch(kotlinx.coroutines.Dispatchers.IO) { resetter.resetDatabase(BookmarkDatabase.dbFileName, SyncableDatabaseDefinition.BOOKMARKS) }
                    while (dialogs.pending.value == null) delay(10)
                    dialogs.respond(dialogs.pending.value!!.id, net.bible.sharedcore.ui.dialog.AppDialogResult.Ok)
                    while (SyncableDatabaseDefinition.BOOKMARKS.isSyncEnabled(settings)) delay(10)
                    reset.cancel()
                    reset.join()
                }
            }
        }
        assertTrue("live-label" in labelNames)
        assertTrue(SyncableDatabaseDefinition.BOOKMARKS.isSyncEnabled(settings))
    }
}
