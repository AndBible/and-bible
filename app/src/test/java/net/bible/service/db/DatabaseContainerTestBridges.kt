package net.bible.service.db

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import net.bible.android.database.AiSettingsDatabase
import net.bible.service.llm.AiDatabaseLifetime

/*
 * Blocking, test-only wrappers around the suspend lifecycle of DatabaseContainer. They live in test sources
 * so the production class carries no blocking bridge; production code uses the *Owned variants.
 *
 * Production closes only inside DatabaseContainer.replacingDatabases, which first closes and drains the write gate.
 * These wrappers do the same: the work that passes the gate (AddonCollectionReconcileDriver, BookInstallWatcher) belongs
 * to application-lifetime singletons that no fixture joins, and a close under its running query is a native crash.
 */

/**
 * How long a test-only close waits for the write gate. Longer than any real pass on a loaded machine, shorter than the
 * 30 s after which DatabaseResetter gives up with a message that does not name the gate.
 */
internal const val WRITE_GATE_DRAIN_TIMEOUT_MS = 20_000L

/**
 * Closes the write gate and waits for the passes in flight; the caller opens it again. The wait is bounded because a
 * test can make it endless: by closing from inside a pass, by blocking Main while a pass needs it, or by leaving a pass
 * suspended on a dispatcher that no longer runs. Then nothing is closed, the gate is opened and forgets the stuck pass
 * (so that later closes in the JVM do not wait it out again; the stuck job itself lives on), and the failure says so.
 */
internal suspend fun DatabaseContainer.Companion.closeAndDrainWriteGateForTest(timeoutMs: Long = WRITE_GATE_DRAIN_TIMEOUT_MS) {
    try {
        withTimeout(timeoutMs) { writeGate.closeAndDrain() }
    } catch (e: TimeoutCancellationException) {
        // Also when the timeout hit just after the drain succeeded: the gate must not stay closed.
        writeGate.resetForTest()
        throw IllegalStateException(
            "HARNESS FAILURE: a DatabaseContainer.writeGate pass did not end within $timeoutMs ms, so the test databases were " +
                "not closed (closer: '${Thread.currentThread().name}'). Is this close called from inside a pass, does the " +
                "pass need the Main thread that this close blocks, or is it suspended on a finished test's dispatcher? " +
                "Gate users: AddonCollectionReconcileDriver, BookInstallWatcher.",
            e,
        )
    }
}

/** [DatabaseContainer.forgetReplacesForTest] without forgetting a running pass: no pass can start between the two. */
internal suspend fun DatabaseContainer.Companion.drainWriteGateAndForgetReplacesForTest() {
    closeAndDrainWriteGateForTest()
    forgetReplacesForTest() // opens the gate
}

/** Production's order: replacement admission first, then the gate. */
internal fun <T> closingAtEdge(
    timeoutMs: Long = WRITE_GATE_DRAIN_TIMEOUT_MS,
    block: suspend (AiDatabaseLifetime.Replacement) -> T,
): T = blockingAtEdge { // L1-edge: test-only synchronous wrapper; production uses replacingDatabases
    DatabaseContainer.aiLifetime.replace { token ->
        DatabaseContainer.closeAndDrainWriteGateForTest(timeoutMs)
        try { block(token) } finally { DatabaseContainer.writeGate.open() }
    }
}

/** Closes, forgets and (if never opened) first opens the container, then drops it. */
fun DatabaseContainer.Companion.reset() = closingAtEdge { resetOwned(it) }

/**
 * Failure-path variant of [reset]: closes only an instance that already exists.
 */
fun DatabaseContainer.Companion.dropInstanceWithoutOpening() = closingAtEdge { dropInstanceWithoutOpeningOwned(it) }

/** Flushes the settings store, cancels its writer and closes every database. */
fun DatabaseContainer.closeAll() = closingAtEdge { closeAllOwned(it) }

/** Closes one database by file name ahead of its file being replaced or deleted. */
fun DatabaseContainer.closeForReplace(fileName: String) = closingAtEdge { closeForReplaceOwned(fileName, it) }

fun DatabaseContainer.resetAiSettingsDb(): AiSettingsDatabase = closingAtEdge { resetAiSettingsDbOwned(it) }
