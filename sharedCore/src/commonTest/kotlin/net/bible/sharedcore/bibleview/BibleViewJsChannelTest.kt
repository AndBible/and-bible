package net.bible.sharedcore.bibleview

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private class ControlledDispatcher : CoroutineDispatcher() {
    private val tasks = mutableListOf<Runnable>()
    override fun dispatch(context: CoroutineContext, block: Runnable) { tasks += block }
    fun runAll() { val pending = tasks.toList(); tasks.clear(); pending.forEach { it.run() } }
}

private class FakeHost : JsHost {
    override var isMainThread = true
    override var isAttached = true
    override lateinit var mainDispatcher: CoroutineDispatcher
    val posted = mutableListOf<() -> Unit>()
    val evaluated = mutableListOf<String>()
    var result = "\"r\""
    var onEvaluate: ((String) -> Unit)? = null
    override fun post(block: () -> Unit) { posted += block }
    override fun evaluate(js: String, callback: ((String) -> Unit)?) {
        evaluated += js
        if (callback != null) onEvaluate = callback
    }
    fun runPosted() { val p = posted.toList(); posted.clear(); p.forEach { it() } }
}

class BibleViewJsChannelTest {
    private val host = FakeHost()
    private val logged = mutableListOf<String>()
    private val channel = BibleViewJsChannel(host) { logged += it }
    private fun ready() = channel.runOnMain { channel.markClientReady() }

    @Test fun dropsWhileLoading() {
        assertTrue(channel.loading)
        assertFalse(channel.execute(JsCall("a")))
        channel.executeNow(JsCall("b"))
        assertTrue(host.evaluated.isEmpty())
        assertTrue(logged.any { "not yet ready" in it })
    }

    @Test fun restartingPageDropsCallsUntilItIsReadyAgain() {
        ready()
        channel.markPageRestarting()
        assertTrue(channel.loading)
        assertFalse(channel.execute(JsCall("lost")))
        assertTrue(host.evaluated.isEmpty())
        ready()
        assertTrue(channel.execute(JsCall("a")))
        assertEquals(listOf("a;"), host.evaluated)
    }

    @Test fun runsImmediatelyOnMainWhenAttachedAndQueueEmpty() {
        ready()
        assertTrue(channel.execute(JsCall("a")))
        assertEquals(listOf("a;"), host.evaluated)
        assertTrue(host.posted.isEmpty())
    }

    @Test fun offMainCallsQueueAndOnePostFlushesThemInOrder() {
        ready()
        host.isMainThread = false
        channel.execute(JsCall("a"))
        channel.execute(JsCall("b"))
        assertTrue(host.evaluated.isEmpty())
        assertEquals(1, host.posted.size)
        host.runPosted()
        assertEquals(listOf("a;", "b;"), host.evaluated)
    }

    @Test fun mainThreadCallWaitsBehindQueuedTasks() {
        ready()
        host.isMainThread = false
        channel.execute(JsCall("a"))
        host.isMainThread = true
        channel.execute(JsCall("b"))
        assertTrue(host.evaluated.isEmpty())
        host.runPosted()
        assertEquals(listOf("a;", "b;"), host.evaluated)
    }

    @Test fun detachedQueuesWithoutPostingAndFlushesOnAttach() {
        ready()
        host.isAttached = false
        channel.execute(JsCall("a"))
        assertTrue(host.posted.isEmpty())
        assertTrue(host.evaluated.isEmpty())
        host.isAttached = true
        channel.flush()
        assertEquals(listOf("a;"), host.evaluated)
    }

    @Test fun readinessQueuedBeforeAttachRunsOnFlush() {
        host.isAttached = false
        ready()
        assertTrue(channel.loading)
        host.isAttached = true
        channel.flush()
        assertFalse(channel.loading)
    }

    @Test fun executeNowIsGatedButNotQueued() {
        ready()
        host.isMainThread = false
        channel.executeNow(JsCall("x")) { }
        assertEquals(listOf("x;"), host.evaluated)
    }

    @Test fun callFromInsideARunningBlockRunsAtOnce() {
        val order = mutableListOf<String>()
        channel.runOnMain {
            order += "outer start"
            channel.runOnMain { order += "inner" }
            order += "outer end"
        }
        assertEquals(listOf("outer start", "inner", "outer end"), order)
        assertTrue(host.posted.isEmpty())
    }

    @Test fun callFromInsideAFlushedBlockWaitsForTheCallsQueuedBeforeIt() {
        val order = mutableListOf<String>()
        host.isMainThread = false
        channel.runOnMain { order += "a"; channel.runOnMain { order += "from a" } }
        channel.runOnMain { order += "b"; channel.runOnMain { order += "from b" } }
        host.isMainThread = true
        host.runPosted()
        assertEquals(listOf("a", "b", "from a", "from b"), order)
        assertTrue(host.posted.isEmpty())
    }

    @Test fun lastFlushedBlockRunsItsNestedCallAtOnce() {
        val order = mutableListOf<String>()
        host.isMainThread = false
        channel.runOnMain { order += "start"; channel.runOnMain { order += "inner" }; order += "end" }
        host.isMainThread = true
        host.runPosted()
        assertEquals(listOf("start", "inner", "end"), order)
    }

    @Test fun flushInsideABlockRunsTheRestInline() {
        val order = mutableListOf<String>()
        host.isMainThread = false
        channel.runOnMain { order += "a start"; channel.flush(); order += "a end" }
        channel.runOnMain { order += "b" }
        host.isMainThread = true
        host.runPosted()
        assertEquals(listOf("a start", "b", "a end"), order)
        assertTrue(host.posted.isEmpty())
    }

    @Test fun throwingImmediateBlockReachesTheCallerAndLeavesTheChannelUsable() {
        assertFailsWith<IllegalStateException> { channel.runOnMain { error("boom") } }
        val order = mutableListOf<String>()
        channel.runOnMain { order += "main" }
        host.isMainThread = false
        channel.runOnMain { order += "queued" }
        host.isMainThread = true
        host.runPosted()
        assertEquals(listOf("main", "queued"), order)
    }

    @Test fun throwingFlushedBlockLeavesTheRestInOrderWithAFlushOfTheirOwn() {
        val order = mutableListOf<String>()
        host.isMainThread = false
        channel.runOnMain { order += "a" }
        channel.runOnMain { error("boom") }
        channel.runOnMain { order += "b" }
        channel.runOnMain { order += "c" }
        host.isMainThread = true
        assertFailsWith<IllegalStateException> { host.runPosted() }
        assertEquals(listOf("a"), order)

        channel.runOnMain { order += "later" }
        assertEquals(listOf("a"), order)
        assertEquals(1, host.posted.size)
        host.runPosted()
        assertEquals(listOf("a", "b", "c", "later"), order)
    }

    @Test fun throwingBlockWhileDetachedKeepsTheRestForTheAttachFlush() {
        val order = mutableListOf<String>()
        host.isAttached = false
        channel.runOnMain { error("boom") }
        channel.runOnMain { order += "b" }
        assertFailsWith<IllegalStateException> { channel.flush() }
        assertTrue(host.posted.isEmpty())
        host.isAttached = true
        channel.flush()
        assertEquals(listOf("b"), order)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun evaluateUsesMainDispatcherAndWaitsForCallback() = runTest {
        val dispatcher = ControlledDispatcher()
        host.mainDispatcher = dispatcher
        var completed = false
        var value: String? = null

        val evaluation = launch {
            value = channel.evaluate("bibleView.querySelection()")
            completed = true
        }
        runCurrent()

        assertTrue(host.evaluated.isEmpty())
        assertFalse(completed)

        dispatcher.runAll()
        assertEquals(listOf("bibleView.querySelection()"), host.evaluated)
        assertFalse(completed)

        host.onEvaluate!!("\"sel\"")
        runCurrent()
        assertTrue(completed)
        assertEquals("\"sel\"", value)
        evaluation.cancel()
    }
}
