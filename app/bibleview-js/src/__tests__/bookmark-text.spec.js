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
import {mount} from "@vue/test-utils";
import {ref} from "vue";
import BookmarkText from "@/components/BookmarkText.vue";
import {useConfig} from "@/composables/config";
import {useStrings} from "@/composables/strings";
import {useAndroid} from "@/composables/android";
import {androidKey, appSettingsKey, calculatedConfigKey, configKey, stringsKey} from "@/types/constants";

window.bibleViewDebug = {};
window.bibleView = {};

function mountText(bookmark) {
    const {config, appSettings, calculatedConfig} = useConfig(ref("bible"));
    return mount(BookmarkText, {
        props: {bookmark: {type: "generic-bookmark", osisFragment: null, ...bookmark}, expanded: true},
        global: {
            provide: {
                [configKey]: config,
                [appSettingsKey]: appSettings,
                [calculatedConfigKey]: calculatedConfig,
                [androidKey]: useAndroid({bookmarks: null}, config),
                [stringsKey]: useStrings(),
            },
            stubs: {AmbiguousSelection: true},
        },
    });
}

describe("text of a generic bookmark", () => {
    const text = 'Write <img src="x"> for <em>images</em>';

    it("is shown as text when the whole verse is bookmarked", () => {
        const wrapper = mountText({wholeVerse: true, text, highlightedText: ""});
        expect(wrapper.text()).toBe(text);
        expect(wrapper.find("img").exists()).toBe(false);
        expect(wrapper.find("em").exists()).toBe(false);
    });

    // highlightedText comes escaped from Kotlin, with our own <b> around the selection
    it("keeps the bold selection", () => {
        const wrapper = mountText({wholeVerse: false, text: "<i>", highlightedText: "a <b>&lt;i&gt;</b> c"});
        expect(wrapper.text()).toBe("a <i> c");
        expect(wrapper.get("b").text()).toBe("<i>");
    });
});
