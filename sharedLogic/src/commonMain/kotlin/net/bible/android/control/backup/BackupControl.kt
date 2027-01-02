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

import net.bible.sharedcore.ui.dialog.plainTextToHtml
import net.bible.sharedcore.platform.files.isDiskFull
import androidx.room3.useWriterConnection
import okio.use
import net.bible.service.sword.knowledgegraph.isKnowledgeGraph
import net.bible.sharedcore.ui.dialog.DialogAnswer
import net.bible.sharedcore.ui.dialog.toAnswers
import kotlinx.coroutines.IO
import net.bible.sharedcore.platform.files.BackupFileSniffer
import okio.FileSystem
import okio.Buffer
import okio.Path
import okio.IOException
import okio.Path.Companion.toPath
import okio.Sink
import okio.Source
import okio.buffer
import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.encodeUtf8
import net.bible.sharedcore.platform.files.PickedSource
import net.bible.sharedcore.platform.files.DeliveryDestinations
import net.bible.sharedcore.platform.files.SaveOrShare
import net.bible.sharedcore.platform.files.DeliveryResult
import net.bible.sharedcore.platform.files.BackupFileType
import net.bible.sharedcore.platform.CoreStrings

import net.bible.android.control.document.DocumentChanges
import net.bible.sharedcore.log.Log
import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.bible.android.database.OLD_DATABASE_VERSION
import net.bible.android.database.SyncableRoomDatabase
import net.bible.service.db.ALL_DB_FILENAMES
import net.bible.service.installzip.moduleArchiveTargetName
import net.bible.service.db.DatabaseContainer
import net.bible.service.db.DatabaseFileReplacement
import net.bible.service.db.DatabaseFilesException
import net.bible.service.db.hasSupportedSchemaFormat
import net.bible.service.db.DatabaseContainer.Companion.maxDatabaseVersion
import net.bible.service.db.DamagedDatabaseFileException
import net.bible.service.db.isCorruptionError
import net.bible.service.db.requireIntactDatabase
import androidx.sqlite.SQLiteException
import net.bible.service.db.OLD_MONOLITHIC_DATABASE_NAME
import net.bible.service.db.readUserVersion
import net.bible.service.download.isPseudoBook
import net.bible.service.sword.mydocument.isMyDocument
import net.bible.service.cloudsync.CloudSync
import net.bible.service.cloudsync.SyncableDatabaseDefinition
import net.bible.service.common.safeZipEntryPath
import net.bible.service.common.ANDBIBLE_BACKUP_MANIFEST_FILENAME
import net.bible.service.common.AndBibleBackupManifest
import net.bible.service.common.BackupType
import net.bible.service.common.DbType
import net.bible.service.common.dosDateTime
import net.bible.sharedcore.platform.DateTimeFormats
import org.crosswire.common.compress.GzipStreams
import org.crosswire.common.compress.ZipReader
import org.crosswire.common.compress.ZipWriter
import org.koin.mp.KoinPlatform
import kotlin.time.Clock
import net.bible.service.db.bookmarksDbStats
import net.bible.service.db.deleteAppDatabase
import net.bible.service.db.exec
import net.bible.service.db.openSqlite
import net.bible.android.database.SettingsDatabase
import net.bible.service.cloudsync.clearSyncState
import net.bible.service.db.MergeNotEndedException
import net.bible.service.db.setUnfinishedMergeAside
import net.bible.service.db.importDatabaseFile
import net.bible.service.sword.dbPath
import net.bible.service.sword.backgroundimage.addManuallyInstalledBackgroundImageBooks
import net.bible.service.sword.backgroundimage.backgroundImageFile
import net.bible.service.sword.backgroundimage.isBackgroundImageModule
import net.bible.service.sword.csvprompt.addManuallyInstalledCsvPromptBooks
import net.bible.service.sword.epub.addManuallyInstalledEpubBooks
import net.bible.service.sword.epub.newEpubStagingDir
import net.bible.service.sword.epub.releaseEpubStagingDir
import net.bible.service.sword.epub.sweepStaleEpubStagingDirs
import net.bible.service.sword.epub.publishStagedEpub
import net.bible.service.sword.epub.epubDir
import net.bible.service.sword.epub.isManuallyInstalledEpub
import net.bible.service.sword.esword.addManuallyInstalledESwordBooks
import net.bible.service.sword.esword.isManuallyInstalledESwordBook
import net.bible.service.sword.mybible.addManuallyInstalledMyBibleBooks
import net.bible.service.sword.mybible.MyBibleVersificationStore
import net.bible.service.sword.mybible.MYBIBLE_VERSIFICATION_SUFFIX
import net.bible.service.sword.mybible.migrateLegacyMyBibleModules
import net.bible.service.sword.mybible.SqliteBackend as MyBibleSqliteBackend
import org.crosswire.common.activate.Activator
import org.crosswire.jsword.book.sword.SwordBook
import org.crosswire.jsword.versification.system.Versifications
import net.bible.service.sword.mybible.isManuallyInstalledMyBibleBook
import net.bible.service.sword.mysword.addManuallyInstalledMySwordBooks
import net.bible.service.sword.mysword.isManuallyInstalledMySwordBook
import net.bible.service.sword.ttf.addManuallyInstalledTtfBooks
import net.bible.service.sword.ttf.isManuallyInstalledTtf
import net.bible.service.sword.ttf.ttfFile
import net.bible.sharedcore.settings.SettingsItem
import net.bible.sharedcore.ui.dialog.AppDialogController
import net.bible.sharedcore.ui.dialog.AppDialogRequest
import net.bible.sharedcore.ui.dialog.AppDialogResult
import net.bible.sharedlogic.util.realPath
import org.crosswire.common.util.NetUtil
import org.crosswire.common.util.KUri
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.BookCategory
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.sword.SwordBookDriver
import org.crosswire.jsword.book.sword.SwordBookMetaData
import org.crosswire.jsword.book.sword.SwordBookPath
import org.crosswire.jsword.book.sword.SwordConstants

const val DATABASE_BACKUP_SUFFIX = ".abdb.zip"
const val MODULE_BACKUP_SUFFIX = ".abmd.zip"

const val DATABASE_BACKUP_NAME = "AndBibleDatabaseBackup$DATABASE_BACKUP_SUFFIX"
const val MODULE_BACKUP_NAME = "AndBibleModulesBackup$MODULE_BACKUP_SUFFIX"

const val ZIP_MIMETYPE = "application/zip"

/**
 * Two selected books have different files at the same module backup entry [entryName]; the archive cannot hold
 * both, so the backup is not written.
 */
class ModuleBackupConflict(val entryName: String, val first: ModuleBackupSource, val second: ModuleBackupSource) :
    IOException("Module backup entry $entryName differs between $first and $second") {
    /** The realistic case is one module installed in two SWORD roots: same name, so the version and folder tell them apart. */
    fun userMessage(strings: CoreStrings): String =
        strings.backupModulesConflict(first.describe(strings), second.describe(strings), entryName)
}

/** A book whose files go into a module backup: its name, its conf `Version` (if any) and the folder the entries are relative to. */
data class ModuleBackupSource(val bookName: String, val version: String?, val folder: String) {
    fun describe(strings: CoreStrings): String =
        if (version != null) strings.backupModulesConflictBook(bookName, version, folder)
        else strings.somethingWithParenthesis(bookName, folder)
}

private val SQLITE_MAGIC = "SQLite format 3\u0000".encodeUtf8()
private val GZIP_MAGIC = "1f8b".decodeHex()

/**
 * The normalized filesystem path of a book [location], or null when it is not a plain `file:` path (a non-file
 * scheme, a UNC authority, a query or a fragment: [NetUtil.toPath] throws for those). Such a location cannot
 * overlap any extracted file, so callers skip it instead of aborting the whole backup/restore (#4226).
 */
@VisibleForTesting internal fun bookLocationPathOrNull(location: KUri): Path? =
    runCatching { NetUtil.toPath(location).normalized().withPlatformSeparators() }
        .onFailure { Log.w("BackupControl", "Ignoring unusable book location $location", it) }
        .getOrNull()

/**
 * [dir] must be an absolute, existing directory; the URI gets a trailing '/' like `File.toURI()`.
 * The `file:` [KUri] of the existing directory [dir], with the trailing slash that marks a directory: what
 * `NetUtilJvm.getURI(File)` (`File.toURI()`) returns for it, built the way jsword's common code builds directory
 * URIs. Used as the library root of newly extracted SWORD books.
 */
@VisibleForTesting fun directoryKUri(dir: Path): KUri {
    return NetUtil.fileKUri(dir, directory = true)
}


/** What to do with the result of the save/share picker (F125). */
@VisibleForTesting enum class PickerOutcome { CANCELLED, FAILED, DONE }

/** Interprets the picker result: a cancelled save picker is neither an error nor a success. */
@VisibleForTesting fun pickerOutcome(result: DeliveryResult): PickerOutcome = when (result) {
    DeliveryResult.CANCELLED -> PickerOutcome.CANCELLED
    DeliveryResult.FAILED, DeliveryResult.DISK_FULL,
    DeliveryResult.FAILED_INCOMPLETE, DeliveryResult.DISK_FULL_INCOMPLETE -> PickerOutcome.FAILED
    DeliveryResult.DELIVERED -> PickerOutcome.DONE
}

/**
 * Which destination dialog to run. Branches on whether a chooser was SUPPLIED, never on what it
 * returned: a chooser returning null means the user cancelled, and must abort the export rather
 * than fall through to the platform dialog asking the same question again (the C1 whole-branch
 * review defect — an elvis on the chooser's RESULT cannot tell "no chooser" apart from "chooser
 * ran and was cancelled", so Cancel on the Compose dialog re-opened the platform one). Internal so
 * [net.bible.android.view.activity.backup.SaveOrShareDestinationTest] can pin this contract
 * directly, without booting an Activity.
 */
@VisibleForTesting suspend fun resolveDestination(
    chooseDestination: (suspend () -> SaveOrShare?)?,
    platformPrompt: suspend () -> SaveOrShare?,
): SaveOrShare? = if (chooseDestination != null) chooseDestination() else platformPrompt()

/** A database restore failed, or one that was cut off could not be undone; [message] is for the user (#4421). */
class RestoreFailedException(message: String, cause: Throwable) : Exception(message, cause)

class BackupControl(
    private val dialogs: AppDialogController,
    private val strings: CoreStrings,
    private val env: net.bible.sharedcore.platform.AppEnvironment,
    private val settings: net.bible.sharedcore.platform.AppSettings,
    private val windowControl: net.bible.android.control.page.window.WindowControl,
    private val cloudSync: CloudSync,
    private val notifier: net.bible.sharedcore.platform.UserNotifier,
    private val dirs: net.bible.sharedcore.platform.AppDirectories = KoinPlatform.getKoin().get(),
) {
    // AppDialogRequest.Options ids for askIfRestoreOrImport (D8-1).
    private val RESTORE_VALUE = "restore"
    private val IMPORT_VALUE = "import"

    // AppDialogRequest.Options ids for saveOrShare's platformPrompt fallback (Task 24 Step 2).
    private val SHARE_VALUE = "share"
    private val SAVE_VALUE = "save"

    /**
     * `saveOrShare`'s `platformPrompt` (Task 24 Step 2): an owner-less `AppDialogController` sheet
     * in place of the old `android.app.AlertDialog`, for the callers that pass no `chooseDestination`
     * (NavHostComposeActivity supplies its own for the rest, via `askDestination()`). Visible for tests, not
     * private, so `BackupControlTest` can pin the mapping directly without driving the whole export
     * flow (`activity.awaitIntent` etc.).
     */
    @VisibleForTesting suspend fun classicDestinationPrompt(
        promptTitle: String,
        promptMessage: String,
        destinations: DeliveryDestinations = DeliveryDestinations.SHARE_AND_PHONE_STORAGE,
    ): SaveOrShare? {
        // Nothing to choose between (#4027): go straight to the save dialog.
        if (destinations == DeliveryDestinations.SAVE_ONLY) return SaveOrShare.SAVE
        val saveLabel = when (destinations) {
            DeliveryDestinations.SHARE_AND_FILES -> strings.backupSaveToFiles
            else -> strings.backupPhoneStorage
        }
        val result = dialogs.await(
            AppDialogRequest.Options(
                title = promptTitle,
                message = promptMessage,
                options = listOf(
                    SettingsItem.Choice(SHARE_VALUE, strings.share),
                    SettingsItem.Choice(SAVE_VALUE, saveLabel),
                ).toAnswers(),
                dismissText = null,
                asActionSheet = true,
            ),
        )
        return when ((result as? AppDialogResult.Selected)?.value) {
            SHARE_VALUE -> SaveOrShare.SHARE
            SAVE_VALUE -> SaveOrShare.SAVE
            else -> null // Cancel, back, or scrim.
        }
    }

    /**
     * [resolveDestination] behind the platform's [DeliveryDestinations]: with nothing to choose
     * ([DeliveryDestinations.SAVE_ONLY]) neither the host's chooser nor the prompt runs (#4027).
     */
    @VisibleForTesting suspend fun resolveDestinationFor(
        destinations: DeliveryDestinations,
        chooseDestination: (suspend () -> SaveOrShare?)?,
        platformPrompt: suspend () -> SaveOrShare?,
    ): SaveOrShare? =
        if (destinations == DeliveryDestinations.SAVE_ONLY) SaveOrShare.SAVE
        else resolveDestination(chooseDestination, platformPrompt)

    internal suspend fun saveDbBackupFileViaIntent(host: BackupHost, file: Path) =
        saveOrShare(
            host = host,
            file = file,
            fileName = DATABASE_BACKUP_NAME,
            subject = strings.backupEmailSubject2(env.applicationNameMedium),
            message = strings.backupEmailMessage2(env.applicationNameMedium),
            chooserTitle = strings.sendBackupFile,
            successMsg = strings.backupSuccess2,
            errorMsg = strings.errorOccurred,
        )

    public suspend fun saveOrShare(
        host: BackupHost,
        file: Path,
        fileName: String,
        shareMimeType: String = ZIP_MIMETYPE,
        saveMimeType: String = ZIP_MIMETYPE,
        subject: String? = null,
        message: String? = null,
        chooserTitle: String,
        successMsg: String? = null,
        errorMsg: String = strings.errorOccurred,
        promptTitle: String = strings.backupBackupTitle,
        promptMessage: String = strings.backupBackupMessage,
        // A Compose host supplies its own destination dialog here (NavHostComposeActivity's
        // askDestination()). Defaulted null so a caller with no host-owned chooser instead gets the
        // owner-less AppDialogController fallback below.
        chooseDestination: (suspend () -> SaveOrShare?)? = null,
    ): Boolean {
        val saveOrShare = resolveDestinationFor(host.destinations, chooseDestination) {
            classicDestinationPrompt(promptTitle, promptMessage, host.destinations)
        } ?: return false

        // What File.absolutePath gave: a relative path is resolved against the working directory.
        val absolute = if (file.isAbsolute) file else fileSystem.canonicalize(".".toPath()) / file
        val delivered = host.deliver(
            absolute.toString(), fileName, saveOrShare, shareMimeType, saveMimeType, subject, message, chooserTitle,
        )
        val outcome = pickerOutcome(delivered)
        // An overwrite that failed may have destroyed the old content of the chosen file (#4463).
        val incomplete = strings.chosenFileIncomplete.takeIf {
            delivered == DeliveryResult.FAILED_INCOMPLETE || delivered == DeliveryResult.DISK_FULL_INCOMPLETE
        }
        fun withNote(text: String) = listOfNotNull(text, incomplete).joinToString("\n\n")
        if (delivered == DeliveryResult.DISK_FULL || delivered == DeliveryResult.DISK_FULL_INCOMPLETE) {
            Log.e(TAG, "Storage full while copying to the chosen location")
            showStorageFull(withNote(strings.storageFullMessage))
            return false
        }
        // A cancelled save picker is neither an error nor a success; stay silent.
        if (outcome == PickerOutcome.CANCELLED) return false
        val ok = outcome == PickerOutcome.DONE

        withContext(Dispatchers.Main) {
            if (ok) {
                Log.i(TAG, "Copied database to chosen backup location successfully")
                if(successMsg != null) dialogs.await(AppDialogRequest.Message(
                    title = null, message = successMsg, confirmText = strings.okay,
                ))
            } else {
                Log.e(TAG, "Error copying database to chosen location.")
                host.showErrorReport(withNote(errorMsg), null)
            }
        }

        return ok
    }

    /** False when nothing changed; throws [RestoreFailedException] when the old data could not be put back. */
    private suspend fun restoreOldMonolithicDatabaseFromSource(host: BackupHost, source: PickedSource): Boolean {
        var failure: Exception? = null
        var undone = true
        val restored = restoreOldMonolithicDatabase(
            host.openInput(source),
            onNotUndone = { failure = it; undone = false },
            onStorageFull = { failure = it },
        )
        failure?.let { throw RestoreFailedException(restoreErrorText(it, section = null, undone = undone), it) }
        return restored
    }

    /**
     * The old (pre-split, version <= [OLD_DATABASE_VERSION]) single-file database, gzipped or not. Closes [source].
     * False when it failed; [onNotUndone] gets the reason when the data of before could not be put back either, and
     * [onStorageFull] the reason when it was put back after a full storage.
     */
    @VisibleForTesting
    suspend fun restoreOldMonolithicDatabase(
        source: Source, onNotUndone: (Exception) -> Unit = {}, onStorageFull: (Exception) -> Unit = {},
    ): Boolean = withContext(Dispatchers.IO) {
        val tmpFile = internalDbBackupDir / OLD_MONOLITHIC_DATABASE_NAME
        val syncWasOn = mutableSetOf<SyncableDatabaseDefinition>()
        var dataAsBefore = true
        try {
            if (!unpackOldMonolithicDatabase(source, tmpFile)) return@withContext false
            reloadingAfterReplace {
                withSyncOff(SyncableDatabaseDefinition.ALL.toList(), syncWasOn) {
                    DatabaseContainer.replacingDatabases { token ->
                        currentCoroutineContext().ensureActive()
                        // From the first move aside, either finish or roll back with an active coroutine.
                        withContext(NonCancellable) {
                            dataAsBefore = false
                            swapInOldMonolithicDatabase(tmpFile, token, onUndone = { dataAsBefore = true }, onNotUndone, onStorageFull)
                        }
                    }
                }
            }
        } finally {
            if (dataAsBefore) turnSyncOnAgain(syncWasOn)
            deleteQuietly(tmpFile)
        }
    }


    /**
     * Test seam (F120): the copy of the validated file into the database directory. An `IOException` (an unreadable
     * source) is the answer `false`, which rolls the restore back; a full disk is thrown, to be told to the user.
     */
    @VisibleForTesting
    var copyStagedDatabase: (Path, Path) -> Boolean = { from, to ->
        try {
            FileSystem.SYSTEM.copy(from, to)
            true
        } catch (e: IOException) {
            Log.e(TAG, "Error copying the staged database", e)
            if (isDiskFull(e)) throw e
            false
        }
    }

    /** Unpacks [source] (gunzipping it if needed) into [target]; true only for SQLite of version <= [OLD_DATABASE_VERSION]. */
    private fun unpackOldMonolithicDatabase(source: Source, target: Path): Boolean {
        val buffered = source.buffer()
        val input = if (buffered.rangeEquals(0, GZIP_MAGIC)) GzipStreams.gunzip(buffered).buffer() else buffered
        input.use { stream ->
            if (!stream.request(SQLITE_MAGIC.size.toLong()) || !stream.buffer.rangeEquals(0, SQLITE_MAGIC)) return false
            fileSystem.write(target) { writeAll(stream) }
        }
        val version = readUserVersion(target.toString())
        Log.i(TAG, "Old monolithic backup database, version $version")
        return version <= OLD_DATABASE_VERSION
    }

    /**
     * F120. Puts the validated old database [validated] in place of the current databases. Those are moved
     * aside first ([DatabaseFileReplacement]) and moved back if the copy, the rename, opening and splitting, any Room
     * migration (every database is opened) or [afterRestore] fails, so a failure returns false with the user's data
     * untouched ([onUndone]). They are deleted only after all of those. Runs inside [DatabaseContainer.replacingDatabases].
     */
    private suspend fun swapInOldMonolithicDatabase(
        validated: Path, token: net.bible.service.llm.AiDatabaseLifetime.Replacement,
        onUndone: () -> Unit, onNotUndone: (Exception) -> Unit, onStorageFull: (Exception) -> Unit,
    ): Boolean {
        val replacement = DatabaseFileReplacement(internalDbDir, move = { from, to -> atomicMove(from, to) }, copy = { from, to ->
            if (!copyStagedDatabase(from, to)) throw IOException("Could not copy ${from.name}")
        })
        return try {
            replacement.prepare()
            replacement.stage(validated, OLD_MONOLITHIC_DATABASE_NAME, consume = false)
            // Not reset(): with no open instance, reset() BUILDS a container (open, migrate) just to close it,
            // which touches the files about to be moved aside and runs containerFactory too early. The files move under
            // the container's lock, or another thread could reopen the old ones and carry them along.
            DatabaseContainer.dropInstanceWithoutOpeningOwned(token) { replacement.replace(wholeDirectory = true) }
            if (DatabaseContainer.ready) {
                // Opening the container splits the old file, but the split databases are written at version 1 and
                // Room migrates each one on its first access. sync() touches every database, and afterRestore()
                // is the first real use; both run here so a throwing migration is still rolled back.
                DatabaseContainer.sync()
                afterRestore()
            } else {
                // The databases stay closed, but the old ones go only when the new ones are known to open (#4421).
                val opened = DatabaseContainer.containerFactory()
                try { opened.sync() } finally { opened.closeAllOwned(token) }
            }
            replacement.commit()
            true
        } catch (e: Throwable) {
            Log.e(TAG, "F120: old monolithic restore failed", e)
            if (undoReplacement(replacement, token, e)) {
                onUndone()
                if (e is Exception && isDiskFull(e)) onStorageFull(e)
            } else if (e is Exception) onNotUndone(e)
            if (e !is Exception) throw e
            false
        }
    }

    /**
     * Closes the databases and puts the files of before the failed restore back (#4421). Never throws: [cause] is what
     * the user must hear about, and files that could not be put back are kept for the next opening of the databases.
     * False in that case.
     */
    private suspend fun undoReplacement(
        replacement: DatabaseFileReplacement,
        token: net.bible.service.llm.AiDatabaseLifetime.Replacement,
        cause: Throwable,
    ): Boolean = try {
        DatabaseContainer.dropInstanceWithoutOpeningOwned(token) { replacement.undo() }
        true
    } catch (e: Throwable) {
        Log.e(TAG, "Could not put the databases of before the restore back; they are kept", e)
        cause.addSuppressed(e)
        false
    }

    /**
     * Before the files are read or deleted with the databases closed: a restore that was cut off is undone first, or a
     * backup would hold a mix of old and restored data and the next start would undo a reset (#4421). A cloud merge that
     * was cut off is ended too (#4480). Throws [RestoreFailedException], which says which of them is not possible.
     */
    private fun undoInterruptedRestore() = try {
        DatabaseContainer.recoverInterruptedReplacement(internalDbDir)
    } catch (e: IOException) {
        Log.e(TAG, "An interrupted restore or merge cannot be undone", e)
        val text = listOfNotNull(if (e is MergeNotEndedException) strings.syncError else strings.restoreNotUndone, strings.storageFullMessage.takeIf { isDiskFull(e) })
        throw RestoreFailedException(text.joinToString("\n\n"), e)
    }

    /**
     * A failed backup or restore, for the user: the [host]'s error report, but only the plain storage message when the
     * storage was full. [message] is shown then only when it is a [RestoreFailedException]'s, which says what
     * happened to the data.
     */
    suspend fun reportFailure(host: BackupHost, message: String, cause: Throwable?) {
        if (cause == null || !isDiskFull(cause)) return host.showErrorReport(message, cause)
        Log.e(TAG, "Storage full: $message", cause)
        showStorageFull(if (cause is RestoreFailedException) message else strings.storageFullMessage)
    }

    private suspend fun showStorageFull(text: String = strings.storageFullMessage) {
        withContext(Dispatchers.Main) {
            dialogs.await(AppDialogRequest.Message(
                title = strings.storageFullTitle, message = plainTextToHtml(text), confirmText = strings.okay,
            ))
        }
    }

    /** For a backup that failed with [e]: tells about a full storage, and rethrows everything else. */
    private suspend fun showStorageFullOrThrow(e: Exception) {
        if (!isDiskFull(e)) throw e
        Log.e(TAG, "Storage full while making a backup", e)
        showStorageFull()
    }

    private suspend fun tellThatRestoreIsNotUndone(e: RestoreFailedException) {
        if (isDiskFull(e)) return showStorageFull(e.message.orEmpty())
        dialogs.await(AppDialogRequest.Message(title = strings.errorOccurred, message = e.message.orEmpty(), confirmText = strings.okay))
    }

    /** Test seam: the renames of a restore, so a test can make any of them (also the put-back of a rollback) fail. */
    @VisibleForTesting
    var atomicMove: (Path, Path) -> Unit = { from, to -> FileSystem.SYSTEM.atomicMove(from, to) }

    /** `File.delete`: a failure is logged, not thrown. */
    private fun deleteQuietly(path: Path) {
        try {
            fileSystem.delete(path, mustExist = false)
        } catch (e: IOException) {
            Log.w(TAG, "Could not delete $path", e)
        }
    }

    /** `File.deleteRecursively`: a failure is logged, not thrown. */
    private fun deleteTreeQuietly(path: Path) {
        try {
            fileSystem.deleteRecursively(path, mustExist = false)
        } catch (e: IOException) {
            Log.w(TAG, "Could not delete $path", e)
        }
    }

    @VisibleForTesting suspend fun selectDatabaseSections(available: List<String>): List<String> =
        selectMany(strings.restoreBackupSections, available, { strings.databaseTitle(it) }, true)

    private suspend fun <T> selectMany(title: String, items: List<T>, label: (T) -> String, preselected: Boolean = false): List<T> {
        val ids = items.indices.map { it.toString() }
        val result = dialogs.await(AppDialogRequest.MultiChoice(
            title = title,
            options = items.mapIndexed { index, item -> SettingsItem.Choice(index.toString(), label(item)) },
            selectedIds = if (preselected) ids else emptyList(),
            confirmText = strings.okay, dismissText = strings.cancel,
            selectAllText = strings.selectAll, selectNoneText = strings.selectNone,
        ))
        val selected = (result as? AppDialogResult.SelectedMany)?.ids.orEmpty().toSet()
        return items.filterIndexed { index, _ -> index.toString() in selected }
    }

    private fun showMessage(message: String) {
        // The notifier preserves the nonblocking foreground dialog and no-host toast fallback.
        notifier.showError(message)
    }

    private suspend fun confirm(
        lead: String, detail: String? = null, confirmText: String, destructive: Boolean = false,
    ): Boolean = dialogs.await(AppDialogRequest.Confirm(
        title = null, message = lead, confirmText = confirmText, dismissText = strings.cancel,
        detail = detail, destructive = destructive,
    )) == AppDialogResult.Ok

    /** Test hook: called with the module files of a SWORD book after they are listed and before they are zipped. */
    @VisibleForTesting var onModuleFilesListed: (List<Path>) -> Unit = {}

    /** Test hook: called before each publish move (data files, then confs) of an extracted module archive. */
    @VisibleForTesting var onPublishStep: (Int) -> Unit = {}

    private val fileSystem = FileSystem.SYSTEM

    /** Test seam: where a backup archive or an installed module file is written, so a test can make the storage full. */
    @VisibleForTesting
    var openSink: (Path) -> Sink = { fileSystem.sink(it) }

    private fun dosTimeNow(): Long =
        dosDateTime(Clock.System.now().toEpochMilliseconds(), KoinPlatform.getKoin().get<DateTimeFormats>())

    /**
     * The entry name of [file] below [rootDir], as the file was listed: a module folder that is a symbolic link keeps its
     * own name. Canonical paths are only the fallback for two spellings of one root. Null when it is outside the root.
     */
    private fun relativeFileName(rootDir: Path, file: Path): String? =
        zipEntryName(rootDir, file) ?: zipEntryName(fileSystem.canonicalize(rootDir), fileSystem.canonicalize(file))

    /**
     * Selected books can share conf/data paths, including across SWORD installation roots. The same file, or an
     * identical copy, is written once. Two different contents for one entry cannot both be restored to that path, so
     * the backup fails with [ModuleBackupConflict] rather than silently keeping a mix of the books' files.
     */
    private inner class ModuleZipWriter(private val zip: ZipWriter) {
        private val entries = mutableMapOf<String, Pair<Path, Book?>>() // entry name -> source file, its book
        /** The book whose files are being added, for the conflict report. */
        var currentBook: Book? = null

        fun addFile(name: String, file: Path) {
            if (name == ANDBIBLE_BACKUP_MANIFEST_FILENAME) {
                Log.w(TAG, "Skipping module file $file named like the backup manifest")
                return
            }
            val previous = entries[name]
            if (previous == null) {
                entries[name] = file to currentBook
                zip.putEntry(name, fileSystem.source(file), dosTimeNow())
                return
            }
            val (previousFile, previousBook) = previous
            if (fileSystem.canonicalize(previousFile) == fileSystem.canonicalize(file)) return
            if (sameContents(previousFile, file)) {
                Log.i(TAG, "Skipping identical duplicate module backup entry $name from $file")
                return
            }
            Log.e(TAG, "Module backup entry $name has different contents in $previousFile (${previousBook?.name}) and $file (${currentBook?.name})")
            throw ModuleBackupConflict(name, source(previousBook, previousFile, name), source(currentBook, file, name))
        }

        private val metadataEntries = mutableMapOf<String, String>()

        fun addVersification(name: String, value: String) {
            val previous = metadataEntries[name]
            if (previous != null) {
                if (previous != value) throw IOException("Conflicting MyBible versification for $name")
                return
            }
            metadataEntries[name] = value
            zip.putEntry(name, Buffer().writeUtf8(value), dosTimeNow())
        }

        /** [file] is stored as entry [name], so the folder the entries are relative to is [file] minus the entry's segments. */
        private fun source(book: Book?, file: Path, name: String): ModuleBackupSource {
            var folder = file
            repeat(name.split('/').size) { folder = folder.parent ?: folder }
            return ModuleBackupSource(
                bookName = book?.name ?: "",
                version = book?.bookMetaData?.getProperty(SwordBookMetaData.KEY_VERSION),
                folder = folder.toString(),
            )
        }
    }

    private fun sameContents(a: Path, b: Path): Boolean {
        val size = fileSystem.metadata(a).size ?: return false
        if (fileSystem.metadata(b).size != size) return false
        return fileSystem.source(a).buffer().use { sa ->
            fileSystem.source(b).buffer().use { sb ->
                var remaining = size
                while (remaining > 0) {
                    val chunk = minOf(8192L, remaining)
                    if (sa.readByteString(chunk) != sb.readByteString(chunk)) return@use false
                    remaining -= chunk
                }
                true
            }
        }
    }

    /** Adds [file] and returns its entry name, or null when it was left out because it is outside [rootDir]. */
    private fun addFile(outFile: ModuleZipWriter, rootDir: Path, file: Path): String? {
        val name = relativeFileName(rootDir, file)
        // One such name would make restore refuse every module of the archive.
        if (name == null) Log.e(TAG, "Leaving $file out of the module backup: it is outside $rootDir")
        else outFile.addFile(name, file)
        return name
    }

    private fun addModuleFile(outFile: ModuleZipWriter, moduleFile: Path): String? = addFile(outFile, dirs.modulesDir, moduleFile)

    /**
     * The files in [oldDir], the data folder of [previous], that its new version does not have. Empty unless the folder is
     * a private module directory beneath modules/: not a shared root, a link, or a folder that overlaps another module's.
     */
    private fun obsoleteModuleFiles(
        previous: Book, oldDir: Path, targetDirectory: Path, installed: List<Book>, isPublished: (Path) -> Boolean,
    ): List<Path> {
        if (!oldDir.isBelow((targetDirectory / SwordConstants.DIR_DATA).normalized()) || !fileSystem.exists(oldDir)) return emptyList()
        val realOldDir = realPath(oldDir)
        if (realOldDir != (realPath(targetDirectory) / oldDir.relativeTo(targetDirectory)).normalized()) return emptyList()
        val isShared = installed.any { other ->
            val otherDir = if (other.initials == previous.initials) null
                else other.bookMetaData.location?.let { bookLocationPathOrNull(it) }
            otherDir != null && (overlaps(otherDir, oldDir) ||
                fileSystem.exists(otherDir) && overlaps(realPath(otherDir), realOldDir))
        }
        if (isShared) return emptyList()
        return fileSystem.listRecursively(oldDir, followSymlinks = false)
            .filter { fileSystem.metadataOrNull(it)?.isRegularFile == true }
            .filter { !isPublished(it) }
            // The listing walks into a Windows junction as if it were a plain folder.
            .filter { realPath(it).isBelow(realOldDir) }
            .toList()
    }

    /** The regular files below [dir] (following symbolic links); none when [dir] does not exist. */
    private fun filesBelow(dir: Path): List<Path> {
        if (!fileSystem.exists(dir)) return emptyList()
        return fileSystem.listRecursively(dir, followSymlinks = true)
            .filter { fileSystem.metadataOrNull(it)?.isRegularFile == true }
            .toList()
    }

    private fun addFiles(outFile: ModuleZipWriter, rootDir: Path, files: List<Path>) {
        onModuleFilesListed(files)
        for (f in files) {
            addFile(outFile, rootDir, f)
        }
    }

    private fun addModuleDir(outFile: ModuleZipWriter, modDir: Path) {
        addFiles(outFile, dirs.modulesDir, filesBelow(modDir))
    }

    private fun addBookToZip(outFile: ModuleZipWriter, b: Book) {
        outFile.currentBook = b
        val bmd = b.bookMetaData as SwordBookMetaData
        if (b.isManuallyInstalledMyBibleBook) {
            val name = addModuleFile(outFile, b.dbPath) ?: return
            outFile.addVersification(name + MYBIBLE_VERSIFICATION_SUFFIX, b.bookMetaData.getProperty("Versification") ?: "KJVA")
        } else if (b.isManuallyInstalledMySwordBook) {
            addModuleFile(outFile, b.dbPath)
        } else if (b.isManuallyInstalledESwordBook) {
            addModuleFile(outFile, b.dbPath)
        } else if (b.isManuallyInstalledEpub) {
            addModuleDir(outFile, dirs.modulesDir / b.epubDir!!)
        } else if (b.isManuallyInstalledTtf) {
            // Manually-installed font modules have byte-array metadata (no configFile), so they
            // must be packaged by their .ttf file rather than via the generic SWORD configFile
            // branch below. Skip gracefully if the underlying file has gone missing, so one
            // broken font module can't abort the whole backup/sync operation.
            val ttfFile = b.ttfFile
            if (fileSystem.exists(ttfFile)) {
                addModuleFile(outFile, ttfFile)
            } else {
                Log.w(TAG, "Skipping font module ${b.initials}: file not found $ttfFile")
            }
        } else if (b.isBackgroundImageModule) {
            // Background-image modules also have byte-array metadata (no configFile), so package
            // their single image file rather than via the generic SWORD branch below. Skip
            // gracefully if the file is missing, so one broken module can't abort the whole
            // backup/sync operation.
            val imageFile = b.backgroundImageFile
            if (fileSystem.exists(imageFile)) {
                addModuleFile(outFile, imageFile)
            } else {
                Log.w(TAG, "Skipping background-image module ${b.initials}: file not found $imageFile")
            }
        } else {
            // Books constructed from byte-array metadata have no configFile — there is no .conf on
            // disk to locate the module root from. Every such type AndBible creates has its own
            // branch above, but an unhandled one (e.g. the MyDocument pseudo-books of OSTicket 3392)
            // must be skipped rather than abort the whole backup/sync operation with an NPE.
            val configFile = bmd.configFile
            if (configFile == null) {
                Log.w(TAG, "Skipping ${b.initials}: no SWORD config file (not a file-backed module)")
                return
            }
            val rootDir = configFile.parent!!.parent!!
            addFile(outFile, rootDir, configFile)
            val dataPath = bmd.getProperty("DataPath")
            val dataDir = rootDir.resolve(dataPath!!.trimStart('/'), normalize = true).run {
                if (listOf(
                        BookCategory.DICTIONARY,
                        BookCategory.GENERAL_BOOK,
                        BookCategory.MAPS
                    ).contains(b.bookCategory)
                )
                    parent!!
                else this
            }
            addFiles(outFile, rootDir, filesBelow(dataDir))
        }
    }

    /**
     * Writes a ZIP to `<zipFile>.tmp` and moves it to [zipFile] only when complete, so a backup that fails halfway
     * (a module file vanishing, a full disk) leaves nothing under the final name that looks like a finished archive.
     */
    internal fun writeZipAtomically(zipFile: Path, write: (ZipWriter) -> Unit) {
        val tmp = zipFile.parent!! / "${zipFile.name}.tmp"
        // a failed backup must not leave a stale archive that could be shared as a fresh backup
        fileSystem.delete(zipFile, mustExist = false)
        try {
            ZipWriter(openSink(tmp)).use(write)
            fileSystem.atomicMove(tmp, zipFile)
        } catch (t: Throwable) {
            deleteQuietly(tmp)
            throw t
        }
    }

    @VisibleForTesting suspend fun createModulesZip(books: List<Book>, zipFile: Path) {
        val manifest = AndBibleBackupManifest(backupType = BackupType.MODULE_BACKUP, andBibleVersion = env.versionNumber.toInt())

        withContext(Dispatchers.IO) {
            writeZipAtomically(zipFile) { outFile ->
                manifest.saveToZip(outFile, dosTimeNow())
                val moduleZip = ModuleZipWriter(outFile)
                for (b in books) {
                    addBookToZip(moduleZip, b)
                }
            }
        }
    }

    suspend fun createSingleModuleZip(book: Book, zipFile: Path) = withContext(Dispatchers.IO) {
        val manifest = AndBibleBackupManifest(backupType = BackupType.MODULE_BACKUP, andBibleVersion = env.versionNumber.toInt())
        writeZipAtomically(zipFile) { outFile ->
            manifest.saveToZip(outFile, dosTimeNow())
            addBookToZip(ModuleZipWriter(outFile), book)
        }
    }

    suspend fun backupModulesViaIntent(host: BackupHost)  = withContext(Dispatchers.Main)   {
        val fileName = MODULE_BACKUP_NAME
        val zipFile = internalDbBackupDir / fileName // the getter creates the directory
        val books = selectMany(
            strings.backupModulesTitle,
            Books.installed().getBooks().filter { !it.isPseudoBook && !it.isMyDocument && !it.isKnowledgeGraph }.sortedBy { it.language },
            { strings.somethingWithParenthesis(it.name, "${it.initials}, ${it.language.code}") },
        )

        if (books.isEmpty()) return@withContext

        val progressId = dialogs.show(AppDialogRequest.Progress(title = null, message = strings.pleaseWait))
        try {
            createModulesZip(books, zipFile)
        } catch (e: ModuleBackupConflict) {
            showMessage(e.userMessage(strings))
            return@withContext
        } catch (e: Exception) {
            dialogs.dismiss(progressId)
            showStorageFullOrThrow(e)
            return@withContext
        } finally {
            dialogs.dismiss(progressId)
        }

        val modulesString = books.joinToString(", ") { it.abbreviation }
        val subject = strings.backupModulesEmailSubject2(env.applicationNameMedium)
        val message = strings.backupModulesEmailMessage2(env.applicationNameMedium, modulesString)

        saveOrShare(
            host = host,
            file = zipFile,
            fileName = fileName,
            subject = subject,
            message = message,
            chooserTitle = strings.sendBackupFile,
            successMsg = strings.backupModulesSuccess,
            errorMsg = strings.errorOccurred,
        )
    }

    /** Backs up the APK; a no-op where there is none (iOS, desktop: `AppEnvironment.apkPath` is null). */
    suspend fun backupApp(host: BackupHost) {
        val apkPath = env.apkPath ?: return

        val tempFile = internalDbBackupDir / strings.apkFile
        try {
            withContext(Dispatchers.IO) {
                fileSystem.delete(tempFile, mustExist = false)
                try {
                    fileSystem.source(apkPath.toPath()).use { apk ->
                        openSink(tempFile).buffer().use { it.writeAll(apk) }
                    }
                } catch (t: Throwable) {
                    // A cut-off copy would keep the storage full, also for the database backup after this one (#4465).
                    deleteQuietly(tempFile)
                    throw t
                }
            }
        } catch (e: Exception) {
            return showStorageFullOrThrow(e)
        }

        saveOrShare(
            host,
            file = tempFile,
            fileName = "and-bible.apk",
            chooserTitle = strings.backupApp2,
            // MIME of .apk is "application/vnd.android.package-archive".
            // but Bluetooth does not accept this. Let's use "*/*" instead.
            shareMimeType = "*/*" ,
            saveMimeType = "application/vnd.android.package-archive",
        )
    }

    /**
     * Saves the open windows, flushes queued settings writes, vacuums and checkpoints the databases when they are
     * open, then zips them ([zipDatabaseFiles]). Waits for a running sync pass, and tells the user: while "Merge data"
     * runs, the files hold only the cloud's data (#4488). So never call it from inside a pass or a replacement.
     */
    suspend fun makeDatabaseBackupFile(): Path? = withoutSyncPasses {
        undoInterruptedRestore()
        if(env.isInitialized && DatabaseContainer.ready) {
            // The live snapshot stops speech, whose platform cleanup must run on Main.
            withContext(Dispatchers.Main) { windowControl.windowRepository.saveIntoDb() }
            // The save is an ordered write-through: the zip must not read the file before it lands.
            windowControl.windowRepository.persistence.awaitPersisted()
            // A setting changed just before "backup now" may still be queued in the store's writer.
            DatabaseContainer.instance.settingsStore.flush()
            DatabaseContainer.vacuum()
            DatabaseContainer.sync()
        }
        zipDatabaseFiles()
    }

    /** [CloudSync.withoutSyncPasses], telling the user when it has to wait. */
    private suspend fun <T> withoutSyncPasses(block: suspend () -> T): T =
        cloudSync.withoutSyncPasses(onWait = { notifier.showInfo(strings.syncWaitingForPass, long = true) }, block)

    /**
     * Zips the database files as they are on disk, with the backup manifest; null when there are none. Without
     * [makeDatabaseBackupFile]'s vacuum and checkpoint: the pre-migration safety backup runs while the container is
     * still being built, when the databases are not open yet. Throws [RestoreFailedException] rather than zip files
     * that a cut-off restore left half replaced. Never waits for a sync pass: a pass may be what opens the container.
     */
    fun zipDatabaseFiles(): Path? {
        undoInterruptedRestore()
        val zipFile = internalDbBackupDir / DATABASE_BACKUP_NAME
        fileSystem.delete(zipFile, mustExist = false)

        val dbDir = internalDbDir
        val files = ALL_DB_FILENAMES.map { dbDir / it }.filter { fileSystem.exists(it) }
        if(files.isEmpty()) return null

        val manifest = AndBibleBackupManifest(
            backupType = BackupType.DB_BACKUP, contains = setOf(
                DbType.BOOKMARKS, DbType.WORKSPACES, DbType.READINGPLANS, DbType.REPOSITORIES, DbType.SETTINGS,
                DbType.MYDOCUMENTS, DbType.AI_SETTINGS
            ),
            andBibleVersion = env.versionNumber.toInt()
        )

        writeZipAtomically(zipFile) { outFile ->
            manifest.saveToZip(outFile, dosTimeNow())
            for(b in files) {
                outFile.putEntry("db/${b.name}", fileSystem.source(b), dosTimeNow())
            }
        }
        return zipFile
    }

    suspend fun startBackupAppDatabase(host: BackupHost) = withContext(Dispatchers.IO) {
        val backupZipFile = try { makeDatabaseBackupFile() } catch (e: RestoreFailedException) {
            tellThatRestoreIsNotUndone(e)
            return@withContext
        } catch (e: Exception) {
            showStorageFullOrThrow(e)
            return@withContext
        } ?: run {
            dialogs.await(AppDialogRequest.Message(title = null, message = strings.errorOccurred, confirmText = strings.okay))
            return@withContext
        }
        saveDbBackupFileViaIntent(host, backupZipFile)
    }

    suspend fun restoreAppDatabaseViaIntent(host: BackupHost) = restorePickedBackup(
        pick = { host.pickBackupFile() },
        restore = { restoreAppDatabaseFromSourceWithUI(host, it) },
        reportError = { message, cause -> reportFailure(host, message, cause) },
        fallbackError = { strings.errorOccurred },
    )

    /**
     * One restore at a time: every restore unpacks into the same files of [internalDbBackupDir] and keeps them while it
     * waits for the user's answers, so a second one (a backup opened from another app meanwhile) waits for the first.
     */
    private val restoreMutex = Mutex()

    suspend fun restoreAppDatabaseFromSourceWithUI(host: BackupHost, source: PickedSource): Boolean = restoreMutex.withLock {
        val filetype = withContext(Dispatchers.IO) {
            val input = runCatching { host.openInput(source) }
                .onFailure {
                    if (it is kotlin.coroutines.cancellation.CancellationException) throw it
                    Log.e(TAG, "Unexpected exception when opening backup for file type detection", it)
                }
                .getOrNull()
            if (input == null) BackupFileType.UNKNOWN else BackupFileSniffer.sniff { input }
        }
        Log.i(TAG, "Filetype: $filetype")
        if (filetype == BackupFileType.SQLITE3) {
            restoreOldMonolithicDatabaseFromSourceWithUI(host, source)
        } else {
            restoreDatabaseZipFileInputStreamWithUI(host, source)
        }
    }

    private fun isSqliteFile(file: Path): Boolean = fileSystem.source(file).buffer().use {
        it.request(SQLITE_MAGIC.size.toLong()) && it.buffer.rangeEquals(0, SQLITE_MAGIC)
    }

    private enum class SectionState { RESTORABLE, NEWER, DAMAGED }

    /**
     * Whether the database [file] of a backup can be restored, and if not, why. The version is read before the schema:
     * a newer app's schema may be unreadable here without being damaged. The whole file is checked
     * ([requireIntactDatabase]), as damage behind a readable schema must not replace good live data either. An error that
     * is not damage (a full disk, a failed open) is thrown. Reads the whole file: call it on [Dispatchers.IO].
     */
    private fun sectionState(file: Path): SectionState = try {
        when {
            !isSqliteFile(file) -> SectionState.DAMAGED
            !hasSupportedSchemaFormat(file) -> SectionState.DAMAGED // SQLite could not even read its version
            readUserVersion(file.toString()) > maxDatabaseVersion(file.name) -> SectionState.NEWER
            else -> {
                requireIntactDatabase(file.toString())
                SectionState.RESTORABLE
            }
        }
    } catch (e: DamagedDatabaseFileException) {
        Log.e(TAG, "${file.name} of the backup is damaged", e)
        SectionState.DAMAGED
    } catch (e: SQLiteException) {
        if (!isCorruptionError(e)) throw e
        Log.e(TAG, "${file.name} of the backup is damaged", e)
        SectionState.DAMAGED
    }

    /**
     * Runs [replace], which replaces databases, with the synchronization of [categories] off and no sync pass under way
     * ([CloudSync.withoutSyncPasses], #4444). Those that were on are added to [syncWasOn], for [turnSyncOnAgain]. Call it
     * after the last question, as the end of the process leaves them off, and never inside a replacement: a running
     * pass may need the admission to finish.
     */
    private suspend fun <T> withSyncOff(
        categories: List<SyncableDatabaseDefinition>, syncWasOn: MutableSet<SyncableDatabaseDefinition>, replace: suspend () -> T,
    ): T {
        fun turnOff() {
            // Never opens the databases just for this: the files are about to be moved, or cannot be opened at all.
            if (DatabaseContainer.ready && DatabaseContainer.isOpen) for (category in categories) if (category.isSyncEnabled(settings)) {
                syncWasOn += category
                category.setSyncEnabled(settings, false) // also when nobody is signed in yet: an automatic pass may sign in
            }
        }
        // First, as the running pass may itself turn a category off (a failed merge) or on (a join).
        val mayBeRunning = { DatabaseContainer.ready && categories.isNotEmpty() && cloudSync.signedIn }
        if (mayBeRunning()) {
            notifier.showInfo(strings.disablingSync)
            cloudSync.waitUntilFinished()
        }
        turnOff()
        // One that started just before the switches went off. What it turns off itself in that moment cannot be seen.
        if (mayBeRunning()) {
            cloudSync.waitUntilFinished()
            turnOff()
        }
        // Also for data that is not synchronized: a pass reads and writes the settings, and joins with every database open.
        return withoutSyncPasses {
            turnOff() // a pass that came in between, its sign-in having just ended, may have joined one
            replace()
        }
    }

    /**
     * After a restore that changed nothing or was undone (#4421). Never before: a sync pass in between would upload
     * restored data that is about to go. The data of before still has its own sync state, so it goes on from there.
     */
    private fun turnSyncOnAgain(categories: Set<SyncableDatabaseDefinition>) {
        try {
            for (c in categories) c.setSyncEnabled(settings, true)
        } catch (e: Exception) {
            Log.e(TAG, "Could not turn the synchronization of $categories on again", e)
        }
    }

    private suspend fun afterRestore(restoredSelection: List<SyncableDatabaseDefinition>? = null) {
        val selection: List<SyncableDatabaseDefinition> = restoredSelection?: SyncableDatabaseDefinition.ALL.toList()
        for(s in selection) {
            s.setSyncEnabled(settings, false)
            val db: SyncableRoomDatabase? = when(s) {
                SyncableDatabaseDefinition.BOOKMARKS -> DatabaseContainer.instance.bookmarkDb
                SyncableDatabaseDefinition.READINGPLANS -> DatabaseContainer.instance.readingPlanDb
                SyncableDatabaseDefinition.WORKSPACES -> DatabaseContainer.instance.workspaceDb
                SyncableDatabaseDefinition.MYDOCUMENTS -> DatabaseContainer.instance.myDocumentDb
                SyncableDatabaseDefinition.AI_SETTINGS -> DatabaseContainer.instance.aiSettingsDb
                SyncableDatabaseDefinition.PROGRESS -> DatabaseContainer.instance.progressDb
            }
            db?.clearSyncState()
        }
    }

    /**
     * What [afterRestore] does to the switches of [categories], for databases that stay closed (the recovery screen,
     * #4447). The file is changed as it is: opening it through Room could migrate settings that were not restored. Best
     * effort, after the restore is committed: damaged settings may be what the user is recovering from. A switch that
     * stays on is harmless, as its database has no sync state any more: the next sync asks how to join the cloud.
     */
    private fun turnSyncOffInSettingsFile(categories: List<SyncableDatabaseDefinition>) {
        val file = internalDbDir / SettingsDatabase.dbFileName
        if (categories.isEmpty() || !fileSystem.exists(file)) return
        try {
            requireIntactDatabase(file.toString())
            val keys = categories.joinToString { "'${it.syncEnabledKey}'" }
            openSqlite(file.toString()).use { it.exec("UPDATE BooleanSetting SET value = 0 WHERE `key` IN ($keys)") }
        } catch (e: Exception) {
            Log.w(TAG, "Could not turn the synchronization of $categories off in the closed settings", e)
        }
    }

    /**
     * F115. Runs [body] and, however it ends (normally, by an exception, or cancelled), calls
     * [DatabaseContainer.notifyDatabaseRestored] iff a [DatabaseContainer.replacingDatabases] ran inside it. The epoch bump froze
     * the live `WindowRepository`'s saving; only the reload this triggers releases it. The ONLY caller of
     * [DatabaseContainer.notifyDatabaseRestored] in this file (BackupControlReplaceGuardTest).
     */
    @VisibleForTesting suspend fun <T> reloadingAfterReplace(body: suspend () -> T): T {
        val epoch = DatabaseContainer.replaceEpoch
        try {
            return body()
        } finally {
            if (DatabaseContainer.replaceEpoch != epoch) DatabaseContainer.notifyDatabaseRestored()
        }
    }

    private suspend fun restoreDatabaseZipFileInputStreamWithUI(
        host: BackupHost,
        source: PickedSource
    ): Boolean = withContext(Dispatchers.IO) {
        // Task 30 Step 1: no more Hourglass -- progressId tracks whichever Progress (of the several
        // shown across this function) is currently live, so the outer finally always dismisses
        // whatever is still up on any exit path (return, exception, or cancellation), the same
        // guarantee Hourglass's Job-completion hook gave for free.
        var progressId: Long? = null
        fun showProgress() {
            progressId?.let { dialogs.dismiss(it) }
            progressId = dialogs.show(AppDialogRequest.Progress(title = null, message = strings.pleaseWait))
        }
        fun dismissProgress() {
            progressId?.let { dialogs.dismiss(it) }
            progressId = null
        }
        val tmpFile = internalDbBackupDir / "database.zip"
        val unzipFolder = internalDbBackupDir / "unzip"
        try {
            notifier.showInfo(strings.downloadingBackup)
            showProgress()

            try {
                // A restore killed halfway leaves its sections here; they must not be offered as part of this backup.
                fileSystem.deleteRecursively(unzipFolder, mustExist = false)
                fileSystem.createDirectories(unzipFolder)
                host.openInput(source).use { input -> fileSystem.write(tmpFile) { writeAll(input) } }
                net.bible.service.common.ArchiveUtils.unzip(tmpFile, unzipFolder)
                deleteQuietly(tmpFile) // its space is needed more by the restore
            } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Error processing backup file", e)
                throw IOException("Failed to process backup file: ${e.message}", e)
            }

            val sections = ALL_DB_FILENAMES.map { unzipFolder / "db/${it}" }
                .filter { file -> fileSystem.exists(file) }
                .groupBy({ file -> sectionState(file) }, { file -> file.name })
            val containedBackups = sections[SectionState.RESTORABLE].orEmpty()
            val damaged = sections[SectionState.DAMAGED].orEmpty().map { strings.databaseTitle(it) }
            // A database that only a newer app has can be mentioned, but this app has no name for it.
            val hasUnknown = fileSystem.listOrNull(unzipFolder / "db").orEmpty()
                .any { it.name.endsWith(".sqlite3") && it.name !in ALL_DB_FILENAMES }
            val newer = sections[SectionState.NEWER].orEmpty().map { strings.databaseTitle(it) } +
                if (hasUnknown) listOf(strings.restoreUnknownSection) else emptyList()

            dismissProgress()
            if (newer.isNotEmpty() || damaged.isNotEmpty()) {
                val request = leftOutSectionsRequest(strings, containedBackups.isNotEmpty(), newer, damaged)
                val goOn = dialogs.await(request) == AppDialogResult.Ok
                if (containedBackups.isEmpty() || !goOn) return@withContext false
            } else if (containedBackups.isEmpty()) {
                showMessage(strings.restoreUnsuccessfull)
                return@withContext false
            }
            val selection =
                if (containedBackups.size > 1)
                    selectDatabaseSections(containedBackups)
                else
                    containedBackups
            if (selection.isEmpty()) {
                return@withContext false
            }
            showProgress()
            val anythingChosen = restoreSelectedFiles(selection, unzipFolder, object : RestorePrompts {
                override suspend fun restoreOrImport(category: SyncableDatabaseDefinition, backupFile: Path) =
                    askIfRestoreOrImport(category, backupFile)
                override suspend fun confirmOverwrite(category: SyncableDatabaseDefinition) =
                    confirm(
                        lead = strings.backupReplaceLead(strings.syncCategoryContents(category.name)),
                        detail = strings.backupReplaceDetail,
                        confirmText = strings.cloudReplaceConfirm,
                        destructive = true,
                    )
            })
            if (!anythingChosen) return@withContext false
            Log.i(TAG, "Restored database successfully")
            true
        } finally {
            deleteQuietly(tmpFile)
            deleteTreeQuietly(unzipFolder)
            dismissProgress()
        }
    }

    /** The two questions the zip restore asks per category; a seam so tests can answer them (D1 final review I1). */
    @VisibleForTesting interface RestorePrompts {
        /** true = restore (overwrite), false = import (merge), null = skip this category. */
        suspend fun restoreOrImport(category: SyncableDatabaseDefinition, backupFile: Path): Boolean?
        /** The "are you sure" before an overwrite; false skips this category. */
        suspend fun confirmOverwrite(category: SyncableDatabaseDefinition): Boolean
    }

    /** What the user chose, and confirmed, for every selected file of a zip restore. */
    internal class RestorePlan(
        val toRestore: List<Pair<String, Path>>,
        val toImport: List<Pair<SyncableDatabaseDefinition, Path>>,
    ) {
        /** The synchronized ones of [toRestore]. */
        val restoredCategories get() = toRestore.mapNotNull { SyncableDatabaseDefinition.filenameToCategory[it.first] }
    }

    /**
     * Phase 1 of the zip restore (D1 final review I1): asks every question for every selected file of
     * [unzipFolder]`/db/` BEFORE any database is closed. Under Room 3 a closed database never reopens, so the old
     * flow (close and overwrite file N, then wait on the user's answer for file N+1) crashed any DAO call made
     * while a dialog was up. Nothing is closed, copied or imported here, and no synchronization is turned off (#4421).
     */
    internal suspend fun collectRestoreDecisions(
        selection: List<String>, unzipFolder: Path, prompts: RestorePrompts,
    ): RestorePlan {
        val toRestore = ArrayList<Pair<String, Path>>()
        val toImport = ArrayList<Pair<SyncableDatabaseDefinition, Path>>()
        for (fileName in selection) {
            val category = SyncableDatabaseDefinition.filenameToCategory[fileName]
            val f = unzipFolder / "db/${fileName}"
            val restore = if (category != null) prompts.restoreOrImport(category, f) else true
            if (restore == null) continue
            if (restore) {
                val areYouSure = if (category != null) prompts.confirmOverwrite(category) else true
                if (!areYouSure) continue
                toRestore.add(fileName to f)
            } else {
                toImport.add(category!! to f)
            }
        }
        return RestorePlan(toRestore, toImport)
    }

    /**
     * The zip restore after the user picked the sections: asks every question first ([collectRestoreDecisions]),
     * then replaces every file to restore in one stretch with no user prompt in between, calls
     * [DatabaseContainer.reset] at once, runs the imports (they need the new container) and finally clears the
     * restored categories' sync state ([afterRestore]). After replacement admission, cancellation cannot split
     * this commit or release the replacement gate before finalization; prompts and admission remain cancellable.
     *
     * #4421: a failure anywhere (a full disk, a failed move, a restored database that does not open or migrate, a failed
     * import) puts every replaced database back, turns the synchronization that was on before on again, and is thrown as
     * [RestoreFailedException], which names the section. See [DatabaseFileReplacement], which also covers the end of the
     * process. With the databases closed each restored one is opened once, so that here too the old file goes only when
     * the new one is known to open. Only the rows of an import that had already succeeded stay: nothing was replaced for them.
     *
     * False when the user declined every section: nothing was touched then, and no sync pass waited for.
     */
    @VisibleForTesting suspend fun restoreSelectedFiles(
        selection: List<String>,
        unzipFolder: Path,
        prompts: RestorePrompts,
    ): Boolean = reloadingAfterReplace {
        val syncWasOn = mutableSetOf<SyncableDatabaseDefinition>()
        var dataAsBefore = true
        try {
            val plan = collectRestoreDecisions(selection, unzipFolder, prompts)
            if (plan.toRestore.isEmpty() && plan.toImport.isEmpty()) return@reloadingAfterReplace false
            withSyncOff(plan.restoredCategories, syncWasOn) {
                DatabaseContainer.replacingDatabases { token ->
                    currentCoroutineContext().ensureActive()
                    withContext(NonCancellable) {
                        dataAsBefore = false
                        val names = plan.toRestore.map { it.first }
                        val replacement = DatabaseFileReplacement(internalDbDir, move = { from, to -> atomicMove(from, to) })
                        var skippedAddonItems = 0L
                        var section: String? = null // the one being worked on, for the error
                        var openingAll = false
                        var undone: Boolean? = null // known when the swap itself failed
                        try {
                            if (names.isNotEmpty()) {
                                replacement.prepare()
                                for ((fileName, f) in plan.toRestore) {
                                    section = fileName
                                    replacement.stage(f, fileName, consume = true)
                                }
                                section = null
                                if (DatabaseContainer.ready) DatabaseContainer.instance // open it before, as that is slow
                                DatabaseContainer.closingForReplaceOwned(token) {
                                    try {
                                        for (fileName in names) {
                                            Log.i(TAG, "Restoring $fileName")
                                            if (DatabaseContainer.ready) DatabaseContainer.instance.closeForReplaceOwned(fileName, token)
                                        }
                                        replacement.replace()
                                        DatabaseContainer.resetOwned(token)
                                    } catch (e: Throwable) {
                                        undone = undoReplacement(replacement, token, e) // before anything can open the files again
                                        throw e
                                    }
                                }
                            } else DatabaseContainer.resetOwned(token)
                            // Room migrates a database on its first access: do it while the old file can still be put back.
                            // The opening of the container already does it for several, so it cannot tell the one at fault.
                            if (DatabaseContainer.ready) {
                                openingAll = true
                                DatabaseContainer.instance
                                openingAll = false
                            }
                            for (fileName in names) {
                                section = fileName
                                if (DatabaseContainer.ready) DatabaseContainer.instance.dbByFilename.getValue(fileName).useWriterConnection { }
                                else DatabaseContainer.openOnce(fileName, (internalDbDir / fileName).toString(), clearSyncState = true)
                            }
                            for ((category, f) in plan.toImport) {
                                section = category.filename
                                skippedAddonItems += importDatabaseFile(category, f)
                            }
                            section = null
                            if (DatabaseContainer.ready) {
                                DatabaseContainer.instance
                                afterRestore(plan.restoredCategories)
                            }
                            if (names.isNotEmpty()) replacement.commit()
                        } catch (e: Throwable) {
                            // The host may already be destroyed when this fails; the log is the only trace of the failed commit.
                            Log.e(TAG, "Zip restore failed while committing $names", e)
                            if (openingAll && e is Exception && !isDiskFull(e)) section = names.firstOrNull { !restoredFileOpens(it) }
                            dataAsBefore = undone ?: undoReplacement(replacement, token, e)
                            if (e !is Exception || e is kotlin.coroutines.cancellation.CancellationException) throw e
                            // Leaving a section out helps only when others remain, and none is at fault for a full disk.
                            val canLeaveOut = plan.toRestore.size + plan.toImport.size > 1 && !isDiskFull(e)
                            throw RestoreFailedException(restoreErrorText(e, section, dataAsBefore, canLeaveOut), e)
                        }
                        // Not in the try: nothing may be undone after the commit.
                        if (!DatabaseContainer.ready) turnSyncOffInSettingsFile(plan.restoredCategories)
                        // Add-on collection rows of an imported backup belong to their module, so they are not imported.
                        if (skippedAddonItems > 0) net.bible.android.control.event.UserMessages.toast(strings.addonItemsSkipped(skippedAddonItems.toInt()), long = true)
                    }
                }
            }
            true
        } catch (e: Throwable) {
            if (dataAsBefore) turnSyncOnAgain(syncWasOn)
            throw e
        }
    }

    /** After the databases failed to open, before the old files are back: whether the restored [fileName] is sound. */
    private suspend fun restoredFileOpens(fileName: String): Boolean = try {
        DatabaseContainer.openOnce(fileName, (internalDbDir / fileName).toString())
        true
    } catch (e: Throwable) { // an Error here must not skip the undo
        Log.e(TAG, "The restored $fileName does not open", e)
        false
    }

    /** Whether the data is as before, which [section] to leave out in the next try (when it is known), and the reason. */
    private fun restoreErrorText(e: Exception, section: String?, undone: Boolean, canLeaveOut: Boolean = false): String {
        if (isDiskFull(e)) {
            val data = if (undone) strings.restoreFailedUnchanged else strings.restoreNotUndone
            return "$data\n\n${strings.storageFullMessage}"
        }
        val failed = if (!canLeaveOut) null
            else section ?: (e as? DatabaseFilesException)?.names?.firstOrNull { it in ALL_DB_FILENAMES }
        val lines = if (undone) listOfNotNull(
            strings.restoreFailedUnchanged, failed?.let { strings.restoreFailedSection(strings.databaseTitle(it)) },
        ) else listOf(strings.errorOccurred, strings.restoreNotUndone)
        return (lines + listOfNotNull(e.message?.takeIf { it.isNotBlank() })).joinToString("\n\n")
    }

    suspend fun askIfRestoreOrImport(category: SyncableDatabaseDefinition, backupFile: Path): Boolean?  = withContext(Dispatchers.Main) {
        val stats = if (category == SyncableDatabaseDefinition.BOOKMARKS && DatabaseContainer.ready) {
            bookmarksDbStats(category, backupFile, strings)
        } else null
        val result = dialogs.await(
            AppDialogRequest.Options(
                title = strings.restoreOrImportLead(strings.syncCategoryContents(category.name)),
                message = stats,
                options = listOf(
                    DialogAnswer(RESTORE_VALUE, strings.restore, strings.restoreConsequence, destructive = true),
                    DialogAnswer(IMPORT_VALUE, strings.import2, strings.importConsequence),
                ),
                dismissText = strings.cancel,
                asActionSheet = false,
            ),
        )
        when ((result as? AppDialogResult.Selected)?.value) {
            RESTORE_VALUE -> true
            IMPORT_VALUE -> false
            else -> null // Cancel button, back, or scrim -- D8-1: no longer aliased to Import.
        }
    }

    private suspend fun restoreOldMonolithicDatabaseFromSourceWithUI(
        host: BackupHost,
        source: PickedSource
    ): Boolean {
        val result2 = dialogs.await(AppDialogRequest.Message(
            title = null, message = strings.restoreAllLead,
            confirmText = strings.cloudReplaceConfirm, dismissText = strings.cancel, cancellable = true,
            destructive = true,
        ))
        if(result2 != AppDialogResult.Ok) return false
        var result: Boolean
        notifier.showInfo(strings.loadingBackup)
        val progressId = dialogs.show(AppDialogRequest.Progress(title = null, message = strings.pleaseWait))
        try {
            withContext(Dispatchers.IO) {
                result = if (restoreOldMonolithicDatabaseFromSource(host, source)) {
                    Log.i(TAG, "Restored database successfully")
                    showMessage(strings.restoreSuccess)
                    true
                } else {
                    showMessage(strings.restoreUnsuccessfull)
                    false
                }
            }
        } finally {
            dialogs.dismiss(progressId)
        }
        return result
    }

    /**
     * Extract a module zip archive into the SWORD download directory and register the
     * resulting books with JSword, without any Activity UI.
     *
     * This is the shared, headless core of module installation. The interactive install flow
     * behind [net.bible.android.view.activity.installzip.InstallZipComposeActivity] delegates
     * here (via `DocumentInstallService`/[net.bible.service.installzip.InstallCommitter], passing
     * a progress callback), and the cloud document-sync layer
     * ([net.bible.service.cloudsync.documents.DocumentArchiver]) also delegates here so that the
     * install path is not duplicated. The link named the classic `InstallZip` Activity until
     * slice S16 deleted it; the import that resolved that link had to go with it, since an
     * unresolved import is a compile error rather than a mere Dokka warning.
     *
     * The archive may contain an [ANDBIBLE_BACKUP_MANIFEST_FILENAME] manifest entry
     * (which is skipped) plus module files at modulesDir-relative paths: SWORD conf files
     * under mods.d plus data under modules, or sqlite-based MyBible/MySword/e-Sword files,
     * or an epub directory tree. After extraction, all addManuallyInstalled discovery
     * functions run so newly extracted books of every supported type are registered.
     *
     * @param newSource supplies a fresh [Source] over the archive (called once; closed by the extraction).
     * @param totalEntries number of zip entries, used only to scale [onProgress]; pass 0 to
     *   skip progress scaling.
     * @param onProgress optional progress callback receiving a 0..100 percentage.
     * @throws IOException on extraction failure.
     */
    suspend fun extractAndRegisterModuleArchive(
        newSource: () -> Source,
        totalEntries: Int = 0,
        onProgress: ((percent: Int) -> Unit)? = null,
    ) = withContext(Dispatchers.IO) {
        val confFiles = ArrayList<Path>()
        val targetDirectory = SwordBookPath.getSwordDownloadDir().withPlatformSeparators()
        val errors: MutableList<String> = mutableListOf()
        var firstError: IOException? = null
        // Stage outside the live tree. A durable publish journal lets cold startup remove an interrupted generation.
        val transaction = net.bible.service.installzip.SwordInstallTransaction(targetDirectory, dirs.internalFilesDir, fileSystem)
        val staged = LinkedHashMap<Path, Path>() // final path -> staged sibling
        val bufferedConfs = LinkedHashMap<Path, ByteArray>()
        val myBibleDecisions = LinkedHashMap<Path, String>()
        val previousMyBibleDecisions = LinkedHashMap<Path, String?>()
        var extractionFailure: Throwable? = null
        val removedMyBibleBooks = mutableListOf<Book>()
        var modulePublishComplete = false
        val asides = LinkedHashMap<Path, Path>() // live conf -> its ".old" aside copy during the publish phase
        val epubStaging = newEpubStagingDir(targetDirectory)
        val epubStaged = LinkedHashMap<Path, Path>() // EPUB staged file -> its ".part" sibling (inside the staging tree)
        val epubModules = linkedSetOf<String>()
        val epubFailures = mutableListOf<String>()
        var publishStep = 0
        var dataReplaced = false
        // Staging trees of a crashed earlier install are never reused: sweep them (not those of running installs).
        sweepStaleEpubStagingDirs(targetDirectory)
        /**
         * The on-disk spelling of [path] when this filesystem aliases it case-insensitively, else [path].
         * Resolved by listing the parent: realpath() does not correct case on Linux/Android case-insensitive
         * storage (FUSE external storage). A path that does not exist is a new file under its given spelling;
         * blind lowercasing would merge distinct modules on case-sensitive Linux/iOS storage.
         */
        fun onDiskSpelling(path: Path): Path {
            if (!fileSystem.exists(path)) return path
            val siblings = fileSystem.listOrNull(path.parent!!).orEmpty()
            if (path in siblings) return path
            val aliases = siblings.filter { it.name.equals(path.name, ignoreCase = true) }
            // Several case variants side by side prove a case-sensitive directory, where `exists` cannot alias.
            // Choosing one would replace or pin the wrong module, so refuse rather than guess.
            if (aliases.size > 1) throw IOException("Ambiguous MyBible module name ${path.name}: ${aliases.joinToString { it.name }}")
            return aliases.singleOrNull() ?: path
        }
        fun myBibleTarget(name: String): Path = onDiskSpelling(targetDirectory / moduleArchiveTargetName(name))
        try {
            ZipReader(newSource()).use { zip ->
                var entryNum = 0
                while (true) {
                    val ze = zip.nextEntry() ?: break
                    val name = safeZipEntryPath(ze.name)
                        ?: throw IOException("Unsafe ZIP entry name")
                    if (name == ANDBIBLE_BACKUP_MANIFEST_FILENAME) continue

                    if (!ze.isDirectory && name.endsWith(MYBIBLE_VERSIFICATION_SUFFIX)) {
                        val moduleName = moduleArchiveTargetName(name.removeSuffix(MYBIBLE_VERSIFICATION_SUFFIX))
                        if (!moduleName.startsWith("mybible/") || !moduleName.endsWith(".sqlite3", ignoreCase = true)) {
                            throw IOException("Invalid MyBible versification entry")
                        }
                        val requested = zip.entry.buffer().readUtf8().trim()
                        val decision = if (Versifications.instance().getVersification(requested) != null) requested else {
                            Log.w(TAG, "Unsupported MyBible versification '$requested'; restoring with KJVA")
                            "KJVA"
                        }
                        val previous = myBibleDecisions.put(myBibleTarget(moduleName), decision)
                        if (previous != null) throw IOException("Duplicate MyBible versification entry: $moduleName")
                        continue
                    }
                    val segments = name.split('/')
                    // Archives must not be able to plant a journal that cold startup treats as trusted ownership.
                    if (segments.first().startsWith(".sword-install-", ignoreCase = true) ||
                        segments.first().startsWith(".sword-committed-", ignoreCase = true)) {
                        throw IOException("ZIP entry uses the private install transaction namespace")
                    }
                    // "epub/<name>/..." is an EPUB entry, and so is the bare directory entry "epub/<name>/".
                    val isEpubEntry = segments[0] == "epub" && (segments.size >= 3 || (segments.size == 2 && ze.isDirectory))
                    if (isEpubEntry) {
                        epubModules.add(segments[1])
                        if (segments.size == 2) continue // nothing to stage; never create the live folder
                    }
                    // Never overwrite files used by an open EPUB owner while reading the archive.
                    val targetName = moduleArchiveTargetName(name)
                    val file = if (!isEpubEntry && targetName.startsWith("mybible/") &&
                        targetName.endsWith(".sqlite3", ignoreCase = true)) myBibleTarget(targetName)
                    else (if (isEpubEntry) epubStaging else targetDirectory) / targetName
                    val isConf = name.startsWith(SwordConstants.DIR_CONF) && name.endsWith(SwordConstants.EXTENSION_CONF)
                    if (isConf) confFiles.add(file)

                    val dir = if (ze.isDirectory) file else file.parent
                    if (dir != null) fileSystem.createDirectories(dir)

                    if (ze.isDirectory) continue
                    try {
                        if (isConf) {
                            bufferedConfs[file] = zip.entry.buffer().readByteArray()
                        } else {
                            val parts = if (isEpubEntry) epubStaged else staged
                            val part = parts.getOrPut(file) {
                                if (isEpubEntry) file.parent!! / (file.name + ".part") else transaction.stage(file)
                            }
                            openSink(part).buffer().use { it.writeAll(zip.entry) }
                        }
                    } catch (e: IOException) {
                        errors.add(file.name)
                        // Kept as the cause: it tells whether, for one, the storage was full.
                        if (firstError == null) firstError = e
                        Log.e(TAG, "Error in writing ${file.name}", e)
                    }
                    entryNum++
                    if (onProgress != null && totalEntries > 0) {
                        onProgress((entryNum.toFloat() / totalEntries.toFloat() * 100).toInt())
                    }
                }
                if (errors.isNotEmpty()) {
                    throw IOException("Could not write module files: ${errors.joinToString(", ")}", firstError)
                }
            }
            val incomingMyBibleFiles = staged.keys.filter {
                val relative = it.relativeTo(targetDirectory).toString().replace('\\', '/')
                relative.startsWith("mybible/") && relative.endsWith(".sqlite3", ignoreCase = true)
            }.toSet()
            // New live files do not exist yet. Resolve sidecar aliases against the staged tree,
            // which has the same filesystem case semantics, regardless of ZIP entry ordering.
            for (file in myBibleDecisions.keys.toList().filter { it !in incomingMyBibleFiles }) {
                val candidate = transaction.stage(file)
                val match = if (fileSystem.exists(candidate)) {
                    val staging = onDiskSpelling(candidate)
                    incomingMyBibleFiles.firstOrNull { staged.getValue(it) == staging }
                } else null
                if (match == null) throw IOException("MyBible versification entry has no matching module")
                val decision = myBibleDecisions.remove(file)!!
                if (myBibleDecisions.put(match, decision) != null) {
                    throw IOException("Duplicate MyBible versification entry: $match")
                }
            }
            // Finish migration of existing installations before any incoming files become discoverable.
            if (incomingMyBibleFiles.isNotEmpty() && !migrateLegacyMyBibleModules()) {
                throw IOException("Could not migrate existing MyBible numbering")
            }
            // Snapshot only the replaced SWORD module's own files, never the whole modules tree.
            // Do this before publishing: its old DataPath may differ from the new version's.
            val obsoleteFiles = linkedSetOf<Path>()
            // Case-insensitive storage (Android external files, macOS, Windows) makes "KJV.conf" and "kjv.conf" one file,
            // so a path that equals any published path ignoring case is never obsolete.
            val publishedKeys = HashSet<String>().apply {
                (staged.keys + staged.values + bufferedConfs.keys).forEach { add(it.withPlatformSeparators().toString().lowercase()) }
            }
            fun isPublished(path: Path) = path.withPlatformSeparators().toString().lowercase() in publishedKeys
            val installed = Books.installed().getBooks()
            val incomingInitials = bufferedConfs.map { (conf, bytes) -> SwordBookMetaData(bytes, conf.name).initials }.toSet()
            // Another registered module may share a DataPath. Never publish (or later recover by deleting)
            // its files while leaving that owner's conf discoverable.
            for (other in installed) {
                if (other.initials in incomingInitials || other.bookMetaData.driver !is SwordBookDriver) continue
                val location = other.bookMetaData.location?.let { bookLocationPathOrNull(it) } ?: continue
                val shared = staged.keys.filter { path ->
                    val candidate = path.normalized().toString().replace('\\', '/').lowercase()
                    val owner = location.toString().replace('\\', '/').lowercase()
                    candidate == owner || candidate.startsWith("$owner/")
                }
                for (path in shared) {
                    val part = staged.getValue(path)
                    val size = fileSystem.metadataOrNull(path)?.size
                    val identical = size != null && size == fileSystem.metadata(part).size &&
                        fileSystem.source(path).buffer().use { live ->
                            fileSystem.source(part).buffer().use { pending ->
                                var remaining = size
                                var equal = true
                                while (remaining > 0 && equal) {
                                    val count = minOf(8192L, remaining)
                                    equal = live.readByteString(count) == pending.readByteString(count)
                                    remaining -= count
                                }
                                equal
                            }
                        }
                    if (!identical) throw IOException("Archive replaces data shared with module ${other.initials}")
                    // Unchanged shared files are not transaction-owned: neither publish nor recovery may touch them.
                    fileSystem.delete(part)
                    staged.remove(path)
                }
            }
            for ((conf, bytes) in bufferedConfs) {
                val incoming = SwordBookMetaData(bytes, conf.name)
                val previous = installed.firstOrNull { it.initials == incoming.initials } ?: continue
                if (previous.bookMetaData.driver !is SwordBookDriver) continue
                val metadata = previous.bookMetaData as? SwordBookMetaData ?: continue
                val oldDir = metadata.location?.let { bookLocationPathOrNull(it) }
                if (oldDir != null) try {
                    obsoleteFiles.addAll(obsoleteModuleFiles(previous, oldDir, targetDirectory, installed) { isPublished(it) })
                } catch (e: Exception) {
                    // Leftover files are harmless; failing to inspect them must not stop the update.
                    Log.e(TAG, "Could not list the old files of ${previous.initials}; leaving them in place", e)
                }
                metadata.configFile?.withPlatformSeparators()?.let { oldConf ->
                    if (!isPublished(oldConf) && oldConf.parent == conf.parent) obsoleteFiles.add(oldConf)
                }
            }
            for (file in incomingMyBibleFiles) {
                previousMyBibleDecisions[file] = MyBibleVersificationStore.readSaved(file)
            }
            // Release live SQLite handles before the transaction moves originals out of the scanned tree.
            for (book in installed.filter { it.isManuallyInstalledMyBibleBook && it.dbPath.normalized() in incomingMyBibleFiles }) {
                Activator.deactivate(book)
                ((book as? SwordBook)?.backend as? MyBibleSqliteBackend)?.state?.close()
                Books.installed().removeBook(book)
                removedMyBibleBooks.add(book)
            }
            transaction.beginPublish(staged.keys + bufferedConfs.keys + obsoleteFiles + bufferedConfs.keys.flatMap {
                listOf(it.parent!! / (it.name + ".old"), it.parent!! / (it.name + ".tmp"))
            }, previousMyBibleDecisions)
            // Publish. An installed module's conf is first moved aside (".old", ignored by the scan), so a kill while
            // the data files are replaced leaves the module ABSENT, never the old conf next to mixed old/new data.
            // Then data files, then each new conf through "<conf>.tmp" + atomic move; only then are ".old" files dropped.
            for (file in bufferedConfs.keys) {
                if (fileSystem.exists(file)) {
                    val old = file.parent!! / (file.name + ".old")
                    fileSystem.atomicMove(file, old)
                    asides[file] = old
                }
            }
            for ((file, part) in staged) {
                onPublishStep(publishStep++)
                dataReplaced = true
                fileSystem.atomicMove(part, file)
            }
            staged.clear()
            // EPUB parts only complete files inside the private staging tree; they are not SWORD data and must not
            // count as "data replaced" for the conf restore below.
            for ((file, part) in epubStaged) fileSystem.atomicMove(part, file)
            epubStaged.clear()
            for ((file, bytes) in bufferedConfs) {
                onPublishStep(publishStep++)
                dataReplaced = true
                val tmp = file.parent!! / (file.name + ".tmp")
                fileSystem.write(tmp) { write(bytes) }
                fileSystem.atomicMove(tmp, file)
            }
            // A failed decision write aborts the transaction before any new module is registered.
            for (file in incomingMyBibleFiles) {
                MyBibleVersificationStore.restore(file, myBibleDecisions[file] ?: "KJVA")
            }
            // A failed staging/publish must never remove old files. Only prune after all new confs landed.
            for (obsolete in obsoleteFiles) runCatching { fileSystem.delete(obsolete, mustExist = false) }
                .onFailure { Log.w(TAG, "Could not remove obsolete module file $obsolete", it) }
            for (old in asides.values) runCatching { fileSystem.delete(old) }
            asides.clear()
            transaction.complete()
            modulePublishComplete = true
            // One failing EPUB must not stop the others, nor the SWORD registration below: collect and rethrow later.
            for (name in epubModules) {
                val dir = targetDirectory / "epub" / name
                val newTree = epubStaging / "epub" / name
                if (!fileSystem.exists(newTree)) continue
                try {
                    publishStagedEpub(dir, newTree, targetDirectory, strings, env)
                } catch (e: Exception) {
                    if (e is kotlin.coroutines.cancellation.CancellationException) throw e
                    Log.e(TAG, "Could not install EPUB $name", e)
                    epubFailures.add("$name: ${e.message ?: e::class.simpleName}")
                }
            }
        } catch (failure: Throwable) {
            extractionFailure = failure
            throw failure
        } finally {
            try {
                for (part in staged.values) runCatching { fileSystem.delete(part) }
                for (file in bufferedConfs.keys) runCatching { fileSystem.delete(file.parent!! / (file.name + ".tmp")) }
                // SWORD still uses absence rather than mixed old/new files after a failed publish.
                for ((file, old) in asides) runCatching {
                    if (!dataReplaced && !fileSystem.exists(file)) fileSystem.atomicMove(old, file) else fileSystem.delete(old)
                }
                if (!modulePublishComplete && fileSystem.exists(transaction.staging)) {
                    transaction.rollback(removePublished = dataReplaced)
                }
                if (!modulePublishComplete) {
                    // Reuse old metadata only after both bytes and numbering were restored successfully.
                    for (book in removedMyBibleBooks) {
                        if (fileSystem.exists(book.dbPath)) Books.installed().addBook(book)
                    }
                }
            } catch (rollbackFailure: IOException) {
                Log.e(TAG, "Could not roll back module archive; journal retained at ${transaction.staging}", rollbackFailure)
                val original = extractionFailure
                if (original != null) original.addSuppressed(rollbackFailure) else throw rollbackFailure
            } finally {
                releaseEpubStagingDir(epubStaging)
            }
        }
        // Load configuration files & register SWORD books
        val bookDriver = SwordBookDriver.instance()
        for (confFile in confFiles) {
            val me = SwordBookMetaData(confFile, directoryKUri(targetDirectory))
            me.setDriver(bookDriver)
            SwordBookDriver.registerNewBook(me)
        }
        // Discover & register all other (manually installed) book types
        addManuallyInstalledMyBibleBooks()
        addManuallyInstalledMySwordBooks()
        addManuallyInstalledESwordBooks()
        // One summary for every module of this rescan that cannot be opened, not one message per module (#4293).
        net.bible.service.sword.flushModuleLoadFailures()
        addManuallyInstalledEpubBooks(strings, env)
        addManuallyInstalledTtfBooks()
        addManuallyInstalledBackgroundImageBooks()
        addManuallyInstalledCsvPromptBooks()
        if (epubFailures.isNotEmpty()) throw IOException("Could not install EPUB modules: ${epubFailures.joinToString("; ")}")
    }

    /**
     * Install an `.abmd.zip` module archive (the format produced by [createSingleModuleZip])
     * headlessly — no Activity, dialogs or progress UI — and report whether the expected
     * document is now present in [Books.installed].
     *
     * @param file the archive to install.
     * @param expectedInitials initials of the document expected to appear after install;
     *   if null, success is reported when [Books.installed] grew.
     * @return true if installation succeeded and the document is registered.
     */
    suspend fun installModuleArchive(file: Path, expectedInitials: String? = null): Boolean =
        withContext(Dispatchers.IO) {
            val countBefore = Books.installed().getBooks().size
            try {
                extractAndRegisterModuleArchive({ fileSystem.source(file) })
            } catch (e: Exception) {
                Log.e(TAG, "Failed to install module archive ${file.name}", e)
                return@withContext false
            }
            val installed = Books.installed()
            val ok = if (expectedInitials != null) {
                installed.getBook(expectedInitials) != null
            } else {
                installed.getBooks().size > countBefore
            }
            if (ok) {
                DocumentChanges.notifyInstalledChanged()
            }
            ok
        }

    private val internalDbDir: Path get() = env.databasePath(OLD_MONOLITHIC_DATABASE_NAME).toPath().parent!!
    val internalDbBackupDir: Path get() = (dirs.internalFilesDir / "backup").also { fileSystem.createDirectories(it) }

    /** Restores the automatic backup [file]; errors are reported as [restoreAppDatabaseViaIntent] reports them. */
    suspend fun restoreFromLocalBackupFile(host: BackupHost, file: Path) = restorePickedBackup(
        pick = { PickedSource(NetUtil.fileKUri(file).toString(), file.name, null) },
        restore = { restoreAppDatabaseFromSourceWithUI(host, it) },
        reportError = { message, cause -> reportFailure(host, message, cause) },
        fallbackError = { strings.errorOccurred },
    )

    suspend fun resetDatabase(
        dbFileName: String,
        syncCategory: SyncableDatabaseDefinition?
    ) {
        val dbName = strings.databaseTitle(dbFileName)
        val confirmed = confirm(
            lead = strings.resetDatabaseLead(dbName),
            detail = strings.resetDatabaseDetail,
            confirmText = strings.resetDatabaseButton,
            destructive = true,
        )
        if (!confirmed) return
        try {
            withContext(Dispatchers.IO) { undoInterruptedRestore() }
        } catch (e: RestoreFailedException) {
            tellThatRestoreIsNotUndone(e)
            return
        }

        withContext(Dispatchers.IO) {
            reloadingAfterReplace {
                val syncWasOn = mutableSetOf<SyncableDatabaseDefinition>()
                var dataAsBefore = true
                try {
                    withSyncOff(listOfNotNull(syncCategory), syncWasOn) {
                        DatabaseContainer.replacingDatabases { token ->
                            // Prompts and admission stay cancellable; once the file is deleted the reset must be finished.
                            currentCoroutineContext().ensureActive()
                            withContext(NonCancellable) {
                                if (DatabaseContainer.ready) DatabaseContainer.instance // open it before, as that is slow
                                DatabaseContainer.closingForReplaceOwned(token) {
                                    if (DatabaseContainer.ready) DatabaseContainer.instance.closeForReplaceOwned(dbFileName, token)
                                    setUnfinishedMergeAside(dbFileName)
                                    dataAsBefore = false
                                    deleteAppDatabase(dbFileName) // the file, its journal/WAL leftovers and Room's .lck
                                    DatabaseContainer.resetOwned(token)
                                }
                                if (DatabaseContainer.ready) {
                                    DatabaseContainer.instance
                                    if (syncCategory != null) {
                                        afterRestore(listOf(syncCategory))
                                    }
                                } else turnSyncOffInSettingsFile(listOfNotNull(syncCategory))
                            }
                        }
                    }
                } catch (e: Throwable) {
                    if (dataAsBefore) turnSyncOnAgain(syncWasOn)
                    throw e
                }
            }
        }

        showMessage(strings.resetDatabaseSuccess)
    }

    /** One file of the automatic backups list. [beforeUpdate]: made just before the update to [appVersion] (#4415). */
    data class BackupFileInfo(
        val appVersion: Int?,
        val displayDate: String,
        val file: Path,
        val beforeUpdate: Boolean = false,
    )

    /** Describes the automatic backups [files]; give the whole folder, as [updateBackups] compares the files. */
    fun parseBackupFiles(files: List<Path>): List<BackupFileInfo> {
        val names = files.map { AutoBackupName.parse(it.name) }
        val updates = updateBackups(names.filterNotNull(), ALL_DB_FILENAMES.map { maxDatabaseVersion(it) })
        return files.zip(names) { file, name ->
            if (name == null) return@zip BackupFileInfo(null, file.name, file)
            // The names the app writes are valid dates; the groups are reassembled, not re-parsed.
            val displayDate = name.run {
                "${date.substring(0, 4)}-${date.substring(4, 6)}-${date.substring(6, 8)} " +
                    "${time.substring(0, 2)}:${time.substring(2, 4)}:${time.substring(4, 6)}"
            }
            BackupFileInfo(name.appVersion, displayDate, file, beforeUpdate = name in updates)
        }
    }

    private val TAG = "BackupControl"
}
