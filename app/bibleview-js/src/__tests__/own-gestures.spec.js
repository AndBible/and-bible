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

let wrapper, takeOwnSwipe;

beforeEach(() => {
    vi.useFakeTimers();
    wrapper = mount(defineComponent({
        setup() {
            ({takeOwnSwipe} = useOwnGestures());
            return () => h("div", [h("div", {"data-own-gestures": ""}, [h("i")]), h("p")]);
        },
    }), {attachTo: document.body});
});
afterEach(() => {
    wrapper.unmount();
    vi.useRealTimers();
});

/** [x] is where the finger is, [down] how many fingers are on the screen after the event. */
function touch(type, element, x = 0, down = type === "touchstart" ? 1 : 0, y = 0) {
    const event = new Event(type, {bubbles: true});
    Object.defineProperty(event, "touches", {value: {length: down}});
    Object.defineProperty(event, "changedTouches", {value: [{clientX: x, clientY: y}]});
    (typeof element === "string" ? wrapper.find(element).element : element).dispatchEvent(event);
}
const swipe = (selector, by = 200) => {
    touch("touchstart", selector, 300);
    touch("touchend", selector, 300 - by);
};

describe("page turns from native", () => {
    it("are let through without a touch, and after a swipe elsewhere", () => {
        expect(takeOwnSwipe()).toBe(false);
        touch("touchstart", "p");
        expect(takeOwnSwipe()).toBe(false);
        touch("touchend", "p", 200);
        expect(takeOwnSwipe()).toBe(false);
    });

    it("are held back while such an element is touched", () => {
        touch("touchstart", "i");
        vi.advanceTimersByTime(5000);
        expect(takeOwnSwipe()).toBe(true);
    });

    // Seen on an emulator: 460 ms after the end of the touch.
    it.each([["left", 200], ["right", -200]])("are held back once after a swipe to the %s, also late", (_, by) => {
        swipe("i", by);
        vi.advanceTimersByTime(1500);
        expect(takeOwnSwipe()).toBe(true);
        // A volume key.
        expect(takeOwnSwipe()).toBe(false);
    });

    it("are let through after the swipe when the one for it came during the touch", () => {
        touch("touchstart", "i", 300);
        expect(takeOwnSwipe()).toBe(true);
        touch("touchend", "i", 100);
        expect(takeOwnSwipe()).toBe(false);
        swipe("i");
        expect(takeOwnSwipe()).toBe(true);
    });

    it("are held back once for each of two quick swipes", () => {
        swipe("i");
        vi.advanceTimersByTime(350);
        swipe("i");
        vi.advanceTimersByTime(280);
        expect([takeOwnSwipe(), takeOwnSwipe(), takeOwnSwipe()]).toEqual([true, true, false]);
        // The one for the first comes while the second goes on.
        swipe("i");
        touch("touchstart", "i", 300);
        expect(takeOwnSwipe()).toBe(true);
        touch("touchend", "i", 100);
        expect([takeOwnSwipe(), takeOwnSwipe()]).toEqual([true, false]);
    });

    it("are let through after a movement that is more up or down", () => {
        touch("touchstart", "i", 300);
        touch("touchend", "i", 250, 0, 300);
        expect(takeOwnSwipe()).toBe(false);
    });

    it("are let through after a tap, and long after a swipe", () => {
        swipe("i", 5);
        expect(takeOwnSwipe()).toBe(false);
        swipe("i");
        vi.advanceTimersByTime(2000);
        expect(takeOwnSwipe()).toBe(false);
    });

    it("are held back until the last finger is up", () => {
        touch("touchstart", "i", 300);
        touch("touchstart", "p", 300, 2);
        touch("touchend", "i", 300, 1);
        expect(takeOwnSwipe()).toBe(true);
        touch("touchend", "p", 300);
        expect(takeOwnSwipe()).toBe(false);
    });

    it("are let through when a first finger touches elsewhere, though the end was never seen", () => {
        touch("touchstart", "i");
        touch("touchstart", "p");
        expect(takeOwnSwipe()).toBe(false);
    });

    it("are let through when the touched element was removed before the end", () => {
        const element = wrapper.find("i").element;
        touch("touchstart", "i");
        element.remove();
        touch("touchend", element);
        expect(takeOwnSwipe()).toBe(false);
    });
});
