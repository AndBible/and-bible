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

import androidx.sqlite.execSQL
import net.bible.service.db.openSqlite
import okio.FileSystem
import okio.Path
import kotlin.random.Random

/** A temporary directory with small knowledge graph databases. */
class KgTestFiles {
    val fs = FileSystem.SYSTEM
    val root = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "knowledge-graph-${Random.nextLong().toString(16)}"

    init {
        fs.createDirectories(root)
    }

    fun delete() = fs.deleteRecursively(root)

    /**
     * A new database [name]: the tables of the format, with those in [tables] made as given there (null: not at all),
     * those of [indexes] that are for the other tables, and [sql].
     */
    fun database(
        name: String,
        meta: Map<String, String?> = emptyMap(),
        tables: Map<String, String?> = emptyMap(),
        sql: List<String> = emptyList(),
        indexes: List<String> = INDEXES,
    ): Path = write(name, TABLES + tables, tables.keys, META + meta, indexes, sql)

    /** As [database], for a language module of the graph `Graph`. */
    fun languageDatabase(
        name: String,
        meta: Map<String, String?> = emptyMap(),
        tables: Map<String, String?> = emptyMap(),
        sql: List<String> = emptyList(),
        indexes: List<String> = LANGUAGE_INDEXES,
    ): Path = write(name, LANGUAGE_TABLES + tables, tables.keys, LANGUAGE_META + meta, indexes, sql)

    private fun write(
        name: String, tables: Map<String, String?>, changed: Set<String>, meta: Map<String, String?>, indexes: List<String>,
        sql: List<String>,
    ): Path = (root / name).also { path ->
        openSqlite(path.toString()).use { db ->
            db.execSQL("BEGIN")
            tables.values.filterNotNull().forEach(db::execSQL)
            indexes.filter { it.substringAfter(" ON ").substringBefore('(') !in changed }.forEach(db::execSQL)
            if ("meta" !in changed) meta.forEach { (key, value) ->
                if (value != null) db.execSQL("INSERT INTO meta VALUES ('$key', '$value')")
            }
            sql.forEach(db::execSQL)
            db.execSQL("COMMIT")
        }
    }

    companion object {
        val META = mapOf(
            "format" to "1", "datasetVersion" to "1.0", "created" to "2026-12-31",
            "types" to "person,theme", "features" to "times",
        )

        val LANGUAGE_META = mapOf("format" to "1", "lang" to "xx", "for" to "Graph", "datasetVersion" to "1.0")

        private fun statements(sql: String) =
            sql.split(';').map { it.trim().replace(Regex("\\s+"), " ") }.filter { it.isNotEmpty() }

        /** That of the format. */
        private val SCHEMA = statements("""
            CREATE TABLE meta   (key TEXT PRIMARY KEY, value TEXT NOT NULL) WITHOUT ROWID;
            CREATE TABLE source (id INTEGER PRIMARY KEY, key TEXT NOT NULL UNIQUE, title TEXT NOT NULL,
                                 licence TEXT NOT NULL, url TEXT, attribution TEXT NOT NULL);
            CREATE TABLE entity (id INTEGER PRIMARY KEY, key TEXT NOT NULL UNIQUE, type TEXT NOT NULL, gender TEXT);

            CREATE TABLE name (entity INTEGER NOT NULL, lang TEXT NOT NULL, kind TEXT NOT NULL, name TEXT NOT NULL,
                               strong TEXT, source INTEGER NOT NULL);
            CREATE TABLE text (entity INTEGER NOT NULL, lang TEXT NOT NULL, kind TEXT NOT NULL, text TEXT NOT NULL,
                               source INTEGER NOT NULL, PRIMARY KEY (entity, lang, kind)) WITHOUT ROWID;

            CREATE TABLE mention (verse INTEGER NOT NULL, strong TEXT, occurrence INTEGER, entity INTEGER NOT NULL,
                                  kind TEXT NOT NULL, certainty TEXT NOT NULL, source INTEGER NOT NULL);
            CREATE TABLE passage (entity INTEGER NOT NULL, first INTEGER NOT NULL, last INTEGER NOT NULL,
                                  kind TEXT NOT NULL, certainty TEXT NOT NULL, source INTEGER NOT NULL);
            CREATE TABLE lexeme  (entity INTEGER NOT NULL, strong TEXT NOT NULL, source INTEGER NOT NULL,
                                  PRIMARY KEY (entity, strong)) WITHOUT ROWID;

            CREATE TABLE relation (id INTEGER PRIMARY KEY, subject INTEGER NOT NULL, predicate TEXT NOT NULL,
                                   object INTEGER NOT NULL, role TEXT, seq INTEGER,
                                   certainty TEXT NOT NULL, source INTEGER NOT NULL);
            CREATE TABLE relation_note (relation INTEGER NOT NULL, lang TEXT NOT NULL, text TEXT NOT NULL,
                                        PRIMARY KEY (relation, lang)) WITHOUT ROWID;
            CREATE TABLE attribute (entity INTEGER NOT NULL, key TEXT NOT NULL, value TEXT NOT NULL, lang TEXT,
                                    certainty TEXT NOT NULL, source INTEGER NOT NULL);
            CREATE TABLE location (entity INTEGER NOT NULL, lat REAL NOT NULL, lon REAL NOT NULL,
                                   score INTEGER NOT NULL,
                                   label TEXT, certainty TEXT NOT NULL, source INTEGER NOT NULL);
            CREATE TABLE external_id (entity INTEGER NOT NULL, scheme TEXT NOT NULL, value TEXT NOT NULL,
                                      PRIMARY KEY (entity, scheme, value)) WITHOUT ROWID;

            CREATE TABLE time (entity INTEGER NOT NULL, kind TEXT NOT NULL, sort INTEGER NOT NULL,
                               year_from INTEGER, year_to INTEGER, chronology TEXT,
                               certainty TEXT NOT NULL, source INTEGER NOT NULL);

            CREATE INDEX time_sort       ON time(sort);
            CREATE INDEX time_entity     ON time(entity);
            CREATE INDEX mention_verse   ON mention(verse, strong);
            CREATE INDEX mention_entity  ON mention(entity, verse);
            CREATE INDEX passage_entity  ON passage(entity);
            CREATE INDEX passage_first   ON passage(first);
            CREATE INDEX name_entity     ON name(entity, lang);
            CREATE INDEX name_name       ON name(name COLLATE NOCASE);
            CREATE INDEX lexeme_strong   ON lexeme(strong);
            CREATE INDEX relation_subj   ON relation(subject, predicate);
            CREATE INDEX relation_obj    ON relation(object, predicate);
            CREATE INDEX attribute_ent   ON attribute(entity);
            CREATE INDEX location_ent    ON location(entity);
        """)

        /** That of the format for a language module. */
        private val LANGUAGE_SCHEMA = statements("""
            CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL) WITHOUT ROWID;
            CREATE TABLE name (entity TEXT NOT NULL, kind TEXT NOT NULL, name TEXT NOT NULL);
            CREATE TABLE text (entity TEXT NOT NULL, kind TEXT NOT NULL, text TEXT NOT NULL,
                               PRIMARY KEY (entity, kind)) WITHOUT ROWID;
            CREATE TABLE relation_note (subject TEXT NOT NULL, predicate TEXT NOT NULL, object TEXT NOT NULL,
                                        text TEXT NOT NULL, PRIMARY KEY (subject, predicate, object)) WITHOUT ROWID;
            CREATE TABLE label (entity TEXT NOT NULL, lat REAL NOT NULL, lon REAL NOT NULL, label TEXT NOT NULL);
            CREATE INDEX name_entity ON name(entity);
            CREATE INDEX name_name   ON name(name COLLATE NOCASE);
        """)

        private fun tables(schema: List<String>) =
            schema.filter { it.startsWith("CREATE TABLE ") }.associateBy { it.split(' ')[2] }

        /** The tables of the format, by name. */
        val TABLES = tables(SCHEMA)
        val LANGUAGE_TABLES = tables(LANGUAGE_SCHEMA)

        /** The indexes of the format. */
        val INDEXES = SCHEMA.filter { it.startsWith("CREATE INDEX ") }
        val LANGUAGE_INDEXES = LANGUAGE_SCHEMA.filter { it.startsWith("CREATE INDEX ") }
    }
}
