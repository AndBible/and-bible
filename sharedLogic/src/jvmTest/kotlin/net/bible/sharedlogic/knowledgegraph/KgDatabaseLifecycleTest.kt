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

package net.bible.sharedlogic.knowledgegraph

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import kotlinx.coroutines.CancellationException
import net.bible.service.db.openSqliteImmutable
import net.bible.sharedcore.log.Log
import net.bible.sharedlogic.platform.KnowledgeGraphAddon
import okio.Path
import java.io.File
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Installing and removing modules changes the file at any time, before anyone is told. */
class KgDatabaseLifecycleTest {
    private val files = KgTestFiles()
    private val path = files.root / "graph.sqlite3"

    @AfterTest fun tearDown() = files.delete()

    /** Puts a database in [path] in which the word H1 of the verse 1001001 is [entity]. */
    private fun install(entity: String, format: String = "1", more: List<String> = emptyList()) {
        val new = files.database("new-$entity.sqlite3", mapOf("format" to format), sql = more + listOf(
            "INSERT INTO entity VALUES (1, '$entity', 'person', NULL)",
            "INSERT INTO mention VALUES (1001001, 'H1', NULL, 1, 'name', 'stated', 1)",
        ))
        // The clock of the file system may not have moved since the file before.
        File(new.toString()).setLastModified(++clock)
        files.fs.atomicMove(new, path)
    }

    private var clock = 1_700_000_000_000

    private fun service() =
        KnowledgeGraphService { listOf(KnowledgeGraphAddon("Graph", path.toString())) }.also { it.refresh() }

    private fun KnowledgeGraph.word() = lookupWord(listOf(1001001), "H1", null)

    private fun SQLiteConnection.entity(): String =
        prepare("SELECT key FROM entity").use { st -> st.step(); st.getText(0) }

    private fun openHandles(path: Path): List<String> = File("/proc/self/fd").listFiles().orEmpty()
        .mapNotNull { fd -> runCatching { Files.readSymbolicLink(Paths.get(fd.path)).toString() }.getOrNull() }
        .filter { it.startsWith(path.toString()) } // also "<path> (deleted)"

    private fun assertNotOpen() {
        if (File("/proc/self/fd").isDirectory) assertEquals(emptyList(), openHandles(path))
    }

    @Test fun aReplacedFileIsReadAtOnce() {
        install("person:a")
        val service = service()
        assertEquals(listOf("person:a"), service.word().entities)
        install("person:b")
        assertEquals(listOf("person:b"), service.word().entities)
    }

    @Test fun aReplacedFileThatIsNotValidIsRefusedUntilAValidOneComes() {
        install("person:a")
        val service = service()
        install("person:b", format = "2")
        repeat(2) { assertEquals(KgWordResult.NONE, service.word()) }
        install("person:c", more = listOf("CREATE VIEW extra AS SELECT 1 AS x"))
        assertEquals(KgWordResult.NONE, service.word())
        install("person:d")
        assertEquals(listOf("person:d"), service.word().entities)
    }

    /** Only what refresh reports leads to an event; a lookup that has met the new file already must not hide the change. */
    @Test fun aReplacedFileIsAChangeAlsoWhenItWasReadBeforeAndLooksTheSame() {
        install("person:a")
        val service = service()
        val before = service.availability.value
        install("person:b")
        assertEquals(listOf("person:b"), service.word().entities)
        assertTrue(service.refresh())
        assertEquals(before, service.availability.value)
        assertFalse(service.refresh())
    }

    @Test fun aDeletedFileGivesNothing() {
        install("person:a")
        val service = service()
        val database = assertNotNull(KgDatabase.open(path.toString()))
        files.fs.delete(path)
        assertEquals(KgWordResult.NONE, service.word())
        assertNull(database.read { it.entity() })
        assertTrue(service.refresh())
        assertEquals(KgAvailability.Absent, service.availability.value)
    }

    /** The file is replaced between the look at its state and the opening: what is read must still have been validated. */
    @Test fun aFileThatIsReplacedWhileItIsOpenedIsValidated() {
        install("person:a")
        var onOpen = {}
        val database = assertNotNull(KgDatabase.open(path.toString()) { onOpen(); openSqliteImmutable(it) })
        onOpen = { onOpen = {}; install("person:b", format = "2") }
        assertNull(database.read { it.entity() })
        onOpen = { onOpen = {}; install("person:c") }
        assertEquals("person:c", database.read { it.entity() })
        assertNotOpen()
    }

    @Test fun afterAQueryTheFileIsNotOpen() {
        install("person:a")
        val service = service()
        assertNotOpen()
        val database = assertNotNull(KgDatabase.open(path.toString()))
        var during = 0
        database.read { during = openHandles(path).size }
        if (File("/proc/self/fd").isDirectory) assertEquals(1, during, "the check sees an open file")
        assertEquals(listOf("person:a"), service.word().entities)
        assertNotOpen()
        assertEquals(listOf(path), files.fs.list(files.root), "no side files")
        files.fs.delete(path)
    }

    @Test fun whenTheBlockThrowsTheFileIsNotOpenEither() {
        install("person:a")
        val database = assertNotNull(KgDatabase.open(path.toString()))
        assertNull(database.read { error("broken") })
        assertNull(database.read { db -> db.prepare("SELECT nothing FROM entity").use { it.step() } })
        assertNotOpen()
        assertFailsWith<CancellationException> { database.read { throw CancellationException("cancelled") } }
        assertNotOpen()
        assertEquals("person:a", database.read { it.entity() })
    }

    @Test fun aRefusedFileIsNotOpenEither() {
        install("person:a", format = "2")
        assertNull(KgDatabase.open(path.toString()))
        assertNotOpen()
        files.fs.write(path) { writeUtf8("not a database ".repeat(1000)) }
        assertNull(KgDatabase.open(path.toString()))
        assertNotOpen()
        files.fs.delete(path)
    }

    @Test fun aStatementThatTheBlockLeavesOpenIsClosed() {
        install("person:a")
        val database = assertNotNull(KgDatabase.open(path.toString()))
        assertNull(database.read { db -> db.prepare("SELECT key FROM entity").step(); error("broken") })
        assertNotOpen()
        val key = database.read { db -> db.prepare("SELECT key FROM entity").let { it.step(); it.getText(0) } }
        assertEquals("person:a", key)
        assertNotOpen()
        files.fs.delete(path)
    }

    /** Closing a statement twice is an error in some drivers. */
    @Test fun aStatementIsClosedOnlyOnce() {
        install("person:a")
        var closed = 0
        val database = assertNotNull(KgDatabase.open(path.toString()) { file ->
            val db = openSqliteImmutable(file)
            object : SQLiteConnection by db {
                override fun prepare(sql: String): SQLiteStatement {
                    val statement = db.prepare(sql)
                    return object : SQLiteStatement by statement {
                        private var isClosed = false

                        override fun close() {
                            check(!isClosed) { "closed twice" }
                            isClosed = true
                            closed++
                            statement.close()
                        }
                    }
                }
            }
        })
        closed = 0
        assertEquals("person:a", database.read { it.entity() })
        assertEquals(1, closed)
    }

    /** A page of a book makes many lookups. */
    @Test fun aFailureIsLoggedOnceForEachStateOfTheFile() {
        install("person:a")
        val service = service()
        val logged = ArrayList<String>()
        val previous = Log.sinkOverride
        Log.sinkOverride = { _, _, message, _ -> if (path.toString() in message) logged += message }
        fun logs(change: () -> Unit): Int {
            change()
            logged.clear()
            repeat(3) { service.word() }
            return logged.size
        }
        try {
            assertEquals(0, logs { })
            assertEquals(1, logs { files.fs.delete(path) }, "gone")
            assertEquals(0, logs { }, "still gone")
            assertEquals(1, logs { install("person:b", format = "2") }, "another format")
            assertEquals(1, logs { install("person:c", format = "3") }, "yet another")
            assertEquals(0, logs { install("person:d") }, "valid")
            assertEquals(1, logs { files.fs.delete(path) }, "gone again")
        } finally {
            Log.sinkOverride = previous
        }
    }

    /** Damage that opening does not show. */
    @Test fun aDamagedPageGivesNothing() {
        install("person:a")
        val service = service()
        val file = File(path.toString())
        val modified = file.lastModified()
        val bytes = file.readBytes()
        val at = String(bytes, Charsets.ISO_8859_1).indexOf("person:a")
        bytes.fill(0x7F, at / 4096 * 4096, (at / 4096 + 1) * 4096)
        file.writeBytes(bytes)
        file.setLastModified(modified)
        assertEquals(KgWordResult.NONE, service.word())
        assertNotOpen()
    }
}
