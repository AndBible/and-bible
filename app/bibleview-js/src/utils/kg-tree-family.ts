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
import {MAX_LINKS, MAX_PEOPLE} from "@/utils/kg-tree-sizes";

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
}

export interface Family {
    keys: string[]
    names: string[]
    genders: unknown[]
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
    const genders: unknown[] = [];
    const ids = new Map<string, number>();
    for (const person of Array.isArray(page?.people) ? page.people : []) {
        const key = person?.ref?.key;
        if (typeof key !== "string" || ids.has(key) || keys.length >= MAX_PEOPLE) continue;
        ids.set(key, keys.length);
        keys.push(key);
        names.push(typeof person.ref.name === "string" ? person.ref.name : key);
        genders.push(person.gender);
    }
    const lists = (): Relation[][] => keys.map(() => []);
    const family: Family = {
        keys, names, genders, focus: ids.get(page?.focus?.key) ?? 0, relations: [],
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
            relation = {kind: link.kind, from, to, roles: [], uncertain: false, seq: null};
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
    /** How many generations above the focus. */
    height: number
    parents: UpUnit[]
    /** Far ancestors, who stand above everyone else. */
    far: number[]
}

/** The focus or a descendant, with what hangs from them. */
export interface DownUnit {
    id: number
    /** First the children without a partner here, then the partners and co-parents with the children of each. */
    columns: Column[]
}

export interface Column {
    /** A partner or co-parent, who stands below the person of the unit; null when these children have none there. */
    id: number | null
    /** The partner link to the person of the unit; a co-parent may have none. */
    partner?: Relation
    /** Of a column without a partner: the other parents of the children, who stand elsewhere in the tree. */
    away: number[]
    children: DownUnit[]
}

export interface Tree {
    /** The focus first, then the ancestors, generation by generation. */
    up: UpUnit[]
    /** The focus first, then everyone below, generation by generation. */
    down: DownUnit[]
    /** The siblings on both sides of the focus. */
    before: number[]
    after: number[]
    /** People who are not connected to the focus in a way that the tree shows. */
    rest: number[]
}

/** Gives a person their place, unless they have one already. */
type Take = (id: number) => boolean

export function assign(family: Family): Tree {
    const placed = new Set<number>();
    const take: Take = id => !placed.has(id) && !!placed.add(id);
    const {focus} = family;
    take(focus);
    const up = assignAncestors(family, take);
    const partners = partnerColumns(family, focus, take);
    const siblings = family.siblings[focus].map(r => otherOf(r, focus)).filter(take).sort((a, b) => a - b);
    const down = assignDescendants(family, partners, placed, take);
    const rest = family.keys.map((_, id) => id).filter(take);
    return {up, down, ...aroundFocus(family, siblings), rest};
}

/** Older siblings before the focus and younger ones after; where the order is not known, as many on both sides. */
function aroundFocus(family: Family, siblings: number[]): { before: number[], after: number[] } {
    const ofFocus = new Map(family.parents[family.focus].map(r => [r.to, r.seq]));
    /** The places of the two among the children of a parent of both. */
    const places = (id: number) => family.parents[id]
        .map(r => ({own: r.seq, focus: ofFocus.get(r.to) ?? null}))
        .find((p): p is { own: number, focus: number } => p.own !== null && p.focus !== null);
    const known = siblings.flatMap(id => {
        const place = places(id);
        return place ? [{id, by: place.own - place.focus}] : [];
    }).sort((a, b) => a.by - b.by);
    const before = known.filter(s => s.by < 0).map(s => s.id);
    const after = known.filter(s => s.by >= 0).map(s => s.id);
    const ordered = new Set(known.map(s => s.id));
    for (const id of siblings.filter(id => !ordered.has(id))) {
        if (before.length <= after.length) before.unshift(id);
        else after.push(id);
    }
    return {before, after};
}

/** Those without a role first, otherwise in the given order. */
const unmarkedFirst = <T>(list: T[], marked: (item: T) => boolean) =>
    [...list].sort((a, b) => Number(marked(a)) - Number(marked(b)));

/** The partners of [id] who have no place yet. */
function partnerColumns(family: Family, id: number, take: Take): Column[] {
    return unmarkedFirst(family.partners[id], r => r.roles.length > 0)
        .filter(relation => take(otherOf(relation, id)))
        .map(relation => ({id: otherOf(relation, id), partner: relation, away: [], children: []}));
}

/** Breadth first, so that everyone is above the nearest child; then the far ancestors above them. */
function assignAncestors(family: Family, take: Take): UpUnit[] {
    const units: UpUnit[] = [{id: family.focus, height: 0, parents: [], far: []}];
    // The list grows while it is walked: breadth first.
    for (const child of units) {
        for (const {to} of family.parents[child.id]) {
            if (!take(to)) continue;
            const unit: UpUnit = {id: to, height: child.height + 1, parents: [], far: []};
            child.parents.push(unit);
            units.push(unit);
        }
    }
    for (const unit of units) {
        unit.far = family.ancestors[unit.id].map(r => r.to).filter(take);
    }
    return units;
}

/** Generation by generation, so that everyone is below the nearest parent. */
function assignDescendants(family: Family, focusPartners: Column[], placed: Set<number>, take: Take): DownUnit[] {
    const units: DownUnit[] = [{id: family.focus, columns: focusPartners}];
    /** Those whose children are still to be placed. */
    const waiting = new Set([family.focus]);
    const add = (children: DownUnit[]) => children.forEach(child => {
        units.push(child);
        waiting.add(child.id);
    });
    for (let i = 0; i < units.length; i++) {
        const unit = units[i];
        waiting.delete(unit.id);
        unit.columns.push(...partnerColumns(family, unit.id, take));
        add(assignChildren(family, unit, placed, waiting, take));
        // Only then those whom nobody else takes.
        if (i === units.length - 1) add(units.flatMap(u => assignOtherFamilies(family, u, placed, take)));
    }
    return units;
}

/** Adds the other partners and children of those who stand in [unit] as a partner; returns the units of the children. */
function assignOtherFamilies(family: Family, unit: DownUnit, placed: Set<number>, take: Take): DownUnit[] {
    const units: DownUnit[] = [];
    for (let i = 0; i < unit.columns.length; i++) {
        const {id, children} = unit.columns[i];
        if (id === null) continue;
        const own = family.children[id].filter(r => !placed.has(r.from));
        sortByBirth(family, own);
        const added = own.filter(r => take(r.from)).map((r): DownUnit => ({id: r.from, columns: []}));
        children.push(...added);
        units.push(...added);
        const mates = family.partners[id].map(r => otherOf(r, id))
            .concat(own.flatMap(r => family.parents[r.from].map(p => p.to))).filter(take);
        unit.columns.splice(i + 1, 0, ...mates.map((mate): Column => ({id: mate, away: [], children: []})));
    }
    return units;
}

/** Adds the co-parents and children of [unit]; returns the units of the children. */
function assignChildren(
    family: Family, unit: DownUnit, placed: Set<number>, waiting: Set<number>, take: Take,
): DownUnit[] {
    // A child whose other parent is a descendant too hangs from that one, who comes later.
    const children = firstGeneration(family, family.children[unit.id].filter(({from}) =>
        !placed.has(from) && !family.parents[from].some(r => waiting.has(r.to))));
    sortByBirth(family, children);
    const isChild = new Set(children.map(r => r.from));
    const others = children.flatMap(child => family.parents[child.from]).filter(r => !isChild.has(r.to));
    const withRole = new Set(others.filter(r => r.roles.length > 0).map(r => r.to));
    for (const id of unmarkedFirst(others.map(r => r.to), to => withRole.has(to))) {
        if (take(id)) unit.columns.push({id, away: [], children: []});
    }
    /** The columns without a partner, by the parents elsewhere. */
    const alone = new Map<string, Column>();
    const units = children.map(({from}) => {
        take(from);
        const child: DownUnit = {id: from, columns: []};
        const parents = new Set(family.parents[from].map(r => r.to));
        let column = unit.columns.find(c => parents.has(c.id!));
        if (!column) {
            const away = [...parents].filter(id => id !== unit.id);
            column = alone.get(away.join(" ")) ?? {id: null, away, children: []};
            alone.set(away.join(" "), column);
        }
        column.children.push(child);
        return child;
    });
    unit.columns.unshift(...alone.values());
    return units;
}

/** Those of [children] who have no parent among them. Of parents in a circle one is taken. */
function firstGeneration(family: Family, children: Relation[]): Relation[] {
    const all = new Set(children.map(r => r.from));
    const reached = new Set<number>();
    const reach = (start: number) => {
        const next = [start];
        for (const id of next) {
            if (reached.has(id)) continue;
            reached.add(id);
            family.children[id].filter(r => all.has(r.from)).forEach(r => next.push(r.from));
        }
    };
    const first = new Set(children.filter(r => !family.parents[r.from].some(p => all.has(p.to))).map(r => r.from));
    first.forEach(reach);
    for (const {from} of children) {
        if (reached.has(from)) continue;
        first.add(from);
        reach(from);
    }
    return children.filter(r => first.has(r.from));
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

