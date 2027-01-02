/*
 * Copyright (c) 2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
 *
 * This file is part of AndBible: Bible Study (http://github.com/AndBible/and-bible).
 *
 * AndBible is free software: you can redistribute it and/or modify it under the
 * terms of the GNU General Public License as published by the Free Software Foundation,
 * either version 3 of the License, or (at your option) any later version.
 *
 * AndBible is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with AndBible.
 * If not, see http://www.gnu.org/licenses/.
 */
package net.bible.sharedlogic.knowledgegraph

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class KgReadLimitTest {
    /** Real time: the read blocks its thread and cannot be interrupted. */
    private fun stuck(test: suspend (read: () -> String) -> Unit) {
        val end = CountDownLatch(1)
        try {
            runBlocking { withTimeout(30.seconds) { test { end.await(60, TimeUnit.SECONDS); "late" } } }
        } finally {
            end.countDown()
            // The next test needs the threads.
            while (abandonedKnowledgeGraphReads > 0) Thread.sleep(5)
        }
    }

    @Test(timeout = 60_000) fun aReadThatDoesNotEndIsGivenUp() = stuck { read ->
        assertNull(readKnowledgeGraph(50.milliseconds, read))
        assertEquals("other", readKnowledgeGraph(20.seconds) { "other" }, "one stuck read does not stop the next")
    }

    @Test(timeout = 60_000) fun afterManyStuckReadsNoneIsWaitedFor() = stuck { read ->
        repeat(4) { assertNull(readKnowledgeGraph(50.milliseconds, read)) }
        // It would take all of the test's time.
        assertNull(readKnowledgeGraph(50.seconds) { "other" })
    }

    @Test(timeout = 60_000) fun aCancelledCallerDoesNotWaitForTheRead() = stuck { read ->
        runBlocking {
            val started = CompletableDeferred<Unit>()
            val caller = async { readKnowledgeGraph(50.seconds) { started.complete(Unit); read() } }
            started.await()
            caller.cancelAndJoin()
        }
    }

    @Test fun aReadThatFailsGivesNothing() = runBlocking {
        assertNull(readKnowledgeGraph<String> { error("broken file") })
        assertNull(readKnowledgeGraph<String> { throw CancellationException("of the read itself") })
        assertNull(readKnowledgeGraph<String> { null })
        assertNull(readKnowledgeGraph<String> { throw OutOfMemoryError("a file with too much in it") })
    }

    /** The limit is of real time, so that a test's skipped delays do not end a read. */
    @Test fun theLimitIsNotOfVirtualTime() = runTest {
        assertEquals("read", readKnowledgeGraph(1.minutes) { Thread.sleep(50); "read" })
    }
}
