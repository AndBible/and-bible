/*
 * Copyright (c) 2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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
import {KgTimelineItem} from "@/types/knowledge-graph";

export interface KgTimelineGroup {
    /** The OSIS id of the book; null when nothing so far has a passage. */
    book: string | null
    bookName: string | null
    items: KgTimelineItem[]
}

/**
 * Items in the order of time, with a new group at each change of Bible book. So a book can come again. An item without a
 * book belongs to the group before it.
 */
export function groupByBook(items: KgTimelineItem[]): KgTimelineGroup[] {
    const groups: KgTimelineGroup[] = [];
    for (const item of items) {
        const last = groups[groups.length - 1];
        if (last && (item.book === null || item.book === last.book)) last.items.push(item);
        else groups.push({book: item.book, bookName: item.bookName, items: [item]});
    }
    return groups;
}

/** An entity has at most one item of each kind in a timeline. */
export const timelineItemKey = ({kind, ref}: KgTimelineItem) => `${kind}/${ref.key}`;
