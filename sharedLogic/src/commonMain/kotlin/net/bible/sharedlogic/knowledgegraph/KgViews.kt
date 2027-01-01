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

import kotlinx.serialization.Serializable
import net.bible.android.database.bookmarks.KJVA

// What the pages KgPage.Tree, KgPage.Map and KgPage.Timeline are made of, and the links to them.

/** A link from a page to a view of the same data. */
@Serializable
data class KgViewLink(
    /** `tree`, `map` or `timeline`. */
    val kind: String,
    /** The string of the [KgKey] of the view. */
    val key: String,
    /** `chapter` when the map is of the whole chapter around the verses of the page. */
    val label: String? = null,
)

@Serializable
data class KgTreePerson(
    val ref: KgRef,
    /** `m` or `f`; null when the graph does not say. */
    val gender: String?,
)

/** A relation between two people of a tree, [from] and [to], which are entity keys. */
@Serializable
data class KgTreeLink(
    val from: String,
    val to: String,
    /**
     * `parent`: [to] is the father or mother of [from]. `ancestor`: [to] is an ancestor of [from], with unknown generations
     * between them. `partner`, `sibling`: [from] is the person in the middle when that one is an end.
     */
    val kind: String,
    /** As in the sections `family.father`, `family.partners` and `family.siblings` of an entity page. */
    val role: String?,
    /** Of a `parent`: the place of [from] among the children of [to]. */
    val seq: Long?,
    /** `stated`, `inferred` or `uncertain`. */
    val certainty: String,
)

/** A place of a map at its most likely position. */
@Serializable
data class KgMarker(
    val ref: KgRef,
    val lat: Double,
    val lon: Double,
    /** From 0 to 1000, higher is more likely. */
    val score: Int,
    /** The name of the position. */
    val label: String?,
    /** To be drawn as doubtful: the position is uncertain or has a low [score], or it is uncertain that the place belongs here. */
    val hollow: Boolean,
    /** The weaker one of the position and of what brought the place here. */
    val certainty: String,
    /** The position is uncertain or has a low [score]. */
    val positionUncertain: Boolean,
    /** It is uncertain that the place belongs here. */
    val placeUncertain: Boolean,
    /** The other proposed positions, the most likely first. */
    val candidates: List<KgCandidate>,
)

@Serializable
data class KgCandidate(val lat: Double, val lon: Double, val score: Int, val label: String?)

/** The way of a journey. */
@Serializable
data class KgRoute(
    val event: KgRef,
    /** Of why the journey is on this map: that the person was on it, or that the verses tell of it. */
    val certainty: String,
    val legs: List<KgLeg>,
)

@Serializable
data class KgLeg(
    /** The part of the journey that the leg is; null for a journey without parts. */
    val event: KgRef?,
    /**
     * The weaker one of two: that the leg is a part of the journey, by the surest way, and that it belongs on this map. The latter is the
     * [KgRoute.certainty], or that of a surer reason of the leg itself or of a part that it belongs to. The doubt about a
     * single place is in its [KgStop.uncertain].
     */
    val certainty: String,
    /** In the order of travel, at least two. */
    val stops: List<KgStop>,
)

@Serializable
data class KgStop(
    /** An entity key. The place has a position when the map has a marker with it. */
    val place: String,
    /** `origin`, `waypoint`, `destination` or any other text. */
    val role: String?,
    /** It is uncertain that the journey went there. That the journey itself is uncertain here is in [KgLeg.certainty]. */
    val uncertain: Boolean,
)

@Serializable
data class KgTimelineItem(
    /** The event, or the person who was born or died. */
    val ref: KgRef,
    /** `event`, `birth` or `death`. */
    val kind: String,
    /** The position in time. It means nothing beside those of other items. */
    val sort: Long,
    /** An astronomical year: 1 BC is 0. Null, as [yearTo], when the graph gives none. */
    val yearFrom: Long?,
    val yearTo: Long?,
    /** That of the years, or without any that of the position in time. It says nothing of the event itself. */
    val timeCertainty: String,
    /** That of what makes the item a part of the timeline of a person or place. `stated` when there can be no doubt about it. */
    val partCertainty: String,
    /** The OSIS id of the book of [passage]. */
    val book: String?,
    /** What to show, a name in full: see [KgVerseNames]. The OSIS id when no names were asked for. */
    val bookName: String?,
    /** Where the event is told first in the Bible. */
    val passage: KgVerseRange?,
)

/** Which views a page has links to: those that have something to show. */
internal class KgViewLinks(private val map: KgMap, private val timeline: KgTimeline) {
    fun ofEntity(entity: KgEntityRow, relations: KgRelations): List<KgViewLink> = buildList {
        val scope = KgScope.Entity(entity.key)
        if (entity.type == "person" && relations.hasTree) add(KgViewLink("tree", KgKey.Tree(entity.key).toString()))
        if (entity.type in WITH_MAP && map.hasMarkers(entity)) add(KgViewLink("map", KgKey.Map(scope).toString()))
        val timelineKey = when (entity.type) {
            // All events, opened at this one.
            "event" -> KgKey.Timeline(KgScope.All, entity.key)
            "person", "place" -> KgKey.Timeline(scope)
            else -> null
        }
        if (timelineKey != null && timeline.hasItems(entity)) add(KgViewLink("timeline", timelineKey.toString()))
    }

    fun ofVerses(first: Int, last: Int): List<KgViewLink> = buildList {
        fun link(from: Int, to: Int, label: String?) {
            if (map.hasMarkers(from, to)) add(KgViewLink("map", KgKey.Map(KgScope.Verses(from, to)).toString(), label))
        }
        link(first, last, null)
        chapterAround(first, last)?.takeIf { it != first to last }?.let { (from, to) -> link(from, to, "chapter") }
    }

    fun ofStart(): List<KgViewLink> =
        if (timeline.hasItems(null)) listOf(KgViewLink("timeline", KgKey.Timeline(KgScope.All).toString())) else emptyList()

    /** The first and last verse of the chapter that has both verses; null when there is no such chapter. */
    private fun chapterAround(first: Int, last: Int): Pair<Int, Int>? {
        val verse = KgVerseCodes.decode(first) ?: return null
        val chapter = first / 1000
        if (last / 1000 != chapter) return null
        return chapter * 1000 + 1 to chapter * 1000 + KJVA.getLastVerse(verse.book, verse.chapter)
    }

    private companion object {
        val WITH_MAP = setOf("person", "place", "event")
    }
}
