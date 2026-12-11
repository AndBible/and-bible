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
package net.bible.service.sword

import okio.Buffer
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.Sink
import okio.fakefilesystem.FakeFileSystem
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Stands for the process being killed: nothing in the publish code may catch it. */
private class Killed : Error("killed")

/**
 * A [FakeFileSystem] with injectable faults: refused renames and deletes, and sinks that fail after a few bytes, so a
 * failure or a kill can land in the middle of a copy.
 */
private class FaultyFileSystem(val fake: FakeFileSystem = FakeFileSystem()) : ForwardingFileSystem(fake) {
    var failMove: (Path, Path) -> Boolean = { _, _ -> false }
    var failDelete: (Path) -> Boolean = { false }
    /** A non-null result is thrown by a sink to that path once it has written [sinkLimit] bytes. */
    var sinkFault: (Path) -> Throwable? = { null }
    var sinkLimit = 3L
    /** The process is "killed" ([Killed]) at this file-changing call (counted from 1 in [changes]); 0 never. */
    var killAt = 0
    var changes = 0

    private fun change() {
        if (++changes == killAt) throw Killed()
    }

    override fun atomicMove(source: Path, target: Path) {
        change()
        if (failMove(source, target)) throw IOException("injected: cannot move $source to $target")
        super.atomicMove(source, target)
    }

    override fun delete(path: Path, mustExist: Boolean) {
        change()
        if (failDelete(path)) throw IOException("injected: cannot delete $path")
        super.delete(path, mustExist)
    }

    override fun sink(file: Path, mustCreate: Boolean): Sink {
        change()
        val sink = super.sink(file, mustCreate)
        val fault = sinkFault(file) ?: return sink
        // okio's ForwardingSink is JVM-only.
        return object : Sink by sink {
            var written = 0L
            override fun write(source: Buffer, byteCount: Long) {
                val n = minOf(byteCount, sinkLimit - written)
                if (n > 0) sink.write(source, n)
                written += n
                if (n < byteCount) {
                    sink.flush()
                    throw fault
                }
            }
        }
    }
}

/** #4293: a module replacement that cannot be opened, or that fails or is killed half-way, never costs the user the module they had. */
class ModuleFilePublishTest {
    private val fs = FaultyFileSystem()
    private val dir: Path = "/modules/mybible".toPath().also { fs.createDirectories(it) }
    private val target = dir / "m.SQLite3"
    private val replaced = dir / "m.SQLite3$REPLACED_SUFFIX"

    @AfterTest
    fun noOpenFiles() = fs.fake.checkNoOpenFiles()

    private fun write(path: Path, text: String) = fs.fake.write(path) { writeUtf8(text) }
    private fun read(path: Path) = fs.fake.read(path) { readUtf8() }
    private fun names() = fs.fake.list(dir).map { it.name }.sorted()
    private fun staged(text: String) = installingPath(target).also { write(it, text) }
    private fun publish(newFile: Path, release: (Path) -> Unit = {}, register: (Path) -> Boolean) =
        publishModuleFile(newFile, target, fs, release, register)
    private fun recover() = recoverInterruptedModulePublishes(dir, fs)
    private fun isInstalling(p: Path) = p.name.endsWith(INSTALLING_SUFFIX)

    @Test
    fun acceptedReplacementIsKeptAndLeavesNothingBehind() {
        write(target, "old module")
        var seen: String? = null
        assertTrue(publish(staged("new module")) { seen = read(it); true })
        assertEquals("new module", seen, "register sees the new file at the target")
        assertEquals("new module", read(target))
        assertEquals(listOf("m.SQLite3"), names())
    }

    @Test
    fun rejectedReplacementRestoresTheOldModule() {
        write(target, "old module")
        assertFalse(publish(staged("broken")) { false })
        assertEquals("old module", read(target))
        assertEquals(listOf("m.SQLite3"), names())
    }

    @Test
    fun throwingRegisterRestoresTheOldModuleAndRethrows() {
        write(target, "old module")
        assertFailsWith<IllegalStateException> { publish(staged("broken")) { error("boom") } }
        assertEquals("old module", read(target))
        assertEquals(listOf("m.SQLite3"), names())
    }

    @Test
    fun rejectedFirstInstallLeavesNoFile() {
        assertFalse(publish(staged("broken")) { false })
        assertEquals(emptyList(), names())
    }

    @Test
    fun failedCopyAsideLeavesTheTargetUntouched() {
        // A platform where the module cannot be renamed aside, and the disk fills up while it is copied aside.
        write(target, "old module")
        fs.failMove = { from, _ -> from == target }
        fs.sinkFault = { if (isInstalling(it)) null else IOException("disk full") }
        assertFailsWith<IOException> { publish(staged("new module")) { true } }
        assertEquals("old module", read(target))
        assertEquals(listOf("m.SQLite3"), names())
    }

    @Test
    fun copyAsideKilledHalfWayIsHarmlessAtTheNextScan() {
        write(target, "old module")
        fs.failMove = { from, _ -> from == target }
        fs.sinkFault = { if (isInstalling(it)) null else Killed() }
        assertFailsWith<Killed> { publish(staged("new module")) { true } }
        fs.failMove = { _, _ -> false }
        fs.sinkFault = { null }

        recover()

        assertEquals("old module", read(target), "a partial copy of the old module never replaces the intact one")
        assertEquals(listOf("m.SQLite3"), names())
    }

    @Test
    fun confirmedReplacementSurvivesAFailedCleanup() {
        write(target, "old module")
        fs.failDelete = { !isInstalling(it) && it != target }
        assertTrue(publish(staged("new module")) { true })
        fs.failDelete = { false }

        recover()

        assertEquals("new module", read(target), "the next scan keeps the confirmed new module")
        assertEquals(listOf("m.SQLite3"), names())
    }

    @Test
    fun confirmedReplacementSurvivesWhenItsOldCopyCanBeNeitherRenamedNorDeleted() {
        write(target, "old module")
        write(dir / "m.SQLite3-wal", "old wal")
        fs.failMove = { from, _ -> from.name.endsWith(REPLACED_SUFFIX) }
        fs.failDelete = { it.name.endsWith(REPLACED_SUFFIX) }
        assertTrue(publish(staged("new module")) { true })
        fs.failMove = { _, _ -> false }
        fs.failDelete = { false }

        recover()

        assertEquals("new module", read(target), "the next scan keeps the confirmed new module")
        assertEquals(listOf("m.SQLite3"), names(), "and never puts the old WAL beside it")
    }

    @Test
    fun staleSidecarsAreRemovedBeforeAFirstInstall() {
        write(dir / "m.SQLite3-wal", "wal of a module deleted earlier")
        assertTrue(publish(staged("new module")) { assertFalse(fs.exists(dir / "m.SQLite3-wal")); true })
        assertEquals(listOf("m.SQLite3"), names())
    }

    /**
     * Kills the publish at every file-changing call in turn, accepted or rejected, renaming or copying aside: after the
     * next startup's recovery the folder holds exactly the old module (with its WAL) or exactly the new one.
     */
    @Test
    fun killAtAnyStepLeavesTheOldOrTheNewModule() {
        val old = mapOf("m.SQLite3" to "old module", "m.SQLite3-wal" to "old wal", "m.SQLite3-shm" to "old shm")
        val new = mapOf("m.SQLite3" to "new module")
        for (copyAside in listOf(false, true)) for (accept in listOf(true, false)) {
            var step = 1
            while (true) {
                val label = "copyAside=$copyAside accept=$accept kill at $step"
                fs.fake.list(dir).forEach { fs.fake.delete(it) }
                old.forEach { (name, text) -> write(dir / name, text) }
                val newFile = staged("new module")
                fs.changes = 0
                fs.killAt = step
                fs.failMove = { from, _ -> copyAside && !isInstalling(from) && !from.name.contains(".andbible-") }
                val killed = try {
                    publish(newFile) { accept }
                    false
                } catch (_: Killed) {
                    true
                }
                fs.killAt = 0
                fs.failMove = { _, _ -> false }
                recover()
                val state = fs.fake.list(dir).associate { it.name to read(it) }
                if (!killed) {
                    assertEquals(if (accept) new else old, state, label)
                    break
                }
                assertTrue(state == old || state == new, "$label: $state")
                step++
            }
        }
    }

    @Test
    fun leftoverOldModuleIsNotOverwrittenByTheNextInstall() {
        // A failed restore left the good old module beside an unconfirmed broken one.
        write(target, "broken earlier install")
        write(replaced, "old module")
        assertFalse(publish(staged("broken again")) { false })
        assertEquals("old module", read(target))
        assertEquals(listOf("m.SQLite3"), names())
    }

    @Test
    fun leftoverOldModuleIsDroppedOnlyWhenTheNextInstallIsConfirmed() {
        write(target, "broken earlier install")
        write(replaced, "old module")
        assertTrue(publish(staged("new module")) { true })
        assertEquals("new module", read(target))
        assertEquals(listOf("m.SQLite3"), names())
    }

    @Test
    fun sidecarsOfTheOldModuleNeverReachTheNewOne() {
        write(target, "old module")
        write(dir / "m.SQLite3-wal", "old wal")
        write(dir / "m.SQLite3-shm", "old shm")
        assertTrue(publish(staged("new module")) { assertFalse(fs.exists(dir / "m.SQLite3-wal")); true })
        assertEquals("new module", read(target))
        assertEquals(listOf("m.SQLite3"), names())
    }

    @Test
    fun sidecarsComeBackWithARestoredModule() {
        write(target, "old module")
        write(dir / "m.SQLite3-wal", "old wal")
        assertFalse(publish(staged("broken")) { write(dir / "m.SQLite3-wal", "new wal"); false })
        assertEquals("old module", read(target))
        assertEquals("old wal", read(dir / "m.SQLite3-wal"))
        assertEquals(listOf("m.SQLite3", "m.SQLite3-wal"), names())
    }

    @Test
    fun openOldModuleIsReleasedBeforeItIsReplaced() {
        // Windows: a registered module's file is open and can be neither renamed nor deleted.
        fs.fake.emulateWindows()
        write(target, "old module")
        val connection = fs.fake.source(target)
        var released = 0
        assertTrue(publish(staged("new module"), release = { connection.close(); released++ }) { true })
        assertEquals(1, released)
        assertEquals("new module", read(target))
        assertEquals(listOf("m.SQLite3"), names())
    }

    @Test
    fun releasedOldModuleIsRegisteredAgainWhenTheNewOneIsRejected() {
        fs.fake.emulateWindows()
        write(target, "old module")
        val connection = fs.fake.source(target)
        val registered = mutableListOf<String>()
        assertFalse(publish(staged("broken"), release = { connection.close() }) { registered += read(it); registered.size > 1 })
        assertEquals(listOf("broken", "old module"), registered)
        assertEquals("old module", read(target))
        assertEquals(listOf("m.SQLite3"), names())
    }

    @Test
    fun failedInPlaceCopyOfAFirstInstallLeavesNoPartialModule() {
        fs.failMove = { from, _ -> isInstalling(from) }
        fs.sinkFault = { if (it == target) IOException("disk full") else null }
        assertFailsWith<IOException> { publish(staged("new module")) { true } }
        assertEquals(emptyList(), names())
    }

    @Test
    fun interruptedReplacementIsUndoneAtTheNextScan() {
        // Killed while registering: the unconfirmed new file (and its WAL) at the target, the old one beside it.
        write(target, "broken")
        write(dir / "m.SQLite3-wal", "wal of broken")
        write(replaced, "old module")
        write(installingPath(target), "half")
        write(dir / "other.SQLite3", "untouched")

        recover()

        assertEquals("old module", read(target))
        assertEquals("untouched", read(dir / "other.SQLite3"))
        assertEquals(listOf("m.SQLite3", "other.SQLite3"), names())
    }

    @Test
    fun replacedModuleWithoutTargetIsMovedBack() {
        write(replaced, "old module")
        recover()
        assertEquals("old module", read(target))
        assertEquals(listOf("m.SQLite3"), names())
    }

    @Test
    fun missingFolderIsIgnored() = recover().also { recoverInterruptedModulePublishes(dir / "absent", fs) }

    @Test
    fun realFileSystemReplacementWorks() {
        val sys = FileSystem.SYSTEM
        val realDir = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "publish-${kotlin.random.Random.nextLong().toULong()}"
        sys.createDirectories(realDir)
        try {
            val realTarget = realDir / "m.SQLite3"
            sys.write(realTarget) { writeUtf8("old module") }
            val newFile = installingPath(realTarget).also { sys.write(it) { writeUtf8("new module") } }
            assertTrue(publishModuleFile(newFile, realTarget) { true })
            assertEquals("new module", sys.read(realTarget) { readUtf8() })
            assertEquals(listOf("m.SQLite3"), sys.list(realDir).map { it.name })
        } finally {
            sys.deleteRecursively(realDir, mustExist = false)
        }
    }
}
