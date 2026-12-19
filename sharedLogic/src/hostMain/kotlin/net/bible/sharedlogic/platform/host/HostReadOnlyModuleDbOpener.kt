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
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import net.bible.service.db.openSqlite
import net.bible.service.db.openSqliteImmutable
import net.bible.service.db.queryRows
import net.bible.sharedcore.log.Log
import net.bible.sharedcore.platform.AppEnvironment
import net.bible.sharedlogic.platform.ReadOnlyModuleDbOpener
import okio.ByteString.Companion.encodeUtf8
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import org.crosswire.common.util.NetUtil
import org.koin.mp.KoinPlatform

private const val TAG = "HostReadOnlyModuleDb"

/**
 * iOS and desktop [ReadOnlyModuleDbOpener], with the same fallbacks as Android's `openReadOnlyModuleDb` (#4293).
 *
 * A read-only open with the bundled driver plus a probe query, because the WAL/shm failure can surface on the first
 * statement. When that fails and [readOnlyFallback] says the cause is a WAL module in an unwritable directory:
 * - no non-empty `-wal`: retry with `immutable=1` (nothing lives outside the main file);
 * - a non-empty `-wal`: copy the database and its WAL to `snapshotRoot()/<sha1 of the path>/` and open the copy, so
 *   rows committed only to the WAL stay visible. The snapshot is reused while the sources' sizes and modification
 *   times equal those recorded when it was made; a source that changes while it is copied is rejected.
 * The fallback is chosen from the files alone (no `-shm` or `-journal`, a directory the app cannot write to), not from
 * the error code: any failure in that state, SQLITE_BUSY included, takes it. In every other state the failure is
 * rethrown. A `-journal` means a writer may be mid-transaction, so no fallback then: an immutable open takes no locks
 * and could read a torn file. When a fallback fails too, the original [SQLiteException] is rethrown with the
 * fallback's failure suppressed, so callers that catch [SQLiteException] keep working.
 *
 * @param snapshotRoot where snapshots go; by default `<cacheDir>/readonly-wal`.
 */
class HostReadOnlyModuleDbOpener(
    private val snapshotRoot: () -> Path = {
        KoinPlatform.getKoin().get<AppEnvironment>().cacheDir.toPath() / "readonly-wal"
    },
) : ReadOnlyModuleDbOpener {
    override fun open(path: Path): SQLiteConnection {
        try {
            return openAndProbe { openSqlite(path.toString(), readOnly = true) }
        } catch (e: SQLiteException) {
            val fallback = readOnlyFallback(path) ?: throw e
            try {
                return when (fallback) {
                    ReadOnlyFallback.IMMUTABLE -> {
                        Log.w(TAG, "Read-only WAL module without -shm, opening $path immutable", e)
                        openAndProbe { openSqliteImmutable(path.toString()) }
                    }
                    ReadOnlyFallback.SNAPSHOT -> {
                        Log.w(TAG, "Read-only WAL module without -shm, opening a snapshot of $path", e)
                        openSnapshot(path)
                    }
                }
            } catch (second: Exception) {
                e.addSuppressed(second)
                throw e
            }
        }
    }

    /**
     * Builds (or reuses) the snapshot and opens it, all under [snapshotLock]: the first connection to a fresh snapshot
     * runs WAL recovery on a new `-shm`, and concurrent first openers would fail with SQLITE_BUSY or see a directory
     * another thread is rebuilding.
     */
    private fun openSnapshot(path: Path): SQLiteConnection = synchronized(snapshotLock) {
        val copy = snapshot(path, snapshotRoot())
        openAndProbe { openSqlite(copy.toString(), readOnly = true) }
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

/** Serializes snapshot builds so two threads opening the same module never copy into the same paths at once. */
private val snapshotLock = SynchronizedObject()

internal enum class ReadOnlyFallback { IMMUTABLE, SNAPSHOT }

/**
 * Which fallback a failed read-only open of [path] may use, or null for none. Only for the "no -shm can be created"
 * failure: the directory is not writable, no `-shm` exists and no `-journal` (a hot rollback journal: a module being
 * written) exists. Then a missing or empty `-wal` allows [ReadOnlyFallback.IMMUTABLE], a non-empty one needs
 * [ReadOnlyFallback.SNAPSHOT]. Mirrors Android's `openReadOnlyModuleDb`.
 */
internal fun readOnlyFallback(path: Path): ReadOnlyFallback? {
    val fs = FileSystem.SYSTEM
    fun sibling(suffix: String) = (path.toString() + suffix).toPath()
    if (fs.exists(sibling("-shm"))) return null
    if (fs.exists(sibling("-journal"))) return null
    val dir = path.parent ?: return null
    // The platform's permission check (File.canWrite / access(W_OK)), so nothing is written into the module folder.
    if (NetUtil.canWrite(NetUtil.fileKUri(dir, directory = true))) return null
    val walSize = fs.metadataOrNull(sibling("-wal"))?.size ?: 0L
    return if (walSize > 0L) ReadOnlyFallback.SNAPSHOT else ReadOnlyFallback.IMMUTABLE
}

/** Size and modification time of a source file, as recorded next to its snapshot. */
private data class Stamp(val size: Long, val mtime: Long) {
    override fun toString() = "$size $mtime"
}

private fun stampOf(path: Path): Stamp? =
    FileSystem.SYSTEM.metadataOrNull(path)?.takeIf { it.isRegularFile }?.let { Stamp(it.size ?: -1L, it.lastModifiedAtMillis ?: -1L) }

/**
 * Copies [path] and its `-wal` to `root/<sha1 of the path>/`, or reuses the copy made earlier while both sources still
 * have the size and modification time recorded in its `stamp` file (okio cannot set a copy's modification time, so
 * the stamps are stored instead). The source directory is never written to.
 */
internal fun snapshot(path: Path, root: Path): Path {
    val fs = FileSystem.SYSTEM
    val wal = (path.toString() + "-wal").toPath()
    val dir = root / path.toString().encodeUtf8().sha1().hex()
    val copy = dir / path.name
    val copyWal = dir / wal.name
    val stampFile = dir / "stamp"
    // Captured before copying: a source that changes mid-copy no longer matches and is rejected below.
    val mainStamp = stampOf(path) ?: throw IOException("$path is not a file")
    val walStamp = stampOf(wal) ?: throw IOException("$wal is not a file")
    val recorded = "$mainStamp\n$walStamp"
    val reusable = fs.exists(copy) && fs.exists(copyWal) &&
        runCatching { fs.read(stampFile) { readUtf8() } }.getOrNull() == recorded &&
        fs.metadataOrNull(copy)?.size == mainStamp.size && fs.metadataOrNull(copyWal)?.size == walStamp.size
    if (reusable) return copy
    fs.deleteRecursively(dir, mustExist = false)
    fs.createDirectories(dir)
    fs.copy(path, copy)
    fs.copy(wal, copyWal)
    if (stampOf(path) != mainStamp || stampOf(wal) != walStamp ||
        fs.metadataOrNull(copy)?.size != mainStamp.size || fs.metadataOrNull(copyWal)?.size != walStamp.size
    ) {
        fs.deleteRecursively(dir, mustExist = false)
        throw IOException("$path changed while it was being copied")
    }
    // Written last: a snapshot without its stamp (an interrupted copy) is never reused.
    fs.write(stampFile) { writeUtf8(recorded) }
    return copy
}
