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

// The layout of a family tree: where its boxes and lines go. The work is done in four steps:
//   kg-tree-family:  people and links are read, and each person gets a position in the tree
//   kg-tree-place:   the parts of the tree are measured and the boxes get their coordinates across
//   kg-tree-connect: the lines, and with them the heights of the rows
//   here:            the marks beside the boxes, and the frame around it all

import {KgTreeLink, KgTreePage} from "@/types/knowledge-graph";
import {assign, Family, read} from "@/utils/kg-tree-family";
import {placeDown, placeRest, placeUp, Places} from "@/utils/kg-tree-place";
import {
    ancestorBuses, assignLanes, connectAway, connectDown, connectRest, Drawing, jointsOf, parentBuses, Ports, siblingBuses,
} from "@/utils/kg-tree-connect";
import {BOX_H, BOX_W, channelHeight, CLEARANCE, LANE, lowest, MARGIN, MARK_H} from "@/utils/kg-tree-sizes";

export * from "@/utils/kg-tree-sizes";

export interface TreeRole {
    /** A data word, not translated. */
    role: string
    /** Of a parent link of a child with more than one parent: the key of that parent; else null. */
    of: string | null
}

export interface TreeMark {
    /** Distinct. */
    roles: TreeRole[]
    uncertain: boolean
    /**
     * Of a child with more than one parent in the tree, of whom exactly one is doubtful: the key of that one, so that
     * the doubt can be told of the right parent. Else null.
     */
    uncertainOf: string | null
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
    /** Mostly one person. The arrow from a parent who stands elsewhere can stand for several children. */
    from: string[]
    /** One line can stand for the links of a child to both parents. */
    to: string[]
    kind: KgTreeLink["kind"]
    dashed: boolean
    dotted: boolean
    /** A straight line of a parent link: its points go from the parent to the child. */
    arrow: boolean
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
    /** Where four ways of one family meet, which would look like two unrelated lines crossing. */
    joints: TreePoint[]
    width: number
    height: number
}

function marks(family: Family): { above: TreeMark[], below: TreeMark[] } {
    // By role and parent, so that each is told once.
    const empty = () => family.keys.map(() => ({roles: new Map<string, TreeRole>(), uncertain: false}));
    const above = empty();
    const below = empty();
    for (const {kind, from, to, roles, uncertain, beside} of family.relations) {
        // Of a sibling link the other one than the focus is marked; of a partner link the one who stands beside
        // the other, or [to] of a straight line.
        let mark = above[from];
        if (kind === "sibling") mark = above[to === family.focus ? from : to];
        if (kind === "partner") mark = below[beside ?? to];
        if (kind === "ancestor") mark = below[to];
        const of = kind === "parent" && family.parents[from].length > 1 ? family.keys[to] : null;
        for (const role of kind === "ancestor" ? ["ancestor"] : roles) {
            mark.roles.set(JSON.stringify([role, of]), {role, of});
        }
        mark.uncertain ||= uncertain;
    }
    const finish = (list: ReturnType<typeof empty>, doubtful: (id: number) => string | null) =>
        list.map((m, id) => ({roles: [...m.roles.values()], uncertain: m.uncertain, uncertainOf: doubtful(id)}));
    const doubtfulSiblings = new Set(family.relations
        .filter(r => r.kind === "sibling" && r.uncertain)
        .map(r => r.to === family.focus ? r.from : r.to));
    const doubtfulParent = (id: number) => {
        // Then the doubt is not about the parent alone.
        if (doubtfulSiblings.has(id)) return null;
        const parents = family.parents[id];
        const unsure = parents.filter(r => r.uncertain);
        return parents.length > 1 && unsure.length === 1 ? family.keys[unsure[0].to] : null;
    };
    return {above: finish(above, doubtfulParent), below: finish(below, () => null)};
}

const hasMark = (mark: TreeMark) => mark.roles.length > 0 || mark.uncertain;

/** Moves everything so that it starts at the margin, and measures it. */
function frame(boxes: TreeBox[], lines: TreeLine[], trunks: TreeTrunk[], joints: TreePoint[]): TreeLayout {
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
    const points = [...lines, ...trunks].map(l => l.points).concat([joints]);
    points.forEach(list => list.forEach(p => include(p.x, p.y)));
    if (boxes.length === 0) {
        return {boxes, lines, trunks, joints, width: 2 * MARGIN, height: 2 * MARGIN};
    }
    const moveX = MARGIN - left;
    const moveY = MARGIN - top;
    // No two lines may share a point object: it would be moved twice.
    for (const item of [...boxes, ...points.flat()]) {
        item.x += moveX;
        item.y += moveY;
    }
    return {boxes, lines, trunks, joints, width: right + moveX + MARGIN, height: bottom + moveY + MARGIN};
}

/** The tops of the rows down to row 0: the channel above a row is as high as its lanes need. */
function rowTopsFor(topRow: number, laneCount: Map<number, number>): Map<number, number> {
    const tops = new Map<number, number>();
    let y = 0;
    for (let row = topRow; row <= 0; row++) {
        tops.set(row, y);
        y += BOX_H + channelHeight(laneCount.get(row + 1) ?? 0);
    }
    return tops;
}

export function layoutTree(page: KgTreePage, opts: { maxPerRow?: number } = {}): TreeLayout {
    const family = read(page);
    if (family.keys.length === 0) return frame([], [], [], []);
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
    const rowZero = tree.siblings.concat(tree.down[0].columns.filter(c => !c.away).map(c => c.id));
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
        const above = rowTops.get(bus.row - 1) ?? -(BOX_H + channelHeight(count.get(bus.row)!));
        bus.draw(above + BOX_H + CLEARANCE + lanes.get(bus)! * LANE);
    }
    connectDown(family, drawing, tree.down);
    // Before the straight lines, which run behind boxes and join nothing.
    const joints = jointsOf([...drawing.trunks, ...drawing.lines]);
    connectAway(family, drawing, tree.down);
    connectRest(family, drawing);

    const {above, below} = marks(family);
    const boxes = family.keys.map((key, id) => ({
        key, x: places[id].x, y: places[id].y, w: BOX_W, h: BOX_H, row: tree.rowOf[id],
        isFocus: id === family.focus, above: above[id], below: below[id],
    }));
    return frame(boxes, drawing.lines, drawing.trunks, joints);
}
