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

const person = name => ({ref: ref("person", name), gender: null});
const tree = values => ({
    type: "tree", focus: ref("person", "x"), people: [person("x")], links: [], notes: [], kin: [], up: 2, down: 2,
    moreUp: false, moreDown: false, hasSiblings: false, sources: [], ...values,
});
const marker = name => ({ref: ref("place", name), lat: 1, lon: 2, score: 900, label: null, hollow: false, certainty: "stated", candidates: []});
const map = values => ({
    type: "map", scope: ref("place", "x"), verses: null, title: "Title of the map", markers: [], routes: [], notLocated: [],
    sources: [], ...values,
});
const timelineItem = (name, kind = "event") => ({
    ref: ref(kind === "event" ? "event" : "person", name), kind, sort: 1, yearFrom: null, yearTo: null, certainty: "stated",
    book: null, bookName: null, passage: null,
});
const timeline = values => ({
    type: "timeline", scope: ref("person", "x"), chronology: null, total: 0, offset: 0, items: [], anchor: null, sources: [],
    ...values,
});

const back = wrapper => [wrapper.get(".kg-open-page").text(), wrapper.get(".kg-open-page").attributes("href")];
const listed = wrapper => wrapper.findAll("ul.kg-list a").map(a => [a.text(), a.attributes("href")]);
const entityLink = (name, type) => [name, kgLink(`entity/${type}:${name}`)];
const head = wrapper => [wrapper.get(".kg-kind").text(), wrapper.get("h2").text()];

describe("the placeholder of the family tree", () => {
    it("has the focus, a way back and the people", () => {
        const wrapper = show(tree({people: [person("x"), person("y")], links: [{from: "person:x", to: "person:y", kind: "parent", role: null, seq: null, certainty: "stated"}]}));
        expect(head(wrapper)).toEqual(["Family tree", "x"]);
        expect(back(wrapper)).toEqual(["Open page", kgLink("entity/person:x")]);
        expect(listed(wrapper)).toEqual([entityLink("x", "person"), entityLink("y", "person")]);
        expect(text(wrapper)).not.toContain(strings.kgTreeEmpty);
    });

    it("says that there are no relations", () => {
        const wrapper = show(tree());
        expect(text(wrapper)).toContain("The knowledge graph has no family relations for this person.");
        expect(wrapper.find("ul.kg-list").exists()).toBe(false);
        expect(back(wrapper)[1]).toBe(kgLink("entity/person:x"));
    });
});

describe("the placeholder of the map", () => {
    it("has the title, a way back, the places and those without a position", () => {
        const wrapper = show(map({markers: [marker("a")], notLocated: [ref("place", "b")]}));
        expect(head(wrapper)).toEqual(["Map", "Title of the map"]);
        expect(back(wrapper)).toEqual(["Open page", kgLink("entity/place:x")]);
        expect(wrapper.findAll("h3").map(text)).toEqual(["Not located"]);
        expect(listed(wrapper)).toEqual([entityLink("a", "place"), entityLink("b", "place")]);
        expect(text(wrapper)).not.toContain(strings.kgMapEmpty);
    });

    it("leads back to the verses", () => {
        const page = map({scope: null, verses: {first: 44013001, last: 44013052, osis: "Acts.13", name: "Acts 13"}});
        expect(back(show(page))).toEqual(["Open page", kgLink("verse/44013001-44013052")]);
    });

    it("says that no place has a position, and still lists those without one", () => {
        const wrapper = show(map({notLocated: [ref("place", "b")]}));
        expect(text(wrapper)).toContain("No place here has a known position.");
        expect(listed(wrapper)).toEqual([entityLink("b", "place")]);
        expect(show(map()).find("h3").exists()).toBe(false);
    });
});

describe("the placeholder of the timeline", () => {
    it("has the name of its scope, a way back and the items", () => {
        const wrapper = show(timeline({total: 2, items: [timelineItem("e"), timelineItem("x", "birth")]}));
        expect(head(wrapper)).toEqual(["Timeline", "x"]);
        expect(back(wrapper)).toEqual(["Open page", kgLink("entity/person:x")]);
        expect(listed(wrapper)).toEqual([entityLink("e", "event"), entityLink("x", "person")]);
        expect(text(wrapper)).not.toContain(strings.kgTimelineEmpty);
    });

    it("of everything has the name of the graph and leads to the start page", () => {
        const wrapper = show(timeline({scope: null, total: 1, items: [timelineItem("e")]}));
        expect(head(wrapper)).toEqual(["Timeline", "Bible Knowledge Graph"]);
        expect(back(wrapper)).toEqual(["Open the start page", kgLink("start")]);
    });

    it("says that there are no events", () => {
        const wrapper = show(timeline());
        expect(text(wrapper)).toContain("The knowledge graph has no events here.");
        expect(wrapper.find("ul.kg-list").exists()).toBe(false);
    });
});
