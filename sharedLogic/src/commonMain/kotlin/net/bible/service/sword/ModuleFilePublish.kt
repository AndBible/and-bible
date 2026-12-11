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

import net.bible.sharedcore.log.Log
import net.bible.sharedlogic.sync.withMonitor
import okio.FileSystem
import okio.IOException
import okio.Path
import org.crosswire.jsword.book.install.InstallException

private const val TAG = "ModuleFilePublish"

/** A new module was copied into place but cannot be opened (#4293); the user sees [moduleName] in the error. */
class ModuleOpenFailedException(val moduleName: String, cause: Throwable? = null) :
    InstallException("Cannot open module $moduleName", cause)

/** Suffix of a new module file while it is being written next to its target; no module scan matches it. */
internal const val INSTALLING_SUFFIX = ".andbible-installing"
/** Suffix of an incomplete copy of a module file being saved aside; recovery only ever deletes it. */
internal const val SAVING_SUFFIX = ".andbible-saving"
/**
 * Suffix of the complete saved old module file (or one of its SQLite sidecars) while its replacement is unconfirmed;
 * recovery puts it back.
 */
internal const val REPLACED_SUFFIX = ".andbible-replaced"
/** Suffix of a saved old module file whose replacement was confirmed; recovery only ever deletes it. */
internal const val OBSOLETE_SUFFIX = ".andbible-obsolete"

/** SQLite's files that belong to a database file: they travel with it, so a stale WAL never reaches another file. */
private val SIDECAR_SUFFIXES = listOf("-wal", "-shm", "-journal")

private fun Path.withSuffix(suffix: String): Path = parent!! / (name + suffix)
private fun Path.sidecars(): List<Path> = SIDECAR_SUFFIXES.map { withSuffix(it) }
private fun Path.replaced(): Path = withSuffix(REPLACED_SUFFIX)
private fun Path.obsolete(): Path = withSuffix(OBSOLETE_SUFFIX)
private fun randomTag() = kotlin.random.Random.nextLong().toULong().toString(16)

/** Serialises publishes and recovery, so two of them never share a target's saved-aside files. */
private val publishLock = Any()

/** Guards [liveInstallingPaths]; never held while waiting for [publishLock]. */
private val installingLock = Any()

/** New module files handed out by [installingPath] in this process that are not yet published: not leftovers. */
private val liveInstallingPaths = mutableSetOf<Path>()

/**
 * Where the new copy of [target] is written first, for [publishModuleFile]; unique, so concurrent installs never share
 * it. Until [publishModuleFile] takes it, [recoverInterruptedModulePublishes] leaves it alone: a direct import can be
 * writing it while startup discovery recovers the folder.
 */
fun installingPath(target: Path): Path =
    target.withSuffix(".${randomTag()}$INSTALLING_SUFFIX").also { withMonitor(installingLock) { liveInstallingPaths += it } }

private fun isLiveInstalling(path: Path) = withMonitor(installingLock) { path in liveInstallingPaths }

/** Deletes [path] from [installingPath] when the install gives up before [publishModuleFile]; recovery may then too. */
fun discardInstallingPath(path: Path, fs: FileSystem = FileSystem.SYSTEM) {
    try {
        fs.delete(path, mustExist = false)
    } catch (e: IOException) {
        Log.w(TAG, "Could not delete $path; the next startup does", e)
    } finally {
        withMonitor(installingLock) { liveInstallingPaths -= path }
    }
}

/**
 * Moves [newFile] (written next to [target], see [installingPath]) to [target] and keeps it only when [register]
 * accepts it. A module already at [target], with its SQLite `-wal`/`-shm`/`-journal` files, is saved aside first and
 * put back when [register] returns false or throws, or when the new file cannot be put in place, so a broken
 * replacement never costs the user the module they had (#4293). [newFile] is always gone afterwards.
 *
 * [release] closes every open connection to the module file at [target] (books stay registered and reopen it on their
 * next read). When a module was there, it is called once the new file is in place and before [register], on every
 * platform: a connection kept open would go on reading the old, renamed file until restart. [register] must then
 * register the module at [target] in place of a book already registered from that file. After a rollback [release] is
 * called again, so no connection keeps reading the rejected file; [register] runs once more on the restored file only
 * when it threw (it may have replaced the registered book before failing).
 *
 * Saving aside is a rename. Where the platform refuses it (Windows: a registered module's file is open), [release]
 * is called first and the rename is retried. Only when the rename still fails is the old file copied: to a scratch
 * `.andbible-saving` name first, renamed to `.andbible-replaced` once complete.
 *
 * Crash safety (see [recoverInterruptedModulePublishes]): a `<target>.andbible-replaced` exists only while it is a
 * complete copy of the old file and the new one is unconfirmed, so recovery may always put it back. A confirmed
 * install first renames it to `.andbible-obsolete`, which recovery only deletes. A leftover `.andbible-replaced` from
 * an earlier publish is put back before this one starts; when that fails, this one is refused with [IOException].
 *
 * @return the result of [register].
 */
fun publishModuleFile(
    newFile: Path,
    target: Path,
    fs: FileSystem = FileSystem.SYSTEM,
    release: (Path) -> Unit = {},
    register: (Path) -> Boolean,
): Boolean = withMonitor(publishLock) {
    try {
        try {
            recoverTarget(fs, target)
        } catch (e: IOException) {
            deleteQuietly(fs, newFile)
            throw IOException("An earlier replacement of $target cannot be undone", e)
        }
        Publish(fs, target, release).run(newFile, register)
    } finally {
        withMonitor(installingLock) { liveInstallingPaths -= newFile }
    }
}

private class Publish(val fs: FileSystem, val target: Path, val release: (Path) -> Unit) {
    /** The module's files, sidecars first: the main file goes aside last and comes back first. */
    val members = target.sidecars() + target
    /** Members whose old copy is at their [replaced] path. */
    val aside = mutableListOf<Path>()
    var hadOld = false
    /** [release] ran to retry a refused rename; once is enough before the new file is in place. */
    var released = false

    fun releaseOnce() {
        if (released) return
        released = true
        release(target)
    }

    private fun releaseQuietly() {
        try {
            release(target)
        } catch (e: Exception) {
            Log.e(TAG, "Could not release $target", e)
        }
    }

    fun run(newFile: Path, register: (Path) -> Boolean): Boolean {
        hadOld = fs.exists(target)
        var landing = false
        try {
            if (hadOld) {
                for (m in members) if (fs.exists(m)) {
                    putAside(m)
                    aside += m
                }
            } else {
                // Sidecars left by a module deleted earlier: a stale WAL must not be applied to the new file.
                for (s in target.sidecars()) if (fs.exists(s)) fs.delete(s)
            }
            landing = true
            land(newFile)
            // A connection still open on the old file (renamed aside, or deleted soon) would keep reading it.
            if (hadOld) release(target)
        } catch (e: Exception) {
            // An Error (the process going down) skips this: the next startup's recovery repairs what is left.
            deleteQuietly(fs, newFile)
            if (landing) rollBack(register, registerThrew = false) else undoAside()
            throw e
        }
        val ok = try {
            register(target)
        } catch (e: Throwable) {
            rollBack(register, registerThrew = true)
            throw e
        }
        if (ok) discardAside() else rollBack(register, registerThrew = false)
        return ok
    }

    /** Saves [m] at its [replaced] path; never leaves a partial file there. */
    private fun putAside(m: Path) {
        val dest = m.replaced()
        if (tryMove(m, dest)) return
        releaseOnce()
        if (tryMove(m, dest)) return
        val scratch = m.withSuffix(".${randomTag()}$SAVING_SUFFIX")
        try {
            fs.copy(m, scratch)
            fs.atomicMove(scratch, dest)
        } catch (e: Exception) {
            deleteQuietly(fs, scratch)
            throw e
        }
        // A copied main file stays at [target] until the new file lands over it; a sidecar must not stay next to the new file.
        if (m != target) {
            try {
                fs.delete(m)
            } catch (e: IOException) {
                deleteQuietly(fs, dest)
                throw e
            }
        }
    }

    private fun tryMove(from: Path, to: Path): Boolean = try {
        fs.atomicMove(from, to)
        true
    } catch (e: IOException) {
        Log.w(TAG, "Cannot rename $from to $to", e)
        false
    }

    private fun land(newFile: Path) {
        if (tryMove(newFile, target)) return
        if (hadOld) {
            // Every time, not once: a reader may have reopened [target] since putAside released it, and the
            // copy below must not rewrite an open SQLite file.
            release(target)
            if (tryMove(newFile, target)) return
        }
        fs.copy(newFile, target)
        fs.delete(newFile, mustExist = false)
    }

    /**
     * Nothing new has reached [target] yet: moves the saved sidecars back. The main file is never among them: it goes
     * aside last, and nothing can fail between that and landing. The old book stays registered; a released connection
     * reopens the old file on its next read.
     */
    private fun undoAside() {
        for (m in aside.asReversed()) {
            try {
                fs.atomicMove(m.replaced(), m)
            } catch (e: IOException) {
                Log.e(TAG, "Could not undo saving $m aside; the next scan tries again", e)
            }
        }
    }

    /**
     * The new file is (perhaps partly) at [target]: puts the old module back, or removes the new one. Connections to the
     * new file are closed before the restore (so it can be replaced) and after it (one opened in between would keep
     * reading the rejected file); the restored module is registered again only when [register] threw.
     */
    private fun rollBack(register: (Path) -> Boolean, registerThrew: Boolean) {
        if (!hadOld) {
            for (m in members.asReversed()) deleteQuietly(fs, m)
            return
        }
        releaseQuietly()
        try {
            recoverTarget(fs, target)
        } catch (e: IOException) {
            Log.e(TAG, "Could not restore $target; the next scan tries again", e)
        }
        releaseQuietly()
        // Only a restored module is registered again; while its saved copy waits for the next scan, [target] may hold
        // the rejected file.
        if (registerThrew && !fs.exists(target.replaced())) reRegister(register)
    }

    private fun reRegister(register: (Path) -> Boolean) {
        try {
            if (!register(target)) Log.e(TAG, "Restored module $target could not be registered again")
        } catch (e: Exception) {
            Log.e(TAG, "Restored module $target could not be registered again", e)
        }
    }

    /**
     * The new file is confirmed: every saved copy is renamed to its [obsolete] path, then deleted. The main file goes
     * first: `<target>.andbible-obsolete` is the confirmation, and while it exists recovery drops every saved copy
     * instead of putting it back. When the main copy cannot be renamed, an empty marker of that name confirms instead;
     * the confirmation is deleted only after every saved copy is gone.
     */
    private fun discardAside() {
        for (m in aside.asReversed()) {
            try {
                fs.atomicMove(m.replaced(), m.obsolete())
            } catch (e: IOException) {
                Log.e(TAG, "Could not mark ${m.replaced()} obsolete", e)
                if (m == target) {
                    try {
                        fs.write(target.obsolete()) {}
                    } catch (e2: IOException) {
                        Log.e(TAG, "Could not confirm $target: the next scan may put the old module back", e2)
                        return
                    }
                }
                try {
                    fs.delete(m.replaced())
                } catch (e2: IOException) {
                    Log.e(TAG, "Could not delete ${m.replaced()}; the next scan drops it", e2)
                }
            }
        }
        if (aside.any { fs.exists(it.replaced()) }) return // the confirmation stays for the next scan
        deleteObsolete(fs, target)
    }
}

/**
 * Brings [target]'s files to a consistent state after a publish that did not finish:
 * - `<target>.andbible-obsolete` exists: the new module was confirmed, so every saved copy (the main file's too) is
 *   dropped;
 * - `<target>.andbible-replaced` exists: the new module was not confirmed; its sidecars are deleted and the saved files
 *   are moved back (main file first);
 * - only a sidecar's `.andbible-replaced` exists: the old main file was never moved, so the sidecar is moved back.
 * Throws [IOException] when a saved copy cannot be put back (it then stays for the next attempt) or an obsolete one
 * cannot be deleted.
 */
private fun recoverTarget(fs: FileSystem, target: Path) {
    val sidecars = target.sidecars()
    if (fs.exists(target.obsolete())) {
        // Confirmed: a saved copy left (main file's included) is dropped; the confirmation goes last, in deleteObsolete.
        for (m in sidecars + target) if (fs.exists(m.replaced())) {
            if (m == target) fs.delete(m.replaced()) else fs.atomicMove(m.replaced(), m.obsolete())
        }
        if (!deleteObsolete(fs, target)) throw IOException("Cannot delete the saved copies of $target")
        return
    }
    if (fs.exists(target.replaced())) {
        Log.w(TAG, "Unconfirmed module replacement: restoring $target")
        // Every live sidecar belongs to the new file (the old ones went aside before the main file): none may stay
        // beside the restored main file, even one whose old copy then fails to come back, or SQLite replays it there.
        for (s in sidecars) if (fs.exists(s)) fs.delete(s)
        moveBack(fs, target.replaced(), target)
    }
    for (s in sidecars) if (fs.exists(s.replaced())) moveBack(fs, s.replaced(), s)
    // A leftover confirmation would make a later recovery drop a sidecar the old module still needs.
    if (!deleteObsolete(fs, target)) throw IOException("Cannot delete the saved copies of $target")
}

/**
 * Deletes [target]'s `.andbible-obsolete` files, sidecars first and the main file's (the confirmation) last.
 * @return false when one could not be deleted (logged).
 */
private fun deleteObsolete(fs: FileSystem, target: Path): Boolean {
    for (m in target.sidecars() + target) {
        if (!fs.exists(m.obsolete())) continue
        try {
            fs.delete(m.obsolete())
        } catch (e: IOException) {
            Log.e(TAG, "Could not delete ${m.obsolete()}", e)
            return false
        }
    }
    return true
}

/**
 * Moves the complete copy [saved] over [to]; copies when the rename is refused, deleting [saved] only after that. A
 * failed copy leaves no partial [to] (a torn WAL beside its main file would corrupt it); [saved] stays for next time.
 */
private fun moveBack(fs: FileSystem, saved: Path, to: Path) {
    try {
        fs.atomicMove(saved, to)
    } catch (e: IOException) {
        Log.w(TAG, "Cannot rename $saved over $to, copying in place", e)
        try {
            fs.copy(saved, to)
        } catch (e2: IOException) {
            deleteQuietly(fs, to)
            throw e2
        }
        fs.delete(saved, mustExist = false)
    }
}

private fun deleteQuietly(fs: FileSystem, path: Path) {
    try {
        fs.delete(path, mustExist = false)
    } catch (e: IOException) {
        Log.e(TAG, "Could not remove $path", e)
    }
}

/**
 * Repairs what a killed [publishModuleFile] left under [dir]; only files with the publish suffixes, and the module
 * files they belong to, are touched. `.andbible-installing` and `.andbible-saving` files are incomplete and deleted,
 * except the new file of an install still running in this process ([installingPath]). A `<name>.andbible-replaced` is
 * always a complete copy of the old module whose replacement was never confirmed, so it is put back over `<name>`
 * (whether or not `<name>` exists); a `<name>.andbible-obsolete` marks a confirmed replacement whose saved copies are
 * only deleted. Runs under the publish lock, so it never touches the files of a publish in progress. Never throws.
 */
fun recoverInterruptedModulePublishes(dir: Path, fs: FileSystem = FileSystem.SYSTEM) = withMonitor(publishLock) {
    val files = try { fs.listRecursively(dir).toList() } catch (_: IOException) { return@withMonitor }
    val targets = linkedSetOf<Path>()
    for (f in files) {
        val name = f.name
        when {
            name.endsWith(INSTALLING_SUFFIX) -> if (!isLiveInstalling(f)) deleteQuietly(fs, f)
            name.endsWith(SAVING_SUFFIX) -> deleteQuietly(fs, f)
            name.endsWith(REPLACED_SUFFIX) || name.endsWith(OBSOLETE_SUFFIX) -> {
                val member = name.removeSuffix(REPLACED_SUFFIX).removeSuffix(OBSOLETE_SUFFIX)
                val main = SIDECAR_SUFFIXES.firstOrNull { member.endsWith(it) }?.let { member.removeSuffix(it) } ?: member
                targets += f.parent!! / main
            }
        }
    }
    for (t in targets) {
        try {
            recoverTarget(fs, t)
        } catch (e: IOException) {
            Log.w(TAG, "Could not recover $t", e)
        }
    }
}
