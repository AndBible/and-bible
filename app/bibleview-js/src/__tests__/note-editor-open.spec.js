/*
 * Copyright (c) 2027 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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

// What the editors of a note scroll on opening and when the keyboard opens (#4461). The layout is played here; the
// real one is in tests/note-editor-caret.browser.mjs.

import {afterEach, beforeEach, describe, expect, it, vi} from "vitest";
import {flushPromises, mount} from "@vue/test-utils";
import {reactive, ref} from "vue";
import EditableText from "@/components/EditableText.vue";
import OsisDocument from "@/components/documents/OsisDocument.vue";
import {emit} from "@/eventbus";
import {androidKey, appSettingsKey, calculatedConfigKey, configKey, customCssKey, customFeaturesKey, exportModeKey,
    globalBookmarksKey, keyboardKey, modalKey, stringsKey} from "@/types/constants";

vi.mock("@/composables/bookmarks", () => ({useBookmarks: () => {}}));
vi.mock("@/composables/inline-action-icons", () => ({useInlineActionIcons: () => {}}));

const TEXT = {HTML: "<div>first</div><div>last</div>", MARKDOWN: "first\n\nlast"};
const FIELD = {HTML: ".pell-content", MARKDOWN: "textarea.md-content"};

let wrapper;
let observers;
let scrollBy;

const provide = (android = {}) => ({
    [appSettingsKey]: reactive({topOffset: 0, bottomOffset: 0, disableAnimations: true, activeWindow: true}),
    [configKey]: {}, [calculatedConfigKey]: {}, [androidKey]: android, [exportModeKey]: ref(false),
    [stringsKey]: new Proxy({}, {get: (_, key) => String(key)}),
    [keyboardKey]: {editorMode: ref(0)}, [customFeaturesKey]: {parse: vi.fn(), features: new Set()},
    [modalKey]: {register() {}}, [customCssKey]: {registerBook() {}}, [globalBookmarksKey]: {updateBookmarks() {}},
});
const stubs = {FontAwesomeIcon: true, InputText: true, DocumentActionMenu: true, OpenAllLink: true, FeaturesLink: true};

const rect = (top, bottom) => ({top, bottom, left: 0, right: 0, width: 0, height: bottom - top});

beforeEach(() => {
    observers = [];
    vi.stubGlobal("ResizeObserver", class {
        constructor(callback) { this.callback = callback; }
        observe(element) { observers.push({element, callback: this.callback}); }
        disconnect() {}
    });
    scrollBy = vi.fn();
    vi.stubGlobal("scrollBy", scrollBy);
    // Where the on-screen keyboard is told of; jsdom has none.
    vi.stubGlobal("visualViewport", new EventTarget());
    // jsdom has no editing commands; pell calls them on init.
    document.execCommand = vi.fn();
    document.queryCommandState = vi.fn(() => false);
    document.queryCommandValue = vi.fn(() => "");
    document.body.innerHTML = '<div id="modals"></div>';
    // jsdom gives contenteditable no focus.
    const focus = HTMLElement.prototype.focus;
    vi.spyOn(HTMLElement.prototype, "focus").mockImplementation(function (options) {
        if (this.classList.contains("pell-content")) this.tabIndex = 0;
        focus.call(this, options);
    });
});

afterEach(() => {
    wrapper.unmount();
    delete document.execCommand;
    delete document.queryCommandState;
    delete document.queryCommandValue;
    delete document.caretPositionFromPoint;
    delete Range.prototype.getClientRects;
    window.getSelection().removeAllRanges();
    document.body.innerHTML = "";
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
});

/** The editor's toolbar is below the view, everything else in it. */
function toolbarOutOfView() {
    vi.spyOn(Element.prototype, "getBoundingClientRect").mockImplementation(function () {
        return this.matches(".below-toolbar") ? rect(900, 950) : rect(0, 0);
    });
}

/** The note as it is shown, and then opened: with its edit button, or with a tap at the text place [tapped], [y] px down. */
async function open(format, {tapped, y = 0} = {}) {
    wrapper = mount(EditableText, {
        attachTo: document.body,
        props: {text: TEXT[format], contentType: format},
        global: {provide: provide(), stubs},
    });
    if (tapped !== undefined) {
        document.caretPositionFromPoint = () => typeof tapped === "function" ? tapped() : tapped;
        await wrapper.find(".notes-display").trigger("click", {clientY: y});
    } else {
        wrapper.vm.editMode = true;
    }
    await flushPromises();
    return wrapper.find(FIELD[format]).element;
}

describe.each(["HTML", "MARKDOWN"])("a %s note opened", format => {
    it("with the edit button shows its cursor and toolbar at once", async () => {
        toolbarOutOfView();
        await open(format);
        expect(scrollBy).toHaveBeenCalled();
    });

    it("with a tap does not scroll before the keyboard opens", async () => {
        toolbarOutOfView();
        const field = await open(format, {tapped: null});
        expect(scrollBy).not.toHaveBeenCalled();
        expect(document.activeElement).toBe(field);
        // A textarea's cursor is at its end and an HTML note's at its start: the browser's focus would jump there.
        expect(field.focus).toHaveBeenLastCalledWith({preventScroll: true});
        window.visualViewport.dispatchEvent(new Event("resize"));
        expect(scrollBy).toHaveBeenCalled();
    });

    it("with a tap on its text leaves the page where it was, also when the page got shorter for a moment", async () => {
        vi.stubGlobal("scrollY", 1000);
        const scrollTo = vi.spyOn(window, "scrollTo").mockImplementation((x, y) => { window.scrollY = typeof x === "object" ? x.top : y; });
        // The displayed note is gone and the editor is still low when the browser lays out the page for the focus.
        const focus = HTMLElement.prototype.focus.getMockImplementation();
        HTMLElement.prototype.focus.mockImplementation(function (options) { window.scrollY = 300; focus.call(this, options); });
        const first = () => wrapper.find(".notes-display > div").element.firstElementChild.firstChild;
        // The tapped line ends up 700 px lower in the view, or stays, when the page has moved back.
        Range.prototype.getClientRects = () => [rect(1100 - window.scrollY, 1120 - window.scrollY)];
        scrollBy.mockImplementation(({top}) => { window.scrollY += top; });
        await open(format, {tapped: () => ({offsetNode: first(), offset: 2}), y: 100});
        expect(window.scrollY).toBe(1000);
        if (format === "HTML") {
            const {anchorNode, anchorOffset} = window.getSelection();
            expect([anchorNode.data, anchorOffset]).toEqual(["first", 2]);
            expect(scrollTo).not.toHaveBeenCalled();
        }
    });

    it("keeps the line of the cursor in view when the keyboard shrinks the field", async () => {
        let height = 300;
        vi.spyOn(HTMLElement.prototype, "clientHeight", "get").mockImplementation(() => height);
        const field = await open(format);
        field.style.lineHeight = "20px";
        // The cursor's line is 190 px down in the field.
        Range.prototype.getClientRects = () => [rect(190, 210)];
        if (format === "MARKDOWN") {
            vi.spyOn(HTMLElement.prototype, "offsetHeight", "get").mockReturnValue(20);
            vi.spyOn(HTMLElement.prototype, "offsetTop", "get").mockReturnValue(190);
        }
        const resize = () => observers.filter(o => o.element === field).forEach(o => o.callback());
        resize();
        expect(field.scrollTop).toBe(0);
        height = 100;
        resize();
        expect(field.scrollTop).toBe(110);
    });
});

describe("a whole My Documents page opened for editing", () => {
    it.each(["MARKDOWN", "HTML"])("has the cursor at the start of its %s and does not scroll", async contentType => {
        toolbarOutOfView();
        const android = {getMyDocumentPageRawContent:
            vi.fn().mockResolvedValue({pageId: "page", contentType, content: TEXT[contentType]})};
        wrapper = mount(OsisDocument, {
            attachTo: document.body,
            props: {document: {
                id: "page", type: "osis", isMyDocument: true, isNativeHtml: true, myDocumentPageId: "page",
                bookCategory: "GENERAL_BOOK", bookInitials: "MYDOC", osisRef: "key", annotateRef: "key",
                osisFragment: {xml: "<div>text</div>", bookInitials: "MYDOC", language: "en", direction: "ltr", osisRef: "key"},
                genericBookmarks: [], aiDocMarkers: [], ordinalRange: [0, 0],
            }},
            global: {provide: provide(android), stubs},
        });
        emit("start_mydocument_edit", "page");
        await flushPromises();
        const field = wrapper.find(FIELD[contentType]).element;
        expect(document.activeElement).toBe(field);
        expect(field.focus).toHaveBeenLastCalledWith({preventScroll: true});
        if (contentType === "MARKDOWN") {
            expect([field.selectionStart, field.selectionEnd]).toEqual([0, 0]);
        } else {
            const selection = window.getSelection();
            // jsdom's focus() places no cursor, as a browser does at the start: nothing else may place one.
            expect(selection.rangeCount ? selection.getRangeAt(0).startOffset : 0).toBe(0);
            expect(selection.anchorNode?.textContent ?? "first").not.toBe("last");
        }
        expect(scrollBy).not.toHaveBeenCalled();
    });
});
