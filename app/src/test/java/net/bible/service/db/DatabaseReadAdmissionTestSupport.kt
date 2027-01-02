package net.bible.service.db

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

/** [read] waits while the databases are replaced (closing one under a read crashes the process) and goes on afterwards. */
fun assertWaitsForADatabaseReplacement(read: suspend () -> Unit) = runBlocking {
    val replacing = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
    val replacement = launch(Dispatchers.Default) {
        DatabaseContainer.aiLifetime.replace { replacing.complete(Unit); release.await() }
    }
    replacing.await()
    val reading = async(Dispatchers.Default) { read() }
    try {
        assertNull("read during the replacement", withTimeoutOrNull(1_000) { reading.join() })
    } finally {
        release.complete(Unit)
    }
    replacement.join()
    assertNotNull("the read goes on afterwards", withTimeoutOrNull(10_000) { reading.await() })
    Unit
}

/**
 * A reset of the databases waits for [read], whose query on [sql] is held inside SQLite: closing the database then would
 * crash the process (#4460). [read] gets its result after that. Reopens the databases first.
 */
fun assertKeepsDatabasesOpen(sql: Regex, read: suspend () -> Unit) = HeldSqliteQuery(sql).use { held ->
    DatabaseContainer.reset()
    TestSqliteUseGuard.takeViolations()
    runBlocking {
        read() // what is made once (special labels) exists
        held.arm()
        val reading = async(Dispatchers.IO) { read() }
        assertTrue("no query on $sql ran", held.awaitHeld())
        val reset = launch(Dispatchers.IO) { DatabaseContainer.aiLifetime.replace { DatabaseContainer.resetOwned(it) } }
        while (!DatabaseContainer.closingForTest && !reset.isCompleted) kotlinx.coroutines.delay(5)
        kotlinx.coroutines.delay(100) // it is at the gate: time to pass it, if the read did not hold it
        val closed = reset.isCompleted
        held.release()
        assertNotNull("the read finishes", withTimeoutOrNull(30_000) { reading.await() })
        assertNotNull("the reset finishes", withTimeoutOrNull(30_000) { reset.join() })
        assertEquals("closed under the query", emptyList<String>(), TestSqliteUseGuard.takeViolations())
        assertFalse("the reset did not wait", closed)
    }
}

/**
 * [read] gives the admission back without its caller's thread. That thread stands for Main, which can block for the same
 * admission (`ReadingAppInit.hasStoredCipherKeyAtEdge`) as soon as the read suspends: a holder that has to resume on it
 * never releases, and the app hangs.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun assertReleasesAdmissionWithoutTheCallersThread(read: suspend () -> Unit) {
    newSingleThreadContext("blocked-caller").use { caller ->
        runBlocking {
            // Another holder first, so the read always suspends, also when its work would be done at once.
            val held = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            launch(Dispatchers.Default) { DatabaseContainer.aiLifetime.use { held.complete(Unit); release.await() } }
            held.await()
            var admitted: Unit? = null
            val reading = launch(caller) {
                // Queued behind this coroutine: runs when the read has suspended, and keeps the thread.
                launch {
                    release.complete(Unit)
                    admitted = runBlocking { withTimeoutOrNull(5_000) { DatabaseContainer.aiLifetime.use { } } }
                }
                read()
            }
            assertNotNull("the read finishes", withTimeoutOrNull(20_000) { reading.join() })
            assertNotNull("the read held the admission while it waited for its caller's thread", admitted)
        }
    }
}
