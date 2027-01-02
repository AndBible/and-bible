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

// Where the boxes of a family tree go: across, and in which row. Parts of the tree are measured and then put side by
// side. A part is a rectangle, so nothing else is between its boxes. The heights of the rows come later.

import {Column, DownUnit, Family, Tree, UpUnit} from "@/utils/kg-tree-family";
import {CLEAR, GAP_X, highest, MIN_FOLD} from "@/utils/kg-tree-sizes";

/** Children who are shown as one box. */
export interface Group {
    /** A name that no person has. */
    key: string
    unit: DownUnit
    column: Column
    /** All children of the column, or those of whom the same is said. In the order of the column. */
    people: number[]
    /** What they are called together: "children" unless the sex of all is known and the same. */
    word: "sons" | "daughters" | "children"
}

/** A box: of a person, or of a group. */
export interface Node {
    /** The number of the person; of a group a number after those of all people. */
    id: number
    /** The row: 0 is the focus. */
    band: number
    x: number
    w: number
    h: number
    group?: Group
}

export type Size = { w: number, h: number }

/** How much is done to make the tree narrower. */
interface Measures {
    /** The columns that are not folded whatever their size, by key. */
    opened: ReadonlySet<string>
    /** Only children of whom the same is said are folded together. */
    isExact: boolean
    /** Groups of this size and larger are one box. */
    foldFrom: number
    /** So many children without a family of their own stand side by side, the others below them. */
    perLine: number
    /** What is wider than this goes on below. */
    maxWidth: number
}

/** What the reader and the page before tell about the folding. */
export interface Folding {
    /** The keys of the groups that the reader has opened. */
    opened: ReadonlySet<string>
    /** The keys of people who were visible before the reader asked for more: nobody of them is hidden. */
    kept: ReadonlySet<string>
    /** What the words at a child say. Children of whom other things are said are better not in one box. */
    saidOf: (id: number) => string
}

/** What the keys of all groups of a column start with. */
const keyOf = (family: Family, unit: DownUnit, column: Column) =>
    JSON.stringify([unit.id, column.id, ...column.away].map(id => id === null ? null : family.keys[id]));
const withoutIndex = (key: string) => key.replace(/ \d+$/, "");

/** A rectangle with a part of the tree in it, [bands] rows high. */
interface Part {
    width: number
    bands: number
    /** A box alone. */
    single: boolean
    place: (x: number, band: number) => void
}

interface Shelf {
    parts: Part[]
    width: number
    bands: number
}

function shelve(parts: Part[], perShelf: number, maxWidth: number): Shelf[] {
    const shelves: Shelf[] = [];
    for (const part of parts) {
        let shelf = shelves[shelves.length - 1];
        if (!shelf || shelf.parts.length >= perShelf || shelf.width + GAP_X + part.width > maxWidth) {
            shelf = {parts: [], width: -GAP_X, bands: 0};
            shelves.push(shelf);
        }
        shelf.parts.push(part);
        shelf.width += GAP_X + part.width;
        shelf.bands = Math.max(shelf.bands, part.bands);
    }
    return shelves;
}

/** Parts side by side, in several rows when needed. */
interface Block {
    width: number
    bands: number
    place: (x: number, band: number) => void
    /** Across: where a line goes down to the further rows. Known when placed; only when there are any. */
    riser?: number
}

function blockOf(parts: Part[], perShelf: number, maxWidth: number): Block {
    const shelves = shelve(parts, perShelf, maxWidth);
    const gutter = shelves.length > 1 ? GAP_X : 0;
    const inner = Math.max(0, highest(shelves.map(s => s.width)));
    const block: Block = {
        width: inner + gutter,
        bands: shelves.reduce((sum, s) => sum + s.bands, 0),
        place: (x, band) => {
            if (gutter > 0) block.riser = x + CLEAR;
            let row = band;
            for (const shelf of shelves) {
                let left = x + gutter + (inner - shelf.width) / 2;
                for (const part of shelf.parts) {
                    part.place(left, row);
                    left += part.width + GAP_X;
                }
                row += shelf.bands;
            }
        },
    };
    return block;
}

/** The boxes, and where lines go down beside boxes that are in several rows. */
export interface Places {
    /** By id. Who is in a folded group has none. */
    nodes: Node[]
    /** To the further rows of the partners of a unit, or of the children of a column. */
    risers: Map<DownUnit | Column, number>
}

/** Puts the boxes of one tree in their places. */
export class Placer {
    private nodes: Node[] = [];
    private risers: Places["risers"] = new Map();
    private groups = 0;
    /** The units in which somebody is who must stay visible. */
    private kept = new Set<DownUnit>();
    /** The columns of which the reader has opened a group, by key. */
    private opened: ReadonlySet<string>;

    constructor(
        private family: Family, private tree: Tree, private folding: Folding,
        private sizeOf: (id: number) => Size, private sizeOfGroup: (group: Group) => Size,
    ) {
        this.opened = new Set([...folding.opened].map(withoutIndex));
        const isKept = (id: number | null) => id !== null && folding.kept.has(family.keys[id]);
        // From the last generation on, so that all below a unit are known before it.
        for (const unit of [...tree.down].reverse()) {
            if (isKept(unit.id) || unit.columns.some(c => isKept(c.id) || c.children.some(child => this.kept.has(child)))) {
                this.kept.add(unit);
            }
        }
    }

    /**
     * Nothing is changed when the tree fits into [room]. Else the large groups of children are folded, the largest
     * first, then children stand below each other, and last also partners and whole families. Opening a group folds no
     * other. Children of whom other things are said stay out of the groups when there is room for them.
     */
    placeWithin(room: number): Places {
        const sizes = this.tree.down.flatMap(unit => unit.columns.map(c => c.children.length)).filter(n => n >= MIN_FOLD);
        const folds = [...new Set(sizes)].sort((a, b) => b - a);
        const {down, up, rest} = this.tree;
        const partWith = (measures: Partial<Measures>) => this.downPart(
            down[0], {opened: this.opened, isExact: false, foldFrom: Infinity, perLine: Infinity, maxWidth: Infinity, ...measures});
        const choices = [true, false].flatMap(isExact => [Infinity, ...folds].map(foldFrom => ({foldFrom, isExact})));
        const fold = choices.find(choice => partWith({...choice, opened: new Set()}).width <= room) ?? {foldFrom: MIN_FOLD, isExact: false};
        const steps = [fold, ...[3, 2, 1].map(perLine => ({...fold, perLine})), {...fold, perLine: 3, maxWidth: room}];
        let part = partWith(steps[0]);
        for (let i = 1; i < steps.length && part.width > room; i++) part = partWith(steps[i]);
        part.place(0, 0);
        const focus = this.nodes[this.family.focus];
        const lines = this.placeSiblings(focus, room);
        this.placeUp(up[0], focus, lines);
        if (rest.length > 0) {
            const shelves = blockOf(rest.map(id => this.single(id)), 6, room);
            shelves.place(0, highest(this.placed().map(n => n.band)) + 1);
        }
        return {nodes: this.nodes, risers: this.risers};
    }

    private placed = () => this.nodes.filter(Boolean);

    private put(id: number, x: number, band: number, group?: Group) {
        const size = group ? this.sizeOfGroup(group) : this.sizeOf(id);
        this.nodes[id] = {id, x, band, ...size, group};
    }

    private single(id: number): Part {
        return {width: this.sizeOf(id).w, bands: 1, single: true, place: (x, band) => this.put(id, x, band)};
    }

    private groupPart(group: Group): Part {
        const id = this.family.keys.length + this.groups++;
        return {width: this.sizeOfGroup(group).w, bands: 1, single: true, place: (x, band) => this.put(id, x, band, group)};
    }

    /** The person above the partners, and those above their children. */
    private downPart(unit: DownUnit, measures: Measures): Part {
        if (unit.columns.length === 0) return this.single(unit.id);
        const {w} = this.sizeOf(unit.id);
        const hasPartners = unit.columns.some(c => c.id !== null);
        const block = blockOf(
            unit.columns.map(c => this.columnPart(unit, c, hasPartners, measures)), Infinity, measures.maxWidth);
        const width = Math.max(w, block.width);
        return {
            width, bands: 1 + block.bands, single: false, place: (x, band) => {
                this.put(unit.id, x + (width - w) / 2, band);
                block.place(x + (width - block.width) / 2, band + 1);
                if (block.riser !== undefined) this.risers.set(unit, block.riser);
            },
        };
    }

    /** Children without a partner stand as low as those of the partners. */
    private columnPart(unit: DownUnit, column: Column, hasPartners: boolean, measures: Measures): Part {
        const groups = this.groupsOf(unit, column, measures);
        const parts = column.children.flatMap(child => {
            const group = groups.find(({people}) => people.includes(child.id));
            if (!group) return [this.downPart(child, measures)];
            // It stands where the first of them would.
            return group.people[0] === child.id ? [this.groupPart(group)] : [];
        });
        const perShelf = parts.every(part => part.single) ? measures.perLine : Infinity;
        const block = blockOf(parts, perShelf, measures.maxWidth);
        const w = column.id === null ? 0 : this.sizeOf(column.id).w;
        const width = Math.max(w, block.width);
        const above = hasPartners ? 1 : 0;
        return {
            width, bands: above + block.bands, single: false, place: (x, band) => {
                if (column.id !== null) this.put(column.id, x + (width - w) / 2, band);
                block.place(x + (width - block.width) / 2, band + above);
                if (block.riser !== undefined) this.risers.set(column, block.riser);
            },
        };
    }

    /** The children of a column who are folded. */
    private groupsOf(unit: DownUnit, column: Column, {foldFrom, isExact, opened}: Measures): Group[] {
        const {family, folding} = this;
        const {children} = column;
        // The families of the children of the focus are there because the reader asked for them.
        const isAsked = unit.id === family.focus && children.some(child => child.columns.length > 0);
        if (children.length < foldFrom || isAsked || !haveSameParents(family, column)) return [];
        // All of a column are opened together, as they are not the same groups when there is less room.
        const key = keyOf(family, unit, column);
        if (opened.has(key)) return [];
        const kinds = new Map<string, number[]>();
        for (const {id} of children.filter(child => !this.kept.has(child))) {
            const kind = isExact ? folding.saidOf(id) : "";
            kinds.set(kind, [...kinds.get(kind) ?? [], id]);
        }
        return [...kinds.values()].filter(people => people.length >= MIN_FOLD)
            .map((people, index): Group => ({unit, column, people, word: wordFor(family, people), key: index === 0 ? key : `${key} ${index}`}));
    }

    /** On both sides of the focus; those for whom there is no [room] above it. Returns how many lines are above. */
    private placeSiblings(focus: Node, room: number): number {
        const before = [...this.tree.before].reverse();
        const after = [...this.tree.after];
        const widthOf = (ids: number[]) => ids.reduce((sum, id) => sum + GAP_X + this.sizeOf(id).w, 0);
        const fits = focus.w + widthOf(before) + widthOf(after) <= room;
        // As much on one side as on the other, so that the focus stays in the middle.
        const sideRoom = fits ? Infinity : (room - focus.w) / 2;
        const placeSide = (ids: number[], direction: 1 | -1) => {
            let edge = direction > 0 ? focus.x + focus.w : focus.x;
            while (ids.length > 0) {
                const {w} = this.sizeOf(ids[0]);
                const next = edge + direction * (GAP_X + w);
                if (Math.abs(next - focus.x - focus.w / 2) > sideRoom + focus.w / 2) break;
                this.put(ids.shift()!, direction > 0 ? next - w : next, 0);
                edge = next;
            }
        };
        placeSide(before, -1);
        placeSide(after, 1);
        const others = [...before.reverse(), ...after];
        if (others.length === 0) return 0;
        const block = blockOf(others.map(id => this.single(id)), Infinity, room);
        block.place(focus.x + focus.w / 2 - block.width / 2, -block.bands);
        return block.bands;
    }

    /** The ancestors, each above the middle of what hangs from them, and the far ancestors above all; [lines] are free. */
    private placeUp(top: UpUnit, focus: Node, lines: number) {
        const farBand = -1 - lines - highest(this.tree.up.map(unit => unit.height));
        const partOf = (unit: UpUnit): Part => {
            const above = unit.parents.map(partOf)
                .concat(unit.far.map(id => ({...this.single(id), place: x => this.put(id, x, farBand)})));
            const aboveWidth = above.reduce((sum, part) => sum + part.width + GAP_X, -GAP_X);
            const own = unit.height === 0 ? 0 : this.sizeOf(unit.id).w;
            const width = Math.max(own, aboveWidth);
            return {
                width, bands: 1, single: false, place: x => {
                    if (unit.height > 0) this.put(unit.id, x + (width - own) / 2, -lines - unit.height);
                    let left = x + (width - aboveWidth) / 2;
                    for (const part of above) {
                        part.place(left, 0);
                        left += part.width + GAP_X;
                    }
                },
            };
        };
        const part = partOf(top);
        part.place(focus.x + focus.w / 2 - part.width / 2, 0);
    }
}

/** Else one box could not say who the parents are. */
function haveSameParents(family: Family, {children}: Column): boolean {
    const first = new Set(family.parents[children[0].id].map(r => r.to));
    return children.every(({id}) => family.parents[id].length === first.size && family.parents[id].every(r => first.has(r.to)));
}

function wordFor(family: Family, people: number[]): Group["word"] {
    const genders = new Set(people.map(id => family.genders[id]));
    if (genders.size !== 1) return "children";
    return genders.has("m") ? "sons" : genders.has("f") ? "daughters" : "children";
}
