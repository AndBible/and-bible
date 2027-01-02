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

/** The databases [names] (file names) could not be replaced, or not be put back. */
internal open class DatabaseFilesException(val names: List<String>, cause: IOException) :
    IOException("${names.joinToString()}: ${cause.message}", cause)

/**
 * Replaces database files of [dbDir] with restored ones so that a failure at any point, also the end of the process,
 * leaves the files as they were (#4421). Used by one restore, inside [DatabaseContainer.replacingDatabases]:
 *
 * 1. [prepare], then [stage] every new file. The live files are not touched.
 * 2. With the databases closed, [replace]: the live files are moved into [workDir] and the staged ones into their place.
 * 3. [commit] once every restored database has been opened (and so migrated), or [undo] (databases closed) after any
 *    failure.
 *
 * A database goes with everything bound to its content ([CONTENT_BOUND_SUFFIXES]), an unfinished cloud merge included
 * (#4443), and comes back with it.
 *
 * Only step 1 needs disk space; the rest are renames inside one file system (see [otherFileSystem] for the exception).
 * The state is on the disk, in [workDir]:
 *
 * - `staged/`: new files not in place yet;
 * - regular files: the live files moved aside;
 * - `pending/journal.json` ([Journal]): written before the first live file moves. While `pending` exists the old files are
 *   the valid ones, and [recoverInterruptedReplacement] (every [DatabaseContainer.create]) puts them back;
 * - `finished/`: `pending` renamed, by [commit] or at the end of an undo. Everything else here is garbage, except the copy
 *   from before an unfinished cloud merge: it may be the only place with the user's newest data, so it is set aside in
 *   [dbDir] first ([keepMergeCopies], #4480).
 *
 * An undo that fails keeps everything and throws: [DatabaseContainer.create] then reports the databases as damaged ones,
 * so that the user gets the recovery screen. From there a reset ([setStuckReplacementAside]) or a new restore ([prepare])
 * gives the undo up and keeps [workDir] under another name.
 *
 * [fs], [move] and [copy] are test seams; [move] is every rename that takes a file or the commit to its final place.
 */
internal class DatabaseFileReplacement(
    private val dbDir: Path,
    private val fs: FileSystem = FileSystem.SYSTEM,
    private val move: (Path, Path) -> Unit = { from, to -> fs.atomicMove(from, to) },
    private val copy: (Path, Path) -> Unit = { from, to -> fs.copy(from, to) },
) {
    /**
     * @property files names of the files the restore may create or replace; null: every file of the directory.
     * @property originals names of those that existed before it.
     */
    @Serializable
    private class Journal(val files: List<String>?, val originals: List<String>)

    private val workDir = workDirOf(dbDir)
    private val stagedDir = workDir / "staged"
    private val pending = workDir / "pending"
    private val finished = workDir / "finished"

    /** Where [prepare] put the work folder of an earlier replacement that could not be undone. */
    private var stuckAside: Path? = null

    /**
     * Clears what an earlier replacement left behind. One that cannot be undone is set aside and kept: the user has
     * chosen to restore instead. Throws, with nothing changed, when that is not possible.
     */
    fun prepare() {
        val stuck = try {
            recover()
            false
        } catch (e: IOException) {
            Log.e(TAG, "An interrupted restore cannot be undone; a new one takes its place", e)
            true
        }
        if (fs.exists(workDir)) {
            // Stuck, or not a state this class leaves behind: it may be the user's only copy of something.
            val aside = workDir.parent!! / "${workDir.name}-${Clock.System.now().toEpochMilliseconds()}"
            Log.w(TAG, "The files in $workDir are kept in $aside")
            fs.atomicMove(workDir, aside)
            if (stuck) stuckAside = aside
        }
        active.value = dbDir
        fs.createDirectories(stagedDir)
    }

    /**
     * Makes [source] the new content of the database [name]. It is moved when it can be ([consume]; no disk space
     * needed), otherwise copied. On return the new file is whole and on the disk.
     */
    fun stage(source: Path, name: String, consume: Boolean) {
        val target = stagedDir / name
        val moved = consume && try { move(source, target); true } catch (_: IOException) { false }
        if (!moved) copyWhole(fs, source, target, copy)
        flushToDisk(fs, target)
    }

    /**
     * Puts the staged files in place of the live ones; [wholeDirectory]: every other file of [dbDir] goes too.
     * A database's siblings go aside before it: beside one that is aside, a sibling can only be a new one ([putBack]).
     */
    fun replace(wholeDirectory: Boolean = false) {
        fs.createDirectories(dbDir)
        otherFileSystem // found out before anything changes
        val staged = regularFilesOf(stagedDir)
        val files = if (wholeDirectory) null else staged.flatMap { f -> withSiblings(f.name) }
        val live = liveFiles(files).sortedBy { !isSibling(it.name) }
        val preparing = workDir / "preparing"
        fs.createDirectories(preparing)
        fs.write(preparing / JOURNAL) { writeUtf8(Json.encodeToString(Journal.serializer(), Journal(files, live.map { it.name }))) }
        flushToDisk(fs, preparing / JOURNAL)
        fs.atomicMove(preparing, pending)
        for (f in live) naming(f.name) { transfer(f, workDir / f.name) }
        for (f in staged) naming(f.name) { transfer(f, dbDir / f.name) }
    }

    /** The new files stay. Throws when that cannot be recorded ([undo] it then); a failure to clean up is only logged. */
    fun commit() {
        if (fs.exists(pending)) finish()
        active.value = null
        deleteFinished()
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
            // The data is again as it was before this restore, which is: waiting for the recovery screen.
            stuckAside?.let { if (!fs.exists(workDir)) fs.atomicMove(it, workDir) }
        } finally {
            active.value = null
        }
    }

    /**
     * Every file is tried, so that one that fails costs no other. Main files go back before their siblings: a live
     * sibling of a database that is still aside is then always a new one, also when an undo was cut off.
     */
    private fun putBack() {
        val aside = regularFilesOf(workDir)
        val asideNames = aside.mapTo(HashSet()) { it.name }
        val journal = readJournal() ?: Journal(asideNames.flatMap(::withSiblings), emptyList())
        val failed = LinkedHashMap<String, IOException>()
        fun attempt(name: String, action: () -> Unit) {
            try { action() } catch (e: IOException) {
                Log.e(TAG, "Could not put $name back", e)
                failed.getOrPut(databaseOf(name)) { e }
            }
        }
        // An original that is not aside was never moved, or is already back.
        for (f in liveFiles(journal.files)) if (f.name !in journal.originals || f.name in asideNames) attempt(f.name) { fs.delete(f) }
        for (f in aside.sortedBy { isSibling(it.name) }) {
            // SQLite could replay a new journal that could not be deleted into the old database.
            if (databaseOf(f.name) !in failed) attempt(f.name) { transfer(f, dbDir / f.name) }
        }
        for (name in journal.originals) {
            if (databaseOf(name) in failed || fs.exists(dbDir / name)) continue
            if (name in USER_DATA_DB_FILENAMES) failed[name] = IOException("the file is missing")
            else Log.w(TAG, "$name is missing after the undo; the databases can do without it")
        }
        if (failed.isNotEmpty()) throw DatabaseFilesException(failed.keys.toList(), failed.values.first())
        finish()
    }

    /** Null when it is torn. A power loss may do that; a failed read is something else, and propagates. */
    private fun readJournal(): Journal? = try {
        Json.decodeFromString(Journal.serializer(), fs.read(pending / JOURNAL) { readUtf8() })
    } catch (e: SerializationException) {
        Log.e(TAG, "Unreadable restore journal", e)
        null
    }

    /**
     * Ends the replacement, or the undo, in one rename. The mark is for a power loss that takes the rename back: were
     * `pending` believed after the databases are in use again, files made since would be deleted.
     */
    private fun finish() {
        move(pending, finished)
        try {
            fs.openReadWrite(finished / JOURNAL, mustExist = true).use {
                it.write(0, FINISHED_MARK.encodeToByteArray(), 0, FINISHED_MARK.length)
                it.flush()
            }
        } catch (e: IOException) {
            Log.w(TAG, "Could not mark the restore as finished", e)
        }
    }

    private fun isMarkedFinished(): Boolean = fs.metadataOrNull(pending / JOURNAL)?.isRegularFile == true &&
        fs.read(pending / JOURNAL) { request(1) && readUtf8(1) == FINISHED_MARK }

    /** See [recoverInterruptedReplacement]. */
    fun recover() {
        if (!fs.exists(workDir)) return
        if (fs.exists(pending) && isMarkedFinished()) fs.atomicMove(pending, finished)
        if (fs.exists(pending)) {
            Log.w(TAG, "A restore was interrupted; putting the earlier databases back")
            putBack()
            deleteWorkDir()
        } else if (fs.exists(finished)) {
            deleteFinished()
        } else if (regularFilesOf(workDir).isEmpty()) {
            deleteWorkDir()
        }
    }

    /** Deletes what a finished replacement left, once [keepMergeCopies] has taken its part; the next start tries again. */
    private fun deleteFinished() {
        try {
            keepMergeCopies()
        } catch (e: IOException) {
            Log.e(TAG, "The data from before a cloud merge stays in $workDir", e)
            return
        }
        deleteWorkDir()
    }

    /**
     * Sets the copies from before a merge aside ([MERGE_KEPT_INFIX]: the next opening of the databases makes them automatic
     * backups and tells the user), and returns what the recovery of an earlier merge had set aside when the whole
     * directory was replaced. A note on a merge that the user has not seen yet comes back without what is no longer true
     * ([MergeNote.afterReplacement]). Does nothing after an undo, which has put them all back.
     */
    private fun keepMergeCopies() {
        val files = regularFilesOf(workDir)
        val merges = InterruptedMergeRecovery(dbDir, { "" }, fs)
        for (f in files) if (MERGE_KEPT_INFIX in f.name) transfer(f, dbDir / f.name)
        // The restore turns the sync off itself.
        for (f in files) if (f.name.endsWith(MERGE_NOTE_SUFFIX)) {
            merges.readNote(f)?.copy(syncOff = true)?.afterReplacement()?.let { merges.writeNote(f.name.removeSuffix(MERGE_NOTE_SUFFIX), it) }
            fs.delete(f)
        }
        for (f in files) if (f.name.endsWith(MERGE_ORIGINAL_SUFFIX)) {
            val name = f.name.removeSuffix(MERGE_ORIGINAL_SUFFIX)
            val kept = InterruptedMergeRecovery.keptName(fs, dbDir, name)
            merges.writeKeptNote(name, kept, syncOff = true)
            val journal = workDir / (f.name + "-journal")
            if (fs.exists(journal)) transfer(journal, dbDir / "$kept-journal")
            transfer(f, dbDir / kept)
        }
    }

    /**
     * Whether [workDir] is on another file system than [dbDir] (`databases` is a symbolic link or a mount, which a
     * desktop user can make): nothing can be renamed between them then, and [transfer] copies.
     */
    private val otherFileSystem: Boolean by lazy(LazyThreadSafetyMode.NONE) {
        val probe = workDir / "probe" / "probe"
        val target = dbDir / "probe$INCOMING_SUFFIX"
        fs.createDirectories(probe.parent!!)
        fs.write(probe) { }
        try {
            move(probe, target)
            fs.delete(target)
            false
        } catch (e: IOException) {
            Log.w(TAG, "Copying instead of renaming between $workDir and $dbDir", e)
            true
        }
    }

    /** Moves [from] to [to]. A copy appears under its final name only when it is whole, and only then [from] goes. */
    private fun transfer(from: Path, to: Path) {
        if (!otherFileSystem) return move(from, to)
        val part = if (to.parent == dbDir) "$to$INCOMING_SUFFIX".toPath() else workDir / "partial" / to.name
        fs.createDirectories(part.parent!!)
        copyWhole(fs, from, part) { a, b -> fs.copy(a, b) }
        flushToDisk(fs, part)
        fs.atomicMove(part, to)
        fs.delete(from)
    }

    private inline fun naming(name: String, action: () -> Unit) =
        try { action() } catch (e: IOException) { throw DatabaseFilesException(listOf(databaseOf(name)), e) }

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

        /** Written over the first character of the journal, which is a `{` until then. */
        private const val FINISHED_MARK = "F"

        /** The directory this process is replacing the files of: a container opened to check them must not undo that. */
        private val active = atomic<Path?>(null)

        /** The note too: it tells about the replaced data, and an undo needs it back. */
        private val MOVED_SUFFIXES = CONTENT_BOUND_SUFFIXES + MERGE_NOTE_SUFFIX
        private fun withSiblings(name: String) = listOf(name) + MOVED_SUFFIXES.map { name + it }
        private fun isSibling(name: String) = MOVED_SUFFIXES.any { name.endsWith(it) }
        private fun databaseOf(name: String) = MOVED_SUFFIXES.fold(name) { n, suffix -> n.removeSuffix(suffix) }

        /** A sibling of [dbDir]: `Context.databaseList()` lists subdirectories too, and a rename needs the same file system. */
        internal fun workDirOf(dbDir: Path): Path = dbDir.parent!! / "${dbDir.name}-restore-rollback"

        /**
         * Puts back the databases of [dbDir] that a restore had moved aside when the process ended (or an [undo] that
         * failed), and deletes what a finished one left. Call it before any database is opened, backed up or reset.
         * Throws when the user's databases cannot be put back ([DatabaseFilesException] when it is known which):
         * opening then would create empty ones in their place.
         */
        fun recoverInterruptedReplacement(dbDir: Path) {
            if (active.value != dbDir) DatabaseFileReplacement(dbDir).recover()
        }

        /**
         * The user's reset of data that includes a replacement which cannot be undone: its files are moved to [target]
         * and kept, and the databases open with what is in [dbDir]. False when there is no such replacement (any more).
         * Throws when the files cannot be moved.
         */
        fun setStuckReplacementAside(dbDir: Path, target: (Path) -> Path): Boolean {
            if (active.value == dbDir) return false
            val replacement = DatabaseFileReplacement(dbDir)
            try {
                replacement.recover()
                return false
            } catch (e: IOException) {
                val aside = target(replacement.workDir)
                Log.w(TAG, "The user gave up an interrupted restore; its files are kept in $aside", e)
                FileSystem.SYSTEM.atomicMove(replacement.workDir, aside)
                return true
            }
        }

        /** Deletes the partial copies ([replaceDatabaseFile]) that the end of the process left in [dbDir]. */
        fun deletePartialCopies(dbDir: Path) {
            if (active.value == dbDir) return
            for (f in FileSystem.SYSTEM.listOrNull(dbDir).orEmpty()) if (f.name.endsWith(INCOMING_SUFFIX)) {
                try { FileSystem.SYSTEM.delete(f) } catch (e: IOException) { Log.w(TAG, "Could not delete $f", e) }
            }
        }

        /** Test support: what the end of the process does to the state in memory. */
        internal fun forgetActiveForTest() { active.value = null }
    }
}

/** A copy in the database directory that is not whole yet. */
private const val INCOMING_SUFFIX = ".incoming"

/** Copies [source] to [target]; a copy that fails or is short is deleted and throws. */
private fun copyWhole(fs: FileSystem, source: Path, target: Path, copy: (Path, Path) -> Unit) {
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
internal fun flushToDisk(fs: FileSystem, file: Path) = fs.openReadWrite(file, mustExist = true).use { it.flush() }

/**
 * Moves [source] over [target], or, on another file system, copies it next to [target] first. [target] has its old
 * content until the new one is whole (#4421). The caller has closed the database. [fs] is a test seam.
 */
internal fun replaceDatabaseFile(source: Path, target: Path, fs: FileSystem = FileSystem.SYSTEM) {
    flushToDisk(fs, source)
    try {
        fs.atomicMove(source, target)
        return
    } catch (e: IOException) {
        Log.i(TAG, "Copying ${source.name}, it cannot be moved: ${e.message}")
    }
    val incoming = "$target$INCOMING_SUFFIX".toPath()
    copyWhole(fs, source, incoming) { from, to -> fs.copy(from, to) }
    try {
        flushToDisk(fs, incoming)
        fs.atomicMove(incoming, target)
    } catch (e: Throwable) {
        try { fs.delete(incoming, mustExist = false) } catch (_: IOException) { }
        throw e
    }
}
