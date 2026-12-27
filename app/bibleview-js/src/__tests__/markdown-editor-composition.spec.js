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

// #4399: the text of the Markdown editor follows the field also while the keyboard composes a word, so everything that
// hangs on that text (undo, redo, list continuation, the height of the field) has to work in the middle of a word too.
import {afterEach, beforeEach, describe, expect, it, vi} from "vitest";
import {flushPromises, mount} from "@vue/test-utils";
import {reactive, ref} from "vue";
import MarkdownEditor from "@/components/MarkdownEditor.vue";
import {androidKey, appSettingsKey, configKey, customFeaturesKey, keyboardKey, modalKey, stringsKey} from "@/types/constants";

let wrapper;
let field;
/** What the editor itself wrote to the field. A write in the middle of a word ends the word in the browser. */
let written;

beforeEach(async () => {
    vi.useFakeTimers();
    wrapper = mount(MarkdownEditor, {
        attachTo: document.body,
        props: {text: "old"},
        global: {
            provide: {
                [appSettingsKey]: reactive({bottomOffset: 0, disableAnimations: true, llmConfigured: false}),
                [configKey]: {},
                [androidKey]: {},
                [stringsKey]: new Proxy({}, {get: (_, key) => String(key)}),
                [keyboardKey]: {editorMode: ref(0)},
                [customFeaturesKey]: {parse: vi.fn(), features: new Set()},
                [modalKey]: {register() {}},
            },
            stubs: {FontAwesomeIcon: true, InputText: true},
        },
    });
    field = wrapper.find("textarea").element;
    written = [];
    const {get, set} = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, "value");
    Object.defineProperty(field, "value", {
        configurable: true,
        get() { return get.call(this); },
        set(text) { written.push(text); set.call(this, text); },
    });
    field.typed = text => set.call(field, text);
    await flushPromises();
});

afterEach(() => {
    wrapper.unmount();
    vi.useRealTimers();
});

const fire = event => field.dispatchEvent(event);
const startWord = () => fire(new CompositionEvent("compositionstart", {bubbles: true}));
const endWord = () => fire(new CompositionEvent("compositionend", {bubbles: true}));

/** The keyboard makes the field [text], with the caret at the end. */
async function keyboard(text) {
    field.typed(text);
    field.setSelectionRange(text.length, text.length);
    fire(new InputEvent("input", {bubbles: true, isComposing: true}));
    await flushPromises();
}

async function key(key, init = {}) {
    const event = new KeyboardEvent("keydown", {key, bubbles: true, cancelable: true, ...init});
    fire(event);
    await flushPromises();
    return event;
}

describe("while the keyboard composes a word, the Markdown editor", () => {
    it("never writes to the field, also when it renders again", async () => {
        startWord();
        await keyboard("old w");
        await keyboard("old wo");
        expect(wrapper.find(".saved-notice").exists()).toBe(false);
        await vi.advanceTimersByTimeAsync(2100);
        expect(wrapper.emitted("save")).toEqual([["old wo"]]);
        expect(wrapper.find(".saved-notice").exists()).toBe(true);
        await wrapper.setProps({text: "old wo"});
        await keyboard("old wor");
        endWord();
        await flushPromises();
        expect(written).toEqual([]);
        expect(field.value).toBe("old wor");
    });

    it("fits the height of the field to the text", async () => {
        vi.spyOn(field, "scrollHeight", "get").mockReturnValue(77);
        startWord();
        await keyboard("old and long");
        expect(field.style.height).toBe("77px");
    });

    it("undoes and redoes what is typed of the word", async () => {
        startWord();
        await keyboard("old wor");
        await key("z", {ctrlKey: true});
        expect(field.value).toBe("old");
        endWord();
        await flushPromises();
        expect(field.value).toBe("old");
        await key("y", {ctrlKey: true});
        expect(field.value).toBe("old wor");
        expect(field.selectionStart).toBe(7);
    });

    it("undoes a word in one step after it ended", async () => {
        startWord();
        await keyboard("old w");
        await keyboard("old word");
        endWord();
        await vi.advanceTimersByTimeAsync(900);
        await key("z", {ctrlKey: true});
        expect(field.value).toBe("old");
        await key("z", {ctrlKey: true});
        expect(field.value).toBe("old");
    });

    it("keeps the word and the markup when a toolbar button is used", async () => {
        startWord();
        await keyboard("old wor");
        await wrapper.findAll(".pell-button")[3].trigger("click"); // unordered list
        expect(field.value).toBe("- old wor");
        endWord();
        await flushPromises();
        expect(field.value).toBe("- old wor");
        wrapper.unmount();
        expect(wrapper.emitted("save").at(-1)).toEqual(["- old wor"]);
    });

    it("leaves the Enter that accepts the word to the keyboard", async () => {
        startWord();
        await keyboard("- wor");
        expect((await key("Enter", {isComposing: true})).defaultPrevented).toBe(false);
        expect(field.value).toBe("- wor");
        endWord();
        expect((await key("Enter")).defaultPrevented).toBe(true);
        expect(field.value).toBe("- wor\n- ");
    });

    it("leaves the Enter that accepts the word to the keyboard in WebKit, where the word ends before the key", async () => {
        startWord();
        await keyboard("- wor");
        endWord();
        expect((await key("Enter", {keyCode: 229})).defaultPrevented).toBe(false);
        expect(field.value).toBe("- wor");
    });
});
