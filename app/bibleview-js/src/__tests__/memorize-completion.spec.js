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
import {nextTick} from "vue";
import {afterEach, beforeEach, describe, expect, it, vi} from "vitest";
import draggable from "vuedraggable";
import MemorizeDocument from "@/components/documents/MemorizeDocument.vue";
import WordOrder from "@/components/memorize/WordOrder.vue";
import WordScramble from "@/components/memorize/WordScramble.vue";
import WordType from "@/components/memorize/WordType.vue";
import {MemorizeStateModeEnum} from "@/types/documents";
import {memorizationKey} from "@/types/constants";
import {emit} from "@/eventbus";

const android = vi.hoisted(() => ({
    saveState: vi.fn(),
    markAsMemorized: vi.fn(),
    setReadingProgressSettings: vi.fn(),
}));

globalThis.ResizeObserver = class {
    observe() {}
    disconnect() {}
};

vi.mock("@/composables", () => ({useCommon: () => ({
    android,
    // The tabs need labels, or TabContainer drops them with their exercises.
    strings: {wordBlur: "Blur", wordScramble: "Scramble", wordType: "Type", wordOrder: "Order"},
    appSettings: {disableAnimations: true},
})}));

const settings = {
    autoMarkMemorized: true,
    memorizeTypeFullWords: false,
    memorizeWordVisibility: "light",
    memorizeErrorHeatmap: true,
    memorizeScrambleHideUsed: false,
    memorizeIncludeReference: false,
};

const word = (text, index, used) => ({
    word: text, originalIndices: [index], remainingUses: used ? 0 : 1, used, incorrect: false,
});

/** Saved state of each mode, for the verse "For God", finished or not yet started. */
const saved = {
    scramble: finished => ({scrambleConfig: {
        currentWordIndex: finished ? 2 : 0, scrambledWords: [word("God", 1, finished), word("For", 0, finished)],
    }}),
    type: finished => ({typeConfig: {currentWordIndex: finished ? 2 : 0, errorCounts: {}}}),
    order: finished => ({orderConfig: {currentOrder: finished ? [0, 1] : [1, 0]}}),
};

let wrapper;

async function open(mode, modeConfig, readingProgressSettings = settings) {
    wrapper = mount(MemorizeDocument, {
        props: {document: {
            id: "doc1", type: "memorize", title: "Ref", texts: [{key: "v1", text: "For God"}],
            bookInitials: "KJV", startOrdinal: 10, endOrdinal: 10, readingProgressSettings,
            state: {memorize: {mode, modeConfig}},
        }},
        global: {
            provide: {[memorizationKey]: {memorized: new Set(), targets: new Set(), mergeData: vi.fn()}},
            stubs: {WordBlur: true},
        },
    });
    await nextTick();
    await nextTick();
}

/** The user finishes the exercise of each mode, starting from its beginning. */
const solve = {
    scramble: async () => {
        for (const text of ["For", "God"]) {
            await wrapper.findComponent(WordScramble).findAll(".memorize-button")
                .find(button => button.text() === text).trigger("click");
        }
    },
    type: async () => {
        const input = wrapper.findComponent(WordType).find(".type-hidden-input");
        await input.setValue("F");
        await input.setValue("G");
    },
    order: async () => {
        const tiles = wrapper.findComponent(WordOrder).findComponent(draggable);
        const solved = [...tiles.props("modelValue")].sort((a, b) => a.origIdx - b.origIdx);
        tiles.vm.$emit("update:modelValue", solved);
        tiles.vm.$emit("end");
        await nextTick();
    },
};

const components = {scramble: WordScramble, type: WordType, order: WordOrder};

async function restart(mode) {
    const buttons = wrapper.findComponent(components[mode]).findAll(".icon-button");
    // Scramble and Order have the peek button before the restart button.
    await buttons[mode === "type" ? 0 : 1].trigger("click");
}

beforeEach(() => vi.clearAllMocks());
afterEach(() => wrapper.unmount());

// #4360: only the user's own action may report a completion. A mark made otherwise undoes the user's removal of it.
describe.each([
    ["scramble", MemorizeStateModeEnum.SCRAMBLE],
    ["type", MemorizeStateModeEnum.TYPE],
    ["order", MemorizeStateModeEnum.ORDER],
])("%s completion", (name, mode) => {
    it("does not mark when a finished exercise is reopened", async () => {
        await open(mode, saved[name](true));
        expect(android.markAsMemorized).not.toHaveBeenCalled();
    });

    it("marks once when the user finishes it", async () => {
        await open(mode, saved[name](false));
        await solve[name]();
        expect(android.markAsMemorized.mock.calls).toEqual([["KJV", 10, 10]]);
    });

    it("marks once more when a reopened exercise is restarted and finished again", async () => {
        await open(mode, saved[name](true));
        await restart(name);
        expect(android.markAsMemorized).not.toHaveBeenCalled();
        await solve[name]();
        expect(android.markAsMemorized).toHaveBeenCalledTimes(1);
    });
});

describe("synced settings", () => {
    it("does not mark when dropping the reference leaves the typed text complete", async () => {
        const withReference = {...settings, memorizeIncludeReference: true};
        await open(MemorizeStateModeEnum.TYPE, saved.type(true), withReference);
        emit("update_reading_progress_settings", settings);
        await nextTick();
        await nextTick();
        expect(wrapper.findComponent(WordType).find(".type-text").classes()).toContain("completed");
        expect(android.markAsMemorized).not.toHaveBeenCalled();
    });
});
