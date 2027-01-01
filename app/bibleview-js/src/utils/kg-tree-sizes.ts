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

// The measures of a family tree. One unit is 1/16 em: the page draws everything in em.

/** The height of a box whose name takes one, two or three lines. */
const BOX_HEIGHTS = [28, 37, 53];
export const MIN_BOX_W = 56;
export const MAX_BOX_W = 124;
/** Of a box that stands for several children, as the words above it can be longer. */
const MAX_GROUP_W = 200;
/** Between the letters and the sides of a box, both together. */
const BOX_PADDING = 12;
export const GAP_X = 10;
/** Free room around the whole tree. */
export const MARGIN = 6;
/** Room for a mark that touches a box from above or below. */
export const MARK_H = 15;
/** From a row of boxes, or its marks, to the nearest level line. Twice this is the least room between two rows. */
export const PAD = 10;
/** Between parallel level lines. */
export const LANE = 10;
/** From a line that passes between two boxes to each of them, and the least that is used when it is crowded. */
export const CLEAR = 5;
export const LEAST_CLEAR = 3;
/** Between lines that pass between the same two boxes. */
export const APART = 5;
/** Between two of them that are double. */
export const APART_DOUBLE = 9;
/** From the edge of a box, or its mark, to the middle of a ring on a line. */
export const RING = 4;
/** How far aside a second line leaves a box. */
export const ASIDE = 12;
export const MAX_LINKS = 5000;
/** A page has at most 500 people. More than this could overflow the stack, as the tree is walked by recursion. */
export const MAX_PEOPLE = 1000;
/** Smaller groups of children are never folded into one box. */
export const MIN_FOLD = 4;

/** The widths of letters of the size of a name, by kind; all that is not listed has the first one. */
const LETTER = 7.7;
const SPACE = 5.5;
const LETTERS: [RegExp, number][] = [
    // Combining marks, such as vowel points, take no room.
    [/\p{M}/u, 0],
    // Chinese, Japanese and Korean letters are as wide as they are high.
    [/[\u1100-\u11ff\u2e80-\ud7af\uf900-\ufaff\uff00-\uff60]/, 13],
    [/[mwMW@%]/, 12],
    [/[ijlI.,:;'|()-]/, 4.5],
    [/[frt ]/, SPACE],
    [/\p{Lu}/u, 9],
];

/** An estimate, as nothing can be measured here. */
const textWidth = (text: string) =>
    [...text].reduce((sum, letter) => sum + (LETTERS.find(([kind]) => kind.test(letter))?.[1] ?? LETTER), 0);

/** The words of a mark are smaller than a name, and may reach a little over the sides of the box. */
const markWidth = (text: string) => text === "" ? 0 : textWidth(text) * 0.86 - GAP_X + 12;

/** A box about as wide as the name; a long name gets more lines. [mark] is what stands above or below the box. */
export function boxSize(name: string, bold = false, mark = "", maxWidth = MAX_BOX_W): { w: number, h: number } {
    const factor = bold ? 1.1 : 1;
    const room = MAX_BOX_W - BOX_PADDING;
    const lines: number[] = [];
    for (const word of name.split(/\s+/)) {
        const width = textWidth(word) * factor;
        const last = lines.length - 1;
        if (last >= 0 && lines[last] + SPACE * factor + width <= room) lines[last] += SPACE * factor + width;
        else lines.push(width);
    }
    // A single word that is too long is broken.
    const count = lines.reduce((sum, width) => sum + Math.max(1, Math.ceil(width / room)), 0);
    const wanted = Math.max(MIN_BOX_W, highest(lines) + BOX_PADDING, markWidth(mark));
    return {w: Math.min(maxWidth, Math.ceil(wanted)), h: BOX_HEIGHTS[Math.min(count, BOX_HEIGHTS.length) - 1]};
}

export const groupSize = (text: string, mark: string) => boxSize(text, false, mark, MAX_GROUP_W);

// Not Math.min(...list): a list of the data can be too long for that.
export const lowest = (list: number[]) => list.reduce((a, b) => Math.min(a, b), Infinity);
export const highest = (list: number[]) => list.reduce((a, b) => Math.max(a, b), -Infinity);
