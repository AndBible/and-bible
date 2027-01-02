// The tabs of the knowledge graph in the Strong's document.

import {afterEach, beforeEach, describe, expect, it, vi} from "vitest";
import {mount} from "@vue/test-utils";
import {nextTick, reactive} from "vue";
import strings from "@/lang/default.yaml";
import StrongsDocument from "@/components/documents/StrongsDocument.vue";
import {androidKey, appSettingsKey, calculatedConfigKey, configKey, customCssKey, stringsKey} from "@/types/constants";
import {kgLink} from "@/utils/knowledge-graph";
import person from "./data/knowledge-graph/person.json";
import place from "./data/knowledge-graph/place.json";
import choice from "./data/knowledge-graph/choice.json";
import word from "./data/knowledge-graph/word.json";

vi.mock("@/components/documents/OsisFragment.vue", () => ({default: {props: ["fragment"], template: '<div class="fragment">{{ fragment.bookInitials }}</div>'}}));

const fragment = (bookInitials, features = {type: "greek", keyName: "1"}) =>
    ({key: `${bookInitials}:1`, keyName: "1", bookInitials, bookAbbreviation: bookInitials.toLowerCase(), features});
const GREEK = [fragment("DICT_A"), fragment("DICT_B")];
const morphology = fragment("MORPH", {});

const tab = (page, values) => ({
    key: `entity/${page.key}`, page, strong: "H1", uncertain: false, referring: false, choiceKey: null, choiceReferring: false,
    ...values,
});
const PERSON = tab(person);
const PLACE = tab(place);

function show({fragments = GREEK, knowledgeGraph, state, appSettings = {strongsLastTabKind: "entity"}} = {}) {
    const android = {saveState: vi.fn(), setStrongsLastTabKind: vi.fn(), kgRows: vi.fn(async () => [])};
    const document = {
        id: "strongs", type: "multi", compare: false, contentType: "strongs", osisFragments: fragments, state,
        ...(knowledgeGraph ? {knowledgeGraph} : {}),
    };
    const settings = reactive(appSettings);
    const wrapper = mount(StrongsDocument, {props: {document}, global: {provide: {
        [androidKey]: android, [appSettingsKey]: settings, [calculatedConfigKey]: {}, [configKey]: {},
        [customCssKey]: {}, [stringsKey]: strings,
    }}});
    return {wrapper, android, appSettings: settings};
}

beforeEach(() => {
    vi.spyOn(console, "error");
    // The tab row follows its width with it.
    vi.stubGlobal("ResizeObserver", class { observe() {} disconnect() {} });
});
afterEach(() => {
    expect(console.error).not.toHaveBeenCalled();
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
});

const buttons = wrapper => wrapper.findAll(".strongs-column .tab-button");
const labels = wrapper => buttons(wrapper).map(b => b.text());
const front = wrapper => buttons(wrapper).filter(b => b.classes("active")).map(b => b.text());
const choose = (wrapper, label) => buttons(wrapper).find(b => b.text() === label).trigger("click");
const titles = wrapper => wrapper.findAll(".kg-page h2 bdi").map(n => n.text());
const entries = wrapper => wrapper.findAll(".strongs-entry .fragment").map(n => n.text());

describe("knowledge graph tabs of the Strong's document", () => {
    it("has its tabs first in the one row", () => {
        const {wrapper} = show({knowledgeGraph: [PERSON, PLACE]});
        expect(wrapper.findAll(".strongs-column .tab-navigation")).toHaveLength(1);
        expect(labels(wrapper)).toEqual([person.name, place.name, "dict_a", "dict_b"]);
    });

    it("shows the first knowledge graph page when an entity was in front last", () => {
        const {wrapper, android} = show({knowledgeGraph: [PERSON, PLACE]});
        expect(front(wrapper)).toEqual([person.name]);
        expect(titles(wrapper)).toEqual([person.name]);
        expect(wrapper.find(".kg-compact .kg-open-page").exists()).toBe(true);
        expect(entries(wrapper)).toEqual([]);
        expect(wrapper.find(".strongs-header").exists()).toBe(false);
        expect(android.setStrongsLastTabKind).not.toHaveBeenCalled();
    });

    it("shows the saved dictionary when a dictionary was in front last", () => {
        const {wrapper, android} = show({
            knowledgeGraph: [PERSON], appSettings: {strongsLastTabKind: "dictionary"},
            state: {selectedStrongsDict: "DICT_B"},
        });
        expect(front(wrapper)).toEqual(["dict_b"]);
        expect(entries(wrapper)).toEqual(["DICT_B"]);
        expect(titles(wrapper)).toEqual([]);
        expect(android.setStrongsLastTabKind).not.toHaveBeenCalled();
    });

    it("stores the kind once when the reader chooses the other kind", async () => {
        const {wrapper, android, appSettings} = show({knowledgeGraph: [PERSON, PLACE]});
        await choose(wrapper, place.name);
        expect(titles(wrapper)).toEqual([place.name]);
        expect(android.setStrongsLastTabKind).not.toHaveBeenCalled();

        await choose(wrapper, "dict_b");
        expect(entries(wrapper)).toEqual(["DICT_B"]);
        expect(titles(wrapper)).toEqual([]);
        expect(android.setStrongsLastTabKind.mock.calls).toEqual([["dictionary"]]);
        expect(appSettings.strongsLastTabKind).toBe("dictionary");
        expect(android.saveState).toHaveBeenLastCalledWith(
            {selectedStrongsDict: "DICT_B", selectedMorphDict: undefined, selectedKgTab: null});

        await choose(wrapper, "dict_a");
        expect(android.setStrongsLastTabKind).toHaveBeenCalledTimes(1);
        await choose(wrapper, person.name);
        expect(titles(wrapper)).toEqual([person.name]);
        expect(android.setStrongsLastTabKind.mock.calls).toEqual([["dictionary"], ["entity"]]);
        expect(appSettings.strongsLastTabKind).toBe("entity");
    });

    it("stores the chosen kind when the setting was changed elsewhere", async () => {
        const {wrapper, android, appSettings} = show({knowledgeGraph: [PERSON, PLACE]});
        appSettings.strongsLastTabKind = "dictionary";
        await choose(wrapper, place.name);
        expect(android.setStrongsLastTabKind.mock.calls).toEqual([["entity"]]);
        expect(appSettings.strongsLastTabKind).toBe("entity");
    });

    it("stores nothing when there are only dictionary tabs", async () => {
        const {wrapper, android} = show({appSettings: {strongsLastTabKind: "entity"}});
        await choose(wrapper, "dict_b");
        expect(android.setStrongsLastTabKind).not.toHaveBeenCalled();
    });

    it("goes back to the dictionary that is already selected", async () => {
        const {wrapper, android} = show({knowledgeGraph: [PERSON]});
        await choose(wrapper, "dict_a");
        expect(front(wrapper)).toEqual(["dict_a"]);
        expect(entries(wrapper)).toEqual(["DICT_A"]);
        expect(android.saveState.mock.calls).toEqual(
            [[{selectedStrongsDict: "DICT_A", selectedMorphDict: undefined, selectedKgTab: null}]]);
    });

    it("does not switch when the setting changes elsewhere", async () => {
        const {wrapper, appSettings, android} = show({knowledgeGraph: [PERSON]});
        appSettings.strongsLastTabKind = "dictionary";
        await nextTick();
        expect(front(wrapper)).toEqual([person.name]);
        expect(titles(wrapper)).toEqual([person.name]);
        expect(android.setStrongsLastTabKind).not.toHaveBeenCalled();
    });

    it("has the row for one dictionary and one entity", () => {
        const {wrapper} = show({fragments: [GREEK[0]], knowledgeGraph: [PERSON]});
        expect(labels(wrapper)).toEqual([person.name, "dict_a"]);
    });

    it.each(["entity", "dictionary"])("shows the page of the only tab, without a row, when %s was last", kind => {
        const {wrapper, android} = show({fragments: [], knowledgeGraph: [PERSON], appSettings: {strongsLastTabKind: kind}});
        expect(buttons(wrapper)).toHaveLength(0);
        expect(titles(wrapper)).toEqual([person.name]);
        expect(android.setStrongsLastTabKind).not.toHaveBeenCalled();
    });

    it("stores nothing when there are only knowledge graph tabs", async () => {
        const {wrapper, android} = show({fragments: [], knowledgeGraph: [PERSON, PLACE]});
        await choose(wrapper, place.name);
        expect(titles(wrapper)).toEqual([place.name]);
        expect(android.setStrongsLastTabKind).not.toHaveBeenCalled();
    });

    it("has the two columns with the page and a morphology entry", () => {
        const {wrapper} = show({fragments: [morphology], knowledgeGraph: [PERSON]});
        expect(wrapper.get(".strongs-layout").classes()).toContain("two-column");
        expect(titles(wrapper)).toEqual([person.name]);
        expect(wrapper.find(".morph-entry").exists()).toBe(true);
    });

    it("shows the choice and the themes pages under their own labels", async () => {
        const {wrapper} = show({knowledgeGraph: [
            tab(choice, {key: "choice/1/H1"}),
            tab(word, {key: "word/G1"}),
        ]});
        expect(labels(wrapper).slice(0, 2)).toEqual(["Several", "Themes"]);
        expect(wrapper.get(".kg-page").text()).toContain(strings.kgChoice);
        await choose(wrapper, "Themes");
        expect(titles(wrapper)).toEqual([word.strong]);
        expect(wrapper.get(".kg-page").text()).toContain(strings.kgOpenDictionary);
    });

    it("links to the other candidates below the page, and marks an uncertain one", () => {
        const {wrapper} = show({knowledgeGraph: [{...PERSON, uncertain: true, choiceKey: "choice/1022003/H85"}]});
        const link = wrapper.findAll("a").find(a => a.text() === strings.kgNotThisOne);
        expect(link.attributes("href")).toBe(kgLink("choice/1022003/H85"));
        expect(wrapper.get(".kg-page").element.compareDocumentPosition(link.element) & Node.DOCUMENT_POSITION_FOLLOWING)
            .toBeTruthy();
        expect(wrapper.get(".kg-page header .kg-uncertain").text()).toBe(strings.kgCertainty_uncertain);
    });

    it("has neither the link nor the mark when there is no doubt", () => {
        const {wrapper} = show({knowledgeGraph: [PERSON]});
        expect(wrapper.text()).not.toContain(strings.kgNotThisOne);
        expect(wrapper.find(".kg-page header .kg-uncertain").exists()).toBe(false);
    });

    describe("of a word that is no name", () => {
        const REFERRED = tab(person, {referring: true});
        const SEVERAL = tab({...choice, referring: true}, {key: "choice/1/H559", referring: true});

        it.each(["entity", "dictionary"])("has the dictionary in front and its tabs last when %s was last", async kind => {
            const {wrapper, android, appSettings} = show({knowledgeGraph: [REFERRED], appSettings: {strongsLastTabKind: kind}});
            expect(labels(wrapper)).toEqual(["dict_a", "dict_b", person.name]);
            expect(front(wrapper)).toEqual(["dict_a"]);
            expect(entries(wrapper)).toEqual(["DICT_A"]);
            await choose(wrapper, person.name);
            expect(titles(wrapper)).toEqual([person.name]);
            await choose(wrapper, "dict_b");
            expect(entries(wrapper)).toEqual(["DICT_B"]);
            expect(android.setStrongsLastTabKind).not.toHaveBeenCalled();
            expect(appSettings.strongsLastTabKind).toBe(kind);
        });

        it("has the choice as its tab", () => {
            const {wrapper} = show({fragments: [GREEK[0]], knowledgeGraph: [SEVERAL]});
            expect(labels(wrapper)).toEqual(["dict_a", "Several"]);
            expect(front(wrapper)).toEqual(["dict_a"]);
        });

        it("shows the page when there is no dictionary entry", () => {
            const {wrapper} = show({fragments: [], knowledgeGraph: [REFERRED]});
            expect(titles(wrapper)).toEqual([person.name]);
        });

        it("has no texts about names", async () => {
            const {wrapper} = show({fragments: [], knowledgeGraph: [
                {...REFERRED, choiceKey: "choice/1/H559", choiceReferring: true}, SEVERAL]});
            expect(wrapper.text()).not.toContain(strings.kgNotThisOne);
            const link = wrapper.findAll("a").find(a => a.text() === strings.kgNotThisOneReferred);
            expect(link.attributes("href")).toBe(kgLink("choice/1/H559"));
            await choose(wrapper, "Several");
            expect(titles(wrapper)).toEqual([strings.kgChoiceReferred]);
        });

        it("counts as a name when another number of the word is one", async () => {
            const {wrapper, android} = show({knowledgeGraph: [PLACE, REFERRED]});
            expect(labels(wrapper)).toEqual([place.name, person.name, "dict_a", "dict_b"]);
            expect(front(wrapper)).toEqual([place.name]);
            await choose(wrapper, "dict_a");
            expect(android.setStrongsLastTabKind.mock.calls).toEqual([["dictionary"]]);
        });
    });

    it("is no name when it refers to someone and has themes", async () => {
        const {wrapper, android} = show({knowledgeGraph: [tab(person, {referring: true}), tab(word, {key: "word/G1"})]});
        expect(labels(wrapper)).toEqual(["dict_a", "dict_b", person.name, "Themes"]);
        expect(front(wrapper)).toEqual(["dict_a"]);
        await choose(wrapper, "Themes");
        await choose(wrapper, "dict_b");
        expect(android.setStrongsLastTabKind).not.toHaveBeenCalled();
    });

    it.each(["entity", "dictionary"])("is no name when it only has themes, when %s was last", async kind => {
        const {wrapper, android, appSettings} = show({
            knowledgeGraph: [tab(word, {key: "word/G1"})], appSettings: {strongsLastTabKind: kind}});
        expect(labels(wrapper)).toEqual(["dict_a", "dict_b", "Themes"]);
        expect(front(wrapper)).toEqual(["dict_a"]);
        await choose(wrapper, "Themes");
        expect(titles(wrapper)).toEqual([word.strong]);
        await choose(wrapper, "dict_b");
        expect(android.setStrongsLastTabKind).not.toHaveBeenCalled();
        expect(appSettings.strongsLastTabKind).toBe(kind);
    });

    it("keeps the saved tab while the graph cannot be read", async () => {
        const {wrapper, android} = show({state: {selectedKgTab: "entity/person:alef"}});
        await choose(wrapper, "dict_b");
        expect(android.saveState).toHaveBeenLastCalledWith(
            {selectedStrongsDict: "DICT_B", selectedMorphDict: undefined, selectedKgTab: "entity/person:alef"});
    });

    it("gives the number with a label that is there twice", () => {
        const {wrapper} = show({knowledgeGraph: [
            tab(choice, {key: "choice/1/H1", strong: "H1"}), PERSON, tab(choice, {key: "choice/1/H2", strong: "H2"}),
        ]});
        expect(labels(wrapper)).toEqual(["Several H1", person.name, "Several H2", "dict_a", "dict_b"]);
    });

    it("marks the number of a choice and of a themes page as uncertain", async () => {
        const {wrapper} = show({knowledgeGraph: [
            tab(choice, {key: "choice/1/H1", uncertain: true}), tab(word, {key: "word/G1", uncertain: true}),
        ]});
        // The second paragraph row is in the list of candidates.
        expect(wrapper.get(".kg-page p .kg-uncertain").text()).toBe(strings.kgCertainty_uncertain);
        await choose(wrapper, "Themes");
        expect(wrapper.get(".kg-page header .kg-uncertain").text()).toBe(strings.kgCertainty_uncertain);
    });

    describe("restored", () => {
        /** A document shown again with the state that the page saved last. */
        async function restored(options, ...choices) {
            const before = show(options);
            for (const label of choices) await choose(before.wrapper, label);
            const state = JSON.parse(JSON.stringify(before.android.saveState.mock.lastCall[0]));
            return show({...options, state}).wrapper;
        }

        it("has the chosen one of two tabs in front", async () => {
            expect(front(await restored({knowledgeGraph: [PERSON, PLACE]}, place.name))).toEqual([place.name]);
        });

        it("has the dictionary in front that was chosen, or the page of a word that is no name", async () => {
            const knowledgeGraph = [tab(person, {referring: true})];
            expect(front(await restored({knowledgeGraph}, person.name))).toEqual([person.name]);
            expect(front(await restored({knowledgeGraph}, person.name, "dict_a"))).toEqual(["dict_a"]);
            expect(front(await restored({knowledgeGraph: [PERSON]}, "dict_b"))).toEqual(["dict_b"]);
        });

        it("has the first tab in front when the chosen one is gone", () => {
            const {wrapper} = show({knowledgeGraph: [PERSON], state: {selectedKgTab: "entity/person:gone"}});
            expect(front(wrapper)).toEqual([person.name]);
        });

        it("has the page in front when the dictionary that was is gone", () => {
            const {wrapper} = show({fragments: [], knowledgeGraph: [PERSON], state: {selectedKgTab: null}});
            expect(titles(wrapper)).toEqual([person.name]);
        });
    });

    it("is as before without tabs", async () => {
        const {wrapper, android} = show({appSettings: {strongsLastTabKind: "dictionary"}});
        expect(labels(wrapper)).toEqual(["dict_a", "dict_b"]);
        expect(entries(wrapper)).toEqual(["DICT_A"]);
        await choose(wrapper, "dict_b");
        expect(entries(wrapper)).toEqual(["DICT_B"]);
        expect(android.saveState.mock.calls).toEqual([[{selectedStrongsDict: "DICT_B", selectedMorphDict: undefined}]]);
        expect(android.setStrongsLastTabKind).not.toHaveBeenCalled();
        expect(wrapper.find(".kg-page").exists()).toBe(false);
    });
});
