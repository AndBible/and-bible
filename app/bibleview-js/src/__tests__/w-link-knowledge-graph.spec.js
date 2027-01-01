// The knowledge graph parameters of a Strong's word link: the verse, its versification and which of the verse's words
// with the same number was tapped.

import {afterEach, describe, expect, it, vi} from "vitest";
import {mount} from "@vue/test-utils";
import {defineComponent, h, nextTick, reactive, ref} from "vue";
import OsisSegment from "@/components/documents/OsisSegment.vue";
import Verse from "@/components/OSIS/Verse.vue";
import W from "@/components/OSIS/W.vue";
import S from "@/components/MyBible/S.vue";
import AmbiguousSelection from "@/components/modals/AmbiguousSelection.vue";
import BookmarkLabelActions from "@/components/modals/BookmarkLabelActions.vue";
import LabelList from "@/components/LabelList.vue";
import {useReferenceCollector} from "@/composables";
import {strongsModes, useConfig} from "@/composables/config";
import {useStrings} from "@/composables/strings";
import {useAndroid} from "@/composables/android";
import {useOrdinalHighlight} from "@/composables/ordinal-highlight";
import {useGlobalBookmarks} from "@/composables/bookmarks";
import {useModal} from "@/composables/modal";
import {getHighestPriorityEventFunctions} from "@/utils";
import {
    androidKey, appSettingsKey, bibleDocumentInfoKey, calculatedConfigKey, configKey, footnoteCountKey, globalBookmarksKey, modalKey,
    ordinalHighlightKey, osisFragmentKey, referenceCollectorKey, stringsKey,
} from "@/types/constants";

window.bibleViewDebug = {};
window.bibleView = {};

const GRAPH = {available: true, types: ["person"], features: []};

function provide(options = {}) {
    const {fragment = {bookCategory: "BIBLE", v11n: "KJV"}, strongsMode = "links",
        showMorphology = false, strongsNumbering} = options;
    const {config, appSettings, calculatedConfig} = useConfig(ref("bible"));
    config.strongsMode = strongsModes[strongsMode];
    config.showMorphology = showMorphology;
    // Also undefined, as an older host leaves it.
    appSettings.knowledgeGraph = "knowledgeGraph" in options ? options.knowledgeGraph : GRAPH;
    if (strongsNumbering) appSettings.strongsNumbering = strongsNumbering;
    const android = useAndroid({bookmarks: null}, config);
    return {
        [osisFragmentKey]: fragment,
        [configKey]: config,
        [appSettingsKey]: appSettings,
        [calculatedConfigKey]: calculatedConfig,
        [footnoteCountKey]: {getFootNoteCount: () => 0},
        [androidKey]: android,
        [stringsKey]: useStrings(),
        [ordinalHighlightKey]: useOrdinalHighlight(),
        [referenceCollectorKey]: useReferenceCollector(),
        [globalBookmarksKey]: useGlobalBookmarks(config),
        [modalKey]: useModal(android),
    };
}

let wrapper;
afterEach(() => {
    wrapper?.unmount();
    wrapper = undefined;
    vi.unstubAllGlobals();
});

function segment(osisTemplate, options) {
    wrapper = mount(OsisSegment, {
        props: {osisTemplate, convert: true},
        global: {provide: provide(options), components: {AmbiguousSelection, LabelList, BookmarkLabelActions}},
    });
    return wrapper;
}

const verse = (content, osisID = "Gen.22.3", ordinal = 100) =>
    `<verse osisID="${osisID}" verseOrdinal="${ordinal}">${content}</verse>`;
const w = (lemma, text = "word", extra = "") => `<w lemma="${lemma}" ${extra}>${text}</w>`;
const hrefs = () => wrapper.findAll("a.strongs").map(a => a.attributes("href"));
const kg = (occ, osisID = "Gen.22.3", v11n = "KJV") => `&kg-verse=${osisID}&kg-v11n=${v11n}&kg-occ=${occ}`;
const occurrences = () => hrefs().map(href => /kg-occ=([\d,]*)/.exec(href)?.[1]);

/** The URL that a tap on [element] opens. */
function tapped(element) {
    const assign = vi.fn();
    vi.stubGlobal("location", {href: "https://example.org/", assign});
    const event = new MouseEvent("click", {bubbles: true, cancelable: true});
    element.element.dispatchEvent(event);
    getHighestPriorityEventFunctions(event)[0].callback();
    expect(assign).toHaveBeenCalledTimes(1);
    vi.unstubAllGlobals();
    return assign.mock.calls[0][0];
}

describe("knowledge graph parameters of a word link", () => {
    const several = w("strong:H0430 strong:H0853 strong.unsure:H0853 strong.alt:H0935", "word",
        'morph="strongMorph:TH8804"');
    const plain = "ab-w://?strong=H0853&strong-unsure=H0853&strong-alt=H0853.H0935&strong=H0430&strongMorph=TH8804";

    it.each([
        ["the module is absent", {available: false, types: [], features: []}],
        ["the host does not send the setting", undefined],
    ])("adds nothing when %s", (_name, knowledgeGraph) => {
        segment(verse(several), {knowledgeGraph, showMorphology: true});
        expect(hrefs()).toEqual([plain]);
        expect(tapped(wrapper.get("a.strongs"))).toBe(plain);
    });

    it("adds the verse, its versification and one occurrence for each number", () => {
        segment(verse(several), {showMorphology: true});
        expect(hrefs()).toEqual([plain + kg("1,1")]);
        expect(tapped(wrapper.get("a.strongs"))).toBe(plain + kg("1,1"));
    });

    it("counts the words of the verse with the same number, without padding, case and letter suffix", () => {
        segment(verse(w("strong:H0430") + w("strong:H7225") + w("strong:h430a") + w("strong:H430")));
        expect(occurrences()).toEqual(["1", "1", "2", "3"]);
        expect(tapped(wrapper.findAll("a.strongs")[2])).toBe("ab-w://?strong=h430a" + kg("2"));
    });

    it("counts each number of a word apart", () => {
        segment(verse(w("strong:H01") + w("strong:H01 strong:H02") + w("strong:H02 strong:H01")));
        expect(hrefs()[1]).toBe("ab-w://?strong=H02&strong=H01" + kg("1,2"));
        expect(hrefs()[2]).toBe("ab-w://?strong=H01&strong=H02" + kg("3,2"));
    });

    it("counts a word that repeats a number once", () => {
        segment(verse(w("strong:H430 strong:H0430a") + w("strong:H430")));
        expect(occurrences()).toEqual(["1,1", "2"]);
    });

    it("counts the numbers that the setting links", () => {
        segment(verse(w("strong:H1961") + w("strong:H9999 strong.base:H1961")), {strongsNumbering: "DICTIONARY_FORM"});
        expect(occurrences()).toEqual(["1", "2"]);
    });

    const split = 'type="x-split" subType="x-28"';

    it.each([
        ["the later one marked", 'src="12"', `src="12" ${split}`],
        ["the earlier one marked", `src="12" ${split}`, 'src="12"'],
        ["both marked", `src="12" ${split}`, `src="12" ${split}`],
        ["one of them with a further word", 'src="11 12"', `src="12" ${split}`],
    ])("counts the parts of a split word once, %s", (_name, first, second) => {
        segment(verse(w("strong:G01", "a", 'src="3"') + w("strong:G01", "to put", first) + w("strong:G02", "her", 'src="13"')
            + w("strong:G01", "away", second) + w("strong:G01", "b", 'src="20"')));
        expect(occurrences()).toEqual(["1", "2", "1", "2", "3"]);
        expect(wrapper.findAll("a.strongs").map(link => /kg-occ=(\d+)/.exec(tapped(link))[1])).toEqual(["1", "2", "1", "2", "3"]);
    });

    it("counts words apart that are not split, or come from different words", () => {
        segment(verse(w("strong:G01", "and", 'src="22 26"') + w("strong:G01", "and", 'src="22 26"')
            + w("strong:G01", "x", `src="30" ${split}`) + w("strong:G01", "y", `src="31" ${split}`)
            + w("strong:G01", "z", split) + w("strong:G01", "z", split)));
        expect(occurrences()).toEqual(["1", "2", "3", "4", "5", "6"]);
    });

    it("counts each verse apart", () => {
        segment("<div>" + verse(w("strong:H01")) + verse(w("strong:H01"), "Gen.22.4", 101) + "</div>");
        expect(hrefs()).toEqual([
            "ab-w://?strong=H01" + kg("1"),
            "ab-w://?strong=H01" + kg("1", "Gen.22.4"),
        ]);
    });

    it("neither counts nor marks a word in a note", async () => {
        const provided = provide();
        provided[configKey].showXrefs = true;
        provided[configKey].expandXrefs = true;
        wrapper = mount(OsisSegment, {
            props: {
                osisTemplate: verse(w("strong:H01") + `<note type="crossReference">${w("strong:H01", "in note")}</note>`
                    + w("strong:H01")),
                convert: true,
            },
            global: {provide: provided, components: {AmbiguousSelection, LabelList, BookmarkLabelActions}},
        });
        expect(occurrences()).toEqual(["1", undefined, "2"]);
        expect(hrefs()[1]).toBe("ab-w://?strong=H01");
    });

    const oneWord = {props: [], render: () => h(Verse, {osisID: "Gen.22.3", verseOrdinal: "100"},
        {default: () => h(W, {lemma: "strong:H01"})})};

    it.each([
        ["of the document before that of the fragment", {v11n: "Luther"}, "Luther"],
        ["of the fragment outside a Bible document", undefined, "German"],
    ])("gives the versification %s", (_name, bibleDocumentInfo, v11n) => {
        const provided = provide({fragment: {bookCategory: "BIBLE", v11n: "German"}});
        if (bibleDocumentInfo) provided[bibleDocumentInfoKey] = bibleDocumentInfo;
        wrapper = mount(oneWord, {global: {provide: provided}});
        expect(hrefs()).toEqual(["ab-w://?strong=H01" + kg("1", "Gen.22.3", v11n)]);
    });

    it("renders the link again only when the availability of the graph changes", async () => {
        const provided = provide();
        const appSettings = provided[appSettingsKey];
        let renders = 0;
        wrapper = mount(oneWord, {global: {provide: provided, mixins: [{updated() {
            if (this.$.type === W) renders++;
        }}]}});

        appSettings.knowledgeGraph = {...GRAPH};
        await nextTick();
        expect(renders).toBe(0);

        appSettings.knowledgeGraph = {...GRAPH, available: false};
        await nextTick();
        expect(renders).toBe(1);
        expect(hrefs()).toEqual(["ab-w://?strong=H01"]);
    });

    it("adds nothing without a versification", () => {
        segment(verse(w("strong:H01")), {fragment: {bookCategory: "BIBLE"}});
        expect(hrefs()).toEqual(["ab-w://?strong=H01"]);
    });

    it("encodes the values", () => {
        segment(verse(w("strong:H01"), "Gen.22.3 Gen.22.4"), {fragment: {bookCategory: "BIBLE", v11n: "A&B"}});
        expect(hrefs()).toEqual(["ab-w://?strong=H01" + kg("1", "Gen.22.3%20Gen.22.4", "A%26B")]);
    });

    it("adds nothing outside a verse, and nothing to a word without a number", () => {
        segment("<div>" + w("strong:H01") + verse(w("lemma.TR:abc")) + "</div>");
        expect(hrefs()).toEqual(["ab-w://?strong=H01", "ab-w://?lemma.TR=abc"]);
    });

    it("leaves the link of a MyBible number as it is", async () => {
        // jsdom has no innerText, from which the link is made.
        Object.defineProperty(HTMLElement.prototype, "innerText", {configurable: true, get() { return this.textContent; }});
        try {
            wrapper = mount(defineComponent(() => () => h(Verse, {osisID: "Gen.22.3", verseOrdinal: "100"},
                {default: () => h(S, null, {default: () => "430"})})), {global: {provide: provide()}});
            await nextTick();
            expect(wrapper.get("a").attributes("href")).toBe("ab-w://?strong=H430");
        } finally {
            delete HTMLElement.prototype.innerText;
        }
    });

    it("counts in the order of the document after a hidden part is mounted late", async () => {
        const state = reactive({shown: false});
        const word = () => h(W, {lemma: "strong:H01"});
        wrapper = mount(defineComponent(() => () => h(Verse, {osisID: "Gen.22.3", verseOrdinal: "100"}, {
            default: () => [state.shown ? h("div", [word()]) : null, h("div", [word()]), h("div", [word()])],
        })), {global: {provide: provide()}});
        expect(occurrences()).toEqual(["1", "2"]);

        state.shown = true;
        await nextTick();
        const links = wrapper.findAll("a.strongs");
        expect(links.map(link => /kg-occ=(\d+)/.exec(tapped(link))[1])).toEqual(["1", "2", "3"]);

        state.shown = false;
        await nextTick();
        expect(wrapper.findAll("a.strongs").map(link => /kg-occ=(\d+)/.exec(tapped(link))[1])).toEqual(["1", "2"]);
    });
});
