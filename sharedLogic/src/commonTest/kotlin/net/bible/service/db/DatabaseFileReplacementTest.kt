package net.bible.service.db

import kotlinx.coroutines.test.runTest
import net.bible.android.database.BookmarkDatabase
import net.bible.android.database.bookmarks.BookmarkEntities
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

/** #4421: at every point where a restore can fail or the process can end, the files of before come back. */
class DatabaseFileReplacementTest {
    private val fs = FileSystem.SYSTEM
    private val root = newTestDir().toPath()
    private val dbDir = root / "databases"
    private val source = root / "source"
    private val workDir = DatabaseFileReplacement.workDirOf(dbDir)

    /** `a` with a journal, `b`, no `c`; `other` is outside the restore of a, b and c. */
    private val old = mapOf("a" to "old a", "a-journal" to "old a journal", "b" to "old b", "other" to "other")
    private val new = mapOf("a" to "new a", "b" to "new b", "c" to "new c")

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

    private fun content(dir: Path = dbDir) = fs.list(dir).associate { it.name to fs.read(it) { readUtf8() } }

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

    /** Runs [body] with a move that throws [error] instead of its [n]th move; false when there were fewer. */
    private fun failingAtMove(n: Int, error: () -> Throwable, body: (DatabaseFileReplacement) -> Unit): Boolean {
        var moves = 0
        val replacement = DatabaseFileReplacement(dbDir, move = { from, to ->
            if (moves++ == n) throw error()
            fs.atomicMove(from, to)
        })
        body(replacement)
        return moves > n
    }

    @Test fun aCommittedReplacementLeavesOnlyTheNewFiles() {
        setUpFiles()
        DatabaseFileReplacement(dbDir).apply { run(); commit() }
        assertEquals(new + ("other" to "other"), content(), "the old journal must not stay beside the new a")
        assertFalse(fs.exists(workDir))
        setUpFiles()
        DatabaseFileReplacement(dbDir).apply { run(wholeDirectory = true); commit() }
        assertEquals(new, content())
        assertFalse(fs.exists(workDir))
    }

    @Test fun afterTheProcessEndsAtAnyMoveTheOldFilesComeBack() {
        for (whole in listOf(false, true)) {
            var n = 0
            do {
                setUpFiles()
                val killed = failingAtMove(n, ::Killed) { r -> runCatching { r.run(whole) } }
                DatabaseFileReplacement.forgetActiveForTest() // the new process
                DatabaseFileReplacement.recoverInterruptedReplacement(dbDir)
                assertEquals(old, content(), "whole=$whole, killed at move $n")
                assertFalse(fs.exists(workDir), "whole=$whole, killed at move $n")
                n++
            } while (killed)
            assertTrue(n > 6, "precondition: the moves were exercised ($n)")
        }
    }

    @Test fun anUndoInterruptedAtAnyMoveIsFinishedByTheNextStart() {
        var n = 0
        do {
            setUpFiles()
            DatabaseFileReplacement(dbDir).run()
            val killed = failingAtMove(n, ::Killed) { r -> runCatching { r.undo() } }
            DatabaseFileReplacement.recoverInterruptedReplacement(dbDir)
            assertEquals(old, content(), "killed at move $n")
            n++
        } while (killed)
        assertTrue(n > 3, "precondition: the moves were exercised ($n)")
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
        assertFailsWith<IOException> { r.stage(source / "a", "a", consume = false) }
        r.undo()
        assertEquals(old, content())
    }

    @Test fun aRestoreInProgressIsNotUndoneByAContainerThatOpens() {
        setUpFiles()
        val r = DatabaseFileReplacement(dbDir)
        r.run()
        DatabaseFileReplacement.recoverInterruptedReplacement(dbDir)
        assertEquals("new a", content()["a"])
        r.undo()
        assertEquals(old, content())
    }

    @Test fun whatACommitCouldNotDeleteIsGarbageForTheNextStart() {
        setUpFiles()
        DatabaseFileReplacement(dbDir).run()
        fs.atomicMove(workDir / "pending", workDir / "finished") // killed right after the commit
        DatabaseFileReplacement.forgetActiveForTest()
        DatabaseFileReplacement.recoverInterruptedReplacement(dbDir)
        assertEquals("new a", content()["a"])
        assertFalse(fs.exists(workDir))
    }

    @Test fun aTornJournalStillPutsTheOldFilesBack() {
        setUpFiles()
        DatabaseFileReplacement(dbDir).run()
        fs.write(workDir / "pending" / "journal.json") { writeUtf8("{") }
        DatabaseFileReplacement.forgetActiveForTest()
        DatabaseFileReplacement.recoverInterruptedReplacement(dbDir)
        assertEquals(old, content() - "c")
    }

    /** Nothing may be deleted when an original is neither aside nor in its place: the state is not understood. */
    @Test fun anIncompleteUndoKeepsTheFilesMovedAsideAndIsTriedAgain() {
        setUpFiles()
        DatabaseFileReplacement(dbDir).run()
        fs.atomicMove(workDir / "a-journal", root / "elsewhere") // stands for a file the undo cannot see
        DatabaseFileReplacement.forgetActiveForTest()
        assertFailsWith<IOException> { DatabaseFileReplacement.recoverInterruptedReplacement(dbDir) }
        assertTrue(fs.exists(workDir / "pending"), "the next start must try again")
        fs.atomicMove(root / "elsewhere", workDir / "a-journal")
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
        assertEquals("old a", fs.read(workDir / "a") { readUtf8() })
        assertTrue(fs.exists(workDir / "pending"))
    }

    @Test fun unknownFilesInTheWorkFolderAreKeptAside() {
        setUpFiles()
        write(workDir, mapOf("a" to "somebody's"))
        DatabaseFileReplacement.recoverInterruptedReplacement(dbDir)
        DatabaseFileReplacement(dbDir).apply { run(); commit() }
        val aside = fs.list(root).single { it.name.startsWith(workDir.name) }
        assertEquals("somebody's", content(aside)["a"])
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
        assertFailsWith<IOException> { replaceDatabaseFile(source / "missing", dbDir / "a") }
        assertEquals(old, content())
        replaceDatabaseFile(source / "a", dbDir / "a")
        assertEquals("new a", content()["a"])
    }
}
