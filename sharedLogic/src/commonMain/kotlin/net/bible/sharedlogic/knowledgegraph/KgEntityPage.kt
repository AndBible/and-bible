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

/** The data of an entity's page. */
internal class KgEntityPage(private val db: SQLiteConnection, private val texts: KgTexts, private val entity: KgEntityRow) {
    private val relations = KgRelations(db, texts, entity)

    val sections: KgSections = buildMap {
        for (id in RELATIONS_BEFORE_TIME) put(id) { relations.rows(id) }
        put("time", ::time)
        for (id in RELATIONS_AFTER_TIME) put(id) { relations.rows(id) }
        put("words", ::words)
        put("tagged") { relations.rows("tagged") }
        for (kind in KgVocabulary.PASSAGE_KINDS) put("passages.$kind") { passages(kind) }
        put("locations", ::locations)
        put("mentions") { mentions }
    }

    private val mentions by lazy { KgMentionRows(db, entity) }

    fun page(assembler: KgPageAssembler): KgPage {
        val originalNames = texts.originalNames(entity)
        val (aliases, aliasSources) = texts.aliases(entity)
        val summary = texts.summary(entity)
        val description = texts.description(entity)
        val (facts, factSources) = facts()
        val (themePaths, pathSources) = relations.themePaths()
        val pathEntities = themePaths.flatten()
        val pathRefs = texts.refs(pathEntities)
        val name = texts.name(entity)
        val content = assembler.assemble(sections)
        val sources = content.sources + factSources + pathSources + texts.refSources(pathEntities.distinct()) +
            originalNames.map { it.source } + aliasSources + listOfNotNull(name, summary, description).flatMap { it.sources }
        return KgPage.Entity(
            key = entity.key, entityType = entity.type, name = name.text,
            originalNames = originalNames.map { it.name }, aliases = aliases,
            summary = summary?.text, description = description?.text, facts = facts,
            themePaths = themePaths.map { path -> path.map { pathRefs.getValue(it) } },
            mentionBooks = mentions.books, sections = content.sections, sources = assembler.sources(sources),
        )
    }

    private class Attribute(val key: String, val value: String, val lang: String?, val certainty: Int, val source: Long)

    /** The facts and the ids of their sources. */
    private fun facts(): Pair<List<KgFact>, Set<Long>> {
        val rows = db.query(
            "SELECT attribute.key, attribute.value, ${KgSql.bounded("attribute.lang", KgSql.MAX_WORD)}, " +
                "${KgSql.certainty("attribute")}, " +
                "attribute.source FROM attribute WHERE attribute.entity = ? " +
                "AND ${KgSql.filled("attribute.key", KgSql.MAX_KEY)} " +
                "AND ${KgSql.filled("attribute.value", KgSql.MAX_NAME)} " +
                "AND (attribute.lang IS NULL OR octet_length(attribute.lang) <= ${KgSql.MAX_WORD})",
            entity.id,
        ) { Attribute(it.getText(0), it.getText(1), it.textOrNull(2), it.getLong(3).toInt(), it.getLong(4)) }
        val sources = HashSet<Long>()
        val facts = rows.groupBy { it.key }.toList().sortedBy { it.first }.flatMap { (key, ofKey) ->
            val (other, adopted) = ofKey.partition { it.certainty == KgCertainty.ALTERNATIVE }
            val shown = inUserLanguage(adopted)
            if (shown.isEmpty()) return@flatMap emptyList()
            val alternatives = inUserLanguage(other)
            (shown + alternatives).mapTo(sources) { it.source }
            val alternativeValues = alternatives.map { it.value }.distinct().sorted().take(MAX_ALTERNATIVES)
            shown.groupBy { it.value }.toList().sortedBy { it.first }.map { (value, same) ->
                KgFact(key, value, KgCertainty.word(same.minOf { it.certainty }), alternativeValues)
            }
        }
        return facts.take(MAX_FACTS) to sources
    }

    /** Values without a language, and prose in the best language that there is. */
    private fun inUserLanguage(rows: List<Attribute>) =
        rows.filter { it.lang == null } + texts.inBestLanguage(rows) { it.lang }

    private fun time(): KgRows {
        class Time(
            val kind: String, val sort: Long, val from: Long, val to: Long, val chronology: String?, val certainty: Int,
            val source: Long,
        )

        // The format: all years that are not alternative come from the one system that `meta` names.
        val ofModule by lazy {
            db.query("SELECT value FROM meta WHERE key = 'chronology' AND ${KgSql.filled("value", KgSql.MAX_NAME)}") {
                it.getText(0)
            }.firstOrNull()?.ifBlank { null }
        }
        val (others, adopted) = db.query(
            "SELECT time.kind, time.sort, coalesce(time.year_from, time.year_to), coalesce(time.year_to, " +
                "time.year_from), " +
                "${KgSql.bounded("time.chronology", KgSql.MAX_NAME)}, ${KgSql.certainty("time")}, time.source " +
                "FROM time " +
                "WHERE time.entity = ? AND time.kind IN (${KgSql.words(TIME_KINDS)}) " +
                "AND coalesce(time.year_from, time.year_to) IS NOT NULL AND time.certainty IS NOT NULL",
            entity.id,
        ) {
            Time(
                it.getText(0), it.getLong(1), it.getLong(2), it.getLong(3), it.textOrNull(4)?.ifBlank { null },
                it.getLong(5).toInt(), it.getLong(6),
            )
        }.sortedWith(compareBy(
            { TIME_KINDS.indexOf(it.kind) }, { it.sort }, { it.from }, { it.to }, { it.chronology.orEmpty() },
            { it.certainty },
        )).partition { it.certainty == KgCertainty.ALTERNATIVE }
        val otherYears = others.groupBy { KgOtherYears(it.kind, it.from, it.to, it.chronology) }.entries
            .sortedWith(compareBy(
                { TIME_KINDS.indexOf(it.key.role) }, { it.key.yearFrom }, { it.key.yearTo }, { it.key.chronology.orEmpty() },
            ))
            .groupBy { it.key.role }.values.flatMap { it.take(MAX_ALTERNATIVES) }
        return KgRowList(
            adopted.map {
                KgRow(role = it.kind, certainty = it.certainty, extra = buildMap {
                    put("yearFrom", it.from.toString())
                    put("yearTo", it.to.toString())
                    (it.chronology ?: ofModule)?.let { name -> put("chronology", name) }
                })
            },
            (adopted + otherYears.flatMap { it.value }).mapTo(HashSet()) { it.source },
            otherYears = otherYears.map { it.key },
        )
    }

    private fun words(): KgRows {
        val rows = db.query(
            "SELECT lexeme.strong, lexeme.source FROM lexeme WHERE lexeme.entity = ? " +
                "AND ${KgSql.filled("lexeme.strong", KgSql.MAX_WORD)}",
            entity.id,
        ) { KgStrongs.normalise(it.getText(0)) to it.getLong(1) }.filter { it.first != null }
        // Shorter numbers are smaller ones.
        val numbers = rows.mapNotNull { it.first }.distinct().sortedWith(compareBy({ it.first() }, { it.length }, { it }))
        return KgRowList(numbers.map { KgRow(label = it) }, rows.mapTo(HashSet()) { it.second })
    }

    private fun passages(kind: String): KgRows {
        val rows = db.query(
            "SELECT passage.first, passage.last, min(${KgSql.certainty("passage")}) FROM passage WHERE $PASSAGES " +
                "GROUP BY passage.first, passage.last ORDER BY passage.first, passage.last",
            entity.id, kind,
        ) { KgRow(verses = kgVerseRange(it.getLong(0).toInt(), it.getLong(1).toInt()), certainty = it.getLong(2).toInt()) }
        val sources = db.query("SELECT DISTINCT passage.source FROM passage WHERE $PASSAGES", entity.id, kind) {
            it.getLong(0)
        }
        return KgRowList(rows, sources.toSet())
    }

    private fun locations(): KgRows {
        class Location(val row: KgRow, val sources: List<Long>)

        val translated = texts.locationLabels(entity)
        val rows = db.query(
            "SELECT location.lat, location.lon, location.score, ${KgSql.bounded("location.label", KgSql.MAX_NAME)}, " +
                "${KgSql.certainty("location")}, location.source FROM location WHERE location.entity = ? " +
                "AND ${adopted("location")} " +
                "AND location.lat BETWEEN -90 AND 90 AND location.lon BETWEEN -180 AND 180 " +
                "ORDER BY location.score DESC, location.label, location.lat, location.lon, location.source",
            entity.id,
        ) {
            val translation = translated[it.getDouble(0) to it.getDouble(1)]
            val label = translation ?: it.textOrNull(3)?.ifBlank { null }
            Location(KgRow(label = label, certainty = it.getLong(4).toInt(), extra = mapOf(
                "lat" to it.getDouble(0).toString(), "lon" to it.getDouble(1).toString(),
                "score" to it.getLong(2).toString(),
            )), listOfNotNull(it.getLong(5), KgTexts.MODULE.takeIf { translation != null }))
        }
        return KgRowList(rows.map { it.row }, rows.flatMapTo(HashSet()) { it.sources })
    }

    private companion object {
        val RELATIONS_BEFORE_TIME = listOf(
            "family.father", "family.mother", "family.partners", "family.children", "family.siblings", "family.kin",
            "sameAs", "memberOf", "members", "places", "people", "partOf", "parts", "events", "participants",
            "location", "before", "after",
        )
        val RELATIONS_AFTER_TIME = listOf("themes", "broader", "narrower", "related", "contrast")

        /** No entity has nearly as many. Every fact repeats the alternatives of its key, so both numbers are limited. */
        const val MAX_FACTS = 500
        const val MAX_ALTERNATIVES = 50

        /** In the order of a life. */
        val TIME_KINDS = listOf("birth", "event", "death")

        val PASSAGES = "passage.entity = ? AND passage.kind = ? AND ${adopted("passage")} AND ${KgSql.VALID_PASSAGE}"
    }
}

/** The verses that mention [entity], one row for each. There can be thousands, so only those asked for are read. */
private class KgMentionRows(private val db: SQLiteConnection, private val entity: KgEntityRow) : KgRows {
    /** In the order of the format's books, which is that of the rows. */
    val books: List<KgBookCount> = db.query(
        "SELECT mention.verse / 1000000 AS book, count(DISTINCT mention.verse) FROM mention WHERE $MENTIONS " +
            "GROUP BY book ORDER BY book",
        entity.id,
    ) { it.getLong(0).toInt() to it.getLong(1).toInt() }.let { counts ->
        var offset = 0
        counts.map { (book, count) -> KgBookCount(KgVerseCodes.BOOKS[book - 1], count, offset).also { offset += count } }
    }

    override val total = books.sumOf { it.count }
    override val notes = emptyList<String>()
    override val entities = emptyList<KgEntityRow>()
    override val sources by lazy {
        db.query("SELECT DISTINCT mention.source FROM mention WHERE $MENTIONS", entity.id) { it.getLong(0) }.toSet()
    }

    override fun slice(offset: Int, limit: Int): List<KgRow> = db.query(
        // The certainty of the names, when there are any: a certain pronoun does not make an uncertain name certain.
        "SELECT mention.verse, max($IS_NAMING), " +
            "coalesce(min(CASE WHEN $IS_NAMING THEN ${KgSql.certainty("mention")} END), " +
            "min(${KgSql.certainty("mention")})) " +
            "FROM mention WHERE $MENTIONS GROUP BY mention.verse ORDER BY mention.verse LIMIT ? OFFSET ?",
        entity.id, limit, offset,
    ) {
        val verse = it.getLong(0).toInt()
        val isNaming = it.getLong(1) != 0L
        KgRow(verses = kgVerseRange(verse, verse), role = if (isNaming) null else "referred", certainty = it.getLong(2).toInt())
    }

    private companion object {
        val IS_NAMING = "mention.kind IN (${KgSql.words(KgVocabulary.NAMING_KINDS)})"
        val MENTIONS = "mention.entity = ? AND ${KgSql.MENTION}"
    }
}
