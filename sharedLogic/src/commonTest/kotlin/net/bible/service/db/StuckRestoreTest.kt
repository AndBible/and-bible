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
package net.bible.service.db

import kotlinx.coroutines.test.runTest
import net.bible.android.database.BookmarkDatabase
import net.bible.android.database.WorkspaceDatabase
import net.bible.android.database.bookmarks.BookmarkEntities
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

/** #4421: a restore that was cut off and cannot be undone must not lock the user out, and nothing of it is deleted. */
class StuckRestoreTest {
    private val fs = FileSystem.SYSTEM
    private val root = newTestDir(durable = true).toPath()
    private val dbDir = root / "databases"
    private val source = root / "source"
    private val workDir = DatabaseFileReplacement.workDirOf(dbDir)
    private val bookmarks = BookmarkDatabase.dbFileName
    private val workspaces = WorkspaceDatabase.dbFileName
    private val label = BookmarkEntities.Label(name = "live-label")
    private var previousHost: DatabaseHost? = null

    @BeforeTest fun setUp() {
        previousHost = try { DatabaseContainer.host } catch (_: IllegalStateException) { null }
        DatabaseContainer.installHost(FakeDatabaseHost(dbDir.toString()))
        fs.createDirectories(dbDir)
        fs.createDirectories(source)
    }

    @AfterTest fun tearDown() {
        DatabaseFileReplacement.forgetActiveForTest()
        DatabaseContainer.ready = false
        previousHost?.let { DatabaseContainer.installHost(it) }
        fs.deleteRecursively(root, mustExist = false)
    }

    private suspend fun <T> withContainer(body: suspend (DatabaseContainer) -> T): T {
        val container = DatabaseContainer.create()
        try { return body(container) } finally { DatabaseContainer.aiLifetime.replace { container.closeAllOwned(it) } }
    }

    private suspend fun labelName() = withContainer { it.bookmarkDb.bookmarkDao().labelById(label.id) }?.name

    /** Every database exists and holds the live data; then a restore of [names] is cut off with the new files in place. */
    private suspend fun cutOffRestore(vararg names: String) {
        withContainer { c ->
            c.bookmarkDb.bookmarkDao().insert(label)
            c.sync()
        }
        DatabaseFileReplacement(dbDir).apply {
            prepare()
            for (name in names) {
                fs.write(source / name) { writeUtf8("restored") }
                stage(source / name, name, consume = true)
            }
            replace()
        }
        DatabaseFileReplacement.forgetActiveForTest() // the new process
    }

    private fun foldersAside(): List<Path> = fs.list(root).filter { it.name.startsWith(workDir.name) && it != workDir }

    @Test fun aLostJournalFileDoesNotStopTheUndo() = runTest(timeout = 10.minutes) {
        withContainer { it.bookmarkDb.bookmarkDao().insert(label) }
        for (extra in listOf("$bookmarks-journal", "$bookmarks-shm", "epub-search.db")) fs.write(dbDir / extra) { }
        fs.write(source / bookmarks) { writeUtf8("restored") }
        DatabaseFileReplacement(dbDir).apply { prepare(); stage(source / bookmarks, bookmarks, consume = true); replace(wholeDirectory = true) }
        DatabaseFileReplacement.forgetActiveForTest()
        for (extra in listOf("$bookmarks-journal", "$bookmarks-shm", "epub-search.db")) fs.delete(workDir / extra)

        assertEquals("live-label", labelName())
        assertFalse(fs.exists(workDir))
    }

    @Test fun aDatabaseThatCannotBePutBackReachesTheRecoveryAndAResetKeepsEverything() = runTest(timeout = 10.minutes) {
        cutOffRestore(bookmarks, workspaces)
        fs.atomicMove(workDir / workspaces, root / "lost") // the only copy is gone, whatever the reason
        fs.delete(dbDir / workspaces)

        repeat(2) { // the next start says the same
            val error = assertFailsWith<CorruptDatabasesException> { DatabaseContainer.create() }
            assertEquals(listOf(workspaces), error.databases.map { it.fileName })
            assertFalse(fs.exists(dbDir / workspaces), "no empty database in its place")
        }
        val error = assertFailsWith<CorruptDatabasesException> { DatabaseContainer.create() }
        DatabaseContainer.resetCorruptDatabases(error.databases)

        assertEquals("live-label", labelName(), "the database that could be put back is back")
        assertEquals(1, foldersAside().size, "the work folder is kept")
    }

    /** The work folder still holds the only copy of the user's data: a reset must keep it. */
    @Test fun aResetOfAnUnreadableWorkFolderKeepsTheOldFiles() = runTest(timeout = 10.minutes) {
        cutOffRestore(workspaces)
        val journal = workDir / "pending" / "journal.json"
        fs.delete(journal)
        fs.createDirectory(journal) // cannot be read

        val error = assertFailsWith<CorruptDatabasesException> { DatabaseContainer.create() }
        DatabaseContainer.resetCorruptDatabases(error.databases)

        assertTrue(fs.exists(foldersAside().single() / workspaces), "the live file of before the restore is kept")
        // "restored" is not a database: from here on it is ordinary damage, which the next question is about.
        val next = runCatching { labelName() }
        assertTrue(next.getOrNull() == "live-label" || next.exceptionOrNull() is CorruptDatabasesException, "$next")
    }

    @Test fun aNewRestoreSetsTheStuckOneAsideAndGoesOn() = runTest(timeout = 10.minutes) {
        cutOffRestore(bookmarks, workspaces)
        fs.atomicMove(workDir / workspaces, root / "lost")
        fs.delete(dbDir / workspaces)
        fs.copy(root / "lost", source / workspaces) // stands for the backup

        DatabaseFileReplacement(dbDir).apply { prepare(); stage(source / workspaces, workspaces, consume = true); replace(); commit() }

        assertEquals("live-label", labelName())
        assertEquals(1, foldersAside().size, "the stuck folder is kept")
    }

    /** Else the next start would find no trace of the stuck restore and create an empty database for the lost one. */
    @Test fun aNewRestoreThatFailsLeavesTheStuckOneToTheRecovery() = runTest(timeout = 10.minutes) {
        cutOffRestore(bookmarks, workspaces)
        fs.atomicMove(workDir / workspaces, root / "lost")
        fs.delete(dbDir / workspaces)
        fs.write(source / bookmarks) { writeUtf8("restored") }

        DatabaseFileReplacement(dbDir).apply { prepare(); stage(source / bookmarks, bookmarks, consume = true); replace(); undo() }

        val error = assertFailsWith<CorruptDatabasesException> { DatabaseContainer.create() }
        assertEquals(listOf(workspaces), error.databases.map { it.fileName })
        assertFalse(fs.exists(dbDir / workspaces))
    }
}
