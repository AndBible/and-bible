package net.bible.service.db

import kotlinx.coroutines.test.runTest
import net.bible.android.database.BookmarkDatabase
import net.bible.android.database.ReadingPlanDatabase
import net.bible.android.database.WorkspaceDatabase
import net.bible.android.database.bookmarks.BookmarkEntities
import okio.FileHandle
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.Sink
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

/** #4421: at every point where a restore can fail or the process can end, the files of before come back. */
class DatabaseFileReplacementTest {
    private val fs = FileSystem.SYSTEM
    private val root = newTestDir().toPath()
    private val dbDir = root / "databases"
    private val source = root / "source"
    private val workDir = DatabaseFileReplacement.workDirOf(dbDir)

    private val a = BookmarkDatabase.dbFileName
    private val b = WorkspaceDatabase.dbFileName
    private val c = ReadingPlanDatabase.dbFileName

    /** [a] with a journal, [b] with an unfinished cloud merge (#4443), no [c]; `other` is outside the restore of the three. */
    private val old = mapOf(
        a to "old a", "$a-journal" to "old a journal",
        b to "old b", "$b.merge-original" to "b before its merge", "$b.merge-original.partial" to "b bef",
        "other" to "other",
    )
    private val new = mapOf(a to "new a", b to "new b", c to "new c")

    private class Killed : Error()

    @AfterTest fun tearDown() {
        DatabaseFileReplacement.forgetActiveForTest()
        fs.deleteRecursively(root)
    }

    private fun write(dir: Path, files: Map<String, String>) {
        fs.deleteRecursively(dir, mustExist = false)
        fs.createDirectories(dir)
        for ((name, text) in files) fs.write(dir / name) { writeUtf8(text) }
    }

    /** The copy that a restore sets aside (#4480) is called [KEPT] here, and its note is left out. */
    private fun content(dir: Path = dbDir) = fs.list(dir).filterNot { it.name.endsWith(".merge-note") }
        .associate { (if (MERGE_KEPT_INFIX in it.name) KEPT else it.name) to fs.read(it) { readUtf8() } }
    private val KEPT = "the kept copy"
    /** The copy from before the unfinished merge of [b] may be the only place with the user's newest data. */
    private val kept = mapOf(KEPT to "b before its merge")

    private fun setUpFiles() {
        fs.deleteRecursively(workDir, mustExist = false)
        write(dbDir, old)
        write(source, new)
    }

    private fun DatabaseFileReplacement.run(wholeDirectory: Boolean = false) {
        prepare()
        for (name in new.keys) stage(source / name, name, consume = true)
        replace(wholeDirectory)
    }

    /** The process ends at the [n]th change to the disk, whatever it is: that change and all later ones fail. */
    private inner class DyingFileSystem(private val n: Int) : ForwardingFileSystem(fs) {
        private var changes = 0
        val died get() = changes > n
        private fun change() { if (changes++ >= n) throw Killed() }
        override fun atomicMove(source: Path, target: Path) { change(); super.atomicMove(source, target) }
        override fun delete(path: Path, mustExist: Boolean) { change(); super.delete(path, mustExist) }
        override fun createDirectory(dir: Path, mustCreate: Boolean) { change(); super.createDirectory(dir, mustCreate) }
        override fun sink(file: Path, mustCreate: Boolean): Sink { change(); return super.sink(file, mustCreate) }
        override fun openReadWrite(file: Path, mustCreate: Boolean, mustExist: Boolean): FileHandle {
            change()
            return super.openReadWrite(file, mustCreate, mustExist)
        }
    }

    /** Another disk behind [dbDir]: nothing can be renamed into or out of it. */
    private inner class TwoDisks(delegate: FileSystem = fs) : ForwardingFileSystem(delegate) {
        override fun atomicMove(source: Path, target: Path) {
            if ((source.parent == dbDir) != (target.parent == dbDir)) throw IOException("cross-device link")
            super.atomicMove(source, target)
        }
    }

    /**
     * Ends the process at every change to the disk that [body] makes, one after the other, and lets the next start clean
     * up. [check] gets the files then. Returns how many points there were.
     */
    private fun killedEverywhere(
        prepare: () -> Unit = {}, body: (FileSystem) -> Unit, wrap: (FileSystem) -> FileSystem = { it }, check: (String) -> Unit,
    ): Int {
        var n = 0
        while (true) {
            setUpFiles()
            prepare()
            val dying = DyingFileSystem(n)
            runCatching { body(wrap(dying)) }.exceptionOrNull()?.let { if (it !is Killed) throw it }
            DatabaseFileReplacement.forgetActiveForTest() // the new process
            DatabaseFileReplacement.recoverInterruptedReplacement(dbDir)
            DatabaseFileReplacement.deletePartialCopies(dbDir)
            check("killed at change $n")
            assertEquals(emptyList(), fs.list(root).filter { it.name.startsWith(workDir.name) }, "killed at change $n")
            if (!dying.died) return n
            n++
        }
    }

    @Test fun aCommittedReplacementLeavesOnlyTheNewFiles() {
        setUpFiles()
        DatabaseFileReplacement(dbDir).apply { run(); commit() }
        assertEquals(new + kept + ("other" to "other"), content(), "the old journal must not stay beside the new a")
        assertFalse(fs.exists(workDir))
        setUpFiles()
        DatabaseFileReplacement(dbDir).apply { run(wholeDirectory = true); commit() }
        assertEquals(new + kept, content())
        assertFalse(fs.exists(workDir))
    }

    @Test fun aRestoreCutOffAnywhereLeavesTheOldFilesOrAfterItsCommitTheNewOnes() {
        for (twoDisks in listOf(false, true)) for (whole in listOf(false, true)) {
            var committed = false
            val restored = kept + if (whole) new else new + ("other" to "other")
            val points = killedEverywhere(
                body = { DatabaseFileReplacement(dbDir, it).apply { run(whole); commit() } },
                wrap = { if (twoDisks) TwoDisks(it) else it },
            ) { at ->
                val now = content()
                if (now == restored) committed = true
                assertEquals(if (committed) restored else old, now, "twoDisks=$twoDisks, whole=$whole, $at")
            }
            assertTrue(committed, "the last run is not cut off")
            assertTrue(points > 20, "precondition: the changes were exercised ($points)")
        }
    }

    /**
     * #4480: a merge note that the user has not seen yet, with the process ending anywhere in the restore. On [a] the data
     * is back; on [b] it could not be put back, and the edits made since are set aside already.
     */
    @Test fun aRestoreCorrectsTheMergeNotesAndLosesNoKeptData() {
        val edits = "$b$MERGE_KEPT_INFIX" + "5"
        val before = mapOf(a to MergeNote(MergeNote.Kind.PUT_BACK, syncOff = true), b to MergeNote(MergeNote.Kind.PUT_BACK, edits, syncOff = true))
        for (twoDisks in listOf(false, true)) for (whole in listOf(false, true)) {
            var committed = false
            killedEverywhere(
                prepare = {
                    fs.write(dbDir / edits) { writeUtf8("edits") }
                    for ((name, note) in before) InterruptedMergeRecovery(dbDir, { "" }).writeNote(name, note)
                },
                body = { DatabaseFileReplacement(dbDir, it).apply { run(whole); commit() } },
                wrap = { if (twoDisks) TwoDisks(it) else it },
            ) { killedAt ->
                val at = "twoDisks=$twoDisks, whole=$whole, $killedAt"
                val notes = before.keys.associateWith { InterruptedMergeRecovery(dbDir, { "" }).readNote(it) }
                assertEquals("edits", fs.read(dbDir / edits) { readUtf8() }, at)
                if (fs.read(dbDir / a) { readUtf8() } == "new a") committed = true
                if (!committed) assertEquals<Map<String, MergeNote?>>(before, notes, at)
                else {
                    assertNull(notes[a], at)
                    val note = checkNotNull(notes[b]) { at }
                    assertEquals(MergeNote(MergeNote.Kind.KEPT, note.kept, syncOff = true, alsoKept = edits), note, at)
                    assertEquals("b before its merge", fs.read(dbDir / note.kept!!) { readUtf8() }, at)
                }
            }
            assertTrue(committed, "the last run is not cut off")
        }
    }

    @Test fun anUndoCutOffAnywhereIsFinishedByTheNextStart() {
        for (twoDisks in listOf(false, true)) {
            val wrap = { f: FileSystem -> if (twoDisks) TwoDisks(f) else f }
            val points = killedEverywhere(
                prepare = { DatabaseFileReplacement(dbDir, wrap(fs)).run() },
                body = { DatabaseFileReplacement(dbDir, it).undo() },
                wrap = wrap,
            ) { at -> assertEquals(old, content(), "twoDisks=$twoDisks, $at") }
            assertTrue(points > 6, "precondition: the changes were exercised ($points)")
        }
    }

    /** `databases` as a symbolic link or a mount. */
    @Test fun aRestoreWorksWhenTheDatabasesAreOnAnotherDisk() {
        setUpFiles()
        DatabaseFileReplacement(dbDir, TwoDisks()).apply { run(); commit() }
        assertEquals(new + kept + ("other" to "other"), content())
        setUpFiles()
        DatabaseFileReplacement(dbDir, TwoDisks()).apply { run(); undo() }
        assertEquals(old, content())
        assertFalse(fs.exists(workDir))
    }

    @Test fun aCommitThatFailsCanBeUndone() {
        setUpFiles()
        var failed = false
        val r = DatabaseFileReplacement(dbDir, move = { from, to ->
            if (to.name == "finished" && !failed) { failed = true; throw IOException("read-only") }
            fs.atomicMove(from, to)
        })
        r.run()
        assertFailsWith<IOException> { r.commit() }
        r.undo()
        assertEquals(old, content())
        assertFalse(fs.exists(workDir))
    }

    /** A rename is not on the disk before its directory is: a power loss soon after may bring the old name back. */
    @Test fun aPowerLossThatTakesTheRenameOfTheCommitBackDoesNotUndoTheRestore() {
        setUpFiles()
        val keepsTheOldFiles = object : ForwardingFileSystem(fs) {
            override fun delete(path: Path, mustExist: Boolean) {
                if (fs.exists(workDir / "finished")) throw IOException("the power is gone")
                super.delete(path, mustExist)
            }
        }
        DatabaseFileReplacement(dbDir, keepsTheOldFiles).apply { run(); commit() }
        fs.atomicMove(workDir / "finished", workDir / "pending")
        DatabaseFileReplacement.recoverInterruptedReplacement(dbDir)
        assertEquals(new + kept + ("other" to "other"), content())
        assertFalse(fs.exists(workDir))
    }

    /** One file that cannot be put back must not cost the others. */
    @Test fun anUndoPutsBackWhatItCan() {
        setUpFiles()
        DatabaseFileReplacement(dbDir).run()
        val r = DatabaseFileReplacement(dbDir, move = { from, to -> if (from.name == a) throw IOException("locked") else fs.atomicMove(from, to) })
        assertEquals(listOf(a), assertFailsWith<DatabaseFilesException> { r.undo() }.names)
        assertEquals("old b", content()[b])
        assertFalse("$a-journal" in content(), "not beside a missing or new database")
        DatabaseFileReplacement.recoverInterruptedReplacement(dbDir)
        assertEquals(old, content())
    }

    @Test fun aPartialCopyOfAKilledProcessIsDeletedAtTheNextOpening() = runTest(timeout = 10.minutes) {
        val previousHost = try { DatabaseContainer.host } catch (_: IllegalStateException) { null }
        try {
            DatabaseContainer.installHost(FakeDatabaseHost(dbDir.toString()))
            write(dbDir, mapOf("$a.incoming" to "half"))
            val container = DatabaseContainer.create()
            DatabaseContainer.aiLifetime.replace { container.closeAllOwned(it) }
            assertFalse("$a.incoming" in fs.list(dbDir).map { it.name })
        } finally { previousHost?.let { DatabaseContainer.installHost(it) } }
    }

    @Test fun aFailedCopyLeavesTheLiveFilesAndUndoCleansUp() {
        setUpFiles()
        var copies = 0
        val r = DatabaseFileReplacement(dbDir, move = { _, _ -> throw IOException("another file system") }, copy = { from, to ->
            if (copies++ == 1) {
                fs.write(to) { writeUtf8("ne") } // what a full disk leaves
                throw IOException("No space left on device")
            }
            fs.copy(from, to)
        })
        assertEquals("No space left on device", assertFailsWith<IOException> { r.run() }.message)
        assertEquals(old, content())
        r.undo()
        assertEquals(old, content())
        assertFalse(fs.exists(workDir))
    }

    @Test fun aShortCopyIsAFailure() {
        setUpFiles()
        val r = DatabaseFileReplacement(dbDir, copy = { _, to -> fs.write(to) { writeUtf8("n") } })
        r.prepare()
        assertFailsWith<IOException> { r.stage(source / a, a, consume = false) }
        r.undo()
        assertEquals(old, content())
    }

    @Test fun aRestoreInProgressIsNotUndoneByAContainerThatOpens() {
        setUpFiles()
        val r = DatabaseFileReplacement(dbDir)
        r.run()
        DatabaseFileReplacement.recoverInterruptedReplacement(dbDir)
        assertEquals("new a", content()[a])
        r.undo()
        assertEquals(old, content())
    }

    @Test fun whatACommitCouldNotDeleteIsGarbageForTheNextStart() {
        setUpFiles()
        DatabaseFileReplacement(dbDir).run()
        fs.atomicMove(workDir / "pending", workDir / "finished") // killed right after the commit
        DatabaseFileReplacement.forgetActiveForTest()
        DatabaseFileReplacement.recoverInterruptedReplacement(dbDir)
        assertEquals("new a", content()[a])
        assertFalse(fs.exists(workDir))
    }

    @Test fun aTornJournalStillPutsTheOldFilesBack() {
        setUpFiles()
        DatabaseFileReplacement(dbDir).run()
        // Written since by SQLite: beside the old databases it would replay one of them ("$b" had none of its own).
        for (name in listOf(a, b)) fs.write(dbDir / "$name-journal") { writeUtf8("new journal") }
        fs.write(workDir / "pending" / "journal.json") { writeUtf8("{") }
        DatabaseFileReplacement.forgetActiveForTest()
        DatabaseFileReplacement.recoverInterruptedReplacement(dbDir)
        assertEquals(old, content() - c)
    }

    /** Nothing may be deleted when an original is neither aside nor in its place: the state is not understood. */
    @Test fun anIncompleteUndoKeepsTheFilesMovedAsideAndIsTriedAgain() {
        setUpFiles()
        DatabaseFileReplacement(dbDir).run()
        fs.atomicMove(workDir / b, root / "elsewhere") // stands for a file the undo cannot see
        fs.delete(dbDir / b)
        DatabaseFileReplacement.forgetActiveForTest()
        assertFailsWith<IOException> { DatabaseFileReplacement.recoverInterruptedReplacement(dbDir) }
        assertTrue(fs.exists(workDir / "pending"), "the next start must try again")
        fs.atomicMove(root / "elsewhere", workDir / b)
        DatabaseFileReplacement.recoverInterruptedReplacement(dbDir)
        assertEquals(old, content())
    }

    /** A listing or read that fails must not count as "nothing there". The journal is made unreadable by a directory. */
    @Test fun anUnreadableJournalKeepsEverything() {
        setUpFiles()
        DatabaseFileReplacement(dbDir).run()
        val journal = workDir / "pending" / "journal.json"
        fs.delete(journal)
        fs.createDirectory(journal)
        DatabaseFileReplacement.forgetActiveForTest()
        assertFailsWith<IOException> { DatabaseFileReplacement.recoverInterruptedReplacement(dbDir) }
        assertEquals("old a", fs.read(workDir / a) { readUtf8() })
        assertTrue(fs.exists(workDir / "pending"))
    }

    @Test fun unknownFilesInTheWorkFolderAreKeptAside() {
        setUpFiles()
        write(workDir, mapOf(a to "somebody's"))
        DatabaseFileReplacement.recoverInterruptedReplacement(dbDir)
        DatabaseFileReplacement(dbDir).apply { run(); commit() }
        val aside = fs.list(root).single { it.name.startsWith(workDir.name) }
        assertEquals("somebody's", content(aside)[a])
    }

    /** The real opening of the databases in a new process, after one that ended with the restored file in place. */
    @Test fun openingTheDatabasesPutsTheOldOnesBack() = runTest(timeout = 10.minutes) {
        val previousHost = try { DatabaseContainer.host } catch (_: IllegalStateException) { null }
        suspend fun <T> withContainer(body: suspend (DatabaseContainer) -> T): T {
            val container = DatabaseContainer.create()
            try { return body(container) } finally { DatabaseContainer.aiLifetime.replace { container.closeAllOwned(it) } }
        }
        try {
            DatabaseContainer.installHost(FakeDatabaseHost(dbDir.toString()))
            fs.createDirectories(dbDir)
            val label = BookmarkEntities.Label(name = "live-label")
            withContainer { it.bookmarkDb.bookmarkDao().insert(label) }
            val name = BookmarkDatabase.dbFileName
            fs.createDirectories(source)
            fs.write(source / name) { writeUtf8("not a database") }
            DatabaseFileReplacement(dbDir).apply { prepare(); stage(source / name, name, consume = true); replace() }
            assertEquals("not a database", fs.read(dbDir / name) { readUtf8() }, "precondition: the restored file is in place")
            DatabaseFileReplacement.forgetActiveForTest()

            assertEquals("live-label", withContainer { it.bookmarkDb.bookmarkDao().labelById(label.id) }?.name)
            assertFalse(fs.exists(workDir))
        } finally {
            DatabaseContainer.ready = false
            previousHost?.let { DatabaseContainer.installHost(it) }
        }
    }

    @Test fun replaceDatabaseFileKeepsTheTargetWhenTheSourceIsGone() {
        setUpFiles()
        assertFailsWith<IOException> { replaceDatabaseFile(source / "missing", dbDir / a) }
        assertEquals(old, content())
        replaceDatabaseFile(source / a, dbDir / a)
        assertEquals("new a", content()[a])
    }

    /** The download is on another disk, and the copy next to the live file fails, is short, or cannot be renamed. */
    @Test fun replaceDatabaseFileFromAnotherDiskKeepsTheTargetUntilTheCopyIsWhole() {
        class Failing(val copyFails: Boolean, val renameFails: Boolean) : ForwardingFileSystem(TwoDisks()) {
            override fun sink(file: Path, mustCreate: Boolean): Sink {
                if (!copyFails) return super.sink(file, mustCreate)
                super.sink(file, mustCreate).close() // what a full disk leaves
                throw IOException("No space left on device")
            }
            override fun atomicMove(source: Path, target: Path) {
                if (renameFails && source.name.endsWith(".incoming")) throw IOException("cannot rename")
                super.atomicMove(source, target)
            }
        }
        setUpFiles()
        for (failing in listOf(Failing(copyFails = true, renameFails = false), Failing(copyFails = false, renameFails = true))) {
            assertFailsWith<IOException> { replaceDatabaseFile(source / a, dbDir / a, failing) }
            assertEquals(old, content(), "nothing changed and no partial copy left")
            assertEquals("new a", fs.read(source / a) { readUtf8() })
        }
        replaceDatabaseFile(source / a, dbDir / a, TwoDisks())
        assertEquals(old + (a to "new a"), content())
    }
}
