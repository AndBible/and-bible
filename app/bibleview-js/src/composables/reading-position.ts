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

import {Nullable} from "@/types/common";

// Which text is at the top of the view, so that it can be put back there after the page was laid out for another width
// (#4458). The page keeps its scroll offset in pixels then, which shows another text. Chromium's own scroll anchoring
// keeps the text only roughly, WebKit does not have it.

/** A place in the text and where it is in the view. */
export interface ReadingPosition {
    /** The verse (or another element), or the text node of a place inside a long one. */
    node: Node
    /** The character in a text node. */
    offset: number
    /** The element that the place is in, for when its text was replaced or cut shorter. */
    element: Element
    /** Which part of the height of [element] is above the line, 0..1. */
    part: number
    /** Where the line of the place is, relative to the top of the text area (below the toolbar). */
    top: number
}

/** The distance between the places where the line at the top is looked at for its verse, in pixels. */
const STEP = 20;
const ORDINAL = "[data-scroll-ordinal], .ordinal";
/** Drawn beside the text, and can reach into the next line (see verse-notifier). */
const BESIDE_TEXT = ".noteHandle, .bookmark-marker";

/** The viewport y of the line of [position], or null when it is not in the page any more. */
export function lineY({node, offset, element, part}: ReadingPosition): Nullable<number> {
    if (node instanceof Text && node.isConnected && offset < node.length) {
        const line = characterY(node, offset);
        if (line !== null) return line;
    }
    if (!element.isConnected) return null;
    const rect = element.getBoundingClientRect();
    return rect.top + part * rect.height;
}

function characterY(node: Text, offset: number): Nullable<number> {
    const range = document.createRange();
    range.setStart(node, offset);
    range.setEnd(node, offset + 1);
    return range.getClientRects?.()[0]?.top ?? null;
}

/** The position of the start of [element]. [viewTop] is the viewport y of the top of the text area. */
export function positionOfElement(element: Element, viewTop: number): ReadingPosition {
    return {node: element, offset: 0, element, part: 0, top: element.getBoundingClientRect().top - viewTop};
}

/** The elements of the page's text at the viewport place ([x], [y]), the innermost first; dialogs above it are skipped. */
function textElementsAt(root: Element, x: number, y: number): Element[] {
    return (document.elementsFromPoint?.(x, y) ?? []).filter(el => el !== root && root.contains(el));
}

/** The character at the start of the line at [y] in [element], unless something lies over the text there. */
function characterAt(element: Element, x: number, y: number): Nullable<{node: Text, offset: number}> {
    const position = document.caretPositionFromPoint?.(x, y);
    const range = position ? null : document.caretRangeFromPoint?.(x, y);
    const node = position?.offsetNode ?? range?.startContainer;
    if (!(node instanceof Text) || node.length === 0 || !element.contains(node)) return null;
    return {node, offset: Math.min(position?.offset ?? range?.startOffset ?? 0, node.length - 1)};
}

/** Whether [element] has text or a picture of its own; a mere box around others says little about the place. */
function hasOwnContent(element: Element): boolean {
    return element.childElementCount === 0
        || [...element.childNodes].some(child => child instanceof Text && child.data.trim() !== "");
}

/**
 * The text of [root] at the top of the view: the verse that starts on the first line (the last one, if several do), or
 * else the first character of that line. [viewTop] is the viewport y of the top of the text area, [firstLine] how far below
 * it the text begins (the top margin), [lineHeight] the height of a line.
 */
export function readingPositionAt(root: Element, viewTop: number, firstLine: number, lineHeight: number): Nullable<ReadingPosition> {
    const {left, right, bottom} = root.getBoundingClientRect();
    const from = Math.max(left, 0) + 2, to = Math.min(right, window.innerWidth) - 2;
    // Below the text there is only the empty space after its end; looking through that is slow and finds nothing.
    const end = Math.min(window.innerHeight, bottom);
    for (let y = viewTop + firstLine + lineHeight / 2; y < end; y += lineHeight * 0.6) {
        let last: Nullable<Element> = null;
        let other: Nullable<Element> = null;
        // The last verse on the line is at its right end, or at the left one when written from right to left.
        for (const direction of [-1, 1]) {
            for (let x = direction < 0 ? to : from; x >= from && x <= to; x += direction * STEP) {
                const elements = textElementsAt(root, x, y);
                if (elements.length === 0 || elements[0].closest(BESIDE_TEXT)) continue;
                const verse = elements[0].closest(ORDINAL);
                if (verse && root.contains(verse)) {
                    if (!last || last.compareDocumentPosition(verse) & Node.DOCUMENT_POSITION_FOLLOWING) last = verse;
                    break;
                }
                if (!other && hasOwnContent(elements[0])) other = elements[0];
            }
        }
        const element = last ?? other;
        if (!element) continue;
        const rect = element.getBoundingClientRect();
        // It starts on this line.
        if (rect.top > y - lineHeight) return positionOfElement(element, viewTop);
        const partAbove = (el: Element, line: number) => {
            const {top, height} = el.getBoundingClientRect();
            return height > 0 ? (line - top) / height : 0;
        };
        for (let x = from; x <= to; x += STEP) {
            if (!textElementsAt(root, x, y).some(el => el === element)) continue;
            const character = characterAt(element, x, y);
            const line = character && characterY(character.node, character.offset);
            if (!character || line === null) break;
            // An element with an id outlives a change of the text in it, such as an edited note.
            const named = element.closest("[id]");
            const lasting = named && named !== root && root.contains(named) ? named : element;
            return {...character, element: lasting, part: partAbove(lasting, line), top: line - viewTop};
        }
        // A picture, a text field, or no way to ask for the character.
        return {node: element, offset: 0, element, part: partAbove(element, y), top: y - viewTop};
    }
    return null;
}
