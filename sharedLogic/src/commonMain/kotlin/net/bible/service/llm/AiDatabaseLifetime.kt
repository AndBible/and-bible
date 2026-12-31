package net.bible.service.llm

import androidx.annotation.VisibleForTesting
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Owns store operations and observer queries across close/copy/reopen of the AI database. */
class AiDatabaseLifetime {
    private val admission = Mutex()
    private val observers = mutableSetOf<Job>()
    private val owned = mutableSetOf<Job>()
    private val ownedLock = SynchronizedObject()
    private val generation = MutableStateFlow(0L)
    private var active: Replacement? = null

    /** Cannot be constructed by callers or reused after the replacement finishes. */
    class Replacement internal constructor(internal val owner: AiDatabaseLifetime)

    @VisibleForTesting
    fun requireOwner(token: Replacement) {
        check(token.owner === this && active === token) { "Inactive AI database replacement token" }
    }

    /**
     * Owns a fire-and-forget [job] that reads databases outside [use] (the startup snapshot loads of
     * the app bootstrap `initializeApp`): every [replace] cancels and joins it before its block can close anything.
     * Room 3 closes connections under an in-flight statement step, which is a native crash, not an exception.
     * Register a job before it starts (launch it LAZY); a job registered while a replace runs is not waited for.
     */
    fun ownUntilReplace(job: Job) {
        synchronized(ownedLock) { owned.add(job) } // L1-common-ok: atomicfu lock
        job.invokeOnCompletion { synchronized(ownedLock) { owned.remove(job) } } // L1-common-ok: atomicfu lock
    }

    /** How many owned jobs are still registered (those that completed deregister themselves). */
    @VisibleForTesting
    fun ownedCountForTest(): Int = synchronized(ownedLock) { owned.size } // L1-common-ok: atomicfu lock

    /** How many replacements have ended; a snapshot read under an older count may be of a replaced database. */
    internal val replacementCount: Long get() = generation.value

    /**
     * Runs [block] while no replacement does. Resolve the DAO inside this block, never before admission.
     *
     * **Not reentrant**: a block that asks for the admission again waits for itself for ever. So the block holds DAO
     * calls and nothing that takes the admission or waits for a job that does:
     * - every public function of the AI services (`PromptServiceImpl`, `AiSettingsServiceImpl`, `LlmModelServiceImpl`,
     *   `LlmProviderServiceImpl`, `RawLogServiceImpl`), their `refresh()` included: each takes it itself, and a mutation
     *   gives it back before it refreshes;
     * - [AiSettings.ensureLoaded] and [AiSettings.awaitWrites]: the store's reads and its queued writes take it. Reading
     *   a setting and assigning one (it only queues the write) are fine;
     * - [replace] without the active token, `ReadingAppInit`'s cipher-key read, `useOffCaller` readers (widgets, speak).
     *
     * `PromptRepository`, `LlmCostTracker` and `LlmPricing` never take it, so they may be called inside.
     * No network call and no wait for the user inside either (the [net.bible.sharedcore.platform.secrets.SecretStore] of
     * a desktop can ask for the keyring's password): every replacement and every other user waits for the block.
     * Lock order: a caller's own mutex first, then the admission, then the settings store's mutex.
     */
    suspend fun <T> use(block: suspend () -> T): T = admission.withLock { block() }

    /**
     * [use] for a caller that may be on Main, such as a tap: neither [block] nor the release needs the caller's thread.
     * Main can block for this same admission (`ReadingAppInit.hasStoredCipherKeyAtEdge`), so a holder that has to
     * resume there hangs the app. The dispatcher change must enclose the admission: inside it, `withContext` would
     * still return to the caller's thread before the release.
     */
    suspend fun <T> useOffCaller(block: suspend () -> T): T = withContext(Dispatchers.Default) { use(block) }

    /** Owns invalidation observation; data queries inside the block must separately use admission. */
    suspend fun observe(block: suspend () -> Unit): Unit = coroutineScope {
        generation.collectLatest {
            val child = admission.withLock { launch { block() }.also { observers.add(it) } }
            try { child.join() }
            finally {
                withContext(NonCancellable) {
                    child.cancelAndJoin()
                    admission.withLock { observers.remove(child) }
                }
            }
        }
    }

    suspend fun <T> replace(block: suspend (Replacement) -> T): T = admission.withLock {
        val token = Replacement(this)
        active = token
        try {
            // No store mutex is held here. Cancellation joins even a non-cancellable native step.
            withContext(NonCancellable) {
                // An owned job may itself be waiting for admission; cancelling (not just joining) releases it.
                synchronized(ownedLock) { owned.toList() }.forEach { it.cancelAndJoin() } // L1-common-ok: atomicfu lock
                observers.toList().forEach { it.cancelAndJoin() }
            }
            block(token)
        } finally {
            active = null
            generation.value++
        }
    }

    @VisibleForTesting
    suspend fun <T> replace(token: Replacement, block: suspend (Replacement) -> T): T {
        requireOwner(token)
        return block(token)
    }
}
