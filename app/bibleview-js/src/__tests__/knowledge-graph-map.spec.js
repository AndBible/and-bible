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

// The map page of the knowledge graph, with the real Leaflet.

import {afterEach, beforeEach, describe, expect, it, vi} from "vitest";
import {flushPromises, mount} from "@vue/test-utils";
import {ref as vueRef} from "vue";
import strings from "@/lang/default.yaml";
import KnowledgeGraphDocument from "@/components/documents/KnowledgeGraphDocument.vue";
import {androidKey, appSettingsKey, calculatedConfigKey, configKey, stringsKey} from "@/types/constants";
import {kgLink} from "@/utils/knowledge-graph";
import placeMap from "./data/knowledge-graph/map.json";
import journeyMap from "./data/knowledge-graph/map-of-journey.json";
import versesMap from "./data/knowledge-graph/map-of-verses.json";

const LOADER = "@/components/knowledge-graph/kg-leaflet";

// jsdom has no SVG geometry, and Leaflet would then try to draw on a canvas.
SVGElement.prototype.createSVGRect ??= () => ({});

const text = element => element.text().replace(/\s+/g, " ").trim();

const ref = (name, type = "place") => ({key: `${type}:${name}`, type, name, summary: null});
const marker = (name, lat, lon, values = {}) => ({
    ref: ref(name), lat, lon, score: 900, label: null, hollow: false, certainty: "stated", candidates: [], ...values,
});
const stop = (name, uncertain = false) => ({place: `place:${name}`, role: null, uncertain});
const leg = (name, stops, certainty = "stated") => ({event: name ? ref(name, "event") : null, certainty, stops});
const route = (name, legs, certainty = "stated") => ({event: ref(name, "event"), certainty, legs});
const map = values => ({
    type: "map", scope: ref("Alef", "person"), verses: null, title: "Alef", markers: [], routes: [], notLocated: [],
    sources: [], ...values,
});
const ABC = [marker("a", 10, 20), marker("b", 11, 21), marker("c", 12, 22)];
const twoLegs = (values = {}, second = {}) => map({
    markers: ABC,
    routes: [route("trip", [leg("out", [stop("a"), stop("b")]), {...leg("back", [stop("b"), stop("c")]), ...second}])],
    ...values,
});

const feature = (layer, type, coordinates) => ({type: "Feature", properties: {layer}, geometry: {type, coordinates}});
const square = [[[19, 9], [23, 9], [23, 13], [19, 13], [19, 9]]];
const BASE_MAP = {type: "FeatureCollection", features: [
    feature("land", "Polygon", square),
    {type: "Feature", properties: {layer: "land"}, geometry: null},
    feature("river", "LineString", [[19, 10], [22, 11]]),
    feature("road", "LineString", [[19, 10], [22, 11]]),
    feature("lake", "Polygon", [[["x", 9], [23, null], [23, 13]]]),
    null,
    {type: "Feature"},
    feature("lake", "MultiPolygon", [square]),
]};

let android, wrapper, appSettings, resizes, size;

beforeEach(() => {
    android = {kgBaseMap: vi.fn(async () => BASE_MAP), kgRows: vi.fn(async () => [])};
    appSettings = {disableAnimations: false, einkMode: false};
    size = {width: 400, height: 400};
    resizes = [];
    vi.stubGlobal("ResizeObserver", class {
        constructor(callback) { resizes.push(callback); }
        observe() {}
        disconnect() {}
    });
    vi.spyOn(HTMLElement.prototype, "clientWidth", "get").mockImplementation(() => size.width);
    vi.spyOn(HTMLElement.prototype, "clientHeight", "get").mockImplementation(() => size.height);
    vi.spyOn(window, "scrollBy").mockImplementation(() => {});
    vi.spyOn(console, "error");
});

afterEach(() => {
    wrapper?.unmount();
    wrapper = undefined;
    document.body.innerHTML = "";
    expect(console.error).not.toHaveBeenCalled();
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
    vi.doUnmock(LOADER);
});

async function settle() {
    await vi.dynamicImportSettled();
    await flushPromises();
    await vi.dynamicImportSettled();
    await flushPromises();
}

function mountPage(page) {
    wrapper = mount(KnowledgeGraphDocument, {
        props: {document: {type: "knowledge-graph", key: "map/x", page}},
        attachTo: document.body,
        global: {provide: {
            [androidKey]: android, [appSettingsKey]: appSettings, [configKey]: {},
            [calculatedConfigKey]: vueRef({pageHeight: 800, topOffset: 50}), [stringsKey]: strings,
        }},
    });
    return wrapper;
}

async function show(page) {
    mountPage(page);
    await settle();
    return wrapper;
}

const all = selector => wrapper.findAll(selector);
const markers = () => all(".kg-map-place");
const markerOf = name => wrapper.get(`.kg-map-place[data-key="place:${name}"]`);
const shownNames = () => markers().map(text).sort();
const lines = () => all("path.kg-route");
const dashed = () => all("path.kg-route-doubtful");
const panel = () => wrapper.get(".kg-map-panel");
const journey = () => wrapper.get(".kg-map-journey");
const legs = () => all(".kg-map-leg");
const legend = () => all(".kg-map-legend li").map(text);
const button = (within, name) => within.findAll("button").find(b => text(b) === name || b.attributes("aria-label") === name);
const click = async element => {
    await element.trigger("click");
    await settle();
};

const links = () => all("ul.kg-list a").map(a => [a.text(), a.attributes("href")]);
const back = () => [wrapper.get(".kg-open-page").text(), wrapper.get(".kg-open-page").attributes("href")];

describe("the page", () => {
    it("has the title, a way back, the places and those without a position", async () => {
        await show(map({scope: ref("x"), title: "Title of the map", markers: [ABC[0]], notLocated: [ref("b")]}));
        expect([text(wrapper.get(".kg-kind")), wrapper.get("h2").text()]).toEqual(["Map", "Title of the map"]);
        expect(back()).toEqual(["Open page", kgLink("entity/place:x")]);
        expect(all("h3").map(text)).toEqual(["Places", "Not located"]);
        expect(links()).toEqual([["a", kgLink("entity/place:a")], ["b", kgLink("entity/place:b")]]);
        expect(text(wrapper)).not.toContain(strings.kgMapEmpty);
    });

    it("leads back to the verses", async () => {
        await show(versesMap);
        expect(back()).toEqual(["Open page", kgLink("verse/1002001-1002012")]);
    });

    it("has nothing but the title when there are no places at all", async () => {
        await show(map());
        expect(text(wrapper)).toContain("No place here has a known position.");
        expect(wrapper.find("h3").exists()).toBe(false);
    });
});

describe("the drawing", () => {
    it("has one mark for each marker, hollow as the marker says", async () => {
        await show(map({markers: [ABC[0], marker("b", 11, 21, {hollow: true, score: 100})]}));
        expect(markers()).toHaveLength(2);
        expect(markerOf("a").classes()).not.toContain("kg-hollow");
        expect(markerOf("b").classes()).toContain("kg-hollow");
        expect(text(markerOf("b"))).toBe("b");
        // A hollow marker alone breaks no line.
        expect(dashed()).toHaveLength(0);
        expect(legend()).toEqual([strings.kgMapLegendHollow]);
    });

    it("is described to a screen reader, and the marks are left to the list", async () => {
        await show(placeMap);
        const box = wrapper.get(".leaflet-container");
        expect(box.attributes()).toMatchObject({
            role: "group", "aria-label": "Map: Holm", tabindex: "0", dir: "ltr",
        });
        // The buttons too: a double press on one of them is not for the app.
        for (const control of all(".leaflet-container, .kg-map-controls button")) {
            expect(control.element.closest("[data-own-gestures]")).toBe(wrapper.get(".kg-map").element);
        }
        expect(wrapper.get(".leaflet-marker-pane").attributes("aria-hidden")).toBe("true");
        expect(all(".leaflet-marker-icon[tabindex]")).toHaveLength(0);
        expect(all(".leaflet-control-attribution, .leaflet-control-zoom")).toHaveLength(0);
    });

    it("draws the base map by layers in the order of the file, below the lines", async () => {
        await show(journeyMap);
        const paths = all(".leaflet-kgBase-pane path");
        expect(paths.map(p => p.classes().find(c => c.startsWith("kg-")))).toEqual(["kg-land", "kg-river", "kg-lake"]);
        expect(paths.some(p => p.classes("leaflet-interactive"))).toBe(false);
    });

    it.each([
        ["there is none", async () => null],
        ["it cannot be read", async () => { throw new Error("no"); }],
    ])("works without a base map when %s", async (_, kgBaseMap) => {
        android.kgBaseMap = vi.fn(kgBaseMap);
        vi.spyOn(console, "warn").mockImplementation(() => {});
        await show(journeyMap);
        expect(markers()).toHaveLength(2);
        expect(all(".leaflet-kgBase-pane path")).toHaveLength(0);
    });

    it("draws a base map that comes late, and ignores one that comes after the page is gone", async () => {
        let arrive;
        android.kgBaseMap = vi.fn(() => new Promise(resolve => arrive = resolve));
        await show(journeyMap);
        expect(markers()).toHaveLength(2);
        arrive(BASE_MAP);
        await settle();
        expect(all(".leaflet-kgBase-pane path")).toHaveLength(3);
        wrapper.unmount();

        await show(journeyMap);
        wrapper.unmount();
        wrapper = undefined;
        arrive(BASE_MAP);
        await settle();
    });

    it("draws lines with arrows, broken where a stop without a position was skipped", async () => {
        await show(journeyMap);
        expect(lines()).toHaveLength(2);
        expect(dashed()).toHaveLength(1);
        expect(all(".kg-map-arrow")).toHaveLength(2);
        expect(legend()).toEqual([strings.kgMapLegendSkipped]);
    });

    it("hides the arrow of a line that is too short to carry it", async () => {
        await show(map({
            markers: [marker("a", 10, 20), marker("b", 10.001, 20.001), marker("c", 20, 30)],
            routes: [route("trip", [leg(null, [stop("a"), stop("b"), stop("c")])])],
        }));
        expect(all(".kg-map-arrow").map(a => a.element.style.display)).toEqual(["none", ""]);
    });

    it("has numbers before the names when one journey is shown", async () => {
        await show(map({
            markers: ABC,
            routes: [route("trip", [leg(null, [stop("a"), stop("b"), stop("a")])])],
        }));
        expect(shownNames()).toEqual(["1, 3 a", "2 b", "c"]);
    });

    it("has no numbers with two journeys, and those of the whole journey for one leg", async () => {
        await show(map({
            markers: ABC,
            routes: [
                route("trip", [leg("out", [stop("a"), stop("b")]), leg("back", [stop("b"), stop("c")])]),
                route("other", [leg(null, [stop("c"), stop("a")])]),
            ],
        }));
        expect(shownNames()).toEqual(["a", "b", "c"]);
        await click(button(legs()[1], strings.kgMapOnlyPart));
        expect(shownNames()).toEqual(["2 b", "3 c"]);
    });

    it("passes on that nothing is to move", async () => {
        const L = (await import("leaflet")).default;
        const create = vi.spyOn(L, "map");
        appSettings = {disableAnimations: true, einkMode: false};
        await show(placeMap);
        wrapper.unmount();
        appSettings = {disableAnimations: false, einkMode: true};
        await show(placeMap);
        const still = {zoomAnimation: false, fadeAnimation: false, markerZoomAnimation: false, inertia: false};
        expect(create.mock.calls.map(([, options]) => options)).toEqual([
            expect.objectContaining(still), expect.objectContaining(still),
        ]);
        expect(create.mock.calls[0][1]).toMatchObject({
            attributionControl: false, zoomControl: false, keyboard: false, scrollWheelZoom: false, boxZoom: false, minZoom: 3,
            maxZoom: 11,
        });
    });

    // Leaflet ends a zoom animation with a timer, which `remove` leaves running.
    it("can be left while it zooms", async () => {
        const L = (await import("leaflet")).default;
        const create = vi.spyOn(L, "map");
        await show(placeMap);
        const instance = create.mock.results[0].value;
        Object.assign(instance, {_animatingZoom: true, _animateToCenter: instance.getCenter(), _animateToZoom: 6});
        wrapper.unmount();
        wrapper = undefined;
        expect(() => instance._onZoomTransitionEnd()).not.toThrow();
    });

    it("can be left during a pinch", async () => {
        const errors = vi.fn(event => event.preventDefault());
        window.addEventListener("error", errors);
        await show(placeMap);
        const box = wrapper.get(".leaflet-container").element;
        const touch = (target, type, ...xs) => {
            const event = new Event(type, {bubbles: true, cancelable: true});
            const touches = xs.map(x => ({clientX: x, clientY: 100, target: box}));
            Object.defineProperties(event, {touches: {value: touches}, changedTouches: {value: touches}});
            target.dispatchEvent(event);
        };
        const frame = () => new Promise(resolve => setTimeout(resolve, 60));
        touch(box, "touchstart", 100, 200);
        touch(document, "touchmove", 80, 220);
        wrapper.unmount();
        wrapper = undefined;
        await frame();
        touch(document, "touchmove", 60, 240);
        touch(document, "touchend");
        await frame();
        expect(errors).not.toHaveBeenCalled();
        window.removeEventListener("error", errors);
    });

    it("keeps room for the buttons on their side", async () => {
        const L = (await import("leaflet")).default;
        const fit = vi.spyOn(L.Map.prototype, "fitBounds");
        await show(placeMap);
        expect(fit.mock.lastCall[1]).toMatchObject({paddingTopLeft: [12, 12], paddingBottomRight: [56, 12]});
        wrapper.unmount();
        appSettings = {rightToLeft: true};
        await show(placeMap);
        expect(fit.mock.lastCall[1]).toMatchObject({paddingTopLeft: [56, 12], paddingBottomRight: [56, 12]});
    });

    it("has buttons that stop at the limits and keep the focus", async () => {
        await show(placeMap);
        const zoomIn = button(wrapper, strings.kgMapZoomIn);
        expect(zoomIn.attributes("aria-disabled")).toBe("false");
        for (let i = 0; i < 10; i++) await click(zoomIn);
        expect(zoomIn.attributes("aria-disabled")).toBe("true");
        expect(zoomIn.attributes("disabled")).toBeUndefined();
        for (let i = 0; i < 10; i++) await click(button(wrapper, strings.kgMapZoomOut));
        expect(button(wrapper, strings.kgMapZoomOut).attributes("aria-disabled")).toBe("true");
        await click(button(wrapper, strings.kgMapShowAll));
        expect(button(wrapper, strings.kgMapZoomOut).attributes("aria-disabled")).toBe("false");
    });

    it("keeps its keys from the page", async () => {
        await show(placeMap);
        const heard = vi.fn();
        document.addEventListener("keydown", heard);
        const box = wrapper.get(".leaflet-container").element;
        const press = (key, target = box) => {
            const event = new KeyboardEvent("keydown", {key, bubbles: true, cancelable: true});
            target.dispatchEvent(event);
            return event.defaultPrevented;
        };
        for (const key of ["ArrowUp", "ArrowDown", "ArrowLeft", "ArrowRight", "+", "-"]) expect(press(key)).toBe(true);
        expect(heard).not.toHaveBeenCalled();
        expect(press("Tab")).toBe(false);
        expect(press("ArrowUp", document.body)).toBe(false);
        expect(heard).toHaveBeenCalledTimes(2);
        document.removeEventListener("keydown", heard);
    });

    it("zooms with the wheel only with Ctrl", async () => {
        await show(placeMap);
        const box = wrapper.get(".leaflet-container").element;
        const wheel = ctrlKey => {
            const event = new WheelEvent("wheel", {deltaY: -100, ctrlKey, bubbles: true, cancelable: true});
            box.dispatchEvent(event);
            return event.defaultPrevented;
        };
        expect(wheel(false)).toBe(false);
        expect(wheel(true)).toBe(true);
    });

    it("is not there without a place with a position", async () => {
        const loader = vi.fn(importOriginal => importOriginal());
        vi.resetModules();
        vi.doMock(LOADER, loader);
        await show(map({markers: [marker("a", 89, 20)], notLocated: [ref("b")]}));
        expect(loader).not.toHaveBeenCalled();
        expect(wrapper.find(".leaflet-container").exists()).toBe(false);
        expect(text(wrapper)).toContain(strings.kgMapEmpty);
        expect(text(wrapper.get(".kg-map-places"))).toContain(`a ${strings.kgMapNoPosition}`);
        expect(all("h3").map(text)).toEqual(["Places", "Not located"]);
        expect(all("ul.kg-list").at(-1).text()).toBe("b");
    });

    it("says so when the library cannot be loaded, and the lists work", async () => {
        vi.resetModules();
        vi.doMock(LOADER, () => { throw new Error("no"); });
        vi.spyOn(console, "warn").mockImplementation(() => {});
        await show(journeyMap);
        expect(text(wrapper)).toContain(strings.kgLoadFailed);
        expect(wrapper.find(".leaflet-container").exists()).toBe(false);
        expect(all("button").filter(b => /Show only|on the map/.test(text(b) + b.attributes("aria-label")))).toEqual([]);
        expect(wrapper.find(".kg-map-panel").exists()).toBe(false);
        expect(wrapper.find(".kg-map-legend").exists()).toBe(false);
        expect(all(".kg-map-places > ul > li")).toHaveLength(2);
        // There is no panel that could say where else the place may have been.
        expect(text(wrapper.get(".kg-map-places"))).toContain("South mound");
        expect(all(".kg-map-leg")).toHaveLength(2);
    });

    it("ignores a library that arrives after the page is gone", async () => {
        let arrive;
        vi.resetModules();
        vi.doMock(LOADER, async importOriginal => {
            await new Promise(resolve => arrive = resolve);
            return importOriginal();
        });
        mountPage(journeyMap);
        await vi.waitFor(() => expect(arrive).toBeDefined());
        wrapper.unmount();
        wrapper = undefined;
        arrive();
        await settle();
        expect(android.kgBaseMap).not.toHaveBeenCalled();
    });
});

describe("the names", () => {
    // jsdom lays nothing out: where each mark is in the map, and how wide its name is, is told here.
    const POSITIONS = {"10/20": "a", "11/21": "b", "12/22": "c", "13/23": "d", "10/20.5": "other"};
    let at, L;
    // The one that the page gets: other tests reset the modules.
    beforeEach(async () => { L = (await import("leaflet")).default; });
    function layOut(positions) {
        at = positions;
        vi.spyOn(L.Map.prototype, "latLngToContainerPoint").mockImplementation(({lat, lng}) => {
            const [x, y] = at[POSITIONS[`${lat}/${lng}`]];
            return L.point(x, y);
        });
        const layout = function () {
            const {classList} = this;
            if (classList.contains("kg-map-mark")) return [14, 14, 8];
            if (!classList.contains("kg-map-name")) return classList.contains("kg-map-controls") ? [0, 0, 0] : [30, 30, 0];
            const item = this.closest(".kg-map-place, .kg-map-candidate");
            const name = item.classList.contains("kg-map-candidate") ? item.textContent : item.getAttribute("data-key").slice(6);
            const wide = at[name][2] ?? 70;
            // The name begins 28 from the left of the element, or ends 28 from its right.
            return [wide, 20, classList.contains("kg-name-left") ? 2 - wide : 28];
        };
        ["offsetWidth", "offsetHeight", "offsetLeft"].forEach((property, i) =>
            vi.spyOn(HTMLElement.prototype, property, "get").mockImplementation(function () { return layout.call(this)[i]; }));
        // During a zoom the marks are drawn elsewhere: that must not count.
        vi.spyOn(HTMLElement.prototype, "getBoundingClientRect").mockReturnValue(
            {left: -5000, top: -5000, right: -4900, bottom: -4900, width: 100, height: 100});
    }
    const nameOf = key => markerOf(key).get(".kg-map-name").element;
    const where = key => nameOf(key).style.visibility === "hidden" ? "hidden"
        : nameOf(key).classList.contains("kg-name-left") ? "left" : "right";

    it("stand on the left when there is no room on the right, and are hidden when there is none on either side", async () => {
        layOut({a: [100, 100], b: [360, 100], c: [360, 200, 390]});
        await show(map({markers: ABC}));
        expect(["a", "b", "c"].map(where)).toEqual(["right", "left", "hidden"]);
    });

    it("of the chosen place stays, on the right unless it leaves the map there", async () => {
        // The marks of b and c are in the way of a's name on both sides; d's name is wider than the map.
        layOut({a: [100, 100], b: [150, 100], c: [40, 100], d: [360, 200, 390]});
        await show(map({markers: [...ABC, marker("d", 13, 23)]}));
        expect(where("a")).toBe("hidden");
        await click(markerOf("a"));
        expect(where("a")).toBe("right");
        await click(markerOf("d"));
        expect(where("d")).toBe("left");
    });

    it("are placed again when the map has moved", async () => {
        appSettings = {disableAnimations: true};
        layOut({a: [100, 100]});
        await show(map({markers: [ABC[0]]}));
        expect(where("a")).toBe("right");
        at.a = [360, 100];
        await wrapper.get(".leaflet-container").trigger("keydown", {key: "ArrowLeft"});
        await settle();
        expect(where("a")).toBe("left");
    });

    it("of other proposed positions come before those of other places", async () => {
        const candidates = [{lat: 10, lon: 20.5, score: 100, label: "other"}];
        // b is where the other position is, and its name would meet that one's on either side.
        layOut({a: [100, 100], b: [200, 200], other: [200, 200]});
        await show(map({markers: [marker("a", 10, 20, {candidates}), ABC[1]]}));
        expect(where("b")).toBe("right");
        await click(markerOf("a"));
        await click(button(panel(), "Other proposed positions: 1"));
        const other = wrapper.get(".kg-map-candidate .kg-map-name").element;
        expect(other.style.visibility).toBe("");
        expect(where("b")).not.toBe("right");
    });
});

describe("the panel", () => {
    it("is empty until a place is pressed, and again after the sea or Escape", async () => {
        await show(placeMap);
        expect(panel().attributes("aria-live")).toBe("polite");
        expect(text(panel())).toBe(strings.kgMapHint);

        await click(markerOf("holm"));
        expect(panel().get("a").attributes("href")).toBe(kgLink("entity/place:holm"));
        expect(panel().get("a").text()).toBe("Holm");
        expect(text(panel())).toContain("Village by the reeds; two mounds claim to be it.");
        expect(text(panel())).toContain("North mound");
        expect(markerOf("holm").classes()).toContain("kg-selected");

        await click(wrapper.get(".leaflet-container"));
        expect(text(panel())).toBe(strings.kgMapHint);
        expect(markerOf("holm").classes()).not.toContain("kg-selected");

        await click(markerOf("holm"));
        await wrapper.get(".leaflet-container").trigger("keydown", {key: "Escape"});
        expect(text(panel())).toBe(strings.kgMapHint);

        await click(markerOf("holm"));
        await click(button(panel(), strings.kgMapClose));
        expect(text(panel())).toBe(strings.kgMapHint);
    });

    it("shows the other proposed positions on demand, on the map and as text", async () => {
        await show(placeMap);
        await click(markerOf("holm"));
        const toggle = button(panel(), "Other proposed positions: 1");
        expect(toggle.attributes("aria-expanded")).toBe("false");
        expect(all(".kg-map-candidate")).toHaveLength(0);

        await click(toggle);
        expect(toggle.attributes("aria-expanded")).toBe("true");
        expect(all(".kg-map-candidate").map(text)).toEqual(["South mound"]);
        expect(text(panel())).toContain("South mound confidence 30 %");

        await click(toggle);
        expect(all(".kg-map-candidate")).toHaveLength(0);
    });

    it("stays when the mark of another position is pressed", async () => {
        await show(placeMap);
        await click(markerOf("holm"));
        await click(button(panel(), "Other proposed positions: 1"));
        await click(wrapper.get(".kg-map-candidate"));
        expect(panel().get("a").text()).toBe("Holm");
        expect(all(".kg-map-candidate")).toHaveLength(1);
    });

    it("takes the focus when the button that had it goes", async () => {
        await show(map({markers: [marker("a", 10, 20), marker("b", 10, 20)]}));
        const press = async b => {
            b.element.focus();
            await click(b);
        };
        await click(markerOf("a"));
        await press(button(panel(), "b"));
        expect(document.activeElement).toBe(panel().element);
        await press(button(panel(), strings.kgMapClose));
        expect(document.activeElement).toBe(panel().element);
        expect(panel().attributes("tabindex")).toBe("-1");

        // Not when the focus was elsewhere.
        await click(markerOf("a"));
        await click(button(panel(), "b"));
        panel().element.blur();
        await click(button(panel(), strings.kgMapClose));
        expect(document.activeElement).toBe(document.body);
    });

    it("names a position that has no label", async () => {
        const candidates = [{lat: 10, lon: 20.5, score: 100, label: null}];
        await show(map({markers: [marker("a", 10, 20, {candidates})]}));
        await click(markerOf("a"));
        await click(button(panel(), "Other proposed positions: 1"));
        expect(all(".kg-map-candidate").map(text)).toEqual([strings.kgMapOtherPosition]);
        // The place itself lies above the others: a press that hits it again leaves them.
        await click(markerOf("a"));
        expect(all(".kg-map-candidate")).toHaveLength(1);
    });

    it("offers each of the places that one press can mean", async () => {
        await show(map({markers: [marker("a", 10, 20), marker("b", 10, 20), marker("c", 15, 25)]}));
        await click(markerOf("b"));
        expect(text(panel())).toContain(strings.kgMapSeveral);
        await click(button(panel(), "a"));
        expect(panel().get("a").attributes("href")).toBe(kgLink("entity/place:a"));
        await click(markerOf("a"));
        await click(button(panel(), "b"));
        expect(panel().get("a").attributes("href")).toBe(kgLink("entity/place:b"));
    });

    it("is reached from the list too, which also brings the map into sight", async () => {
        await show(journeyMap);
        vi.spyOn(wrapper.get(".kg-map").element, "getBoundingClientRect").mockReturnValue({top: -900, bottom: -500, height: 400});
        await click(button(wrapper.get(".kg-map-places"), "Show Holm on the map"));
        expect(markerOf("holm").classes()).toContain("kg-selected");
        expect(window.scrollBy).toHaveBeenCalledWith(0, -950);
    });

    it.each([
        ["an uncertain position of the place that the map is of", "place:a", 900, "uncertain", "kgMapDoubtPosition"],
        ["a low score", "person:x", 499, "stated", "kgMapDoubtPosition"],
        ["an uncertainty that can be either", "person:x", 900, "uncertain", "kgMapDoubtPlace"],
    ])("says the doubt of %s in words", async (_, scope, score, certainty, word) => {
        await show(map({
            scope: {...ref("x", "person"), key: scope},
            markers: [marker("a", 10, 20, {score, certainty, hollow: true})],
        }));
        expect(wrapper.get(".kg-map-places .kg-uncertain").text()).toBe(strings[word]);
        await click(markerOf("a"));
        expect(panel().get(".kg-uncertain").text()).toBe(strings[word]);
    });
});

describe("the journeys", () => {
    it("have buttons that a screen reader tells apart, and a drawing that it leaves out", async () => {
        await show(journeyMap);
        const labels = all(".kg-map-leg button[aria-pressed]").map(b => b.attributes("aria-label"));
        expect(labels).toEqual(["Show only this part: The long walk", "Show only this part: The homeward walk"]);
        expect(all(".kg-map-canvas svg, .kg-map-canvas .kg-map-place").filter(e => !e.element.closest("[aria-hidden=true]"))).toEqual([]);
    });

    it("list their legs and stops as text", async () => {
        await show(journeyMap);
        expect(journey().get("h3 a").text()).toBe("The wandering");
        expect(legs().map(l => l.get("a").text())).toEqual(["The long walk", "The homeward walk"]);
        // The stops of a long journey are folded, but not where the reader has to see why the line is broken.
        expect(legs().map(l => l.find(".kg-map-stops").exists())).toEqual([true, false]);
        await click(legs()[1].get(".kg-fold"));
        expect(legs().map(l => text(l.get(".kg-map-stops")))).toEqual([
            `1 Black Tarn → 2 Reed Ford ${strings.kgMapNoPosition} → 3 Holm`, "3 Holm → 4 Black Tarn",
        ]);
        expect(legs()[0].findAll(".kg-map-stops a").map(a => a.attributes("href")))
            .toEqual(["tarn", "ford", "holm"].map(p => kgLink(`entity/place:${p}`)));
    });

    it("show the stops of a journey in one part at once", async () => {
        await show(map({markers: ABC, routes: [route("trip", [leg(null, [stop("a"), stop("b")])])]}));
        expect(text(journey().get(".kg-map-stops"))).toBe("1 a → 2 b");
        expect(legs()).toHaveLength(0);
    });

    it("start a leg with an uncertain stop unfolded, and let it be folded", async () => {
        await show(twoLegs({}, {stops: [stop("b"), stop("c", true)]}));
        expect(legs().map(l => l.find(".kg-map-stops").exists())).toEqual([false, true]);
        await click(legs()[1].get(".kg-fold"));
        expect(legs()[1].find(".kg-map-stops").exists()).toBe(false);
    });

    it("show only a chosen leg, and all again when it is pressed again", async () => {
        await show(journeyMap);
        expect(shownNames()).toEqual(["1, 4 Black Tarn", "3 Holm"]);
        const only = button(legs()[1], strings.kgMapOnlyPart);
        await click(only);
        expect(only.attributes("aria-pressed")).toBe("true");
        expect(lines()).toHaveLength(1);
        expect(dashed()).toHaveLength(0);
        expect(shownNames()).toEqual(["3 Holm", "4 Black Tarn"]);
        expect(legend()).toEqual([]);
        vi.spyOn(wrapper.get(".kg-map").element, "getBoundingClientRect").mockReturnValue({top: -900, bottom: -500, height: 400});
        window.scrollBy.mockClear();
        await click(only);
        expect(only.attributes("aria-pressed")).toBe("false");
        expect(lines()).toHaveLength(2);
        // Showing all again is not a reason to move the page.
        expect(window.scrollBy).not.toHaveBeenCalled();
    });

    it("keep the map as it was for a part without a located stop", async () => {
        await show(twoLegs({markers: ABC.slice(0, 2)}, {stops: [stop("x"), stop("y")]}));
        const before = shownNames();
        await click(button(legs()[1], strings.kgMapOnlyPart));
        expect(shownNames()).toEqual(before);
        expect(lines()).toHaveLength(1);
        expect(window.scrollBy).not.toHaveBeenCalled();
    });

    it("can be shown alone when there are others or other places", async () => {
        await show(map({markers: ABC, routes: [route("trip", [leg(null, [stop("a"), stop("b")])])]}));
        await click(button(journey(), strings.kgMapOnlyJourney));
        expect(shownNames()).toEqual(["1 a", "2 b"]);
        await click(button(wrapper, strings.kgMapShowAll));
        expect(shownNames()).toHaveLength(3);
    });

    it("are all fitted into the map again by its button", async () => {
        const L = (await import("leaflet")).default;
        const create = vi.spyOn(L, "map");
        appSettings = {disableAnimations: true, einkMode: false};
        await show(map({
            markers: [marker("a", 10, 20), marker("b", 10.1, 20.1), marker("c", 30, 50)],
            routes: [route("trip", [leg(null, [stop("a"), stop("b")])])],
        }));
        const far = () => create.mock.results[0].value.getBounds().contains([30, 50]);
        await click(button(journey(), strings.kgMapOnlyJourney));
        expect(far()).toBe(false);
        await click(button(wrapper, strings.kgMapShowAll));
        expect(far()).toBe(true);
    });

    it("close the panel of a place when one is chosen", async () => {
        await show(journeyMap);
        await click(markerOf("holm"));
        await click(button(legs()[0], strings.kgMapOnlyPart));
        expect(text(panel())).toBe(strings.kgMapHint);
    });

    it("have no such button when there is nothing else to leave out", async () => {
        await show(journeyMap);
        expect(button(journey(), strings.kgMapOnlyJourney)).toBeUndefined();
    });

    it("say why a whole journey may not belong, and break its lines", async () => {
        const uncertain = twoLegs({}, {certainty: "uncertain"});
        uncertain.routes[0].certainty = "uncertain";
        await show(uncertain);
        const words = "uncertain whether Alef belongs to this journey";
        expect(journey().get(".kg-map-heading .kg-uncertain").text()).toBe(words);
        expect(legs()[1].get(".kg-uncertain").text()).toBe(words);
        expect(legs()[0].find(".kg-uncertain").exists()).toBe(false);
        // The person is surely on the first part: its own certainty says so.
        expect(dashed()).toHaveLength(1);
        expect(legend()).toEqual([strings.kgMapLegendDoubt]);
    });

    it("say it of verses that may not tell of the journey", async () => {
        const page = structuredClone(versesMap);
        page.routes[0].certainty = "uncertain";
        await show(page);
        expect(journey().get(".kg-map-heading .kg-uncertain").text())
            .toBe("uncertain whether Gen 2:1-12 tells of this journey");
    });

    it("say which part and which stop are uncertain, and break those lines", async () => {
        await show(twoLegs({}, {certainty: "uncertain"}));
        expect(journey().find(".kg-map-heading .kg-uncertain").exists()).toBe(false);
        expect(legs()[1].get(".kg-uncertain").text()).toBe(strings.kgMapDoubtPart);
        expect(dashed()).toHaveLength(1);
        wrapper.unmount();

        await show(map({markers: ABC, routes: [route("trip", [leg(null, [stop("a"), stop("b", true), stop("c")])])]}));
        expect(text(journey().get(".kg-map-stops"))).toBe(`1 a → 2 b ${strings.kgMapDoubtStop} → 3 c`);
        expect(dashed()).toHaveLength(2);
        expect(legend()).toEqual([strings.kgMapLegendDoubt]);
    });

    it("say it at the journey when its only part has no line of its own", async () => {
        await show(map({markers: ABC, routes: [route("trip", [leg(null, [stop("a"), stop("b")], "uncertain")])]}));
        expect(journey().get(".kg-map-heading .kg-uncertain").text()).toBe(strings.kgMapDoubtPart);
    });
});

describe("the places", () => {
    it("with the same name are told apart by what is said of them", async () => {
        const antioch = (key, summary) => ({...marker(key, 10, 20), ref: {...ref(key), name: "Antioch", summary}});
        const other = marker("b", 11, 21);
        await show(map({markers: [antioch("x", "In Syria"), antioch("y", "In Pisidia"), {...other, ref: {...other.ref, summary: "Alone"}}]}));
        expect(all(".kg-map-places > ul > li").map(text)).toEqual(["AntiochIn Syria", "AntiochIn Pisidia", "b"]);
        expect(all(".kg-map-show").map(b => b.attributes("aria-label")))
            .toEqual(["Show Antioch on the map: In Syria", "Show Antioch on the map: In Pisidia", "Show b on the map"]);
        await click(all(".kg-map-place")[0]);
        expect(all(".kg-map-choices button").map(text)).toEqual(["AntiochIn Syria", "AntiochIn Pisidia"]);
    });

    it("are all in the list, the first thirty at first", async () => {
        const many = Array.from({length: 35}, (_, i) => marker(`p${i}`, 10 + i / 10, 20));
        await show(map({markers: many}));
        const list = () => wrapper.get(".kg-map-places");
        expect(list().findAll("li")).toHaveLength(30);
        await click(button(list(), "Show all (35)"));
        expect(list().findAll("li")).toHaveLength(35);
    });

    it("list the other positions as text when the best one cannot be shown", async () => {
        const candidates = [{lat: 10, lon: 20.5, score: 300, label: "Mound"}, {lat: 10, lon: 20, score: 5, label: null}];
        await show(map({markers: [marker("a", 89, 20, {candidates}), ABC[1]]}));
        expect(wrapper.findAll(".kg-map-places li li").map(text))
            .toEqual(["Mound confidence 30 %", `${strings.kgMapOtherPosition} confidence <1 %`]);
    });

    it("tell of other proposed positions", async () => {
        await show(placeMap);
        expect(text(wrapper.get(".kg-map-places li .kg-summary"))).toBe("Other proposed positions: 1");
    });
});

describe("what comes from the module", () => {
    const hostile = "<img src=x onerror=alert(1)>";

    it("is shown as text everywhere", async () => {
        const named = {...ref("a"), name: hostile, summary: hostile};
        const candidates = [{lat: 10, lon: 20.5, score: 100, label: hostile}];
        await show(map({
            title: hostile,
            markers: [{...marker("a", 10, 20, {label: `${hostile}!`, candidates}), ref: named}, marker("b", 11, 21)],
            routes: [{event: {...ref("t", "event"), name: hostile}, certainty: "uncertain", legs: [
                {event: {...ref("l", "event"), name: hostile}, certainty: "stated", stops: [stop("a"), stop("b")]},
            ]}],
        }));
        await click(markerOf("a"));
        await click(button(panel(), "Other proposed positions: 1"));
        expect(wrapper.find("img").exists()).toBe(false);
        expect(text(markerOf("a"))).toBe(`1 ${hostile}`);
        expect(all(".kg-map-candidate").map(text)).toEqual([hostile]);
        expect(text(panel())).toContain(hostile);
        expect(text(journey())).toContain(hostile);
        expect(text(wrapper.get(".kg-map-places"))).toContain(hostile);
    });

    it.each([["a place", placeMap], ["a journey", journeyMap], ["verses", versesMap]])(
        "puts no address of the net into the page of %s", async (_, page) => {
            await show(page);
            await click(markers()[0]);
            const values = [wrapper.element, ...wrapper.element.querySelectorAll("*")]
                .flatMap(element => [...element.attributes].map(a => a.value));
            expect(values.filter(value => /https?:\/\//.test(value))).toEqual([]);
        });
});
