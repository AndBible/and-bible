/*
 * Copyright (c) 2026 Martin Denham, Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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

import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.Sink
import okio.Buffer
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame

/** #4465: the safety backups made before a database upgrade, on a storage that gets full. */
class SafetyBackupTest {
    private val fs = FileSystem.SYSTEM
    private var previousHost: DatabaseHost? = null
    private var previousFileSystem: FileSystem = FileSystem.SYSTEM

    private val dir = newTestDir()
    private val backups = "$dir/backups".toPath()
    private val internalZip = "$dir/internal.zip".toPath()
    private val content = ByteArray(100_000) { (it % 251).toByte() }

    private val finished = "dbBackup-1-1-20250101-000000.zip"
    private val leftover = "dbBackup-1-1-20250202-000000.zip.andbible-incomplete"
    private val unrelated = "notes.andbible-incomplete"

    @BeforeTest fun setUp() {
        previousHost = try { DatabaseContainer.host } catch (_: IllegalStateException) { null }
        previousFileSystem = DatabaseContainer.backupFileSystem
        val fake = FakeDatabaseHost(dir)
        DatabaseContainer.installHost(object : DatabaseHost by fake {
            override fun zipDatabaseFilesForUpgradeBackup(): String {
                fs.write(internalZip) { write(content) }
                return internalZip.toString()
            }
        })
        fs.createDirectories(backups)
        for (name in listOf(finished, unrelated)) fs.write(backups / name) { writeUtf8(name) }
    }

    @AfterTest fun tearDown() {
        DatabaseContainer.backupFileSystem = previousFileSystem
        previousHost?.let { DatabaseContainer.installHost(it) }
    }

    private fun backupNames() = fs.list(backups).map { it.name }.sorted()

    /** The old single database that [DatabaseContainer.backupDatabaseIfNeeded] copies as it is. */
    private fun createOldDatabase(): Path {
        val path = "$dir/$OLD_MONOLITHIC_DATABASE_NAME".toPath()
        openSqlite(path.toString()).use { db -> db.prepare("PRAGMA user_version = 60").use { it.step() } }
        return path
    }

    /** A storage that takes half of the first write and then is full. */
    private open class FullStorage(val failure: IOException) : ForwardingFileSystem(FileSystem.SYSTEM) {
        override fun sink(file: Path, mustCreate: Boolean): Sink {
            val real = super.sink(file, mustCreate)
            return object : Sink by real {
                override fun write(source: Buffer, byteCount: Long) {
                    real.write(source, byteCount / 2)
                    real.flush()
                    throw failure
                }
            }
        }
    }

    private fun full() = IOException("write failed: ENOSPC (No space left on device)")

    @Test fun aFailedBackupLeavesNoIncompleteFileAndNoInternalZip() {
        val failure = full()
        DatabaseContainer.backupFileSystem = FullStorage(failure)

        val thrown = assertFailsWith<IOException> { DatabaseContainer.backupDatabaseIfNeeded() }

        assertSame(failure, thrown)
        assertEquals(listOf(finished, unrelated), backupNames())
        assertFalse(fs.exists(internalZip), "internal zip")
    }

    @Test fun aFailedBackupOfTheOldDatabaseLeavesNoIncompleteFile() {
        val old = createOldDatabase()
        val failure = full()
        DatabaseContainer.backupFileSystem = FullStorage(failure)

        val thrown = assertFailsWith<IOException> { DatabaseContainer.backupDatabaseIfNeeded() }

        assertSame(failure, thrown)
        assertEquals(listOf(finished, unrelated), backupNames())
        assertEquals(true, fs.exists(old), "the old database stays")
    }

    @Test fun aFailingCleanUpDoesNotHideTheFirstError() {
        val failure = full()
        DatabaseContainer.backupFileSystem = object : FullStorage(failure) {
            override fun delete(path: Path, mustExist: Boolean) {
                if (FileSystem.SYSTEM.exists(path)) throw IOException("cannot delete $path")
                super.delete(path, mustExist)
            }
        }

        assertSame(failure, assertFailsWith<IOException> { DatabaseContainer.backupDatabaseIfNeeded() })
    }

    @Test fun aSuccessfulBackupHasItsUsualNameAndRemovesEarlierLeftovers() {
        fs.write(backups / leftover) { writeUtf8("cut off") }

        DatabaseContainer.backupDatabaseIfNeeded()

        val made = backupNames() - setOf(finished, unrelated)
        assertEquals(1, made.size, "$made")
        assertEquals(true, Regex("""dbBackup-1-(0-)+20260101-000000\.zip""").matches(made.single()), made.single())
        assertContentEquals(content, fs.read(backups / made.single()) { readByteArray() })
        assertEquals(listOf(finished, unrelated), backupNames() - made.toSet())
        assertFalse(fs.exists(internalZip), "internal zip")
    }

    @Test fun aSuccessfulBackupOfTheOldDatabaseHasItsUsualName() {
        val old = createOldDatabase()

        DatabaseContainer.backupDatabaseIfNeeded()

        val made = backups / "dbBackup-60-20260101-000000.db"
        assertEquals(listOf(made.name, finished, unrelated).sorted(), backupNames())
        assertContentEquals(fs.read(old) { readByteArray() }, fs.read(made) { readByteArray() })
    }
}
