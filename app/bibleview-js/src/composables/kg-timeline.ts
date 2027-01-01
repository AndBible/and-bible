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
import {reactive, shallowRef} from "vue";
import {useCommon} from "@/composables";
import {KgTimelineItem, KgTimelinePage} from "@/types/knowledge-graph";
import {timelineItemKey} from "@/utils/kg-timeline";

/** How many items are read at a time. */
const PART = 100;

/** One end of the items that are here. */
export interface KgTimelineEnd {
    /** There is more beyond it. */
    more: boolean
    loading: boolean
    /** The last try gave nothing. Another one may be made, but not without being asked. */
    failed: boolean
}

/** The items of [page], and those before and after them, a part at a time. */
export function useKgTimelineItems(page: KgTimelinePage, pageKey: string) {
    const {android} = useCommon();
    const items = shallowRef<KgTimelineItem[]>(page.items);
    // The positions among all items. Not counted from `items`, which leaves out what comes twice.
    let start = page.offset;
    let end = page.offset + page.items.length;
    const earlier = reactive<KgTimelineEnd>({more: start > 0, loading: false, failed: false});
    const later = reactive<KgTimelineEnd>({more: end < page.total, loading: false, failed: false});

    /**
     * How many new items [side] got. [beforeAdding] is called when they have come, with the page still as it was.
     * Also a failed read gives an empty list: after one nobody knows whether there is more, and this side stops.
     */
    async function load(side: KgTimelineEnd, offset: number, limit: number, beforeAdding: () => void): Promise<number> {
        if (side.loading || !side.more) return 0;
        side.loading = true;
        let rows: KgTimelineItem[] = [];
        try {
            rows = await android.kgTimelineRows(pageKey, offset, limit);
        } catch (e) {
            console.warn("A timeline of the knowledge graph could not be read", e);
        }
        const known = new Set(items.value.map(timelineItemKey));
        const added = rows.filter(row => !known.has(timelineItemKey(row)));
        side.failed = rows.length === 0;
        if (rows.length > 0) {
            beforeAdding();
            if (side === earlier) {
                start = offset;
                items.value = [...added, ...items.value];
            } else {
                end = offset + rows.length;
                items.value = [...items.value, ...added];
            }
        }
        side.more = side === earlier ? start > 0 : end < page.total;
        side.loading = false;
        return added.length;
    }

    function loadEarlier(beforeAdding: () => void) {
        const offset = Math.max(0, start - PART);
        return load(earlier, offset, start - offset, beforeAdding);
    }

    const loadLater = (beforeAdding: () => void) => load(later, end, PART, beforeAdding);

    return {items, earlier, later, loadEarlier, loadLater};
}
