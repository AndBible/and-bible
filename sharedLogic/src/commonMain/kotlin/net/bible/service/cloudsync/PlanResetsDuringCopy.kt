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

package net.bible.service.cloudsync

import net.bible.service.db.exec
import net.bible.service.db.inTransaction
import net.bible.service.db.queryLong
import net.bible.service.db.useWriterConnectionMarked

/**
 * Deletes the rows of reading plans that the user reset during an unfinished "Copy from cloud"
 * ([COPY_CONTINUED_KEY_PREFIX], #4372) when they arrive after the reset but were last changed before it.
 *
 * The deletions are logged with the time of the reset, not of now: what the user did with the plan after the reset, here
 * or on a device that has not heard of it, is newer and stays, also when it arrives later still. The upload watermark is
 * lowered below that time, or the deletions would never be sent; entries sent again are equal to those the others have.
 */
suspend fun deletePlansResetDuringCopy(dbDef: SyncableDatabaseAccessor<*>) = dbDef.localDb.useWriterConnectionMarked { db ->
    db.inTransaction<Unit> {
        var deleted = 0L
        // The triggers would log the deletions with the time of now.
        exec("INSERT OR REPLACE INTO SyncConfiguration (keyName, booleanValue) VALUES (?, 1)", TRIGGERS_DISABLED_KEY)
        for (table in listOf("ReadingPlanStatus", "ReadingPlan")) {
            exec("""
                INSERT OR REPLACE INTO LogEntry (tableName, entityId1, entityId2, type, lastUpdated, sourceDevice)
                SELECT l.tableName, l.entityId1, l.entityId2, 'DELETE', c.longValue, ?
                FROM LogEntry l JOIN $table r ON r.id = l.entityId1 JOIN SyncConfiguration c ON c.keyName = ? || r.planCode
                WHERE l.tableName = '$table' AND l.lastUpdated < c.longValue
                """, dbDef.deviceId, COPY_CONTINUED_KEY_PREFIX)
            exec("DELETE FROM $table WHERE id IN (SELECT entityId1 FROM LogEntry WHERE tableName = '$table' AND type = 'DELETE')")
            deleted += queryLong("SELECT changes()") ?: 0L
        }
        exec("INSERT OR REPLACE INTO SyncConfiguration (keyName, booleanValue) VALUES (?, 0)", TRIGGERS_DISABLED_KEY)
        if (deleted > 0) exec("""
            UPDATE SyncConfiguration SET longValue = MIN(longValue, (SELECT MIN(longValue) - 1 FROM SyncConfiguration WHERE keyName LIKE ? || '%'))
            WHERE keyName = ? AND longValue IS NOT NULL
            """, COPY_CONTINUED_KEY_PREFIX, LAST_PATCH_WRITTEN_KEY)
    }
}
