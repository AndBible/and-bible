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

import net.bible.android.database.BookmarkDatabase
import net.bible.sharedcore.settings.SkipGapResult
import kotlinx.coroutines.IO
import net.bible.sharedcore.ui.dialog.DialogAnswer
import okio.Path.Companion.toPath
import okio.Path
import okio.FileSystem
import net.bible.sharedcore.platform.cloud.CloudFile
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlin.time.Clock
import net.bible.sharedcore.platform.CoreStrings

import net.bible.sharedcore.log.Log
import net.bible.sharedcore.platform.sync.SyncScheduler
import androidx.annotation.VisibleForTesting
import net.bible.service.db.useWriterConnectionMarked
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.bible.android.control.activity.ActivityKind
import net.bible.android.control.event.UserMessages
import net.bible.android.database.LogEntry
import net.bible.android.database.SyncConfiguration
import net.bible.android.database.SyncStatus
import net.bible.service.cloudsync.documents.DocumentSyncSettings
import kotlinx.coroutines.sync.Semaphore
import net.bible.service.common.asyncMap
import net.bible.service.common.createTempFile
import net.bible.service.cloudsync.merge.mergeSnapshotIntoLocal
import net.bible.service.cloudsync.merge.prepareMergeSnapshot
import net.bible.service.db.DatabaseContainer
import net.bible.service.db.InterruptedMergeRecovery
import net.bible.service.db.MERGE_FINISHED
import net.bible.service.db.MERGE_ORIGINAL_SUFFIX
import net.bible.service.db.MERGE_RUNNING
import net.bible.service.db.MERGE_STATE_KEY
import net.bible.service.db.MergeNote
import net.bible.service.db.RunningMerges
import net.bible.service.db.flushToDisk
import net.bible.service.db.MERGE_PARTIAL_SUFFIX
import net.bible.service.llm.AiDatabaseLifetime
import net.bible.service.db.exec
import net.bible.service.db.openSqlite
import net.bible.service.db.queryLong
import net.bible.service.db.repairStoredKjvaOrdinals
import net.bible.service.db.replaceDatabaseFile
import net.bible.service.db.requireIntactDatabase
import net.bible.sharedcore.event.EventSource
import net.bible.sharedcore.event.Events
import net.bible.sharedcore.settings.SettingsItem
import net.bible.sharedcore.ui.dialog.AppDialogController
import net.bible.sharedcore.ui.dialog.AppDialogRequest
import net.bible.sharedcore.ui.dialog.AppDialogResult
import okio.FileNotFoundException
import okio.IOException

const val GZIP_MIMETYPE = "application/gzip"

const val SYNC_FOLDER_FILE_ID_KEY = "syncId"
const val SYNC_DEVICE_FOLDER_FILE_ID_KEY = "deviceFolderId"
const val LAST_PATCH_WRITTEN_KEY = "lastPatchWritten"

/**
 * Per-category config: the name of this device's folder in the sync folder, chosen anew at every join (#4298). Absent
 * for a join made before it: the folder is then named [CloudSync.syncDeviceName].
 */
const val SYNC_DEVICE_FOLDER_NAME_KEY = "deviceFolderName"

/**
 * Per-category config: the [CloudSync.syncDeviceName] of the install whose join made the device folder. Another install
 * that finds this database (a copy, or an OS restore under a new device identifier) makes a folder of its own instead of
 * numbering into this one (see [CloudSync]'s `prepareDeviceFolder`).
 */
const val SYNC_DEVICE_FOLDER_OWNER_KEY = "deviceFolderOwner"

/**
 * Per-category config: the device folders held back by a patch gap (#4294), one name per line. Their folders are
 * listed in full on every pass.
 */
const val PATCH_GAP_DEVICES_KEY = "patchGapDevices"

/**
 * Per-category config: each device folder's patch listing watermark (#4294), one `folder id<TAB>epoch millis` per line
 * (by id: two device folders of a legacy Drive sync folder can share a name). A folder's files are listed from its
 * watermark on (less [PATCH_LISTING_OVERLAP_MS]); a folder without one is listed in full. A watermark moves only on a
 * pass that listed its folder and applied every pending patch there, never during a hold, and it moves to the newest
 * file time listed in that folder, never to this device's clock (#4299): the listing filters by the server's times
 * (Nextcloud: the uploader's clock), so a steady clock skew between this device and the server or between devices can
 * no longer hide a later patch (for a clock that jumps, see [PATCH_LISTING_OVERLAP_MS]).
 *
 * Stored in the clock the adapter filters by ([CloudAdapter.listingClockOffsetMs]; WebDAV: the server's), as the
 * adapter listed the file ([CloudAdapter.listingClockTime]; capped with the pass's offset), and converted to this
 * device's clock with the offset of the pass that reads it. A watermark kept in this device's
 * clock moved with every correction of that clock: a WebDAV device whose clock ran an hour ahead and was then
 * corrected listed from an hour too late and hid the patches of that hour (#4299 follow-up); one kept only in the
 * listing's clock does the same when the server's clock is corrected, so the watermarks are also kept in this
 * device's clock ([PATCH_DEVICE_WATERMARKS_KEY]) and the lower bound of the two is used. A watermark is stored no
 * later than the pass that stores it (an uploader's clock ahead); one read later than the pass that reads it (this
 * device's clock once set ahead, then corrected) is dropped, and its folder is listed in full. Absent (a version from
 * before it, including one that kept [LEGACY_PATCH_WATERMARKS_KEY] in this device's clock): every folder is listed in
 * full until a pass applies everything (one pass unless held), since `LAST_SYNCHRONIZED_KEY`, the single watermark of
 * old, came from this device's clock and may have hidden a patch; it is now only the "Last updated" time and the base
 * of [SyncableDatabaseAccessor.hasChanges].
 */
const val PATCH_WATERMARKS_KEY = "patchListingWatermarks"

/**
 * The per-folder watermarks of the versions before #4299's follow-up, in this device's clock (WebDAV file times were
 * converted to it). Never read: on WebDAV such a value would be read in the server's clock and could hide patches, so
 * the first pass lists every folder in full instead (see [PATCH_WATERMARKS_KEY]). Removed with the other listing state.
 */
const val LEGACY_PATCH_WATERMARKS_KEY = "patchWatermarks"

/**
 * Per-category config: the same watermarks as [PATCH_WATERMARKS_KEY], kept in this device's clock (the file times as
 * the adapter converted them), same format. A folder is listed from the lower of the two, each converted to this
 * device's clock: one kept in the listing's clock hides a patch when the server's clock is set back between two
 * passes (a WebDAV server an hour ahead, then corrected: the patches stamped after the correction lie below it), one
 * kept in this device's clock when this device's clock is set back (#4299 follow-up). Each is wrong only when its own
 * clock moved back, so the lower one is right unless both did. A folder without one (a build that kept only the
 * listing's) is bounded by the other alone; a folder whose watermark in either clock is later than the pass is listed
 * in full.
 */
const val PATCH_DEVICE_WATERMARKS_KEY = "patchDeviceWatermarks"

/**
 * Per-category config: when each device folder was last listed in full (no time bound, no token) by a pass that then
 * applied everything, one `folder id<TAB>epoch millis` (this device's clock) per line. A folder not listed in full for
 * [PATCH_FULL_LISTING_INTERVAL_MS] (or without an entry, or with one later than the pass: a clock set back) is listed
 * in full. It caps every way a patch can lie hidden below its folder's bound or behind an unchanged-looking token
 * (an uploader's clock set back by more than [PATCH_LISTING_OVERLAP_MS] between its uploads, an upload slower than the
 * overlap, a server that copies or restores file times, a folder etag that does not change) at a day: without it such
 * a patch waited until its device uploaded again, which a device that is gone never does.
 *
 * A folder missing from a pass's folder list keeps its entries here and in the other listing keys (a file-tree store can
 * deliver a folder late) until its full listing is overdue; an applied pass then drops them all: on its return it is
 * listed in full whatever is stored, so a folder that is gone for good leaves nothing behind at no cost. A folder with
 * no full-listing time here counts as overdue, so the first applied pass that misses it drops its state. That is only a
 * folder no applied pass has listed in full yet (one seen only by holding passes, which record no times): such a
 * folder is listed in full on its next applied pass anyway, so dropping its state costs nothing either.
 */
const val PATCH_FULL_LISTINGS_KEY = "patchFullListings"

/** How often each device folder is listed in full at the least ([PATCH_FULL_LISTINGS_KEY]). */
const val PATCH_FULL_LISTING_INTERVAL_MS = 24 * 60 * 60_000L

/**
 * Per-category config: each device folder's listing token ([PatchFolderListing.tokens]; WebDAV: the folder's mtime), one
 * `folder id<TAB>token` per line. Stored, like the watermarks, only by a pass that applied every pending patch, so a
 * token says "everything this folder held then is applied": the next pass hands it back
 * ([PatchFolderQuery.unchangedToken]) and the adapter may leave the folder out while it is unchanged (a quiet folder
 * then costs no request). Not handed back for a folder that must be listed in full: a held one, one relisted to
 * confirm a gap, one whose daily full listing is due ([PATCH_FULL_LISTINGS_KEY]), and every folder while the watermarks are not trusted (a reset, the first pass after the update, a
 * watermark later than the pass).
 */
const val PATCH_LISTING_TOKENS_KEY = "patchListingTokens"

/**
 * A folder's patches are listed from this much below its watermark. A patch file's time may lie below the time the pass
 * that should have seen it started: Nextcloud stores the uploader's clock in whole seconds, taken before an upload
 * that may end after that pass listed the folder. Files listed twice cost nothing (a number at or below the loaded
 * count is dropped without a query). A patch hidden below the overlap (an upload slower than it, or clock skew larger
 * than it between the uploads of one device folder) is found only when its device uploads a later one; if it is that
 * device's last patch, a later patch of another device that references rows it created can be applied first, and the
 * foreign key clean-up deletes those rows. The same holds for an uploader whose clock is set back between its uploads
 * by more than the overlap (also after its earlier file times were capped at a pass, see [PATCH_WATERMARKS_KEY]). Each
 * such patch is found at the latest by its folder's daily full listing ([PATCH_FULL_LISTINGS_KEY]). A correction of
 * this device's clock or of a WebDAV server's hides nothing: each folder is listed from the lower of its watermarks in
 * the two clocks ([PATCH_DEVICE_WATERMARKS_KEY]).
 */
const val PATCH_LISTING_OVERLAP_MS = 15 * 60_000L

/**
 * Per-category config: this install's previous device folders which lost patch files on the server (#4300: a server
 * restored from an older backup, files deleted by hand) and were replaced by a folder made again, whose first patch
 * carries the whole log; one per line, see [SupersededFolder]. Once that patch is recorded, and the old folder holds
 * nothing that is only there, it is deleted (on iCloud only its listed patches, see [deleteSupersededDeviceFolder];
 * the entry then stays), so the other devices stop holding at its hole (they release a held folder
 * that is gone once its replacement is listed, see [isReplacementDeviceFolder]). Kept until the delete succeeds: a process
 * death between the upload and the delete, or a failed delete, deletes them on a later pass; a folder made again
 * meanwhile adds to the list.
 */
const val SUPERSEDED_DEVICE_FOLDER_KEY = "supersededDeviceFolder"

/**
 * The incident an automatic pass last told the user about when it left the category unjoined (#4075): `incomplete:` or
 * `vanished:` and the cloud folder id. The notice ([CoreStrings.syncJoinWaits]) is shown once per value; the key is
 * removed once the category is joined (also by a join that ran a decision), so a later incident is told again.
 */
const val JOIN_WAIT_NOTIFIED_KEY = "joinWaitNotified"

/**
 * Set by the swap of a "Copy from cloud", removed once the category's listeners were told of the join (#4370). They are
 * told only when the cloud's change files are applied too, which may be a later pass (the download failed, a patch gap
 * holds it, the app was closed), so the mark is stored: [COPY_UNTOLD], or [COPY_HELD_TOLD] when they know of the initial
 * file only. This device's own: stripped from an uploaded or downloaded initial file. Kept by a reset of the sync state,
 * as the copied data stays too; the next finished download tells. Signing out clears it with the whole sync configuration
 * ([net.bible.android.database.SyncDao.clearSyncConfiguration]).
 */
const val COPY_UNTOLD_KEY = "copyUntold"
private const val COPY_UNTOLD = 1L
private const val COPY_HELD_TOLD = 2L

/**
 * When the file of the last "Copy from cloud" was taken into use, by this device's clock: an own log entry from before it
 * is of an earlier membership of the folder, and came with a change file (#4383). This device's own, stripped like
 * [COPY_UNTOLD_KEY], and stays after the copy is finished. A page of My Documents reads it only while the copy is
 * unfinished; a note or StudyPad text reads it at every save that changes another text
 * ([net.bible.android.control.bookmark.BookmarkControl.isUnseenText]).
 */
const val COPY_TIME_KEY = "copyTime"

/**
 * Reading plans config: followed by a plan code, the user's decision to go on with that plan although the copy is
 * unfinished ([COPY_UNTOLD_KEY], #4372). This device's own, stripped like it. The next copy replaces the database, and so
 * asks again.
 */
const val COPY_CONTINUED_KEY_PREFIX = "copyContinued:"

/**
 * How long a patch of this install's own must stay missing from its folder's listing before it counts as lost (#4300),
 * from the pass that first missed it ([OWN_PATCH_SUSPECTED_LOST_KEY]): a listing can miss files that are there. Meanwhile
 * the upload waits (numbering past it would leave a gap for the other devices if it is really lost).
 */
const val OWN_PATCH_LISTING_GRACE_MS = 15 * 60_000L

/**
 * Per-category config: own patches of this install were missing from its device folder's listing (#4300). The folder id
 * and the [SYNC_PASSES_KEY] count then, as `folder id<TAB>passes` (string value), and when it was first seen, by this
 * device's clock (long value). The folder is made again only when a later pass, at least [OWN_PATCH_LISTING_GRACE_MS]
 * later and at least [OWN_PATCH_LOSS_PASSES] completed passes later, still misses them: one listing can miss files
 * that are there (iCloud's container still filling, a listing that lags behind its writes on Google Drive). Removed when
 * a pass lists them all, and by a folder made again. A value without the count (an earlier #4300 build) starts the pass
 * count then.
 */
const val OWN_PATCH_SUSPECTED_LOST_KEY = "ownPatchSuspectedLost"

/**
 * How long [CloudSync]'s look at its own device folder holds in one process before the folder is looked up and listed
 * again (#4300 review B3): a long-running process (a desktop left open) finds a server or OS restore meanwhile without a
 * restart, at the cost of one lookup and one listing of its own folder an hour.
 */
const val OWN_FOLDER_RECHECK_MS = 60 * 60_000L

/**
 * Per-category config: how many passes have committed a patch listing on this install, a counter that only grows (+1
 * per pass that reaches its listing commit, holding or applying). Waits of #4300 that are measured by this device's
 * clock ([OWN_PATCH_SUSPECTED_LOST_KEY], [SUPERSEDED_DEVICE_FOLDER_KEY]) also need [OWN_PATCH_LOSS_PASSES] more of
 * them (#4300 review A M-a): a clock set forward between two passes ended both 15-minute waits at once, so one pass
 * after the listing that missed files could make the folder again, and the next delete the old one. Not stripped from
 * an initial file or a reset: only differences between two readings on this install count.
 */
const val SYNC_PASSES_KEY = "syncPasses"

/**
 * Completed passes ([SYNC_PASSES_KEY]) a #4300 wait needs on top of its time: two, so that one whole pass lies between
 * the pass that started the wait and the one that ends it (the starting pass's own download completes it once).
 */
const val OWN_PATCH_LOSS_PASSES = 2L

/** Per-category config: the [SyncNamespace] this category's stored sync folder was settled under. */
const val SYNC_NAMESPACE_KEY = "syncNamespace"
const val INITIAL_BACKUP_FILENAME = "initial.sqlite3.gz"
const val TAG = "DeviceSync"

/** Bound on a cloud provider's own sign-out (osTicket 3515: Play services may never answer). */
private const val PROVIDER_SIGN_OUT_TIMEOUT_MS = 10_000L

/** Numbers a patch tries before its upload gives up for this pass, each after a listing of the folder (#4298). */
private const val PATCH_NUMBER_ATTEMPTS = 3

class CancelStartedSync: Exception()

/**
 * The category's sync folder ids are not stored although a sync step needs them (a reset or an interrupted join
 * removed them). Not an error to show: the next pass's probe (see [probeJoin]) sees no folder and joins afresh.
 */
class MissingSyncFolderIds(category: String): Exception("Sync folder ids missing for $category")

/**
 * The cloud folder a join fetches from has no initial file (another device's "Copy to cloud" that has not finished, or
 * was cut off). A failed join like a network failure: nothing is recorded, the next pass looks again.
 */
class MissingInitialFile(category: String): IOException("The cloud folder of $category has no initial file")

class CloudSync(
    private val dialogs: AppDialogController,
    private val strings: CoreStrings,
    private val env: net.bible.sharedcore.platform.AppEnvironment,
    private val settings: net.bible.sharedcore.platform.AppSettings,
    private val adapters: CloudAdapterFactory,
    private val scheduler: SyncScheduler,
    private val documentSyncStarter: net.bible.sharedcore.cloud.DocumentSyncStarter,
    private val documents: DocumentSyncProvider,
    private val documentSettings: DocumentSyncSettings,
    private val syncNamespace: String? = null,
) {
    var adapterId: String
        // An unavailable saved backend is disabled, never replaced by a different account/backend.
        get() = adapters.effectiveAdapterId(settings)
        set(value) {
            if (value != adapterId) {
                _adapter = null
                endSignInFailureStreak()
            }
            settings.setString("sync_adapter", value)
        }
    /** Fixes the backend before the first category is enabled (see [pinAdapterOnEnable]). */
    fun pinAdapterOnEnable() = adapters.pinAdapterOnEnable(settings)
    val adapterAvailable: Boolean get() = adapters.isAvailable(settings)
    val syncEnabled: Boolean get() = adapterAvailable && SyncableDatabaseDefinition.ALL.any { it.isSyncEnabled(settings) }
    val adapterChoices get() = adapters.available.map { SettingsItem.Choice(it, adapters.displayName(it)) }

    private var runningSource = EventSource<Boolean>()
    private val runningStateMutable = kotlinx.coroutines.flow.MutableStateFlow(false)
    val runningState: kotlinx.coroutines.flow.StateFlow<Boolean> get() = runningStateMutable

    /** `true` when a cloud sync starts, `false` when it finishes (replaces `CloudSyncEvent`). */
    val runningChanged: Events<Boolean> get() = runningSource

    fun notifySyncRunning(running: Boolean) {
        runningStateMutable.value = running
        runningSource.emit(running)
    }

    private var refreshSource = EventSource<Unit>()

    /** The last concurrent database replace ended; the reading host reloads its workspace (replaces the retired WorkspaceRefreshRequired bus event). */
    val workspaceRefreshRequired: Events<Unit> get() = refreshSource

    @VisibleForTesting fun notifyWorkspaceRefreshRequired() {
        refreshSource.emit(Unit)
    }

    @VisibleForTesting
    fun resetSubscribersForTest() { runningSource = EventSource(); refreshSource = EventSource() }


    private var _adapter: CloudAdapter? = null
    private val adapter: CloudAdapter get() = _adapter!!

    // adapterAvailable reads settings, so it goes last: callers such as BackupControl.beforeRestore ask while the
    // databases are being replaced, and an adapter that never signed in must answer without touching them.
    val signedIn get() = !signInMutex.isLocked && _adapter?.signedIn == true && adapterAvailable

    /**
     * The adapter document sync may use: waits out a sign-in that is running, then returns the adapter only when it is
     * signed in (null otherwise, so document sync stays a quiet no-op as when never signed in).
     *
     * [signIn] publishes `_adapter` before the adapter's own sign-in has finished, so reading `_adapter` directly hands
     * out a half-built adapter. At startup the background pass signs in while [net.bible.android.control.versification.BookInstallWatcher]
     * queues auto-upload ops for every MyBible/EPUB book it registers; those ops failed with "WebDAV adapter not signed in",
     * one sync error per document (#4031). Waiting shares the running sign-in: no second attempt, no prompt.
     */
    internal suspend fun signedInAdapter(): CloudAdapter? {
        while (signInMutex.isLocked) {
            val running = signInDone
            // No running deferred: the holder has not assigned it yet (a gap of one statement), or a `waitForExisting`
            // caller holds the lock for a single read. Poll briefly instead of returning early or spinning hot.
            if (running != null && !running.isCompleted) running.await() else kotlinx.coroutines.delay(1)
        }
        return _adapter?.takeIf { it.signedIn && adapterAvailable }
    }

    val DOCUMENTS_SYNC_FOLDER_NAME_SUFFIX = "documents"

    /** Test helper over the current adapter, signed in or not; document sync uses [signedInAdapter] (#4031). */
    suspend fun documentsSyncFolderId(): String? = documentsSyncFolderId(_adapter ?: return null)

    internal suspend fun documentsSyncFolderId(adapter: CloudAdapter): String? {
        val name = syncFolderName(DOCUMENTS_SYNC_FOLDER_NAME_SUFFIX)
        val existing = adapter.listFiles(name = name).firstOrNull()
        return existing?.id ?: adapter.createNewFolder(name).id
    }

    private val signInMutex = Mutex()
    /** Completed when the sign-in holding [signInMutex] ends; [signedInAdapter] waits on it without taking the lock. */
    @kotlin.concurrent.Volatile private var signInDone: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    /** Whether the last sign-in that failed already told the user (a foreground dialog, or a cancel); false only for a genuine background failure. */
    @kotlin.concurrent.Volatile private var lastSignInFailureReported = true
    /**
     * Whether the current streak of background sign-in failures that need the user already reported its error.
     * Automatic passes run on every app open, network restore and timer pass: one error per streak, not one per pass
     * (on Android each would be a system notification). A foreground failure that needs the user starts the streak too
     * (its dialog already told them). A successful sign-in, a sign-out, a backend change or [endSignInFailureStreak]
     * ends it. Kept in memory only: a new process reports a lasting failure once more.
     */
    private val reportedGeneration = atomic(-1)

    /**
     * Marks the streak of [generation] as reported. True only for the caller that made the mark (a compare-and-set, so
     * two sign-ins cannot both report); false when this generation, or a newer one, was already marked.
     */
    private fun markStreakReported(generation: Int): Boolean {
        while (true) {
            val prev = reportedGeneration.value
            if (prev >= generation) return false
            if (reportedGeneration.compareAndSet(prev, generation)) return true
        }
    }
    /**
     * Ends the background sign-in failure streak, so the next automatic pass that still fails reports it again. Called
     * when the user changes what the sign-in uses (server, user name, password, folder); [adapterId] calls it for a
     * backend change.
     */
    fun endSignInFailureStreak() {
        signInSettingsGeneration.incrementAndGet()
    }

    /**
     * Counts [endSignInFailureStreak] calls. A sign-in that was already running on the old values when the user changed
     * them leaves the streak alone: it must neither report the old value's failure as a new streak nor use up the
     * report meant for the new value.
     */
    private val signInSettingsGeneration = atomic(0)
    suspend fun signIn(background: Boolean = false, onForegroundFailure: (String) -> Unit = {}, waitForExisting: Boolean = false): Boolean? {
        if (!adapterAvailable) return false
        if (!signInMutex.tryLock()) {
            Log.i(TAG, "Already signing in!")
            if (!waitForExisting) return null
            val ok = signInMutex.withLock { _adapter?.signedIn == true }
            // The sign-in waited for may have been a background one, which reports nothing: tell the waiting caller.
            // A foreground one showed its own dialog and a user cancel is no failure: nothing more to say then.
            if (!ok && !background && !lastSignInFailureReported) UserMessages.errorNotification(strings.signInFailedLead, showReportButton = false, background = false, kind = ActivityKind.SYNC)
            return ok
        }
        val done = kotlinx.coroutines.CompletableDeferred<Unit>().also { signInDone = it }
        val generation = signInSettingsGeneration.value
        var errorMessage: String? = null
        var cancelledByUser = false
        var aborted = false
        // Only the user can fix it (consent, a lost or unusable account): a background pass still tells them, quietly (#4266).
        var needsUser = false
        // This background failure needs the user and starts a failure streak: the one that reports it.
        var firstOfStreak = false
        var succeeded = false
        val success = try {
            // #4102 one-time pin. Here and not in the constructor: Koin builds CloudSync on Main during startup
            // (BackupControl), where reading settings cold-opens the database (CoreModuleResolveTest). Every sync
            // signs in first, and this already reads the settings for adapterId; until it runs, effectiveAdapterId
            // gives the same answer.
            adapters.pinLegacyAdapterIfInUse(settings)
            _adapter = if (background) adapters.createForBackground(adapterId) else adapters.create(adapterId)
            try {
                adapter.signIn()
            } catch (e: kotlinx.coroutines.CancellationException) {
                _adapter = null
                aborted = true
                throw e
            } catch (e: CloudSyncUserCancelledException) {
                cancelledByUser = true
                false
            } catch (e: Exception){
                // Logged always: a background pass shows nothing for a failed sign-in, so the log is its only trace (#4031).
                Log.e(TAG, "Sync sign-in failed (background=$background): ${e::class.simpleName}: ${e.message}", e)
                errorMessage = e.message
                // A Google grant only the user can give (#4267), WebDAV wrong credentials, Nextcloud's https requirement.
                needsUser = e is net.bible.service.cloudsync.drive.GoogleAuthRequiredException ||
                    (e is CloudSyncUserFacingException && e.requiresReconnect)
                false
            }.also { succeeded = it; if (!it) _adapter = null }
        } finally {
            // Under the lock, so a pass that fails right after this one sees the streak already ended.
            // Settings changed while this ran on the old values: leave the streak to the next sign-in.
            val current = generation == signInSettingsGeneration.value
            if (succeeded && current) reportedGeneration.compareAndSet(generation, -1)
            firstOfStreak = current && background && needsUser && markStreakReported(generation) &&
                generation == signInSettingsGeneration.value
            // A foreground failure is shown in its dialog: the next automatic pass must not repeat it.
            if (current && !background && needsUser) markStreakReported(generation)
            // A repeat of the streak says nothing: a foreground caller waiting on it must still tell the user.
            lastSignInFailureReported = !background || cancelledByUser || aborted || firstOfStreak
            signInMutex.unlock()
            done.complete(Unit)
        }
        if(!success) {
            if (errorMessage == null) Log.w(TAG, "Sync sign-in did not succeed (background=$background, cancelled by user=$cancelledByUser)")
            if (background && needsUser) {
                if (!firstOfStreak) {
                    Log.i(TAG, "Background sign-in still needs the user; already reported in this failure streak, or the sign-in settings changed meanwhile")
                } else {
                    // No dialog for a pass nobody started; a failed sync item, which leads to the sync settings.
                    val lead = strings.signInFailedLead
                    UserMessages.errorNotification(if (errorMessage.isNullOrBlank()) lead else "$lead $errorMessage",
                        showReportButton = false, background = true, kind = ActivityKind.SYNC)
                }
            }
            if (!background && !cancelledByUser) {
                val lead = strings.signInFailedLead
                onForegroundFailure(if (errorMessage.isNullOrBlank()) lead else "$lead $errorMessage")
                dialogs.await(AppDialogRequest.Message(null, lead, strings.okay, cancellable = false, detail = errorMessage?.takeIf { it.isNotBlank() }))
            }
        }
        return success
    }
    suspend fun signOut() {
        // A running sync still needs its adapter and folder IDs through the patch download.
        syncMutex.withLock {
            _adapter?.let { signOutOfProvider(it) }
            _adapter = null
            endSignInFailureStreak()
            // Stop any in-flight document transfers before wiping their state: they belong to the
            // account just disconnected. store() already returns null now (_adapter == null), so a
            // running drain would no-op anyway, but cancelling it promptly avoids a needless drain.
            clearStoredJoins()
            patchGapsMutable.value = emptyMap()
            refusedUploadPasses.clear()
            // The folders belong to the account just disconnected; a later sign-in must look them up again.
            synchronized(deviceFolderCheckLock) { checkedDeviceFolders.clear(); ownFoldersToListInFull.clear() } // L1-common-ok: atomicfu lock
            documentSyncStarter.stop()
            documents.get().onSignOut()
            DatabaseContainer.databaseAccessorFactories.asyncMap {
                val dbDef = it.invoke()
                val category = dbDef.category
                category.setSyncEnabled(settings, false)
                dbDef.dao.clearSyncStatus()
                dbDef.dao.clearSyncConfiguration()
            }
        }
    }

    /**
     * The provider's own sign-out is best effort: the local reset must complete whatever the provider does (osTicket 3515).
     * Google's sign-out goes through Play services, which can fail (unavailable) or never answer (disabled, missing or
     * updating: it retries every few seconds). A failure escaped into the settings screen's lifecycle scope and crashed
     * the app; a hang kept "Sign Out" spinning with the sync lock held. Both now end in a logged, bounded no-op.
     */
    private suspend fun signOutOfProvider(adapter: CloudAdapter) {
        try {
            val finished = kotlinx.coroutines.withTimeoutOrNull(PROVIDER_SIGN_OUT_TIMEOUT_MS) { adapter.signOut(); true }
            if (finished == null) Log.w(TAG, "Provider sign-out did not finish in $PROVIDER_SIGN_OUT_TIMEOUT_MS ms; resetting locally")
        } catch (e: kotlinx.coroutines.CancellationException) {
            // Our own cancellation propagates; a provider task that was cancelled (Task.await) is just a failed sign-out.
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            Log.w(TAG, "Provider sign-out was cancelled; resetting locally", e)
        } catch (e: Exception) {
            Log.e(TAG, "Provider sign-out failed; resetting locally: ${e::class.simpleName}: ${e.message}", e)
        }
    }

    enum class InitialOperation {MERGE, FETCH_INITIAL, CREATE_NEW}

    /** How many questions the running pass waits on; the one state the flag below is derived from (atomic updates). */
    private val answerWaits = MutableStateFlow(0)

    /** The job of the running [synchronize] (set under its lock): the pass [cancelPassAwaitingAnswer] cancels. */
    @kotlin.concurrent.Volatile private var passJob: Job? = null

    /**
     * True while a pass ([synchronize]) waits on the user's answer: its join plan, or a join's follow-up question (a
     * merge's or fetch's patch gap). The desktop's window close cancels such a pass rather than waiting for it (the answer
     * will not come), so its final push still runs.
     */
    val passAwaitsAnswer: Flow<Boolean> = answerWaits.map { it > 0 }.distinctUntilChanged()

    /** The current value of [passAwaitsAnswer]. */
    val isPassAwaitingAnswer: Boolean get() = answerWaits.value > 0

    /**
     * Cancels the pass that waits on the user's answer ([passAwaitsAnswer]), whoever started it (the desktop driver's
     * timer, Settings' "Sync now"): passes never overlap, so it is the running one. A cancellation, not the dialog's
     * Cancel: nothing is decided or turned off, and the next pass that may ask asks again. Returns false (and cancels
     * nothing) when no pass is waiting on an answer. An answer given just before the cancel may be cut off with the pass:
     * a fetch then looks unjoined and a merge puts the device's data back, both asked again.
     */
    fun cancelPassAwaitingAnswer(): Boolean {
        if (!isPassAwaitingAnswer) return false
        val job = passJob ?: return false
        Log.i(TAG, "Cancelling the sync pass that waits on an answer")
        job.cancel(CancellationException("The pass waiting on an answer was cancelled"))
        return true
    }

    private suspend fun <T> awaitingAnswer(block: suspend () -> T): T {
        answerWaits.update { it + 1 }
        try { return block() } finally { answerWaits.update { it - 1 } }
    }
    private val planMutex = Mutex()

    /**
     * The join questions of one sync start as one collected dialog: a decision per [JoinState.NeedsDecision] probe
     * and a note per [JoinState.NeedsCreate] one, confirmed once. Returns the operation per category (null for a
     * category the user left off), or null when the user cancelled: nothing may then be executed. With no
     * [JoinState.NeedsDecision] probe nothing is asked and every [JoinState.NeedsCreate] one gets
     * [InitialOperation.CREATE_NEW]. One plan dialog at a time ([planMutex]). A tap outside the dialog ("ask later")
     * is null too here; [askJoinPlanAnswer] tells it apart.
     */
    @VisibleForTesting suspend fun askJoinPlan(probes: List<JoinProbe>): Map<SyncableDatabaseDefinition, InitialOperation?>? =
        (askJoinPlanAnswer(probes) as? JoinPlanAnswer.Chosen)?.operations

    /** [askJoinPlan] with the three answers apart: chosen, Cancel, or a tap outside ("ask later", nothing decided). */
    internal suspend fun askJoinPlanAnswer(probes: List<JoinProbe>): JoinPlanAnswer {
        val decisions = probes.filter { it.state is JoinState.NeedsDecision }
        val creates = probes.filter { it.state is JoinState.NeedsCreate }
        val createOps: Map<SyncableDatabaseDefinition, InitialOperation?> = creates.associate { it.category to InitialOperation.CREATE_NEW }
        if (decisions.isEmpty()) return JoinPlanAnswer.Chosen(createOps)
        val name = { c: SyncableDatabaseDefinition -> strings.syncCategoryContents(c.name) }
        val request = AppDialogRequest.SyncJoinPlan(
            title = strings.cloudJoinPlanTitle,
            lead = strings.cloudJoinPlanLead,
            rows = decisions.map { AppDialogRequest.SyncJoinPlan.Row(it.category.name, name(it.category)) },
            uploadNotes = creates.map { strings.cloudJoinUploadNote(name(it.category)) },
            choices = listOf(
                DialogAnswer(JoinChoice.MERGE.value, strings.cloudJoinMerge, strings.cloudJoinMergeDetail),
                DialogAnswer(JoinChoice.FETCH.value, strings.cloudJoinFetch, strings.cloudJoinFetchDetail, destructive = true),
                DialogAnswer(JoinChoice.CREATE.value, strings.cloudJoinCreate, strings.cloudJoinCreateDetail, destructive = true),
                DialogAnswer(JoinChoice.DISABLE.value, strings.cloudJoinDisable, strings.cloudJoinDisableDetail),
            ),
            defaultChoice = JoinChoice.MERGE.value,
            confirmTitle = strings.cloudJoinConfirmTitle,
            confirmLead = strings.cloudJoinConfirmLead,
            outcomeLine = { key, choice ->
                val label = strings.syncCategoryContents(key)
                when (JoinChoice.fromValue(choice)) {
                    JoinChoice.MERGE -> strings.cloudJoinOutcomeMerge(label)
                    JoinChoice.FETCH -> strings.cloudJoinOutcomeFetch(label)
                    JoinChoice.CREATE -> strings.cloudJoinOutcomeCreate(label)
                    JoinChoice.DISABLE, null -> strings.cloudJoinOutcomeDisable(label)
                }
            },
            createOutcomes = creates.map { strings.cloudJoinOutcomeUpload(name(it.category)) },
            warning = strings.cloudJoinWarning,
            nextText = strings.cloudJoinNext,
            backText = strings.cloudJoinBack,
            cancelText = strings.cancel,
            startText = strings.cloudJoinStart,
            replaceText = strings.cloudJoinReplace,
        )
        Log.i(TAG, "planMutex ahead ${decisions.map { it.category }}...")
        val result = planMutex.withLock {
            Log.i(TAG, "... got through planMutex!")
            withContext(Dispatchers.Main) { dialogs.await(request) }
        }
        if (result == AppDialogResult.Neutral) return JoinPlanAnswer.Later // a tap outside: ask again later
        val chosen = (result as? AppDialogResult.SyncJoinChoices)?.choices ?: return JoinPlanAnswer.Cancelled // Cancel, or dropped
        return JoinPlanAnswer.Chosen(decisions.associate {
            val choice = JoinChoice.fromValue(chosen[it.category.name])
            if (choice == null) Log.w(TAG, "No valid join choice for ${it.category}: '${chosen[it.category.name]}', not syncing it")
            it.category to choice?.toOperation()
        } + createOps)
    }

    /**
     * A join decision the user already confirmed ([planJoins]); [fromDecision] false for a `NeedsCreate` category.
     * [folderId] is the cloud folder a decision was made against (null for a create): a decision is only usable while
     * the cloud still shows that folder. A class, not a data class: instances are compared by identity (see [storedJoinToken]).
     */
    private class StoredJoin(val operation: InitialOperation, val fromDecision: Boolean, val folderId: String? = null)

    private val joinStateLock = SynchronizedObject()
    /** Categories whose plan dialog is open (a count per category, so overlapping [planJoins] calls do not clear each other). */
    private val awaitingJoins = HashMap<SyncableDatabaseDefinition, Int>()
    private val storedJoins = LinkedHashMap<SyncableDatabaseDefinition, StoredJoin>()
    private val queuedJoinsMutable = MutableStateFlow<Set<SyncableDatabaseDefinition>>(emptySet())

    /** Categories with a stored, not yet executed join decision: they wait for the next pass (and its [syncMutex]). */
    val queuedJoins: StateFlow<Set<SyncableDatabaseDefinition>> get() = queuedJoinsMutable

    private fun isAwaitingJoin(category: SyncableDatabaseDefinition) = synchronized(joinStateLock) { category in awaitingJoins } // L1-common-ok: atomicfu lock

    /** Removes and returns the stored decision of [category]; the caller is about to act on it (or drop it). */
    private fun takeStoredJoin(category: SyncableDatabaseDefinition): StoredJoin? = synchronized(joinStateLock) { // L1-common-ok: atomicfu lock
        storedJoins.remove(category).also { queuedJoinsMutable.value = storedJoins.keys.toSet() }
    }

    /** Removes the decision of [category] only if it is still [expected]; returns it, or null when another decision (or none) is stored. */
    private fun takeStoredJoinIfSame(category: SyncableDatabaseDefinition, expected: Any): StoredJoin? = synchronized(joinStateLock) { // L1-common-ok: atomicfu lock
        if (storedJoins[category] !== expected) null
        else storedJoins.remove(category).also { queuedJoinsMutable.value = storedJoins.keys.toSet() }
    }

    private fun peekStoredJoin(category: SyncableDatabaseDefinition): StoredJoin? = synchronized(joinStateLock) { storedJoins[category] } // L1-common-ok: atomicfu lock

    /** An opaque identity of the decision stored for [category] right now (null: none), for [dropStoredJoinIfSame]. */
    fun storedJoinToken(category: SyncableDatabaseDefinition): Any? = peekStoredJoin(category)

    /** Drops the decision of [category] only if it is still the one [token] names: a later decision of another caller survives. */
    fun dropStoredJoinIfSame(category: SyncableDatabaseDefinition, token: Any?) {
        if (token == null) return
        synchronized(joinStateLock) { // L1-common-ok: atomicfu lock
            if (storedJoins[category] === token) { storedJoins.remove(category); queuedJoinsMutable.value = storedJoins.keys.toSet() }
        }
    }

    /** Drops the stored decision of [category], if any: a decision must not outlive the switch (or pass) that made it moot. */
    fun dropStoredJoin(category: SyncableDatabaseDefinition) {
        synchronized(joinStateLock) { // L1-common-ok: atomicfu lock
            if (storedJoins.remove(category) != null) queuedJoinsMutable.value = storedJoins.keys.toSet()
        }
    }

    private fun clearStoredJoins() = synchronized(joinStateLock) { storedJoins.clear(); queuedJoinsMutable.value = emptySet() } // L1-common-ok: atomicfu lock

    /** Turns [categories] off and drops their stored decisions: a decision must not outlive the choice that disabled the category. */
    private fun disableJoining(categories: Collection<SyncableDatabaseDefinition>) {
        synchronized(joinStateLock) { // L1-common-ok: atomicfu lock
            categories.forEach { storedJoins.remove(it); it.setSyncEnabled(settings, false) }
            queuedJoinsMutable.value = storedJoins.keys.toSet()
        }
    }

    /** Reports a failed [planJoins] probe directly (no pass runs it): the same three-way split as the pass's init step. */
    private fun reportPlanProbeFailure(dbDef: SyncableDatabaseAccessor<*>, e: Exception) {
        logSyncFailure(dbDef, "probe", e, if (e is IOException) "probably network down" else null)
        val text = when (e) {
            is CloudSyncUserFacingException -> e.message?.takeIf { it.isNotBlank() } ?: strings.syncError
            else -> strings.syncError
        }
        UserMessages.errorNotification(text, showReportButton = e !is CloudSyncUserFacingException, background = false, kind = ActivityKind.SYNC, cause = e)
    }

    /**
     * Plans the join of [categories] outside [syncMutex], so it completes while a pass is running: the categories are
     * marked awaiting (a concurrent pass skips them), earlier stored decisions for them are dropped, they are probed in
     * parallel (the probe is read-only), [onProbed] is called, then one [askJoinPlan] is asked. The confirmed decisions are
     * stored for the next pass ([queuedJoins]), which runs them under [syncMutex]; "Don't sync" disables its category at once.
     * A stored decision is consumed when its pass starts executing the category: if that execute fails the decision is
     * gone and the next pass asks again.
     *
     * With [enable] the categories are turned on after the awaiting mark is set, so no pass can see them enabled but not
     * awaiting; every failure path reverts that together with the cancel handling.
     *
     * Returns false when the user cancelled: exactly [categories] are then turned off. A tap outside the dialog decides
     * nothing: true, after [onLater] (the caller then starts no pass, which would only ask again at once). Any cancellation of the caller
     * (also during the probe or [onProbed]) turns them off too and is rethrown. The awaiting marks are always cleared.
     * A category whose probe fails is reported as a sync error and left as it is (the next pass joins it). The caller
     * signs in first. A [CloudSyncUserFacingException.requiresReconnect] is not acted on here (dropping the adapter
     * would break a running pass); the next pass's own handling does.
     */
    suspend fun planJoins(
        categories: Set<SyncableDatabaseDefinition>, onProbed: () -> Unit = {}, enable: Boolean = false, onLater: () -> Unit = {},
    ): Boolean {
        synchronized(joinStateLock) { // L1-common-ok: atomicfu lock
            categories.forEach { awaitingJoins[it] = (awaitingJoins[it] ?: 0) + 1; storedJoins.remove(it) }
            queuedJoinsMutable.value = storedJoins.keys.toSet()
        }
        try {
            if (enable) categories.forEach { it.setSyncEnabled(settings, true) }
            // A category disabled for this database version is skipped by every pass: no probe, no question.
            val accessors = categories.mapNotNull { DatabaseContainer.databaseAccessorsByCategory[it] }
                .filter { it.dao.getLong("disabledForVersion") != it.version().toLong() }
            val probes = accessors.asyncMap { dbDef ->
                try {
                    probeJoin(dbDef, offerIncomplete = true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    reportPlanProbeFailure(dbDef, e)
                    null
                }
            }.filterNotNull()
            onProbed()
            val asked = probes.filter { it.state is JoinState.NeedsDecision || it.state is JoinState.NeedsCreate }
            if (asked.isEmpty()) return true
            val plan = when (val answer = askJoinPlanAnswer(asked)) {
                is JoinPlanAnswer.Chosen -> answer.operations
                JoinPlanAnswer.Cancelled -> { disableJoining(categories); return false }
                // Nothing decided: the categories stay as they are (on, unjoined) and the next pass asks again.
                JoinPlanAnswer.Later -> { onLater(); return true }
            }
            synchronized(joinStateLock) { // L1-common-ok: atomicfu lock
                for (probe in asked) {
                    val operation = plan[probe.category]
                    val fromDecision = probe.state is JoinState.NeedsDecision
                    if (operation == null) { storedJoins.remove(probe.category); probe.category.setSyncEnabled(settings, false) }
                    else storedJoins[probe.category] = StoredJoin(operation, fromDecision, (probe.state as? JoinState.NeedsDecision)?.preliminaryFolderId)
                }
                queuedJoinsMutable.value = storedJoins.keys.toSet()
            }
            return true
        } catch (e: CancellationException) {
            disableJoining(categories)
            throw e
        } catch (e: Exception) {
            if (enable) disableJoining(categories)
            throw e
        } finally {
            synchronized(joinStateLock) { // L1-common-ok: atomicfu lock
                categories.forEach {
                    val left = (awaitingJoins[it] ?: 1) - 1
                    if (left <= 0) awaitingJoins.remove(it) else awaitingJoins[it] = left
                }
            }
        }
    }

    /** The folder-name prefix: the debug override, or the app id mapped through [SyncNamespace] so release distributions share folders. */
    internal val namespace: String get() = syncNamespace ?: SyncNamespace.forAppId(env.packageName)

    /**
     * The name this install uses for its device folder and its [SyncStatus] rows.
     *
     * [AppEnvironment.deviceIdentifier] is per (signing key, user, device) on Android 8+, so builds signed with
     * the same key (GitHub standard, GitHub discrete, Accrescent) report the same value when installed side by
     * side. Now that they share one sync folder ([SyncNamespace]) they would also share one device folder and
     * number their patches independently, so two installs could upload the same patch number and overwrite
     * each other. A package that [SyncNamespace] maps to the shared namespace therefore appends a short hash of
     * its package id. The hash (not a readable tag) keeps the discrete build's disguise: no package name shows
     * up in cloud folder names.
     *
     * The raw identifier is kept when the package is its own namespace (standard, suffixed and unknown ids), so
     * existing users' device folders do not change. Non-standard builds reset their category state and join
     * afresh on their first sync with the shared folder, so no migration of the old name is needed.
     */
    @VisibleForTesting val syncDeviceName: String get() =
        if (SyncNamespace.forAppId(env.packageName) == env.packageName) env.deviceIdentifier
        else "${env.deviceIdentifier}-${shortStableHash(env.packageName)}"

    @VisibleForTesting fun syncFolderName(category: String): String = "$namespace-sync-$category"

    /**
     * The name of this device's folder for [dbDef]'s category, under which its patches are numbered 1, 2, 3... and its
     * [SyncStatus] rows are kept: the name the join chose ([SYNC_DEVICE_FOLDER_NAME_KEY]), or [syncDeviceName] for a
     * join made before #4298.
     * The stored name can disagree with the folder: see [prepareDeviceFolder].
     */
    private suspend fun deviceFolderName(dbDef: SyncableDatabaseAccessor<*>): String =
        dbDef.dao.getString(SYNC_DEVICE_FOLDER_NAME_KEY) ?: syncDeviceName

    private val deviceFolderCheckLock = SynchronizedObject()
    /**
     * Device folder ids [prepareDeviceFolder] has checked in this process, to the highest patch number known in each and
     * when it was checked (this device's clock; checked again after [OWN_FOLDER_RECHECK_MS]).
     */
    private val checkedDeviceFolders = HashMap<String, Pair<Long, Long>>()

    /** Test-only: forgets what [prepareDeviceFolder] learnt in this process, as a new process would. */
    @VisibleForTesting fun forgetDeviceFolderChecksForTest() = synchronized(deviceFolderCheckLock) { // L1-common-ok: atomicfu lock
        checkedDeviceFolders.clear(); ownFoldersToListInFull.clear(); occasionalFullListings.clear()
    }

    /** Test-only: moves this process's device folder checks [ms] into the past. */
    @VisibleForTesting fun ageDeviceFolderChecksForTest(ms: Long) = synchronized(deviceFolderCheckLock) { // L1-common-ok: atomicfu lock
        for ((id, check) in checkedDeviceFolders.entries.toList()) checkedDeviceFolders[id] = check.first to check.second - ms
        for ((id, at) in occasionalFullListings.entries.toList()) occasionalFullListings[id] = at - ms
    }

    /**
     * When the download last listed in full, in this process, a superseded own folder or a replacement candidate (this
     * device's clock). Both used to be listed in full on every pass, for as long as the folder is kept or the hold lasts,
     * which can be for good (#4300 review B M-c); now once per process and then every [OWN_FOLDER_RECHECK_MS], and
     * incrementally (watermark and token) in between. Safe because what such a full listing is for is found either way:
     * a new file there (a replacement's patch 1, a late patch of the old folder) is newer than the folder's watermark,
     * and one that turns up below it (iCloud delivering an old file late) waits at most an hour. The superseded folder's
     * delete lists it in full itself.
     */
    private val occasionalFullListings = HashMap<String, Long>()

    private fun rememberDeviceFolder(folderId: String, highest: Long) =
        synchronized(deviceFolderCheckLock) { checkedDeviceFolders[folderId] = highest to Clock.System.now().toEpochMilliseconds() } // L1-common-ok: atomicfu lock

    /**
     * Own device folders whose patches the upload found not applied here while some of its own were missing
     * ([prepareDeviceFolder]): the next download lists them in full, so an incremental listing cannot hide them.
     */
    private val ownFoldersToListInFull = HashSet<String>()

    private fun forgetDeviceFolder(folderId: String) =
        synchronized(deviceFolderCheckLock) { checkedDeviceFolders.remove(folderId) } // L1-common-ok: atomicfu lock

    /**
     * This install's device folder ([SYNC_DEVICE_FOLDER_FILE_ID_KEY]) and the highest patch number known to be in it.
     * [madeAgain]: the stored folder was gone and this one replaces it; `LAST_PATCH_WRITTEN_KEY` was lowered to 0, so a
     * patch made before must be made again to carry the whole log.
     */
    private class DeviceFolder(val id: String, val highestPatch: Long, val madeAgain: Boolean = false, val uploadWaits: Boolean = false)

    /**
     * Settles the device folder this install uploads to, before a patch is numbered in it: once per folder id and process,
     * again after [OWN_FOLDER_RECHECK_MS] and after an upload whose outcome is unknown (see [createAndUploadNewPatch]),
     * the folder is looked up and listed. A failed lookup or listing propagates: no patch is numbered without them, the pass retries.
     *
     * 1. The stored name becomes the folder's own. They can disagree: an initial file uploaded before the creator's keys
     *    were stripped from it ([createAndUploadInitial]), swapped in by a fetch of a version from before #4298 (which
     *    set only the folder ids), left the creator's name with this device's folder. Counting under it numbered this
     *    device's patches from the creator's count and recorded them as the creator's, so the creator's real patches
     *    were skipped as already loaded.
     * 2. The folder belongs to another install ([SYNC_DEVICE_FOLDER_OWNER_KEY] is not [syncDeviceName]): the database
     *    was copied (a new phone beside the old one, a device-to-device transfer, a desktop profile copy) or restored by
     *    the OS under a new device identifier. (A copy that carries the identifier along, e.g. a desktop settings
     *    directory copied with the data, cannot be told apart and still shares the folder.) The owner may still be
     *    numbering into its folder, so this install makes a
     *    folder of its own in the same sync folder, as a join does, and keeps its status rows: the owner's folder is
     *    from now on another device's history, applied from where this database had loaded it. A join from before the
     *    owner was stored is owned by the install whose [syncDeviceName] named the folder ([legacyDeviceFolderOwner]).
     * 3. The highest patch number in the folder. The next patch is numbered after both it and the status rows: an OS
     *    restore of an older snapshot on the same device, or a process death between an upload and its status row,
     *    leaves status rows behind the folder, and numbering from them alone reused a number already uploaded (WebDAV
     *    overwrote it, Drive got two files of one name, and the other devices skipped it as loaded). The patches above
     *    the status rows are this folder's own: [downloadAndApplyNewPatches] applies them in the same pass.
     * 4. The folder is gone (the user deleted it on the server; the lookup answers [FileNotFoundException]): its
     *    patches are lost for any device that joins later. A folder of this install's own is made again, as in 2, and
     *    `LAST_PATCH_WRITTEN_KEY` lowered to 0 in the same write, so its first patch carries this device's whole log
     *    again. A device that has applied the lost patches applies it as a no-op (an entry is merged only when it is
     *    newer than the local one). The status rows stay. Treated as a network failure, it used to stop every pass's
     *    upload and download for good, silently in the background. It is found at the next upload: a device with
     *    nothing new to send has nothing to put in it.
     * 5. Patches of this install's own (its status rows) are missing from the folder's listing (#4300: a server restored
     *    from an older backup, files deleted by hand). Numbering on after them left a gap that held every other device
     *    that had not loaded them, for good. They count as lost only when a later pass, at least
     *    [OWN_PATCH_LISTING_GRACE_MS] and [OWN_PATCH_LOSS_PASSES] completed passes after the first that missed them, still
     *    misses them ([OWN_PATCH_SUSPECTED_LOST_KEY]):
     *    one listing can miss files that are there. Meanwhile [DeviceFolder.uploadWaits]. Nor while the folder lists
     *    patches not applied here (an OS restore of an older snapshot): they are only there, and the download applies
     *    them first. Then the folder is made again as in 4, and the old one is recorded ([SUPERSEDED_DEVICE_FOLDER_KEY])
     *    and deleted once nothing is only there ([deleteSupersededDeviceFolder]). The devices holding at its hole then
     *    release it ([isReplacementDeviceFolder]).
     */
    private suspend fun prepareDeviceFolder(dbDef: SyncableDatabaseAccessor<*>): DeviceFolder {
        val folderId = requireDeviceFolderId(dbDef)
        val now = Clock.System.now().toEpochMilliseconds()
        synchronized(deviceFolderCheckLock) { checkedDeviceFolders[folderId] } // L1-common-ok: atomicfu lock
            ?.takeIf { (_, at) -> at <= now && now - at < OWN_FOLDER_RECHECK_MS }?.let { return DeviceFolder(folderId, it.first) }
        val actual = try {
            adapter.get(folderId).name
        } catch (e: FileNotFoundException) {
            Log.w(TAG, "Device folder of ${dbDef.categoryName} is gone from the cloud: making it again, its first patch carrying the whole log", e)
            val created = createOwnDeviceFolder(dbDef, requireSyncFolderId(dbDef), SyncConfiguration(LAST_PATCH_WRITTEN_KEY, longValue = 0L),
                superseded = supersededForNewFolder(dbDef))
            rememberDeviceFolder(created, 0)
            return DeviceFolder(created, 0, madeAgain = true)
        }
        if (actual != deviceFolderName(dbDef)) {
            Log.w(TAG, "Stored device folder name of ${dbDef.categoryName} is not its folder's: using $actual")
            dbDef.dao.setConfig(SYNC_DEVICE_FOLDER_NAME_KEY, actual)
        }
        val storedOwner = dbDef.dao.getString(SYNC_DEVICE_FOLDER_OWNER_KEY)
        val owner = storedOwner ?: legacyDeviceFolderOwner(actual)
        if (owner != syncDeviceName) {
            Log.w(TAG, "Device folder $actual of ${dbDef.categoryName} belongs to $owner, not to this install ($syncDeviceName): making a folder of its own")
            val created = createOwnDeviceFolder(dbDef, requireSyncFolderId(dbDef))
            rememberDeviceFolder(created, 0)
            return DeviceFolder(created, 0)
        }
        if (storedOwner == null) dbDef.dao.setConfig(SYNC_DEVICE_FOLDER_OWNER_KEY, owner)
        val listed = adapter.listFiles(parentsIds = listOf(folderId)).mapTo(HashSet()) { patchNumberOrNull(it.name) ?: 0L }
        val highest = listed.maxOrNull() ?: 0L
        val rows = dbDef.dao.allSyncStatus().filter { it.sourceDevice == actual && it.patchNumber > 0 }
        var missing = rows.filter { it.patchNumber !in listed }
        if (missing.isNotEmpty()) {
            // Legacy Google Drive folders sharing this folder's name (joins from before #4298) keep their status rows
            // under the one name: a row of a number listed in such a folder is not missing from this one.
            val twins = adapter.getFolders(requireSyncFolderId(dbDef)).filter { it.name == actual && it.id != folderId }
            if (twins.isNotEmpty()) {
                val inTwins = adapter.listFiles(parentsIds = twins.map { it.id }).mapNotNullTo(HashSet()) { patchNumberOrNull(it.name) }
                missing = missing.filter { it.patchNumber !in inTwins }
            }
        }
        if (missing.isNotEmpty()) {
            // Patches of this folder not applied here (an OS restore of an older snapshot of this device) exist only in
            // this folder: a folder made again now would lack them, and the old one is deleted after it. The download
            // applies them first (listing this folder in full), and the upload waits.
            val recorded = rows.mapTo(HashSet()) { it.patchNumber }
            val unapplied = listed.filter { it > 0 && it !in recorded }.sorted()
            if (unapplied.isNotEmpty()) {
                Log.w(TAG, "Own patches ${missing.map { it.patchNumber }.sorted()} of ${dbDef.categoryName} are not listed in $actual, " +
                    "and its $unapplied are not applied here: the download applies them first, the upload waits")
                synchronized(deviceFolderCheckLock) { ownFoldersToListInFull += folderId } // L1-common-ok: atomicfu lock
                return DeviceFolder(folderId, highest, uploadWaits = true)
            }
            // Confirmed by a later pass, by this device's clock (an upload time is the server's) and by the pass count
            // (a clock set forward): one listing can miss files that are there. A clock set back since the first sight
            // starts the wait again, as does a pass count lower than the stored one.
            val lost = missing.map { it.patchNumber }.sorted()
            val passes = completedPasses(dbDef)
            val stored = dbDef.dao.getConfig(OWN_PATCH_SUSPECTED_LOST_KEY)
            val suspectedFolder = stored?.stringValue?.substringBefore('\t')
            val suspectedAt = stored?.longValue?.takeIf { suspectedFolder == folderId && it <= now }
            val suspectedPasses = stored?.stringValue?.substringAfter('\t', "")?.toLongOrNull()?.takeIf { suspectedAt != null && it <= passes }
            if (suspectedAt == null || suspectedPasses == null || now - suspectedAt < OWN_PATCH_LISTING_GRACE_MS ||
                passes - suspectedPasses < OWN_PATCH_LOSS_PASSES) {
                if (suspectedAt == null || suspectedPasses == null) {
                    dbDef.dao.setConfig(SyncConfiguration(OWN_PATCH_SUSPECTED_LOST_KEY, stringValue = "$folderId\t${suspectedPasses ?: passes}",
                        longValue = suspectedAt ?: now))
                }
                Log.w(TAG, "Own patches $lost of ${dbDef.categoryName} are not listed in $actual: the upload waits until a later pass confirms the loss")
                return DeviceFolder(folderId, highest, uploadWaits = true)
            }
            Log.w(TAG, "Own patches $lost of ${dbDef.categoryName} are gone from $actual: making the folder again, its first patch carrying the whole log")
            val created = createOwnDeviceFolder(dbDef, requireSyncFolderId(dbDef), SyncConfiguration(LAST_PATCH_WRITTEN_KEY, longValue = 0L),
                superseded = supersededForNewFolder(dbDef, SupersededFolder(folderId, actual, statusRowCount(dbDef, actual), 0L,
                    Clock.System.now().toEpochMilliseconds(), completedPasses(dbDef))))
            rememberDeviceFolder(created, 0)
            return DeviceFolder(created, 0, madeAgain = true)
        }
        if (dbDef.dao.getString(OWN_PATCH_SUSPECTED_LOST_KEY) != null) {
            Log.i(TAG, "Own patches of ${dbDef.categoryName} are all listed in $actual again: not lost")
            dbDef.dao.removeConfig(OWN_PATCH_SUSPECTED_LOST_KEY)
        }
        rememberDeviceFolder(folderId, highest)
        return DeviceFolder(folderId, highest)
    }

    /**
     * The owner of a device folder named [folderName] whose join stored no owner: this install when the folder carries
     * its [syncDeviceName] (a join from before #4298) or that name with a join suffix ([newJoinDeviceFolderName]),
     * otherwise the name itself (another install's).
     */
    private fun legacyDeviceFolderOwner(folderName: String): String {
        val suffix = folderName.removePrefix("$syncDeviceName-")
        val ours = folderName == syncDeviceName || (suffix != folderName && joinSuffix.matches(suffix))
        return if (ours) syncDeviceName else folderName
    }

    private val joinSuffix = Regex("[0-9a-f]{8}")

    /**
     * Whether the stored device folder is this install's own, from the stored owner, or for a join that stored none from
     * the stored name ([legacyDeviceFolderOwner]); no cloud call. [prepareDeviceFolder] settles it against the folder.
     */
    private suspend fun deviceFolderIsOwn(dbDef: SyncableDatabaseAccessor<*>): Boolean =
        (dbDef.dao.getString(SYNC_DEVICE_FOLDER_OWNER_KEY) ?: legacyDeviceFolderOwner(deviceFolderName(dbDef))) == syncDeviceName

    /**
     * [deviceFolderIsOwn] for the download, which has the folder [listed]. A join from before #4298 stored neither name
     * nor owner, and its stored name falls back to this install's [syncDeviceName]: a copy of such a database counted
     * the original's folder as its own, exempt from the gap check, until its first upload, which a device that never
     * edits never makes. The listed folder's real name decides ([legacyDeviceFolderOwner]), and the owner is stored.
     */
    private suspend fun deviceFolderIsOwnAsListed(dbDef: SyncableDatabaseAccessor<*>, listed: CloudFile?): Boolean {
        if (listed == null || dbDef.dao.getString(SYNC_DEVICE_FOLDER_OWNER_KEY) != null) return deviceFolderIsOwn(dbDef)
        val owner = legacyDeviceFolderOwner(listed.name)
        dbDef.dao.setConfig(SYNC_DEVICE_FOLDER_OWNER_KEY, owner)
        return owner == syncDeviceName
    }

    /**
     * Creates a device folder of this install's own in the sync folder [syncFolderId] and stores its name, owner and id
     * in one write (a folder id makes the join look complete, [probeJoin]), with [alsoSet] and the folders still to delete
     * ([SUPERSEDED_DEVICE_FOLDER_KEY]; empty clears those a copied database carried). Returns its id.
     */
    private suspend fun createOwnDeviceFolder(
        dbDef: SyncableDatabaseAccessor<*>, syncFolderId: String?, vararg alsoSet: SyncConfiguration, superseded: List<SupersededFolder> = emptyList(),
    ): String {
        val deviceName = newJoinDeviceFolderName()
        Log.i(TAG, "Creating new device sync folder ${syncFolderName(dbDef.categoryName)}/$deviceName")
        val id = adapter.createNewFolder(name = deviceName, parentId = syncFolderId).id
        Log.i(TAG, "This device sync folder id $id")
        dbDef.dao.setConfig(listOf(
            SyncConfiguration(SYNC_DEVICE_FOLDER_NAME_KEY, stringValue = deviceName),
            SyncConfiguration(SYNC_DEVICE_FOLDER_OWNER_KEY, stringValue = syncDeviceName),
            SyncConfiguration(SYNC_DEVICE_FOLDER_FILE_ID_KEY, stringValue = id),
            SyncConfiguration(SUPERSEDED_DEVICE_FOLDER_KEY, stringValue = formatSuperseded(superseded.distinctBy { it.id })),
            SyncConfiguration(OWN_PATCH_SUSPECTED_LOST_KEY),
        ) + alsoSet)
        return id
    }

    /** A device folder a join made in the cloud, recorded ([configs]) only once the join has its data. */
    private inner class JoinDeviceFolder(val id: String, val name: String) {
        fun configs() = listOf(
            SyncConfiguration(SYNC_DEVICE_FOLDER_NAME_KEY, stringValue = name),
            SyncConfiguration(SYNC_DEVICE_FOLDER_OWNER_KEY, stringValue = syncDeviceName),
            SyncConfiguration(SYNC_DEVICE_FOLDER_FILE_ID_KEY, stringValue = id),
            // A new cloud's device folder: an earlier one's bookkeeping (a copied database can carry it) is not this one's.
            SyncConfiguration(SUPERSEDED_DEVICE_FOLDER_KEY),
            SyncConfiguration(OWN_PATCH_SUSPECTED_LOST_KEY),
        )
    }

    /** Makes a join's device folder in the sync folder [syncFolderId] without recording it (see [JoinDeviceFolder]). */
    private suspend fun createJoinDeviceFolder(dbDef: SyncableDatabaseAccessor<*>, syncFolderId: String?): JoinDeviceFolder {
        val name = newJoinDeviceFolderName()
        Log.i(TAG, "Creating new device sync folder ${syncFolderName(dbDef.categoryName)}/$name")
        return JoinDeviceFolder(adapter.createNewFolder(name = name, parentId = syncFolderId).id, name)
    }

    /**
     * A device folder of this install's that a folder made again replaced ([SUPERSEDED_DEVICE_FOLDER_KEY]): its [id], its
     * [name] (under which its patches' status rows are kept), how many status rows that name had when the replacement's
     * log was last sent whole ([rows]; null: unknown, an entry of an early #4300 build, read as the count at the delete,
     * so it costs no needless whole-log upload), and the replacement's patch number after which one patch must be
     * recorded before the delete ([after]: that patch carries the whole log), when it was superseded ([since], this
     * device's clock) and the [SYNC_PASSES_KEY] count then ([passes]; null: unknown, started at the next delete attempt):
     * it is listed for the delete only [OWN_PATCH_LISTING_GRACE_MS] and [OWN_PATCH_LOSS_PASSES] passes later, in a
     * later pass than the listing that made the folder again, as one listing can miss files that are there.
     */
    private data class SupersededFolder(val id: String, val name: String?, val rows: Int?, val after: Long, val since: Long, val passes: Long?)

    private suspend fun completedPasses(dbDef: SyncableDatabaseAccessor<*>): Long = dbDef.dao.getLong(SYNC_PASSES_KEY) ?: 0L

    /**
     * The superseded folders for a folder made again now, with [added]: those carried over count from the new folder,
     * whose first patch carries the whole log (with every row applied so far).
     */
    private suspend fun supersededForNewFolder(dbDef: SyncableDatabaseAccessor<*>, added: SupersededFolder? = null): List<SupersededFolder> =
        supersededDeviceFolders(dbDef).map { it.copy(rows = it.name?.let { n -> statusRowCount(dbDef, n) } ?: it.rows, after = 0L) } + listOfNotNull(added)

    private suspend fun statusRowCount(dbDef: SyncableDatabaseAccessor<*>, name: String) =
        dbDef.dao.syncStatusOfDevice(name).size

    /**
     * Deletes this install's previous device folders ([SUPERSEDED_DEVICE_FOLDER_KEY]) once their replacement's patch that
     * carries the whole log is recorded; best-effort, retried on later passes. Only for a folder of this install's own: a
     * copied database carries the original's key.
     *
     * Not before [OWN_PATCH_LISTING_GRACE_MS] and [OWN_PATCH_LOSS_PASSES] completed passes after the folder was
     * superseded, so the listing below is a later pass's than the one that made the folder again. The old folder is
     * listed again first (#4300 review A1): a patch there not applied here (a listing that missed it when the folder was
     * made again) is only there, so the folder stays, and the download applies it. A patch applied since the
     * replacement's log was sent is not in the replacement yet: the whole log goes again with the next patch
     * (`LAST_PATCH_WRITTEN_KEY` lowered to 0), and the folder is deleted once that patch is recorded.
     *
     * **A store whose listing may not show every file yet** ([CloudAdapter.folderDeleteMayDropUnlistedFiles], iCloud;
     * #4300 review A I-1): the folder is never deleted as a whole, only the patch files listed here, each of them applied
     * (so in the replacement's whole log), one by one; the folder and its entry stay, and a file that turns up there
     * later is applied, sent again with the whole log and deleted in turn. The timeline this prevents: an OS restore
     * gives this device rows 1..5 of a folder that holds 1..10, and the iCloud container is still filling. Listings
     * showing 1, 2, 4, 5 and then 1..5, never 6..10 yet, made the folder again without 6..10 and then deleted the old
     * directory, which deleted 6..10 in the cloud before this device ever saw them. No count kept on this device can
     * tell how many files the folder should hold: the highest number uploaded or listed is in the database the restore
     * rolled back, with the status rows. Nor can any wait: a container can fill for days. Deleting only files this device
     * listed and applied cannot lose a patch, whatever the listing lacks. The other devices stop holding at the old
     * folder's hole as soon as its files are gone: with no patch pending there, it has no gap.
     */
    private suspend fun deleteSupersededDeviceFolder(dbDef: SyncableDatabaseAccessor<*>) {
        val superseded = supersededDeviceFolders(dbDef)
        if (superseded.isEmpty() || !deviceFolderIsOwn(dbDef)) return
        val recorded = dbDef.dao.lastPatchNum(deviceFolderName(dbDef)) ?: 0L
        val now = Clock.System.now().toEpochMilliseconds()
        val passes = completedPasses(dbDef)
        var sendLogAgain = false
        val left = superseded.mapNotNull { folder ->
            if (recorded <= folder.after) return@mapNotNull folder
            // A clock set back, or a pass count lower than stored, starts that wait again; an unknown count starts now.
            if (folder.since > now || folder.passes == null || folder.passes > passes) {
                return@mapNotNull folder.copy(since = if (folder.since > now) now else folder.since,
                    passes = if (folder.passes == null || folder.passes > passes) passes else folder.passes)
            }
            if (now - folder.since < OWN_PATCH_LISTING_GRACE_MS || passes - folder.passes < OWN_PATCH_LOSS_PASSES) return@mapNotNull folder
            try {
                val name = adapter.get(folder.id).name.let { folder.name ?: it } // none stored: an entry of an early #4300 build
                val listedFiles = adapter.listFiles(parentsIds = listOf(folder.id)).filter { patchNumberOrNull(it.name) != null }
                val listed = listedFiles.map { patchNumber(it.name) }
                val rows = dbDef.dao.syncStatusOfDevice(name)
                val applied = rows.mapTo(HashSet()) { it.patchNumber }
                val unapplied = listed.filter { it > 0 && it !in applied }.sorted()
                when {
                    unapplied.isNotEmpty() -> {
                        Log.w(TAG, "Superseded device folder ${folder.id} of ${dbDef.categoryName} holds patches $unapplied not applied here: kept")
                        folder.copy(name = name)
                    }
                    rows.size > (folder.rows ?: rows.size) -> {
                        Log.w(TAG, "Patches of the superseded device folder ${folder.id} of ${dbDef.categoryName} were applied after its replacement's log was sent: sending the whole log again")
                        sendLogAgain = true
                        folder.copy(name = name, rows = rows.size, after = recorded)
                    }
                    adapter.folderDeleteMayDropUnlistedFiles -> {
                        // Highest number first: another device that loaded the folder part-way sees the files above
                        // its count go first, never a hole below them (a held gap until the rest is gone).
                        for (file in listedFiles.sortedByDescending { patchNumber(it.name) }) {
                            try {
                                adapter.delete(file.id)
                            } catch (e: FileNotFoundException) {
                                Log.i(TAG, "Patch ${file.name} of the superseded device folder ${folder.id} is already gone", e)
                            }
                        }
                        if (listedFiles.isNotEmpty()) {
                            Log.i(TAG, "Deleted the applied patches ${listed.sorted()} of the superseded device folder ${folder.id} of ${dbDef.categoryName}; the folder is kept")
                        }
                        folder.copy(name = name, rows = rows.size)
                    }
                    else -> {
                        adapter.deleteFolder(folder.id)
                        Log.i(TAG, "Deleted the superseded device folder ${folder.id} of ${dbDef.categoryName}")
                        null
                    }
                }
            } catch (e: FileNotFoundException) {
                Log.i(TAG, "Superseded device folder ${folder.id} of ${dbDef.categoryName} is already gone", e)
                null
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Deleting the superseded device folder ${folder.id} of ${dbDef.categoryName} failed: retried on a later pass", e)
                folder
            }
        }
        if (left == superseded && !sendLogAgain) return
        dbDef.dao.setConfig(listOfNotNull(
            SyncConfiguration(SUPERSEDED_DEVICE_FOLDER_KEY, stringValue = formatSuperseded(left)),
            SyncConfiguration(LAST_PATCH_WRITTEN_KEY, longValue = 0L).takeIf { sendLogAgain },
        ))
    }

    private suspend fun supersededDeviceFolders(dbDef: SyncableDatabaseAccessor<*>): List<SupersededFolder> =
        dbDef.dao.getString(SUPERSEDED_DEVICE_FOLDER_KEY).orEmpty().split("\n").filter { it.isNotEmpty() }.map { line ->
            val parts = line.split("\t")
            SupersededFolder(parts[0], parts.getOrNull(1)?.ifEmpty { null }, parts.getOrNull(2)?.toIntOrNull(),
                parts.getOrNull(3)?.toLongOrNull() ?: 0L, parts.getOrNull(4)?.toLongOrNull() ?: 0L, parts.getOrNull(5)?.toLongOrNull())
        }

    private fun formatSuperseded(folders: List<SupersededFolder>): String? =
        folders.joinToString("\n") { listOf(it.id, it.name.orEmpty(), it.rows?.toString().orEmpty(), it.after, it.since, it.passes?.toString().orEmpty()).joinToString("\t") }.ifEmpty { null }

    /**
     * A device folder name for a new join: [syncDeviceName] with a random suffix (#4298). [syncDeviceName] is stable
     * across sign-out and reinstall, so a device that joined again used to find its earlier folder, with its earlier
     * patches 1..N in it (reused on WebDAV, a second folder of the same name on Google Drive), and restart its numbering
     * at 1. Its new patches overwrote the old ones, and the other devices, which count loaded patches per folder name,
     * skipped them as already loaded. A folder of its own per join keeps every name's numbering in one unbroken
     * sequence; the earlier folder stays as an ordinary other device's history, applied like any other.
     */
    private fun newJoinDeviceFolderName(): String =
        "$syncDeviceName-${kotlin.random.Random.nextInt().toUInt().toString(16).padStart(8, '0')}"

    /**
     * Whether the category's stored sync state belongs to another [namespace] and must be dropped (see
     * [applyNamespaceReset]). The namespace of the stored state is the [SYNC_NAMESPACE_KEY] config, or, for state that
     * predates the key, the name the old code derived from the raw app id. A standard build's old name equals its
     * namespace, so an upgrade keeps all state. Read-only.
     */
    private suspend fun namespaceChanged(dbDef: SyncableDatabaseAccessor<*>): Boolean {
        val stored = dbDef.dao.getString(SYNC_NAMESPACE_KEY)
        if (stored == namespace) return false
        val previous = stored ?: (syncNamespace ?: env.packageName)
        if (previous != namespace) {
            Log.i(TAG, "Sync namespace of ${dbDef.categoryName} changed $previous -> $namespace, starting a fresh join")
            return true
        }
        return false
    }

    /**
     * Drops the stored folder ids, the sync position and the adapter's "folder known" marker, which belong to a folder
     * this build no longer uses; the category joins the current folder afresh (first-join question included).
     *
     * The namespace key itself is stored by [executeJoin] once the folder is settled, every time: a first-join fetch
     * swaps the whole database file, config table included, and the uploader's file may lack the key.
     */
    @VisibleForTesting internal suspend fun applyNamespaceReset(dbDef: SyncableDatabaseAccessor<*>) {
        // The adapter knows which configs prove a folder known (its secret marker); removing them via
        // getConfigs keeps adapter-specific keys out of this common code.
        adapter.getConfigs(dbDef).forEach { dbDef.dao.removeConfig(it.keyName) }
        dbDef.dao.removeConfig(SYNC_FOLDER_FILE_ID_KEY)
        dbDef.dao.removeConfig(SYNC_DEVICE_FOLDER_FILE_ID_KEY)
        dbDef.dao.removeConfig(SYNC_DEVICE_FOLDER_NAME_KEY)
        dbDef.dao.removeConfig(SYNC_DEVICE_FOLDER_OWNER_KEY)
        dbDef.dao.removeConfig(LAST_SYNCHRONIZED_KEY)
        dbDef.dao.removeConfig(LAST_PATCH_WRITTEN_KEY)
        dbDef.dao.removeConfig(PATCH_GAP_DEVICES_KEY)
        dbDef.dao.removeConfig(PATCH_WATERMARKS_KEY)
        dbDef.dao.removeConfig(PATCH_DEVICE_WATERMARKS_KEY)
        dbDef.dao.removeConfig(LEGACY_PATCH_WATERMARKS_KEY)
        dbDef.dao.removeConfig(PATCH_LISTING_TOKENS_KEY)
        dbDef.dao.removeConfig(PATCH_FULL_LISTINGS_KEY)
        dbDef.dao.removeConfig(SUPERSEDED_DEVICE_FOLDER_KEY)
        dbDef.dao.removeConfig(OWN_PATCH_SUSPECTED_LOST_KEY)
        dbDef.dao.removeConfig(JOIN_WAIT_NOTIFIED_KEY)
        publishPatchGaps(dbDef.category, emptyList())
        refusedUploadPasses.reset(dbDef.category)
    }

    /**
     * Read-only look at what joining [dbDef] would take: no writes to the database, the adapter or the file system
     * (only `getString`, `isSyncFolderKnown`, `listFiles` and `exists` are used). [executeJoin] acts on the result.
     *
     * With [listCloud] false (a pass that may not ask the user) the cloud folder is not listed: an unjoined category
     * then reports [JoinState.NeedsCreate] as a placeholder, because the caller only cancels it.
     */
    internal suspend fun probeJoin(dbDef: SyncableDatabaseAccessor<*>, listCloud: Boolean = true, offerIncomplete: Boolean = false): JoinProbe {
        val resetNamespace = namespaceChanged(dbDef)
        fun probe(state: JoinState, dropStaleState: Boolean = false, cloudListed: Boolean = true) =
            JoinProbe(dbDef.category, state, resetNamespace, dropStaleState, cloudListed)
        if (hasInterruptedMerge(dbDef)) return probe(JoinState.NeedsRecovery)
        var dropStaleState = false
        // After a namespace reset the folder id is gone, so the category is joined afresh.
        val syncFolderId = if (resetNamespace) null else dbDef.dao.getString(SYNC_FOLDER_FILE_ID_KEY)
        if (syncFolderId != null) {
            val known = adapter.isSyncFolderKnown(dbDef, name = syncFolderName(dbDef.categoryName), id = syncFolderId)
            // A folder id without this device's folder id is a half-finished join: join afresh.
            if (known && dbDef.dao.getString(SYNC_DEVICE_FOLDER_FILE_ID_KEY) != null) return probe(JoinState.Ready)
            dropStaleState = true
        }
        if (!listCloud) return probe(JoinState.NeedsCreate, dropStaleState, cloudListed = false)
        val listed = adapter.listFiles(name = syncFolderName(dbDef.categoryName))
        if (listed.isEmpty()) return probe(JoinState.NeedsCreate, dropStaleState)
        val complete = listed.filter { hasInitialFile(it.id) }
        val cloudFolder = pickCloudFolder(dbDef, complete.ifEmpty { listed })
        if (complete.isEmpty()) {
            // A folder without its initial file: a "Copy to cloud" not finished yet, or cut off. This device's own (its
            // device folder is recorded only after the upload) is asked again, and Copy to cloud finishes it. Anyone
            // else's is not ready, except where the user may decide now ([offerIncomplete]: a pass or plan the user
            // started): left alone, an abandoned one would never be replaced.
            val ownUnfinishedCreate = syncFolderId == cloudFolder.id && dbDef.dao.getString(SYNC_DEVICE_FOLDER_FILE_ID_KEY) == null
            if (!ownUnfinishedCreate && !offerIncomplete) return probe(JoinState.CloudIncomplete(cloudFolder.id), dropStaleState)
        }
        return probe(JoinState.NeedsDecision(cloudFolder.id), dropStaleState)
    }

    private suspend fun hasInitialFile(folderId: String) =
        adapter.listFiles(parentsIds = listOf(folderId), name = INITIAL_BACKUP_FILENAME).isNotEmpty()

    /**
     * The category's cloud folder among [candidates] (the complete ones when there are any). Two of the same name come
     * from a race of two creates (Google Drive allows them): the oldest is taken, whatever order the listing has. That is
     * stable only for devices that see the same complete folders: one that looks while the older folder's initial upload
     * is still running prefers the newer complete one, so for a while devices can still pick different folders. A device
     * that joined the newer one stays there (a joined folder is not re-picked).
     */
    private fun pickCloudFolder(dbDef: SyncableDatabaseAccessor<*>, candidates: List<CloudFile>): CloudFile {
        val picked = candidates.minWith(compareBy<CloudFile>({ it.createdTime }, { it.id }))
        if (candidates.size > 1) Log.w(TAG, "${candidates.size} cloud folders for ${dbDef.categoryName}: ${candidates.map { "${it.id}@${it.createdTime}" }}, using the oldest ${picked.id}")
        return picked
    }

    /** Applies the probe's clean-ups (namespace reset, stale-state removal), the only writes before the join acts. */
    private suspend fun applyProbeCleanups(dbDef: SyncableDatabaseAccessor<*>, probe: JoinProbe) {
        if (probe.resetNamespace) applyNamespaceReset(dbDef)
        // Watermarks too: a stale LAST_SYNCHRONIZED_KEY would make the fresh join skip older patches.
        if (probe.dropStaleState) removeSyncState(dbDef)
    }

    /** Test-only: production passes and [planJoins] go through [probeJoin] and [executeJoin]; this runs both for one category. */
    @VisibleForTesting suspend fun initializeSync(dbDef: SyncableDatabaseAccessor<*>, allowInteraction: Boolean = true, backgroundErrors: Boolean = !allowInteraction) {
        val probe = probeJoin(dbDef, listCloud = allowInteraction)
        var operation: InitialOperation? = null
        when (probe.state) {
            JoinState.Ready, JoinState.NeedsRecovery -> {}
            is JoinState.CloudIncomplete -> throw CancelStartedSync()
            JoinState.NeedsCreate, is JoinState.NeedsDecision -> {
                // An OS refresh must not decide whether to fetch, create, or disable a category.
                if (!allowInteraction) {
                    applyProbeCleanups(dbDef, probe)
                    throw CancelStartedSync()
                }
                operation = askJoinPlan(listOf(probe))?.get(dbDef.category)
            }
        }
        executeJoin(dbDef, probe, operation, backgroundErrors)
    }

    /**
     * Carries out the join [probe] described: the clean-ups, then recovery, the chosen [operation] and the folder
     * bookkeeping. [operation] is only read for [JoinState.NeedsDecision]; null there means the user disabled the
     * category. A merge's patch listings hold [listingSlots], the pass's limit shared with the other categories.
     */
    internal suspend fun executeJoin(
        dbDef: SyncableDatabaseAccessor<*>, probe: JoinProbe, operation: InitialOperation?, backgroundErrors: Boolean,
        listingSlots: Semaphore = newFolderListingSlots(),
    ) {
        // Not ready to join: nothing is changed, the next pass looks again.
        if (probe.state is JoinState.CloudIncomplete) throw CancelStartedSync()
        val syncFolderName = syncFolderName(dbDef.categoryName)
        applyProbeCleanups(dbDef, probe)
        var initialOperation: InitialOperation? = null
        var syncFolderId: String? = null
        var preliminarySyncFolderId: String? = null
        when (val state = probe.state) {
            JoinState.Ready, is JoinState.CloudIncomplete -> {}
            JoinState.NeedsRecovery -> refuseInterruptedMerge(dbDef, background = backgroundErrors)
            JoinState.NeedsCreate -> initialOperation = InitialOperation.CREATE_NEW
            is JoinState.NeedsDecision -> {
                if (operation == null) {
                    dbDef.category.setSyncEnabled(settings, false)
                    throw CancelStartedSync()
                }
                // A fetch or merge needs the cloud's initial file: without it (a "Copy to cloud" not finished) fail before
                // anything is written, so that a merge is not undone with the category turned off, and nothing is stored.
                if (operation != InitialOperation.CREATE_NEW && !hasInitialFile(state.preliminaryFolderId)) throw MissingInitialFile(dbDef.categoryName)
                preliminarySyncFolderId = state.preliminaryFolderId
                initialOperation = operation
                dbDef.dao.setConfig(SYNC_FOLDER_FILE_ID_KEY, state.preliminaryFolderId)
                syncFolderId = state.preliminaryFolderId
                adapter.makeSyncFolderKnown(dbDef, syncFolderName, state.preliminaryFolderId)
            }
        }

        suspend fun createNewSyncFolder(): String {
            Log.i(TAG, "Creating new sync folder ${dbDef.categoryName} $syncFolderName")

            // If there is already sync folder, let's remove it (and its contents)
            if(preliminarySyncFolderId != null) {
                Log.i(TAG, "Deleting earlier sync folder $preliminarySyncFolderId")
                adapter.deleteFolder(preliminarySyncFolderId)
            }

            return adapter.createNewFolder(syncFolderName).id.also {
                Log.i(TAG, "Global sync folder id $it")
                adapter.makeSyncFolderKnown(dbDef, syncFolderName, it)
                dbDef.dao.setConfig(SYNC_FOLDER_FILE_ID_KEY, it)
                syncFolderId = it
            }
        }

        // The device folder is made now but recorded only once the join has its data (a fetch's swap, a create's
        // upload): a device folder id makes the join look complete ([probeJoin]). A join cut off before that (a network
        // failure, a cancelled pass) looks unjoined and is asked again; recorded early, it looked Ready, never fetched
        // the cloud's data and uploaded its whole local log into the new cloud.
        suspend fun createNewDeviceSyncFolder() = createJoinDeviceFolder(dbDef, syncFolderId)

        when(initialOperation) {
            InitialOperation.CREATE_NEW -> {
                createNewSyncFolder()
                val deviceFolder = createNewDeviceSyncFolder()
                createAndUploadInitial(dbDef, deviceFolder.name)
                // A process death between the upload and this write leaves this device's own complete folder without its
                // device folder recorded: the next pass asks the join question again (accepted: Copy to cloud makes it
                // again, Copy from cloud fetches this device's own upload).
                dbDef.dao.setConfig(deviceFolder.configs())
            }
            InitialOperation.FETCH_INITIAL -> {
                fetchAndRestoreInitial(dbDef, createNewDeviceSyncFolder())
            }
            InitialOperation.MERGE -> {
                var skip = emptyList<PatchGap>()
                while (true) {
                    // Undone by a patch gap (#4294): the device's data is restored, its sync is off and its join keys gone.
                    val gaps = mergeIntoCloudFolder(dbDef, ::createNewDeviceSyncFolder, backgroundErrors, skip, listingSlots) ?: break
                    val contents = strings.syncCategoryContents(dbDef.category.name)
                    if (backgroundErrors) {
                        reportSyncError(strings.syncMergePatchGap(contents), background = true, PatchGapDuringMerge(gaps), showReportButton = false)
                        throw CancelStartedSync()
                    }
                    val answer = try {
                        awaitingAnswer { dialogs.await(AppDialogRequest.Confirm(
                            title = null, message = strings.syncMergeSkipGapLead(contents), detail = strings.syncMergeSkipGapDetail,
                            confirmText = strings.syncMergeSkipGap, dismissText = strings.cancel, destructive = true,
                        )) }
                    } catch (e: CancellationException) {
                        // The pass ended before the answer (the user left the iOS app, the desktop window closed): nothing
                        // was decided. The merge is undone (the device's data is back), so the category stays on and
                        // undecided, as after any cancelled merge: the next pass that may ask asks again.
                        Log.i(TAG, "Pass cancelled during the merge gap question of ${dbDef.categoryName}: asked again later")
                        dbDef.category.setSyncEnabled(settings, true)
                        throw e
                    }
                    if (answer != AppDialogResult.Ok) throw CancelStartedSync()
                    // The user skips these gaps (only these: a gap found meanwhile undoes the merge again) and merges:
                    // join the folder again as the decision did.
                    Log.w(TAG, "Merging ${dbDef.categoryName} without the missing patches $gaps, at the user's request")
                    val folderId = checkNotNull(syncFolderId) { "a merge has a cloud folder" }
                    dbDef.category.setSyncEnabled(settings, true)
                    dbDef.dao.setConfig(SYNC_FOLDER_FILE_ID_KEY, folderId)
                    adapter.makeSyncFolderKnown(dbDef, syncFolderName, folderId)
                    skip = gaps
                }
            }
            null -> {}
        }
        // Only now, and always (a fetch swap may have dropped it): a cancelled first join leaves the key unset,
        // so the next attempt re-runs the reset harmlessly.
        dbDef.dao.setConfig(SYNC_NAMESPACE_KEY, namespace)
        // Joined: a later incident is told again ([JOIN_WAIT_NOTIFIED_KEY]).
        if (dbDef.dao.getString(JOIN_WAIT_NOTIFIED_KEY) != null) dbDef.dao.removeConfig(JOIN_WAIT_NOTIFIED_KEY)
    }

    private suspend fun requireSyncFolderId(dbDef: SyncableDatabaseAccessor<*>): String =
        dbDef.dao.getString(SYNC_FOLDER_FILE_ID_KEY) ?: throw MissingSyncFolderIds(dbDef.categoryName)

    private suspend fun requireDeviceFolderId(dbDef: SyncableDatabaseAccessor<*>): String =
        dbDef.dao.getString(SYNC_DEVICE_FOLDER_FILE_ID_KEY) ?: throw MissingSyncFolderIds(dbDef.categoryName)

    @VisibleForTesting internal suspend fun uploadInitialForTest(dbDef: SyncableDatabaseAccessor<*>) = createAndUploadInitial(dbDef)

    /** Uploads this database as the cloud's initial file; its status row goes under [deviceFolderName] (default: the stored one). */
    private suspend fun createAndUploadInitial(dbDef: SyncableDatabaseAccessor<*>, deviceFolderName: String? = null) {
        dbDef.dao.clearLog()
        dbDef.dao.clearSyncStatus()
        dbDef.localDb.useWriterConnectionMarked { it.exec("VACUUM;") }
        val tmpFile = createTempFile(env.tmpDir.toPath(), "andbible-", ".tmp")
        val gzippedTmpFile = createTempFile(env.tmpDir.toPath(), "andbible-", ".tmp")
        // The file is a copy of the whole local database, SyncConfiguration included: a device that joins from it inherits
        // idAliasResendPending, the idAliasResendDone flag and the stored id aliases of this one. Its first sync may then
        // re-send its log once more; that is bounded (once per device) and harmless (peers hold equal entries).
        FileSystem.SYSTEM.copy(dbDef.localDbPath.toPath(), tmpFile)
        // Add-on collection rows and the per-device add-on tables never leave the device (each device builds its
        // collections from its own modules).
        if (dbDef.category.hasAddonRows) stripAddonRowsFromFile(tmpFile)
        // This device's folder is its own: a joiner whose fetch sets only the folder ids (a version from before #4298)
        // would otherwise keep this device's folder name and count its patches under it.
        stripDeviceFolderKeysFromFile(tmpFile)
        net.bible.service.common.ArchiveUtils.gzipFile(tmpFile, gzippedTmpFile)
        FileSystem.SYSTEM.delete(tmpFile)

        Log.i(TAG, "uploading initial db, ${dbDef.categoryName}, ${gzippedTmpFile.size()}")
        val result = adapter.upload(
            name = INITIAL_BACKUP_FILENAME,
            file = gzippedTmpFile,
            parentId = requireSyncFolderId(dbDef)
        )
        dbDef.dao.addStatus(SyncStatus(deviceFolderName ?: deviceFolderName(dbDef), 0, result.size, result.createdTime))
        FileSystem.SYSTEM.delete(gzippedTmpFile)
    }

    /**
     * Downloads the cloud's initial file and swaps it in; [deviceFolder] (the join's new folder) is recorded only in the
     * swap, so a fetch cut off before it leaves the category unjoined.
     */
    private suspend fun fetchAndRestoreInitial(
        dbDef: SyncableDatabaseAccessor<*>,
        deviceFolder: JoinDeviceFolder,
        replacement: AiDatabaseLifetime.Replacement? = null,
        failWithoutMessage: Boolean = false,
    ) {
        val syncFolderId = requireSyncFolderId(dbDef)
        val adapterConfigs = adapter.getConfigs(dbDef)
        val initialFile = adapter
            .listFiles(
                parentsIds = listOf(syncFolderId),
                name = INITIAL_BACKUP_FILENAME
            )
            .firstOrNull() ?: throw MissingInitialFile(dbDef.categoryName)
        val deviceFolderName = deviceFolder.name
        val gzippedTmpFile = createTempFile(env.tmpDir.toPath(), "andbible-", ".tmp")
        adapter.download(initialFile.id, FileSystem.SYSTEM.sink(gzippedTmpFile))
        Log.i(TAG, "Downloaded initial db for ${dbDef.categoryName}, ${gzippedTmpFile.size()}")
        val tmpFile = createTempFile(env.tmpDir.toPath(), "andbible-", ".tmp")
        net.bible.service.common.ArchiveUtils.gunzipFile(gzippedTmpFile, tmpFile)
        FileSystem.SYSTEM.delete(gzippedTmpFile)
        val initialDbVersion = openSqlite(tmpFile.toString()).use { it.queryLong("PRAGMA user_version")!!.toInt() }
        // Defensive: a cloud initial file never holds add-on rows; this device's own come back by reconciliation.
        if (dbDef.category.hasAddonRows && initialDbVersion <= dbDef.version()) stripAddonRowsFromFile(tmpFile)
        val localVersion = dbDef.version()
        if(initialDbVersion > localVersion) {
            runCatching { FileSystem.SYSTEM.delete(tmpFile) }
            // A merge holds the database replace: it shows the message itself once the replace has ended.
            if (failWithoutMessage) throw IncompatiblePatchVersion()
            dialogs.await(tooOldMessage(dbDef))
            dbDef.category.setSyncEnabled(settings, false)
            Log.e(TAG, "Initial db version is newer than this app version: $initialDbVersion > $localVersion")
            throw CancelStartedSync()
        } else {
            // An initial file from a version that did not strip them carries its creator's folder keys: a swap whose
            // reset failed half-way must not leave this device Ready with the creator's folder.
            stripDeviceFolderKeysFromFile(tmpFile)
            // Already in the file: a write of the user right after the reopen must see the copy as unfinished (#4372).
            // A merge puts this device's rows back itself.
            val copiedAt = patchClockNow()
            // A merge's file says whose data it is from the moment it is in place (#4480).
            if (replacement == null) markCopyUntoldInFile(tmpFile, copiedAt) else markMergeRunningInFile(tmpFile, copiedAt)
            swapInInitialDb(dbDef, tmpFile, replacement) {
                // One write: a folder id makes the join look complete ([probeJoin]).
                dbDef.dao.setConfig(listOf(
                    SyncConfiguration(SYNC_FOLDER_FILE_ID_KEY, stringValue = syncFolderId),
                ) + deviceFolder.configs() + listOfNotNull(
                    // A merge ([replacement]) tells its listeners itself ([reactToMerge]).
                    if (replacement == null) SyncConfiguration(COPY_UNTOLD_KEY, longValue = COPY_UNTOLD) else null,
                    if (replacement == null) SyncConfiguration(COPY_TIME_KEY, longValue = copiedAt) else null,
                    // Again: a file of an old version has no table for it until it has been migrated.
                    if (replacement != null) SyncConfiguration(MERGE_STATE_KEY, stringValue = MERGE_RUNNING, longValue = copiedAt) else null,
                    // 1 ms below now, as after a patch ([createAndUploadNewPatch]): an edit stamped in this very
                    // millisecond goes out with the first patch (a no-op resend at worst) instead of being skipped.
                    SyncConfiguration(LAST_PATCH_WRITTEN_KEY, longValue = patchClockNow() - 1),
                ) + adapterConfigs)
                // The file is the uploader's database: its listing state is not this device's. The first pass lists
                // every folder in full.
                for (key in listOf(LAST_SYNCHRONIZED_KEY, PATCH_WATERMARKS_KEY, LEGACY_PATCH_WATERMARKS_KEY, PATCH_LISTING_TOKENS_KEY,
                    PATCH_FULL_LISTINGS_KEY, PATCH_GAP_DEVICES_KEY,
                    PATCH_DEVICE_WATERMARKS_KEY, SUPERSEDED_DEVICE_FOLDER_KEY,
                    OWN_PATCH_SUSPECTED_LOST_KEY)) dbDef.dao.removeConfig(key)
                dropTriggers(dbDef)
                createTriggers(dbDef)
                dbDef.dao.addStatus(
                    SyncStatus(
                        deviceFolderName,
                        0,
                        initialFile.size,
                        initialFile.createdTime
                    )
                )
            }
        }
    }

    /**
     * The initial-download swap: close, put the downloaded file in place of the local one, reopen. A [downloaded] file that is
     * not an intact database ([requireIntactDatabase]) is refused with [net.bible.service.db.DamagedDatabaseFileException]
     * before the local database is touched (#4112: damage in a download must never replace the local data).
     * Without a [replacement] it is a "Copy from cloud"; a merge, and the undoing of one, holds its own.
     * [afterReset] does local database work only: every use of the databases waits for it.
     */
    @VisibleForTesting suspend fun swapInInitialDb(
        dbDef: SyncableDatabaseAccessor<*>,
        downloaded: Path,
        replacement: AiDatabaseLifetime.Replacement? = null,
        afterReset: suspend () -> Unit,
    ) {
        val copiesDocuments = replacement == null && dbDef.category == SyncableDatabaseDefinition.MYDOCUMENTS
        try {
            withContext(Dispatchers.IO) { requireIntactDatabase(downloaded.toString()) }
        } catch (e: Exception) {
            // The file is left where it is: for a merge's restore it is the durable pristine copy.
            Log.e(TAG, "Refusing to swap in a damaged ${dbDef.categoryName} database; the local one is kept", e)
            throw e
        }
        try {
            // F113: the same race class as a backup restore. A save between the close and the live
            // repository's reload would write the pre-download windows over the downloaded file, and the
            // freshly created triggers would then log it for upload. The epoch bump freezes saving until
            // [workspaceRefreshRequired] -> `loadFromDb`.
            DatabaseContainer.replacingDatabases(replacement) { token ->
                currentCoroutineContext().ensureActive()
                // Once the live file is touched, reopening and sync-state initialization must finish too.
                withContext(NonCancellable) {
                    // This device's own add-on state (favourites, StudyPad expand state) is not in the file: carry it.
                    val addonState = readAddonLocalState(dbDef)
                    if (copiesDocuments) DatabaseContainer.countMyDocumentsCopy()
                    // To the end of [afterReset]: a write made before the sync state and the triggers are in place would
                    // have no usable log entry and never be uploaded.
                    DatabaseContainer.closingForReplaceOwned(token) {
                        dbDef.localDb.close()
                        replaceDatabaseFile(downloaded, dbDef.localDbPath.toPath()) // the local data stays until the new file is whole (#4421)
                        runCatching { FileSystem.SYSTEM.delete(downloaded, mustExist = false) } // best-effort: must not leave the local db closed
                        dbDef.resetLocalDbOwned(token)
                        restoreAddonLocalState(dbDef, addonState)
                        repairSwappedInBookmarks(dbDef)
                        mergeStageHookForTest?.invoke("swapped")
                        if (copiesDocuments) DatabaseContainer.countMyDocumentsCopy()
                        afterReset()
                    }
                }
            }
        } finally {
            // Categories swap concurrently (`asyncMap`), and a restore may hold its own replace around a
            // sync: release once, when the last replace has ended. Also posts when the swap throws: the
            // epoch is already bumped, so the repository must reload to end the save freeze.
            if (!DatabaseContainer.replacing) notifyWorkspaceRefreshRequired()
        }
    }

    /**
     * The file may come from a device with the old mapping tables (#4471): the cloud's initial file, or the copy that a
     * merge of an older app version left behind. Neither goes through [DatabaseContainer.create].
     */
    private suspend fun repairSwappedInBookmarks(dbDef: SyncableDatabaseAccessor<*>) {
        (dbDef.localDb as? BookmarkDatabase)?.let { repairStoredKjvaOrdinals(it) }
    }

    private fun stripAddonRowsFromFile(file: Path) {
        openSqlite(file.toString()).use { conn ->
            stripAddonRows(conn, SyncableDatabaseDefinition.BOOKMARKS)
            conn.exec("VACUUM")
        }
    }

    private fun markCopyUntoldInFile(file: Path, copiedAt: Long) {
        openSqlite(file.toString()).use { conn ->
            if (conn.queryLong("SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'SyncConfiguration'") == 0L) return
            conn.exec("INSERT OR REPLACE INTO SyncConfiguration (keyName, longValue) VALUES (?, $COPY_UNTOLD), (?, $copiedAt)", COPY_UNTOLD_KEY, COPY_TIME_KEY)
        }
    }

    private fun markMergeRunningInFile(file: Path, startedAt: Long) {
        openSqlite(file.toString()).use { conn ->
            if (conn.queryLong("SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'SyncConfiguration'") == 0L) return
            conn.exec("INSERT OR REPLACE INTO SyncConfiguration (keyName, stringValue, longValue) VALUES (?, ?, ?)", MERGE_STATE_KEY, MERGE_RUNNING, startedAt)
        }
    }

    private fun stripDeviceFolderKeysFromFile(file: Path) {
        openSqlite(file.toString()).use { conn ->
            if (conn.queryLong("SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'SyncConfiguration'") == 0L) return
            // The listing state too (held folders, per-folder watermarks and listing tokens, the single watermark of
            // old): it is the uploader's, never the joiner's. A version whose fetch kept LAST_SYNCHRONIZED_KEY would
            // list from the uploader's time and miss older patches.
            conn.exec("DELETE FROM SyncConfiguration WHERE keyName IN (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", SYNC_DEVICE_FOLDER_NAME_KEY, SYNC_DEVICE_FOLDER_OWNER_KEY,
                SYNC_DEVICE_FOLDER_FILE_ID_KEY, PATCH_GAP_DEVICES_KEY, PATCH_WATERMARKS_KEY, LEGACY_PATCH_WATERMARKS_KEY,
                PATCH_LISTING_TOKENS_KEY, PATCH_FULL_LISTINGS_KEY, LAST_SYNCHRONIZED_KEY,
                PATCH_DEVICE_WATERMARKS_KEY, SUPERSEDED_DEVICE_FOLDER_KEY, OWN_PATCH_SUSPECTED_LOST_KEY, JOIN_WAIT_NOTIFIED_KEY, COPY_UNTOLD_KEY, COPY_TIME_KEY, MERGE_STATE_KEY)
            conn.exec("DELETE FROM SyncConfiguration WHERE keyName LIKE '$COPY_CONTINUED_KEY_PREFIX%'")
        }
    }

    /** How far below a folder's watermark its patches are listed ([PATCH_LISTING_OVERLAP_MS]; tests with tiny file times use 0). */
    @VisibleForTesting
    var patchListingOverlapMs = PATCH_LISTING_OVERLAP_MS

    /** Refused upload passes per category ([UploadRefusalCounter]); per process. */
    @VisibleForTesting internal val refusedUploadPasses = UploadRefusalCounter<SyncableDatabaseDefinition>()

    /** Test seam: the clock [createAndUploadNewPatch] reads its watermark time from; null is the system clock. */
    @VisibleForTesting
    var patchClockForTest: (() -> Long)? = null
    private fun patchClockNow() = patchClockForTest?.invoke() ?: Clock.System.now().toEpochMilliseconds()

    /** Test seam: the clock [downloadAndApplyNewPatches] takes its pass time from; null is the system clock. */
    @VisibleForTesting
    var listingClockForTest: (() -> Long)? = null

    /** Test seam: called with "afterPatches" and "afterMerge" during a merge; a throw there is a failed merge. */
    @VisibleForTesting
    var mergeStageHookForTest: (suspend (stage: String) -> Unit)? = null

    /**
     * The "Merge data" join: the fetch flow with the device's own data kept and replayed on top of the cloud's
     * (spec 2026-10-24-sync-merge-data-design, section 4.1).
     *
     * Everything runs inside one [DatabaseContainer.replacingDatabases] block, so no other replace can interleave and
     * workspace saves are frozen. Concurrent writers are NOT excluded for bookmark and reading-plan DAO writes (see the
     * trade-off below and [mergeSnapshotIntoLocal]): an own edit during the merge may be counted as a winner and
     * uploaded, which is harmless. Inside the block:
     * 1. a pristine copy of the local database is written next to it (`<db>.merge-original`, durable: the next opening of
     *    the databases puts it back after a process death, [InterruptedMergeRecovery]) and the merge snapshot (every row logged) to the temp dir;
     * 2. [createDeviceFolder] and the fetch swap-in of the cloud's initial file ([fetchAndRestoreInitial]);
     * 3. every cloud patch is applied ([downloadAndApplyNewPatches], the user-confirmed gaps in [skip] skipped); a patch
     *    gap fails the merge ([PatchGapDuringMerge]: restored as below, and the gaps are returned without a message, so
     *    that [executeJoin] can offer to merge without them; the user can also fetch instead);
     * 4. [mergeSnapshotIntoLocal] with a merge time that is strictly above `LAST_PATCH_WRITTEN_KEY` (the fetch stored
     *    1 ms below "now"; the larger of now and that value plus one is used, so a fast merge in the same millisecond still
     *    sits above it and the next patch carries the device's winning rows).
     *    [MERGE_STATE_KEY], which the cloud's file brought in as [MERGE_RUNNING], then becomes [MERGE_FINISHED]: from here
     *    on a copy that could not be deleted is never put back over the merged data (#4480).
     * 5. the category's listeners hear of the cloud's patches, once and only now ([reactToMerge], #4341): between 2 and 4
     *    the database lacks the device's own rows, and a failed merge changes nothing for them.
     * The snapshot is deleted at the end, also on failure; the durable copy after success and after every restore.
     *
     * **Trade-off (accepted).** The single replace is held through the network I/O (the initial file and the patches
     * are applied to the swapped-in database, so they cannot be fetched outside it). Meanwhile workspace saves are
     * frozen and edits made in that time are discarded by the reload; other database work (the AI store, other
     * categories' swaps, backups) waits; non-AI DAO writes (bookmarks, reading plans) are not blocked and are lost,
     * as in FETCH. The spec (step 10) accepted blocking for the swap only; this is a longer window. Possible
     * follow-up: download first, hold the replace only for swap and merge.
     *
     * **Before the pristine copy is complete** (VACUUM or the copy failed or was cancelled; its size must equal the
     * source's, and it must be an intact database) the live database is untouched and is NOT replaced: only the sync state written so far is removed.
     * The adapter-config removal deletes all of the adapter's keys for the category, which is exact because this path
     * only runs when no sync folder was known.
     *
     * **Failure** (any [Throwable] in steps 1-4, [CancelStartedSync] and cancellation included): the pristine copy is
     * swapped back in through [swapInInitialDb] (the replace then ends normally, so the other categories' databases stay
     * open, #4371), and in the same reset the stored folder ids, `LAST_SYNCHRONIZED_KEY`,
     * `LAST_PATCH_WRITTEN_KEY`, `PATCH_GAP_DEVICES_KEY`, the listing state (`PATCH_WATERMARKS_KEY`, `PATCH_DEVICE_WATERMARKS_KEY`, the legacy key,
     * `PATCH_LISTING_TOKENS_KEY`, `PATCH_FULL_LISTINGS_KEY`), `SUPERSEDED_DEVICE_FOLDER_KEY`, `OWN_PATCH_SUSPECTED_LOST_KEY` and the
     * adapter's own keys (`adapter.getConfigs`) are removed, so no sync state survives and the device keeps exactly its earlier rows, change log and configuration. Category sync is switched off, except
     * after a cancellation (the pass was cancelled, perhaps for another category's question, #4075): nothing was decided
     * against this category, so it stays on and undecided and is asked again (only a failed restore still switches it
     * off, and the next opening of the databases, which the failure closed, puts the data back). The
     * device folder created on the server may remain (an empty folder, or with the secret file); it is harmless and
     * is reused or ignored by the next join. After the replace has ended the failure is reported: a newer schema
     * (the cloud's initial file or a cloud patch) shows the "update the app" message and ends in
     * [CancelStartedSync]; a network failure shows the sync error and ends in [CancelStartedSync]; other
     * exceptions propagate to [synchronize]'s own handling.
     */
    private suspend fun mergeIntoCloudFolder(
        dbDef: SyncableDatabaseAccessor<*>, createDeviceFolder: suspend () -> JoinDeviceFolder, backgroundErrors: Boolean, skip: List<PatchGap> = emptyList(),
        listingSlots: Semaphore = newFolderListingSlots(),
    ): List<PatchGap>? {
        // The pristine copy is DURABLE, next to the database (the temp dir is wiped at every app start, and a process
        // death after the swap-in would otherwise lose the device's data). It is written as `.partial` and renamed
        // once complete, so `.merge-original` exists only if it is whole; see [InterruptedMergeRecovery].
        val original = mergeOriginalPath(dbDef)
        val partial = mergePartialPath(dbDef)
        val snapshot = createTempFile(env.tmpDir.toPath(), "andbible-merge-snapshot-", ".tmp")
        var restoreFailed = false
        var cancelledMeanwhile = false
        try {
            // Null: merged. A failure with the device's data put back ends the replace normally and is thrown after it: a
            // throw out of the replace closes every category's database, also under one waiting for its turn (#4371).
            val failure = DatabaseContainer.replacingDatabases { token ->
                val container = DatabaseContainer.instance
                var pristineReady = false
                // Until the copy is gone it is this merge's: nobody who opens the databases meanwhile may put it back.
                RunningMerges.begin(dbDef.localDbPath)
                try {
                    mergeStageHookForTest?.invoke("beforePristine")
                    dbDef.localDb.useWriterConnectionMarked { it.exec("VACUUM;") }
                    mergeStageHookForTest?.invoke("afterVacuum")
                    FileSystem.SYSTEM.delete(partial, mustExist = false)
                    // The database has this one connection, so no write (a bookmark, a reading plan) lands during the copy.
                    // Only file work in here: anything that uses the database would wait for the connection forever.
                    dbDef.localDb.useWriterConnectionMarked {
                        mergeStageHookForTest?.invoke("copying")
                        FileSystem.SYSTEM.copy(dbDef.localDbPath.toPath(), partial)
                        check(partial.size() == dbDef.localDbPath.toPath().size()) { "The pristine copy of ${dbDef.categoryName} is incomplete" }
                    }
                    mergeStageHookForTest?.invoke("copied")
                    flushToDisk(FileSystem.SYSTEM, partial) // soon the only place with the device's data
                    requireIntactDatabase(partial.toString()) // reads only, and leaves no file beside it
                    FileSystem.SYSTEM.atomicMove(partial, original)
                    pristineReady = true
                    mergeStageHookForTest?.invoke("afterPristine")
                    prepareMergeSnapshot(dbDef, snapshot, source = original)
                    fetchAndRestoreInitial(dbDef, createDeviceFolder(), token, failWithoutMessage = true)
                    // A patch gap fails the merge (#4294): while a gap holds, no patch is applied, so the visible state
                    // is older than the cloud's. A snapshot row older than a held edit would then win, get stamped with
                    // the merge time and be uploaded, overwriting that edit (or resurrecting its delete) everywhere.
                    var cloudEntries = emptyList<LogEntry>()
                    val gaps = downloadAndApplyNewPatches(dbDef, skip, emptyFolderListFails = true, listingSlots = listingSlots,
                        onApplied = { cloudEntries = it })
                    if (gaps.isNotEmpty()) throw PatchGapDuringMerge(gaps)
                    mergeStageHookForTest?.invoke("afterPatches")
                    val watermark = dbDef.dao.getLong(LAST_PATCH_WRITTEN_KEY) ?: 0L
                    val mergeTime = maxOf(Clock.System.now().toEpochMilliseconds(), watermark + 1)
                    val deviceEntries = mergeSnapshotIntoLocal(dbDef, env, snapshot, mergeTime)
                    mergeStageHookForTest?.invoke("afterMerge")
                    // The last step that can fail. Not by a cancellation: a merge that is complete stands.
                    withContext(NonCancellable) { dbDef.dao.setConfig(MERGE_STATE_KEY, MERGE_FINISHED) }
                    mergeStageHookForTest?.invoke("finished")
                    reactToMerge(dbDef, cloudEntries, deviceEntries)
                    null
                } catch (t: Throwable) {
                    Log.e(TAG, "Merge failed for ${dbDef.categoryName}, restoring the device's database", t)
                    try {
                        withContext(NonCancellable) {
                            if (pristineReady) swapInInitialDb(dbDef, original, token) { removeSyncState(dbDef) }
                            else removeSyncState(dbDef) // the live database was never touched: only forget the keys the join wrote
                        }
                    } catch (restoreFailure: Throwable) {
                        // Keep the durable copy. The databases are closed now (below): their next opening puts it back.
                        restoreFailed = true
                        RunningMerges.end(dbDef.localDbPath)
                        t.addSuppressed(restoreFailure)
                    }
                    // A pass cancelled meanwhile (the desktop close, for another category's question; the app left) decided
                    // nothing about this category: with its data back, it stays on and undecided, and the next pass that
                    // may ask asks again. Any other failure turns its sync off.
                    // Cancelled also when the failure that surfaced is another exception (the cancel can break the merge's IO).
                    val cancelled = t is CancellationException || !currentCoroutineContext().isActive
                    if (!cancelled || restoreFailed) dbDef.category.setSyncEnabled(settings, false)
                    cancelledMeanwhile = cancelled && !restoreFailed
                    // A swap that failed half-way dropped the container itself; one the app opened since may hold the
                    // file the restore replaced, so that one is dropped too.
                    if (restoreFailed || !DatabaseContainer.isOpen(container)) {
                        if (cancelledMeanwhile) currentCoroutineContext().ensureActive()
                        throw t
                    }
                    t
                }
            }
            if (cancelledMeanwhile) currentCoroutineContext().ensureActive()
            if (failure is PatchGapDuringMerge) {
                // The caller's retry (skip and merge) goes on with this accessor.
                logSyncFailure(dbDef, "merge", failure, "patch gap; the device's data is restored")
                return failure.gaps
            }
            if (failure != null) throw failure
            return null
        } catch (e: IncompatiblePatchVersion) {
            dialogs.await(tooOldMessage(dbDef))
            throw CancelStartedSync()
        } catch (e: PatchGapDuringMerge) {
            // Only when restoring failed (see above). Not "unchanged": the next opening of the databases puts the data back.
            logSyncFailure(dbDef, "merge", e, "patch gap; restoring the device's data failed")
            reportSyncError(strings.syncError, backgroundErrors, e)
            throw CancelStartedSync()
        } catch (e: IOException) {
            logSyncFailure(dbDef, "merge", e, "probably network down")
            reportSyncError(strings.syncError, backgroundErrors, e)
            throw CancelStartedSync()
        } finally {
            // On success, and after every restore, the durable copy is no longer needed.
            runCatching { FileSystem.SYSTEM.delete(partial, mustExist = false) }
            if (!restoreFailed) runCatching {
                FileSystem.SYSTEM.delete(original, mustExist = false)
                withContext(NonCancellable) { dbDef.dao.removeConfig(MERGE_STATE_KEY) } // only of use beside the copy
            }
            RunningMerges.end(dbDef.localDbPath)
            runCatching { FileSystem.SYSTEM.delete(snapshot) }
            if (!DatabaseContainer.replacing) notifyWorkspaceRefreshRequired()
        }
    }

    /**
     * Tells the listeners about the merge and the rows the cloud's patches changed ([cloudEntries], empty when the cloud
     * has only its initial file, #4370), as they are after the merge: where
     * the device's own row won ([deviceEntries]) its entry replaces the cloud's, so a row the cloud deleted and the device
     * kept is not reported as deleted. The last step of a merge: it never throws, or the finished merge would be undone
     * after the listeners heard of it. Also when the pass was cancelled meanwhile: the merge stands.
     */
    private suspend fun reactToMerge(dbDef: SyncableDatabaseAccessor<*>, cloudEntries: List<LogEntry>, deviceEntries: List<LogEntry>) {
        fun key(e: LogEntry) = Triple(e.tableName, e.entityId1, e.entityId2)
        val deviceWon = deviceEntries.associateBy(::key)
        withContext(NonCancellable) {
            try { dbDef.reactToJoin(cloudEntries.map { deviceWon[key(it)] ?: it }, complete = true) }
            catch (e: Throwable) { Log.e(TAG, "Reacting to merged ${dbDef.categoryName} changes failed", e) }
        }
    }

    private fun mergeOriginalPath(dbDef: SyncableDatabaseAccessor<*>): Path = "${dbDef.localDbPath}$MERGE_ORIGINAL_SUFFIX".toPath()
    private fun mergePartialPath(dbDef: SyncableDatabaseAccessor<*>): Path = "${dbDef.localDbPath}$MERGE_PARTIAL_SUFFIX".toPath()

    /** Removes every sync key a join writes (folder ids, watermarks, the adapter's keys); exact because a join runs only when no folder is known. */
    private suspend fun removeSyncState(dbDef: SyncableDatabaseAccessor<*>) {
        for (key in listOf(SYNC_FOLDER_FILE_ID_KEY, SYNC_DEVICE_FOLDER_FILE_ID_KEY, SYNC_DEVICE_FOLDER_NAME_KEY, SYNC_DEVICE_FOLDER_OWNER_KEY, LAST_SYNCHRONIZED_KEY, LAST_PATCH_WRITTEN_KEY, PATCH_GAP_DEVICES_KEY, PATCH_WATERMARKS_KEY,
            LEGACY_PATCH_WATERMARKS_KEY, PATCH_LISTING_TOKENS_KEY, PATCH_FULL_LISTINGS_KEY,
            PATCH_DEVICE_WATERMARKS_KEY, SUPERSEDED_DEVICE_FOLDER_KEY, OWN_PATCH_SUSPECTED_LOST_KEY, JOIN_WAIT_NOTIFIED_KEY)) {
            dbDef.dao.removeConfig(key)
        }
        adapter.getConfigs(dbDef).forEach { dbDef.dao.removeConfig(it.keyName) }
        publishPatchGaps(dbDef.category, emptyList())
        refusedUploadPasses.reset(dbDef.category)
    }

    /** A copy beside merged data is only one that could not be deleted. */
    private suspend fun hasInterruptedMerge(dbDef: SyncableDatabaseAccessor<*>): Boolean =
        FileSystem.SYSTEM.exists(mergeOriginalPath(dbDef)) && dbDef.dao.getString(MERGE_STATE_KEY) != MERGE_FINISHED

    /**
     * A pass met the copy from before an unfinished merge. Opening the databases puts it back ([InterruptedMergeRecovery],
     * #4480), so this is only for an opening that could not: the database may hold the cloud's data without the device's,
     * which must not be synchronized. Nothing is replaced here, as it may have been edited since; the next opening does.
     */
    private fun refuseInterruptedMerge(dbDef: SyncableDatabaseAccessor<*>, background: Boolean) {
        Log.e(TAG, "An interrupted merge of ${dbDef.categoryName} waits for the next opening of the databases")
        dbDef.category.setSyncEnabled(settings, false)
        reportSyncError(strings.syncError, background, null)
        throw CancelStartedSync()
    }

    private val tellMutex = Mutex()

    /**
     * Tells the user, once, about each interrupted merge that the opening of the databases has ended ([MergeNote]). One
     * whose set-aside data is not an automatic backup yet (a full storage), or that could not be ended, waits for the
     * opening that does it.
     */
    suspend fun tellInterruptedMerges() = tellMutex.withLock {
        val merges = InterruptedMergeRecovery.ofApp()
        for (category in SyncableDatabaseDefinition.ALL) try {
            val note = merges.readNote(category.filename)?.takeIf { it.syncOff } ?: continue
            if (merges.isPending(category.filename)) continue
            if (listOfNotNull(note.kept, note.alsoKept).any { FileSystem.SYSTEM.exists(DatabaseContainer.host.databasePath(it).toPath()) }) continue
            val contents = strings.syncCategoryContents(category.name)
            fun backupName(kept: String) = InterruptedMergeRecovery.backupName(kept, DatabaseContainer.host)
            val backup = note.kept?.let(::backupName)
            val text: String? = when (note.kind) {
                MergeNote.Kind.PUT_BACK -> listOfNotNull(strings.syncMergeUndone(contents), backup?.let { strings.syncMergeEditsKept(it) }).joinToString("\n\n")
                MergeNote.Kind.KEPT -> listOfNotNull(strings.syncMergeOriginalKept(contents, backup.orEmpty()), note.alsoKept?.let { strings.syncMergeEditsKept(backupName(it)) }).joinToString("\n\n")
                MergeNote.Kind.DAMAGED -> strings.syncError
                MergeNote.Kind.REPLACED -> backup?.let { strings.syncMergeOnlyEditsKept(contents, it) }
            }
            if (text != null) UserMessages.errorNotification(text, showReportButton = note.kind == MergeNote.Kind.DAMAGED, kind = ActivityKind.SYNC)
            merges.deleteNote(category.filename)
        } catch (e: IOException) {
            Log.e(TAG, "Could not tell about an interrupted merge of $category", e)
        }
    }

    private val syncMutex = Mutex()
    private val startLock = SynchronizedObject()

    fun start(userInitiated: Boolean = false): kotlinx.coroutines.Deferred<Boolean> = synchronized(startLock) { // L1-common-ok: atomicfu lock
        if (!adapterAvailable) return@synchronized kotlinx.coroutines.CompletableDeferred(false)
        if (!userInitiated) syncStarted?.takeUnless { it.isCompleted }?.let { return@synchronized it }
        (if (userInitiated) scheduler.startUserInitiatedDatabaseSync() else scheduler.startDatabaseSync()).also { syncStarted = it }
    }

    @kotlin.concurrent.Volatile private var syncStarted: kotlinx.coroutines.Deferred<Boolean>? = null

    suspend fun waitUntilFinished(fromService: Boolean = false) {
        if(!fromService) {
            syncStarted?.await()
        }
        syncMutex.withLock {  }
    }

    /** Above 0 while a [withoutSyncPasses] waits for or holds the sync lock (raised before it locks, as [skipsRunning]). */
    private val passesRefused = atomic(0)

    /**
     * Runs [block], a restore, a reset or a backup, with no sync pass under way: waits for the running one and refuses those that
     * ask meanwhile, whether or not anybody is signed in yet (#4444: a pass whose sign-in ended during the restore read
     * the restored databases with the backup's sync state still in them).
     *
     * The one rule for replacing databases: whoever does it holds the sync lock from before the first change until the
     * new data has lost the old sync state. A pass has the lock too when it replaces one (a join). Lock order: this
     * lock, then [DatabaseContainer.replacingDatabases]; so never call this inside a replacement. Not reentrant, and
     * [block] must not wait for a pass. [onWait] is called when a pass is running, before the wait for it.
     */
    internal suspend fun <T> withoutSyncPasses(onWait: () -> Unit = {}, block: suspend () -> T): T {
        passesRefused.incrementAndGet()
        try {
            if (!syncMutex.tryLock()) {
                onWait()
                syncMutex.lock()
            }
            try { return block() } finally { syncMutex.unlock() }
        } finally { passesRefused.decrementAndGet() }
    }

    /** Test seam: called in [synchronize] between its look at [passesRefused] and the one at the sync lock. */
    @VisibleForTesting internal var passAdmissionHookForTest: (suspend () -> Unit)? = null

    /** Drops the adapter so the next foreground sync signs in again (and can prompt), keeping all sync state. */
    fun dropAdapterForReconnect() { _adapter = null }

    /** Coalesces this object's sync errors: one per pass, quiet repeats (#4031). */
    private val errorReporter = SyncErrorReporter()

    /** The pass [synchronize] is running, so the per-category join steps report into its single error; null outside a pass. */
    @kotlin.concurrent.Volatile private var passRun: SyncErrorReporter.Run? = null

    /** Reports a sync error into the running pass, or directly when no pass runs (a direct [initializeSync]). */
    private fun reportSyncError(text: String, background: Boolean, cause: Throwable?, showReportButton: Boolean = true) {
        passRun?.report(text, showReportButton = showReportButton, background = background, cause = cause)
            ?: UserMessages.errorNotification(text, showReportButton = showReportButton, background = background, kind = ActivityKind.SYNC, cause = cause)
    }

    /**
     * Every failed sync step leaves one ERROR line naming its category and step, with the exception, so the log a bug
     * report attaches always says what failed and why (#4031), also when the pass showed no message for it.
     */
    private fun logSyncFailure(dbDef: SyncableDatabaseAccessor<*>, step: String, e: Throwable, note: String? = null) {
        Log.e(TAG, "Sync failed: category=${dbDef.categoryName} step=$step${note?.let { " ($it)" } ?: ""}: ${e::class.simpleName}: ${e.message}", e)
    }

    /**
     * Interaction controls initialization prompts independently of error presentation.
     * [askJoins] says whether a category that needs a join decision (its cloud folder is new to this device, also one
     * another device replaced) lists the cloud and asks the join plan; it follows [allowInteraction] unless set. An
     * automatic pass while the app is in the foreground asks (#4075); one the OS runs in the background never does, and
     * leaves the category untouched until a pass that may ask.
     * [userStarted] says whether the user started this pass (Sync now, the sync settings; it follows [allowInteraction]
     * unless set: Android's automatic passes allow interaction but are not user-started). Only such a pass offers a cloud
     * folder whose initial file is missing (another device may still be uploading it) or makes a vanished cloud folder
     * again; an automatic pass skips such a category and tells the user once per incident ([JOIN_WAIT_NOTIFIED_KEY]).
     * [includeDocuments] false skips the document step (the desktop exit pass syncs databases only,
     * because a first document sync can be long).
     *
     * @return false when nothing ran because the saved backend is unavailable, nobody is signed in or a restore is
     *   replacing the databases (logged); true otherwise
     */
    suspend fun synchronize(
        allowInteraction: Boolean = true,
        backgroundErrors: Boolean = !allowInteraction,
        reportTransportErrors: Boolean = allowInteraction,
        includeDocuments: Boolean = true,
        askJoins: Boolean = allowInteraction,
        userStarted: Boolean = allowInteraction,
    ): Boolean = withContext(Dispatchers.IO) {
        if (!adapterAvailable) {
            // Nothing runs: the caller must not count it as a finished sync.
            Log.i(TAG, "Not synchronizing: the saved sync backend ${adapterId.ifEmpty { "(none)" }} is not available here")
            return@withContext false
        }
        documentSettings.ensureLoaded()
        tellInterruptedMerges()
        if (passesRefused.value > 0) {
            // Nothing runs, as above. The next pass takes what this one would have.
            Log.i(TAG, "Not synchronizing: databases are being replaced")
            return@withContext false
        }
        passAdmissionHookForTest?.invoke()
        if(syncMutex.isLocked) {
            // A skip (skipPatchGaps) is no pass: the caller expects one, so wait for the skip and run it afterwards.
            if (!skipRunning) {
                // The lock may be a restore's that raised the flag since the look above: no pass is running then.
                val refused = passesRefused.value > 0
                Log.i(TAG, if (refused) "Not synchronizing: databases are being replaced" else "Already synchronizing")
                return@withContext !refused
            }
            Log.i(TAG, "A patch gap skip holds the sync lock: waiting for it")
        }
        syncMutex.withLock {
            if(!signedIn) {
                Log.i(TAG, "Not synchronizing: not signed in")
                return@withContext false
            }
            Log.i(TAG, "Synchronizing starts")
            passJob = currentCoroutineContext()[Job]
            val timerStart = Clock.System.now().toEpochMilliseconds()

            val needsReconnect = atomic(false)
            val background = backgroundErrors
            // One error per pass (#4031); an automatic pass that fails like the previous one is recorded quietly.
            val run = errorReporter.beginRun(quietRepeats = !allowInteraction)
            fun reportTransportFailure(e: Exception) {
                if (reportTransportErrors) run.report(strings.syncError, background = background, cause = e)
                else run.noteSilentFailure()
            }
            fun reportUserFacing(e: CloudSyncUserFacingException) {
                if (e.requiresReconnect) needsReconnect.value = true
                run.report(e.message?.takeIf { it.isNotBlank() } ?: strings.syncError, showReportButton = false, background = background, cause = e)
            }
            passRun = run
            var completed = false
            try {
                /** Runs an init-phase step of [dbDef] with the per-category error handling; false when the category must be skipped. */
                suspend fun guardInit(dbDef: SyncableDatabaseAccessor<*>, step: String, block: suspend () -> Unit): Boolean {
                    try {
                        block()
                        return true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: CancelStartedSync) {
                        Log.e(TAG, "Sync cancelled ${dbDef.categoryName}")
                    } catch (e: IOException) {
                        logSyncFailure(dbDef, step, e, "probably network down")
                        reportTransportFailure(e)
                    } catch (e: CloudSyncUserFacingException) {
                        logSyncFailure(dbDef, step, e)
                        reportUserFacing(e)
                    } catch (e: Exception) {
                        logSyncFailure(dbDef, step, e)
                        run.report(strings.syncError, background = background, cause = e)
                    }
                    return false
                }

                // Init phase: probe every enabled category (those whose plan dialog is open are left to planJoins), take the
                // decisions already stored by planJoins, and ask the rest once.
                val probed = DatabaseContainer.databaseAccessorFactories.asyncMap {
                    val dbDef = it.invoke()
                    if(!dbDef.category.isSyncEnabled(settings)) { takeStoredJoin(dbDef.category); return@asyncMap null }
                    if(dbDef.dao.getLong("disabledForVersion") == dbDef.version().toLong()) { takeStoredJoin(dbDef.category); return@asyncMap null }
                    if (isAwaitingJoin(dbDef.category)) return@asyncMap null
                    var probe: JoinProbe? = null
                    // A confirmed decision needs the cloud folder id, so its category is listed even in a background pass.
                    val stored = peekStoredJoin(dbDef.category)
                    val listCloud = askJoins || stored != null
                    // A decision the user made in the sync settings may be bound to an incomplete folder (they offer it):
                    // the pass they start next runs it, also where that pass is not a user-started one (Android).
                    val offerIncomplete = userStarted || stored != null
                    if (!guardInit(dbDef, "initialize") { probe = probeJoin(dbDef, listCloud, offerIncomplete) }) {
                        // A failed probe cannot confirm what the decision was made against: it must not linger and run later.
                        takeStoredJoin(dbDef.category)
                        return@asyncMap null
                    }
                    dbDef to probe!!
                }.filterNotNull()

                // category -> the operation to run (null: the user left it off)
                val operations = HashMap<SyncableDatabaseDefinition, InitialOperation?>()
                val skipped = HashSet<SyncableDatabaseDefinition>()
                val usedStored = HashMap<SyncableDatabaseDefinition, Any>() // the stored decisions the operations came from
                // Categories the user answered in this pass's plan dialog: the user is present, so their join's follow-up
                // questions (merge or fetch with a patch gap) are asked even in an automatic pass (#4075).
                val answeredHere = HashSet<SyncableDatabaseDefinition>()
                val toAsk = ArrayList<JoinProbe>()
                for ((dbDef, probe) in probed) {
                    val category = dbDef.category
                    // The incident this pass leaves the category unjoined for (null: none), told once ([JOIN_WAIT_NOTIFIED_KEY]).
                    var waitIncident: String? = null
                    when (val probeState = probe.state) {
                        JoinState.Ready, JoinState.NeedsRecovery -> takeStoredJoin(category)
                        is JoinState.CloudIncomplete -> {
                            // Another device's "Copy to cloud" has not finished: nothing to join yet, nothing to ask.
                            Log.i(TAG, "Cloud folder of ${dbDef.categoryName} has no initial file yet: not joining it in this pass")
                            skipped += category
                            waitIncident = "incomplete:${probeState.folderId}"
                        }
                        is JoinState.NeedsDecision, JoinState.NeedsCreate -> {
                            val stored = peekStoredJoin(category)
                            if (stored != null && !probe.cloudListed) {
                                // A placeholder says nothing about the cloud: the confirmed decision waits for a pass that lists it.
                                skipped += category
                                continue
                            }
                            // A decision only holds for the cloud it was made against: a create never replaces a folder another
                            // device made since, and a fetch/merge/create answer is bound to the folder the user was shown.
                            val state = probe.state
                            val usable0 = stored != null && (state is JoinState.NeedsCreate ||
                                (stored.fromDecision && state is JoinState.NeedsDecision && stored.folderId == state.preliminaryFolderId))
                            // A create answer holds when the folder is missing; a fetch/merge bound to folder X does not.
                            val createOk = state !is JoinState.NeedsCreate || stored == null || !stored.fromDecision || stored.folderId == null
                            val usable = usable0 && createOk
                            // This device was joined and its cloud folder is gone, with no other listed: perhaps another
                            // device's "Copy to cloud" whose new folder Drive does not list yet. Creating one here could
                            // split the devices over two same-named folders: an automatic pass leaves it to a pass the user
                            // started. Nothing is cleaned up, so that pass still sees the device was joined.
                            val vanished = state is JoinState.NeedsCreate && probe.cloudListed && probe.dropStaleState
                            if (usable) { operations[category] = stored!!.operation; usedStored[category] = stored }
                            else if (vanished && !userStarted) {
                                Log.i(TAG, "Cloud folder of ${dbDef.categoryName} is gone: not making a new one in an automatic pass")
                                skipped += category
                                waitIncident = "vanished:${dbDef.dao.getString(SYNC_FOLDER_FILE_ID_KEY)}"
                            }
                            else if (askJoins) toAsk += probe
                            else {
                                // An OS refresh must not decide whether to fetch, create, or disable a category. Its
                                // clean-ups wait for the join too: the stale folder id is what tells a later pass that
                                // this device was joined (see above).
                                skipped += category
                            }
                            if (stored != null && !usable) takeStoredJoin(category)
                        }
                    }
                    // The incident ends when the category is joined ([executeJoin] removes the mark); a question answered
                    // "Later" leaves it, so the same incident is not told again.
                    if (waitIncident != null) noteJoinWait(dbDef, waitIncident, run)
                }
                // A plan dialog opened meanwhile (planJoins) owns its categories: never ask twice.
                toAsk.removeAll { isAwaitingJoin(it.category) }
                if (toAsk.isNotEmpty()) {
                    val plan = try {
                        awaitingAnswer { askJoinPlanAnswer(toAsk) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "Join plan failed", e)
                        run.report(strings.syncError, background = background, cause = e)
                        toAsk.forEach { skipped += it.category }
                        null
                    }
                    when (plan) {
                        null -> {} // the dialog failed: reported, its categories skipped
                        // Cancel: the categories being joined go off, the Ready ones keep syncing.
                        JoinPlanAnswer.Cancelled -> toAsk.forEach { if (it.category !in skipped) { disableJoining(listOf(it.category)); skipped += it.category } }
                        // A tap outside: nothing decided, nothing turned off; the next pass asks again.
                        JoinPlanAnswer.Later -> toAsk.forEach { skipped += it.category }
                        is JoinPlanAnswer.Chosen -> { operations.putAll(plan.operations); answeredHere += toAsk.map { it.category } }
                    }
                }

                // The categories run at once: their folder listings share one limit (#4299 follow-up).
                val listingSlots = newFolderListingSlots()
                probed.asyncMap { (dbDef, probe) ->
                    val category = dbDef.category
                    if (category in skipped || isAwaitingJoin(category)) return@asyncMap
                    val operation = operations[category]
                    if (probe.state is JoinState.NeedsDecision || probe.state is JoinState.NeedsCreate) {
                        // Non-ready and not decided (nothing in `operations`): the category was left out of the plan.
                        if (!operations.containsKey(category)) return@asyncMap
                    }
                    // Re-check what the init phase decided: the dialog above may have taken a while, and an Apply meanwhile may
                    // have turned the category off or replaced/dropped its decision.
                    val fromStored = usedStored[category]
                    // Compare-and-remove: a newer decision stored meanwhile by another Apply is not ours to take.
                    val taken = if (fromStored != null) takeStoredJoinIfSame(category, fromStored) else takeStoredJoin(category)
                    if (!category.isSyncEnabled(settings)) return@asyncMap
                    if (fromStored != null && taken !== fromStored) return@asyncMap
                    val joinBackground = backgroundErrors && category !in answeredHere
                    if (!guardInit(dbDef, "initialize") { executeJoin(dbDef, probe, operation, joinBackground, listingSlots) }) return@asyncMap
                    // A failed upload does not stop the download (a full server used to stop this device receiving
                    // too): nothing was recorded as uploaded, so the local log and its watermark are intact and the next
                    // pass uploads the change; a patch that was stored all the same (the answer lost) is listed in this
                    // device's own folder and applied as a no-op. Only a failure that needs the user to sign in again
                    // ends the pass, as the download would fail the same way.
                    try {
                        createAndUploadNewPatch(dbDef)
                        refusedUploadPasses.reset(category)
                    } catch (e: CloudFileExistsException) {
                        logSyncFailure(dbDef, "upload", e, "every patch number refused")
                        // Beside the run's one error (another category's, or this pass's download's), which must not
                        // hide it; it has the report button, and replaces this failure's generic network error.
                        if (refusedUploadPasses.countRefused(category)) run.reportAlso(strings.syncUploadRefused(strings.syncCategoryContents(category.name)), background = background, cause = e)
                        else reportTransportFailure(e)
                    } catch (e: IOException) {
                        logSyncFailure(dbDef, "upload", e, "probably network down")
                        reportTransportFailure(e)
                    } catch (e: MissingSyncFolderIds) {
                        Log.w(TAG, "Skipping upload, will rejoin on the next sync", e)
                        return@asyncMap
                    } catch (e: CloudSyncUserFacingException) {
                        logSyncFailure(dbDef, "upload", e)
                        reportUserFacing(e)
                        if (e.requiresReconnect) return@asyncMap
                    } catch (e: Exception) {
                        logSyncFailure(dbDef, "upload", e)
                        run.report(strings.syncError, background = background, cause = e)
                    }
                    try {
                        var gaps = downloadPatchesAndTell(dbDef, listingSlots = listingSlots)
                        // A fetch join that ends in a hold shows only the cloud's initial file until the gap closes:
                        // offer the skip at once (#4294), as the sync settings would.
                        val fetched = operation == InitialOperation.FETCH_INITIAL && probe.state is JoinState.NeedsDecision
                        if (gaps.isNotEmpty() && fetched && !joinBackground && awaitingAnswer { dialogs.await(AppDialogRequest.Confirm(
                                title = null, message = strings.syncFetchSkipGapLead(strings.syncCategoryContents(dbDef.category.name)),
                                detail = strings.syncFetchSkipGapDetail, confirmText = strings.syncSkipGapConfirm,
                                // Nothing is cancelled: the fetch is done, and the skip waits in the sync settings.
                                dismissText = strings.syncSkipGapNotNow,
                                destructive = true,
                            )) } == AppDialogResult.Ok) {
                            gaps = downloadPatchesAndTell(dbDef, skip = gaps, listingSlots = listingSlots)
                        }
                        if (gaps.isNotEmpty()) {
                            // Persistent (the full listing still shows it): name the category and the way out.
                            Log.w(TAG, "Sync held back: category=${dbDef.categoryName} patch gaps=$gaps")
                            // A notice beside the pass's error, not one: it neither hides a real error nor counts as a failure.
                            run.notice(strings.syncPatchGap(strings.syncCategoryContents(dbDef.category.name)), background = background)
                        }
                    } catch (e: IOException) {
                        logSyncFailure(dbDef, "download", e, "probably network down")
                        reportTransportFailure(e)
                    } catch (e: MissingSyncFolderIds) {
                        Log.w(TAG, "Skipping download, will rejoin on the next sync", e)
                        return@asyncMap
                    } catch (e: IncompatiblePatchVersion) {
                        disableForNewerPatch(dbDef, "download", e) { text -> run.report(text, showReportButton = false, background = background, cause = e) }
                        return@asyncMap
                    } catch (e: CloudSyncUserFacingException) {
                        logSyncFailure(dbDef, "download", e)
                        reportUserFacing(e)
                        return@asyncMap
                    } catch (e: Exception) {
                        logSyncFailure(dbDef, "download", e)
                        run.report(strings.syncError, background = background, cause = e)
                    }
                }
                if (includeDocuments) try {
                    documents.get().runSync(
                        download = documentSettings.autoDownload,
                        upload = documentSettings.autoUpload,
                        delete = documentSettings.autoDelete,
                        manual = false,
                    )
                } catch (e: CloudSyncUserFacingException) {
                    Log.e(TAG, "Sync failed: documents (plan)", e)
                    reportUserFacing(e)
                } catch (e: IOException) {
                    Log.e(TAG, "Sync failed: documents (plan), probably network down", e)
                    reportTransportFailure(e)
                } catch (e: Exception) {
                    Log.e(TAG, "Sync failed: documents (plan)", e)
                    run.noteSilentFailure()
                }
                completed = true
            } finally {
                passRun = null
                passJob = null
                // The pass's one error is shown now; only a pass that ran to its end moves the failing streak.
                run.end(completed)
                if (needsReconnect.value) dropAdapterForReconnect()
            }
            Log.i(TAG, "Synchronization complete in ${(Clock.System.now().toEpochMilliseconds() - timerStart)/1000.0} seconds.")
        }
        true
    }

    /**
     * Tells the user, once per [incident] ([JOIN_WAIT_NOTIFIED_KEY]), that an automatic pass leaves [dbDef] unjoined
     * until a pass they start (Sync now) decides; a background notice, as nobody may be looking.
     */
    private suspend fun noteJoinWait(dbDef: SyncableDatabaseAccessor<*>, incident: String, run: SyncErrorReporter.Run) {
        try {
            if (dbDef.dao.getString(JOIN_WAIT_NOTIFIED_KEY) == incident) return
            dbDef.dao.setConfig(JOIN_WAIT_NOTIFIED_KEY, incident)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) { // the notice is a courtesy: a failing write must not abort the pass for every category
            logSyncFailure(dbDef, "join wait notice", e)
            return
        }
        run.notice(strings.syncJoinWaits(strings.syncCategoryContents(dbDef.category.name)), background = true)
    }

    private fun tooOldMessage(dbDef: SyncableDatabaseAccessor<*>) = AppDialogRequest.Message(
        title = null, message = strings.syncTooOldLead(strings.syncCategoryContents(dbDef.category.name)),
        confirmText = strings.okay, cancellable = false, detail = strings.syncTooOldDetail,
    )

    private val patchFilePattern = Regex("""(\d+)\.((\d+)\.)?sqlite3\.gz""")
    private fun patchNumber(name: String): Long = patchFilePattern.find(name)!!.groups[1]!!.value.toLong()
    /** The patch number of a file named [name], null for a file that is no patch. */
    private fun patchNumberOrNull(name: String): Long? = patchFilePattern.matchEntire(name)?.groups?.get(1)?.value?.toLongOrNull()
    private fun versionNumber(name: String): Long = patchFilePattern.find(name)?.groups?.get(3)?.value?.toLong() ?: 1

    class IncompatiblePatchVersion: Exception()

    /**
     * A merge met a [PatchGap]: it is undone (see [mergeIntoCloudFolder]); [executeJoin] then offers to merge again
     * without the missing patches (an interactive pass) or tells the user why (a background one).
     */
    class PatchGapDuringMerge(val gaps: List<PatchGap>): Exception("Patch gaps during a merge: $gaps")

    /** Reports (through [report]) and disables [dbDef] for this app version: a patch needs a newer app. */
    private suspend fun disableForNewerPatch(dbDef: SyncableDatabaseAccessor<*>, step: String, e: IncompatiblePatchVersion, report: (String) -> Unit) {
        logSyncFailure(dbDef, step, e, "patch from a newer app version; category disabled for this version")
        report("${strings.syncTooOldLead(strings.syncCategoryContents(dbDef.category.name))} ${strings.syncTooOldDetail}")
        dbDef.dao.setConfig("disabledForVersion", dbDef.version().toLong())
    }

    /**
     * Above 0 while a [skipPatchGaps] waits for or holds [syncMutex] (raised before it locks, so no [synchronize] sees the
     * lock taken without it): [synchronize] then waits for the lock instead of returning at once.
     */
    private val skipsRunning = atomic(0)
    private val skipRunning get() = skipsRunning.value > 0

    private val patchGapsMutable = MutableStateFlow<Map<SyncableDatabaseDefinition, List<PatchGap>>>(emptyMap())

    /**
     * The categories whose last listing still showed a [PatchGap]: some device's patches are missing on the server, so
     * no downloaded patch of any device is applied in that category (own uploads go on, see [downloadAndApplyNewPatches]).
     * The sync settings offer [skipPatchGaps] for each category named here.
     */
    val patchGaps: StateFlow<Map<SyncableDatabaseDefinition, List<PatchGap>>> get() = patchGapsMutable

    private fun publishPatchGaps(category: SyncableDatabaseDefinition, gaps: List<PatchGap>) {
        patchGapsMutable.update { if (gaps.isEmpty()) it - category else it + (category to gaps) }
    }

    /**
     * Skips the missing patches the last pass found in [category] (#4294), at the user's explicit request (the sync
     * settings ask for confirmation first; nothing ever skips on its own). Each skip (device folder and numbers) is
     * logged, then every held-back patch (of every device) is applied, each device's in number order, so the gapped
     * sequences continue after their gaps; the missing patches are never applied on this device afterwards. Only the
     * numbers in [shown] (the gaps the user confirmed, as [patchGaps] gave them when the dialog opened) are skipped: if
     * any gap is left (a hole that a pass found meanwhile), nothing is skipped or applied and the whole remaining gap is
     * offered again: [SkipGapResult.GAP_CHANGED], as when the gap closed meanwhile. A held device whose folder was not
     * listed (a gap shown without numbers) is released by a skip of it; a numbered gap whose folder this pass could not
     * list skips nothing. [SkipGapResult.FAILED]: the apply failed (the failure is reported here), or the category waits
     * for a join, its folder ids are gone (it rejoins on the next pass), it is not synced or this install is signed out,
     * all left alone. A patch from a newer app version disables the category with the "update the app" message, as in a
     * pass.
     * A [synchronize] called meanwhile waits for the skip and then runs its pass.
     */
    suspend fun skipPatchGaps(category: SyncableDatabaseDefinition, shown: List<PatchGap>): SkipGapResult = withContext(Dispatchers.IO) {
        skipsRunning.incrementAndGet()
        try { syncMutex.withLock {
            // Why the skip cannot run now comes first: a sign-out or sync-off also clears the published gaps.
            if (shown.isEmpty()) return@withContext SkipGapResult.FAILED
            val dbDef = DatabaseContainer.databaseAccessorsByCategory[category] ?: return@withContext SkipGapResult.FAILED
            if (!signedIn || !category.isSyncEnabled(settings)) return@withContext SkipGapResult.FAILED
            if (isAwaitingJoin(category) || peekStoredJoin(category) != null) {
                Log.i(TAG, "Not skipping the patch gap of ${dbDef.categoryName}: a join is pending")
                return@withContext SkipGapResult.FAILED
            }
            if (patchGapsMutable.value[category].isNullOrEmpty()) return@withContext SkipGapResult.GAP_CHANGED
            val confirmed = shown
            try {
                // Empty: the skip took effect. A gap left (a hole found meanwhile, or the held folder not listed)
                // skipped nothing.
                if (downloadPatchesAndTell(dbDef, skip = confirmed).isEmpty()) SkipGapResult.SKIPPED else SkipGapResult.GAP_CHANGED
            } catch (e: CancellationException) {
                throw e
            } catch (e: MissingSyncFolderIds) {
                Log.w(TAG, "Not skipping the patch gap of ${dbDef.categoryName}: it rejoins on the next sync", e)
                SkipGapResult.FAILED
            } catch (e: IncompatiblePatchVersion) {
                disableForNewerPatch(dbDef, "skip-gap", e) { text ->
                    UserMessages.errorNotification(text, showReportButton = false, kind = ActivityKind.SYNC, cause = e)
                }
                SkipGapResult.FAILED
            } catch (e: IOException) {
                logSyncFailure(dbDef, "skip-gap", e, "probably network down")
                UserMessages.errorNotification(strings.syncError, kind = ActivityKind.SYNC, cause = e)
                SkipGapResult.FAILED
            } catch (e: Exception) {
                logSyncFailure(dbDef, "skip-gap", e)
                UserMessages.errorNotification(strings.syncError, kind = ActivityKind.SYNC, cause = e)
                SkipGapResult.FAILED
            }
        } } finally {
            skipsRunning.decrementAndGet()
        }
    }

    /**
     * [downloadAndApplyNewPatches] for a joined category, telling its listeners what was applied. The first download
     * after a "Copy from cloud" ([COPY_UNTOLD_KEY]) tells them of the join instead, once, whatever it applied (#4370). One
     * that fails or is held back by a patch gap tells them of what is there so far, once, and leaves the mark, so that the
     * pass that applies the rest completes it. A cancelled one tells nobody: the next pass does.
     */
    private suspend fun downloadPatchesAndTell(
        dbDef: SyncableDatabaseAccessor<*>, skip: List<PatchGap> = emptyList(), listingSlots: Semaphore = newFolderListingSlots(),
    ): List<PatchGap> {
        val untold = dbDef.dao.getLong(COPY_UNTOLD_KEY)
            ?: return downloadAndApplyNewPatches(dbDef, skip, listingSlots = listingSlots)
        var applied = emptyList<LogEntry>()
        var complete = false
        try {
            val gaps = downloadAndApplyNewPatches(dbDef, skip, listingSlots = listingSlots, onApplied = { applied = it })
            // No listing is committed when the server showed no device folder at all: that pass has seen no patch.
            complete = gaps.isEmpty() && dbDef.dao.getLong(LAST_SYNCHRONIZED_KEY) != null
            return gaps
        } finally {
            if (currentCoroutineContext().isActive && (complete || applied.isNotEmpty() || untold == COPY_UNTOLD)) withContext(NonCancellable) {
                try {
                    dbDef.reactToJoin(applied, complete)
                    if (complete) dbDef.dao.removeConfig(COPY_UNTOLD_KEY) else dbDef.dao.setConfig(COPY_UNTOLD_KEY, COPY_HELD_TOLD)
                } catch (e: Exception) { Log.e(TAG, "Reacting to the copied ${dbDef.categoryName} failed", e) }
            }
        }
    }

    /**
     * Downloads and applies the patches other devices uploaded since the last sync. Returns the gaps that hold the
     * category back (empty when none).
     *
     * **Listing.** Each device folder has its own watermark ([PATCH_WATERMARKS_KEY]): the newest file time listed
     * there, stored no later than the pass that stored it; its files are listed from that watermark on, less
     * [patchListingOverlapMs] (each folder from exactly its own bound: on Google Drive, folders with different bounds
     * cost a query each, run a few at once). A folder without one, a folder whose watermark is later than this pass (a
     * clock set back), a held folder, a folder not listed in full for a day ([PATCH_FULL_LISTINGS_KEY]; not due during a
     * hold, whose ending pass lists every folder in full), and every folder when `LAST_SYNCHRONIZED_KEY` is unset (a fresh join or a reset)
     * or no per-folder watermarks are stored yet (the first pass after the update) are listed in full: with no lower
     * time bound, which every adapter answers completely (Nextcloud's SEARCH would stop at 100 files). Where the
     * watermarks are trusted, each folder not held and not due for its full listing gets its listing token back ([PATCH_LISTING_TOKENS_KEY]): an
     * adapter that sees the folder unchanged since (WebDAV) leaves it out. A device numbers its patches 1, 2, 3...,
     * so a pending number that does not continue the device's loaded ones is a gap. A gap seen in an incremental listing
     * may only be a patch whose file time lies below the watermark (a server copy or restore can change times, #4294):
     * that folder is listed again in full before anything is downloaded. Such a hidden patch is found only when its
     * device uploads a LATER patch; if it is that device's last one, it waits until the device uploads again.
     *
     * **A hold stops every download (maintainer decision Q39 a).** A gap that a full listing of its folder shows is real.
     * Then NO patch of ANY device is applied, not even the gapped device's patches before the gap: a patch made after the
     * missing one may reference rows it created, and so may another device's patch made after it had seen them (C links
     * a bookmark to the label B created in its held patch 8). Applied early, such a row would meet no parent, be removed
     * by the foreign key clean-up, and its log entry would be taken over, so it would never come back. Own uploads go
     * on. The hold lasts until the gap closes or the user skips it ([skipPatchGaps]; [skip] lists the gaps the user
     * confirmed, whose missing numbers are then treated as present). A skip that leaves any gap skips nothing: the
     * whole remaining gap, as a pass without the skip sees it, is offered again. Once a pass has confirmed a hold, an
     * apparent gap of another device in an incremental listing is neither listed again nor stored: nothing applies anyway.
     *
     * **No patch is lost by a hold or by a folder a listing leaves out.** No folder watermark moves during a hold (one
     * later than the pass is only dropped, which lists more), so the incremental listing of a non-held folder still
     * covers everything uploaded since before the hold (a device that uploads twice meanwhile does not look gapped). A
     * watermark (and a listing token) moves only for a folder this pass listed, and only when the pass applied
     * everything (nothing held): a folder missing from the folder list (file-tree stores deliver folders
     * late) is listed from its old watermark on the next pass. The held devices are stored in [PATCH_GAP_DEVICES_KEY],
     * and their folders are listed in full on every pass; a pass that starts with a stored held device and finds no gap
     * left (the hold ends here, by itself or by a skip) lists every other folder in full too, except this device's own.
     * `LAST_SYNCHRONIZED_KEY` moves on every pass that read a folder list (it is the "Last updated" time and the base of
     * [SyncableDatabaseAccessor.hasChanges]).
     * A held device whose folder the folder list does not show stays held, and is published as a gap without numbers,
     * so the user can still skip it; skipping it releases it. An empty folder list on a device that has joined (it has
     * sync status rows) is a server failure: nothing is committed, the held devices are returned as gaps without numbers
     * (a skip then skips nothing), and with [emptyFolderListFails] (a merge) an [IOException] is thrown.
     *
     * **Each patch's status row commits with the patch** (in its transaction): a pass or skip that stops part-way keeps
     * what it applied, so a skip interrupted after the gap is not undone (the skipped number is then below the device's
     * loaded count and is never applied out of order).
     *
     * The cost of a persistent gap is one full listing of the held folders per pass, plus one full listing of the other
     * folders on the pass that ends it (no database query per listed file: a file numbered at or below the loaded count
     * is dropped without one, a database query only for a file listed for the first time, to log a skipped patch that
     * turned up later).
     *
     * [onApplied] gets the applied entries instead of the category's listeners: a join tells them itself, once it is done
     * ([downloadPatchesAndTell], [reactToMerge]).
     */
    private suspend fun downloadAndApplyNewPatches(
        dbDef: SyncableDatabaseAccessor<*>, skip: List<PatchGap> = emptyList(), emptyFolderListFails: Boolean = false,
        listingSlots: Semaphore = newFolderListingSlots(), onApplied: suspend (List<LogEntry>) -> Unit = { dbDef.reactToUpdates(it) },
    ): List<PatchGap> = withContext(Dispatchers.IO) {
        val lastSynchronized = dbDef.dao.getLong(LAST_SYNCHRONIZED_KEY)?: 0
        val held = dbDef.dao.getString(PATCH_GAP_DEVICES_KEY).orEmpty().split("\n").filterTo(HashSet()) { it.isNotEmpty() }
        val storedListingWatermarks = dbDef.dao.getString(PATCH_WATERMARKS_KEY)?.let(::parsePatchWatermarks)
        val storedDeviceWatermarks = dbDef.dao.getString(PATCH_DEVICE_WATERMARKS_KEY)?.let(::parsePatchWatermarks).orEmpty()
        val fullListedAt = dbDef.dao.getString(PATCH_FULL_LISTINGS_KEY)?.let(::parsePatchWatermarks).orEmpty()
        val passesBefore = completedPasses(dbDef)
        val syncFolder = requireSyncFolderId(dbDef)
        val deviceSyncFolder = requireDeviceFolderId(dbDef)
        Log.i(TAG, "Downloading new patches ${dbDef.categoryName}, last Synced: $lastSynchronized, held back: $held")
        Log.i(TAG, "This device ${deviceFolderName(dbDef)} (id: ${deviceSyncFolder})")

        // Taken before listing, committed only after processing it, so failures leave patches visible on retry.
        val synchronizedAt = listingClockForTest?.invoke() ?: Clock.System.now().toEpochMilliseconds()

        val devicePatchFolders = adapter.getFolders(syncFolder)
        // The stored watermarks are in the listing's clock: this pass converts them to this device's clock (and caps the
        // new ones) with one offset, taken after the folder list has refreshed it (#4299 follow-up: a correction of this
        // device's clock no longer moves them).
        val listingClockOffset = adapter.listingClockOffsetMs

        // Both watermarks of a folder in this device's clock ([PATCH_DEVICE_WATERMARKS_KEY]): the listing's converted
        // with this pass's offset, and the one kept in this device's clock (absent: the listing's alone).
        fun bothWatermarks(id: String, listing: Long) = listOfNotNull(listing - listingClockOffset, storedDeviceWatermarks[id])

        // The watermarks this pass starts from. Unset single watermark: a fresh join or a reset, list everything. No
        // per-folder ones yet (the first pass after the update): list everything once too, since the single one came
        // from this device's clock and may have hidden a patch for good (#4299). A watermark later than this pass (a
        // clock once set ahead, then corrected, #4299) is not trusted at all: its folder is listed in full. Read as this
        // pass, it would still hide a patch uploaded between that bad pass's true time and the overlap below now.
        // A folder is listed from the lower of its two watermarks; one later than this pass in either clock (that clock
        // was set back) is not trusted at all.
        val trusted = lastSynchronized > 0 && storedListingWatermarks != null
        val watermarks: Map<String, Long> = if (!trusted) emptyMap() else storedListingWatermarks.orEmpty()
            .mapValues { (id, w) -> bothWatermarks(id, w) }.filterValues { ws -> ws.all { it <= synchronizedAt } }
            .mapValues { (_, ws) -> ws.min() }
        // A folder whose watermark was dropped as later than this pass gets no token either: its listing is not trusted.
        val untrusted = storedListingWatermarks.orEmpty().keys - watermarks.keys
        val storedTokens = dbDef.dao.getString(PATCH_LISTING_TOKENS_KEY)?.let(::parsePatchListingTokens).orEmpty()

        // The held devices and the watermarks go with "Last updated", in one write. [moved]: the newest file time this
        // pass listed in each folder whose watermark moves (none while anything is held). [tokens]: every folder's listing
        // token after this pass (null: the stored ones stay). [fullListings]: when each folder was last listed in full
        // (null: the stored times stay). [gone]: folders whose listing state is dropped from every key.
        suspend fun commitListing(
            gaps: List<PatchGap>, moved: Map<String, List<CloudFile>> = emptyMap(), tokens: Map<String, String>? = null,
            fullListings: Map<String, Long>? = null, gone: Set<String> = emptySet(),
        ) {
            dbDef.dao.removeConfig(LEGACY_PATCH_WATERMARKS_KEY)
            // A folder keeps its stored watermarks when they are trusted and its watermark did not move.
            val kept = watermarks.keys - gone
            val deviceMoved = moved.mapValues { (_, files) -> minOf(files.maxOf { it.createdTime }, synchronizedAt) }
            // In the listing's clock: the adapter's own file times, never converted to this device's clock with one
            // response's offset and back with another's (a response without a `Date` header, load-balanced nodes, a
            // proxy whose clock differs from the origin's could store it past the file). The offset only places the cap.
            val listingMoved = moved.mapValues { (_, files) ->
                minOf(files.maxOf { adapter.listingClockTime(it) }, synchronizedAt + listingClockOffset)
            }
            dbDef.dao.setConfig(listOfNotNull(
                SyncConfiguration(PATCH_GAP_DEVICES_KEY, stringValue = gaps.map { it.deviceFolder }.distinct().joinToString("\n")),
                SyncConfiguration(PATCH_WATERMARKS_KEY, stringValue = formatPatchWatermarks(
                    // The cap: a watermark is stored no later than the pass start (an uploader's clock ahead).
                    storedListingWatermarks.orEmpty().filterKeys { it in kept } + listingMoved)),
                SyncConfiguration(PATCH_DEVICE_WATERMARKS_KEY, stringValue = formatPatchWatermarks(
                    storedDeviceWatermarks.filterKeys { it in kept } + deviceMoved)),
                // Without new tokens the stored ones stay, but not an untrusted folder's: its watermark is dropped now, so
                // the next pass would no longer know not to trust its token.
                SyncConfiguration(PATCH_LISTING_TOKENS_KEY, stringValue = formatPatchListingTokens((tokens ?: (storedTokens - untrusted)) - gone)),
                fullListings?.let { SyncConfiguration(PATCH_FULL_LISTINGS_KEY, stringValue = formatPatchWatermarks(it - gone)) },
                SyncConfiguration(LAST_SYNCHRONIZED_KEY, longValue = synchronizedAt),
                SyncConfiguration(SYNC_PASSES_KEY, longValue = passesBefore + 1),
            ))
            publishPatchGaps(dbDef.category, gaps)
        }

        // A held device whose folder this listing did not show (a server hiccup, a deleted folder) stays held: only a
        // listing of its folder can show that its gap closed. It is offered as a gap without numbers, and a skip of it
        // releases it (only on a pass that ends the hold: a skip that leaves a gap skips nothing). A skip of numbered
        // missing patches does not: the user agreed to give up those numbers, not to apply every other device ahead of
        // that device's waiting patches, which this pass could not even see.
        val listedNames = devicePatchFolders.mapTo(HashSet()) { it.name }
        val listedIds = devicePatchFolders.mapTo(HashSet()) { it.id }
        // Narrowed after the listing: a held folder that its owner made again is released (see below).
        var unlistedHeld = held.filter { it !in listedNames }
        var releasable = unlistedHeld.filterTo(HashSet()) { d -> skip.any { it.deviceFolder == d && it.missing.isEmpty() } }
        // The folders that may be a gone held folder's owner's folder made again: listed in full, so their patch 1 shows.
        val replacementCandidates = devicePatchFolders.filter { f -> unlistedHeld.any { isReplacementDeviceFolder(it, f.name) } }.mapTo(HashSet()) { it.id }
        suspend fun unlistedGaps() = unlistedHeld.map { PatchGap(it, dbDef.dao.lastPatchNum(it) ?: 0L, emptyList()) }

        if (devicePatchFolders.isEmpty()) {
            // A joined device's own folder is there: an empty list is the server's failure, and committing it would
            // release a held device (on a skip) without any listing. A merge fails on it (it must not merge into
            // the bare initial file); a pass or a skip leaves everything as it is.
            if (dbDef.dao.allSyncStatus().isNotEmpty()) {
                if (emptyFolderListFails) throw IOException("The sync folder of ${dbDef.categoryName} lists no device folders")
                Log.w(TAG, "The sync folder of ${dbDef.categoryName} lists no device folders: nothing is committed")
                return@withContext unlistedGaps()
            }
            Log.i(TAG, "No patch folders yet")
            val gaps = if (unlistedHeld.all { it in releasable }) emptyList() else unlistedGaps()
            commitListing(gaps)
            return@withContext gaps
        }
        Log.i(TAG, "Folders \n${devicePatchFolders.joinToString("\n") { "${it.id} ${it.name}" }}")

        // The folder is this install's own only when its owner is this install: a copied or restored database carries
        // another install's folder until its first upload makes one of its own (prepareDeviceFolder), and that folder,
        // still written to by its owner, gets the gap check like any other device's.
        val ownFolder = deviceSyncFolder.takeIf { deviceFolderIsOwnAsListed(dbDef, devicePatchFolders.firstOrNull { it.id == deviceSyncFolder }) }
        // This install's earlier folders that a folder made again replaced, not deleted yet (#4300): their patches are its
        // own too, and one not applied here keeps the folder (deleteSupersededDeviceFolder). Listed in full (hourly, see
        // occasionalFullListings) and applied like the current folder's, so such a patch cannot keep it for good.
        val superseded = if (ownFolder == null) emptySet() else supersededDeviceFolders(dbDef).mapTo(HashSet()) { it.id }
        val ownFolders = setOfNotNull(ownFolder) + superseded

        // A held device's waiting patches may lie below its watermark: its folder is listed in full. So is an own folder
        // whose patches the upload found not applied here (prepareDeviceFolder), a superseded own folder and a replacement
        // candidate (hourly, [occasionalFullListings]), and a folder whose daily full listing is due ([PATCH_FULL_LISTINGS_KEY]), but not during a hold: a
        // holding pass records no full-listing times, so a hold longer than a day would list every folder in full on
        // every pass. The pass that ends the hold lists every folder in full and records it.
        val fullOwn = synchronized(deviceFolderCheckLock) { ownFoldersToListInFull.toSet() } // L1-common-ok: atomicfu lock
        val deviceNow = Clock.System.now().toEpochMilliseconds()
        val occasionalFull = synchronized(deviceFolderCheckLock) { // L1-common-ok: atomicfu lock
            (superseded + replacementCandidates).filterTo(HashSet()) { id ->
                occasionalFullListings[id]?.let { it <= deviceNow && deviceNow - it < OWN_FOLDER_RECHECK_MS } != true
            }
        }
        fun fullListingOverdue(id: String) =
            fullListedAt[id]?.let { it <= synchronizedAt && synchronizedAt - it < PATCH_FULL_LISTING_INTERVAL_MS } != true
        fun fullListingDue(id: String) = held.isEmpty() && fullListingOverdue(id)
        val since = devicePatchFolders.associate { f ->
            f.id to (if (f.name in held || f.id in fullOwn || f.id in occasionalFull || fullListingDue(f.id)) null
                else watermarks[f.id]?.let { it - patchListingOverlapMs }?.takeIf { it > 0 })
        }
        val listedInFull = devicePatchFolders.filter { since[it.id] == null }.mapTo(HashSet()) { it.id }
        // The listing tokens this pass got, by folder id ([PATCH_LISTING_TOKENS_KEY]).
        val passTokens = HashMap<String, String>()
        // The folders this pass really listed in full: no bound and no token. Only these count as a daily full listing; a
        // folder without a watermark is in [listedInFull] but may still be left out by its token.
        val queriedInFull = HashSet<String>()
        // [relisting]: a folder listed again in full (a gap to confirm, a hold that ends) must be listed: no token; nor
        // may a held one or one whose daily full listing is due. A folder without a watermark (it never had a file) keeps
        // its token: the token alone says nothing arrived since a listing that was applied.
        suspend fun list(folders: List<CloudFile>, relisting: Boolean = false): List<CloudFile> {
            val listing = adapter.listPatchFolders(slots = listingSlots, folders = folders.map { f ->
                val mustList = relisting || !trusted || f.name in held || f.id in untrusted || fullListingDue(f.id) ||
                    f.id in fullOwn || f.id in occasionalFull
                val token = if (mustList) null else storedTokens[f.id]
                PatchFolderQuery(f.id, if (f.id in listedInFull) null else since[f.id], token, listingClockOffset)
                    .also { if (it.createdTimeAtLeast == null && token == null) queriedInFull += f.id }
            })
            val ids = folders.mapTo(HashSet()) { it.id }
            passTokens.keys.removeAll(ids)
            passTokens += listing.tokens.filterKeys { it in ids }
            return listing.files
        }
        var patchResults = list(devicePatchFolders)
        synchronized(deviceFolderCheckLock) { // L1-common-ok: atomicfu lock
            ownFoldersToListInFull -= fullOwn
            for (id in occasionalFull) occasionalFullListings[id] = deviceNow
        }

        // A held folder that is gone, while its owner's folder made again lists its patch 1 (#4300: the owner, or the
        // user to un-stick sync, deleted the gapped folder; the owner's folder made again carries its whole log), is
        // released. Not before patch 1 is there: an empty replacement carries nothing yet. An earlier join's folder of
        // the same owner is no replacement: the replacement's patch 1 is newer than every patch applied here from the
        // held folder (both uploaded by the one owner). With none applied from it, only a folder this device has
        // applied nothing from counts.
        val replacedHeld = unlistedHeld.filter { h ->
            val newestApplied = dbDef.dao.allSyncStatus().filter { it.sourceDevice == h }.maxOfOrNull { it.appliedDate }
            devicePatchFolders.any { r ->
                val first = patchResults.firstOrNull { it.parentId == r.id && patchNumberOrNull(it.name) == 1L }
                first != null && isReplacementDeviceFolder(h, r.name) &&
                    (if (newestApplied == null) dbDef.dao.lastPatchNum(r.name) == null else first.createdTime > newestApplied)
            }
        }
        for (h in replacedHeld) Log.w(TAG, "Held device folder $h of ${dbDef.categoryName} is gone and its owner made it again: no longer waited for")
        unlistedHeld = unlistedHeld - replacedHeld.toSet()
        releasable = releasable.filterTo(HashSet()) { it in unlistedHeld }

        class FolderWithMeta(val folder: CloudFile, val loadedCount: Long)

        val folders = devicePatchFolders
            .map {
                FolderWithMeta(it, dbDef.dao.lastPatchNum(it.name) ?: 0)
            }.associateBy { it.folder.id }
        Log.i(TAG, "Folder counts: \n${folders.values.joinToString("\n") { "${it.folder.name}: ${it.loadedCount}" }}")

        // This device's own folders (the current one and those superseded): a patch there at or below the loaded count
        // without a status row is its own, but not applied here (an OS restore of an older database snapshot, or a process
        // death between an upload and its status row, followed by a later upload that moved the count past it; see
        // prepareDeviceFolder). It is pending. By folder id and number.
        val ownUnrecorded = HashSet<Pair<String, Long>>()
        for (file in patchResults) {
            if (file.parentId !in ownFolders) continue
            val own = folders[file.parentId] ?: continue
            val num = patchNumber(file.name)
            if (num <= own.loadedCount && dbDef.dao.syncStatus(own.folder.name, num) == null) ownUnrecorded += file.parentId to num
        }

        class DriveFileWithMeta(val file: CloudFile, val parentFolderName: String)
        class Listing(
            val pending: List<DriveFileWithMeta>,
            val gaps: List<PatchGap>,
            val applicable: Map<String, Set<Long>>, // by device folder id: legacy Drive folders can share a name
            val skippedGaps: List<Pair<String, List<Long>>>, // device folder to the numbers skipped in this pass
        )

        val localVersion = dbDef.version()
        fun analyse(results: List<CloudFile>, skip: List<PatchGap>): Listing {
            // loadedCount is the highest applied number: a file above it has no status yet, one at or below is done
            // (or was skipped), so no status query is needed here.
            val pending = results.mapNotNull {
                val folderWithMeta = folders[it.parentId]!!
                val num = patchNumber(it.name)
                if (num <= folderWithMeta.loadedCount && (it.parentId to num) !in ownUnrecorded) return@mapNotNull null
                if (versionNumber(it.name) > localVersion) throw IncompatiblePatchVersion()
                DriveFileWithMeta(it, folderWithMeta.folder.name)
            }
            // Each device numbers its patches 1, 2, 3...: its pending numbers must continue its loaded count without a
            // gap, whatever their file times say (a server copy or restore can change them, #4294). Checked before
            // anything is downloaded.
            val gaps = ArrayList<PatchGap>()
            val applicable = HashMap<String, Set<Long>>()
            val skippedGaps = ArrayList<Pair<String, List<Long>>>()
            for (f in folders.values) {
                val name = f.folder.name
                val numbers = pending.filter { it.file.parentId == f.folder.id }.map { patchNumber(it.file.name) }
                if (numbers.isEmpty()) continue
                // This device's own folders are numbered by its own uploads alone. A pending patch there is one whose
                // status row was lost; it is never held back, so no gap can stop this device's own sequence.
                if (f.folder.id in ownFolders) {
                    applicable[f.folder.id] = numbers.toSet()
                    continue
                }
                val confirmed = skip.filter { it.deviceFolder == name }.flatMapTo(HashSet()) { it.missing }
                val split = splitAtPatchGap(name, f.loadedCount, numbers, confirmed)
                applicable[f.folder.id] = split.applicable
                split.gap?.let { gaps += it }
                val skipped = confirmed.filter { it in f.loadedCount + 1..(split.applicable.maxOrNull() ?: 0L) && it !in numbers }.sorted()
                if (skipped.isNotEmpty()) skippedGaps += name to skipped
            }
            return Listing(pending, gaps, applicable, skippedGaps)
        }

        var listing = analyse(patchResults, skip)
        suspend fun relistInFull(relisted: List<CloudFile>) {
            val ids = relisted.mapTo(HashSet()) { it.id }
            listedInFull += ids
            patchResults = patchResults.filter { it.parentId !in ids } + list(relisted, relisting = true)
            listing = analyse(patchResults, skip)
        }
        // A gap is confirmed when its folder was listed in full in this pass (legacy Drive folders can share a name).
        fun confirmedGaps(gaps: List<PatchGap>) =
            gaps.filter { g -> devicePatchFolders.any { it.name == g.deviceFolder && it.id in listedInFull } }
        val unlistedHolds = !unlistedHeld.all { it in releasable }
        // While a hold is confirmed nothing applies: another device's apparent gap is not worth a full listing.
        if (confirmedGaps(listing.gaps).isEmpty() && !unlistedHolds) {
            // An incremental listing may hide a patch below the watermark: list the gapped folders in full before
            // calling it a gap.
            val gapped = listing.gaps.mapTo(HashSet()) { it.deviceFolder }
            val hidden = devicePatchFolders.filter { it.name in gapped && it.id !in listedInFull }
            if (hidden.isNotEmpty()) {
                Log.i(TAG, "Patch gap in an incremental listing of ${dbDef.categoryName}: listing ${hidden.map { it.name }} in full")
                relistInFull(hidden)
            }
        }
        // The pass that ends a hold lists every other folder in full (see above). This install's own folder holds only
        // its own uploads, never held back; a folder this database carries from another install is listed like any other.
        if (held.isNotEmpty() && listing.gaps.isEmpty() && !unlistedHolds) {
            val rest = devicePatchFolders.filter { it.id !in listedInFull && it.id != ownFolder }
            if (rest.isNotEmpty()) {
                Log.i(TAG, "The hold of ${dbDef.categoryName} ends: listing ${rest.map { it.name }} in full")
                relistInFull(rest)
            }
        }
        val holding = listing.gaps.isNotEmpty() || unlistedHolds
        // While anything is held nothing is applied and nothing is skipped: the confirmed gaps are published as a pass
        // without the skip sees them, so the user is offered the whole remaining gap.
        val gaps = if (!holding) emptyList()
            else confirmedGaps(if (skip.isEmpty()) listing.gaps else analyse(patchResults, emptyList()).gaps) + unlistedGaps()
        Log.i(TAG, "Number of patch files in result set: ${patchResults.size}")
        for (gap in gaps) {
            val f = folders.values.firstOrNull { it.folder.name == gap.deviceFolder }
            if (f == null) Log.w(TAG, "Held device folder ${gap.deviceFolder} of ${dbDef.categoryName} is not listed: still held")
            else Log.w(TAG, "Patch gap in ${dbDef.categoryName} from ${gap.deviceFolder}: loaded ${f.loadedCount}, unbroken up to ${gap.loaded}, missing ${gap.missing}")
        }
        // A file listed for the first time but numbered at or below the loaded count, with no status: its device went on
        // past it (the user skipped it). It is never applied; say so.
        for (file in patchResults) {
            val f = folders[file.parentId]!!
            val watermark = watermarks[f.folder.id] ?: continue
            val num = patchNumber(file.name)
            if ((file.parentId to num) in ownUnrecorded) continue
            if (file.createdTime > watermark && num <= f.loadedCount && dbDef.dao.syncStatus(f.folder.name, num) == null) {
                Log.i(TAG, "Not applying patch $num of ${f.folder.name} in ${dbDef.categoryName}: it turned up after the device's sequence went on past it (skipped)")
            }
        }

        if (holding) {
            Log.i(TAG, "${dbDef.categoryName} is held back by patch gaps: no patch of any device is applied")
            commitListing(gaps)
            return@withContext gaps
        }

        val patches = patchesInApplyOrder(
            listing.pending.filter { patchNumber(it.file.name) in listing.applicable[it.file.parentId].orEmpty() },
            { it.parentFolderName }, { patchNumber(it.file.name) }, { it.file.createdTime },
        )
        val commitWatermark = suspend {
            // Logged once the patches after the gap are applied: from now on the skipped ones never will be.
            for ((device, numbers) in listing.skippedGaps) {
                Log.w(TAG, "Patch gap skipped at the user's request in ${dbDef.categoryName}: device folder $device, missing patches $numbers will not be applied on this device")
            }
            for (device in releasable) {
                Log.w(TAG, "Patch gap skipped at the user's request in ${dbDef.categoryName}: device folder $device was not listed; it is no longer waited for")
            }
            // Every listed folder's pending patches are applied now: each listed folder's watermark moves to the newest
            // file time listed there (#4299). Those are the server's times (Nextcloud: the uploader's clock), so neither
            // this device's clock nor another uploader's skew against it can hide a later patch of that folder: its
            // device stamps it at or after its own earlier ones. A folder that listed nothing keeps its watermark.
            // Each listed folder's token is the one this pass got (none: the folder is listed next time).
            commitListing(emptyList(), moved = patchResults.filter { it.parentId in listedIds }.groupBy { it.parentId },
                tokens = (if (trusted) storedTokens - untrusted else emptyMap()) - listedIds + passTokens,
                // A folder missing from this folder list keeps its time, as it keeps its watermark (a file-tree store
                // can deliver a folder late), until its daily full listing is overdue: it is then listed in full on its
                // return whatever is stored, so its state is dropped at no cost (a folder that is gone for good).
                fullListings = fullListedAt + queriedInFull.associateWith { synchronizedAt },
                gone = (storedListingWatermarks.orEmpty().keys + storedDeviceWatermarks.keys + storedTokens.keys + fullListedAt.keys)
                    .filterTo(HashSet()) { it !in listedIds && fullListingOverdue(it) })
        }

        if(patches.isEmpty()) {
            Log.i(TAG, "No patches, returning")
            commitWatermark()
            return@withContext gaps
        }

        Log.i(TAG, "Patches after filter: \n${patches.joinToString("\n") { "${it.file.name} ${it.parentFolderName}" }}")
        Log.i(TAG, "Number of patch files after filtering: ${patches.size}")
        val downloadedFiles = patches.asyncMap(6) { f ->
            Log.i(TAG, "Downloading ${f.file.name}, ${f.file.size} bytes")
            val tmpFile = createTempFile(env.tmpDir.toPath(), "andbible-", ".tmp")
            adapter.download(f.file.id, FileSystem.SYSTEM.sink(tmpFile))
            tmpFile
        }

        val syncStatuses = patches.map {
            SyncStatus(it.parentFolderName, patchNumber(it.file.name), it.file.size, it.file.createdTime)
        }

        // Reported once for all patches, also those committed before a failing one: the retry re-applies them as no-ops
        // and would never report them (#4151). For the same reason a listener's failure must not fail the sync.
        // Replacing, as the release before did (addStatuses): two legacy Drive folders of one name (or two installs
        // with one identifier writing one folder) can each hold a patch of the same number. Both are applied when both
        // are pending in one pass (a copy turning up after the name's loaded count went past it is not, as before); a
        // plain insert of the second row broke the primary key and rolled its patch back, failing the pass every time.
        try {
            applyPatchesForDatabase(dbDef, env, *downloadedFiles.toTypedArray(), onApplied = {
                try { onApplied(it) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { Log.e(TAG, "Reacting to synced ${dbDef.categoryName} changes failed", e) }
            }, inPatchTransaction = { index -> dbDef.dao.addStatuses(listOf(syncStatuses[index])) })
        } finally {
            downloadedFiles.forEach { runCatching { FileSystem.SYSTEM.delete(it) } }
        }
        commitWatermark()
        gaps
    }
    /**
     * Uploads this device's log entries newer than the last patch as its next patch. The number comes from
     * [prepareDeviceFolder]; the upload never replaces a file of that name ([CloudAdapter.uploadNew]): when the number
     * is taken (another writer in the folder, a copy that carried this install's identifier along), the folder is
     * listed again and the patch numbered after both the listing's highest and the refused number (a listing can lag
     * behind the other writer's upload), at most [PATCH_NUMBER_ATTEMPTS] times. The adapter refuses only a name that is
     * really there: a server that mishandles the conditional upload is dealt with inside it (WebDAV, #4298 review).
     *
     * `LAST_PATCH_WRITTEN_KEY` moves to 1 ms below the time taken before the patch's entries were read: an edit made while the
     * folder is looked up or the patch uploaded is newer, and goes with the next patch. The `- 1` means an entry stamped in
     * the read's own millisecond is sent once more by the next patch, where it applies as a no-op.
     */
    /**
     * [prepareDeviceFolder] on a pass with nothing to upload: whether the own folder was made again (its whole log is to
     * be sent). A failure is only logged, retried on the next pass (#4300 review B4): before the own folder was checked on
     * such a pass, nothing on it reached the network, and a transport error there must not report this pass's upload.
     */
    private suspend fun ownFolderMadeAgainWithoutEdit(dbDef: SyncableDatabaseAccessor<*>): Boolean = try {
        prepareDeviceFolder(dbDef).madeAgain
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: MissingSyncFolderIds) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Checking the own device folder of ${dbDef.categoryName} failed: retried on the next pass", e)
        false
    }

    private suspend fun createAndUploadNewPatch(dbDef: SyncableDatabaseAccessor<*>) = withContext(Dispatchers.IO) {
        Log.i(TAG, "Uploading new patches ${dbDef.categoryName}")
        startIdAliasResendOnce(dbDef)
        deleteSupersededDeviceFolder(dbDef)
        var lastWritten = patchClockNow()
        var file = createPatchForDatabase(dbDef, env, false) ?: run {
            // The own folder is checked also when there is nothing new to send (#4300): lost patches there hold every
            // other device. A folder made again lowers LAST_PATCH_WRITTEN_KEY to 0, so a patch carries the whole log. A
            // folder of another install's, or one whose owner was never stored (a join from before #4298, whose owner
            // only the listed name tells), is left to the upload: a copy that never edits makes no folder of its own.
            if (dbDef.dao.getString(SYNC_DEVICE_FOLDER_OWNER_KEY) != syncDeviceName || !ownFolderMadeAgainWithoutEdit(dbDef)) return@withContext
            lastWritten = patchClockNow()
            createPatchForDatabase(dbDef, env, false) ?: return@withContext
        }
        // The highest number refused, and the folder it was refused in: a folder made again starts from 1.
        var refused = 0L
        var refusedIn: String? = null
        try {
            for (attempt in 1..PATCH_NUMBER_ATTEMPTS) {
                val folder = prepareDeviceFolder(dbDef)
                if (folder.uploadWaits) return@withContext
                if (folder.madeAgain) {
                    // The watermark is 0 now: the patch made before the folder was found gone lacks the earlier entries.
                    runCatching { FileSystem.SYSTEM.delete(file) }
                    lastWritten = patchClockNow()
                    file = createPatchForDatabase(dbDef, env, false) ?: return@withContext
                }
                val syncDeviceFolderId = folder.id
                val deviceFolderName = deviceFolderName(dbDef)
                // After the folder's highest too, not only the status rows: see prepareDeviceFolder. After a refused
                // number too: it is there, even when the listing does not show it yet.
                val count = maxOf(dbDef.dao.lastPatchNum(deviceFolderName) ?: 0, folder.highestPatch,
                    if (refusedIn == syncDeviceFolderId) refused else 0L) + 1
                val fileName = "$count.${dbDef.version()}.sqlite3.gz"

                val result = try {
                    adapter.uploadNew(fileName, file, syncDeviceFolderId)
                } catch (e: CloudFileExistsException) {
                    forgetDeviceFolder(syncDeviceFolderId)
                    Log.w(TAG, "Patch $fileName of ${dbDef.categoryName} is taken in $deviceFolderName: listing the folder again", e)
                    if (attempt == PATCH_NUMBER_ATTEMPTS) throw e
                    refused = count
                    refusedIn = syncDeviceFolderId
                    continue
                } catch (e: Throwable) {
                    // The file may have been stored all the same (the answer lost): list the folder again before the next number.
                    forgetDeviceFolder(syncDeviceFolderId)
                    Log.e(TAG, "Uploading failed due to error", e)
                    throw e
                }
                rememberDeviceFolder(syncDeviceFolderId, count)
                Log.i(TAG, "Uploaded ${dbDef.categoryName} $fileName, ${file.size()} bytes, ${result.createdTime}")
                // One millisecond below the read: an entry stamped in the read's millisecond after the read (an edit
                // during the upload) goes with the next patch. An entry of that millisecond already in this patch is
                // sent twice at most, which applies as a no-op.
                dbDef.dao.setConfig(LAST_PATCH_WRITTEN_KEY, lastWritten - 1)
                dbDef.dao.addStatus(SyncStatus(deviceFolderName, count, file.size(), result.createdTime))
                deleteSupersededDeviceFolder(dbDef)
                return@withContext
            }
        } finally {
            runCatching { FileSystem.SYSTEM.delete(file) }
        }
    }

    suspend fun hasChanges(): Boolean =
        DatabaseContainer.databaseAccessorFactories.asyncMap {
            val dbDef = it.invoke()
            dbDef.category.isSyncEnabled(settings) && dbDef.hasChanges()
        }.any { it }

    suspend fun bytesUsed(): Long =
        DatabaseContainer.databaseAccessorFactories.asyncMap {
            val dbDef = it.invoke()
            dbDef.bytesUsed()
        }.sum() + documents.get().cloudBytesUsed()

}

/** Size in bytes; 0 when the file is absent (as `File.length()`). */
private fun Path.size(): Long = FileSystem.SYSTEM.metadataOrNull(this)?.size ?: 0L

/** 8 hex chars of the 32-bit FNV-1a hash of the UTF-8 bytes of [text]: identical on every platform. */
internal fun shortStableHash(text: String): String {
    var h = 0x811c9dc5.toInt()
    for (b in text.encodeToByteArray()) {
        h = (h xor (b.toInt() and 0xff)) * 0x01000193
    }
    return h.toUInt().toString(16).padStart(8, '0')
}

/**
 * The order in which the pending [patches] are applied: one device's patches in their [number] order, the devices
 * interleaved by an effective file [time].
 *
 * A device's patch builds on its earlier ones (a row it links may come from an earlier patch), and another device's
 * patch may build on rows it received from this one, so applied too early a child row can meet no parent, be removed by
 * the foreign key clean-up and stay lost, as its log entry is taken over (#4294). File times are not reliable: a server
 * restore or copy re-stamps a file with a LATER time (in #4294 patches 1..7 carried times after 8..23; a missing patch
 * that reappears after a hold is such a file). A patch was made before every later-numbered patch of its device, so its
 * effective time is the smallest time among itself and its device's later patches. This puts the device's patches in
 * number order and corrects a late stamp: B's patch 7, restored at 500, and its patch 8 at 300 both apply at 300, before
 * C's patch 5 at 400 that links to a row of B8. Ties keep the listing order. A file stamped too EARLY cannot be
 * corrected (nothing says it is wrong); file copies do not produce that. Conflicts are settled by the rows' log entry
 * times; the order decides only ties (the first applied wins) and whether a parent from another device is already there.
 */
internal fun <T> patchesInApplyOrder(patches: List<T>, device: (T) -> String, number: (T) -> Long, time: (T) -> Long): List<T> {
    class Entry(val patch: T, val index: Int, val effective: Long)
    val queues = patches.withIndex().groupBy { device(it.value) }.values.map { own ->
        val sorted = own.sortedBy { number(it.value) }
        var min = Long.MAX_VALUE
        val effective = sorted.asReversed().map { min = minOf(min, time(it.value)); min }.asReversed()
        ArrayDeque(sorted.zip(effective) { p, t -> Entry(p.value, p.index, t) })
    }
    val result = ArrayList<T>(patches.size)
    while (true) {
        val next = queues.filter { it.isNotEmpty() }.minWithOrNull(compareBy<ArrayDeque<Entry>>({ it.first().effective }, { it.first().index })) ?: break
        result += next.removeFirst().patch
    }
    return result
}

/**
 * Whether the device folder [candidate] is one that the owner of the device folder [held] made again (#4298, #4300): its
 * name is the owner's [CloudSync.syncDeviceName] with a join suffix (`-` and 8 hex digits). The owner's name is [held]
 * itself (a join from before #4298) or [held] without its own join suffix.
 */
internal fun isReplacementDeviceFolder(held: String, candidate: String): Boolean {
    if (candidate == held || !joinSuffixAtEnd.containsMatchIn(candidate)) return false
    val owner = candidate.dropLast(9)
    return owner == held || owner == held.replace(joinSuffixAtEnd, "")
}

private val joinSuffixAtEnd = Regex("-[0-9a-f]{8}$")

/**
 * Patches missing in one device's sequence (#4294): the device folder [deviceFolder] continues without a break up to
 * patch [loaded] (applied here or waiting on the server), and the patches numbered [missing] are not on the server,
 * while later ones are. Every downloaded patch is held back until the missing ones appear or the user skips them.
 * [missing] is empty for a held device whose folder a listing did not show; [loaded] is then its applied count.
 */
data class PatchGap(val deviceFolder: String, val loaded: Long, val missing: List<Long>)

/** The outcome of [splitAtPatchGap]: the patch numbers to apply now, and the gap that holds back the rest (null: none). */
internal class PatchSequenceSplit(val applicable: Set<Long>, val gap: PatchGap?)

/**
 * Splits one device's [pending] patch numbers at its first gap. The numbers that continue [loaded] without a hole
 * (counting the [skipped] numbers, which the user agreed to do without, as present) are applicable; the rest are held
 * back, and the gap names the numbers missing below the highest pending one.
 */
internal fun splitAtPatchGap(deviceFolder: String, loaded: Long, pending: Collection<Long>, skipped: Set<Long> = emptySet()): PatchSequenceSplit {
    val numbers = pending.toSet()
    var next = loaded + 1
    val applicable = LinkedHashSet<Long>()
    while (true) {
        when (next) {
            in numbers -> applicable += next
            in skipped -> {}
            else -> break
        }
        next++
    }
    if (applicable.size == numbers.size) return PatchSequenceSplit(applicable, null)
    val reached = next - 1
    val missing = (reached + 1..numbers.max()).filter { it !in numbers && it !in skipped }
    return PatchSequenceSplit(applicable, PatchGap(deviceFolder, reached, missing))
}

/**
 * Reads [PATCH_WATERMARKS_KEY]: device folder id to watermark; a damaged line, or a watermark at or below 0 (no bound), is
 * left out (that folder is listed in full).
 */
internal fun parsePatchWatermarks(text: String): Map<String, Long> = text.split("\n").mapNotNull { line ->
    val tab = line.lastIndexOf('\t')
    if (tab <= 0) null else line.substring(tab + 1).toLongOrNull()?.takeIf { it > 0 }?.let { line.substring(0, tab) to it }
}.toMap()

/** Reads [PATCH_LISTING_TOKENS_KEY]: device folder id to listing token; a damaged line is left out (no token). */
internal fun parsePatchListingTokens(text: String): Map<String, String> = text.split("\n").mapNotNull { line ->
    val tab = line.lastIndexOf('\t')
    if (tab <= 0 || tab == line.length - 1) null else line.substring(0, tab) to line.substring(tab + 1)
}.toMap()

/** Writes [PATCH_LISTING_TOKENS_KEY] (see [parsePatchListingTokens]); a token the format cannot hold is left out. */
internal fun formatPatchListingTokens(tokens: Map<String, String>): String =
    tokens.entries.filter { '\t' !in it.value && '\n' !in it.value && '\n' !in it.key }.sortedBy { it.key }
        .joinToString("\n") { "${it.key}\t${it.value}" }

/** Writes [PATCH_WATERMARKS_KEY] (see [parsePatchWatermarks]). */
internal fun formatPatchWatermarks(watermarks: Map<String, Long>): String =
    watermarks.entries.sortedBy { it.key }.joinToString("\n") { "${it.key}\t${it.value}" }
