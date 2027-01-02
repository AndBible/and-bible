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

// The JSON of a knowledge graph page: KgModels.kt field for field, described in docs/knowledge-graph-page-json.md.
// Every property is always there. knowledge-graph-types.spec.ts holds these against the example pages.

export type KgCertainty = "stated" | "inferred" | "uncertain"

export type KgEntityType = "being" | "event" | "group" | "person" | "place" | "theme" | "thing"

export interface KgRef {
    key: string
    type: KgEntityType
    name: string
    summary: string | null
}

/** Verses of the KJVA versification, as `book * 1000000 + chapter * 1000 + verse`. */
export interface KgVerseRange {
    first: number
    last: number
    /** For links. */
    osis: string
    /** For the reader: in the app's book names and the numbers of the window's Bible. */
    name: string
}

export interface KgName {
    name: string
    lang: string
    kind: "primary" | "alias" | "title"
    strong: string | null
}

export interface KgFact {
    key: string
    value: string
    certainty: KgCertainty
    alternatives: string[]
}

export interface KgSource {
    key: string
    title: string
    licence: string
    url: string | null
    attribution: string
}

export interface KgItem {
    ref: KgRef | null
    verses: KgVerseRange | null
    label: string | null
    role: string | null
    certainty: KgCertainty
    note: string | null
    extra: Record<string, string>
}

export interface KgSection {
    id: string
    items: KgItem[]
    total: number
    notes: string[]
    otherYears: KgOtherYears[]
}

/** Years that the graph does not adopt, a remark beside the rows of the same role. */
export interface KgOtherYears {
    role: "birth" | "event" | "death"
    yearFrom: number
    yearTo: number
    chronology: string | null
}

export interface KgTypeCount {
    type: KgEntityType
    count: number
}

export interface KgBookCount {
    book: string
    name: string
    count: number
    offset: number
}

/** A link from a page to a view of the same data. */
export interface KgViewLink {
    kind: "tree" | "map" | "timeline"
    /** The page key of the view. */
    key: string
    /** "chapter" when the map is of the whole chapter around the verses of the page. */
    label: string | null
}

export interface KgEntityPage {
    type: "entity"
    key: string
    entityType: KgEntityType
    name: string
    originalNames: KgName[]
    aliases: KgName[]
    summary: string | null
    description: string | null
    facts: KgFact[]
    themePaths: KgRef[][]
    mentionBooks: KgBookCount[]
    sections: KgSection[]
    sources: KgSource[]
    views: KgViewLink[]
}

export interface KgVersesPage {
    type: "verses"
    verses: KgVerseRange
    sections: KgSection[]
    sources: KgSource[]
    views: KgViewLink[]
}

export interface KgChoicePage {
    type: "choice"
    verses: KgVerseRange
    strong: string
    /** The word only refers to the candidates, as a pronoun or a verb does, and does not name them. */
    referring: boolean
    sections: KgSection[]
    sources: KgSource[]
}

export interface KgWordPage {
    type: "word"
    strong: string
    sections: KgSection[]
    sources: KgSource[]
}

export interface KgStartPage {
    type: "start"
    types: KgTypeCount[]
    sections: KgSection[]
    sources: KgSource[]
    views: KgViewLink[]
}

// Family tree

export interface KgTreePerson {
    ref: KgRef
    gender: "m" | "f" | null
}

/** A relation between two people of a tree; [from] and [to] are entity keys. */
export interface KgTreeLink {
    from: string
    to: string
    /**
     * "parent": [to] is the father or mother of [from]. "ancestor": [to] is an ancestor of [from], with unknown
     * generations between them. "partner", "sibling": [from] is the person in the middle when that one is an end.
     */
    kind: "parent" | "ancestor" | "partner" | "sibling"
    role: string | null
    /** Of a "parent": the place of [from] among the children of [to]. */
    seq: number | null
    certainty: KgCertainty
}

/** The family tree around [focus]. */
export interface KgTreePage {
    type: "tree"
    focus: KgRef
    /** Everyone in the tree once, [focus] first. */
    people: KgTreePerson[]
    links: KgTreeLink[]
    notes: string[]
    /** Relatives who are not drawn. */
    kin: KgItem[]
    /** How many generations above and below [focus] were asked for. */
    up: number
    down: number
    moreUp: boolean
    moreDown: boolean
    hasSiblings: boolean
    sources: KgSource[]
}

// Map

export interface KgCandidate {
    lat: number
    lon: number
    score: number
    label: string | null
}

/** A place of a map at its most likely position. */
export interface KgMarker {
    ref: KgRef
    lat: number
    lon: number
    /** From 0 to 1000, higher is more likely. */
    score: number
    label: string | null
    /** To be drawn as doubtful: for one of the two doubts below, or both. */
    hollow: boolean
    certainty: KgCertainty
    positionUncertain: boolean
    /** It is uncertain that the place belongs on this map. */
    placeUncertain: boolean
    /** The other proposed positions, the most likely first. */
    candidates: KgCandidate[]
}

export interface KgStop {
    /** An entity key. The place has a position when the map has a marker with it. */
    place: string
    /** "origin", "waypoint", "destination" or any other text. */
    role: string | null
    /** It is uncertain that the journey went there. The doubt about the whole leg is in its certainty. */
    uncertain: boolean
}

export interface KgLeg {
    /** The part of the journey that the leg is; null for a journey without parts. */
    event: KgRef | null
    /**
     * The weaker one of two: that the leg is a part of the journey, by the surest way, and that it belongs on this map. The latter is the
     * certainty of the route, or that of a surer reason of the leg itself or of a part that it belongs to. The doubt about
     * a single place is in its "uncertain". An uncertain leg is to be drawn with a broken line, and with the text of the certainty.
     */
    certainty: KgCertainty
    /** In the order of travel, at least two. */
    stops: KgStop[]
}

/** The way of a journey. */
export interface KgRoute {
    event: KgRef
    /** That the journey belongs on this map: the person was on it, or the verses tell of it. */
    certainty: KgCertainty
    legs: KgLeg[]
}

/** The places of an entity or of some verses. */
export interface KgMapPage {
    type: "map"
    /** The entity; null when the map is of [verses]. */
    scope: KgRef | null
    verses: KgVerseRange | null
    /** The name of either. */
    title: string
    markers: KgMarker[]
    routes: KgRoute[]
    /** Places without a position. */
    notLocated: KgRef[]
    sources: KgSource[]
}

// Timeline

export interface KgTimelineItem {
    /** The event, or the person who was born or died. */
    ref: KgRef
    kind: "event" | "birth" | "death"
    /** The position in time. It means nothing beside those of other items. */
    sort: number
    /** An astronomical year: 1 BC is 0. */
    yearFrom: number | null
    yearTo: number | null
    /** That of the year, or without one that of the position in time. It says nothing of the event itself. */
    timeCertainty: KgCertainty
    /** That of the part which the person or place of the timeline has in the event. */
    partCertainty: KgCertainty
    /** The OSIS id of the book of [passage]. */
    book: string | null
    /** Its full name. */
    bookName: string | null
    passage: KgVerseRange | null
}

/** Events in the order of time. */
export interface KgTimelinePage {
    type: "timeline"
    /** The entity whose events they are; null when it is of all events. */
    scope: KgRef | null
    /** The system that the years come from. */
    chronology: string | null
    /** How many items there are in all. */
    total: number
    /** The position of the first one of [items] among them. */
    offset: number
    items: KgTimelineItem[]
    /** The key of the entity that the page was asked to open at, when it has an item. */
    anchor: string | null
    sources: KgSource[]
}

export interface KgNotFoundPage {
    type: "not-found"
    key: string
}

export interface KgUnavailablePage {
    type: "unavailable"
    key: string
}

/** A selection without verses that the graph could know. */
export interface KgNoVersesPage {
    type: "no-verses"
}

export type KgPage =
    KgEntityPage
    | KgVersesPage
    | KgChoicePage
    | KgWordPage
    | KgStartPage
    | KgTreePage
    | KgMapPage
    | KgTimelinePage
    | KgNotFoundPage
    | KgUnavailablePage
    | KgNoVersesPage

/** The base map of the knowledge graph, as its add-on module gives it: only the outer shape is checked. */
export type KgBaseMap = {
    type: "FeatureCollection",
    features: unknown[],
}
