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

import kotlinx.coroutines.CancellationException
import net.bible.sharedcore.log.Log
import net.bible.sharedcore.platform.AppSettings

private const val JOB_TAG = "DatabaseSyncJob"

/**
 * Runs one database sync with the running-flag bookkeeping shared by all platforms.
 *
 * [notifyRunning] is set to true first. On success [waitUntilFinished] has returned, then
 * [recordFinished] runs and the running flag is released by that call (the caller's record step
 * owns it), so the job itself never emits `false` on success. On failure or cancellation the flag is
 * cleared here; [CancellationException] is rethrown after clearing it.
 *
 * [synchronize] returns false when it ran nothing (it logs why): the job then records nothing and clears the flag, so
 * a pass that did nothing does not count as a finished sync.
 *
 * @return true when the sync completed, false when it threw (the exception is logged) or ran nothing
 */
suspend fun runDatabaseSyncJob(
    notifyRunning: (Boolean) -> Unit,
    synchronize: suspend () -> Boolean,
    waitUntilFinished: suspend () -> Unit,
    recordFinished: () -> Unit,
): Boolean {
    try {
        notifyRunning(true)
        if (!synchronize()) {
            notifyRunning(false)
            return false
        }
        waitUntilFinished()
    } catch (e: CancellationException) {
        notifyRunning(false)
        throw e
    } catch (e: Exception) {
        Log.e(JOB_TAG, "Synchronization failed", e)
        notifyRunning(false)
        return false
    }
    recordFinished()
    return true
}

/**
 * The pass of Android's sync service: every pass but the [leave] one may ask (the app is in the foreground), its errors
 * show as dialogs only when [userStarted] (Sync now). Only a pass the user started offers an incomplete cloud folder or
 * makes a vanished one again ([CloudSync.synchronize]'s `userStarted`); an automatic one behaves as on iOS and desktop.
 */
suspend fun runSyncServicePass(cloudSync: CloudSync, settings: AppSettings, leave: Boolean, userStarted: Boolean): Boolean =
    runDatabaseSyncJob(cloudSync, settings, allowInteraction = !leave, backgroundErrors = leave || !userStarted,
        reportTransportErrors = !leave && userStarted, userStarted = !leave && userStarted)

/** Convenience overload wiring [runDatabaseSyncJob] to [cloudSync] and [recordSyncFinished]. */
suspend fun runDatabaseSyncJob(
    cloudSync: CloudSync, settings: AppSettings, allowInteraction: Boolean = true,
    backgroundErrors: Boolean = !allowInteraction, reportTransportErrors: Boolean = allowInteraction,
    includeDocuments: Boolean = true, askJoins: Boolean = allowInteraction, userStarted: Boolean = allowInteraction,
): Boolean =
    runDatabaseSyncJob(
        notifyRunning = { cloudSync.notifySyncRunning(it) },
        synchronize = { cloudSync.synchronize(allowInteraction, backgroundErrors, reportTransportErrors, includeDocuments, askJoins, userStarted) },
        waitUntilFinished = { cloudSync.waitUntilFinished(true) },
        recordFinished = { recordSyncFinished(settings, cloudSync) },
    )
