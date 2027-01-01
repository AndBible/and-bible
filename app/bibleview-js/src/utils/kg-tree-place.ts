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

// Where the boxes of a family tree go: parts of the tree are measured and then put side by side.

import type {TreePoint} from "@/utils/kg-tree-layout";
import type {DownUnit, Tree, UpUnit} from "@/utils/kg-tree-family";
import {BOX_H, BOX_W, CELL, CLEARANCE, GAP_X, GUTTER, highest, LANE} from "@/utils/kg-tree-sizes";

/** Top start corners by person. */
export type Places = TreePoint[]

/** A rectangle with a subtree in it; nothing else is inside. */
interface Part {
    width: number
    height: number
    place: (x: number, y: number, places: Places) => void
}

interface Shelf {
    parts: Part[]
    width: number
    height: number
    /** How many box widths are in it. */
    cells: number
}

/** Parts in rows, each of which has room for [maxPerRow] boxes side by side. */
function shelve(parts: Part[], maxPerRow: number): Shelf[] {
    const shelves: Shelf[] = [];
    for (const part of parts) {
        const cells = Math.max(1, Math.round(part.width / CELL));
        let shelf = shelves[shelves.length - 1];
        if (!shelf || shelf.cells + cells > maxPerRow) {
            shelf = {parts: [], width: -GAP_X, height: 0, cells: 0};
            shelves.push(shelf);
        }
        shelf.parts.push(part);
        shelf.width += GAP_X + part.width;
        shelf.height = Math.max(shelf.height, part.height);
        shelf.cells += cells;
    }
    return shelves;
}

/** The children of one column. */
export interface Block {
    shelves: Shelf[]
    width: number
    height: number
    /** Of the room for the line to further shelves. */
    gutter: number
}

function makeBlock(parts: Part[], maxPerRow: number): Block {
    const shelves = shelve(parts, maxPerRow);
    const gutter = shelves.length > 1 ? GUTTER : 0;
    const width = shelves.reduce((widest, s) => Math.max(widest, s.width), 0);
    const height = shelves.reduce((sum, s) => sum + s.height, 0) + Math.max(0, shelves.length - 1) * 2 * CLEARANCE;
    return {shelves, width: width + gutter, height, gutter};
}

function placeShelves(block: Block, x: number, y: number, places: Places) {
    const inner = block.width - block.gutter;
    let top = y;
    for (const shelf of block.shelves) {
        let left = x + block.gutter + (inner - shelf.width) / 2;
        for (const part of shelf.parts) {
            part.place(left, top, places);
            left += part.width + GAP_X;
        }
        top += shelf.height + 2 * CLEARANCE;
    }
}

/** From the bottom of a row with partners or children to the lane of the partners. */
export const partnerLane = (top: number) => top + BOX_H + CLEARANCE;
/** The lane that the children of a column hang from. */
export const childLane = (top: number) => partnerLane(top) + LANE;
const childTop = (top: number) => childLane(top) + CLEARANCE;

/** The columns side by side, each person centred over the block of their children. */
function downPart(unit: DownUnit, maxPerRow: number): Part {
    const columns = unit.columns.map(column => {
        const block = makeBlock(column.children.map(child => downPart(child, maxPerRow)), maxPerRow);
        column.block = block;
        return {column, block, width: Math.max(BOX_W, block.width)};
    });
    const width = columns.reduce((sum, c) => sum + c.width + GAP_X, -GAP_X);
    const blockHeight = highest(columns.map(c => c.block.height));
    const height = blockHeight > 0 ? childTop(0) + blockHeight : columns.length > 1 ? partnerLane(0) : BOX_H;
    return {
        width, height, place: (x, y, places) => {
            let left = x;
            for (const {column, block, width} of columns) {
                if (!column.away) places[column.id] = {x: left + (width - BOX_W) / 2, y};
                column.middle = left + width / 2;
                column.blockX = left + (width - block.width) / 2;
                placeShelves(block, column.blockX, childTop(y), places);
                left += width + GAP_X;
            }
        },
    };
}

/** The parents and far ancestors side by side, the person centred below them. Only across: heights come later. */
function upPart(unit: UpUnit): Part {
    const above = unit.parents.map(upPart).concat(unit.far.map(id => ({
        width: BOX_W, height: BOX_H, place: (x: number, y: number, places: Places) => places[id] = {x, y},
    })));
    const aboveWidth = above.reduce((sum, part) => sum + part.width + GAP_X, -GAP_X);
    const width = Math.max(BOX_W, aboveWidth);
    return {
        width, height: BOX_H, place: (x, y, places) => {
            places[unit.id] = {x: x + (width - BOX_W) / 2, y};
            let left = x + (width - aboveWidth) / 2;
            for (const part of above) {
                part.place(left, y, places);
                left += part.width + GAP_X;
            }
        },
    };
}

/**
 * Places the focus with everyone below, and the siblings right before the focus box; they take only the height of row
 * 0, so they stand above whatever hangs from the focus. Returns the height of all of it.
 */
export function placeDown(tree: Tree, maxPerRow: number, places: Places): number {
    const part = downPart(tree.down[0], maxPerRow);
    part.place(0, 0, places);
    const start = places[tree.down[0].id].x - tree.siblings.length * CELL;
    tree.siblings.forEach((id, i) => places[id] = {x: start + i * CELL, y: 0});
    return part.height;
}

/** The people without a place in the tree, in a grid under everything. */
export function placeRest(ids: number[], top: number, maxPerRow: number, places: Places) {
    const columns = Math.min(maxPerRow, ids.length);
    ids.forEach((id, i) => places[id] = {
        x: (i % columns) * CELL,
        y: top + Math.floor(i / columns) * (BOX_H + 2 * CLEARANCE),
    });
}

/** The ancestors, centred on the focus, which has its place already. Their heights come later. */
export function placeUp(focus: UpUnit, places: Places) {
    const upPlaces: Places = [];
    upPart(focus).place(0, 0, upPlaces);
    const shift = places[focus.id].x - upPlaces[focus.id].x;
    upPlaces.forEach((place, id) => {
        if (id !== focus.id) places[id] = {x: place.x + shift, y: place.y};
    });
}

