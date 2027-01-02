/*
 * Copyright (c) 2022-2026 Martin Denham, Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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

import {
    AiDocMarker,
    BookCategory,
    BibleBookmark,
    Label,
    OrdinalRange,
    OsisFragment,
    StudyPadTextItem,
    BaseBookmark,
    GenericBookmark,
    BibleBookmarkToLabel,
    GenericBookmarkToLabel
} from "@/types/client-objects";
import {Nullable} from "@/types/common";
import {KgPage} from "@/types/knowledge-graph";

export type BibleViewDocumentType = "multi" | "osis" | "error" | "bible" | "notes" | "journal" | "memorize"|"knowledge-graph"|"none"

export type DocumentReadingProgress =
    | { kind: "bible", unitStart: number, unitEnd: number, chapterCount: number, currentChapter: number }
    | { kind: "book", fragmentOffset: number, bookOrdinalSpan: number, charCount: number }

export interface BaseDocument {
    id: string
    type: BibleViewDocumentType
}

export type StrongsDocumentState = {
    selectedStrongsDict?: string
    selectedMorphDict?: string
    /**
     * With tabs of the knowledge graph: the [KgTab.key] of the one in front, null when a dictionary was. Absent when the
     * reader chose nothing.
     */
    selectedKgTab?: string | null
}

/** What the knowledge graph has for a tapped word: a tab beside the dictionaries. */
export type KgTab = {
    /** The key of [page], such as `entity/person:abraham`. */
    key: string
    page: KgPage
    /** The Strong's number that led to [page]. */
    strong: string
    /** Whether the word means what [page] shows is open to doubt. */
    uncertain: boolean
    /** The word only refers to what [page] shows, as a pronoun or a verb does, and does not name it. */
    referring: boolean
    /** The key of the page with all that the word can mean here, when [page] is only one of them. */
    choiceKey: string | null
    /** As [referring], for the page of [choiceKey]. */
    choiceReferring: boolean
}

export interface MultiFragmentDocument extends BaseDocument {
    type: "multi"
    osisFragments: OsisFragment[]
    compare: boolean
    contentType?: "strongs" | null
    state?: StrongsDocumentState
    /** Absent when the knowledge graph has nothing for the word. */
    knowledgeGraph?: KgTab[]
}


export interface CommentaryRange {
    startOsisRef: string
    endOsisRef: string
    name: string
}

interface BaseOsisDocument extends BaseDocument {
    osisFragment: OsisFragment
    bookInitials: string
    bookCategory: BookCategory
    bookAbbreviation: string
    bookName: string
    key: string
    v11n: string
    osisRef: string
    annotateRef: string
    genericBookmarks: GenericBookmark[]
    ordinalRange: OrdinalRange
    readingProgress: DocumentReadingProgress | null
    isNativeHtml: boolean
    isMyDocument: boolean
    isAiDocument: boolean
    myDocumentPageId: string | null
    sourcePromptId: string | null
    sourcePromptName: string | null
    sourceModelName: string | null
    aiDocMarkers: AiDocMarker[]
}

export interface OsisDocument extends BaseOsisDocument {
    type: "osis",
    highlightedOrdinalRange: Nullable<OrdinalRange>
    commentaryRange: Nullable<CommentaryRange>
}

export interface ErrorDocument extends BaseDocument {
    type: "error"
    errorMessage: string
    severity: "NORMAL" | "WARNING" | "ERROR"
    /** A failed load of the window's document: the page offers an `ab-retry://` link that loads it again. */
    retry?: boolean
}

export interface BibleDocumentType extends BaseOsisDocument {
    type: "bible"
    bookmarks: BibleBookmark[]
    bibleBookName: string
    addChapter: boolean
    chapterNumber: number
    originalOrdinalRange: OrdinalRange
    memorizedOrdinals?: number[]
    targetOrdinals?: number[]
    chapterReadCount?: number
}

export interface MyNotesDocument extends BaseDocument {
    type: "notes"
    bookmarks: BibleBookmark[]
    verseRange: string
    ordinalRange: OrdinalRange
}

export interface StudyPadDocument extends BaseDocument {
    type: "journal"
    bookmarks: BaseBookmark[]
    genericBookmarks: GenericBookmark[]
    bookmarkToLabels: BibleBookmarkToLabel[]
    genericBookmarkToLabels: GenericBookmarkToLabel[]
    journalTextEntries: StudyPadTextItem[]
    label: Label
}

/** A page of the Bible knowledge graph. */
export interface KnowledgeGraphDocument extends BaseDocument {
    type: "knowledge-graph"
    /** The page key, such as `entity/person:abraham`. */
    key: string
    page: KgPage
}

export type AnyDocument =
    StudyPadDocument
    | MyNotesDocument
    | BibleDocumentType
    | ErrorDocument
    | OsisDocument
    | MultiFragmentDocument
    | KnowledgeGraphDocument

export type DocumentOfType<T extends BibleViewDocumentType> =
    T extends "journal" ? StudyPadDocument :
        T extends "notes" ? MyNotesDocument :
            T extends "bible" ? BibleDocumentType :
                T extends "error" ? ErrorDocument :
                    T extends "osis" ? OsisDocument :
                        T extends "multi" ? MultiFragmentDocument :
                            T extends "memorize" ? MemorizeDocument :
                                T extends "knowledge-graph" ? KnowledgeGraphDocument :
                                    BaseDocument


// types for ReadingProgressSettings
export type WordVisibility = 'light' | 'dim' | 'hidden';

export type ReadingProgressSettings = {
    autoMarkMemorized: boolean;
    memorizeTypeFullWords: boolean;
    memorizeWordVisibility: WordVisibility;
    memorizeErrorHeatmap: boolean;
    memorizeScrambleHideUsed: boolean;
    memorizeIncludeReference: boolean;
}

// types for MemorizeDocument
export type MemorizeTextItem = {
    key: string;
    text: string;
}

export enum MemorizeStateModeEnum {
    BLUR = 'blur',
    SCRAMBLE = 'scramble',
    TYPE = 'type',
    ORDER = 'order'
}

export type MemorizeStateMode = MemorizeStateModeEnum[keyof MemorizeStateModeEnum];
export type MemorizeModeConfig = any

export type MemorizeState = {
    mode: MemorizeStateMode
    modeConfig: MemorizeModeConfig
}

export type DocumentState = {
    memorize: MemorizeState
}

export interface MemorizeDocument extends BaseDocument{
    type: "memorize"
    title: string
    texts: MemorizeTextItem[]
    state?: DocumentState
    bookInitials?: string
    v11n?: string
    osisRef?: string
    startOrdinal?: number
    endOrdinal?: number
    memorizedOrdinals?: number[]
    targetOrdinals?: number[]
    readingProgressSettings?: ReadingProgressSettings
}

export function isOsisDocument(t: AnyDocument): t is OsisDocument {
    return t.type === "osis";
}

export interface MyDocumentPageEditInfo {
    pageId: string
    contentType: "MARKDOWN" | "HTML"
    content: string
    title: string
    sourcePromptId: string | null
}
