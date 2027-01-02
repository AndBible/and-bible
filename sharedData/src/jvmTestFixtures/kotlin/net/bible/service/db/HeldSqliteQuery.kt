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

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Stops the first query whose SQL matches [sql] inside SQLite (in `step`), until [release]: the moment at which closing
 * the database crashes the process. Sees only databases opened while this exists, so drop the open container after
 * creating it. Its connections have the [TestSqliteUseGuard], which reports such a close instead.
 */
class HeldSqliteQuery(private val sql: Regex) : AutoCloseable {
    private val entered = CountDownLatch(1)
    private val released = CountDownLatch(1)
    @Volatile private var armed = false
    private val previous = sqliteConnectionDecoratorForTest

    init {
        sqliteConnectionDecoratorForTest = { path, connection ->
            TestSqliteUseGuard.guard(path, HoldingConnection(previous?.invoke(path, connection) ?: connection))
        }
    }

    /** From now on the next matching query is held. */
    fun arm() { armed = true }

    /** Whether a query is held within [seconds]. */
    fun awaitHeld(seconds: Long = 30): Boolean = entered.await(seconds, TimeUnit.SECONDS)

    fun release() = released.countDown()

    /** Lets the query go and stops wrapping new databases. */
    override fun close() {
        release()
        sqliteConnectionDecoratorForTest = previous
    }

    private inner class HoldingConnection(private val delegate: SQLiteConnection) : SQLiteConnection by delegate {
        override fun prepare(sql: String): SQLiteStatement {
            val statement = delegate.prepare(sql)
            if (!this@HeldSqliteQuery.sql.containsMatchIn(sql)) return statement
            return object : SQLiteStatement by statement {
                override fun step(): Boolean {
                    if (armed) {
                        armed = false
                        entered.countDown()
                        released.await(60, TimeUnit.SECONDS)
                    }
                    return statement.step()
                }
            }
        }
    }
}
