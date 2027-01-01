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

export const BOX_W = 112;
export const BOX_H = 52;
export const GAP_X = 12;
/** Free room around the whole tree. */
export const MARGIN = 8;
/** Room for a mark that touches a box from above or below. */
export const MARK_H = 18;
/** The part of a line that stays visible beyond a mark. */
export const STUB = 14;
/** Between parallel horizontal lines. */
export const LANE = 10;
/** Room at the start of a wrapped block of children, for the line to the further rows. */
export const GUTTER = 14;
export const MAX_LINKS = 5000;
/** A page has at most 500 people. More than this could overflow the stack, as the tree is walked by recursion. */
export const MAX_PEOPLE = 1000;

/** From a box to the first line beside it. */
export const CLEARANCE = MARK_H + STUB;
export const CELL = BOX_W + GAP_X;
/** How far aside a second line leaves a box, so that it does not run on top of the first one. */
export const ASIDE = 10;

/** The height of the room between two rows that has [lanes] horizontal lines; also without any. */
export const channelHeight = (lanes: number) => 2 * CLEARANCE + Math.max(0, lanes - 1) * LANE;

// Not Math.min(...list): a list of the data can be too long for that.
export const lowest = (list: number[]) => list.reduce((a, b) => Math.min(a, b), Infinity);
export const highest = (list: number[]) => list.reduce((a, b) => Math.max(a, b), -Infinity);
