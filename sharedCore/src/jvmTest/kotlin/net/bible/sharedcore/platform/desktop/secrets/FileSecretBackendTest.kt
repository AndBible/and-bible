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
package net.bible.sharedcore.platform.desktop.secrets

import net.bible.sharedcore.settings.DeviceLocalPrefs
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FileSecretBackendTest {
    private val root: Path = Files.createTempDirectory("file-secrets")
    private val file: Path = root.resolve("config").resolve("andbible").resolve(FileSecretBackend.FILE_NAME)

    @AfterTest fun cleanUp() {
        if (Files.exists(root)) Files.walk(root).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach {
                runCatching { Files.setPosixFilePermissions(it, PosixFilePermissions.fromString(if (Files.isDirectory(it)) "rwx------" else "rw-------")) }
            }
        }
        root.toFile().deleteRecursively()
    }

    private fun perms(path: Path): Set<PosixFilePermission> = Files.getPosixFilePermissions(path)

    @Test fun roundTripSurvivesANewInstance() {
        FileSecretBackend(file).set("AndBible", "webdav_password", "s3cret äö ✓ = : #")
        // A new instance stands for the next app start: it must read the file, not a cache.
        val reopened = FileSecretBackend(file)
        assertEquals("s3cret äö ✓ = : #", reopened.get("AndBible", "webdav_password"))
        assertNull(reopened.get("AndBible", "other"))
        assertNull(reopened.get("Other", "webdav_password"))
    }

    @Test fun absentFileReadsAsEmptyAndIsNotCreatedByReads() {
        val backend = FileSecretBackend(file)
        assertNull(backend.get("AndBible", "x"))
        backend.delete("AndBible", "x")
        assertFalse(Files.exists(file))
    }

    @Test fun deleteRemovesOnlyThatEntryAndPersists() {
        val backend = FileSecretBackend(file)
        backend.set("AndBible", "a", "1")
        backend.set("AndBible", "b", "2")
        backend.delete("AndBible", "a")
        backend.delete("AndBible", "never-there")
        val reopened = FileSecretBackend(file)
        assertNull(reopened.get("AndBible", "a"))
        assertEquals("2", reopened.get("AndBible", "b"))
    }

    @Test fun overwriteReplacesTheValue() {
        val backend = FileSecretBackend(file)
        backend.set("AndBible", "token", "old")
        backend.set("AndBible", "token", "new")
        assertEquals("new", FileSecretBackend(file).get("AndBible", "token"))
    }

    @Test fun fileIsOwnerOnlyAndFolderIsPrivate() {
        FileSecretBackend(file).set("AndBible", "k", "v")
        assertEquals(PosixFilePermissions.fromString("rw-------"), perms(file))
        assertEquals(PosixFilePermissions.fromString("rwx------"), perms(file.parent))
    }

    @Test fun looserPermissionsAreTightenedOnTheNextWrite() {
        Files.createDirectories(file.parent)
        file.writeText("AndBible/k=v\n")
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"))
        Files.setPosixFilePermissions(file.parent, PosixFilePermissions.fromString("rwxr-xr-x"))
        val backend = FileSecretBackend(file)
        assertEquals("v", backend.get("AndBible", "k"))
        backend.set("AndBible", "k2", "v2")
        assertEquals(PosixFilePermissions.fromString("rw-------"), perms(file))
        assertEquals(PosixFilePermissions.fromString("rwx------"), perms(file.parent))
    }

    @Test fun writesLeaveNoTemporaryFilesBehind() {
        val backend = FileSecretBackend(file)
        repeat(5) { backend.set("AndBible", "k$it", "v$it") }
        assertEquals(listOf(FileSecretBackend.FILE_NAME), file.parent.listDirectoryEntries().map { it.fileName.toString() })
    }

    private fun asideFiles(): List<Path> =
        file.parent.listDirectoryEntries().filter { it.fileName.toString().startsWith(FileSecretBackend.FILE_NAME + ".corrupt") }

    @Test fun corruptFileReadsAsEmptyAndIsKeptAsideBeforeTheNextWrite() {
        Files.createDirectories(file.parent)
        // A malformed \u escape makes java.util.Properties refuse the whole file.
        val corrupt = "AndBible/k=\\uZZZZ\n".toByteArray()
        file.writeBytes(corrupt)
        val backend = FileSecretBackend(file)
        assertNull(backend.get("AndBible", "k"))
        assertTrue(file.readBytes().contentEquals(corrupt), "a read must never rewrite the corrupt file")

        backend.set("AndBible", "fresh", "value")
        assertEquals("value", FileSecretBackend(file).get("AndBible", "fresh"))
        val aside = asideFiles().single()
        assertTrue(aside.readBytes().contentEquals(corrupt), "the corrupt original is kept for inspection, not overwritten blindly")
        assertEquals(PosixFilePermissions.fromString("rw-------"), perms(aside))
    }

    @Test fun aSecondCorruptionDoesNotOverwriteTheFirstCopy() {
        Files.createDirectories(file.parent)
        file.writeText("first=\\uZZZZ\n")
        FileSecretBackend(file).set("AndBible", "a", "1")
        file.writeText("second=\\uZZZZ\n")
        FileSecretBackend(file).set("AndBible", "b", "2")
        assertEquals(2, asideFiles().size)
    }

    @Test fun anUnreadableFileIsAnErrorNotAnEmptyStore() {
        // EACCES is not corruption: treating it as empty would replace every stored credential with the next one.
        val backend = FileSecretBackend(file)
        backend.set("AndBible", "a", "1")
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("-w-------"))
        assertFailsWith<java.io.IOException> { backend.get("AndBible", "a") }
        assertFailsWith<java.io.IOException> { backend.set("AndBible", "b", "2") }
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"))
        assertEquals("1", backend.get("AndBible", "a"))
        assertTrue(asideFiles().isEmpty())
    }

    @Test fun aFolderThatCannotBeSearchedIsAnErrorNotAnAbsentFile() {
        FileSecretBackend(file).set("AndBible", "a", "1")
        Files.setPosixFilePermissions(file.parent, PosixFilePermissions.fromString("rw-------"))
        assertFailsWith<java.io.IOException> { FileSecretBackend(file).get("AndBible", "a") }
        Files.setPosixFilePermissions(file.parent, PosixFilePermissions.fromString("rwx------"))
    }

    @Test fun temporaryFilesLeftByAKilledWriteAreRemovedByTheNextWrite() {
        Files.createDirectories(file.parent)
        val stale = file.resolveSibling(FileSecretBackend.FILE_NAME + "123456.tmp").apply { writeText("x=leftover-secret\n") }
        FileSecretBackend(file).set("AndBible", "k", "v")
        assertFalse(Files.exists(stale))
    }

    @Test fun invalidUtf8IsTreatedAsCorrupt() {
        Files.createDirectories(file.parent)
        file.writeBytes(byteArrayOf('k'.code.toByte(), '='.code.toByte(), 0xC3.toByte(), 0x28))
        assertNull(FileSecretBackend(file).get("AndBible", "k"))
    }

    @Test fun concurrentWritersFromTwoInstancesLoseNothing() {
        // Two instances over one file (two graphs in one process) must not overwrite each other's entries.
        val first = FileSecretBackend(file)
        val second = FileSecretBackend(file)
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        try {
            repeat(40) { i ->
                pool.execute {
                    start.await()
                    (if (i % 2 == 0) first else second).set("AndBible", "k$i", "v$i")
                }
            }
            start.countDown()
        } finally {
            pool.shutdown()
            assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS))
        }
        val reopened = FileSecretBackend(file)
        repeat(40) { assertEquals("v$it", reopened.get("AndBible", "k$it")) }
    }

    @Test fun storeOverTheFileBackendPersistsSyncCredentialsAcrossRestarts() {
        val prefs = object : DeviceLocalPrefs {
            val map = HashMap<String, String>()
            override fun getString(key: String, default: String?) = map[key] ?: default
            override fun getBoolean(key: String, default: Boolean) = map[key]?.toBoolean() ?: default
            override fun setString(key: String, value: String) { map[key] = value }
            override fun setBoolean(key: String, value: Boolean) { map[key] = value.toString() }
            override fun remove(key: String) { map.remove(key) }
        }
        DesktopSecretStore.create(prefs) { FileSecretBackend(file) }.put("nextcloud_password", "pw")
        assertEquals("pw", DesktopSecretStore.create(prefs) { FileSecretBackend(file) }.get("nextcloud_password"))
        assertTrue("nextcloud_password" in file.readText())
        // The device id stays in the device-local prefs, never in the secrets file.
        DesktopSecretStore.create(prefs) { FileSecretBackend(file) }.put(DesktopSecretStore.DEVICE_ID_KEY, "dev-1")
        assertFalse(DesktopSecretStore.DEVICE_ID_KEY in file.readText())
    }
}
