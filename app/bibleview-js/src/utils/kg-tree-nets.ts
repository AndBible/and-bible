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

// What is joined with what in a family tree. A net is a set of boxes joined by lines that belong together: children by
// their top edges, parents by their bottom edges. So a line never has to tell in words who the parent is.

import type {KgTreeLink} from "@/types/knowledge-graph";
import {Column, DownUnit, Family, otherOf, Relation, Tree} from "@/utils/kg-tree-family";
import type {Node, Places} from "@/utils/kg-tree-place";

export interface End {
    node: Node
    side: "top" | "bottom"
    /** All that this end stands for is uncertain; of a child: something of it. */
    uncertain: boolean
}

export interface Net {
    kind: KgTreeLink["kind"]
    ends: End[]
    /** Two neighbours joined from side to side. */
    level?: boolean
    /** Across: where it should go down to further rows. */
    riser?: number
    /** The children of a partner who are not of the person above that partner. */
    isOfPartnerAlone?: boolean
}

interface Kid {
    node: Node
    /** The parents that lines come from, with their relations. */
    sources: Map<number, Relation[]>
    uncertain: boolean
    column?: Column
    /** Of a partner and of the one above, which the line from the partner says alone. */
    isOfBoth: boolean
}

export function netsOf(family: Family, tree: Tree, places: Places): Net[] {
    const isShown = (id: number) => places.nodes[id] !== undefined;
    return [
        ...partnerNets(family, tree, places),
        ...parentNets(family, tree, places),
        ...siblingNets(family, places),
        ...family.ancestors.flatMap((relations, id) => {
            const far = relations.filter(r => isShown(r.to));
            if (!isShown(id) || far.length === 0) return [];
            const ends = far.map((r): End => ({node: places.nodes[r.to], side: "bottom", uncertain: r.uncertain}));
            return [{kind: "ancestor" as const, ends: [...ends, {node: places.nodes[id], side: "top" as const, uncertain: false}]}];
        }),
    ];
}

/** From each person to the partners in the row below; other partners are joined two by two. */
function partnerNets(family: Family, tree: Tree, {nodes, risers}: Places): Net[] {
    const nets: Net[] = [];
    const done = new Set<Relation>();
    for (const unit of tree.down) {
        const columns = unit.columns.filter(c => c.partner && nodes[c.id!]);
        if (columns.length === 0) continue;
        columns.forEach(c => done.add(c.partner!));
        const ends = columns.map((c): End => ({node: nodes[c.id!], side: "top", uncertain: c.partner!.uncertain}));
        const uncertain = ends.every(end => end.uncertain);
        nets.push({kind: "partner", ends: [{node: nodes[unit.id], side: "bottom", uncertain}, ...ends], riser: risers.get(unit)});
    }
    const inRow = neighbours(nodes);
    for (const relation of family.relations) {
        const [a, b] = [nodes[relation.from], nodes[relation.to]];
        if (relation.kind !== "partner" || done.has(relation) || !a || !b) continue;
        const [upper, lower] = a.band <= b.band ? [a, b] : [b, a];
        const {uncertain} = relation;
        nets.push({
            kind: "partner", level: inRow(a, b),
            ends: [{node: upper, side: "bottom", uncertain}, {node: lower, side: upper.band === lower.band ? "bottom" : "top", uncertain}],
        });
    }
    return nets;
}

function neighbours(nodes: Node[]) {
    const order = new Map<Node, number>();
    nodes.filter(Boolean).sort((a, b) => a.band - b.band || a.x - b.x).forEach((node, i) => order.set(node, i));
    return (a: Node, b: Node) => a.band === b.band && Math.abs(order.get(a)! - order.get(b)!) === 1;
}

/** One net for all children who have the same parents. */
function parentNets(family: Family, tree: Tree, places: Places): Net[] {
    const {nodes, risers} = places;
    const placeOf = new Map<number, { unit: DownUnit, column: Column }>();
    for (const unit of tree.down) {
        for (const column of unit.columns) column.children.forEach(child => placeOf.set(child.id, {unit, column}));
    }
    /** Whether lines of partners come to somebody from other people above than the one of the [unit]. */
    const hasOtherAbove = (unit: DownUnit, id: number) => family.partners[id].map(r => nodes[otherOf(r, id)])
        .some(other => other && other.id !== unit.id && other.band < nodes[id].band);
    /**
     * Partners below somebody with whom all their children are, and with nobody else who is shown: a line from the
     * partner alone says enough.
     */
    const tellsBoth = (unit: DownUnit, column: Column) => {
        if (!column.partner || hasOtherAbove(unit, column.id!)) return false;
        const here = new Set(column.children.map(child => child.id));
        return family.children[column.id!].filter(r => nodes[r.from] || here.has(r.from)).every(({from}) => {
            const parents = family.parents[from].map(r => r.to).filter(id => nodes[id]);
            return parents.length === 2 && parents.includes(unit.id);
        });
    };
    /** Those who stand below their partner. */
    const isBelow = new Set(tree.down.flatMap(unit => unit.columns).filter(c => c.partner).map(c => c.id!));

    const groups = new Map<string, Kid[]>();
    const add = (kid: Kid, name = "") => {
        if (kid.sources.size === 0) return;
        const id = [name, ...[...kid.sources.keys()].sort((a, b) => a - b)].join(" ");
        groups.set(id, [...groups.get(id) ?? [], kid]);
    };
    // The focus first, so that its lines get the middle of the boxes.
    for (const id of new Set([family.focus, ...family.keys.keys()])) {
        const relations = family.parents[id].filter(r => nodes[r.to]);
        if (!nodes[id] || relations.length === 0) continue;
        const place = placeOf.get(id);
        const implied = place && tellsBoth(place.unit, place.column) ? place.unit.id : null;
        add({
            node: nodes[id], column: place?.column, isOfBoth: implied !== null, uncertain: relations.some(r => r.uncertain),
            sources: new Map(relations.filter(r => r.to !== implied).map(r => [r.to, [r]])),
        }, implied === null ? "" : `with ${implied}`);
    }
    for (const node of nodes.filter(n => n?.group)) {
        const {unit, column, people} = node.group!;
        const links = people.map(id => family.parents[id]);
        const implied = tellsBoth(unit, column) ? unit.id : null;
        // They all have the same parents.
        const from = links[0].map(r => r.to).filter(id => id !== implied);
        add({
            node, column, isOfBoth: implied !== null, uncertain: links.every(list => list.some(r => r.uncertain)),
            sources: new Map(from.filter(id => nodes[id]).map(id => [id, links.flat().filter(r => r.to === id)])),
        }, `group ${node.id}`);
    }
    return [...groups.values()].map(kids => {
        const ends = [...kids[0].sources.keys()].map((id): End =>
            ({node: nodes[id], side: "bottom", uncertain: kids.every(kid => kid.sources.get(id)!.every(r => r.uncertain))}));
        const column = kids.map(kid => kid.column).find(Boolean);
        return {
            kind: "parent", riser: column && risers.get(column),
            isOfPartnerAlone: ends.length === 1 && isBelow.has(ends[0].node.id) && !kids[0].isOfBoth,
            ends: [...ends, ...kids.map(({node, uncertain}): End => ({node, side: "top", uncertain}))],
        };
    });
}

/** Siblings with a common parent in the tree need no line. One net joins all others of the focus. */
function siblingNets(family: Family, {nodes}: Places): Net[] {
    const parents = (id: number) => family.parents[id].map(r => r.to).filter(to => nodes[to]);
    const ofFocus: End[] = [];
    const nets: Net[] = [];
    for (const relation of family.relations) {
        const {kind, from, to, uncertain} = relation;
        if (kind !== "sibling" || !nodes[from] || !nodes[to]) continue;
        const known = new Set(parents(from));
        if (parents(to).some(id => known.has(id))) continue;
        const end = (id: number): End => ({node: nodes[id], side: "top", uncertain});
        if (from === family.focus || to === family.focus) ofFocus.push(end(otherOf(relation, family.focus)));
        else nets.push({kind, ends: [end(from), end(to)]});
    }
    if (ofFocus.length > 0) {
        const uncertain = ofFocus.every(end => end.uncertain);
        nets.unshift({kind: "sibling", ends: [{node: nodes[family.focus], side: "top", uncertain}, ...ofFocus]});
    }
    return nets;
}
