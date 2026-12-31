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

import {afterEach, describe, expect, it} from "vitest";
import {mount} from "@vue/test-utils";
import {nextTick, ref} from "vue";
import OsisFragment from "@/components/documents/OsisFragment.vue";
import {useConfig} from "@/composables/config";
import {useStrings} from "@/composables/strings";
import {useAndroid} from "@/composables/android";
import {useOrdinalHighlight} from "@/composables/ordinal-highlight";
import {
    androidKey, appSettingsKey, calculatedConfigKey, configKey, customCssKey, ordinalHighlightKey, osisDocumentInfoKey, stringsKey,
} from "@/types/constants";

window.bibleViewDebug = {};
window.bibleView = {};

const ns = 'xmlns="http://www.w3.org/1999/xhtml"';
/** The XML that `MyDocumentHtmlPageTest.kt` expects for an imported HTML page. */
const page = `<div><div class="mydoc-html"><h1><BVA ${ns} ordinal="0">Grace &amp; peace</BVA></h1>` +
    `<p><BVA ${ns} ordinal="1">See </BVA><a href="osis://John.3.16"><BVA ${ns} ordinal="2">John</BVA></a>` +
    `<BVA ${ns} ordinal="3">, </BVA><b><BVA ${ns} ordinal="4">bold</BVA></b><br /><BVA ${ns} ordinal="5">text</BVA></p>` +
    `<p><BVA ${ns} ordinal="6">1 &lt; 2</BVA></p></div></div>`;
const htmlPage = content => `<div><div class="mydoc-html">${content}</div></div>`;

let wrapper;
afterEach(() => wrapper.unmount());

function mountFragment(xml, {isNativeHtml = true, ordinalHighlight = useOrdinalHighlight()} = {}) {
    const {config, appSettings, calculatedConfig} = useConfig(ref("bible"));
    wrapper = mount(OsisFragment, {
        props: {fragment: {xml, bookInitials: "MyDoc", language: "en", direction: "ltr", osisRef: "page"}, isNativeHtml},
        global: {
            provide: {
                [configKey]: config,
                [appSettingsKey]: appSettings,
                [calculatedConfigKey]: calculatedConfig,
                [androidKey]: useAndroid({bookmarks: null}, config),
                [stringsKey]: useStrings(),
                [ordinalHighlightKey]: ordinalHighlight,
                [osisDocumentInfoKey]: {bookInitials: "MyDoc", osisRef: "page"},
                [customCssKey]: {registerBook: () => {}},
            },
        },
    });
    return wrapper;
}

describe("HTML page of My Documents (#4431)", () => {
    // Not native: a page in a list of several documents, or the text of a bookmark
    for (const isNativeHtml of [true, false]) {
        it(`shows elements with scroll anchors, native: ${isNativeHtml}`, () => {
            mountFragment(page, {isNativeHtml});
            expect(wrapper.get("h1").text()).toBe("Grace & peace");
            expect(wrapper.get("b").text()).toBe("bold");
            expect(wrapper.get("a").attributes("href")).toBe("osis://John.3.16");
            expect(wrapper.findAll("p").map(p => p.text())).toEqual(["See John, boldtext", "1 < 2"]);
            expect(wrapper.findAll(".ordinal").map(e => e.attributes("id"))).toEqual([0, 1, 2, 3, 4, 5, 6].map(n => `o-${n}`));
        });
    }

    it("highlights the text of an anchor", async () => {
        const ordinalHighlight = useOrdinalHighlight();
        mountFragment(page, {ordinalHighlight});
        ordinalHighlight.highlightOrdinal(4, "MyDoc", "page");
        await nextTick();
        expect(wrapper.findAll(".isHighlighted").map(e => e.text())).toEqual(["bold"]);
    });

    it("is cleaned with DOMPurify", () => {
        mountFragment(htmlPage('<p onclick="x()" data-x="y" class="c" foo="z">a</p><a href="vbscript:x">b</a><marquee-x>c</marquee-x><object>d</object>'));
        const html = wrapper.html();
        expect(html).not.toMatch(/onclick|foo|vbscript|marquee|object/);
        expect(wrapper.get("p").classes()).toContain("c");
        expect(wrapper.text()).toMatch(/a\s*b\s*c/);
    });

    it("keeps the text of a drawing", () => {
        mountFragment(htmlPage('<svg viewBox="0 0 9 9"><text x="0"><BVA ordinal="0">Label</BVA></text></svg><p><BVA ordinal="1">a</BVA></p>'));
        expect(wrapper.get("svg text").text()).toBe("Label");
        expect(wrapper.find("#o-1").exists()).toBe(true);
    });

    it("keeps an empty element of the XML from taking in what follows", () => {
        mountFragment(htmlPage('<a id="x" /><p title="a /> b" /><div>text</div><img alt="1 > 0" src="a.png" />'));
        expect(wrapper.get("div.mydoc-html").element.children).toHaveLength(4);
        expect(wrapper.get("a").text()).toBe("");
        expect(wrapper.get("p").attributes("title")).toBe("a /> b");
    });

    it("leaves the elements of other native documents alone", () => {
        mountFragment(`<div ${ns}><html><p><epubRef to-key="k" to-id="i">in <BVA ordinal="3">book</BVA></epubRef></p></html><div class="mydoc-html">x</div></div>`);
        expect(wrapper.find("epubref").exists()).toBe(false);
        expect(wrapper.get("p a").text()).toBe("in book");
        expect(wrapper.find("#o-3").exists()).toBe(true);
    });
});
