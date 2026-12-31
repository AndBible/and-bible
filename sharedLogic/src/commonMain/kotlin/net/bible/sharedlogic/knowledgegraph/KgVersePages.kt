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
import net.bible.sharedlogic.knowledgegraph.KgSql.adopted

/** The rows of the pages that start from verses or a word of the original language, and of the start page. */
internal class KgVersePages(private val db: SQLiteConnection, private val texts: KgTexts) {
    private class Mention(val entity: KgEntityRow, val isNaming: Boolean, val certainty: Int, val source: Long)
    private class Passage(
        val entity: KgEntityRow, val verses: KgVerseRange, val kind: String, val certainty: Int, val source: Long,
    )

    /**
     * What the verses from [first] to [last] hold: the function `verse` of the dataset tool's reference reader
     * (`kgtool/lookup.py`).
     */
    fun verses(first: Int, last: Int): KgSections {
        val mentions by lazy {
            mentions("mention.verse BETWEEN ? AND ?", first, last).groupBy { it.entity }.toList().sortedBy { it.first.key }
        }
        val passages by lazy { passages(first, last).groupBy { it.entity } }

        fun mentioned(named: Boolean): KgRows {
            val chosen = mentions.filter { (_, rows) -> rows.any { it.isNaming } == named }
            return KgRowList(
                chosen.map { (entity, rows) ->
                    // A certain pronoun does not make an uncertain name certain.
                    KgRow(entity, certainty = rows.filter { it.isNaming == named }.minOf { it.certainty })
                },
                chosen.flatMapTo(HashSet()) { (_, rows) -> rows.map { it.source } },
            )
        }

        fun overlapping(order: Comparator<KgRow>, belongs: (String) -> Boolean): KgRows {
            val chosen = passages.filterKeys { belongs(it.type) }
            val rows = chosen.map { (entity, rows) ->
                // Everything in the row is about its strongest kind, the certainty too.
                val kind = KgVocabulary.PASSAGE_KINDS.first { kind -> rows.any { it.kind == kind } }
                val ofKind = rows.filter { it.kind == kind }
                KgRow(entity, verses = ofKind.first().verses, role = kind, certainty = ofKind.minOf { it.certainty })
            }
            val sources = chosen.values.flatMapTo(HashSet()) { ofEntity -> ofEntity.map { it.source } }
            return KgRowList(rows.sortedWith(order), sources)
        }

        val strongestFirst = compareBy<KgRow>({ KgVocabulary.PASSAGE_KINDS.indexOf(it.role) }, { it.entity?.key })
        return linkedMapOf(
            "named" to { mentioned(named = true) },
            "referred" to { mentioned(named = false) },
            "events" to { overlapping(byTime(passages.keys.filter { it.type == "event" })) { it == "event" } },
            "themes" to { overlapping(strongestFirst) { it == "theme" } },
            "others" to { overlapping(strongestFirst) { it != "event" && it != "theme" } },
        )
    }

    /** Those without a place in time come last, by key alone. */
    private fun byTime(events: List<KgEntityRow>): Comparator<KgRow> {
        val sorts = KgEvents(db).sorts(events)
        return compareBy({ sorts[it.entity?.id] == null }, { sorts[it.entity?.id] }, { it.entity?.key })
    }

    /** The entities that the word [strong] of [verse] can mean: all that [KgWordLookup] offers, null when it offers none. */
    fun choice(verse: Int, strong: String): KgSections? {
        val offered = KgWordLookup(db).lookup(verse, strong, null)
        if (offered.kind != KgWordResult.Kind.ENTITY && offered.kind != KgWordResult.Kind.CHOICE) return null
        val mentions = mentions("mention.verse = ? AND mention.strong = ?", verse, strong)
        val keys = offered.entities.toSet()
        // As the lookup does: rows that refer to an entity count only when none names one.
        val rows = mentions.filter { it.isNaming }.ifEmpty { mentions }.groupBy { it.entity }.filterKeys { it.key in keys }
        if (rows.isEmpty()) return null
        return mapOf("candidates" to { candidates(rows) })
    }

    private fun candidates(mentions: Map<KgEntityRow, List<Mention>>): KgRows {
        class Everywhere(val count: Long, val firstNaming: Int?)

        val ids = mentions.keys.map { it.id }
        val everywhere = db.queryIds(ids, sql = {
            "SELECT mention.entity, count(DISTINCT mention.verse), " +
                "min(CASE WHEN mention.kind IN (${KgSql.words(KgVocabulary.NAMING_KINDS)}) THEN mention.verse END) " +
                "FROM mention WHERE mention.entity IN ($it) AND ${KgSql.MENTION} GROUP BY mention.entity"
        }) { it.getLong(0) to Everywhere(it.getLong(1), it.longOrNull(2)?.toInt()) }.toMap()
        val sources = db.queryIds(ids, sql = {
            "SELECT DISTINCT mention.source FROM mention WHERE mention.entity IN ($it) AND ${KgSql.MENTION}"
        }) { it.getLong(0) }
        return KgRowList(
            byName(mentions.keys).map { entity ->
                val all = everywhere[entity.id]
                KgRow(
                    entity, certainty = mentions.getValue(entity).minOf { it.certainty },
                    verses = all?.firstNaming?.let { kgVerseRange(it, it) },
                    extra = mapOf("mentions" to (all?.count ?: 0).toString()),
                )
            },
            sources.toSet(),
        )
    }

    /** The entities linked to the word [strong] itself, or null when there are none. */
    fun word(strong: String): KgSections? {
        val rows = db.query(
            "SELECT ${KgSql.entityColumns()}, lexeme.source FROM lexeme JOIN entity ON entity.id = lexeme.entity " +
                "WHERE lexeme.strong = ? AND ${KgSql.knownEntity()}", strong,
        ) { KgSql.entity(it) to it.getLong(3) }
        if (rows.isEmpty()) return null
        return mapOf("entities" to {
            KgRowList(byName(rows.map { it.first }).map { KgRow(it) }, rows.mapTo(HashSet()) { it.second })
        })
    }

    fun typeCounts(): List<KgTypeCount> =
        db.query(
            "SELECT entity.type, count(*) FROM entity WHERE ${KgSql.knownEntity()} GROUP BY entity.type " +
                "ORDER BY entity.type"
        ) { KgTypeCount(it.getText(0), it.getLong(1).toInt()) }

    fun start(): KgSections = mapOf("themes" to {
        val top = db.query(
            "SELECT ${KgSql.entityColumns()} FROM entity WHERE entity.type = 'theme' AND ${KgSql.knownEntity()} " +
                "AND NOT EXISTS (" +
                "SELECT 1 FROM relation JOIN entity wider ON wider.id = relation.object " +
                "WHERE relation.subject = entity.id " +
                "AND relation.object <> entity.id AND relation.predicate = 'broader' AND ${adopted("relation")} " +
                "AND ${KgSql.knownEntity("wider")})"
        ) { KgSql.entity(it) }
        KgRowList(byName(top).map { KgRow(it) }, emptySet())
    })

    private fun byName(entities: Collection<KgEntityRow>): List<KgEntityRow> {
        texts.loadNames(entities)
        return entities.distinct().sortedWith(texts.byName)
    }

    /** One row for each entity, way of mentioning, certainty and source. */
    private fun mentions(where: String, vararg arguments: Any): List<Mention> = db.query(
        "SELECT DISTINCT ${KgSql.entityColumns()}, mention.kind IN (${KgSql.words(KgVocabulary.NAMING_KINDS)}), " +
            "${KgSql.certainty("mention")}, " +
            "mention.source FROM mention JOIN entity ON entity.id = mention.entity WHERE $where " +
            "AND ${KgSql.MENTION} AND ${KgSql.knownEntity()}",
        *arguments,
    ) { Mention(KgSql.entity(it), it.getLong(3) != 0L, it.getLong(4).toInt(), it.getLong(5)) }

    /** Those that share a verse with the range, in the order of the Bible. */
    private fun passages(first: Int, last: Int): List<Passage> = db.query(
        "SELECT ${KgSql.entityColumns()}, passage.first, passage.last, passage.kind, " +
            "${KgSql.certainty("passage")}, passage.source " +
            "FROM passage JOIN entity ON entity.id = passage.entity WHERE passage.first <= ? AND passage.last >= ? " +
            "AND passage.kind IN (${KgSql.words(KgVocabulary.PASSAGE_KINDS)}) AND ${adopted("passage")} " +
            "AND ${KgSql.VALID_PASSAGE} " +
            "AND ${KgSql.knownEntity()} ORDER BY passage.first, passage.last, passage.source",
        last, first,
    ) {
        val verses = kgVerseRange(it.getLong(3).toInt(), it.getLong(4).toInt())
        Passage(KgSql.entity(it), verses, it.getText(5), it.getLong(6).toInt(), it.getLong(7))
    }
}
