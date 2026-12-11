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
import {installReadingEscape} from "@/bridge/reading-escape";

// Issue #4203: the Android WebView consumes a hardware Esc, so the page reports the Esc it did not use.
describe("reading escape", () => {
    let escape: ReturnType<typeof vi.fn>;
    let uninstall: () => void;

    beforeEach(() => {
        escape = vi.fn();
        (window as any).androidEscape = {escape};
        uninstall = installReadingEscape(window)!;
    });
    afterEach(() => {
        uninstall();
        delete (window as any).androidEscape;
        document.body.innerHTML = "";
    });

    function press(target: EventTarget, init: KeyboardEventInit = {}) {
        const e = new KeyboardEvent("keydown", {key: "Escape", bubbles: true, cancelable: true, ...init});
        target.dispatchEvent(e);
        return e;
    }

    it("reports an Esc nothing in the page used", () => {
        press(document.body);
        expect(escape).toHaveBeenCalledTimes(1);
    });

    it("ignores other keys", () => {
        press(document.body, {key: "Enter"});
        expect(escape).not.toHaveBeenCalled();
    });

    it("ignores an Esc the page used (preventDefault), e.g. an open popup", () => {
        document.addEventListener("keydown", e => e.preventDefault());
        press(document.body);
        expect(escape).not.toHaveBeenCalled();
    });

    it("ignores an Esc a component stopped from bubbling (note editors)", () => {
        const el = document.createElement("div");
        el.addEventListener("keydown", e => e.stopPropagation());
        document.body.appendChild(el);
        press(el);
        expect(escape).not.toHaveBeenCalled();
    });

    it("ignores an Esc typed into an editable element", () => {
        for (const tag of ["textarea", "input"]) {
            const el = document.createElement(tag);
            document.body.appendChild(el);
            press(el);
        }
        const div = document.createElement("div");
        div.contentEditable = "true";
        document.body.appendChild(div);
        Object.defineProperty(div, "isContentEditable", {value: true});
        press(div);
        expect(escape).not.toHaveBeenCalled();
    });

    it("ignores an Esc that ends an IME composition", () => {
        press(document.body, {isComposing: true});
        expect(escape).not.toHaveBeenCalled();
    });

    it("ignores a modified Esc", () => {
        press(document.body, {ctrlKey: true});
        press(document.body, {altKey: true});
        expect(escape).not.toHaveBeenCalled();
    });

    it("installs nothing without the Android escape bridge", () => {
        delete (window as any).androidEscape;
        expect(installReadingEscape(window)).toBeNull();
    });
});
