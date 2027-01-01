// The base map is the text of a file of an add-on module: only a GeoJSON FeatureCollection comes through. From the
// real useAndroid to the native method and back.

import {afterEach, beforeEach, describe, expect, it, vi} from "vitest";
import {ref} from "vue";
import {useAndroid} from "@/composables/android";
import {useConfig} from "@/composables/config";

describe("kgBaseMap", () => {
    let oldAndroid, android, answer;

    beforeEach(() => {
        oldAndroid = window.android;
        window.android = {kgBaseMap: (callId) => window.bibleView.response(callId, answer)};
        window.bibleView = {};
        window.bibleViewDebug = {};
        const {config} = useConfig(ref("bible"));
        android = useAndroid({bookmarks: ref([])}, config);
    });

    afterEach(() => {
        window.android = oldAndroid;
    });

    it("parses a FeatureCollection", async () => {
        const map = {type: "FeatureCollection", features: [{type: "Feature", properties: {layer: "land"}, geometry: null}]};
        answer = JSON.stringify(map);
        expect(await android.kgBaseMap()).toEqual(map);
    });

    it("logs no more than the beginning of a large map", async () => {
        const log = vi.spyOn(console, "log").mockImplementation(() => {});
        const features = Array.from({length: 1000}, () => ({type: "Feature", properties: {layer: "land"}, geometry: null}));
        answer = JSON.stringify({type: "FeatureCollection", features});
        await android.kgBaseMap();
        const lengths = log.mock.calls.reduce((all, args) => all.concat(args), [])
            .map(arg => (typeof arg === "function" ? String(arg) : JSON.stringify(arg) ?? "").length);
        log.mockRestore();
        expect(lengths.length).toBeGreaterThan(0);
        expect(Math.max(...lengths)).toBeLessThanOrEqual(300);
    });

    it.each([
        ["no map", null],
        ["text that is not JSON", "null);alert(1);//"],
        ["the JSON null", "null"],
        ["a number", "1"],
        ["another GeoJSON type", '{"type":"Feature","features":[]}'],
        ["features that are not an array", '{"type":"FeatureCollection","features":{}}'],
        ["no features", '{"type":"FeatureCollection"}'],
    ])("gives null for %s", async (_, text) => {
        answer = text;
        expect(await android.kgBaseMap()).toBeNull();
    });
});
