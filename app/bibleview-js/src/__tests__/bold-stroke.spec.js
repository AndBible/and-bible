/*
 * Copyright (c) 2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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

import {afterEach, describe, expect, it, vi} from "vitest";
import {effectScope, nextTick, reactive} from "vue";
import {BOLD_STROKE, boldStrokeFor, useBoldStroke} from "@/composables/bold-stroke";

/** A canvas that draws `ink[family][weight]` black pixels for a text; an unknown family falls back to `sans-serif`. */
function fakeCanvas(ink) {
    const newContext = () => {
        let pixels = 0;
        const context = {
            _font: "10px sans-serif",
            get font() { return this._font; },
            set font(value) { if (!value.includes(",,")) this._font = value; },
            clearRect: () => { pixels = 0; },
            fillText: () => {
                const [, weight, family] = context.font.match(/^(\d+) \S+ (.*)$/);
                pixels = (ink[family] ?? ink["sans-serif"])[weight];
            },
            getImageData: () => ({data: Uint8ClampedArray.from({length: 4000}, (_, i) => i % 4 === 3 && i < pixels * 4 ? 255 : 0)}),
        };
        return context;
    };
    vi.spyOn(HTMLCanvasElement.prototype, "getContext").mockImplementation(newContext);
}

// Shares of what Android 16 / WebView 133 draws.
const ANDROID = {
    "sans-serif": {400: 486, 700: 711},
    "sans-serif-medium": {400: 610, 700: 610},
    "sans-serif-black": {400: 811, 700: 811},
    "cursive": {400: 249, 700: 325},
};

describe("bold stroke", () => {
    let scope;
    afterEach(() => {
        scope?.stop();
        scope = undefined;
        delete document.fonts;
        vi.restoreAllMocks();
    });

    it("is needed only by families whose bold looks like their normal text", () => {
        fakeCanvas(ANDROID);
        expect(boldStrokeFor("sans-serif-medium")).toBe(BOLD_STROKE);
        expect(boldStrokeFor("sans-serif-black")).toBe(BOLD_STROKE);
        expect(boldStrokeFor("sans-serif")).toBe("0");
        expect(boldStrokeFor("cursive")).toBe("0");
    });

    it("is needed when bold is only a trace heavier", () => {
        fakeCanvas({"sans-serif": {400: 600, 700: 640}});
        expect(boldStrokeFor("sans-serif")).toBe(BOLD_STROKE);
    });

    it("is left out when nothing can be measured", () => {
        vi.spyOn(HTMLCanvasElement.prototype, "getContext").mockImplementation(() => null);
        expect(boldStrokeFor("sans-serif-medium")).toBe("0");
        fakeCanvas({"sans-serif": {400: 0, 700: 0}});
        expect(boldStrokeFor("sans-serif-medium")).toBe("0");
    });

    it("is left out for a font value that the canvas rejects", () => {
        fakeCanvas(ANDROID);
        expect(boldStrokeFor("sans-serif-medium,,serif")).toBe("0");
    });

    it("follows the font of the window", async () => {
        fakeCanvas(ANDROID);
        const config = reactive({fontFamily: "sans-serif"});
        scope = effectScope();
        const stroke = scope.run(() => useBoldStroke(config));
        expect(stroke.value).toBe("0");
        config.fontFamily = "sans-serif-medium";
        await nextTick();
        expect(stroke.value).toBe(BOLD_STROKE);
    });

    it("measures again when an add-on font has loaded", () => {
        document.fonts = new EventTarget();
        const ink = {...ANDROID};
        fakeCanvas(ink);
        scope = effectScope();
        const stroke = scope.run(() => useBoldStroke(reactive({fontFamily: "Study Font"})));
        expect(stroke.value).toBe("0");
        ink["Study Font"] = {400: 500, 700: 500};
        document.fonts.dispatchEvent(new Event("loadingdone"));
        expect(stroke.value).toBe(BOLD_STROKE);
    });
});
