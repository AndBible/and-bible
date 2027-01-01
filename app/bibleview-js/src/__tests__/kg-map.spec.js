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

import {describe, expect, it} from "vitest";
import {boundsOf, hasPosition, labelsThatFit, legLines, neighboursOf, numberStops, stopNumbers, thumbPath} from "@/utils/kg-map";

const marker = (key, lat, lon, values) => [key, {ref: {key}, lat, lon, hollow: false, certainty: "stated", ...values}];
const stop = (place, uncertain = false) => ({place, role: null, uncertain});
const leg = (stops, certainty = "stated") => ({event: null, certainty, stops});
const markers = new Map([marker("a", 1, 1), marker("b", 2, 2), marker("c", 3, 3), marker("d", 4, 4),
    marker("doubtful", 5, 5, {hollow: true, certainty: "uncertain"}), marker("same", 1, 1)]);

describe("positions and bounds", () => {
    it("knows a usable position", () => {
        expect(hasPosition({lat: 31.78, lon: 35.23})).toBe(true);
        expect(hasPosition({lat: -85, lon: 180})).toBe(true);
        for (const [lat, lon] of [[85.1, 0], [0, 180.1], [NaN, 0], [0, Infinity], [undefined, 0], ["1", "2"]]) {
            expect(hasPosition({lat, lon})).toBe(false);
        }
    });

    it("gives one point the minimum span around it", () => {
        expect(boundsOf([{lat: 10, lon: 20}])).toEqual([[9.5, 19.5], [10.5, 20.5]]);
    });

    it("pads two points by a tenth on each side", () => {
        expect(boundsOf([{lat: 10, lon: 20}, {lat: 20, lon: 40}])).toEqual([[9, 18], [21, 42]]);
    });

    it("gives null without a usable point and ignores the others", () => {
        expect(boundsOf([])).toBeNull();
        expect(boundsOf([{lat: NaN, lon: 1}])).toBeNull();
        expect(boundsOf([{lat: NaN, lon: 1}, {lat: 10, lon: 20}])).toEqual([[9.5, 19.5], [10.5, 20.5]]);
    });
});

describe("lines of a leg", () => {
    const line = (from, to, dashed) => ({points: [[from, from], [to, to]], dashed});

    it("joins each two consecutive stops", () => {
        expect(legLines(leg([stop("a"), stop("b"), stop("c")]), markers)).toEqual([line(1, 2, false), line(2, 3, false)]);
    });

    it("dashes the line over a stop that is not located", () => {
        expect(legLines(leg([stop("a"), stop("nowhere"), stop("c"), stop("d")]), markers))
            .toEqual([line(1, 3, true), line(3, 4, false)]);
    });

    it("dashes both lines of an uncertain stop and no other", () => {
        expect(legLines(leg([stop("a"), stop("b", true), stop("c"), stop("d")]), markers))
            .toEqual([line(1, 2, true), line(2, 3, true), line(3, 4, false)]);
    });

    it("dashes all lines of an uncertain leg", () => {
        expect(legLines(leg([stop("a"), stop("b"), stop("c")], "uncertain"), markers).map(l => l.dashed)).toEqual([true, true]);
    });

    it("takes no doubt from the markers", () => {
        expect(legLines(leg([stop("a"), stop("doubtful"), stop("c")]), markers).map(l => l.dashed)).toEqual([false, false]);
    });

    it("draws nothing between equal positions, before the first or after the last located stop", () => {
        expect(legLines(leg([stop("nowhere"), stop("a"), stop("same"), stop("b"), stop("nowhere")]), markers))
            .toEqual([line(1, 2, false)]);
        expect(legLines(leg([stop("nowhere"), stop("a")]), markers)).toEqual([]);
    });
});

describe("numbers of the stops", () => {
    const legs = [leg([stop("a"), stop("b"), stop("c")]), leg([stop("c"), stop("b"), stop("d")]), leg([stop("a"), stop("b")])];

    it("runs on through the legs, and the stop that two legs share keeps its number", () => {
        expect(numberStops(legs).map(list => list.map(s => s.number))).toEqual([[1, 2, 3], [3, 4, 5], [6, 7]]);
        expect(numberStops(legs)[1][0].stop).toBe(legs[1].stops[0]);
    });

    it("lists the numbers of each place once", () => {
        expect(stopNumbers(legs).get("b")).toEqual([2, 4, 7]);
        expect(stopNumbers(legs).get("c")).toEqual([3]);
        expect(stopNumbers([leg([stop("x"), stop("v"), stop("y"), stop("z"), stop("v")])]).get("v")).toEqual([2, 5]);
    });
});

describe("labels and neighbours", () => {
    const box = (left, top) => ({left, top, right: left + 10, bottom: top + 10});

    it("keeps the labels that meet none already kept", () => {
        expect(labelsThatFit([box(0, 0), box(5, 5), box(12, 0), box(0, 20), box(10, 20)])).toEqual([true, false, true, true, true]);
        // The second is not kept, so it does not keep the third away.
        expect(labelsThatFit([box(0, 0), box(8, 0), box(16, 0)])).toEqual([true, false, true]);
    });

    it("gives the others nearby, the nearest first", () => {
        const points = [{x: 0, y: 0}, {x: 30, y: 40}, {x: 3, y: 4}, {x: 100, y: 0}, {x: 0, y: 0}];
        expect(neighboursOf(points, 0, 50)).toEqual([points[4], points[2], points[1]]);
        expect(neighboursOf(points, 3, 10)).toEqual([]);
    });
});

describe("the path of a still map", () => {
    // On the equator 10 degrees are 100 px both ways: x = 50 + 10 lon, y = 50 - 10 lat.
    const path = (features, layer = "land") => thumbPath({type: "FeatureCollection", features}, layer, [0, 0], 10, 100);
    const feature = (type, coordinates, layer = "land") => ({type: "Feature", properties: {layer}, geometry: {type, coordinates}});
    const square = (west, south, east, north) => [[west, south], [east, south], [east, north], [west, north], [west, south]];
    const numbers = d => (d.match(/-?\d+(\.\d+)?/g) ?? []).map(Number);

    it("closes a ring", () => {
        expect(path([feature("Polygon", [square(-1, -1, 1, 1)])])).toBe("M40 60L60 60L60 40L40 40Z");
    });

    it("draws all rings of all polygons of the layer", () => {
        const d = path([
            feature("MultiPolygon", [[square(-2, -2, 2, 2), square(-1, -1, 1, 1)], [square(3, 3, 4, 4)]]),
            feature("Polygon", [square(-4, -4, -3, -3)], "lake"),
        ]);
        expect(d.match(/M/g)).toHaveLength(3);
        expect(d.match(/Z/g)).toHaveLength(3);
    });

    it("cuts off what is outside", () => {
        const d = path([feature("Polygon", [[[0, 0], [10, 0], [0, 2], [0, 0]]])]);
        expect(d).toBe("M50 50L100 50L100 40L50 30Z");
        expect(numbers(d).every(n => n >= 0 && n <= 100)).toBe(true);
    });

    it("gives the square for a polygon that covers all of it", () => {
        expect(path([feature("Polygon", [square(-20, -20, 20, 20)])])).toBe("M0 0L0 100L100 100L100 0Z");
    });

    it("gives two pieces of a line that leaves and comes back", () => {
        const d = path([feature("LineString", [[-1, 0], [8, 0], [8, 1], [-1, 1]], "river")], "river");
        expect(d).toBe("M40 50L100 50M100 40L40 40");
    });

    it("draws the lines of a MultiLineString open", () => {
        const d = path([feature("MultiLineString", [[[0, 0], [1, 1]], [[2, 2], [3, 3]]], "river")], "river");
        expect(d).toBe("M50 50L60 40M70 30L80 20");
    });

    it("writes points that round to the same place once", () => {
        expect(path([feature("LineString", [[0, 0], [0.001, 0], [1, 0]], "river")], "river")).toBe("M50 50L60 50");
    });

    it("scales the longitudes by the latitude of the centre", () => {
        const map = {type: "FeatureCollection", features: [feature("LineString", [[0, 60], [2, 60]], "river")]};
        expect(thumbPath(map, "river", [60, 0], 10, 100)).toBe("M50 50L60 50");
    });

    it("gives nothing for what it does not understand", () => {
        const hostile = [
            null, 1, "x", {}, {properties: null}, {type: "Feature", properties: {layer: "land"}, geometry: null},
            feature("Polygon", null), feature("Polygon", "x"), feature("Polygon", [null]), feature("Polygon", [[1, 2, 3]]),
            feature("Polygon", [[["0", "0"], ["1", "0"], ["1", "1"]]]), feature("Polygon", square(-1, -1, 1, 1)),
            feature("MultiPolygon", [square(-1, -1, 1, 1)]), feature("Polygon", [[[0, 0], [1e308, 0], [1, null]]]),
            feature("Point", [0, 0]), feature("LineString", [[[0, 0], [1, 1]]]), feature("MultiLineString", [[0, 0], [1, 1]]),
        ];
        for (const layer of ["land", "river"]) {
            const features = hostile.map(f => f?.properties && layer === "river" ? {...f, properties: {layer}} : f);
            expect(path(features, layer)).toBe("");
        }
        expect(thumbPath({type: "FeatureCollection", features: null}, "land", [0, 0], 10, 100)).toBe("");
        expect(thumbPath({type: "FeatureCollection", features: [feature("Polygon", [square(-1, -1, 1, 1)])]},
            "land", [NaN, 0], 10, 100)).toBe("");
    });
});
