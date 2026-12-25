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

// #4380: bold is thickened by a style of our own where the font of the window has no visible bold. The way from the
// window's font to the bold elements, and that nothing of it can get into a saved note. The real editing engine is
// tested in tests/note-bold.browser.mjs.
import {afterEach, beforeEach, describe, expect, it, vi} from "vitest";
import {readdirSync, readFileSync} from "node:fs";
import {resolve} from "node:path";
import {flushPromises, mount} from "@vue/test-utils";
import {ref} from "vue";
import {compile} from "sass";
import BibleView from "@/components/BibleView.vue";
import HtmlEditor from "@/components/HtmlEditor.vue";
import {BOLD_SHADOW, NO_SHADOW} from "@/composables/bold-shadow";
import {androidKey, appSettingsKey, customFeaturesKey, keyboardKey, modalKey, stringsKey} from "@/types/constants";

const FONT_WITHOUT_BOLD = "sans-serif-medium";
vi.mock("@/composables/bold-shadow", async importOriginal => {
    const original = await importOriginal();
    const {computed} = await import("vue");
    return {...original, useBoldShadow: config => computed(() => config.fontFamily === "sans-serif-medium" ? original.BOLD_SHADOW : original.NO_SHADOW)};
});
vi.mock("@/composables/addon-fonts", () => ({useAddonFonts: () => {}}));
vi.mock("@/composables/fontawesome", () => ({useFontAwesome: () => {}}));
vi.mock("@/composables/android", () => ({useAndroid: () => ({documentShown: () => {}}), clearLog: () => {}}));
vi.mock("@/composables/scroll", () => ({useScroll: () => ({scrollY: ref(0), scrollToId: () => {}})}));
vi.mock("@/composables/keyboard", () => ({useKeyboard: () => ({})}));
vi.mock("@/composables/verse-notifier", () => ({useVerseNotifier: () => ({currentVerse: ref(null), currentKey: ref(null)})}));
vi.mock("@/composables/use-reading-progress", () => ({useReadingProgress: () => ({progressText: ref("")})}));
vi.mock("@/composables/sharing", () => ({useSharing: () => {}}));
vi.mock("@/composables/features", () => ({useCustomFeatures: () => ({})}));
vi.mock("@/composables/custom-css", () => ({useCustomCss: () => ({customCssPromises: []})}));
vi.mock("@/composables/ordinal-highlight", () => ({useOrdinalHighlight: () => ({resetHighlights: () => {}})}));
vi.mock("@/composables/modal", () => ({useModal: () => ({closeModals: () => {}})}));
vi.mock("@/composables/memorization", () => ({useMemorization: () => {}}));

const src = resolve(import.meta.dirname, "..");
const css = compile(resolve(src, "bold-shadow.scss")).css;
const sources = readdirSync(src, {recursive: true}).filter(name => /\.(vue|s?css)$/.test(name))
    .map(name => [name, readFileSync(resolve(src, name), "utf8").replace(/\/\/.*|\/\*[^]*?\*\//g, "")]);

let wrapper;
beforeEach(() => {
    window.bibleViewDebug = {};
    vi.stubGlobal("ResizeObserver", class { observe() {} disconnect() {} });
    vi.spyOn(window, "scrollTo").mockImplementation(() => {});
    Object.defineProperty(document, "fonts", {configurable: true, value: Object.assign(new EventTarget(), {ready: Promise.resolve()})});
    document.execCommand = vi.fn();
    document.queryCommandState = vi.fn(() => false);
    document.queryCommandValue = vi.fn(() => "");
});
afterEach(() => {
    wrapper?.unmount();
    wrapper = null;
    document.body.innerHTML = "";
    document.head.querySelectorAll("style").forEach(el => el.remove());
    delete document.fonts;
    delete document.execCommand;
    delete document.queryCommandState;
    delete document.queryCommandValue;
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
});

describe("wiring of the bold shadow", () => {
    it("goes from the window's font to the bold text of the document and to the notes in windows", async () => {
        wrapper = mount(BibleView, {global: {stubs: {BookmarkModal: true, DevelopmentMode: true, AmbiguousSelection: true}}});
        const variables = () => ["#content", "#modals"].map(selector => {
            const {style} = wrapper.find(selector).element;
            return [style.getPropertyValue("--font-bold-shadow"), style.getPropertyValue("--bold-shadow")];
        });
        window.bibleViewDebug.config.fontFamily = FONT_WITHOUT_BOLD;
        await flushPromises();
        // The windows' own titles are in sans-serif: only their notes and verses turn it on (--bold-shadow).
        expect(variables()).toEqual([[BOLD_SHADOW, BOLD_SHADOW], [BOLD_SHADOW, ""]]);
        window.bibleViewDebug.config.fontFamily = "serif";
        await flushPromises();
        expect(variables()).toEqual([[NO_SHADOW, NO_SHADOW], [NO_SHADOW, ""]]);
    });

    it("has its style sheet loaded, and is turned on by the notes and verses in windows", () => {
        expect(readFileSync(resolve(src, "composables/bold-shadow.ts"), "utf8")).toMatch(/^import "@\/bold-shadow.scss";$/m);
        for (const name of ["components/EditableText.vue", "components/documents/OsisFragment.vue"]) {
            expect(readFileSync(resolve(src, name), "utf8")).toMatch(/--bold-shadow'?: '?var\(--font-bold-shadow\)/);
        }
    });

    it("covers bold text, and not the normal text inside it", () => {
        document.head.appendChild(document.createElement("style")).textContent = css;
        const shadowed = html => {
            document.body.innerHTML = html;
            // jsdom does not resolve the variable, which tells here whether the rule for bold applies.
            return getComputedStyle(document.body.querySelector("[x]")).textShadow.includes("--bold-shadow");
        };
        for (const bold of ['<b x>t</b>', '<strong x>t</strong>', '<h1 x>t</h1>', '<span x class="hi-bold">t</span>',
            '<span x style="font-weight: bold">t</span>', '<span x style="font-weight:700">t</span>',
            '<h1><span style="font-weight: normal"><b x>t</b></span></h1>']) expect(shadowed(bold), bold).toBe(true);
        for (const normal of ['<h1><span x style="font-weight: normal">t</span></h1>', '<b><span x style="color:red;font-weight:400">t</span></b>']) expect(shadowed(normal), normal).toBe(false);
    });
});

describe("a saved note", () => {
    // What Chromium's editor writes into the HTML of a note from any style sheet when it joins or replaces text:
    // the editing properties of Blink's editing_style.cc.
    const COPIED = /^(background-color|caret-color|color|font.*|letter-spacing|line-height|orphans|text-align.*|text-decoration.*|text-indent|text-transform|white-space.*|widows|word-spacing|-webkit-text-.*)$/;

    it("cannot get the effect from the editor of the browser", () => {
        const properties = [...css.replace(/\/\*[^]*?\*\//g, "").matchAll(/[{;]\s*([\w-]+)\s*:/g)].map(match => match[1]);
        expect(new Set(properties)).toEqual(new Set(["text-shadow", "--normal-shadow"]));
        expect(properties.filter(property => COPIED.test(property))).toEqual([]);
        expect(sources.filter(([, text]) => /-webkit-text-stroke/.test(text)).map(([name]) => name)).toEqual([]);
    });

    it("has only what the user wrote", async () => {
        document.body.innerHTML = '<div id="modals"></div><div id="host"></div>';
        const note = '<div>a <b>b</b></div><h1>c <span style="font-weight: normal;">d</span></h1>';
        wrapper = mount(HtmlEditor, {
            attachTo: "#host",
            props: {text: note},
            global: {
                provide: {
                    [appSettingsKey]: {}, [androidKey]: {}, [stringsKey]: {}, [modalKey]: {register() {}},
                    [keyboardKey]: {editorMode: ref(0)}, [customFeaturesKey]: {parse: vi.fn(), features: new Set()},
                },
                stubs: {FontAwesomeIcon: true, InputText: true},
            },
        });
        const content = wrapper.find(".pell-content").element;
        content.lastChild.append("e");
        content.dispatchEvent(new Event("input"));
        await wrapper.find(".pell-button.end").trigger("click");
        expect(wrapper.emitted("save")).toEqual([[note.replace("</h1>", "e</h1>")]]);
    });
});
