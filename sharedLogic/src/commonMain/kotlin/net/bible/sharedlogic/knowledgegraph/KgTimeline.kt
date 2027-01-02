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
import net.bible.sharedlogic.knowledgegraph.KgSql.adopted

/** The timelines of a graph with [meta]. */
internal class KgTimeline(private val db: SQLiteConnection, private val texts: KgTexts, private val meta: KgMeta) {
    private class Row(
        val entity: KgEntityRow, val kind: String, val sort: Long, val from: Long?, val to: Long?, val timeCertainty: Int,
        val partCertainty: Int, val source: Long,
    )

    private class Time(
        val entity: Long, val kind: String, val sort: Long, val from: Long?, val to: Long?, val certainty: Int, val source: Long,
    )

    private val hasTimes get() = "times" in meta.features

    /** The timeline of [entity] has something, or that of all events when it is null. */
    fun hasItems(entity: KgEntityRow?): Boolean = hasTimes && (if (entity == null) hasEvents() else rows(entity).isNotEmpty())

    private fun hasEvents() = db.query(
        "SELECT 1 FROM time JOIN entity ON entity.id = time.entity WHERE time.kind = '$EVENT' AND time.sort IS NOT NULL " +
            "AND ${adopted("time")} AND entity.type = '$EVENT' AND ${KgSql.knownEntity()} LIMIT 1"
    ) { true }.isNotEmpty()

    /** The timeline of [entity], null for that of all events, with the items around the first one of the entity [at]. */
    fun page(entity: KgEntityRow?, at: String?, assembler: KgPageAssembler): KgPage {
        val sources = HashSet<Long>()
        val rows = if (hasTimes) rows(entity, sources) else emptyList()
        val position = if (at == null) -1 else rows.indexOfFirst { it.entity.key == at }
        val offset = (position - PAGE_SIZE / 2).coerceIn(0, maxOf(0, rows.size - PAGE_SIZE))
        val events = KgEvents(db).also { it.load(rows.map { row -> row.entity }) }
        events.passages.values.mapTo(sources) { it.source }
        sources += texts.refSources(rows.mapTo(LinkedHashSet()) { it.entity } + listOfNotNull(entity))
        return KgPage.Timeline(
            scope = entity?.let { texts.refs(listOf(it)).getValue(it) },
            chronology = meta.chronology.takeIf { rows.any { it.from != null } },
            total = rows.size, offset = offset, items = items(rows.drop(offset).take(PAGE_SIZE), events),
            anchor = at.takeIf { position >= 0 }, sources = assembler.sources(sources),
        )
    }

    /** At most [limit] items of the timeline of [entity] from [offset] on. */
    fun items(entity: KgEntityRow?, offset: Int, limit: Int): List<KgTimelineItem> {
        if (!hasTimes) return emptyList()
        val rows = rows(entity).drop(offset).take(limit)
        return items(rows, KgEvents(db).also { it.load(rows.map { row -> row.entity }) })
    }

    private fun items(rows: List<Row>, events: KgEvents): List<KgTimelineItem> {
        val refs = texts.refs(rows.map { it.entity })
        return rows.map { row ->
            val passage = events.passages[row.entity.id]?.verses.takeIf { row.kind == EVENT }
            val book = passage?.let { KgVerseCodes.BOOKS[it.first / 1_000_000 - 1] }
            KgTimelineItem(
                refs.getValue(row.entity), row.kind, row.sort, row.from, row.to, KgCertainty.word(row.timeCertainty),
                KgCertainty.word(row.partCertainty), book, book, passage,
            )
        }
    }

    /** All in order. Adds to [sources] the sources of the rows and of what makes them belong to [entity]. */
    private fun rows(entity: KgEntityRow?, sources: MutableSet<Long> = HashSet()): List<Row> {
        // How sure it is that an event belongs here, by its id.
        val belongs = HashMap<Long, Int>()
        val times = if (entity == null) db.query("$TIMES time.kind = '$EVENT' AND ${adopted("time")}", row = ::time) else {
            val events = db.relations(
                "relation.object = ${entity.id} AND relation.predicate IN ('participant', 'location') AND ${adopted("relation")}"
            ).filter { it.subject.type == EVENT }
            events.mapTo(sources) { it.source }
            for (event in events) belongs[event.subject.id] = minOf(belongs[event.subject.id] ?: event.certainty, event.certainty)
            // Its own birth and death, or an event itself.
            (events.map { it.subject.id } + entity.id).distinct().let { ids ->
                db.queryIds(ids, sql = { "$TIMES time.entity IN ($it) AND time.kind IN (${KgSql.words(KINDS)}) AND ${adopted("time")}" }, row = ::time)
            }
        }
        val entities = db.entities(times.map { it.entity })
        val rows = times.mapNotNull { time ->
            val ofTime = entities[time.entity]?.takeIf { (it.type == EVENT) == (time.kind == EVENT) } ?: return@mapNotNull null
            Row(ofTime, time.kind, time.sort, time.from, time.to, time.certainty, belongs[time.entity] ?: KgCertainty.STATED, time.source)
        }.sortedWith(compareBy(
            { it.sort }, { it.entity.key }, { KINDS.indexOf(it.kind) }, { it.timeCertainty }, { it.from == null }, { it.from }, { it.to },
            { it.source },
        )).distinctBy { it.entity to it.kind }
        rows.mapTo(sources) { it.source }
        return rows
    }

    private fun time(row: SQLiteStatement) = Time(
        row.getLong(0), row.getText(1), row.getLong(2), row.longOrNull(3), row.longOrNull(4), row.getLong(5).toInt(), row.getLong(6),
    )

    private companion object {
        /** How many items the page itself has. */
        const val PAGE_SIZE = 100
        const val EVENT = "event"
        val KINDS = listOf("birth", EVENT, "death")

        val TIMES = "SELECT time.entity, time.kind, time.sort, coalesce(time.year_from, time.year_to), " +
            "coalesce(time.year_to, time.year_from), ${KgSql.certainty("time")}, time.source FROM time WHERE time.sort IS NOT NULL AND"
    }
}
