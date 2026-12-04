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

import org.koin.android.ext.android.inject
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import net.bible.sharedcore.log.Log
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import net.bible.android.activity.R
import net.bible.android.platform.AndroidSyncScheduler.Request
import net.bible.service.common.BuildVariant
import net.bible.service.common.CALC_NOTIFICATION_CHANNEL
import net.bible.service.common.CommonUtils

private const val SYNC_NOTIFICATION_ID=2
const val SYNC_NOTIFICATION_CHANNEL="sync-notifications"
private const val WAKELOCK_TAG = "andbible:sync-wakelock"

/**
 * The first condition that stops a leave sync pass, or null when the pass may run. [checkNetwork] false leaves the
 * network out: the cheap checks run before [awaitLeaveNetwork] waits for it.
 */
internal fun leaveSkipReason(ports: SyncNowPorts, signedIn: Boolean = true, checkNetwork: Boolean = true): String? = when {
    !CommonUtils.isCloudSyncEnabled -> "sync disabled"
    checkNetwork && !ports.networkAvailable() -> "no network"
    !signedIn -> "not signed in"
    net.bible.service.db.DatabaseContainer.replacing -> "database replacement in progress"
    else -> null
}

/**
 * Whether a leave sync pass may run. A refusal is logged with its reason (#4272): a screen-off pass that never reached
 * the sync engine left no trace in bug reports.
 */
internal fun leaveEligible(ports: SyncNowPorts, signedIn: Boolean = true, stage: String = "before workspace save", checkNetwork: Boolean = true): Boolean {
    val reason = leaveSkipReason(ports, signedIn, checkNetwork) ?: return true
    Log.i("DeviceSync", "Leave sync skipped ($stage): $reason")
    return false
}

/** How long a leave pass waits for a network that is missing when it starts (#4272). */
internal const val LEAVE_NETWORK_WAIT_MS = 5_000L
private const val LEAVE_NETWORK_POLL_MS = 250L

/**
 * Gives a leave pass a short grace period when the network is missing as it starts: some devices drop or switch the
 * network around screen off, and the pass would otherwise skip at once. In [SyncService] this runs under the sync wake
 * lock; the in-process fallback (no foreground service allowed) holds none.
 *
 * @return whether the network is available
 */
internal suspend fun awaitLeaveNetwork(ports: SyncNowPorts, timeoutMs: Long = LEAVE_NETWORK_WAIT_MS): Boolean {
    if (ports.networkAvailable()) return true
    Log.i("DeviceSync", "No network for leave sync; waiting up to $timeoutMs ms")
    val back = kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
        while (!ports.networkAvailable()) kotlinx.coroutines.delay(LEAVE_NETWORK_POLL_MS)
        true
    } == true
    if (back) Log.i("DeviceSync", "Network back for leave sync")
    return back
}

/**
 * The leave checks before the workspace save: the cheap ones (enabled, signed in, no database replacement) first, so a
 * pass that cannot run anyway does not wait for the network; then [awaitLeaveNetwork] and the full set again.
 */
internal suspend fun leaveReadyAfterNetworkWait(ports: SyncNowPorts, signedIn: () -> Boolean): Boolean {
    if (!leaveEligible(ports, signedIn(), checkNetwork = false)) return false
    awaitLeaveNetwork(ports)
    return leaveEligible(ports, signedIn())
}

/** Leave sync must not apply remote rows while the independent onPause save is still pending. */
internal suspend fun awaitLeaveWorkspacePersisted(ports: SyncNowPorts): Boolean {
    val persisted = kotlinx.coroutines.withTimeoutOrNull(5_000) {
        ports.awaitWorkspacePersisted()
        true
    } == true
    if (!persisted) Log.w("DeviceSync", "Timed out waiting for workspace persistence; skipping sync iteration")
    return persisted
}

class SyncService: Service() {
    private val cloudSync: CloudSync by inject()
    private val scheduler: net.bible.android.platform.AndroidSyncScheduler by inject()
    private val settings: net.bible.sharedcore.platform.AppSettings by inject()
    private val ports: SyncNowPorts by inject()

    companion object {
        const val START_SERVICE="action_start_service"
        const val ACTION_LEAVE="action_leave"
        const val USER_INITIATED = "user_initiated"
    }
    private val app get() = application
    private val powerManager get() = app.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val notificationManager get() = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    override fun onBind(intent: Intent?): IBinder? {
        return null
    }

    // Guard starts and IO cleanup together so an old run cannot stop a new one.
    private var syncing = false

    // Latest start id: stopSelfResult(lastStartId) never stops a newer start that is still queued.
    private var lastStartId = 0

    // Generation of the running sync; a worker finishing after onTimeout ended its run must not finish again.
    private var currentRun = 0
    private var syncJob: Job? = null

    @Synchronized
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        try {
            // Acknowledge every foreground-service start before branching or dispatching IO work.
            startForeground(SYNC_NOTIFICATION_ID, buildSyncNotification())
        } catch (e: Exception) {
            Log.e(TAG, "Foreground service entry failed", e)
            if (!syncing) finish(false, false, null)
            return START_NOT_STICKY
        }
        when(intent?.action) {
            START_SERVICE -> if (!syncing) {
                syncing = true
                synchronize(intent.getBooleanExtra(USER_INITIATED, false))
            }
            ACTION_LEAVE -> if (!syncing) {
                val request = scheduler.consumeRequest()
                if (request != null) {
                    syncing = true
                    synchronize(
                        userInitiated = request == Request.Interactive,
                        leave = request == Request.Leave,
                    )
                } else {
                    Log.i(TAG, "Leave wake-up without a pending request")
                    stop()
                }
            }
            else -> {
                Log.w(TAG, "Unknown command $intent ${intent?.action}")
                if (!syncing) stop()
            }
        }
        return START_NOT_STICKY
    }

    val scope = CoroutineScope(Dispatchers.IO)

    /** Builds the foreground sync notification. Text from the Application, whose Resources follow `locale_pref` live (F114); the Service's own context does not. */
    internal fun buildSyncNotification(): Notification {
        val builder = NotificationCompat.Builder(
            this,
            if(BuildVariant.Appearance.isDiscrete) CALC_NOTIFICATION_CHANNEL else SYNC_NOTIFICATION_CHANNEL)


        builder
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setSilent(true)
            .setContentTitle(app.getString(R.string.synchronizing))

        if(CommonUtils.isDiscrete) {
            builder.setSmallIcon(R.drawable.ic_calc_24)
        } else {
            builder.setSmallIcon(R.drawable.ic_syncdb_24dp)
        }

        return builder.build()
    }

    /**
     * Android 15 time limit of the dataSync foreground service: the service must stop within seconds,
     * so the run is ended through [finish] right away and its worker cancelled.
     */
    @Synchronized
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "Foreground service time limit reached (type $fgsType); ending the sync and discarding pending follow-up requests")
        if (syncing) {
            currentRun++
            syncJob?.cancel()
            finish(false, true, null)
        } else {
            stop()
        }
    }

    private fun synchronize(userInitiated: Boolean, leave: Boolean = false) {
        val run = ++currentRun
        syncJob = scope.launch {
            var succeeded = false
            var jobStarted = false
            var wakeLock: PowerManager.WakeLock? = null
            try {
                Log.i(TAG, "Synchronize started")
                wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKELOCK_TAG)
                wakeLock.setReferenceCounted(false)
                var isLeave = leave
                var interactive = userInitiated
                do {
                    wakeLock?.acquire(5 * 60 * 1000)
                    succeeded = false
                    try {
                        if (interactive && !cloudSync.signedIn && cloudSync.signIn(waitForExisting = true) != true) {
                            // A cancelled or failed sign-in must not start a sync pass.
                        } else {
                            // A missing network is only waited for here, after the cheap checks; it is logged if it stays away.
                            if (!isLeave || leaveReadyAfterNetworkWait(ports) { cloudSync.signedIn }) {
                                if (!isLeave || (awaitLeaveWorkspacePersisted(ports) && leaveEligible(ports, cloudSync.signedIn, "after workspace save"))) {
                                    jobStarted = true
                                    succeeded = runDatabaseSyncJob(cloudSync, settings, allowInteraction = !isLeave, backgroundErrors = isLeave || !interactive, reportTransportErrors = !isLeave && interactive)
                                }
                            }
                        }
                    } catch (e: CancellationException) {
                        currentCoroutineContext().ensureActive()
                        Log.e(TAG, "Synchronization iteration cancelled", e)
                    } catch (e: Exception) {
                        Log.e(TAG, "Synchronization iteration failed", e)
                    }
                    val request = synchronized(this@SyncService) {
                        if (run != currentRun) null else scheduler.consumeRequestOrComplete(succeeded) {
                            finish(succeeded, jobStarted, wakeLock, completePending = false)
                            currentRun++
                            wakeLock = null
                        }
                    }
                    isLeave = request == Request.Leave
                    interactive = request == Request.Interactive
                } while (request != null)
                if (succeeded) Log.i(TAG, "Synchronize finished")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Synchronization or foreground service entry failed", e)
            } finally {
                synchronized(this@SyncService) {
                    if (run == currentRun) {
                        finish(succeeded, jobStarted, wakeLock)
                    } else {
                        // onTimeout already ended this run; only the lock is still ours.
                        wakeLock?.let { if (it.isHeld) it.release() }
                    }
                }
            }
        }
    }

    @Synchronized
    private fun finish(succeeded: Boolean, jobStarted: Boolean, wakeLock: PowerManager.WakeLock?, completePending: Boolean = true) {
        // Release every owner even if a listener or cleanup operation throws.
        try {
            // The job clears the running flag itself; only a failure before it started needs it here.
            if (!jobStarted) cloudSync.notifySyncRunning(false)
        } finally {
            try {
                wakeLock?.let { if (it.isHeld) it.release() }
            } finally {
                try {
                    try {
                        notificationManager.cancel(SYNC_NOTIFICATION_ID)
                    } finally {
                        stop()
                    }
                } finally {
                    try {
                        if (completePending) scheduler.complete(succeeded)
                    } finally {
                        syncing = false
                    }
                }
            }
        }
    }

    private fun stop() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            stopForeground(true)
        }
        stopSelfResult(lastStartId)
    }
}
