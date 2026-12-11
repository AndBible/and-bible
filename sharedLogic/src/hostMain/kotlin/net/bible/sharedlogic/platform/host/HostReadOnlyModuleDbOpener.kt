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
package net.bible.sharedlogic.platform.host

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteException
import net.bible.service.db.openSqlite
import net.bible.service.db.openSqliteImmutable
import net.bible.service.db.queryRows
import net.bible.sharedlogic.platform.ReadOnlyModuleDbOpener
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath

/**
 * iOS and desktop [ReadOnlyModuleDbOpener]: a read-only open with the bundled driver plus a probe query, because the
 * WAL/shm failure can surface on the first statement. When that fails it retries with `immutable=1` (#4293), but only
 * when [immutableRetryAllowed]: the failure is the "no -shm can be created" one (unwritable directory, no `-shm`) and
 * nothing outside the main file can matter (no non-empty `-wal`, no hot `-journal`). Any other failure, such as
 * SQLITE_BUSY while the module is being written, is rethrown: an immutable open takes no locks and could read a
 * torn file. The copy-to-cache fallback for a non-empty `-wal` is Android's only.
 */
class HostReadOnlyModuleDbOpener : ReadOnlyModuleDbOpener {
    override fun open(path: Path): SQLiteConnection {
        try {
            return openAndProbe { openSqlite(path.toString(), readOnly = true) }
        } catch (e: SQLiteException) {
            if (!immutableRetryAllowed(path)) throw e
            try {
                return openAndProbe { openSqliteImmutable(path.toString()) }
            } catch (second: SQLiteException) {
                e.addSuppressed(second)
                throw e
            }
        }
    }

    private fun openAndProbe(open: () -> SQLiteConnection): SQLiteConnection {
        val db = open()
        try {
            db.queryRows("SELECT count(*) FROM sqlite_master") { it.getLong(0) }
        } catch (e: SQLiteException) {
            db.close()
            throw e
        }
        return db
    }
}

/**
 * True when a failed read-only open of [path] may be retried immutably: the directory is not writable, there is no
 * `-shm`, the `-wal` is missing or empty and no `-journal` (a hot rollback journal) exists. Mirrors Android's
 * `openReadOnlyModuleDb`.
 */
internal fun immutableRetryAllowed(path: Path): Boolean {
    val fs = FileSystem.SYSTEM
    fun size(suffix: String) = fs.metadataOrNull((path.toString() + suffix).toPath())?.size
    if (fs.exists((path.toString() + "-shm").toPath())) return false
    if ((size("-wal") ?: 0L) > 0L) return false
    if (size("-journal") != null) return false
    val dir = path.parent ?: return false
    return !isDirectoryWritable(dir)
}

/** Whether a file can be created in [dir]: okio has no permission API, so try it and clean up. */
private fun isDirectoryWritable(dir: Path): Boolean {
    val probe = dir / ".andbible-write-probe"
    return try {
        FileSystem.SYSTEM.write(probe) { }
        FileSystem.SYSTEM.delete(probe)
        true
    } catch (_: IOException) {
        false
    }
}
