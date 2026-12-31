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

// A save must carry the text the editor started from (#4383, #4384): without it native replaces a synced text that
// was never shown. It also carries the content type of the editor (#4400). These specs go from the rows through the real useAndroid to the native methods.

import {afterEach, beforeEach, describe, expect, it, vi} from "vitest";
import {shallowMount} from "@vue/test-utils";
import {ref} from "vue";
import EditableText from "@/components/EditableText.vue";
import MyNoteRow from "@/components/MyNoteRow.vue";
import StudyPadRow from "@/components/StudyPadRow.vue";
import {useAndroid} from "@/composables/android";
import {useConfig} from "@/composables/config";
import {androidKey, appSettingsKey, calculatedConfigKey, configKey, stringsKey} from "@/types/constants";

const bookmark = (type) => ({
    id: "b1", type, labels: [], notes: "shown", hasNote: true, notesContentType: "MARKDOWN",
    ordinalRange: [1, 1], bookInitials: "KJV", osisRef: "Gen.1.1", v11n: "KJV", wholeVerse: true,
});

describe("saving a note or StudyPad text", () => {
    let oldAndroid, native, android, config, wrapper;

    beforeEach(() => {
        oldAndroid = window.android;
        native = {saveBookmarkNote: vi.fn(), saveGenericBookmarkNote: vi.fn(), updateStudyPadTextEntryText: vi.fn()};
        window.android = native;
        window.bibleView = {};
        window.bibleViewDebug = {};
        ({config} = useConfig(ref("bible")));
        android = useAndroid({bookmarks: ref([])}, config);
    });

    afterEach(() => {
        wrapper.unmount();
        window.android = oldAndroid;
    });

    function save(component, props) {
        wrapper = shallowMount(component, {props, global: {provide: {
            [androidKey]: android,
            [configKey]: config,
            [appSettingsKey]: {},
            [calculatedConfigKey]: {},
            [stringsKey]: new Proxy({}, {get: (_, key) => String(key)}),
        }}});
        wrapper.findComponent(EditableText).vm.$emit("save", "typed", "shown", "MARKDOWN");
    }

    const studyPadRow = (journalEntry) => [StudyPadRow, {journalEntry, label: {id: "pad", name: "Pad"}}];

    it.each([
        ["My Notes, Bible note", MyNoteRow, {bookmark: bookmark("bookmark")}, "saveBookmarkNote"],
        ["StudyPad, Bible note", ...studyPadRow(bookmark("bookmark")), "saveBookmarkNote"],
        ["StudyPad, generic note", ...studyPadRow(bookmark("generic-bookmark")), "saveGenericBookmarkNote"],
        ["StudyPad, text entry", ...studyPadRow({id: "b1", type: "journal", text: "shown"}), "updateStudyPadTextEntryText"],
    ])("sends the text the editor started from, and its content type: %s", (_, component, props, method) => {
        save(component, props);
        expect(native[method].mock.calls).toEqual([["b1", "typed", "shown", "MARKDOWN"]]);
    });
});
