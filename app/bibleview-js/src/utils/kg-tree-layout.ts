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
//   kg-tree-bridges: where lines of couples cross
//   here:            the marks beside the boxes, and the frame around it all

import {KgTreeLink, KgTreePage} from "@/types/knowledge-graph";
import {assign, Family, read, Tree} from "@/utils/kg-tree-family";
import {Group, Node, Placer} from "@/utils/kg-tree-place";
import {netsOf} from "@/utils/kg-tree-nets";
import {connect} from "@/utils/kg-tree-connect";
import {bridgesOf} from "@/utils/kg-tree-bridges";
import {boxSize, groupSize, MARGIN, MARK_H} from "@/utils/kg-tree-sizes";

export * from "@/utils/kg-tree-sizes";

export interface TreeRole {
    /** A data word, not translated. */
    role: string
    /** Of a parent link of a child with more than one parent: the key of that parent; else null. */
    of: string | null
    /** Of a group: only some of its people have it. */
    some?: true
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
    /** Of a group: only the links of some of its people are uncertain. */
    some?: true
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
    /** What stands at the line above the box; of a group what is said of its people. Of a person: of the parent and sibling links, and of the link to the partner above. */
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
    /** On the lines of children who are not of the partner above their parent, where such a line starts. */
    rings: TreePoint[]
    /** Where the lines of two couples cross: the net whose line goes over the other one. */
    bridges: TreeBridge[]
    /** How many nets were left out because there are too many long lines. */
    omitted: number
    width: number
    height: number
}

export interface TreeBridge extends TreePoint {
    net: number
}

export interface TreeOptions {
    /** The width that the tree should fit into. Without it nothing is folded. */
    room?: number
    /** The keys of the groups that the reader has opened. */
    opened?: ReadonlySet<string>
    /** The keys of people who were visible before the reader asked for more. They are not folded. */
    kept?: ReadonlySet<string>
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

/** The same for all marks that say the same, in whatever order. */
const kindOf = ({roles, uncertain, uncertainOf}: TreeMark) =>
    JSON.stringify([roles.map(({role, of}) => JSON.stringify([role, of])).sort(), uncertain, uncertainOf]);

/** What is said of several people together. */
function commonMark(marks: TreeMark[]): TreeMark {
    const roles = new Map<string, { role: TreeRole, count: number }>();
    for (const role of marks.flatMap(mark => mark.roles)) {
        const id = JSON.stringify([role.role, role.of]);
        roles.set(id, {role, count: (roles.get(id)?.count ?? 0) + 1});
    }
    const some = (count: number) => count < marks.length ? {some: true as const} : {};
    const doubts = marks.filter(mark => mark.uncertain);
    const isSame = doubts.every(mark => mark.uncertainOf === doubts[0].uncertainOf);
    return {
        roles: [...roles.values()].map(({role, count}) => ({...role, ...some(count)})),
        uncertain: doubts.length > 0, uncertainOf: doubts.length > 0 && isSame ? doubts[0].uncertainOf : null,
        ...doubts.length > 0 ? some(doubts.length) : {},
    };
}

const hasMark = (mark: TreeMark) => mark.roles.length > 0 || mark.uncertain;
const noMark = (): TreeMark => ({roles: [], uncertain: false, uncertainOf: null});

/** Moves everything so that it starts at the margin, and measures it. */
function frame(boxes: TreeBox[], drawing: Pick<TreeLayout, "lines" | "joints" | "rings" | "omitted">): TreeLayout {
    const {lines, joints, rings, omitted} = drawing;
    if (boxes.length === 0) return {boxes, lines, joints, rings, bridges: [], omitted, width: 2 * MARGIN, height: 2 * MARGIN};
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
    const points = lines.flatMap(line => line.points).concat(joints, rings);
    points.forEach(p => include(p.x, p.y));
    for (const item of [...boxes, ...points]) {
        item.x += MARGIN - left;
        item.y += MARGIN - top;
    }
    return {
        boxes, lines, joints, rings, bridges: bridgesOf(lines), omitted,
        width: right - left + 2 * MARGIN, height: bottom - top + 2 * MARGIN,
    };
}

export function layoutTree(page: KgTreePage, options: TreeOptions = {}): TreeLayout {
    const {
        room = Infinity, opened = new Set<string>(), kept = new Set<string>(),
        groupText = group => `${group.people.length} ${group.word}`, markText = () => "",
    } = options;
    const family = read(page);
    if (family.keys.length === 0) return frame([], {lines: [], joints: [], rings: [], omitted: 0});
    const tree = assign(family);
    const {above, below} = marks(family, tree);
    const textOf = (mark: TreeMark) => hasMark(mark) ? markText(mark) : "";

    const sizes = family.names.map((name, id) => {
        const [first, second] = [above, below].map(list => textOf(list[id]));
        return boxSize(name, id === family.focus, first.length > second.length ? first : second);
    });
    const groupOf = ({people, word}: Group): TreeGroup => ({word, people: people.map(id => family.keys[id])});
    const markOfGroup = ({people}: Group) => commonMark(people.map(id => above[id]));
    const aboveOf = ({id, group}: Node) => group ? markOfGroup(group) : above[id];
    const belowOf = ({id, group}: Node) => group ? noMark() : below[id];
    const placer = new Placer(
        family, tree, {opened, kept, saidOf: id => kindOf(above[id])}, id => sizes[id],
        group => groupSize(groupText(groupOf(group)), textOf(markOfGroup(group))));
    const places = placer.placeWithin(room - 2 * MARGIN);
    const nodes = places.nodes.filter(Boolean);
    const {tops, ...drawing} = connect(nodes, netsOf(family, tree, places), node => ({
        above: hasMark(aboveOf(node)) ? MARK_H : 0, below: hasMark(belowOf(node)) ? MARK_H : 0,
    }));

    const partners = new Set(tree.down.flatMap(unit => unit.columns).filter(c => c.partner).map(c => c.id));
    // People in the order of the page, each group after the one that it hangs from.
    const order = ({id, group}: Node) => group ? (group.column.id ?? group.unit.id) + 0.5 : id;
    const boxes = [...nodes].sort((a, b) => order(a) - order(b)).map((node): TreeBox => ({
        key: node.group ? node.group.key : family.keys[node.id],
        x: node.x, y: tops.get(node)!, w: node.w, h: node.h, isFocus: node.id === family.focus,
        isPartner: partners.has(node.id), group: node.group ? groupOf(node.group) : null,
        above: aboveOf(node), below: belowOf(node),
    }));
    return frame(boxes, drawing);
}
