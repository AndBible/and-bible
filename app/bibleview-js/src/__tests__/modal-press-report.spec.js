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

// #4367: native toggles full screen on a double tap, but not when it is made inside an open dialog. Only the page
// knows where a press landed, so it reports every one.

import {mount} from "@vue/test-utils";
import {afterEach, describe, expect, it, vi} from "vitest";
import {defineComponent, h} from "vue";
import {useModal} from "@/composables/modal";

let wrapper;
afterEach(() => wrapper.unmount());

describe("reporting where a press landed", () => {
    it("tells a press in a dialog, whose own handler stops it, in a popup of the document or in an element with its own gestures from one on the text", () => {
        const android = {reportModalState: vi.fn(), reportPressInModal: vi.fn()};
        wrapper = mount(defineComponent({
            setup() {
                useModal(android);
                return () => h("div", [
                    h("div", {id: "modals"}, [h("button", {onPointerdown: e => e.stopPropagation()}, [h("i")])]),
                    h("p"),
                    h("ul", {class: "document-popup"}, [h("li")]),
                    h("div", {"data-own-gestures": ""}, [h("b")]),
                    // It only scrolls sideways.
                    h("div", {"data-own-gestures": "swipe"}, [h("u")]),
                ]);
            },
        }), {attachTo: document.body});
        for (const selector of ["i", "p", "p", "button", "li", "b", "u"]) {
            wrapper.find(selector).element.dispatchEvent(new Event("pointerdown", {bubbles: true}));
        }
        expect(android.reportPressInModal.mock.calls).toEqual([[true], [false], [false], [true], [true], [true], [false]]);
    });
});
