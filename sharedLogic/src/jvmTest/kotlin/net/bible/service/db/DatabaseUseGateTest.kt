package net.bible.service.db

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import net.bible.android.database.bookmarks.BookmarkEntities
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** #4460: a close waits for the short uses of a database and for nothing else, and no use can wait for itself. */
class DatabaseUseGateTest {
    private var previousHost: DatabaseHost? = null

    @BeforeTest fun before() {
        previousHost = runCatching { DatabaseContainer.host }.getOrNull()
        TestSqliteUseGuard.takeViolations()
    }

    @AfterTest fun after() {
        DatabaseContainer.ready = false
        DatabaseContainer.forgetReplacesForTest()
        DatabaseContainer.detachInstanceForTest()
        previousHost?.let { DatabaseContainer.installHost(it) }
    }

    private fun run(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) = runBlocking { withTimeout(60_000) { block() } }

    @Test fun aCloseWaitsForAUseAndLaterUsesWaitForTheClose() = run {
        val gate = DatabaseUseGate()
        val used = CompletableDeferred<Unit>()
        val endUse = CompletableDeferred<Unit>()
        val closed = CompletableDeferred<Unit>()
        val endClose = CompletableDeferred<Unit>()
        val use = launch { gate.use { used.complete(Unit); endUse.await() } }
        used.await()
        val close = launch { gate.closing { closed.complete(Unit); endClose.await() } }
        assertNull(withTimeoutOrNull(200) { closed.await() }, "closed under the use")
        endUse.complete(Unit)
        closed.await()
        val later = async { gate.use { 7 } }
        assertNull(withTimeoutOrNull(200) { later.await() }, "used while closed")
        endClose.complete(Unit)
        assertEquals(7, later.await())
        use.join(); close.join()
    }

    @Test fun aNestedUseRunsAtOnceWhileACloseWaits() = run {
        val gate = DatabaseUseGate()
        val used = CompletableDeferred<Unit>()
        val nest = CompletableDeferred<Unit>()
        val use = async { gate.use { used.complete(Unit); nest.await(); gate.use { 5 } } }
        used.await()
        val close = launch { gate.closing { } }
        while (!gate.closingForTest) delay(5)
        nest.complete(Unit)
        assertEquals(5, use.await())
        close.join()
    }

    @Test fun theCloserMayUseAndCloseAgain() = run {
        val gate = DatabaseUseGate()
        assertEquals(3, gate.closing { gate.closing { gate.use { 3 } } })
        assertEquals(4, gate.use { 4 }, "open again")
    }

    @Test fun closingFromInsideAUseIsRefusedInsteadOfHanging() = run {
        val gate = DatabaseUseGate()
        assertFailsWith<IllegalStateException> { gate.use { gate.closing { } } }
        gate.closing { }
    }

    /** The unlock waits for a replace, which may wait for the use: the mistake must show at once, not as a rare hang. */
    @Test fun theCipherUnlockIsRefusedInsideAUse() = run {
        assertFailsWith<IllegalStateException> { DatabaseContainer.keepOpen { net.bible.service.startup.ReadingAppInit.awaitCipherUnlock() } }
    }

    @Test fun aCloseThatFailsOpensTheGate() = run {
        val gate = DatabaseUseGate()
        assertFailsWith<IllegalArgumentException> { gate.closing { throw IllegalArgumentException() } }
        assertEquals(1, gate.use { 1 })
    }

    /** A "Merge" join holds its replace through the network transfer; the reading view must go on loading meanwhile. */
    @Test fun aUseDoesNotWaitForAReplaceThatClosesNothing() = run {
        DatabaseContainer.installHost(FakeDatabaseHost(newTestDir(durable = false)))
        val replacing = CompletableDeferred<Unit>()
        val end = CompletableDeferred<Unit>()
        val replace = launch(Dispatchers.Default) { DatabaseContainer.replacingDatabases { replacing.complete(Unit); end.await() } }
        replacing.await()
        try { assertEquals(2, withTimeout(5_000) { DatabaseContainer.keepOpen { 2 } }) } finally { end.complete(Unit) }
        replace.join()
    }

    private suspend fun assertCloseWaitsForAQuery(close: suspend () -> Unit) {
        DatabaseContainer.installHost(FakeDatabaseHost(newTestDir(durable = false))) // first: it sets the decorator too
        HeldSqliteQuery(Regex("FROM Label\\b", RegexOption.IGNORE_CASE)).use { held -> assertCloseWaitsFor(held, close) }
    }

    private suspend fun assertCloseWaitsFor(held: HeldSqliteQuery, close: suspend () -> Unit) {
        val container = DatabaseContainer.create()
        DatabaseContainer.containerFactory = { container }
        DatabaseContainer.ready = true
        val label = BookmarkEntities.Label(name = "Kept open")
        DatabaseContainer.instance.bookmarkDb.bookmarkDao().insert(label)
        kotlinx.coroutines.coroutineScope {
            held.arm()
            val read = async(Dispatchers.IO) { DatabaseContainer.keepOpen { DatabaseContainer.instance.bookmarkDb.bookmarkDao().labelById(label.id)?.name } }
            assertTrue(held.awaitHeld(), "the query did not start")
            val closing = launch(Dispatchers.IO) { close() }
            while (!DatabaseContainer.closingForTest && !closing.isCompleted) delay(5)
            delay(100) // it is at the gate: time to pass it, if the use did not hold it
            assertFalse(closing.isCompleted, "closed under the query")
            held.release()
            assertEquals("Kept open", read.await())
            closing.join()
            assertEquals(emptyList(), TestSqliteUseGuard.takeViolations())
        }
    }

    @Test fun aResetWaitsForAQuery() = run {
        assertCloseWaitsForAQuery { DatabaseContainer.aiLifetime.replace { DatabaseContainer.resetOwned(it) } }
    }

    @Test fun aRestoreWaitsForAQuery() = run {
        assertCloseWaitsForAQuery {
            DatabaseContainer.replacingDatabases { DatabaseContainer.dropInstanceWithoutOpeningOwned(it) { } }
        }
    }

    @Test fun replacingOneFileWaitsForAQuery() = run {
        assertCloseWaitsForAQuery {
            DatabaseContainer.replacingDatabases {
                DatabaseContainer.instance.closeForReplaceOwned(net.bible.android.database.BookmarkDatabase.dbFileName, it)
                DatabaseContainer.resetOwned(it)
            }
        }
    }
}
