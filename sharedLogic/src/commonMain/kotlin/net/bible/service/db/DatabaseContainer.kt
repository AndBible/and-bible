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
package net.bible.service.db

import androidx.annotation.VisibleForTesting
import net.bible.sharedcore.log.Log
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlin.concurrent.Volatile
import androidx.room3.RoomDatabase
import androidx.room3.useWriterConnection
import net.bible.android.database.BookmarkDatabase
import net.bible.android.database.DocumentSyncDatabase
import net.bible.android.database.IdType
import net.bible.android.database.LogEntry
import net.bible.android.database.LogEntryTypes
import net.bible.sharedcore.event.EventSource
import net.bible.sharedcore.event.Events
import net.bible.android.database.OldMonolithicAppDatabase
import net.bible.android.database.REPO_DATABASE_VERSION
import net.bible.android.database.ReadingPlanDatabase
import net.bible.android.database.RepoDatabase
import net.bible.android.database.SETTINGS_DATABASE_VERSION
import net.bible.android.database.SettingsDatabase
import net.bible.android.database.SyncableRoomDatabase
import net.bible.android.database.TemporaryDatabase
import net.bible.android.database.AiSettingsDatabase
import net.bible.android.database.AI_SETTINGS_DATABASE_VERSION
import net.bible.android.database.WorkspaceDatabase
import net.bible.android.database.progress.ProgressDatabase
import net.bible.android.control.progress.ProgressControl
import net.bible.android.database.progress.PROGRESS_DATABASE_VERSION
import net.bible.android.database.mydocument.MyDocumentDatabase
import net.bible.android.database.mydocument.MY_DOCUMENT_DATABASE_VERSION
import net.bible.android.database.migrations.BOOKMARK_DATABASE_VERSION
import net.bible.android.database.migrations.DatabaseSplitMigrations
import net.bible.android.database.migrations.READING_PLAN_DATABASE_VERSION
import net.bible.android.database.migrations.WORKSPACE_DATABASE_VERSION
import net.bible.android.database.migrations.bookmarkMigrations
import net.bible.android.database.migrations.aiSettingsMigrations
import net.bible.android.database.migrations.myDocumentMigrations
import net.bible.android.database.migrations.progressMigrations
import net.bible.android.database.migrations.oldMonolithicAppDatabaseMigrations
import net.bible.android.database.migrations.readingPlanMigrations
import net.bible.android.database.migrations.workspacesMigrations
import net.bible.android.database.temporaryMigrations
import net.bible.android.control.backup.INCOMPLETE_BACKUP_SUFFIX
import net.bible.android.control.backup.isIncompleteBackup
import net.bible.android.control.readingplan.CurrentReadingPlan
import net.bible.sharedlogic.settings.DatabaseAppSettings
import net.bible.service.cloudsync.SyncableDatabaseDefinition
import net.bible.service.cloudsync.SyncableDatabaseAccessor
import net.bible.service.cloudsync.clearSyncState
import net.bible.service.cloudsync.createTriggers
import net.bible.service.cloudsync.dropTriggers
import net.bible.service.cloudsync.refreshSyncTriggers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import net.bible.sharedcore.settings.store.SettingsStore
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath

const val OLD_MONOLITHIC_DATABASE_NAME = "andBibleDatabase.db"
private const val TEMPORARY_DOWNLOAD_DB_FILENAME = "temporary.sqlite3"
private const val TEMPORARY_CHOOSE_DB_FILENAME = "choose-document.sqlite3"
private const val DOCUMENT_SYNC_DB_FILENAME = "document-sync.sqlite3"

private const val TAG = "DbContainer"

val ALL_DB_FILENAMES = arrayOf(
    BookmarkDatabase.dbFileName,
    ReadingPlanDatabase.dbFileName,
    WorkspaceDatabase.dbFileName,
    RepoDatabase.dbFileName,
    SettingsDatabase.dbFileName,
    AiSettingsDatabase.dbFileName,
    MyDocumentDatabase.dbFileName,
    ProgressDatabase.dbFileName
)

class DataBaseNotReady: Exception()

class DatabaseContainer private constructor() {
    // The six syncable databases below are @Volatile (D1 final review I2): CloudSync's first sync swaps a field
    // (resetXDb) from an IO thread while other threads read it, and a stale read would reach the closed instance,
    // which under Room 3 throws instead of reopening.
    fun getBookmarkDb(filename: String = BookmarkDatabase.dbFileName) = buildAppDatabase<BookmarkDatabase>(filename, *bookmarkMigrations)

    @Volatile var bookmarkDb: BookmarkDatabase = getBookmarkDb()
    fun resetBookmarkDb(): BookmarkDatabase {
        bookmarkDb.close()
        bookmarkDb = getBookmarkDb()
        return bookmarkDb
    }

    fun getReadingPlanDb(filename: String = ReadingPlanDatabase.dbFileName) =
        buildAppDatabase<ReadingPlanDatabase>(filename, *readingPlanMigrations)

    @Volatile var readingPlanDb: ReadingPlanDatabase = getReadingPlanDb()
    fun resetReadingPlanDb(): ReadingPlanDatabase {
        readingPlanDb.close()
        readingPlanDb = getReadingPlanDb()
        return readingPlanDb
    }

    fun getWorkspaceDb(filename: String = WorkspaceDatabase.dbFileName) =
        buildAppDatabase<WorkspaceDatabase>(filename, *workspacesMigrations)

    @Volatile var workspaceDb: WorkspaceDatabase = getWorkspaceDb()

    fun resetWorkspaceDb(): WorkspaceDatabase {
        workspaceDb.close()
        workspaceDb = getWorkspaceDb()
        return workspaceDb
    }

    fun getMyDocumentDb(filename: String = MyDocumentDatabase.dbFileName) =
        buildAppDatabase<MyDocumentDatabase>(filename, *myDocumentMigrations)

    @Volatile var myDocumentDb: MyDocumentDatabase = getMyDocumentDb()

    fun resetMyDocumentDb(): MyDocumentDatabase {
        myDocumentDb.close()
        myDocumentDb = getMyDocumentDb()
        return myDocumentDb
    }

    fun getAiSettingsDb(filename: String = AiSettingsDatabase.dbFileName) =
        buildAppDatabase<AiSettingsDatabase>(filename, *aiSettingsMigrations)

    @Volatile var aiSettingsDb: AiSettingsDatabase = getAiSettingsDb()

    @VisibleForTesting
    fun resetAiSettingsDbOwned(token: net.bible.service.llm.AiDatabaseLifetime.Replacement): AiSettingsDatabase {
        aiLifetime.requireOwner(token)
        aiSettingsDb.close()
        aiSettingsDb = getAiSettingsDb()
        return aiSettingsDb
    }

    fun getProgressDb(filename: String = ProgressDatabase.dbFileName) =
        buildAppDatabase<ProgressDatabase>(filename, *progressMigrations)

    @Volatile var progressDb: ProgressDatabase = getProgressDb()

    fun resetProgressDb(): ProgressDatabase {
        progressDb.close()
        progressDb = getProgressDb()
        return progressDb
    }

    val downloadDocumentsDb: TemporaryDatabase =
        buildAppDatabase<TemporaryDatabase>(TEMPORARY_DOWNLOAD_DB_FILENAME, *temporaryMigrations)

    val chooseDocumentsDb: TemporaryDatabase =
        buildAppDatabase<TemporaryDatabase>(TEMPORARY_CHOOSE_DB_FILENAME, *temporaryMigrations)

    val documentSyncDb: DocumentSyncDatabase =
        buildAppDatabase<DocumentSyncDatabase>(DOCUMENT_SYNC_DB_FILENAME)

    val repoDb: RepoDatabase =
        buildAppDatabase<RepoDatabase>(RepoDatabase.dbFileName)

    val settingsDb: SettingsDatabase =
        buildAppDatabase<SettingsDatabase>(SettingsDatabase.dbFileName)

    /** Visible only so a test can occupy the writer thread; not for production use. */
    @VisibleForTesting
    val settingsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    /** Settings cache for this container instance; a new container (restore/reset) reloads from disk. */
    val settingsStore: SettingsStore = SettingsStore(
        RoomSettingsBackend(settingsDb), settingsScope,
        onWriteError = { w, e -> Log.e(TAG, "Settings write failed for key ${w.key}", e) },
    )

    // Computed, not captured: the resetXDb() functions (a first cloud sync swapping in the downloaded file) replace
    // the instances, and a captured array would keep vacuuming/closing the closed old one (a closed Room 3 database
    // throws) while never closing the live one.
    private val backedUpDatabases get() = arrayOf(bookmarkDb, readingPlanDb, workspaceDb, repoDb, settingsDb, myDocumentDb, aiSettingsDb, progressDb)
    // documentSyncDb is intentionally NOT backed up or vacuumed (device-local, sign-out-scoped cache),
    // but it must still be closed by closeAll() on reset()/restore — otherwise the old Room handle
    // leaks and the next container opens a second handle to the same file (SQLite lock risk).
    private val allDatabases get() = arrayOf(*backedUpDatabases, downloadDocumentsDb, chooseDocumentsDb, documentSyncDb)

    /** Keyed by the file name each database was built with; the current instances (see [backedUpDatabases]). */
    val dbByFilename: Map<String, RoomDatabase> get() = mapOf(
        BookmarkDatabase.dbFileName to bookmarkDb,
        ReadingPlanDatabase.dbFileName to readingPlanDb,
        WorkspaceDatabase.dbFileName to workspaceDb,
        RepoDatabase.dbFileName to repoDb,
        SettingsDatabase.dbFileName to settingsDb,
        MyDocumentDatabase.dbFileName to myDocumentDb,
        AiSettingsDatabase.dbFileName to aiSettingsDb,
        ProgressDatabase.dbFileName to progressDb,
        TEMPORARY_DOWNLOAD_DB_FILENAME to downloadDocumentsDb,
        TEMPORARY_CHOOSE_DB_FILENAME to chooseDocumentsDb,
        DOCUMENT_SYNC_DB_FILENAME to documentSyncDb,
    )

    @VisibleForTesting
    suspend fun sync() {
        // we are not using WAL mode any more, but it does not hurt either. Just in case we switch back to WAL.
        allDatabases.forEach { it.useWriterConnectionMarked { c -> c.exec("PRAGMA wal_checkpoint(FULL)") } }
    }

    @VisibleForTesting
    suspend fun vacuum() {
        backedUpDatabases.forEach {
            it.useWriterConnectionMarked { c -> c.exec("VACUUM;") }
        }
    }

    /**
     * Closes one database by file name ahead of its file being replaced or deleted. For the settings database
     * the settings store is flushed first, so no write still queued is lost or lands in the replaced file.
     *
     * A Room 3 database never reopens after `close()`: a DAO call on it afterwards throws `IllegalStateException`
     * ("Database is closed"); a call already under way when the close lands gets `androidx.sqlite.SQLiteException`
     * (SQLITE_MISUSE, "Connection pool is closed"), which code catching `SQLiteException` around a database call
     * (e.g. `insertOr`, which returns -1) swallows silently. Between this call and the `reset` that builds a new
     * container (the restore flow's hazard window), a DAO call on the closed database (a settings write from another
     * thread reaching the store's writer, a UI save) throws instead of reaching either file; settings writes made
     * then are logged by the store's `onWriteError` and dropped.
     * Closing an already closed database is a no-op, so `closeAll` after this is safe.
     * Call it inside [closingForReplaceOwned], together with the file change and [resetOwned]: uses made with [keepOpen]
     * then wait through the whole window.
     */
    suspend fun closeForReplaceOwned(fileName: String, token: net.bible.service.llm.AiDatabaseLifetime.Replacement) {
        aiLifetime.requireOwner(token)
        if (fileName == SettingsDatabase.dbFileName) settingsStore.flush()
        useGate.closing { dbByFilename[fileName]?.close() }
    }

    /**
     * Flushes the settings store, cancels its writer and closes every database. Setting writes made by other
     * threads between the flush/scope-cancel and `_instance = null` update only the old store's memory and are
     * dropped (a closed Room 3 database does not reopen). The window is milliseconds, and restore paths already
     * treat writes there as a hazard. Databases already closed by `closeForReplace` are closed again harmlessly.
     */
    @VisibleForTesting
    suspend fun closeAllOwned(token: net.bible.service.llm.AiDatabaseLifetime.Replacement) {
        aiLifetime.requireOwner(token)
        // Flush BEFORE cancelling the scope: writes still queued at cancel are dropped.
        settingsStore.flush()
        useGate.closing { synchronized(Companion) { closeDatabasesAfterFlush() } } // L1-common-ok: atomicfu lock
    }

    private fun closeDatabasesAfterFlush() {
        settingsScope.cancel()
        allDatabases.forEach { it.close() }
    }

    companion object : SynchronizedObject() {
        /**
         * Opens the container in the one order that matters: interrupted restore, interrupted cloud merges, corruption
         * check, backup, orphan delete, legacy split, construct, trigger setup, settings load. Throws [CorruptDatabasesException] for damaged user-data files
         * (#4112). Suspends instead of blocking; the host's `openContainer` bridges it.
         */
        suspend fun create(): DatabaseContainer {
            // #4421: before anything looks at the files, as a restore that was cut off may have moved them aside.
            undoInterruptedRestore()
            // #4480: before anything can be edited, whether sync is on or off.
            withContext(Dispatchers.IO) {
                try { endInterruptedMerges() } catch (e: DatabaseFilesException) { throw stuck(e.names, e) }
            }
            // #4112: a damaged user-data file is reported before anything (backup, migration, Room) touches it.
            checkForCorruptDatabases()
            var container: DatabaseContainer? = null
            try {
                backupDatabaseIfNeeded()
                // The cloud-document cache DB was renamed to document-sync.sqlite3; drop the orphaned file.
                if (!host.isRunningTests) host.deleteDatabase("cloud-documents-cache.sqlite3")
                migrateOldDatabaseIfNeeded()
                container = DatabaseContainer()
                if (!host.isRunningTests) {
                    for (dbDef in getDatabaseAccessorFactories(container).map { it.invoke() }) {
                        refreshSyncTriggers(dbDef)
                    }
                    repairStoredKjvaOrdinals(container.bookmarkDb)
                }
                container.settingsStore.load()
                turnSyncOffAfterInterruptedMerges(container)
                return container
            } catch (e: Exception) {
                // Nothing this failed open built may stay open: the recovery (reset, restore) and the checks below
                // work on closed files, and a later open must not meet a second handle.
                try { container?.let { synchronized(Companion) { it.closeDatabasesAfterFlush() } } } // L1-common-ok: atomicfu lock
                catch (closeError: Exception) { Log.w(TAG, "Closing after a failed open failed", closeError) }
                if (e is CancellationException) throw e
                // The file checks read whole databases: never on the caller's (possibly Main) thread.
                throw withContext(Dispatchers.IO) { damageFoundLater(e) } ?: e
            }
        }

        /**
         * #4421: databases that a cut-off restore moved aside and that cannot be put back are reported like damaged ones:
         * the hosts then offer a report, Backup & Restore and the reset, and no empty database takes their place.
         */
        private fun undoInterruptedRestore() {
            val dbDir = host.databasePath(OLD_MONOLITHIC_DATABASE_NAME).toPath().parent!!
            try {
                DatabaseFileReplacement.recoverInterruptedReplacement(dbDir)
            } catch (e: IOException) {
                Log.e(TAG, "An interrupted restore cannot be undone", e)
                val names = (e as? DatabaseFilesException)?.names ?: ALL_DB_FILENAMES.toList()
                throw stuck(names, e)
            }
            DatabaseFileReplacement.deletePartialCopies(dbDir)
        }

        private fun stuck(names: List<String>, e: IOException) =
            CorruptDatabasesException(names.map { CorruptDatabase(it, host.databasePath(it)) }, e)

        /** #4480: puts the data from before every merge that was cut off back; what it set aside becomes automatic backups. */
        private fun endInterruptedMerges() = InterruptedMergeRecovery.ofApp().run {
            recoverAll()
            publishKept(host.dbBackupPath.toPath()) { InterruptedMergeRecovery.backupName(it, host) }
        }

        /** #4480: the switch is in another database, so a [MergeNote] remembers it until it is off; the user is told later. */
        private suspend fun turnSyncOffAfterInterruptedMerges(container: DatabaseContainer) {
            val merges = InterruptedMergeRecovery.ofApp()
            for (category in SyncableDatabaseDefinition.ALL) try {
                val note = merges.readNote(category.filename)?.takeUnless { it.syncOff } ?: continue
                container.settingsStore.setBoolean(category.syncEnabledKey, false)
                container.settingsStore.flush()
                merges.writeNote(category.filename, note.copy(syncOff = true))
            } catch (e: IOException) {
                Log.e(TAG, "The sync of $category could not be turned off after an interrupted merge", e)
            }
        }

        /**
         * For work on the database files of [dbDir] outside the container (a backup or a reset with the databases
         * closed): undoes a restore that was cut off (#4421) and ends cut-off merges (#4480). Does nothing while they are open, as opening them did it.
         * Throws an [IOException] when that is not possible ([MergeNotEndedException] for a merge); the files are then not
         * what the user takes them for.
         */
        internal fun recoverInterruptedReplacement(dbDir: Path) = synchronized(Companion) { // L1-common-ok: atomicfu lock
            if (_instance == null) {
                DatabaseFileReplacement.recoverInterruptedReplacement(dbDir)
                endInterruptedMerges()
            }
        }

        /**
         * Opens, and so migrates, the restored database [fileName] at [path] once and closes it again: the check of a
         * restore made with the databases closed (#4421). Only this one file, as another one may be the damaged data
         * that the user is recovering from. Throws what the opening throws. With [clearSyncState] the sync state that came
         * with the backup goes in the same opening (#4447).
         */
        internal suspend fun openOnce(fileName: String, path: String, clearSyncState: Boolean = false) {
            val db: RoomDatabase = when (fileName) {
                BookmarkDatabase.dbFileName -> buildAppDatabase<BookmarkDatabase>(path, *bookmarkMigrations)
                ReadingPlanDatabase.dbFileName -> buildAppDatabase<ReadingPlanDatabase>(path, *readingPlanMigrations)
                WorkspaceDatabase.dbFileName -> buildAppDatabase<WorkspaceDatabase>(path, *workspacesMigrations)
                RepoDatabase.dbFileName -> buildAppDatabase<RepoDatabase>(path)
                SettingsDatabase.dbFileName -> buildAppDatabase<SettingsDatabase>(path)
                AiSettingsDatabase.dbFileName -> buildAppDatabase<AiSettingsDatabase>(path, *aiSettingsMigrations)
                MyDocumentDatabase.dbFileName -> buildAppDatabase<MyDocumentDatabase>(path, *myDocumentMigrations)
                ProgressDatabase.dbFileName -> buildAppDatabase<ProgressDatabase>(path, *progressMigrations)
                else -> throw IllegalStateException("Unknown database file: $fileName")
            }
            try {
                db.useWriterConnection { }
                if (clearSyncState) (db as? SyncableRoomDatabase)?.clearSyncState()
            } finally { db.close() }
        }

        /**
         * #4112: SQLite corruption that the early schema read cannot see (a damaged table page or an index that
         * disagrees with its table, found by a migration, the settings load or another query in [create]) as the same
         * [CorruptDatabasesException], naming the user-data files that [isDamaged] (`PRAGMA integrity_check`) finds
         * damaged. When no file can be named, every existing user-data file is a suspect
         * ([CorruptDatabase.confirmed] false), so the recovery still appears. Null for any other failure.
         */
        @VisibleForTesting
        internal fun damageFoundLater(e: Throwable, isDamaged: (String) -> Boolean = ::isDamagedDatabase): CorruptDatabasesException? {
            if (e.corruptDatabasesOrNull() != null) return null
            if (generateSequence(e) { it.cause.takeIf { c -> c !== it } }.none(::isCorruptionError)) return null
            val damaged = USER_DATA_DB_FILENAMES.mapNotNull { name ->
                host.databasePath(name).takeIf(isDamaged)?.let { CorruptDatabase(name, it) }
            }.ifEmpty {
                USER_DATA_DB_FILENAMES.mapNotNull { name ->
                    host.databasePath(name).takeIf { FileSystem.SYSTEM.exists(it.toPath()) }
                        ?.let { CorruptDatabase(name, it, confirmed = false) }
                }
            }
            if (damaged.isEmpty()) return null
            return CorruptDatabasesException(damaged, e).also {
                Log.e(TAG, "Damaged database file(s) found while opening: ${damaged.joinToString { d -> d.fileName + if (d.confirmed) "" else " (suspect)" }}", it)
            }
        }

        /**
         * The damaged user-data databases ([USER_DATA_DB_FILENAMES]) in the database directory, or an empty list.
         * Reads only; nothing is moved.
         */
        fun findCorruptDatabases(): List<Pair<CorruptDatabase, Throwable>> =
            USER_DATA_DB_FILENAMES.mapNotNull { name ->
                val path = host.databasePath(name)
                confirmedCorruption(path)?.let { CorruptDatabase(name, path) to it }
            }

        private fun checkForCorruptDatabases() {
            val corrupt = findCorruptDatabases()
            if (corrupt.isEmpty()) return
            val error = CorruptDatabasesException(corrupt.map { it.first }, corrupt.first().second)
            Log.e(TAG, "Damaged database file(s): ${corrupt.joinToString { it.first.fileName }}", error)
            throw error
        }

        /**
         * The user's "reset damaged data" choice (#4112): each of [databases] that is still damaged is moved, with its
         * siblings, to `<name>.corrupt-<timestamp>` (never deleted), so the next [create] recreates it empty. A file
         * that is healthy again (restored meanwhile) or missing is left alone; a suspect ([CorruptDatabase.confirmed]
         * false: no check could see its damage) is moved whenever it exists. When a cut-off restore could not be undone
         * (#4421), that is given up first: its folder, with every file in it, is kept under such a name too. Returns the new names of the moved files.
         * Throws [CorruptDatabaseResetException] when a damaged file cannot be moved ([moveAside] is the test seam).
         * Call with the databases closed (a failed [create] closes what it opened).
         */
        fun resetCorruptDatabases(
            databases: List<CorruptDatabase>,
            moveAside: (String) -> String? = { moveCorruptAside(it) },
        ): List<String> = try {
            databases.firstOrNull()?.let { db ->
                try {
                    DatabaseFileReplacement.setStuckReplacementAside(db.path.toPath().parent!!) { corruptTarget(it.toString()).toPath() }
                } catch (e: IOException) {
                    throw CorruptDatabaseResetException(db, e)
                }
            }
            databases.mapNotNull { db ->
                val stillToMove = if (db.confirmed) isDamagedDatabase(db.path) else FileSystem.SYSTEM.exists(db.path.toPath())
                if (!stillToMove) return@mapNotNull null
                // First: cut off in between, the file would be gone and a repeated reset would not get here.
                try { InterruptedMergeRecovery.ofApp().databaseReplaced(db.fileName) } catch (e: IOException) {
                    Log.e(TAG, "The note on a merge of ${db.fileName} could not be corrected", e)
                }
                val moved = moveAside(db.path) ?: throw CorruptDatabaseResetException(db, null)
                Log.w(TAG, "User reset damaged database ${db.fileName}; kept as $moved")
                moved
            }
        } finally {
            // Only after the files moved: an open on another thread (a settings observer) that scanned them before the
            // move remembers damage that no longer exists, and every later access would rethrow it.
            forgetCorruption()
        }

        /**
         * The last [CorruptDatabasesException] that opening [instance] threw (#4112). Later accesses rethrow it instead
         * of checking every file again (a cold widget or media-button process would otherwise re-scan the files on
         * each access, some on Main), until [forgetCorruption]: a retry ([openAskingOnCorruption], the hosts' retry), a
         * reset ([resetCorruptDatabases]) or a restore (every [replacingDatabases] block). Written only under the
         * companion lock, like the open that sets it.
         */
        @Volatile private var corruptionFound: CorruptDatabasesException? = null

        /** Lets the next [instance] access look at the files again (#4112: after a reset, a restore, or a retry). */
        fun forgetCorruption() { synchronized(Companion) { corruptionFound = null } } // L1-common-ok: atomicfu lock

        private fun getOldDatabase(): OldMonolithicAppDatabase =
            buildAppDatabase<OldMonolithicAppDatabase>(OLD_MONOLITHIC_DATABASE_NAME, *oldMonolithicAppDatabaseMigrations, *host.legacyMonolithicMigrations)

        private suspend fun migrateOldDatabaseIfNeeded() {
            val oldDbFile = host.databasePath(OLD_MONOLITHIC_DATABASE_NAME)
            if(FileSystem.SYSTEM.exists(oldDbFile.toPath())) {
                for (name in host.databaseList().filterNot { it == OLD_MONOLITHIC_DATABASE_NAME }) {
                    host.deleteDatabase(name)
                }
                // Room opens the old file only to run its legacy migrations; its connection must be closed
                // before the split reopens the same file outside Room.
                getOldDatabase().apply {
                    try { useWriterConnection { } } finally { close() }
                }
                openSqlite(oldDbFile).use {
                    val migrations = DatabaseSplitMigrations(it) { name -> host.databasePath(name) }
                    migrations.migrateAll()
                }
                deleteAppDatabase(OLD_MONOLITHIC_DATABASE_NAME) // the file, any journal/WAL leftovers and Room's .lck
            }
        }

        /** [create]'s safety backup of the databases it is about to upgrade. */
        internal fun backupDatabaseIfNeeded() {
            if(host.isRunningTests) return
            removeIncompleteBackups()
            val oldDb = host.databasePath(OLD_MONOLITHIC_DATABASE_NAME)
            if(FileSystem.SYSTEM.exists(oldDb.toPath())) {
                backupOldDatabase(oldDb)
            } else {
                backupNewDatabaseIfNeeded()
            }
        }

        private fun backupOldDatabase(oldDb: String) {
            val dbVersion = readUserVersion(oldDb)
            Log.i(TAG, "backupping old database of version $dbVersion)")
            val backupPath = host.dbBackupPath
            val timeStamp = host.formatTimestamp(kotlin.time.Clock.System.now().toEpochMilliseconds(), "yyyyMMdd-HHmmss", deviceLocale = true)
            copyOverwriting(oldDb.toPath(), backupPath.toPath() / "dbBackup-$dbVersion-$timeStamp.db")
        }

        private fun backupNewDatabaseIfNeeded() {
            Log.i(TAG, "backupDatabaseIfNeeded")
            val versions = ALL_DB_FILENAMES.map { userVersionOrZero(host.databasePath(it)) }

            val maxVersions = ALL_DB_FILENAMES.map { maxDatabaseVersion(it) }
            val needBackup = maxVersions != versions

            if(needBackup) {
                // Not makeDatabaseBackupFile: with ready cleared it would skip its vacuum and checkpoint anyway.
                val backupZipFile = withReadyCleared { host.zipDatabaseFilesForUpgradeBackup()?.toPath() }
                backupZipFile ?: return
                val versionString = versions.joinToString("-")
                Log.i(TAG, "backupping database of version $versionString (current: ${maxVersions.joinToString("-") })")
                val backupPath = host.dbBackupPath
                val timeStamp = host.formatTimestamp(kotlin.time.Clock.System.now().toEpochMilliseconds(), "yyyyMMdd-HHmmss", deviceLocale = true)
                val backupFile = backupPath.toPath() / "dbBackup-${host.applicationVersionNumber}-$versionString-$timeStamp${host.databaseBackupSuffix}"
                try {
                    copyOverwriting(backupZipFile, backupFile)
                } finally {
                    deleteBackupFileQuietly(backupZipFile)
                }
            }
        }

        /**
         * Copies [source] to [target], creating the parent directory and replacing an existing target. The copy is made
         * under another name and renamed when whole, so a full storage leaves no [target] that looks like a backup
         * (#4465).
         */
        private fun copyOverwriting(source: Path, target: Path) {
            val fs = backupFileSystem
            target.parent?.let { fs.createDirectories(it) }
            val incomplete = "$target$INCOMPLETE_BACKUP_SUFFIX".toPath()
            try {
                fs.copy(source, incomplete)
                fs.atomicMove(incomplete, target)
            } catch (t: Throwable) {
                deleteBackupFileQuietly(incomplete)
                throw t
            }
        }

        /** Removes the copies that a killed process left half made. */
        private fun removeIncompleteBackups() {
            val leftovers = backupFileSystem.listOrNull(host.dbBackupPath.toPath()).orEmpty()
            leftovers.filter { isIncompleteBackup(it.name) }.forEach { deleteBackupFileQuietly(it) }
        }

        /** A failed clean-up is only logged: it must not hide the error that made it necessary. */
        private fun deleteBackupFileQuietly(path: Path) {
            try {
                backupFileSystem.delete(path, mustExist = false)
            } catch (e: IOException) {
                Log.w(TAG, "Could not delete $path", e)
            }
        }

        /** Test seam: where the safety backups are copied, so a test can make the storage full. */
        @VisibleForTesting internal var backupFileSystem: FileSystem = FileSystem.SYSTEM

        /** The platform side of the container; installed once at startup by [installHost]. */
        @Volatile private var _host: DatabaseHost? = null
        val host: DatabaseHost get() = _host ?: throw IllegalStateException("DatabaseHost not installed")

        fun installHost(host: DatabaseHost) { _host = host }

        val aiLifetime = net.bible.service.llm.AiDatabaseLifetime()
        @Volatile var ready: Boolean = false

        private val _readingPlansSynced = EventSource<List<LogEntry>>()
        /** Fires on the sync thread after a cloud sync applied reading-plan changes (replaces `ReadingPlansUpdatedViaSyncEvent`). */
        val readingPlansSynced: Events<List<LogEntry>> get() = _readingPlansSynced

        /**
         * MyDocument [entries] a sync applied. Not [complete]: change files of a "Copy from cloud" are still to be
         * applied, so a document without a row may be in one of them.
         */
        data class MyDocumentsSynced(val entries: List<LogEntry>, val complete: Boolean = true)

        private val _myDocumentsSynced = EventSource<MyDocumentsSynced>()
        /**
         * Fires on the sync thread after a cloud sync applied MyDocument changes.
         * Not reset between tests: the `MyDocumentBookManager` object subscribes once per JVM.
         */
        val myDocumentsSynced: Events<MyDocumentsSynced> get() = _myDocumentsSynced

        private var _workspacesSynced = EventSource<List<LogEntry>>()
        /** Fires on the sync thread after a cloud sync applied workspace changes (replaces the retired WorkspacesUpdatedViaSyncEvent bus event). */
        val workspacesSynced: Events<List<LogEntry>> get() = _workspacesSynced
        private var _databaseRestored = EventSource<Unit>()
        /** A restore or a sync sign-in replaced the databases; the reading host reloads (replaces the retired MainBibleAfterRestore bus event). */
        val databaseRestored: Events<Unit> get() = _databaseRestored
        fun notifyDatabaseRestored() {
            _databaseRestored.emit(Unit)
        }
        @VisibleForTesting fun emitWorkspacesSyncedForTest(entries: List<LogEntry>) = _workspacesSynced.emit(entries)
        @VisibleForTesting fun resetPhase8StreamsForTest() { _workspacesSynced = EventSource(); _databaseRestored = EventSource() }

        private var _bookmarksSynced = EventSource<List<LogEntry>>()
        /**
         * Fires on the sync thread after a cloud sync applied bookmark-database changes (replaces
         * `BookmarksUpdatedViaSyncEvent`). Subscribers: [BookmarkControl] (queues the DAO reads and the
         * re-emitted domain changes on its `"bookmark-sync"` [net.bible.sharedcore.platform.OrderedLauncher]
         * key, so they arrive asynchronously, in sync order, off the sync thread) and the bookmarks list (on main).
         */
        val bookmarksSynced: Events<List<LogEntry>> get() = _bookmarksSynced
        /** Drops every subscriber; returns the replaced source for [restoreBookmarksSyncedForTest]. */
        @VisibleForTesting fun resetBookmarksSyncedForTest(): EventSource<List<LogEntry>> =
            _bookmarksSynced.also { _bookmarksSynced = EventSource() }
        @VisibleForTesting fun restoreBookmarksSyncedForTest(source: EventSource<List<LogEntry>>) { _bookmarksSynced = source }

        /**
         * Fix batch 5 §1.1. True while a restore has database files closed or overwritten. A save in
         * that window writes into a closed or replaced file.
         */
        private val replaceDepth = atomic(0)

        /**
         * Held closed by every replace after its workspace drain, so install-row writes of `BookInstallWatcher`
         * neither run under a restore nor are lost to it; writes submitted meanwhile run after it ends.
         */
        val writeGate = DatabaseWriteGate()

        /** Every close of an open container's databases goes through this; short uses are made with [keepOpen]. */
        internal val useGate = DatabaseUseGate()

        /**
         * Runs the DAO calls of [block] so that no restore, reset or sync closes the databases under them, which would
         * crash the process natively. Waits only for a close, never for a whole replace. Resolve the DAO inside
         * [block]; the rules for the block are those of [DatabaseUseGate.use].
         */
        suspend fun <T> keepOpen(block: suspend () -> T): T = useGate.use(block)

        /**
         * One close for a whole file replacement: [block] closes the databases, changes the files and retires or reopens
         * what it closed, and no [keepOpen] block runs before all of that is done. Otherwise a held-back write would meet
         * the closed database, which stays published in between, and be lost (#4388). When [block] fails, the container is
         * dropped for the same reason. Local database and file work only: every reader of the databases waits for it.
         */
        internal suspend fun <T> closingForReplaceOwned(token: net.bible.service.llm.AiDatabaseLifetime.Replacement, block: suspend () -> T): T {
            aiLifetime.requireOwner(token)
            return useGate.closing {
                try { block() } catch (e: Throwable) {
                    try { dropInstanceWithoutOpeningOwned(token) } catch (dropFailure: Throwable) { e.addSuppressed(dropFailure) }
                    throw e
                }
            }
        }

        /** Whether a close of the databases runs or waits for the [keepOpen] blocks. */
        @VisibleForTesting
        val closingForTest: Boolean get() = useGate.closingForTest
        /** Backs [replaceEpoch]; atomic because CloudSync categories replace concurrently. */
        private val replaceEpochCounter = atomic(0L)

        /** Batch 6 §1.2: true while ANY replace is running; replaces can nest and overlap. */
        val replacing: Boolean get() = replaceDepth.value > 0

        /**
         * Bumped by every [replacingDatabases]. A repository loaded before the bump holds pre-restore
         * state and must not save it over the restored database ([WindowRepository.saveIntoDb]) until
         * it has reloaded. Deliberately NOT bumped by `reset`: tests reset between classes (C1).
         */
        val replaceEpoch: Long get() = replaceEpochCounter.value

        private val myDocumentsCopyCounter = atomic(0L)

        /**
         * Grows when a "Copy from cloud" puts the cloud's My Documents in place of this device's, in this process: a text
         * from before it is not an edit of the pages there now ([net.bible.service.sword.mydocument.MyDocumentBookManager]).
         * It grows twice, before the old database closes and after the new one is open, so nothing read or written in
         * between counts as current afterwards. A merge does not count: it puts this device's rows back.
         */
        val myDocumentsCopies: Long get() = myDocumentsCopyCounter.value
        internal fun countMyDocumentsCopy() { myDocumentsCopyCounter.incrementAndGet() }

        /** Every BackupControl path that closes, copies over or deletes database files runs inside this. */
        suspend fun <T> replacingDatabases(block: suspend (net.bible.service.llm.AiDatabaseLifetime.Replacement) -> T): T {
            // #4101: the epoch bump of the replace freezes workspace saves and the replace ends in a workspace reload
            // from the database, so state only in memory (the reading position after navigation) would be lost even
            // when the replace never touches the workspaces database (a Bookmarks join, a single-database restore or
            // reset). Save it first, BEFORE replacement admission: the save hops to Main, and Main may itself be
            // blocked waiting for that admission (ReadingAppInit.hasStoredCipherKeyAtEdge). A replace already running
            // has frozen saves; its reload brings the repository back, so there is nothing to save then.
            if (!replacing) host.persistLiveWorkspace()
            return aiLifetime.replace { replacingDatabasesOwned(it, block) }
        }

        /** Test seam: called when a restore starts waiting for the workspace write queue. */
        @VisibleForTesting
        var onWorkspaceDrainEntered: (() -> Unit)? = null

        private suspend fun drainWorkspaceWrites() {
            onWorkspaceDrainEntered?.invoke()
            host.awaitWorkspacePersisted()
        }

        /** Nested replacement must pass the active owner's token; independent calls queue at admission. */
        suspend fun <T> replacingDatabases(
            token: net.bible.service.llm.AiDatabaseLifetime.Replacement?,
            block: suspend (net.bible.service.llm.AiDatabaseLifetime.Replacement) -> T,
        ): T = if (token == null) replacingDatabases(block)
        else aiLifetime.replace(token) { replacingDatabasesOwned(it, block) }

        private suspend fun <T> replacingDatabasesOwned(
            token: net.bible.service.llm.AiDatabaseLifetime.Replacement,
            block: suspend (net.bible.service.llm.AiDatabaseLifetime.Replacement) -> T,
        ): T {
            aiLifetime.requireOwner(token)
            replaceDepth.incrementAndGet()
            replaceEpochCounter.incrementAndGet()
            var completed = false
            var gateClosed = false
            try {
                // No new workspace write passes its guard from here on; one that already did may still be
                // mid-DAO-call, so let it finish before the files are touched. The restore never runs inside
                // the "workspace" key (queued blocks are plain DAO calls), so this cannot wait on itself.
                drainWorkspaceWrites()
                // Install-row writes already running finish first; later ones wait at the gate until the finally below.
                writeGate.closeAndDrain()
                gateClosed = true
                return block(token).also { completed = true }
            } finally {
                // F115: a block that throws or is cancelled mid-copy may leave `_instance` holding a database it
                // closed. Drop it before the depth falls, so the reload reopens from disk.
                try {
                    if (!completed) kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { dropInstanceWithoutOpeningOwned(token) }
                } finally {
                    // #4112: the files may have been replaced (a restore), so remembered damage no longer holds.
                    forgetCorruption()
                    try { if (gateClosed) writeGate.open() } finally { replaceDepth.decrementAndGet() }
                }
            }
        }

        /** Tests share one JVM: `DatabaseResetter.resetDatabase()` calls this so no epoch leaks into the next class (C1). */
        @VisibleForTesting
        fun forgetReplacesForTest() { corruptionFound = null; onWorkspaceDrainEntered = null; writeGate.resetForTest(); useGate.resetForTest(); replaceDepth.value = 0; replaceEpochCounter.value = 0L; myDocumentsCopyCounter.value = 0L; containerFactory = { host.openContainer() } }

        /** Test seam: lets a test make opening the container throw (a migration failing after a restore). */
        @VisibleForTesting
        var containerFactory: () -> DatabaseContainer = { host.openContainer() }

        /**
         * Failure-path variant of `reset`: closes only an instance that already exists (the test bridge builds on
         * this). A restore whose migration threw must not build a container just to close it. Also the old
         * monolithic restore's close before its snapshot (F120).
         *
         * [whileClosed] runs with every database closed and no other thread able to open the container meanwhile: the
         * moves of a restore and of its undo happen there (#4421).
         */
        suspend fun dropInstanceWithoutOpeningOwned(
            token: net.bible.service.llm.AiDatabaseLifetime.Replacement,
            whileClosed: (() -> Unit)? = null,
        ) {
            aiLifetime.requireOwner(token)
            val current = synchronized(Companion) { _instance } // L1-common-ok: atomicfu lock
            try { current?.settingsStore?.flush() }
            finally {
                useGate.closing { synchronized(Companion) { // L1-common-ok: atomicfu lock
                    try { current?.closeDatabasesAfterFlush() }
                    finally {
                        if (_instance === current) _instance = null
                        if (whileClosed != null) {
                            // One that another thread opened since [current] was read.
                            try { _instance?.closeDatabasesAfterFlush() } finally { _instance = null; whileClosed() }
                        }
                    }
                } }
            }
        }

        /**
         * Test-only: forgets the current instance WITHOUT closing it and returns it; never builds one. The caller
         * closes it later (`closeAll`). Used by the test application's after-test net, which must not close
         * databases that a finished test's background work (a document render on Dispatchers.Default) may still be
         * using: a closed Room 3 database throws instead of reopening, and the exception would surface as an
         * uncaught coroutine exception in an unrelated later test.
         */
        @VisibleForTesting
        fun detachInstanceForTest(): DatabaseContainer? = synchronized(Companion) { _instance.also { _instance = null } } // L1-common-ok: atomicfu lock

        /**
         * Runs [block] with [ready] cleared, and restores it however [block] ends. The clearing makes
         * `makeDatabaseBackupFile` skip vacuum/sync, which would otherwise re-enter [instance] mid-
         * construction; without the `finally`, a throwing backup left `ready = false` forever and
         * every later settings read silently answered its default (fix batch 1 §2.7). The failure
         * itself propagates: no migration without the safety-net backup (maintainer decision).
         */
        @VisibleForTesting
        inline fun <T> withReadyCleared(block: () -> T): T {
            ready = false
            try { return block() } finally { ready = true }
        }

        /**
         * Opens the databases for use: what `StartupActivity.initializeDatabase` has always done
         * inline. Also the Welcome flow's entry when its host was restored after process death and
         * never passed through StartupActivity (fix batch 1 §2.6). Opening the DB is not
         * `initializeApp`, so a Welcome host stays "uninitialised" in slice 8's sense.
         */
        fun openForUse(): DatabaseContainer {
            ready = true
            return try {
                instance
            } catch (e: Throwable) {
                // E.g. CorruptDatabasesException (#4112): the host's recovery (Backup & Restore) runs with the databases
                // closed. The one place that clears [ready] after a failed open, under the lock that publishes an open
                // container: an open that succeeded meanwhile on another thread is never undone.
                synchronized(Companion) { if (_instance == null) ready = false } // L1-common-ok: atomicfu lock
                throw e
            }
        }
        @Volatile private var _instance: DatabaseContainer? = null
        /** Whether the databases are open; never opens them. */
        internal val isOpen: Boolean get() = _instance != null
        /** Whether [container] is still the open instance; never opens one. */
        internal fun isOpen(container: DatabaseContainer): Boolean = _instance === container
        val instance: DatabaseContainer get() {
            if(!ready && !host.isRunningTests) throw DataBaseNotReady()
            return _instance ?: synchronized(Companion) { // L1-common-ok: atomicfu lock
                _instance ?: try {
                    corruptionFound?.let { throw it }
                    containerFactory()
                } catch (e: Exception) {
                    if (e !== corruptionFound) Log.e(TAG, "Can't open database", e)
                    e.corruptDatabasesOrNull()?.let { corruptionFound = it }
                    throw e
                }
                    .also {
                        _instance = it
                        host.migrateOldSettingsKeys()
                    }
            }
        }

        /**
         * Persists queued settings writes; call before a path that ends the process (`exitProcess`). No-op if the
         * database is not open; never builds a container and never throws. With [timeoutMs] it gives up waiting
         * after that long (the crash handler: a dying process must not hang on a stuck writer; the wait for the
         * writer is a cancellable await, so the timeout takes effect).
         */
        fun flushSettingsBeforeExit(timeoutMs: Long? = null) {
            if (!ready) return
            host.flushSettingsBeforeExit(_instance?.settingsStore, timeoutMs)
        }

        suspend fun sync() = instance.sync()
        suspend fun vacuum() = instance.vacuum()
        suspend fun resetOwned(token: net.bible.service.llm.AiDatabaseLifetime.Replacement) {
            aiLifetime.requireOwner(token)
            val current = synchronized(Companion) { // L1-common-ok: atomicfu lock
                try { instance }
                catch (e: DataBaseNotReady) { Log.i(TAG, "Can't close, database not ready"); null }
            }
            current?.settingsStore?.flush()
            // Keep native close and publication atomic with respect to container construction.
            // Only the suspendable settings flush is outside the original monitor contract.
            useGate.closing { synchronized(Companion) { // L1-common-ok: atomicfu lock
                current?.closeDatabasesAfterFlush()
                if (_instance === current) _instance = null
            } }
        }

        fun maxDatabaseVersion(filename: String): Int = when(filename) {
            BookmarkDatabase.dbFileName -> BOOKMARK_DATABASE_VERSION
            ReadingPlanDatabase.dbFileName -> READING_PLAN_DATABASE_VERSION
            WorkspaceDatabase.dbFileName -> WORKSPACE_DATABASE_VERSION
            RepoDatabase.dbFileName -> REPO_DATABASE_VERSION
            SettingsDatabase.dbFileName -> SETTINGS_DATABASE_VERSION
            AiSettingsDatabase.dbFileName -> AI_SETTINGS_DATABASE_VERSION
            MyDocumentDatabase.dbFileName -> MY_DOCUMENT_DATABASE_VERSION
            ProgressDatabase.dbFileName -> PROGRESS_DATABASE_VERSION
            else -> throw IllegalStateException("Unknown database file: $filename")
        }

        val databaseAccessorFactories get() = getDatabaseAccessorFactories(instance)
        val databaseAccessors get() = databaseAccessorFactories.map { it.invoke() }

        val databaseAccessorsByCategory get() = databaseAccessors.associateBy { it.category }
        fun getDatabaseAccessorFactories(container: DatabaseContainer): List<() -> SyncableDatabaseAccessor<*>> = container.run {
            val reactToPlans: suspend (List<LogEntry>) -> Unit = {
                CurrentReadingPlan(
                    DatabaseAppSettings({ settingsStore }, { true }),
                ).reconcile(readingPlanDb.readingPlanDao())
                _readingPlansSynced.emit(it)
            }
            listOf(
                { SyncableDatabaseAccessor(
                    deviceId = host.deviceIdentifier,
                    localDb = bookmarkDb,
                    dbFactory = { n -> getBookmarkDb(n) }, _resetLocalDb = { resetBookmarkDb() },
                    localDbPath = host.databasePath(BookmarkDatabase.dbFileName),
                    category = SyncableDatabaseDefinition.BOOKMARKS,
                    _reactToUpdates = { entries ->
                        _bookmarksSynced.emit(entries)
                    },
                ) },
                { SyncableDatabaseAccessor(
                    deviceId = host.deviceIdentifier,
                    localDb = workspaceDb,
                    dbFactory = { n -> getWorkspaceDb(n) }, _resetLocalDb = { resetWorkspaceDb() },
                    localDbPath = host.databasePath(WorkspaceDatabase.dbFileName),
                    category = SyncableDatabaseDefinition.WORKSPACES,
                    _reactToUpdates = {
                        _workspacesSynced.emit(it)
                    },
                ) },
                { SyncableDatabaseAccessor(
                    deviceId = host.deviceIdentifier,
                    localDb = readingPlanDb,
                    dbFactory = { n -> getReadingPlanDb(n) },
                    _resetLocalDb = { resetReadingPlanDb() },
                    localDbPath = host.databasePath(ReadingPlanDatabase.dbFileName),
                    category = SyncableDatabaseDefinition.READINGPLANS,
                    _reactToUpdates = reactToPlans,
                    // The selected plan may be in a change file not applied yet: checked (and told) only when all are.
                    _reactToJoin = { applied, complete -> if (complete) reactToPlans(applied) },
                )
                },
                { SyncableDatabaseAccessor(
                    deviceId = host.deviceIdentifier,
                    localDb = myDocumentDb,
                    dbFactory = { n -> getMyDocumentDb(n) },
                    _resetLocalDb = { resetMyDocumentDb() },
                    localDbPath = host.databasePath(MyDocumentDatabase.dbFileName),
                    category = SyncableDatabaseDefinition.MYDOCUMENTS,
                    _reactToUpdates = { _myDocumentsSynced.emit(MyDocumentsSynced(it)) },
                    // Every document counts as changed: the initial file's rows are not in the applied list.
                    _reactToJoin = { applied, complete ->
                        val listed = applied.filter { it.tableName == "MyDocument" }.mapTo(HashSet()) { it.entityId1 }
                        _myDocumentsSynced.emit(MyDocumentsSynced(applied + myDocumentDb.myDocumentDao().allDocuments().filter { it.id !in listed }.map {
                            LogEntry("MyDocument", it.id, IdType.empty(), LogEntryTypes.UPSERT, 0L, host.deviceIdentifier)
                        }, complete))
                    },
                ) },
                { SyncableDatabaseAccessor(
                    deviceId = host.deviceIdentifier,
                    localDb = aiSettingsDb,
                    dbFactory = { n -> getAiSettingsDb(n) },
                    _resetLocalDb = { error("AI settings database resets only through resetOwned (replacingDatabases)") },
                    localDbPath = host.databasePath(AiSettingsDatabase.dbFileName),
                    category = SyncableDatabaseDefinition.AI_SETTINGS,
                    resetOwned = { token -> resetAiSettingsDbOwned(token) },
                ) },
                { SyncableDatabaseAccessor(
                    deviceId = host.deviceIdentifier,
                    localDb = progressDb,
                    dbFactory = { n -> getProgressDb(n) },
                    _resetLocalDb = { resetProgressDb() },
                    localDbPath = host.databasePath(ProgressDatabase.dbFileName),
                    category = SyncableDatabaseDefinition.PROGRESS,
                    _reactToUpdates = { ProgressControl.onSynced(it) },
                    _reactToJoin = { applied, _ -> ProgressControl.onSynced(applied, joined = true) },
                ) },
            )
        }

    }
}

