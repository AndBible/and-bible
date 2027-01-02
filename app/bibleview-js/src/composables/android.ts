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


import {emit} from "@/eventbus";
import {Deferred, rangeInside, setupDocumentEventListener, sleep, stubsFor} from "@/utils";
import {onMounted, reactive, Ref} from "vue";
import {calculateOffsetToVerse, ReachedRootError, selectedText} from "@/dom";
import {isFunction, union} from "lodash";
import {Config, errorBox, StrongsTabKind} from "@/composables/config";
import {AsyncFunc, StudyPadEntryType, JSONString, LogEntry, Nullable, ReadingSource} from "@/types/common";
import {
    BaseBookmark,
    CombinedRange,
    EditAction,
    StudyPadBibleBookmarkItem,
    StudyPadGenericBookmarkItem,
    StudyPadItem,
    StudyPadTextItem,
    TextContentType,
} from "@/types/client-objects";
import {AnyDocument, ReadingProgressSettings} from "@/types/documents";
import {KgBaseMap, KgItem, KgPage, KgTimelineItem} from "@/types/knowledge-graph";
import {isBibleBookmark, isGenericBookmark, isWholePageBookmark} from "@/composables/bookmarks";

export type BibleJavascriptInterface = {
    scrolledToOrdinal: (key: string, ordinal: number) => void,
    setClientReady: () => void,
    setLimitAmbiguousModalSize: (value: boolean) => void,
    requestMoreToBeginning: AsyncFunc,
    requestMoreToEnd: AsyncFunc,
    refChooserDialog: AsyncFunc,
    parseRef: (callId: number, s: String) => void,
    saveBookmarkNote: (bookmarkId: IdType, note: Nullable<string>, madeFrom: Nullable<string>, contentType: Nullable<TextContentType>) => void,
    saveGenericBookmarkNote: (bookmarkId: IdType, note: Nullable<string>, madeFrom: Nullable<string>, contentType: Nullable<TextContentType>) => void,
    removeBookmark: (bookmarkId: IdType) => void,
    removeGenericBookmark: (bookmarkId: IdType) => void,
    assignLabels: (bookmarkId: IdType) => void,
    genericAssignLabels: (bookmarkId: IdType) => void,
    console: (loggerName: string, message: string) => void
    selectionCleared: () => void,
    documentShown: (generation: number) => void,
    reportInputFocus: (newValue: boolean) => void,
    openExternalLink: (link: string) => void,
    openEpubLink: (bookInitials: string, toKey: string, toId: string) => void,
    openDownloads: () => void,
    setEditing: (enabled: boolean) => void,
    createNewStudyPadEntry: (labelId: IdType, entryType?: StudyPadEntryType, afterEntryId?: IdType) => void,
    deleteStudyPadEntry: (studyPadId: IdType) => void,
    removeBookmarkLabel: (bookmarkId: IdType, labelId: IdType) => void,
    removeGenericBookmarkLabel: (bookmarkId: IdType, labelId: IdType) => void,
    updateOrderNumber: (labelId: IdType, data: JSONString) => void,
    setStudyPadCursor: (labelId: IdType, orderNumber: number) => void,
    getActiveLanguages: () => string,
    toast: (text: string) => void,
    updateStudyPadTextEntry: (data: JSONString) => void,
    updateStudyPadTextEntryText: (id: IdType, text: string, madeFrom: Nullable<string>, contentType: Nullable<TextContentType>) => void,
    updateBookmarkToLabel: (data: JSONString) => void
    updateGenericBookmarkToLabel: (data: JSONString) => void
    shareBookmarkVerse: (bookmarkId: IdType) => void,
    shareVerse: (bookInitials: string, startOrdinal: number, endOrdinal: number) => void,
    copyVerse: (bookInitials: string, startOrdinal: number, endOrdinal: number) => void,
    addBookmark: (bookInitials: string, startOrdinal: number, endOrdinal: number, addNote: boolean) => void,
    bookmarkAddonVerse: (bookmarkId: IdType) => void,
    addGenericBookmark: (bookInitials: string, osisRef: string, startOrdinal: number, endOrdinal: number, addNote: boolean) => void,
    addParagraphBreakBookmark: (bookInitials: string, startOrdinal: number, endOrdinal: number) => void,
    addGenericParagraphBreakBookmark: (bookInitials: string, osisRef: string, startOrdinal: number, endOrdinal: number) => void,
    createWholePageBookmark: (bookInitials: string, bookKey: string) => void,
    compare: (bookInitials: string, verseOrdinal: number, endOrdinal: number) => void,
    exploreVerses: (bookInitials: string, startOrdinal: number, endOrdinal: number) => void,
    memorize: (bookInitials: string, verseOrdinal: number, endOrdinal: number) => void,
    markAsMemorized: (bookInitials: string, startOrdinal: number, endOrdinal: number) => void,
    addMemorizationTarget: (bookInitials: string, startOrdinal: number, endOrdinal: number) => void,
    unmarkMemorized: (bookInitials: string, startOrdinal: number, endOrdinal: number) => void,
    removeMemorizationTarget: (bookInitials: string, startOrdinal: number, endOrdinal: number) => void,
    openReadingProgress: (tab: number) => void,
    openReadingProgressSettings: () => void,
    recordChapterRead: (bookInitials: string, startOrdinal: number, chapter: number, source: ReadingSource) => void,
    openChapterReadHistory: (bookInitials: string, startOrdinal: number, chapter: number) => void,
    openStudyPad: (labelId: IdType, bookmarkId: IdType) => void,
    openMyNotes: (v11n: string, ordinal: number) => void,
    speak: (bookInitials: string, v11n: string, startOrdinal: number, endOrdinal: number) => void,
    speakGeneric: (bookInitials: string, osisRef: string, startOrdinal: number, endOrdinal: number) => void,
    speakMemorizationLoop: (bookInitials: string, v11n: string, startOrdinal: number, endOrdinal: number) => void,
    setAsPrimaryLabel: (bookmarkId: IdType, labelId: IdType) => void,
    setAsPrimaryLabelGeneric: (bookmarkId: IdType, labelId: IdType) => void,
    toggleBookmarkLabel: (bookmarkId: IdType, labelId: IdType) => void,
    toggleGenericBookmarkLabel: (bookmarkId: IdType, labelId: IdType) => void,
    reportModalState: (value: boolean) => void,
    reportPressInModal: (value: boolean) => void,
    setBookmarkWholeVerse: (bookmarkId: IdType, value: boolean) => void,
    setGenericBookmarkWholeVerse: (bookmarkId: IdType, value: boolean) => void,
    setBookmarkCustomIcon: (bookmarkId: IdType, value: Nullable<string>) => void,
    setBookmarkEditAction: (bookmarkId: IdType, value: string) => void,
    setGenericBookmarkCustomIcon: (bookmarkId: IdType, value: Nullable<string>) => void,
    toggleCompareDocument: (documentId: string) => void,
    helpDialog: (content: string, title: Nullable<string>) => void,
    shareHtml: (html: string) => void,
    helpBookmarks: () => void,
    showHelpDialog: (scopeKey: string) => void,
    onKeyDown: (key: string) => void,
    crash: () => void,
    saveState: (newState: string) => void,
    setReadingProgressSettings: (json: string) => void,
    goToNextChapter: () => void,
    goToPreviousChapter: () => void,
    llmAction: (bookInitials: string, startOrdinal: number, endOrdinal: number, text: string) => void,
    llmActionGeneric: (bookInitials: string, osisRef: string, startOrdinal: number, endOrdinal: number, text: string) => void,
    noteEditorLlmAction: (contextJson: string) => void,
    getMyDocumentPageRawContent: (callId: number, bookInitials: string, pageKey: string) => void,
    kgRows: (callId: number, key: string, section: string, offset: number, limit: number) => void,
    kgBaseMap: (callId: number) => void,
    kgTree: (callId: number, entity: string, up: number, down: number, siblings: boolean) => void,
    kgTimelineRows: (callId: number, key: string, offset: number, limit: number) => void,
    setStrongsLastTabKind: (kind: string) => void,
    saveMyDocumentPageContent: (bookInitials: string, pageId: string, content: string, title: string | null) => void,
    reloadMyDocumentPage: (bookInitials: string) => void,
    regenerateMyDocumentPage: (pageId: string) => void,
    deleteMyDocumentPage: (pageId: string) => void,
    shareMyDocumentContent: (bookInitials: string, pageKey: string) => void,
    copyMyDocumentContent: (bookInitials: string, pageKey: string) => void,
    openPromptEditor: (promptId: string) => void,
    openAiDocPage: (documentInitials: string, pageKey: string) => void,
}

export type UseAndroid = ReturnType<typeof useAndroid>

let callId = 0;

export const logEntries = reactive<LogEntry[]>([])

const logEntriesTemp: LogEntry[] = [];

function addLog(logEntry: Pick<LogEntry, "type" | "msg">) {
    const previous = logEntriesTemp.find(v => v.msg === logEntry.msg && v.type === logEntry.type);
    if (previous) {
        previous.count++;
        return;
    }
    logEntriesTemp.push({...logEntry, count: 1});
}

let logSyncEnabled = false;

export async function enableLogSync(value: boolean) {
    logSyncEnabled = value;
    while (logSyncEnabled) {
        await sleep(1000)
        if (logEntriesTemp.length > logEntries.length) {
            logEntries.push(...logEntriesTemp.slice(logEntries.length, logEntriesTemp.length));
        }
    }
}

export function clearLog() {
    logEntriesTemp.splice(0);
    logEntries.splice(0);
}

export function patchAndroidConsole() {
    const origConsole = window.console;
    window.bibleViewDebug.logEntries = logEntries;
    // Override normal console, so that argument values also propagate to Android logcat
    const enableAndroidLogging = process.env.NODE_ENV !== "development";
    window.console = {
        ...origConsole,
        _msg(s, args) {
            const printableArgs = args.map(v => isFunction(v) ? v : v ? JSON.stringify(v).slice(0, 500) : v);
            return `${s} ${printableArgs}`
        },
        flog(s, ...args) {
            if (enableAndroidLogging && errorBox) window.android.console('flog', this._msg(s, args))
            origConsole.log(this._msg(s, args))
        },
        log(s, ...args) {
            if (enableAndroidLogging && errorBox) window.android.console('log', this._msg(s, args))
            origConsole.log(s, ...args)
        },
        error(s, ...args) {
            if (errorBox) {
                addLog({type: "ERROR", msg: this._msg(s, args)});
                if (enableAndroidLogging) window.android.console('error', this._msg(s, args))
            }
            origConsole.error(s, ...args)
        },
        warn(s, ...args) {
            if (errorBox) {
                addLog({type: "WARN", msg: this._msg(s, args)});
                if (enableAndroidLogging) window.android.console('warn', this._msg(s, args))
            }
            origConsole.warn(s, ...args)
        }
    }
}

export type QuerySelection = {
    bookInitials: string
    osisRef: string
    startOrdinal: number,
    startOffset: number,
    endOrdinal: number,
    endOffset: number,
    bookmarks: IdType[],
    text: string
}

const LOGGED_LENGTH = 200;

/** What the log says of an answer from native. A whole one can be very large, such as the base map of a knowledge graph. */
function describeAnswer(value: unknown): string {
    if (typeof value === "string") return `${value.slice(0, LOGGED_LENGTH)} (${value.length} characters)`;
    if (Array.isArray(value)) return `array of ${value.length}`;
    return value === null ? "null" : typeof value;
}

export function useAndroid({bookmarks}: { bookmarks: Ref<BaseBookmark[]> }, config: Config) {
    const responsePromises = new Map();

    function response(callId: number, returnValue: any) {
        const val = responsePromises.get(callId);
        if (val) {
            const {promise, func} = val;
            responsePromises.delete(callId);
            console.log("Returning response from async android function: ", func, callId, describeAnswer(returnValue));
            promise.resolve(returnValue);
        } else {
            console.error("Promise not found for callId", callId)
        }
    }

    function querySelection(): QuerySelection | string | null {
        const selection = window.getSelection()!;
        if (selection.rangeCount < 1 || selection.isCollapsed) return null;
        const selectionOnly = selectedText(selection);
        const range = selection.getRangeAt(0)!;
        const documentElem: HTMLElement = range.startContainer.parentElement!.closest(".document")!;
        if (!documentElem) {
            console.log(`querySelection: returning only selection ${selectionOnly}`)
            return selectionOnly
        }

        const bookInitials = documentElem.dataset.bookInitials!;
        const osisRef = documentElem.dataset.osisRef!;
        let startOrdinal: number, startOffset: number, endOrdinal: number, endOffset: number;

        try {
            ({ordinal: startOrdinal, offset: startOffset} =
                calculateOffsetToVerse(range.startContainer, range.startOffset));

            ({ordinal: endOrdinal, offset: endOffset} =
                calculateOffsetToVerse(range.endContainer, range.endOffset));

        } catch (e) {
            if (e instanceof ReachedRootError) {
                console.log(`querySelection: ReachedRootError, returning only selection ${selectionOnly}`)
                return selectionOnly
            } else {
                throw e;
            }
        }

        function bookmarkRange(b: BaseBookmark): CombinedRange | null {
            if (isWholePageBookmark(b)) return null;
            const offsetRange = b.offsetRange || [0, null]
            if (b.bookInitials !== bookInitials) {
                offsetRange[0] = 0;
                offsetRange[1] = null;
            }
            return [[b.ordinalRange![0], offsetRange[0]], [b.ordinalRange![1], offsetRange[1]]]
        }

        const filteredBookmarks = bookmarks.value.filter(b => {
            const range = bookmarkRange(b);
            return range && rangeInside(range, [[startOrdinal, startOffset], [endOrdinal, endOffset]]);
        });

        const deleteBookmarks = union(filteredBookmarks.map(b => b.id));

        const returnSelection: QuerySelection = {
            bookInitials,
            osisRef,
            startOrdinal,
            startOffset,
            endOrdinal,
            endOffset,
            bookmarks: deleteBookmarks,
            text: selectionOnly
        }

        console.log(`querySelection: returning selection`, {returnSelection})
        return returnSelection;
    }

    window.bibleView.response = response;
    window.bibleView.emit = emit;
    window.bibleView.querySelection = querySelection

    async function deferredCall(func: AsyncFunc): Promise<any> {
        const promise = new Deferred();
        const thisCall = callId++;
        responsePromises.set(thisCall, {func, promise});
        console.log("Calling async android function: ", func, thisCall);
        func(thisCall);
        const returnValue = await promise.wait();
        console.log("Response from async android function: ", thisCall, describeAnswer(returnValue));
        return returnValue
    }

    async function requestPreviousChapter(): Promise<Nullable<AnyDocument>> {
        return deferredCall((callId) => window.android.requestMoreToBeginning(callId));
    }

    async function requestNextChapter(): Promise<Nullable<AnyDocument>> {
        return deferredCall((callId) => window.android.requestMoreToEnd(callId));
    }

    async function refChooserDialog(): Promise<string> {
        return deferredCall((callId) => window.android.refChooserDialog(callId));
    }

    function scrolledToOrdinal(key: string, ordinal: Nullable<number>) {
        if (ordinal == null || ordinal < 0) return;
        window.android.scrolledToOrdinal(key, ordinal)
    }

    /**
     * [madeFrom]: the text the editor started from, or saved last. Native never replaces a synced text it has not shown.
     * [contentType]: what the editor writes. Native does not know it for a note that was emptied (#4400).
     */
    function saveBookmarkNote(bookmark: BaseBookmark, noteText: Nullable<string>, madeFrom: Nullable<string>, contentType: Nullable<TextContentType>) {
        if(isBibleBookmark(bookmark)) {
            window.android.saveBookmarkNote(bookmark.id, noteText, madeFrom, contentType);
        } else if(isGenericBookmark(bookmark)) {
            window.android.saveGenericBookmarkNote(bookmark.id, noteText, madeFrom, contentType);
        }
    }

    function removeBookmark(bookmark: BaseBookmark) {
        if(isBibleBookmark(bookmark)) {
            window.android.removeBookmark(bookmark.id);
        } else if(isGenericBookmark(bookmark)) {
            window.android.removeGenericBookmark(bookmark.id);
        }
    }

    function assignLabels(bookmark: BaseBookmark) {
        if (isBibleBookmark(bookmark)) {
            window.android.assignLabels(bookmark.id);
        } else if(isGenericBookmark(bookmark)) {
            window.android.genericAssignLabels(bookmark.id);
        }
    }

    function toggleBookmarkLabel(bookmark: BaseBookmark, labelId: IdType) {
        if(isBibleBookmark(bookmark)) {
            window.android.toggleBookmarkLabel(bookmark.id, labelId);
        } else if(isGenericBookmark(bookmark)) {
            window.android.toggleGenericBookmarkLabel(bookmark.id, labelId);
        }
    }

    function setClientReady() {
        window.android.setClientReady();
    }

    /** The page shows the document of [generation] now (see bridge/document-generation.ts, #3975). */
    function documentShown(generation: number) {
        window.android.documentShown(generation);
    }

    function reportInputFocus(value: boolean) {
        window.android.reportInputFocus(value);
    }

    function openExternalLink(link: string) {
        window.android.openExternalLink(link);
    }

    function openEpubLink(bookInitials: string, toKey: string, toId: string) {
        window.android.openEpubLink(bookInitials, toKey, toId);
    }

    function setEditing(value: boolean) {
        window.android.setEditing(value);
    }

    function createNewStudyPadEntry(labelId: IdType, afterEntryType: StudyPadEntryType = "none", afterEntryId: IdType = "") {
        window.android.createNewStudyPadEntry(labelId, afterEntryType, afterEntryId);
    }

    function deleteStudyPadEntry(studyPadId: IdType) {
        window.android.deleteStudyPadEntry(studyPadId);
    }

    function getActiveLanguages(): string[] {
        return JSON.parse(window.android.getActiveLanguages());
    }

    function removeBookmarkLabel(bookmark: BaseBookmark, labelId: IdType) {
        if(isBibleBookmark(bookmark)) {
            window.android.removeBookmarkLabel(bookmark.id, labelId);
        } else if(isGenericBookmark(bookmark)) {
            window.android.removeGenericBookmarkLabel(bookmark.id, labelId);
        }
    }

    function shareBookmarkVerse(bookmark: BaseBookmark) {
        if(isBibleBookmark(bookmark)) {
            window.android.shareBookmarkVerse(bookmark.id);
        } else {
            console.error("Only bible bookmarks supported for share feature")
        }
    }

    function shareVerse(bookInitials: string, startOrdinal: number, endOrdinal?: number) {
        window.android.shareVerse(bookInitials, startOrdinal, endOrdinal ? endOrdinal : -1);
    }

    function copyVerse(bookInitials: string, startOrdinal: number, endOrdinal?: number) {
        window.android.copyVerse(bookInitials, startOrdinal, endOrdinal ? endOrdinal : -1);
    }

    function addBookmark(bookInitials: string, startOrdinal: number, endOrdinal?: number, addNote: boolean = false) {
        window.android.addBookmark(bookInitials, startOrdinal, endOrdinal ? endOrdinal : -1, addNote);
    }

    /** "Bookmark this verse" on a read-only add-on collection bookmark: a new own bookmark of the same range. */
    function bookmarkAddonVerse(bookmark: BaseBookmark) {
        window.android.bookmarkAddonVerse(bookmark.id);
    }

    function addGenericBookmark(bookInitials: string, osisRef: string, startOrdinal: number, endOrdinal?: number, addNote: boolean = false) {
        window.android.addGenericBookmark(bookInitials, osisRef, startOrdinal, endOrdinal ? endOrdinal : -1, addNote);
    }

    function addParagraphBreakBookmark(bookInitials: string, startOrdinal: number, endOrdinal?: number) {
        window.android.addParagraphBreakBookmark(bookInitials, startOrdinal, endOrdinal ? endOrdinal : -1);
    }

    function addGenericParagraphBreakBookmark(bookInitials: string, osisRef: string, startOrdinal: number, endOrdinal?: number) {
        window.android.addGenericParagraphBreakBookmark(bookInitials, osisRef, startOrdinal, endOrdinal ? endOrdinal : -1);
    }

    function createWholePageBookmark(bookInitials: string, bookKey: string) {
        window.android.createWholePageBookmark(bookInitials, bookKey);
    }

    function compare(bookInitials: string, startOrdinal: number, endOrdinal?: number) {
        window.android.compare(bookInitials, startOrdinal, endOrdinal ? endOrdinal : -1);
    }

    function exploreVerses(bookInitials: string, startOrdinal: number, endOrdinal?: number) {
        window.android.exploreVerses(bookInitials, startOrdinal, endOrdinal ? endOrdinal : -1);
    }

    function memorize(bookInitials: string, startOrdinal: number, endOrdinal?: number) {
        window.android.memorize(bookInitials, startOrdinal, endOrdinal ? endOrdinal : -1);
    }

    function markAsMemorized(bookInitials: string, startOrdinal: number, endOrdinal: number) {
        window.android.markAsMemorized(bookInitials, startOrdinal, endOrdinal);
    }

    function addMemorizationTarget(bookInitials: string, startOrdinal: number, endOrdinal?: number) {
        window.android.addMemorizationTarget(bookInitials, startOrdinal, endOrdinal ? endOrdinal : -1);
    }

    function unmarkMemorized(bookInitials: string, startOrdinal: number, endOrdinal: number) {
        window.android.unmarkMemorized(bookInitials, startOrdinal, endOrdinal);
    }

    function removeMemorizationTarget(bookInitials: string, startOrdinal: number, endOrdinal: number) {
        window.android.removeMemorizationTarget(bookInitials, startOrdinal, endOrdinal);
    }

    function openReadingProgress(tab: number = 0) {
        window.android.openReadingProgress(tab);
    }

    function openReadingProgressSettings() {
        window.android.openReadingProgressSettings();
    }

    function recordChapterRead(bookInitials: string, startOrdinal: number, chapter: number, source: ReadingSource) {
        window.android.recordChapterRead(bookInitials, startOrdinal, chapter, source);
    }

    function openChapterReadHistory(bookInitials: string, startOrdinal: number, chapter: number) {
        window.android.openChapterReadHistory(bookInitials, startOrdinal, chapter);
    }

    function openStudyPad(labelId: IdType, bookmark: BaseBookmark) {
        if(isBibleBookmark(bookmark) || isGenericBookmark(bookmark)) {
            // Exceptionally here bookmark type does not matter
            window.android.openStudyPad(labelId, bookmark.id);
        }
    }

    function openMyNotes(v11n: string, ordinal: number) {
        window.android.openMyNotes(v11n, ordinal);
    }

    function speak(bookInitials: string, v11n: string, startOrdinal: number, endOrdinal?: number) {
        window.android.speak(bookInitials, v11n, startOrdinal, endOrdinal ? endOrdinal : -1);
    }

    function speakGeneric(bookInitials: string, osisRef: string, startOrdinal: number, endOrdinal?: number) {
        window.android.speakGeneric(bookInitials, osisRef, startOrdinal, endOrdinal ? endOrdinal : -1);
    }

    function speakMemorizationLoop(bookInitials: string, v11n: string, startOrdinal: number, endOrdinal: number) {
        window.android.speakMemorizationLoop(bookInitials, v11n, startOrdinal, endOrdinal);
    }

    function openDownloads() {
        window.android.openDownloads();
    }

    async function parseRef(s: string): Promise<string> {
        const result = await deferredCall((callId) => window.android.parseRef(callId, s))
        return result ?? ""
    }

    function updateOrderNumber(
        labelId: IdType,
        bookmarks: StudyPadBibleBookmarkItem[],
        genericBookmarks: StudyPadGenericBookmarkItem[],
        studyPadTextItems: StudyPadTextItem[]
    ) {
        const orderNumberPairs: (l: StudyPadItem[]) => {first: IdType, second: number}[] =
            l => l.map((v: StudyPadItem) => ({first: v.id, second: v.orderNumber}))
        window.android.updateOrderNumber(labelId, JSON.stringify(
            {
                bookmarks: orderNumberPairs(bookmarks),
                genericBookmarks: orderNumberPairs(genericBookmarks),
                studyPadTextItems: orderNumberPairs(studyPadTextItems)
            })
        );
    }

    function setStudyPadCursor(labelId: IdType, orderNumber: number) {
        window.android.setStudyPadCursor(labelId, orderNumber);
    }

    function toast(text: string) {
        window.android.toast(text);
    }

    /** A new text of an entry comes with [madeFrom] and [contentType], as in [saveBookmarkNote]; other changes have none. */
    function updateStudyPadEntry(entry: StudyPadItem, changes: Partial<StudyPadItem> & {text?: never}): void;
    function updateStudyPadEntry(entry: StudyPadItem, changes: {text: string}, madeFrom: Nullable<string>, contentType: Nullable<TextContentType>): void;
    function updateStudyPadEntry(entry: StudyPadItem, changes: Partial<StudyPadItem>, madeFrom: Nullable<string> = null, contentType: Nullable<TextContentType> = null) {
        const changedEntry = {...entry, ...changes}
        if (entry.type === "journal") {
            const {text, ...rest} = changes;
            if(text !== undefined) {
                window.android.updateStudyPadTextEntryText(entry.id, text, madeFrom, contentType);
            }
            if(Object.keys(rest).length > 0) {
                window.android.updateStudyPadTextEntry(JSON.stringify(changedEntry as StudyPadTextItem));
            }
        } else if (entry.type === "bookmark" || entry.type === "generic-bookmark") {
            const changedBookmarkItem = changedEntry as StudyPadBibleBookmarkItem
            const e = {
                bookmarkId: changedBookmarkItem.id,
                labelId: changedBookmarkItem.bookmarkToLabel.labelId,
                indentLevel: changedBookmarkItem.indentLevel,
                orderNumber: changedBookmarkItem.orderNumber,
                expandContent: changedBookmarkItem.expandContent,
            }
            if(isBibleBookmark(entry)) {
                window.android.updateBookmarkToLabel(JSON.stringify(e));
            } else if(isGenericBookmark(entry)) {
                window.android.updateGenericBookmarkToLabel(JSON.stringify(e));
            }
        }
    }

    function setAsPrimaryLabel(bookmark: BaseBookmark, labelId: IdType) {
        if(isBibleBookmark(bookmark)) {
            window.android.setAsPrimaryLabel(bookmark.id, labelId);
        } else if(isGenericBookmark(bookmark)) {
            window.android.setAsPrimaryLabelGeneric(bookmark.id, labelId);
        }
    }

    function setBookmarkWholeVerse(bookmark: BaseBookmark, value: boolean) {
        if(isBibleBookmark(bookmark)) {
            window.android.setBookmarkWholeVerse(bookmark.id, value);
        } else {
            window.android.setGenericBookmarkWholeVerse(bookmark.id, value);
        }
    }

    function setCustomIcon(bookmark: BaseBookmark, value: Nullable<string>) {
        if(isBibleBookmark(bookmark)) {
            window.android.setBookmarkCustomIcon(bookmark.id, value);
        } else {
            window.android.setGenericBookmarkCustomIcon(bookmark.id, value);
        }
    }

    function setEditAction(bookmark: BaseBookmark, value: EditAction) {
        window.android.setBookmarkEditAction(bookmark.id, JSON.stringify(value));
    }

    function reportModalState(value: boolean) {
        window.android.reportModalState(value)
    }

    function reportPressInModal(value: boolean) {
        window.android.reportPressInModal(value)
    }

    function toggleCompareDocument(docId: string) {
        window.android.toggleCompareDocument(docId);
    }

    function helpDialog(content: string, title: Nullable<string> = null) {
        window.android.helpDialog(content, title);
    }

    function helpBookmarks() {
        window.android.helpBookmarks();
    }

    function showHelpDialog(scopeKey: string) {
        window.android.showHelpDialog(scopeKey);
    }

    function setLimitAmbiguousModalSize(value: boolean) {
        window.android.setLimitAmbiguousModalSize(value);
    }

    function setStrongsLastTabKind(kind: StrongsTabKind) {
        window.android.setStrongsLastTabKind(kind);
    }

    function shareHtml(value: string) {
        window.android.shareHtml(value);
    }

    function onKeyDown(key: string) {
        window.android.onKeyDown(key);
    }

    function saveState(newState: any) {
        window.android.saveState(JSON.stringify(newState));
    }

    /** Sends the changed settings only; native keeps the value of every field that is left out. */
    function setReadingProgressSettings(changes: Partial<ReadingProgressSettings>) {
        window.android.setReadingProgressSettings(JSON.stringify(changes));
    }

    function goToNextChapter() {
        window.android.goToNextChapter();
    }

    function goToPreviousChapter() {
        window.android.goToPreviousChapter();
    }

    function llmAction(bookInitials: string, startOrdinal: number, endOrdinal?: number, text?: string) {
        window.android.llmAction(bookInitials, startOrdinal, endOrdinal ? endOrdinal : -1, text ?? "");
    }

    function llmActionGeneric(bookInitials: string, osisRef: string, startOrdinal: number, endOrdinal?: number, text?: string) {
        window.android.llmActionGeneric(bookInitials, osisRef, startOrdinal, endOrdinal ? endOrdinal : -1, text ?? "");
    }

    function noteEditorLlmAction(entityType: string, entityId: string, currentText: string, contentType: string) {
        window.android.noteEditorLlmAction(JSON.stringify({entityType, entityId, currentText, contentType}));
    }

    async function getMyDocumentPageRawContent(bookInitials: string, pageKey: string): Promise<any> {
        return deferredCall((callId) => window.android.getMyDocumentPageRawContent(callId, bookInitials, pageKey));
    }

    /** The rows of a long section of a knowledge graph page, from [offset] on; empty when they cannot be read. */
    async function kgRows(key: string, section: string, offset: number, limit: number): Promise<KgItem[]> {
        return await deferredCall((callId) => window.android.kgRows(callId, key, section, offset, limit)) ?? [];
    }

    /** The family tree around [entity], or a page that says why there is none; null when reading failed. */
    async function kgTree(entity: string, up: number, down: number, siblings: boolean): Promise<KgPage | null> {
        return await deferredCall((callId) => window.android.kgTree(callId, entity, up, down, siblings)) ?? null;
    }

    /** At most 500 items of the timeline page [key] from [offset] on; empty when they cannot be read. */
    async function kgTimelineRows(key: string, offset: number, limit: number): Promise<KgTimelineItem[]> {
        return await deferredCall((callId) => window.android.kgTimelineRows(callId, key, offset, limit)) ?? [];
    }

    /** The base map of the knowledge graph; null when there is none or its file is not a GeoJSON FeatureCollection. */
    async function kgBaseMap(): Promise<KgBaseMap | null> {
        const text: string | null = await deferredCall((callId) => window.android.kgBaseMap(callId));
        if (text == null) return null;
        try {
            const map = JSON.parse(text);
            return map?.type === "FeatureCollection" && Array.isArray(map.features) ? map : null;
        } catch (e) {
            console.warn("The knowledge graph base map is not JSON", e);
            return null;
        }
    }

    function saveMyDocumentPageContent(bookInitials: string, pageId: string, content: string, title: string | null) {
        window.android.saveMyDocumentPageContent(bookInitials, pageId, content, title);
    }

    function reloadMyDocumentPage(bookInitials: string) {
        window.android.reloadMyDocumentPage(bookInitials);
    }

    function regenerateMyDocumentPage(pageId: string) {
        window.android.regenerateMyDocumentPage(pageId);
    }

    function deleteMyDocumentPage(pageId: string) {
        window.android.deleteMyDocumentPage(pageId);
    }

    function shareMyDocumentContent(bookInitials: string, pageKey: string) {
        window.android.shareMyDocumentContent(bookInitials, pageKey);
    }

    function copyMyDocumentContent(bookInitials: string, pageKey: string) {
        window.android.copyMyDocumentContent(bookInitials, pageKey);
    }

    function openPromptEditor(promptId: string) {
        window.android.openPromptEditor(promptId);
    }

    const exposed = {
        shareHtml,
        helpBookmarks,
        setLimitAmbiguousModalSize,
        setStrongsLastTabKind,
        setEditing,
        reportInputFocus,
        documentShown,
        saveBookmarkNote,
        requestPreviousChapter,
        requestNextChapter,
        scrolledToOrdinal,
        setClientReady,
        querySelection,
        removeBookmark,
        assignLabels,
        openExternalLink,
        openEpubLink,
        createNewStudyPadEntry,
        deleteStudyPadEntry,
        removeBookmarkLabel,
        updateOrderNumber,
        setStudyPadCursor,
        updateStudyPadEntry,
        getActiveLanguages,
        toast,
        shareBookmarkVerse,
        openStudyPad,
        setAsPrimaryLabel,
        toggleBookmarkLabel,
        reportModalState,
        reportPressInModal,
        setBookmarkWholeVerse,
        setCustomIcon,
        setEditAction,
        toggleCompareDocument,
        openMyNotes,
        openDownloads,
        refChooserDialog,
        shareVerse,
        copyVerse,
        addBookmark,
        bookmarkAddonVerse,
        addGenericBookmark,
        addParagraphBreakBookmark,
        addGenericParagraphBreakBookmark,
        createWholePageBookmark,
        compare,
        exploreVerses,
        memorize,
        markAsMemorized,
        addMemorizationTarget,
        unmarkMemorized,
        removeMemorizationTarget,
        openReadingProgress,
        openReadingProgressSettings,
        recordChapterRead,
        openChapterReadHistory,
        speak,
        speakGeneric,
        speakMemorizationLoop,
        helpDialog,
        showHelpDialog,
        onKeyDown,
        parseRef,
        saveState,
        setReadingProgressSettings,
        goToNextChapter,
        goToPreviousChapter,
        llmAction,
        llmActionGeneric,
        noteEditorLlmAction,
        getMyDocumentPageRawContent,
        kgRows,
        kgBaseMap,
        kgTree,
        kgTimelineRows,
        saveMyDocumentPageContent,
        reloadMyDocumentPage,
        regenerateMyDocumentPage,
        deleteMyDocumentPage,
        shareMyDocumentContent,
        copyMyDocumentContent,
        openPromptEditor,
    }

    if (config.developmentMode) return {
        ...stubsFor(exposed, {
            getActiveLanguages: ['he', 'nl', 'en'],
        }),
        querySelection
    } as typeof exposed

    setupDocumentEventListener("selectionchange", () => {
        const sel = window.getSelection()!;
        if (sel.rangeCount > 0 && sel.getRangeAt(0).collapsed) {
            window.android.selectionCleared();
        }
    });

    onMounted(() => {
        setClientReady();
    });

    return exposed;
}
