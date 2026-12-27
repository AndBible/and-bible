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


// #4399: Android can stop the renderer of a hidden WebView at any time, and what the note editor has not sent to
// native by then is lost.
import {afterEach, beforeEach, describe, expect, it, vi} from "vitest";
import {flushPromises, mount} from "@vue/test-utils";
import {nextTick, reactive, ref} from "vue";
import MarkdownEditor from "@/components/MarkdownEditor.vue";
import HtmlEditor from "@/components/HtmlEditor.vue";
import {useNoteSave} from "@/composables/note-save";
import {androidKey, appSettingsKey, configKey, customFeaturesKey, keyboardKey, modalKey, stringsKey} from "@/types/constants";

let wrappers;
let visibility;

beforeEach(() => {
    vi.useFakeTimers();
    wrappers = [];
    visibility = "visible";
    vi.spyOn(document, "visibilityState", "get").mockImplementation(() => visibility);
    // jsdom has no editing commands; pell calls them on init.
    document.execCommand = vi.fn();
    document.queryCommandState = vi.fn(() => false);
    document.queryCommandValue = vi.fn(() => "");
    document.body.innerHTML = '<div id="modals"></div>';
});

afterEach(() => {
    wrappers.forEach(wrapper => wrapper.unmount());
    document.body.innerHTML = "";
    delete document.execCommand;
    delete document.queryCommandState;
    delete document.queryCommandValue;
    vi.restoreAllMocks();
    vi.useRealTimers();
});

function open(editor, text = "old") {
    const wrapper = mount(editor, {
        attachTo: document.body,
        props: {text},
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
    wrappers.push(wrapper);
    return wrapper;
}

/** Makes [text] the whole text of the editor, as typing does. */
function type(wrapper, text) {
    const textarea = wrapper.find("textarea");
    const field = (textarea.exists() ? textarea : wrapper.find(".pell-content")).element;
    if (textarea.exists()) field.value = text;
    else field.innerHTML = text;
    field.dispatchEvent(new Event("input", {bubbles: true}));
}

function setVisibility(state) {
    visibility = state;
    document.dispatchEvent(new Event("visibilitychange"));
}

const saved = wrapper => (wrapper.emitted("save") ?? []).map(([text]) => text);

describe.each([
    ["MarkdownEditor", MarkdownEditor],
    ["HtmlEditor", HtmlEditor],
])("%s saves what was typed", (_, editor) => {
    it("at once when the page is hidden, and not again after the pause", async () => {
        const wrapper = open(editor);
        type(wrapper, "typed");
        await flushPromises();
        setVisibility("hidden");
        expect(saved(wrapper)).toEqual(["typed"]);
        await vi.advanceTimersByTimeAsync(20000);
        setVisibility("visible");
        await vi.advanceTimersByTimeAsync(20000);
        expect(saved(wrapper)).toEqual(["typed"]);
    });

    it("when the page is hidden in the same task as the last key", () => {
        const wrapper = open(editor);
        type(wrapper, "typed");
        setVisibility("hidden");
        expect(saved(wrapper)).toEqual(["typed"]);
    });

    it("when the page is unloaded without having been hidden", () => {
        const wrapper = open(editor);
        type(wrapper, "typed");
        window.dispatchEvent(new Event("pagehide"));
        expect(saved(wrapper)).toEqual(["typed"]);
    });

    it("not when the page becomes visible, only after the pause", async () => {
        const wrapper = open(editor);
        type(wrapper, "typed");
        setVisibility("visible");
        expect(saved(wrapper)).toEqual([]);
        await vi.advanceTimersByTimeAsync(2100);
        expect(saved(wrapper)).toEqual(["typed"]);
    });

    it("not when nothing changed", async () => {
        const wrapper = open(editor);
        setVisibility("hidden");
        window.dispatchEvent(new Event("pagehide"));
        await vi.advanceTimersByTimeAsync(20000);
        expect(saved(wrapper)).toEqual([]);
    });

    it("not when the text is again what it was", async () => {
        const wrapper = open(editor);
        type(wrapper, "older");
        await flushPromises();
        type(wrapper, "old");
        setVisibility("hidden");
        await vi.advanceTimersByTimeAsync(20000);
        expect(saved(wrapper)).toEqual([]);
    });

    it("with the newest text when typing goes on after the return", async () => {
        const wrapper = open(editor);
        type(wrapper, "one");
        await flushPromises();
        setVisibility("hidden");
        setVisibility("visible");
        type(wrapper, "one two");
        await vi.advanceTimersByTimeAsync(20000);
        expect(saved(wrapper)).toEqual(["one", "one two"]);
    });

    it("about every 10 seconds when the typing never pauses", async () => {
        const wrapper = open(editor);
        for (let second = 1; second <= 25; second++) {
            type(wrapper, `text ${second}`);
            await vi.advanceTimersByTimeAsync(1000);
        }
        expect(saved(wrapper)).toHaveLength(2);
        await vi.advanceTimersByTimeAsync(20000);
        expect(saved(wrapper)).toHaveLength(3);
        expect(saved(wrapper).at(-1)).toBe("text 25");
    });

    it("keeps the editor open with its focus and cursor", async () => {
        const wrapper = open(editor);
        type(wrapper, "typed");
        await flushPromises();
        const field = wrapper.find("textarea, .pell-content").element;
        const focused = document.activeElement;
        if (field.tagName === "TEXTAREA") field.setSelectionRange(2, 2);
        else getSelection().collapse(field.firstChild, 2);
        setVisibility("hidden");
        setVisibility("visible");
        await flushPromises();
        expect(wrapper.emitted("close")).toBeUndefined();
        expect(wrapper.find("textarea, .pell-content").element).toBe(field);
        expect(document.activeElement).toBe(focused);
        if (field.tagName === "TEXTAREA") expect(field.selectionStart).toBe(2);
        else expect([getSelection().anchorNode, getSelection().anchorOffset]).toEqual([field.firstChild, 2]);
    });

    it("no more after it is closed", async () => {
        const wrapper = open(editor);
        type(wrapper, "typed");
        await flushPromises();
        const removed = [vi.spyOn(document, "removeEventListener"), vi.spyOn(window, "removeEventListener")];
        wrapper.unmount();
        expect(removed.map(spy => spy.mock.calls.map(([event]) => event)))
            .toEqual([expect.arrayContaining(["visibilitychange"]), expect.arrayContaining(["pagehide"])]);
        expect(saved(wrapper)).toEqual(["typed"]);
        setVisibility("hidden");
        await vi.advanceTimersByTimeAsync(20000);
        expect(saved(wrapper)).toEqual(["typed"]);
    });
});

it("saves every open editor when the page is hidden", () => {
    const editors = [open(MarkdownEditor), open(HtmlEditor)];
    editors.forEach((wrapper, i) => type(wrapper, `typed ${i}`));
    setVisibility("hidden");
    expect(editors.map(saved)).toEqual([["typed 0"], ["typed 1"]]);
});

it("does not save a change that cleaning the text takes away", async () => {
    const text = ref("old");
    const emitSave = vi.fn();
    let note;
    wrappers.push(mount({setup() { note = useNoteSave(text, emitSave, t => t.replace("[look]", "")); return () => null; }}));
    text.value = "old[look]";
    await nextTick();
    expect(note.dirty.value).toBe(true);
    setVisibility("hidden");
    expect(note.dirty.value).toBe(false);
    expect(emitSave).not.toHaveBeenCalled();
    text.value = "new[look]";
    setVisibility("hidden");
    expect(emitSave.mock.calls).toEqual([["new"]]);
    expect(note.savedText()).toBe("new");
});
