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
package net.bible.service.sword

import androidx.sqlite.SQLiteException
import net.bible.sharedcore.log.Log

/**
 * Looks up keys in the content table of a SQLite module (MyBible, MySword, e-Sword) for one open connection.
 *
 * "Does this book have this verse" is asked of every installed book, so a module that cannot answer must be cheap and
 * quiet (#4437): one without the table (MyBible cross-reference and subheading files are registered as Bibles) is not
 * queried at all, and each different problem (exception type and message) is logged once per connection, not once per
 * key. At most [MAX_LOGGED_PROBLEMS] are remembered, and no more are logged after that. A failure is never cached as an
 * answer: the next call tries again.
 *
 * Not thread-safe: the owning state calls it under its own lock, and [reset]s it when it closes the connection, because
 * the file may be another one the next time (#4293).
 *
 * @param tableNames reads the names of the module's tables and views.
 */
internal class ModuleIndexLookup(
    private val tag: String,
    private val moduleName: String,
    private val tableNames: () -> List<String>,
) {
    /** In lower case: SQLite table names are case-insensitive. */
    private var tables: Set<String>? = null
    private val loggedProblems = mutableSetOf<String>()

    /** The row id that [query] finds in [table], or -1 when there is none or the module cannot be queried. */
    fun indexOf(table: String, query: () -> Int?): Int = try {
        val known = tables ?: tableNames().mapTo(mutableSetOf()) { it.lowercase() }.also { tables = it }
        if (table.lowercase() in known) {
            query() ?: -1
        } else {
            logOnce("$moduleName has no table $table")
            -1
        }
    } catch (e: SQLiteException) {
        logOnce("Error in indexOf of $moduleName", e)
        -1
    }

    fun reset() {
        tables = null
        loggedProblems.clear()
    }

    private fun logOnce(message: String, e: SQLiteException? = null) {
        val problem = if (e == null) message else "${e::class.simpleName}: ${e.message}"
        if (loggedProblems.size >= MAX_LOGGED_PROBLEMS || !loggedProblems.add(problem)) return
        if (e == null) Log.w(tag, message) else Log.e(tag, message, e)
    }

    companion object {
        private const val MAX_LOGGED_PROBLEMS = 8

        const val TABLE_NAMES_SQL = "select name from sqlite_master where type in ('table', 'view')"
    }
}
