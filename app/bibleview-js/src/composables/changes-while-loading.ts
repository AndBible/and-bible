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

type HeldEvent = {eventId: EventTypeNames, args: any[]}
type NoteVersion = Pick<BaseBookmark, "notes" | "lastUpdatedOn">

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
 * Holds content changes back while a document loads, and delivers them in their order once it is mounted (#4376).
 *
 * Native builds a document before it clears the page, so a note saved meanwhile (an editor also saves when the page is
 * cleared) is not in the document. Without this the page showed the old text, and the next edit wrote that over the
 * newer one. Changes the outgoing page got before the clear, native sends again (`ChangesDuringLoad`).
 */
export function useChangesWhileLoading(bookmarkMap: Map<IdType, BaseBookmark>) {
    let loads = 0;
    let held: HeldEvent[] = [];

    /**
     * [changed] with the note already shown, if its own note is an older copy.
     *
     * The order of arrival decides everything else, but not this: a sync reads its bookmarks first and sends them when it
     * is done, so a note saved in between arrives before the sync's older copy of it. Only the note is kept back, as
     * bookmark changes such as a new label do not raise [lastUpdatedOn].
     *
     * The copy is known to be old if it is the very note that a held save replaced ([replacedNotes]), unless it has the
     * same time as the note shown: the AI tools write a note without raising the time, so such a copy can be the newer
     * one. Otherwise the times are all there is to go by, and they can come from two devices' clocks. That is safe for the
     * changes made here: a copy read after a save has the time of that save or a later one, so it is taken. What remains
     * is a synced note that the page has not seen, from a device whose clock is ahead, read just before a save: it looks
     * newer than the save.
     * Also, when a save and then a newer synced note are both already in the document, the held events look the same as a
     * stale sync copy: the saved text is shown until the next reload, although the database has the synced one. The page
     * cannot tell the two apart.
     */
    function withoutOlderNote(changed: BaseBookmark, replacedNotes: Map<IdType, NoteVersion>): BaseBookmark {
        const shown = bookmarkMap.get(changed.id);
        if (!shown) return changed;
        const replaced = replacedNotes.get(changed.id);
        const isReplacedNote = replaced !== undefined
            && changed.notes === replaced.notes && changed.lastUpdatedOn === replaced.lastUpdatedOn
            && !(shown.notes && changed.lastUpdatedOn === shown.lastUpdatedOn);
        if (!isReplacedNote && !(changed.lastUpdatedOn < shown.lastUpdatedOn)) return changed;
        const {notes, notesContentType, hasNote, lastUpdatedOn} = shown;
        return {...changed, notes, notesContentType, hasNote, lastUpdatedOn};
    }

    onUnmounted(interceptEvents((eventId, args) => {
        if (loads === 0 || !CONTENT_CHANGES.has(eventId)) return false;
        held.push({eventId, args});
        return true;
    }));

    /** Changes held for a document that never got shown go with it: they were made for its versification or label. */
    function documentsCleared() {
        held = [];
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
        // The note each bookmark had when the first held save replaced it.
        const replacedNotes = new Map<IdType, NoteVersion>();
        for (const {eventId, args} of changes) {
            let current = args;
            if (eventId === "bookmark_note_modified") {
                // Always applied: it follows a save made here, and native sends what changed after that save after it.
                const {id} = args[0] as {id: IdType};
                const shown = bookmarkMap.get(id);
                if (shown && !replacedNotes.has(id)) {
                    replacedNotes.set(id, {notes: shown.notes, lastUpdatedOn: shown.lastUpdatedOn});
                }
            } else if (eventId === "add_or_update_bookmarks") {
                current = [(args[0] as BaseBookmark[]).map(b => withoutOlderNote(b, replacedNotes))];
            }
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
