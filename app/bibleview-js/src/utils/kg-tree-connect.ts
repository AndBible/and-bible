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

// The lines of a family tree, once the boxes have their places across. The rows above the focus get their heights
// last, as they depend on how many horizontal lines run between them.

import type {TreeLine, TreePoint, TreeTrunk} from "@/utils/kg-tree-layout";
import {Column, DownUnit, Family, otherOf, Relation, UpUnit} from "@/utils/kg-tree-family";
import {childLane, partnerLane, Places} from "@/utils/kg-tree-place";
import {ASIDE, BOX_H, BOX_W, CLEARANCE, GAP_X, GUTTER, highest, LANE, lowest} from "@/utils/kg-tree-sizes";

/** Collects what is drawn. */
export class Drawing {
    lines: TreeLine[] = [];
    trunks: TreeTrunk[] = [];

    constructor(private family: Family, readonly places: Places) {
    }

    line(
        kind: TreeLine["kind"], from: number[], to: number[], points: TreePoint[], uncertain: boolean, arrow = false,
    ) {
        const {keys} = this.family;
        const dotted = kind === "ancestor";
        this.lines.push({
            from: from.map(id => keys[id]), to: to.map(id => keys[id]), kind, points, dotted, dashed: uncertain && !dotted, arrow,
        });
    }

    trunk(points: TreePoint[], dashed: boolean) {
        this.trunks.push({points, dashed});
    }

    /**
     * A horizontal trunk at [y] from the stems at [stemXs] to the drops, with one line down to each of those. It is
     * dashed when all of them are; that is returned.
     */
    comb(y: number, stemXs: number[], drops: Drop[]): boolean {
        for (const {id, x, kind, from, to, uncertain} of drops) {
            this.line(kind, [from], to, [point(x, y), point(x, this.places[id].y)], uncertain);
        }
        const xs = stemXs.concat(drops.map(d => d.x));
        const dashed = drops.every(d => d.uncertain);
        this.trunk([point(lowest(xs), y), point(highest(xs), y)], dashed);
        return dashed;
    }
}

/** The end of a line that comes from above to the box of [id]. */
interface Drop {
    id: number
    x: number
    kind: TreeLine["kind"]
    from: number
    to: number[]
    uncertain: boolean
}

/** The line of a child to those of its parents that [relations] are with; they count as drawn. */
function childDrop(id: number, x: number, relations: Relation[]): Drop {
    relations.forEach(r => r.drawn = true);
    const uncertain = relations.some(r => r.uncertain);
    return {id, x, kind: "parent", from: id, to: relations.map(r => r.to), uncertain};
}

const point = (x: number, y: number): TreePoint => ({x, y});
const middle = (place: TreePoint) => place.x + BOX_W / 2;

/** The partner and child lines of the units. */
export function connectDown(family: Family, drawing: Drawing, units: DownUnit[]) {
    for (const unit of units) {
        if (unit.columns.length > 1) connectPartners(family, drawing, unit);
        for (const column of unit.columns) {
            if (column.children.length > 0) connectChildren(family, drawing, unit, column);
        }
    }
}

function connectPartners(family: Family, drawing: Drawing, unit: DownUnit) {
    const {places} = drawing;
    const person = places[unit.id];
    const others = unit.columns.slice(1);
    const lane = partnerLane(person.y);
    for (const {id, partner, away} of others) {
        // No box to come down from: the children of this column hang below the lane.
        if (away) continue;
        const vertical = [point(middle(places[id]), lane), point(middle(places[id]), places[id].y + BOX_H)];
        if (partner) {
            partner.drawn = true;
            drawing.line("partner", [partner.from], [partner.to], vertical, partner.uncertain);
        } else {
            drawing.trunk(vertical, false);
        }
    }
    const turn = person.x + BOX_W + GAP_X / 2;
    drawing.trunk([
        point(person.x + BOX_W, person.y + BOX_H / 2),
        point(turn, person.y + BOX_H / 2),
        point(turn, lane),
        point(others[others.length - 1].middle!, lane),
    ], others.every(column => isDoubtful(family, unit, column)));
}

/** Whether all that the lane of the partners leads to in this column is uncertain. */
function isDoubtful(family: Family, unit: DownUnit, column: Column): boolean {
    if (!column.away) return column.partner?.uncertain ?? false;
    return column.children.every(({id}) => family.parents[id].some(r => r.to === unit.id && r.uncertain));
}

/** From the column box down to the lane of each shelf, by way of the gutter for the further ones. */
function connectChildren(family: Family, drawing: Drawing, unit: DownUnit, column: Column) {
    const {places} = drawing;
    // All boxes of the unit are in one row, and a column may have none.
    const rowTop = places[unit.id].y;
    const stemX = column.middle!;
    const own = column.id === unit.id;
    // The link to a parent who stands elsewhere gets its line from [connectAway].
    const parents = own || column.away ? [unit.id] : [unit.id, column.id];
    const {shelves, gutter} = column.block!;
    const gutterX = column.blockX! + GUTTER / 2;
    const lanes: number[] = [];
    let allDashed = true;
    let start = 0;
    for (const shelf of shelves) {
        const drops = column.children.slice(start, start + shelf.parts.length)
            .map(({id}) => childDrop(id, middle(places[id]), family.parents[id].filter(r => parents.includes(r.to))));
        const first = start === 0;
        const lane = first ? childLane(rowTop) : places[drops[0].id].y - CLEARANCE;
        const stems = first ? (gutter > 0 ? [stemX, gutterX] : [stemX]) : [gutterX];
        allDashed = drawing.comb(lane, stems, drops) && allDashed;
        lanes.push(lane);
        start += shelf.parts.length;
    }
    // A partner's line starts at the lane that it hangs from, the person's own at the box.
    const stemTop = own ? rowTop + BOX_H : partnerLane(rowTop);
    drawing.trunk([point(stemX, stemTop), point(stemX, lanes[0])], allDashed);
    if (lanes.length > 1) {
        drawing.trunk([point(gutterX, lanes[0]), point(gutterX, lanes[lanes.length - 1])], allDashed);
    }
}

/**
 * One arrow from each parent who stands elsewhere to the lane of the children that they share with the person of a
 * unit. It stands for the links of all of these children to that parent.
 */
export function connectAway(family: Family, drawing: Drawing, units: DownUnit[]) {
    const {places} = drawing;
    for (const unit of units) {
        for (const column of unit.columns.filter(c => c.away)) {
            const relations = column.children.flatMap(({id}) => family.parents[id].filter(r => r.to === column.id));
            relations.forEach(r => r.drawn = true);
            const end = point(column.middle!, childLane(places[unit.id].y));
            const other = places[column.id];
            const start = point(middle(other), other.y < end.y ? other.y + BOX_H : other.y);
            const uncertain = relations.some(r => r.uncertain);
            drawing.line("parent", relations.map(r => r.from), [column.id], [start, end], uncertain, true);
        }
    }
}

/** A horizontal line between two rows, and what hangs on it. Lanes that overlap get different heights. */
export interface Bus {
    /** The row above which it runs. */
    row: number
    left: number
    right: number
    draw: (y: number) => void
}

function busOf(row: number, xs: number[], draw: (y: number) => void): Bus {
    return {row, left: lowest(xs), right: highest(xs), draw};
}

/**
 * Where the vertical lines of a channel leave and reach the boxes. Two of different buses at the same place would
 * run on top of each other, so each gets its own: the middle of the box if free, else beside it.
 */
export class Ports {
    private taken = new Map<string, object>();
    /** By box and rows: where the search stands. Places before it are taken, and they stay taken. */
    private searches = new Map<string, { step: number, n: number }>();
    /** How many places have been looked at: the tests watch the work with it. */
    looked = 0;

    constructor(private places: Places) {
    }

    /** The x for a line of [owner] at the box of [id], which runs through the channels above [rows]. */
    claim(owner: object, id: number, ...rows: number[]): number {
        // 0, 10, -10, 20, -20 ... and when the width of the box is used up, the same again with half the step.
        const name = `${id} ${rows.join(" ")}`;
        const search = this.searches.get(name) ?? {step: ASIDE, n: 0};
        this.searches.set(name, search);
        for (;;) {
            const {step, n} = search;
            const offset = Math.ceil(n / 2) * (n % 2 === 1 ? step : -step);
            if (Math.abs(offset) >= BOX_W / 2) {
                search.step /= 2;
                search.n = 0;
                continue;
            }
            this.looked++;
            const x = middle(this.places[id]) + offset;
            const at = rows.map(row => `${row} ${x}`);
            if (at.every(spot => (this.taken.get(spot) ?? owner) === owner)) {
                at.forEach(spot => this.taken.set(spot, owner));
                return x;
            }
            search.n++;
        }
    }
}

/** A bus with stems to boxes, each at the edge [edge] below the top of the box, and lines down to others. */
function combBus(drawing: Drawing, row: number, stems: { id: number, x: number }[], edge: number, drops: Drop[]): Bus {
    const stemXs = stems.map(s => s.x);
    return busOf(row, stemXs.concat(drops.map(d => d.x)), y => {
        const dashed = drawing.comb(y, stemXs, drops);
        stems.forEach(({id, x}) => drawing.trunk([point(x, drawing.places[id].y + edge), point(x, y)], dashed));
    });
}

/** Children of one row who have the same parents in the row above. */
interface ParentSet {
    parents: number[]
    children: { id: number, relations: Relation[] }[]
}

/** One bus for each set of parents; [upRows] has the focus and the ancestors. */
export function parentBuses(
    family: Family, drawing: Drawing, ports: Ports, rowOf: number[], upRows: Map<number, number>, rowZero: number[],
): Bus[] {
    const sets = new Map<string, ParentSet>();
    // The focus first, so that its set gets the middle of the parents' boxes.
    for (const id of new Set([family.focus, ...upRows.keys(), ...rowZero])) {
        const relations = family.parents[id].filter(r => upRows.get(r.to) === rowOf[id] - 1);
        if (relations.length === 0) continue;
        const parents = relations.map(r => r.to).sort((a, b) => a - b);
        const name = parents.join(" ");
        const set = sets.get(name) ?? {parents, children: []};
        sets.set(name, set);
        set.children.push({id, relations});
    }
    return [...sets.values()].map(set => {
        const row = rowOf[set.children[0].id];
        const stems = set.parents.map(id => ({id, x: ports.claim(set, id, row)}));
        const drops = set.children.map(({id, relations}) => childDrop(id, ports.claim(set, id, row), relations));
        return combBus(drawing, row, stems, BOX_H, drops);
    });
}

/** One bus from the focus to all siblings who have no common parent with it; the others need no line. */
export function siblingBuses(
    family: Family, drawing: Drawing, ports: Ports, rowOf: number[], upRows: Map<number, number>,
): Bus[] {
    const {focus} = family;
    const parentsAbove = (id: number) => family.parents[id].map(r => r.to).filter(p => upRows.get(p) === -1);
    const ofFocus = new Set(parentsAbove(focus));
    const bus = {};
    const drops: Drop[] = [];
    for (const relation of family.siblings[focus]) {
        const id = otherOf(relation, focus);
        // A sibling can stand in row 0 as a partner too; one placed elsewhere gets a straight line.
        if (rowOf[id] !== 0) continue;
        relation.drawn = true;
        if (parentsAbove(id).some(p => ofFocus.has(p))) continue;
        const {from, to, uncertain} = relation;
        drops.push({id, x: ports.claim(bus, id, 0), kind: "sibling", from, to: [to], uncertain});
    }
    if (drops.length === 0) return [];
    return [combBus(drawing, 0, [{id: focus, x: ports.claim(bus, focus, 0)}], 0, drops)];
}

/** From each far ancestor down its free column, and along above the person it belongs to. */
export function ancestorBuses(family: Family, drawing: Drawing, ports: Ports, rowOf: number[], up: UpUnit[]): Bus[] {
    const {places} = drawing;
    const buses: Bus[] = [];
    for (const unit of up) {
        const far = new Set(unit.far);
        const relations = family.ancestors[unit.id].filter(r => far.has(r.to));
        if (relations.length === 0) continue;
        const downX = ports.claim(relations, unit.id, unit.row);
        // The line down passes the channels on the way, and the far ancestor can be the parent of a partner too.
        const xs = relations.map(({to}) => {
            const passed = Array.from({length: unit.row - rowOf[to]}, (_, i) => unit.row - i);
            return ports.claim(relations, to, ...passed);
        });
        relations.forEach(r => r.drawn = true);
        buses.push(busOf(unit.row, xs.concat(downX), y => relations.forEach(({to}, i) => {
            const points = [
                point(xs[i], places[to].y + BOX_H), point(xs[i], y), point(downX, y), point(downX, places[unit.id].y),
            ];
            drawing.line("ancestor", [unit.id], [to], points, false);
        })));
    }
    return buses;
}

/** Gives each bus a lane in the channel above its row: the first one that is free along the whole of it. */
export function assignLanes(buses: Bus[]): { lanes: Map<Bus, number>, count: Map<number, number> } {
    const lanes = new Map<Bus, number>();
    const ends = new Map<number, number[]>();
    for (const bus of [...buses].sort((a, b) => a.left - b.left)) {
        const row = ends.get(bus.row) ?? [];
        ends.set(bus.row, row);
        let lane = row.findIndex(end => end + LANE <= bus.left);
        if (lane < 0) lane = row.length;
        row[lane] = bus.right;
        lanes.set(bus, lane);
    }
    return {lanes, count: new Map([...ends].map(([row, used]) => [row, used.length]))};
}

/** Between two straight lines of the same two people. */
const APART = 8;

/** Every relation without a line yet: straight from box to box. One of a parent points at the child. */
export function connectRest(family: Family, drawing: Drawing) {
    const {places} = drawing;
    const linesOfPair = new Map<string, number>();
    for (const {kind, from, to, uncertain, drawn} of family.relations) {
        if (drawn) continue;
        // There are at most six relations of two people, so the lines stay within the boxes' edges.
        const pair = from < to ? `${from} ${to}` : `${to} ${from}`;
        const before = linesOfPair.get(pair) ?? 0;
        linesOfPair.set(pair, before + 1);
        const aside = Math.ceil(before / 2) * (before % 2 === 1 ? APART : -APART);
        const a = places[from];
        const b = places[to];
        let points: TreePoint[];
        if (a.y !== b.y) {
            const down = a.y < b.y ? BOX_H : 0;
            points = [point(middle(a) + aside, a.y + down), point(middle(b) + aside, b.y + BOX_H - down)];
        } else {
            const right = a.x < b.x ? BOX_W : 0;
            const y = a.y + BOX_H / 2 + aside;
            points = [point(a.x + right, y), point(b.x + BOX_W - right, y)];
        }
        const arrow = kind === "parent";
        // [from] is the child of a parent relation, and the line starts at the parent.
        if (arrow) points.reverse();
        drawing.line(kind, [from], [to], points, uncertain, arrow);
    }
}

/**
 * Where four ways of one family meet: a level line goes on to both sides and an upright one up and down. Unrelated
 * lines never end on each other, so a crossing of them is not one. [parts] are all but the straight box to box lines.
 */
export function jointsOf(parts: { points: TreePoint[] }[]): TreePoint[] {
    const level = new Map<number, [number, number][]>();
    const ends = new Map<string, { at: TreePoint, up: boolean, down: boolean }>();
    const endOfUpright = (at: TreePoint, other: TreePoint) => {
        const id = `${at.x} ${at.y}`;
        const end = ends.get(id) ?? {at, up: false, down: false};
        ends.set(id, end);
        if (other.y < at.y) end.up = true;
        else end.down = true;
    };
    for (const {points} of parts) {
        for (let i = 1; i < points.length; i++) {
            const a = points[i - 1];
            const b = points[i];
            if (a.y === b.y && a.x !== b.x) {
                const spans = level.get(a.y) ?? [];
                level.set(a.y, spans);
                spans.push([Math.min(a.x, b.x), Math.max(a.x, b.x)]);
            } else if (a.x === b.x && a.y !== b.y) {
                endOfUpright(a, b);
                endOfUpright(b, a);
            }
        }
    }
    return [...ends.values()].filter(({at, up, down}) => {
        const spans = up && down ? level.get(at.y) ?? [] : [];
        return spans.some(([from, to]) => from < at.x && to >= at.x)
            && spans.some(([from, to]) => from <= at.x && to > at.x);
    }).map(({at}) => point(at.x, at.y));
}

