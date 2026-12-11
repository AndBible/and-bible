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
import okio.Path
import okio.Path.Companion.toPath

/**
 * iOS and desktop [ReadOnlyModuleDbOpener]: a read-only open with the bundled driver plus a probe query, because the
 * WAL/shm failure can surface on the first statement. When that fails (a WAL module in a non-writable directory
 * needs a `-shm` it cannot create, SQLite error 14) and no non-empty `-wal` exists next to the file, it retries with
 * `immutable=1` (#4293). A non-empty `-wal` would be ignored by an immutable open, so that case still fails; the
 * copy-to-cache fallback is Android's only.
 */
class HostReadOnlyModuleDbOpener : ReadOnlyModuleDbOpener {
    override fun open(path: Path): SQLiteConnection {
        try {
            return openAndProbe { openSqlite(path.toString(), readOnly = true) }
        } catch (e: SQLiteException) {
            val walSize = FileSystem.SYSTEM.metadataOrNull((path.toString() + "-wal").toPath())?.size ?: 0L
            if (walSize > 0L) throw e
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
            runCatching { db.close() }
            throw e
        }
        return db
    }
}
