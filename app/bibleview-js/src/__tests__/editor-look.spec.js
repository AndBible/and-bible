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

import {afterEach, describe, expect, it, vi} from "vitest";
import {editorLook, looksLike} from "@/composables/editor-look";

// What the browser writes when lines are joined is tested in a real browser, tests/note-bold.browser.mjs: jsdom has no
// editing commands. Here the look of the editor is given by hand.
const LOOK = {color: "rgb(0, 0, 0)", "font-size": "var(--font-size)", "text-indent": "2pt"};
const repeatsLook = (property, value) => LOOK[property] === value;
const ADDED = 'style="color: rgb(0, 0, 0); font-size: var(--font-size); text-indent: 2pt;"';
const remove = (html, opened = "") => editorLook(opened, repeatsLook).remove(html);

describe("editorLook", () => {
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

    // MathML elements have no style object in jsdom, nor in old browsers.
    it("leaves alone an element whose style cannot be read", () => {
        const math = '<math style="color: rgb(0, 0, 0);"><mi>x</mi></math>';
        expect(remove(`${math}<span ${ADDED}>a</span>`, math)).toBe(`${math}a`);
    });

    it("goes on removing what repeated the look before the theme changed", () => {
        let theme = repeatsLook;
        const look = editorLook("", (property, value) => theme(property, value));
        const html = '<span style="color: rgb(0, 0, 0);">a</span>';
        look.remember(html);
        theme = () => false;
        expect(look.remove(`${html}<font color="#000000">b</font>`)).toBe("ab");
    });

    it("asks only about what an edit brought when it remembers", () => {
        const asked = [];
        const look = editorLook("", (property, value) => { asked.push([property, value]); return false; });
        look.remember('<span style="color: red;">a</span>');
        expect(asked).toEqual([["color", "red"]]);
        look.remember('<span style="color: red;">ab</span><font color="#00ff00">c</font>');
        expect(asked).toEqual([["color", "red"], ["color", "rgb(0, 255, 0)"]]);
    });

    // Its -webkit-tap-highlight-color is in the browser test: jsdom does not know it.
    it("removes what only WebKit writes, unless the note had it", () => {
        const html = '<div>a<span style="-webkit-text-size-adjust: auto;">b</span></div>';
        expect(remove(html)).toBe("<div>ab</div>");
        expect(remove(html, html)).toBe(html);
        // The value that the page itself has (common.scss) is not stored either.
        expect(remove(html.replace("auto", "100%"))).toBe("<div>ab</div>");
    });
});

// The dark theme: white on black. A background that stays without its color, or the reverse, is unreadable in one of the
// themes.
describe("editorLook with a color and a background", () => {
    const DARK = {color: "rgb(255, 255, 255)", "background-color": "rgb(0, 0, 0)"};
    const LOOK = 'style="background-color: rgb(0, 0, 0); color: rgb(255, 255, 255);"';
    const remove = (html, opened) => editorLook(opened, (property, value) => DARK[property] === value).remove(html);
    const YELLOW = '<div style="background-color: yellow; color: black;">';
    const GREY = '<blockquote style="background: #eee">';

    it("removes both on the background of the theme", () => {
        expect(remove(`<div>a<span ${LOOK}>b</span></div>`, "<div>a</div><div>b</div>")).toBe("<div>ab</div>");
    });

    it("removes both in a block that has a color and a background", () => {
        expect(remove(`${YELLOW}a<span ${LOOK}>b</span></div>`, `${YELLOW}a</div><div>b</div>`)).toBe(`${YELLOW}ab</div>`);
    });

    it("removes both in a block with a background whose color comes from further out", () => {
        const opened = `<div style="color: black;">${GREY}a</blockquote></div>`;
        expect(remove(opened.replace("a<", `a<span ${LOOK}>b</span><`), opened)).toBe(opened.replace("a<", "ab<"));
    });

    it("keeps both in a block that has only a background", () => {
        const html = `${GREY}a<span ${LOOK}>b</span></blockquote>`;
        expect(remove(html, `${GREY}a</blockquote><div>b</div>`)).toBe(html);
    });

    it("keeps both also when they are on two elements", () => {
        const html = `${GREY}a<font color="#ffffff"><span style="background-color: rgb(0, 0, 0);">b</span></font></blockquote>`;
        expect(remove(html, `${GREY}a</blockquote><div>b</div>`)).toBe(html);
    });

    it("keeps the background under a color of the note itself in a block with another background", () => {
        const html = `${YELLOW}a<span style="color: red; background-color: rgb(0, 0, 0);">b</span></div>`;
        expect(remove(html, `${YELLOW}a</div><div style="color: red;">b</div>`)).toBe(html);
    });

    it("removes the other declarations also where it keeps these two", () => {
        const look = editorLook(`${GREY}a</blockquote>`, (property, value) => DARK[property] === value || property === "font-size");
        expect(look.remove(`${GREY}a<span style="background-color: rgb(0, 0, 0); color: rgb(255, 255, 255); font-size: 1px;">b</span></blockquote>`))
            .toBe(`${GREY}a<span ${LOOK}>b</span></blockquote>`);
    });

    it("removes a background alone, which would stay under the color of the other theme", () => {
        expect(remove(`${GREY}a<b style="background-color: rgb(0, 0, 0);">b</b></blockquote>`, `${GREY}a</blockquote>`))
            .toBe(`${GREY}a<b>b</b></blockquote>`);
    });

    // The browser writes the background of the block that the text came from as it computes it.
    it.each(["#eee", "lightgrey"])("removes only the color from text with a background of the note: %s", background => {
        const computed = {"#eee": "rgb(238, 238, 238)", lightgrey: "rgb(211, 211, 211)"}[background];
        expect(remove(`<div>a<span style="background-color: ${computed}; color: rgb(255, 255, 255);">b</span></div>`,
            `<div>a</div><blockquote style="background: ${background}">b</blockquote>`))
            .toBe(`<div>a<span style="background-color: ${computed};">b</span></div>`);
    });

    it("keeps both when the background is neither the theme's nor the note's", () => {
        const html = '<div>a<span style="background-color: rgb(1, 2, 3); color: rgb(255, 255, 255);">b</span></div>';
        expect(remove(html, "<div>a</div>")).toBe(html);
    });

    it("keeps both when the note's own background is also the theme's", () => {
        const opened = '<span style="background-color: rgb(0, 0, 0);">a</span>';
        const html = `${opened}<span ${LOOK}>b</span>`;
        expect(remove(html, opened)).toBe(html);
    });
});

// A word that is deleted and typed again gets its look back in the form that the browser computes, so a color that the
// note names comes back as numbers: `<font color="#000000">` around the background for `color: black`.
describe("editorLook with a color that the note names", () => {
    const THEMES = {
        light: {color: "rgb(0, 0, 0)", "background-color": "rgb(255, 255, 255)"},
        dark: {color: "rgb(255, 255, 255)", "background-color": "rgb(0, 0, 0)"},
    };
    const look = (theme, opened) => editorLook(opened, (property, value) => THEMES[theme][property] === value);
    const note = (color, background) => `<div>aaa <span style="background-color: ${background}; color: ${color};">bbb</span> ccc</div>`;

    it.each([
        ["light", "black", "yellow", "#000000", "rgb(255, 255, 0)"],
        ["dark", "white", "navy", "#ffffff", "rgb(0, 0, 128)"],
    ])("keeps it on text typed with its background, %s theme: %s on %s", (theme, color, background, font, computed) => {
        const span = `<span style="background-color: ${computed};">zz</span>`;
        for (const typed of [`<font color="${font}">${span}</font>`,
            `<span style="background-color: ${computed};"><font color="${font}">zz</font></span>`]) {
            const html = `<div>aaa ${typed} ccc</div>`;
            expect(look(theme, note(color, background)).remove(html)).toBe(html);
        }
    });

    // What a join writes: the look of the theme, which must not be saved because the note names the same color.
    it("still removes the look of the theme from other text", () => {
        const added = 'style="color: rgb(0, 0, 0); background-color: rgb(255, 255, 255);"';
        expect(look("light", note("black", "yellow")).remove(`<div>aaa<span ${added}>ddd</span></div>`))
            .toBe("<div>aaaddd</div>");
    });

    // A join into a note with such a highlight would otherwise leave it on the moved text.
    it("removes it with a background that is the theme's too", () => {
        const added = 'style="color: rgb(0, 0, 0); background-color: rgb(255, 255, 255);"';
        expect(look("light", note("black", "white")).remove(`<div>aaa<span ${added}>ddd</span></div>`))
            .toBe("<div>aaaddd</div>");
    });

    it("keeps it on a word in a block that the note had highlighted", () => {
        const note = '<div style="background-color: yellow;"><span style="color: black;">bbb</span> ccc</div>';
        const typed = '<div style="background-color: yellow;"><font color="#000000">zz</font> ccc</div>';
        expect(look("light", note).remove(typed)).toBe(typed);
    });

    // A transparent background hides nothing, so the color would not be readable in the other theme.
    it("removes it with a transparent background", () => {
        const span = '<span style="color: black; background-color: transparent;">bbb</span>';
        expect(look("light", `<div>aaa ${span}</div>`).remove('<div>aaa <font color="#000000">zz</font></div>'))
            .toBe("<div>aaa zz</div>");
        const added = 'style="color: rgb(0, 0, 0); background-color: transparent;"';
        expect(look("light", `<div>aaa ${span}</div>`).remove(`<div>aaa ${span}<span ${added}>ddd</span></div>`))
            .toBe(`<div>aaa ${span}<span style="background-color: transparent;">ddd</span></div>`);
    });
});

describe("looksLike", () => {
    afterEach(() => vi.restoreAllMocks());

    // A browser computes nothing for an element that is not in the page; jsdom does, so it is stood in for.
    it("says no when the editor is not in the page, where there is nothing to compare with", () => {
        vi.spyOn(window, "getComputedStyle").mockReturnValue({getPropertyValue: () => ""});
        const content = document.createElement("div").appendChild(document.createElement("div"));
        expect(looksLike(content, "color", "red")).toBe(false);
        expect(looksLike(content, "background-color", "red")).toBe(false);
    });
});
