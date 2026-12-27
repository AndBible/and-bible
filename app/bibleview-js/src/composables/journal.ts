/*
 * Copyright (c) 2021-2022 Martin Denham, Tuomas Airaksinen and the AndBible contributors.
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

import {reactive} from "vue";
import {setupEventBusListener} from "@/eventbus";
import {BaseBookmark, BaseBookmarkToLabel, Label, StudyPadTextItem} from "@/types/client-objects";

export function useStudyPad(label: Label) {
    const studyPadTextEntries: Map<IdType, StudyPadTextItem> = reactive(new Map());
    const bookmarkToLabels: Map<IdType, BaseBookmarkToLabel> = reactive(new Map());

    setupEventBusListener("add_or_update_bookmarks", (bookmarks: BaseBookmark[]) => {
        for (const b of bookmarks) {
            if (b.bookmarkToLabels) {
                updateBookmarkToLabels(...b.bookmarkToLabels);
            }
        }
    });

    function updateStudyPadTextEntries(...entries: StudyPadTextItem[]) {
        for (const e of entries)
            if (e.labelId === label.id)
                studyPadTextEntries.set(e.id, e);
    }

    function updateBookmarkToLabels(...entries: BaseBookmarkToLabel[]) {
        for (const e of entries)
            if (e.labelId === label.id)
                bookmarkToLabels.set(e.bookmarkId, e);
    }

    function updateStudyPadOrdering(...entries: StudyPadTextItem[]) {
        for (const e of entries) {
            // Absent when the entry was deleted while this document was loading.
            const entry = studyPadTextEntries.get(e.id);
            if (entry) entry.orderNumber = e.orderNumber;
        }
    }

    function deleteStudyPadTextEntry(journalId: IdType) {
        studyPadTextEntries.delete(journalId)
    }

    return {
        journalTextEntries: studyPadTextEntries,
        updateStudyPadTextEntries,
        updateStudyPadOrdering,
        updateBookmarkToLabels,
        bookmarkToLabels,
        deleteStudyPadTextEntry,
    };
}
