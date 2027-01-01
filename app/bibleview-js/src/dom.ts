/*
 * Copyright (c) 2020-2022 Martin Denham, Tuomas Airaksinen and the AndBible contributors.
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

import {Nullable, Optional} from "@/types/common";

export class ReachedRootError extends Error {}

type TextNodeAndOffset = [node: Nullable<Text>, offset: Nullable<number>]
type NodeAndSiblings = { node: Node, siblings: Element[], verseNode: Nullable<Element> }
type ParentAndSiblings = { parent: Node, siblings: Element[], verseNode: Element }


function findNodeAtOffsetRecursive(element: ChildNode, startOffset: number): TextNodeAndOffset {
    let offset = startOffset;
    let elem: Nullable<ChildNode> = element
    do {
        for (const c of elem.childNodes) {
            if (c.nodeType === Node.ELEMENT_NODE && hasOsisContent(c)) {
                const textLength = contentLength(c);
                if (textLength >= offset) {
                    return findNodeAtOffsetRecursive(c, offset);
                } else {
                    offset -= textLength;
                }
            } else if (c.nodeType === Node.TEXT_NODE && hasOsisContent(c.parentElement)) {
                const t = c as Text
                if (t.length >= offset) {
                    return [t, offset];
                } else {
                    offset -= t.length;
                }
            }
        }
        elem = elem.nextSibling
    } while (elem)
    return [null, null]
}

export function findNodeAtOffset(elem: ChildNode, startOffset: number): TextNodeAndOffset {
    return findNodeAtOffsetRecursive(elem, startOffset)
}

/** What is drawn among the words without being part of the text: footnote and cross reference marks, numbers, icons. */
const TEXT_MARKS = ".noteHandle, .verseNumber, .w-base, a.strongs, .ordinal-badge, .inline-action-icon";

/**
 * The selected text for Find, dictionaries and the like: as [Selection.toString] gives it, without [TEXT_MARKS] (#4457)
 * and the spaces around it. A selection of nothing but a mark stays as it is.
 */
export function selectedText(selection: Selection): string {
    const raw = selection.toString().trim();
    if (selection.rangeCount < 1 || selection.isCollapsed) return raw;
    const range = selection.getRangeAt(0);
    const common = range.commonAncestorContainer;
    const root = common instanceof Element ? common : common.parentElement;
    if (!root) return raw;
    const marks = Array.from(root.querySelectorAll<HTMLElement>(TEXT_MARKS)).filter(mark => range.intersectsNode(mark));
    const around = root.closest<HTMLElement>(TEXT_MARKS);
    if (around) marks.push(around);
    if (marks.length === 0) return raw;
    // Hidden for the moment of reading, not cut out of a copy of the selection: only the engine knows where the lines
    // break. Nothing is painted in between.
    const displays = marks.map(mark => mark.style.display);
    // A box scrolled to its end moves when its text gets shorter, and does not move back by itself.
    const scrolled: [Element, number][] = [];
    for (let box: Element | null = root; box; box = box.parentElement) {
        if (box.scrollTop) scrolled.push([box, box.scrollTop]);
    }
    marks.forEach(mark => mark.style.display = "none");
    try {
        // A mark can leave a space on both sides of it (MyBible's Strong's numbers).
        return selection.toString().replace(/[ \u00a0]{2,}/g, " ").trim() || raw;
    } finally {
        marks.forEach((mark, i) => mark.style.display = displays[i]);
        scrolled.forEach(([box, top]) => {
            if (box.scrollTop !== top) box.scrollTo?.({top, behavior: "instant"});
        });
    }
}

export function contentLength(elem: Node): number {
    let length = 0;
    for (const c of elem.childNodes) {
        if (c.nodeType === Node.TEXT_NODE && hasOsisContent(c.parentNode)) {
            length += (c as Text).length;
        } else if (c.nodeType === Node.ELEMENT_NODE) {
            length += contentLength(c)
        }
    }
    return length;
}

function hasOsisContent(element: Optional<Node>): boolean {
    // something with content that should be counted in offset
    if (!element) return false;
    if (element.nodeType === Node.DOCUMENT_TYPE_NODE) return true;
    if (element.nodeType !== Node.ELEMENT_NODE) element = element.parentElement!;
    return !(<Element>element).closest(".skip-offset")
}

function isParent(elem: Nullable<Node>, parent: Nullable<Node>): boolean {
    if (parent === null) return true
    while (elem) {
        if (elem === parent) return true
        elem = elem.parentNode;
    }
    return false;
}

const textOrCommentNodeTypes: number[] = [Node.TEXT_NODE, Node.COMMENT_NODE]
export function* walkBackText(e: Node, onlyOsis = false): Generator<Text> {
    let next: Nullable<Node> = e
    const osisCheck = (e: Node) => !onlyOsis || (onlyOsis && hasOsisContent(e))

    do {
        if (textOrCommentNodeTypes.includes(next.nodeType)) {
            if (next.nodeType === Node.TEXT_NODE && osisCheck(next)) {
                yield next as Text;
            }
            let next2: Nullable<Node> = next.previousSibling;
            if (next2) {
                next = next2;
            } else {
                while (!next2) {
                    next = next!.parentNode;
                    if (next) {
                        const next3: Nullable<ChildNode> = next.previousSibling;
                        if (next3) {
                            next2 = next3;
                        }
                    }
                }
                next = next2
            }
        } else if (next.nodeType === Node.ELEMENT_NODE) {
            do {
                let next2: Nullable<Node> = next.lastChild;
                if (next2) {
                    while (next2 && !osisCheck(next2)) {
                        next2 = next2.previousSibling;
                    }
                    if (next2) next = next2;
                }
                if (!next2) {
                    let next3: Nullable<Node>;
                    next2 = next;
                    do {
                        next3 = next2!.previousSibling;
                        next2 = next2!.parentElement;
                    } while (!next3);
                    next = next3;
                }
            } while (!osisCheck(next))
        } else if (next.nodeType === Node.DOCUMENT_TYPE_NODE) {
            next = null;
        } else {
            throw Error(`Unsupported ${next.nodeType}`);
        }
    } while (next);
}

export function findNext(e: Node, last: Node, onlyOsis = false): Nullable<Text> {
    const iterator = walkBackText(e, onlyOsis);
    const osisCheck = (e: Node) => !onlyOsis || (onlyOsis && hasOsisContent(e))
    if (e.nodeType === Node.TEXT_NODE && osisCheck(e)) {
        iterator.next();
    }

    const next = iterator.next().value;
    if (!isParent(next, last)) {
        return null;
    }
    return next;
}

export function textLength(element: Element) {
    const lastElem = lastTextNode(element);
    return calculateOffsetToParent(lastElem, element, lastElem.length)
}

function ordinalFromVerseElement(v: Element) {
    return parseInt(v.id.split("-")[1]);
}

export function calculateOffsetToParent(
    node: Node,
    parent: Element,
    offset: number,
): number {
    let e = node;

    let offsetNow = offset;
    if (e.nodeType === Node.ELEMENT_NODE) {
        if (parent === e) {
            return offset
        } else {
            e = findNext(e, parent, true)!;
        }
    } else if (e.nodeType === Node.TEXT_NODE) {
        if (!hasOsisContent(e.parentNode)) {
            offsetNow = 0;
        }
    } else if (e.nodeType === Node.COMMENT_NODE) {
        offsetNow = 0;
    } else throw new Error(`Unknown node type ${e.nodeType}`);
    const iter = walkBackText(e, true);
    if (hasOsisContent(e)) {
        iter.next();
    }
    for (e of iter) {
        if (!isParent(e, parent)) break;
        if (e.nodeType !== Node.TEXT_NODE) {
            throw new Error(`Error! ${e} ${e.nodeType}`);
        }
        const t = e as Text
        if (hasOsisContent(t.parentNode)) {
            offsetNow += t.length;
        }
    }
    return offsetNow
}

export function findPreviousSiblingWithClass(node: Node, cls: string): NodeAndSiblings {
    let candidate: Node = node;
    if (candidate.nodeType === Node.TEXT_NODE) {
        node = node.parentElement!;
        candidate = node;
    }
    if (candidate.nodeType === Node.DOCUMENT_NODE) {
        throw new ReachedRootError();
    }

    let candidateElement = candidate as Nullable<Element>

    const siblings: Element[] = [];

    if (candidateElement && !candidateElement.classList.contains(cls)) {
        siblings.push(candidateElement);
    }
    while (candidateElement && !candidateElement.classList.contains(cls)) {
        candidateElement = candidateElement.previousElementSibling;
        if (candidateElement && !candidateElement.classList.contains(cls)) {
            siblings.push(candidateElement);
        }
    }
    return {node, siblings, verseNode: candidateElement};
}

export function findParentsBeforeVerseSibling(node: Node): ParentAndSiblings {
    const candidate = findPreviousSiblingWithClass(node, "ordinal");
    if (candidate.verseNode) {
        return {
            parent: candidate.node,
            siblings: candidate.siblings,
            verseNode: candidate.verseNode
        };
    } else {
        return findParentsBeforeVerseSibling(node.parentNode!)
    }
}

export function calculateOffsetToVerse(node: Node, offset: number) {
    let parent: Nullable<Element> = null;
    if (textOrCommentNodeTypes.includes(node.nodeType)) {
        parent = node.parentElement!.closest(".ordinal");
    } else if (node.nodeType === Node.ELEMENT_NODE) {
        parent = (node as Element).closest(".ordinal");
        node = (node.firstChild || node.previousSibling)!
    }
    let offsetNow = 0;
    if (!parent) {
        // Inter-verse space lives inside #v-N but outside .ordinal: resolve to the end of that verse.
        const start = node.nodeType === Node.ELEMENT_NODE ? node as Element : node.parentElement;
        const ordinalElem = start?.closest('[id^="v-"]')?.querySelector(":scope > .ordinal");
        if (ordinalElem) {
            return {offset: contentLength(ordinalElem), ordinal: ordinalFromVerseElement(ordinalElem)}
        }
        const {verseNode, siblings} = findParentsBeforeVerseSibling(node)
        const lastSibling = siblings.shift();
        if (lastSibling && hasOsisContent(lastSibling)) {
            const t = findNext(node, lastSibling, true);
            if (t) offsetNow += calculateOffsetToParent(t, lastSibling, offset)
            else offsetNow += offset;
        }

        for (const s of siblings.filter(s => hasOsisContent(s))) {
            const t = findNext(s, s, true);
            if (t) offsetNow += calculateOffsetToParent(t, s, t.length)
        }
        parent = verseNode
        const txt = findNext(verseNode, verseNode, true)!
        offset = txt.length
        node = txt
    }

    offsetNow += calculateOffsetToParent(node, parent, offset);
    return {offset: offsetNow, ordinal: ordinalFromVerseElement(parent)}
}

export function lastTextNode(elem: Node): Text {
    return walkBackText(elem, true).next().value;
}
