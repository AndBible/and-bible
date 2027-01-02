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

// The lines of a family tree. Level lines run only between two rows of boxes, each in a lane of its own, and upright
// ones only there and between two boxes of a row: so no line passes behind a box. Room is made where many pass.
//
// The room above a row is called its channel; the last channel is below the last row.

import type {TreeLine, TreePoint} from "@/utils/kg-tree-layout";
import type {End, Net} from "@/utils/kg-tree-nets";
import type {Node} from "@/utils/kg-tree-place";
import {APART, APART_DOUBLE, ASIDE, CLEAR, highest, LANE, LEAST_CLEAR, lowest, PAD, RING} from "@/utils/kg-tree-sizes";

const middle = (node: Node) => node.x + node.w / 2;
const point = (x: number, y: number): TreePoint => ({x, y});

/** An upright line of a net in a channel. */
interface Upright {
    x: number
    /** From the row above the channel, or else from the one below it. */
    fromAbove: boolean
    end?: End
}

/** The way of a net between the boxes of one row. */
interface Pass {
    route: Route
    band: number
    /** Before which box of the row. */
    gap: number
    wanted: number
    x: number
}

interface Route {
    net: Net
    /** By channel. */
    uprights: Map<number, Upright[]>
    passes: Pass[]
    lanes: Map<number, number>
}

const channelOf = ({node, side}: End) => side === "top" ? node.band : node.band + 1;

/** The lines of partners are double. */
const isDouble = ({net}: Route) => net.kind === "partner";
/** How far apart the lines of two nets are that pass side by side. */
const between = (a: Route, b: Route) => isDouble(a) && isDouble(b) ? APART_DOUBLE : APART;

/** What so many lines side by side need, when some of them are double. */
const widthOf = (lines: number, doubles: number) => (lines - 1) * APART + Math.max(0, doubles - 1) * (APART_DOUBLE - APART);

/** Places that are taken across each channel, in order. */
class Taken {
    private channels = new Map<number, { x: number, owner: Route }[]>();

    /** The place nearest to [wanted] between [low] and [high] that is [step] from the lines of others in [channels]. */
    claim(owner: Route, channels: number[], wanted: number, low: number, high: number, step: number, towards = 0): number {
        const start = Math.min(high, Math.max(low, wanted));
        const sides = towards < 0 ? [-1, 1] : [1, -1];
        for (let apart = step; ; apart /= 2) {
            for (let n = 0; n * apart <= high - low || n === 0; n++) {
                for (const side of sides) {
                    const x = start + side * n * apart;
                    if (x < low || x > high || !channels.every(c => this.isFree(owner, c, x, apart))) continue;
                    channels.forEach(c => this.occupy(owner, c, x));
                    return x;
                }
            }
        }
    }

    private indexOf(list: { x: number }[], x: number): number {
        let low = 0;
        let high = list.length;
        while (low < high) {
            const mid = (low + high) >> 1;
            if (list[mid].x < x) low = mid + 1;
            else high = mid;
        }
        return low;
    }

    private isFree(owner: Route, channel: number, x: number, apart: number): boolean {
        const list = this.channels.get(channel) ?? [];
        // When it is crowded, double lines come closer together too.
        const share = Math.min(1, apart / APART);
        const needed = (other: Route) => 0.99 * Math.max(apart, share * between(owner, other));
        // No further than it has to be: in a crowd there are thousands of lines.
        const most = 0.99 * Math.max(apart, isDouble(owner) ? share * APART_DOUBLE : 0);
        for (let i = this.indexOf(list, x - most); i < list.length && list[i].x < x + most; i++) {
            if (list[i].owner !== owner && Math.abs(list[i].x - x) < needed(list[i].owner)) return false;
        }
        return true;
    }

    private occupy(owner: Route, channel: number, x: number) {
        const list = this.channels.get(channel) ?? [];
        this.channels.set(channel, list);
        list.splice(this.indexOf(list, x), 0, {x, owner});
    }
}

/** The boxes row by row, from the first row to the last; the numbers of the rows are changed to start at 0. */
function rowsOf(nodes: Node[]): Node[][] {
    const first = lowest(nodes.map(n => n.band));
    const rows: Node[][] = Array.from({length: highest(nodes.map(n => n.band)) - first + 1}, () => []);
    for (const node of nodes) {
        node.band -= first;
        rows[node.band].push(node);
    }
    return rows.map(row => row.sort((a, b) => a.x - b.x));
}

/** The place between two boxes of a [row] that is nearest to [x]. */
function gapAt(row: Node[], x: number): number {
    let gap = 0;
    while (gap < row.length && middle(row[gap]) < x) gap++;
    return gap;
}

const gapEnds = (row: Node[], gap: number, clear: number) => ({
    low: gap === 0 ? -Infinity : row[gap - 1].x + row[gap - 1].w + clear,
    high: gap === row.length ? Infinity : row[gap].x - clear,
});

/** Chooses between which boxes a net goes through each row on its way. */
function choosePasses(route: Route, rows: Node[][]) {
    const {ends, riser} = route.net;
    const byChannel = new Map<number, number[]>();
    for (const end of ends) byChannel.set(channelOf(end), [...byChannel.get(channelOf(end)) ?? [], middle(end.node)]);
    const channels = [...byChannel.keys()].sort((a, b) => a - b);
    let next = 0;
    let wanted: number | undefined = riser;
    for (let band = channels[0]; band < channels[channels.length - 1]; band++) {
        if (channels[next] <= band) next++;
        const {low, high} = wanted === undefined ? {low: 0, high: -1} : gapEnds(rows[band], gapAt(rows[band], wanted), LEAST_CLEAR);
        // Straight on when there is room, else towards the next box.
        if (wanted === undefined || wanted < low || wanted > high) {
            const xs = byChannel.get(channels[next])!;
            wanted = xs.reduce((sum, x) => sum + x, 0) / xs.length;
        }
        const gap = gapAt(rows[band], wanted);
        const ends = gapEnds(rows[band], gap, CLEAR);
        wanted = Math.max(ends.low, Math.min(ends.high, wanted));
        route.passes.push({route, band, gap, wanted, x: wanted});
    }
}

/** Moves boxes aside where more lines pass between two of them than there is room for. */
function makeRoom(rows: Node[][], passes: Pass[]) {
    const count = new Map<string, { pass: Pass, lines: number, doubles: number }>();
    for (const pass of passes) {
        if (pass.gap === 0 || pass.gap === rows[pass.band].length) continue;
        const id = `${pass.band} ${pass.gap}`;
        const entry = count.get(id) ?? {pass, lines: 0, doubles: 0};
        entry.lines++;
        if (isDouble(pass.route)) entry.doubles++;
        count.set(id, entry);
    }
    // Everything from the box after the gap on is moved, in all rows: so what is below each other stays so.
    const moves: { from: number, by: number }[] = [];
    const moved = (x: number) => moves.reduce((sum, move) => move.from <= x ? sum + move.by : sum, x);
    const gaps = [...count.values()].map(({pass: {band, gap}, lines, doubles}) => ({
        left: rows[band][gap - 1], right: rows[band][gap],
        wanted: 2 * CLEAR + widthOf(lines, doubles),
    })).sort((a, b) => a.right.x - b.right.x);
    for (const {left, right, wanted} of gaps) {
        const missing = wanted - (moved(right.x) - moved(left.x) - left.w);
        if (missing > 0) moves.push({from: right.x, by: missing});
    }
    if (moves.length === 0) return;
    for (const pass of passes) pass.wanted = moved(pass.wanted);
    for (const node of rows.flat()) node.x = moved(node.x);
}

/** More than any family has. So many long lines could not be read, and would take too long to draw. */
const MAX_PASSES = 5000;

/** Leaves out the longest lines when there are too many; the tree as text has all relations. */
function withinLimit(routes: Route[]): Route[] {
    let sum = 0;
    const kept = new Set([...routes].sort((a, b) => a.passes.length - b.passes.length)
        .filter(route => (sum += route.passes.length) <= MAX_PASSES));
    return routes.filter(route => kept.has(route));
}

/** Gives each pass its place across, those between the same two boxes side by side. */
function placePasses(rows: Node[][], passes: Pass[], taken: Taken) {
    const byGap = new Map<string, Pass[]>();
    for (const pass of passes) {
        const id = `${pass.band} ${pass.gap}`;
        const list = byGap.get(id) ?? [];
        byGap.set(id, list);
        list.push(pass);
    }
    /** Where each net went through the row before. */
    const last = new Map<Route, Pass>();
    for (const list of [...byGap.values()].sort((a, b) => a[0].band - b[0].band)) {
        const {band, gap} = list[0];
        const {low, high} = gapEnds(rows[band], gap, CLEAR);
        const isTight = high - low < 2 * (widthOf(list.length, list.filter(pass => isDouble(pass.route)).length) + APART);
        // Those that go straight on first: their places are free, so that not each has to be looked for again.
        const isOn = ({route}: Pass) => last.get(route)?.band === band - 1;
        list.sort((a, b) => Number(isOn(b)) - Number(isOn(a)) || a.wanted - b.wanted);
        if (isTight) list.sort((a, b) => a.wanted - b.wanted);
        /** Where each would be if they stood as close together as they can, as a part of the whole. */
        const shares = list.map(() => 0);
        for (let i = 1; i < list.length; i++) shares[i] = shares[i - 1] + between(list[i - 1].route, list[i].route);
        list.forEach((pass, i) => {
            const before = isOn(pass) ? last.get(pass.route)! : null;
            const straight = before?.wanted === pass.wanted ? before.x : pass.wanted;
            const wanted = isTight && list.length > 1 ? low + shares[i] / shares[list.length - 1] * (high - low) : straight;
            // A little more room than is asked for, so that there is always a free place.
            const ends = gapEnds(rows[band], gap, LEAST_CLEAR);
            const reach = 2 * APART * (passes.length + rows.length + 1);
            pass.x = taken.claim(pass.route, [band, band + 1], wanted,
                Math.max(ends.low, wanted - reach), Math.min(ends.high, wanted + reach), APART);
            last.set(pass.route, pass);
        });
    }
}

/** Gives the ends of a net their places at the boxes: the middle if it is free, else beside it. */
function placeEnds(route: Route, taken: Taken) {
    const add = (channel: number, upright: Upright) =>
        route.uprights.set(channel, [...route.uprights.get(channel) ?? [], upright]);
    for (const {band, x} of route.passes) {
        add(band, {x, fromAbove: false});
        add(band + 1, {x, fromAbove: true});
    }
    const count = new Map<number, number>();
    route.net.ends.forEach(end => count.set(channelOf(end), (count.get(channelOf(end)) ?? 0) + 1));
    for (const end of route.net.ends) {
        const channel = channelOf(end);
        const {node, side} = end;
        const others = route.uprights.get(channel) ?? [];
        const [low, high] = [node.x + node.w / 6, node.x + node.w * 5 / 6];
        // Two that can be joined by one straight line are.
        const isPair = others.length === 1 && count.get(channel)! + route.passes.filter(p => p.band === channel || p.band + 1 === channel).length === 2;
        const wanted = isPair && others[0].x >= low && others[0].x <= high ? others[0].x : middle(node);
        const around = route.net.ends.reduce((sum, e) => sum + middle(e.node), 0) / route.net.ends.length;
        const x = taken.claim(route, [channel], wanted, low, high, ASIDE, around - middle(node));
        add(channel, {x, fromAbove: side === "bottom", end});
    }
}

const spanOf = (uprights: Upright[]) =>
    ({left: lowest(uprights.map(u => u.x)), right: highest(uprights.map(u => u.x))});

/** Gives each level line the first lane of its channel that is free along the whole of it. Returns how many are used. */
function assignLanes(routes: Route[]): Map<number, number> {
    const spans = routes.flatMap(route => [...route.uprights].map(([channel, uprights]) => ({route, channel, ...spanOf(uprights)})))
        .filter(span => span.right > span.left)
        .sort((a, b) => a.left - b.left);
    const ends = new Map<number, number[]>();
    for (const {route, channel, left, right} of spans) {
        const used = ends.get(channel) ?? [];
        ends.set(channel, used);
        let lane = used.findIndex(end => end + LANE <= left);
        if (lane < 0) lane = used.length;
        used[lane] = right;
        route.lanes.set(channel, lane);
    }
    return new Map([...ends].map(([channel, used]) => [channel, used.length]));
}

/** The room for marks at the top and bottom edges of a box. */
export type MarkRoom = (node: Node) => { above: number, below: number }

/** Sets the heights of the boxes; returns where the first lane of each channel is. */
function placeRows(rows: Node[][], count: Map<number, number>, markRoom: MarkRoom, tops: Map<Node, number>): number[] {
    const lanes: number[] = [];
    let y = 0;
    for (let channel = 0; channel <= rows.length; channel++) {
        const used = count.get(channel) ?? 0;
        const isInner = channel > 0 && channel < rows.length;
        if (channel > 0) y += highest([0, ...rows[channel - 1].map(n => markRoom(n).below)]);
        if (isInner || used > 0) y += PAD;
        lanes.push(y);
        if (isInner || used > 0) y += Math.max(0, used - 1) * LANE + PAD;
        if (channel === rows.length) break;
        y += highest([0, ...rows[channel].map(n => markRoom(n).above)]);
        const height = highest([0, ...rows[channel].map(n => n.h)]);
        rows[channel].forEach(node => tops.set(node, y + (height - node.h) / 2));
        y += height;
    }
    return lanes;
}

interface Drawing {
    lines: TreeLine[]
    joints: TreePoint[]
    rings: TreePoint[]
}

function draw(route: Route, net: number, lanes: number[], tops: Map<Node, number>, markRoom: MarkRoom, {lines, joints, rings}: Drawing) {
    const {kind, ends, level, isOfPartnerAlone} = route.net;
    const dotted = kind === "ancestor";
    const add = (points: TreePoint[], uncertain: boolean) =>
        lines.push({net, kind, points, dotted, dashed: uncertain && !dotted});
    if (level) {
        const [a, b] = ends.map(e => e.node).sort((m, n) => m.x - n.x);
        // At a height that is inside both boxes.
        const y = tops.get(a)! + a.h / 2;
        add([point(a.x + a.w, y), point(b.x, y)], ends[0].uncertain);
        return;
    }
    // What is shared is broken when all that it leads to is.
    const isBroken = ends.filter(e => e.side === "top").concat(ends.every(e => e.side === "bottom") ? ends : []).every(e => e.uncertain);
    // A line that goes straight on has no lane: its pieces meet where no level line of others is.
    const laneY = (channel: number) => {
        const lane = route.lanes.get(channel);
        return lanes[channel] + (lane === undefined ? -PAD / 2 : lane * LANE);
    };
    for (const {band, x} of route.passes) add([point(x, laneY(band)), point(x, laneY(band + 1))], isBroken);
    for (const [channel, uprights] of route.uprights) {
        const y = laneY(channel);
        for (const {x, end} of uprights) {
            if (!end) continue;
            const edge = tops.get(end.node)! + (end.side === "bottom" ? end.node.h : 0);
            if (isOfPartnerAlone && end.side === "bottom") rings.push(point(x, edge + markRoom(end.node).below + RING));
            add(end.side === "bottom" ? [point(x, edge), point(x, y)] : [point(x, y), point(x, edge)], end.uncertain);
        }
        const {left, right} = spanOf(uprights);
        if (right === left) continue;
        add([point(left, y), point(right, y)], isBroken);
        if (kind === "partner") continue;
        const above = new Set(uprights.filter(u => u.fromAbove).map(u => u.x));
        const meeting = new Set(uprights.filter(u => !u.fromAbove && above.has(u.x) && u.x > left && u.x < right).map(u => u.x));
        meeting.forEach(x => joints.push(point(x, y)));
    }
}

/** Draws the lines and gives the boxes their heights; boxes may be moved aside to make room. */
export function connect(nodes: Node[], nets: Net[], markRoom: MarkRoom) {
    const rows = rowsOf(nodes);
    const routes = nets.map((net): Route => ({net, uprights: new Map(), passes: [], lanes: new Map()}));
    const upright = routes.filter(route => !route.net.level);
    upright.forEach(route => choosePasses(route, rows));
    const crossing = withinLimit(upright);
    const passes = crossing.flatMap(route => route.passes);
    makeRoom(rows, passes);
    const taken = new Taken();
    placePasses(rows, passes, taken);
    crossing.forEach(route => placeEnds(route, taken));
    const tops = new Map<Node, number>();
    const lanes = placeRows(rows, assignLanes(crossing), markRoom, tops);
    const drawing: Drawing = {lines: [], joints: [], rings: []};
    crossing.concat(routes.filter(route => route.net.level)).forEach((route, i) => draw(route, i, lanes, tops, markRoom, drawing));
    return {...drawing, tops, omitted: upright.length - crossing.length};
}
