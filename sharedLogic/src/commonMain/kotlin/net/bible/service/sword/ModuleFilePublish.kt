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
/** Suffix of the replaced module file while the new one is being registered; no module scan matches it. */
internal const val REPLACED_SUFFIX = ".andbible-replaced"

/** Where [publishModuleFile] expects the new copy of [target] to be written first. */
fun installingPath(target: Path): Path = target.parent!! / (target.name + INSTALLING_SUFFIX)

/**
 * Moves [newFile] (written next to [target], see [installingPath]) to [target] and keeps it only when [register]
 * accepts it. A file already at [target] (a module being replaced) is set aside first and put back when [register]
 * returns false or throws, so a broken replacement never costs the user the module they had (#4293). On success the
 * set-aside file is deleted. [newFile] is always gone afterwards.
 *
 * @return the result of [register].
 */
fun publishModuleFile(newFile: Path, target: Path, register: (Path) -> Boolean): Boolean {
    val fs = FileSystem.SYSTEM
    val replaced = target.parent!! / (target.name + REPLACED_SUFFIX)
    val hadOld = fs.exists(target)
    try {
        if (hadOld) {
            fs.delete(replaced, mustExist = false)
            fs.atomicMove(target, replaced)
        }
        fs.atomicMove(newFile, target)
    } catch (e: IOException) {
        if (hadOld && !fs.exists(target)) runCatching { fs.atomicMove(replaced, target) }
        runCatching { fs.delete(newFile, mustExist = false) }
        throw e
    }

    fun rollBack() {
        try {
            fs.delete(target, mustExist = false)
            if (hadOld) fs.atomicMove(replaced, target)
        } catch (e: IOException) {
            Log.e(TAG, "Could not restore $target from $replaced", e)
        }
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
