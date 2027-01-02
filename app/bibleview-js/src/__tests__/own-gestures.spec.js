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

// The app's double tap and page turning swipe leave an element with gestures of its own alone.

import {mount} from "@vue/test-utils";
import {afterEach, beforeEach, describe, expect, it, vi} from "vitest";
import {defineComponent, h} from "vue";
import {useOwnGestures} from "@/composables/own-gestures";

let wrapper, isOwnSwipe, under;

beforeEach(() => {
    wrapper = mount(defineComponent({
        setup() {
            ({isOwnSwipe} = useOwnGestures());
            return () => h("div", [h("div", {"data-own-gestures": ""}, [h("i")]), h("p")]);
        },
    }), {attachTo: document.body});
    under = null;
    // jsdom has no layout and no such function.
    document.elementFromPoint = vi.fn(() => under);
});
afterEach(() => {
    wrapper.unmount();
    delete document.elementFromPoint;
    vi.unstubAllGlobals();
});

/** A finger touches [selector] at ([x], [y]); [down] is how many are then on the screen. */
function touch(selector, x, y, down = 1) {
    const event = new Event("touchstart", {bubbles: true});
    Object.defineProperty(event, "touches", {value: {length: down}});
    Object.defineProperty(event, "changedTouches", {value: [{clientX: x, clientY: y}]});
    wrapper.find(selector).element.dispatchEvent(event);
}

describe("page turns from native", () => {
    it("are let through when they are no swipe, whatever was touched before", () => {
        touch("i", 300, 100);
        // Volume keys, also during a touch of the map and right after many pans of it.
        for (let i = 0; i < 5; i++) touch("i", 300, 100);
        expect(isOwnSwipe()).toBe(false);
        expect(isOwnSwipe(undefined)).toBe(false);
    });

    it("are held back for every swipe that began on such an element, and for no other", () => {
        touch("i", 300, 100);
        touch("p", 300, 500);
        touch("i", 200, 120);
        // Native rounds otherwise than the page, and its event can come after the next touch has begun.
        expect(isOwnSwipe({x: 299.6, y: 100.4})).toBe(true);
        expect(isOwnSwipe({x: 300.3, y: 500})).toBe(false);
        expect(isOwnSwipe({x: 200, y: 120})).toBe(true);
    });

    it("go by what was under the finger then, not by what is there now", () => {
        touch("p", 300, 100);
        under = wrapper.find("i").element;
        expect(isOwnSwipe({x: 300, y: 100})).toBe(false);
        // The latest touch at a point counts.
        touch("i", 300, 100);
        under = wrapper.find("p").element;
        expect(isOwnSwipe({x: 300, y: 100})).toBe(true);
        touch("p", 300, 100);
        expect(isOwnSwipe({x: 300, y: 100})).toBe(false);
    });

    it("are held back when a second finger was on such an element: a pinch", () => {
        touch("p", 300, 500);
        touch("i", 200, 120, 2);
        expect(isOwnSwipe({x: 300, y: 500})).toBe(true);
        // A second finger beside it takes nothing back.
        touch("i", 310, 100);
        touch("p", 10, 500, 2);
        expect(isOwnSwipe({x: 310, y: 100})).toBe(true);
        touch("p", 300, 500);
        expect(isOwnSwipe({x: 300, y: 500})).toBe(false);
    });

    it("go by what is at the point when the page has not seen the touch", () => {
        under = wrapper.find("i").element;
        expect(isOwnSwipe({x: 50, y: 60})).toBe(true);
        expect(document.elementFromPoint).toHaveBeenCalledWith(50, 60);
        under = wrapper.find("p").element;
        expect(isOwnSwipe({x: 50, y: 60})).toBe(false);
        under = null;
        expect(isOwnSwipe({x: -5, y: 60})).toBe(false);
    });

    it("are found on a page that is zoomed in", () => {
        vi.stubGlobal("visualViewport", {scale: 2, offsetLeft: 100, offsetTop: 50});
        touch("i", 400, 300);
        expect(isOwnSwipe({x: 600, y: 500})).toBe(true);
        touch("p", 300, 200);
        expect(isOwnSwipe({x: 400, y: 300})).toBe(false);
    });

    it("are found when the finger has moved what is seen of a page that is zoomed in", () => {
        vi.stubGlobal("visualViewport", {scale: 2, offsetLeft: 100, offsetTop: 50});
        touch("p", 400, 300);
        vi.stubGlobal("visualViewport", {scale: 2, offsetLeft: 160, offsetTop: 50});
        // The map is now where the text was.
        under = wrapper.find("i").element;
        expect(isOwnSwipe({x: 600, y: 500})).toBe(false);
        // A touch that was not seen is looked for in the page as it is now.
        expect(isOwnSwipe({x: 20, y: 30})).toBe(true);
        expect(document.elementFromPoint).toHaveBeenLastCalledWith(170, 65);
    });
});
