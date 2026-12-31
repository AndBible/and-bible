package net.bible.sharedcore.bibleview

import kotlin.concurrent.Volatile
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** What [BibleViewJsChannel] needs from the platform WebView. [evaluate] is called on the main thread. */
interface JsHost {
    val isMainThread: Boolean
    val isAttached: Boolean
    val mainDispatcher: CoroutineDispatcher
    fun post(block: () -> Unit)
    fun evaluate(js: String, callback: ((String) -> Unit)?)
}

/**
 * The native-to-JS timing that used to live in BibleView: calls are dropped while loading, queued
 * in order when off-main or detached, and otherwise evaluated immediately.
 *
 * Blocks run on the main thread, one after another, and never under the channel's lock: a block may wait for a lock
 * whose holder calls the channel (the lock of `Books`, #4404). So no call into the channel waits for a running block.
 *
 * The order ([runOnMain]):
 * - On the main thread with nothing queued a call runs at once, also from inside a running block. With calls queued,
 *   it goes behind them.
 * - Calls from other threads are queued in order. One made while the main thread runs blocks comes after all of that
 *   run, the calls its blocks make included, and gets a flush of its own.
 * - Calls made while detached are queued without a flush; the owner calls [flush] on attach.
 * - A block's exception reaches whoever ran it ([runOnMain] or [flush]). The calls behind it stay queued in order and,
 *   when attached, get a new flush.
 */
class BibleViewJsChannel(private val host: JsHost, private val log: (String) -> Unit) {
    @Volatile
    var loading: Boolean = true
        private set

    private val lock = SynchronizedObject()
    /** The calls to run, oldest first. Like the two below, only touched under [lock]. */
    private val queue = ArrayDeque<() -> Unit>()

    /**
     * Calls that other threads made during the current run. Kept apart from [queue], so that a call from inside a
     * running block still finds it empty and runs at once, as code that continues after the call expects.
     */
    private val arrivals = ArrayDeque<() -> Unit>()

    /** How many [runOnMain] and [flush] calls are running blocks now, one inside another; all on the main thread. */
    private var runs = 0

    /** Queues or runs [call]; false when dropped because the page is still loading. */
    fun execute(call: JsCall, onFailure: ((Exception) -> Unit)? = null): Boolean {
        if (loading) {
            log("HTML not yet ready, js execution is doomed to fail. ${call.js}")
            return false
        }
        runOnMain {
            try {
                executeNow(call)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (onFailure == null) throw e
                onFailure(e)
            }
        }
        return true
    }

    /** Evaluates [call] now, gated by [loading], bypassing the queue. */
    fun executeNow(call: JsCall, callback: ((String) -> Unit)? = null) {
        if (loading) {
            log("HTML not yet ready, js execution is doomed to fail. ${call.js}")
            return
        }
        host.evaluate("${call.js};", callback)
    }

    /** Runs [block] now or queues it, in the order that the class describes. Any thread. */
    fun runOnMain(block: () -> Unit) {
        if (!host.isMainThread) return enqueueFromOtherThread(block)
        val attached = host.isAttached
        val runNow = synchronized(lock) {
            (attached && queue.isEmpty()).also { if (it) runs++ else queue.addLast(block) }
        }
        if (runNow) {
            try { block() } finally { endRun() }
        }
    }

    private fun enqueueFromOtherThread(block: () -> Unit) {
        val first = synchronized(lock) {
            if (runs > 0) {
                arrivals.addLast(block) // endRun() takes care of the flush
                false
            } else {
                queue.addLast(block)
                queue.size == 1
            }
        }
        if (first) postFlush()
    }

    /** Runs the queued calls. Main thread; the owner calls it when the view is attached. */
    fun flush() {
        synchronized(lock) { runs++ }
        try {
            while (true) {
                val next = synchronized(lock) { queue.removeFirstOrNull() } ?: break
                next()
            }
        } finally {
            endRun()
        }
    }

    /** What is left after the outermost run (calls from other threads, calls behind one that threw) gets a new flush. */
    private fun endRun() {
        val callsLeft = synchronized(lock) {
            if (--runs > 0) return@synchronized false
            queue.addAll(arrivals)
            arrivals.clear()
            queue.isNotEmpty()
        }
        if (callsLeft) postFlush()
    }

    /**
     * To be called after the queue was changed: a view that is still detached here is attached later, and the flush
     * of that attach then sees the change.
     */
    private fun postFlush() {
        if (host.isAttached) host.post { flush() }
    }

    /** Called inside [runOnMain] when the page reports readiness. */
    fun markClientReady() {
        loading = false
    }

    /**
     * The page is starting again (iOS: WebKit killed the WebContent process and the page reloads): calls are dropped
     * again until the new page reports ready ([markClientReady]), instead of being evaluated in a page that has no
     * bridge yet. Main thread.
     */
    fun markPageRestarting() {
        loading = true
    }

    /** Evaluates [js] on the main thread and returns its result; not gated (selection queries). */
    suspend fun evaluate(js: String): String {
        val result = CompletableDeferred<String>()
        withContext(host.mainDispatcher) { host.evaluate(js) { result.complete(it) } }
        return result.await()
    }
}
