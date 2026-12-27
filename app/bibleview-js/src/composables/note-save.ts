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

import {computed, onBeforeUnmount, ref, Ref, watch} from "vue";
import {debounce} from "lodash";
import {setupDocumentEventListener, setupWindowEventListener} from "@/utils";

/** A pause in the typing after which the text is saved. */
const SAVE_DELAY = 2000;
/**
 * The longest that typing without such a pause stays unsaved. Every save writes to the database and shows the note again
 * in all windows, so it is not much shorter than this; it bounds what is lost when the page dies without a warning.
 */
const MAX_SAVE_DELAY = 10000;

/**
 * Saves the [text] of a note editor: after a pause in the typing, at least every [MAX_SAVE_DELAY], when the editor is
 * closed, and at once when the page is hidden, because the system can stop the renderer of a hidden page without the
 * page noticing (#4399). A text that is already saved is not saved again.
 *
 * The [text] has to include the word that the keyboard is still composing: closing the editor or hiding the page does
 * not end the composition first.
 *
 * @param emitSave gives the text to be saved to the owner of the editor.
 * @param clean makes the text to be saved of the text of the editor.
 */
export function useNoteSave(text: Ref<string>, emitSave: (text: string) => void, clean = (text: string) => text) {
    /** The text of the editor at the last save, and what was then saved of it. */
    const handled = ref(text.value);
    let saved = text.value;
    const dirty = computed(() => text.value !== handled.value);

    function save() {
        saveLater.cancel();
        if (!dirty.value) return;
        const cleaned = clean(text.value);
        handled.value = text.value;
        if (cleaned === saved) return;
        saved = cleaned;
        emitSave(cleaned);
    }

    const saveLater = debounce(save, SAVE_DELAY, {maxWait: MAX_SAVE_DELAY});
    const hidden = () => document.visibilityState === "hidden";
    // The keyboard can end a word only after the page was hidden; there may be no time left for the pause then.
    watch(text, () => hidden() ? save() : saveLater());

    setupDocumentEventListener("visibilitychange", () => {
        if (hidden()) save();
    });
    // A page that goes away while it is shown is not always hidden first.
    setupWindowEventListener("pagehide", save);
    onBeforeUnmount(save);

    return {dirty, save, savedText: () => saved};
}
