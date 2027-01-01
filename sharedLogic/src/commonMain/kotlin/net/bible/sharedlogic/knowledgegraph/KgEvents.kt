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
        val own = times[event.id] ?: return emptyList()
        val others = times.values.filter { (if (later) it.sort > own.sort else it.sort < own.sort) && it.entity.id !in family(event) }
        val nearest = (if (later) others.minOfOrNull { it.sort } else others.maxOfOrNull { it.sort }) ?: return emptyList()
        return others.filter { it.sort == nearest }
            .map { Neighbour(it.entity, maxOf(it.certainty, own.certainty), listOf(own.source, it.source)) }
    }

    private val partOf by lazy { KgLinks(db, "part-of") }
    private val families = HashMap<Long, Set<Long>>()

    /** The ids of [event], of all its parts and of all wholes that it belongs to. */
    private fun family(event: KgEntityRow): Set<Long> =
        families.getOrPut(event.id) { partOf.upFrom(event.id) + partOf.downFrom(event.id) }

    /** The place in time of every event, by its id: its earliest one, as in [byTime], from the most certain row. */
    private val times: Map<Long, Time> by lazy {
        val rows = db.query(
            "WITH times AS (SELECT time.entity, time.sort, ${KgSql.certainty("time")} AS certainty, time.source, " +
                "row_number() OVER (PARTITION BY time.entity ORDER BY time.sort, ${KgSql.certainty("time")}, " +
                "time.source) AS nth FROM time WHERE time.kind = 'event' AND ${adopted("time")}) " +
                "SELECT entity, sort, certainty, source FROM times WHERE nth = 1 AND sort IS NOT NULL",
        ) { listOf(it.getLong(0), it.getLong(1), it.getLong(2), it.getLong(3)) }
        val entities = db.entities(rows.map { it[0] })
        rows.mapNotNull { (id, sort, certainty, source) ->
            entities[id]?.takeIf { it.type == "event" }?.let { Time(it, sort, certainty.toInt(), source) }
        }.associateBy { it.entity.id }
    }
}
