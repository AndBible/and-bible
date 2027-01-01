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

// The small still map on the page of a place.

import {afterEach, beforeEach, describe, expect, it, vi} from "vitest";
import {flushPromises, mount} from "@vue/test-utils";
import strings from "@/lang/default.yaml";
import EntityPage from "@/components/knowledge-graph/EntityPage.vue";
import PlaceThumb from "@/components/knowledge-graph/PlaceThumb.vue";
import {androidKey, appSettingsKey, calculatedConfigKey, configKey, stringsKey} from "@/types/constants";
import {kgLink} from "@/utils/knowledge-graph";
import place from "./data/knowledge-graph/place.json";

// Around the best position of the example place, at 10.5 N 20.25 E.
const ring = [[19, 9], [22, 9], [22, 12], [19, 12], [19, 9]];
const feature = (layer, type, coordinates) => ({type: "Feature", properties: {layer}, geometry: {type, coordinates}});
const baseMap = {type: "FeatureCollection", features: [
    feature("land", "Polygon", [ring]),
    feature("lake", "Polygon", [[[20, 10], [20.5, 10], [20.5, 11], [20, 10]]]),
    feature("river", "LineString", [[19, 10], [21, 11]]),
]};

const withBest = (values, certainty = "inferred") => ({...place, sections: place.sections.map(section =>
    section.id !== "locations" ? section : {...section, items: [{...section.items[0], certainty, extra: values}]})});
const position = {lat: "10.5", lon: "20.25", score: "800"};

let android, wrapper;
const global = () => ({provide: {
    [androidKey]: android, [appSettingsKey]: {}, [calculatedConfigKey]: {}, [configKey]: {}, [stringsKey]: strings,
}});
const show = (page = place) => wrapper = mount(PlaceThumb, {props: {page}, global: global()});
const paths = () => wrapper.findAll("path").map(p => p.attributes("d")).filter(d => d);
const marker = () => wrapper.get(".kg-thumb-mark");

beforeEach(() => {
    android = {kgBaseMap: vi.fn(async () => baseMap), kgRows: vi.fn(async () => [])};
    vi.spyOn(console, "error");
    vi.spyOn(console, "warn");
});
afterEach(() => {
    wrapper?.unmount();
    wrapper = undefined;
    expect(console.error).not.toHaveBeenCalled();
    vi.restoreAllMocks();
});

describe("the still map of a place", () => {
    it("links to the map of the place, with its name for a screen reader", () => {
        show();
        const link = wrapper.get("a");
        expect(link.attributes("href")).toBe(kgLink("map/entity/place:holm"));
        expect(link.attributes("aria-label")).toBe("Show on map: Holm");
        expect(wrapper.get("svg").attributes("aria-hidden")).toBe("true");
    });

    it.each([
        ["another type of entity", {...place, entityType: "person"}],
        ["a page without a map view", {...place, views: place.views.filter(view => view.kind !== "map")}],
        ["a place without positions", {...place, sections: place.sections.filter(s => s.id !== "locations")}],
        ["a position that is not a number", withBest({lat: "x", lon: "20", score: "800"})],
        ["an empty position", withBest({lat: "", lon: "", score: "800"})],
        ["a position off the map", withBest({lat: "89", lon: "20", score: "800"})],
    ])("is not there for %s", (_, page) => {
        show(page);
        expect(wrapper.find("a").exists()).toBe(false);
        expect(android.kgBaseMap).not.toHaveBeenCalled();
    });

    it.each([
        ["a likely position", withBest(position), false],
        ["a score of 500", withBest({...position, score: "500"}), false],
        ["a score below 500", withBest({...position, score: "499"}), true],
        ["no score", withBest({lat: "10.5", lon: "20.25"}), true],
        ["an uncertain position", withBest(position, "uncertain"), true],
    ])("has the marker of %s, hollow when doubtful", (_, page, hollow) => {
        show(page);
        expect(marker().classes("kg-hollow")).toBe(hollow);
    });

    it("has the marker alone until the base map is there", async () => {
        let arrive;
        android.kgBaseMap = vi.fn(() => new Promise(resolve => arrive = resolve));
        show();
        expect(marker().exists()).toBe(true);
        expect(paths()).toEqual([]);
        const size = wrapper.get("svg").attributes("viewBox");
        arrive(baseMap);
        await flushPromises();
        expect(paths()).toHaveLength(3);
        expect(wrapper.get("svg").attributes("viewBox")).toBe(size);
    });

    it.each([
        ["there is no base map", async () => null],
        ["the base map cannot be read", async () => { throw new Error("no"); }],
    ])("has the marker alone when %s", async (_, kgBaseMap) => {
        android.kgBaseMap = vi.fn(kgBaseMap);
        show();
        await flushPromises();
        expect(marker().exists()).toBe(true);
        expect(paths()).toEqual([]);
    });

    it("ignores an answer that comes after it is gone", async () => {
        let fail;
        android.kgBaseMap = vi.fn(() => new Promise((_, reject) => fail = reject));
        show();
        wrapper.unmount();
        wrapper = undefined;
        fail(new Error("late"));
        await flushPromises();
        expect(console.warn).not.toHaveBeenCalled();
    });

    it("ignores the answer for a page that it no longer shows", async () => {
        const answers = [];
        android.kgBaseMap = vi.fn(() => new Promise(resolve => answers.push(resolve)));
        show();
        await wrapper.setProps({page: {...withBest({lat: "-40", lon: "-40", score: "800"}), key: "place:other"}});
        answers[0](baseMap);
        await flushPromises();
        expect(paths()).toEqual([]);
        answers[1](baseMap);
        await flushPromises();
        // The base map has nothing there.
        expect(paths()).toEqual([]);
    });

    it("has no address of the net in it", async () => {
        show();
        await flushPromises();
        for (const element of [wrapper.element, ...wrapper.element.querySelectorAll("*")]) {
            for (const {value} of element.attributes) expect(value).not.toContain("http");
        }
    });

    it("is below the view links of the page, and not in the short form", () => {
        const page = compact => wrapper = mount(EntityPage, {props: {page: place, compact}, global: global()});
        page(false);
        expect(wrapper.get(".kg-views").element.nextElementSibling.matches(".kg-thumb")).toBe(true);
        expect(wrapper.get(".kg-views").text()).toContain(strings.kgShowOnMap);
        wrapper.unmount();
        page(true);
        expect(wrapper.find(".kg-thumb").exists()).toBe(false);
    });
});
