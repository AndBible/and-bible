import {mount} from "@vue/test-utils";
import {defineComponent, h} from "vue";
import {afterEach, describe, expect, it} from "vitest";
import {useMemorization} from "@/composables/memorization";
import {emit} from "@/eventbus";

const gen1 = [4, 5, 6], gen2 = [36, 37];
let wrapper;
let memorization;

function openPage() {
    wrapper = mount(defineComponent({
        setup() {
            memorization = useMemorization({showMemorizationIndicators: true});
            return () => h("div");
        },
    }));
}

/** What native sends for a navigation; the new document merges its own data when it is set up. */
function navigate(memorized, targets) {
    emit("clear_document");
    memorization.mergeData(memorized, targets);
}

describe("memorization marks across navigation (#4356)", () => {
    afterEach(() => wrapper.unmount());

    it("does not bring back marks that a sync removed while another chapter was shown", () => {
        openPage();
        navigate(gen1, gen1);
        navigate(gen2, gen2);
        // The sync reports the removal for the shown chapter's verses only.
        emit("update_memorization_data", {addedMemorized: gen2, removedMemorized: [], addedTargets: gen2, removedTargets: []});
        navigate([], []);
        expect([...memorization.memorized]).toEqual([]);
        expect([...memorization.targets]).toEqual([]);
    });

    it("keeps the marks of chapters that infinite scroll added", () => {
        openPage();
        navigate(gen1, []);
        memorization.mergeData(gen2, gen2);
        expect([...memorization.memorized]).toEqual([...gen1, ...gen2]);
        expect([...memorization.targets]).toEqual(gen2);
    });
});
