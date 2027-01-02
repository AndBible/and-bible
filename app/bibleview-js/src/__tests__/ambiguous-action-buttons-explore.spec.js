import {describe, it, expect, vi, beforeEach, afterEach} from "vitest";
import {mount, flushPromises} from "@vue/test-utils";
import {reactive} from "vue";
import AmbiguousActionButtons from "@/components/AmbiguousActionButtons.vue";
import ActionButton from "@/components/ActionButton.vue";
import {appSettingsKey, configKey, androidKey, stringsKey, modalKey, keyboardKey, locateTopKey, memorizationKey} from "@/types/constants";

// jsdom has no layout: every button is 50 wide, and the row as wide as the test wants.
let rowWidth = 2000;
let restore = [];
function stubLayout(proto, prop, getter) {
    const original = Object.getOwnPropertyDescriptor(proto, prop);
    Object.defineProperty(proto, prop, {configurable: true, get: getter});
    restore.push(() => original ? Object.defineProperty(proto, prop, original) : delete proto[prop]);
}

beforeEach(() => {
    rowWidth = 2000;
    stubLayout(HTMLElement.prototype, "clientWidth", function () {
        return this.classList.contains("horizontal") ? rowWidth : 0;
    });
    stubLayout(HTMLElement.prototype, "offsetWidth", function () {
        return this.classList.contains("large-action") ? 50 : 0;
    });
});
afterEach(() => {
    restore.forEach(r => r());
    restore = [];
    document.body.innerHTML = "";
});

const verseSelection = {verseInfo: {bookInitials: "KJV", v11n: "KJV"}, startOrdinal: 1000, endOrdinal: 1002};
const genericSelection = {ordinalInfo: {bookInitials: "Book", osisRef: "a"}, startOrdinal: 1, endOrdinal: 2};
// The verse list without the knowledge graph.
const withoutGraph = ["BOOKMARK", "BOOKMARK_NOTES", "MEMORIZE", "SHARE", "COMPARE", "MY_NOTES", "SPEAK"];
const withGraph = ["BOOKMARK", "BOOKMARK_NOTES", "MEMORIZE", "EXPLORE", "SHARE", "COMPARE", "MY_NOTES", "SPEAK"];

function mountButtons({available, disabled = [], android = {}, selectionInfo = verseSelection}) {
    const strings = new Proxy({}, {get: (_, key) => String(key)});
    const appSettings = reactive({
        enabledExperimentalFeatures: [], llmConfigured: false,
        disableBibleModalButtons: disabled, disableGenericModalButtons: [],
        knowledgeGraph: {available, types: [], features: []},
    });
    const wrapper = mount(AmbiguousActionButtons, {
        attachTo: document.body,
        props: {selectionInfo},
        global: {
            provide: {
                [appSettingsKey]: appSettings, [configKey]: {}, [stringsKey]: strings,
                [androidKey]: android,
                [modalKey]: {closeModals() {}},
                [keyboardKey]: {setupKeyboardListener() {}},
                [locateTopKey]: false,
                [memorizationKey]: {memorized: reactive(new Set()), targets: reactive(new Set())},
            },
            stubs: {FontAwesomeIcon: true, FontAwesomeLayers: true},
        },
    });
    return {wrapper, appSettings};
}

const shown = wrapper => wrapper.findAllComponents(ActionButton).map(b => b.props("button"));

async function openMore(wrapper) {
    await wrapper.find(".more-action").trigger("click");
}

describe("Explore in the verse menu", () => {
    it("is absent without the knowledge graph, and the list is as before", async () => {
        const {wrapper} = mountButtons({available: false});
        await flushPromises();
        expect(shown(wrapper)).toEqual(withoutGraph);
        wrapper.unmount();
    });

    it("comes after Memorize with the knowledge graph", async () => {
        const {wrapper} = mountButtons({available: true});
        await flushPromises();
        expect(shown(wrapper)).toEqual(withGraph);
        wrapper.unmount();
    });

    it("can be hidden by the setting", async () => {
        const {wrapper} = mountButtons({available: true, disabled: ["EXPLORE"]});
        await flushPromises();
        expect(shown(wrapper)).toEqual(withoutGraph);
        wrapper.unmount();
    });

    it("is not offered for other documents", async () => {
        const {wrapper} = mountButtons({available: true, selectionInfo: genericSelection});
        await flushPromises();
        expect(shown(wrapper)).not.toContain("EXPLORE");
        wrapper.unmount();
    });

    it("calls exploreVerses with the selection and closes the menu", async () => {
        const android = {exploreVerses: vi.fn()};
        const {wrapper} = mountButtons({available: true, android});
        await flushPromises();
        const button = wrapper.findAllComponents(ActionButton).find(b => b.props("button") === "EXPLORE");
        expect(button.text()).toBe("exploreButton");
        await button.trigger("click");
        expect(android.exploreVerses).toHaveBeenCalledWith("KJV", 1000, 1002);
        expect(wrapper.emitted("close")).toHaveLength(1);
        wrapper.unmount();
    });

    it("re-fits an open More menu when the graph appears and goes", async () => {
        // Room for the seven buttons of today's list, but not for an eighth.
        rowWidth = 350;
        const {wrapper, appSettings} = mountButtons({available: false});
        await flushPromises();
        expect(wrapper.find(".more-action").exists()).toBe(false);

        appSettings.knowledgeGraph = {available: true, types: [], features: []};
        await flushPromises();
        await openMore(wrapper);
        // 350 - 70 for More leaves five slots; the rest is in the menu.
        expect(shown(wrapper)).toEqual(withGraph);
        expect(wrapper.find(".dropdown-menu").findAllComponents(ActionButton).map(b => b.props("button")))
            .toEqual(["COMPARE", "MY_NOTES", "SPEAK"]);

        appSettings.knowledgeGraph = {available: false, types: [], features: []};
        await flushPromises();
        expect(wrapper.find(".more-action").exists()).toBe(false);
        expect(shown(wrapper)).toEqual(withoutGraph);
        wrapper.unmount();
    });
});
