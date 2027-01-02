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

// The family tree as text: for each person who they are related to, for those who cannot use the drawing.
// The page data is untrusted, so everything is checked.

import {KgItem, KgRef, KgTreeLink, KgTreePage} from "@/types/knowledge-graph";
import {MAX_LINKS} from "@/utils/kg-tree-layout";

export type TreeTextKind = "parents" | "partners" | "children" | "siblings" | "ancestors"

export interface TreeTextEntry {
    ref: KgRef
    /** Only those that have somebody, in the order of [TreeTextKind]. */
    groups: { kind: TreeTextKind, items: KgItem[] }[]
}

const ORDER: TreeTextKind[] = ["parents", "partners", "children", "siblings", "ancestors"];

type Groups = Map<TreeTextKind, Map<string, KgItem>>

interface Entry {
    ref: KgRef
    groups: Groups
}

/** A relation that has two links is told once, and is doubtful when any of them is. */
function add(entry: Entry, kind: TreeTextKind, other: KgRef, link: KgTreeLink) {
    const items = entry.groups.get(kind) ?? new Map<string, KgItem>();
    entry.groups.set(kind, items);
    const role = typeof link.role === "string" ? link.role : null;
    const id = JSON.stringify([other.key, role]);
    const item = items.get(id) ?? {
        ref: other, role, certainty: "stated", verses: null, label: null, note: null, extra: {},
    };
    if (link.certainty === "uncertain") item.certainty = "uncertain";
    items.set(id, item);
}

function addLink(entries: Map<string, Entry>, focus: string | undefined, link: KgTreeLink) {
    const from = entries.get(link?.from);
    const to = entries.get(link?.to);
    if (!from || !to || from === to) return;
    switch (link.kind) {
        case "parent":
            add(from, "parents", to.ref, link);
            add(to, "children", from.ref, link);
            break;
        case "partner":
            add(from, "partners", to.ref, link);
            add(to, "partners", from.ref, link);
            break;
        case "sibling":
            // Only the person in the middle has their siblings told.
            if (from.ref.key === focus) add(from, "siblings", to.ref, link);
            else if (to.ref.key === focus) add(to, "siblings", from.ref, link);
            break;
        case "ancestor":
            add(from, "ancestors", to.ref, link);
            break;
    }
}

export function treeText(page: KgTreePage): TreeTextEntry[] {
    const entries = new Map<string, Entry>();
    for (const person of Array.isArray(page.people) ? page.people : []) {
        const key = person?.ref?.key;
        if (typeof key === "string" && !entries.has(key)) entries.set(key, {ref: person.ref, groups: new Map()});
    }
    const links = Array.isArray(page.links) ? page.links.slice(0, MAX_LINKS) : [];
    links.forEach(link => addLink(entries, page.focus?.key, link));
    return [...entries.values()].map(({ref, groups}) => ({
        ref,
        groups: ORDER.flatMap(kind => {
            const items = groups.get(kind);
            return items ? [{kind, items: [...items.values()]}] : [];
        }),
    }));
}
