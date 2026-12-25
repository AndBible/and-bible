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

import {onUnmounted} from "vue";
import {deliver, EventTypeNames, interceptEvents} from "@/eventbus";
import {BaseBookmark} from "@/types/client-objects";

type NoteChange = {id: IdType, notes: string | null, lastUpdatedOn: number}
type HeldEvent = {eventId: EventTypeNames, args: any[]}

/** Changes of what a document holds. A document being loaded was built before them, and would overwrite or miss them. */
const CONTENT_CHANGES: ReadonlySet<EventTypeNames> = new Set<EventTypeNames>([
    "add_or_update_bookmarks",
    "bookmark_note_modified",
    "delete_bookmarks",
    "delete_labels",
    "add_or_update_ai_doc_markers",
    "delete_ai_doc_markers",
    "add_or_update_study_pad",
    "add_or_update_bookmark_to_label",
    "delete_study_pad_text_entry",
]);

/**
 * The changes that also hold for another document. The others are made for the one being loaded: bookmark ordinals are
 * in its versification, and StudyPad changes are for its label.
 */
const DOCUMENT_INDEPENDENT_CHANGES: ReadonlySet<EventTypeNames> = new Set<EventTypeNames>([
    "bookmark_note_modified", "delete_bookmarks", "delete_labels", "delete_ai_doc_markers",
]);

/**
 * Holds content changes back while a document loads, and delivers them in their order once it is mounted (#4376).
 *
 * Native builds a document before it clears the page, so a note saved meanwhile (an editor also saves when the page is
 * cleared) is in neither the document nor, without this, the page: it showed the old text, and the next edit wrote
 * that over the newer one.
 */
export function useChangesWhileLoading(bookmarkMap: Map<IdType, BaseBookmark>) {
    let loads = 0;
    let held: HeldEvent[] = [];
    /** Bookmarks of the shown document whose note has changed since it was built. */
    const changedNotes = new Set<IdType>();

    const isOlderThanShown = ({id, lastUpdatedOn}: {id: IdType, lastUpdatedOn: number}) => {
        const shown = bookmarkMap.get(id);
        return shown !== undefined && lastUpdatedOn < shown.lastUpdatedOn;
    };

    function noteChanged(eventId: EventTypeNames, args: any[]) {
        if (eventId !== "bookmark_note_modified") return;
        const {id} = args[0] as NoteChange;
        if (bookmarkMap.has(id)) changedNotes.add(id);
    }

    const stopIntercepting = interceptEvents((eventId, args) => {
        if (loads > 0 && CONTENT_CHANGES.has(eventId)) {
            held.push({eventId, args});
            return true;
        }
        noteChanged(eventId, args);
        return false;
    });
    onUnmounted(stopIntercepting);

    /**
     * The page is being cleared; call before its bookmarks are. The next document may have been built before the
     * latest changes of this one, so those that still hold are kept for it.
     */
    function documentsCleared() {
        const notes: HeldEvent[] = [];
        for (const id of changedNotes) {
            const bookmark = bookmarkMap.get(id);
            if (!bookmark) continue;
            const change: NoteChange = {id, notes: bookmark.notes, lastUpdatedOn: bookmark.lastUpdatedOn};
            notes.push({eventId: "bookmark_note_modified", args: [change]});
        }
        changedNotes.clear();
        held = [...notes, ...held.filter(({eventId}) => DOCUMENT_INDEPENDENT_CHANGES.has(eventId))];
        loads = 0;
    }

    function loadStarted() {
        loads++;
    }

    /** The documents of one load are mounted. Changes of bookmarks they do not hold are forgotten here. */
    function loadFinished() {
        if (loads === 0 || --loads > 0) return;
        const changes = held;
        held = [];
        for (const {eventId, args} of changes) {
            let current = args;
            if (eventId === "bookmark_note_modified" && isOlderThanShown(args[0])) continue;
            if (eventId === "add_or_update_bookmarks") {
                current = [(args[0] as BaseBookmark[]).filter(b => !isOlderThanShown(b))];
            }
            noteChanged(eventId, current);
            try {
                deliver(eventId, current);
            } catch (e) {
                // One change that cannot be applied must not take the later ones with it.
                console.error("Applying a change made during loading failed", eventId, e);
            }
        }
    }

    return {documentsCleared, loadStarted, loadFinished};
}
