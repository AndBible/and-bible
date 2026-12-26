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

import {describe, expect, it} from "vitest";
import {editorLookRemover} from "@/composables/editor-look";

// What the browser writes when lines are joined is tested in a real browser, tests/note-bold.browser.mjs: jsdom has no
// editing commands. Here the look of the editor is given by hand.
const LOOK = {color: "rgb(0, 0, 0)", "font-size": "var(--font-size)", "text-indent": "2pt"};
const repeatsLook = (property, value) => LOOK[property] === value;
const ADDED = 'style="color: rgb(0, 0, 0); font-size: var(--font-size); text-indent: 2pt;"';
const remove = (html, opened = "") => editorLookRemover(opened)(html, repeatsLook);

describe("editorLookRemover", () => {
    it("unwraps spans that only carried the look", () => {
        expect(remove(`<div>aaa<span ${ADDED}>bbb <b>c</b></span></div>`)).toBe("<div>aaabbb <b>c</b></div>");
    });

    it("keeps the formatting elements and their other attributes", () => {
        expect(remove(`<b ${ADDED}>a</b><i ${ADDED}>b</i><a href="osis://?osis=Gen.1" ${ADDED}>c</a>`))
            .toBe('<b>a</b><i>b</i><a href="osis://?osis=Gen.1">c</a>');
    });

    it("keeps declarations that differ from the look, or are no part of one", () => {
        expect(remove('<span style="color: red; font-size: var(--font-size); font-weight: normal;">a</span>'))
            .toBe('<span style="color: red; font-weight: normal;">a</span>');
    });

    it("keeps a span that has something else too", () => {
        expect(remove(`<span class="x" ${ADDED}>a</span>`)).toBe('<span class="x">a</span>');
    });

    it("keeps what the note had when it was opened, also when it repeats the look", () => {
        const opened = '<span style="color: rgb(0, 0, 0)">a</span>';
        expect(remove(`${opened}<span ${ADDED}>b</span>`, opened))
            .toBe(`${opened}<span style="color: rgb(0, 0, 0);">b</span>`);
    });

    it("returns HTML without anything to remove unchanged", () => {
        const html = '<div>a<br></div><span>b</span><span style="">c</span><font color=red>d</font>';
        expect(remove(html)).toBe(html);
    });

    it("removes a font element that only carried the look, but not one that the note had", () => {
        expect(remove('<div><font color="#000000">a</font><font color="#ff0000">b</font></div>'))
            .toBe('<div>a<font color="#ff0000">b</font></div>');
        const own = '<font color="#000000">a</font>';
        expect(remove(own, own)).toBe(own);
    });

    it("goes on removing what repeated the look before the theme changed", () => {
        const removeLook = editorLookRemover("");
        const html = '<span style="color: rgb(0, 0, 0);">a</span>';
        expect(removeLook(html, repeatsLook)).toBe("a");
        expect(removeLook(`${html}<font color="#000000">b</font>`, () => false)).toBe("ab");
    });
});
