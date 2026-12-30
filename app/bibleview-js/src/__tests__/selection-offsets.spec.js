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

import {mount} from "@vue/test-utils";
import {describe, expect, it} from "vitest";
import {ref} from "vue";
import OsisSegment from "@/components/documents/OsisSegment.vue";
import {useReferenceCollector} from "@/composables";
import {useAndroid} from "@/composables/android";
import {useConfig} from "@/composables/config";
import {useOrdinalHighlight} from "@/composables/ordinal-highlight";
import {useStrings} from "@/composables/strings";
import {
    androidKey,
    appSettingsKey,
    bibleDocumentInfoKey,
    calculatedConfigKey,
    configKey,
    footnoteCountKey,
    ordinalHighlightKey,
    osisFragmentKey,
    referenceCollectorKey,
    stringsKey,
} from "@/types/constants";
import {contentLength} from "@/dom";

window.bibleViewDebug = {}
window.bibleView = {}

function countedLength(verse) {
    const {config, appSettings, calculatedConfig} = useConfig(ref("bible"));
    const provide = {
        [osisFragmentKey]: {bookCategory: "BIBLE"},
        [bibleDocumentInfoKey]: {},
        [configKey]: config,
        [appSettingsKey]: appSettings,
        [calculatedConfigKey]: calculatedConfig,
        [footnoteCountKey]: {getFootNoteCount: () => 0},
        [androidKey]: useAndroid({bookmarks: null}, config),
        [stringsKey]: useStrings(),
        [ordinalHighlightKey]: useOrdinalHighlight(),
        [referenceCollectorKey]: useReferenceCollector(),
    };
    const wrapper = mount(OsisSegment, {
        props: {osisTemplate: `<div>${verse}</div>`, convert: true},
        global: {provide, stubs: {AmbiguousSelection: true}},
    });
    return contentLength(wrapper.element);
}

// Bookmarks store these offsets, and the app cuts the verse text with them (OsisToCanonicalTextSaxHandler).
// SelectionOffsetTextTest.kt pins the app's text for the same verses: change both or neither (#4425).
describe("characters that selection offsets count", () => {
    it.each([
        ["one<f>①</f> two", "one two"],
        ["one<f>[<i>1</i>]</f> two", "one two"],
        ["one<m>N-NSM</m> two", "one two"],
        ["one<n>a note</n> two", "one two"],
        ["one<h>Heading</h> two", "one two"],
        ["one<S>7225</S> two", "one \u00a0 two"],
        ["one.<pb/>two", "one. two"],
        ["one<note>Or <q marker='“'>other</q><milestone marker='”'/></note> two", "one two"],
        ["<q marker='“'>one</q><milestone marker='”'/> two", "“one” two"],
        ["one<RF q='1'> [note]</RF> two", "one [note] two"],
        ["one <i>two</i> <J>three</J>", "one two three"],
        // #4429: a paragraph break inside a verse is one character (Div.vue); its end marker is none.
        ["one. <div eID='a' type='x-p'/> <div sID='b' type='x-p'/>two", "one.  \u00a0two"],
        ["one.<div sID='b' type='x-p'/>two", "one.\u00a0two"],
        ["one.<div sID='b' type='paragraph'/>two", "one.\u00a0two"],
        ["one.<div sID='b' type='colophon'/>two", "one.\u00a0two"],
        ["one.<div sID='b' type='x-p' canonical='false'/>two", "one.\u00a0two"],
        ["one.<div sID='b' type='x-p'>not shown</div>two", "one.\u00a0two"],
        ["<div sID='b' type='x-p'/>one", "\u00a0one"],
        ["one<div sID='b' type='x-p'/>", "one\u00a0"],
        ["one <q marker='“'><div sID='b' type='x-p'/>two</q>", "one “\u00a0two"],
        ["one <div sID='b' type='section'/>two", "one two"],
        ["one <div type='x-p'>two</div>", "one two"],
        ["one <div sID='' type='x-p'/>two", "one two"],
        ["one<note>a<div sID='b' type='x-p'/>b</note> two", "one two"],
        ["one<title>a<div sID='b' type='x-p'/>b</title> two", "one two"],
    ])("%s", (verse, text) => {
        expect(countedLength(verse)).toBe(text.length);
    });
});
