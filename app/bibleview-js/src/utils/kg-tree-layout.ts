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

// The layout of a family tree: where its boxes and lines go. The work is done in these steps:
//   kg-tree-family:  people and links are read, and each person gets a position in the tree
//   kg-tree-place:   the boxes get their places across and their rows; large groups are folded when there is no room
//   kg-tree-nets:    what is joined with what
//   kg-tree-connect: the lines, and with them the heights of the rows
//   here:            the marks beside the boxes, and the frame around it all

import {KgTreeLink, KgTreePage} from "@/types/knowledge-graph";
import {assign, Family, read, Tree} from "@/utils/kg-tree-family";
import {Group, groupKey, Node, Placer} from "@/utils/kg-tree-place";
import {netsOf} from "@/utils/kg-tree-nets";
import {connect} from "@/utils/kg-tree-connect";
import {boxSize, MARGIN, MARK_H} from "@/utils/kg-tree-sizes";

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

/** Children who are shown as one box. */
export interface TreeGroup {
    /** What they are called together: "children" unless the sex of all is known and the same. */
    word: Group["word"]
    /** In the order of the tree, without those who would hang from them. */
    people: string[]
}

export interface TreeBox {
    /** Of the person; of a group a name that no person has. */
    key: string
    /** The top start corner. */
    x: number
    y: number
    w: number
    h: number
    isFocus: boolean
    /** Stands below somebody as their partner. */
    isPartner: boolean
    group: TreeGroup | null
    /** What stands at the line above the box: of the parent and sibling links, and of the link to the partner above. */
    above: TreeMark
    /** At the line below: of the other partner links, and "ancestor" for a far ancestor. */
    below: TreeMark
}

export interface TreePoint {
    x: number
    y: number
}

export interface TreeLine {
    /** Lines with the same number belong together. Lines of different numbers only cross. */
    net: number
    kind: KgTreeLink["kind"]
    dashed: boolean
    dotted: boolean
    points: TreePoint[]
}

export interface TreeLayout {
    boxes: TreeBox[]
    lines: TreeLine[]
    /** Where four ways of one family meet, which would look like two unrelated lines crossing. */
    joints: TreePoint[]
    width: number
    height: number
}

export interface TreeOptions {
    /** The width that the tree should fit into. Without it nothing is folded. */
    room?: number
    /** The keys of the groups that the reader has opened. */
    opened?: ReadonlySet<string>
    /** The text of a group and of a mark, from which the widths of the boxes are estimated. */
    groupText?: (group: TreeGroup) => string
    markText?: (mark: TreeMark) => string
}

function marks(family: Family, tree: Tree): { above: TreeMark[], below: TreeMark[] } {
    // By role and parent, so that each is told once.
    const empty = () => family.keys.map(() => ({roles: new Map<string, TreeRole>(), uncertain: false}));
    const above = empty();
    const below = empty();
    const partners = new Map(tree.down.flatMap(unit => unit.columns).filter(c => c.partner).map(c => [c.partner!, c.id!]));
    for (const relation of family.relations) {
        const {kind, from, to, roles, uncertain} = relation;
        // Of a sibling link the other one than the focus is marked; of a partner link the one who stands below the
        // other, at their common line.
        let mark = above[from];
        if (kind === "sibling") mark = above[to === family.focus ? from : to];
        if (kind === "partner") mark = partners.has(relation) ? above[partners.get(relation)!] : below[to];
        if (kind === "ancestor") mark = below[to];
        const of = kind === "parent" && family.parents[from].length > 1 ? family.keys[to] : null;
        for (const role of kind === "ancestor" ? ["ancestor"] : roles) {
            mark.roles.set(JSON.stringify([role, of]), {role, of});
        }
        mark.uncertain ||= uncertain;
    }
    const finish = (list: ReturnType<typeof empty>, doubtful: (id: number) => string | null) =>
        list.map((m, id) => ({roles: [...m.roles.values()], uncertain: m.uncertain, uncertainOf: doubtful(id)}));
    const otherDoubts = new Set(family.relations
        .filter(r => r.uncertain && (r.kind === "sibling" || partners.has(r)))
        .map(r => partners.get(r) ?? (r.to === family.focus ? r.from : r.to)));
    const doubtfulParent = (id: number) => {
        // Then the doubt is not about the parent alone.
        if (otherDoubts.has(id)) return null;
        const parents = family.parents[id];
        const unsure = parents.filter(r => r.uncertain);
        return parents.length > 1 && unsure.length === 1 ? family.keys[unsure[0].to] : null;
    };
    return {above: finish(above, doubtfulParent), below: finish(below, () => null)};
}

const hasMark = (mark: TreeMark) => mark.roles.length > 0 || mark.uncertain;
const NO_MARK: TreeMark = {roles: [], uncertain: false, uncertainOf: null};

/** Moves everything so that it starts at the margin, and measures it. */
function frame(boxes: TreeBox[], lines: TreeLine[], joints: TreePoint[]): TreeLayout {
    if (boxes.length === 0) return {boxes, lines, joints, width: 2 * MARGIN, height: 2 * MARGIN};
    let [left, top, right, bottom] = [Infinity, Infinity, -Infinity, -Infinity];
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
    // No two lines share a point object: it would be moved twice.
    const points = lines.flatMap(line => line.points).concat(joints);
    points.forEach(p => include(p.x, p.y));
    for (const item of [...boxes, ...points]) {
        item.x += MARGIN - left;
        item.y += MARGIN - top;
    }
    return {boxes, lines, joints, width: right - left + 2 * MARGIN, height: bottom - top + 2 * MARGIN};
}

export function layoutTree(page: KgTreePage, options: TreeOptions = {}): TreeLayout {
    const {
        room = Infinity, opened = new Set<string>(),
        groupText = group => `${group.people.length} ${group.word}`, markText = () => "",
    } = options;
    const family = read(page);
    if (family.keys.length === 0) return frame([], [], []);
    const tree = assign(family);
    const {above, below} = marks(family, tree);
    const textOf = (mark: TreeMark) => hasMark(mark) ? markText(mark) : "";

    const sizes = family.names.map((name, id) => {
        const [first, second] = [above, below].map(list => textOf(list[id]));
        return boxSize(name, id === family.focus, first.length > second.length ? first : second);
    });
    const groupOf = ({column, word}: Group): TreeGroup => ({word, people: column.children.map(child => family.keys[child.id])});
    const placer = new Placer(family, tree, opened, id => sizes[id], group => boxSize(groupText(groupOf(group))));
    const places = placer.placeWithin(room - 2 * MARGIN);
    const nodes = places.nodes.filter(Boolean);
    const {tops, lines, joints} = connect(nodes, netsOf(family, tree, places), ({id}) => ({
        above: above[id] && hasMark(above[id]) ? MARK_H : 0, below: below[id] && hasMark(below[id]) ? MARK_H : 0,
    }));

    const partners = new Set(tree.down.flatMap(unit => unit.columns).filter(c => c.partner).map(c => c.id));
    // People in the order of the page, each group after the one that it hangs from.
    const order = ({id, group}: Node) => group ? (group.column.id ?? group.unit.id) + 0.5 : id;
    const boxes = [...nodes].sort((a, b) => order(a) - order(b)).map((node): TreeBox => ({
        key: node.group ? groupKey(family, node.group.unit, node.group.column) : family.keys[node.id],
        x: node.x, y: tops.get(node)!, w: node.w, h: node.h, isFocus: node.id === family.focus,
        isPartner: partners.has(node.id), group: node.group ? groupOf(node.group) : null,
        above: above[node.id] ?? NO_MARK, below: below[node.id] ?? NO_MARK,
    }));
    return frame(boxes, lines, joints);
}
