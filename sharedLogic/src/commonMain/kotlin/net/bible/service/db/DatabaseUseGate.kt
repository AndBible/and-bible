/*
 * Copyright (c) 2020-2026 Martin Denham, Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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
package net.bible.service.db

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Keeps a database open under a short use of it. Closing a Room 3 database while another thread is inside SQLite on it
 * is a native crash, not an exception, so a close waits for the uses that run and holds back new ones until it is done.
 *
 * Unlike [DatabaseWriteGate] and `AiDatabaseLifetime`, which are held for a whole replace, this is held only for the
 * close itself: a "Merge" join holds its replace through the network transfer, and reading must go on meanwhile.
 * A use therefore can find another database than the one before it, and must resolve its DAO inside the block.
 *
 * Nothing can wait for itself here: a nested [use], and a [use] or [closing] made by the closer, runs at once. What a
 * [use] block must not do is wait for a replace (`AiDatabaseLifetime.use`, `DatabaseWriteGate.pass`), which may be
 * waiting for that block.
 */
class DatabaseUseGate {
    private val gate = DatabaseWriteGate()

    private inner class Holder(val closing: Boolean) : AbstractCoroutineContextElement(Key) {
        val owner: DatabaseUseGate get() = this@DatabaseUseGate
    }
    private object Key : CoroutineContext.Key<DatabaseUseGate.Holder>

    private suspend fun holder(): Holder? = currentCoroutineContext()[Key]?.takeIf { it.owner === this }

    /**
     * Runs [block] with the databases kept open. For DAO calls only: no network, no wait for the user or for another
     * job, as a close waits for it. Runs off the caller's thread, which may be Main and may be blocked by the closer.
     */
    suspend fun <T> use(block: suspend () -> T): T =
        if (holder() != null) block()
        else withContext(Dispatchers.Default + Holder(closing = false)) { gate.pass(block) }

    /** Runs [block], which closes databases, after every [use] in progress; later ones wait until it has ended. Not cancellable, as a close is not. */
    suspend fun <T> closing(block: suspend () -> T): T {
        holder()?.let {
            check(it.closing) { "A database is closed from inside a use of it" }
            return block()
        }
        return withContext(NonCancellable + Holder(closing = true)) {
            gate.closeAndDrain()
            try { block() } finally { gate.open() }
        }
    }

    /** As [DatabaseWriteGate.resetForTest]. */
    fun resetForTest() = gate.resetForTest()
}
