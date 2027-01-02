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

// The text cursor of a note opened for editing (#4461): what needs no layout. Scrolling to it and the tap itself are
// checked in tests/note-editor-caret.browser.mjs.

import {afterEach, beforeEach, describe, expect, it, vi} from "vitest";
import {flushPromises, mount} from "@vue/test-utils";
import {reactive, ref} from "vue";
import EditableText from "@/components/EditableText.vue";
import {noteCaretAt, placeNoteCaret} from "@/composables/note-caret";
import {androidKey, appSettingsKey, configKey, customFeaturesKey, exportModeKey, keyboardKey, modalKey,
    stringsKey} from "@/types/constants";

const NOTE = "<div>first line</div><div>second <b>bold</b> line</div>";

/** The engine's answer for the tapped place: [offset] in [node]. */
function tapsAt(node, offset) {
    document.caretPositionFromPoint = () => node && {offsetNode: node, offset};
}

function root(html = NOTE) {
    document.body.innerHTML = `<div id="root">${html}</div>`;
    return document.getElementById("root");
}

const cursor = () => {
    const {anchorNode, anchorOffset, isCollapsed} = window.getSelection();
    expect(isCollapsed).toBe(true);
    return [anchorNode, anchorOffset];
};

afterEach(() => {
    delete document.caretPositionFromPoint;
    window.getSelection().removeAllRanges();
    document.body.innerHTML = "";
});

describe("the tapped place of a note", () => {
    it("is the chain of child nodes down to the tapped one", () => {
        const text = root();
        tapsAt(text.querySelector("b").firstChild, 2);
        expect(noteCaretAt(text, 10, 20)).toEqual({path: [1, 1, 0], nodeName: "#text", offset: 2, y: 20});
    });

    it("is nothing when the tap is not in the note", () => {
        const text = root();
        tapsAt(document.body, 0);
        expect(noteCaretAt(text, 10, 20)).toBeNull();
        tapsAt(null);
        expect(noteCaretAt(text, 10, 20)).toBeNull();
    });
});

describe("the cursor of the opened editor", () => {
    const place = (content, caret) => placeNoteCaret(content, caret, 0, 0);

    it("goes to the tapped place of the same text", () => {
        const content = root();
        place(content, {path: [1, 1, 0], nodeName: "#text", offset: 2, y: 0});
        expect(cursor()).toEqual([content.querySelector("b").firstChild, 2]);
    });

    it("stays inside a text that is shorter than the tapped one", () => {
        const content = root();
        place(content, {path: [0, 0], nodeName: "#text", offset: 99, y: 0});
        expect(cursor()).toEqual([content.firstChild.firstChild, "first line".length]);
    });

    it.each([
        ["without a tapped place", null],
        ["when the editor has no such node", {path: [5, 0], nodeName: "#text", offset: 1, y: 0}],
        ["when the editor has another node there", {path: [1, 1, 0], nodeName: "IMG", offset: 0, y: 0}],
    ])("goes to the end of the last line %s", (name, caret) => {
        const content = root();
        place(content, caret);
        const last = content.lastChild.lastChild;
        expect(cursor()).toEqual([last, last.length]);
    });

    it.each([
        "<div>first</div><div>last</div>\n",
        "<div>first</div>\n<div>last</div> \n ",
        "<ul>\n<li>first</li>\n<li>last</li>\n</ul>\n",
        // Two whitespace nodes, where the sanitizer removed a comment.
        "<div>first</div><div>last</div>\n<!--x-->\n",
    ])("skips the whitespace after the last block of %j", html => {
        const content = root(html);
        // As the sanitizer does.
        [...content.childNodes].filter(n => n.nodeType === Node.COMMENT_NODE).forEach(n => n.remove());
        place(content, null);
        const [node, offset] = cursor();
        expect([node.textContent, offset]).toEqual(["last", 4]);
    });

    it.each(["<div>a</div><br>\n", "<div>a<br></div>\n"])("stays on its line after the <br> of %j", html => {
        const content = root(html);
        place(content, null);
        const [node, offset] = cursor();
        // Before the <br>, as without the whitespace.
        expect(node.childNodes[offset].nodeName).toBe("BR");
    });

    it.each(["one <b>two</b> ", "<div><i>two</i>&nbsp;</div>"])("keeps a space after inline text of %j", html => {
        const content = root(html);
        place(content, null);
        const [node, offset] = cursor();
        expect(node.textContent.slice(0, offset)).toMatch(/^\s$/);
    });

    it.each([["", 0], ["<div><br></div>", 0]])("goes into an empty note %j", (html, offset) => {
        const content = root(html);
        place(content, null);
        // Before the <br> of its line, not after it: that would be a line of its own.
        expect(cursor()).toEqual([content.firstChild ?? content, offset]);
    });
});

describe("a note tapped open for editing", () => {
    let wrapper;

    beforeEach(() => {
        // jsdom has no editing commands; pell calls them on init.
        document.execCommand = vi.fn();
        document.queryCommandState = vi.fn(() => false);
        document.queryCommandValue = vi.fn(() => "");
        document.body.innerHTML = '<div id="modals"></div>';
    });

    afterEach(() => {
        wrapper.unmount();
        delete document.execCommand;
        delete document.queryCommandState;
        delete document.queryCommandValue;
    });

    async function open(tapped) {
        wrapper = mount(EditableText, {
            attachTo: document.body,
            props: {text: NOTE, contentType: "HTML"},
            global: {
                provide: {
                    [appSettingsKey]: reactive({topOffset: 0, bottomOffset: 0, disableAnimations: true}),
                    [configKey]: {}, [androidKey]: {}, [exportModeKey]: ref(false),
                    [stringsKey]: new Proxy({}, {get: (_, key) => String(key)}),
                    [keyboardKey]: {editorMode: ref(0)}, [customFeaturesKey]: {parse: vi.fn(), features: new Set()},
                    [modalKey]: {register() {}},
                },
                stubs: {FontAwesomeIcon: true, InputText: true},
            },
        });
        const shown = wrapper.find(".notes-display");
        tapped(shown.element);
        await shown.trigger("click", {clientX: 10, clientY: 20});
        await flushPromises();
        return wrapper.find(".pell-content").element;
    }

    it("has the cursor where it was tapped", async () => {
        const content = await open(shown => tapsAt(shown.querySelector("b").firstChild, 2));
        expect(cursor()).toEqual([content.querySelector("b").firstChild, 2]);
    });

    it("has the cursor at the end when the tap was beside the text", async () => {
        const content = await open(() => tapsAt(null));
        const last = content.lastChild.lastChild;
        expect(cursor()).toEqual([last, last.length]);
    });
});
