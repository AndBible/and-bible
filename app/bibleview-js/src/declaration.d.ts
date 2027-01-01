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
}

type Strings = TranslatedStrings & UntranslatedStrings

declare module '@/lang/*.yaml' {
    const content: TranslatedStrings
    export default content;
}
