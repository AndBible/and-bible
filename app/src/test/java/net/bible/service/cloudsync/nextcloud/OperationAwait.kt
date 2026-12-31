package net.bible.service.cloudsync.nextcloud

import android.os.Looper
import kotlinx.coroutines.runBlocking
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Default wall-clock budget of [awaitOperation]. The loop returns the moment the worker is done, so a generous
 * value costs nothing on success and only delays a true hang's failure. 10 s was too tight for cold class loading on
 * a host at load ~80. An operation that passes 60 s is not slow but stuck: find out why, do not raise this.
 */
internal const val DEFAULT_OPERATION_TIMEOUT_MILLIS = 60_000L

/** Budget for the worker thread to exit after the operation ended or timed out; also scaled for a loaded host. */
internal const val DEFAULT_OPERATION_CLEANUP_MILLIS = 10_000L

/**
 * Drains callbacks until the owned worker finishes, but cannot cancel library-owned work.
 *
 * Refuses Robolectric's LEGACY looper mode. Its message queue shadow removes messages without updating the tail
 * pointer (`mLast`) of SDK 35's `MessageQueue`, so posts made by several threads at once can be appended to a message
 * that is no longer queued and vanish. The Nextcloud library reports each result with such a post: 5 of 920
 * listings with 96 downloads never ended (2026-12-24 batch gate).
 */
internal fun <T> awaitOperation(
    timeoutMillis: Long = DEFAULT_OPERATION_TIMEOUT_MILLIS,
    cleanupMillis: Long = DEFAULT_OPERATION_CLEANUP_MILLIS,
    block: suspend () -> T,
): T {
    check(ShadowLooper.looperMode() == LooperMode.Mode.PAUSED) { "awaitOperation needs LooperMode PAUSED: LEGACY loses concurrent posts" }
    val executor = Executors.newSingleThreadExecutor { task -> Thread(task, "test-operation").apply { isDaemon = true } }
    val operation = executor.submit<T> { runBlocking { block() } }
    executor.shutdown()
    var failure: Throwable? = null
    try {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        while (!operation.isDone && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            try { operation.get(10, TimeUnit.MILLISECONDS) } catch (_: TimeoutException) { }
        }
        if (!operation.isDone) throw TimeoutException("Operation timed out")
        return operation.get()
    } catch (e: ExecutionException) {
        failure = e.cause ?: e
        throw failure
    } catch (e: Throwable) {
        failure = e
        throw e
    } finally {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(cleanupMillis)
        while (!executor.isTerminated && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            executor.awaitTermination(10, TimeUnit.MILLISECONDS)
        }
        if (!executor.isTerminated) {
            executor.shutdownNow()
            val cleanupFailure = IllegalStateException("Operation worker did not terminate during cleanup", failure)
            throw cleanupFailure
        }
    }
}
