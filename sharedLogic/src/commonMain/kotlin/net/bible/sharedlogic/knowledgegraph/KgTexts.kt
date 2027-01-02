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
import net.bible.sharedcore.util.languageTagFallbacks

/** A text for the user. [source] is the id of its source; of a [translated] one, that of the text that it replaces. */
internal class KgText(val text: String, private val source: Long?, private val translated: Boolean = false) {
    val sources: List<Long> get() = listOfNotNull(source, KgTexts.MODULE.takeIf { translated })

    /** [translation] of the language module in place of this text. */
    fun translatedAs(translation: String) = KgText(translation, source, translated = true)
}

/** A row of `name`, with the ids of its entity and source. */
internal class KgNameRow(val entity: Long, val name: KgName, val source: Long)

/**
 * The names and texts of a graph in the language [lang] of the user, a BCP 47 tag. What is missing in it is taken from the
 * shorter forms of the tag (`zh-Hant-TW`: `zh-Hant`, `zh`), then from English. Every choice of a language is made here.
 *
 * A text of the language module [module] comes before all of them. It is a translation, so its sources are that of the text that
 * it replaces and the module itself, whose id is [MODULE].
 */
internal class KgTexts(private val db: SQLiteConnection, lang: String, private val module: KgLanguage? = null) {
    /** The languages to look in, the best first. */
    private val languages: List<String> = (languageTagFallbacks(lang) + "en").distinct()

    private val languageMarks = languages.joinToString { "?" }
    private val languageArguments = languages.toTypedArray()

    private val names = HashMap<KgEntityRow, KgText>()
    private val summaries = HashMap<KgEntityRow, KgText?>()

    /** Those of [rows] that are in the best language that any of them is in. */
    fun <T> inBestLanguage(rows: List<T>, language: (T) -> String?): List<T> =
        languages.firstNotNullOfOrNull { wanted -> rows.filter { language(it) == wanted }.ifEmpty { null } }.orEmpty()

    /** Reads the display names of [entities] at once, so that [name] does not read them one by one. */
    fun loadNames(entities: Collection<KgEntityRow>) {
        val missing = entities.filterTo(LinkedHashSet()) { it !in names }
        val rows = db.queryIds(missing.map { it.id }, *languageArguments, sql = { ids ->
            KgSql.firstOfEach(
                "name.entity, name.lang, name.name, name.source", of = "name.entity, name.lang", order = "name.name, name.source",
                from = "name WHERE name.entity IN ($ids) AND name.kind = 'primary' AND name.lang IN ($languageMarks) " +
                    "AND ${KgSql.filled("name.name", KgSql.MAX_NAME)}",
            )
        }) { NamedText(it.getLong(0), it.getText(1), KgText(it.getText(2), it.getLong(3))) }.groupBy { it.entity }
        val translated = module?.primaryNames(missing.map { it.key }).orEmpty()
        for (entity in missing) {
            val best = inBestLanguage(rows[entity.id].orEmpty()) { it.lang }.firstOrNull()?.text ?: KgText(entity.key, source = null)
            names[entity] = translated[entity.key]?.let { best.translatedAs(it) } ?: best
        }
    }

    private class NamedText(val entity: Long, val lang: String, val text: KgText)

    /** The display name: a primary name, or else the key. An alias or a title never stands in. */
    fun name(entity: KgEntityRow): KgText {
        if (entity !in names) loadNames(listOf(entity))
        return names.getValue(entity)
    }

    /** By display name, then by key. [loadNames] first. */
    val byName: Comparator<KgEntityRow> = Comparator { a, b ->
        compareValuesBy(a, b, { name(it).text.lowercase() }, { name(it).text }, { it.key })
    }

    /** Links to [entities]; the texts are read at once. */
    fun refs(entities: Collection<KgEntityRow>): Map<KgEntityRow, KgRef> {
        loadNames(entities)
        val missing = entities.filterTo(LinkedHashSet()) { it !in summaries }
        val rows = texts(missing, "summary")
        for (entity in missing) summaries[entity] = rows[entity.id]
        return entities.associateWith { KgRef(it.key, it.type, name(it).text, summaries[it]?.text) }
    }

    fun summary(entity: KgEntityRow): KgText? = texts(listOf(entity), "summary")[entity.id]
    fun description(entity: KgEntityRow): KgText? = texts(listOf(entity), "description")[entity.id]

    private fun texts(entities: Collection<KgEntityRow>, kind: String): Map<Long, KgText> {
        val ofBase = baseTexts(entities, kind)
        val translated = module?.texts(entities.map { it.key }, kind).orEmpty()
        return ofBase + entities.mapNotNull { entity ->
            translated[entity.key]?.let { entity.id to (ofBase[entity.id]?.translatedAs(it) ?: KgText(it, source = null, translated = true)) }
        }
    }

    private fun baseTexts(entities: Collection<KgEntityRow>, kind: String): Map<Long, KgText> =
        db.queryIds(entities.map { it.id }, kind, *languageArguments, sql = { ids ->
            "SELECT text.entity, text.lang, text.text, text.source FROM text WHERE text.entity IN ($ids) " +
                "AND text.kind = ? " +
                "AND text.lang IN ($languageMarks) AND ${KgSql.filled("text.text", KgSql.MAX_TEXT)} ORDER BY text.text"
        }) { NamedText(it.getLong(0), it.getText(1), KgText(it.getText(2), it.getLong(3))) }
            .groupBy { it.entity }
            .mapValues { (_, rows) -> inBestLanguage(rows) { it.lang }.first().text }

    /** The ids of the sources of the links to [entities], without reading the summaries themselves. */
    fun refSources(entities: Collection<KgEntityRow>): Set<Long> {
        loadNames(entities)
        val summaries = db.queryIds(entities.map { it.id }, *languageArguments, sql = { ids ->
            "SELECT text.entity, text.lang, text.source FROM text WHERE text.entity IN ($ids) " +
                "AND text.kind = 'summary' " +
                "AND text.lang IN ($languageMarks) AND ${KgSql.filled("text.text", KgSql.MAX_TEXT)}"
        }) { Triple(it.getLong(0), it.getText(1), it.getLong(2)) }.groupBy { it.first }
        return buildSet {
            entities.forEach { entity -> addAll(name(entity).sources) }
            if (module?.withText(entities.map { it.key }, "summary").orEmpty().isNotEmpty()) add(MODULE)
            summaries.values.forEach { rows -> inBestLanguage(rows) { it.second }.mapTo(this) { it.third } }
        }
    }

    /** The names in the original languages: first the primary ones, then aliases, then titles. */
    fun originalNames(entity: KgEntityRow): List<KgNameRow> =
        nameRows("name.entity = ${entity.id} AND name.lang IN (${KgSql.words(ORIGINAL_LANGUAGES)})")
            .sortedWith(compareBy(
                { NAME_KINDS.indexOf(it.name.kind) }, { ORIGINAL_LANGUAGES.indexOf(it.name.lang) }, { it.name.name },
            ))

    /** The aliases, then the titles, of the best language that has any, and the ids of their sources. */
    fun aliases(entity: KgEntityRow): Pair<List<KgName>, List<Long>> {
        val rows = nameRows(
            "name.entity = ${entity.id} AND name.kind <> 'primary' AND name.lang IN ($languageMarks)", *languageArguments,
        )
        val ofBase = inBestLanguage(rows) { it.name.lang }
        val translated = module?.otherNames(entity.key).orEmpty()
        val names = translated.ifEmpty { ofBase.map { it.name } }
        return names.sortedWith(compareBy({ NAME_KINDS.indexOf(it.kind) }, { it.name.lowercase() }, { it.name })) to
            ofBase.map { it.source } + listOfNotNull(MODULE.takeIf { translated.isNotEmpty() })
    }

    /** All names of the language module by which the user can look for an entity, by the key of the entity. */
    fun allTranslatedNames(): Map<String, List<String>> = module?.allNames().orEmpty()

    /** All names of the graph itself by which the user can look for an entity, by its id: also those of the fallback languages. */
    fun allNames(): Map<Long, List<String>> = db.query(
        "SELECT name.entity, name.name FROM name WHERE name.lang IN ($languageMarks) " +
            "AND name.kind IN (${KgSql.words(NAME_KINDS)}) " +
            "AND ${KgSql.filled("name.name", KgSql.MAX_NAME)}", *languageArguments,
    ) { it.getLong(0) to it.getText(1) }.groupBy({ it.first }, { it.second })

    private fun nameRows(where: String, vararg arguments: Any): List<KgNameRow> = db.query(
        "SELECT name.entity, name.name, name.lang, name.kind, ${KgSql.bounded("name.strong", KgSql.MAX_WORD)}, " +
            "name.source FROM name " +
            "WHERE $where AND name.kind IN (${KgSql.words(NAME_KINDS)}) " +
            "AND ${KgSql.filled("name.name", KgSql.MAX_NAME)} ORDER BY name.strong, name.source", *arguments,
    ) { row ->
        val strong = row.textOrNull(4)?.let { KgStrongs.normalise(it) }
        KgNameRow(row.getLong(0), KgName(row.getText(1), row.getText(2), row.getText(3), strong), row.getLong(5))
    }.distinctBy { it.name }

    /** The notes of [relations], by the id of the relation. A note of the graph has no source beside that of its relation. */
    fun relationNotes(relations: Collection<KgRelation>): Map<Long, KgText> =
        baseNotes(relations).mapValues { KgText(it.value, source = null) } +
            module?.relationNotes(relations).orEmpty().mapValues { KgText(it.value, source = null, translated = true) }

    /** The sources with the given [ids], in the order of the ids; the language module comes last. */
    fun sources(ids: Set<Long>, ofGraph: (Collection<Long>) -> List<KgSource>): List<KgSource> =
        ofGraph(ids) + listOfNotNull(module?.source?.takeIf { MODULE in ids })

    /** The translated names of the positions of [places], by latitude and longitude. */
    fun locationLabels(places: Collection<KgEntityRow>): Map<KgEntityRow, Map<Pair<Double, Double>, String>> {
        val labels = module?.labels(places.map { it.key }).orEmpty()
        return places.associateWith { labels[it.key].orEmpty() }
    }

    private fun baseNotes(relations: Collection<KgRelation>): Map<Long, String> =
        db.queryIds(relations.map { it.id }, *languageArguments, sql = { ids ->
            "SELECT relation_note.relation, relation_note.lang, relation_note.text FROM relation_note " +
                "WHERE relation_note.relation IN ($ids) AND relation_note.lang IN ($languageMarks) " +
                "AND ${KgSql.filled("relation_note.text", KgSql.MAX_TEXT)} ORDER BY relation_note.text"
        }) { Triple(it.getLong(0), it.getText(1), it.getText(2)) }
            .groupBy { it.first }
            .mapValues { (_, rows) -> inBestLanguage(rows) { it.second }.first().third }

    companion object {
        /** Stands for the language module among the ids of sources. No graph that the tools make has such a number. */
        const val MODULE = Long.MIN_VALUE

        private val ORIGINAL_LANGUAGES = listOf("he", "arc", "grc")
        private val NAME_KINDS = listOf("primary", "alias", "title")
    }
}
