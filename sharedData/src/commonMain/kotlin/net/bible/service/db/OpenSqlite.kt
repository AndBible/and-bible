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

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_CREATE
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READWRITE

/**
 * Test-only connection decoration, installed by JVM fixtures, never by an app host. Keeping the default null
 * leaves production on the unwrapped bundled driver, including its open flags and durability settings.
 */
@kotlin.concurrent.Volatile
var sqliteConnectionDecoratorForTest: ((String, SQLiteConnection) -> SQLiteConnection)? = null

/** Driver for both Room builders and non-Room opens. Production always uses the bundled driver directly. */
val sqliteDriverFactory: () -> SQLiteDriver = {
    val decorate = sqliteConnectionDecoratorForTest
    if (decorate == null) BundledSQLiteDriver() else object : SQLiteDriver {
        private val delegate = BundledSQLiteDriver()
        override fun open(fileName: String): SQLiteConnection = decorate(fileName, delegate.open(fileName))
    }
}

/**
 * Opens a non-Room SQLite file (third-party modules, legacy files) with the bundled SQLite. Read-write opens
 * create the file when missing. Read-only opens are exercised only on the emulator, not by the unit tests.
 * Room uses the same bundled library, so POSIX locks on a file are shared with Room's connections.
 */
fun openSqlite(path: String, readOnly: Boolean = false): SQLiteConnection {
    val connection = BundledSQLiteDriver().open(
        nativeSqlitePath(path), if (readOnly) SQLITE_OPEN_READONLY else SQLITE_OPEN_READWRITE or SQLITE_OPEN_CREATE,
    )
    // Read-only probes never commit and must not acquire extra schema locks to configure write durability.
    return if (readOnly) connection else sqliteConnectionDecoratorForTest?.invoke(path, connection) ?: connection
}

/** `SQLITE_OPEN_URI`: makes SQLite parse `file:` names and their query parameters. */
private const val SQLITE_OPEN_URI = 0x40

/**
 * Opens [path] read-only with the SQLite URI parameter `immutable=1`: SQLite assumes the file cannot change, takes
 * no locks and never creates a `-shm`/`-wal`, so a WAL-mode database in a non-writable directory opens. A `-wal`
 * next to the file is ignored, so callers must only use this when no non-empty `-wal` exists.
 */
fun openSqliteImmutable(path: String): SQLiteConnection =
    BundledSQLiteDriver().open(immutableUri(path), SQLITE_OPEN_READONLY or SQLITE_OPEN_URI)

/**
 * `file:` URI of [path] with the characters that are special in a URI percent-encoded, plus `immutable=1`. Give it the
 * plain path: one that needs the extended-length form ([nativeSqlitePath]) gets it here.
 */
fun immutableUri(path: String): String {
    val native = nativeSqlitePath(path)
    val name = when {
        // `\\?\` only works with backslashes, and "//server/..." would be read as a URI authority: keep them, encoded.
        native.startsWith("\\\\") -> native
        // Windows drive paths become file:/C:/dir/x.
        else -> path.replace('\\', '/').let { if (it.length > 1 && it[1] == ':') "/$it" else it }
    }
    val sb = StringBuilder("file:")
    for (b in name.encodeToByteArray()) {
        val c = b.toInt() and 0xFF
        val plain = c < 0x80 && (c.toChar().isLetterOrDigit() || c.toChar() in "/-_.~:")
        if (plain) sb.append(c.toChar()) else sb.append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 15])
    }
    return sb.append("?immutable=1").toString()
}

/**
 * The longest database path the classic Windows path API takes together with every name SQLite derives from it.
 * MAX_PATH leaves 259 characters; SQLite appends `-wal`, `-shm`, `-journal` (8) and, for a transaction over attached
 * databases, `-mj` plus 9 characters (12).
 */
private const val WINDOWS_MAX_DATABASE_PATH = 259 - 12

/**
 * The name to hand to native SQLite for [path]. Its Windows VFS opens files with the classic path API, which fails
 * with error 14 (CANTOPEN) beyond MAX_PATH, while the JVM itself handles such paths. An absolute drive or UNC path
 * that is too long for the database or a file SQLite puts next to it gets the `\\?\` extended-length prefix. Every
 * other path, including all Android and POSIX ones, is returned unchanged.
 */
fun nativeSqlitePath(path: String): String {
    val isDrive = path.length > 2 && path[0].isLetter() && path[1] == ':' && (path[2] == '\\' || path[2] == '/')
    val isUnc = path.length > 2 && path.startsWith("\\\\") && path[2] != '?' && path[2] != '.' // not \\?\ or \\.\
    if (!(isDrive || isUnc) || path.length <= WINDOWS_MAX_DATABASE_PATH) return path
    // The extended prefix disables "/" translation and "." / ".." resolution, so normalise those first.
    // ".." stops at the drive, or at the server and share.
    val rootSegments = if (isUnc) 2 else 1
    val segments = ArrayDeque<String>()
    for (part in path.replace('/', '\\').split('\\')) when (part) {
        "", "." -> Unit
        ".." -> if (segments.size > rootSegments) segments.removeLast()
        else -> segments.addLast(part)
    }
    return (if (isUnc) "\\\\?\\UNC\\" else "\\\\?\\") + segments.joinToString("\\")
}
