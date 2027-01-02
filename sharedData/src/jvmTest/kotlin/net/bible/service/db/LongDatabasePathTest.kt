package net.bible.service.db

import androidx.sqlite.execSQL
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Opens real databases at the path lengths around Windows' MAX_PATH. Native SQLite adds suffixes to the name
 * (`-journal`, `-wal`, `-shm`), so a database whose own path still fits can fail on its first write. Elsewhere the
 * lengths are unremarkable and the test only proves that such paths keep working.
 */
class LongDatabasePathTest {
    private val root = Files.createTempDirectory("lp").toRealPath().toFile()

    @AfterTest fun tearDown() { root.deleteRecursively() }

    /** A database file below [root] whose absolute path has exactly [length] characters. */
    private fun fileOfLength(length: Int): File {
        var dir = File(root, "d$length")
        while (dir.path.length < length - 100) dir = File(dir, "x".repeat(40))
        check(dir.mkdirs())
        val name = "y".repeat(length - dir.path.length - 1 - 3) + ".db"
        return File(dir, name).also { assertEquals(length, it.path.length) }
    }

    private fun count(db: androidx.sqlite.SQLiteConnection) = db.queryRows("SELECT count(*) FROM t") { it.getLong(0) }.single()

    /** One failure message per length, so a run shows every length that does not work. */
    private fun failures(use: (File) -> Unit): List<String> = LENGTHS.mapNotNull { length ->
        val file = fileOfLength(length)
        runCatching { use(file) }.exceptionOrNull()?.let { "$length: $it" }
    }

    private fun write(file: File, journalMode: String) {
        val db = openSqlite(file.path)
        try {
            assertEquals(journalMode, db.queryRows("PRAGMA journal_mode=$journalMode") { it.getText(0) }.single())
            db.execSQL("CREATE TABLE t(x)")
            db.execSQL("INSERT INTO t VALUES (1)")
            if (journalMode == "wal") assertTrue(File(file.path + "-wal").exists(), "the WAL is next to the database")
        } finally { db.close() }
        assertTrue(file.isFile, "SQLite wrote the file the JVM sees")
        val again = openSqlite(file.path, readOnly = true)
        try { assertEquals(1L, count(again)) } finally { again.close() }
    }

    @Test fun rollbackJournalDatabasesOpenAndWriteAtEveryLength() =
        assertEquals(emptyList(), failures { write(it, "delete") })

    @Test fun walDatabasesOpenAndWriteAtEveryLength() =
        assertEquals(emptyList(), failures { write(it, "wal") })

    @Test fun immutableOpenWorksAtEveryLength() = assertEquals(emptyList(), failures { file ->
        // Written by a path that needs no prefix, so only the immutable open is under test.
        val short = File(root, "short.db").also { it.delete() }
        write(short, "wal")
        short.copyTo(file)
        val db = openSqliteImmutable(file.path)
        try { assertEquals(1L, count(db)) } finally { db.close() }
        assertFalse(File(file.path + "-shm").exists(), "an immutable open creates no -shm")
    })

    private companion object {
        val LENGTHS = listOf(245, 247, 248, 251, 252, 253, 255, 256, 258, 259, 260, 300)
    }
}
