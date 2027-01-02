package net.bible.service.db

import net.bible.android.database.BookmarkDatabase
import net.bible.service.cloudsync.LAST_PATCH_WRITTEN_KEY
import net.bible.service.cloudsync.SYNC_DEVICE_FOLDER_FILE_ID_KEY
import net.bible.service.cloudsync.SYNC_FOLDER_FILE_ID_KEY
import okio.FileHandle
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.Sink
import okio.openZip
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * #4480: what the opening of the databases does with the copy from before a merge, for each thing the live database can
 * be, and with the process ending at every change to the disk.
 */
class InterruptedMergeRecoveryTest {
    private val fs = FileSystem.SYSTEM
    private val root = newTestDir().toPath()
    private val dbDir = root / "databases"
    private val backups = root / "backups"
    private val name = BookmarkDatabase.dbFileName
    private val live = dbDir / name
    private val copy = dbDir / "$name.merge-original"
    private val me = "this-device"
    private val mergedAt = 1_000_000L
    private var previousHost: DatabaseHost? = null

    @BeforeTest fun setUp() {
        previousHost = try { DatabaseContainer.host } catch (_: IllegalStateException) { null }
        DatabaseContainer.installHost(FakeDatabaseHost(dbDir.toString()))
        start()
    }
    @AfterTest fun tearDown() {
        RunningMerges.end(live.toString())
        previousHost?.let { DatabaseContainer.installHost(it) }
        fs.deleteRecursively(root)
    }
    private fun start() {
        fs.deleteRecursively(root, mustExist = false)
        fs.createDirectories(dbDir)
    }

    private class Edit(val device: String, val time: Long)

    private fun database(path: Path, label: String, config: Map<String, Any> = emptyMap(), edits: List<Edit> = emptyList(), syncTables: Boolean = true) {
        openSqlite(path.toString()).use { db ->
            db.exec("CREATE TABLE Label (name TEXT)")
            db.exec("INSERT INTO Label VALUES (?)", label)
            if (!syncTables) return
            db.exec("CREATE TABLE SyncConfiguration (keyName TEXT PRIMARY KEY, stringValue TEXT, longValue INTEGER, booleanValue INTEGER)")
            db.exec("CREATE TABLE SyncStatus (sourceDevice TEXT, patchNumber INTEGER)")
            db.exec("CREATE TABLE LogEntry (sourceDevice TEXT, lastUpdated INTEGER)")
            for ((key, value) in config) when (value) {
                is Pair<*, *> -> db.exec("INSERT INTO SyncConfiguration VALUES (?, ?, ?, NULL)", key, value.first, value.second)
                is Long -> db.exec("INSERT INTO SyncConfiguration VALUES (?, NULL, ?, NULL)", key, value)
                else -> db.exec("INSERT INTO SyncConfiguration VALUES (?, ?, NULL, NULL)", key, value)
            }
            if (config.isNotEmpty()) db.exec("INSERT INTO SyncStatus VALUES ('other', 1)")
            for (e in edits) db.exec("INSERT INTO LogEntry VALUES (?, ?)", e.device, e.time)
        }
    }
    private fun label(path: Path) = openSqlite(path.toString()).use { db -> db.queryRows("SELECT name FROM Label") { it.getText(0) }.single() }
    private fun syncState(path: Path) = openSqlite(path.toString()).use { db ->
        db.queryLong("SELECT (SELECT COUNT(*) FROM SyncConfiguration) + (SELECT COUNT(*) FROM SyncStatus)")
    }

    private val folders = mapOf(SYNC_FOLDER_FILE_ID_KEY to "folder", SYNC_DEVICE_FOLDER_FILE_ID_KEY to "device folder", LAST_PATCH_WRITTEN_KEY to mergedAt - 1)
    private val running = folders + (MERGE_STATE_KEY to (MERGE_RUNNING to mergedAt))
    private val cloudEdit = Edit("another device", mergedAt + 50)
    private val edit = Edit(me, mergedAt + 100)

    private fun copyOfMine() {
        database(copy, "mine", mapOf(SYNC_FOLDER_FILE_ID_KEY to "folder"))
        File(copy.toString()).setLastModified(mergedAt)
    }

    private fun recovery(fs: FileSystem = this.fs, beforeSql: () -> Unit = {}) = InterruptedMergeRecovery(dbDir, { me }, fs, beforeSql)
    private fun start(fs: FileSystem = this.fs, beforeSql: () -> Unit = {}) = recovery(fs, beforeSql).run {
        recoverAll()
        publishKept(backups) { "${it.substringBefore(MERGE_KEPT_INFIX)}-backup-${it.substringAfter(MERGE_KEPT_INFIX)}" }
    }

    private fun note() = recovery().readNote(name)
    /** The labels of the kept databases, all automatic backups by now. */
    private fun backedUp(): List<String> {
        assertEquals(emptyList(), fs.list(dbDir).filter { MERGE_KEPT_INFIX in it.name })
        return fs.listOrNull(backups).orEmpty().map { zip ->
            val out = root / "from-zip"
            fs.delete(out, mustExist = false)
            fs.openZip(zip).read("/db/$name".toPath()) { fs.write(out) { writeAll(this@read) } }
            label(out)
        }
    }

    private fun assertPutBack(kept: List<String> = emptyList(), at: String = "") {
        assertEquals("mine", label(live), at)
        assertEquals(0L, syncState(live), at)
        assertFalse(fs.exists(copy), at)
        assertEquals(MergeNote.Kind.PUT_BACK, note()?.kind, at)
        assertEquals(kept.isNotEmpty(), note()?.kept != null, at)
        assertEquals(kept, backedUp(), at)
    }
    private fun assertLiveStays(label: String, at: String = "") {
        assertEquals(label, label(live), at)
        assertEquals(0L, syncState(live), at)
        assertFalse(fs.exists(copy), at)
        assertEquals(MergeNote.Kind.KEPT, note()?.kind, at)
        assertNotNull(note()?.kept, at)
        assertEquals(listOf("mine"), backedUp(), at)
    }

    @Test fun theDataFromBeforeACutOffMergeIsBack() {
        copyOfMine(); database(live, "cloud", running, listOf(cloudEdit))
        start(fs)
        assertPutBack()
        assertEquals("cloud", label(dbDir / "$name$MERGE_REPLACED_SUFFIX"), "the replaced file is set aside where no recovery looks")
        recovery().deleteNote(name)
        start(fs)
        assertEquals("mine", label(live))
        assertNull(note(), "told once")
    }

    @Test fun editsInTheReplacedFileAreKeptAsABackup() {
        copyOfMine(); database(live, "cloud and edits", running, listOf(cloudEdit, edit))
        start(fs)
        assertPutBack(kept = listOf("cloud and edits"))
    }

    @Test fun aCopyThatOutlivedAFinishedMergeIsNotPutBack() {
        copyOfMine(); database(live, "merged", folders + (MERGE_STATE_KEY to MERGE_FINISHED), listOf(edit))
        val state = syncState(live)
        start(fs)
        assertEquals("merged", label(live))
        assertEquals(state, syncState(live), "its sync goes on")
        assertFalse(fs.exists(copy))
        assertNull(note())
    }

    @Test fun aMergeCutOffBeforeTheSwapLeavesEverything() {
        copyOfMine(); fs.copy(copy, live)
        start(fs)
        assertEquals("mine", label(live))
        assertFalse(fs.exists(copy))
        assertNull(note())
    }

    @Test fun aPartialCopyIsDeleted() {
        database(live, "mine"); fs.write(dbDir / "$name.merge-original.partial") { writeUtf8("torn") }
        start(fs)
        assertEquals(listOf(name), fs.list(dbDir).map { it.name })
    }

    /** A copy left by a version that did not mark the merge. */
    @Test fun anUnmarkedMergeWithoutEditsIsUndone() {
        copyOfMine(); database(live, "cloud", folders, listOf(cloudEdit, Edit(me, mergedAt - 500)))
        start(fs)
        assertPutBack(kept = listOf("cloud"))
    }

    /** Databases moved to a new phone carry the old one's device id, and a clock set back dates edits before the copy. */
    @Test fun editsThatDoNotLookLikeThisDevicesAreInABackup() {
        for (unseen in listOf(Edit("my old phone", mergedAt + 100), Edit(me, mergedAt - 100))) {
            start(); copyOfMine(); database(live, "months of edits", folders, listOf(unseen))
            start(fs)
            assertPutBack(kept = listOf("months of edits"))
            fs.deleteRecursively(backups)
        }
    }

    @Test fun anUnmarkedMergeThatTheUserHasWorkedWithStays() {
        copyOfMine(); database(live, "months of edits", folders, listOf(edit))
        start(fs)
        assertLiveStays("months of edits")
    }

    @Test fun editsThatWereUploadedCountToo() {
        copyOfMine(); database(live, "synced since", folders + (LAST_PATCH_WRITTEN_KEY to mergedAt + 5_000), listOf(edit))
        start(fs)
        assertLiveStays("synced since")
    }

    /** After a reset, or the iOS import of an earlier version: nothing in the live database comes from the merge. */
    @Test fun aDatabaseThatIsNotTheMergesStays() {
        copyOfMine(); database(live, "imported")
        start(fs)
        assertLiveStays("imported")
    }

    /** A reset or a restore before the user was told. */
    @Test fun theNoteOfAReplacedDatabaseKeepsOnlyWhatIsTrue() {
        fun left(note: MergeNote): MergeNote? = recovery().run { writeNote(name, note); databaseReplaced(name); readNote(name).also { deleteNote(name) } }
        val putBack = MergeNote(MergeNote.Kind.PUT_BACK, syncOff = true)
        assertNull(left(putBack), "the data is not back any more")
        assertEquals(MergeNote(MergeNote.Kind.REPLACED, "a backup", syncOff = true), left(putBack.copy(kept = "a backup")))
        assertEquals(MergeNote(MergeNote.Kind.REPLACED), left(putBack.copy(syncOff = false)), "the sync is still to be turned off")
        for (kind in listOf(MergeNote.Kind.KEPT, MergeNote.Kind.DAMAGED)) MergeNote(kind, "a backup").let { assertEquals(it, left(it)) }
        copyOfMine()
        assertEquals(putBack, left(putBack), "the next opening puts the copy back")
    }

    @Test fun aMissingDatabaseIsReplacedByTheCopy() {
        copyOfMine(); fs.write(dbDir / "$name-journal") { writeUtf8("of the database that is gone") }
        start(fs)
        assertPutBack()
        assertFalse(fs.exists(dbDir / "$name-journal"))
    }

    /** The reset in Backup & Restore wrote its note and was cut off; the reset of the damaged database followed. */
    @Test fun theNoteOfACutOffResetIsNotToldWhenTheCopyIsPutBack() {
        copyOfMine()
        recovery().writeNote(name, MergeNote(MergeNote.Kind.KEPT, "$name${MERGE_KEPT_INFIX}7"))
        start(fs)
        assertPutBack()
    }

    @Test fun anOldCloudFileWithoutSyncTablesIsReplaced() {
        copyOfMine(); database(live, "cloud", syncTables = false)
        start(fs)
        assertPutBack(kept = listOf("cloud"))
    }

    @Test fun aDamagedDatabaseIsLeftForTheUser() {
        copyOfMine(); fs.write(live) { writeUtf8("not a database") }
        start(fs)
        assertEquals("not a database", fs.read(live) { readUtf8() })
        assertEquals("mine", label(copy))
        assertNull(note())
    }

    @Test fun aDamagedCopyIsNotPutBackAndNotDeleted() {
        fs.write(copy) { writeUtf8("not a database") }; database(live, "cloud", running)
        start(fs)
        assertEquals("cloud", label(live))
        assertEquals(0L, syncState(live), "half a merge must not go on syncing")
        assertEquals(MergeNote.Kind.DAMAGED, note()?.kind)
        assertEquals(1, fs.list(dbDir).count { it.name.startsWith("$name.merge-original.corrupt-") })
    }

    @Test fun aMergeOfThisProcessIsLeftAlone() {
        copyOfMine(); database(live, "cloud", running)
        fs.write(dbDir / "$name.merge-original.partial") { writeUtf8("being written") }
        RunningMerges.begin(live.toString())
        start(fs)
        assertEquals("cloud", label(live))
        assertEquals("mine", label(copy))
        assertTrue(fs.exists(dbDir / "$name.merge-original.partial"))
        RunningMerges.end(live.toString())
        start(fs)
        assertPutBack()
    }

    private class Killed : Error()

    /** The process ends at the [n]th change to the disk: that one and all later ones fail. */
    private inner class Dying(private val n: Int) : ForwardingFileSystem(fs) {
        private var changes = 0
        val died get() = changes > n
        fun change() { if (changes++ >= n) throw Killed() }
        override fun atomicMove(source: Path, target: Path) { change(); super.atomicMove(source, target) }
        override fun delete(path: Path, mustExist: Boolean) { change(); super.delete(path, mustExist) }
        override fun createDirectory(dir: Path, mustCreate: Boolean) { change(); super.createDirectory(dir, mustCreate) }
        override fun sink(file: Path, mustCreate: Boolean): Sink { change(); return super.sink(file, mustCreate) }
        override fun openReadWrite(file: Path, mustCreate: Boolean, mustExist: Boolean): FileHandle { change(); return super.openReadWrite(file, mustCreate, mustExist) }
    }

    private fun killedEverywhere(prepare: () -> Unit, check: (String) -> Unit) {
        var n = 0
        while (true) {
            start(); prepare()
            val dying = Dying(n)
            runCatching { start(dying, dying::change) }.exceptionOrNull()?.let { if (it !is Killed) throw it }
            start(fs)
            check("killed at change $n")
            if (!dying.died) break
            n++
        }
        assertTrue(n > 5, "precondition: the changes were exercised ($n)")
    }

    @Test fun puttingBackCanBeCutOffAnywhere() =
        killedEverywhere({ copyOfMine(); database(live, "cloud", running) }) { assertPutBack(at = it) }

    @Test fun puttingBackAndKeepingTheEditsCanBeCutOffAnywhere() =
        killedEverywhere({ copyOfMine(); database(live, "cloud and edits", running, listOf(edit)) }) { assertPutBack(listOf("cloud and edits"), it) }

    @Test fun keepingTheLiveDatabaseCanBeCutOffAnywhere() =
        killedEverywhere({ copyOfMine(); database(live, "months of edits", folders, listOf(edit)) }) { assertLiveStays("months of edits", it) }

    @Test fun onlyTheNewestBackupsOfADatabaseAreKept() {
        fs.createDirectories(backups)
        fun publish(time: Int) {
            database(dbDir / "$name$MERGE_KEPT_INFIX$time", "$time")
            recovery().publishKept(backups) { "mergeBackup-bookmarks-${it.substringAfter(MERGE_KEPT_INFIX)}" }
        }
        fs.write(backups / "dbBackup-1") { writeUtf8("an automatic backup") }
        for (time in 1001..1007) publish(time)
        assertEquals((1003..1007).map { "mergeBackup-bookmarks-$it" }, fs.list(backups).map { it.name }.filter { it.startsWith("merge") }.sorted())
        assertTrue(fs.exists(backups / "dbBackup-1"))
    }

    @Test fun theBackupJustMadeStaysWhenTheClockWasSetBack() {
        fs.createDirectories(backups)
        for (time in listOf(2001, 2002, 2003, 2004, 2005, 1000)) {
            database(dbDir / "$name$MERGE_KEPT_INFIX$time", "$time")
            recovery().publishKept(backups) { "mergeBackup-bookmarks-${it.substringAfter(MERGE_KEPT_INFIX)}" }
        }
        assertEquals(listOf(1000, 2002, 2003, 2004, 2005).map { "mergeBackup-bookmarks-$it" }, fs.list(backups).map { it.name }.sorted())
    }

    /** The disk refuses the [n]th change, or with [andAfter] all from it on, and the app goes on. */
    private inner class Failing(private val n: Int, private val andAfter: Boolean) : ForwardingFileSystem(fs) {
        private var changes = 0
        val failed get() = changes > n
        private fun change() { val i = changes++; if (i == n || andAfter && i > n) throw okio.IOException("refused") }
        override fun atomicMove(source: Path, target: Path) { change(); super.atomicMove(source, target) }
        override fun delete(path: Path, mustExist: Boolean) { change(); super.delete(path, mustExist) }
        override fun sink(file: Path, mustCreate: Boolean): Sink { change(); return super.sink(file, mustCreate) }
    }

    /** A disk error does not end the process: the app opens what is there, so there must be a database, or no opening. */
    @Test fun aDiskErrorNeverLeavesTheAppWithAnEmptyDatabase() {
        for (edits in listOf(emptyList(), listOf(edit))) for (andAfter in listOf(false, true)) {
            var n = 0
            var refusedToOpen = 0
            while (true) {
                start(); copyOfMine(); database(live, "cloud", running, edits)
                val failing = Failing(n, andAfter)
                val at = "edits=${edits.size} andAfter=$andAfter change $n"
                val error = runCatching { recovery(failing).recoverAll() }.exceptionOrNull()
                if (error != null) {
                    assertEquals(listOf(name), (error as DatabaseFilesException).names, at)
                    refusedToOpen++
                }
                assertEquals(error != null, !fs.exists(live), at)
                assertEquals(if (fs.exists(copy)) "cloud" else "mine", if (error == null) label(live) else "cloud", at)
                start(fs)
                assertPutBack(if (edits.isEmpty()) emptyList() else listOf("cloud"), at)
                if (!failing.failed) break
                n++
            }
            assertTrue(n > 4, "precondition: the changes were exercised ($n)")
            assertEquals(andAfter, refusedToOpen > 0, "only when the database cannot be moved back either")
        }
    }

    /** A full storage: nothing is lost, and the next opening tries again. */
    @Test fun aBackupThatCannotBeMadeNowWaits() {
        copyOfMine(); database(live, "imported")
        val full = object : ForwardingFileSystem(fs) {
            override fun sink(file: Path, mustCreate: Boolean): Sink =
                if (file.parent == backups) throw okio.IOException("No space left on device") else super.sink(file, mustCreate)
        }
        start(full)
        assertEquals("mine", label(dbDir / note()!!.kept!!))
        start(fs)
        assertLiveStays("imported")
    }
}
