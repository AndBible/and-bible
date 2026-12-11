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

import okio.FileSystem
import okio.Path
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** #4293: a module replacement that cannot be opened never costs the user the module they had. */
class ModuleFilePublishTest {
    private val fs = FileSystem.SYSTEM
    private val dir: Path = (FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "publish-${Random.nextLong().toULong()}")
        .also { fs.createDirectories(it) }
    private val target = dir / "m.SQLite3"

    @AfterTest
    fun cleanUp() = fs.deleteRecursively(dir, mustExist = false)

    private fun write(path: Path, text: String) = fs.write(path) { writeUtf8(text) }
    private fun read(path: Path) = fs.read(path) { readUtf8() }
    private fun names() = fs.list(dir).map { it.name }.sorted()
    private fun staged(text: String) = installingPath(target).also { write(it, text) }

    @Test
    fun acceptedReplacementIsKeptAndLeavesNothingBehind() {
        write(target, "old")
        var seen: String? = null
        assertTrue(publishModuleFile(staged("new"), target) { seen = read(it); true })
        assertEquals("new", seen, "register sees the new file at the target")
        assertEquals("new", read(target))
        assertEquals(listOf("m.SQLite3"), names())
    }

    @Test
    fun rejectedReplacementRestoresTheOldModule() {
        write(target, "old")
        assertFalse(publishModuleFile(staged("broken"), target) { false })
        assertEquals("old", read(target))
        assertEquals(listOf("m.SQLite3"), names())
    }

    @Test
    fun throwingRegisterRestoresTheOldModuleAndRethrows() {
        write(target, "old")
        assertFailsWith<IllegalStateException> { publishModuleFile(staged("broken"), target) { error("boom") } }
        assertEquals("old", read(target))
        assertEquals(listOf("m.SQLite3"), names())
    }

    @Test
    fun rejectedFirstInstallLeavesNoFile() {
        assertFalse(publishModuleFile(staged("broken"), target) { false })
        assertEquals(emptyList(), names())
    }

    @Test
    fun interruptedReplacementIsUndoneAtTheNextScan() {
        // Killed while registering: the unconfirmed new file is at the target, the old one beside it.
        write(target, "broken")
        write(dir / "m.SQLite3$REPLACED_SUFFIX", "old")
        write(installingPath(target), "half")
        write(dir / "other.SQLite3", "untouched")

        recoverInterruptedModulePublishes(dir)

        assertEquals("old", read(target))
        assertEquals("untouched", read(dir / "other.SQLite3"))
        assertEquals(listOf("m.SQLite3", "other.SQLite3"), names())
    }

    @Test
    fun replacedModuleWithoutTargetIsMovedBack() {
        write(dir / "m.SQLite3$REPLACED_SUFFIX", "old")
        recoverInterruptedModulePublishes(dir)
        assertEquals("old", read(target))
        assertEquals(listOf("m.SQLite3"), names())
    }

    @Test
    fun missingFolderIsIgnored() = recoverInterruptedModulePublishes(dir / "absent")
}
