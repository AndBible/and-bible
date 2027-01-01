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

let wrapper, isOwnGesture;

beforeEach(() => {
    vi.useFakeTimers();
    wrapper = mount(defineComponent({
        setup() {
            ({isOwnGesture} = useOwnGestures());
            return () => h("div", [h("div", {"data-own-gestures": ""}, [h("i")]), h("p")]);
        },
    }), {attachTo: document.body});
});
afterEach(() => {
    wrapper.unmount();
    vi.useRealTimers();
});

/** [down] is how many fingers are on the screen after the event. */
function touch(type, selector, down = type === "touchstart" ? 1 : 0, changed = 1) {
    const event = new Event(type, {bubbles: true});
    Object.defineProperty(event, "touches", {value: {length: down}});
    Object.defineProperty(event, "changedTouches", {value: {length: changed}});
    wrapper.find(selector).element.dispatchEvent(event);
}

describe("own gestures", () => {
    it("has none at first, and none for a touch elsewhere", () => {
        expect(isOwnGesture()).toBe(false);
        touch("touchstart", "p");
        expect(isOwnGesture()).toBe(false);
        touch("touchend", "p");
        expect(isOwnGesture()).toBe(false);
    });

    it.each(["touchend", "touchcancel"])("lasts while the touch does and 300 ms after %s", end => {
        touch("touchstart", "i");
        vi.advanceTimersByTime(5000);
        expect(isOwnGesture()).toBe(true);
        touch(end, "i");
        vi.advanceTimersByTime(299);
        expect(isOwnGesture()).toBe(true);
        vi.advanceTimersByTime(1);
        expect(isOwnGesture()).toBe(false);
    });

    it("ends when the last finger is up", () => {
        touch("touchstart", "i");
        touch("touchstart", "p", 2);
        touch("touchend", "i", 1);
        vi.advanceTimersByTime(1000);
        expect(isOwnGesture()).toBe(true);
        touch("touchend", "p");
        vi.advanceTimersByTime(300);
        expect(isOwnGesture()).toBe(false);
    });

    it("starts again with a new touch within the 300 ms", () => {
        touch("touchstart", "i");
        touch("touchend", "i");
        vi.advanceTimersByTime(200);
        touch("touchstart", "i");
        vi.advanceTimersByTime(1000);
        expect(isOwnGesture()).toBe(true);
    });

    it("ends also when the element under the finger was removed meanwhile", () => {
        const element = wrapper.find("i").element;
        touch("touchstart", "i");
        element.remove();
        const event = new Event("touchend", {bubbles: true});
        Object.defineProperty(event, "touches", {value: {length: 0}});
        element.dispatchEvent(event);
        vi.advanceTimersByTime(300);
        expect(isOwnGesture()).toBe(false);
    });

    it("is over when a first finger touches elsewhere, though the end was never seen", () => {
        touch("touchstart", "i");
        touch("touchstart", "p");
        expect(isOwnGesture()).toBe(false);
    });
});
