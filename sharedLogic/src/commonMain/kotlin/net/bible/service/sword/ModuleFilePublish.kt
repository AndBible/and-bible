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
/** Suffix of the copy of a replaced module file while the new one is being registered; no module scan matches it. */
internal const val REPLACED_SUFFIX = ".andbible-replaced"

/** Where the new copy of [target] is written first, for [publishModuleFile]; unique, so concurrent installs never share it. */
fun installingPath(target: Path): Path =
    target.parent!! / "${target.name}.${kotlin.random.Random.nextLong().toULong().toString(16)}$INSTALLING_SUFFIX"

private fun replacedPath(target: Path): Path = target.parent!! / (target.name + REPLACED_SUFFIX)

/**
 * Moves [newFile] (written next to [target], see [installingPath]) to [target] and keeps it only when [register]
 * accepts it. A file already at [target] (a module being replaced) is copied aside first and put back when [register]
 * returns false or throws, so a broken replacement never costs the user the module they had (#4293). On success the
 * copy is deleted. [newFile] is always gone afterwards.
 *
 * The old file is copied, not renamed, and the new one falls back to an in-place copy when it cannot be renamed over
 * [target]: on Windows a registered module's file is open and cannot be renamed. A process killed half-way leaves
 * `<target>.andbible-replaced` (and perhaps an `.andbible-installing` file); [recoverInterruptedModulePublishes], run by
 * every module scan, puts the old module back when [target] is missing and drops the leftovers.
 *
 * @return the result of [register].
 */
fun publishModuleFile(newFile: Path, target: Path, register: (Path) -> Boolean): Boolean {
    val fs = FileSystem.SYSTEM
    val replaced = replacedPath(target)
    val hadOld = fs.exists(target)
    try {
        if (hadOld) fs.copy(target, replaced)
        moveOrCopy(newFile, target)
    } catch (e: IOException) {
        runCatching { fs.delete(newFile, mustExist = false) }
        if (hadOld) restore(replaced, target)
        throw e
    }

    fun rollBack() {
        if (hadOld) restore(replaced, target)
        else runCatching { fs.delete(target, mustExist = false) }.onFailure { Log.e(TAG, "Could not remove $target", it) }
    }

    val ok = try {
        register(target)
    } catch (e: Throwable) {
        rollBack()
        throw e
    }
    if (!ok) rollBack()
    else if (hadOld) runCatching { fs.delete(replaced, mustExist = false) }
    return ok
}

private fun moveOrCopy(from: Path, to: Path) {
    val fs = FileSystem.SYSTEM
    try {
        fs.atomicMove(from, to)
    } catch (e: IOException) {
        Log.w(TAG, "Cannot rename $from over $to, copying in place", e)
        fs.copy(from, to)
        fs.delete(from, mustExist = false)
    }
}

/** Puts the copy [replaced] back at [target]; logs (never throws) when that fails: the copy stays for the next scan. */
private fun restore(replaced: Path, target: Path) {
    try {
        moveOrCopy(replaced, target)
    } catch (e: IOException) {
        Log.e(TAG, "Could not restore $target from $replaced", e)
    }
}

/**
 * Repairs what a killed [publishModuleFile] left under [dir] (only files with the publish suffixes are touched). A
 * `<name>.andbible-replaced` exists only while a replacement is unconfirmed (a confirmed one, or a rollback, removes
 * it), so it is moved back over `<name>`: the user keeps the module they had. `.andbible-installing` files are
 * deleted. Never throws.
 */
fun recoverInterruptedModulePublishes(dir: Path) {
    val fs = FileSystem.SYSTEM
    val files = try { fs.listRecursively(dir).toList() } catch (_: IOException) { return }
    for (f in files) {
        try {
            when {
                f.name.endsWith(INSTALLING_SUFFIX) -> fs.delete(f, mustExist = false)
                f.name.endsWith(REPLACED_SUFFIX) -> {
                    val target = f.parent!! / f.name.removeSuffix(REPLACED_SUFFIX)
                    Log.w(TAG, "Interrupted module replacement: restoring $target")
                    moveOrCopy(f, target)
                }
            }
        } catch (e: IOException) {
            Log.w(TAG, "Could not recover $f", e)
        }
    }
}
