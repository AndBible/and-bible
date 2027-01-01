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

import androidx.room3.PooledConnection
import net.bible.android.database.BookmarkDatabase
import net.bible.android.database.LogEntry
import net.bible.android.database.ReadingPlanDatabase
import net.bible.android.database.SyncableRoomDatabase
import net.bible.android.database.WorkspaceDatabase
import net.bible.android.database.AiSettingsDatabase
import net.bible.android.database.mydocument.MyDocumentDatabase
import net.bible.android.database.progress.ProgressDatabase
import net.bible.sharedcore.platform.AppSettings
import net.bible.service.db.DatabaseContainer
import net.bible.service.db.exec
import net.bible.service.db.queryLong
import net.bible.service.db.useReaderConnectionMarked
import net.bible.service.db.useWriterConnectionMarked

const val TRIGGERS_DISABLED_KEY = "triggersDisabled"
const val LAST_SYNCHRONIZED_KEY = "lastSynchronized"

enum class SyncableDatabaseDefinition {
    BOOKMARKS, WORKSPACES, READINGPLANS, MYDOCUMENTS, AI_SETTINGS, PROGRESS;
    /**
     * @param parents Tables whose delete cascades to this one, each mapped to the column that
     * holds the parent's id. A row deleted by that cascade is not logged, and patches carry
     * the row with its parent. If the parent's delete loses to a newer edit on another device,
     * the row comes back with the parent. Parents must come before this table in [tables].
     */
    class Table(
        val tableName: String,
        val idField1: String = "id",
        val idField2: String? = null,
        val parents: Map<String, String> = emptyMap(),
    )
    val filename get() = when(this) {
        BOOKMARKS -> BookmarkDatabase.dbFileName
        READINGPLANS ->ReadingPlanDatabase.dbFileName
        WORKSPACES -> WorkspaceDatabase.dbFileName
        MYDOCUMENTS -> MyDocumentDatabase.dbFileName
        AI_SETTINGS -> AiSettingsDatabase.dbFileName
        PROGRESS -> ProgressDatabase.dbFileName
    }

    val tables get() = when(this) {
        BOOKMARKS -> listOf(
            Table(
                tableName = "Label"
            ),
            Table(
                tableName = "BibleBookmark"
            ),
            Table(
                tableName = "BibleBookmarkNotes",
                idField1 = "bookmarkId",
                parents = mapOf("BibleBookmark" to "bookmarkId"),
            ),
            Table(
                tableName = "BibleBookmarkToLabel",
                idField1 = "bookmarkId",
                idField2 = "labelId",
                parents = mapOf("BibleBookmark" to "bookmarkId", "Label" to "labelId"),
            ),
            Table(
                tableName = "GenericBookmark"
            ),
            Table(
                tableName = "GenericBookmarkNotes",
                idField1 = "bookmarkId",
                parents = mapOf("GenericBookmark" to "bookmarkId"),
            ),
            Table(
                tableName = "GenericBookmarkToLabel",
                idField1 = "bookmarkId",
                idField2 = "labelId",
                parents = mapOf("GenericBookmark" to "bookmarkId", "Label" to "labelId"),
            ),
            Table(
                tableName = "StudyPadTextEntry",
                parents = mapOf("Label" to "labelId"),
            ),
            Table(
                tableName = "StudyPadTextEntryText",
                idField1 = "studyPadTextEntryId",
                parents = mapOf("StudyPadTextEntry" to "studyPadTextEntryId"),
            ),
        )
        WORKSPACES -> listOf(
            Table(tableName = "Workspace"),
            Table(tableName = "Window", parents = mapOf("Workspace" to "workspaceId")),
            Table(tableName = "PageManager", idField1 = "windowId", parents = mapOf("Window" to "windowId")),
            Table(tableName = "WorkspaceLabelOverride", idField1 = "workspaceId", idField2 = "labelId",
                parents = mapOf("Workspace" to "workspaceId")),
            Table(tableName = "GlobalTextDisplaySettings"),
        )
        READINGPLANS -> listOf(
            Table(tableName = "ReadingPlan"),
            Table(tableName = "ReadingPlanStatus"),
        )
        MYDOCUMENTS -> listOf(
            Table(tableName = "MyDocument"),
            Table(tableName = "MyDocumentPage", parents = mapOf("MyDocument" to "documentId")),
            Table(tableName = "MyDocumentPageContent", idField1 = "pageId", parents = mapOf("MyDocumentPage" to "pageId")),
            // A cache: not worth carrying with every page edit.
            Table(tableName = "AiPageCacheEntry", idField1 = "pageId"),
        )
        AI_SETTINGS -> listOf(
            Table(tableName = "LlmProviderConfig"),
            Table(tableName = "LlmConfiguredModel", parents = mapOf("LlmProviderConfig" to "providerConfigId")),
            Table(tableName = "AgentPrompt"),
            Table(tableName = "GlobalAiSettings"),
            Table(tableName = "LlmUsageRecord"),
            Table(tableName = "PromptCategory"),
            Table(tableName = "BuiltinPromptOverride"),
        )
        PROGRESS -> listOf(
            Table(tableName = "MemorizedVerse"),
            Table(tableName = "ChapterReadHistory"),
            Table(tableName = "MemorizationTarget"),
            Table(tableName = "GlobalReadingProgressSettings"),
        )
    }

    /** The key of this category's sync switch in the settings. */
    internal val syncEnabledKey get() = "sync_enable_" + name.lowercase()
    fun isSyncEnabled(settings: AppSettings) = settings.getBoolean(syncEnabledKey, false)
    fun setSyncEnabled(settings: AppSettings, value: Boolean) = settings.setBoolean(syncEnabledKey, value)
    val accessor get() = DatabaseContainer.databaseAccessorsByCategory[this]!!
    suspend fun lastSynchronized(settings: AppSettings): Long? = if (!isSyncEnabled(settings)) null else accessor.dao.getLong(LAST_SYNCHRONIZED_KEY)

    companion object {
        val ALL = arrayOf(BOOKMARKS, WORKSPACES, READINGPLANS, MYDOCUMENTS, AI_SETTINGS, PROGRESS)
        val nameToCategory = ALL.associateBy { it.name }
        val filenameToCategory = ALL.associateBy { it.filename }
    }
}

/** Forgets the cloud this database was synchronized with, as after a restore: its next sync joins afresh. The change log stays. */
internal suspend fun SyncableRoomDatabase.clearSyncState() {
    syncDao().clearSyncStatus()
    syncDao().clearSyncConfiguration()
}

class SyncableDatabaseAccessor<T: SyncableRoomDatabase>(
    var localDb: T,
    val dbFactory: (filename: String) -> T,
    private val _resetLocalDb: () -> T,
    val localDbPath: String,
    val category: SyncableDatabaseDefinition,
    val _reactToUpdates: (suspend (entries: List<LogEntry>) -> Unit)? = null,
    val deviceId: String,
    private val resetOwned: ((net.bible.service.llm.AiDatabaseLifetime.Replacement) -> T)? = null,
    /** What [reactToJoin] runs in place of [_reactToUpdates], where a join needs more than its list of changes. */
    val _reactToJoin: (suspend (applied: List<LogEntry>, complete: Boolean) -> Unit)? = null,
) {
    fun resetLocalDb() {
        localDb = _resetLocalDb()
    }

    fun resetLocalDbOwned(token: net.bible.service.llm.AiDatabaseLifetime.Replacement) {
        localDb = resetOwned?.invoke(token) ?: _resetLocalDb()
    }

    /**
     * Tells this category's listeners about the rows a sync merged in: [applied] as [applyPatchesForDatabase] returns
     * them, never a query by edit time against this device's watermark (an edit made before this device's last
     * download but uploaded after it was applied yet never reported, #4151).
     *
     * Entries stamped with this device's [deviceId] are reported too: [applied] holds only entries newer than the local
     * log's, so an own edit echoed back in a peer's patch is never in it, while rows of an earlier join of this device
     * (its old folder, or relayed by a peer, after a fetch: #4298) and of a sibling build on the same device (the same
     * identifier) really changed this database.
     */
    suspend fun reactToUpdates(applied: List<LogEntry>) {
        if (applied.isNotEmpty()) {
            _reactToUpdates?.invoke(applied)
        }
    }

    /**
     * Tells this category's listeners that a join replaced or merged the database (#4370). Unlike [reactToUpdates] also
     * with an empty [applied]: it holds only the rows of the cloud's change files, never those of its initial file.
     * [complete] is false while change files of a "Copy from cloud" are still to be applied: a row missing now may be in one.
     */
    suspend fun reactToJoin(applied: List<LogEntry>, complete: Boolean) {
        if (_reactToJoin != null) _reactToJoin.invoke(applied, complete) else _reactToUpdates?.invoke(applied)
    }

    suspend fun bytesUsed(): Long {
        return dao.totalBytesUsed()
    }
    suspend fun hasChanges(): Boolean {
        val lastSynchronized = dao.getLong(LAST_SYNCHRONIZED_KEY)?: 0
        // A lowered watermark (the re-sends of #3906) leaves own entries unsent although they are synchronized.
        return dao.countNewLogEntries(lastSynchronized, deviceId) > 0 ||
            dao.countNewLogEntries(dao.getLong(LAST_PATCH_WRITTEN_KEY) ?: Long.MAX_VALUE, deviceId) > 0 ||
            // A re-send asked for by a newly learned alias pair (R2), not started yet.
            (dao.getBoolean(ID_ALIAS_RESEND_PENDING_KEY) == true && dao.countNewLogEntries(0, deviceId) > 0)
    }

    val categoryName get() = category.name.lowercase()
    val dao get() = localDb.syncDao()
    val tableDefinitions get() = category.tables
    /** `PRAGMA user_version` of the local database. */
    suspend fun version(): Int = localDb.useReaderConnectionMarked { it.queryLong("PRAGMA user_version")!!.toInt() }
}

private suspend fun createTriggersForTable(
    db: PooledConnection,
    dbDef: SyncableDatabaseAccessor<*>,
    tableDef: SyncableDatabaseDefinition.Table,
) = tableDef.run {
    fun where(prefix: String): String =
        if(idField2 == null) {
            "entityId1 = $prefix.$idField1"
        } else {
            "entityId1 = $prefix.$idField1 AND entityId2 = $prefix.$idField2"
        }
    fun insert(prefix: String): String =
        if(idField2 == null) {
            "$prefix.$idField1,''"
        } else {
            "$prefix.$idField1,$prefix.$idField2"
        }
    val timeStampFunc = "CAST(UNIXEPOCH('subsec') * 1000 AS INTEGER)"

    val deviceId = dbDef.deviceId
    val whenCondition = """
            WHEN (SELECT count(*) FROM SyncConfiguration WHERE keyName='${TRIGGERS_DISABLED_KEY}' AND booleanValue = 1 LIMIT 1) = 0
            """.trimIndent()
    // A cascade runs after its parent row is gone, so this skips cascaded deletes only.
    val parentsExist = parents.entries.joinToString("") { (parent, column) ->
        " AND EXISTS (SELECT 1 FROM $parent WHERE id = OLD.$column)"
    }

    // Add-on collection rows are never logged (they never leave the device), whatever path writes them.
    val notAddonNew = addonRowTriggerCondition(dbDef.category, this, "NEW")
    val notAddonOld = addonRowTriggerCondition(dbDef.category, this, "OLD")

    db.exec("""
            CREATE TRIGGER IF NOT EXISTS ${tableName}_inserts AFTER INSERT ON $tableName $whenCondition$notAddonNew 
            BEGIN DELETE FROM LogEntry WHERE ${where("NEW")} AND tableName = '$tableName';
            INSERT INTO LogEntry VALUES ('$tableName', ${insert("NEW")}, 'UPSERT', $timeStampFunc, '$deviceId'); 
            END;
        """.trimIndent()
    )
    db.exec("""
            CREATE TRIGGER IF NOT EXISTS ${tableName}_updates AFTER UPDATE ON $tableName $whenCondition$notAddonOld 
            BEGIN DELETE FROM LogEntry WHERE ${where("OLD")} AND tableName = '$tableName';
            INSERT INTO LogEntry VALUES ('$tableName', ${insert("OLD")}, 'UPSERT', $timeStampFunc, '$deviceId'); 
            END;
        """.trimIndent()
    )
    db.exec("""
            CREATE TRIGGER IF NOT EXISTS ${tableName}_deletes AFTER DELETE ON $tableName $whenCondition$parentsExist$notAddonOld 
            BEGIN DELETE FROM LogEntry WHERE ${where("OLD")} AND tableName = '$tableName';
            INSERT INTO LogEntry VALUES ('$tableName', ${insert("OLD")}, 'DELETE', $timeStampFunc, '$deviceId'); 
            END;
        """.trimIndent()
    )
}

private suspend fun dropTriggersForTable(
    db: PooledConnection,
    tableDef: SyncableDatabaseDefinition.Table
) = db.run {
    exec("DROP TRIGGER IF EXISTS ${tableDef.tableName}_inserts")
    exec("DROP TRIGGER IF EXISTS ${tableDef.tableName}_updates")
    exec("DROP TRIGGER IF EXISTS ${tableDef.tableName}_deletes")
}


suspend fun createTriggers(dbDef: SyncableDatabaseAccessor<*>) = dbDef.localDb.useWriterConnectionMarked { db ->
    for(tableDef in dbDef.tableDefinitions) {
        createTriggersForTable(db, dbDef, tableDef)
    }
}

/**
 * Replaces [dbDef]'s sync triggers with the current ones (`DatabaseContainer.create` on every start): an upgraded
 * database's older triggers (e.g. without the add-on row condition) never stay.
 */
suspend fun refreshSyncTriggers(dbDef: SyncableDatabaseAccessor<*>) {
    dropTriggers(dbDef)
    createTriggers(dbDef)
}

suspend fun dropTriggers(dbDef: SyncableDatabaseAccessor<*>) = dbDef.localDb.useWriterConnectionMarked { db ->
    for(tableDef in dbDef.tableDefinitions) {
        dropTriggersForTable(db, tableDef)
    }
}
