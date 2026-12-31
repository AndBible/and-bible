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

import kotlinx.atomicfu.atomic
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import net.bible.sharedcore.log.Log
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.use
import kotlin.time.Clock

private const val TAG = "DbFileReplacement"

/**
 * Replaces database files of [dbDir] with restored ones so that a failure at any point, also the end of the process,
 * leaves the files as they were (#4421). Used by one restore, inside [DatabaseContainer.replacingDatabases]:
 *
 * 1. [prepare], then [stage] every new file. The live files are not touched.
 * 2. With the databases closed, [replace]: the live files are moved into [workDir] and the staged ones into their place.
 * 3. [commit] once the restored databases have been opened, or [undo] (databases closed) after any failure.
 *
 * Only step 1 needs disk space; the rest are renames inside one file system. The state is on the disk, in [workDir]:
 *
 * - `staged/`: new files not in place yet;
 * - regular files: the live files moved aside;
 * - `pending/journal.json` ([Journal]): written before the first live file moves. While `pending` exists the old files are
 *   the valid ones, and [recoverInterruptedReplacement] (every [DatabaseContainer.create]) puts them back;
 * - `finished/`: `pending` renamed, by [commit] or at the end of an undo. Everything else here is garbage.
 *
 * [move] and [copy] are the callers' test seams.
 */
internal class DatabaseFileReplacement(
    private val dbDir: Path,
    private val move: (Path, Path) -> Unit = { from, to -> FileSystem.SYSTEM.atomicMove(from, to) },
    private val copy: (Path, Path) -> Unit = { from, to -> FileSystem.SYSTEM.copy(from, to) },
) {
    /**
     * @property files names of the files the restore may create or replace; null: every file of the directory.
     * @property originals names of those that existed before it.
     */
    @Serializable
    private class Journal(val files: List<String>?, val originals: List<String>)

    private val fs = FileSystem.SYSTEM
    private val workDir = workDirOf(dbDir)
    private val stagedDir = workDir / "staged"
    private val pending = workDir / "pending"
    private val finished = workDir / "finished"

    /** Clears what an earlier replacement left behind. Throws, with nothing changed, when that is not possible. */
    fun prepare() {
        recover()
        if (fs.exists(workDir)) {
            // Not a state this class leaves behind: it may be the user's only copy of something.
            val aside = workDir.parent!! / "${workDir.name}-${Clock.System.now().toEpochMilliseconds()}"
            Log.w(TAG, "Unknown files in $workDir; kept in $aside")
            fs.atomicMove(workDir, aside)
        }
        fs.createDirectories(stagedDir)
        active.value = dbDir
    }

    /**
     * Makes [source] the new content of the database [name]. It is moved when it can be ([consume]; no disk space
     * needed), otherwise copied. On return the new file is whole and on the disk.
     */
    fun stage(source: Path, name: String, consume: Boolean) {
        val target = stagedDir / name
        val moved = consume && try { move(source, target); true } catch (_: IOException) { false }
        if (!moved) copyWhole(source, target, copy)
        flushToDisk(target)
    }

    /** Puts the staged files in place of the live ones; [wholeDirectory]: every other file of [dbDir] goes too. */
    fun replace(wholeDirectory: Boolean = false) {
        fs.createDirectories(dbDir)
        val staged = regularFilesOf(stagedDir)
        val files = if (wholeDirectory) null else staged.flatMap { f -> (listOf("") + SIBLING_SUFFIXES).map { f.name + it } }
        val live = liveFiles(files)
        val preparing = workDir / "preparing"
        fs.createDirectories(preparing)
        fs.write(preparing / JOURNAL) { writeUtf8(Json.encodeToString(Journal.serializer(), Journal(files, live.map { it.name }))) }
        flushToDisk(preparing / JOURNAL)
        fs.atomicMove(preparing, pending)
        for (f in live) move(f, workDir / f.name)
        for (f in staged) move(f, dbDir / f.name)
    }

    /** The new files stay. A failure to clean up is only logged: the next start does it. */
    fun commit() {
        if (fs.exists(pending)) fs.atomicMove(pending, finished)
        active.value = null
        deleteWorkDir()
    }

    /**
     * Puts the old files back, whatever [replace] had done. Throws when that fails; the old files are then kept in
     * [workDir] and the next [DatabaseContainer.create] tries again. Does nothing when [prepare] failed.
     */
    fun undo() {
        if (active.value != dbDir) return
        try {
            if (fs.exists(pending)) putBack()
            deleteWorkDir()
        } finally {
            active.value = null
        }
    }

    private fun putBack() {
        val journal = try {
            Json.decodeFromString(Journal.serializer(), fs.read(pending / JOURNAL) { readUtf8() })
        } catch (e: SerializationException) {
            // A power loss may tear it (a failed read is not that, and propagates). The files moved aside are still the right ones; only delete nothing.
            Log.e(TAG, "Unreadable restore journal", e)
            Journal(emptyList(), emptyList())
        }
        val aside = regularFilesOf(workDir)
        val asideNames = aside.mapTo(HashSet()) { it.name }
        // An original that is not aside was never moved, or is already back.
        for (f in liveFiles(journal.files)) if (f.name !in journal.originals || f.name in asideNames) fs.delete(f)
        for (f in aside) move(f, dbDir / f.name)
        val missing = journal.originals.filterNot { fs.exists(dbDir / it) }
        if (missing.isNotEmpty()) throw IOException("Not put back: $missing")
        // Must succeed: were `pending` seen again after the databases are in use, files made since would be deleted.
        fs.atomicMove(pending, finished)
    }

    /** See [recoverInterruptedReplacement]. */
    fun recover() {
        if (!fs.exists(workDir)) return
        if (fs.exists(pending)) {
            Log.w(TAG, "A restore was interrupted; putting the earlier databases back")
            putBack()
            deleteWorkDir()
        } else if (fs.exists(finished) || regularFilesOf(workDir).isEmpty()) {
            deleteWorkDir()
        }
    }

    private fun liveFiles(names: List<String>?): List<Path> =
        regularFilesOf(dbDir).filter { names == null || it.name in names }

    /** Throws when [dir] cannot be listed: taken as empty, the user's files in it would be overwritten or deleted. */
    private fun regularFilesOf(dir: Path): List<Path> =
        fs.list(dir).filter { fs.metadataOrNull(it)?.isRegularFile == true }

    /** `finished` goes last, so that an interrupted delete still tells what the rest is. */
    private fun deleteWorkDir() {
        try {
            for (f in fs.listOrNull(workDir).orEmpty()) if (f != finished) fs.deleteRecursively(f)
            fs.deleteRecursively(workDir, mustExist = false)
        } catch (e: IOException) {
            Log.w(TAG, "Could not delete $workDir", e)
        }
    }

    companion object {
        private const val JOURNAL = "journal.json"

        /** The directory this process is replacing the files of: a container opened to check them must not undo that. */
        private val active = atomic<Path?>(null)

        /** A sibling of [dbDir]: `Context.databaseList()` lists subdirectories too, and a rename needs the same file system. */
        internal fun workDirOf(dbDir: Path): Path = dbDir.parent!! / "${dbDir.name}-restore-rollback"

        /**
         * Puts back the databases of [dbDir] that a restore had moved aside when the process ended (or an [undo] that
         * failed), and deletes what a finished one left. Call it before any database is opened. Throws when the user's
         * databases cannot be put back: opening then would create empty ones in their place.
         */
        fun recoverInterruptedReplacement(dbDir: Path) {
            if (active.value != dbDir) DatabaseFileReplacement(dbDir).recover()
        }

        /** Test support: what the end of the process does to the state in memory. */
        internal fun forgetActiveForTest() { active.value = null }
    }
}

/** Copies [source] to [target]; a copy that fails or is short is deleted and throws. */
private fun copyWhole(source: Path, target: Path, copy: (Path, Path) -> Unit) {
    val fs = FileSystem.SYSTEM
    try {
        copy(source, target)
        val expected = fs.metadata(source).size
        val actual = fs.metadata(target).size
        if (actual != expected) throw IOException("Incomplete copy of ${source.name}: $actual of $expected bytes")
    } catch (e: Throwable) {
        try { fs.delete(target, mustExist = false) } catch (_: IOException) { }
        throw e
    }
}

/** Without this a full disk or a power loss could still cost the content after the rename (iOS: hands it to the system). */
private fun flushToDisk(file: Path) = FileSystem.SYSTEM.openReadWrite(file, mustExist = true).use { it.flush() }

/**
 * Moves [source] over [target], or, on another file system, copies it next to [target] first. [target] has its old
 * content until the new one is whole (#4421). The caller has closed the database.
 */
internal fun replaceDatabaseFile(source: Path, target: Path) {
    val fs = FileSystem.SYSTEM
    flushToDisk(source)
    try {
        fs.atomicMove(source, target)
        return
    } catch (e: IOException) {
        Log.i(TAG, "Copying ${source.name}, it cannot be moved: ${e.message}")
    }
    val incoming = "$target.incoming".toPath()
    copyWhole(source, incoming) { from, to -> fs.copy(from, to) }
    try {
        flushToDisk(incoming)
        fs.atomicMove(incoming, target)
    } catch (e: Throwable) {
        try { fs.delete(incoming, mustExist = false) } catch (_: IOException) { }
        throw e
    }
}
