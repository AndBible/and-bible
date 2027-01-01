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
import TreePage from "@/components/knowledge-graph/TreePage.vue";
import {androidKey, appSettingsKey, calculatedConfigKey, configKey, stringsKey} from "@/types/constants";
import {kgLink} from "@/utils/knowledge-graph";
import {layoutTree} from "@/utils/kg-tree-layout";
import sample from "./data/knowledge-graph-families.json";

// The real layout, which one test changes to get a mark that few families have.
vi.mock("@/utils/kg-tree-layout", async importOriginal => {
    const actual = await importOriginal();
    return {...actual, layoutTree: vi.fn(actual.layoutTree)};
});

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
const provideWith = kgTree => ({
    [androidKey]: {kgTree}, [appSettingsKey]: {}, [calculatedConfigKey]: {}, [configKey]: {}, [stringsKey]: strings,
});
function show(page, kgTree = vi.fn(async () => null)) {
    const provide = provideWith(kgTree);
    const document = {id: "1", type: "knowledge-graph", key: "the-key", page};
    const wrapper = mount(KnowledgeGraphDocument, {props: {document}, global: {provide}, attachTo: window.document.body});
    return {wrapper, kgTree};
}

// jsdom does not lay anything out and has no ResizeObserver.
let observers = [];
class FakeResizeObserver {
    constructor(callback) { this.callback = callback; this.targets = []; observers.push(this); }
    observe(target) { this.targets.push(target); }
    disconnect() { this.targets = []; }
}
const resized = async () => {
    for (const o of observers) if (o.targets.length > 0) o.callback([]);
    // The page measures on the next frame.
    await new Promise(resolve => requestAnimationFrame(resolve));
    await flushPromises();
};

/**
 * A window of [width] px at the left edge; a canvas that starts at 100 px across and 300 px down, 800 px wide and 400 px
 * high at the size of the text; the focus at 500 px. What is scrolled does not move them.
 */
function geometry(width = 400) {
    const screen = {width, left: 100, top: 300, scrolled: vi.fn()};
    vi.stubGlobal("scrollBy", screen.scrolled);
    vi.stubGlobal("innerHeight", 600);
    const hidden = element => element.closest('[style*="display: none"]') !== null;
    vi.spyOn(Element.prototype, "clientWidth", "get").mockImplementation(function () {
        return hidden(this) ? 0 : screen.width;
    });
    vi.spyOn(Element.prototype, "getBoundingClientRect").mockImplementation(function () {
        if (this.classList.contains("kg-tree-canvas")) {
            const [w, h] = [800, 400].map(size => size * parseFloat(this.style.fontSize));
            return {left: screen.left, width: w, right: screen.left + w, top: screen.top, height: h, bottom: screen.top + h};
        }
        if (this.getAttribute("aria-current")) return {left: 500, width: 100, top: 0, height: 0};
        return {left: 0, width: screen.width, right: screen.width, top: screen.top, height: 400, bottom: screen.top + 400};
    });
    return screen;
}
/** From the middle of the window to the middle of the focus, with the geometry above. */
const TO_FOCUS = 550 - 200;

const scroller = wrapper => wrapper.get(".kg-tree-scroll").element;
const zoom = wrapper => wrapper.get(".kg-tree-canvas").element.style.fontSize;
const CHILDREN = Array.from({length: 12}, (_, i) => `c${i}`);
const manyChildren = (gender = null) => {
    const page = tree(["x", "w", ...CHILDREN],
        [link("x", "w", "partner"), ...CHILDREN.flatMap(c => [link(c, "x", "parent"), link(c, "w", "parent")])]);
    page.people.forEach(p => p.gender = gender);
    return page;
};
const groupOf = wrapper => wrapper.find(".kg-tree-group button");

/** [points] are numbers, all at the height 0, or pairs. */
function touch(wrapper, type, ...points) {
    const event = new Event(type, {cancelable: true, bubbles: true});
    event.touches = points.map(p => [].concat(p)).map(([x, y = 0]) => ({clientX: x, clientY: y}));
    scroller(wrapper).dispatchEvent(event);
    return event.defaultPrevented;
}

/** Collects the animation frames, to run them when the test wants. */
function frames() {
    const waiting = new Map();
    let last = 0;
    vi.stubGlobal("requestAnimationFrame", callback => { waiting.set(++last, callback); return last; });
    vi.stubGlobal("cancelAnimationFrame", id => waiting.delete(id));
    const run = async () => {
        const due = [...waiting.values()];
        waiting.clear();
        for (const callback of due) callback(0);
        await flushPromises();
    };
    return {waiting, run};
}

const boxes = wrapper => wrapper.findAll(".kg-tree-box");
const names = wrapper => boxes(wrapper).map(b => b.get(".kg-tree-name").text());
const button = (wrapper, label) =>
    wrapper.findAll(".kg-tree-tools button").find(b => (b.attributes("aria-label") ?? b.text()) === label);
const press = async (wrapper, label) => {
    await button(wrapper, label).trigger("click");
    await flushPromises();
};

beforeEach(() => {
    observers = [];
    vi.stubGlobal("ResizeObserver", FakeResizeObserver);
    vi.spyOn(console, "error");
    vi.spyOn(console, "warn");
});
afterEach(() => {
    expect(console.error).not.toHaveBeenCalled();
    expect(console.warn).not.toHaveBeenCalled();
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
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

    it("leads from a box to the tree of that person, and from the one in the middle to the page", () => {
        const {wrapper} = show(family());
        const [focus, dad] = boxes(wrapper).map(b => b.get("a.kg-tree-name"));
        expect(dad.attributes("href")).toBe(kgLink("tree/person:dad"));
        expect(dad.attributes("aria-label")).toBe("Family tree of dad");
        expect(focus.attributes("href")).toBe(kgLink("entity/person:x"));
        expect(focus.attributes("aria-label")).toBe("Open the page of x");
        expect(boxes(wrapper).map(b => b.attributes("aria-current"))).toEqual(["true", undefined, undefined, undefined]);
        expect(boxes(wrapper).map(b => b.findAll("a, button").length)).toEqual([1, 1, 1, 1]);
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

    it("draws partners with double lines, also uncertain ones, and explains them", () => {
        const {wrapper} = show(family());
        expect(wrapper.findAll(".kg-tree-lines path").map(p => p.classes().join(" "))).toEqual(["kg-double", "kg-inside", "kg-plain"]);
        expect(wrapper.findAll(".kg-tree-legend > div").map(text)).toEqual([strings.kgTreeDouble]);
        const doubtful = show(tree(["x", "w"], [link("x", "w", "partner", {certainty: "uncertain"})])).wrapper;
        expect(doubtful.find(".kg-tree-lines path.kg-double.kg-dashed").exists()).toBe(true);
        expect(doubtful.findAll(".kg-tree-legend > div").map(text)).toEqual([strings.kgTreeDouble, strings.kgTreeDashed]);
    });

    it("draws each couple with lines of its own, and a gap around the one that goes over another", async () => {
        geometry(360);
        const {wrapper} = show({...tree(["x"], []), ...sample.terahLater});
        await flushPromises();
        const paths = wrapper.findAll(".kg-tree-lines path").map(p => ({style: p.classes().join(" "), d: p.attributes("d")}));
        const {lines, bridges} = vi.mocked(layoutTree).mock.results.at(-1).value;
        const nets = [...new Set(lines.filter(l => l.kind === "partner").map(l => l.net))].sort((a, b) => a - b);
        const starts = net => lines.filter(l => l.net === net).map(l => `M${l.points[0].x} ${l.points[0].y}L`);
        const doubles = paths.filter(p => p.style === "kg-double");
        expect(doubles.length).toBe(nets.length);
        expect(paths.filter(p => p.style === "kg-inside").map(p => p.d)).toEqual(doubles.map(p => p.d));
        doubles.forEach(({d}, i) => nets.forEach((net, j) => expect(starts(net).every(start => d.includes(start))).toBe(i === j)));
        // The gap is over the lines drawn before, and under those of its own couple.
        expect(bridges.length).toBeGreaterThan(0);
        for (const {net, x, y} of bridges) {
            const at = paths.findIndex(p => p.style === "kg-gap" && p.d.includes(`M${x} ${y}h`));
            expect(at).toBe(paths.indexOf(doubles[nets.indexOf(net)]) - 1);
        }
    });

    it("marks the line of a child of one partner alone with a ring, and explains it", () => {
        const child = (...parents) => show(tree(["x", "w", "k"],
            [link("x", "w", "partner"), ...parents.map(p => link("k", p, "parent"))])).wrapper;
        const [both, one] = [child("x", "w"), child("w")];
        expect([both, one].map(w => w.findAll(".kg-tree-lines circle.kg-ring").length)).toEqual([0, 1]);
        expect(both.findAll(".kg-tree-legend > div").map(text)).toEqual([strings.kgTreeDouble]);
        expect(one.findAll(".kg-tree-legend > div").map(text)).toEqual([strings.kgTreeDouble, strings.kgTreeRing]);
        expect(one.findAll(".kg-tree-legend circle.kg-ring")).toHaveLength(1);
    });

    it("says when lines are left out, and where all relations are", () => {
        expect(show(family()).wrapper.find(".kg-tree-omitted").exists()).toBe(false);
        const real = vi.mocked(layoutTree).getMockImplementation();
        vi.mocked(layoutTree).mockImplementationOnce((page, options) => ({...real(page, options), omitted: 2}));
        const sentence = show(family()).wrapper.get(".kg-tree-omitted").text();
        expect(sentence).toBe(strings.kgTreeOmitted);
        expect(sentence).toContain(strings.kgTreeAsText);
    });

    it("has no double line for parents who are no partners", () => {
        const {wrapper} = show(tree(["x", "a", "b"], [link("x", "a", "parent"), link("x", "b", "parent")]));
        expect(wrapper.find(".kg-double").exists()).toBe(false);
        expect(wrapper.find(".kg-tree-legend").exists()).toBe(false);
    });

    it("draws a dot where lines of one family join across", () => {
        const {wrapper} = show(tree(["x", "a", "b", "c"], ["a", "b", "c"].map(c => link(c, "x", "parent"))));
        expect(wrapper.findAll(".kg-tree-lines circle").length).toBe(1);
    });

    it("has the notes before the fold of the text, not among its content", () => {
        const {wrapper} = show(family({notes: ["A remark"]}));
        expect(text(wrapper).indexOf("A remark")).toBeLessThan(text(wrapper).indexOf(strings.kgTreeAsText));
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

    const onlyBrother = () => tree(["x", "bro"], [link("x", "bro", "sibling")], {hasSiblings: true});

    it("asks by itself for the siblings of one who has only them", async () => {
        const kgTree = vi.fn(async () => onlyBrother());
        const {wrapper} = show(tree(["x"], [], {hasSiblings: true}), kgTree);
        expect(text(wrapper)).not.toContain(strings.kgTreeEmpty);
        expect(text(wrapper)).not.toContain(strings.kgTreeOnlySiblings);
        await flushPromises();
        expect(kgTree.mock.calls).toEqual([["person:x", 2, 1, true]]);
        expect(names(wrapper)).toEqual(["x", "bro"]);
        expect(button(wrapper, strings.kgTreeSiblings).attributes("aria-pressed")).toBe("true");
    });

    it("says what is hidden when the siblings of one who has only them are hidden", async () => {
        const kgTree = vi.fn(async (_key, _up, _down, siblings) => siblings ? onlyBrother() : tree(["x"], [], {hasSiblings: true}));
        const {wrapper} = show(onlyBrother(), kgTree);
        expect(text(wrapper)).not.toContain(strings.kgTreeOnlySiblings);
        await press(wrapper, strings.kgTreeSiblings);
        expect(text(wrapper)).toContain(strings.kgTreeOnlySiblings);
        expect(button(wrapper, strings.kgTreeSiblings).attributes("aria-pressed")).toBe("false");
    });

    it("keeps the button for the siblings when they cannot be read", async () => {
        const kgTree = vi.fn(async () => null);
        const {wrapper} = show(tree(["x"], [], {hasSiblings: true}), kgTree);
        await flushPromises();
        expect(kgTree).toHaveBeenCalledTimes(1);
        expect(wrapper.get('[role="alert"]').text()).toBe(strings.kgLoadFailed);
        expect(text(wrapper)).not.toContain(strings.kgTreeEmpty);
        kgTree.mockImplementation(async () => onlyBrother());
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
        const earlier = button(wrapper, strings.kgTreeEarlier);
        expect(earlier.attributes("aria-disabled")).toBe("true");
        // A disabled button would lose the focus of the keyboard.
        expect(earlier.attributes("disabled")).toBeUndefined();
    });

    it("does nothing when a button that cannot give more is pressed", async () => {
        const kgTree = vi.fn(async () => family());
        const {wrapper} = show(family({moreUp: true, moreDown: true}), kgTree);
        await press(wrapper, strings.kgTreeEarlier);
        await press(wrapper, strings.kgTreeEarlier);
        await press(wrapper, strings.kgTreeLater);
        expect(kgTree).toHaveBeenCalledTimes(1);
    });

    const withSibling = values => tree(["x", "bro"], [link("x", "bro", "sibling")], {hasSiblings: true, ...values});

    it("shows that a page opens with siblings, and keeps them when it asks for more", async () => {
        const kgTree = vi.fn(async () => withSibling());
        const {wrapper} = show(withSibling({moreUp: true, moreDown: true}), kgTree);
        expect(button(wrapper, strings.kgTreeSiblings).attributes("aria-pressed")).toBe("true");
        await press(wrapper, strings.kgTreeEarlier);
        expect(kgTree.mock.calls).toEqual([["person:x", 3, 1, true]]);
    });

    it("keeps the siblings when it asks for later generations", async () => {
        const kgTree = vi.fn(async () => withSibling());
        const {wrapper} = show(withSibling({moreDown: true}), kgTree);
        await press(wrapper, strings.kgTreeLater);
        expect(kgTree.mock.calls).toEqual([["person:x", 2, 2, true]]);
    });

    it("keeps the generations when it asks for siblings", async () => {
        const kgTree = vi.fn(async () => withSibling({up: 4, down: 3}));
        const {wrapper} = show(family({up: 4, down: 3, hasSiblings: true}), kgTree);
        await press(wrapper, strings.kgTreeSiblings);
        expect(kgTree.mock.calls).toEqual([["person:x", 4, 3, true]]);
    });

    const showTreePage = (page, kgTree) =>
        mount(TreePage, {props: {page, pageKey: "k"}, global: {provide: provideWith(kgTree)}});

    it("drops the answer for a page that is no longer shown, and can ask again", async () => {
        const answers = [];
        const kgTree = vi.fn(() => new Promise(resolve => answers.push(resolve)));
        const wrapper = showTreePage(family({moreUp: true}), kgTree);
        await press(wrapper, strings.kgTreeEarlier);
        await wrapper.setProps({page: tree(["y", "z"], [link("y", "z", "parent")], {moreUp: true})});
        expect(wrapper.get(".kg-tree-tools").attributes("aria-busy")).toBe("false");
        await press(wrapper, strings.kgTreeEarlier);
        answers[0](family({moreUp: true}));
        await flushPromises();
        expect(names(wrapper)).toEqual(["y", "z"]);
        expect(wrapper.get(".kg-tree-tools").attributes("aria-busy")).toBe("true");
    });

    it("offers on a new page only what that page has", async () => {
        const wrapper = showTreePage(family({moreUp: true, moreDown: true}), vi.fn());
        await wrapper.setProps({page: family()});
        expect(button(wrapper, strings.kgTreeEarlier)).toBeUndefined();
        expect(button(wrapper, strings.kgTreeLater)).toBeUndefined();
    });

    it("does not let a press on a button reach what is around the page", async () => {
        const {wrapper} = show(family({moreUp: true, moreDown: true, hasSiblings: true}));
        const outside = vi.fn();
        document.body.addEventListener("click", outside);
        const all = wrapper.findAll(".kg-tree-tools button");
        expect(all.length).toBe(5);
        for (const b of all) await b.trigger("click");
        await flushPromises();
        document.body.removeEventListener("click", outside);
        expect(outside).not.toHaveBeenCalled();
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
    it("goes in steps between its limits", async () => {
        const {wrapper} = show(family());
        const off = label => button(wrapper, label).attributes("aria-disabled");
        expect(zoom(wrapper)).toBe("1em");
        await press(wrapper, strings.kgZoomIn);
        expect(zoom(wrapper)).toBe("1.25em");
        for (let i = 0; i < 5; i++) await press(wrapper, strings.kgZoomIn);
        expect(zoom(wrapper)).toBe("2em");
        expect(off(strings.kgZoomIn)).toBe("true");
        for (let i = 0; i < 12; i++) await press(wrapper, strings.kgZoomOut);
        expect(zoom(wrapper)).toBe("0.4em");
        expect(off(strings.kgZoomOut)).toBe("true");
        expect(off(strings.kgZoomIn)).toBe("false");
    });

    it("keeps what is in the middle of the visible part in its place", async () => {
        const screen = geometry();
        const {wrapper} = show(family());
        await flushPromises();
        scroller(wrapper).scrollLeft = 0;
        await press(wrapper, strings.kgZoomIn);
        // 200 px is 1/8 of the canvas: 100 + 1000 / 8 is 25 px to the right of it.
        expect(scroller(wrapper).scrollLeft).toBe(25);
        // The tree is visible from 300 to 600 px, so 450 px is 3/8 of it: 300 + 500 * 3 / 8 is 37.5 px below.
        expect(screen.scrolled.mock.calls).toEqual([[0, 37.5]]);
    });

    it("follows two fingers, keeping what is between them", async () => {
        const screen = geometry();
        const animation = frames();
        const {wrapper} = show(family());
        await flushPromises();
        scroller(wrapper).scrollLeft = 0;
        touch(wrapper, "touchstart", [300, 400], [400, 400]);
        expect(touch(wrapper, "touchmove", [275, 400], [425, 400])).toBe(true);
        await animation.run();
        expect(zoom(wrapper)).toBe("1.5em");
        // 350 px is 5/16 of the canvas: 100 + 1200 * 5 / 16 is 125 px to the right of it.
        expect(scroller(wrapper).scrollLeft).toBe(125);
        // 400 px is a quarter of it down: 300 + 600 / 4 is 50 px below.
        expect(screen.scrolled.mock.calls).toEqual([[0, 50]]);
    });

    it("leaves one finger to scrolling", async () => {
        const {wrapper} = show(family());
        touch(wrapper, "touchstart", 10);
        expect(touch(wrapper, "touchmove", 50)).toBe(false);
        expect(zoom(wrapper)).toBe("1em");
    });

    it("zooms at most once per frame, to where the fingers are last", async () => {
        const animation = frames();
        const {wrapper} = show(family());
        touch(wrapper, "touchstart", 100, 200);
        touch(wrapper, "touchmove", 90, 210);
        touch(wrapper, "touchmove", 75, 225);
        expect(animation.waiting.size).toBe(1);
        expect(zoom(wrapper)).toBe("1em");
        await animation.run();
        expect(zoom(wrapper)).toBe("1.5em");
        touch(wrapper, "touchmove", 100, 200);
        await animation.run();
        expect(zoom(wrapper)).toBe("1em");
    });

    it("leaves no frame behind", () => {
        const animation = frames();
        const {wrapper} = show(family());
        touch(wrapper, "touchstart", 100, 200);
        touch(wrapper, "touchmove", 75, 225);
        wrapper.unmount();
        expect(animation.waiting.size).toBe(0);
    });
});

describe("the place and size of the tree", () => {
    it("has the focus in the middle when it opens", async () => {
        geometry();
        const {wrapper} = show(family());
        await flushPromises();
        expect(scroller(wrapper).scrollLeft).toBe(TO_FOCUS);
    });

    it("has the focus in the middle again after each new page", async () => {
        geometry();
        const {wrapper} = show(family({moreUp: true}), vi.fn(async () => family({up: 3})));
        await flushPromises();
        scroller(wrapper).scrollLeft = 0;
        await press(wrapper, strings.kgTreeEarlier);
        expect(scroller(wrapper).scrollLeft).toBe(TO_FOCUS);
    });

    it("folds a large group of children when there is no room for them", async () => {
        const shown = [];
        for (const width of [360, 1200]) {
            geometry(width);
            const {wrapper} = show(manyChildren());
            await flushPromises();
            shown.push(boxes(wrapper).length);
            wrapper.unmount();
        }
        expect(shown).toEqual([3, 14]);
    });

    it.each([["m", "12 sons"], ["f", "12 daughters"], [null, "12 children"]])("names a group of %s", async (gender, name) => {
        geometry(360);
        const {wrapper} = show(manyChildren(gender));
        await flushPromises();
        expect(groupOf(wrapper).text()).toBe(name);
    });

    it("says of a group what is true of all in it, and of some", async () => {
        geometry(360);
        const said = async values => {
            const page = manyChildren("m");
            page.links = page.links.map(l => l.to === "person:x" && l.kind === "parent" ? {...l, ...values(+l.from.slice(8))} : l);
            const {wrapper} = show(page);
            await flushPromises();
            const box = wrapper.get(".kg-tree-group");
            // They are in the label of the button, and would be read twice.
            expect(box.get(".kg-tree-mark").attributes("aria-hidden")).toBe("true");
            return [box.get(".kg-tree-mark").text().replace(/\s+/g, " "), box.get("button").attributes("aria-label"),
                box.get("button").attributes("title"), wrapper.findAll(".kg-tree-legend > div").map(text).includes(strings.kgTreeSomeMeans)];
        };
        expect(await said(() => ({role: "adoptive"})))
            .toEqual(["adoptive (x)", "12 sons, adoptive (x)", "12 sons, adoptive (x)", false]);
        // Or else it would read as if only some of them were uncertain.
        expect((await said(i => ({certainty: "uncertain", role: ["legal", "adoptive", "step", null][i % 4]})))[1])
            .toBe("12 sons, some legal (x), some adoptive (x), some step (x), uncertain (x)");
        expect(await said(i => i % 2 ? {certainty: "uncertain"} : {role: i % 4 ? "legal" : "adoptive"})).toEqual([
            "some adoptive, some legal, some uncertain", ...Array(2).fill("12 sons, some adoptive (x), some legal (x), some uncertain (x)"), true]);
    });

    it("folds nobody who was visible before more was asked for", async () => {
        geometry(360);
        const sons = CHILDREN.slice(0, 5);
        const grandchildren = ["g0", "g1", "g2"];
        const page = (...more) => tree(["x", "son", ...sons, ...more],
            [link("son", "x", "parent"), ...sons.map(c => link(c, "son", "parent")), ...more.map(g => link(g, "c0", "parent"))], {moreDown: true});
        const later = show(page(), vi.fn(async () => page(...grandchildren))).wrapper;
        await flushPromises();
        expect(names(later)).toEqual(["x", "son", ...sons]);
        await press(later, strings.kgTreeLater);
        expect(names(later)).toEqual(["x", "son", ...sons, ...grandchildren]);
        // A page that opens with all of them has them in one box.
        const opened = show(page(...grandchildren)).wrapper;
        await flushPromises();
        expect(groupOf(opened).text()).toBe("5 children");
    });

    it("still folds after a press what was folded before it", async () => {
        geometry(360);
        const {wrapper} = show({...manyChildren(), moreUp: true}, vi.fn(async () => manyChildren()));
        await flushPromises();
        await press(wrapper, strings.kgTreeEarlier);
        expect(groupOf(wrapper).exists()).toBe(true);
    });

    it("opens a group when it is pressed, and gives the keyboard to the first of them", async () => {
        geometry(360);
        const {wrapper} = show(manyChildren());
        await flushPromises();
        const outside = vi.fn();
        document.body.addEventListener("click", outside);
        await groupOf(wrapper).trigger("click");
        await flushPromises();
        document.body.removeEventListener("click", outside);
        expect(outside).not.toHaveBeenCalled();
        expect(names(wrapper)).toEqual(["x", "w", ...CHILDREN]);
        expect(document.activeElement.getAttribute("href")).toBe(kgLink("tree/person:c0"));
    });

    it("keeps a group open when more is asked for, and folds it again for another person", async () => {
        geometry(360);
        const wrapper = mount(TreePage, {
            props: {page: {...manyChildren(), moreUp: true}, pageKey: "k"}, attachTo: document.body,
            global: {provide: provideWith(vi.fn(async () => manyChildren()))},
        });
        await flushPromises();
        await groupOf(wrapper).trigger("click");
        await press(wrapper, strings.kgTreeEarlier);
        expect(groupOf(wrapper).exists()).toBe(false);
        await wrapper.setProps({page: tree(["y", "z"], [link("y", "z", "parent")])});
        await wrapper.setProps({page: manyChildren()});
        expect(groupOf(wrapper).exists()).toBe(true);
    });

    it("lists those of a folded group in the text", async () => {
        geometry(360);
        const {wrapper} = show(manyChildren());
        await flushPromises();
        await wrapper.get(".kg-fold").trigger("click");
        expect(wrapper.findAll(".kg-tree-text > li")).toHaveLength(14);
    });

    it("starts smaller to fit into the window, but not so small that it cannot be read", async () => {
        const zooms = [];
        for (const width of [1000, 190, 100]) {
            geometry(width);
            const {wrapper} = show(tree(["x", "a", "b", "c"], ["a", "b", "c"].map(c => link("x", c, "parent"))));
            await flushPromises();
            zooms.push(parseFloat(zoom(wrapper)));
            wrapper.unmount();
        }
        // The three parents take 200 units.
        expect(zooms).toEqual([1, 0.95, 0.85]);
    });

    it("tells at which side there is more", async () => {
        const screen = geometry();
        const {wrapper} = show(family());
        await flushPromises();
        const sides = () => wrapper.findAll(".kg-tree-more").map(m => m.classes()[1]);
        const at = async left => {
            screen.left = left;
            await wrapper.get(".kg-tree-scroll").trigger("scroll");
            return sides();
        };
        expect(sides()).toEqual(["kg-tree-more-right"]);
        expect(await at(-200)).toEqual(["kg-tree-more-left", "kg-tree-more-right"]);
        expect(await at(-400)).toEqual(["kg-tree-more-left"]);
        expect(wrapper.get(".kg-tree-more").attributes("aria-hidden")).toBe("true");
        screen.width = 1000;
        expect(await at(100)).toEqual([]);
    });

    it("keeps swipes to itself while it scrolls sideways, and leaves them to the page when it fits", async () => {
        const screen = geometry();
        const {wrapper} = show(family());
        await flushPromises();
        const own = () => wrapper.get(".kg-tree-name").element.closest("[data-own-gestures]")?.getAttribute("data-own-gestures");
        expect(own()).toBe("swipe");
        // At its end too: a swipe too many does not turn the page.
        screen.left = -400;
        await wrapper.get(".kg-tree-scroll").trigger("scroll");
        expect(own()).toBe("swipe");
        screen.width = 1000;
        screen.left = 100;
        await wrapper.get(".kg-tree-scroll").trigger("scroll");
        expect(own()).toBeUndefined();
    });

    it("is measured again when the window or the text changes size", async () => {
        const screen = geometry(1200);
        const {wrapper} = show(manyChildren());
        await flushPromises();
        expect(groupOf(wrapper).exists()).toBe(false);
        await press(wrapper, strings.kgZoomIn);
        scroller(wrapper).style.fontSize = "48px";
        scroller(wrapper).scrollLeft = 0;
        await resized();
        expect(groupOf(wrapper).exists()).toBe(true);
        scroller(wrapper).style.fontSize = "16px";
        await resized();
        expect(groupOf(wrapper).exists()).toBe(false);
        screen.width = 360;
        scroller(wrapper).scrollLeft = 0;
        await resized();
        expect(groupOf(wrapper).exists()).toBe(true);
        expect(scroller(wrapper).scrollLeft).not.toBe(0);
        // The zoom that the reader chose is kept.
        expect(zoom(wrapper)).toBe("1.25em");
    });

    it("stays where the reader left it when nothing has changed size", async () => {
        geometry();
        const {wrapper} = show(family());
        await flushPromises();
        await press(wrapper, strings.kgZoomIn);
        scroller(wrapper).scrollLeft = 7;
        await resized();
        expect([zoom(wrapper), scroller(wrapper).scrollLeft]).toEqual(["1.25em", 7]);
    });

    it("watches the size of the text too, and stops watching when it goes", () => {
        const {wrapper} = show(family());
        const targets = observers.flatMap(o => o.targets);
        expect(targets).toContain(scroller(wrapper));
        expect(targets).toContain(wrapper.get(".kg-tree-ruler").element);
        wrapper.unmount();
        expect(observers.flatMap(o => o.targets)).toEqual([]);
    });

    it("is not measured within the report of the observer, and not after it has gone", () => {
        const animation = frames();
        const {wrapper} = show(family());
        for (const o of observers) o.callback([]);
        expect(animation.waiting.size).toBe(1);
        wrapper.unmount();
        expect(animation.waiting.size).toBe(0);
    });

    it("is measured when it first becomes visible", async () => {
        geometry(50);
        let answer;
        const kgTree = vi.fn(() => new Promise(resolve => answer = resolve));
        const {wrapper} = show(tree(["x"], [], {hasSiblings: true}), kgTree);
        await flushPromises();
        expect(zoom(wrapper)).toBe("1em");
        answer(tree(["x", "bro"], [link("x", "bro", "sibling")], {hasSiblings: true}));
        await flushPromises();
        await resized();
        expect(zoom(wrapper)).toBe("0.85em");
    });
});

describe("the marks of the tree", () => {
    const word = wrapper => boxes(wrapper)[1].get(".kg-tree-word");
    const doubtful = () => tree(["x", "w"], [link("x", "w", "partner", {role: "concubine", certainty: "uncertain"})]);

    it("are in the title of the box, where nothing is cut off", () => {
        const title = boxes(show(doubtful()).wrapper)[1].get("a").attributes("title");
        expect(title).toBe("Family tree of w, concubinage uncertain");
    });

    it("say for whom a relation is uncertain", () => {
        const real = vi.mocked(layoutTree).getMockImplementation();
        vi.mocked(layoutTree).mockImplementationOnce((page, options) => {
            const layout = real(page, options);
            for (const box of layout.boxes) {
                for (const mark of [box.above, box.below]) if (mark.uncertain) mark.uncertainOf = "person:w";
            }
            return layout;
        });
        const {wrapper} = show(doubtful());
        expect(word(wrapper).get(".kg-uncertain").text()).toBe("uncertain (w)");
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
    // The limit is against hanging: a loaded machine can be many times slower.
    it("of 500 people is shown in bounded time", {timeout: 30000}, () => {
        const all = Array.from({length: 499}, (_, i) => `c${i}`);
        const {wrapper} = show(tree(["x", ...all], all.map(c => link(c, "x", "parent"))));
        expect(boxes(wrapper).length).toBe(500);
    });
});
