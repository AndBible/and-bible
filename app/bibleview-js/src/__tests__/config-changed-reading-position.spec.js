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

// #4458: a new text size moves the text without a scroll, so the place kept for the next turn is looked at again, also in
// a document without verses such as a dictionary entry. With a real layout: tests/reading-position.browser.mjs.

import {afterEach, beforeEach, expect, it, vi} from "vitest";
import {flushPromises, mount} from "@vue/test-utils";
import {ref} from "vue";
import BibleView from "@/components/BibleView.vue";
import {emit} from "@/eventbus";

const mocks = vi.hoisted(() => ({updateReadingPosition: null}));

vi.mock("@/composables/scroll", () => ({useScroll: () => ({
    updateReadingPosition: () => mocks.updateReadingPosition(), doScrolling: () => {}, scrollToId: () => {},
    scrollY: ref(0), isScrolling: ref(false),
})}));
vi.mock("@/composables/addon-fonts", () => ({useAddonFonts: () => {}}));
vi.mock("@/composables/fontawesome", () => ({useFontAwesome: () => {}}));
vi.mock("@/composables/android", () => ({
    useAndroid: () => ({documentShown: () => {}, setEditing: () => {}, onKeyDown: () => {}}),
    clearLog: () => {},
}));
vi.mock("@/composables/verse-notifier", () => ({useVerseNotifier: () => ({
    currentVerse: ref(null), currentKey: ref(""), updateCurrentVerse: () => {},
})}));
vi.mock("@/composables/use-reading-progress", () => ({useReadingProgress: () => ({progressText: ref("")})}));
vi.mock("@/composables/sharing", () => ({useSharing: () => {}}));
vi.mock("@/composables/features", () => ({useCustomFeatures: () => ({})}));
vi.mock("@/composables/custom-css", () => ({useCustomCss: () => ({customCssPromises: []})}));
vi.mock("@/composables/ordinal-highlight", () => ({useOrdinalHighlight: () => ({resetHighlights: () => {}})}));
vi.mock("@/composables/modal", () => ({useModal: () => ({
    closeModals: () => {}, modalOpen: ref(false), blockingModalOpen: ref(false),
})}));
vi.mock("@/composables/memorization", () => ({useMemorization: () => ({})}));

let wrapper, reflowed;

beforeEach(async () => {
    window.bibleViewDebug = {};
    reflowed = () => {};
    mocks.updateReadingPosition = vi.fn();
    vi.stubGlobal("ResizeObserver", class { observe() {} disconnect() {} });
    wrapper = mount(BibleView, {attachTo: document.body, global: {stubs: {
        BookmarkModal: true, DocumentBroker: true, DevelopmentMode: true, AmbiguousSelection: true,
    }}});
    await flushPromises();
});
afterEach(() => {
    wrapper?.unmount();
    document.body.innerHTML = "";
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
});

/** The settings change; the page is laid out again once [reflowed] is called. */
const changeConfig = () => emit("config_changed", {wait: () => new Promise(resolve => { reflowed = resolve; })});

it("looks at the place again in a document without a current verse, after the new layout", async () => {
    changeConfig();
    await flushPromises();
    expect(mocks.updateReadingPosition).not.toHaveBeenCalled();
    reflowed();
    await flushPromises();
    expect(mocks.updateReadingPosition).toHaveBeenCalledTimes(1);
});

it("leaves it to the new document when that replaced the old one meanwhile", async () => {
    changeConfig();
    emit("clear_document");
    reflowed();
    await flushPromises();
    expect(mocks.updateReadingPosition).not.toHaveBeenCalled();
});
