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

// An AI edit can change the content type of a note (#4422): the page must show the new text in the new type.

import {afterEach, beforeEach, describe, expect, it, vi} from "vitest";
import {nextTick, ref} from "vue";
import {mount, shallowMount} from "@vue/test-utils";
import EditableText from "@/components/EditableText.vue";
import HtmlEditor from "@/components/HtmlEditor.vue";
import {
    androidKey, appSettingsKey, calculatedConfigKey, configKey, customFeaturesKey, exportModeKey, keyboardKey, modalKey, stringsKey
} from "@/types/constants";

describe("a note whose content type changes from outside", () => {
    let wrapper;

    afterEach(() => wrapper.unmount());

    async function typeInHtmlEditor(text) {
        wrapper = shallowMount(EditableText, {
            props: {text: "old", contentType: "HTML", editDirectly: true},
            global: {provide: {
                [appSettingsKey]: {notesContentType: "HTML"},
                [configKey]: {},
                [calculatedConfigKey]: {},
                [exportModeKey]: ref(false),
                [stringsKey]: new Proxy({}, {get: (_, key) => String(key)}),
            }},
        });
        await nextTick();
        const editor = wrapper.findComponent(HtmlEditor);
        editor.vm.$emit("save", text);
        await wrapper.setProps({text, contentType: "HTML"}); // native tells what it stored
        return editor;
    }

    it("shows the new text in the new type", async () => {
        (await typeInHtmlEditor("typed")).vm.$emit("close");
        await wrapper.setProps({text: "**bold**", contentType: "MARKDOWN"});
        expect(wrapper.find("strong").text()).toBe("bold");
    });

    it("shows the same text in the new type", async () => {
        const editor = await typeInHtmlEditor("**bold**");
        editor.vm.$emit("save", "**bold**");
        editor.vm.$emit("close");
        await nextTick();
        expect(wrapper.find("strong").exists()).toBe(false);
        await wrapper.setProps({contentType: "MARKDOWN"});
        expect(wrapper.find("strong").text()).toBe("bold");
    });

    it("shows HTML with its formatting, and without what could run a script", async () => {
        const html = `<div>See <a href="osis://?osis=John.3.16&amp;v11n=KJV">John 3:16</a> <u>now</u> ` +
            `<span style="background-color: rgb(255, 255, 0);">seen</span></div>`;
        (await typeInHtmlEditor(html + `<img alt="a>b" src="x" onerror="x()">`)).vm.$emit("close");
        await nextTick();
        const shown = wrapper.find(".notes-display").html();
        expect(shown).not.toContain("onerror");
        expect(wrapper.find("a").attributes("href")).toBe("osis://?osis=John.3.16&v11n=KJV");
        expect(wrapper.find("u").text()).toBe("now");
        expect(wrapper.find("span").attributes("style")).toContain("background-color");
    });

    it("keeps the links with the schemes of the app in HTML", async () => {
        const links = [
            "sword://KJV/John.3.16", "osis://?osis=John.3.16", "my-notes://?ordinal=1", "journal://?id=1", "ab-w://?strong=H1",
            "ab-find-all://?type=hebrew&name=H1", "strongs:G26", "morphology:robinson:V-AAI-3S", "multi://?osis=Gen.1.1",
            "epub-ref://?toKey=a", "download://?initials=KJV", "ab-error://?id=1", "bible:John.3.16", "https://andbible.org",
        ];
        (await typeInHtmlEditor(links.map(link => `<a href="${link}">x</a>`).join(" ") + `<a href="javascript:x()">x</a>`)).vm.$emit("close");
        await nextTick();
        expect(wrapper.findAll("a").map(a => a.attributes("href"))).toEqual([...links, undefined]);
    });

    it("keeps the type of a typed text that native has not told back yet", async () => {
        const editor = await typeInHtmlEditor("<b>a</b>");
        editor.vm.$emit("save", "<b>ab</b>");
        editor.vm.$emit("close");
        await wrapper.setProps({contentType: "MARKDOWN"});
        expect(wrapper.find(".notes-display").classes()).not.toContain("markdown-notes");
        expect(wrapper.find("b").text()).toBe("ab");
    });
});

// The text of the editor is live, so a script in a text of an AI model could run there (#4422).
describe("the HTML editor", () => {
    let wrapper;

    beforeEach(() => {
        // jsdom has none of these.
        document.execCommand = vi.fn();
        document.queryCommandState = vi.fn();
        document.queryCommandValue = vi.fn();
    });

    afterEach(() => {
        wrapper.unmount();
        delete document.execCommand;
        delete document.queryCommandState;
        delete document.queryCommandValue;
    });

    function open(text, contentType) {
        wrapper = mount(EditableText, {
            props: {text, contentType, editDirectly: true},
            global: {
                provide: {
                    [appSettingsKey]: {}, [androidKey]: {}, [configKey]: {}, [calculatedConfigKey]: {}, [exportModeKey]: ref(false),
                    [stringsKey]: {}, [modalKey]: {register() {}}, [keyboardKey]: {editorMode: ref(0)},
                    [customFeaturesKey]: {parse() {}, features: new Set()},
                },
                stubs: {FontAwesomeIcon: true, InputText: true},
            },
        });
        return wrapper.find(".pell-content").element;
    }

    const close = () => wrapper.find(".pell-button.end").trigger("click");
    const active = `<p>a <a href="sword://KJV/John.3.16">b</a></p><img src="x" onerror="x()">`;

    it("has nothing that could run a script", () => {
        const content = open(active, "HTML");
        expect(content.querySelector("img").hasAttribute("onerror")).toBe(false);
        expect(content.querySelector("a").getAttribute("href")).toBe("sword://KJV/John.3.16");
    });

    it("does not save a note that is only opened", async () => {
        open(active, "HTML");
        await close();
        expect(wrapper.emitted("save")).toBeUndefined();
        expect(wrapper.emitted("closed").at(-1)).toEqual([active]);
    });

    it("keeps the elements of an OSIS page", async () => {
        const osis = `<title type="main">t</title><p>a <hi type="bold">b</hi> <reference osisref="John.3.16">c</reference> ` +
            `<w lemma="strong:G26" morph="robinson:N-NSF">d</w></p>`;
        const content = open(osis + `<img onerror="x()">`, "OSIS");
        expect(content.querySelector("img").hasAttribute("onerror")).toBe(false);
        content.querySelector("img").remove();
        content.append("d");
        content.dispatchEvent(new Event("input"));
        await close();
        expect(wrapper.emitted("save")[0][0]).toBe(osis + "d");
    });
});
