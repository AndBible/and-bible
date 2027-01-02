/*
 * Copyright (c) 2023-2026 Martin Denham, Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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

package net.bible.service.cloudsync

import net.bible.sharedcore.log.Log
import androidx.room3.PooledConnection
import androidx.room3.useWriterConnection
import net.bible.android.database.IdType
import net.bible.android.database.LogEntry
import net.bible.android.database.LogEntryTypes
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.platform.AppEnvironment
import net.bible.service.common.ArchiveUtils
import net.bible.service.db.columnNames
import net.bible.service.db.columnNamesJoined
import net.bible.service.db.exec
import net.bible.service.db.inTransaction
import net.bible.service.db.queryLong
import net.bible.service.db.queryRows
import net.bible.service.db.repairKjvaOrdinals
import net.bible.service.db.useWriterConnectionMarked
import net.bible.service.db.withCleanup
import net.bible.service.common.createTempFile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import kotlin.time.Clock


private suspend fun writePatchData(
    db: PooledConnection,
    category: SyncableDatabaseDefinition,
    tableDef: SyncableDatabaseDefinition.Table,
    lastPatchWritten: Long
) = db.run {
    // Never an add-on collection row (they are not logged either; this also covers carried children).
    val notAddon = addonRowExclusion(category, tableDef)
    val table = tableDef.tableName
    val idField1 = tableDef.idField1
    val idField2 = tableDef.idField2
    val cols = columnNamesJoined(table, "patch")

    var where = idField1
    var select = "pe.entityId1"
    if (idField2 != null) {
        where = "($idField1,$idField2)"
        select = "pe.entityId1,pe.entityId2"
    }
    exec("""
            INSERT INTO patch.$table ($cols) SELECT $cols FROM $table WHERE $where IN 
            (SELECT $select FROM LogEntry pe WHERE tableName = '$table' AND type = 'UPSERT' 
            AND lastUpdated > $lastPatchWritten)$notAddon
            """.trimIndent())
    exec("""
            INSERT INTO patch.LogEntry SELECT * FROM LogEntry 
            WHERE tableName = '$table' AND lastUpdated > $lastPatchWritten
            """.trimIndent())
    // Carry the children of the parent rows in this patch, without their log entries, so a
    // device that deleted the parent can restore them if this edit wins.
    for ((parent, column) in tableDef.parents) {
        exec("""
            INSERT OR IGNORE INTO patch.$table ($cols) SELECT $cols FROM $table
            WHERE $column IN (SELECT id FROM patch.$parent)$notAddon
            """.trimIndent())
    }
}

/**
 * Merges [tableDef]'s rows of the attached `patch` into the local database and returns the patch log entries that
 * won (newer than the local entry, or with none here): exactly the entries the merge takes over into `LogEntry`.
 */
private suspend fun readPatchData(
    db: PooledConnection,
    tableDef: SyncableDatabaseDefinition.Table,
    restoreDropped: Boolean = false,
): List<LogEntry> = db.run {
    val table = tableDef.tableName
    val idField1 = tableDef.idField1
    val idField2 = tableDef.idField2

    val colList = columnNames(table)
    val cols = colList.joinToString(",") { "`$it`" }
    val setValues = colList.filterNot {it == idField1 || it == idField2}.joinToString(",\n") { "`$it`=excluded.`$it`" }
    val amount = queryLong("SELECT COUNT(*) FROM patch.LogEntry WHERE tableName = '$table'")!!

    Log.i(TAG, "Reading patch data for $table: $amount log entries")
    var idFields = idField1
    var select = "pe.entityId1"
    if (idField2 != null) {
        idFields = "($idField1,$idField2)"
        select = "pe.entityId1,pe.entityId2"
    }

    fun where(type: String? = null): String {
        val typeStr = if(type == null) "" else "AND pe.type = '$type'"
        return """
                (SELECT $select FROM patch.LogEntry pe
                  OUTER LEFT JOIN LogEntry me
                  ON pe.entityId1 = me.entityId1 AND pe.entityId2 = me.entityId2 AND pe.tableName = me.tableName
                  WHERE pe.tableName = '$table' $typeStr AND 
                 (me.lastUpdated IS NULL OR pe.lastUpdated > me.lastUpdated))
                """.trimIndent()
    }

    // Delete all marked deletions from patch LogEntry table. Before the upserts: a row deleted on the other device
    // and created again under the same natural key (a reset reading plan started again: ReadingPlan.planCode,
    // ReadingPlanStatus(planCode, planDay)) would otherwise be upserted onto the old local row by ON CONFLICT and
    // then deleted with it (#3902). An id is either upserted or deleted in one patch, never both.
    exec("""
            DELETE FROM $table WHERE $idFields IN ${where("DELETE")}
            """.trimIndent()
    )

    // Insert all rows from patch table that don't have more recent entry in LogEntry table
    exec("""
            INSERT INTO $table ($cols)
            SELECT $cols FROM patch.$table 
            WHERE $idFields IN ${where("UPSERT")}
            ON CONFLICT DO UPDATE SET $setValues;
            """.trimIndent())

    // Let's fix all foreign key violations. Those will result if target object has been deleted here,
    // but patch still adds references
    exec("""
            DELETE FROM $table 
            WHERE rowId in (SELECT rowid FROM pragma_foreign_key_check('$table'));
            """.trimIndent()
    )

    // Read before they are taken over: afterwards they no longer compare newer than the local entries.
    val applied = queryRows("""
            SELECT pe.tableName, pe.entityId1, pe.entityId2, pe.type, pe.lastUpdated, pe.sourceDevice
            FROM patch.LogEntry pe WHERE pe.tableName = '$table' AND ($select) IN ${where()}
            """.trimIndent()
    ) { st ->
        LogEntry(
            tableName = st.getText(0),
            entityId1 = IdType.fromByteArray(if (st.isNull(1)) null else st.getBlob(1)) ?: IdType.empty(),
            entityId2 = IdType.fromByteArray(if (st.isNull(2)) null else st.getBlob(2)) ?: IdType.empty(),
            type = LogEntryTypes.valueOf(st.getText(3)),
            lastUpdated = st.getLong(4),
            sourceDevice = st.getText(5),
        )
    }

    exec("""
            INSERT OR REPLACE INTO LogEntry SELECT * FROM patch.LogEntry pe 
            WHERE pe.tableName = '$table' AND ($select) IN ${where()}
            """.trimIndent()
    )

    // A row this device dropped earlier in the foreign key clean-up (its parent had another id here, #3906) kept its log
    // entry, so the one-time re-send of the row arrives with the same timestamp and the upsert skips it. Put back every
    // patch row that is missing here although its UPSERT entry equals the local one (same lastUpdated and source device;
    // a local DELETE or a newer local entry never matches), then clean up again. Covers tables without `parents`.
    // Only for the child tables of aliased parents (`idAliasChildTables`).
    if (restoreDropped) {
        exec("""
            INSERT OR IGNORE INTO $table ($cols)
            SELECT $cols FROM patch.$table WHERE $idFields IN
            (SELECT $select FROM patch.LogEntry pe
              JOIN LogEntry me ON pe.entityId1 = me.entityId1 AND pe.entityId2 = me.entityId2 AND pe.tableName = me.tableName
              WHERE pe.tableName = '$table' AND pe.type = 'UPSERT' AND me.type = 'UPSERT'
              AND pe.lastUpdated = me.lastUpdated AND pe.sourceDevice = me.sourceDevice)
            """.trimIndent())
        if (queryLong("SELECT changes()") != 0L) {
            exec("DELETE FROM $table WHERE rowId in (SELECT rowid FROM pragma_foreign_key_check('$table'))")
        }
    }

    // Restore carried children whose parents exist here, unless they were deleted on their own.
    // This brings back the children of a parent whose delete lost to a newer edit.
    if (tableDef.parents.isNotEmpty()) {
        val parentsExist = tableDef.parents.entries.joinToString(" AND ") { (parent, column) ->
            "$column IN (SELECT id FROM $parent)"
        }
        exec("""
            INSERT OR IGNORE INTO $table ($cols)
            SELECT $cols FROM patch.$table
            WHERE $parentsExist AND $idFields NOT IN
            (SELECT $select FROM LogEntry pe WHERE pe.tableName = '$table' AND pe.type = 'DELETE')
            """.trimIndent())
    }
    applied
}

/**
 * Writes this device's log entries newer than the last patch, with the rows they name, into a new database
 * file of the same schema, gzipped. Null when there is nothing new. The local database attaches the new file as
 * `patch`; ATTACH and `foreign_keys` cannot change inside a transaction, so they come before and after it.
 */
suspend fun createPatchForDatabase(dbDef: SyncableDatabaseAccessor<*>, env: AppEnvironment, updateTimestamp: Boolean = true): Path? {
    val lastPatchWritten = dbDef.dao.getLong(LAST_PATCH_WRITTEN_KEY)?: 0
    val patchDbFile = createTempFile(env.tmpDir.toPath(), "created-patch-${dbDef.categoryName}-", ".sqlite3")

    val amountUpdated = dbDef.dao.countNewLogEntries(lastPatchWritten, dbDef.deviceId)
    if(amountUpdated == 0L) {
        Log.i(TAG, "No new entries ${dbDef.categoryName}")
        return null
    }
    // let's create empty database with correct schema first.
    createWithSchema(dbDef, patchDbFile)
    Log.i(TAG, "Creating patch for ${dbDef.categoryName}: $amountUpdated updated")
    dbDef.localDb.useWriterConnectionMarked { db ->
        // ATTACH inside the protected region: if anything fails after it, DETACH still runs (the pool has one
        // connection, and a schema left attached would fail every later sync until restart).
        db.withCleanup("PRAGMA patch.foreign_keys=ON;", "DETACH DATABASE patch") {
            db.exec("ATTACH DATABASE '$patchDbFile' AS patch")
            db.exec("PRAGMA patch.foreign_keys=OFF;")
            db.inTransaction<Unit> {
                for (tableDef in dbDef.tableDefinitions) {
                    writePatchData(this, dbDef.category, tableDef, lastPatchWritten)
                }
                // Defence in depth: the log never names an add-on row, but nothing of one may leave the device.
                stripAddonRows(this, dbDef.category, "patch")
            }
        }
    }

    val gzippedOutput = createTempFile(env.tmpDir.toPath(), "andbible-", ".tmp")
    Log.i(TAG, "Saving patch file ${dbDef.categoryName}")
    ArchiveUtils.gzipFile(patchDbFile, gzippedOutput)

    if(!env.isDebugMode) {
        FileSystem.SYSTEM.delete(patchDbFile)
    }
    if(updateTimestamp) {
        dbDef.dao.setConfig(LAST_PATCH_WRITTEN_KEY, Clock.System.now().toEpochMilliseconds())
    }
    return gzippedOutput
}

/** Opens [file] as a database of [dbDef]'s kind (creating it, or migrating it to the current schema) and closes it. */
private suspend fun createWithSchema(dbDef: SyncableDatabaseAccessor<*>, file: Path) {
    val db = dbDef.dbFactory(file.toString())
    try { db.useWriterConnection { } } finally { db.close() }
}

/**
 * Merges each gzipped patch into the local database, one transaction per patch: rows whose log entry is newer
 * than the local one are upserted or deleted, and the log entries are taken over. The sync triggers are
 * disabled (through SyncConfiguration, inside the same transaction) while the rows are written, so the merge is
 * not logged as a local change. A patch that fails is rolled back completely and the exception rethrown.
 *
 * Before the rows are read, incoming ids of natural-key rows that this device holds under another id are mapped to
 * the local ids ([aliasIncomingIds], #3906), and child rows dropped earlier are restored from a re-send
 * (`readPatchData` `restoreDropped`, [idAliasChildTables]). [mapIncomingIds] false is the behaviour of older app versions; tests use
 * it to stand for one.
 *
 * Returns the log entries the merge took over, one per row (the last patch's entry when several patches name it),
 * in patch and table order: what changed here. They carry the other device's edit times, which must not be compared
 * with this device's sync watermark (#4151).
 *
 * [onApplied] gets those entries once, after the last patch and outside the writer connection, only when any patch
 * changed something. It runs also when a later patch fails, with the patches committed before it: a retry
 * re-applies them as no-ops and would never report them. A sync whose coroutine is cancelled does not call it: the
 * databases may be on their way to a close. A timed-out cleanup statement is not a cancellation. Once, not per patch:
 * listeners rebuild views (an Android workspace switch per call) and check final rows (a reading plan reset by one
 * patch and restarted by the next stays selected).
 *
 * [inPatchTransaction] runs inside each patch's transaction, after its rows, with the patch's index among the non-null
 * [patchFiles]: what it writes commits or rolls back with the patch (the sync stores the patch's status row there).
 */
suspend fun applyPatchesForDatabase(
    dbDef: SyncableDatabaseAccessor<*>, env: AppEnvironment, vararg patchFiles: Path?, mapIncomingIds: Boolean = true,
    onApplied: suspend (List<LogEntry>) -> Unit = {},
    inPatchTransaction: suspend (patchIndex: Int) -> Unit = {},
): List<LogEntry> {
    val applied = LinkedHashMap<Triple<String, IdType, IdType>, LogEntry>()
    var failure: Throwable? = null
    try {
        for((patchIndex, gzippedPatchFile) in patchFiles.filterNotNull().withIndex()) {
            val patchDbFile = createTempFile(env.tmpDir.toPath(), "downloaded-patch-${dbDef.categoryName}-", ".sqlite3")
            Log.i(TAG, "Applying patch file ${patchDbFile.name}")
            ArchiveUtils.gunzipFile(gzippedPatchFile, patchDbFile)
            // Let's apply possible migrations first
            createWithSchema(dbDef, patchDbFile)
            // Set as soon as the patch's transaction has committed, before the cleanup statements can throw.
            var committed: List<LogEntry>? = null
            try {
                dbDef.localDb.useWriterConnectionMarked { db ->
                    // ATTACH inside the protected region, as in createPatchForDatabase.
                    db.withCleanup("PRAGMA foreign_keys=ON;", "DETACH DATABASE patch") {
                        db.exec("ATTACH DATABASE '$patchDbFile' AS patch")
                        db.exec("PRAGMA foreign_keys=OFF;")
                        try {
                            committed = db.inTransaction<List<LogEntry>> {
                                // An incoming patch never carries add-on rows (each device builds them from its own
                                // module). Should one name an add-on row, the local add-on row wins: drop it from the patch.
                                val addonRows = stripAddonRows(this, dbDef.category, "patch")
                                if (addonRows > 0) Log.w(TAG, "Ignored $addonRows add-on rows in an incoming ${dbDef.categoryName} patch")
                                val aliased = mapIncomingIds && dbDef.category.hasIdAliases
                                if (aliased) aliasIncomingIds(dbDef.category, "patch")
                                val restorable = if (aliased) dbDef.category.idAliasChildTables else emptySet()
                                buildList {
                                    for (tableDef in dbDef.tableDefinitions) {
                                        dbDef.dao.setConfig(TRIGGERS_DISABLED_KEY, true)
                                        addAll(readPatchData(this@inTransaction, tableDef, restoreDropped = tableDef.tableName in restorable))
                                        dbDef.dao.setConfig(TRIGGERS_DISABLED_KEY, false)
                                    }
                                }.also {
                                    if (dbDef.category == SyncableDatabaseDefinition.BOOKMARKS) repairPatchedBookmarks(this)
                                    inPatchTransaction(patchIndex)
                                }
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "Error occurred in applyPatchesForDatabase", e)
                            throw e
                        }
                    }
                }
            } finally {
                // Only a committed patch counts; a later patch's entry for the same row replaces the earlier one.
                // Merged also when the cleanup (foreign_keys=ON, DETACH) throws after the commit, or the committed
                // patch would go unreported and a retry would re-apply it as a no-op.
                for (e in committed.orEmpty()) {
                    val key = Triple(e.tableName, e.entityId1, e.entityId2)
                    applied.remove(key)
                    applied[key] = e
                }
            }
            if(!env.isDebugMode) {
                runCatching { FileSystem.SYSTEM.delete(patchDbFile) }
                    .onFailure { Log.w(TAG, "Could not delete ${patchDbFile.name}", it) }
            }
        }
    } catch (e: Throwable) {
        failure = e
        throw e
    } finally {
        // A cancelled sync notifies nobody: listeners start work in their own scopes, and the databases may be on
        // their way to a close (a restore sends its own databaseRestored event). Keyed on the coroutine, not the
        // failure: a timed-out cleanup throws a CancellationException with nothing cancelled, while a real
        // cancellation can surface as any exception (a SQLite error from a closing database) or none.
        if (applied.isNotEmpty() && currentCoroutineContext().isActive) {
            try {
                onApplied(applied.values.toList())
            } catch (e: Throwable) {
                // Never hide the patch failure behind a listener's.
                failure?.addSuppressed(e) ?: throw e
            }
        }
    }
    return applied.values.toList()
}

/**
 * A device with the old mapping tables sends bookmarks with the KJVA ordinals of those tables (#4471). Corrected in the
 * patch's own transaction, so that no reader or listener sees them, and not logged: nothing goes back to that device.
 */
private suspend fun repairPatchedBookmarks(db: PooledConnection) {
    if (db.queryLong("SELECT EXISTS (SELECT 1 FROM patch.BibleBookmark)") == 1L) db.repairKjvaOrdinals()
}

/** Records completion before notifying consumers. */
fun recordSyncFinished(settings: AppSettings, cloudSync: CloudSync, now: Long = Clock.System.now().toEpochMilliseconds()) {
    settings.setLong("globalLastSynchronized", now)
    cloudSync.notifySyncRunning(false)
}
