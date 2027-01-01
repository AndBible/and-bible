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
import {BOX_H, BOX_W, GAP_X, layoutTree, MARGIN} from "@/utils/kg-tree-layout";
import {Ports} from "@/utils/kg-tree-connect";
import treeData from "./data/knowledge-graph/tree.json";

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

// Invariants

const inside = (v, low, high) => v > low + 0.001 && v < high - 0.001;

function onEdge(point, b) {
    const within = point.x >= b.x - 0.001 && point.x <= b.x + b.w + 0.001 && point.y >= b.y - 0.001 && point.y <= b.y + b.h + 0.001;
    return within && !(inside(point.x, b.x, b.x + b.w) && inside(point.y, b.y, b.y + b.h));
}

const segments = points => points.slice(1).map((end, i) => [points[i], end]);

function onSegment(point, [a, b]) {
    return point.x >= Math.min(a.x, b.x) - 0.001 && point.x <= Math.max(a.x, b.x) + 0.001
        && point.y >= Math.min(a.y, b.y) - 0.001 && point.y <= Math.max(a.y, b.y) + 0.001;
}

function crossesBox([a, b], target) {
    if (a.x === b.x) {
        return inside(a.x, target.x, target.x + target.w)
            && Math.max(Math.min(a.y, b.y), target.y) < Math.min(Math.max(a.y, b.y), target.y + target.h) - 0.001;
    }
    if (a.y === b.y) {
        return inside(a.y, target.y, target.y + target.h)
            && Math.max(Math.min(a.x, b.x), target.x) < Math.min(Math.max(a.x, b.x), target.x + target.w) - 0.001;
    }
    return false;
}

/** Compared with a grid, so that thousands of boxes are checked quickly. */
function expectNoOverlap(boxes) {
    const cells = new Map();
    const bad = [];
    for (const b of boxes) {
        for (let cx = Math.floor(b.x / 200); cx <= Math.floor((b.x + b.w) / 200); cx++) {
            for (let cy = Math.floor(b.y / 200); cy <= Math.floor((b.y + b.h) / 200); cy++) {
                const cell = cells.get(`${cx},${cy}`) ?? [];
                for (const o of cell) {
                    if (b.x < o.x + o.w && o.x < b.x + b.w && b.y < o.y + o.h && o.y < b.y + b.h) bad.push([b.key, o.key]);
                }
                cell.push(b);
                cells.set(`${cx},${cy}`, cell);
            }
        }
    }
    expect(bad).toEqual([]);
}

const pairKey = (kind, from, to) => JSON.stringify([kind, from, to]);

/** Each link that counts has one line; only a sibling link of two with a common parent may have none. */
function expectOneLinePerLink(input, layout) {
    const keys = new Set(input.people.map(p => p.ref.key));
    const lines = new Map();
    for (const line of layout.lines) {
        for (const from of line.from) {
            for (const to of line.to) {
                const id = pairKey(line.kind, from, to);
                lines.set(id, (lines.get(id) ?? 0) + 1);
            }
        }
    }
    const parents = new Map();
    const counted = input.links.slice(0, 5000).filter(l => keys.has(l.from) && keys.has(l.to) && l.from !== l.to);
    for (const l of counted.filter(l => l.kind === "parent")) {
        if (!parents.has(l.from)) parents.set(l.from, new Set());
        parents.get(l.from).add(l.to);
    }
    const bad = [];
    for (const l of counted) {
        const both = l.kind === "partner" || l.kind === "sibling";
        const count = (lines.get(pairKey(l.kind, l.from, l.to)) ?? 0)
            + (both ? lines.get(pairKey(l.kind, l.to, l.from)) ?? 0 : 0);
        const shared = l.kind === "sibling" && [...parents.get(l.from) ?? []].some(p => parents.get(l.to)?.has(p));
        if (count !== 1 && !(shared && count === 0)) bad.push([l.kind, l.from, l.to, count]);
    }
    expect(bad).toEqual([]);
}

/**
 * A straight line, which may pass behind others: from box to box, or the one arrow that stands for several children,
 * which ends at their lane.
 */
function isCross(line, boxes) {
    const own = [...line.from, ...line.to].map(k => boxes.get(k));
    return line.points.length === 2 && (line.from.length > 1 || line.points.every(e => own.some(b => onEdge(e, b))));
}

const exact = v => Math.round(v * 1000);

/** Which of [parts] touch: a corner or end of one lies on the other. Also whether an end of one part does. */
function touching(parts) {
    const rows = new Map();
    const columns = new Map();
    const add = (map, at, entry) => map.has(at) ? map.get(at).push(entry) : map.set(at, [entry]);
    parts.forEach((part, i) => segments(part.points).forEach(segment => {
        const [a, b] = segment;
        if (a.x === b.x) add(columns, exact(a.x), {i, segment});
        if (a.y === b.y) add(rows, exact(a.y), {i, segment});
    }));
    const parent = parts.map((_, i) => i);
    const find = i => parent[i] === i ? i : parent[i] = find(parent[i]);
    const others = (point, i) => [...columns.get(exact(point.x)) ?? [], ...rows.get(exact(point.y)) ?? []]
        .filter(other => other.i !== i && onSegment(point, other.segment));
    parts.forEach((part, i) => part.points.forEach(point => others(point, i).forEach(o => parent[find(o.i)] = find(i))));
    return {find, others};
}

/** The boxes that the point is on the edge of. */
function boxFinder(boxes) {
    const cells = new Map();
    for (const b of boxes) {
        for (let cx = Math.floor(b.x / 200); cx <= Math.floor((b.x + b.w) / 200); cx++) {
            for (let cy = Math.floor(b.y / 200); cy <= Math.floor((b.y + b.h) / 200); cy++) {
                const id = `${cx},${cy}`;
                cells.has(id) ? cells.get(id).push(b) : cells.set(id, [b]);
            }
        }
    }
    return p => (cells.get(`${Math.floor(p.x / 200)},${Math.floor(p.y / 200)}`) ?? []).filter(b => onEdge(p, b));
}

const endsOf = part => [part.points[0], part.points[part.points.length - 1]];

/**
 * Lines run outside the boxes. Along the parts that it touches, each line gets to the box of everyone that it is of,
 * and no trunk has a loose end.
 */
function expectLinesConnected(layout) {
    const boxes = new Map(layout.boxes.map(b => [b.key, b]));
    const parts = [...layout.trunks, ...layout.lines.filter(l => !isCross(l, boxes))];
    const {find, others} = touching(parts);
    const boxesAt = boxFinder(layout.boxes);
    const reached = new Map();
    parts.forEach((part, i) => endsOf(part).forEach(end => boxesAt(end).forEach(b => {
        const id = find(i);
        reached.has(id) ? reached.get(id).add(b.key) : reached.set(id, new Set([b.key]));
    })));
    const bad = [];
    parts.forEach((part, i) => {
        if (part.from === undefined) {
            const loose = endsOf(part).filter(end => boxesAt(end).length === 0 && others(end, i).length === 0);
            if (loose.length > 0) bad.push(["loose end of a trunk", loose]);
        } else if (![...part.from, ...part.to].every(key => reached.get(find(i))?.has(key))) {
            bad.push(["does not get there", part.from, part.to]);
        }
    });
    expect(bad.slice(0, 5)).toEqual([]);
    const straight = [...layout.trunks, ...layout.lines.filter(l => !isCross(l, boxes))].flatMap(l => segments(l.points));
    // Checked on smaller trees only: it compares every part with every box.
    if (layout.boxes.length * straight.length < 2e6) {
        expect(straight.flatMap(s => layout.boxes.filter(b => crossesBox(s, b)).map(b => [s, b.key]))).toEqual([]);
    }
}

/** A line is broken when one of its links is uncertain, and dotted to a far ancestor. */
function expectLineStyles(input, layout) {
    const unsure = new Set(input.links.slice(0, 5000)
        .filter(l => l.certainty === "uncertain")
        .flatMap(l => l.kind === "partner" || l.kind === "sibling"
            ? [pairKey(l.kind, l.from, l.to), pairKey(l.kind, l.to, l.from)]
            : [pairKey(l.kind, l.from, l.to)]));
    const wrong = layout.lines.filter(line => {
        const dotted = line.kind === "ancestor";
        const dashed = !dotted && line.from.some(from => line.to.some(to => unsure.has(pairKey(line.kind, from, to))));
        return line.dotted !== dotted || line.dashed !== dashed;
    });
    expect(wrong.slice(0, 5)).toEqual([]);
}

/**
 * No two parts run on top of each other: it would show a relation that is not there. Only the lines of one kind from
 * one person may (their far ancestors). Straight lines from box to box are left out: they start at the middle of an
 * edge, so that those of one row of boxes all have the same height.
 */
function expectNoSharedStretch(layout) {
    const boxes = new Map(layout.boxes.map(b => [b.key, b]));
    const straight = new Map();
    const add = (points, owner) => segments(points).forEach(([a, b]) => {
        const along = a.x === b.x ? "y" : a.y === b.y ? "x" : null;
        if (!along || a[along] === b[along]) return;
        const id = along === "y" ? `x=${a.x}` : `y=${a.y}`;
        if (!straight.has(id)) straight.set(id, []);
        straight.get(id).push({start: Math.min(a[along], b[along]), end: Math.max(a[along], b[along]), owner});
    });
    layout.trunks.forEach((t, i) => add(t.points, `trunk ${i}`));
    layout.lines.filter(l => !isCross(l, boxes)).forEach(l => add(l.points, `${l.kind} ${l.from}`));
    const bad = [];
    for (const [id, parts] of straight) {
        parts.sort((a, b) => a.start - b.start);
        // The two that reach furthest with different owners are enough to compare with.
        let reach = [];
        for (const part of parts) {
            const other = reach.find(r => r.owner !== part.owner && r.end > part.start + 0.001);
            if (other) bad.push([id, other.owner, part.owner]);
            const own = reach.find(r => r.owner === part.owner);
            if (own) own.end = Math.max(own.end, part.end);
            else reach.push({...part});
            reach = reach.sort((a, b) => b.end - a.end).slice(0, 2);
        }
    }
    expect(bad).toEqual([]);
}

const samePoint = (a, b) => Math.abs(a.x - b.x) < 0.001 && Math.abs(a.y - b.y) < 0.001;

/**
 * Joints are exactly the places where one line goes on to both sides and another up and down from it: four ways that
 * belong together. Unrelated lines only cross, and get none.
 */
function expectJoints(layout) {
    const boxes = new Map(layout.boxes.map(b => [b.key, b]));
    const all = [...layout.trunks, ...layout.lines.filter(l => !isCross(l, boxes))].flatMap(p => segments(p.points));
    const upright = all.filter(([a, b]) => a.x === b.x && a.y !== b.y);
    const level = all.filter(([a, b]) => a.y === b.y && a.x !== b.x);
    const isJoint = p => upright.some(([a, b]) => (samePoint(a, p) && b.y < p.y) || (samePoint(b, p) && a.y < p.y))
        && upright.some(([a, b]) => (samePoint(a, p) && b.y > p.y) || (samePoint(b, p) && a.y > p.y))
        && [-0.01, 0.01].every(side => level.some(s => onSegment({x: p.x + side, y: p.y}, s)));
    const id = p => `${Math.round(p.x * 100)} ${Math.round(p.y * 100)}`;
    // Comparing every end with every part is too slow for the largest trees.
    if (all.length > 1500) return;
    const expected = new Set(upright.flat().filter(isJoint).map(id));
    expect(layout.joints.map(id).sort()).toEqual([...expected].sort());
}

/** Straight lines from box to box do not hide each other, and those of parents point from the parent to the child. */
function expectCrossLines(layout) {
    const boxes = new Map(layout.boxes.map(b => [b.key, b]));
    const cross = layout.lines.filter(l => isCross(l, boxes));
    const places = cross.map(l => l.points.map(p => `${p.x},${p.y}`).sort().join(" "));
    expect(new Set(places).size).toBe(places.length);
    expect(layout.lines.filter(l => l.arrow !== (l.kind === "parent" && isCross(l, boxes)))).toEqual([]);
    for (const line of layout.lines.filter(l => l.arrow)) {
        expect(onEdge(line.points[0], boxes.get(line.to[0]))).toBe(true);
        if (line.from.length === 1) expect(onEdge(line.points[1], boxes.get(line.from[0]))).toBe(true);
        else expectAtLaneOf(layout, line);
    }
}

/** The arrow for several children ends on a level trunk of theirs, which leads to each of them. */
function expectAtLaneOf(layout, arrow) {
    const boxes = new Map(layout.boxes.map(b => [b.key, b]));
    const parts = [...layout.trunks, ...layout.lines.filter(l => !isCross(l, boxes))];
    const {find} = touching(parts);
    const end = arrow.points[1];
    const lane = layout.trunks.findIndex(t => segments(t.points).some(s => s[0].y === s[1].y && onSegment(end, s)));
    expect(lane).toBeGreaterThanOrEqual(0);
    const ofChildren = parts.filter((part, i) => part.from?.length === 1 && arrow.from.includes(part.from[0])
        && part.kind === "parent" && find(i) === find(lane));
    expect(ofChildren.map(l => l.from[0]).sort()).toEqual([...arrow.from].sort());
}

function check(input, opts) {
    const layout = layoutTree(input, opts);
    const keys = [...new Set(input.people.map(p => p.ref.key))];
    expect(layout.boxes.map(b => b.key).sort()).toEqual([...keys].sort());
    expectNoOverlap(layout.boxes);
    const points = [
        ...layout.boxes.flatMap(b => [{x: b.x, y: b.y}, {x: b.x + b.w, y: b.y + b.h}]),
        ...layout.lines.flatMap(l => l.points),
        ...layout.trunks.flatMap(t => t.points),
    ];
    expect(points.filter(p => !(p.x >= 0 && p.y >= 0 && p.x <= layout.width && p.y <= layout.height))).toEqual([]);
    expect(Number.isFinite(layout.width) && Number.isFinite(layout.height)).toBe(true);
    expectOneLinePerLink(input, layout);
    expectLinesConnected(layout);
    expectLineStyles(input, layout);
    expectNoSharedStretch(layout);
    expectJoints(layout);
    expectCrossLines(layout);
    return layout;
}

const rowsOf = (layout, keys) => keys.map(k => box(layout, k).row);
const xOrder = (layout, keys) => [...keys].sort((a, b) => box(layout, a).x - box(layout, b).x);

describe("family tree layout: the usual families", () => {
    const children = ["c1", "c2", "c3"];
    const family = page(["a", "b", ...children], partner("a", "b"),
        children.map((c, i) => [parent(c, "a", {seq: i + 1}), parent(c, "b")]));

    it("draws a couple with three children, one line for each child", () => {
        const layout = check(family);
        expect(rowsOf(layout, ["a", "b", ...children])).toEqual([0, 0, 1, 1, 1]);
        expect(xOrder(layout, children)).toEqual(children);
        expect(box(layout, "a").x).toBeLessThan(box(layout, "b").x);
        expect(box(layout, "a").isFocus).toBe(true);
        const childLines = layout.lines.filter(l => l.kind === "parent");
        expect(childLines.map(l => l.to)).toEqual([["a", "b"], ["a", "b"], ["a", "b"]]);
        expect(box(layout, "a").w).toBe(BOX_W);
        expect(box(layout, "a").h).toBe(BOX_H);
        expect(Math.min(...layout.boxes.map(b => b.x))).toBe(MARGIN);
        expect(Math.min(...layout.boxes.map(b => b.y))).toBe(MARGIN);
    });

    it("keeps the children of each of three partners under that partner", () => {
        const partners = ["w1", "w2", "w3"];
        const kids = partners.flatMap(w => [`${w}a`, `${w}b`]);
        const layout = check(page(["f", ...partners, ...kids], partners.map(w => [
            partner("f", w), parent(`${w}a`, "f"), parent(`${w}a`, w), parent(`${w}b`, "f"), parent(`${w}b`, w),
        ])));
        expect(xOrder(layout, kids)).toEqual(kids);
        for (const w of partners) {
            const centre = (box(layout, `${w}a`).x + box(layout, `${w}b`).x) / 2;
            expect(box(layout, w).x).toBeCloseTo(centre);
        }
    });

    it("wraps twelve children into two rows of six", () => {
        const kids = range(12, i => `c${String(i).padStart(2, "0")}`);
        const layout = check(page(["a", ...kids], kids.map((c, i) => parent(c, "a", {seq: i}))));
        const ys = [...new Set(kids.map(c => box(layout, c).y))];
        expect(ys.length).toBe(2);
        expect(kids.filter(c => box(layout, c).y === ys[0])).toEqual(kids.slice(0, 6));
        expect(rowsOf(layout, kids)).toEqual(kids.map(() => 1));
    });

    it("orders children by name when no birth order is known", () => {
        const layout = check(page(["a", ["k1", "Zed"], ["k2", "Amy"], ["k3", "Bob"]],
            ["k1", "k2", "k3"].map(c => parent(c, "a"))));
        expect(xOrder(layout, ["k1", "k2", "k3"])).toEqual(["k2", "k3", "k1"]);
    });

    it("puts children without a birth order after the others", () => {
        const layout = check(page(["a", "x", "y", "z"],
            parent("x", "a"), parent("y", "a", {seq: 2}), parent("z", "a", {seq: 1})));
        expect(xOrder(layout, ["x", "y", "z"])).toEqual(["z", "y", "x"]);
    });

    it("draws parents above, and siblings on the other side than partners", () => {
        const layout = check(page(["me", "dad", "mum", "wife", "bro"],
            parent("me", "dad"), parent("me", "mum"), parent("bro", "dad"), parent("bro", "mum"),
            partner("me", "wife"), partner("dad", "mum"), sibling("me", "bro")));
        expect(rowsOf(layout, ["dad", "mum", "me", "wife", "bro"])).toEqual([-1, -1, 0, 0, 0]);
        expect(xOrder(layout, ["bro", "me", "wife"])).toEqual(["bro", "me", "wife"]);
        expect(layout.lines.filter(l => l.kind === "sibling")).toEqual([]);
    });

    it("puts the siblings right beside the focus, however wide the rows below are", () => {
        const kids = range(6, i => `c${i}`);
        const layout = check(page(["me", "dad", "bro", "sis", "wife", ...kids],
            parent("me", "dad"), parent("bro", "dad"), parent("sis", "dad"), partner("me", "wife"),
            sibling("me", "bro"), sibling("me", "sis"),
            kids.map(c => parent(c, "me"))));
        expect(box(layout, "bro").x + BOX_W + GAP_X).toBe(box(layout, "sis").x);
        expect(box(layout, "sis").x + BOX_W + GAP_X).toBe(box(layout, "me").x);
        expect(Math.min(...kids.map(c => box(layout, c).x))).toBeLessThan(box(layout, "sis").x);
    });

    it("keeps the lines of a parent's many families apart", () => {
        const mothers = range(12, i => `w${i}`);
        const kids = mothers.map((_, i) => `k${i}`);
        // The focus and eleven half-siblings, each from another mother.
        check(page([...kids, "dad", ...mothers], kids.map((k, i) => [parent(k, "dad"), parent(k, mothers[i])]),
            kids.slice(1).map(k => sibling("k0", k))));
    });

    it("centres the ancestors on the focus, however wide the rows below are", () => {
        const kids = range(6, i => `c${i}`);
        const layout = check(page(["me", "dad", "mum", "wife", ...kids],
            parent("me", "dad"), parent("me", "mum"), partner("me", "wife"), kids.map(c => parent(c, "me"))));
        expect((box(layout, "dad").x + box(layout, "mum").x) / 2).toBeCloseTo(box(layout, "me").x);
    });

    it("puts partners without a role first, and co-parents likewise after them", () => {
        const concubine = {role: "concubine"};
        const layout = check(page(["abraham", "hagar", "keturah", "sarah", "x", "y", "k1", "k2"],
            partner("abraham", "hagar", concubine), partner("abraham", "keturah", concubine),
            partner("abraham", "sarah"),
            parent("k1", "abraham", {seq: 1}), parent("k1", "x", {role: "legal"}),
            parent("k2", "abraham", {seq: 2}), parent("k2", "y")));
        expect(xOrder(layout, ["abraham", "sarah", "hagar", "keturah", "y", "x"]))
            .toEqual(["abraham", "sarah", "hagar", "keturah", "y", "x"]);
    });

    it("marks the partner who is beside the person, whichever way the link is written", () => {
        const layout = check(page(["a", "c", "d"], parent("c", "a"), partner("d", "c", {role: "concubine"})));
        expect(box(layout, "d").below.roles).toEqual([{role: "concubine", of: null}]);
        expect(box(layout, "c").below.roles).toEqual([]);
    });

    it("says whose a role is when the child has more than one parent", () => {
        const two = check(page(["jesus", "joseph", "mary"],
            parent("jesus", "joseph", {role: "legal"}), parent("jesus", "mary")));
        expect(box(two, "jesus").above.roles).toEqual([{role: "legal", of: "joseph"}]);
        const one = check(page(["jesus", "joseph"], parent("jesus", "joseph", {role: "legal"})));
        expect(box(one, "jesus").above.roles).toEqual([{role: "legal", of: null}]);
    });

    it("keeps two straight lines between the same two apart", () => {
        const layout = check(page(["a", "x", "y"],
            partner("x", "y", {certainty: "uncertain"}), parent("x", "y"), parent("y", "x")));
        expect(layout.lines).toHaveLength(3);
    });

    it("puts a joint where four ways of one family meet", () => {
        const wives = ["w1", "w2", "w3"];
        const layout = check(page(["f", ...wives, "c1", "c2", "c3"], wives.map((w, i) =>
            [partner("f", w), parent(`c${i + 1}`, "f"), parent(`c${i + 1}`, w)])));
        const middleOf = key => box(layout, key).x + BOX_W / 2;
        // The last partner's line only turns.
        expect(layout.joints.map(j => j.x).sort((a, b) => a - b)).toEqual([middleOf("w1"), middleOf("w2")]);
        const straight = check(page(["a", "c1", "c2", "c3"], ["c1", "c2", "c3"].map(c => parent(c, "a"))));
        expect(straight.joints).toHaveLength(1);
        expect(straight.joints[0].x).toBe(box(straight, "a").x + BOX_W / 2);
    });

    it("puts no joint where unrelated lines cross", () => {
        const layout = check(page(["me", "dad", "mum", "half"],
            parent("me", "dad"), parent("me", "mum"), parent("half", "dad"), sibling("me", "half")));
        const parts = [...layout.trunks, ...layout.lines].flatMap(p => p.points.slice(1).map((b, i) => [p.points[i], b]));
        const crossings = parts.filter(([a, b]) => a.x === b.x).flatMap(([a, b]) => parts
            .filter(([c, d]) => c.y === d.y && c.y > Math.min(a.y, b.y) && c.y < Math.max(a.y, b.y)
                && a.x > Math.min(c.x, d.x) && a.x < Math.max(c.x, d.x))
            .map(([c]) => ({x: a.x, y: c.y})));
        expect(crossings.length).toBeGreaterThan(0);
        expect(layout.joints.filter(j => crossings.some(c => samePoint(c, j)))).toEqual([]);
    });

    it("draws grandchildren with partners and co-parents", () => {
        const layout = check(page(["a", "b", "c", "d", "e", "g1", "g2"],
            partner("a", "b"), parent("c", "a"), parent("c", "b"), partner("c", "d"),
            parent("g1", "c"), parent("g1", "d"), parent("g2", "c"), parent("g2", "e")));
        expect(rowsOf(layout, ["c", "d", "e", "g1", "g2"])).toEqual([1, 1, 1, 2, 2]);
        expect(layout.lines.find(l => l.from[0] === "g2").to).toEqual(["c", "e"]);
    });

    it("draws a child of two people who are no partners", () => {
        const layout = check(page(["a", "b", "c"], parent("c", "a"), parent("c", "b")));
        expect(layout.lines).toHaveLength(1);
        expect(layout.lines[0].to).toEqual(["a", "b"]);
    });

    it("draws the third parent with a line of its own", () => {
        const layout = check(page(["kid", "father", "mother", "legal"],
            parent("kid", "father"), parent("kid", "mother"), parent("kid", "legal", {role: "legal"})));
        expect(box(layout, "kid").above).toEqual({roles: [{role: "legal", of: "legal"}], uncertain: false, uncertainOf: null});
        expect(rowsOf(layout, ["father", "mother", "legal"])).toEqual([-1, -1, -1]);
        const down = check(page(["father", "mother", "legal", "kid"],
            parent("kid", "father"), parent("kid", "mother"), parent("kid", "legal", {role: "legal"})));
        expect(down.lines.filter(l => l.from[0] === "kid").flatMap(l => l.to).sort()).toEqual(["father", "legal", "mother"]);
    });

    it("draws a partner who is a half-sister once", () => {
        const layout = check(page(["abraham", "terah", "sarah", "isaac"],
            parent("abraham", "terah"), parent("sarah", "terah"), partner("abraham", "sarah"),
            sibling("abraham", "sarah", {role: "half-sibling"}), parent("isaac", "abraham"), parent("isaac", "sarah")));
        expect(rowsOf(layout, ["terah", "sarah", "isaac"])).toEqual([-1, 0, 1]);
        expect(box(layout, "sarah").above.roles).toEqual([{role: "half-sibling", of: null}]);
        // Their father's lines say it already: no line of its own, which would pass behind others.
        expect(layout.lines.filter(l => l.kind === "sibling")).toEqual([]);
    });

    it("joins a partner who is a sibling without a known parent from above", () => {
        const layout = check(page(["a", "w", "s"], partner("a", "w"), partner("a", "s"), sibling("a", "s")));
        const line = layout.lines.find(l => l.kind === "sibling");
        expect(line.points[line.points.length - 1].y).toBe(box(layout, "s").y);
        expect(line.points[0].y).toBeLessThan(box(layout, "s").y);
    });

    it("draws a person who is both partner and cousin once", () => {
        check(page(["me", "dad", "gran", "uncle", "cousin", "child"],
            parent("me", "dad"), parent("dad", "gran"), parent("uncle", "gran"), parent("cousin", "uncle"),
            partner("me", "cousin"), parent("child", "me"), parent("child", "cousin")));
    });

    it("draws half-siblings under their own sets of parents", () => {
        const layout = check(page(["me", "dad", "mum", "step", "half"],
            parent("me", "dad"), parent("me", "mum"), parent("half", "dad"), parent("half", "step"),
            sibling("me", "half", {role: "half-sibling"})));
        const ofMe = layout.lines.find(l => l.from[0] === "me");
        const ofHalf = layout.lines.find(l => l.from[0] === "half");
        expect(ofMe.points[0].y).not.toBe(ofHalf.points[0].y);
        expect(box(layout, "half").above.roles).toEqual([{role: "half-sibling", of: null}]);
    });

    it("joins stored siblings without parents by a line", () => {
        const layout = check(page(["me", "s1", "s2"], sibling("me", "s1"), sibling("me", "s2", {certainty: "uncertain"})));
        expect(layout.lines.map(l => l.kind)).toEqual(["sibling", "sibling"]);
        expect(layout.lines.map(l => l.dashed)).toEqual([false, true]);
        expect(box(layout, "s2").above.uncertain).toBe(true);
        expect(rowsOf(layout, ["s1", "s2"])).toEqual([0, 0]);
    });

    it("draws far ancestors of the focus and of a grandparent with dotted lines", () => {
        const layout = check(page(["me", "dad", "gran", "adam", "eve"],
            parent("me", "dad"), parent("dad", "gran"), ancestor("me", "adam"),
            ancestor("gran", "eve", {certainty: "uncertain"})));
        expect(rowsOf(layout, ["adam", "eve"])).toEqual([-3, -3]);
        const lines = layout.lines.filter(l => l.kind === "ancestor");
        expect(lines.map(l => [l.dotted, l.dashed])).toEqual([[true, false], [true, false]]);
        expect(box(layout, "adam").below).toEqual({roles: [{role: "ancestor", of: null}], uncertain: false, uncertainOf: null});
        expect(box(layout, "eve").below).toEqual({roles: [{role: "ancestor", of: null}], uncertain: true, uncertainOf: null});
    });

    it("dashes uncertain lines, and the trunk when all of them are", () => {
        const unsure = {certainty: "uncertain"};
        const layout = check(page(["a", "b", "c1", "c2"], partner("a", "b", {...unsure, role: "concubine"}),
            parent("c1", "a", unsure), parent("c2", "a", unsure)));
        expect(layout.lines.every(l => l.dashed)).toBe(true);
        expect(layout.trunks.every(t => t.dashed)).toBe(true);
        expect(box(layout, "b").below).toEqual({roles: [{role: "concubine", of: null}], uncertain: true, uncertainOf: null});
    });

    it("draws the trunk of children solid when only some of them are uncertain", () => {
        const layout = check(page(["a", "c1", "c2"], parent("c1", "a", {certainty: "uncertain"}), parent("c2", "a")));
        expect(layout.trunks.map(t => t.dashed)).toEqual(layout.trunks.map(() => false));
    });

    it("draws the lane of the partners solid unless all of them are uncertain", () => {
        const unsure = {certainty: "uncertain"};
        const laneOf = links => check(page(["a", "b", "c"], links)).trunks.map(t => t.dashed);
        expect(laneOf([partner("a", "b", unsure), partner("a", "c")])).toEqual([false]);
        expect(laneOf([partner("a", "b"), partner("a", "c", unsure)])).toEqual([false]);
        expect(laneOf([partner("a", "b", unsure), partner("a", "c", unsure)])).toEqual([true]);
    });

    it("says which parent is the doubtful one", () => {
        const unsure = {certainty: "uncertain"};
        const aboveKid = (...links) => box(check(page(["kid", "a", "b", "c"], links)), "kid").above;
        expect(aboveKid(parent("kid", "a"), parent("kid", "b", unsure))).toEqual(
            {roles: [], uncertain: true, uncertainOf: "b"});
        expect(aboveKid(parent("kid", "a", unsure), parent("kid", "b", unsure)).uncertainOf).toBe(null);
        expect(aboveKid(parent("kid", "a"), parent("kid", "b")).uncertainOf).toBe(null);
        expect(aboveKid(parent("kid", "a", unsure))).toEqual({roles: [], uncertain: true, uncertainOf: null});
        // That they are brothers at all is in doubt too, so naming the parent would hide it.
        const brother = (...links) => box(check(page(["focus", "kid", "a", "b"],
            parent("focus", "a"), parent("kid", "a"), parent("kid", "b", unsure), ...links)), "kid").above;
        expect(brother(sibling("focus", "kid")).uncertainOf).toBe("b");
        expect(brother(sibling("focus", "kid", unsure)).uncertainOf).toBe(null);
    });

    it("draws every page of the example data", () => {
        const pages = treeData.type === "tree" ? [treeData] : Object.values(treeData);
        pages.forEach(p => check(p));
    });
});

describe("family tree layout: children of a parent who stands elsewhere", () => {
    const kids = range(4, i => `k${i}`);
    // Milcah is the child of Haran, so she stands there and not beside Nahor, whose children are hers too.
    const terah = (more = {}, extra = []) => page(["terah", "nahor", "haran", "milcah", "reumah", "r1", ...kids, ...extra],
        parent("nahor", "terah"), parent("haran", "terah"), parent("milcah", "haran"), partner("nahor", "milcah"),
        partner("nahor", "reumah"), parent("r1", "nahor"), parent("r1", "reumah"),
        kids.map((k, i) => [parent(k, "nahor", {seq: i}), parent(k, "milcah", more)]),
        extra.map(k => parent(k, "nahor")));
    const arrowsTo = (layout, key) => layout.lines.filter(l => l.arrow && l.to.includes(key));

    it("gives them a block under the one beside whom they stand, with one arrow from the other", () => {
        const layout = check(terah({}, ["own"]));
        const arrows = arrowsTo(layout, "milcah");
        expect(arrows.map(l => [l.from, l.to, l.dashed])).toEqual([[kids, ["milcah"], false]]);
        expect(layout.lines.filter(l => kids.includes(l.from[0]) && !l.arrow).map(l => l.to))
            .toEqual(kids.map(() => ["nahor"]));
        // Nahor's own child first, then those of the partners beside him, then the block without a partner.
        expect(xOrder(layout, ["own", "r1", ...kids])).toEqual(["own", "r1", ...kids]);
        expect(xOrder(layout, ["reumah", kids[0]])).toEqual(["reumah", kids[0]]);
        // The line of the two as partners stays.
        expect(layout.lines.filter(l => l.kind === "partner" && l.to.includes("milcah"))).toHaveLength(1);
    });

    it("dashes the arrow when one of its links is uncertain", () => {
        const input = terah();
        input.links.find(l => l.from === "k2" && l.to === "milcah").certainty = "uncertain";
        expect(arrowsTo(check(input), "milcah").map(l => l.dashed)).toEqual([true]);
    });

    it("draws the lane of the partners solid when only the arrow's links are uncertain", () => {
        // The other parent is the father of "a", so he stands above.
        const layout = check(page(["a", "x", "k1", "k2"], parent("a", "x"),
            ["k1", "k2"].map(k => [parent(k, "a"), parent(k, "x", {certainty: "uncertain"})])));
        expect(layout.lines.filter(l => l.from.length === 2)).toHaveLength(1);
        expect(layout.trunks.map(t => t.dashed)).toEqual(layout.trunks.map(() => false));
    });

    it("draws the lane to such a block solid when only some of its children are uncertain", () => {
        const layout = check(page(["a", "x", "k1", "k2"], parent("a", "x"), parent("k1", "a", {certainty: "uncertain"}),
            parent("k2", "a"), parent("k1", "x"), parent("k2", "x")));
        // The only trunk that turns twice is the lane from the side of "a".
        expect(layout.trunks.filter(t => t.points.length === 4).map(t => t.dashed)).toEqual([false]);
    });

    it("keeps the straight arrow for a single child", () => {
        const layout = check(page(["a", "b", "x", "kid"], parent("b", "a"), parent("x", "a"),
            parent("kid", "b"), parent("kid", "x")));
        expect(arrowsTo(layout, "x").map(l => l.from)).toEqual([["kid"]]);
    });

    it("wraps such a block like any other", () => {
        check(terah(), {maxPerRow: 1});
    });
});

describe("family tree layout: the work of finding a place for a line", () => {
    it("does not grow with the square of the number of lines at one box", () => {
        const ports = new Ports([{x: 0, y: 0}]);
        const count = 2000;
        const xs = range(count, () => ports.claim({}, 0, 0));
        expect(new Set(xs).size).toBe(count);
        expect(ports.looked).toBeLessThan(4 * count);
    });
});

describe("family tree layout: odd and hostile data", () => {
    it("ends a cycle, with everyone once", () => {
        check(page(["me", "dad"], parent("me", "dad"), parent("dad", "me")));
        check(page(["a", "b", "c"], parent("b", "a"), parent("c", "b"), parent("a", "c")));
    });

    it("ignores links to itself and to unknown people, and people who come twice", () => {
        const layout = check(page(["a", "b", "a"], parent("a", "a"), partner("a", "ghost"), parent("ghost", "a"),
            parent("b", "a")));
        expect(layout.lines).toHaveLength(1);
        expect(layout.boxes).toHaveLength(2);
    });

    it("reads only the first 5000 links", () => {
        const filler = range(4999, () => parent("a", "a"));
        expect(check(page(["a", "b"], filler, parent("b", "a"))).lines).toHaveLength(1);
        expect(check(page(["a", "b"], filler, parent("a", "a"), parent("b", "a"))).lines).toHaveLength(0);
    });

    it("takes keys that are names of object properties", () => {
        check(page(["__proto__", "constructor", "toString"],
            parent("__proto__", "constructor"), parent("toString", "__proto__")));
    });

    it("draws the focus alone", () => {
        const layout = check(page(["a"]));
        expect(layout.width).toBe(BOX_W + 2 * MARGIN);
        expect(layout.height).toBe(BOX_H + 2 * MARGIN);
    });

    it("gives an empty layout for data of the wrong shape", () => {
        for (const bad of [{}, {people: 5, links: "x"}, {people: [null, {}, {ref: {key: 3}}], links: [null]}]) {
            const layout = layoutTree(bad);
            expect(layout.boxes).toEqual([]);
            expect(layout.width).toBe(2 * MARGIN);
        }
        const odd = {people: [person("a"), person("b")], links: [null, 7, {kind: "x", from: "a", to: "b"}]};
        expect(layoutTree(odd).boxes).toHaveLength(2);
    });

    it.each([1, 3])("keeps to %i boxes in a row of children", maxPerRow => {
        const kids = range(7, i => `c${i}`);
        const layout = check(page(["a", ...kids], kids.map(c => parent(c, "a"))), {maxPerRow});
        const perRow = kids.map(c => kids.filter(o => box(layout, o).y === box(layout, c).y).length);
        expect(Math.max(...perRow)).toBe(maxPerRow);
    });

    it("draws people without any link to the focus below the rest", () => {
        const layout = check(page(["a", "b", "x", "y"], parent("b", "a"), partner("x", "y")), {maxPerRow: 1});
        expect(rowsOf(layout, ["x", "y"])).toEqual([2, 2]);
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
        // Generous: a CI machine may be loaded.
        expect(performance.now() - start).toBeLessThan(5000);
        check(input);
    }, 20000);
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
                {certainty: next(4) === 0 ? "uncertain" : "stated", seq: next(3) === 0 ? next(5) : null}));
            // Sibling links of a real page start at the focus.
            links.filter(l => l.kind === "sibling").forEach(l => l.from = keys[0]);
            try {
                check(page(keys, links), {maxPerRow: 1 + next(6)});
            } catch (error) {
                throw new Error(`seed ${seed}: ${error.message}`, {cause: error});
            }
        }
    }, 30000);
});
