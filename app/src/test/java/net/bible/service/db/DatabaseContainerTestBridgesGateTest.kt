package net.bible.service.db

import androidx.room3.RoomDatabase
import androidx.room3.useReaderConnection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.test.DatabaseResetter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Background work that reads or writes a database inside [DatabaseContainer.writeGate] (the add-on collection
 * reconciliation started with every test application, the `BookInstallWatcher` rows) is owned by no fixture. A test-only
 * close must wait for it as a production replace does, else it closes a connection under a running SQLite call.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class DatabaseContainerTestBridgesGateTest {
    @Before fun setUp() { TestSqliteUseGuard.takeViolations() }

    @After fun tearDown() {
        DatabaseResetter.resetDatabase()
        TestSqliteUseGuard.takeViolations()
    }

    @Test fun resetWaitsForARunningGatePass() = closingWaitsForARunningGatePass { DatabaseContainer.reset() }

    @Test fun dropInstanceWaitsForARunningGatePass() =
        closingWaitsForARunningGatePass { DatabaseContainer.dropInstanceWithoutOpening() }

    /** The resetter also forgets the gate's state; a pass in flight at that moment must be waited for, not forgotten. */
    @Test fun resetDatabaseWaitsForARunningGatePass() = closingWaitsForARunningGatePass { DatabaseResetter.resetDatabase() }

    /** A gate somebody else holds closed (a replace, a test) does not block a close, and stays closed after it. */
    @Test fun resetUnderAnAlreadyClosedGateWorksAndLeavesItClosed() {
        val old = DatabaseContainer.instance
        runBlocking { DatabaseContainer.writeGate.closeAndDrain() }
        val passed = CompletableDeferred<Unit>()
        val pass = thread(name = "held-pass") { runBlocking { DatabaseContainer.writeGate.pass { passed.complete(Unit) } } }
        try {
            DatabaseContainer.reset()
            assertNotSame(old, DatabaseContainer.instance)
            assertFalse("the other holder's close must survive the reset", passed.isCompleted)
        } finally {
            DatabaseContainer.writeGate.open()
        }
        pass.join(10_000)
        assertTrue("the held pass runs once its holder opens the gate", passed.isCompleted)
    }

    /** Closing from inside a pass can never drain: it must end with a message, close nothing and not poison later tests. */
    @Test fun aCloseInsideAPassFailsWithAMessageAndTheNextResetWorks() {
        val old = DatabaseContainer.instance
        var closed = false
        val failure = runBlocking {
            DatabaseContainer.writeGate.pass { runCatching { closingAtEdge(timeoutMs = 50) { closed = true } }.exceptionOrNull() }
        }
        assertTrue("$failure", failure is IllegalStateException && "writeGate pass did not end within 50 ms" in failure.message!!)
        assertFalse("nothing may be closed under the pass", closed)
        assertSame(old, DatabaseContainer.instance)
        assertGateOpen()
        DatabaseContainer.reset()
        assertNotSame(old, DatabaseContainer.instance)
    }

    /** The gate opens again also when the close itself fails. */
    @Test fun aFailingCloseOpensTheGate() {
        val refusal = IllegalStateException("injected close failure")
        assertSame(refusal, runCatching { closingAtEdge { throw refusal } }.exceptionOrNull())
        assertGateOpen()
    }

    private fun closingWaitsForARunningGatePass(close: () -> Unit) {
        val database = DatabaseContainer.instance.bookmarkDb
        val passResult = AtomicReference<Result<Long>?>()
        val pass = thread(name = "gate-pass") {
            passResult.set(runCatching {
                runBlocking {
                    DatabaseContainer.writeGate.pass { LongRunningQuery.run(database) }
                }
            })
        }
        LongRunningQuery.awaitStepping { pass.isAlive }

        close()

        val violations = TestSqliteUseGuard.takeViolations()
        pass.join(60_000)
        assertFalse("the pass must finish", pass.isAlive)
        assertEquals("closed under a running gate pass:\n${violations.joinToString("\n\n")}", 0, violations.size)
        assertEquals("the pass must keep its database until it ends", LongRunningQuery.ROWS, passResult.get()!!.getOrThrow())
        assertGateOpen()
    }

    private fun assertGateOpen() {
        var ran = false
        runBlocking { withTimeout(10_000) { DatabaseContainer.writeGate.pass { ran = true } } }
        assertTrue("the gate must be open after the close", ran)
    }
}

/** A query that stays inside one `sqlite3_step` for about a second: the window in which a test's close must land. */
internal object LongRunningQuery {
    const val ROWS = 6_000_000L
    private const val SQL =
        "WITH RECURSIVE c(x) AS (SELECT 1 UNION ALL SELECT x + 1 FROM c WHERE x < $ROWS) SELECT count(*) FROM c"

    /** Returns [ROWS]. */
    suspend fun run(database: RoomDatabase): Long = database.useReaderConnection { connection ->
        connection.usePrepared(SQL) { it.step(); it.getLong(0) }
    }

    /** Returns once [run] is inside SQLite. Room runs it on its own worker, so it is found by its stack. */
    fun awaitStepping(isAlive: () -> Boolean) {
        val deadline = System.nanoTime() + 60_000_000_000L
        while (Thread.getAllStackTraces().values.none { stack ->
                stack.any { it.methodName == "nativeStep" } &&
                    stack.any { it.className.startsWith(LongRunningQuery::class.java.name) }
            }) {
            if (!isAlive()) fail("the query ended before the close could start; make it longer")
            if (System.nanoTime() > deadline) fail("nothing stepped the query")
            Thread.onSpinWait()
        }
    }
}
