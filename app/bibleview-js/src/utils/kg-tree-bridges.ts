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

// Where the double lines of two couples cross. There one of them is drawn over the other like a bridge, or else the two
// would look joined.

import type {TreeBridge, TreeLine} from "@/utils/kg-tree-layout";

/** More than any family has. Where there are so many, nobody can follow the lines anyway. */
const MAX_BRIDGES = 5000;

/** The lines of a net go over those of all nets with a smaller number, which are drawn before them. */
export function bridgesOf(lines: TreeLine[]): TreeBridge[] {
    const pieces = lines.filter(line => line.kind === "partner").map(({net, points: [a, b]}) => ({
        net, x: a.x, y: a.y, isLevel: a.y === b.y,
        left: Math.min(a.x, b.x), right: Math.max(a.x, b.x), top: Math.min(a.y, b.y), bottom: Math.max(a.y, b.y),
    }));
    const upright = pieces.filter(piece => !piece.isLevel).sort((a, b) => a.x - b.x);
    /** By place, as the pieces of one net meet and may be at the same crossing. */
    const bridges = new Map<string, TreeBridge>();
    for (const {net, y, left, right} of pieces.filter(piece => piece.isLevel)) {
        let [low, high] = [0, upright.length];
        while (low < high) {
            const mid = (low + high) >> 1;
            if (upright[mid].x < left) low = mid + 1;
            else high = mid;
        }
        for (let i = low; i < upright.length && upright[i].x <= right; i++) {
            const other = upright[i];
            if (other.net === net || y < other.top || y > other.bottom) continue;
            const upper = Math.max(net, other.net);
            bridges.set(`${upper} ${other.x} ${y}`, {net: upper, x: other.x, y});
            if (bridges.size >= MAX_BRIDGES) return [...bridges.values()];
        }
    }
    return [...bridges.values()];
}
