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

import net.bible.sharedlogic.platform.KnowledgeGraphAddon
import net.bible.sharedlogic.platform.KnowledgeGraphLanguageAddon

/** A small graph in the making: entities are named by their keys, and have ids in the order in which they are first used. */
class KgTestGraph {
    private val ids = LinkedHashMap<String, Int>()
    private val sql = ArrayList<String>()
    private var relations = 0

    private fun quoted(value: Any?) = when (value) {
        null -> "NULL"
        is Number -> "$value"
        else -> "'${value.toString().replace("'", "''")}'"
    }

    fun insert(table: String, vararg values: Any?) {
        sql += "INSERT INTO $table VALUES (${values.joinToString { quoted(it) }})"
    }

    private fun id(key: String): Int = ids.getOrPut(key) { ids.size + 1 }

    /** With the primary English [name], when there is one. */
    fun entity(key: String, name: String? = key.substringAfter(':')) {
        insert("entity", id(key), key, key.substringBefore(':'), null)
        if (name != null) name(key, name)
    }

    fun name(entity: String, name: String, lang: String = "en", kind: String = "primary", strong: String? = null, source: Int = 1) =
        insert("name", id(entity), lang, kind, name, strong, source)

    fun text(entity: String, text: String, lang: String = "en", kind: String = "summary", source: Int = 1) =
        insert("text", id(entity), lang, kind, text, source)

    fun mention(
        verse: Int, entity: String, strong: String? = null, kind: String = "name", certainty: String = "stated", source: Int = 1,
    ) = insert("mention", verse, strong, null, id(entity), kind, certainty, source)

    fun passage(entity: String, first: Int, last: Int, kind: String = "primary", certainty: String = "stated", source: Int = 1) =
        insert("passage", id(entity), first, last, kind, certainty, source)

    fun relation(
        subject: String, predicate: String, target: String, role: String? = null, seq: Int? = null, certainty: String = "stated",
        note: String? = null, source: Int = 1,
    ) {
        insert("relation", ++relations, id(subject), predicate, id(target), role, seq, certainty, source)
        if (note != null) insert("relation_note", relations, "en", note)
    }

    fun time(
        entity: String, sort: Int, year: Int? = null, kind: String = "event", certainty: String = "stated", source: Int = 1,
        chronology: String? = null,
    ) = insert("time", id(entity), kind, sort, year, year, chronology, certainty, source)

    fun attribute(entity: String, key: String, value: String, lang: String? = null, certainty: String = "stated", source: Int = 1) =
        insert("attribute", id(entity), key, value, lang, certainty, source)

    fun location(entity: String, score: Int, label: String?, lat: Any = 1.5, lon: Any = 2.5, certainty: String = "stated") =
        insert("location", id(entity), lat, lon, score, label, certainty, 1)

    fun lexeme(entity: String, strong: String, source: Int = 1) = insert("lexeme", id(entity), strong, source)

    fun open(
        files: KgTestFiles, name: String = "graph.sqlite3", meta: Map<String, String?> = emptyMap(),
        languages: List<KnowledgeGraphLanguageAddon> = emptyList(),
    ): KnowledgeGraph {
        for (source in 1..9) insert("source", source, "s$source", "Source $source", "CC0", "https://example.org/$source", "By $source")
        val path = files.database(name, meta, sql = sql)
        return KnowledgeGraphService(languages = { languages }) { listOf(KnowledgeGraphAddon("Graph", path.toString())) }
            .also { check(it.refresh()) }
    }
}

fun KnowledgeGraph.entityPage(key: String, lang: String = "en"): KgPage.Entity = page(KgKey.Entity(key), lang) as KgPage.Entity

fun KgPage.Entity.section(id: String): KgSection? = sections.singleOrNull { it.id == id }
fun KgSection?.keys(): List<String?> = this?.items.orEmpty().map { it.ref?.key }
fun KgSection?.keysAndRoles(): List<Pair<String?, String?>> = this?.items.orEmpty().map { it.ref?.key to it.role }
