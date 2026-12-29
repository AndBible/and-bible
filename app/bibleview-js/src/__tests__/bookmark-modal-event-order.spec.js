import {describe, it, expect, vi} from "vitest";
import {mount, flushPromises} from "@vue/test-utils";
import {defineComponent, h, provide, reactive, ref} from "vue";
import BookmarkModal from "@/components/modals/BookmarkModal.vue";
import EditableText from "@/components/EditableText.vue";
import {useGlobalBookmarks} from "@/composables/bookmarks";
import {emit} from "@/eventbus";
import {
    androidKey, appSettingsKey, calculatedConfigKey, configKey, customFeaturesKey, globalBookmarksKey,
    keyboardKey, modalKey, stringsKey,
} from "@/types/constants";

function bookmark(id, verseRangeAbbreviated) {
    return {
        id, type: "bookmark", hashCode: 1, ordinalRange: [1, 1], offsetRange: null,
        labels: [], bookInitials: "KJV", bookName: "King James Version", bookAbbreviation: "KJV",
        createdAt: 0, lastUpdatedOn: 0, text: "", fullText: "", bookmarkToLabels: [],
        primaryLabelId: null, notes: null, notesContentType: "MARKDOWN", hasNote: false,
        wholeVerse: true, customIcon: null, editAction: {mode: null, content: null}, sourcePromptId: null,
        osisRef: "Gen.1.1", originalOrdinalRange: [1, 1], verseRange: verseRangeAbbreviated,
        verseRangeOnlyNumber: "1:1", verseRangeAbbreviated, v11n: "KJV", osisFragment: null,
    };
}

function mountModal() {
    document.body.innerHTML = '<div id="modals"></div>';
    const oldObserver = window.ResizeObserver;
    const oldDebug = window.bibleViewDebug;
    const oldAndroid = window.android;
    const openAiDocPage = vi.fn();
    window.android = {openAiDocPage};
    const oldUrl = window.location.href;
    window.history.replaceState({}, "", "?lang=en-US");
    window.ResizeObserver = class {observe() {} disconnect() {}};
    window.bibleViewDebug = {};
    const config = reactive({});
    const appSettings = reactive({topOffset: 0, bottomOffset: 0, notesContentType: "MARKDOWN", disableAnimations: true});
    const openLabelActions = vi.fn();
    const saveBookmarkNote = vi.fn();
    document.execCommand = vi.fn(); // jsdom has none; the HTML editor needs it
    let globalBookmarks;
    const LabelList = defineComponent({
        setup(_, {expose}) {
            expose({openActions: openLabelActions});
            return () => h("div");
        },
    });
    const Host = defineComponent({
        setup() {
            globalBookmarks = useGlobalBookmarks(config);
            provide(globalBookmarksKey, globalBookmarks);
            return () => h(BookmarkModal);
        },
    });
    const wrapper = mount(Host, {
        attachTo: document.body,
        global: {
            provide: {
                [configKey]: config,
                [calculatedConfigKey]: {},
                [appSettingsKey]: appSettings,
                [androidKey]: {saveBookmarkNote},
                [stringsKey]: new Proxy({}, {get: (_, key) => String(key)}),
                [modalKey]: {register() {}},
                [keyboardKey]: {editorMode: ref(0)},
                [customFeaturesKey]: {parse: vi.fn(), features: new Set()},
            },
            stubs: {LabelList, BookmarkText: true, BookmarkButtons: true, FontAwesomeIcon: true},
        },
    });
    return {
        wrapper,
        appSettings,
        openAiDocPage,
        openLabelActions,
        saveBookmarkNote,
        globalBookmarks,
        cleanup() {
            if (wrapper.exists()) wrapper.unmount();
            document.body.innerHTML = "";
            delete document.execCommand;
            window.ResizeObserver = oldObserver;
            window.bibleViewDebug = oldDebug;
            window.android = oldAndroid;
            window.history.replaceState({}, "", oldUrl);
        },
    };
}

function expectEditor(wrapper, id, title) {
    expect(document.querySelector(".modal-content.wide.edit")).not.toBeNull();
    expect(document.querySelector(".bookmark-title").textContent).toContain(title);
    expect(wrapper.findComponent(EditableText).props("noteEditorContext")).toEqual({
        entityType: "BOOKMARK_NOTE", entityId: id,
    });
    expect(document.querySelector("textarea.md-content")).not.toBeNull();
}

describe("bookmark modal native event ordering", () => {
    it("opens the new note editor when bookmark data arrives before the click", async () => {
        const {wrapper, cleanup} = mountModal();
        try {
            emit("add_or_update_bookmarks", [bookmark("a", "Genesis 1:1")]);
            emit("bookmark_clicked", "a", {openNotes: true});
            await flushPromises();
            expectEditor(wrapper, "a", "Genesis 1:1");
        } finally {cleanup();}
    });

    it("preserves ordinary openInfo and openLabels behavior", async () => {
        const {wrapper, openLabelActions, cleanup} = mountModal();
        try {
            emit("add_or_update_bookmarks", [{...bookmark("a", "Genesis 1:1"), notes: "Existing note"}]);
            emit("bookmark_clicked", "a", {openInfo: true, openLabels: true, locateTop: true});
            await flushPromises();
            expect(document.querySelector(".info")).not.toBeNull();
            expect(wrapper.findComponent(EditableText).exists()).toBe(false);
            expect(wrapper.findComponent({name: "ModalDialog"}).props("locateTop")).toBe(true);
            expect(openLabelActions).toHaveBeenCalledTimes(1);
        } finally {cleanup();}
    });

    it.each(["later click", "global close", "unmount"])("cancels queued label actions on %s", async cancel => {
        const {wrapper, openLabelActions, cleanup} = mountModal();
        try {
            emit("add_or_update_bookmarks", [bookmark("a", "Genesis 1:1"), bookmark("b", "Exodus 1:1")]);
            emit("bookmark_clicked", "a", {openLabels: true});
            if (cancel === "later click") emit("bookmark_clicked", "b", {openNotes: true});
            else if (cancel === "global close") emit("close_modals");
            else wrapper.unmount();
            await flushPromises();
            expect(openLabelActions).not.toHaveBeenCalled();
            if (cancel === "later click") expectEditor(wrapper, "b", "Exodus 1:1");
        } finally {cleanup();}
    });

    it("does not process a pending AI click after unmount", async () => {
        const {wrapper, openAiDocPage, cleanup} = mountModal();
        try {
            emit("bookmark_clicked", "ai");
            wrapper.unmount();
            emit("add_or_update_ai_doc_markers", [{...bookmark("ai", "Genesis 1:1"),
                type: "ai-doc-marker", documentInitials: "AiStudy", pageKey: "page-1"}]);
            await flushPromises();
            expect(openAiDocPage).not.toHaveBeenCalled();
        } finally {cleanup();}
    });

    it("retains the Note click until the real bookmark update arrives", async () => {
        const {wrapper, cleanup} = mountModal();
        try {
            emit("bookmark_clicked", "a", {openNotes: true});
            await flushPromises();
            expect(document.querySelector(".modal-content")).toBeNull();
            emit("add_or_update_bookmarks", [bookmark("a", "Genesis 1:1")]);
            await flushPromises();
            expectEditor(wrapper, "a", "Genesis 1:1");
        } finally {cleanup();}
    });

    it("cancels a pending-only Note click on global close_modals", async () => {
        const {cleanup} = mountModal();
        try {
            emit("bookmark_clicked", "a", {openNotes: true});
            await flushPromises();
            emit("close_modals");
            emit("add_or_update_bookmarks", [bookmark("a", "Genesis 1:1")]);
            await flushPromises();
            expect(document.querySelector(".modal-content")).toBeNull();
        } finally {cleanup();}
    });

    it.each([false, true])("opens an AI document rather than a note modal (delayed=%s)", async delayed => {
        const {openAiDocPage, cleanup} = mountModal();
        const marker = {...bookmark("ai", "Genesis 1:1"), type: "ai-doc-marker",
            title: "Study", documentInitials: "AiStudy", pageKey: "page-1",
            sourceBookInitials: "KJV", sourceBookKey: "Gen.1.1"};
        try {
            if (!delayed) emit("add_or_update_ai_doc_markers", [marker]);
            emit("bookmark_clicked", "ai");
            await flushPromises();
            if (delayed) {
                expect(openAiDocPage).not.toHaveBeenCalled();
                emit("add_or_update_ai_doc_markers", [marker]);
                await flushPromises();
            }
            expect(openAiDocPage).toHaveBeenCalledExactlyOnceWith("AiStudy", "page-1");
            expect(document.querySelector(".modal-content")).toBeNull();
        } finally {cleanup();}
    });

    it.each([false, true])("does not resurrect delayed A after selecting B (dismissed=%s)", async dismissed => {
        const {wrapper, cleanup} = mountModal();
        try {
            emit("bookmark_clicked", "a", {openNotes: true});
            await flushPromises();
            emit("add_or_update_bookmarks", [bookmark("b", "Exodus 1:1")]);
            emit("bookmark_clicked", "b", {openNotes: true});
            await flushPromises();
            expectEditor(wrapper, "b", "Exodus 1:1");
            if (dismissed) {
                wrapper.findComponent({name: "ModalDialog"}).vm.$emit("close");
                await flushPromises();
                expect(document.querySelector(".modal-content")).toBeNull();
            }
            emit("add_or_update_bookmarks", [bookmark("a", "Genesis 1:1")]);
            await flushPromises();
            if (dismissed) {
                expect(document.querySelector(".modal-content")).toBeNull();
            } else {
                expectEditor(wrapper, "b", "Exodus 1:1");
            }
        } finally {cleanup();}
    });
});

describe("bookmark modal taps outside while the note is edited (#4367)", () => {
    async function editing(run) {
        const mounted = mountModal();
        const page = document.createElement("a");
        const pageClicked = vi.fn();
        page.addEventListener("click", pageClicked);
        document.body.append(page);
        const tapOutside = async () => {
            const event = new MouseEvent("click", {bubbles: true, cancelable: true});
            page.dispatchEvent(event);
            await flushPromises();
            return event;
        };
        try {
            emit("add_or_update_bookmarks", [bookmark("a", "Genesis 1:1")]);
            emit("bookmark_clicked", "a", {openNotes: true});
            await flushPromises();
            const field = document.querySelector("textarea.md-content");
            field.value = "typed";
            field.dispatchEvent(new Event("input", {bubbles: true}));
            await flushPromises();
            await run({...mounted, tapOutside, pageClicked});
        } finally {mounted.cleanup();}
    }

    it("ends the editing, saves the text and keeps the note open; the next tap is the page's", () => editing(
        async ({tapOutside, pageClicked, saveBookmarkNote}) => {
            const event = await tapOutside();
            expect(event.defaultPrevented).toBe(true);
            expect(pageClicked).not.toHaveBeenCalled();
            expect(document.querySelector("textarea.md-content")).toBeNull();
            expect(document.querySelector(".modal-content")).not.toBeNull();
            expect(saveBookmarkNote).toHaveBeenLastCalledWith(expect.objectContaining({id: "a"}), "typed", "", "MARKDOWN");
            await tapOutside();
            expect(pageClicked).toHaveBeenCalledTimes(1);
        }));

    it("leaves a tap inside the dialog alone", () => editing(async () => {
        document.querySelector(".modal-header").click();
        await flushPromises();
        expect(document.querySelector("textarea.md-content")).not.toBeNull();
    }));

    it("saves unsaved text to its own bookmark when another bookmark is opened", () => editing(
        async ({wrapper, saveBookmarkNote}) => {
            emit("add_or_update_bookmarks", [bookmark("b", "Exodus 1:1")]);
            emit("bookmark_clicked", "b", {openNotes: true});
            await flushPromises();
            expectEditor(wrapper, "b", "Exodus 1:1");
            expect(document.querySelector("textarea.md-content").value).toBe("");
            expect(saveBookmarkNote.mock.calls.map(([b, text]) => [b.id, text])).toEqual([["a", "typed"]]);
        }));

    it("saves unsaved text to its own bookmark when two others are opened at once", () => editing(
        async ({wrapper, saveBookmarkNote}) => {
            emit("add_or_update_bookmarks", [bookmark("b", "Exodus 1:1"), bookmark("c", "Leviticus 1:1")]);
            emit("bookmark_clicked", "b", {openNotes: true});
            emit("bookmark_clicked", "c", {openNotes: true});
            await flushPromises();
            expectEditor(wrapper, "c", "Leviticus 1:1");
            expect(document.querySelector("textarea.md-content").value).toBe("");
            expect(saveBookmarkNote.mock.calls.map(([b, text]) => [b.id, text])).toEqual([["a", "typed"]]);
        }));

    it("saves unsaved text when the document is replaced", () => editing(
        async ({wrapper, globalBookmarks, saveBookmarkNote}) => {
            // What BibleView's clear_document does, in one tick: the bookmark is gone before the editor is.
            wrapper.findComponent({name: "ModalDialog"}).vm.$emit("close");
            globalBookmarks.clearBookmarks();
            await flushPromises();
            expect(document.querySelector(".modal-content")).toBeNull();
            expect(saveBookmarkNote.mock.calls.map(([b, text]) => [b.id, text])).toEqual([["a", "typed"]]);
        }));

    it("does not save the older text native last sent back when the note closes", () => editing(
        async ({wrapper, saveBookmarkNote}) => {
            // End the editing with the toolbar's X: the text is saved, and closing the note has nothing left to save.
            document.querySelector(".pell-button.end").click();
            await flushPromises();
            expect(saveBookmarkNote.mock.calls.map(([, text]) => text)).toEqual(["typed"]);
            emit("add_or_update_bookmarks", [{...bookmark("a", "Genesis 1:1"), notes: "ty"}]);
            await flushPromises();
            wrapper.findComponent({name: "ModalDialog"}).vm.$emit("close");
            await flushPromises();
            expect(document.querySelector(".modal-content")).toBeNull();
            expect(saveBookmarkNote.mock.calls.map(([, text]) => text)).toEqual(["typed"]);
        }));

    // #4400: native deletes the row of an emptied note, and the content type with it.
    it.each(["bookmark", "generic-bookmark"])("keeps the editor and its content type when the note is emptied and written again: %s", type => editing(
        async ({wrapper, saveBookmarkNote, appSettings}) => {
            const saves = () => saveBookmarkNote.mock.calls.map(([, text, , contentType]) => [text, contentType]);
            emit("add_or_update_bookmarks", [{...bookmark("a", "Genesis 1:1"), type}]);
            await flushPromises();
            appSettings.notesContentType = "HTML";
            const field = document.querySelector("textarea.md-content");
            for (const text of ["old", "", "again"]) {
                field.value = text;
                field.dispatchEvent(new Event("input", {bubbles: true}));
                await flushPromises();
                window.dispatchEvent(new Event("pagehide"));
                emit("bookmark_note_modified", {id: "a", notes: text || null, notesContentType: text ? "MARKDOWN" : null, lastUpdatedOn: 1});
                await flushPromises();
                expect(document.querySelector("textarea.md-content")).toBe(field);
            }
            expect(saves()).toEqual([["old", "MARKDOWN"], ["", "MARKDOWN"], ["again", "MARKDOWN"]]);
            expect(wrapper.findComponent(EditableText).vm.editMode).toBe(true);
        }));

    it("follows the setting when an emptied note is closed and opened again", () => editing(
        async ({wrapper, saveBookmarkNote, appSettings}) => {
            appSettings.notesContentType = "HTML";
            window.dispatchEvent(new Event("pagehide"));
            emit("bookmark_note_modified", {id: "a", notes: "typed", notesContentType: "MARKDOWN", lastUpdatedOn: 1});
            await flushPromises();
            const field = document.querySelector("textarea.md-content");
            field.value = "";
            field.dispatchEvent(new Event("input", {bubbles: true}));
            await flushPromises();
            document.querySelector(".pell-button.end").click();
            expect(saveBookmarkNote.mock.lastCall.slice(1)).toEqual(["", "typed", "MARKDOWN"]);
            emit("bookmark_note_modified", {id: "a", notes: null, notesContentType: null, lastUpdatedOn: 2});
            await flushPromises();
            wrapper.findComponent(EditableText).vm.editMode = true;
            await flushPromises();
            expect(document.querySelector("textarea.md-content")).toBeNull();
            expect(document.querySelector(".pell-content")).not.toBeNull();
        }));

    // Native keeps the typed text in My Documents, as a page of its editor's type, and sends nothing back.
    it("opens again in the content type of what was typed when a note of the other type came meanwhile", () => editing(
        async ({wrapper, saveBookmarkNote}) => {
            emit("add_or_update_bookmarks", [{...bookmark("a", "Genesis 1:1"), notes: "<b>cloud</b>", notesContentType: "HTML"}]);
            await flushPromises();
            expect(document.querySelector("textarea.md-content").value).toBe("typed");
            document.querySelector(".pell-button.end").click();
            await flushPromises();
            expect(saveBookmarkNote.mock.lastCall.slice(1)).toEqual(["typed", "", "MARKDOWN"]);
            expect(document.querySelector(".notes-display.markdown-notes")).not.toBeNull();
            wrapper.findComponent(EditableText).vm.editMode = true;
            await flushPromises();
            expect(document.querySelector("textarea.md-content").value).toBe("typed");
        }));

    // The note was in Markdown when it was written; the page must know that also when the setting changes.
    it("knows the content type that native stored for a new note", () => editing(
        async ({globalBookmarks, wrapper, appSettings}) => {
            emit("add_or_update_bookmarks", [{...bookmark("a", "Genesis 1:1"), notesContentType: null}]);
            emit("bookmark_note_modified", {id: "a", notes: "typed", notesContentType: "MARKDOWN", lastUpdatedOn: 1});
            appSettings.notesContentType = "HTML";
            await flushPromises();
            expect(globalBookmarks.bookmarkMap.get("a").notesContentType).toBe("MARKDOWN");
            expect(wrapper.findComponent(EditableText).props("contentType")).toBe("MARKDOWN");
        }));

    // #4384: the note arrives from the cloud while its editor is open. Native needs the text the editor started from.
    it("saves with the text the editor started from, not one that came meanwhile", () => editing(
        async ({wrapper, saveBookmarkNote}) => {
            const texts = () => saveBookmarkNote.mock.calls.map(([, text, madeFrom]) => [text, madeFrom]);
            emit("add_or_update_bookmarks", [{...bookmark("a", "Genesis 1:1"), notes: "cloud note"}]);
            await flushPromises();
            document.querySelector(".pell-button.end").click();
            await flushPromises();
            expect(texts()).toEqual([["typed", ""]]);
            // Opened again, the editor shows what was typed.
            wrapper.findComponent({name: "EditableText"}).vm.editMode = true;
            await flushPromises();
            const textarea = document.querySelector("textarea.md-content");
            expect(textarea.value).toBe("typed");
            textarea.value = "typed more";
            textarea.dispatchEvent(new Event("input"));
            await flushPromises();
            document.querySelector(".pell-button.end").click();
            await flushPromises();
            expect(texts()).toEqual([["typed", ""], ["typed more", "typed"]]);
        }));
});
