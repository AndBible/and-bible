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

// Where the boxes and lines of a family tree page go. One unit is 1/16 em: the page draws everything in em.
//
// The page data comes from an untrusted file and can have any shape: everything is checked, everyone gets exactly
// one place and nobody is followed twice. The work is done in four phases:
//   1. read:    people and links as numbers, with what does not count left out
//   2. assign:  each person gets one position in the tree, the nearest one to the focus
//   3. place:   measure the parts of the tree and give every box its coordinates
//   4. connect: draw the lines

import {KgTreeLink, KgTreePage} from "@/types/knowledge-graph";

export const BOX_W = 112;
export const BOX_H = 52;
export const GAP_X = 12;
/** Free room around the whole tree. */
export const MARGIN = 8;
/** Room for a mark that touches a box from above or below. */
export const MARK_H = 18;
/** The part of a line that stays visible beyond a mark. */
export const STUB = 14;
/** Between parallel horizontal lines. */
export const LANE = 10;
/** Room at the start of a wrapped block of children, for the line to the further rows. */
export const GUTTER = 14;
export const MAX_LINKS = 5000;
/** A page has at most 500 people. More than this could overflow the stack, as the tree is walked by recursion. */
const MAX_PEOPLE = 1000;

/** From a box to the first line beside it. */
const CLEARANCE = MARK_H + STUB;
const CELL = BOX_W + GAP_X;
/** How far aside a second line leaves a box, so that it does not run on top of the first one. */
const ASIDE = 10;

export interface TreeMark {
    /** Distinct data words, not translated. */
    roles: string[]
    uncertain: boolean
}

export interface TreeBox {
    key: string
    /** The top start corner. */
    x: number
    y: number
    w: number
    h: number
    /** The generation: 0 is the focus, -1 the parents, 1 the children. */
    row: number
    isFocus: boolean
    /** What stands at the line above the box: of the parent and sibling links of this person. */
    above: TreeMark
    /** At the line below: of the partner links placed at this person, and "ancestor" for a far ancestor. */
    below: TreeMark
}

export interface TreePoint {
    x: number
    y: number
}

export interface TreeLine {
    from: string
    /** One line can stand for the links of a child to both parents. */
    to: string[]
    kind: KgTreeLink["kind"]
    dashed: boolean
    dotted: boolean
    /** A polyline. */
    points: TreePoint[]
}

/** A part that several lines share. */
export interface TreeTrunk {
    points: TreePoint[]
    dashed: boolean
}

export interface TreeLayout {
    boxes: TreeBox[]
    lines: TreeLine[]
    trunks: TreeTrunk[]
    width: number
    height: number
}

// Not Math.min(...list): a list of the data can be too long for that.
const lowest = (list: number[]) => list.reduce((a, b) => Math.min(a, b), Infinity);
const highest = (list: number[]) => list.reduce((a, b) => Math.max(a, b), -Infinity);

// 1. Read

const KINDS: KgTreeLink["kind"][] = ["parent", "ancestor", "partner", "sibling"];

/** All links of one kind between the same two people: one line stands for them. People are numbers here. */
interface Relation {
    kind: KgTreeLink["kind"]
    from: number
    to: number
    roles: string[]
    uncertain: boolean
    seq: number | null
    /** Set when a line stands for it, or when it needs none. */
    drawn: boolean
}

interface Family {
    keys: string[]
    names: string[]
    focus: number
    relations: Relation[]
    /** By person: the relations to their parents and children, and those of the other kinds that they are in. */
    parents: Relation[][]
    children: Relation[][]
    partners: Relation[][]
    siblings: Relation[][]
    /** Of the person in [from]: to the far ancestors. */
    ancestors: Relation[][]
}

const otherOf = (relation: Relation, id: number) => relation.from === id ? relation.to : relation.from;

function read(page: KgTreePage): Family {
    const keys: string[] = [];
    const names: string[] = [];
    const ids = new Map<string, number>();
    for (const person of Array.isArray(page?.people) ? page.people : []) {
        const key = person?.ref?.key;
        if (typeof key !== "string" || ids.has(key) || keys.length >= MAX_PEOPLE) continue;
        ids.set(key, keys.length);
        keys.push(key);
        names.push(typeof person.ref.name === "string" ? person.ref.name : key);
    }
    const lists = (): Relation[][] => keys.map(() => []);
    const family: Family = {
        keys, names, focus: ids.get(page?.focus?.key) ?? 0, relations: [],
        parents: lists(), children: lists(), partners: lists(), siblings: lists(), ancestors: lists(),
    };
    const known = new Map<string, Relation>();
    for (const link of Array.isArray(page?.links) ? page.links.slice(0, MAX_LINKS) : []) {
        const from = ids.get(link?.from as string);
        const to = ids.get(link?.to as string);
        if (from === undefined || to === undefined || from === to || !KINDS.includes(link.kind)) continue;
        // Partners and siblings are the same both ways round, the other kinds are not.
        const bothWays = link.kind === "partner" || link.kind === "sibling";
        const id = bothWays && from > to ? `${link.kind} ${to} ${from}` : `${link.kind} ${from} ${to}`;
        let relation = known.get(id);
        if (!relation) {
            relation = {kind: link.kind, from, to, roles: [], uncertain: false, seq: null, drawn: false};
            known.set(id, relation);
            addRelation(family, relation);
        }
        if (typeof link.role === "string") relation.roles.push(link.role);
        relation.uncertain ||= link.certainty === "uncertain";
        if (relation.seq === null && Number.isFinite(link.seq)) relation.seq = link.seq;
    }
    return family;
}

function addRelation(family: Family, relation: Relation) {
    const {kind, from, to} = relation;
    family.relations.push(relation);
    if (kind === "parent") {
        family.parents[from].push(relation);
        family.children[to].push(relation);
    } else if (kind === "ancestor") {
        family.ancestors[from].push(relation);
    } else {
        const lists = kind === "partner" ? family.partners : family.siblings;
        lists[from].push(relation);
        lists[to].push(relation);
    }
}

// 2. Assign

/** A person above the focus (or the focus), with what stands above them. */
interface UpUnit {
    id: number
    row: number
    parents: UpUnit[]
    /** Far ancestors, who stand in the top row. */
    far: number[]
}

/** The focus or a descendant, with partners and children. */
interface DownUnit {
    id: number
    row: number
    /** The person first, then partners and co-parents. */
    columns: Column[]
}

interface Column {
    id: number
    /** The partner link to the person of the unit; a co-parent may have none. */
    partner?: Relation
    /** The children of this column's person and the person of the unit; of the first column: of the person alone. */
    children: DownUnit[]
    /** Where the block of the children starts, and its shelves: known when placed. */
    block?: Block
    blockX?: number
}

interface Tree {
    /** The focus first, then the ancestors, generation by generation. */
    up: UpUnit[]
    /** The focus first, then everyone below, generation by generation. */
    down: DownUnit[]
    siblings: number[]
    /** People who are not connected to the focus in a way that the tree shows. */
    rest: number[]
    rowOf: number[]
}

/** Gives a person their row, unless they have one already. */
type Take = (id: number, row: number) => boolean

function assign(family: Family): Tree {
    const rowOf: number[] = new Array(family.keys.length);
    const take: Take = (id, row) => {
        if (rowOf[id] !== undefined) return false;
        rowOf[id] = row;
        return true;
    };
    const {focus} = family;
    take(focus, 0);
    const up = assignAncestors(family, take);
    const partners: Column[] = family.partners[focus]
        .map(relation => ({id: otherOf(relation, focus), partner: relation, children: []}))
        .filter(column => take(column.id, 0));
    const siblings = family.siblings[focus].map(r => otherOf(r, focus)).filter(id => take(id, 0)).sort((a, b) => a - b);
    const down = assignDescendants(family, partners, rowOf, take);
    const lowestRow = highest(rowOf.filter(row => row !== undefined));
    const rest = family.keys.map((_, id) => id).filter(id => take(id, lowestRow + 1));
    return {up, down, siblings, rest, rowOf};
}

/** Breadth first, so that everyone is above the nearest child; then the far ancestors above them. */
function assignAncestors(family: Family, take: Take): UpUnit[] {
    const units: UpUnit[] = [{id: family.focus, row: 0, parents: [], far: []}];
    // The list grows while it is walked: breadth first.
    for (const child of units) {
        for (const {to} of family.parents[child.id]) {
            if (!take(to, child.row - 1)) continue;
            const unit: UpUnit = {id: to, row: child.row - 1, parents: [], far: []};
            child.parents.push(unit);
            units.push(unit);
        }
    }
    const farRow = units[units.length - 1].row - 1;
    for (const unit of units) {
        unit.far = family.ancestors[unit.id].map(r => r.to).filter(id => take(id, farRow));
    }
    return units;
}

const unitOf = (id: number, row: number): DownUnit => ({id, row, columns: [{id, children: []}]});

/** Generation by generation, so that everyone is below the nearest parent. */
function assignDescendants(
    family: Family, focusPartners: Column[], rowOf: number[], take: Take,
): DownUnit[] {
    const focus = unitOf(family.focus, 0);
    focus.columns.push(...focusPartners);
    const units = [focus];
    for (const unit of units) {
        units.push(...assignFamilyOf(family, unit, rowOf, take));
    }
    return units;
}

/** Adds the partners, co-parents and children of [unit]; returns the units of the children. */
function assignFamilyOf(family: Family, unit: DownUnit, rowOf: number[], take: Take): DownUnit[] {
    for (const relation of family.partners[unit.id]) {
        const id = otherOf(relation, unit.id);
        if (take(id, unit.row)) unit.columns.push({id, partner: relation, children: []});
    }
    const children = family.children[unit.id].filter(r => rowOf[r.from] === undefined);
    sortByBirth(family, children);
    const isChild = new Set(children.map(r => r.from));
    for (const {from} of children) {
        for (const {to} of family.parents[from]) {
            if (!isChild.has(to) && take(to, unit.row)) unit.columns.push({id: to, children: []});
        }
    }
    const columnOf = new Map(unit.columns.map((column, index) => [column.id, index]));
    return children.map(({from}) => {
        // The first column that is the other parent, else the person alone.
        const others = family.parents[from].map(r => columnOf.get(r.to) ?? 0).filter(index => index > 0);
        const child = unitOf(from, unit.row + 1);
        take(from, child.row);
        unit.columns[others.length > 0 ? lowest(others) : 0].children.push(child);
        return child;
    });
}

/** In the order of birth; by name when no order is known at all. People come already in the order of the page. */
function sortByBirth(family: Family, children: Relation[]) {
    if (children.every(r => r.seq === null)) {
        children.sort((a, b) => family.names[a.from].localeCompare(family.names[b.from]) || a.from - b.from);
    } else {
        const seq = (r: Relation) => r.seq ?? Number.MAX_VALUE;
        children.sort((a, b) => (seq(a) - seq(b)) || a.from - b.from);
    }
}

// 3. Place

/** Top start corners by person. */
type Places = TreePoint[]

/** A rectangle with a subtree in it; nothing else is inside. */
interface Part {
    width: number
    height: number
    place: (x: number, y: number, places: Places) => void
}

interface Shelf {
    parts: Part[]
    width: number
    height: number
    /** How many box widths are in it. */
    cells: number
}

/** Parts in rows, each of which has room for [maxPerRow] boxes side by side. */
function shelve(parts: Part[], maxPerRow: number): Shelf[] {
    const shelves: Shelf[] = [];
    for (const part of parts) {
        const cells = Math.max(1, Math.round(part.width / CELL));
        let shelf = shelves[shelves.length - 1];
        if (!shelf || shelf.cells + cells > maxPerRow) {
            shelf = {parts: [], width: -GAP_X, height: 0, cells: 0};
            shelves.push(shelf);
        }
        shelf.parts.push(part);
        shelf.width += GAP_X + part.width;
        shelf.height = Math.max(shelf.height, part.height);
        shelf.cells += cells;
    }
    return shelves;
}

/** The children of one column. */
interface Block {
    shelves: Shelf[]
    width: number
    height: number
    /** Of the room for the line to further shelves. */
    gutter: number
}

function makeBlock(parts: Part[], maxPerRow: number): Block {
    const shelves = shelve(parts, maxPerRow);
    const gutter = shelves.length > 1 ? GUTTER : 0;
    const width = shelves.reduce((widest, s) => Math.max(widest, s.width), 0);
    const height = shelves.reduce((sum, s) => sum + s.height, 0) + Math.max(0, shelves.length - 1) * 2 * CLEARANCE;
    return {shelves, width: width + gutter, height, gutter};
}

function placeShelves(block: Block, x: number, y: number, places: Places) {
    const inner = block.width - block.gutter;
    let top = y;
    for (const shelf of block.shelves) {
        let left = x + block.gutter + (inner - shelf.width) / 2;
        for (const part of shelf.parts) {
            part.place(left, top, places);
            left += part.width + GAP_X;
        }
        top += shelf.height + 2 * CLEARANCE;
    }
}

/** From the bottom of a row with partners or children to the lane of the partners. */
const partnerLane = (top: number) => top + BOX_H + CLEARANCE;
/** The lane that the children of a column hang from. */
const childLane = (top: number) => partnerLane(top) + LANE;
const childTop = (top: number) => childLane(top) + CLEARANCE;

/** The columns side by side, each person centred over the block of their children. */
function downPart(unit: DownUnit, maxPerRow: number): Part {
    const columns = unit.columns.map(column => {
        const block = makeBlock(column.children.map(child => downPart(child, maxPerRow)), maxPerRow);
        column.block = block;
        return {column, block, width: Math.max(BOX_W, block.width)};
    });
    const width = columns.reduce((sum, c) => sum + c.width + GAP_X, -GAP_X);
    const blockHeight = highest(columns.map(c => c.block.height));
    const height = blockHeight > 0 ? childTop(0) + blockHeight : columns.length > 1 ? partnerLane(0) : BOX_H;
    return {
        width, height, place: (x, y, places) => {
            let left = x;
            for (const {column, block, width} of columns) {
                places[column.id] = {x: left + (width - BOX_W) / 2, y};
                column.blockX = left + (width - block.width) / 2;
                placeShelves(block, column.blockX, childTop(y), places);
                left += width + GAP_X;
            }
        },
    };
}

/** The parents and far ancestors side by side, the person centred below them. Only across: heights come later. */
function upPart(unit: UpUnit): Part {
    const above = unit.parents.map(upPart).concat(unit.far.map(id => ({
        width: BOX_W, height: BOX_H, place: (x: number, y: number, places: Places) => places[id] = {x, y},
    })));
    const aboveWidth = above.reduce((sum, part) => sum + part.width + GAP_X, -GAP_X);
    const width = Math.max(BOX_W, aboveWidth);
    return {
        width, height: BOX_H, place: (x, y, places) => {
            places[unit.id] = {x: x + (width - BOX_W) / 2, y};
            let left = x + (width - aboveWidth) / 2;
            for (const part of above) {
                part.place(left, y, places);
                left += part.width + GAP_X;
            }
        },
    };
}

/**
 * Places the focus with everyone below, and the siblings right before the focus box; they take only the height of row
 * 0, so they stand above whatever hangs from the focus. Returns the height of all of it.
 */
function placeDown(tree: Tree, maxPerRow: number, places: Places): number {
    const part = downPart(tree.down[0], maxPerRow);
    part.place(0, 0, places);
    const start = places[tree.down[0].id].x - tree.siblings.length * CELL;
    tree.siblings.forEach((id, i) => places[id] = {x: start + i * CELL, y: 0});
    return part.height;
}

/** The people without a place in the tree, in a grid under everything. */
function placeRest(ids: number[], top: number, maxPerRow: number, places: Places) {
    const columns = Math.min(maxPerRow, ids.length);
    ids.forEach((id, i) => places[id] = {
        x: (i % columns) * CELL,
        y: top + Math.floor(i / columns) * (BOX_H + 2 * CLEARANCE),
    });
}

// 4. Connect

/** Collects what is drawn. */
class Drawing {
    lines: TreeLine[] = [];
    trunks: TreeTrunk[] = [];

    constructor(private family: Family, readonly places: Places) {
    }

    line(kind: TreeLine["kind"], from: number, to: number[], points: TreePoint[], uncertain: boolean) {
        const {keys} = this.family;
        const dotted = kind === "ancestor";
        this.lines.push({
            from: keys[from], to: to.map(id => keys[id]), kind, points, dotted, dashed: uncertain && !dotted,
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
            this.line(kind, from, to, [point(x, y), point(x, this.places[id].y)], uncertain);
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

const point = (x: number, y: number): TreePoint => ({x, y});
const middle = (place: TreePoint) => place.x + BOX_W / 2;

/** The partner and child lines of the units. */
function connectDown(family: Family, drawing: Drawing, units: DownUnit[]) {
    for (const unit of units) {
        if (unit.columns.length > 1) connectPartners(drawing, unit);
        for (const column of unit.columns) {
            if (column.children.length > 0) connectChildren(family, drawing, unit, column);
        }
    }
}

function connectPartners(drawing: Drawing, unit: DownUnit) {
    const {places} = drawing;
    const person = places[unit.id];
    const others = unit.columns.slice(1);
    const lane = partnerLane(person.y);
    for (const {id, partner} of others) {
        const vertical = [point(middle(places[id]), lane), point(middle(places[id]), places[id].y + BOX_H)];
        if (partner) {
            partner.drawn = true;
            drawing.line("partner", partner.from, [partner.to], vertical, partner.uncertain);
        } else {
            drawing.trunk(vertical, false);
        }
    }
    const turn = person.x + BOX_W + GAP_X / 2;
    drawing.trunk([
        point(person.x + BOX_W, person.y + BOX_H / 2),
        point(turn, person.y + BOX_H / 2),
        point(turn, lane),
        point(middle(places[others[others.length - 1].id]), lane),
    ], others.every(c => c.partner?.uncertain));
}

/** From the column box down to the lane of each shelf, by way of the gutter for the further ones. */
function connectChildren(family: Family, drawing: Drawing, unit: DownUnit, column: Column) {
    const {places} = drawing;
    const box = places[column.id];
    const stemX = middle(box);
    const parents = column.id === unit.id ? [unit.id] : [unit.id, column.id];
    const {shelves, gutter} = column.block!;
    const gutterX = column.blockX! + GUTTER / 2;
    const lanes: number[] = [];
    let allDashed = true;
    let start = 0;
    for (const shelf of shelves) {
        const drops = column.children.slice(start, start + shelf.parts.length).map(({id}): Drop => {
            const relations = family.parents[id].filter(r => parents.includes(r.to));
            relations.forEach(r => r.drawn = true);
            const uncertain = relations.some(r => r.uncertain);
            return {id, x: middle(places[id]), kind: "parent", from: id, to: relations.map(r => r.to), uncertain};
        });
        const first = start === 0;
        const lane = first ? childLane(box.y) : places[drops[0].id].y - CLEARANCE;
        const stems = first ? (gutter > 0 ? [stemX, gutterX] : [stemX]) : [gutterX];
        allDashed = drawing.comb(lane, stems, drops) && allDashed;
        lanes.push(lane);
        start += shelf.parts.length;
    }
    // A partner's line starts at the lane that it hangs from, the person's own at the box.
    const stemTop = column.id === unit.id ? box.y + BOX_H : partnerLane(box.y);
    drawing.trunk([point(stemX, stemTop), point(stemX, lanes[0])], allDashed);
    if (lanes.length > 1) {
        drawing.trunk([point(gutterX, lanes[0]), point(gutterX, lanes[lanes.length - 1])], allDashed);
    }
}

/** A horizontal line between two rows, and what hangs on it. Lanes that overlap get different heights. */
interface Bus {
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
class Ports {
    private taken = new Map<string, object>();

    constructor(private places: Places) {
    }

    /** The x for a line of [owner] at the box of [id], which runs through the channels above [rows]. */
    claim(owner: object, id: number, ...rows: number[]): number {
        // 0, 10, -10, 20, -20 ... and when the width of the box is used up, the same again with half the step.
        let step = ASIDE;
        let n = 0;
        for (;;) {
            const offset = Math.ceil(n / 2) * (n % 2 === 1 ? step : -step);
            if (Math.abs(offset) >= BOX_W / 2) {
                step /= 2;
                n = 0;
                continue;
            }
            const x = middle(this.places[id]) + offset;
            const at = rows.map(row => `${row} ${x}`);
            if (at.every(spot => (this.taken.get(spot) ?? owner) === owner)) {
                at.forEach(spot => this.taken.set(spot, owner));
                return x;
            }
            n++;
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
function parentBuses(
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
        const drops = set.children.map(({id, relations}): Drop => {
            relations.forEach(r => r.drawn = true);
            const uncertain = relations.some(r => r.uncertain);
            return {id, x: ports.claim(set, id, row), kind: "parent", from: id, to: set.parents, uncertain};
        });
        return combBus(drawing, row, stems, BOX_H, drops);
    });
}

/** One bus from the focus to all siblings who have no common parent with it; the others need no line. */
function siblingBuses(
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
function ancestorBuses(family: Family, drawing: Drawing, ports: Ports, rowOf: number[], up: UpUnit[]): Bus[] {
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
            drawing.line("ancestor", unit.id, [to], points, false);
        })));
    }
    return buses;
}

/** Gives each bus a lane in the channel above its row: the first one that is free along the whole of it. */
function assignLanes(buses: Bus[]): { lanes: Map<Bus, number>, count: Map<number, number> } {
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

/** Every relation without a line yet: straight from box to box. */
function connectRest(family: Family, drawing: Drawing) {
    const {places} = drawing;
    for (const {kind, from, to, uncertain, drawn} of family.relations) {
        if (drawn) continue;
        const a = places[from];
        const b = places[to];
        let points: TreePoint[];
        if (a.y !== b.y) {
            const down = a.y < b.y ? BOX_H : 0;
            points = [point(middle(a), a.y + down), point(middle(b), b.y + BOX_H - down)];
        } else {
            const right = a.x < b.x ? BOX_W : 0;
            points = [point(a.x + right, a.y + BOX_H / 2), point(b.x + BOX_W - right, b.y + BOX_H / 2)];
        }
        drawing.line(kind, from, [to], points, uncertain);
    }
}

// All of it

function marks(family: Family): { above: TreeMark[], below: TreeMark[] } {
    const empty = () => family.keys.map(() => ({roles: new Set<string>(), uncertain: false}));
    const above = empty();
    const below = empty();
    for (const {kind, from, to, roles, uncertain} of family.relations) {
        // Of a sibling or partner link the other one than the focus is marked, else [to].
        let mark = above[from];
        if (kind === "sibling") mark = above[to === family.focus ? from : to];
        if (kind === "partner") mark = below[to === family.focus ? from : to];
        if (kind === "ancestor") mark = below[to];
        (kind === "ancestor" ? ["ancestor"] : roles).forEach(role => mark.roles.add(role));
        mark.uncertain ||= uncertain;
    }
    const finish = (list: ReturnType<typeof empty>) => list.map(m => ({roles: [...m.roles], uncertain: m.uncertain}));
    return {above: finish(above), below: finish(below)};
}

const hasMark = (mark: TreeMark) => mark.roles.length > 0 || mark.uncertain;

/** Moves everything so that it starts at the margin, and measures it. */
function frame(boxes: TreeBox[], lines: TreeLine[], trunks: TreeTrunk[]): TreeLayout {
    let left = Infinity;
    let top = Infinity;
    let right = -Infinity;
    let bottom = -Infinity;
    const include = (x: number, y: number) => {
        left = Math.min(left, x);
        right = Math.max(right, x);
        top = Math.min(top, y);
        bottom = Math.max(bottom, y);
    };
    for (const box of boxes) {
        include(box.x, box.y - (hasMark(box.above) ? MARK_H : 0));
        include(box.x + box.w, box.y + box.h + (hasMark(box.below) ? MARK_H : 0));
    }
    const points = [...lines, ...trunks].map(l => l.points);
    points.forEach(list => list.forEach(p => include(p.x, p.y)));
    if (boxes.length === 0) {
        return {boxes, lines, trunks, width: 2 * MARGIN, height: 2 * MARGIN};
    }
    const moveX = MARGIN - left;
    const moveY = MARGIN - top;
    // No two lines may share a point object: it would be moved twice.
    for (const item of [...boxes, ...points.flat()]) {
        item.x += moveX;
        item.y += moveY;
    }
    return {boxes, lines, trunks, width: right + moveX + MARGIN, height: bottom + moveY + MARGIN};
}

/** The ancestors, centred on the focus, which has its place already. Their heights come later. */
function placeUp(focus: UpUnit, places: Places) {
    const upPlaces: Places = [];
    upPart(focus).place(0, 0, upPlaces);
    const shift = places[focus.id].x - upPlaces[focus.id].x;
    upPlaces.forEach((place, id) => {
        if (id !== focus.id) places[id] = {x: place.x + shift, y: place.y};
    });
}

/** The tops of the rows down to row 0: the channel above a row is as high as its lanes need. */
function rowTopsFor(topRow: number, laneCount: Map<number, number>): Map<number, number> {
    const tops = new Map<number, number>();
    let y = 0;
    for (let row = topRow; row <= 0; row++) {
        tops.set(row, y);
        y += BOX_H + 2 * CLEARANCE + Math.max(0, (laneCount.get(row + 1) ?? 0) - 1) * LANE;
    }
    return tops;
}

export function layoutTree(page: KgTreePage, opts: { maxPerRow?: number } = {}): TreeLayout {
    const family = read(page);
    if (family.keys.length === 0) return frame([], [], []);
    const maxPerRow = Number.isFinite(opts.maxPerRow) ? Math.max(1, Math.floor(opts.maxPerRow!)) : 6;
    const tree = assign(family);
    // The rows of the focus, the ancestors and the far ancestors, by person.
    const upRows = new Map(tree.up.flatMap(u => [u.id, ...u.far]).map(id => [id, tree.rowOf[id]]));
    const topRow = lowest([...upRows.values()]);

    // Across first: row 0 and everything below it starts at height 0 until the rows above are measured.
    const places: Places = [];
    const downHeight = placeDown(tree, maxPerRow, places);
    placeRest(tree.rest, downHeight + 2 * CLEARANCE, maxPerRow, places);
    placeUp(tree.up[0], places);

    const drawing = new Drawing(family, places);
    const ports = new Ports(places);
    const rowZero = tree.siblings.concat(tree.down[0].columns.map(c => c.id));
    const buses = [
        ...parentBuses(family, drawing, ports, tree.rowOf, upRows, rowZero),
        ...siblingBuses(family, drawing, ports, tree.rowOf, upRows),
        ...ancestorBuses(family, drawing, ports, tree.rowOf, tree.up),
    ];
    const {lanes, count} = assignLanes(buses);

    // Then down: move each row to its height, and draw what depends on it.
    const rowTops = rowTopsFor(topRow, count);
    places.forEach((place, id) => place.y = tree.rowOf[id] < 0 ? rowTops.get(tree.rowOf[id])! : place.y + rowTops.get(0)!);
    for (const bus of buses) {
        // Above the top row there is no row: only a sibling line of a tree without ancestors runs there.
        const above = rowTops.get(bus.row - 1) ?? -(BOX_H + 2 * CLEARANCE + (count.get(bus.row)! - 1) * LANE);
        bus.draw(above + BOX_H + CLEARANCE + lanes.get(bus)! * LANE);
    }
    connectDown(family, drawing, tree.down);
    connectRest(family, drawing);

    const {above, below} = marks(family);
    const boxes = family.keys.map((key, id) => ({
        key, x: places[id].x, y: places[id].y, w: BOX_W, h: BOX_H, row: tree.rowOf[id],
        isFocus: id === family.focus, above: above[id], below: below[id],
    }));
    return frame(boxes, drawing.lines, drawing.trunks);
}
