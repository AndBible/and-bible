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
package net.bible.demo

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import net.bible.android.control.backup.BackupControl
import net.bible.android.database.BookmarkDatabase
import net.bible.android.database.WorkspaceDatabase
import net.bible.service.cloudsync.SyncableDatabaseDefinition
import net.bible.service.db.DatabaseContainer
import net.bible.service.db.DatabaseFileReplacement
import net.bible.service.db.DatabaseHost
import net.bible.service.db.FakeDatabaseHost
import net.bible.service.db.corruptDatabasesOrNull
import net.bible.service.db.newTestDir
import net.bible.service.db.openSqlite
import net.bible.service.db.sqliteConnectionDecoratorForTest
import net.bible.sharedcore.platform.DateTimeFormats
import net.bible.sharedcore.ui.dialog.AppDialogRequest
import net.bible.sharedcore.ui.dialog.AppDialogResult
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.openZip
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import net.bible.android.database.bookmarks.BookmarkEntities
import net.bible.service.db.KjvaMappingChanges
import org.crosswire.jsword.passage.VerseRangeFactory
import org.crosswire.jsword.versification.system.Versifications

/**
 * #4421: Backup & Restore with the databases closed (the crash gate, the damaged-data screen) after a restore was cut
 * off. Every database here is a small SQLite file; "old" is what was on the device, "new" what the restore put there.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class InterruptedRestoreTest {
    private val mainDispatcher = StandardTestDispatcher()
    private var previousHost: DatabaseHost? = null
    private val fs = FileSystem.SYSTEM
    private val bookmarks = BookmarkDatabase.dbFileName
    private val workspaces = WorkspaceDatabase.dbFileName
    private val root = newTestDir().toPath()
    private val dbDir = root / "databases"
    private val workDir = DatabaseFileReplacement.workDirOf(dbDir)
    private lateinit var rig: DemoBackupRig

    @BeforeTest fun setUp() {
        previousHost = try { DatabaseContainer.host } catch (_: IllegalStateException) { null }
        Dispatchers.setMain(mainDispatcher)
        startKoin { modules(module { single<DateTimeFormats> { FixedDateTimeFormats } }) }
        fs.createDirectories(dbDir)
        DatabaseContainer.installHost(FakeDatabaseHost(dbDir.toString()))
        DatabaseContainer.ready = false
        rig = DemoBackupRig(dbDir.toString())
    }

    @AfterTest fun tearDown() {
        DatabaseFileReplacement.forgetActiveForTest()
        stopKoin()
        Dispatchers.resetMain()
        DatabaseContainer.ready = false
        DatabaseContainer.forgetReplacesForTest()
        DatabaseContainer.detachInstanceForTest()
        previousHost?.let { DatabaseContainer.installHost(it) }
    }

    /** [content] is the `user_version`, which tells the files apart. */
    private fun database(path: Path, content: Int): Path = path.also {
        fs.createDirectories(it.parent!!)
        openSqlite(it.toString()).use { c -> c.prepare("PRAGMA user_version = $content").use { s -> s.step() } }
    }
    private fun version(path: Path) = openSqlite(path.toString()).use { c -> c.prepare("PRAGMA user_version").use { it.step(); it.getInt(0) } }

    private val old = 1001
    private val new = 2002

    /** The restore of both databases was cut off with the first one replaced and the second only moved aside. */
    private fun cutOffRestore() {
        for (name in listOf(bookmarks, workspaces)) database(dbDir / name, old)
        DatabaseFileReplacement(dbDir).apply {
            prepare()
            for (name in listOf(bookmarks, workspaces)) stage(database(root / "source" / name, new), name, consume = true)
            replace()
        }
        fs.delete(dbDir / workspaces)
        DatabaseFileReplacement.forgetActiveForTest() // the new process
    }

    private fun makeUndoImpossible() {
        val journal = workDir / "pending" / "journal.json"
        fs.delete(journal)
        fs.createDirectory(journal)
    }

    private suspend fun TestScope.answerAll(vararg jobs: Job): List<AppDialogRequest> {
        val requests = mutableListOf<AppDialogRequest>()
        while (jobs.any { !it.isCompleted }) {
            advanceUntilIdle()
            rig.dialogs.pending.value?.takeIf { it.request !is AppDialogRequest.Progress }?.let {
                requests += it.request
                rig.dialogs.respond(it.id, AppDialogResult.Ok)
            }
            withContext(Dispatchers.Default) { delay(20) }
        }
        return requests
    }

    @Test fun aBackupHoldsTheDataOfBeforeTheInterruptedRestore() {
        cutOffRestore()
        val zip = fs.openZip(assertNotNull(rig.backup.zipDatabaseFiles()))
        for (name in listOf(bookmarks, workspaces)) {
            val copy = root / "from-zip-$name"
            fs.write(copy) { zip.read("/db/$name".toPath()) { this@write.writeAll(this) } }
            assertEquals(old, version(copy), name)
        }
    }

    @Test fun aBackupThatCannotUndoTheRestoreSaysSoAndMakesNoFile() = runTest(mainDispatcher, timeout = 10.minutes) {
        cutOffRestore()
        makeUndoImpossible()
        val job = async { runCatching { rig.backup.startBackupAppDatabase(rig.host) } }
        val requests = answerAll(job)
        assertNull(job.await().exceptionOrNull())
        assertEquals("restoreNotUndone", (requests.single() as AppDialogRequest.Message).message)
        assertTrue(fs.list(rig.backup.internalDbBackupDir).none { it.name.endsWith(".zip") })
    }

    @Test fun aResetIsNotUndoneByTheNextStart() = runTest(mainDispatcher, timeout = 10.minutes) {
        cutOffRestore()
        val job = async { rig.backup.resetDatabase(bookmarks, SyncableDatabaseDefinition.BOOKMARKS) }
        answerAll(job)
        job.await()
        assertEquals(old, version(dbDir / workspaces), "the other database is put back first")
        DatabaseFileReplacement.recoverInterruptedReplacement(dbDir) // the next start
        assertFalse(fs.exists(dbDir / bookmarks), "the reset must last")
    }

    @Test fun aResetThatCannotUndoTheRestoreSaysSoAndTouchesNothing() = runTest(mainDispatcher, timeout = 10.minutes) {
        cutOffRestore()
        makeUndoImpossible()
        val job = async { runCatching { rig.backup.resetDatabase(bookmarks, SyncableDatabaseDefinition.BOOKMARKS) } }
        val requests = answerAll(job)
        assertNull(job.await().exceptionOrNull())
        assertEquals("restoreNotUndone", requests.filterIsInstance<AppDialogRequest.Message>().single().message)
        assertEquals(new, version(dbDir / bookmarks))
        assertEquals(emptyList(), rig.notices.errors, "no success message")
    }

    private val restoreAll = object : BackupControl.RestorePrompts {
        override suspend fun restoreOrImport(category: SyncableDatabaseDefinition, backupFile: Path) = true
        override suspend fun confirmOverwrite(category: SyncableDatabaseDefinition) = true
    }

    private suspend fun addLabel(name: String) = DatabaseContainer.instance.bookmarkDb.bookmarkDao().insert(net.bible.android.database.bookmarks.BookmarkEntities.Label(name = name))
    private suspend fun labels() = DatabaseContainer.instance.bookmarkDb.bookmarkDao().allLabelsSortedByName().map { it.name }.filter { it.startsWith("t-") }.toSet()
    private val mergeCopy = dbDir / "$bookmarks.merge-original"
    private val mergeBackups get() = fs.listOrNull(dbDir / "backups").orEmpty().filter { it.name.startsWith("mergeBackup-bookmarks-") }

    /** Two closed databases of the device: the live one with [live], the copy from before a merge with "t-mine". */
    private suspend fun leftoverCopy(live: String, alsoMine: suspend () -> Unit = {}) {
        withDatabasesOpen { addLabel("t-mine"); alsoMine() }
        closeDatabases()
        fs.copy(dbDir / bookmarks, mergeCopy)
        fs.delete(dbDir / bookmarks)
        withDatabasesOpenKeepingTheCopy {
            addLabel(live)
            DatabaseContainer.instance.settingsStore.setBoolean("sync_enable_bookmarks", true)
            DatabaseContainer.instance.settingsStore.flush()
        }
        closeDatabases()
    }
    private suspend fun withDatabasesOpenKeepingTheCopy(body: suspend () -> Unit) {
        net.bible.service.db.RunningMerges.begin((dbDir / bookmarks).toString())
        try { withDatabasesOpen(body) } finally { net.bible.service.db.RunningMerges.end((dbDir / bookmarks).toString()) }
    }

    /** What [CloudSync.tellInterruptedMerges][net.bible.service.cloudsync.CloudSync.tellInterruptedMerges] tells. */
    private suspend fun told(): List<String> {
        val texts = mutableListOf<String>()
        val subscription = net.bible.android.control.event.UserMessages.messages.subscribe {
            (it as? net.bible.android.control.event.UserMessage.ErrorNotification)?.text?.let(texts::add)
        }
        try { rig.cloudSync.tellInterruptedMerges() } finally { subscription.cancel() }
        return texts
    }

    /** #4480: the opening puts the data back, the category's sync is off, and the user is told once. */
    @Test fun theOpeningEndsAnInterruptedMerge() = runTest(mainDispatcher, timeout = 10.minutes) {
        leftoverCopy(live = "t-cloud")
        openSqlite((dbDir / bookmarks).toString()).use { c ->
            c.prepare("DELETE FROM LogEntry").use { it.step() }
            c.prepare("INSERT INTO SyncConfiguration (keyName, stringValue, longValue) VALUES ('mergeState', 'running', 1)").use { it.step() }
        }
        withDatabasesOpen {
            assertEquals(setOf("t-mine"), labels())
            assertFalse(DatabaseContainer.instance.settingsStore.getBoolean("sync_enable_bookmarks", false))
            assertEquals(listOf("syncMergeUndone"), told().map { it.substringBefore(' ') })
            addLabel("t-later")
            DatabaseContainer.instance.settingsStore.setBoolean("sync_enable_bookmarks", true) // the user merges again
            DatabaseContainer.instance.settingsStore.flush()
        }
        closeDatabases()
        withDatabasesOpen {
            assertEquals(setOf("t-mine", "t-later"), labels())
            assertTrue(DatabaseContainer.instance.settingsStore.getBoolean("sync_enable_bookmarks", false), "turned off once only")
            assertEquals(emptyList(), told())
        }
    }

    /** The opening has put "t-mine" back, and the app ended before it told so. [keepsLive]: the live data is in a backup. */
    private suspend fun mergeUndoneButNotTold(keepsLive: Boolean) {
        leftoverCopy(live = "t-cloud")
        openSqlite((dbDir / bookmarks).toString()).use { c ->
            c.prepare("DELETE FROM LogEntry").use { it.step() }
            val state = if (keepsLive) "('deviceFolderId', 'folder', NULL), ('lastPatchWritten', NULL, 1)" else "('mergeState', 'running', 1)"
            c.prepare("INSERT INTO SyncConfiguration (keyName, stringValue, longValue) VALUES $state").use { it.step() }
        }
        withDatabasesOpen { assertEquals(setOf("t-mine"), labels()) }
        closeDatabases()
        assertEquals(if (keepsLive) 1 else 0, mergeBackups.size)
    }

    /** What is told after the data that was put back is gone: nothing, or only the name of the backup. */
    private suspend fun assertOnlyTheBackupIsTold(keepsLive: Boolean) = withDatabasesOpen {
        val expected = if (keepsLive) listOf("syncMergeOnlyEditsKept" to mergeBackups.single().name) else emptyList()
        assertEquals(expected, told().map { it.substringBefore(' ') to it.substringAfterLast(' ') })
    }

    private fun noteAfter(replace: suspend TestScope.() -> Unit) = runTest(mainDispatcher, timeout = 10.minutes) {
        for (keepsLive in listOf(false, true)) {
            mergeUndoneButNotTold(keepsLive)
            replace()
            assertOnlyTheBackupIsTold(keepsLive)
            closeDatabases()
            fs.deleteRecursively(dbDir); fs.createDirectories(dbDir)
        }
    }

    @Test fun afterAResetNobodyIsToldThatTheDataIsBack() = noteAfter {
        val job = async { rig.backup.resetDatabase(bookmarks, SyncableDatabaseDefinition.BOOKMARKS) }
        answerAll(job)
        job.await()
    }

    @Test fun afterARestoreNobodyIsToldThatTheDataIsBack() = noteAfter {
        val unzipped = root / "unzip"
        fs.createDirectories(unzipped / "db")
        fs.copy(dbDir / bookmarks, unzipped / "db" / bookmarks)
        assertNull(restoreClosed(unzipped, bookmarks))
    }

    @Test fun afterTheResetOfDamagedDataNobodyIsToldThatTheDataIsBack() = noteAfter {
        fs.write(dbDir / bookmarks) { writeUtf8("not a database") }
        val damage = assertNotNull(runCatching { DatabaseContainer.create() }.exceptionOrNull()?.corruptDatabasesOrNull())
        var toldIfCutOffHere: Any? = null
        val moved = DatabaseContainer.resetCorruptDatabases(damage.databases) {
            toldIfCutOffHere = net.bible.service.db.InterruptedMergeRecovery.ofApp().readNote(bookmarks)?.kind
            net.bible.service.db.moveCorruptAside(it)
        }
        assertEquals(1, moved.size)
        assertTrue(toldIfCutOffHere != net.bible.service.db.MergeNote.Kind.PUT_BACK, "the note is corrected before the file goes")
    }

    @Test fun afterAFailedRestoreTheUserIsStillToldThatTheDataIsBack() = runTest(mainDispatcher, timeout = 10.minutes) {
        mergeUndoneButNotTold(keepsLive = false)
        val unzipped = root / "unzip"
        database(unzipped / "db" / bookmarks, 1) // a sound file, but its migrations from version 1 need tables
        assertNotNull(restoreClosed(unzipped, bookmarks), "the restore must fail")
        withDatabasesOpen { assertEquals(listOf("syncMergeUndone"), told().map { it.substringBefore(' ') }) }
    }

    /** #4480: no restore was involved, so none may be said to be unfinished. */
    @Test fun aMergeThatCannotBeEndedIsNotCalledARestore() = runTest(mainDispatcher, timeout = 10.minutes) {
        leftoverCopy(live = "t-cloud")
        fs.delete(dbDir / bookmarks)
        fs.createDirectory(dbDir / "$bookmarks.merge-note.tmp") // the note cannot be written
        for (action in listOf<suspend () -> Unit>(
            { rig.backup.startBackupAppDatabase(rig.host) }, { rig.backup.resetDatabase(bookmarks, SyncableDatabaseDefinition.BOOKMARKS) },
        )) {
            val job = async { runCatching { action() } }
            val requests = answerAll(job)
            assertNull(job.await().exceptionOrNull())
            assertEquals("syncError", requests.filterIsInstance<AppDialogRequest.Message>().single().message)
            assertTrue(fs.exists(mergeCopy))
        }
    }

    /** #4480, #4471: the copy that an app with the former mapping tables left is put back by the opening, and repaired by it. */
    @Test fun aCopyThatTheOpeningPutsBackHasItsBookmarksRepaired() = runTest(mainDispatcher, timeout = 10.minutes) {
        // Catholic Hos 12:2, stored with the KJVA ordinals of Hos 1:1.
        val hosea = VerseRangeFactory.fromString(Versifications.instance().getVersification("Catholic")!!, "Hos.12.2")
        val former = checkNotNull(KjvaMappingChanges.formerKjvaRange(hosea))
        val bookmark = BookmarkEntities.BibleBookmarkWithNotes(hosea, null, true, null)
        bookmark.kjvOrdinalStart = former.start.ordinal
        bookmark.kjvOrdinalEnd = former.end.ordinal
        leftoverCopy(live = "t-cloud") { DatabaseContainer.instance.bookmarkDb.bookmarkDao().insert(bookmark.bookmarkEntity) }
        // The live database is a joined one without edits, so the unmarked copy is put back.
        openSqlite((dbDir / bookmarks).toString()).use { c ->
            c.prepare("DELETE FROM LogEntry").use { it.step() }
            c.prepare("INSERT INTO SyncConfiguration (keyName, stringValue, longValue) VALUES ('deviceFolderId', 'folder', NULL), ('lastPatchWritten', NULL, 1)").use { it.step() }
        }
        val stored = openSqlite(mergeCopy.toString()).use { c -> c.prepare("SELECT kjvOrdinalStart FROM BibleBookmark").use { it.step(); it.getInt(0) } }
        assertEquals(former.start.ordinal, stored, "sanity: the copy is not repaired yet")

        withDatabasesOpen {
            assertFalse(fs.exists(mergeCopy))
            assertEquals(setOf("t-mine"), labels())
            val repaired = DatabaseContainer.instance.bookmarkDb.bookmarkDao().bibleBookmarkById(bookmark.id)
            assertEquals("Hos.12.1", repaired?.kjvVerseRange?.getOsisRef())
        }
    }

    /** #4480: a copy left by an earlier version, and a database the user has worked with since: both survive, and can be joined. */
    @Test fun anOldLeftoverBecomesABackupThatCanBeImported() = runTest(mainDispatcher, timeout = 10.minutes) {
        leftoverCopy(live = "t-since")
        withDatabasesOpen {
            assertEquals(setOf("t-since"), labels())
            assertFalse(DatabaseContainer.instance.settingsStore.getBoolean("sync_enable_bookmarks", false))
            val backup = mergeBackups.single()
            assertTrue(told().single().endsWith(backup.name), "the user is told which backup it is")
            val unzipped = root / "unzip"
            fs.createDirectories(unzipped / "db")
            val zip = fs.openZip(backup)
            fs.write(unzipped / "db" / bookmarks) { zip.read("/db/$bookmarks".toPath()) { this@write.writeAll(this) } }
            val import = object : BackupControl.RestorePrompts {
                override suspend fun restoreOrImport(category: SyncableDatabaseDefinition, backupFile: Path) = false
                override suspend fun confirmOverwrite(category: SyncableDatabaseDefinition) = error("an import replaces nothing")
            }
            val job = async { rig.backup.restoreSelectedFiles(listOf(bookmarks), unzipped, import) }
            answerAll(job)
            assertEquals(setOf("t-since", "t-mine"), labels())
        }
    }

    /** #4480: the copy is the only whole data then, and must be back before anything is written. */
    @Test fun theResetOfADamagedDatabaseBringsTheCopyBackAtOnce() = runTest(mainDispatcher, timeout = 10.minutes) {
        leftoverCopy(live = "t-cloud")
        fs.write(dbDir / bookmarks) { writeUtf8("not a database") }
        val damage = assertNotNull(runCatching { DatabaseContainer.create() }.exceptionOrNull()?.corruptDatabasesOrNull())
        assertEquals(1, DatabaseContainer.resetCorruptDatabases(damage.databases).size)
        withDatabasesOpen {
            assertEquals(setOf("t-mine"), labels())
            assertEquals(listOf("syncMergeUndone"), told().map { it.substringBefore(' ') })
        }
    }

    /** #4480: the same reset from Backup & Restore empties the data as asked, and keeps the only sound copy as a backup. */
    @Test fun theResetInBackupAndRestoreKeepsTheCopyAsABackup() = runTest(mainDispatcher, timeout = 10.minutes) {
        leftoverCopy(live = "t-cloud")
        fs.write(dbDir / bookmarks) { writeUtf8("not a database") }
        val job = async { rig.backup.resetDatabase(bookmarks, SyncableDatabaseDefinition.BOOKMARKS) }
        answerAll(job)
        job.await()
        assertFalse(fs.exists(mergeCopy))
        withDatabasesOpen {
            assertEquals(emptySet(), labels())
            assertTrue(told().single().endsWith(mergeBackups.single().name))
        }
    }

    /** #4480: nothing is told while the copy is still waiting, and no empty database takes the place of a missing one. */
    @Test fun aRecoveryThatFailedIsNotToldAsDone() = runTest(mainDispatcher, timeout = 10.minutes) {
        leftoverCopy(live = "t-cloud")
        withDatabasesOpenKeepingTheCopy {
            net.bible.service.db.InterruptedMergeRecovery.ofApp().writeNote(bookmarks,
                net.bible.service.db.MergeNote(net.bible.service.db.MergeNote.Kind.PUT_BACK, syncOff = true))
            assertEquals(emptyList(), told())
        }
        closeDatabases()
        withDatabasesOpen { assertEquals(1, told().size) }
    }

    /** #4480: the copy may be the only place with the user's newest data, so the restore does not delete it. */
    @Test fun aRestoreKeepsTheUnfinishedMergeAsABackup() = runTest(mainDispatcher, timeout = 10.minutes) {
        leftoverCopy(live = "t-cloud")
        val unzipped = root / "unzip"
        fs.createDirectories(unzipped / "db")
        fs.copy(dbDir / bookmarks, unzipped / "db" / bookmarks)
        assertNull(restoreClosed(unzipped, bookmarks))
        assertFalse(fs.exists(mergeCopy))
        withDatabasesOpen {
            assertEquals(setOf("t-cloud"), labels(), "the restored data")
            assertTrue(told().single().endsWith(mergeBackups.single().name))
        }
    }

    private fun unfinishedMerge(name: String) = listOf("$name.merge-original", "$name.merge-original.partial").map { dbDir / it }

    /** #4443: the next sync pass would put the copy from before the merge in place of the restored data. */
    @Test fun aRestoreEndsTheUnfinishedMergeOfItsDatabaseOnly() = runTest(mainDispatcher, timeout = 10.minutes) {
        withDatabasesOpen {
            val unzipped = root / "unzip"
            fs.createDirectories(unzipped / "db")
            fs.copy(dbDir / bookmarks, unzipped / "db" / bookmarks)
            for (name in listOf(bookmarks, workspaces)) {
                net.bible.service.db.RunningMerges.begin((dbDir / name).toString()) // the opening would end it
                for (f in unfinishedMerge(name)) fs.write(f) { writeUtf8("before the merge") }
            }
            val job = async { runCatching { rig.backup.restoreSelectedFiles(listOf(bookmarks), unzipped, restoreAll) } }
            answerAll(job)
            for (name in listOf(bookmarks, workspaces)) net.bible.service.db.RunningMerges.end((dbDir / name).toString())
            assertNull(job.await().exceptionOrNull())
            assertEquals(emptyList(), unfinishedMerge(bookmarks).filter { fs.exists(it) })
            assertEquals(unfinishedMerge(workspaces), unfinishedMerge(workspaces).filter { fs.exists(it) }, "not restored: its data is still in there")
        }
    }

    /** #4443: an undone restore leaves the unfinished merge, which holds the only whole copy of the device's data. */
    @Test fun aFailedRestoreKeepsTheUnfinishedMerge() = runTest(mainDispatcher, timeout = 10.minutes) {
        for (name in listOf(bookmarks, workspaces)) database(dbDir / name, old)
        for (f in unfinishedMerge(workspaces)) fs.write(f) { writeUtf8("before the merge") }
        val unzipped = root / "unzip"
        database(unzipped / "db" / workspaces, 1) // a sound file, but its migrations from version 1 need tables
        val job = async { runCatching { rig.backup.restoreSelectedFiles(listOf(workspaces), unzipped, restoreAll) } }
        answerAll(job)
        assertNotNull(job.await().exceptionOrNull(), "the restore must fail")
        for (f in unfinishedMerge(workspaces)) assertEquals("before the merge", fs.read(f) { readUtf8() })
    }

    /** #4443: the data the user deleted would come back over what was added since. */
    @Test fun aResetEndsTheUnfinishedMerge() = runTest(mainDispatcher, timeout = 10.minutes) {
        database(dbDir / bookmarks, old)
        for (f in unfinishedMerge(bookmarks)) fs.write(f) { writeUtf8("before the merge") }
        val job = async { rig.backup.resetDatabase(bookmarks, SyncableDatabaseDefinition.BOOKMARKS) }
        answerAll(job)
        job.await()
        assertEquals(emptyList(), (unfinishedMerge(bookmarks) + (dbDir / bookmarks)).filter { fs.exists(it) })
    }

    /** The old file goes only after the new one has been opened and migrated, although the databases are closed. */
    @Test fun aRestoredDatabaseThatDoesNotOpenIsNotKeptWithTheDatabasesClosed() = runTest(mainDispatcher, timeout = 10.minutes) {
        for (name in listOf(bookmarks, workspaces)) database(dbDir / name, old)
        val unzipped = root / "unzip"
        database(unzipped / "db" / workspaces, 1) // a sound file, but its migrations from version 1 need tables
        val job = async { runCatching { rig.backup.restoreSelectedFiles(listOf(workspaces), unzipped, restoreAll) } }
        answerAll(job)
        assertNotNull(job.await().exceptionOrNull(), "the restore must fail")
        assertEquals(old, version(dbDir / workspaces))
        assertFalse(fs.exists(workDir))
    }

    /** A single-file backup of an old version is split and migrated at its first open. */
    @Test fun anOldSingleFileBackupThatDoesNotOpenIsNotKeptWithTheDatabasesClosed() = runTest(mainDispatcher, timeout = 10.minutes) {
        for (name in listOf(bookmarks, workspaces)) database(dbDir / name, old)
        val backup = database(root / "old.db", 69) // no tables: it cannot be split
        val previousFactory = DatabaseContainer.containerFactory
        try {
            DatabaseContainer.containerFactory = { kotlinx.coroutines.runBlocking { DatabaseContainer.create() } }
            val job = async { rig.backup.restoreOldMonolithicDatabase(fs.source(backup)) }
            answerAll(job)
            assertFalse(job.await())
        } finally { DatabaseContainer.containerFactory = previousFactory }
        assertEquals(old, version(dbDir / bookmarks))
        assertEquals(old, version(dbDir / workspaces))
        assertFalse(fs.exists(workDir))
    }

    /** Runs [body] with the databases open through the whole of [DatabaseContainer.create], as in the app. */
    private suspend fun withDatabasesOpen(body: suspend () -> Unit) {
        val previousFactory = DatabaseContainer.containerFactory
        try {
            DatabaseContainer.containerFactory = { kotlinx.coroutines.runBlocking { DatabaseContainer.create() } }
            DatabaseContainer.ready = true
            DatabaseContainer.sync() // every database file exists
            body()
        } finally { DatabaseContainer.containerFactory = previousFactory }
    }

    private val settingsFile = net.bible.android.database.SettingsDatabase.dbFileName
    private val syncState = "sync state"

    /** A device that synchronizes its bookmarks and workspaces. Its databases are left closed, a copy of them in the returned backup. */
    private suspend fun syncingDeviceWithItsDatabasesClosed(): Path {
        withDatabasesOpen {
            for (c in listOf("bookmarks", "workspaces")) DatabaseContainer.instance.settingsStore.setBoolean("sync_enable_$c", true)
            DatabaseContainer.instance.settingsStore.flush()
            DatabaseContainer.instance.bookmarkDb.syncDao().setConfig(syncState, "on")
            DatabaseContainer.instance.workspaceDb.syncDao().setConfig(syncState, "on")
        }
        closeDatabases()
        val unzipped = root / "unzip"
        fs.createDirectories(unzipped / "db")
        for (name in listOf(bookmarks, workspaces, settingsFile)) fs.copy(dbDir / name, unzipped / "db" / name)
        return unzipped
    }

    private suspend fun closeDatabases() {
        DatabaseContainer.aiLifetime.replace { DatabaseContainer.dropInstanceWithoutOpeningOwned(it) }
        DatabaseContainer.ready = false
    }

    private suspend fun TestScope.restoreClosed(unzipped: Path, vararg names: String): Throwable? {
        val job = async { runCatching { rig.backup.restoreSelectedFiles(names.toList(), unzipped, restoreAll) } }
        answerAll(job)
        return job.await().exceptionOrNull()
    }

    /** What the next start of the app finds: whether each category is synchronized, and whether it has a sync state. */
    private suspend fun assertAtTheNextStart(bookmarksSync: Pair<Boolean, Boolean>, workspacesSync: Pair<Boolean, Boolean>) {
        withDatabasesOpen {
            val db = DatabaseContainer.instance
            assertEquals(bookmarksSync, db.settingsStore.getBoolean("sync_enable_bookmarks", false) to
                (db.bookmarkDb.syncDao().getConfig(syncState) != null), "bookmarks")
            assertEquals(workspacesSync, db.settingsStore.getBoolean("sync_enable_workspaces", false) to
                (db.workspaceDb.syncDao().getConfig(syncState) != null), "workspaces")
        }
    }
    private val on = true to true
    private val off = false to false

    /** #4447: as a restore with the databases open does. */
    @Test fun aRestoreWithTheDatabasesClosedEndsTheSynchronizationOfTheRestoredData() = runTest(mainDispatcher, timeout = 10.minutes) {
        val unzipped = syncingDeviceWithItsDatabasesClosed()
        assertNull(restoreClosed(unzipped, bookmarks))
        assertAtTheNextStart(bookmarksSync = off, workspacesSync = on)
    }

    /** #4447: the switch of the backup's own settings is on. */
    @Test fun aRestoreOfTheSettingsTooEndsTheSynchronizationOfTheRestoredData() = runTest(mainDispatcher, timeout = 10.minutes) {
        val unzipped = syncingDeviceWithItsDatabasesClosed()
        assertNull(restoreClosed(unzipped, bookmarks, settingsFile))
        assertAtTheNextStart(bookmarksSync = off, workspacesSync = on)
    }

    @Test fun aFailedRestoreWithTheDatabasesClosedKeepsTheSynchronization() = runTest(mainDispatcher, timeout = 10.minutes) {
        val unzipped = syncingDeviceWithItsDatabasesClosed()
        fs.delete(unzipped / "db" / workspaces)
        database(unzipped / "db" / workspaces, 1) // a sound file, but its migrations from version 1 need tables
        assertNotNull(restoreClosed(unzipped, bookmarks, workspaces), "the restore must fail")
        assertAtTheNextStart(bookmarksSync = on, workspacesSync = on)
    }

    /** The settings may be the very data the user is recovering from: they are left alone, and the restore works. */
    @Test fun aRestoreBesideDamagedSettingsStillClearsTheSyncState() = runTest(mainDispatcher, timeout = 10.minutes) {
        val unzipped = syncingDeviceWithItsDatabasesClosed()
        fs.write(dbDir / settingsFile) { writeUtf8("not a database") }
        assertNull(restoreClosed(unzipped, bookmarks))
        assertEquals("not a database", fs.read(dbDir / settingsFile) { readUtf8() })
        fs.delete(dbDir / settingsFile)
        fs.copy(unzipped / "db" / settingsFile, dbDir / settingsFile) // restored later
        assertAtTheNextStart(bookmarksSync = true to false, workspacesSync = on)
    }

    @Test fun aResetWithTheDatabasesClosedEndsTheSynchronization() = runTest(mainDispatcher, timeout = 10.minutes) {
        syncingDeviceWithItsDatabasesClosed()
        val job = async { rig.backup.resetDatabase(bookmarks, SyncableDatabaseDefinition.BOOKMARKS) }
        answerAll(job)
        job.await()
        assertAtTheNextStart(bookmarksSync = off, workspacesSync = on)
    }

    /** Opening the container migrates every synchronized database, so the failing one must be found before that. */
    @Test fun theErrorNamesTheSectionThatDoesNotOpenAndNotTheFirstOne() = runTest(mainDispatcher, timeout = 10.minutes) {
        withDatabasesOpen {
            val unzipped = root / "unzip"
            fs.createDirectories(unzipped / "db")
            fs.copy(dbDir / bookmarks, unzipped / "db" / bookmarks)
            database(unzipped / "db" / workspaces, 1) // a sound file, but its migrations from version 1 need tables
            val job = async { runCatching { rig.backup.restoreSelectedFiles(listOf(bookmarks, workspaces), unzipped, restoreAll) } }
            answerAll(job)
            val message = assertNotNull(job.await().exceptionOrNull(), "the restore must fail").message.orEmpty()
            assertTrue(workspaces in message, message)
            assertFalse(bookmarks in message, message)
        }
    }

    /**
     * A ZIP restore of both databases, after which the container fails to open with [failure]; the restored files are
     * sound. [onProbe] sees every open of a live database file after that. Returns the error, the data being as before.
     */
    private suspend fun TestScope.restoreWithTheContainerFailing(failure: Exception, onProbe: (String) -> Unit): Throwable {
        var error: Throwable? = null
        withDatabasesOpen {
            val unzipped = root / "unzip"
            fs.createDirectories(unzipped / "db")
            for (name in listOf(bookmarks, workspaces)) {
                fs.copy(dbDir / name, unzipped / "db" / name)
                // only the data of before has it
                openSqlite((dbDir / name).toString()).use { c -> c.prepare("CREATE TABLE of_before (x)").use { it.step() } }
            }
            val previousDecorator = sqliteConnectionDecoratorForTest
            var failed = false
            try {
                sqliteConnectionDecoratorForTest = { path, connection ->
                    val name = path.toPath().name
                    if (failed && path.toPath() == dbDir / name) {
                        try { onProbe(name) } catch (e: Throwable) { connection.close(); throw e }
                    }
                    previousDecorator?.invoke(path, connection) ?: connection
                }
                DatabaseContainer.containerFactory = { failed = true; throw failure }
                val job = async { runCatching { rig.backup.restoreSelectedFiles(listOf(bookmarks, workspaces), unzipped, restoreAll) } }
                answerAll(job)
                error = job.await().exceptionOrNull()
            } finally { sqliteConnectionDecoratorForTest = previousDecorator }
        }
        for (name in listOf(bookmarks, workspaces)) {
            openSqlite((dbDir / name).toString()).use { c ->
                c.prepare("SELECT count(*) FROM sqlite_master WHERE name = 'of_before'").use { it.step(); assertEquals(1, it.getInt(0), name) }
            }
        }
        assertFalse(fs.exists(workDir), "the undo must be complete")
        return assertNotNull(error, "the restore must fail")
    }

    /** A failed open leaks its file handle on Windows, and no section is named for a full disk anyway. */
    @Test fun aFullDiskProbesNoRestoredFile() = runTest(mainDispatcher, timeout = 10.minutes) {
        val probed = mutableListOf<String>()
        val error = restoreWithTheContainerFailing(okio.IOException("No space left on device")) { probed += it }
        assertEquals(emptyList(), probed)
        val message = error.message.orEmpty()
        assertTrue("storageFullMessage" in message, message)
        assertFalse("No space left" in message, message)
        assertFalse(bookmarks in message || workspaces in message, message)
    }

    @Test fun aProbeThatThrowsAnErrorDoesNotSkipTheUndo() = runTest(mainDispatcher, timeout = 10.minutes) {
        val error = restoreWithTheContainerFailing(IllegalStateException("open failed")) {
            if (it == bookmarks) throw AssertionError("the probe blew up")
        }
        val message = error.message.orEmpty()
        assertTrue("open failed" in message, "$error")
        assertTrue(bookmarks in message, "the file whose probe threw does not open: $message")
    }

    /** A failure that is no fault of any database: every probe passes. */
    @Test fun noSectionIsNamedWhenEveryRestoredDatabaseOpens() = runTest(mainDispatcher, timeout = 10.minutes) {
        val probed = mutableListOf<String>()
        val error = restoreWithTheContainerFailing(IllegalStateException("open failed")) { probed += it }
        assertEquals(setOf(bookmarks, workspaces), probed.toSet())
        val message = error.message.orEmpty()
        assertTrue("open failed" in message, "$error")
        assertFalse(bookmarks in message || workspaces in message, message)
    }

    /** Like the restore of a ZIP, the restore of a single-file backup says when the old data could not be put back. */
    @Test fun anOldSingleFileRestoreThatCannotBeUndoneSaysSo() = runTest(mainDispatcher, timeout = 10.minutes) {
        for (name in listOf(bookmarks, workspaces)) database(dbDir / name, old)
        val backup = database(root / "old.db", 69) // no tables: it cannot be split
        val previousFactory = DatabaseContainer.containerFactory
        val realMove = rig.backup.atomicMove
        try {
            DatabaseContainer.containerFactory = { kotlinx.coroutines.runBlocking { DatabaseContainer.create() } }
            rig.backup.atomicMove = { from, to ->
                if (from.parent == workDir) throw okio.IOException("cannot put back")
                realMove(from, to)
            }
            rig.host.over(fs.read(backup) { readByteArray() })
            val picked = net.bible.sharedcore.platform.files.PickedSource("test://old.db", "old.db", null)
            val job = async { runCatching { rig.backup.restoreAppDatabaseFromSourceWithUI(rig.host, picked) } }
            answerAll(job)
            val error = assertNotNull(job.await().exceptionOrNull(), "a plain failure would hide it")
            assertTrue("restoreNotUndone" in error.message.orEmpty(), "$error")
            assertEquals(emptyList(), rig.notices.errors)
        } finally {
            DatabaseContainer.containerFactory = previousFactory
            rig.backup.atomicMove = realMove
        }
    }
}
