import {mount} from "@vue/test-utils";
import {defineComponent, h, nextTick, provide} from "vue";
import {afterEach, describe, expect, it, vi} from "vitest";
import WordType from "@/components/memorize/WordType.vue";
import WordScramble from "@/components/memorize/WordScramble.vue";
import {useReadingProgressSettings} from "@/composables/reading-progress-settings";
import {readingProgressSettingsKey} from "@/types/constants";
import {emit} from "@/eventbus";

vi.mock("@/composables", () => ({useCommon: () => ({appSettings: {disableAnimations: true}, strings: {}})}));

const defaults = {
    autoMarkMemorized: true,
    memorizeTypeFullWords: false,
    memorizeWordVisibility: "light",
    memorizeErrorHeatmap: true,
    memorizeScrambleHideUsed: false,
    memorizeIncludeReference: true,
};
const other = {
    autoMarkMemorized: false,
    memorizeTypeFullWords: true,
    memorizeWordVisibility: "hidden",
    memorizeErrorHeatmap: false,
    memorizeScrambleHideUsed: true,
    memorizeIncludeReference: false,
};

let wrapper;
afterEach(() => wrapper.unmount());

/** Mounts [component] on the real settings composable; returns what the page sends to native. */
async function open(component, {initial = defaults, modeConfig} = {}) {
    const sent = vi.fn();
    wrapper = mount(defineComponent({
        setup() {
            provide(readingProgressSettingsKey, useReadingProgressSettings(initial, {setReadingProgressSettings: sent}));
            return () => h(component, {textItems: [{key: "v1", text: "For God so loved"}], modeConfig});
        },
    }));
    await nextTick();
    await nextTick();
    return sent;
}

async function synced(settings) {
    emit("update_reading_progress_settings", settings);
    await nextTick();
    await nextTick();
}

// #4356: only the user's own change may be sent; anything else would be logged as an edit of this device and overwrite
// what the other device changed.
describe.each([["WordType", WordType], ["WordScramble", WordScramble]])("%s settings echo", (_, component) => {
    it("sends nothing when native reports changed settings", async () => {
        const sent = await open(component);
        await synced(other);
        await synced(defaults);
        expect(sent).not.toHaveBeenCalled();
    });

    it("sends nothing when it opens with settings that are not the defaults", async () => {
        expect(await open(component, {initial: other})).not.toHaveBeenCalled();
    });
});

describe("WordType settings", () => {
    const saved = {typeConfig: {
        currentWordIndex: 0, typeEverything: true, wordVisibility: "hidden", errorHeatmap: false, errorCounts: {},
    }};

    it("shows the current settings, not the document's older saved ones, and sends nothing when it is reopened", async () => {
        const sent = await open(WordType, {modeConfig: saved});
        await wrapper.find(".settings-trigger").trigger("click");
        const shown = () => [
            ...wrapper.findAll('input[type="checkbox"]'), ...wrapper.findAll('input[type="radio"]'),
        ].map(input => input.element.checked);
        expect(shown()).toEqual([false, true, true, false, false]);
        expect(sent).not.toHaveBeenCalled();

        // Changing one setting leaves the others as they were shown.
        await wrapper.findAll('input[type="checkbox"]')[1].setValue(false);
        await nextTick();
        expect(shown()).toEqual([false, false, true, false, false]);
        expect(sent.mock.calls).toEqual([[{memorizeErrorHeatmap: false}]]);
    });

    it("shows the synced settings and sends each user change once", async () => {
        const sent = await open(WordType);
        await synced(other);
        await wrapper.find(".settings-trigger").trigger("click");
        const [fullWords, heatmap] = wrapper.findAll('input[type="checkbox"]');
        expect(fullWords.element.checked).toBe(true);
        expect(heatmap.element.checked).toBe(false);

        await fullWords.setValue(false);
        await heatmap.setValue(true);
        await wrapper.findAll('input[type="radio"]')[1].setValue();
        await nextTick();
        expect(sent.mock.calls).toEqual([
            [{memorizeTypeFullWords: false}], [{memorizeErrorHeatmap: true}], [{memorizeWordVisibility: "dim"}],
        ]);
    });
});

describe("WordScramble settings", () => {
    it("sends the user's change once", async () => {
        const sent = await open(WordScramble);
        await synced(other);
        await wrapper.find(".settings-trigger").trigger("click");
        await wrapper.find(".settings-item").trigger("click");
        await nextTick();
        expect(sent.mock.calls).toEqual([[{memorizeScrambleHideUsed: false}]]);
    });
});
