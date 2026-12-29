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

// #4376: a document is built before the text still being typed in the old one is saved, so the change arrives while the
// new document loads. The page used to ignore it and show the old text, which the next edit then wrote over the newer.

import {afterEach, beforeEach, describe, expect, it, vi} from "vitest";
import {flushPromises, mount} from "@vue/test-utils";
import {defineComponent, h, ref} from "vue";
import BibleView from "@/components/BibleView.vue";
import {emit} from "@/eventbus";

const {android} = vi.hoisted(() => ({android: {
    documentShown: () => {},
    saveBookmarkNote: vi.fn(),
    updateStudyPadEntry: vi.fn(),
}}));
vi.mock("@/composables/addon-fonts", () => ({useAddonFonts: () => {}}));
vi.mock("@/composables/fontawesome", () => ({useFontAwesome: () => {}}));
vi.mock("@/composables/android", () => ({useAndroid: () => android, clearLog: () => {}}));
vi.mock("@/composables/scroll", () => ({useScroll: () => ({scrollY: ref(0), scrollToId: () => {}})}));
vi.mock("@/composables/keyboard", () => ({useKeyboard: () => ({editorMode: ref(0), isEditing: ref(false)})}));
vi.mock("@/composables/verse-notifier", () => ({useVerseNotifier: () => ({currentVerse: ref(null), currentKey: ref(null)})}));
vi.mock("@/composables/use-reading-progress", () => ({useReadingProgress: () => ({progressText: ref("")})}));
vi.mock("@/composables/sharing", () => ({useSharing: () => {}}));
vi.mock("@/composables/features", () => ({useCustomFeatures: () => ({})}));
vi.mock("@/composables/custom-css", () => ({useCustomCss: () => ({customCssPromises: []})}));
vi.mock("@/composables/ordinal-highlight", () => ({useOrdinalHighlight: () => ({resetHighlights: () => {}})}));
vi.mock("@/composables/modal", () => ({useModal: () => ({closeModals: () => {}, register: () => {}})}));
vi.mock("@/composables/memorization", () => ({useMemorization: () => {}}));

const DraggableStub = defineComponent({
    props: {modelValue: Array},
    render() {
        return h("div", (this.modelValue ?? []).map((element, index) => this.$slots.item({element, index})));
    },
});

const LABEL = "label-1";
let wrapper;
let frames;

beforeEach(() => {
    window.bibleViewDebug = {};
    frames = [];
    vi.stubGlobal("ResizeObserver", class { observe() {} disconnect() {} });
    vi.spyOn(window, "requestAnimationFrame").mockImplementation(callback => frames.push(callback));
    vi.spyOn(window, "scrollTo").mockImplementation(() => {});
    Object.defineProperty(document, "fonts", {configurable: true, value: {
        ready: Promise.resolve(), addEventListener() {}, removeEventListener() {},
    }});
    wrapper = mount(BibleView, {attachTo: document.body, global: {stubs: {
        BookmarkModal: true, DevelopmentMode: true, AmbiguousSelection: true, LabelList: true, BookmarkText: true,
        ButtonRow: true, AreYouSure: true, FontAwesomeIcon: true, draggable: DraggableStub,
    }}});
    emit("update_labels", [{id: LABEL, name: "Pad", isRealLabel: true, style: {color: 0xFF0000FF}}]);
});

afterEach(() => {
    wrapper.unmount();
    delete document.fonts;
    android.saveBookmarkNote.mockReset();
    android.updateStudyPadEntry.mockReset();
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
});

async function advanceFrame() {
    await flushPromises();
    frames.splice(0).forEach(callback => callback(0));
    await flushPromises();
}

async function finishLoading() {
    for (let i = 0; i < 5; i++) await advanceFrame();
}

function bookmark(id, notes, lastUpdatedOn, extra = {}) {
    return {
        id, type: "bookmark", hashCode: 1, ordinalRange: [10, 10], originalOrdinalRange: [10, 10], offsetRange: null,
        labels: [LABEL], primaryLabelId: null, notes, hasNote: !!notes, lastUpdatedOn, createdAt: 1,
        notesContentType: "MARKDOWN", bookInitials: "KJV", osisRef: "Gen.1.10", v11n: "KJV", wholeVerse: true,
        verseRangeOnlyNumber: "10", text: "", fullText: "", customIcon: null, editAction: {}, addonModule: null,
        bookmarkToLabels: [bookmarkToLabel(id, 1)], ...extra,
    };
}

function bookmarkToLabel(bookmarkId, orderNumber) {
    return {type: "BibleBookmarkToLabel", bookmarkId, labelId: LABEL, orderNumber, indentLevel: 0, expandContent: false};
}

const myNotes = (...bookmarks) =>
    ({id: "notes", type: "notes", bookmarks, verseRange: "Gen 1", ordinalRange: [1, 31]});

function entry(id, text, orderNumber = 0) {
    return {id, type: "journal", hashCode: 2, orderNumber, indentLevel: 0, text, labelId: LABEL, contentType: "MARKDOWN"};
}

const studyPad = (entries, bookmarks = []) => ({
    id: "pad", type: "journal", bookmarks, genericBookmarks: [], genericBookmarkToLabels: [],
    bookmarkToLabels: bookmarks.flatMap(b => b.bookmarkToLabels), journalTextEntries: entries,
    label: {id: LABEL, name: "Pad", isRealLabel: true, style: {color: 0xFF0000FF}},
});

const orderChange = (studyPadTextEntry, studyPadItemsOrdered = [], bookmarkToLabelsOrdered = []) =>
    ({studyPadTextEntry, bookmarkToLabelsOrdered, genericBookmarkToLabelsOrdered: [], studyPadItemsOrdered});

/** What native's DocumentLoader.replaceDocument sends, in one script. */
function replaceWith(doc) {
    emit("clear_document");
    emit("add_documents", doc);
}

async function show(doc) {
    replaceWith(doc);
    await finishLoading();
}

const shownNotes = () => wrapper.findAll(".notes").map(n => n.text());
const field = () => wrapper.find("textarea.md-content");

async function openEditor() {
    wrapper.findComponent({name: "EditableText"}).vm.editMode = true;
    await flushPromises();
}

const noteModified = (id, notes, lastUpdatedOn) => emit("bookmark_note_modified", {id, notes, notesContentType: notes ? "MARKDOWN" : null, lastUpdatedOn});

describe("a note changed while its window reloads (#4376)", () => {
    it("shows the text typed before the reload, and the next edit starts from it", async () => {
        await show(myNotes(bookmark("a", "old", 100)));
        await openEditor();
        await field().setValue("typed");
        android.saveBookmarkNote.mockImplementation((b, text) => noteModified(b.id, text, 200));

        await show(myNotes(bookmark("a", "old", 100)));

        expect(android.saveBookmarkNote.mock.calls.map(([b, text]) => [b.id, text])).toEqual([["a", "typed"]]);
        expect(shownNotes()).toEqual(["typed"]);
        await openEditor();
        expect(field().element.value).toBe("typed");
    });

    it("applies only the changes that follow the document shown in the end", async () => {
        replaceWith(myNotes(bookmark("a", "old", 100), bookmark("b", "b old", 100)));
        await flushPromises();
        emit("add_or_update_bookmarks", [bookmark("other", "for the overtaken document", 200)]);
        replaceWith(myNotes(bookmark("a", "old", 100), bookmark("b", "b old", 100)));
        noteModified("a", "typed", 200); // Native sends the changes made since it read the document again.
        await finishLoading();
        expect(shownNotes()).toEqual(["typed", "b old"]);
    });

    // The clock of another device can be ahead, so its edit in the document can have a later time than the save that
    // followed it here.
    it("shows a text saved after an edit from a device whose clock is ahead", async () => {
        replaceWith(myNotes(bookmark("a", "old", 100_000)));
        noteModified("a", "typed", 99_000);
        await finishLoading();
        expect(shownNotes()).toEqual(["typed"]);
    });

    // This used to expect that a note event older than the document is dropped. Order decides now: native sends every
    // change since it began to read the document, so if a sync put "newer" there after the save, its event follows.
    // The document here still holds "old". The known limit: if it already held both the save and the newer synced note,
    // the held events would look the same as a stale sync copy, and the saved text would be shown until the next reload
    // although the database has the synced one. The page cannot tell the two apart.
    it("ends with a synced text that is newer than the save before it", async () => {
        await show(myNotes(bookmark("a", "old", 100)));
        noteModified("a", "typ", 150);
        replaceWith(myNotes(bookmark("a", "old", 100)));
        noteModified("a", "typed", 200);
        emit("add_or_update_bookmarks", [bookmark("a", "newer", 300)]);
        // Changes still queued when the document was sent come twice.
        noteModified("a", "typed", 200);
        emit("add_or_update_bookmarks", [bookmark("a", "newer", 300)]);
        await finishLoading();
        expect(shownNotes()).toEqual(["newer"]);
    });

    describe("a sync read the bookmark before the save, and sends its copy after it", () => {
        it.each([
            ["the save is in the document", bookmark("a", "typed", 200), null, bookmark("a", "old", 100)],
            ["the save follows the document", bookmark("a", "old", 100), 200, bookmark("a", "old", 100)],
            ["the copy is newer than the document", bookmark("a", "old", 100), 200, bookmark("a", "synced", 150)],
            ["the other device's clock is ahead", bookmark("a", "old", 100_000), 99_000, bookmark("a", "old", 100_000)],
        ])("keeps the saved text and takes the rest: %s", async (_, inDocument, savedOn, copy) => {
            replaceWith(myNotes(inDocument));
            if (savedOn !== null) noteModified("a", "typed", savedOn);
            emit("add_or_update_bookmarks", [{...copy, customIcon: "star"}]);
            await finishLoading();
            expect(shownNotes()).toEqual(["typed"]);
            expect(window.bibleViewDebug.bookmarks.get("a").customIcon).toBe("star");
        });
    });

    // A note written by the AI tools does not raise the time, so its copy is as new as the save before it.
    it("shows a note written by an AI tool after a save, with the same time", async () => {
        replaceWith(myNotes(bookmark("a", "ai note", 200)));
        noteModified("a", "t1", 200);
        emit("add_or_update_bookmarks", [bookmark("a", "ai note", 200)]);
        await finishLoading();
        expect(shownNotes()).toEqual(["ai note"]);
    });

    // Deleting a note does not raise the time either.
    it("keeps a deleted note deleted when a stale copy follows", async () => {
        replaceWith(myNotes(bookmark("a", "old", 100)));
        noteModified("a", null, 100);
        emit("add_or_update_bookmarks", [bookmark("a", "old", 100)]);
        await finishLoading();
        expect(shownNotes()).toEqual([""]);
    });

    it("forgets a change of a bookmark that the document does not hold", async () => {
        replaceWith(myNotes());
        noteModified("a", "typed", 200);
        await finishLoading();
        await show(myNotes(bookmark("a", "old", 100)));
        expect(shownNotes()).toEqual(["old"]);
    });
});

describe("other bookmark and StudyPad changes while a document loads (#4376)", () => {
    it("applies an added, a changed and a deleted bookmark over the document's data", async () => {
        replaceWith(myNotes(bookmark("a", "old", 100), bookmark("gone", "deleted", 100)));
        emit("add_or_update_bookmarks", [bookmark("a", "changed", 200), bookmark("b", "added", 200)]);
        emit("delete_bookmarks", ["unknown", "gone"]);
        noteModified("gone", "late", 300);
        await finishLoading();
        expect(shownNotes()).toEqual(["changed", "added"]);
    });

    // A label change writes the bookmark back with the time it had when it was read.
    it.each([["older", 50], ["equal", 100]])("applies a label change with an %s time", async (_, lastUpdatedOn) => {
        emit("update_labels", [{id: "label-2", name: "Other", isRealLabel: true, style: {color: 0xFF00FF00}}]);
        replaceWith(myNotes(bookmark("a", "note", 100)));
        emit("add_or_update_bookmarks", [bookmark("a", "note", lastUpdatedOn, {labels: [LABEL, "label-2"]})]);
        await finishLoading();
        expect(window.bibleViewDebug.bookmarks.get("a").labels).toEqual([LABEL, "label-2"]);
        expect(shownNotes()).toEqual(["note"]);
    });

    it("shows the StudyPad text typed before the reload", async () => {
        await show(studyPad([entry("e", "old")]));
        await openEditor();
        await field().setValue("typed");
        android.updateStudyPadEntry.mockImplementation((e, {text}) =>
            emit("add_or_update_study_pad", orderChange(entry("e", text))));
        await show(studyPad([entry("e", "old")]));
        expect(android.updateStudyPadEntry).toHaveBeenCalledTimes(1);
        expect(wrapper.text()).toContain("typed");
        expect(wrapper.text()).not.toContain("old");
    });

    it("applies new, reordered and deleted StudyPad entries, and a bookmark added to the StudyPad", async () => {
        replaceWith(studyPad([entry("one", "first", 0), entry("two", "second", 1), entry("gone", "deleted", 2)]));
        emit("add_or_update_study_pad", orderChange(entry("three", "third", 0), [{id: "one", orderNumber: 3},
            {id: "not here", orderNumber: 9}]));
        emit("delete_study_pad_text_entry", "gone");
        emit("add_or_update_bookmarks", [bookmark("b", "verse note", 200)]);
        emit("add_or_update_bookmark_to_label", bookmarkToLabel("b", 2));
        await finishLoading();
        const text = wrapper.text();
        const positions = ["third", "second", "verse note", "first"].map(t => text.indexOf(t));
        expect(positions).not.toContain(-1);
        expect(positions).toEqual([...positions].sort((x, y) => x - y));
        expect(text).not.toContain("deleted");
    });
});
