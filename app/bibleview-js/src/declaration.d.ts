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

type IdType = string

type BcvObject = {
    osis: () => string
}

type BcvParserType = {
    include_apocrypha: (enabled: boolean) => void
    parse: (text: string) => BcvObject
    new(): BcvParserType
}

type BcvModule = {
    bcv_parser?: BcvParserType
}

declare module '*.scss';

declare module '*.scss?inline' {
    const content: string;
    export default content;
}

declare module 'bible-passage-reference-parser/js/en_bcv_parser.min' {
    export const bcv_parser: BcvParserType;
}

type UntranslatedStrings = {
    chapterNum: string
    verseNum: string,
    multiDocumentLink: string
}

type TranslatedStrings = {
    bookmarks: string
    bookmarksAndNotes: string
    openMyNotes: string
    openStudyPad: string
    noteText: string
    noteTextWithoutType: string
    crossReferenceText: string
    findAllOccurrences: string
    reportError: string
    retryLoad: string
    errorTitle: string
    warningTitle: string
    normalTitle: string
    footnoteTypeStudy: string
    footnoteTypeExplanation: string
    footnoteTypeVariant: string
    footnoteTypeAlternative: string
    footnoteTypeTranslation: string
    clearLog: string
    editTextPlaceholder: string
    myDocumentEdit: string
    myDocumentEmptyPlaceholder: string
    myDocumentPageUnavailable: string
    inputPlaceholder: string
    inputReference: string
    invalidReference: string
    bookmarkAccurate: string
    bookmarkInaccurate: string
    defaultBook: string
    ok: string
    yes: string
    ambiguousSelection: string
    cancel: string
    removeBookmarkConfirmationTitle: string
    removeBookmarkConfirmation: string
    createdAt: string
    lastUpdatedOn: string
    strongsAndMorph: string
    strongsUncertain: string
    strongsAlternative: string
    externalLink: string
    internalLink: string
    referenceLink: string
    openFootnote: string
    noMyNotesTitle: string
    noMyNotesDescription: string
    emptyStudyPad: string
    doYouWantToDeleteEntry: string
    removeStudyPadConfirmationTitle: string
    dragHelp: string
    addonReadOnly: string
    addonBookmarkThisVerse: string
    openAll: string
    editBookmarkPlaceholder: string
    onlyLabel: string
    wholeBookmark: string
    assignLabelsMenuEntry1: string
    favouriteLabels: string
    recentLabels: string
    bookmarkLabels: string
    refParserHelp: string
    openDownloads: string
    verseShare: string
    verseSpeak: string
    verseCompare: string
    verseMemorize: string
    exploreButton: string
    verseNote: string
    verseMyNotes: string
    verseParagraphBreak: string
    verseShareLong: string
    verseCompareLong: string
    verseMemorizeLong: string
    addMemorizationTarget: string
    addMemorizationTargetLong: string
    removeMemorizationTarget: string
    removeMemorizationTargetLong: string
    markAsMemorized: string
    markedAsMemorized: string
    removeFromTargets: string
    viewReadingProgress: string
    viewReadingProgressSettings: string
    readingProgressPercent: string
    readingProgressPage: string
    readingProgressChapter: string
    listenInLoop: string
    viewHelp: string
    verseNoteLong: string
    verseParagraphBreakLong: string
    addBookmark: string
    selectCustomIconTitle: string
    bookmarkSettingsTitle: string
    customIconLabel: string
    editActionLabel: string
    editActionModeLabel: string
    editActionModeNone: string
    editActionModeAppend: string
    editActionModePrepend: string
    editActionContentLabel: string
    editActionContentPlaceholder: string
    editActionContentRequired: string
    experimentalFeatureTitle: string
    experimentalFeatureHelpTitle: string
    experimentalFeatureHelpContent: string
    insertParagraphBreak: string
    insertSubtitle: string
    invalidTag: string
    invalidClosingTag: string
    unmatchedClosingTag: string
    unclosedTag: string
    unknownError: string
    subtitlePlaceholder: string
    xmlParseError: string
    wordBlur: string
    wordScramble: string
    wordType: string
    wordOrder: string
    typeEverything: string
    tapToStartTyping: string
    wordVisibility: string
    wordVisibilityLight: string
    wordVisibilityDim: string
    wordVisibilityHidden: string
    errorHeatmap: string
    hideUsedButtons: string
    more: string
    loadMore: string
    previousChapter: string
    nextChapter: string
    llmAction: string
    llmActionLong: string
    aiDocumentRegenerate: string
    aiDocumentDelete: string
    aiDocumentsName: string
    aiGeneratedBy: string
    aiGeneratedByWithModel: string
    kgGraphName: string
    kgStart: string
    kgExplore: string
    kgWord: string
    kgChoice: string
    kgChoiceSeveral: string
    kgChoiceOne: string
    kgChoiceReferred: string
    kgNotThisOne: string
    kgNotThisOneReferred: string
    kgTabSeveral: string
    kgTabThemes: string
    kgOpenPage: string
    kgOpenStart: string
    kgOpenDictionary: string
    kgShowAll: string
    kgPartOf: string
    kgLoading: string
    kgLoadFailed: string
    kgSources: string
    kgNothingHere: string
    kgNotFoundTitle: string
    kgNotFound: string
    kgUnavailableTitle: string
    kgUnavailable: string
    kgOtherNames: string
    kgDictionary: string
    kgRoute: string
    kgOthers: string
    kgMentionCount: string
    kgMentionTotal: string
    kgConfidence: string
    kgAbout: string
    kgAboutIn: string
    kgYearBc: string
    kgYearAd: string
    kgYearsBcToAd: string
    kgChronology_ussher: string
    kgCertainty_uncertain: string
    kgType_person: string
    kgType_group: string
    kgType_being: string
    kgType_place: string
    kgType_event: string
    kgType_theme: string
    kgType_thing: string
    kgTypes_person: string
    kgTypes_group: string
    kgTypes_being: string
    kgTypes_place: string
    kgTypes_event: string
    kgTypes_theme: string
    kgTypes_thing: string
    kgFact_role: string
    kgFact_tribe: string
    kgFact_age_at_death: string
    kgFact_occupation: string
    kgSection_family: string
    kgSection_family_father: string
    kgSection_family_mother: string
    kgSection_family_partners: string
    kgSection_family_children: string
    kgSection_family_siblings: string
    kgSection_family_kin: string
    kgSection_sameAs: string
    kgSection_memberOf: string
    kgSection_members: string
    kgSection_places: string
    kgSection_people: string
    kgSection_partOf: string
    kgSection_parts: string
    kgSection_events: string
    kgSection_participants: string
    kgSection_location: string
    kgSection_location_origin: string
    kgSection_location_waypoint: string
    kgSection_location_destination: string
    kgSection_before: string
    kgSection_after: string
    kgSection_time: string
    kgSection_time_birth: string
    kgSection_time_event: string
    kgSection_time_death: string
    kgSection_themes: string
    kgSection_broader: string
    kgSection_narrower: string
    kgSection_related: string
    kgNearby: string
    kgSection_contrast: string
    kgSection_words: string
    kgSection_tagged: string
    kgPassage: string
    kgSection_passages_primary: string
    kgSection_passages_secondary: string
    kgSection_passages_reference: string
    kgSection_locations: string
    kgSection_mentions: string
    kgSection_named: string
    kgSection_referred: string
    kgSection_others: string
    kgSection_candidates: string
    kgSection_entities: string
    kgPredicateRole_legal: string
    kgPredicateRole_adoptive: string
    kgPredicateRole_step: string
    kgPredicateRole_concubine: string
    kgPredicateRole_betrothed: string
    kgPredicateRole_half_sibling: string
    kgPredicateRole_ancestor: string
    kgPredicateRole_descendant: string
    kgPredicateRole_same_as: string
    kgPredicateRole_possibly_same_as: string
    kgPredicateRole_born_in: string
    kgPredicateRole_lived_in: string
    kgPredicateRole_died_in: string
    kgPredicateRole_origin: string
    kgPredicateRole_waypoint: string
    kgPredicateRole_destination: string
    kgPassage_secondary: string
    kgPassage_reference: string
    kgReferredMark: string
    // Links to other views
    kgShowTree: string
    kgShowOnMap: string
    kgMapOfChapter: string
    kgShowTimeline: string
    // Family tree
    kgTree: string
    kgTreeEmpty: string
    kgTreeOnlySiblings: string
    kgTreeOf: string
    kgTreeEarlier: string
    kgTreeLater: string
    kgTreeSiblings: string
    kgTreeZoomIn: string
    kgTreeZoomOut: string
    kgOpenPageOf: string
    kgTreeDashed: string
    kgTreeDotted: string
    kgTreeDouble: string
    kgTreeRing: string
    kgTreeOmitted: string
    kgTreeSons: string
    kgTreeDaughters: string
    kgTreeChildren: string
    kgTreeSome: string
    kgTreeSomeMeans: string
    kgTreeRoleOf: string
    kgTreeAsText: string
    kgTreeParents: string
    kgTreeAncestors: string
    // Map
    kgMap: string
    kgMapEmpty: string
    kgNotLocated: string
    kgMapHint: string
    kgMapZoomIn: string
    kgMapZoomOut: string
    kgMapShowAll: string
    kgMapOf: string
    kgMapShowPlace: string
    kgMapClose: string
    kgMapSeveral: string
    kgMapOtherPositions: string
    kgMapOtherPosition: string
    kgMapDoubtPosition: string
    kgMapDoubtPlace: string
    kgMapDoubtBoth: string
    kgMapDoubtJourneyOf: string
    kgMapDoubtJourneyIn: string
    kgMapDoubtPart: string
    kgMapDoubtStop: string
    kgMapNoPosition: string
    kgMapOnlyJourney: string
    kgMapOnlyPart: string
    kgMapLegendDoubt: string
    kgMapLegendSkipped: string
    kgMapLegendHollow: string
    // Timeline
    kgTimeline: string
    kgTimelineEmpty: string
    kgTimelineOf: string
    kgTimelineShowAll: string
    kgYearsAreEstimates: string
    kgYearUncertain: string
    kgYearUncertainTitle: string
    kgYearUncertainIn: string
    kgYearUncertainText: string
    kgTimelineTimeUncertain: string
    kgTimelinePartUncertain: string
    kgTimelinePlaceUncertain: string
    kgTimelineEarlier: string
    kgTimelineLater: string
}

type Strings = TranslatedStrings & UntranslatedStrings

declare module '@/lang/*.yaml' {
    const content: TranslatedStrings
    export default content;
}
