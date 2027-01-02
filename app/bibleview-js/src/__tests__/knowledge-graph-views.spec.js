// The views of the knowledge graph (family tree, map, timeline): the links to them and their pages.

import {afterEach, beforeEach, describe, expect, it, vi} from "vitest";
import {mount} from "@vue/test-utils";
import strings from "@/lang/default.yaml";
import EntityPage from "@/components/knowledge-graph/EntityPage.vue";
import KnowledgeGraphDocument from "@/components/documents/KnowledgeGraphDocument.vue";
import {androidKey, appSettingsKey, calculatedConfigKey, configKey, stringsKey} from "@/types/constants";
import {kgLink} from "@/utils/knowledge-graph";

const provide = {
    [androidKey]: {kgRows: vi.fn(async () => [])}, [appSettingsKey]: {}, [calculatedConfigKey]: {}, [configKey]: {},
    [stringsKey]: strings,
};
const text = wrapper => wrapper.text().replace(/\s+/g, " ");
const show = (page, key = "the-key") => mount(KnowledgeGraphDocument,
    {props: {document: {id: "1", type: "knowledge-graph", key, page}}, global: {provide}});
const links = wrapper => wrapper.findAll(".kg-views a").map(a => [a.text(), a.attributes("href")]);

const ref = (type, name) => ({key: `${type}:${name}`, type, name, summary: null});
const item = values => ({ref: null, verses: null, label: null, role: null, certainty: "stated", note: null, extra: {}, ...values});
const section = (id, items) => ({id, items, total: items.length, notes: [], otherYears: []});
const view = (kind, key, label = null) => ({kind, key, label});
const VIEWS = [view("tree", "tree/person:x"), view("map", "map/person:x"), view("timeline", "timeline/person:x")];
const father = section("family.father", [item({ref: ref("person", "F")})]);
const entity = (views, sections = [], values = {}) => ({
    type: "entity", key: "person:x", entityType: "person", name: "X", originalNames: [], aliases: [], summary: "Who X is",
    description: "More about X", facts: [], themePaths: [], mentionBooks: [], sections, sources: [], views, ...values,
});
const verses = (views, sections = []) => ({
    type: "verses", verses: {first: 1001001, last: 1001002, osis: "Gen.1.1-Gen.1.2", name: "Gen 1:1-2"}, sections, sources: [], views,
});
const start = views => ({type: "start", types: [{type: "person", count: 2}], sections: [], sources: [], views});

beforeEach(() => { vi.spyOn(console, "error"); vi.spyOn(console, "warn"); });
afterEach(() => {
    expect(console.error).not.toHaveBeenCalled();
    expect(console.warn).not.toHaveBeenCalled();
    vi.restoreAllMocks();
});

describe("the links to views", () => {
    it("has the tree in the family section, below its rows, and the others below the description", () => {
        const wrapper = show(entity(VIEWS, [father]));
        const family = wrapper.findAll(".kg-section").find(s => s.find("h3").exists() && s.get("h3").text() === "Family");
        expect(links(family)).toEqual([["Show family tree", kgLink("tree/person:x")]]);
        expect(family.element.lastElementChild.classList).toContain("kg-views");
        expect(links(wrapper)).toEqual([
            ["Show on map", kgLink("map/person:x")], ["Show timeline", kgLink("timeline/person:x")],
            ["Show family tree", kgLink("tree/person:x")],
        ]);
        expect(text(wrapper)).toMatch(/Who X is ?More about X ?Show on map ?Show timeline ?Family/);
    });

    it("has the tree with the others when there is no family section", () => {
        const wrapper = show(entity(VIEWS));
        expect(wrapper.findAll(".kg-views").length).toBe(1);
        expect(links(wrapper).map(l => l[0])).toEqual(["Show family tree", "Show on map", "Show timeline"]);
    });

    it("has no links without views", () => {
        for (const page of [entity([], [father]), verses([]), start([])]) {
            expect(show(page).find(".kg-views").exists()).toBe(false);
        }
    });

    it("leaves out a view of an unknown kind", () => {
        expect(show(entity([view("hologram", "hologram/x")], [father])).find(".kg-views").exists()).toBe(false);
        expect(links(show(verses([view("hologram", "hologram/x"), view("map", "map/verse/1-2")]))))
            .toEqual([["Show on map", kgLink("map/verse/1-2")]]);
    });

    it("has none in the short form", () => {
        const wrapper = mount(EntityPage, {props: {page: entity(VIEWS, [father]), compact: true}, global: {provide}});
        expect(wrapper.find(".kg-views").exists()).toBe(false);
    });

    it("has the maps of the verses and of their chapter below the title, also without sections", () => {
        const wrapper = show(verses([view("map", "map/verse/1001001-1001002"), view("map", "map/verse/1001001-1001031", "chapter")]));
        expect(links(wrapper)).toEqual([
            ["Show on map", kgLink("map/verse/1001001-1001002")], ["Map of this chapter", kgLink("map/verse/1001001-1001031")],
        ]);
        expect(wrapper.get("header").element.nextElementSibling.classList).toContain("kg-views");
    });

    it("has the timeline on the start page", () => {
        expect(links(show(start([view("timeline", "timeline/all")])))).toEqual([["Show timeline", kgLink("timeline/all")]]);
    });

    it("has an icon beside each text", () => {
        expect(show(entity(VIEWS, [father])).findAll(".kg-views a > svg").length).toBe(3);
    });
});
