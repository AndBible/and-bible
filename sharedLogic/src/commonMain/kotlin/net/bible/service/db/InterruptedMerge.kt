/*
 * Copyright (c) 2027 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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
import androidx.sqlite.SQLiteException
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import net.bible.service.cloudsync.LAST_PATCH_WRITTEN_KEY
import net.bible.service.cloudsync.SYNC_DEVICE_FOLDER_FILE_ID_KEY
import net.bible.service.cloudsync.SyncableDatabaseDefinition
import net.bible.service.common.AndBibleBackupManifest
import net.bible.service.common.BackupType
import net.bible.service.common.DbType
import net.bible.sharedcore.log.Log
import okio.BufferedSource
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.buffer
import okio.use
import org.crosswire.common.compress.ZipWriter
import kotlin.time.Clock

private const val TAG = "InterruptedMerge"

/**
 * The `SyncConfiguration` key that tells whose data a database holds while the copy from before a "Merge data" is beside
 * it: [MERGE_RUNNING] is in the cloud's file already when it takes the place of the device's database (`longValue`: when),
 * [MERGE_FINISHED] replaces it when the device's own rows are all in. This device's own: never uploaded.
 */
internal const val MERGE_STATE_KEY = "mergeState"
internal const val MERGE_RUNNING = "running"
internal const val MERGE_FINISHED = "finished"

/** A database that [InterruptedMergeRecovery] set aside with the user's data in it, until it is an automatic backup. */
internal const val MERGE_KEPT_INFIX = ".merge-kept-"

/** The cloud's data that the recovery took out of use: one per database, as the cloud has it too. */
internal const val MERGE_REPLACED_SUFFIX = ".merge-replaced"

internal const val MERGE_NOTE_SUFFIX = ".merge-note"

/** The automatic backups made of set-aside databases: the newest ones of each database that are kept. */
private const val KEPT_BACKUPS = 5

private const val COMPARED_AT_ONCE = 64 * 1024L

/** 1980-01-01, the first date a ZIP can have: the formats that know the time zone may not be there yet. */
private const val ZIP_DATE = 0x00210000L

/**
 * The databases that a merge of this process is working on. Their copy from before the merge belongs to it: a container
 * that is opened meanwhile (another thread, after a failed swap) must not take the merge for an interrupted one.
 */
internal object RunningMerges {
    private val paths = atomic(emptySet<String>())
    fun begin(path: String) = paths.update { it + path }
    fun end(path: String) = paths.update { it - path }
    operator fun contains(path: String) = path in paths.value
}

/** The databases [names] are missing, and their copies from before a merge could not be put back; the copies are still there. */
internal class MergeNotEndedException(names: List<String>, cause: IOException) : DatabaseFilesException(names, cause)

/** What the user is told about a recovery, and the sync switch to turn off; on the disk until both are done. */
@Serializable
internal data class MergeNote(
    val kind: Kind,
    /** The file name of the database that was set aside with the user's data in it ([MERGE_KEPT_INFIX]), if any. */
    val kept: String? = null,
    val syncOff: Boolean = false,
    /** With [Kind.KEPT]: the database set aside with the data in use after the interruption, when that is kept too. */
    val alsoKept: String? = null,
) {
    enum class Kind {
        /** The data from before the merge is back. */
        PUT_BACK,
        /** The database stayed as it was; the data from before the merge is in [kept]. */
        KEPT,
        /** The copy from before the merge cannot be read; it is kept under another name. */
        DAMAGED,
        /** The data that was put back has been reset or replaced by a restore since; what is in [kept] is still there. */
        REPLACED,
    }

    /** What is still true, or still to be done, after a reset or a restore replaced the database; null: nothing. */
    fun afterReplacement(): MergeNote? = when {
        kind != Kind.PUT_BACK -> this
        kept == null && syncOff -> null
        else -> copy(kind = Kind.REPLACED)
    }
}

/**
 * Ends the merges ("Merge data") that were cut off, with the databases of [dbDir] closed, before anything can be edited
 * (#4480). [DatabaseContainer.create] runs it, so every platform and every path that opens the databases does.
 *
 * The cloud's database takes the place of the device's at the start of a merge, and the device's own rows are only in
 * `<db>.merge-original` until its end. What is in `<db>` when that copy is found decides ([decide]):
 * - the cloud's data ([MERGE_RUNNING]): the copy is put back. The cloud's data is set aside, or, should it hold edits of
 *   this device all the same, kept as a backup;
 * - the merged data ([MERGE_FINISHED]), or the same as in the copy: the copy is of no use any more and is deleted;
 * - a merge of a version that did not mark it: the copy is put back only when the database is joined and has no edit of
 *   this device since; the database is then kept as a backup all the same, as edits made before the databases were moved
 *   to a new phone, or after the clock was set back, do not look like edits of this device. Otherwise the user may have
 *   worked with it for months (or it was reset, or replaced by an import): it stays, and the copy is kept as a backup.
 *
 * Kept databases become automatic backups ([publishKept]), which the user can restore or import on the backup screen.
 * Either way the database is left without a sync state and, through the [MergeNote], with its sync off.
 *
 * Every step is one rename, one SQLite transaction or one delete, in an order in which the next run ends up with the same
 * result wherever this one is cut off. [fs] and [beforeSql] (called before each SQL write) are test seams.
 */
internal class InterruptedMergeRecovery(
    private val dbDir: Path,
    private val deviceId: () -> String,
    private val fs: FileSystem = FileSystem.SYSTEM,
    private val beforeSql: () -> Unit = {},
) {
    private enum class Decision { NOTHING, DROP_COPY, PUT_BACK, KEEP_LIVE, COPY_IS_DAMAGED }

    /** What a look at the live database gives: [keepLive] when it has, or may have, changes made on this device since the merge began. */
    private class Found(val decision: Decision, val keepLive: Boolean = false)

    /**
     * A failure leaves that database for the next opening: its copy is still there, and nothing was lost. Only when the
     * database itself is missing then, a [MergeNotEndedException] is thrown: an opening would put an empty one in its
     * place, and the next recovery would take that for the user's.
     */
    fun recoverAll() {
        var missing: MergeNotEndedException? = null
        for (category in SyncableDatabaseDefinition.ALL) try {
            recover(category.filename)
        } catch (e: Exception) { // whatever it is, it must not keep the other databases from opening
            Log.e(TAG, "An interrupted merge of ${category.filename} cannot be ended now", e)
            if (isPending(category.filename) && !fs.exists(dbDir / category.filename)) {
                missing = MergeNotEndedException(missing?.names.orEmpty() + category.filename, e as? IOException ?: IOException(e.message, e))
            }
        }
        missing?.let { throw it }
    }

    /** Whether the copy from before a merge is still there: what the note says has not been done then. */
    fun isPending(name: String) = fs.exists(dbDir / (name + MERGE_ORIGINAL_SUFFIX))

    /**
     * Before the database [name] is deleted by the user's reset: the copy becomes a backup, as it is there only when the
     * recovery could not end the merge (the database is damaged), and then holds the only sound data. Left where it is,
     * it would take the place of the new database. Without a copy, a note not told yet is corrected ([databaseReplaced]).
     */
    fun endBeforeReset(name: String) {
        fs.delete(dbDir / (name + MERGE_PARTIAL_SUFFIX), mustExist = false)
        fs.delete(dbDir / (name + MERGE_REPLACED_SUFFIX), mustExist = false)
        if (!isPending(name)) return databaseReplaced(name)
        val copy = dbDir / (name + MERGE_ORIGINAL_SUFFIX)
        val kept = keptName(name)
        writeKeptNote(name, kept, syncOff = false)
        if (fs.exists(dbDir / "${copy.name}-journal")) fs.atomicMove(dbDir / "${copy.name}-journal", dbDir / "$kept-journal")
        fs.atomicMove(copy, dbDir / kept)
    }

    /**
     * The database [name] is no longer what its note, if any, tells about: the note must not say that the data is back.
     * With the copy still there nothing is changed: the next opening puts that back, and the note is true then.
     */
    fun databaseReplaced(name: String) {
        if (isPending(name)) return
        val note = readNote(name) ?: return
        val left = note.afterReplacement()
        if (left == null) deleteNote(name) else if (left != note) writeNote(name, left)
    }

    /** The note that the copy of [name] becomes [kept]. A database set aside before, whose note this one replaces, stays in it. */
    fun writeKeptNote(name: String, kept: String, syncOff: Boolean) {
        val earlier = readNote(name)?.run { if (kind == MergeNote.Kind.KEPT) alsoKept else this.kept }
        writeNote(name, MergeNote(MergeNote.Kind.KEPT, kept, syncOff, alsoKept = earlier?.takeIf { fs.exists(dbDir / it) }))
    }

    private fun recover(name: String) {
        val live = dbDir / name
        if (live.toString() in RunningMerges) return
        // Written before the database was touched, and not whole.
        fs.delete(dbDir / (name + MERGE_PARTIAL_SUFFIX), mustExist = false)
        val copy = dbDir / (name + MERGE_ORIGINAL_SUFFIX)
        if (!fs.exists(copy)) return
        val found = decide(live, copy)
        Log.w(TAG, "The copy of $name from before a merge is still there: ${found.decision}, keepLive=${found.keepLive}")
        when (found.decision) {
            Decision.NOTHING -> {}
            Decision.DROP_COPY -> fs.delete(copy)
            Decision.PUT_BACK -> putBack(name, live, copy, found.keepLive)
            Decision.KEEP_LIVE -> {
                val kept = keptName(name)
                writeNote(name, MergeNote(MergeNote.Kind.KEPT, kept))
                clearSyncState(live)
                fs.atomicMove(copy, dbDir / kept)
            }
            Decision.COPY_IS_DAMAGED -> {
                writeNote(name, MergeNote(MergeNote.Kind.DAMAGED))
                if (fs.exists(live)) clearSyncState(live)
                fs.atomicMove(copy, corruptTarget(copy.toString()).toPath())
            }
        }
    }

    private fun putBack(name: String, live: Path, copy: Path, keepLive: Boolean) {
        val liveExists = fs.exists(live)
        val kept = if (liveExists && keepLive) keptName(name) else null
        // Without the live file this may go on from a run that was cut off: its note names the file it set aside. A note of
        // another kind is from a reset that was cut off before the copy became the backup it names.
        val earlier = readNote(name)
        if (liveExists || earlier?.kind != MergeNote.Kind.PUT_BACK) {
            writeNote(name, MergeNote(MergeNote.Kind.PUT_BACK, kept ?: earlier?.alsoKept?.takeIf { fs.exists(dbDir / it) }))
        }
        clearSyncState(copy)
        // SQLite would replay a journal of the other database into the copy. Looking at that database has rolled it back.
        for (suffix in SIBLING_SUFFIXES) fs.delete(dbDir / (name + suffix), mustExist = false)
        val aside = dbDir / (kept ?: (name + MERGE_REPLACED_SUFFIX))
        if (liveExists) fs.atomicMove(live, aside)
        try {
            fs.atomicMove(copy, live)
        } catch (e: IOException) {
            if (liveExists) fs.atomicMove(aside, live)
            throw e
        }
    }

    private fun decide(live: Path, copy: Path): Found {
        val copyIsSound = try { requireIntactDatabase(copy.toString()); true } catch (e: DamagedDatabaseFileException) {
            Log.e(TAG, "The copy from before a merge is damaged", e)
            false
        }
        if (!fs.exists(live)) return Found(if (copyIsSound) Decision.PUT_BACK else Decision.COPY_IS_DAMAGED)
        val found = try {
            openSqlite(live.toString()).use { look(it, live, copy) }
        } catch (e: SQLiteException) {
            // A damaged database is the user's to decide on. A reset takes it away, and then the copy is put back.
            if (!isCorruptionError(e)) throw e
            return Found(Decision.NOTHING)
        }
        return if (copyIsSound || found.decision == Decision.DROP_COPY) found else Found(Decision.COPY_IS_DAMAGED)
    }

    private fun look(db: SQLiteConnection, live: Path, copy: Path): Found {
        // The app has opened, and so migrated, every database of its own: this is the cloud's file, from an old version.
        if (!db.hasTable("SyncConfiguration")) return Found(Decision.PUT_BACK, keepLive = true)
        fun config(key: String, column: String) =
            db.queryRows("SELECT $column FROM SyncConfiguration WHERE keyName = ? AND $column IS NOT NULL", key) { it.getText(0) }.firstOrNull()
        fun editedSince(time: Long) = db.hasTable("LogEntry") &&
            db.queryLong("SELECT COUNT(*) FROM LogEntry WHERE sourceDevice = ? AND lastUpdated > ?", deviceId(), time) != 0L

        when (config(MERGE_STATE_KEY, "stringValue")) {
            MERGE_FINISHED -> return Found(Decision.DROP_COPY)
            MERGE_RUNNING -> return Found(Decision.PUT_BACK, editedSince(config(MERGE_STATE_KEY, "longValue")?.toLongOrNull() ?: 0L))
        }
        // Cut off before the cloud's file came: nothing was replaced.
        if (sameContents(live, copy)) return Found(Decision.DROP_COPY)
        // The merge wrote both of these with the cloud's file; the watermark moves on with each upload, the copy's time does not.
        val watermark = config(LAST_PATCH_WRITTEN_KEY, "longValue")?.toLongOrNull()
        if (watermark == null || config(SYNC_DEVICE_FOLDER_FILE_ID_KEY, "stringValue") == null) return Found(Decision.KEEP_LIVE)
        val copied = fs.metadata(copy).lastModifiedAtMillis ?: watermark
        return if (editedSince(minOf(watermark, copied))) Found(Decision.KEEP_LIVE) else Found(Decision.PUT_BACK, keepLive = true)
    }

    private fun sameContents(a: Path, b: Path): Boolean {
        if (fs.metadata(a).size != fs.metadata(b).size) return false
        return fs.source(a).buffer().use { x -> fs.source(b).buffer().use { y -> sameBytes(x, y) } }
    }

    private fun sameBytes(a: BufferedSource, b: BufferedSource): Boolean {
        while (true) {
            a.request(COMPARED_AT_ONCE)
            val chunk = a.readByteString(minOf(COMPARED_AT_ONCE, a.buffer.size))
            if (chunk.size == 0) return b.exhausted()
            if (!b.request(chunk.size.toLong()) || b.readByteString(chunk.size.toLong()) != chunk) return false
        }
    }

    /** What a restore does to the restored database ([net.bible.service.cloudsync.clearSyncState]), without Room: it may still have to be migrated. */
    private fun clearSyncState(path: Path) = openSqlite(path.toString()).use { db ->
        beforeSql()
        db.exec("BEGIN IMMEDIATE")
        try {
            for (table in listOf("SyncStatus", "SyncConfiguration")) if (db.hasTable(table)) db.exec("DELETE FROM $table")
            db.exec("COMMIT")
        } catch (e: Throwable) {
            runCatching { db.exec("ROLLBACK") }
            throw e
        }
    }

    private fun SQLiteConnection.hasTable(name: String) =
        queryLong("SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = ?", name) != 0L

    private fun keptName(name: String) = keptName(fs, dbDir, name)

    // ---- what the user is told --------------------------------------------------------------------------------------

    private fun notePath(name: String) = dbDir / (name + MERGE_NOTE_SUFFIX)

    fun readNote(name: String): MergeNote? = readNote(notePath(name))

    fun readNote(path: Path): MergeNote? {
        if (!fs.exists(path)) return null
        return try {
            Json.decodeFromString(MergeNote.serializer(), fs.read(path) { readUtf8() })
        } catch (e: SerializationException) {
            Log.e(TAG, "Unreadable note on a merge: ${path.name}", e)
            MergeNote(MergeNote.Kind.DAMAGED)
        }
    }

    fun writeNote(name: String, note: MergeNote) {
        val part = dbDir / (name + MERGE_NOTE_SUFFIX + ".tmp")
        fs.write(part) { writeUtf8(Json.encodeToString(MergeNote.serializer(), note)) }
        fs.atomicMove(part, notePath(name))
    }

    fun deleteNote(name: String) = fs.delete(notePath(name), mustExist = false)

    // ---- the kept databases as automatic backups -------------------------------------------------------------------

    /**
     * Makes an automatic backup in [backupDir] of every kept database, named by [backupName], and deletes the database
     * then. One that fails (a full storage) stays and is tried again at the next opening. Of each database the newest
     * [KEPT_BACKUPS] are kept.
     */
    fun publishKept(backupDir: Path, backupName: (String) -> String) {
        for (kept in fs.listOrNull(dbDir).orEmpty().filter { MERGE_KEPT_INFIX in it.name && it.name.substringAfter(MERGE_KEPT_INFIX).all(Char::isDigit) }) {
            val name = kept.name.substringBefore(MERGE_KEPT_INFIX)
            val category = SyncableDatabaseDefinition.filenameToCategory[name] ?: continue
            try {
                // Rolls back what the end of the process left half written, as the ZIP gets the bytes of this one file.
                if (fs.exists(dbDir / (kept.name + "-journal"))) openSqlite(kept.toString()).use { it.queryLong("SELECT count(*) FROM sqlite_master") }
                fs.createDirectories(backupDir)
                val backup = backupDir / backupName(kept.name)
                val part = backupDir / "${backup.name}.tmp"
                ZipWriter(fs.sink(part)).use { zip ->
                    val type = DbType.entries.firstOrNull { it.name == category.name }
                    AndBibleBackupManifest(BackupType.DB_BACKUP, contains = setOfNotNull(type)).saveToZip(zip, ZIP_DATE)
                    zip.putEntry("db/$name", fs.source(kept), ZIP_DATE)
                }
                flushToDisk(fs, part)
                fs.atomicMove(part, backup)
                fs.delete(kept)
                for (suffix in SIBLING_SUFFIXES) fs.delete(dbDir / (kept.name + suffix), mustExist = false)
                val prefix = mergeBackupPrefix(name)
                fs.list(backupDir).filter { it.name.startsWith(prefix) && !it.name.endsWith(".tmp") && it != backup }
                    .sortedByDescending { it.name }.drop(KEPT_BACKUPS - 1).forEach { fs.delete(it) }
            } catch (e: Exception) {
                Log.e(TAG, "${kept.name} is not an automatic backup yet", e)
            }
        }
    }

    companion object {
        internal fun mergeBackupPrefix(dbFileName: String) = "mergeBackup-${dbFileName.removeSuffix(".sqlite3")}-"

        /** A free name in [dbDir] for a set-aside database [name]. */
        fun keptName(fs: FileSystem, dbDir: Path, name: String): String {
            var time = Clock.System.now().toEpochMilliseconds()
            while (fs.exists(dbDir / "$name$MERGE_KEPT_INFIX$time")) time++
            return "$name$MERGE_KEPT_INFIX$time"
        }

        /** The automatic backup that the kept database [keptName] becomes. */
        fun backupName(keptName: String, host: DatabaseHost): String {
            val time = host.formatTimestamp(keptName.substringAfter(MERGE_KEPT_INFIX).toLong(), "yyyyMMdd-HHmmss-SSS", deviceLocale = false)
            return "${mergeBackupPrefix(keptName.substringBefore(MERGE_KEPT_INFIX))}$time${host.databaseBackupSuffix}"
        }

        /** The recovery of the app's own databases. */
        fun ofApp(): InterruptedMergeRecovery {
            val host = DatabaseContainer.host
            return InterruptedMergeRecovery(host.databasePath(OLD_MONOLITHIC_DATABASE_NAME).toPath().parent!!, { host.deviceIdentifier })
        }
    }
}
