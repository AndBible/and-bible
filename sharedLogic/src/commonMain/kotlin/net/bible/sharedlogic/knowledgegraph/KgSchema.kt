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

/** What a file of the format must have, whatever else there is in it. */
internal class KgSchema(
    /** The tables of the format and their columns. A file can have more of both. */
    val columns: Map<String, String>,
    /**
     * The primary keys that a file must have. A lookup is a join by `id`, or takes the rows of many ids; when an id has
     * thousands of rows, or finding them takes a look at the whole table, a small file could keep the app busy for ever.
     */
    val keys: Map<String, List<String>>,
    /** The columns by which rows are looked up for many ids: each must be the first one of an index, as the format says. */
    val indexed: Map<String, List<String>>,
    /**
     * The other columns with which an index or a key of the format begins. An index that begins with any other column of the
     * format is refused: SQLite, which knows nothing of the numbers of rows, may take it in place of the one by id, and then reads
     * for example all names of a kind for every few ids.
     */
    val alsoIndexed: Map<String, List<String>>,
    /** Columns without repeated values. */
    val unique: Map<String, String>,
    /** The type of the columns in [indexed], and of the first one of each of the [keys]. */
    val idType: String,
) {
    companion object {
        /** A base module, whose rows name entities by numbers. */
        val BASE = KgSchema(
            columns = mapOf(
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
            ),
            keys = mapOf(
                "source" to listOf("id"),
                "entity" to listOf("id"),
                "relation" to listOf("id"),
                "text" to listOf("entity", "lang", "kind"),
                "relation_note" to listOf("relation", "lang"),
            ),
            indexed = mapOf(
                "name" to listOf("entity"),
                "mention" to listOf("entity"),
                "passage" to listOf("entity"),
                "time" to listOf("entity"),
                "relation" to listOf("subject", "object"),
            ),
            alsoIndexed = mapOf(
                "meta" to listOf("key"),
                "source" to listOf("key"),
                "entity" to listOf("key"),
                "name" to listOf("name"),
                "mention" to listOf("verse"),
                "passage" to listOf("first"),
                "lexeme" to listOf("entity", "strong"),
                "attribute" to listOf("entity"),
                "location" to listOf("entity"),
                "external_id" to listOf("entity"),
                "time" to listOf("sort"),
            ),
            unique = mapOf("entity" to "key"),
            idType = "INTEGER",
        )

        /** A language module, whose rows name entities by their keys. `label` has no index: it is read for one place at a time. */
        val LANGUAGE = KgSchema(
            columns = mapOf(
                "meta" to "key, value",
                "name" to "entity, kind, name",
                "text" to "entity, kind, text",
                "relation_note" to "subject, predicate, object, text",
                "label" to "entity, lat, lon, label",
            ),
            keys = mapOf(
                "text" to listOf("entity", "kind"),
                "relation_note" to listOf("subject", "predicate", "object"),
            ),
            indexed = mapOf("name" to listOf("entity")),
            alsoIndexed = mapOf("meta" to listOf("key"), "name" to listOf("name"), "label" to listOf("entity")),
            unique = emptyMap(),
            idType = "TEXT",
        )
    }
}
