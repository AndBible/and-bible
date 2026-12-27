package net.bible.sharedcore.bibleview

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [BibleViewJsChannel] with a real main thread and real callers on other threads (#4404). */
class BibleViewJsChannelConcurrencyTest {
    @Volatile private var mainThread: Thread? = null
    @Volatile private var attached = true
    private val posts = AtomicInteger()

    // Daemon threads: a deadlocked one must fail its test, not keep the test JVM alive.
    private val main: ExecutorService = Executors.newSingleThreadExecutor { task ->
        thread(start = false, isDaemon = true, name = "test-main") { task.run() }.also { mainThread = it }
    }
    private val host = object : JsHost {
        override val isMainThread get() = Thread.currentThread() === mainThread
        override val isAttached get() = attached
        override val mainDispatcher: CoroutineDispatcher = main.asCoroutineDispatcher()
        override fun post(block: () -> Unit) { posts.incrementAndGet(); main.execute(block) }
        override fun evaluate(js: String, callback: ((String) -> Unit)?) = Unit
    }
    private val channel = BibleViewJsChannel(host) {}

    /** A call of [fromOtherThread] did not return while the main thread ran a block. */
    @Volatile private var otherThreadBlocked = false

    @AfterTest fun stopMain() {
        main.shutdownNow()
        assertFalse(otherThreadBlocked, "Another thread had to wait for the running block")
    }

    private fun CountDownLatch.awaitOrFail(what: String) = assertTrue(await(TIMEOUT_S, TimeUnit.SECONDS), what)

    /** Returns when everything posted to the main thread so far has run. */
    private fun drainMain() = CountDownLatch(1).let { done ->
        main.execute { done.countDown() }
        done.awaitOrFail("The main thread is stuck")
    }

    /**
     * The reported freeze: a block on the main thread needs the lock of `Books`, while the thread that holds it (an
     * install telling its listeners) calls the channel.
     */
    private fun assertNoDeadlock(startBlockOnMain: (block: () -> Unit) -> Unit) {
        val books = ReentrantLock()
        val blockRuns = CountDownLatch(1)
        val booksHeld = CountDownLatch(1)
        val blockDone = CountDownLatch(1)
        val callReturned = CountDownLatch(1)
        val callRan = CountDownLatch(1)
        thread(isDaemon = true, name = "test-install") {
            books.withLock {
                booksHeld.countDown()
                blockRuns.await()
                channel.runOnMain { callRan.countDown() }
                callReturned.countDown()
            }
        }
        booksHeld.awaitOrFail("The install thread did not start")
        startBlockOnMain {
            blockRuns.countDown()
            books.withLock { }
            blockDone.countDown()
        }
        callReturned.awaitOrFail("Deadlock: the install thread waits for the channel, which main holds")
        blockDone.awaitOrFail("Deadlock: main waits for the lock of Books")
        callRan.awaitOrFail("The call made during the block never ran")
    }

    @Test fun flushedBlockMayWaitForALockWhoseHolderCallsTheChannel() = assertNoDeadlock { block ->
        attached = false
        channel.runOnMain(block)
        attached = true
        main.execute { channel.flush() }
    }

    @Test fun immediateBlockMayWaitForALockWhoseHolderCallsTheChannel() = assertNoDeadlock { block ->
        main.execute { channel.runOnMain(block) }
    }

    /** Runs [call] on another thread and waits until it returned. */
    private fun fromOtherThread(call: () -> Unit) {
        val worker = thread(isDaemon = true) { call() }
        worker.join(TimeUnit.SECONDS.toMillis(TIMEOUT_S))
        if (worker.isAlive) otherThreadBlocked = true
    }

    @Test fun callFromAnotherThreadDuringABlockRunsAfterTheBlockAndItsNestedCalls() {
        val order = mutableListOf<String>() // main thread only
        main.execute {
            channel.runOnMain {
                order += "start"
                fromOtherThread { channel.runOnMain { order += "other" } }
                channel.runOnMain { order += "nested" }
                order += "end"
            }
            order += "after the block"
        }
        drainMain()
        drainMain()
        assertEquals(listOf("start", "nested", "end", "after the block", "other"), order)
    }

    @Test fun callFromAnotherThreadDuringAFlushRunsAfterTheCallsQueuedBeforeIt() {
        val order = mutableListOf<String>() // main thread only
        attached = false
        channel.runOnMain {
            order += "a"
            fromOtherThread { channel.runOnMain { order += "other" } }
            channel.runOnMain { order += "from a" }
        }
        channel.runOnMain { order += "b" }
        attached = true
        main.execute { channel.flush() }
        drainMain()
        drainMain()
        assertEquals(listOf("a", "b", "from a", "other"), order)
    }

    @Test fun callFromAnotherThreadDuringAThrowingBlockStillRuns() {
        val ran = CountDownLatch(1)
        main.execute {
            try {
                channel.runOnMain {
                    fromOtherThread { channel.runOnMain { ran.countDown() } }
                    error("boom")
                }
            } catch (_: IllegalStateException) {
            }
        }
        ran.awaitOrFail("The call was stranded by the throwing block")
    }

    @Test fun throwingFlushedBlockKeepsTheQueuedCallsBeforeThoseOfAnotherThread() {
        val order = mutableListOf<String>() // main thread only
        attached = false
        channel.runOnMain {
            fromOtherThread { channel.runOnMain { order += "other" } }
            error("boom")
        }
        channel.runOnMain { order += "queued" }
        attached = true
        main.execute { try { channel.flush() } catch (_: IllegalStateException) { order += "thrown" } }
        drainMain()
        drainMain()
        assertEquals(listOf("thrown", "queued", "other"), order)
        assertEquals(1, posts.get())
    }

    @Test fun callFromAnotherThreadDuringABlockWaitsForTheAttachFlushWhenDetached() {
        val order = mutableListOf<String>() // main thread only
        main.execute {
            channel.runOnMain {
                attached = false
                fromOtherThread { channel.runOnMain { order += "other" } }
            }
        }
        drainMain()
        drainMain()
        assertEquals(emptyList(), order)
        assertEquals(0, posts.get())
        attached = true
        main.execute { channel.flush() }
        drainMain()
        assertEquals(listOf("other"), order)
    }

    /**
     * Producers, main-thread calls, nested calls and detach/attach cycles at once: every call runs exactly once, on the
     * main thread and in the order its thread made it, without any call from the test to rescue a stranded one.
     */
    @Test fun noCallIsLostStrandedOrReorderedUnderStress() {
        val producers = 4
        val calls = 5_000
        val last = IntArray(producers + 1) { -1 } // main thread only, as is failure
        var failure: String? = null
        val allRan = CountDownLatch((producers + 1) * calls)
        fun ran(producer: Int, call: Int) {
            if (!host.isMainThread) failure = failure ?: "call $call of $producer ran off the main thread"
            if (last[producer] != call - 1) failure = failure ?: "call $call of $producer ran after ${last[producer]}"
            last[producer] = call
            allRan.countDown()
        }
        val start = CyclicBarrier(producers + 1)
        repeat(producers) { producer ->
            thread(isDaemon = true) {
                start.await()
                repeat(calls) { call ->
                    channel.runOnMain { ran(producer, call) }
                    if (call % 16 == 0) Thread.yield() // lets the queue run empty, where a call could be stranded
                }
            }
        }
        start.await()
        repeat(calls) { call ->
            main.execute {
                when {
                    call % 50 == 10 -> attached = false
                    call % 50 == 15 -> { attached = true; channel.flush() } // as the platform does on attach
                }
                channel.runOnMain { channel.runOnMain { ran(producers, call) } }
            }
        }
        allRan.awaitOrFail("${allRan.count} calls never ran")
        drainMain()
        assertNull(failure)
    }

    private companion object {
        const val TIMEOUT_S = 10L
    }
}
