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

import {afterEach, describe, expect, it} from "vitest";
import {nextTick, ref} from "vue";
import {shallowMount} from "@vue/test-utils";
import EditableText from "@/components/EditableText.vue";
import HtmlEditor from "@/components/HtmlEditor.vue";
import {appSettingsKey, calculatedConfigKey, configKey, exportModeKey, stringsKey} from "@/types/constants";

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

    it("keeps the type of a typed text that native has not told back yet", async () => {
        const editor = await typeInHtmlEditor("<b>a</b>");
        editor.vm.$emit("save", "<b>ab</b>");
        editor.vm.$emit("close");
        await wrapper.setProps({contentType: "MARKDOWN"});
        expect(wrapper.find(".notes-display").classes()).not.toContain("markdown-notes");
        expect(wrapper.find("b").text()).toBe("ab");
    });
});
