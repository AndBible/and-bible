/*
 * Copyright (c) 2027 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
 *
 * This file is part of AndBible: Bible Study (http://github.com/AndBible/and-bible).
 *
 * AndBible is free software: you can redistribute it and/or modify it under the
 * terms of the GNU General Public License as published by the Free Software Foundation,
 * either version 3 of the License, or (at your option) any later version.
 *
 * AndBible is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with AndBible.
 * If not, see http://www.gnu.org/licenses/.
 */

// The family tree page. Where the boxes go is tested with the layout.

import {afterEach, beforeEach, describe, expect, it, vi} from "vitest";
import {flushPromises, mount} from "@vue/test-utils";
import strings from "@/lang/default.yaml";
import KnowledgeGraphDocument from "@/components/documents/KnowledgeGraphDocument.vue";
import {androidKey, appSettingsKey, calculatedConfigKey, configKey, stringsKey} from "@/types/constants";
import {kgLink} from "@/utils/knowledge-graph";

const ref = (name, type = "person") => ({key: `${type}:${name}`, type, name, summary: null});
const person = name => ({ref: ref(name), gender: null});
const link = (from, to, kind, values = {}) =>
    ({from: `person:${from}`, to: `person:${to}`, kind, role: null, seq: null, certainty: "stated", ...values});
const tree = (names, links, values = {}) => ({
    type: "tree", focus: ref(names[0]), people: names.map(person), links, notes: [], kin: [], up: 2, down: 1,
    moreUp: false, moreDown: false, hasSiblings: false, sources: [], ...values,
});
const FAMILY = [link("x", "dad", "parent"), link("x", "wife", "partner"), link("kid", "x", "parent")];
const family = values => tree(["x", "dad", "wife", "kid"], FAMILY, values);
const kinItem = name => ({ref: ref(name), verses: null, label: null, role: "descendant", certainty: "stated", note: null, extra: {}});
const source = title => ({key: title, title, licence: "CC0", url: null, attribution: title});

const text = wrapper => wrapper.text().replace(/\s+/g, " ");
function show(page, kgTree = vi.fn(async () => null)) {
    const provide = {
        [androidKey]: {kgTree}, [appSettingsKey]: {}, [calculatedConfigKey]: {}, [configKey]: {}, [stringsKey]: strings,
    };
    const document = {id: "1", type: "knowledge-graph", key: "the-key", page};
    const wrapper = mount(KnowledgeGraphDocument, {props: {document}, global: {provide}, attachTo: window.document.body});
    return {wrapper, kgTree};
}

const boxes = wrapper => wrapper.findAll(".kg-tree-box");
const names = wrapper => boxes(wrapper).map(b => b.get(".kg-tree-name").text());
const button = (wrapper, label) =>
    wrapper.findAll(".kg-tree-tools button").find(b => (b.attributes("aria-label") ?? b.text()) === label);
const press = async (wrapper, label) => {
    await button(wrapper, label).trigger("click");
    await flushPromises();
};

beforeEach(() => { vi.spyOn(console, "error"); vi.spyOn(console, "warn"); });
afterEach(() => {
    expect(console.error).not.toHaveBeenCalled();
    expect(console.warn).not.toHaveBeenCalled();
    vi.restoreAllMocks();
    document.body.innerHTML = "";
});

describe("the family tree page", () => {
    it("has a title, a way back and a box for each person in the order of the page", () => {
        const {wrapper} = show(family());
        expect([wrapper.get(".kg-kind").text(), wrapper.get("h2").text()]).toEqual(["Family tree", "x"]);
        expect(wrapper.get(".kg-open-page").attributes("href")).toBe(kgLink("entity/person:x"));
        expect(wrapper.get("ul.kg-tree-people").attributes("aria-label")).toBe("Family tree of x");
        expect(names(wrapper)).toEqual(["x", "dad", "wife", "kid"]);
        expect(wrapper.get(".kg-tree-lines").attributes("aria-hidden")).toBe("true");
        expect(wrapper.findAll(".kg-tree-lines path").length).toBeGreaterThan(2);
    });

    it("leads from a box to the tree of that person, and from its corner to the page", () => {
        const {wrapper} = show(family());
        const [focus, dad] = boxes(wrapper);
        expect(dad.get("a.kg-tree-name").attributes("href")).toBe(kgLink("tree/person:dad"));
        expect(dad.get("a.kg-tree-name").attributes("title")).toBe("dad");
        const open = dad.get("a.kg-tree-open");
        expect(open.attributes("href")).toBe(kgLink("entity/person:dad"));
        expect(open.attributes("aria-label")).toBe("Open the page of dad");
        expect(focus.find("a.kg-tree-name").exists()).toBe(false);
        expect(focus.attributes("aria-current")).toBe("true");
        expect(focus.get("a.kg-tree-open").attributes("href")).toBe(kgLink("entity/person:x"));
        expect(dad.attributes("aria-current")).toBeUndefined();
    });

    it("has links with any characters in the key", () => {
        const key = "a/b%2F@c";
        const {wrapper} = show(tree(["x", key], [link("x", key, "parent")]));
        expect(boxes(wrapper)[1].get("a.kg-tree-name").attributes("href")).toBe(kgLink(`tree/person:${key}`));
    });

    it("shows names as text, each with its own direction", () => {
        const {wrapper} = show(tree(["<b>x</b>", "אברהם"], [link("<b>x</b>", "אברהם", "parent")]));
        expect(wrapper.find("b").exists()).toBe(false);
        expect(names(wrapper)).toEqual(["<b>x</b>", "אברהם"]);
        expect(boxes(wrapper).map(b => b.get(".kg-tree-name bdi").attributes("dir"))).toEqual(["auto", "auto"]);
    });

    it("marks the role and the doubt of a relation in words", () => {
        const {wrapper} = show(tree(["x", "w"], [link("x", "w", "partner", {role: "concubine", certainty: "uncertain"})]));
        const mark = boxes(wrapper)[1].get(".kg-tree-mark");
        expect(mark.text().replace(/\s+/g, " ")).toBe("concubinage uncertain");
        expect(mark.find(".kg-uncertain").text()).toBe("uncertain");
    });

    it("draws doubtful lines broken and far ancestors dotted, and explains what it shows", () => {
        const {wrapper} = show(tree(["x", "dad", "old"],
            [link("x", "dad", "parent", {certainty: "uncertain"}), link("x", "old", "ancestor")]));
        expect(wrapper.find(".kg-tree-lines path.kg-dashed").exists()).toBe(true);
        expect(wrapper.find(".kg-tree-lines path.kg-dotted").exists()).toBe(true);
        expect(wrapper.findAll(".kg-tree-legend > div").map(text)).toEqual([strings.kgTreeDashed, strings.kgTreeDotted]);
    });

    it("says whose the role of a parent is when there are two", () => {
        const {wrapper} = show(tree(["x", "joseph", "mary"],
            [link("x", "joseph", "parent", {role: "legal"}), link("x", "mary", "parent")]));
        expect(text(boxes(wrapper)[0].get(".kg-tree-mark"))).toBe("legal (joseph)");
    });

    it("points a straight line to a parent at the child, and explains the arrow", () => {
        const {wrapper} = show(tree(["x", "dad", "x2"],
            [link("x", "dad", "parent"), link("x2", "x", "parent"), link("x", "x2", "parent")]));
        expect(wrapper.findAll(".kg-tree-lines path.kg-arrow").length).toBeGreaterThan(0);
        expect(wrapper.findAll(".kg-tree-legend > div").map(text)).toEqual([strings.kgTreeArrow]);
        expect(show(family()).wrapper.find(".kg-arrow").exists()).toBe(false);
    });

    it("draws a dot where lines of one family join across", () => {
        const {wrapper} = show(tree(["x", "a", "b", "c"], ["a", "b", "c"].map(c => link(c, "x", "parent"))));
        expect(wrapper.findAll(".kg-tree-lines circle").length).toBe(1);
    });

    it("has the notes before the fold of the text, not among its content", () => {
        const {wrapper} = show(family({notes: ["A remark"]}));
        expect(text(wrapper).indexOf("A remark")).toBeLessThan(text(wrapper).indexOf(strings.kgTreeAsText));
    });

    it("has no legend without such lines", () => {
        expect(show(family()).wrapper.find(".kg-tree-legend").exists()).toBe(false);
    });

    it("says that there are no relations, and still has the notes and kin", () => {
        const {wrapper} = show(tree(["x"], [], {notes: ["A remark"], kin: [kinItem("far")]}));
        expect(text(wrapper)).toContain(strings.kgTreeEmpty);
        expect(wrapper.find(".kg-tree-people, .kg-tree-tools, .kg-tree-lines").exists()).toBe(false);
        expect(text(wrapper)).toContain("A remark");
        expect(wrapper.findAll("h3").map(text)).toEqual(["Relatives"]);
        expect(wrapper.get(`a[href="${kgLink("entity/person:far")}"]`).text()).toBe("far");
        expect(text(wrapper)).not.toContain(strings.kgTreeAsText);
    });

    it("can show siblings to one who has only them", async () => {
        const kgTree = vi.fn(async () => tree(["x", "bro"], [link("x", "bro", "sibling")], {hasSiblings: true}));
        const {wrapper} = show(tree(["x"], [], {hasSiblings: true}), kgTree);
        await press(wrapper, strings.kgTreeSiblings);
        expect(names(wrapper)).toEqual(["x", "bro"]);
    });
});

describe("asking for more of the tree", () => {
    it("asks for one more generation than is shown", async () => {
        const kgTree = vi.fn(async (_key, up, down) => family({up, down, moreUp: true, moreDown: true}));
        const {wrapper} = show(family({moreUp: true, moreDown: true}), kgTree);
        await press(wrapper, strings.kgTreeEarlier);
        await press(wrapper, strings.kgTreeLater);
        expect(kgTree.mock.calls).toEqual([["person:x", 3, 1, false], ["person:x", 3, 2, false]]);
    });

    it("has no button for what the page opens without, and disables one when there is no more", async () => {
        const {wrapper} = show(family({moreUp: true}), vi.fn(async () => family({up: 3})));
        expect(button(wrapper, strings.kgTreeLater)).toBeUndefined();
        expect(button(wrapper, strings.kgTreeSiblings)).toBeUndefined();
        await press(wrapper, strings.kgTreeEarlier);
        expect(button(wrapper, strings.kgTreeEarlier).attributes("disabled")).toBeDefined();
    });

    it("shows and hides siblings", async () => {
        const kgTree = vi.fn(async (_key, _up, _down, siblings) => siblings
            ? tree(["x", "dad", "bro"], [...FAMILY.slice(0, 1), link("x", "bro", "sibling")], {hasSiblings: true})
            : family({hasSiblings: true}));
        const {wrapper} = show(family({hasSiblings: true}), kgTree);
        const toggle = () => button(wrapper, strings.kgTreeSiblings);
        expect(toggle().attributes("aria-pressed")).toBe("false");
        await press(wrapper, strings.kgTreeSiblings);
        expect(toggle().attributes("aria-pressed")).toBe("true");
        expect(names(wrapper)).toContain("bro");
        await press(wrapper, strings.kgTreeSiblings);
        expect(kgTree.mock.calls.map(c => c[3])).toEqual([true, false]);
        expect(toggle().attributes("aria-pressed")).toBe("false");
    });

    it("replaces the notes, kin and sources with those of the new page", async () => {
        const {wrapper} = show(
            family({moreUp: true, notes: ["old note"], kin: [kinItem("oldkin")], sources: [source("oldsource")]}),
            vi.fn(async () => family({notes: ["new note"], kin: [kinItem("newkin")], sources: [source("newsource")]})));
        await press(wrapper, strings.kgTreeEarlier);
        await wrapper.get(".kg-sources .kg-fold").trigger("click");
        for (const word of ["new note", "newkin", "newsource"]) expect(wrapper.html()).toContain(word);
        for (const word of ["old note", "oldkin", "oldsource"]) expect(wrapper.html()).not.toContain(word);
    });

    it("ignores other presses while it loads", async () => {
        let answer;
        const kgTree = vi.fn(() => new Promise(resolve => answer = resolve));
        const {wrapper} = show(family({moreUp: true, moreDown: true}), kgTree);
        await press(wrapper, strings.kgTreeEarlier);
        expect(wrapper.get(".kg-tree-tools").attributes("aria-busy")).toBe("true");
        await press(wrapper, strings.kgTreeLater);
        expect(kgTree).toHaveBeenCalledTimes(1);
        answer(family({moreUp: true, moreDown: true}));
        await flushPromises();
        expect(wrapper.get(".kg-tree-tools").attributes("aria-busy")).toBe("false");
    });

    it.each([
        ["nothing", async () => null],
        ["another page", async () => ({type: "unavailable", key: "tree/person:x"})],
        ["an error", async () => { throw new Error("no"); }],
    ])("keeps the page and says so when it gets %s", async (_name, answer) => {
        console.warn.mockImplementation(() => {});
        const kgTree = vi.fn(answer);
        const {wrapper} = show(family({moreUp: true}), kgTree);
        await press(wrapper, strings.kgTreeEarlier);
        expect(wrapper.get('[role="alert"]').text()).toBe(strings.kgLoadFailed);
        expect(names(wrapper)).toEqual(["x", "dad", "wife", "kid"]);
        kgTree.mockImplementation(async () => family({moreUp: true}));
        await press(wrapper, strings.kgTreeEarlier);
        expect(wrapper.find('[role="alert"]').exists()).toBe(false);
        console.warn.mockClear();
    });
});

describe("the zoom of the tree", () => {
    const zoom = wrapper => wrapper.get(".kg-tree-canvas").element.style.fontSize;

    it("goes in steps between its limits", async () => {
        const {wrapper} = show(family());
        expect(zoom(wrapper)).toBe("1em");
        await press(wrapper, strings.kgTreeZoomIn);
        expect(zoom(wrapper)).toBe("1.25em");
        for (let i = 0; i < 5; i++) await press(wrapper, strings.kgTreeZoomIn);
        expect(zoom(wrapper)).toBe("2em");
        expect(button(wrapper, strings.kgTreeZoomIn).attributes("disabled")).toBeDefined();
        for (let i = 0; i < 12; i++) await press(wrapper, strings.kgTreeZoomOut);
        expect(zoom(wrapper)).toBe("0.4em");
        expect(button(wrapper, strings.kgTreeZoomOut).attributes("disabled")).toBeDefined();
    });

    it("follows two fingers, and leaves one to scrolling", async () => {
        const {wrapper} = show(family());
        const scroll = wrapper.get(".kg-tree-scroll").element;
        const touch = (type, ...xs) => {
            const event = new Event(type, {cancelable: true, bubbles: true});
            event.touches = xs.map(x => ({clientX: x, clientY: 0}));
            scroll.dispatchEvent(event);
            return event.defaultPrevented;
        };
        touch("touchstart", 10);
        expect(touch("touchmove", 50)).toBe(false);
        touch("touchstart", 100, 200);
        expect(touch("touchmove", 75, 225)).toBe(true);
        await flushPromises();
        expect(zoom(wrapper)).toBe("1.5em");
    });
});

describe("the tree as text", () => {
    it("is rendered when opened, with labelled relations", async () => {
        const {wrapper} = show(family());
        expect(wrapper.find(".kg-tree-text").exists()).toBe(false);
        const fold = wrapper.get(".kg-fold");
        expect([fold.text(), fold.attributes("aria-expanded")]).toEqual([strings.kgTreeAsText, "false"]);
        await fold.trigger("click");
        const entries = wrapper.findAll(".kg-tree-text > li");
        expect(entries.length).toBe(4);
        expect(entries[0].findAll(".kg-label").map(text)).toEqual(["Parents", "Partners", "Children"]);
        expect(entries[0].findAll("a").map(a => a.attributes("href")))
            .toEqual(["x", "dad", "wife", "kid"].map(n => kgLink(`entity/person:${n}`)));
    });
});

describe("a large tree", () => {
    it("of 500 people is shown quickly", () => {
        const all = Array.from({length: 499}, (_, i) => `c${i}`);
        const start = performance.now();
        const {wrapper} = show(tree(["x", ...all], all.map(c => link(c, "x", "parent"))));
        expect(boxes(wrapper).length).toBe(500);
        expect(performance.now() - start).toBeLessThan(3000);
    });
});
