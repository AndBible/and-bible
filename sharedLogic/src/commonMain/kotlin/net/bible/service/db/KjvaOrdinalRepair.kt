/*
 * Copyright (c) 2026-2027 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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

import androidx.room3.PooledConnection
import kotlinx.coroutines.CancellationException
import net.bible.android.common.toV11n
import net.bible.android.database.BookmarkDatabase
import net.bible.android.database.bookmarks.KJVA
import net.bible.service.cloudsync.TRIGGERS_DISABLED_KEY
import net.bible.sharedcore.log.Log
import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.passage.VerseRange
import org.crosswire.jsword.versification.system.Versifications

private const val TAG = "KjvaOrdinalRepair"

private class StoredRange(val rowId: Long, val start: Int, val end: Int, val kjvStart: Int, val kjvEnd: Int)

/**
 * Recomputes the stored KJVA ordinals of the Bible bookmarks that begin or end on a verse whose mapping was corrected
 * ([KjvaMappingChanges], #4471, #4449), from each bookmark's own versification and ordinals, which stay as they are.
 * Returns the number of bookmarks changed. Call it inside a write transaction.
 *
 * The change is silent: no log entry and no new `lastUpdatedOn`, so it is never sent to other devices. Logged, it would
 * carry the time of the repair and win over an older edit of the bookmark that another device has not uploaded yet.
 * Every device with the corrected tables computes the same values itself.
 *
 * Safe to repeat, and repeated on purpose: a device with the old tables, a backup, an import or an add-on collection can
 * bring former values at any time, so nothing records that the repair was done. Without such rows it only reads.
 */
internal suspend fun PooledConnection.repairKjvaOrdinals(): Int {
    val wrong = queryRows("SELECT DISTINCT v11n FROM main.BibleBookmark") { it.getText(0) }
        .filter { it in KjvaMappingChanges.versifications }
        .flatMap { wrongKjvaRanges(it) }
    if (wrong.isEmpty()) return 0
    withSyncTriggersOff {
        for ((rowId, range) in wrong) {
            exec(
                "UPDATE main.BibleBookmark SET kjvOrdinalStart = ?, kjvOrdinalEnd = ? WHERE rowid = ?",
                range.start.ordinal, range.end.ordinal, rowId,
            )
        }
    }
    Log.i(TAG, "Recomputed the KJVA ordinals of ${wrong.size} bookmarks")
    return wrong.size
}

/** The row id and the correct KJVA range of the bookmarks of [versification] on a changed verse that store another one. */
private suspend fun PooledConnection.wrongKjvaRanges(versification: String): List<Pair<Long, VerseRange>> {
    val v11n = Versifications.instance().getVersification(versification) ?: return emptyList()
    val changed = KjvaMappingChanges.changedOrdinals(versification).flatMap { ordinal ->
        // A range may begin or end at a chapter's verse 0, which is mapped as its verse 1.
        if (Verse(v11n, ordinal).verse == 1) listOf(ordinal - 1, ordinal) else listOf(ordinal)
    }.joinToString(",")
    return queryRows(
        "SELECT rowid, ordinalStart, ordinalEnd, kjvOrdinalStart, kjvOrdinalEnd FROM main.BibleBookmark " +
            "WHERE v11n = ? AND (ordinalStart IN ($changed) OR ordinalEnd IN ($changed))", versification,
    ) { StoredRange(it.getLong(0), it.getInt(1), it.getInt(2), it.getInt(3), it.getInt(4)) }
        // An impossible range (a damaged row) gives nothing to compute from.
        .filter { it.start in 0..it.end && it.end <= v11n.maximumOrdinal() }
        .mapNotNull { row ->
            // As BibleBookmarkWithNotes computes them from its verse range. One row that cannot be converted must not stop a sync.
            val range = runCatching { VerseRange(v11n, Verse(v11n, row.start), Verse(v11n, row.end)).toV11n(KJVA) }
                .onFailure { Log.w(TAG, "No KJVA range for $versification ${row.start}-${row.end}", it) }.getOrNull()
            if (range == null || range.start.ordinal == row.kjvStart && range.end.ordinal == row.kjvEnd) null else row.rowId to range
        }
}

/**
 * Runs [block] without the sync triggers, like a merge of a patch; leaves them off when they already were. Only inside a
 * transaction: when [block] fails, its rollback is what turns them on again.
 */
private suspend fun PooledConnection.withSyncTriggersOff(block: suspend () -> Unit) {
    suspend fun set(off: Boolean) =
        exec("INSERT OR REPLACE INTO main.SyncConfiguration (keyName, booleanValue) VALUES (?, ?)", TRIGGERS_DISABLED_KEY, off)
    if (queryLong("SELECT booleanValue FROM main.SyncConfiguration WHERE keyName = ?", TRIGGERS_DISABLED_KEY) == 1L) return block()
    set(true)
    block()
    set(false)
}

/**
 * [repairKjvaOrdinals] in a transaction of its own, for a database file that was just opened: at app start, after a restore
 * and after a "Copy from cloud". A failure is only logged: the bookmarks are intact without it, the next start tries again,
 * and it must keep nobody out of the app or undo a finished copy.
 */
internal suspend fun repairStoredKjvaOrdinals(db: BookmarkDatabase) {
    try {
        db.useWriterConnectionMarked { connection -> connection.inTransaction<Int> { repairKjvaOrdinals() } }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(TAG, "Recomputing the KJVA ordinals of bookmarks failed", e)
    }
}
