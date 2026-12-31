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

    /** A new database [name]: the tables of the format, with those in [tables] made as given there (null: not at all), and [sql]. */
    fun database(
        name: String,
        meta: Map<String, String?> = emptyMap(),
        tables: Map<String, String?> = emptyMap(),
        sql: List<String> = emptyList(),
    ): Path = (root / name).also { path ->
        openSqlite(path.toString()).use { db ->
            db.execSQL("BEGIN")
            (TABLES + tables).values.filterNotNull().forEach(db::execSQL)
            if ("meta" !in tables) (META + meta).forEach { (key, value) ->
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

        /** Those of the format, by name. */
        val TABLES = listOf(
            "meta (key TEXT PRIMARY KEY, value TEXT NOT NULL) WITHOUT ROWID",
            "source (id INTEGER PRIMARY KEY, key TEXT NOT NULL UNIQUE, title TEXT NOT NULL, licence TEXT NOT NULL, url TEXT, " +
                "attribution TEXT NOT NULL)",
            "entity (id INTEGER PRIMARY KEY, key TEXT NOT NULL UNIQUE, type TEXT NOT NULL, gender TEXT)",
            "name (entity INTEGER NOT NULL, lang TEXT NOT NULL, kind TEXT NOT NULL, name TEXT NOT NULL, strong TEXT, " +
                "source INTEGER NOT NULL)",
            "text (entity INTEGER NOT NULL, lang TEXT NOT NULL, kind TEXT NOT NULL, text TEXT NOT NULL, source INTEGER NOT NULL, " +
                "PRIMARY KEY (entity, lang, kind)) WITHOUT ROWID",
            "mention (verse INTEGER NOT NULL, strong TEXT, occurrence INTEGER, entity INTEGER NOT NULL, kind TEXT NOT NULL, " +
                "certainty TEXT NOT NULL, source INTEGER NOT NULL)",
            "passage (entity INTEGER NOT NULL, first INTEGER NOT NULL, last INTEGER NOT NULL, kind TEXT NOT NULL, " +
                "certainty TEXT NOT NULL, source INTEGER NOT NULL)",
            "lexeme (entity INTEGER NOT NULL, strong TEXT NOT NULL, source INTEGER NOT NULL, PRIMARY KEY (entity, strong)) WITHOUT ROWID",
            "relation (id INTEGER PRIMARY KEY, subject INTEGER NOT NULL, predicate TEXT NOT NULL, object INTEGER NOT NULL, role TEXT, " +
                "seq INTEGER, certainty TEXT NOT NULL, source INTEGER NOT NULL)",
            "relation_note (relation INTEGER NOT NULL, lang TEXT NOT NULL, text TEXT NOT NULL, PRIMARY KEY (relation, lang)) WITHOUT ROWID",
            "attribute (entity INTEGER NOT NULL, key TEXT NOT NULL, value TEXT NOT NULL, lang TEXT, certainty TEXT NOT NULL, " +
                "source INTEGER NOT NULL)",
            "location (entity INTEGER NOT NULL, lat REAL NOT NULL, lon REAL NOT NULL, score INTEGER NOT NULL, label TEXT, " +
                "certainty TEXT NOT NULL, source INTEGER NOT NULL)",
            "external_id (entity INTEGER NOT NULL, scheme TEXT NOT NULL, value TEXT NOT NULL, PRIMARY KEY (entity, scheme, value)) " +
                "WITHOUT ROWID",
            "time (entity INTEGER NOT NULL, kind TEXT NOT NULL, sort INTEGER NOT NULL, year_from INTEGER, year_to INTEGER, " +
                "chronology TEXT, certainty TEXT NOT NULL, source INTEGER NOT NULL)",
        ).associate { it.substringBefore(' ') to "CREATE TABLE $it" }
    }
}
