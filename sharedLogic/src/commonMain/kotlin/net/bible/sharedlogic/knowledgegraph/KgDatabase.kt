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

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import kotlinx.coroutines.CancellationException
import net.bible.service.db.openSqliteImmutable
import net.bible.sharedcore.log.Log
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import kotlin.concurrent.Volatile

/** What the `meta` table of a knowledge graph says, without the entity types and features that this app does not know. */
internal data class KgMeta(
    val types: Set<String>,
    val features: Set<String>,
    val datasetVersion: String,
    /** An ISO date; null when the file has no such date. */
    val created: String?,
    /** The system that the years come from. */
    val chronology: String?,
)

/** A state of a file. Installing a module again gives another one. */
internal data class KgFileStamp(val size: Long, val modifiedAtMillis: Long?)

/**
 * The database of a knowledge graph, format 1. The file is open only while [read] runs: installing and removing modules
 * replaces and deletes files before anyone is told, which Windows refuses while a file is open.
 *
 * The file comes from anyone, so it is validated before anything else is read from it, and again when it has changed.
 */
internal class KgDatabase private constructor(
    private val file: Path,
    private val connect: (path: String) -> SQLiteConnection,
    /** The state of the file when it was opened. A later [read] does not change it, even when the file has changed. */
    val stamp: KgFileStamp,
    /** From the same time as [stamp]. */
    val meta: KgMeta,
) {
    /** The state of the file that was found valid last. */
    @Volatile private var validStamp = stamp

    /** The state of the file in which reading failed last and was logged. */
    @Volatile private var logged: Failure? = null

    /** [stamp] is null when there is no file. */
    private class Failure(val stamp: KgFileStamp?)

    /**
     * The result of [block] on a connection to the file as it is now; null when the file is gone, damaged or no longer
     * valid, or when [block] fails, which is logged once for each state of the file. Throws nothing but
     * [CancellationException].
     *
     * Statements that [block] leaves open are closed after it. [block] bounds the texts it reads with `octet_length`: SQLite
     * gives a text of any length.
     */
    fun <T> read(block: (SQLiteConnection) -> T): T? = orNull(file, ::isNewFailure) {
        withConnection(file, connect) { db, current ->
            if (current != validStamp) {
                validate(db, current)
                validStamp = current
            }
            block(db).also { if (logged?.stamp != current) logged = null }
        }
    }

    private fun isNewFailure(): Boolean {
        val current = try { stampOf(file) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        val previous = logged
        if (previous != null && previous.stamp == current) return false
        logged = Failure(current)
        return true
    }

    /** Closes with the connection all statements made with it: SQLite keeps the file open for as long as one is left. */
    private class ClosingConnection(private val db: SQLiteConnection) : SQLiteConnection by db {
        private val statements = ArrayList<SQLiteStatement>()

        override fun prepare(sql: String): SQLiteStatement = ClosingStatement(db.prepare(sql)).also { statements += it }

        override fun close() = db.use { statements.forEach { it.close() } }
    }

    /** Can be closed twice, whatever the driver says to that. */
    private class ClosingStatement(private val statement: SQLiteStatement) : SQLiteStatement by statement {
        private var isClosed = false

        override fun close() {
            if (isClosed) return
            isClosed = true
            statement.close()
        }
    }

    private class UnusableException(message: String) : Exception(message)

    companion object {
        private const val TAG = "KgDatabase"
        private val FORMATS = 1L..1L

        /** SQLite can read a row of any length into memory. */
        private const val MAX_FILE_SIZE = 64L * 1024 * 1024

        /** In bytes. */
        private const val MAX_META_VALUE = 1000

        private const val MAX_CONNECTION_ATTEMPTS = 3

        private val isoDate = Regex("""\d{4}-\d{2}-\d{2}""")

        /** The tables of the format and their columns. A file can have more of both. */
        private val COLUMNS = mapOf(
            "meta" to "key, value",
            "source" to "id, key, title, licence, url, attribution",
            "entity" to "id, key, type, gender",
            "name" to "entity, lang, kind, name, strong, source",
            "text" to "entity, lang, kind, text, source",
            "mention" to "verse, strong, occurrence, entity, kind, certainty, source",
            "passage" to "entity, first, last, kind, certainty, source",
            "lexeme" to "entity, strong, source",
            "relation" to "id, subject, predicate, object, role, seq, certainty, source",
            "relation_note" to "relation, lang, text",
            "attribute" to "entity, key, value, lang, certainty, source",
            "location" to "entity, lat, lon, score, label, certainty, source",
            "external_id" to "entity, scheme, value",
            "time" to "entity, kind, sort, year_from, year_to, chronology, certainty, source",
        )

        /**
         * The primary keys that a file must have. A lookup is a join by `id`, or takes the rows of many ids; when an id has
         * thousands of rows, or finding them takes a look at the whole table, a small file could keep the app busy for ever.
         */
        private val KEYS = mapOf(
            "source" to listOf("id"),
            "entity" to listOf("id"),
            "relation" to listOf("id"),
            "text" to listOf("entity", "lang", "kind"),
            "relation_note" to listOf("relation", "lang"),
        )

        /** The columns by which rows are looked up for many ids: each must be the first one of an index, as the format says. */
        private val INDEXED = mapOf(
            "name" to listOf("entity"),
            "mention" to listOf("entity"),
            "passage" to listOf("entity"),
            "time" to listOf("entity"),
            "relation" to listOf("subject", "object"),
        )

        /** The database in [file], or null when it is missing, damaged or of another format. Tests replace [connect]. */
        fun open(file: String, connect: (path: String) -> SQLiteConnection = ::openSqliteImmutable): KgDatabase? {
            val path = file.toPath()
            return orNull(path) {
                withConnection(path, connect) { db, stamp ->
                    validate(db, stamp)
                    KgDatabase(path, connect, stamp, readMeta(db))
                }
            }
        }

        /** The result of [action], or null when it fails; that is logged when [isNews]. */
        private inline fun <T> orNull(file: Path, isNews: () -> Boolean = { true }, action: () -> T): T? = try {
            action()
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnusableException) {
            if (isNews()) Log.w(TAG, "The knowledge graph $file is not used: ${e.message}")
            null
        } catch (e: Exception) {
            if (isNews()) Log.w(TAG, "The knowledge graph $file cannot be read", e)
            null
        }

        /** Runs [action] with a connection to [file] and the state of the very file that the connection reads. */
        private inline fun <T> withConnection(
            file: Path, connect: (path: String) -> SQLiteConnection, action: (SQLiteConnection, KgFileStamp) -> T,
        ): T {
            repeat(MAX_CONNECTION_ATTEMPTS) {
                val stamp = stampOf(file)
                if (stamp.size > MAX_FILE_SIZE) throw UnusableException("${stamp.size} bytes")
                ClosingConnection(connect(file.toString())).use { db ->
                    // The file can be replaced between the two steps; the connection keeps the one it has opened.
                    if (stampOf(file) == stamp) return action(db, stamp)
                }
            }
            throw UnusableException("it keeps changing")
        }

        private fun stampOf(file: Path): KgFileStamp {
            val metadata = FileSystem.SYSTEM.metadataOrNull(file) ?: throw UnusableException("there is no file")
            if (!metadata.isRegularFile) throw UnusableException("not a file")
            return KgFileStamp(metadata.size ?: 0, metadata.lastModifiedAtMillis)
        }

        private fun validate(db: SQLiteConnection, stamp: KgFileStamp) {
            // SQLite itself does not notice when only a part of the last page is missing.
            val size = db.long("PRAGMA page_count") * db.long("PRAGMA page_size")
            if (size != stamp.size) throw UnusableException("truncated file")
            // A view, a trigger or a generated column would run SQL of the file's author. The file cannot have a table of its
            // own in place of sqlite_master or a PRAGMA, and SQLite refuses a schema whose column type contradicts its SQL.
            if (db.long("SELECT count(*) FROM sqlite_master WHERE type IN ('view', 'trigger')") != 0L) {
                throw UnusableException("it has views or triggers")
            }
            // By the numbers in them SQLite can take an index for useless and read a whole table for every row of another one.
            if (db.long("SELECT count(*) FROM sqlite_master WHERE substr(lower(name), 1, 11) = 'sqlite_stat'") != 0L) {
                throw UnusableException("it has planner statistics")
            }
            for ((table, columns) in COLUMNS) {
                val plain = db.long(
                    "SELECT count(*) FROM sqlite_master " +
                        "WHERE type = 'table' AND name = '$table' AND sql LIKE 'CREATE TABLE %'"
                )
                val found = db.pragma("table_xinfo", table)
                if (plain != 1L || found.any { it["hidden"] != "0" }) throw UnusableException("no plain table $table")
                db.prepare("SELECT $columns FROM $table").close()
                validateKeys(db, table, found)
            }
            val format = db.metaValue("format")
            if (format?.toLongOrNull() !in FORMATS) throw UnusableException("format $format")
        }

        /** [columns] are the rows of `table_xinfo`. */
        private fun validateKeys(db: SQLiteConnection, table: String, columns: List<Map<String, String?>>) {
            fun isInteger(column: String) =
                columns.any { it["name"] == column && it["type"].equals("INTEGER", ignoreCase = true) }

            val indexes = db.pragma("index_list", table)

            /** Null when the index has another collation: SQLite does not use it to look up a number. */
            fun firstColumn(index: Map<String, String?>): String? = db.pragma("index_xinfo", index["name"].orEmpty())
                .firstOrNull()?.takeIf { it["coll"].equals("BINARY", ignoreCase = true) }?.get("name")

            KEYS[table]?.let { wanted ->
                val key = columns.filter { it["pk"] != "0" }.sortedBy { it["pk"]?.toInt() }.map { it["name"] }
                // An INTEGER PRIMARY KEY is the table itself, without an index.
                val isUsed = indexes.filter { it["origin"] == "pk" }.all { firstColumn(it) == wanted.first() }
                if (key != wanted || !isInteger(wanted.first()) || !isUsed) {
                    throw UnusableException("$table has another primary key")
                }
            }
            INDEXED[table]?.let { wanted ->
                val first = indexes.filter { it["partial"] == "0" }.mapTo(HashSet()) { firstColumn(it) }
                wanted.forEach { if (it !in first || !isInteger(it)) throw UnusableException("$table has no index of $it") }
            }
        }

        private fun readMeta(db: SQLiteConnection) = KgMeta(
            types = db.knownWords("types", KgVocabulary.TYPES),
            features = db.knownWords("features", KgVocabulary.FEATURES),
            datasetVersion = db.metaValue("datasetVersion").orEmpty(),
            created = db.metaValue("created")?.takeIf { isoDate.matches(it) },
            chronology = db.metaValue("chronology")?.ifBlank { null },
        )

        /** Those of [known] that are in the comma list [key]. */
        private fun SQLiteConnection.knownWords(key: String, known: Set<String>): Set<String> {
            val words = metaValue(key).orEmpty().split(',').map { it.trim() }
            return known.filterTo(LinkedHashSet()) { it in words }
        }

        private fun SQLiteConnection.metaValue(key: String): String? =
            prepare("SELECT value FROM meta WHERE key = ? AND octet_length(value) <= $MAX_META_VALUE").use { st ->
                st.bindText(1, key)
                if (st.step()) st.getText(0) else null
            }

        /** The rows that the pragma [name] gives for [argument], by the names of the columns. */
        private fun SQLiteConnection.pragma(name: String, argument: String): List<Map<String, String?>> =
            prepare("PRAGMA $name('${argument.replace("'", "''")}')").use { st ->
                val columns = st.getColumnNames()
                buildList {
                    while (st.step()) add(columns.withIndex().associate { (i, column) -> column to st.textOrNull(i) })
                }
            }

        /** The number in the first row. */
        private fun SQLiteConnection.long(sql: String): Long = prepare(sql).use {
            if (!it.step()) throw UnusableException("no answer to $sql")
            it.getLong(0)
        }
    }
}
