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
import net.bible.sharedcore.util.languageTagFallbacks
import net.bible.sharedlogic.platform.KnowledgeGraphLanguageAddon

/** A usable language module of the graph in use. */
internal class KgLanguageModule private constructor(val addon: KnowledgeGraphLanguageAddon, val database: KgDatabase) {
    private val tag = normalised(addon.lang)

    fun isSameAs(other: KgLanguageModule) = addon == other.addon && database.stamp == other.database.stamp

    companion object {
        /** Null when the file is unusable, or was made for another graph or language than the add-on says. */
        fun open(addon: KnowledgeGraphLanguageAddon): KgLanguageModule? {
            val database = KgDatabase.open(addon.file, schema = KgSchema.LANGUAGE) ?: return null
            val isAsSaid = database.meta.forInitials.equals(addon.forInitials, ignoreCase = true) &&
                database.meta.lang?.let(::normalised) == normalised(addon.lang)
            return if (isAsSaid) KgLanguageModule(addon, database) else null
        }

        /** The one of [modules] for the first of the [languageTagFallbacks] of [lang] that has any; of several the first. */
        fun choose(modules: List<KgLanguageModule>, lang: String): KgLanguageModule? =
            languageTagFallbacks(normalised(lang)).firstNotNullOfOrNull { tag -> modules.firstOrNull { it.tag == tag } }

        /** Language tags are the same in any letter case. */
        private fun normalised(lang: String) = lang.trim().replace('_', '-').lowercase()
    }
}

/**
 * The texts in the database [db] of the language module [addon], which names entities by their keys. Rows for what the base does
 * not have are never asked for.
 */
internal class KgLanguage(private val db: SQLiteConnection, addon: KnowledgeGraphLanguageAddon) {
    private val lang = addon.lang.replace('_', '-')

    /** The module itself as a source. The prefix keeps its key apart from those of the graph. */
    val source = KgSource("module:${addon.initials}", addon.credit.title, addon.credit.licence, null, addon.credit.attribution)

    /** The display names of the entities [keys] that have one here. */
    fun primaryNames(keys: Collection<String>): Map<String, String> = queryKeys(keys, sql = {
        KgSql.firstOfEach(
            "name.entity, name.name", of = "name.entity", order = "name.name",
            from = "name WHERE name.entity IN ($it) AND name.kind = 'primary' AND ${KgSql.filled("name.name", KgSql.MAX_NAME)}",
        )
    }) { it.getText(0) to it.getText(1) }.firstOfEach()

    /** The aliases and titles of the entity [key]. */
    fun otherNames(key: String): List<KgName> = db.query(
        "SELECT DISTINCT name.name, name.kind FROM name WHERE name.entity = ? AND name.kind IN ('alias', 'title') " +
            "AND ${KgSql.filled("name.name", KgSql.MAX_NAME)}", key,
    ) { KgName(it.getText(0), lang, it.getText(1), strong = null) }

    /** All names, by the key of the entity. */
    fun allNames(): Map<String, List<String>> = db.query(
        "SELECT name.entity, name.name FROM name WHERE name.kind IN ('primary', 'alias', 'title') " +
            "AND octet_length(name.entity) <= ${KgSql.MAX_KEY} AND ${KgSql.filled("name.name", KgSql.MAX_NAME)}"
    ) { it.getText(0) to it.getText(1) }.groupBy({ it.first }, { it.second })

    /** The texts of the [kind] of the entities [keys] that have one here. */
    fun texts(keys: Collection<String>, kind: String): Map<String, String> = queryKeys(keys, kind, sql = {
        "SELECT text.entity, text.text FROM text WHERE text.entity IN ($it) AND text.kind = ? " +
            "AND ${KgSql.filled("text.text", KgSql.MAX_TEXT)}"
    }) { it.getText(0) to it.getText(1) }.firstOfEach()

    /** Those of the entities [keys] that have a text of the [kind] here, without reading it. */
    fun withText(keys: Collection<String>, kind: String): Set<String> = queryKeys(keys, kind, sql = {
        "SELECT text.entity FROM text WHERE text.entity IN ($it) AND text.kind = ? AND ${KgSql.filled("text.text", KgSql.MAX_TEXT)}"
    }) { it.getText(0) }.toSet()

    /** The notes of [relations] by the id of the relation. A note is of all relations between the same two in the same way. */
    fun relationNotes(relations: Collection<KgRelation>): Map<Long, String> {
        val notes = queryKeys(relations.map { it.subject.key }, sql = {
            "SELECT relation_note.subject, relation_note.predicate, relation_note.object, relation_note.text " +
                "FROM relation_note WHERE relation_note.subject IN ($it) " +
                "AND octet_length(relation_note.predicate) <= ${KgSql.MAX_WORD} " +
                "AND octet_length(relation_note.object) <= ${KgSql.MAX_KEY} " +
                "AND ${KgSql.filled("relation_note.text", KgSql.MAX_TEXT)}"
        }) { Triple(it.getText(0), it.getText(1), it.getText(2)) to it.getText(3) }.toMap()
        return buildMap {
            for (relation in relations) {
                notes[Triple(relation.subject.key, relation.predicate, relation.target.key)]?.let { put(relation.id, it) }
            }
        }
    }

    /**
     * The names of the positions of the places [keys], by the key of the place, then by latitude and longitude. The table has
     * no index, so they are read for all places at once.
     */
    fun labels(keys: Collection<String>): Map<String, Map<Pair<Double, Double>, String>> = queryKeys(keys, sql = {
        "SELECT label.entity, label.lat, label.lon, label.label FROM label WHERE label.entity IN ($it) " +
            "AND label.lat BETWEEN -90 AND 90 AND label.lon BETWEEN -180 AND 180 " +
            "AND ${KgSql.filled("label.label", KgSql.MAX_NAME)} ORDER BY label.label"
    }) { it.getText(0) to ((it.getDouble(1) to it.getDouble(2)) to it.getText(3)) }
        .groupBy({ it.first }, { it.second }).mapValues { it.value.firstOfEach() }

    private fun <K> List<Pair<K, String>>.firstOfEach(): Map<K, String> = distinctBy { it.first }.toMap()

    /** As [queryIds] with keys; [arguments] come after them in the query. */
    private fun <T> queryKeys(
        keys: Collection<String>, vararg arguments: Any, sql: (marks: String) -> String, row: (SQLiteStatement) -> T,
    ): List<T> = keys.distinct().chunked(KgSql.CHUNK).flatMap { some ->
        db.query(sql(some.joinToString { "?" }), *some.toTypedArray(), *arguments, row = row)
    }
}
