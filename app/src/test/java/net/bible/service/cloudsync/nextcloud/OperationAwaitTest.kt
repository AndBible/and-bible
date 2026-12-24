package net.bible.service.cloudsync.nextcloud

import android.os.Handler
import android.os.Looper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.LooperMode
import java.io.IOException
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

@RunWith(RobolectricTestRunner::class)
class OperationAwaitTest {
    @Test fun returnsResult() {
        assertEquals(42, awaitOperation { 42 })
    }

    @Test fun unwrapsOriginalException() {
        val failure = IOException("expected")
        assertSame(failure, assertThrows(IOException::class.java) { awaitOperation<Unit> { throw failure } })
    }

    @Test fun timeoutDrainsLateCallbackBeforeReturning() {
        val completed = AtomicBoolean(false)
        assertThrows(TimeoutException::class.java) {
            awaitOperation(timeoutMillis = 50, cleanupMillis = 2000) {
                suspendCoroutine<Unit> { continuation ->
                    Thread {
                        Thread.sleep(150)
                        Handler(Looper.getMainLooper()).post {
                            completed.set(true)
                            continuation.resume(Unit)
                        }
                    }.start()
                }
            }
        }
        assertTrue(completed.get())
    }

    @Test fun cleanupExhaustionIsReported() {
        val continuation = java.util.concurrent.atomic.AtomicReference<kotlin.coroutines.Continuation<Unit>>()
        try {
            val failure = assertThrows(IllegalStateException::class.java) {
                awaitOperation(timeoutMillis = 50, cleanupMillis = 100) {
                    suspendCoroutine<Unit> { continuation.set(it) }
                }
            }
            assertTrue(failure.message!!.contains("did not terminate"))
        } finally {
            continuation.get()?.resume(Unit)
        }
    }

    /**
     * The Nextcloud library reports each result with a `Handler.post` from its own thread, several at a time. In
     * Robolectric's LEGACY looper mode on SDK 35 about 1 % of such posts vanished, so an operation never resumed.
     */
    @Test fun concurrentPostsToTheMainLooperAreAllDelivered() {
        val rounds = 1_000
        val delivered = AtomicInteger()
        repeat(rounds) {
            val start = CyclicBarrier(3)
            val threads = List(3) {
                Thread {
                    start.await()
                    Handler(Looper.getMainLooper()).post { delivered.incrementAndGet() }
                }.apply { start() }
            }
            while (threads.any { it.isAlive }) shadowOf(Looper.getMainLooper()).idle()
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertEquals(rounds * 3, delivered.get())
    }

    @Suppress("DEPRECATION")
    @LooperMode(LooperMode.Mode.LEGACY)
    @Test fun legacyLooperModeIsRefused() {
        val failure = assertThrows(IllegalStateException::class.java) { awaitOperation { 42 } }
        assertTrue(failure.message!!.contains("LooperMode PAUSED"))
    }

    /** Guards the load margin: the old 10 s / 2 s budgets failed a loopback-HTTP test on a host at load ~80. */
    @Test fun defaultBudgetsLeaveHeadroomForLoadedHosts() {
        assertTrue(DEFAULT_OPERATION_TIMEOUT_MILLIS >= 60_000)
        assertTrue(DEFAULT_OPERATION_CLEANUP_MILLIS >= 10_000)
    }
}
