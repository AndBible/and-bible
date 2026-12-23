package net.bible.service.common

import net.bible.android.database.progress.GlobalReadingProgressSettings
import net.bible.android.database.progress.GlobalReadingProgressSettingsDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import net.bible.sharedcore.event.EventSource
import net.bible.sharedcore.event.Events
import net.bible.sharedcore.log.Log
import net.bible.sharedcore.platform.OrderedLauncher

/**
 * Snapshot of the global reading progress settings row (the singleton row in the syncable progress database) (L1a snapshot pattern). [load] reads the row once at app
 * start; [current] is then a plain field read, and [set] updates the snapshot synchronously and writes the row
 * through [launcher] in submission order (a must-complete write, so it does not belong to any screen scope).
 *
 * The row can change below the store: cloud sync writes the table directly and an in-app restore swaps the
 * database. So the snapshot reloads on [replacements] (restore), [syncReplacements] (sync refresh) and on table
 * [invalidations]. Reloads run on the same ordered key as the writes, so they see every earlier write, and a
 * reload never overwrites the snapshot while a local write is still pending. A write queued before a restore is
 * dropped: it must not land in the restored database.
 *
 * Before [load] [current] is the factory default, which is also what an absent row means; such reads are logged once.
 */
class ReadingProgressSettingsStore(
    private val launcher: OrderedLauncher,
    private val dao: () -> GlobalReadingProgressSettingsDao,
    private val replacements: Events<Unit> = EventSource(),
    private val syncReplacements: Events<Unit> = EventSource(),
    private val appScope: kotlinx.coroutines.CoroutineScope? = null,
    private val invalidations: (() -> kotlinx.coroutines.flow.Flow<Unit>)? = null,
) {
    private val lock = SynchronizedObject()
    @kotlin.concurrent.Volatile private var snapshot: GlobalReadingProgressSettings? = null
    @kotlin.concurrent.Volatile private var loaded = false
    @kotlin.concurrent.Volatile private var warned = false
    private var pendingWrites = 0
    private val preLoad = mutableListOf<(GlobalReadingProgressSettings) -> GlobalReadingProgressSettings>()
    private var replacementEpoch = 0L
    private var observing = false
    private val generation = kotlinx.coroutines.flow.MutableStateFlow(0L)

    /**
     * Reads the row once. Writes made before this ran ([set], [update]) are held as transforms and applied here to the
     * real row, so a one-field setter on a not-yet-loaded store cannot persist defaults over the other fields.
     * Idempotent: later calls only make sure observation is running.
     */
    suspend fun load() {
        val row = dao().get()
        synchronized(lock) { // L1-common-ok: atomicfu lock
            if (!loaded) {
                loaded = true
                if (preLoad.isNotEmpty()) {
                    val stored = row ?: GlobalReadingProgressSettings()
                    val applied = preLoad.fold(stored) { acc, t -> t(acc) }
                    preLoad.clear()
                    commit(applied, persist = applied != stored)
                } else snapshot = row
            }
        }
        startObserving()
    }

    private fun startObserving() {
        synchronized(lock) { if (observing) return; observing = true } // L1-common-ok: atomicfu lock
        val restoreSubscription = replacements.subscribe {
            synchronized(lock) { replacementEpoch++ } // L1-common-ok: atomicfu lock
            generation.value++
            reload()
        }
        val syncSubscription = syncReplacements.subscribe {
            generation.value++
            reload()
        }
        val scope = appScope
        val flow = invalidations
        if (scope == null || flow == null) return
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            // The flow belongs to the database that was current when it was created, so each replacement
            // re-creates it (as AiSettingsStore does); collectLatest drops the one on the closed database.
            generation.collectLatest {
                try {
                    flow().collect { reload() }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A closed pre-restore database can fail here; the next replacement signal re-arms.
                    Log.e(TAG, "Observation ended; awaiting database replacement", e)
                }
            }
        }
        job.invokeOnCompletion { restoreSubscription.cancel(); syncSubscription.cancel() }
    }

    private fun reload(): Job = launcher.launch(KEY) {
        val row = dao().get() ?: GlobalReadingProgressSettings()
        synchronized(lock) { if (pendingWrites == 0) snapshot = row } // L1-common-ok: atomicfu lock
    }

    /** Reloads the snapshot and waits for it: a reader told about a synced row must not see the old one (#4356). */
    suspend fun reloadAndAwait() = reload().join()

    /** The snapshot; [GlobalReadingProgressSettings] is an immutable data class, so no defensive copy is needed. */
    val current: GlobalReadingProgressSettings
        get() {
            if (!loaded && !warned) {
                warned = true
                Log.w(TAG, "Reading progress settings read before load(); using the default")
            }
            return snapshot ?: GlobalReadingProgressSettings()
        }

    fun set(value: GlobalReadingProgressSettings) = update { value }

    /**
     * Applies [transform] to the snapshot and persists the result in submission order. Before [load] the transform is
     * queued and applied to the stored row by [load]; the snapshot meanwhile shows it applied to the defaults.
     *
     * A transform that changes nothing writes nothing: the row's trigger would log the write as this device's newest
     * edit of the whole row, and it would overwrite what another device changed (#4356).
     */
    fun update(transform: GlobalReadingProgressSettings.() -> GlobalReadingProgressSettings) {
        synchronized(lock) { // L1-common-ok: atomicfu lock
            if (!loaded) preLoad.add(transform)
            val before = snapshot ?: GlobalReadingProgressSettings()
            val after = before.transform()
            commit(after, persist = loaded && after != before)
        }
    }

    /** Publishes [copy] as the snapshot and, when [persist], queues its write. Caller holds [lock]. */
    private fun commit(copy: GlobalReadingProgressSettings, persist: Boolean = true) {
        snapshot = copy
        if (!persist) return
        pendingWrites++
        val epoch = replacementEpoch
        launcher.launch(KEY) {
            try {
                if (synchronized(lock) { epoch == replacementEpoch }) dao().set(copy) // L1-common-ok: atomicfu lock
            } finally {
                synchronized(lock) { pendingWrites-- } // L1-common-ok: atomicfu lock
            }
        }
    }

    companion object {
        const val KEY = "reading-progress-settings"
        private const val TAG = "ReadingProgressStore"
    }
}
