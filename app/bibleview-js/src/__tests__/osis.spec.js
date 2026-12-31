/*
 * Copyright (c) 2021-2026 Martin Denham, Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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

import {mount} from "@vue/test-utils";
import OsisSegment from "@/components/documents/OsisSegment.vue";
import OpenAllLink from "@/components/OpenAllLink.vue";
import {useReferenceCollector} from "@/composables";

import test1Xml from "./testdata/eph.2-kjva.xml";
import test1Result from "./testdata/eph.2-kjva-result.html";


import {strongsModes, useConfig} from "@/composables/config";
import {useStrings} from "@/composables/strings";
import {useAndroid} from "@/composables/android";
import {useOrdinalHighlight} from "@/composables/ordinal-highlight";
import {nextTick, ref, watch} from "vue";
import {
    androidKey,
    appSettingsKey,
    calculatedConfigKey,
    configKey,
    footnoteCountKey,
    globalBookmarksKey,
    modalKey,
    osisFragmentKey,
    stringsKey,
    ordinalHighlightKey,
    referenceCollectorKey
} from "@/types/constants";
import {emit} from "@/eventbus";
import {osisToTemplateString} from "@/utils";
import AmbiguousSelection from "@/components/modals/AmbiguousSelection.vue";
import BookmarkLabelActions from "@/components/modals/BookmarkLabelActions.vue";
import LabelList from "@/components/LabelList.vue";
import {useGlobalBookmarks} from "@/composables/bookmarks";
import {useModal} from "@/composables/modal";
import { describe, it, expect, vi } from 'vitest'

window.bibleViewDebug = {}
window.bibleView = {}

function verifyXmlRendering(xmlTemplate, renderedHtml) {
    const {config, appSettings, calculatedConfig} = useConfig(ref("bible"));
    const osisFragment = {
        bookCategory: "BIBLE",
    };

    const android = useAndroid({bookmarks: null}, config);
    const provide = {
        [osisFragmentKey]: osisFragment,
        [configKey]: config,
        [appSettingsKey]: appSettings,
        [calculatedConfigKey]: calculatedConfig,
        [footnoteCountKey]: {getFootNoteCount: () => 0},
        [androidKey]: android,
        [stringsKey]: useStrings(),
        [ordinalHighlightKey]: useOrdinalHighlight(),
        [globalBookmarksKey]: useGlobalBookmarks(config),
        [modalKey]: useModal(android),
    };
    const components = {AmbiguousSelection, LabelList, BookmarkLabelActions};
    const wrapper = mount(OsisSegment, {props: {osisTemplate: xmlTemplate, convert: true}, global: {provide, components}});
    expect(wrapper.html() + "\n").toBe(renderedHtml);
}

function mountOsisSegment(xmlTemplate, {showRedLetters = false, convert = true, isNativeHtml = false,
    strongsMode = strongsModes.hidden, strongsNumbering, showMorphology = false, ordinalHighlight = useOrdinalHighlight(),
    referenceCollector = useReferenceCollector(), appConfig = useConfig(ref("bible"))} = {}) {
    const {config, appSettings, calculatedConfig} = appConfig;
    config.showRedLetters = showRedLetters;
    config.strongsMode = strongsMode;
    config.showMorphology = showMorphology;
    if (strongsNumbering) appSettings.strongsNumbering = strongsNumbering;

    const osisFragment = {
        bookCategory: "BIBLE",
    };

    const android = useAndroid({bookmarks: null}, config);
    const provide = {
        [osisFragmentKey]: osisFragment,
        [configKey]: config,
        [appSettingsKey]: appSettings,
        [calculatedConfigKey]: calculatedConfig,
        [footnoteCountKey]: {getFootNoteCount: () => 0},
        [androidKey]: android,
        [stringsKey]: useStrings(),
        [ordinalHighlightKey]: ordinalHighlight,
        [referenceCollectorKey]: referenceCollector,
        [globalBookmarksKey]: useGlobalBookmarks(config),
        [modalKey]: useModal(android),
    };
    const components = {AmbiguousSelection, LabelList, BookmarkLabelActions};
    return mount(OsisSegment, {props: {osisTemplate: xmlTemplate, convert, isNativeHtml}, global: {provide, components}});
}

describe("OsisSegment.vue", () => {
    // Skipping this now. Need to figure out how to make sure scoped css do not break our test
    // This does not seem to work, for some reason
    // https://runthatline.com/test-css-module-classes-in-vue-with-vitest/
    // https://github.com/AndBible/and-bible/issues/2434
    it.skip("Test rendering of Eph 2:8 in KJVA, #1985", () => verifyXmlRendering(test1Xml, test1Result));

    describe("document content cannot run code (#4422)", () => {
        const run = "window.contentRan = true";
        const compiled = `''.constructor.constructor('${run}')()`;
        const contents = {
            "event attribute": `<a href="x" onclick="${run}">t</a>`,
            "event attribute in other case": `<p onClick='${run}'>t</p>`,
            "directive": `<p v-if="${compiled}">t</p>`,
            "directive with argument": `<p v-on:click="${compiled}">t</p>`,
            "short directives": `<p :title="${compiled}" @click="${compiled}">t</p>`,
            "interpolation": `<p>{{ ${compiled} }}</p>`,
            "html property": `<p innerHTML="&lt;b onclick=&quot;${run}&quot;>t&lt;/b>">t</p>`,
            "native element": `<p is="vue:b" onclick="${run}">t</p>`,
            "native script": `<p is="vue:script">${run}</p>`,
            "unknown element": `<img src="x" onerror="${run}"/>`,
            "after a quote in a comment": `<!-- > <p a=" --><a href="x" onclick="${run}">t</a>`,
            "after a processing instruction": `<?x > <p a=" ?><a href="x" onclick="${run}">t</a>`,
            "script link": `<AndBibleLink href="java&#xA;script:${run}">t</AndBibleLink>`,
            "script address": `<a href="JavaScript:${run}">t</a>`,
            "script in a frame": `<iframe srcdoc="&lt;script>${run}&lt;/script>"/>`,
            "script in other case": `<sCRIPT>${run}</sCRIPT>`,
            "script with a namespace": `<svg><svg:script>${run}</svg:script></svg>`,
            "own delimiters": `<p>{{andbible-no-interpolation}}${compiled}{{/andbible-no-interpolation}}</p>`,
            "after a quote in a processing instruction": `<?x > <p x" y=" ?><a href="x" onclick="${run}">t</a>`,
        };
        const cases = Object.entries(contents).flatMap(([name, content]) => [[name, content, false], [name, content, true]]);
        for (const [name, content, isNativeHtml] of cases) { // My Documents and EPUB are native HTML
            it(`${name}, native: ${isNativeHtml}`, async () => {
                delete window.contentRan;
                const assign = vi.fn();
                vi.stubGlobal("location", {href: "https://example.org/", assign});
                const wrapper = mountOsisSegment(`<div><p>before</p>${content}</div>`, {isNativeHtml, convert: !isNativeHtml});
                try {
                    for (const element of wrapper.element.querySelectorAll("*")) {
                        element.dispatchEvent(new MouseEvent("click", {bubbles: true, cancelable: true}));
                        const names = element.getAttributeNames();
                        expect(names.filter(n => n.startsWith("on"))).toEqual([]);
                    }
                    expect(window.contentRan).toBeUndefined();
                    expect(wrapper.html()).not.toMatch(/<([\w-]+:)?(script|iframe)|srcdoc|javascript:/i);
                    expect(assign).not.toHaveBeenCalledWith(expect.stringMatching(/script/i));
                    expect(wrapper.text()).toContain("before");
                } finally {
                    wrapper.unmount();
                    vi.unstubAllGlobals();
                }
            });
        }

        it("keeps the content of an object, which is shown when the object is not", () => {
            const wrapper = mountOsisSegment('<div><object data="https://example.org"><p>fallback</p></object></div>', {isNativeHtml: true, convert: false});
            expect(wrapper.find("object").exists()).toBe(false);
            expect(wrapper.get("p").text()).toBe("fallback");
        });

        for (const isNativeHtml of [true, false]) {
            it(`shows CDATA as text, native: ${isNativeHtml}`, () => {
                const xml = `<div><p>a <![CDATA[<b onclick="x">1 & 2 &lt; "3]]></p><p title="t">b</p></div>`;
                const wrapper = mountOsisSegment(isNativeHtml ? xml : osisToTemplateString(xml), {isNativeHtml, convert: false});
                expect(wrapper.get("p").text()).toBe('a <b onclick="x">1 & 2 &lt; "3');
                expect(wrapper.findAll("p")).toHaveLength(2);
            });
        }

        it("keeps other attributes, and text that looks like one", () => {
            const wrapper = mountOsisSegment(`<p title='a > b onclick="x"' lang="fi">say onclick="x" v-if="y"</p>`);
            expect(wrapper.get("p").attributes()).toMatchObject({title: 'a > b onclick="x"', lang: "fi"});
            expect(wrapper.text()).toBe('say onclick="x" v-if="y"');
        });
    });

    it("highlights list item text within the selected verse and clears it on deselection (#3785)", async () => {
        const ordinalHighlight = useOrdinalHighlight();
        const wrapper = mountOsisSegment(
            '<verse osisID="Deut.14.12" verseOrdinal="100">Do not eat these birds:' +
            '<list><item>the eagle</item><item>the vulture</item></list></verse>' +
            '<verse osisID="Deut.14.13" verseOrdinal="101"><list><item>the kite</item></list></verse>',
            {ordinalHighlight});
        try {
            const items = wrapper.findAll("li");
            expect(items.map(item => item.text())).toEqual(["the eagle", "the vulture", "the kite"]);
            expect(wrapper.findAll(".isHighlighted")).toHaveLength(0);

            ordinalHighlight.highlightOrdinal(100);
            await nextTick();
            expect(wrapper.get("#v-100 .highlight-transition").classes()).toContain("isHighlighted");
            // An inline ancestor's background does not paint text in a block-level list item.
            for (const item of items.slice(0, 2)) {
                expect(item.get(".isHighlighted").text()).toBe(item.text());
                expect(item.get(".isHighlighted").classes()).toContain("highlight-transition");
            }
            expect(items[2].find(".isHighlighted").exists()).toBe(false);

            ordinalHighlight.resetHighlights();
            await nextTick();
            expect(wrapper.findAll(".isHighlighted")).toHaveLength(0);
        } finally {
            wrapper.unmount();
        }
    });

    it("highlights paragraph and table cell text within the selected verse (#3785)", async () => {
        const ordinalHighlight = useOrdinalHighlight();
        const wrapper = mountOsisSegment(
            '<verse osisID="Gen.1.1" verseOrdinal="100">In the beginning<p>second paragraph</p>' +
            '<table><row><cell>cell text</cell></row></table></verse>' +
            '<verse osisID="Gen.1.2" verseOrdinal="101"><p>other verse</p></verse>',
            {ordinalHighlight});
        try {
            ordinalHighlight.highlightOrdinal(100);
            await nextTick();
            const paragraphs = wrapper.findAll("p");
            expect(paragraphs).toHaveLength(2);
            expect(paragraphs[0].get(".isHighlighted").text()).toBe("second paragraph");
            expect(wrapper.get("td .isHighlighted").text()).toBe("cell text");
            expect(paragraphs[1].find(".isHighlighted").exists()).toBe(false);

            ordinalHighlight.resetHighlights();
            await nextTick();
            expect(wrapper.findAll("p .isHighlighted, td .isHighlighted")).toHaveLength(0);
        } finally {
            wrapper.unmount();
        }
    });

    it("leaves standalone lists unhighlighted when a different verse is selected", async () => {
        const ordinalHighlight = useOrdinalHighlight();
        const wrapper = mountOsisSegment(
            '<list><item>Document introduction</item></list>' +
            '<verse osisID="Deut.14.12" verseOrdinal="100">Verse text</verse>',
            {ordinalHighlight});
        try {
            ordinalHighlight.highlightOrdinal(100);
            await nextTick();
            expect(wrapper.get("#v-100 .isHighlighted").text()).toContain("Verse text");
            expect(wrapper.get("li").find(".isHighlighted").exists()).toBe(false);
        } finally {
            wrapper.unmount();
        }
    });

    // Original OSIS from SpaRV1909 1.0.1 (Gen 1:1 and Matt 1:1), issue #3229.
    it.each([
        ['<w lemma="Strong:H7225">EN el principio</w>', 'ab-w://?strong=H7225'],
        ['<w lemma="Strong:G0976">LIBRO</w>', 'ab-w://?strong=G0976'],
        ['<w lemma="strong:G2424 strong:G5547">de Jesucristo</w>', 'ab-w://?strong=G5547&strong=G2424'],
    ])("creates a recognised Strong's link from SpaRV1909 markup %s", (markup, href) => {
        const wrapper = mountOsisSegment(markup, {strongsMode: strongsModes.links});
        expect(wrapper.get("a.strongs").attributes("href")).toBe(href);
        wrapper.unmount();
    });

    it("normalises only the Strong's namespace, preserving targets and other namespaces", () => {
        const wrapper = mountOsisSegment(
            '<w lemma="STRONG:G0976 strong:H0430 lemma.TR:AbC" morph="robinson:N-NSM">word</w>',
            {strongsMode: strongsModes.links});
        expect(wrapper.get("a.strongs").attributes("href")).toBe(
            "ab-w://?lemma.TR=AbC&strong=H0430&strong=G0976&robinson=N-NSM");
        wrapper.unmount();
    });

    // OSHB and Strong's add-ons: the code of the whole word, in which case and the language letter matter.
    describe("Hebrew morphology", () => {
        function mountWord(attributes, mode = "links", showMorphology = true) {
            return mountOsisSegment(`<w ${attributes}>word</w>`, {strongsMode: strongsModes[mode], showMorphology});
        }

        it.each([
            ['lemma="strong:H0559" morph="oshm:HC/Vqw3ms"', "HC/Vqw3ms", "strong=H0559&oshm=HC/Vqw3ms"],
            ['lemma="strong:H05375" morph="oshm:HVQp3ms"', "HVQp3ms", "strong=H05375&oshm=HVQp3ms"],
            ['lemma="strong:H04430" morph="oshm:AR/Ncmsd/Td"', "AR/Ncmsd/Td", "strong=H04430&oshm=AR/Ncmsd/Td"],
            ['lemma="strong:H0776 strong:H01931" morph="oshm:HR/Ncfsa oshm:HPp3fs"', "HPp3fs,HR/Ncfsa",
                "strong=H01931&strong=H0776&oshm=HPp3fs&oshm=HR/Ncfsa"],
            ['lemma="strong:G920" morph="robinson:HEB"', "HEB", "strong=G920&robinson=HEB"],
            ['lemma="strong:H01254" morph="strongMorph:TH8804"', "TH8804", "strong=H01254&strongMorph=TH8804"],
        ])("shows and links the code as it is: %s", (attributes, text, args) => {
            const wrapper = mountWord(attributes);
            expect(wrapper.get("a.morph").text()).toBe(text);
            expect(wrapper.get("a.morph").attributes("href")).toBe(`ab-w://?${args}`);
            expect(wrapper.get("a.strongs").attributes("href")).toBe(`ab-w://?${args}`);
            wrapper.unmount();
        });

        it("links a code that two words share once, and only an identical one", () => {
            const wrapper = mountWord('lemma="strong:H01 strong:H02 strong:H03" morph="oshm:HVqp3ms oshm:HVQp3ms oshm:HVqp3ms"');
            expect(wrapper.get("a.morph").text()).toBe("HVqp3ms,HVQp3ms,HVqp3ms");
            expect(wrapper.get("a.morph").attributes("href")).toBe(
                "ab-w://?strong=H03&strong=H02&strong=H01&oshm=HVqp3ms&oshm=HVQp3ms");
            wrapper.unmount();
        });

        it("shows no code when the setting is off, but the link still carries it", () => {
            const wrapper = mountWord('lemma="strong:H0559" morph="oshm:HC/Vqw3ms"', "links", false);
            expect(wrapper.find("a.morph").exists()).toBe(false);
            expect(wrapper.get("a.strongs").text()).toBe("559");
            expect(wrapper.get("a.strongs").attributes("href")).toBe("ab-w://?strong=H0559&oshm=HC/Vqw3ms");
            wrapper.unmount();
        });

        // In OSHB a preposition with a suffix has no number: lemma="l" morph="oshm:HR/Sp3ms".
        it("shows only the code of a word whose lemma has no number", () => {
            const wrapper = mountWord('lemma="l" morph="oshm:HR/Sp3ms"');
            expect(wrapper.find("a.strongs").exists()).toBe(false);
            expect(wrapper.get("a.morph").attributes("href")).toBe("ab-w://?oshm=HR/Sp3ms");
            expect(wrapper.text()).toMatch(/^word\s*HR\/Sp3ms$/); // no separator before the code
            wrapper.unmount();
        });

        it.each(["links", "inline", "hidden"])("%s mode: a word without a number and a shown code has no link", mode => {
            const wrapper = mountWord('lemma="l" morph="oshm:HR/Sp3ms"', mode, false);
            expect(wrapper.find("a").exists()).toBe(false);
            expect(wrapper.find(".link-style").exists()).toBe(false);
            expect(wrapper.text()).toBe("word");
            wrapper.unmount();
        });
    });

    // The numbers of a word are shown and linked in reverse document order, other lemma types in between.
    it.each([
        ['lemma="strong:H0776"', "776", "ab-w://?strong=H0776"],
        ['lemma="strong:H01254 strong:H0853"', "853,1254", "ab-w://?strong=H0853&strong=H01254"],
        ['lemma="strong:G3588 lemma.TR:ο strong:G2316 lemma.TR:θεος"', "2316,3588",
            "ab-w://?lemma.TR=θεος&strong=G2316&lemma.TR=ο&strong=G3588"],
        ['lemma="strong:G1722 lemma.TR:εν αρχη"', "1722", "ab-w://?lemma.TR=εν_αρχη&strong=G1722"],
        ['lemma="lemma.X:abc strong:G0011 b"', "11 b,abc", "ab-w://?strong=G0011_b&lemma.X=abc"],
        ['lemma="junk strong:G5547"', "5547", "ab-w://?strong=G5547"],
    ])("keeps the names and link of an existing lemma: %s", (attributes, text, href) => {
        const wrapper = mountOsisSegment(`<w ${attributes}>word</w>`, {strongsMode: strongsModes.links});
        const link = wrapper.get("a.strongs");
        expect(link.text()).toBe(text);
        expect(link.attributes("href")).toBe(href);
        wrapper.unmount();
    });

    describe("uncertain Strong's numbers", () => {
        const unsure = "strong:H01961 strong.unsure:H01961 strong.alt:H0935";

        function mountWord(lemma, mode, attributes = "") {
            return mountOsisSegment(`<w lemma="${lemma}"${attributes}>word</w>`, {strongsMode: strongsModes[mode]});
        }

        it.each([
            ["strong:H01961", "1961", "ab-w://?strong=H01961"],
            [unsure, "1961?", "ab-w://?strong=H01961&strong-unsure=H01961&strong-alt=H01961.H0935"],
            ["Strong:H01961 Strong.unsure:H01961", "1961?", "ab-w://?strong=H01961&strong-unsure=H01961"],
            [`${unsure} strong.alt:H01`, "1961?",
                "ab-w://?strong=H01961&strong-unsure=H01961&strong-alt=H01961.H0935&strong-alt=H01961.H01"],
            [`${unsure} strong:H0776`, "776,1961?",
                "ab-w://?strong=H0776&strong=H01961&strong-unsure=H01961&strong-alt=H01961.H0935"],
            ["strong:G2258 strong.base:G1510", "2258", "ab-w://?strong=G2258"],
        ])("links mode marks only the uncertain number: %s", (lemma, text, href) => {
            const wrapper = mountWord(lemma, "links");
            expect(wrapper.findAll("a.strongs")).toHaveLength(1);
            expect(wrapper.get("a.strongs").text()).toBe(text);
            expect(wrapper.get("a.strongs").attributes("href")).toBe(href);
            wrapper.unmount();
        });

        it("keeps the morphology in the link of an uncertain number", () => {
            const wrapper = mountWord(unsure, "links", ' morph="robinson:V-IAI-3S"');
            expect(wrapper.get("a.strongs").attributes("href")).toBe(
                "ab-w://?strong=H01961&strong-unsure=H01961&strong-alt=H01961.H0935&robinson=V-IAI-3S");
            wrapper.unmount();
        });

        it.each([
            ["inline", unsure, true],
            ["inline", `${unsure} strong:H0776`, true],
            ["inline", "strong:H01961", false],
            ["hidden", unsure, false],
        ])("%s mode, %s: underline of an uncertain word %s", (mode, lemma, uncertain) => {
            const wrapper = mountWord(lemma, mode);
            const word = wrapper.get(".has-strongs");
            expect(word.classes("strongs-unsure")).toBe(uncertain);
            expect(word.classes("link-style")).toBe(mode === "inline");
            expect(word.text()).toBe("word");
            wrapper.unmount();
        });
    });

    describe("Greek Strong's numbering", () => {
        const word = '<w lemma="strong:G2258 strong.base:G1510">was</w>';
        const shown = wrapper => {
            const link = wrapper.get("a.strongs");
            return [link.text(), link.attributes("href")];
        };

        it.each([
            [undefined, "2258", "ab-w://?strong=G2258"],
            ["AS_IN_BIBLE", "2258", "ab-w://?strong=G2258"],
            ["DICTIONARY_FORM", "1510", "ab-w://?strong=G1510"],
            ["BOTH", "2258/1510", "ab-w://?strong=G2258&strong=G1510"],
        ])("setting %s shows %s", (strongsNumbering, text, href) => {
            const wrapper = mountOsisSegment(word, {strongsMode: strongsModes.links, strongsNumbering});
            expect(shown(wrapper)).toEqual([text, href]);
            wrapper.unmount();
        });

        it("applies to each number of a word on its own and leaves the morphology alone", () => {
            const wrapper = mountOsisSegment(
                '<w lemma="strong:G3588 strong:G2258 strong.base:G1510 strong.unsure:G2258 strong.alt:G1096" ' +
                'morph="robinson:V-IAI-3S">was</w>', {strongsMode: strongsModes.links, strongsNumbering: "BOTH"});
            expect(shown(wrapper)).toEqual(["2258/1510?,3588",
                "ab-w://?strong=G2258&strong=G1510&strong-unsure=G2258&strong-alt=G2258.G1096" +
                "&strong-unsure=G1510&strong-alt=G1510.G1096&strong=G3588&robinson=V-IAI-3S"]);
            wrapper.unmount();
        });

        const modes = ["AS_IN_BIBLE", "DICTIONARY_FORM", "BOTH"];
        const family = "strong:G2258 strong.base:G1510 strong:G1510";
        const unsureForm = "strong:G2258 strong.base:G1510 strong.unsure:G2258 strong.alt:G26";
        const unsure = "strong:H0853 strong.unsure:H0853 strong.alt:H0935";
        it.each([
            ["AS_IN_BIBLE", family, "1510,2258", "strong=G1510&strong=G2258"],
            ["DICTIONARY_FORM", family, "1510,1510", "strong=G1510"],
            ["BOTH", family, "1510,2258/1510", "strong=G1510&strong=G2258"],
            ["BOTH", "strong:G1510 strong:G2258 strong.base:G1510", "2258/1510,1510", "strong=G2258&strong=G1510"],
            ["BOTH", `${unsureForm} ${unsureForm}`, "2258/1510?,2258/1510?",
                "strong=G2258&strong=G1510&strong-unsure=G2258&strong-alt=G2258.G26&strong-unsure=G1510&strong-alt=G1510.G26"],
            ...modes.flatMap(mode => [
                [mode, "strong:H0853 strong:H0853", "853,853", "strong=H0853"],
                [mode, "strong:h853 strong:H0853", "853,h853", "strong=H0853"],
                [mode, `strong:H0853 ${unsure}`, "853?,853", "strong=H0853&strong-unsure=H0853&strong-alt=H0853.H0935"],
                [mode, `${unsure} strong:H0853`, "853,853?", "strong=H0853&strong-unsure=H0853&strong-alt=H0853.H0935"],
                [mode, `${unsure} strong.alt:H935 ${unsure} strong.alt:H0001`, "853?,853?",
                    "strong=H0853&strong-unsure=H0853&strong-alt=H0853.H0935&strong-alt=H0853.H0001"],
                [mode, "strong:G3588 lemma.TR:ο strong:G3588 lemma.TR:ο", "3588,3588",
                    "lemma.TR=ο&strong=G3588&lemma.TR=ο"],
            ]),
        ])("%s links a repeated number once: %s", (strongsNumbering, lemma, text, args) => {
            const wrapper = mountOsisSegment(`<w lemma="${lemma}" morph="robinson:T-NSM robinson:T-NSM">word</w>`,
                {strongsMode: strongsModes.links, strongsNumbering});
            expect(shown(wrapper)).toEqual([text, `ab-w://?${args}&robinson=T-NSM&robinson=T-NSM`]);
            wrapper.unmount();
        });

        it("follows the setting while the page is open, and redraws bookmarks around the changed text", async () => {
            // The set_config listener lives only in a mounted component.
            let appConfig;
            const host = mount({setup() { appConfig = useConfig(ref("bible")); return () => null; }});
            const wrapper = mountOsisSegment(word, {strongsMode: strongsModes.links, appConfig});
            const bookmarking = [];
            const stop = watch(() => appConfig.config.disableBookmarking, v => bookmarking.push(v), {flush: "sync"});
            const set = async appSettings => {
                emit("set_config", {config: {}, appSettings, initial: false});
                await nextTick();
                await nextTick();
                await nextTick();
            };
            try {
                await set({strongsNumbering: "BOTH"});
                expect(shown(wrapper)).toEqual(["2258/1510", "ab-w://?strong=G2258&strong=G1510"]);
                // Vue replaces the text node, so a highlight drawn inside it must be removed first.
                expect(bookmarking).toEqual([true, false]);
                await set({strongsNumbering: "BOTH"});
                await set({nightMode: true});
                expect(bookmarking).toEqual([true, false]);
                await set({strongsNumbering: "AS_IN_BIBLE"});
                expect(shown(wrapper)).toEqual(["2258", "ab-w://?strong=G2258"]);
            } finally {
                stop();
                wrapper.unmount();
                host.unmount();
            }
        });
    });

    it("collects converted MyBible commentary links for Open all (#2520)", () => {
        // The OSIS output of the SQLite commentary fixture in MyBibleBookReaderTest.
        const referenceCollector = useReferenceCollector();
        const wrapper = mountOsisSegment(
            '<div>See <reference osisRef="Gen.1.1">Genesis</reference> and ' +
            '<reference osisRef="John.3.16-John.3.17"><i>John</i> 3:16-17</reference>.</div>',
            {referenceCollector});
        const openAll = mount(OpenAllLink, {props: {v11n: "KJVA"}, global: {provide: {
            [referenceCollectorKey]: referenceCollector,
            [stringsKey]: useStrings(),
        }}});
        try {
            expect(referenceCollector.references.map(reference => reference.value)).toEqual([
                "Gen.1.1", "John.3.16-John.3.17",
            ]);
            expect(wrapper.findAll("a.reference")).toHaveLength(2);
            expect(openAll.get("a").attributes("href")).toBe(
                "multi://?osis=Gen.1.1&osis=John.3.16-John.3.17&v11n=KJVA");
        } finally {
            openAll.unmount();
            wrapper.unmount();
        }
    });

    it("renders MyBible J tags as red letters when enabled", () => {
        const wrapper = mountOsisSegment("<J>Jesus words</J>", {showRedLetters: true});
        expect(wrapper.find(".redLetters").exists()).toBe(true);
        expect(wrapper.find(".redLetters").text()).toBe("Jesus words");
    });

    it("does not add red letter class when disabled", () => {
        const wrapper = mountOsisSegment("<J>Jesus words</J>", {showRedLetters: false});
        expect(wrapper.find(".redLetters").exists()).toBe(false);
    });

    // Document content is data, not a Vue template. Mustache braces occurring in it (markdown
    // imported into MyDocuments, EPUB text, module text) must be rendered literally instead of
    // being compiled as interpolation expressions, which would throw and kill the whole render.
    describe("mustache braces in content", () => {
        it("renders braces literally in OSIS content", () => {
            const wrapper = mountOsisSegment("<p>Deadline {{ date }} passed</p>");
            expect(wrapper.text()).toContain("{{ date }}");
        });

        it("renders braces literally in native HTML content", () => {
            const wrapper = mountOsisSegment("<div>Set {{ date }} here</div>",
                {convert: false, isNativeHtml: true});
            expect(wrapper.text()).toContain("{{ date }}");
        });

        it("renders the rest of the content around braces", () => {
            const wrapper = mountOsisSegment("<p>before {{ unknownVariable }} after</p>");
            expect(wrapper.text()).toContain("before");
            expect(wrapper.text()).toContain("after");
        });

        it("renders single braces literally", () => {
            const wrapper = mountOsisSegment("<p>a { b } c</p>");
            expect(wrapper.text()).toContain("a { b } c");
        });
    });
});
