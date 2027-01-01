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

// Which of the words of a verse with the same Strong's number a word is, for the knowledge graph.

import {ComponentInternalInstance, getCurrentInstance, inject, onUnmounted, provide} from "vue";
import {noteContentKey, verseWordsKey} from "@/types/constants";

/** A word of a verse: its Strong's numbers as they are compared, and the element it is rendered to. */
export interface VerseWord {
    numbers: () => Set<string>
    element: () => Node | null
}

/** H0430, h430 and H430a are the same number. */
export function comparableNumber(number: string): string {
    const match = /^([HG])0*(\d+)/i.exec(number);
    return match ? match[1].toUpperCase() + match[2] : number.toUpperCase();
}

/** The list of the words of a verse. It is not reactive: a chapter has thousands of words. */
export function provideVerseWords() {
    provide(verseWordsKey, []);
}

/** Inside a note: its words are not words of the verse. */
export function provideNoteContent() {
    provide(noteContentKey, true);
}

/**
 * Adds this component to the words of its verse, if it is in one and not in a note.
 * @param numbers the Strong's numbers that the word links, as they are now.
 * @param source all that [numbers] depends on. Both are called while other words render, so they must not read anything
 * reactively.
 * @returns null when the word is not counted. Otherwise a function that gives, for a number of the word, the 1-based
 * position of the word among the words of the verse with that number.
 */
export function useVerseWord(numbers: () => string[], source: () => string): ((number: string) => number) | null {
    const words = inject(verseWordsKey, null);
    if (!words || inject(noteContentKey, false)) return null;

    const instance: ComponentInternalInstance = getCurrentInstance()!;
    // Every later word with a number asks for them, so they are parsed once for each state of what they come from.
    let cached: {source: string, numbers: Set<string>} | undefined;
    const word: VerseWord = {
        numbers: () => {
            const current = source();
            if (cached?.source !== current) {
                cached = {source: current, numbers: new Set(numbers().map(comparableNumber))};
            }
            return cached.numbers;
        },
        element: () => instance.vnode.el as Node | null,
    };
    words.push(word);
    onUnmounted(() => words.splice(words.indexOf(word), 1));

    return number => {
        const wanted = comparableNumber(number);
        const others = words.filter(other => other !== word && other.numbers().has(wanted));
        const element = word.element();
        const elements = others.map(other => other.element());
        // The order of the document, when all are in it. During the first render it is the order of the list.
        const before = element && elements.every(other => other !== null)
            ? elements.filter(other => element.compareDocumentPosition(other!) & Node.DOCUMENT_POSITION_PRECEDING)
            : words.slice(0, words.indexOf(word)).filter(other => others.includes(other));
        return before.length + 1;
    };
}
