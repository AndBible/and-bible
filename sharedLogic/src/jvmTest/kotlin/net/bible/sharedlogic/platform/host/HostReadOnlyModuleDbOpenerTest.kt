package net.bible.sharedlogic.platform.host

import net.bible.service.db.exec
import net.bible.service.db.openSqlite
import net.bible.service.db.queryRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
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
        HostReadOnlyModuleDbOpener().open(file.path.toPath()).use { c ->
            assertEquals(listOf("checkpointed"), c.queryRows("SELECT x FROM t") { it.getText(0) })
        }
    }

    @Test
    fun nonEmptyWalIsNotSilentlyIgnored() = withModule(walRows = true) { file ->
        assertThrows(SQLiteException::class.java) { HostReadOnlyModuleDbOpener().open(file.path.toPath()) }
    }

    @Test
    fun hotJournalIsNotReadImmutably() = withModule(walRows = false) { file ->
        val dir = file.parentFile
        unlock(dir)
        File(file.path + "-journal").writeBytes(ByteArray(512) { 1 })
        assumeTrue("directory stays writable (root?)", lock(dir))
        assertThrows(SQLiteException::class.java) { HostReadOnlyModuleDbOpener().open(file.path.toPath()) }
    }

    @Test
    fun immutableRetryConditions() = withModule(walRows = false) { file ->
        val dir = file.parentFile
        val path = file.path.toPath()
        assertEquals("clean read-only directory", true, immutableRetryAllowed(path))
        unlock(dir)
        assertEquals("writable directory: the failure is something else (e.g. busy)", false, immutableRetryAllowed(path))
        File(file.path + "-shm").writeBytes(ByteArray(8))
        assumeTrue(lock(dir))
        assertEquals("-shm exists: module in use", false, immutableRetryAllowed(path))
        unlock(dir); File(file.path + "-shm").delete()
        File(file.path + "-wal").writeBytes(ByteArray(8))
        assumeTrue(lock(dir))
        assertEquals("non-empty -wal", false, immutableRetryAllowed(path))
        unlock(dir); File(file.path + "-wal").delete()
        File(file.path + "-wal").writeBytes(ByteArray(0))
        assumeTrue(lock(dir))
        assertEquals("empty -wal is fine", true, immutableRetryAllowed(path))
    }
}
