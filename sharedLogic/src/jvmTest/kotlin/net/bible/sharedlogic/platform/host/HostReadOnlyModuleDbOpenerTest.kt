package net.bible.sharedlogic.platform.host

import net.bible.service.db.exec
import net.bible.service.db.openSqlite
import net.bible.service.db.queryRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Test
import androidx.sqlite.SQLiteException
import okio.Path.Companion.toPath
import java.io.File
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

/** #4293: WAL modules in a non-writable directory on the iOS/desktop opener. */
class HostReadOnlyModuleDbOpenerTest {
    private fun lock(dir: File): Boolean {
        if (!isPosix()) return false
        dir.listFiles()!!.forEach { Files.setPosixFilePermissions(it.toPath(), PosixFilePermissions.fromString("r--r--r--")) }
        Files.setPosixFilePermissions(dir.toPath(), PosixFilePermissions.fromString("r-xr-xr-x"))
        return !dir.canWrite() && runCatching { File(dir, "p").createNewFile() }.getOrDefault(false).not()
    }

    private fun isPosix() = FileSystems.getDefault().supportedFileAttributeViews().contains("posix")

    private fun unlock(dir: File) {
        if (!isPosix()) return
        Files.setPosixFilePermissions(dir.toPath(), PosixFilePermissions.fromString("rwxr-xr-x"))
        dir.listFiles()?.forEach { Files.setPosixFilePermissions(it.toPath(), PosixFilePermissions.fromString("rw-r--r--")) }
    }

    private val snapshots: File = Files.createTempDirectory("host-ro-snapshots").toFile()
    private fun opener() = HostReadOnlyModuleDbOpener { snapshots.path.toPath() }

    @After
    fun deleteSnapshots() {
        snapshots.deleteRecursively()
    }

    private fun withModule(walRows: Boolean, block: (File) -> Unit) {
        val dir = Files.createTempDirectory("host-ro").toFile()
        try {
            val live = File(dir, "live.db")
            val file = File(dir, "m.db")
            val c = openSqlite(live.path)
            try {
                c.exec("PRAGMA journal_mode=WAL")
                c.exec("CREATE TABLE t (x TEXT)")
                c.exec("INSERT INTO t VALUES ('checkpointed')")
                c.exec("PRAGMA wal_checkpoint(TRUNCATE)")
                if (walRows) {
                    c.exec("PRAGMA wal_autocheckpoint=0")
                    c.exec("INSERT INTO t VALUES ('wal only')")
                    File(live.path + "-wal").copyTo(File(file.path + "-wal"), overwrite = true)
                }
                live.copyTo(file, overwrite = true)
            } finally { c.close() }
            listOf("live.db", "live.db-wal", "live.db-shm").forEach { File(dir, it).delete() }
            assumeTrue("needs POSIX permissions and a non-root user", lock(dir))
            block(file)
        } finally {
            unlock(dir)
            dir.deleteRecursively()
        }
    }

    @Test
    fun checkpointedWalModuleInReadOnlyDirectoryOpens() = withModule(walRows = false) { file ->
        opener().open(file.path.toPath()).use { c ->
            assertEquals(listOf("checkpointed"), c.queryRows("SELECT x FROM t") { it.getText(0) })
        }
    }

    @Test
    fun nonEmptyWalModuleOpensFromSnapshotWithItsWalRows() = withModule(walRows = true) { file ->
        val before = file.parentFile.list()!!.sorted()
        opener().open(file.path.toPath()).use { c ->
            assertEquals(listOf("checkpointed", "wal only"), c.queryRows("SELECT x FROM t ORDER BY rowid") { it.getText(0) })
        }
        assertEquals("the read-only module folder is never written to", before, file.parentFile.list()!!.sorted())
        val snapshotDirs = snapshots.listFiles()!!.toList()
        assertEquals(1, snapshotDirs.size)
        val copy = File(snapshotDirs.single(), file.name)
        val stamp = File(snapshotDirs.single(), "stamp")
        // Mark the copy: a reused snapshot keeps the mark, a rebuilt one would lose it.
        val marked = stamp.lastModified() - 10_000
        copy.setLastModified(marked)

        opener().open(file.path.toPath()).use { c ->
            assertEquals(2L, c.queryRows("SELECT count(*) FROM t") { it.getLong(0) }.single())
        }
        assertEquals("an unchanged module reuses its snapshot", marked, copy.lastModified())
    }

    @Test
    fun changedSourceRebuildsTheSnapshot() = withModule(walRows = true) { file ->
        opener().open(file.path.toPath()).close()
        val wal = File(file.path + "-wal")
        val dir = file.parentFile
        unlock(dir)
        wal.setLastModified(wal.lastModified() - 60_000)
        assumeTrue(lock(dir))
        val copyWal = File(snapshots.listFiles()!!.single(), wal.name)
        val oldCopyTime = copyWal.lastModified()
        copyWal.setLastModified(oldCopyTime - 120_000)

        opener().open(file.path.toPath()).use { c ->
            assertEquals(2L, c.queryRows("SELECT count(*) FROM t") { it.getLong(0) }.single())
        }
        val rebuilt = File(snapshots.listFiles()!!.single(), wal.name)
        assertTrue("a changed source is copied again", rebuilt.lastModified() != oldCopyTime - 120_000)
    }

    @Test
    fun snapshotFailureRethrowsTheOriginalSqliteError() = withModule(walRows = true) { file ->
        val blocker = File(snapshots, "not-a-dir").apply { writeText("x") }
        val failing = HostReadOnlyModuleDbOpener { blocker.path.toPath() / "sub" }
        val e = assertThrows(SQLiteException::class.java) { failing.open(file.path.toPath()) }
        assertTrue("the snapshot failure is attached", e.suppressed.isNotEmpty())
    }

    @Test
    fun hotJournalIsNotReadImmutably() = withModule(walRows = false) { file ->
        val dir = file.parentFile
        unlock(dir)
        File(file.path + "-journal").writeBytes(ByteArray(512) { 1 })
        assumeTrue("directory stays writable (root?)", lock(dir))
        assertThrows(SQLiteException::class.java) { opener().open(file.path.toPath()) }
    }

    @Test
    fun fallbackConditions() = withModule(walRows = false) { file ->
        val dir = file.parentFile
        val path = file.path.toPath()
        assertEquals("clean read-only directory", ReadOnlyFallback.IMMUTABLE, readOnlyFallback(path))
        unlock(dir)
        assertEquals("writable directory: the failure is something else (e.g. busy)", null, readOnlyFallback(path))
        assertEquals("checking writability leaves nothing in the module folder", listOf("m.db"), dir.list()!!.toList())
        File(file.path + "-shm").writeBytes(ByteArray(8))
        assumeTrue(lock(dir))
        assertEquals("-shm exists: module in use", null, readOnlyFallback(path))
        unlock(dir); File(file.path + "-shm").delete()
        File(file.path + "-journal").writeBytes(ByteArray(8))
        assumeTrue(lock(dir))
        assertEquals("hot journal", null, readOnlyFallback(path))
        unlock(dir); File(file.path + "-journal").delete()
        File(file.path + "-wal").writeBytes(ByteArray(8))
        assumeTrue(lock(dir))
        assertEquals("non-empty -wal needs a copy", ReadOnlyFallback.SNAPSHOT, readOnlyFallback(path))
        unlock(dir); File(file.path + "-wal").delete()
        File(file.path + "-wal").writeBytes(ByteArray(0))
        assumeTrue(lock(dir))
        assertEquals("empty -wal is fine", ReadOnlyFallback.IMMUTABLE, readOnlyFallback(path))
    }
}
