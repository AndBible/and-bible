/*
 * Copyright (c) 2024 Martin Denham, Tuomas Airaksinen and the AndBible contributors.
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

import kotlinx.coroutines.IO
import androidx.room3.useWriterConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.bible.service.cloudsync.SyncableDatabaseDefinition
import net.bible.service.cloudsync.aliasIncomingIds
import net.bible.service.cloudsync.stripAddonRows
import net.bible.service.cloudsync.hasAddonRows
import net.bible.android.database.bookmarks.isAddonIdSql
import net.bible.sharedcore.log.Log
import net.bible.sharedcore.platform.CoreStrings
import okio.Path

private const val TAG = "ImportDb"

/** The tables whose add-on rows [importDatabaseFile] counts as skipped items. */
private val ADDON_ITEM_TABLES = setOf("Label", "BibleBookmark", "GenericBookmark", "StudyPadTextEntry")

suspend fun bookmarksDbStats(category: SyncableDatabaseDefinition, dbFile: Path, strings: CoreStrings): String = withContext(Dispatchers.IO) {
    val dbDef = category.accessor
    val importDbFile = dbDef.dbFactory(dbFile.toString())
    try {
        importDbFile.useReaderConnectionMarked {
            it.run {
                val firstLabel = queryRows("""SELECT name from Label WHERE name NOT LIKE '\_\_%' ESCAPE '\'""") { st -> st.getText(0) }.firstOrNull() ?: '-'
                val labels = queryLong("""SELECT count(*) from Label""")!!
                val bookmarks =
                    queryLong("""SELECT count(*) from BibleBookmark""")!! +
                        queryLong("""SELECT count(*) from GenericBookmark""")!!
                strings.bookmarksDbStats(firstLabel.toString(), (labels - 1).toString(), bookmarks.toString())
            }
        }
    } finally {
        importDbFile.close()
    }
}

/**
 * Copies every synced table of [dbFile] (a database of [category]'s kind, migrated to the current schema first)
 * into the local database with `INSERT OR IGNORE`: rows already present locally win. One transaction; a failure
 * rolls the whole import back and is rethrown.
 *
 * Returns the number of add-on collection items of [dbFile] (labels, bookmarks, StudyPad text entries) that were not
 * imported (an export of an add-on StudyPad: its rows belong to the module, see `AddonCollectionImporter`), for the
 * UI to tell the user why they did not come in.
 *
 * Natural-key rows of [dbFile] that exist locally under another id are first mapped to the local id with their
 * children ([aliasIncomingIds], #3906), so an imported page of the other AI Documents book lands under the local book
 * instead of being left without a parent. This rewrites [dbFile] (an unzipped temporary file, already migrated in place).
 */
suspend fun importDatabaseFile(category: SyncableDatabaseDefinition, dbFile: Path): Long = withContext(Dispatchers.IO) {
    val dbDef = category.accessor
    val importDbFile = dbDef.dbFactory(dbFile.toString())
    try { importDbFile.useWriterConnection { } } finally { importDbFile.close() }
    dbDef.localDb.useWriterConnectionMarked { db ->
        // ATTACH inside the protected region, so DETACH always runs once it may have succeeded.
        db.withCleanup("PRAGMA foreign_keys=ON;", "DETACH DATABASE import") {
            db.exec("ATTACH DATABASE '${dbFile.toString()}' AS import")
            db.exec("PRAGMA foreign_keys=OFF;")
            try {
                db.inTransaction<Long> {
                    aliasIncomingIds(category, "import", persist = false)
                    var skipped = 0L
                    if (category.hasAddonRows) for (tableDef in dbDef.tableDefinitions.filter { it.tableName in ADDON_ITEM_TABLES }) {
                        skipped += queryLong("SELECT COUNT(*) FROM import.${tableDef.tableName} WHERE ${isAddonIdSql(tableDef.idField1)}") ?: 0L
                    }
                    // Add-on collection rows (an export of an installed collection) are never imported as the user's
                    // own: they would be synced, and collide with the module's rows. The reconciler provides them from
                    // the module where it is installed. Nor is a user row's reference to one (the file's copy of the
                    // rows is changed, not the user's file).
                    stripAddonRows(this, category, "import")
                    for (tableDef in dbDef.tableDefinitions) {
                        val table = tableDef.tableName
                        val cols = columnNamesJoined(table)
                        exec("""
                            INSERT OR IGNORE INTO $table ($cols)
                            SELECT $cols FROM import.$table
                        """.trimIndent())
                    }
                    if (category == SyncableDatabaseDefinition.BOOKMARKS) repairKjvaOrdinals() // the file may be older (#4471)
                    if (skipped > 0) Log.i(TAG, "Skipped $skipped add-on collection rows of the imported file")
                    skipped
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error occurred in importDatabaseFile", e)
                throw e
            }
        }
    }
}
