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

import {isInsideOwnScrollBox} from "@/composables/editor-toolbar";

// Where the text cursor goes when a note is tapped open for editing (#4461): the tap is on the displayed note, and the
// editor is made of the same sanitized HTML, so the place is the same chain of child nodes in both.

export interface NoteCaret {
    /** Child indices from the root of the text down to the node of the cursor. */
    path: number[]
    nodeName: string
    offset: number
    /** The viewport position of the tap. */
    y: number
}

/** What whitespace after it is only layout of the HTML, not a space of the text. */
const LINE_ENDS = "address, article, aside, blockquote, br, caption, dd, div, dl, dt, figure, h1, h2, h3, h4, h5, h6, "
    + "hr, li, ol, p, pre, section, table, tbody, td, tfoot, th, thead, tr, ul";

/** The last child of [node], leaving out the whitespace that the HTML has after a block. */
function lastContent(node: Node): ChildNode | null {
    let before: ChildNode | null = node.lastChild;
    // Not \s: a non-breaking space is text. There can be several such nodes in a row.
    while (before?.nodeType === Node.TEXT_NODE && /^[ \t\n\r\f]*$/.test(before.textContent!)) {
        before = before.previousSibling;
    }
    return before instanceof Element && before.matches(LINE_ENDS) ? before : node.lastChild;
}

/** The place in the text of [root] at the viewport position ([x], [y]), or null when that is not in the text. */
export function noteCaretAt(root: Node, x: number, y: number): NoteCaret | null {
    const position = document.caretPositionFromPoint?.(x, y);
    const range = position ? null : document.caretRangeFromPoint?.(x, y);
    const node = position?.offsetNode ?? range?.startContainer;
    const offset = position?.offset ?? range?.startOffset ?? 0;
    if (!node || !root.contains(node)) return null;
    const nodeName = node.nodeName;
    const path: number[] = [];
    for (let n = node; n !== root; n = n.parentNode!) {
        path.unshift(Array.prototype.indexOf.call(n.parentNode!.childNodes, n));
    }
    return {path, nodeName, offset, y};
}

/**
 * Puts the cursor in [content] at [caret], or at the end of the text, and scrolls to show it: [content] itself, and when
 * the cursor is still out of the view between [topOffset] and [bottomOffset], the document, unless not [scrollPage].
 */
export function placeNoteCaret(content: HTMLElement, caret: NoteCaret | null, topOffset: number, bottomOffset: number,
                               scrollPage = true) {
    let node: Node | undefined = content;
    for (const index of caret?.path ?? []) node = node?.childNodes[index];
    const range = document.createRange();
    if (caret && node && node.nodeName === caret.nodeName) {
        const length = node instanceof CharacterData ? node.length : node.childNodes.length;
        range.setStart(node, Math.min(caret.offset, length));
        range.collapse(true);
    } else {
        // Inside the last block, not after it: text typed there would be a line of its own.
        let last: Node = content;
        let child = lastContent(last);
        while (child && !["BR", "IMG", "HR"].includes(child.nodeName)) {
            last = child;
            child = lastContent(last);
        }
        range.selectNodeContents(last);
        range.collapse(false);
        // A <br> that ends a block only holds its line open: text typed after it would be on the next one.
        if (child?.nodeName === "BR") {
            range.setStartBefore(child);
            range.collapse(true);
        }
    }
    const selection = window.getSelection()!;
    selection.removeAllRanges();
    selection.addRange(range);

    // A selection that a script makes does not scroll to itself. A cursor on an empty line has no rectangle of its own:
    // the <br> or the block that it is before has, or else the element that holds it.
    const {startContainer, startOffset} = range;
    const next = startContainer instanceof Element ? startContainer.childNodes[startOffset] : null;
    const holder = startContainer instanceof Element ? startContainer : startContainer.parentElement!;
    const line = next instanceof Element ? next : holder;
    const cursorRect = () => range.getClientRects?.()[0] ?? line.getBoundingClientRect();
    let rect = cursorRect();
    const field = content.getBoundingClientRect();
    if (rect.bottom > field.bottom) content.scrollTop += rect.bottom - field.bottom;
    else if (rect.top < field.top) content.scrollTop -= field.top - rect.top;

    if (!scrollPage || isInsideOwnScrollBox(content)) return;
    rect = cursorRect();
    const visibleBottom = window.innerHeight - bottomOffset;
    if (rect.top >= topOffset && rect.bottom <= visibleBottom) return;
    // Back to where the note was tapped: the page jumps when the editor takes its place, as the editor is empty for a
    // moment. Without a tap (the edit button), only as far as shows the cursor.
    const top = caret ? rect.top - caret.y
        : rect.bottom > visibleBottom ? rect.bottom - visibleBottom : rect.top - topOffset;
    window.scrollBy({top, behavior: "instant"});
}
