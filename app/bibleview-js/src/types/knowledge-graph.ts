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
}

export interface KgVersesPage {
    type: "verses"
    verses: KgVerseRange
    sections: KgSection[]
    sources: KgSource[]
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
    | KgNotFoundPage
    | KgUnavailablePage
    | KgNoVersesPage

/** The base map of the knowledge graph, as its add-on module gives it: only the outer shape is checked. */
export type KgBaseMap = {
    type: "FeatureCollection",
    features: unknown[],
}
