package net.bible.service.db

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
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
 * [read] gives the admission back without its caller's thread. That thread stands for Main, which can block for the same
 * admission (`ReadingAppInit.hasStoredCipherKeyAtEdge`) as soon as the read suspends: a holder that has to resume on it
 * never releases, and the app hangs.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun assertReleasesAdmissionWithoutTheCallersThread(read: suspend () -> Unit) {
    newSingleThreadContext("blocked-caller").use { caller ->
        runBlocking {
            var finished = false
            var suspended = false
            var admitted: Unit? = null
            val reading = launch(caller) {
                // Queued behind this coroutine: runs when the read first suspends, and keeps the thread.
                launch {
                    suspended = !finished
                    admitted = runBlocking { withTimeoutOrNull(5_000) { DatabaseContainer.aiLifetime.use { } } }
                }
                read()
                finished = true
            }
            assertNotNull("the read finishes", withTimeoutOrNull(20_000) { reading.join() })
            assertTrue("sanity: the read suspended", suspended)
            assertNotNull("the read held the admission while it waited for its caller's thread", admitted)
        }
    }
}
