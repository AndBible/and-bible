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

/** The maps of a graph with the [features]. */
internal class KgMap(private val db: SQLiteConnection, private val texts: KgTexts, private val features: Set<String>) {
    private class Stop(val place: KgEntityRow, val role: String?, val certainty: Int)
    private class Leg(val event: KgEntityRow, val stops: List<Stop>)
    private class Part(val event: KgEntityRow, val certainty: Int, val source: Long)
    private class Route(val event: KgEntityRow, val legs: List<Leg>)
    private class Position(val lat: Double, val lon: Double, val score: Int, val label: String?, val certainty: Int, val source: Long)

    /** What a map is of. */
    private class Content {
        /** Each place with the certainty of the surest way by which it is here, those of routes first. */
        val places = LinkedHashMap<KgEntityRow, Int>()
        val routes = ArrayList<Route>()
        val sources = HashSet<Long>()

        fun add(place: KgEntityRow, certainty: Int) {
            places[place] = minOf(places[place] ?: certainty, certainty)
        }
    }

    fun hasMarkers(entity: KgEntityRow): Boolean = hasMaps && hasPosition(content(entity).places.keys)
    fun hasMarkers(first: Int, last: Int): Boolean = hasMaps && hasPosition(content(first, last).places.keys)

    /** The map of [entity], or of the verses from [first] to [last]. Without places when the graph has no positions at all. */
    fun page(entity: KgEntityRow, assembler: KgPageAssembler): KgPage {
        val ref = texts.refs(listOf(entity)).getValue(entity)
        return page(if (hasMaps) content(entity) else Content(), ref, null, ref.name, setOf(entity), assembler)
    }

    fun page(first: Int, last: Int, assembler: KgPageAssembler): KgPage {
        val verses = kgVerseRange(first, last)
        return page(if (hasMaps) content(first, last) else Content(), null, verses, verses.name, emptySet(), assembler)
    }

    private val hasMaps get() = "locations" in features

    private fun page(
        content: Content, scope: KgRef?, verses: KgVerseRange?, title: String, named: Set<KgEntityRow>, assembler: KgPageAssembler,
    ): KgPage {
        val places = content.places.keys.take(MAX_PLACES)
        texts.loadNames(places)
        val sorted = places.sortedWith(texts.byName)
        val positions = positions(sorted)
        val (located, notLocated) = sorted.partition { it.id in positions }
        val labels = texts.locationLabels(located)
        val refs = texts.refs(places + content.routes.flatMap { route -> route.legs.map { it.event } + route.event })
        val sources = content.sources + texts.refSources(refs.keys + named)
        val usedLabels = ArrayList<Boolean>()

        fun labelOf(place: KgEntityRow, position: Position): String? {
            val translation = labels[place]?.get(position.lat to position.lon)
            usedLabels += translation != null
            return translation ?: position.label
        }

        val markers = located.map { place ->
            val all = positions.getValue(place.id)
            val best = all.first()
            val ofScope = content.places.getValue(place)
            val certainty = maxOf(best.certainty, ofScope)
            KgMarker(
                refs.getValue(place), best.lat, best.lon, best.score, labelOf(place, best),
                hollow = certainty == KgCertainty.UNCERTAIN || best.score < LOW_SCORE, certainty = KgCertainty.word(certainty),
                candidates = all.drop(1).map { KgCandidate(it.lat, it.lon, it.score, labelOf(place, it)) },
            )
        }
        val routes = content.routes.map { route ->
            KgRoute(refs.getValue(route.event), route.legs.map { leg ->
                KgLeg(refs.getValue(leg.event).takeIf { leg.event != route.event }, leg.stops.map { stop ->
                    KgStop(stop.place.key, stop.role, stop.certainty == KgCertainty.UNCERTAIN)
                })
            })
        }
        val positionSources = positions.values.flatten().mapTo(HashSet()) { it.source }
        val module = if (usedLabels.any { it }) setOf(KgTexts.MODULE) else emptySet()
        return KgPage.Map(
            scope, verses, title, markers, routes, notLocated.map { refs.getValue(it) },
            assembler.sources(sources + positionSources + module),
        )
    }

    /** A place itself, where an event happens, or the places of someone's life and of the events with them. */
    private fun content(entity: KgEntityRow): Content = Content().apply {
        when (entity.type) {
            "place" -> add(entity, KgCertainty.STATED)
            "event" -> addEvents(mapOf(entity to KgCertainty.STATED))
            else -> {
                val events = db.relations("relation.object = ${entity.id} AND relation.predicate = 'participant' AND ${adopted("relation")}")
                    .filter { it.subject.type == "event" }
                events.mapTo(sources) { it.source }
                addEvents(events.groupBy { it.subject }.mapValues { (_, same) -> same.minOf { it.certainty } })
                val life = db.relations("relation.subject = ${entity.id} AND relation.predicate IN ($LIFE) AND ${adopted("relation")}")
                for (relation in life) if (relation.target.type == "place") {
                    add(relation.target, relation.certainty)
                    sources += relation.source
                }
            }
        }
    }

    /** The places that the verses mention, and those of the events that are told in them. */
    private fun content(first: Int, last: Int): Content = Content().apply {
        class Found(val entity: KgEntityRow, val certainty: Int, val source: Long, val isNaming: Boolean)

        val events = db.query(
            "SELECT DISTINCT ${KgSql.entityColumns()}, ${KgSql.certainty("passage")}, passage.source " +
                "FROM passage JOIN entity ON entity.id = passage.entity WHERE passage.first <= ? AND passage.last >= ? " +
                "AND passage.kind = 'primary' AND ${adopted("passage")} AND ${KgSql.VALID_PASSAGE} " +
                "AND entity.type = 'event' AND ${KgSql.knownEntity()}", last, first,
        ) { Found(KgSql.entity(it), it.getLong(3).toInt(), it.getLong(4), true) }
        events.mapTo(sources) { it.source }
        addEvents(events.groupBy { it.entity }.mapValues { (_, same) -> same.minOf { it.certainty } })

        val mentions = db.query(
            "SELECT DISTINCT ${KgSql.entityColumns()}, ${KgSql.certainty("mention")}, mention.source, " +
                "mention.kind IN (${KgSql.words(KgVocabulary.NAMING_KINDS)}) " +
                "FROM mention JOIN entity ON entity.id = mention.entity WHERE mention.verse BETWEEN ? AND ? " +
                "AND ${KgSql.MENTION} AND entity.type = 'place' AND ${KgSql.knownEntity()}", first, last,
        ) { Found(KgSql.entity(it), it.getLong(3).toInt(), it.getLong(4), it.getLong(5) != 0L) }
        mentions.mapTo(sources) { it.source }
        for ((place, same) in mentions.groupBy { it.entity }.entries.sortedBy { it.key.key }) {
            // A certain pronoun does not make an uncertain name certain.
            add(place, same.filter { it.isNaming }.ifEmpty { same }.minOf { it.certainty })
        }
    }

    /** Adds the places and the routes of [events], each with the certainty of what brought it here, and of their parts. */
    private fun Content.addEvents(events: Map<KgEntityRow, Int>) {
        if (events.isEmpty()) return
        val parts = parts(events.keys)
        val all = events.keys + parts.values.flatten().map { it.event }
        val locations = db.relationsOf(all.map { it.id }, "subject", "relation.predicate = 'location' AND ${adopted("relation")}")
            .filter { it.target.type == "place" }.groupBy { it.subject }
        val order = KgEvents(db).also { it.load(events.keys) }.byTime
        // The parts of another event are on its route.
        val partIds = parts.values.flatten().mapTo(HashSet()) { it.event.id }
        val starts = events.keys.sortedWith(compareBy<KgEntityRow> { it.id in partIds }.then(order))
        val seen = HashSet<KgEntityRow>()
        val later = ArrayList<Pair<KgEntityRow, Int>>()
        var stops = 0

        /**
         * The legs of [event] in order: those of its parts, or else its own way. An event is taken once, also from a circle and
         * when several journeys share it, so that the work does not grow with their number.
         */
        fun legs(event: KgEntityRow, certainty: Int, depth: Int): List<Leg> {
            if (!seen.add(event)) return emptyList()
            val own = locations[event].orEmpty()
            own.mapTo(sources) { it.source }
            own.mapTo(later) { it.target to maxOf(it.certainty, certainty) }
            val ofParts = if (depth < MAX_DEPTH) parts[event].orEmpty().flatMap { part ->
                sources += part.source
                // A part can also be here for itself, and more surely.
                val asPart = maxOf(certainty, part.certainty)
                legs(part.event, minOf(asPart, events[part.event] ?: asPart), depth + 1)
            } else emptyList()
            return ofParts.ifEmpty { way(own)?.let { listOf(Leg(event, it)) }.orEmpty() }
        }

        val found = starts.mapNotNull { event ->
            if (event in seen) return@mapNotNull null
            val legs = legs(event, events.getValue(event), 0)
            if (legs.isEmpty()) null else Route(event, legs)
        }
        if ("routes" in features) for (route in found) {
            val legs = route.legs.takeWhile { leg -> (stops + leg.stops.size <= MAX_STOPS).also { if (it) stops += leg.stops.size } }
            if (legs.isEmpty()) break
            routes += Route(route.event, legs)
        }
        routes.sortWith { a, b -> order.compare(a.event, b.event) }
        // First, so that the limit on the places leaves them.
        val certainties = later.groupBy({ it.first }, { it.second }).mapValues { (_, same) -> same.min() }
        for (route in routes) for (leg in route.legs) for (stop in leg.stops) add(stop.place, certainties.getValue(stop.place))
        for ((place, certainty) in certainties) add(place, certainty)
    }

    /** The places of an event in the order of travel, or null when it has no such order or stays in one place. */
    private fun way(locations: List<KgRelation>): List<Stop>? = locations.filter { it.seq != null }
        .sortedWith(compareBy({ it.seq }, { it.certainty }, { it.id })).distinctBy { it.seq to it.target }
        .map { Stop(it.target, it.role, it.certainty) }.takeIf { stops -> stops.any { it.place != stops.first().place } }

    /** The parts of [events], of their parts and so on, in their order, by the event that they belong to. */
    private fun parts(events: Set<KgEntityRow>): Map<KgEntityRow, List<Part>> {
        val found = HashMap<KgEntityRow, List<Part>>()
        var level = events
        for (depth in 1..MAX_DEPTH) {
            val relations = db.relationsOf(level.map { it.id }, "object", "relation.predicate = 'part-of' AND ${adopted("relation")}")
                .filter { it.subject.type == "event" && it.target.type == "event" }
            if (relations.isEmpty()) break
            relations.groupBy { it.target }.mapValuesTo(found) { (_, ofWhole) ->
                // Of equal relations the most certain one counts.
                ofWhole.sortedWith(compareBy({ it.certainty }, { it.id })).distinctBy { it.subject }
                    .sortedWith(compareBy({ it.seq ?: Long.MAX_VALUE }, { it.subject.key })).map { Part(it.subject, it.certainty, it.source) }
            }
            level = relations.mapTo(HashSet()) { it.subject } - found.keys
        }
        return found
    }

    private fun hasPosition(places: Collection<KgEntityRow>): Boolean = places.map { it.id }.chunked(KgSql.CHUNK).any { ids ->
        db.query("SELECT 1 FROM location WHERE location.entity IN (${ids.joinToString()}) AND $VALID_POSITION LIMIT 1") { true }.isNotEmpty()
    }

    /** The positions of [places], the most likely first, by the id of the place. */
    private fun positions(places: Collection<KgEntityRow>): Map<Long, List<Position>> = db.queryIds(places.map { it.id }, sql = {
        "SELECT location.entity, location.lat, location.lon, location.score, ${KgSql.bounded("location.label", KgSql.MAX_NAME)}, " +
            "${KgSql.certainty("location")}, location.source FROM location WHERE location.entity IN ($it) AND $VALID_POSITION " +
            KgSql.LOCATION_ORDER
    }) {
        it.getLong(0) to Position(
            it.getDouble(1), it.getDouble(2), it.getLong(3).coerceIn(0, 1000).toInt(), it.textOrNull(4)?.ifBlank { null },
            it.getLong(5).toInt(), it.getLong(6),
        )
    }.groupBy({ it.first }, { it.second }).mapValues { (_, all) -> all.take(1 + MAX_CANDIDATES) }

    private companion object {
        val LIFE = KgSql.words(listOf("born-in", "lived-in", "died-in"))
        val VALID_POSITION = "${adopted("location")} AND ${KgSql.VALID_POSITION}"

        /** A position with a lower score is as doubtful as an uncertain one. */
        const val LOW_SCORE = 500

        /** How deep the parts of an event are followed. */
        const val MAX_DEPTH = 10

        /** More than a map of them can be read with. As many as [MAX_STOPS], so that no stop is without its place. */
        const val MAX_PLACES = 1_000
        const val MAX_STOPS = 1_000
        const val MAX_CANDIDATES = 20
    }
}
