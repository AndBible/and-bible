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

import kotlin.jvm.JvmName
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** A link to the page of an entity. */
@Serializable
data class KgRef(
    /** The entity's stable key, such as "person:abraham". Its page is that of [KgKey.Entity]. */
    val key: String,
    /** One of the known entity types: being, event, group, person, place, theme, thing. */
    val type: String,
    /** The display name. */
    val name: String,
    /** One line about the entity; null when the graph has none in the languages used. */
    val summary: String?,
)

typealias KgEntitySummary = KgRef

/** Verses of the KJVA versification, [first] and [last] included, as [KgVerseCodes] numbers. */
@Serializable
data class KgVerseRange(
    val first: Int,
    val last: Int,
    /** "Gen.22.3", or "Gen.22.1-Gen.22.19" when there are several verses. Also KJVA. */
    val osis: String,
    /** What to show: see [KgVerseNames]. The OSIS id when no names were asked for. */
    val name: String = osis,
)

@Serializable
data class KgName(
    val name: String,
    /** BCP 47; the original languages are `he`, `arc` and `grc`. */
    val lang: String,
    /** `primary`, `alias` or `title`. */
    val kind: String,
    /** The normalised Strong's number of this form of the name. */
    val strong: String?,
)

/** A fact that is no link, such as an age. */
@Serializable
data class KgFact(
    /** What the fact is about, such as `age-at-death`: a word of the data, not a text for the user. */
    val key: String,
    val value: String,
    /** `stated`, `inferred` or `uncertain`. */
    val certainty: String,
    /** Values that other readings give for [key]. All facts of one key have the same ones. */
    val alternatives: List<String>,
)

/** Where data of the page comes from. The licences require showing these. */
@Serializable
data class KgSource(
    val key: String,
    val title: String,
    val licence: String,
    /** An http or https address. */
    val url: String?,
    /** The credit in the words that the source asks for. */
    val attribution: String,
)

/** One row of a section. What the fields hold in each section is in `docs/knowledge-graph-page-json.md`. */
@Serializable
data class KgItem(
    /** The entity that the row leads to. */
    val ref: KgRef?,
    /** The verses that the row leads to. */
    val verses: KgVerseRange?,
    /** Text of the data that is neither an entity nor verses. */
    val label: String?,
    /** What the row's entity or verses are to the page. A word of the data, and in some sections any text. */
    val role: String?,
    /** `stated`, `inferred` or `uncertain`. */
    val certainty: String,
    /** Remarks and other readings that belong to this row, separated by line feeds. */
    val note: String?,
    /** More values of the row, by names that depend on the section. */
    val extra: Map<String, String>,
)

@Serializable
data class KgSection(
    val id: String,
    /** The first rows. [KnowledgeGraph.rows] gives the others. */
    val items: List<KgItem>,
    /** How many rows the section has in all. */
    val total: Int,
    /** Other readings that belong to the section and not to one of its rows. A section can have these alone. */
    val notes: List<String>,
    /** In the section `time`: years that the graph does not adopt. A section can have these alone. */
    val otherYears: List<KgOtherYears> = emptyList(),
)

/** An estimate of years that the graph does not adopt, to be shown as a remark beside the rows with the same [role]. */
@Serializable
data class KgOtherYears(
    /** `birth`, `event` or `death`: what the years are of. */
    val role: String,
    /** An astronomical year: 1 BC is 0. */
    val yearFrom: Long,
    val yearTo: Long,
    /** The system that the years come from, null when the graph does not name it. */
    val chronology: String?,
)

@Serializable
data class KgTypeCount(val type: String, val count: Int)

/** The verses of one Bible book that mention an entity. */
@Serializable
data class KgBookCount(
    /** The OSIS id of the book, such as "Gen". */
    val book: String,
    val count: Int,
    /** The position of the book's first row in the section `mentions`. */
    val offset: Int,
    /** What to show: see [KgVerseNames]. The OSIS id when no names were asked for. */
    val name: String = book,
)

/**
 * A page of the knowledge graph, ready to be shown. In JSON the property `type` tells which one it is.
 * The JSON is described for its readers in `docs/knowledge-graph-page-json.md`.
 */
@Serializable
sealed class KgPage {
    @Serializable
    @SerialName("entity")
    data class Entity(
        val key: String,
        /** As [KgRef.type]. */
        val entityType: String,
        /** The display name. */
        val name: String,
        /** The names in the original languages. */
        val originalNames: List<KgName>,
        /** Other names and titles, all in one language. */
        val aliases: List<KgName>,
        /** One line. */
        val summary: String?,
        /** A few sentences. */
        val description: String?,
        val facts: List<KgFact>,
        /** The ways to a theme from the top of the theme tree. Each ends in a theme directly above this one. */
        val themePaths: List<List<KgRef>>,
        /** The books of the section `mentions`, in its order. */
        val mentionBooks: List<KgBookCount>,
        val sections: List<KgSection>,
        val sources: List<KgSource>,
        /** Links to views of the same data. */
        val views: List<KgViewLink> = emptyList(),
    ) : KgPage()

    /** What is in some verses. */
    @Serializable
    @SerialName("verses")
    data class Verses(
        val verses: KgVerseRange,
        val sections: List<KgSection>,
        val sources: List<KgSource>,
        /** Links to views of the same data. */
        val views: List<KgViewLink> = emptyList(),
    ) : KgPage()

    /** There is nothing to show, because what was asked for has no verses of the graph. See [KgKey.NoVerses]. */
    @Serializable
    @SerialName("no-verses")
    data object NoVerses : KgPage()

    /** The entities that a word of a verse can mean. */
    @Serializable
    @SerialName("choice")
    data class Choice(
        val verses: KgVerseRange,
        /** The normalised Strong's number of the word. */
        val strong: String,
        /** As [KgWordResult.isReferring]. */
        val referring: Boolean,
        val sections: List<KgSection>,
        val sources: List<KgSource>,
    ) : KgPage()

    /** The entities linked to a word of the original language. */
    @Serializable
    @SerialName("word")
    data class Word(
        /** The normalised Strong's number of the word. */
        val strong: String,
        val sections: List<KgSection>,
        val sources: List<KgSource>,
    ) : KgPage()

    /** The way in without a verse or a word. */
    @Serializable
    @SerialName("start")
    data class Start(
        /** The entity types that have entities. */
        val types: List<KgTypeCount>,
        val sections: List<KgSection>,
        val sources: List<KgSource>,
        /** Links to views of the same data. */
        val views: List<KgViewLink> = emptyList(),
    ) : KgPage()

    /** The family tree around [focus]. */
    @Serializable
    @SerialName("tree")
    data class Tree(
        val focus: KgRef,
        /** Everyone in the tree once, [focus] first. */
        val people: List<KgTreePerson>,
        val links: List<KgTreeLink>,
        /** Remarks and other readings about the relations of the tree. */
        val notes: List<String>,
        /** Relatives who are not drawn, as in the section `family.kin` of an entity page. */
        val kin: List<KgItem>,
        /** How many generations above and below [focus] were asked for. */
        val up: Int,
        val down: Int,
        /** There is a further generation above or below. */
        val moreUp: Boolean,
        val moreDown: Boolean,
        /** [focus] has siblings, whether they are in the tree or not. */
        val hasSiblings: Boolean,
        val sources: List<KgSource>,
    ) : KgPage()

    /** The places of an entity or of some verses. */
    @Serializable
    @SerialName("map")
    data class Map(
        /** The entity; null when the map is of [verses]. */
        val scope: KgRef?,
        val verses: KgVerseRange?,
        /** The name of either. */
        val title: String,
        val markers: List<KgMarker>,
        val routes: List<KgRoute>,
        /** Places without a position. */
        val notLocated: List<KgRef>,
        val sources: List<KgSource>,
    ) : KgPage()

    /** Events in the order of time. */
    @Serializable
    @SerialName("timeline")
    data class Timeline(
        /** The entity whose events they are; null when it is of all events. */
        val scope: KgRef?,
        /** The system that the years come from. Null when no item has years, or the graph does not name it. */
        val chronology: String?,
        /** How many items there are in all. */
        val total: Int,
        /** The position of the first one of [items] among them. [KnowledgeGraph.timelineRows] gives the others. */
        val offset: Int,
        val items: List<KgTimelineItem>,
        /** The key of the entity that the page was asked to open at, when it has an item. */
        val anchor: String?,
        val sources: List<KgSource>,
    ) : KgPage()

    /** The installed graph has nothing for [key], the string of a [KgKey]. */
    @Serializable
    @SerialName("not-found")
    data class NotFound(val key: String) : KgPage()

    /** No graph that can be used is installed. [key] is the string of a [KgKey]. */
    @Serializable
    @SerialName("unavailable")
    data class Unavailable(val key: String) : KgPage()
}

private val pageJson = Json {
    encodeDefaults = true
    explicitNulls = true
}

/** Every property is always there. Equal pages give equal text. */
fun KgPage.toJson(): String = pageJson.encodeToString(KgPage.serializer(), this).escapeJsLineEnds()

/** The tabs of a Strong's document, their pages written as by [KgPage.toJson]. */
@JvmName("tabsToJson")
fun List<KgTab>.toJson(): String =
    pageJson.encodeToString(ListSerializer(KgTab.serializer()), this).escapeJsLineEnds()

/** The answer of [KnowledgeGraph.rows], written as in a page. */
fun List<KgItem>.toJson(): String =
    pageJson.encodeToString(ListSerializer(KgItem.serializer()), this).escapeJsLineEnds()

/** The answer of [KnowledgeGraph.timelineRows], written as in a page. */
fun List<KgTimelineItem>.timelineToJson(): String =
    pageJson.encodeToString(ListSerializer(KgTimelineItem.serializer()), this).escapeJsLineEnds()

/** The text is run as JavaScript, where U+2028 and U+2029 end a string literal on pre-ES2019 WebViews. */
private fun String.escapeJsLineEnds(): String = replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
