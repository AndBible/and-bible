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

import {describe, expect, it} from "vitest";
import {boxSize, GAP_X, layoutTree, MARGIN, MAX_BOX_W, MIN_BOX_W, PAD} from "@/utils/kg-tree-layout";
import {check, checkLayout} from "./helpers/kg-tree-check";
import treeData from "./data/knowledge-graph/tree.json";
import sample from "./data/knowledge-graph-families.json";

// Builders. A person is a key; the name is the key unless said otherwise.

const person = (key, name = key) => ({ref: {key, type: "person", name, summary: null}, gender: null});
const link = (kind, from, to, more = {}) => ({from, to, kind, role: null, seq: null, certainty: "stated", ...more});
const parent = (child, of, more) => link("parent", child, of, more);
const partner = (a, b, more) => link("partner", a, b, more);
const sibling = (a, b, more) => link("sibling", a, b, more);
const ancestor = (from, to, more) => link("ancestor", from, to, more);
const range = (count, make) => Array.from({length: count}, (_, i) => make(i));

/** The first of [keys] is the focus; [links] may be nested lists. */
function page(keys, ...links) {
    const people = keys.map(k => typeof k === "string" ? person(k) : person(...k));
    return {type: "tree", focus: people[0].ref, people, links: links.flat(Infinity)};
}

const box = (layout, key) => layout.boxes.find(b => b.key === key);

const unsure = {certainty: "uncertain"};
const bandOf = (layout, key) => [...new Set(layout.boxes.map(b => b.y + b.h / 2))].sort((a, b) => a - b).indexOf(box(layout, key).y + box(layout, key).h / 2);
const middleOf = (layout, key) => box(layout, key).x + box(layout, key).w / 2;
const xOrder = (layout, keys) => [...keys].sort((a, b) => box(layout, a).x - box(layout, b).x);
const below = (layout, upper, lower) => expect(box(layout, lower).y).toBeGreaterThan(box(layout, upper).y);
const groupsOf = layout => layout.boxes.filter(b => b.group);
/** The nets that get to somebody. */
const netsAt = (layout, key, side) => layout.nets.filter(n => n[side].has(key));
/** A parent with [count] children, in this order. */
const childrenOf = (parents, prefix, count) =>
    range(count, i => [].concat(parents).map(p => parent(`${prefix}${i}`, p, {seq: i})));
const keysOf = (prefix, count) => range(count, i => `${prefix}${i}`);

describe("family tree layout: the usual families", () => {
    it("has the partners of the focus below it, each above the children of both", () => {
        const wives = ["w1", "w2", "w3"];
        const layout = check(page(["f", ...wives, "k1", "k2", "k3"],
            wives.map((w, i) => [partner("f", w), parent(`k${i + 1}`, "f"), parent(`k${i + 1}`, w)])));
        expect(["f", ...wives, "k1"].map(k => bandOf(layout, k))).toEqual([0, 1, 1, 1, 2]);
        wives.forEach((w, i) => expect(middleOf(layout, `k${i + 1}`)).toBeCloseTo(middleOf(layout, w)));
        expect(wives.map(w => box(layout, w).isPartner)).toEqual([true, true, true]);
        expect(middleOf(layout, "f")).toBeCloseTo(middleOf(layout, "w2"));
        // One line from the partner says it: the partner hangs from the focus.
        expect([...netsAt(layout, "k1", "top")[0].bottom]).toEqual(["w1"]);
    });

    it("says it with lines from both when the partner has children with somebody else too", () => {
        const layout = check(page(["f", "w", "own", "other"],
            partner("f", "w"), parent("own", "f"), parent("own", "w"), parent("other", "w")));
        expect([...netsAt(layout, "own", "top")[0].bottom].sort()).toEqual(["f", "w"]);
        expect([...netsAt(layout, "other", "top")[0].bottom]).toEqual(["w"]);
    });

    it("joins the parents of a child who are no partners with lines of a child only", () => {
        const layout = check(page(["a", "b", "c"], parent("c", "a"), parent("c", "b")));
        expect(layout.lines.filter(l => l.kind === "partner")).toEqual([]);
        expect(box(layout, "b").isPartner).toBe(false);
        expect([...netsAt(layout, "c", "top")[0].bottom].sort()).toEqual(["a", "b"]);
    });

    it("orders children by birth, and by name when no order is known", () => {
        const born = check(page(["a", "x", "y", "z"],
            parent("x", "a"), parent("y", "a", {seq: 2}), parent("z", "a", {seq: 1})));
        expect(xOrder(born, ["x", "y", "z"])).toEqual(["z", "y", "x"]);
        const named = check(page(["a", ["k1", "Zed"], ["k2", "Amy"], ["k3", "Bob"]],
            ["k1", "k2", "k3"].map(c => parent(c, "a"))));
        expect(xOrder(named, ["k1", "k2", "k3"])).toEqual(["k2", "k3", "k1"]);
    });

    it("puts children of the person alone first, then the partners without a role, then others and co-parents", () => {
        const concubine = {role: "concubine"};
        const layout = check(page(["a", "hagar", "keturah", "sarah", "x", "k1", "k2"],
            partner("a", "hagar", concubine), partner("a", "keturah", concubine), partner("a", "sarah"),
            parent("k1", "a"), parent("k2", "a"), parent("k2", "x")));
        const order = ["k1", "sarah", "hagar", "keturah", "x"];
        expect(xOrder(layout, order)).toEqual(order);
        // As low as the children of the partners.
        expect(bandOf(layout, "k1")).toBe(bandOf(layout, "k2"));
    });

    it("puts older siblings before the focus and younger ones after", () => {
        const layout = check(page(["me", "dad", "s1", "s2", "s3"],
            parent("me", "dad", {seq: 2}), parent("s1", "dad", {seq: 3}), parent("s2", "dad", {seq: 1}), parent("s3", "dad"),
            ["s1", "s2", "s3"].map(s => sibling("me", s))));
        expect(xOrder(layout, ["me", "s1", "s2", "s3"])).toEqual(["s3", "s2", "me", "s1"]);
        expect(layout.lines.filter(l => l.kind === "sibling")).toEqual([]);
    });

    it("puts siblings on both sides when no order is known", () => {
        const all = keysOf("s", 4);
        const layout = check(page(["me", ...all], all.map(s => sibling("me", s))));
        expect(xOrder(layout, ["me", ...all]).indexOf("me")).toBe(2);
        expect(netsAt(layout, "me", "top").map(n => n.kind)).toEqual(["sibling"]);
    });

    it("centres the ancestors on the focus, however wide the rows below are", () => {
        const layout = check(page(["me", "dad", "mum", "wife", ...keysOf("c", 6)],
            parent("me", "dad"), parent("me", "mum"), partner("me", "wife"), childrenOf("me", "c", 6)));
        expect((middleOf(layout, "dad") + middleOf(layout, "mum")) / 2).toBeCloseTo(middleOf(layout, "me"));
    });

    it("draws far ancestors above all others, with dotted lines", () => {
        const layout = check(page(["me", "dad", "gran", "adam", "eve"],
            parent("me", "dad"), parent("dad", "gran"), ancestor("me", "adam"), ancestor("gran", "eve", unsure)));
        expect(["adam", "eve", "gran"].map(k => bandOf(layout, k))).toEqual([0, 0, 1]);
        expect(layout.lines.filter(l => l.dotted).length).toBeGreaterThan(0);
        expect(box(layout, "adam").below).toEqual({roles: [{role: "ancestor", of: null}], uncertain: false, uncertainOf: null});
        expect(box(layout, "eve").below.uncertain).toBe(true);
    });

    it("has a dot where four ways of one family meet, and none where others cross", () => {
        const three = check(page(["a", "c1", "c2", "c3"], ["c1", "c2", "c3"].map(c => parent(c, "a"))));
        expect(three.joints.map(j => j.x)).toEqual([middleOf(three, "a")]);
        const crossing = check(page(["me", "dad", "mum", "half"],
            parent("me", "dad"), parent("me", "mum"), parent("half", "dad"), sibling("me", "half")));
        expect(crossing.joints).toEqual([]);
    });

    it("draws every page of the example data", () => {
        const pages = treeData.type === "tree" ? [treeData] : Object.values(treeData);
        pages.forEach(p => check(p));
    });
});

describe("family tree layout: real families whose lines were misread", () => {
    it("hangs the sons of Lot from his daughters, each from his own mother", () => {
        const layout = check(sample.lot);
        const [lot, elder, younger, moab, benAmmi] =
            ["lot", "elder-daughter-of-lot", "younger-daughter-of-lot", "moab", "ben-ammi"].map(k => `person:${k}`);
        below(layout, elder, moab);
        below(layout, younger, benAmmi);
        expect([...netsAt(layout, moab, "top")[0].bottom].sort()).toEqual([elder, lot].sort());
        expect([...netsAt(layout, benAmmi, "top")[0].bottom].sort()).toEqual([lot, younger].sort());
        expect(netsAt(layout, moab, "bottom")).toEqual([]);
    });

    it("joins Abraham and Sarah around the brothers between them", () => {
        const layout = check(sample.terah);
        const couple = layout.nets.find(n => n.kind === "partner");
        expect([...couple.top, ...couple.bottom].sort()).toEqual(["person:abraham", "person:sarah"]);
    });

    it("joins Leah with Jacob and not with Rachel", () => {
        const layout = check(sample.rachelWithSiblings);
        const couples = layout.nets.filter(n => n.kind === "partner").map(n => [...n.top, ...n.bottom, ...n.side].sort());
        expect(couples.sort()).toEqual([["person:jacob", "person:leah"], ["person:jacob", "person:rachel"]]);
    });

    it("draws Sarah once, as the wife of Abraham and as a child of his father", () => {
        const layout = check(sample.abraham);
        expect(netsAt(layout, "person:sarah", "top").map(n => [n.kind, ...n.bottom]).sort())
            .toEqual([["parent", "person:terah"], ["partner", "person:abraham"]]);
    });

    // Ruth was the wife of Mahlon, for whom Boaz begot Obed.
    const levirate = focus => page([focus, ...["obed", "ruth", "boaz", "mahlon"].filter(k => k !== focus)],
        partner("ruth", "boaz"), partner("ruth", "mahlon"),
        parent("obed", "ruth"), parent("obed", "boaz"), parent("obed", "mahlon", {role: "legal"}));

    it.each(["obed", "ruth", "boaz", "mahlon"])("draws three parents of a child, around %s", focus => {
        const layout = check(levirate(focus));
        expect(box(layout, "obed").above.roles).toEqual([{role: "legal", of: "mahlon"}]);
        expect(layout.nets.filter(n => n.kind === "partner").flatMap(n => [...n.top, ...n.bottom, ...n.side]).filter(k => k !== "ruth").sort())
            .toEqual(["boaz", "mahlon"]);
    });

    it("hangs the other family of a partner from that partner", () => {
        // Herodias is the daughter of Aristobulus and the wife of his brother Antipas; Salome is of her and Philip.
        const layout = check(page(["herod", "antipas", "aristobulus", "herodias", "salome", "philip", "s0", "s1"],
            parent("antipas", "herod", {seq: 1}), parent("aristobulus", "herod", {seq: 2}), parent("herodias", "aristobulus"),
            partner("antipas", "herodias"), partner("herodias", "philip"),
            parent("salome", "herodias"), parent("salome", "philip"), parent("s0", "salome"), parent("s1", "s0")));
        ["herodias", "salome", "s0", "s1"].reduce((upper, lower) => {
            below(layout, upper, lower);
            return lower;
        });
        expect(bandOf(layout, "philip")).toBe(bandOf(layout, "herodias"));
    });

    it("hangs children from the descendant who is their other parent", () => {
        // Milcah is the daughter of Haran and the wife of his brother Nahor.
        const layout = check(page(["terah", "haran", "nahor", "milcah", ...keysOf("k", 3)],
            parent("haran", "terah", {seq: 1}), parent("nahor", "terah", {seq: 2}), parent("milcah", "haran"),
            partner("milcah", "nahor"), childrenOf(["nahor", "milcah"], "k", 3)));
        below(layout, "milcah", "k0");
    });
});

describe("family tree layout: what is uncertain", () => {
    const dashedOf = (layout, key, side) => netsAt(layout, key, side).flatMap(n => n.parts)
        .filter(p => p.points.some(q => Math.abs(q.y - box(layout, key).y - (side === "bottom" ? box(layout, key).h : 0)) < 0.01
            && q.x > box(layout, key).x && q.x < box(layout, key).x + box(layout, key).w)).map(p => p.dashed);

    it("breaks the line to a co-parent when all the children's links to them are uncertain", () => {
        const family = (...second) => check(page(["a", "x", "k1", "k2"], parent("k1", "a"), parent("k2", "a"),
            parent("k1", "x", unsure), parent("k2", "x", ...second)));
        expect(dashedOf(family(unsure), "x", "bottom")).toEqual([true]);
        expect(dashedOf(family(unsure), "a", "bottom")).toEqual([false]);
        expect(dashedOf(family(), "x", "bottom")).toEqual([false]);
    });

    it("breaks the line to a partner, and what is shared only when all of it is uncertain", () => {
        const two = (...links) => check(page(["a", "b", "c"], links));
        const one = two(partner("a", "b", unsure), partner("a", "c"));
        expect([dashedOf(one, "b", "top"), dashedOf(one, "c", "top"), dashedOf(one, "a", "bottom")]).toEqual([[true], [false], [false]]);
        const all = two(partner("a", "b", unsure), partner("a", "c", unsure));
        expect(all.lines.every(l => l.dashed)).toBe(true);
    });

    it("says which parent is the doubtful one", () => {
        const aboveKid = (...links) => box(check(page(["kid", "a", "b", "c"], links)), "kid").above;
        expect(aboveKid(parent("kid", "a"), parent("kid", "b", unsure))).toEqual({roles: [], uncertain: true, uncertainOf: "b"});
        expect(aboveKid(parent("kid", "a", unsure), parent("kid", "b", unsure)).uncertainOf).toBe(null);
        expect(aboveKid(parent("kid", "a", unsure))).toEqual({roles: [], uncertain: true, uncertainOf: null});
        // That they are brothers at all is in doubt too, so naming the parent would hide it.
        const brother = (...links) => box(check(page(["focus", "kid", "a", "b"],
            parent("focus", "a"), parent("kid", "a"), parent("kid", "b", unsure), ...links)), "kid").above;
        expect(brother(sibling("focus", "kid")).uncertainOf).toBe("b");
        expect(brother(sibling("focus", "kid", unsure)).uncertainOf).toBe(null);
    });

    it("has the role and the doubt of a partner above, where the line comes from", () => {
        const layout = check(page(["a", "b"], partner("b", "a", {...unsure, role: "concubine"})));
        expect(box(layout, "b").above).toEqual({roles: [{role: "concubine", of: null}], uncertain: true, uncertainOf: null});
        expect(box(layout, "a").above.roles).toEqual([]);
    });

    it("does not blame a parent for the doubt of a partner", () => {
        const layout = check(page(["a", "w", "x", "y"], partner("a", "w", unsure), parent("w", "x"), parent("w", "y", unsure)));
        expect(box(layout, "w").above.uncertainOf).toBe(null);
    });
});

// Terah -> Nahor, Haran; Haran -> Milcah; Nahor = Milcah. [parents] are those of K.
const milcah = (...parents) => page(["terah", "nahor", "haran", "milcah", "k"],
    parent("nahor", "terah", {seq: 1}), parent("haran", "terah", {seq: 2}), parent("milcah", "haran"), partner("nahor", "milcah"),
    parents.map(p => parent("k", p)));

describe("family tree layout: a child of one of two partners", () => {
    it("starts with a ring when the partner above is not a parent", () => {
        const both = check(milcah("nahor", "milcah"));
        const one = check(milcah("milcah"));
        expect([both.rings.length, one.rings.length]).toEqual([0, 1]);
        const milcahBox = box(one, "milcah");
        expect(one.rings[0].y).toBeGreaterThan(milcahBox.y + milcahBox.h);
        expect(Math.abs(one.rings[0].x - middleOf(one, "milcah"))).toBeLessThan(milcahBox.w / 2);
    });

    it("has the ring also when the partner stands below a parent of their own", () => {
        // Haran is born first, so Milcah hangs from him and only a long line joins her with Nahor.
        const family = (...parents) => check(page(["terah", "nahor", "haran", "milcah", "k"],
            parent("nahor", "terah", {seq: 2}), parent("haran", "terah", {seq: 1}), parent("milcah", "haran"),
            partner("nahor", "milcah"), parents.map(p => parent("k", p))));
        const one = family("milcah");
        expect([box(one, "milcah").isPartner, one.rings.length]).toEqual([false, 1]);
        expect(family("nahor", "milcah").rings).toEqual([]);
    });

    it("has a ring also beside children of both, and for children in one box", () => {
        const mixed = check(page(["f", "w", "own", "other"],
            partner("f", "w"), parent("own", "f"), parent("own", "w"), parent("other", "w")));
        expect(mixed.rings).toHaveLength(1);
        const folded = parents => check(page(["f", "w", ...keysOf("c", 9)], partner("f", "w"), childrenOf(parents, "c", 9)), {room: 200});
        expect([folded(["w"]), folded(["f", "w"])].map(l => [groupsOf(l).length, l.rings.length])).toEqual([[1, 1], [1, 0]]);
    });

    it("needs no ring when the lines come from two parents", () => {
        const layout = check(page(["f", "w", "x", "k"], partner("f", "w"), partner("w", "x"), parent("k", "w"), parent("k", "x")));
        expect(layout.rings).toEqual([]);
        expect([...netsAt(layout, "k", "top")[0].bottom].sort()).toEqual(["w", "x"]);
    });

    it("draws lines from all parents when a third one is in the tree, whose line alone would hide one", () => {
        const family = (...parents) => check(page(["f", "w", "x", "k"], partner("f", "w"), partner("w", "x"), parents.map(p => parent("k", p))));
        expect([...netsAt(family("f", "w", "x"), "k", "top")[0].bottom].sort()).toEqual(["f", "w", "x"]);
    });
});

describe("family tree layout: couples whose lines cross", () => {
    it("has a bridge where the lines of two couples cross", () => {
        // Abraham and Sarah, Nahor and Milcah, as in the tree of Terah with later generations.
        const layout = check(page(["terah", "abraham", "haran", "nahor", "sarah", "iscah", "lot", "milcah", "isaac", "k"],
            ["abraham", "haran", "nahor", "sarah"].map(c => parent(c, "terah")), ["iscah", "lot", "milcah"].map(c => parent(c, "haran")),
            partner("abraham", "sarah"), partner("milcah", "nahor"), parent("isaac", "abraham"), parent("isaac", "sarah"),
            parent("k", "milcah"), parent("k", "nahor")), {room: 340});
        expect(layout.bridges.length).toBeGreaterThan(0);
    });

    it("has none where no lines cross, and none within one family", () => {
        expect(check(page(["f", "a", "b", "c"], ["a", "b", "c"].map(w => partner("f", w)))).bridges).toEqual([]);
    });

    it("keeps the double lines of two couples that pass side by side apart", () => {
        // Two chains of couples that are joined through the same gap.
        let pairs = 0;
        let nearest = Infinity;
        for (let seed = 1; seed <= 200; seed++) {
            const keys = keysOf("n", 9);
            const layout = layoutTree(page(keys, keys.slice(1).map((k, i) => parent(k, keys[(i * seed) % (i + 1)])),
                range(4, i => partner(keys[(seed + i * 3) % 9], keys[(seed * 5 + i * 7 + 1) % 9]))));
            const upright = layout.lines.filter(l => l.kind === "partner" && l.points[0].x === l.points[1].x);
            for (const a of upright) for (const b of upright) {
                const [from, to] = [a, b].map(l => l.points.map(p => p.y).sort((m, n) => m - n));
                if (a.net >= b.net || Math.min(from[1], to[1]) - Math.max(from[0], to[0]) < 25) continue;
                pairs++;
                nearest = Math.min(nearest, Math.abs(a.points[0].x - b.points[0].x));
            }
        }
        expect(nearest).toBeGreaterThanOrEqual(8.9);
        expect(pairs).toBeGreaterThan(5);
    });
});

describe("family tree layout: what a folded group says", () => {
    const six = more => page(["f", ...keysOf("c", 6)], range(6, i => parent(`c${i}`, "f", {seq: i, ...more(i)})));
    const markOf = layout => groupsOf(layout)[0].above;

    it("leaves out a child whose link is uncertain", () => {
        const layout = check(six(i => i === 3 ? unsure : {}), {room: 200});
        expect(groupsOf(layout).map(b => b.group.people)).toEqual([["c0", "c1", "c2", "c4", "c5"]]);
        expect(box(layout, "c3").above.uncertain).toBe(true);
        expect(markOf(layout)).toEqual({roles: [], uncertain: false, uncertainOf: null});
    });

    it("says that some are uncertain when there is no room to leave them out", () => {
        const layout = check(six(i => i % 2 ? unsure : {}), {room: 110});
        expect(groupsOf(layout).map(b => b.group.people.length)).toEqual([6]);
        expect(markOf(layout)).toEqual({roles: [], uncertain: true, uncertainOf: null, some: true});
        // Not all are, so the line is whole.
        expect(layout.lines.some(l => l.dashed)).toBe(false);
    });

    it("says that all are uncertain, with a broken line", () => {
        const layout = check(six(() => unsure), {room: 110});
        expect(markOf(layout)).toEqual({roles: [], uncertain: true, uncertainOf: null});
        expect(layout.lines.every(l => l.dashed)).toBe(true);
    });

    it("has the role that all of them have, and says whose it is", () => {
        const adopted = check(six(() => ({role: "adoptive"})), {room: 110});
        expect(markOf(adopted).roles).toEqual([{role: "adoptive", of: null}]);
        const legal = check(page(["f", "w", ...keysOf("c", 5)], partner("f", "w"),
            keysOf("c", 5).flatMap(c => [parent(c, "f", {role: "legal"}), parent(c, "w")])), {room: 120});
        expect(markOf(legal).roles).toEqual([{role: "legal", of: "f"}]);
    });

    it("says which role only some have", () => {
        const layout = check(six(i => i % 2 ? {role: "adoptive"} : {}), {room: 110});
        expect(markOf(layout).roles).toEqual([{role: "adoptive", of: null, some: true}]);
    });

    it("has a box for each kind when there are many of both, which are opened together", () => {
        const input = page(["f", ...keysOf("c", 10)], range(10, i => parent(`c${i}`, "f", i < 5 ? unsure : {})));
        const layout = check(input, {room: 200});
        const groups = groupsOf(layout);
        expect(groups.map(b => [b.group.people.length, b.above.uncertain])).toEqual([[5, true], [5, false]]);
        expect(new Set(groups.map(b => b.key)).size).toBe(2);
        groups.forEach(({key}) => expect(groupsOf(check(input, {room: 200, opened: new Set([key])}))).toEqual([]));
    });

    it("stays open when there is less room, whichever box was opened", () => {
        const input = page(["f", ...keysOf("c", 10)], range(10, i => parent(`c${i}`, "f", i < 5 ? unsure : {})));
        groupsOf(check(input, {room: 200})).forEach(({key}) =>
            expect(groupsOf(check(input, {room: 110, opened: new Set([key])}))).toEqual([]));
    });

    it("has those with the same roles in one box, in whatever order they are told", () => {
        const input = page(["f", ...keysOf("c", 8)], range(8, i =>
            (i % 2 ? ["legal", "adoptive"] : ["adoptive", "legal"]).map(role => parent(`c${i}`, "f", {role}))));
        expect(groupsOf(check(input, {room: 250})).map(b => b.group.people.length)).toEqual([8]);
    });

    it("makes room for its words", () => {
        const width = text => box(check(six(() => unsure), {room: 110, markText: mark => mark.uncertain ? text : ""}), "f") && groupsOf(
            check(six(() => unsure), {room: 110, markText: mark => mark.uncertain ? text : ""}))[0].w;
        expect(width("a long description")).toBeGreaterThan(width("a"));
    });
});

describe("family tree layout: what was visible before", () => {
    const grandsons = keysOf("g", 5);
    const before = page(["f", "son", ...grandsons], parent("son", "f"), childrenOf("son", "g", 5));
    const after = page(["f", "son", ...grandsons, ...keysOf("x", 3)], parent("son", "f"), childrenOf("son", "g", 5), childrenOf("g0", "x", 3));

    it("is not folded when more is shown", () => {
        const options = {room: 345};
        expect(groupsOf(check(before, options))).toEqual([]);
        // Without knowing what was visible they would be.
        expect(groupsOf(check(after, options)).map(b => b.group.people.length)).toEqual([5]);
        const layout = check(after, {...options, kept: new Set(["f", "son", ...grandsons])});
        grandsons.forEach(g => expect(box(layout, g)).toBeDefined());
    });

    it("does not open the box beside which somebody is left out", () => {
        const input = page(["f", ...keysOf("c", 8)], range(8, i => parent(`c${i}`, "f", {seq: i, ...i === 3 ? unsure : {}})));
        const first = check(input, {room: 250});
        const visible = first.boxes.filter(b => !b.group).map(b => b.key);
        expect(visible).toEqual(["f", "c3"]);
        const layout = check(input, {room: 250, kept: new Set(visible)});
        expect(layout.boxes.map(b => b.key)).toEqual(first.boxes.map(b => b.key));
    });

    it("is not hidden by folding those from whom it hangs, and new groups are folded as before", () => {
        const input = page(["f", ...keysOf("c", 5), "w", ...keysOf("x", 6)], childrenOf("f", "c", 5), partner("c0", "w"),
            childrenOf(["c0", "w"], "x", 6));
        const layout = check(page(["top", ...input.people.map(p => p.ref.key)], parent("f", "top"), input.links),
            {room: 200, kept: new Set(["w"])});
        expect(box(layout, "w")).toBeDefined();
        expect(groupsOf(layout).map(b => b.group.people)).toEqual([keysOf("c", 5).slice(1), keysOf("x", 6)]);
    });
});

describe("the check of the drawings", () => {
    // Uncertain, certain and folded children, a role, two couples and two kinds of partners.
    const input = page(["f", "w", "v", "z", "a", "b", "d", ...keysOf("c", 5), ...keysOf("e", 4)],
        partner("f", "w", unsure), partner("f", "v", {role: "concubine"}), partner("a", "b"),
        ["a", "b"].map(k => [parent(k, "f"), parent(k, "w")]), parent("d", "f", unsure), parent("d", "w"),
        keysOf("c", 5).map(k => [parent(k, "f"), parent(k, "v", unsure)]), parent("z", "w"),
        keysOf("e", 4).map(k => parent(k, "a", {role: "adoptive"})));
    const drawn = () => layoutTree(input, {room: 220});
    const fails = change => {
        const layout = drawn();
        change(layout);
        expect(() => checkLayout(input, layout)).toThrow();
    };
    const atTopOf = (layout, line, key) => line.points.some(p => Math.abs(p.y - box(layout, key).y) < 0.01
        && p.x > box(layout, key).x && p.x < box(layout, key).x + box(layout, key).w);

    it("accepts what is drawn", () => {
        checkLayout(input, drawn());
        expect(groupsOf(drawn()).length).toBeGreaterThan(1);
    });

    it.each(["partner", "parent"])("sees when all lines of the kind %s are broken, or none", kind => {
        fails(layout => layout.lines.filter(l => l.kind === kind).forEach(l => l.dashed = true));
        fails(layout => layout.lines.filter(l => l.kind === kind).forEach(l => l.dashed = false));
    });

    it("sees one certain child with a broken line, and one uncertain child with a whole one", () => {
        for (const [key, dashed] of [["a", true], ["d", false]]) {
            fails(layout => layout.lines.filter(l => l.kind === "parent" && atTopOf(layout, l, key)).forEach(l => l.dashed = dashed));
        }
    });

    it("sees when the level lines are broken, or those between two boxes", () => {
        const isLevel = l => l.points[0].y === l.points[1].y;
        fails(layout => layout.lines.filter(isLevel).forEach(l => l.dashed = true));
        const couple = page(["p", "a", "b"], parent("a", "p"), parent("b", "p"), partner("a", "b"));
        const layout = layoutTree(couple);
        checkLayout(couple, layout);
        layout.lines.filter(l => l.kind === "partner").forEach(l => l.dashed = true);
        expect(() => checkLayout(couple, layout)).toThrow();
    });

    it("sees when marks are missing, wrong or too many", () => {
        const none = () => ({roles: [], uncertain: false, uncertainOf: null});
        fails(layout => layout.boxes.forEach(b => { b.above = none(); b.below = none(); }));
        for (const marked of drawn().boxes.filter(b => b.above.uncertain || b.above.roles.length > 0)) {
            fails(layout => layout.boxes.find(b => b.key === marked.key).above = none());
        }
        fails(layout => box(layout, "a").above = {roles: [], uncertain: true, uncertainOf: null});
        fails(layout => box(layout, "d").above.uncertainOf = "w");
        fails(layout => box(layout, "b").below = {roles: [{role: "concubine", of: null}], uncertain: false, uncertainOf: null});
    });

    it("sees a wrong word of a group", () => {
        fails(layout => groupsOf(layout)[0].group.word = "sons");
        fails(layout => groupsOf(layout).forEach(b => b.above.some = true));
        fails(layout => groupsOf(layout).forEach(b => b.above.roles.forEach(role => role.some = true)));
    });

    it("sees when a child of one partner looks like a child of both, and the other way round", () => {
        const [both, one] = [milcah("nahor", "milcah"), milcah("milcah")];
        expect(() => checkLayout(one, layoutTree(both))).toThrow();
        expect(() => checkLayout(both, layoutTree(one))).toThrow();
        expect(() => checkLayout(one, {...layoutTree(one), rings: []})).toThrow();
    });

    it("sees a crossing without a bridge, and lines that are left out without a word", () => {
        const layout = layoutTree(sample.terahLater, {room: 400});
        checkLayout(sample.terahLater, layout);
        expect(() => checkLayout(sample.terahLater, {...layout, bridges: []})).toThrow();
        fails(l => l.lines = l.lines.filter(line => line.net !== l.lines[0].net));
    });
});

describe("family tree layout: the size of it", () => {
    it("makes boxes about as wide as the names, and gives long ones more lines", () => {
        expect(boxSize("Lot").w).toBe(MIN_BOX_W);
        const long = boxSize("Nebuchadnezzar");
        expect(long.w).toBeGreaterThan(MIN_BOX_W);
        const two = boxSize("Elder daughter of Lot");
        expect(two.h).toBeGreaterThan(long.h);
        const most = boxSize("Nahshon the son of Amminadab, prince of Judah");
        expect(most.w).toBeLessThanOrEqual(MAX_BOX_W);
        expect(most.h).toBeGreaterThan(two.h);
        expect(boxSize("x".repeat(40)).w).toBe(MAX_BOX_W);
        // As it is drawn: the letters are 12.8 units high, and an "m" is nearly as wide.
        expect(boxSize("Shammua").w).toBeGreaterThanOrEqual(68);
        expect(boxSize("Amminadab").w).toBeGreaterThanOrEqual(84);
        // Vowel points take no room.
        expect(boxSize("אַבְרָהָם").w).toBe(boxSize("אברהם").w);
    });

    it("makes room for the words above a box", () => {
        const family = page(["a", "b"], partner("a", "b", {role: "concubine"}));
        const plain = check(family);
        const said = check(family, {markText: mark => mark.roles.length > 0 ? "a long description" : ""});
        expect(box(said, "b").w).toBeGreaterThan(box(plain, "b").w);
        expect(box(said, "a").w).toBe(box(plain, "a").w);
    });

    it("leaves room between rows for a finger", () => {
        const layout = check(page(["a", "b", "c"], parent("b", "a"), parent("c", "b")));
        const [a, b] = ["a", "b"].map(k => box(layout, k));
        expect(b.y - a.y - a.h).toBeGreaterThanOrEqual(2 * PAD);
        expect(b.y - a.y).toBeGreaterThanOrEqual(48);
    });

    it.each([360, 411])("shows the page of Abraham in a window of %i px, with only the sons of Keturah in one box", width => {
        const layout = check(sample.abraham, {room: width - 24});
        expect(layout.width).toBeLessThanOrEqual(width - 24);
        expect(groupsOf(layout).map(b => b.group)).toEqual([{word: "sons", people: expect.any(Array)}]);
        expect(groupsOf(layout)[0].group.people).toHaveLength(6);
        expect(layout.boxes).toHaveLength(8);
    });

    it("folds nothing where there is room, or when no room is given", () => {
        expect(groupsOf(check(sample.abraham, {room: 900}))).toEqual([]);
        expect(groupsOf(check(sample.abraham))).toEqual([]);
    });

    const twoWives = (first, second) => page(["f", "w1", "w2", ...keysOf("a", first), ...keysOf("b", second)],
        partner("f", "w1"), partner("f", "w2"), childrenOf(["f", "w1"], "a", first), childrenOf(["f", "w2"], "b", second));

    it("folds the largest groups first, and small ones never", () => {
        expect(groupsOf(check(twoWives(9, 4), {room: 400})).map(b => b.group.people.length)).toEqual([9]);
        expect(groupsOf(check(twoWives(9, 4), {room: 200})).map(b => b.group.people.length)).toEqual([9, 4]);
        expect(groupsOf(check(twoWives(3, 3), {room: 100}))).toEqual([]);
    });

    it("puts children below each other when that is enough", () => {
        const layout = check(twoWives(3, 3), {room: 200});
        expect(layout.width).toBeLessThanOrEqual(200);
        expect(new Set(keysOf("a", 3).map(k => box(layout, k).y)).size).toBeGreaterThan(1);
    });

    it("opens a folded group that the reader has opened, within the room", () => {
        const input = twoWives(12, 1);
        const [group] = groupsOf(check(input, {room: 340}));
        const layout = check(input, {room: 340, opened: new Set([group.key])});
        expect(groupsOf(layout)).toEqual([]);
        expect(layout.width).toBeLessThanOrEqual(340);
    });

    it("names a group by the sex of its people only when that of all is known", () => {
        const wordOf = genders => {
            const input = page(["f", ...keysOf("c", genders.length)], childrenOf("f", "c", genders.length));
            genders.forEach((gender, i) => input.people[i + 1].gender = gender);
            return groupsOf(check(input, {room: 100}))[0].group.word;
        };
        expect(wordOf(["m", "m", "m", "m"])).toBe("sons");
        expect(wordOf(["f", "f", "f", "f"])).toBe("daughters");
        expect(wordOf(["m", "m", "f", "m"])).toBe("children");
        expect(wordOf(["m", "m", null, "m"])).toBe("children");
        expect(wordOf([null, null, null, null])).toBe("children");
        expect(wordOf(["x", "x", "x", "x"])).toBe("children");
    });

    it("does not fold children whose parents differ, and folds those with a common third parent", () => {
        const family = third => page(["f", "w", "x", ...keysOf("c", 6)], partner("f", "w"),
            childrenOf(["f", "w"], "c", 6), third.map(c => parent(c, "x", {role: "legal"})));
        expect(groupsOf(check(family(["c0"]), {room: 250}))).toEqual([]);
        expect(groupsOf(check(family(keysOf("c", 6)), {room: 250}))).toHaveLength(1);
    });

    it("keeps the other children in view when a group is opened", () => {
        const input = twoWives(12, 5);
        const [group, ...others] = groupsOf(check(input, {room: 500}));
        expect([group.group.people.length, others]).toEqual([12, []]);
        expect(groupsOf(check(input, {room: 500, opened: new Set([group.key])}))).toEqual([]);
    });

    it("has the families of those in a folded group in it too", () => {
        const input = page(["g", "f", ...keysOf("c", 5), "wife", "grandchild"], parent("f", "g"), childrenOf("f", "c", 5),
            partner("c0", "wife"), parent("grandchild", "c0"), parent("grandchild", "wife"));
        const layout = check(input, {room: 120});
        expect(layout.boxes).toHaveLength(3);
        expect(groupsOf(layout)[0].group.people).toEqual(keysOf("c", 5));
    });

    it("does not fold the children of the focus when their families are shown, which were asked for", () => {
        const input = page(["f", ...keysOf("c", 5), ...keysOf("g", 6)], childrenOf("f", "c", 5), childrenOf("c0", "g", 6));
        const layout = check(input, {room: 200});
        keysOf("c", 5).forEach(c => expect(box(layout, c)).toBeDefined());
        expect(groupsOf(layout).map(b => b.group.people.length)).toEqual([6]);
        // A line may go around the boxes, which takes a little more.
        expect(layout.width).toBeLessThanOrEqual(215);
    });

    it("puts many siblings in lines above the focus, which stays in the middle", () => {
        const all = keysOf("s", 20);
        const layout = check(page(["me", "dad", ...all], parent("me", "dad"), all.map(s => [parent(s, "dad"), sibling("me", s)])), {room: 340});
        expect(layout.width).toBeLessThan(400);
        expect(Math.abs(middleOf(layout, "me") - layout.width / 2)).toBeLessThan(60);
        all.forEach(s => expect(box(layout, s).y).toBeLessThanOrEqual(box(layout, "me").y));
    });

    it("keeps many partners within the room", () => {
        const wives = keysOf("w", 15);
        expect(check(page(["f", ...wives], wives.map(w => partner("f", w))), {room: 340}).width).toBeLessThan(400);
    });
});

describe("family tree layout: odd and hostile data", () => {
    it("ends a circle, with everyone once", () => {
        check(page(["me", "dad"], parent("me", "dad"), parent("dad", "me")));
        check(page(["a", "b", "c"], parent("b", "a"), parent("c", "b"), parent("a", "c")));
        // Two children of one person who are the parents of each other.
        check(page(["a", "b", "c"], parent("b", "a"), parent("c", "a"), parent("b", "c"), parent("c", "b")));
    });

    it("draws several relations of the same two", () => {
        check(page(["a", "x", "y"], partner("x", "y", unsure), parent("x", "y"), parent("y", "x"), sibling("a", "x")));
    });

    it("ignores links to itself and to unknown people, and people who come twice", () => {
        const layout = check(page(["a", "b", "a"], parent("a", "a"), partner("a", "ghost"), parent("ghost", "a"), parent("b", "a")));
        expect(layout.nets).toHaveLength(1);
        expect(layout.boxes).toHaveLength(2);
    });

    it("reads only the first 5000 links", () => {
        const filler = range(4999, () => parent("a", "a"));
        expect(check(page(["a", "b"], filler, parent("b", "a"))).nets).toHaveLength(1);
        expect(check(page(["a", "b"], filler, parent("a", "a"), parent("b", "a"))).nets).toHaveLength(0);
    });

    it("takes keys that are names of object properties", () => {
        check(page(["__proto__", "constructor", "toString"], parent("__proto__", "constructor"), parent("toString", "__proto__")));
    });

    it("draws the focus alone", () => {
        const layout = check(page(["a"]));
        expect([layout.width, layout.height]).toEqual([box(layout, "a").w + 2 * MARGIN, box(layout, "a").h + 2 * MARGIN]);
    });

    it("gives an empty layout for data of the wrong shape", () => {
        for (const bad of [{}, {people: 5, links: "x"}, {people: [null, {}, {ref: {key: 3}}], links: [null]}]) {
            expect(layoutTree(bad)).toMatchObject({boxes: [], width: 2 * MARGIN});
        }
        const odd = {people: [person("a"), person("b")], links: [null, 7, {kind: "x", from: "a", to: "b"}]};
        expect(layoutTree(odd).boxes).toHaveLength(2);
    });

    it("draws people without any link to the focus below the rest", () => {
        const layout = check(page(["a", "b", "x", "y"], parent("b", "a"), partner("x", "y")));
        below(layout, "b", "x");
        expect(box(layout, "y").x - box(layout, "x").x - box(layout, "x").w).toBeCloseTo(GAP_X);
    });
});

describe("family tree layout: large trees", () => {
    const others = range(499, i => `p${i}`);
    const keys = ["me", ...others];
    const large = {
        "a chain up": others.map((k, i) => parent(keys[i], k)),
        "a chain down": others.map((k, i) => parent(k, keys[i])),
        "499 children": others.map(k => parent(k, "me")),
        "499 partners": others.map(k => partner("me", k)),
        "499 siblings": others.map(k => sibling("me", k)),
        "499 parents": others.map(k => parent("me", k)),
        "499 far ancestors": others.map(k => ancestor("me", k)),
        "dense links": range(6000, i => link(["parent", "partner", "sibling", "ancestor"][i % 7 % 4],
            keys[(i * 7919) % 500], keys[(i * 104729 + (i >> 3)) % 500])),
        "20 parents and 479 siblings": others.map((k, i) => i < 20
            ? parent("me", k)
            : [sibling("me", k), parent(k, others[i % 20]), parent(k, others[(i >> 3) % 19]), parent(k, others[(i >> 7) % 17])]),
        "479 siblings in sets of their own": others.map((k, i) => {
            if (i < 20) return parent("me", k);
            // Every sibling another set of the 20 parents: the bits of a scrambled number.
            const bits = (i * 2654435761) % 1048576;
            return [sibling("me", k), range(20, b => (bits >> b) & 1 ? parent(k, others[b]) : [])];
        }),
        "dense parents": range(5000, i => parent(keys[i % 500], keys[(i * 31 + 1 + (i >> 9)) % 500])),
    };

    it.each(Object.keys(large))("lays out %s without hanging", name => {
        const input = page(keys, large[name]);
        const start = performance.now();
        layoutTree(input);
        layoutTree(input, {room: 360});
        // Generous: a CI machine may be loaded.
        expect(performance.now() - start).toBeLessThan(10000);
        check(input);
        // Hundreds of siblings with parents of their own, in lines above each other, need more long lines than are drawn.
        check(input, {room: 360}, name.includes("479 siblings"));
    }, 60000);
});

describe("family tree layout: many long lines", () => {
    it.each([[100, 1000], [300, 2500], [500, 4500]])("lays out a chain of %i people with %i partner links in bounded time", (count, links) => {
        const keys = range(count, i => `p${i}`);
        const input = page(keys, keys.slice(1).map((k, i) => parent(keys[i], k)),
            range(links, i => partner(keys[1 + (i * 7919) % (count - 1)], keys[1 + (i * 104729 + (i >> 3)) % (count - 1)])));
        const start = performance.now();
        layoutTree(input);
        // Generous: a CI machine may be loaded.
        expect(performance.now() - start).toBeLessThan(5000);
        const layout = check(input, {}, true);
        expect(layout.lines.length).toBeLessThan(30000);
        // Only the longest chain with the most links has more than are drawn.
        expect(layout.omitted > 0).toBe(layout.nets.filter(n => n.kind === "partner").length < new Set(input.links
            .filter(l => l.kind === "partner" && l.from !== l.to).map(l => [l.from, l.to].sort().join(" "))).size);
    }, 60000);
});

describe("family tree layout: random small graphs", () => {
    function random(seed) {
        let state = seed;
        return limit => {
            state = (state * 48271) % 2147483647;
            return state % limit;
        };
    }

    it("keeps the rules for 600 of them", () => {
        for (let seed = 1; seed <= 600; seed++) {
            const next = random(seed * 977);
            const keys = range(1 + next(14), i => `n${i}`);
            const links = range(next(24), () => link(
                ["parent", "parent", "parent", "partner", "sibling", "ancestor"][next(6)],
                keys[next(keys.length)], keys[next(keys.length)],
                {certainty: next(4) === 0 ? "uncertain" : "stated", seq: next(3) === 0 ? next(5) : null,
                    role: next(5) === 0 ? ["legal", "adoptive"][next(2)] : null}));
            // Sibling links of a real page start at the focus.
            links.filter(l => l.kind === "sibling").forEach(l => l.from = keys[0]);
            try {
                check(page(keys, links), [{}, {room: 150}, {room: 350}][next(3)]);
            } catch (error) {
                throw new Error(`seed ${seed}: ${error.message}`, {cause: error});
            }
        }
    }, 60000);
});
