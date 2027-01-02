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

// What the maps of the knowledge graph need to know, free of the DOM and of any map library. The base map is a file of
// an add-on module, so nothing is assumed of its shape.

import {KgBaseMap, KgLeg, KgMarker, KgStop} from "@/types/knowledge-graph";

/** Latitude, longitude. */
export type LatLng = [number, number]
/** [[south, west], [north, east]]. */
export type Box = [LatLng, LatLng]

/** Beyond 85 degrees the projection of a web map runs away. */
export const hasPosition = ({lat, lon}: { lat: number, lon: number }) =>
    Number.isFinite(lat) && Number.isFinite(lon) && Math.abs(lat) <= 85 && Math.abs(lon) <= 180;

const PADDING = 0.1;
/** In degrees: a single place would otherwise be shown as close as the map goes. */
const MIN_SPAN = 1;

/** The area of [points] with some room around it; null when none has a usable position. */
export function boundsOf(points: { lat: number, lon: number }[]): Box | null {
    const usable = points.filter(hasPosition);
    if (usable.length === 0) return null;
    const side = (values: number[]): [number, number] => {
        const min = values.reduce((a, b) => Math.min(a, b));
        const max = values.reduce((a, b) => Math.max(a, b));
        const centre = (min + max) / 2;
        const half = Math.max((max - min) * (0.5 + PADDING), MIN_SPAN / 2);
        return [centre - half, centre + half];
    };
    const [south, north] = side(usable.map(p => p.lat));
    const [west, east] = side(usable.map(p => p.lon));
    return [[south, west], [north, east]];
}

export interface RouteLine {
    points: [LatLng, LatLng]
    dashed: boolean
}

/**
 * The lines of [leg]. The doubt is that of the journey, not of the places, so it is never taken from a marker: a place
 * can be certain here for another reason while the journey to it is not.
 */
export function legLines(leg: KgLeg, markers: ReadonlyMap<string, KgMarker>): RouteLine[] {
    const lines: RouteLine[] = [];
    let previous: { at: LatLng, uncertain: boolean } | null = null;
    let skipped = false;
    for (const {place, uncertain} of leg.stops) {
        const marker = markers.get(place);
        if (!marker || !hasPosition(marker)) {
            skipped = true;
            continue;
        }
        const at: LatLng = [marker.lat, marker.lon];
        // Two places at one point have no line between them: the doubt of the first then goes on to the next line.
        let doubt = uncertain;
        if (previous && previous.at[0] === at[0] && previous.at[1] === at[1]) {
            doubt ||= previous.uncertain;
        } else if (previous) {
            lines.push({
                points: [previous.at, at],
                dashed: leg.certainty === "uncertain" || previous.uncertain || uncertain || skipped,
            });
        }
        previous = {at, uncertain: doubt};
        skipped = false;
    }
    return lines;
}

/** Which of the two reasons for a broken line the lines of [leg] have. */
export function brokenBecause(leg: KgLeg, markers: ReadonlyMap<string, KgMarker>): { doubt: boolean, skipped: boolean } {
    const dashes = (of: KgLeg) => legLines(of, markers).some(line => line.dashed);
    const located = leg.stops.filter(({place}) => {
        const marker = markers.get(place);
        return !!marker && hasPosition(marker);
    });
    return {
        doubt: dashes({...leg, stops: located}),
        skipped: dashes({...leg, certainty: "stated", stops: leg.stops.map(stop => ({...stop, uncertain: false}))}),
    };
}

export interface NumberedStop {
    stop: KgStop
    number: number
}

/** The stops of each leg with their numbers in the order of travel through all [legs]. */
export function numberStops(legs: KgLeg[]): NumberedStop[][] {
    let number = 0;
    let place: string | undefined;
    return legs.map(({stops}) => stops.map((stop, index) => {
        // A leg that begins where the one before it ended does not arrive there again.
        if (index > 0 || stop.place !== place) number++;
        place = stop.place;
        return {stop, number};
    }));
}

/** The numbers of each place that [legs] go to, by its key. */
export function stopNumbers(legs: KgLeg[]): Map<string, number[]> {
    const numbers = new Map<string, number[]>();
    for (const {stop, number} of numberStops(legs).reduce((all, list) => all.concat(list), [])) {
        const list = numbers.get(stop.place);
        if (!list) numbers.set(stop.place, [number]);
        else if (list[list.length - 1] !== number) list.push(number);
    }
    return numbers;
}

/** What follows the name of a place that is not the only one of that name. */
export interface NameAddition {
    text: string
    /** Short enough for the map. */
    isShort: boolean
    /** What is said of the place where there is room to say it beside its name or below it. */
    about: string
}

/**
 * Tells places with the same name apart, by key: "Antioch" and "Antioch" become "Antioch in Pisidia" and "Antioch on the
 * Orontes". The names of their positions say that in a few words; without them, the summary does in many. Where there is room,
 * the summary is said, unless another one has the same.
 */
export function namesakeAdditions(
    places: { key: string, name: string, summary: string | null, label: string | null }[]
): Map<string, NameAddition> {
    const additions = new Map<string, NameAddition>();
    for (const {key, name, summary, label} of places) {
        const others = places.filter(other => other.name === name && other.key !== key);
        if (others.length === 0) continue;
        if (label && label !== name && !others.some(other => other.label === label)) {
            const isSaidOfOthers = others.some(other => other.summary === summary);
            // Only where the name ends as a word: not "Ai" in "Aijalon".
            const goesOn = label.startsWith(name) && /^[\s,(]/.test(label.slice(name.length));
            additions.set(key, {text: goesOn ? label.slice(name.length) : ` (${label})`, isShort: true, about: summary && !isSaidOfOthers ? summary : label});
        } else if (summary) {
            additions.set(key, {text: ` (${summary})`, isShort: false, about: summary});
        }
    }
    return additions;
}

export interface LabelBox {
    left: number
    top: number
    right: number
    bottom: number
}

/**
 * Places labels one after the other, each at the first of its [choices] that lies in [area] and meets neither [taken]
 * nor a label placed before it. Gives the index of the choice of each, -1 where none fits. A null [area] is no limit.
 */
export function placeLabels(taken: LabelBox[], choices: LabelBox[][], area: LabelBox | null): number[] {
    const kept = [...taken];
    const inside = (box: LabelBox) => !area ||
        (box.left >= area.left && box.top >= area.top && box.right <= area.right && box.bottom <= area.bottom);
    const meets = (box: LabelBox) => kept.some(other =>
        box.left < other.right && other.left < box.right && box.top < other.bottom && other.top < box.bottom);
    return choices.map(boxes => {
        const index = boxes.findIndex(box => inside(box) && !meets(box));
        if (index >= 0) kept.push(boxes[index]);
        return index;
    });
}

/** The other points within [distance] pixels of the one at [index], the nearest first: what one tap could have meant. */
export function neighboursOf<T extends { x: number, y: number }>(points: T[], index: number, distance: number): T[] {
    const {x, y} = points[index];
    return points
        .map((point, i) => ({point, i, away: Math.hypot(point.x - x, point.y - y)}))
        .filter(({i, away}) => i !== index && away <= distance)
        .sort((a, b) => a.away - b.away)
        .map(({point}) => point);
}

/** In pixels of the picture. */
type Point = [number, number]

const isObject = (value: unknown): value is Record<string, unknown> => typeof value === "object" && value !== null;
const list = (value: unknown): unknown[] => Array.isArray(value) ? value : [];

/** The longitudes and latitudes of one ring or line; null when any of it is not a position on the globe. */
function positions(value: unknown): Point[] | null {
    const result: Point[] = [];
    for (const position of list(value)) {
        const [lon, lat] = list(position);
        if (typeof lon !== "number" || typeof lat !== "number" || !(Math.abs(lon) <= 180) || !(Math.abs(lat) <= 90)) {
            return null;
        }
        result.push([lon, lat]);
    }
    return result.length > 1 ? result : null;
}

/** The rings or lines of a geometry. */
function parts(geometry: Record<string, unknown>): { closed: boolean, coordinates: unknown[] } {
    const coordinates = geometry.coordinates;
    switch (geometry.type) {
        case "Polygon":
            return {closed: true, coordinates: list(coordinates)};
        case "MultiPolygon":
            return {closed: true, coordinates: list(coordinates).flatMap(list)};
        case "LineString":
            return {closed: false, coordinates: [coordinates]};
        case "MultiLineString":
            return {closed: false, coordinates: list(coordinates)};
        default:
            return {closed: false, coordinates: []};
    }
}

/** Sutherland-Hodgman: [ring] cut to the square from 0 to [size], one side after the other. */
function clipRing(ring: Point[], size: number): Point[] {
    let result = ring;
    for (const [axis, limit, sign] of [[0, 0, 1], [0, size, -1], [1, 0, 1], [1, size, -1]]) {
        const input = result;
        result = [];
        const inside = (p: Point) => (p[axis] - limit) * sign >= 0;
        input.forEach((point, index) => {
            const previous = input[(index + input.length - 1) % input.length];
            if (inside(point) !== inside(previous)) {
                const t = (limit - previous[axis]) / (point[axis] - previous[axis]);
                const crossing: Point = [previous[0] + t * (point[0] - previous[0]), previous[1] + t * (point[1] - previous[1])];
                crossing[axis] = limit;
                result.push(crossing);
            }
            if (inside(point)) result.push(point);
        });
    }
    return result;
}

/** Liang-Barsky: the part of the segment inside the square, or null. */
function clipSegment([x1, y1]: Point, [x2, y2]: Point, size: number): [Point, Point] | null {
    const dx = x2 - x1;
    const dy = y2 - y1;
    let from = 0;
    let to = 1;
    for (const [p, q] of [[-dx, x1], [dx, size - x1], [-dy, y1], [dy, size - y1]]) {
        if (p === 0) {
            if (q < 0) return null;
        } else if (p < 0) {
            from = Math.max(from, q / p);
        } else {
            to = Math.min(to, q / p);
        }
    }
    if (from > to) return null;
    return [[x1 + from * dx, y1 + from * dy], [x1 + to * dx, y1 + to * dy]];
}

/** The pieces of [line] inside the square. */
function clipLine(line: Point[], size: number): Point[][] {
    const pieces: Point[][] = [];
    let piece: Point[] | null = null;
    for (let i = 1; i < line.length; i++) {
        const segment = clipSegment(line[i - 1], line[i], size);
        if (!segment) {
            piece = null;
            continue;
        }
        const [start, end] = segment;
        const last = piece && piece[piece.length - 1];
        if (!piece || !last || last[0] !== start[0] || last[1] !== start[1]) {
            piece = [start];
            pieces.push(piece);
        }
        piece.push(end);
    }
    return pieces;
}

/** SVG path data of one piece, or nothing when it shrinks to less than it needs to be seen. */
function pathOf(points: Point[], closed: boolean, size: number): string {
    const round = (value: number) => Math.round(Math.min(size, Math.max(0, value)) * 10) / 10;
    const written: string[] = [];
    for (const [x, y] of points) {
        const text = `${round(x)} ${round(y)}`;
        if (text !== written[written.length - 1]) written.push(text);
    }
    if (closed && written.length > 1 && written[0] === written[written.length - 1]) written.pop();
    if (written.length < (closed ? 3 : 2)) return "";
    return `M${written.join("L")}${closed ? "Z" : ""}`;
}

export type BaseLayer = "land" | "river" | "lake"
const BASE_LAYERS: readonly unknown[] = ["land", "river", "lake"];

/** One feature of the base map: rings when [closed], otherwise lines. */
export interface BaseShape {
    layer: BaseLayer
    closed: boolean
    parts: LatLng[][]
}

/** What of [baseMap] can be drawn, in the order of the file; a feature or part that cannot is left out. */
export function baseShapes(baseMap: KgBaseMap): BaseShape[] {
    const shapes: BaseShape[] = [];
    for (const feature of list(baseMap.features)) {
        if (!isObject(feature) || !isObject(feature.properties) || !isObject(feature.geometry)) continue;
        const {layer} = feature.properties;
        if (!BASE_LAYERS.includes(layer)) continue;
        const {closed, coordinates} = parts(feature.geometry);
        const usable = coordinates.reduce<LatLng[][]>((all, part) => {
            const points = positions(part);
            if (points) all.push(points.map(([lon, lat]): LatLng => [lat, lon]));
            return all;
        }, []);
        if (usable.length > 0) shapes.push({layer: layer as BaseLayer, closed, parts: usable});
    }
    return shapes;
}

/**
 * SVG path data of the [layer] of [baseMap] for a square of [size] pixels around [center] that shows [spanDeg] degrees
 * of latitude. Everything outside is cut off, so that the page does not carry the whole world.
 */
export function thumbPath(
    baseMap: KgBaseMap, layer: "land" | "river" | "lake", center: LatLng, spanDeg: number, size: number
): string {
    const [lat, lon] = center;
    if (!hasPosition({lat, lon}) || !(spanDeg > 0) || !(size > 0)) return "";
    const scale = size / spanDeg;
    // Equirectangular: a degree of longitude is shorter the farther from the equator.
    const narrowing = Math.cos(lat * Math.PI / 180);
    const project = ([x, y]: Point): Point =>
        [size / 2 + (x - lon) * narrowing * scale, size / 2 - (y - lat) * scale];
    /** Whether the bounding box of [points] is clear of the square. */
    const isOutside = (points: Point[]) => [0, 1].some(axis =>
        points.every(p => p[axis] < 0) || points.every(p => p[axis] > size));

    let path = "";
    for (const feature of list(baseMap.features)) {
        if (!isObject(feature) || !isObject(feature.properties) || feature.properties.layer !== layer) continue;
        if (!isObject(feature.geometry)) continue;
        const {closed, coordinates} = parts(feature.geometry);
        for (const part of coordinates) {
            const points = positions(part)?.map(project);
            if (!points || isOutside(points)) continue;
            const pieces = closed ? [clipRing(points, size)] : clipLine(points, size);
            for (const piece of pieces) path += pathOf(piece, closed, size);
        }
    }
    return path;
}
