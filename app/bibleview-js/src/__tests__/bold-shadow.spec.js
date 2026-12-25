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
import {flushPromises, mount} from "@vue/test-utils";
import {effectScope, nextTick, reactive} from "vue";
import {useAddonFonts} from "@/composables/addon-fonts";
import {BOLD_SHADOW, NO_SHADOW, boldShadowFor, useBoldShadow} from "@/composables/bold-shadow";
import {emit} from "@/eventbus";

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

describe("bold shadow", () => {
    let scope;
    let wrapper;
    afterEach(() => {
        scope?.stop();
        scope = undefined;
        wrapper?.unmount();
        wrapper = undefined;
        document.querySelectorAll("link[href^='/fonts/']").forEach(link => link.remove());
        delete document.fonts;
        vi.restoreAllMocks();
    });

    it("is needed only by families whose bold looks like their normal text", () => {
        fakeCanvas(ANDROID);
        expect(boldShadowFor("sans-serif-medium")).toBe(BOLD_SHADOW);
        expect(boldShadowFor("sans-serif-black")).toBe(BOLD_SHADOW);
        expect(boldShadowFor("sans-serif")).toBe(NO_SHADOW);
        expect(boldShadowFor("cursive")).toBe(NO_SHADOW);
    });

    it("is needed when bold is only a trace heavier", () => {
        fakeCanvas({"sans-serif": {400: 600, 700: 640}});
        expect(boldShadowFor("sans-serif")).toBe(BOLD_SHADOW);
    });

    it("is left out when nothing can be measured", () => {
        vi.spyOn(HTMLCanvasElement.prototype, "getContext").mockImplementation(() => null);
        expect(boldShadowFor("sans-serif-medium")).toBe(NO_SHADOW);
        fakeCanvas({"sans-serif": {400: 0, 700: 0}});
        expect(boldShadowFor("sans-serif-medium")).toBe(NO_SHADOW);
    });

    it("is left out for a font value that the canvas rejects", () => {
        fakeCanvas(ANDROID);
        expect(boldShadowFor("sans-serif-medium,,serif")).toBe(NO_SHADOW);
    });

    it("follows the font of the window", async () => {
        fakeCanvas(ANDROID);
        const config = reactive({fontFamily: "sans-serif"});
        scope = effectScope();
        const shadow = scope.run(() => useBoldShadow(config));
        expect(shadow.value).toBe(NO_SHADOW);
        config.fontFamily = "sans-serif-medium";
        await nextTick();
        expect(shadow.value).toBe(BOLD_SHADOW);
    });

    it("measures again when an add-on font has loaded", () => {
        document.fonts = new EventTarget();
        const ink = {...ANDROID};
        fakeCanvas(ink);
        scope = effectScope();
        const shadow = scope.run(() => useBoldShadow(reactive({fontFamily: "Study Font"})));
        expect(shadow.value).toBe(NO_SHADOW);
        ink["Study Font"] = {400: 500, 700: 500};
        document.fonts.dispatchEvent(new Event("loadingdone"));
        expect(shadow.value).toBe(BOLD_SHADOW);
    });

    /** A window in the font "Study Font" of an add-on, which has one weight for as long as its style sheet is there. */
    function addonFontWindow() {
        const ink = {...ANDROID, get "Study Font"() {
            return document.querySelector("link[href^='/fonts/']") ? {400: 500, 700: 500} : undefined;
        }};
        fakeCanvas(ink);
        let shadow;
        // In the order of BibleView.vue.
        wrapper = mount({setup() {
            useAddonFonts();
            shadow = useBoldShadow(reactive({fontFamily: "Study Font"}));
        }, template: "<div />"});
        return () => shadow.value;
    }

    for (const event of ["reload_addons", "set_config"]) {
        const payload = fontModuleNames => event === "set_config" ? {appSettings: {fontModuleNames}} : {fontModuleNames};

        it(`measures again when ${event} has removed an add-on font`, async () => {
            const shadow = addonFontWindow();
            emit(event, payload(["Study"]));
            await vi.waitFor(() => expect(shadow()).toBe(BOLD_SHADOW));
            emit(event, payload([]));
            await vi.waitFor(() => expect(shadow()).toBe(NO_SHADOW));
        });
    }

    it("does not measure again for a set_config that leaves the fonts as they were", async () => {
        const shadow = addonFontWindow();
        emit("set_config", {appSettings: {fontModuleNames: ["Study"]}});
        await flushPromises();
        expect(shadow()).toBe(BOLD_SHADOW);
        HTMLCanvasElement.prototype.getContext.mockClear();
        emit("set_config", {appSettings: {fontModuleNames: ["Study"]}});
        emit("set_config", {appSettings: {}});
        await flushPromises();
        expect(shadow()).toBe(BOLD_SHADOW);
        expect(HTMLCanvasElement.prototype.getContext).not.toHaveBeenCalled();
    });
});
