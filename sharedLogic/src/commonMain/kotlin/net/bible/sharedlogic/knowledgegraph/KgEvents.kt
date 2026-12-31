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

/** When events are, and where in the Bible. */
internal class KgEvents(private val db: SQLiteConnection) {
    class Passage(val verses: KgVerseRange, val source: Long)

    /** An event next to another one in time. */
    class Neighbour(val entity: KgEntityRow, val certainty: Int, val sources: List<Long>)

    private class Time(val entity: KgEntityRow, val sort: Long, val certainty: Int, val source: Long)

    private val sorts = HashMap<Long, Long>()

    /** The first primary passage of each event that [load] has read, by the id of the event. */
    val passages = HashMap<Long, Passage>()

    /** Reads what [byTime] and [passages] need of [events]. */
    fun load(events: Collection<KgEntityRow>) {
        val ids = events.map { it.id }
        sorts += sorts(events)
        db.queryIds(ids, sql = {
            "SELECT passage.entity, passage.first, passage.last, passage.source FROM passage " +
                "WHERE passage.entity IN ($it) " +
                "AND passage.kind = 'primary' AND ${adopted("passage")} AND ${KgSql.VALID_PASSAGE} " +
                "ORDER BY passage.first, passage.last, passage.source"
        }) { it.getLong(0) to Passage(kgVerseRange(it.getLong(1).toInt(), it.getLong(2).toInt()), it.getLong(3)) }
            .forEach { (id, passage) -> if (id !in passages) passages[id] = passage }
    }

    /** The earliest place in time of each of [events] that has one, by the id of the event. */
    fun sorts(events: Collection<KgEntityRow>): Map<Long, Long> = db.queryIds(events.map { it.id }, sql = {
        "SELECT time.entity, min(time.sort) FROM time WHERE time.entity IN ($it) AND time.kind = 'event' " +
            "AND ${adopted("time")} GROUP BY time.entity"
    }) { it.getLong(0) to it.getLong(1) }.toMap()

    /** Events with a place in time first, then the others by their first passage; ties by key. [load] them first. */
    val byTime: Comparator<KgEntityRow> = Comparator { a, b ->
        val first = sorts[a.id]
        val second = sorts[b.id]
        when {
            first != null && second != null -> compareValuesBy(a, b, { sorts[it.id] }, { it.key })
            first != null -> -1
            second != null -> 1
            else -> compareValuesBy(a, b, { passages[it.id]?.verses?.first ?: Int.MAX_VALUE }, { it.key })
        }
    }

    /**
     * The events with the nearest later or earlier place in time than [event] has. Its own parts and the wholes it belongs
     * to are not next to it, whatever their time.
     */
    fun neighbours(event: KgEntityRow, later: Boolean): List<Neighbour> {
        val own = times("entity.id = ${event.id}", "").firstOrNull() ?: return emptyList()
        val step = "WHERE step.predicate = 'part-of' AND ${adopted("step")}"
        val family = "WITH RECURSIVE whole(id) AS (VALUES (${event.id}) UNION SELECT step.object FROM whole JOIN relation step " +
            "ON step.subject = whole.id $step), " +
            "part(id) AS (VALUES (${event.id}) UNION SELECT step.subject FROM part JOIN relation step " +
            "ON step.object = part.id $step), "
        val others = times("entity.id NOT IN (SELECT id FROM whole) AND entity.id NOT IN (SELECT id FROM part)", family,
            if (later) "= (SELECT min(sort) FROM times WHERE nth = 1 AND sort > ?)"
            else "= (SELECT max(sort) FROM times WHERE nth = 1 AND sort < ?)",
            own.sort)
        return others.map { Neighbour(it.entity, maxOf(it.certainty, own.certainty), listOf(own.source, it.source)) }
    }

    /**
     * The place in time of every event for which [where] holds: its earliest one, as in [byTime], from the most certain
     * row.
     */
    private fun times(
        where: String, with: String, sort: String = "IS NOT NULL", vararg arguments: Any,
    ): List<Time> = db.query(
        with.ifEmpty { "WITH " } +
            "times AS (SELECT ${KgSql.entityColumns()}, time.sort AS sort, ${KgSql.certainty("time")} AS certainty, " +
            "time.source AS source, row_number() OVER (PARTITION BY entity.id ORDER BY time.sort, " +
            "${KgSql.certainty("time")}, time.source) AS nth " +
            "FROM time JOIN entity ON entity.id = time.entity WHERE time.kind = 'event' AND ${adopted("time")} " +
            "AND entity.type = 'event' AND ${KgSql.knownEntity()} AND $where) " +
            "SELECT id, key, type, sort, certainty, source FROM times WHERE nth = 1 AND sort $sort", *arguments,
    ) { Time(KgSql.entity(it), it.getLong(3), it.getLong(4).toInt(), it.getLong(5)) }
}
