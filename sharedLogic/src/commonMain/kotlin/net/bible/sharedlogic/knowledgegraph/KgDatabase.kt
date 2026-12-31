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

    /**
     * The result of [block] on a connection to the file as it is now; null, with a log entry, when the file is gone, damaged
     * or no longer valid, or when [block] fails. Throws nothing but [CancellationException].
     *
     * [block] closes its statements, and bounds the texts it reads with `octet_length`: SQLite gives a text of any length.
     */
    fun <T> read(block: (SQLiteConnection) -> T): T? = orNull(file) {
        withConnection(file, connect) { db, current ->
            if (current != validStamp) {
                validate(db, current)
                validStamp = current
            }
            block(db)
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

        private inline fun <T> orNull(file: Path, action: () -> T): T? = try {
            action()
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnusableException) {
            Log.w(TAG, "The knowledge graph $file is not used: ${e.message}")
            null
        } catch (e: Exception) {
            Log.w(TAG, "The knowledge graph $file cannot be read", e)
            null
        }

        /** Runs [action] with a connection to [file] and the state of the very file that the connection reads. */
        private inline fun <T> withConnection(
            file: Path, connect: (path: String) -> SQLiteConnection, action: (SQLiteConnection, KgFileStamp) -> T,
        ): T {
            repeat(MAX_CONNECTION_ATTEMPTS) {
                val stamp = stampOf(file)
                if (stamp.size > MAX_FILE_SIZE) throw UnusableException("${stamp.size} bytes")
                connect(file.toString()).use { db ->
                    // The file can be replaced between the two steps; the connection keeps the one it has opened.
                    if (stampOf(file) == stamp) return action(db, stamp)
                }
            }
            throw UnusableException("it keeps changing")
        }

        private fun stampOf(file: Path): KgFileStamp {
            val metadata = FileSystem.SYSTEM.metadata(file)
            if (!metadata.isRegularFile) throw UnusableException("not a file")
            return KgFileStamp(metadata.size ?: 0, metadata.lastModifiedAtMillis)
        }

        private fun validate(db: SQLiteConnection, stamp: KgFileStamp) {
            // SQLite itself does not notice when only a part of the last page is missing.
            val size = db.long("PRAGMA page_count") * db.long("PRAGMA page_size")
            if (size != stamp.size) throw UnusableException("truncated file")
            // A view, a trigger or a generated column would run SQL of the file's author. SQLite makes what the column sql
            // says, whatever the column type says. The file cannot have a table of its own in place of sqlite_master or a PRAGMA.
            val others = db.long(
                "SELECT count(*) FROM sqlite_master WHERE type NOT IN ('table', 'index') OR sql NOT LIKE 'CREATE TABLE %' " +
                    "AND sql NOT LIKE 'CREATE VIRTUAL TABLE %' AND sql NOT LIKE 'CREATE INDEX %' AND sql NOT LIKE 'CREATE UNIQUE INDEX %'"
            )
            if (others != 0L) throw UnusableException("views, triggers or the like")
            for ((table, columns) in COLUMNS) {
                val plain = db.long("SELECT count(*) FROM sqlite_master WHERE type = 'table' AND name = '$table' AND sql LIKE 'CREATE TABLE %'")
                if (plain != 1L || db.hasHiddenColumn(table)) throw UnusableException("no plain table $table")
                db.prepare("SELECT $columns FROM $table").close()
            }
            val format = db.metaValue("format")
            if (format?.toLongOrNull() !in FORMATS) throw UnusableException("format $format")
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

        private fun SQLiteConnection.hasHiddenColumn(table: String): Boolean = prepare("PRAGMA table_xinfo($table)").use { st ->
            val hidden = st.getColumnNames().indexOf("hidden")
            var found = false
            while (st.step()) found = found || st.getLong(hidden) != 0L
            found
        }

        /** The number in the first row. */
        private fun SQLiteConnection.long(sql: String): Long = prepare(sql).use {
            if (!it.step()) throw UnusableException("no answer to $sql")
            it.getLong(0)
        }
    }
}
