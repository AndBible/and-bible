/*
 * Copyright (c) 2020-2026 Martin Denham, Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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

package net.bible.android.control.backup

/** What an automatic backup is called while it is being copied; only a copy that got whole is renamed (#4465). */
internal const val INCOMPLETE_BACKUP_SUFFIX = ".andbible-incomplete"

/**
 * Whether [fileName] is a copy that is still being made, or one that a killed process left behind: not a backup, so it
 * is not listed, and the next safety backup removes it.
 */
internal fun isIncompleteBackup(fileName: String): Boolean =
    fileName.startsWith("dbBackup-") && fileName.endsWith(INCOMPLETE_BACKUP_SUFFIX)

/**
 * The name of an automatic backup: `dbBackup-{appVersion}-{v1}-{v2}-...-{yyyyMMdd}-{HHmmss}.abdb.zip`. [appVersion] is the
 * app that wrote it, [versions] the database versions it found, in `ALL_DB_FILENAMES` order (0 = no file; names from
 * apps with fewer databases have fewer numbers).
 */
internal data class AutoBackupName(val appVersion: Int, val versions: List<Int>, val date: String, val time: String) {
    companion object {
        private val REGEX = Regex("""dbBackup-(\d+)-((?:\d+-)*)(\d{8})-(\d{6})\.abdb\.zip""")

        fun parse(fileName: String): AutoBackupName? {
            val (app, versions, date, time) = REGEX.find(fileName)?.destructured ?: return null
            return AutoBackupName(
                app.toIntOrNull() ?: return null,
                versions.split('-').filter { it.isNotEmpty() }.map { it.toIntOrNull() ?: return null },
                date, time,
            )
        }
    }
}

/**
 * The [backups] that were made just before an app update migrated the databases (#4415). The app writes a backup whenever
 * it opens databases whose versions differ from its own, so also after a database was reset (its file is gone) and after
 * an older backup was restored; those are not in the answer. [currentVersions] are this app's database versions.
 *
 * An update backup
 * - is the first one its app version wrote: the update migrates before anything can be reset or restored;
 * - has some database newer than in every earlier backup: the update before it raised the versions. Otherwise an old
 *   backup was restored ([showsRestoreOf]);
 * - has a database older than its app version's own. That version is not in the name, but the next update backup found
 *   the databases at exactly that version, and when no update backup followed, it is still the current one.
 *
 * Some cases cannot be told apart by name. An old backup restored in an app whose own update changed no database counts as
 * an update backup when there is no earlier backup to compare with, or when only some of its sections were restored; its
 * data is from an older app too. When an update was interrupted before the migration, only its first backup counts.
 */
internal fun updateBackups(backups: List<AutoBackupName>, currentVersions: List<Int>): Set<AutoBackupName> {
    val chronological = backups.sortedWith(compareBy({ it.date }, { it.time }))
    val candidates = chronological.filterIndexed { i, backup ->
        chronological.take(i).none { earlier ->
            earlier.appVersion == backup.appVersion || backup.showsRestoreOf(earlier)
        }
    }
    return candidates.filterIndexedTo(mutableSetOf()) { i, backup ->
        val later = candidates.drop(i + 1).filter { it.appVersion > backup.appVersion }
        backup.versions.withIndex().any { (db, version) ->
            val ownVersion = later.firstNotNullOfOrNull { l -> l.versions.getOrNull(db)?.takeIf { it > 0 } }
                ?: currentVersions.getOrNull(db) ?: 0
            version in 1 until ownVersion
        }
    }
}

/**
 * Whether this backup found no database newer than [earlier] had, though the update after [earlier] raised some: then
 * [earlier], or one as old, was restored in between. One missing database (0) in [earlier] means that it was made for a
 * reset or a database not created yet, not for an update, so it shows nothing. Several are databases that the older app
 * did not have (a reset removes one, and it is created again at once); those are not compared.
 */
private fun AutoBackupName.showsRestoreOf(earlier: AutoBackupName): Boolean {
    val known = earlier.versions.withIndex().filter { it.value > 0 }
    if (known.isEmpty() || earlier.versions.size - known.size == 1) return false
    return known.all { (db, version) -> (versions.getOrNull(db) ?: 0) <= version }
}
