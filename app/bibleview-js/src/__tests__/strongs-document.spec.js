import {afterEach, describe, expect, it, vi} from "vitest";
import {mount} from "@vue/test-utils";
import StrongsDocument from "@/components/documents/StrongsDocument.vue";
import {androidKey, appSettingsKey, calculatedConfigKey, configKey, customCssKey, stringsKey} from "@/types/constants";

vi.mock("@/components/documents/OsisFragment.vue", () => ({default: {props: ["fragment"], template: '<div class="fragment">{{ fragment.bookInitials }}:{{ fragment.keyName }}</div>'}}));
vi.mock("@/components/tabs/TabNavigation.vue", () => ({default: {
    props: ["tabs", "activeTab"],
    emits: ["tab-change"],
    template: '<nav><button v-for="tab in tabs" :key="tab.id" :data-active="activeTab === tab.id" @click="$emit(\'tab-change\', tab.id)">{{ tab.label }}</button></nav>',
}}));

function fragment(keyName, bookInitials, bookAbbreviation, features, extra = {}) {
    return {key: `${bookInitials}:${keyName}`, keyName, bookInitials, bookAbbreviation, features, ...extra};
}

const defaultFragments = [
    fragment("1", "GREEK_A", "GA", {type: "greek", keyName: "1"}),
    fragment("1", "GREEK_B", "GB", {type: "greek", keyName: "1"}),
    fragment("N-NSM", "MORPH_A", "MA"),
    fragment("N-NSM", "MORPH_B", "MB"),
];

function mountDocument(osisFragments = defaultFragments) {
    const android = {saveState: vi.fn()};
    const document = {
        id: "strongs", type: "multi", compare: false, contentType: "strongs",
        osisFragments,
    };
    const wrapper = mount(StrongsDocument, {props: {document}, global: {provide: {
        [androidKey]: android,
        [appSettingsKey]: {},
        [calculatedConfigKey]: {},
        [configKey]: {},
        [customCssKey]: {},
        [stringsKey]: {
            findAllOccurrences: "Find all",
            strongsUncertain: "Uncertain alignment.",
            strongsUncertainAi: "Uncertain alignment (AI).",
            strongsAlternative: "Alternative:",
        },
    }}});
    return {wrapper, android};
}

afterEach(() => vi.restoreAllMocks());

describe("StrongsDocument.vue", () => {
    it("shows the initial dictionaries and saves changed selections", async () => {
        const {wrapper, android} = mountDocument();
        try {
            expect(wrapper.findAll(".strongs-entry .fragment").map(node => node.text())).toEqual(["GREEK_A:1"]);
            expect(wrapper.findAll(".morph-entry .fragment").map(node => node.text())).toEqual(["MORPH_A:N-NSM"]);
            expect(wrapper.findAll(".find-all a").map(node => node.attributes("href"))).toEqual([
                "ab-find-all://?type=greek&name=1",
            ]);

            await wrapper.findAll("nav button")[1].trigger("click");
            expect(wrapper.findAll(".strongs-entry .fragment").map(node => node.text())).toEqual(["GREEK_B:1"]);
            expect(wrapper.findAll("nav button")[1].attributes("data-active")).toBe("true");
            expect(android.saveState).toHaveBeenCalledWith({selectedStrongsDict: "GREEK_B", selectedMorphDict: "MORPH_A"});
        } finally {
            wrapper.unmount();
        }
    });

    const hebrew = (keyName, strongsUncertain, book = "HEBREW_A") =>
        fragment(keyName, book, book, {type: "hebrew", keyName}, {strongsUncertain});

    it.each([
        ["alternative", {alternatives: ["H0935"]}, "Uncertain alignment. Alternative: H935", ["ab-w://?strong=H0935"]],
        ["several alternatives", {alternatives: ["H0935", "G0011"]}, "Uncertain alignment. Alternative: H935, G11",
            ["ab-w://?strong=H0935", "ab-w://?strong=G0011"]],
        ["repeated alternative", {alternatives: ["H0935", "G0011", "H0935", "H935"]},
            "Uncertain alignment. Alternative: H935, G11", ["ab-w://?strong=H0935", "ab-w://?strong=G0011"]],
        ["no alternatives", {alternatives: []}, "Uncertain alignment.", []],
        ["AI alignment", {alternatives: ["H0935"], ai: true}, "Uncertain alignment (AI). Alternative: H935",
            ["ab-w://?strong=H0935"]],
    ])("shows the uncertainty notice above the entry: %s", (_name, uncertain, text, links) => {
        const {wrapper} = mountDocument([hebrew("1961", uncertain)]);
        const notice = wrapper.get(".strongs-uncertain");
        expect(notice.text().replace(/\s+/g, " ")).toBe(text);
        expect(notice.findAll("a").map(a => a.attributes("href"))).toEqual(links);
        expect(notice.element.compareDocumentPosition(wrapper.get(".strongs-entry").element)
            & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
        wrapper.unmount();
    });

    it.each([null, undefined])("shows no notice when the uncertainty is %s", uncertain => {
        const {wrapper} = mountDocument([hebrew("1961", uncertain)]);
        expect(wrapper.findAll(".strongs-entry")).toHaveLength(1);
        expect(wrapper.find(".strongs-uncertain").exists()).toBe(false);
        wrapper.unmount();
    });

    it("shows the notice once, only for the uncertain number, whichever dictionary is selected", async () => {
        const uncertain = {alternatives: ["H0935"]};
        const {wrapper} = mountDocument([
            hebrew("776", null), hebrew("1961", uncertain), hebrew("776", null, "HEBREW_B"), hebrew("1961", null, "HEBREW_B"),
        ]);
        const notices = () => wrapper.findAll(".strongs-group").map(g => g.findAll(".strongs-uncertain").length);
        expect(notices()).toEqual([0, 1]);
        await wrapper.findAll("nav button")[1].trigger("click");
        expect(wrapper.findAll(".strongs-entry .fragment").map(n => n.text())).toEqual(["HEBREW_B:776", "HEBREW_B:1961"]);
        expect(notices()).toEqual([0, 1]);
        wrapper.unmount();
    });
});
