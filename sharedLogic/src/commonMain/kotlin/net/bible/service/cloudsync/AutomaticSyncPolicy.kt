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

import kotlinx.coroutines.Deferred
import net.bible.service.db.DatabaseContainer
import net.bible.sharedcore.platform.AppSettings

/**
 * The database job of an automatic pass on a platform whose passes never show their errors as dialogs (iOS, desktop).
 * A pass made while the app is in the [foreground] asks the join plan when a category needs a decision, for example a
 * cloud another device replaced (#4075, as Android's foreground passes do); any other (the iOS BGTask refresh, the leave
 * pass) never asks, and such a category waits, its local data untouched.
 */
suspend fun runAutomaticPassSyncJob(cloudSync: CloudSync, settings: AppSettings, foreground: Boolean): Boolean =
    runDatabaseSyncJob(cloudSync, settings, allowInteraction = false, askJoins = foreground)

/**
 * The [BackgroundSyncPolicy] of every automatic pass on iOS and desktop: [start] runs a pass's job
 * ([runAutomaticPassSyncJob]) on the platform's scheduler, [stop] cancels it.
 */
fun automaticSyncPolicy(
    cloudSync: () -> CloudSync,
    settings: () -> AppSettings,
    adapters: () -> CloudAdapterFactory,
    nowMs: () -> Long,
    start: (job: suspend () -> Boolean) -> Deferred<Boolean>,
    stop: (Deferred<Boolean>) -> Unit,
): BackgroundSyncPolicy = BackgroundSyncPolicy(
    syncEnabled = { adapters().isAvailable(settings()) && SyncableDatabaseDefinition.ALL.any { it.isSyncEnabled(settings()) } },
    replacing = { DatabaseContainer.replacing },
    intervalSeconds = { settings().getLong("cloud_sync_interval", DEFAULT_CLOUD_SYNC_INTERVAL_SECONDS) },
    lastSynchronizedMs = { settings().getLong("globalLastSynchronized", 0L) },
    nowMs = nowMs,
    signedIn = { cloudSync().signedIn },
    signIn = { cloudSync().signIn(background = true) },
    startSync = { start { runAutomaticPassSyncJob(cloudSync(), settings(), foreground = false) } },
    startForegroundSync = { start { runAutomaticPassSyncJob(cloudSync(), settings(), foreground = true) } },
    stopSync = stop,
)
