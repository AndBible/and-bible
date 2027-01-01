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

// Who is where in a family tree: the page data is read, and each person gets one position, the nearest one to the
// focus. The data comes from an untrusted file and can have any shape: everything is checked and nobody is followed
// twice.

import {KgTreeLink, KgTreePage} from "@/types/knowledge-graph";
import type {Block} from "@/utils/kg-tree-place";
import {highest, lowest, MAX_LINKS, MAX_PEOPLE} from "@/utils/kg-tree-sizes";

// Read

const KINDS: KgTreeLink["kind"][] = ["parent", "ancestor", "partner", "sibling"];

/** All links of one kind between the same two people: one line stands for them. People are numbers here. */
export interface Relation {
    kind: KgTreeLink["kind"]
    from: number
    to: number
    roles: string[]
    uncertain: boolean
    seq: number | null
    /** Of a partner relation: the one who stands beside the other in the tree. */
    beside?: number
    /** Set when a line stands for it, or when it needs none. */
    drawn: boolean
}

export interface Family {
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

export const otherOf = (relation: Relation, id: number) => relation.from === id ? relation.to : relation.from;

export function read(page: KgTreePage): Family {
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

// Assign

/** A person above the focus (or the focus), with what stands above them. */
export interface UpUnit {
    id: number
    row: number
    parents: UpUnit[]
    /** Far ancestors, who stand in the top row. */
    far: number[]
}

/** The focus or a descendant, with partners and children. */
export interface DownUnit {
    id: number
    row: number
    /** The person first, then partners and co-parents. */
    columns: Column[]
}

export interface Column {
    id: number
    /**
     * Set when this person has their box elsewhere: the column holds only the children that they share with the person
     * of the unit.
     */
    away?: boolean
    /** The partner link to the person of the unit; a co-parent may have none. */
    partner?: Relation
    /** The children of this column's person and the person of the unit; of the first column: of the person alone. */
    children: DownUnit[]
    /** Where the block of the children starts, and its shelves: known when placed. */
    block?: Block
    blockX?: number
    /** Across: where the line to the block of the children comes down. Known when placed. */
    middle?: number
}

export interface Tree {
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

export function assign(family: Family): Tree {
    const rowOf: number[] = new Array(family.keys.length);
    const take: Take = (id, row) => {
        if (rowOf[id] !== undefined) return false;
        rowOf[id] = row;
        return true;
    };
    const {focus} = family;
    take(focus, 0);
    const up = assignAncestors(family, take);
    const partners = partnerColumns(family, focus, 0, take);
    const siblings = family.siblings[focus].map(r => otherOf(r, focus)).filter(id => take(id, 0)).sort((a, b) => a - b);
    const down = assignDescendants(family, partners, rowOf, take);
    const lowestRow = highest(rowOf.filter(row => row !== undefined));
    const rest = family.keys.map((_, id) => id).filter(id => take(id, lowestRow + 1));
    return {up, down, siblings, rest, rowOf};
}

/** Those without a role first, otherwise in the given order. */
const unmarkedFirst = <T>(list: T[], marked: (item: T) => boolean) =>
    [...list].sort((a, b) => Number(marked(a)) - Number(marked(b)));

/** The partners of [id] who have no place yet. */
function partnerColumns(family: Family, id: number, row: number, take: Take): Column[] {
    const columns: Column[] = [];
    for (const relation of unmarkedFirst(family.partners[id], r => r.roles.length > 0)) {
        const other = otherOf(relation, id);
        if (!take(other, row)) continue;
        relation.beside = other;
        columns.push({id: other, partner: relation, children: []});
    }
    return columns;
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
    unit.columns.push(...partnerColumns(family, unit.id, unit.row, take));
    const children = family.children[unit.id].filter(r => rowOf[r.from] === undefined);
    sortByBirth(family, children);
    const isChild = new Set(children.map(r => r.from));
    const others = children.flatMap(child => family.parents[child.from]).filter(r => !isChild.has(r.to));
    const withRole = new Set(others.filter(r => r.roles.length > 0).map(r => r.to));
    for (const id of unmarkedFirst(others.map(r => r.to), to => withRole.has(to))) {
        if (take(id, unit.row)) unit.columns.push({id, children: []});
    }
    const columnOf = new Map(unit.columns.map((column, index) => [column.id, index]));
    const alone: DownUnit[] = [];
    const units = children.map(({from}) => {
        // The first column that is the other parent, else the person alone.
        const indexes = family.parents[from].map(r => columnOf.get(r.to) ?? 0).filter(index => index > 0);
        const child = unitOf(from, unit.row + 1);
        take(from, child.row);
        if (indexes.length > 0) unit.columns[lowest(indexes)].children.push(child);
        else alone.push(child);
        return child;
    });
    // A child of this person is not elsewhere: they get their box right here, below.
    const elsewhere = (id: number) => family.parents[id].map(r => r.to).filter(to => !columnOf.has(to) && !isChild.has(to));
    addAwayColumns(unit, alone, elsewhere);
    return units;
}

/**
 * Two or more children whose other parent stands [elsewhere] get a column of their own, after the partners. Else each
 * would need a long line of their own to that parent. The others stay with the person of the unit.
 */
function addAwayColumns(unit: DownUnit, children: DownUnit[], elsewhere: (id: number) => number[]) {
    const count = new Map<number, number>();
    const others = children.map(child => elsewhere(child.id));
    others.flat().forEach(id => count.set(id, (count.get(id) ?? 0) + 1));
    // Of several such parents the one with the most children here.
    const chosen = others.map(ids => ids.reduce<number | undefined>(
        (best, id) => best === undefined || count.get(id)! > count.get(best)! ? id : best, undefined));
    const groups = new Map<number, DownUnit[]>();
    children.forEach((child, i) => {
        const id = chosen[i];
        if (id === undefined) return;
        const group = groups.get(id) ?? [];
        groups.set(id, group);
        group.push(child);
    });
    const away = new Set<DownUnit>();
    for (const [id, group] of groups) {
        if (group.length < 2) continue;
        group.forEach(child => away.add(child));
        unit.columns.push({id, away: true, children: group});
    }
    unit.columns[0].children = children.filter(child => !away.has(child));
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

