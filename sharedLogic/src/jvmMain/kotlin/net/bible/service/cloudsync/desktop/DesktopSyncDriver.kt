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
package net.bible.service.cloudsync.desktop

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import net.bible.service.cloudsync.BackgroundSyncPolicy
import net.bible.service.cloudsync.SyncTriggerDriver
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.selects.select
import net.bible.sharedcore.log.Log
import net.bible.sharedcore.platform.desktop.ExitTaskScope
import net.bible.sharedcore.platform.desktop.DesktopExitTasks
import net.bible.sharedcore.platform.desktop.DesktopLifecycleEvent
import net.bible.sharedcore.platform.desktop.DesktopLifecycleEvents

/**
 * The desktop's cloud-sync driver: the shared [SyncTriggerDriver] (#4025) for the passes while the app runs (one when
 * startup is ready, then one every `cloud_sync_interval`, also pulling remote changes), plus the desktop's own exit pass.
 * Everything runs in [scope] (never on the UI thread). Passes never overlap. On the exit it stops the timer and, as an exit
 * task, waits for the pass that is not yet completed (or runs [closePass], retrying the lock 3 times over 2 s) for at
 * most [closeWaitMs]; the default 30 s fits inside the exit-task runner's 31 s budget.
 *
 * Window focus is not "leaving the app" on the desktop: [DesktopLifecycleEvent.Background] is emitted only on exit, and
 * the exit pass here is the leave-the-app trigger (it pushes only unsent changes, so a quick quit stays quick).
 *
 * Every failure (offline, sign-in, exceptions) is logged and swallowed: the app stays usable and the timer continues. When
 * the wait runs out the pass is NOT cancelled (database work cannot always be cancelled cleanly); the process exits and the
 * hoisted CloudSync recovers an interrupted merge on the next start.
 *
 * Constructing the driver starts it (it registers its exit task and lifecycle observer and launches the start-up wait), so
 * bind it as an eager Koin single. Nothing here touches a database until [awaitReady] returns.
 *
 * @param closePass the on-close work (push local changes when signed in); null result means "nothing to do".
 * @param databasesReady false when the databases are closed or being replaced; the exit task then returns at once.
 * @param externalPass a database pass started outside the driver (for example from the settings screen) that is still
 *   running; the exit task waits for it within the same bound.
 * @param passAwaitsAnswer true while a pass waits on the user's answer ([net.bible.service.cloudsync.CloudSync.passAwaitsAnswer]):
 *   the exit task cancels that pass instead of waiting for it (also when the question opens while it waits), then runs
 *   [closePass].
 * @param cancelPassAwaitingAnswer cancels the pass that waits on the answer, whoever started it (the driver's own or an
 *   [externalPass]; [net.bible.service.cloudsync.CloudSync.cancelPassAwaitingAnswer]); false when none waits.
 */
class DesktopSyncDriver(
    policy: BackgroundSyncPolicy,
    private val closePass: suspend (onVisibleWork: () -> Unit) -> Boolean?,
    exitTasks: DesktopExitTasks,
    events: DesktopLifecycleEvents,
    private val scope: CoroutineScope,
    awaitReady: suspend () -> Unit,
    private val closeWaitMs: Long = DEFAULT_CLOSE_WAIT_MS,
    private val databasesReady: () -> Boolean = { true },
    private val externalPass: () -> Job? = { null },
    private val passAwaitsAnswer: Flow<Boolean> = flowOf(false),
    private val cancelPassAwaitingAnswer: () -> Boolean = { false },
) {
    /** Held for the whole of a pass: a second pass (periodic or on-close) waits for it instead of overlapping. */
    internal val passLock = Mutex()
    @Volatile private var stopped = false

    /** The shared trigger logic; each of its passes runs under [passLock] and is skipped once the exit has begun. */
    private val triggers = SyncTriggerDriver(policy, scope, passWrapper = { _, run ->
        passLock.withLock { if (!stopped) run() }
    })

    @Volatile private var closeJob: Job? = null
    private val closeBegan = AtomicBoolean(false)
    private val startup: Job

    /** Test seam: runs between publishing a pass and starting its job, the window where the pass is still New. */
    internal var beforePassStart: () -> Unit
        get() = triggers.beforePassStart
        set(value) { triggers.beforePassStart = value }

    /** The latest pass; the exit task joins it instead of starting a second pass. */
    private val current: SyncTriggerDriver.Pass? get() = triggers.latestPass

    /** Test seam: the job of the latest pass. */
    internal val currentPassJob: Job? get() = current?.job

    init {
        events.observe { if (it == DesktopLifecycleEvent.Background) stop() }
        exitTasks.register("cloud-sync") { closeSync(this) }
        startup = scope.launch {
            try {
                awaitReady()
                if (!stopped) triggers.onForeground()
                if (stopped) triggers.stop() // an exit that raced the start must not leave the timer running
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.e(TAG, "Sync start failed", e)
            }
        }
    }

    private fun stop() {
        stopped = true
        // Cancels only the start-up wait and the timer: a running pass is its own job and finishes (or is waited for on close).
        startup.cancel()
        triggers.stop()
    }

    internal suspend fun closeSync(task: ExitTaskScope) {
        stop()
        if (!databasesReady()) return
        val finished = withTimeoutOrNull(closeWaitMs) {
            // A pass that is running is only waited for: never cancelled, and no second pass starts behind it.
            val pass = current
            if (pass != null && !pass.job.isCompleted) { // also a pass that is still Starting or being cancelled
                task.beginVisibleWork()
                if (!joinUnlessItAsks(pass.job)) {
                    if (pass.ran) {
                        val ext = externalPass()?.takeUnless { it.isCompleted }
                        // An external pass that asks and is cancelled did not push what changed after the own pass: the
                        // close pass is still owed then.
                        if (ext == null || !joinUnlessItAsks(ext)) return@withTimeoutOrNull true
                        runClosePass(task::beginVisibleWork)
                        return@withTimeoutOrNull true
                    }
                    // It saw the stop before it began: it did nothing, so the close pass is still owed.
                }
            }
            // A pass started outside the driver (Settings' "Sync now"), also one queued behind a pass cancelled above
            // that asks in its turn.
            externalPass()?.takeUnless { it.isCompleted }?.let {
                task.beginVisibleWork()
                joinUnlessItAsks(it)
            }
            runClosePass(task::beginVisibleWork)
            true
        }
        if (finished == null) {
            Log.w(TAG, "Cloud sync did not finish within $closeWaitMs ms; leaving it to the next start")
            // A close pass that has not even started when the wait ends is dropped; one that is running is left alone.
            if (!closeBegan.get()) closeJob?.cancel()
        }
    }

    /**
     * Waits for [job] (a sync pass) to end; when a pass starts waiting on a question first (also one that opens while
     * this waits), cancels the pass that asks (whoever started it: [cancelPassAwaitingAnswer]) and [job] with it (a pass
     * queued behind the asking one is not wanted at close either), then waits for [job] to let go. A cancellation, not
     * the dialog's Cancel: nothing is decided or turned off, the next start asks again. Returns true when it cancelled.
     */
    private suspend fun joinUnlessItAsks(job: Job): Boolean {
        if (job.isCompleted) return false
        val asks = coroutineScope {
            // A flow that ends without asking (none given) never answers: only the pass's end then counts.
            val asks = async { if (passAwaitsAnswer.firstOrNull { it } == true) true else awaitCancellation() }
            val ends = async { job.join(); false }
            select { asks.onAwait { it }; ends.onAwait { it } }.also { asks.cancel(); ends.cancel() }
        }
        if (!asks) return false
        if (!cancelPassAwaitingAnswer()) { // answered in between: the pass runs on, it is only waited for
            job.join()
            return false
        }
        Log.i(TAG, "Closing while a sync question waits for an answer: cancelled that pass, then pushing")
        job.cancel()
        job.join()
        return true
    }

    /**
     * The on-close pass in its own job under [passLock]. A pass that is exiting on the stop may still hold the lock for a
     * moment: retry the lock (3 tries over 2 s) instead of dropping the final push. A holder that really ran a pass is
     * only waited for.
     */
    private suspend fun runClosePass(onVisibleWork: () -> Unit) {
        var attempt = 1
        while (!passLock.tryLock()) {
            val pass = current
            val joined = pass != null && !pass.job.isCompleted
            if (joined) pass!!.job.join()
            if (pass?.ran == true) return // it did the sync work; nothing more is owed
            if (attempt++ >= CLOSE_LOCK_TRIES) {
                Log.w(TAG, "Close pass could not get the sync lock; leaving the push to the next start")
                return
            }
            if (!joined) delay(CLOSE_LOCK_RETRY_MS) // after a join the holder is gone: try the lock at once
        }
        val close = scope.launch(start = CoroutineStart.LAZY) {
            closeBegan.set(true)
            try {
                closePass(onVisibleWork)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "Close pass failed: ${e.message}", e)
            }
        }
        closeJob = close
        close.invokeOnCompletion { passLock.unlock() }
        close.start()
        close.join()
    }

    companion object {
        const val DEFAULT_CLOSE_WAIT_MS = 30_000L
        private const val CLOSE_LOCK_TRIES = 3
        private const val CLOSE_LOCK_RETRY_MS = 1_000L
        private const val TAG = "DesktopSyncDriver"
    }
}
