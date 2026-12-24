import {describe, expect, it, vi} from "vitest";
import {mount} from "@vue/test-utils";
import {defineComponent, h} from "vue";
import {useReadingProgressSettings} from "@/composables/reading-progress-settings";
import {emit} from "@/eventbus";

// The listener is registered in onMounted, so the composable must run inside a mounted component.
function setup(initial) {
    let settings;
    const Host = defineComponent({
        setup() {
            settings = useReadingProgressSettings(initial, {setReadingProgressSettings: () => {}}).settings;
            return () => h("div");
        },
    });
    const wrapper = mount(Host);
    return {settings, wrapper};
}

describe("useReadingProgressSettings update listener", () => {
    it("applies a full bundle that turns a field back to its default", () => {
        const {settings, wrapper} = setup({memorizeIncludeReference: false});
        expect(settings.memorizeIncludeReference).toBe(false);

        emit("update_reading_progress_settings", {
            autoMarkMemorized: true,
            memorizeTypeFullWords: false,
            memorizeWordVisibility: "light",
            memorizeErrorHeatmap: true,
            memorizeScrambleHideUsed: false,
            memorizeIncludeReference: true,
        });

        expect(settings.memorizeIncludeReference).toBe(true);
        wrapper.unmount();
    });

    it("an empty update leaves old values (why Android must send the full bundle)", () => {
        const {settings, wrapper} = setup({memorizeIncludeReference: false});
        emit("update_reading_progress_settings", {});
        expect(settings.memorizeIncludeReference).toBe(false);
        wrapper.unmount();
    });
});

describe("useReadingProgressSettings.updateSettings", () => {
    /** The page can lag behind a sync, so a value nobody changed here must not travel with the change (#4356). */
    it("sends only the changed field", () => {
        const send = vi.fn();
        let api;
        const wrapper = mount(defineComponent({
            setup() {
                api = useReadingProgressSettings({memorizeWordVisibility: "dim"}, {setReadingProgressSettings: send});
                return () => h("div");
            },
        }));
        api.updateSettings({memorizeTypeFullWords: true});
        expect(send.mock.calls).toEqual([[{memorizeTypeFullWords: true}]]);
        expect(api.settings.memorizeTypeFullWords).toBe(true);
        expect(api.settings.memorizeWordVisibility).toBe("dim");
        wrapper.unmount();
    });
});
