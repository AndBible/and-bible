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

import {afterEach, beforeEach, describe, expect, it, vi} from "vitest";
import {mount} from "@vue/test-utils";
import {useToolbarTouches} from "@/composables/editor-toolbar";

/**
 * What the browser does with a finger's tap is played here: `touchstart` tells where the finger was, the mouse events go
 * to the element that the browser chose. The real choice of Chromium is in tests/note-editor-toolbar.browser.mjs.
 */
describe("a tap that begins on the note editor's toolbar (#4416)", () => {
    let wrapper, under, actions, pageClicks;
    const $ = selector => document.querySelector(selector);

    beforeEach(() => {
        actions = [];
        pageClicks = vi.fn();
        wrapper = mount({
            template: `<div>
              <div class="editor-container">
                <div class="text"/>
                <div class="bar"><button class="bold" @click="act('bold')"><i class="icon"/></button><button class="list" @click="act('list')"/></div>
                <div class="below"/>
              </div><div class="page"/></div>`,
            setup() {
                useToolbarTouches(() => $(".bar"));
                return {act: name => actions.push(name)};
            },
        }, {attachTo: document.body});
        document.elementFromPoint = () => under;
        document.addEventListener("click", pageClicks);
    });
    afterEach(() => {
        document.removeEventListener("click", pageClicks);
        delete document.elementFromPoint;
        wrapper.unmount();
    });

    function touch(selector, type = "touchstart", at = {clientX: 100, clientY: 100}) {
        under = $(selector);
        const event = new Event(type, {bubbles: true, cancelable: true});
        event.touches = type === "touchstart" ? [at] : [];
        under.dispatchEvent(event);
    }

    /** The browser's mouse events of the tap on [target]; returns whether the press may take the focus. */
    function clickOn(target, {clientX = 104, clientY = 110} = {}) {
        const options = {bubbles: true, cancelable: true, clientX, clientY};
        const mayFocus = $(target).dispatchEvent(new MouseEvent("mousedown", options));
        $(target).dispatchEvent(new MouseEvent("click", options));
        return mayFocus;
    }

    function tap(finger, target, at) {
        touch(finger);
        touch(finger, "touchend");
        return clickOn(target, at);
    }

    for (const target of [".page", ".below", ".text", ".list"]) {
        it(`presses the button under the finger once when the browser moves the tap to ${target}`, () => {
            expect(tap(".bold .icon", target)).toBe(false);
            expect(actions).toEqual(["bold"]);
            expect(pageClicks).toHaveBeenCalledTimes(1);
            expect(pageClicks.mock.calls[0][0].target).toBe($(".bold"));
        });
    }

    it("leaves a tap that arrives at its button alone", () => {
        expect(tap(".bold .icon", ".bold .icon")).toBe(true);
        expect(actions).toEqual(["bold"]);
    });

    it("beside the buttons takes the nearest button, but never the page", () => {
        tap(".bar", ".list");
        expect(actions).toEqual(["list"]);
        pageClicks.mockClear();
        expect(tap(".bar", ".page")).toBe(false);
        expect(actions).toEqual(["list"]);
        expect(pageClicks).not.toHaveBeenCalled();
    });

    it("does not touch a tap that begins outside the toolbar", () => {
        for (const finger of [".page", ".below"]) expect(tap(finger, ".page")).toBe(true);
        expect(actions).toEqual([]);
        expect(pageClicks).toHaveBeenCalledTimes(2);
    });

    it("leaves the click of an earlier tap alone while the next finger is still down", () => {
        touch(".bold");
        touch(".bold", "touchend");
        touch(".list");
        const mayFocus = clickOn(".bold");
        touch(".list", "touchend");
        clickOn(".list");
        expect(actions).toEqual(["bold", "list"]);
        expect(mayFocus).toBe(true);
    });

    it("forgets a touch that made no click: a later or distant click is another one", () => {
        touch(".bold");
        touch(".bold", "touchend");
        expect(clickOn(".page", {clientX: 100, clientY: 400})).toBe(true);
        touch(".bold");
        touch(".bold", "touchcancel");
        expect(clickOn(".page")).toBe(true);
        touch(".bold");
        touch(".bold", "touchend");
        const late = new MouseEvent("click", {bubbles: true, clientX: 100, clientY: 100});
        Object.defineProperty(late, "timeStamp", {value: late.timeStamp + 1500});
        $(".page").dispatchEvent(late);
        expect(actions).toEqual([]);
        expect(pageClicks).toHaveBeenCalledTimes(3);
    });
});
