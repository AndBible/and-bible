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

/** How many generations a family tree has at first. */
private const val TREE_UP = 2
private const val TREE_DOWN = 1

/** The pages of a graph, read through [db] with the texts in the language [lang], from the language [module] when it has them. */
internal class KgPages(private val db: SQLiteConnection, meta: KgMeta, lang: String, module: KgLanguage? = null) {
    private val texts = KgTexts(db, lang, module)
    private val assembler = KgPageAssembler(db, texts)
    private val versePages = KgVersePages(db, texts)
    private val map = KgMap(db, texts, meta.features)
    private val timeline = KgTimeline(db, texts, meta)
    private val views = KgViewLinks(map, timeline)

    fun page(key: KgKey): KgPage = when (key) {
        is KgKey.Entity -> entity(key.key)?.let { KgEntityPage(db, texts, it).page(assembler, views) }
        is KgKey.Verses -> versesPage(key)
        KgKey.NoVerses -> KgPage.NoVerses
        is KgKey.Choice -> choicePage(key)
        is KgKey.Word -> KgStrongs.normalise(key.strong)?.let { strong ->
            versePages.word(strong)?.let { page(it) { sections, sources -> KgPage.Word(strong, sections, sources) } }
        }
        KgKey.Start -> page(versePages.start()) { sections, sources ->
            KgPage.Start(versePages.typeCounts(), sections, sources, views.ofStart())
        }
        is KgKey.Tree -> tree(key.entity, TREE_UP, TREE_DOWN, siblings = false)
        is KgKey.Map -> when (val scope = key.scope) {
            KgScope.All -> null
            is KgScope.Entity -> entity(scope.key)?.let { map.page(it, assembler) }
            is KgScope.Verses ->
                if (isValid(scope.first) && isValid(scope.last) && scope.first <= scope.last) map.page(scope.first, scope.last, assembler) else null
        }
        is KgKey.Timeline -> inTimeline(key.scope) { timeline.page(it, key.at, assembler) }
    } ?: KgPage.NotFound(key.toString())

    private fun versesPage(key: KgKey.Verses): KgPage? {
        if (!key.isValid()) return null
        return page(sections(key).orEmpty()) { sections, sources ->
            KgPage.Verses(kgVerseRange(key.first, key.last), sections, sources, views.ofVerses(key.first, key.last))
        }
    }

    private fun choicePage(key: KgKey.Choice): KgPage? {
        val strong = KgStrongs.normalise(key.strong) ?: return null
        val content = sections(key) ?: return null
        val referring = KgWordLookup(db).lookup(key.verse, strong, null).isReferring
        return page(content) { sections, sources ->
            KgPage.Choice(kgVerseRange(key.verse, key.verse), strong, referring, sections, sources)
        }
    }

    private fun page(content: KgSections, build: (List<KgSection>, List<KgSource>) -> KgPage): KgPage {
        val assembled = assembler.assemble(content)
        return build(assembled.sections, assembler.sources(assembled.sources))
    }

    /** The rows of the section from [offset] on, at most [limit]; none when there is no such page, section or part of it. */
    fun rows(key: KgKey, section: String, offset: Int, limit: Int): List<KgItem> {
        if (offset < 0 || limit <= 0) return emptyList()
        val rows = sections(key)?.get(section)?.invoke() ?: return emptyList()
        return if (offset >= rows.total) emptyList() else assembler.items(rows.slice(offset, limit))
    }

    /** Null when there is no such [entity]. */
    fun tree(entity: String, up: Int, down: Int, siblings: Boolean): KgPage? =
        entity(entity)?.let { KgTree(db, texts, it).page(up, down, siblings, assembler) }

    fun timelineRows(scope: KgScope, offset: Int, limit: Int): List<KgTimelineItem> =
        if (offset < 0 || limit <= 0) emptyList() else inTimeline(scope) { timeline.items(it, offset, limit) }.orEmpty()

    /** The result of [block] for the entity of [scope], null for all events; null when there is no such timeline. */
    private fun <T : Any> inTimeline(scope: KgScope, block: (KgEntityRow?) -> T): T? = when (scope) {
        KgScope.All -> block(null)
        is KgScope.Entity -> entity(scope.key)?.let(block)
        is KgScope.Verses -> null
    }

    fun search(query: String, types: Set<String>, limit: Int) = KgSearch(db, texts).search(query, types, limit)

    /** The names of the entities with these [keys] that have one. */
    fun names(keys: Collection<String>): Map<String, String> {
        val entities = keys.distinct().chunked(KgSql.CHUNK).flatMap { some ->
            db.query(
                "SELECT ${KgSql.entityColumns()} FROM entity WHERE entity.key IN (${some.joinToString { "?" }}) AND ${KgSql.knownEntity()}",
                *some.toTypedArray(),
            ) { KgSql.entity(it) }
        }
        texts.loadNames(entities)
        // The key stands in where there is no name.
        return entities.associate { it.key to texts.name(it).text }.filter { (key, name) -> name != key }
    }

    private fun sections(key: KgKey): KgSections? = when (key) {
        is KgKey.Entity -> entity(key.key)?.let { KgEntityPage(db, texts, it).sections }
        // A range that ends before it starts holds nothing.
        is KgKey.Verses -> if (key.isValid() && key.first <= key.last) versePages.verses(key.first, key.last) else null
        KgKey.NoVerses -> null
        is KgKey.Choice -> KgStrongs.normalise(key.strong)?.takeIf { KgVerseCodes.osisId(key.verse) != null }
            ?.let { versePages.choice(key.verse, it) }
        is KgKey.Word -> KgStrongs.normalise(key.strong)?.let { versePages.word(it) }
        KgKey.Start -> versePages.start()
        is KgKey.Tree, is KgKey.Map, is KgKey.Timeline -> null
    }

    private fun KgKey.Verses.isValid() = isValid(first) && isValid(last)
    private fun isValid(verse: Int) = KgVerseCodes.osisId(verse) != null

    private fun entity(key: String): KgEntityRow? =
        db.query("SELECT ${KgSql.entityColumns()} FROM entity WHERE entity.key = ? AND ${KgSql.knownEntity()}", key) {
            KgSql.entity(it)
        }.firstOrNull()
}

/** Turns rows into what a page shows. */
internal class KgPageAssembler(private val db: SQLiteConnection, private val texts: KgTexts) {
    /** [sources] are the ids of the sources of all rows, also of those that are not in [sections]. */
    class Content(val sections: List<KgSection>, val sources: Set<Long>)

    /** The first rows of every section that has anything. */
    fun assemble(sections: KgSections): Content {
        val present = sections.mapValues { (_, read) -> read() }
            .filterValues { it.total > 0 || it.notes.isNotEmpty() || it.otherYears.isNotEmpty() }
        val first = present.mapValues { (_, rows) -> if (rows.total > 0) rows.slice(0, SECTION_LIMIT) else emptyList() }
        texts.refs(first.values.flatten().mapNotNull { it.entity }) // all at once
        val content = present.map { (id, rows) ->
            KgSection(id, items(first.getValue(id)), rows.total, rows.notes, rows.otherYears)
        }
        val entities = present.values.flatMapTo(LinkedHashSet()) { it.entities }
        return Content(content, present.values.flatMapTo(HashSet()) { it.sources } + texts.refSources(entities))
    }

    fun items(rows: List<KgRow>): List<KgItem> {
        val refs = texts.refs(rows.mapNotNull { it.entity })
        return rows.map { row ->
            KgItem(
                ref = row.entity?.let { refs.getValue(it) }, verses = row.verses, label = row.label, role = row.role,
                certainty = KgCertainty.word(row.certainty), note = row.notes.joinToString("\n").ifEmpty { null },
                extra = row.extra,
            )
        }
    }

    /** As [KgTexts.sources]. */
    fun sources(ids: Set<Long>): List<KgSource> = texts.sources(ids, ::sourcesOfGraph)

    private fun sourcesOfGraph(ids: Collection<Long>): List<KgSource> = db.queryIds(ids.sorted(), sql = {
        "SELECT source.key, source.title, source.licence, ${KgSql.bounded("source.url", MAX_URL)}, " +
            "source.attribution FROM source " +
            "WHERE source.id IN ($it) " +
            "AND ${KgSql.bounds("source.key", "source.title", "source.licence", "source.attribution")} ORDER BY source.id"
    }) { row ->
        // The address becomes a link, and must not be a script.
        val url = row.textOrNull(3)?.takeIf { url -> WEB.any { url.startsWith(it, ignoreCase = true) } }
        KgSource(row.getText(0), row.getText(1), row.getText(2), url, row.getText(4))
    }

    private companion object {
        /** How many rows of a section are on the page itself. */
        const val SECTION_LIMIT = 10
        const val MAX_URL = 2_000
        val WEB = listOf("https://", "http://")
    }
}
