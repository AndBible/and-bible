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

import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.bible.sharedcore.log.Log
import kotlin.concurrent.Volatile
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** For a word that only the graph has: there is no dictionary that the wait would keep from opening. */
val KNOWLEDGE_GRAPH_ONLY_LIMIT: Duration = 30.seconds

/** The time limit of [readKnowledgeGraph]. Only tests change it. */
@Volatile
var knowledgeGraphReadLimit: Duration = 2.seconds

/**
 * Not a child of the caller, which must not wait for a read that it gave up. A few threads, so that reads that never end
 * do not take all of the dispatcher's.
 */
private val readers = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(MAX_READS))

private val abandoned = atomic(0)

/** How many reads that were given up still run. */
internal val abandonedKnowledgeGraphReads: Int get() = abandoned.value

private class Answer<T>(val value: T?)

/**
 * The result of [read], which reads the knowledge graph for a tapped word or for names; null when it fails, also for
 * want of memory, or takes longer than [limit]: the dictionaries and windows must open also when the file is slow or broken. A read cannot be interrupted, so one that is
 * given up runs to its end without a receiver. While as many of those run as there are threads for, this does not wait.
 */
suspend fun <T : Any> readKnowledgeGraph(limit: Duration = knowledgeGraphReadLimit, read: () -> T?): T? {
    if (abandoned.value >= MAX_READS) return null
    val reader = readers.async {
        try {
            Answer(read())
        } catch (e: Throwable) { // An OutOfMemoryError too: the file is anyone's. It is the read that is given up.
            Log.e(TAG, "Reading the knowledge graph failed", e)
            Answer(null)
        }
    }
    try {
        // Not on the caller's dispatcher: in a test that one can have a clock of its own.
        val answer = withContext(Dispatchers.Default) { withTimeoutOrNull(limit) { reader.await() } }
        if (answer == null) Log.w(TAG, "Reading the knowledge graph took over $limit; given up")
        return answer?.value
    } finally {
        if (!reader.isCompleted) {
            abandoned.incrementAndGet()
            // At the end of [read], or when its turn comes if it has not begun.
            reader.invokeOnCompletion { abandoned.decrementAndGet() }
            reader.cancel()
        }
    }
}

private const val MAX_READS = 4
private const val TAG = "KgReadLimit"
