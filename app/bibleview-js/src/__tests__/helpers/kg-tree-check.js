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

// What is true of every family tree drawing. The lines are read like a reader does, from where they are: who a line
// gets to, and at which edge. What they say then has to be what the data says, no less and no more.

import {expect} from "vitest";
import {GAP_X, layoutTree} from "@/utils/kg-tree-layout";

const EPS = 0.001;
const near = (a, b) => Math.abs(a - b) < EPS;
const exact = v => Math.round(v * 1000);
const segments = points => points.slice(1).map((end, i) => [points[i], end]);
const within = (v, a, b) => v >= Math.min(a, b) - EPS && v <= Math.max(a, b) + EPS;
const onSegment = (p, [a, b]) => within(p.x, a.x, b.x) && within(p.y, a.y, b.y);

const pushTo = (map, key, value) => map.has(key) ? map.get(key).push(value) : map.set(key, [value]);

/** The edge of the box that the point is on. */
function edgeOf(p, b) {
    if (!within(p.x, b.x, b.x + b.w) || !within(p.y, b.y, b.y + b.h)) return null;
    if (near(p.y, b.y)) return "top";
    if (near(p.y, b.y + b.h)) return "bottom";
    return near(p.x, b.x) || near(p.x, b.x + b.w) ? "side" : null;
}

function expectBoxesApart(boxes) {
    const sorted = [...boxes].sort((a, b) => a.y - b.y);
    const bad = [];
    sorted.forEach((a, i) => {
        for (let j = i + 1; j < sorted.length && sorted[j].y < a.y + a.h - EPS; j++) {
            const b = sorted[j];
            if (b.x < a.x + a.w + GAP_X - EPS && a.x < b.x + b.w + GAP_X - EPS) bad.push([a.key, b.key]);
        }
    });
    expect(bad).toEqual([]);
}

/** Nobody is behind a line, whoever it is of. */
function expectNothingBehindBoxes({lines, boxes}) {
    const bad = [];
    for (const line of lines) {
        for (const [a, b] of segments(line.points)) {
            if (!near(a.x, b.x) && !near(a.y, b.y)) bad.push(["slanted", line]);
            const [left, right, top, bottom] =
                [Math.min(a.x, b.x), Math.max(a.x, b.x), Math.min(a.y, b.y), Math.max(a.y, b.y)];
            for (const box of boxes) {
                if (right > box.x + EPS && left < box.x + box.w - EPS && bottom > box.y + EPS && top < box.y + box.h - EPS) {
                    bad.push([line.kind, line.net, "behind", box.key]);
                }
            }
        }
    }
    expect(bad.slice(0, 5)).toEqual([]);
}

/** Lines of different nets may cross, but not run on each other, nor end on each other. */
function expectNetsApart({lines}) {
    const level = new Map();
    const upright = new Map();
    for (const {net, points} of lines) {
        for (const [a, b] of segments(points)) {
            if (near(a.x, b.x)) pushTo(upright, exact(a.x), {net, from: Math.min(a.y, b.y), to: Math.max(a.y, b.y)});
            else pushTo(level, exact(a.y), {net, from: Math.min(a.x, b.x), to: Math.max(a.x, b.x)});
        }
    }
    const bad = [];
    for (const list of [...level.values(), ...upright.values()]) {
        list.sort((a, b) => a.from - b.from);
        let reach = [];
        for (const part of list) {
            const other = reach.find(r => r.net !== part.net && r.to > part.from - EPS);
            if (other) bad.push(["on each other", other.net, part.net]);
            const own = reach.find(r => r.net === part.net);
            if (own) own.to = Math.max(own.to, part.to);
            else reach.push({...part});
            // The two that reach furthest are enough to compare with.
            reach = reach.sort((a, b) => b.to - a.to).slice(0, 2);
        }
    }
    for (const {net, points} of lines) {
        for (const p of points) {
            for (const part of level.get(exact(p.y)) ?? []) {
                if (part.net !== net && within(p.x, part.from, part.to)) bad.push(["ends on another", net, part.net]);
            }
            for (const part of upright.get(exact(p.x)) ?? []) {
                if (part.net !== net && within(p.y, part.from, part.to)) bad.push(["ends on another", net, part.net]);
            }
        }
    }
    expect(bad.slice(0, 5)).toEqual([]);
}

/** Each net is one piece without loose ends. Returns whose boxes it gets to, by edge. */
function readNets({lines, boxes}) {
    const nets = new Map();
    lines.forEach(line => pushTo(nets, line.net, line));
    const boxesAt = new Map();
    for (const b of boxes) for (const y of [b.y, b.y + b.h]) pushTo(boxesAt, exact(y), b);
    return [...nets.values()].map(parts => {
        const all = parts.map(part => segments(part.points));
        const found = {kind: parts[0].kind, top: new Set(), bottom: new Set(), side: new Set(), parts};
        const root = parts.map((_, i) => i);
        const find = i => root[i] === i ? i : root[i] = find(root[i]);
        // Compared part by part, except in nets of hundreds of parts, where only those of the same place are.
        const byX = new Map();
        const byY = new Map();
        all.forEach((list, i) => list.forEach(s => {
            if (near(s[0].x, s[1].x)) pushTo(byX, exact(s[0].x), {i, s});
            if (near(s[0].y, s[1].y)) pushTo(byY, exact(s[0].y), {i, s});
        }));
        parts.forEach((part, i) => {
            expect(part.kind).toBe(found.kind);
            part.points.forEach((p, n) => {
                const touching = [...byX.get(exact(p.x)) ?? [], ...byY.get(exact(p.y)) ?? []]
                    .filter(other => other.i !== i && onSegment(p, other.s));
                touching.forEach(other => root[find(other.i)] = find(i));
                if (n !== 0 && n !== part.points.length - 1) return;
                const atEdge = (boxesAt.get(exact(p.y)) ?? []).concat(part.points[0].y === part.points[1].y ? boxes : [])
                    .filter(b => edgeOf(p, b));
                atEdge.forEach(b => found[edgeOf(p, b)].add(b.key));
                if (atEdge.length === 0) expect(touching.length, `loose end of ${part.kind}`).toBeGreaterThan(0);
            });
        });
        expect(new Set(parts.map((_, i) => find(i))).size, `pieces of ${found.kind}`).toBe(1);
        return found;
    });
}

const pairKey = (kind, from, to) => JSON.stringify([kind, from, to]);

/** The links that count, each in the ways that it can be told. */
function linksOf(input) {
    const people = new Set(input.people.map(p => p.ref.key));
    const links = new Map();
    for (const l of input.links.slice(0, 5000)) {
        if (!people.has(l.from) || !people.has(l.to) || l.from === l.to) continue;
        const ways = [pairKey(l.kind, l.from, l.to)];
        if (l.kind === "partner" || l.kind === "sibling") ways.push(pairKey(l.kind, l.to, l.from));
        const known = links.get(ways[0]) ?? {...l, uncertain: false, roles: new Set()};
        if (typeof l.role === "string") known.roles.add(l.role);
        known.uncertain ||= l.certainty === "uncertain";
        ways.forEach(way => links.set(way, known));
    }
    return links;
}

const ringsOf = (layout, {parts}) => layout.rings.filter(ring => parts.some(p => segments(p.points).some(s => onSegment(ring, s))));

function expectTrueAndWhole(input, layout, nets, mayOmit) {
    const links = linksOf(input);
    const has = (kind, from, to) => links.has(pairKey(kind, from, to));
    const groups = new Map(layout.boxes.filter(b => b.group).map(b => [b.key, b.group.people]));
    const members = key => groups.get(key) ?? [key];
    const shown = new Set(layout.boxes.filter(b => !b.group).map(b => b.key));
    /** By partner: the one in the row above whose partner they are. */
    const partnerOf = new Map();
    for (const {kind, top, bottom} of nets) {
        if (kind === "partner" && bottom.size === 1) top.forEach(t => pushTo(partnerOf, t, [...bottom][0]));
    }
    const isPartnerBox = new Set(layout.boxes.filter(b => b.isPartner).map(b => b.key));
    const told = new Map();
    const tell = (kind, from, to) => {
        const way = pairKey(kind, from, to);
        if (!links.has(way)) expect.fail(`a line says ${way}`);
        const link = links.get(way);
        told.set(link, (told.get(link) ?? 0) + 1);
    };
    for (const net of nets) {
        const {kind, top, bottom, side} = net;
        const tops = [...top];
        const bottoms = [...bottom];
        if (kind === "parent") {
            expect(Math.min(tops.length, bottoms.length)).toBeGreaterThan(0);
            const rings = ringsOf(layout, net);
            // One line from a partner is of both, and with a ring of that partner alone. Several lines say who is meant.
            const above = bottoms.length === 1 && isPartnerBox.has(bottoms[0]) ? partnerOf.get(bottoms[0]) : [];
            if (!layout.omitted) expect([tops, rings.length]).toEqual([tops, above.length > 0 ? Math.min(rings.length, 1) : 0]);
            const isOfBoth = above.length > 0 && rings.length === 0;
            // Else it could not be seen who the other one is.
            if (isOfBoth) expect([bottoms[0], above]).toEqual([bottoms[0], [expect.any(String)]]);
            for (const child of tops.flatMap(members)) {
                bottoms.forEach(p => tell("parent", child, p));
                if (isOfBoth) tell("parent", child, above[0]);
                else expect(above.filter(other => has("parent", child, other))).toEqual([]);
            }
        } else if (kind === "ancestor") {
            expect(tops).toHaveLength(1);
            bottoms.forEach(b => tell(kind, tops[0], b));
        } else if (kind === "sibling") {
            expect(bottoms).toEqual([]);
            const middle = tops.length > 2 ? input.focus.key : tops[0];
            tops.filter(t => t !== middle).forEach(t => tell(kind, middle, t));
        } else if (side.size > 0) {
            expect(side.size).toBe(2);
            tell(kind, ...side);
        } else if (bottoms.length === 2) {
            expect(tops).toEqual([]);
            tell(kind, ...bottoms);
        } else {
            expect(bottoms).toHaveLength(1);
            tops.forEach(t => tell(kind, bottoms[0], t));
        }
    }
    const folded = new Set([...groups.values()].flat());
    const missing = [...new Set(links.values())].filter(l => {
        // The box of a group has the lines of all its people to their parents.
        if (l.kind === "parent" && folded.has(l.from) && shown.has(l.to)) return told.get(l) !== 1;
        if (!shown.has(l.from) || !shown.has(l.to)) return false;
        if (told.get(l) === 1) return false;
        const shared = l.kind === "sibling" && [...shown].some(p => has("parent", l.from, p) && has("parent", l.to, p));
        return !(shared && !told.has(l));
    });
    // A tree with too many long lines leaves the longest out, and says so.
    expect(missing.length > 0 && layout.omitted === 0 ? missing.length : 0).toBe(0);
    if (!mayOmit) expect(layout.omitted).toBe(0);
    if (!mayOmit) expect(missing.map(l => [l.kind, l.from, l.to, told.get(l)])).toEqual([]);
    return links;
}

/** Everyone has one box, or belongs to one folded group or somebody in it. */
function expectEveryoneOnce(input, layout) {
    const keys = new Set(input.people.map(p => p.ref.key));
    const people = layout.boxes.filter(b => !b.group).map(b => b.key);
    const folded = layout.boxes.flatMap(b => b.group?.people ?? []);
    const counted = [...people, ...folded];
    expect(new Set(counted).size).toBe(counted.length);
    expect(counted.filter(k => !keys.has(k))).toEqual([]);
    // The others hang from somebody in a group: they are found from there without passing anybody who is shown.
    const near = new Map();
    for (const {from, to} of input.links.slice(0, 5000)) {
        pushTo(near, from, to);
        pushTo(near, to, from);
    }
    const found = new Set(people);
    const next = [...folded];
    for (const key of next) {
        if (found.has(key)) continue;
        found.add(key);
        next.push(...(near.get(key) ?? []).filter(k => keys.has(k)));
    }
    expect([...keys].filter(k => !found.has(k))).toEqual([]);
    expect(layout.boxes.filter(b => b.isFocus).map(b => b.key)).toEqual(input.people.length > 0 ? [input.focus.key] : []);
}

/**
 * A line from or to somebody is broken when all that it says is uncertain, and only then; to a child, when anything of it
 * is. What several share is broken when all that it leads to is.
 */
function expectStyles(layout, nets, links) {
    const boxes = new Map(layout.boxes.map(b => [b.key, b]));
    const isUnsure = (kind, a, b) => !!links.get(pairKey(kind, a, b))?.uncertain;
    const people = key => boxes.get(key).group?.people ?? [key];
    const shown = [...boxes.values()].filter(b => !b.group).map(b => b.key);
    const bad = [];
    for (const {kind, top, bottom, side, parts} of nets) {
        expect(parts.filter(p => p.dotted !== (kind === "ancestor") || (p.dotted && p.dashed))).toEqual([]);
        if (kind === "ancestor") continue;
        const ends = [...top, ...bottom, ...side];
        const middle = ends.length === 2 || kind === "parent" ? null : kind === "partner" ? [...bottom][0] : layout.boxes.find(b => b.isFocus).key;
        const ofEnd = (key, edge) => {
            if (kind === "parent") {
                return edge === "top" ? people(key).every(k => shown.some(p => isUnsure(kind, k, p)))
                    : [...top].flatMap(people).every(k => isUnsure(kind, k, key));
            }
            if (ends.length === 2) return isUnsure(kind, ...ends);
            return key === middle ? ends.filter(e => e !== middle).every(e => isUnsure(kind, e, middle)) : isUnsure(kind, key, middle);
        };
        const ofAll = kind === "parent" ? [...top].every(k => ofEnd(k, "top")) : middle === null ? ofEnd(ends[0]) : ofEnd(middle);
        for (const part of parts) {
            const at = ends.flatMap(key => part.points.map(p => edgeOf(p, boxes.get(key))).filter(Boolean).map(edge => [key, edge]));
            const wanted = at.length > 0 ? ofEnd(...at[0]) : ofAll;
            if (part.dashed !== wanted) bad.push([kind, at[0] ?? "shared", "broken:", part.dashed]);
        }
    }
    expect(bad.slice(0, 5)).toEqual([]);
}

const claim = (role, of) => JSON.stringify([role, of]);

/** What the words at the boxes say, against the data: all roles and doubts are told at their boxes, and nothing else. */
function expectMarks(input, layout, links) {
    const all = [...new Set(links.values())];
    const focus = input.focus.key;
    const boxes = new Map(layout.boxes.filter(b => !b.group).map(b => [b.key, b]));
    const near = new Map();
    all.forEach(l => [l.from, l.to].forEach(key => pushTo(near, key, l)));
    /** Of the links to parents and siblings. */
    const aboveOf = key => {
        const own = near.get(key) ?? [];
        const parents = own.filter(l => l.kind === "parent" && l.from === key);
        const siblings = own.filter(l => l.kind === "sibling" && key === (l.to === focus ? l.from : l.to));
        const unsure = parents.filter(l => l.uncertain);
        const other = siblings.some(l => l.uncertain);
        return {
            claims: new Set([
                ...parents.flatMap(l => [...l.roles].map(role => claim(role, parents.length > 1 ? l.to : null))),
                ...siblings.flatMap(l => [...l.roles].map(role => claim(role, null))),
            ]),
            uncertain: unsure.length > 0 || other,
            uncertainOf: parents.length > 1 && unsure.length === 1 && !other ? unsure[0].to : null,
        };
    };
    const claimsOf = mark => mark.roles.map(r => claim(r.role, r.of));
    for (const box of layout.boxes) {
        const {above, below, group} = box;
        if (group) {
            const list = group.people.map(aboveOf);
            const wanted = [...new Set(list.flatMap(m => [...m.claims]))].map(c => [c, !list.every(m => m.claims.has(c))]);
            expect([box.key, above.roles.map(r => [claim(r.role, r.of), !!r.some]).sort()]).toEqual([box.key, wanted.sort()]);
            const doubtful = list.filter(m => m.uncertain);
            expect([box.key, above.uncertain, !!above.some])
                .toEqual([box.key, doubtful.length > 0, doubtful.length > 0 && doubtful.length < list.length]);
            const whose = new Set(doubtful.map(m => m.uncertainOf));
            expect([box.key, above.uncertainOf]).toEqual([box.key, whose.size === 1 ? [...whose][0] : null]);
            expect(below).toEqual({roles: [], uncertain: false, uncertainOf: null});
            const genders = new Set(group.people.map(key => input.people.find(p => p.ref.key === key).gender));
            const word = genders.size > 1 ? "children" : {m: "sons", f: "daughters"}[[...genders][0]] ?? "children";
            expect([box.key, group.word]).toEqual([box.key, word]);
            continue;
        }
        const own = aboveOf(box.key);
        const partners = (near.get(box.key) ?? []).filter(l => l.kind === "partner");
        const descendants = (near.get(box.key) ?? []).filter(l => l.kind === "ancestor" && l.to === box.key);
        const ofPartners = new Set(partners.flatMap(l => [...l.roles].map(role => claim(role, null))));
        const unsurePartner = partners.some(l => l.uncertain);
        const told = claimsOf(above);
        expect([box.key, [...own.claims].filter(c => !told.includes(c))]).toEqual([box.key, []]);
        expect([box.key, told.filter(c => !own.claims.has(c) && !(box.isPartner && ofPartners.has(c)))]).toEqual([box.key, []]);
        if (own.uncertain) expect([box.key, above.uncertain]).toEqual([box.key, true]);
        if (above.uncertain) expect([box.key, own.uncertain || (box.isPartner && unsurePartner)]).toEqual([box.key, true]);
        if (!unsurePartner) expect([box.key, above.uncertainOf]).toEqual([box.key, own.uncertainOf]);
        const far = claimsOf(below).filter(c => c === claim("ancestor", null));
        expect([box.key, far.length]).toEqual([box.key, Math.min(1, descendants.length)]);
        expect([box.key, claimsOf(below).filter(c => c !== far[0] && !ofPartners.has(c))]).toEqual([box.key, []]);
        if (below.uncertain) expect([box.key, unsurePartner || descendants.some(l => l.uncertain)]).toEqual([box.key, true]);
        if (descendants.some(l => l.uncertain)) expect([box.key, below.uncertain]).toEqual([box.key, true]);
    }
    for (const l of all.filter(l => l.kind === "partner")) {
        const ends = [l.from, l.to].map(key => boxes.get(key));
        if (!ends[0] || !ends[1]) continue;
        const places = ends.flatMap(b => b.isPartner ? [b.above, b.below] : [b.below]);
        for (const role of l.roles) expect([l.from, l.to, places.flatMap(claimsOf).includes(claim(role, null))]).toEqual([l.from, l.to, true]);
        if (l.uncertain) expect([l.from, l.to, places.some(m => m.uncertain)]).toEqual([l.from, l.to, true]);
    }
}

/** Where the double lines of two couples cross, one of them goes over the other; else they would look joined. */
function expectBridges({lines, bridges}) {
    const parts = lines.filter(l => l.kind === "partner").flatMap(l => segments(l.points).map(([a, b]) => ({net: l.net, a, b})));
    if (parts.length > 1000) return;
    const upright = parts.filter(p => near(p.a.x, p.b.x));
    const level = parts.filter(p => near(p.a.y, p.b.y));
    const id = (net, x, y) => `${net} ${exact(x)} ${exact(y)}`;
    const expected = upright.flatMap(u => level
        .filter(l => l.net !== u.net && within(u.a.x, l.a.x, l.b.x) && within(l.a.y, u.a.y, u.b.y))
        .map(l => id(Math.max(l.net, u.net), u.a.x, l.a.y)));
    expect([...new Set(bridges.map(b => id(b.net, b.x, b.y)))].sort()).toEqual([...new Set(expected)].sort());
}

/** A dot is where lines of one net go in all four directions. */
function expectJoints(layout, nets) {
    const id = p => `${exact(p.x)} ${exact(p.y)}`;
    const expected = nets.filter(n => n.kind !== "partner").flatMap(({parts}) => {
        const all = parts.flatMap(p => segments(p.points));
        if (all.length > 1000) return [];
        const spots = new Map(all.flat().map(p => [id(p), p]));
        return [...spots.values()].filter(p => [[0, -1], [0, 1], [-1, 0], [1, 0]].every(([dx, dy]) =>
            all.some(s => onSegment(p, s) && onSegment({x: p.x + dx * 0.01, y: p.y + dy * 0.01}, s)))).map(id);
    });
    if (nets.some(n => n.parts.length > 1000)) return;
    expect(layout.joints.map(id).sort()).toEqual(expected.sort());
}

/** Checks all that is true of every tree. With [mayOmit] a link may have no line. */
export function checkLayout(input, layout, mayOmit = false) {
    expectEveryoneOnce(input, layout);
    expectBoxesApart(layout.boxes);
    const points = [
        ...layout.boxes.flatMap(b => [{x: b.x, y: b.y}, {x: b.x + b.w, y: b.y + b.h}]),
        ...layout.lines.flatMap(l => l.points), ...layout.joints, ...layout.rings, ...layout.bridges,
    ];
    expect(points.filter(p => !(p.x >= 0 && p.y >= 0 && p.x <= layout.width && p.y <= layout.height))).toEqual([]);
    expect(Number.isFinite(layout.width) && Number.isFinite(layout.height)).toBe(true);
    expectNothingBehindBoxes(layout);
    expectNetsApart(layout);
    const nets = readNets(layout);
    const links = expectTrueAndWhole(input, layout, nets, mayOmit);
    expectStyles(layout, nets, links);
    expectMarks(input, layout, links);
    expectJoints(layout, nets);
    expectBridges(layout);
    return {...layout, nets};
}

/** Lays the page out and checks it. */
export const check = (input, options, mayOmit = false) => checkLayout(input, layoutTree(input, options), mayOmit);
