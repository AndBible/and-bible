import {afterEach, describe, expect, it} from "vitest";
import {mount} from "@vue/test-utils";
import {nextTick, ref, watch} from "vue";
import {useConfig} from "@/composables/config";
import {emit} from "@/eventbus";

let wrapper;
afterEach(() => wrapper?.unmount());

function mountConfig() {
    window.bibleViewDebug = {};
    let result;
    wrapper = mount({setup() { result = useConfig(ref("bible")); }, template: "<div />"});
    return result;
}

async function setConfig(appSettings) {
    emit("set_config", {config: {}, appSettings, initial: true});
    await nextTick();
}

const absent = {available: false, types: [], features: []};
const installed = {available: true, types: ["person", "place"], features: ["locations"]};

describe("appSettings.knowledgeGraph", () => {
    it("is absent by default", () => {
        const {appSettings} = mountConfig();
        expect(appSettings.knowledgeGraph).toEqual(absent);
    });

    it("follows set_config, and a watcher sees the change", async () => {
        const {appSettings} = mountConfig();
        const seen = [];
        watch(() => appSettings.knowledgeGraph.available, value => seen.push(value));

        await setConfig({knowledgeGraph: installed});
        expect(appSettings.knowledgeGraph).toEqual(installed);

        await setConfig({knowledgeGraph: absent});
        expect(appSettings.knowledgeGraph).toEqual(absent);
        expect(seen).toEqual([true, false]);
    });

    it("is left as it is by a set_config without it (older host)", async () => {
        const {appSettings} = mountConfig();
        await setConfig({knowledgeGraph: installed});
        await setConfig({nightMode: true});
        expect(appSettings.knowledgeGraph).toEqual(installed);
    });
});
