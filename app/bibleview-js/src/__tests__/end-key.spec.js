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

// #4445: the browser's own End key goes to the end of the page, which is two screens of empty space below the text.
// Real layout and scroll anchoring: tests/infinite-scroll.browser.mjs.

import {afterEach, beforeEach, describe, expect, it, vi} from "vitest";
import {readFileSync} from "node:fs";
import {resolve} from "node:path";
import {flushPromises, mount} from "@vue/test-utils";
import {inject, ref} from "vue";
import BibleView from "@/components/BibleView.vue";
import {keyboardKey} from "@/types/constants";

const mocks = vi.hoisted(() => ({requestNextChapter: null, modalOpen: null, blockingModalOpen: null, keyboard: null}));

// The real BibleView, keyboard, scroll and infinite scroll; native services replaced.
vi.mock("@/composables/addon-fonts", () => ({useAddonFonts: () => {}}));
vi.mock("@/composables/fontawesome", () => ({useFontAwesome: () => {}}));
vi.mock("@/composables/android", () => ({
    useAndroid: () => ({
        documentShown: () => {}, setEditing: () => {}, onKeyDown: () => {},
        requestNextChapter: () => mocks.requestNextChapter(),
    }),
    clearLog: () => {},
}));
vi.mock("@/composables/verse-notifier", () => ({useVerseNotifier: () => ({currentVerse: ref(null), currentKey: ref(null)})}));
vi.mock("@/composables/use-reading-progress", () => ({useReadingProgress: () => ({progressText: ref("")})}));
vi.mock("@/composables/sharing", () => ({useSharing: () => {}}));
vi.mock("@/composables/features", () => ({useCustomFeatures: () => ({})}));
vi.mock("@/composables/custom-css", () => ({useCustomCss: () => ({customCssPromises: []})}));
vi.mock("@/composables/ordinal-highlight", () => ({useOrdinalHighlight: () => ({resetHighlights: () => {}})}));
vi.mock("@/composables/modal", () => ({useModal: () => ({
    closeModals: () => {}, modalOpen: mocks.modalOpen, blockingModalOpen: mocks.blockingModalOpen,
})}));
vi.mock("@/composables/memorization", () => ({useMemorization: () => ({})}));

const VIEW_HEIGHT = 600;
let wrapper;
let textEnd;

/** Presses End on [target]; returns whether the page handled it itself (the browser's own action is prevented). */
function pressEnd(init = {}, target = document.body) {
    const event = new KeyboardEvent("keydown", {key: "End", code: "End", bubbles: true, cancelable: true, ...init});
    target.dispatchEvent(event);
    return event.defaultPrevented;
}

beforeEach(async () => {
    window.bibleViewDebug = {};
    textEnd = 2000;
    mocks.modalOpen = ref(false);
    mocks.blockingModalOpen = ref(false);
    mocks.requestNextChapter = vi.fn(() => new Promise(() => {}));
    vi.stubGlobal("ResizeObserver", class { observe() {} disconnect() {} });
    vi.stubGlobal("innerHeight", VIEW_HEIGHT);
    vi.stubGlobal("scrollY", 0);
    // The end of the text, as the layout would place it.
    vi.spyOn(HTMLElement.prototype, "offsetTop", "get").mockImplementation(function () {
        return this.id === "bottom" ? textEnd : 0;
    });
    vi.spyOn(window, "scrollTo").mockImplementation((x, y) => { window.scrollY = Math.max(0, y); });
    wrapper = mount(BibleView, {attachTo: document.body, global: {stubs: {
        BookmarkModal: {setup() { mocks.keyboard = inject(keyboardKey); return () => null; }}, DocumentBroker: true, DevelopmentMode: true, AmbiguousSelection: true,
    }}});
    window.bibleViewDebug.config.infiniteScroll = true;
    window.bibleViewDebug.appSettings.bottomOffset = 0;
    window.bibleViewDebug.documents.push({id: "KJV:John.5", type: "bible"});
    await flushPromises();
});
afterEach(() => {
    wrapper?.unmount();
    document.body.innerHTML = "";
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
});

describe("End key (#4445)", () => {
    it("brings the end of the text to the bottom of the view, above the bottom bar", async () => {
        window.bibleViewDebug.appSettings.bottomOffset = 40;
        expect(pressEnd()).toBe(true);
        expect(window.scrollY).toBe(2000 - (VIEW_HEIGHT - 40));
    });

    it("works from the number pad too", () => {
        expect(pressEnd({code: "Numpad1"})).toBe(true);
        expect(window.scrollY).toBe(2000 - VIEW_HEIGHT);
    });

    it("uses the text's end after more text was added", () => {
        pressEnd();
        textEnd = 5000;
        pressEnd();
        expect(window.scrollY).toBe(5000 - VIEW_HEIGHT);
    });

    it("loads the next chapter also when a short chapter leaves nothing to scroll", () => {
        textEnd = 300;
        pressEnd();
        expect(window.scrollY).toBe(0);
        expect(mocks.requestNextChapter).toHaveBeenCalledTimes(1);
        pressEnd(); // still loading
        expect(mocks.requestNextChapter).toHaveBeenCalledTimes(1);
    });

    it("loads nothing when infinite scroll is off", () => {
        window.bibleViewDebug.config.infiniteScroll = false;
        pressEnd();
        expect(window.scrollY).toBe(2000 - VIEW_HEIGHT);
        expect(mocks.requestNextChapter).not.toHaveBeenCalled();
    });

    it("stays with the browser for selecting text and in a text field, also of an open editor", () => {
        expect(pressEnd({shiftKey: true})).toBe(false);
        for (const editors of [0, 1]) {
            mocks.keyboard.editorMode.value = editors;
            for (const tag of ["input", "select", "textarea"]) {
                expect(pressEnd({}, document.body.appendChild(document.createElement(tag)))).toBe(false);
            }
        }
        expect(window.scrollY).toBe(0);
    });

    it("does nothing with an editor open and the focus outside it, where the browser would show the empty space", () => {
        mocks.keyboard.editorMode.value = 1;
        expect(pressEnd()).toBe(true);
        expect(window.scrollY).toBe(0);
        expect(mocks.requestNextChapter).not.toHaveBeenCalled();
    });

    it("does nothing behind a blocking dialog with nothing to scroll, also with an editor open (its help)", () => {
        mocks.modalOpen.value = true;
        mocks.blockingModalOpen.value = true;
        expect(pressEnd()).toBe(true);
        mocks.keyboard.editorMode.value = 1;
        expect(pressEnd()).toBe(true);
        expect(window.scrollY).toBe(0);
        expect(mocks.requestNextChapter).not.toHaveBeenCalled();
    });

    it("goes to the end of the text with the verse menu or another non-blocking dialog open", () => {
        mocks.modalOpen.value = true;
        expect(pressEnd()).toBe(true);
        expect(window.scrollY).toBe(2000 - VIEW_HEIGHT);
    });

    /** A list of 100 px in a dialog, with 500 px of content scrolled down by [scrollTop]. */
    function dialogList(html = '<div style="overflow-y: auto"><button></button></div>') {
        const modals = document.getElementById("modals");
        modals.innerHTML = html;
        const list = modals.lastElementChild;
        vi.spyOn(list, "scrollHeight", "get").mockReturnValue(500);
        vi.spyOn(list, "clientHeight", "get").mockReturnValue(100);
        return list;
    }

    it("scrolls a list in a dialog that was last pressed on, as plain text takes no focus", () => {
        mocks.modalOpen.value = true;
        const list = dialogList('<div style="overflow-y: auto"><p>text</p></div>');
        const press = el => el.dispatchEvent(new Event("pointerdown", {bubbles: true}));
        press(list.firstChild);
        expect(pressEnd()).toBe(false);
        press(document.getElementById("bottom"));
        expect(pressEnd()).toBe(true);
    });

    it("scrolls a list in a dialog when that has the focus, and else the text", () => {
        mocks.modalOpen.value = true;
        const list = dialogList('<button></button><div style="overflow-y: auto"><button></button></div>');
        expect(pressEnd({}, list.previousElementSibling)).toBe(true);
        expect(pressEnd({}, list.firstChild)).toBe(false);
        // A list that shows all of itself does not scroll: the browser would move the page.
        vi.spyOn(list, "scrollHeight", "get").mockReturnValue(100);
        expect(pressEnd({}, list.firstChild)).toBe(true);
    });

    it.each([false, true])("keeps the key from the browser when a list is at its end (blocking: %s)", blocking => {
        mocks.modalOpen.value = true;
        mocks.blockingModalOpen.value = blocking;
        const list = dialogList();
        list.scrollTop = 399.5;
        expect(pressEnd({}, list.firstChild)).toBe(true);
        // Behind a blocking dialog the page does not move either.
        expect(window.scrollY).toBe(blocking ? 0 : 2000 - VIEW_HEIGHT);
    });

    it("scrolls a list with room left in a blocking dialog", () => {
        mocks.modalOpen.value = true;
        mocks.blockingModalOpen.value = true;
        const list = dialogList();
        list.scrollTop = 200;
        expect(pressEnd({}, list.firstChild)).toBe(false);
    });
});

// Anchored to the space below the text, the browser moves the view down with every chapter added above it, so the
// view never leaves the space and the next chapter is loaded again and again.
it("the space below the text is no scroll anchor (#4445)", () => {
    const source = readFileSync(resolve(import.meta.dirname, "../components/BibleView.vue"), "utf8");
    const rule = source.slice(source.indexOf("\n#bottom {")).split("}")[0];
    expect(rule).toMatch(/overflow-anchor:\s*none/);
});
