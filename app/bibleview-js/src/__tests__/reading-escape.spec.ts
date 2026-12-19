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
import {flushPromises, mount} from "@vue/test-utils";
import {reactive} from "vue";
import {installReadingEscape} from "@/bridge/reading-escape";
import ModalDialog from "@/components/modals/ModalDialog.vue";
import {androidKey, appSettingsKey, calculatedConfigKey, configKey, modalKey, stringsKey} from "@/types/constants";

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
        const use = (e: Event) => e.preventDefault();
        document.addEventListener("keydown", use);
        press(document.body);
        document.removeEventListener("keydown", use);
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

    it("ignores the auto-repeat keydowns of a held Esc (one action per press)", () => {
        press(document.body);
        press(document.body, {repeat: true});
        press(document.body, {repeat: true});
        expect(escape).toHaveBeenCalledTimes(1);
        press(document.body, {repeat: true});
        expect(escape).toHaveBeenCalledTimes(1);
    });

    it("treats keydowns without a key-up in between as one hold even when the WebView sets no repeat flag", () => {
        press(document.body);
        press(document.body); // Android WebView: auto-repeat arrives with repeat=false
        press(document.body);
        expect(escape).toHaveBeenCalledTimes(1);
        document.dispatchEvent(new KeyboardEvent("keyup", {key: "Escape", bubbles: true}));
        press(document.body);
        expect(escape).toHaveBeenCalledTimes(2);
    });

    it("lets a new press through after the window lost focus mid-hold", () => {
        press(document.body);
        window.dispatchEvent(new Event("blur"));
        press(document.body);
        expect(escape).toHaveBeenCalledTimes(2);
    });

    it("lets a new press through after the regained focus mid-hold", () => {
        press(document.body);
        press(document.body);
        expect(escape).toHaveBeenCalledTimes(1);
        window.dispatchEvent(new Event("focus"));
        press(document.body);
        expect(escape).toHaveBeenCalledTimes(2);
    });

    it("lets a new press through after the page was hidden (visibilitychange) mid-hold", () => {
        press(document.body);
        press(document.body);
        expect(escape).toHaveBeenCalledTimes(1);
        document.dispatchEvent(new Event("visibilitychange"));
        press(document.body);
        expect(escape).toHaveBeenCalledTimes(2);
    });

    it("lets a new press through after the page was hidden (pagehide) mid-hold", () => {
        press(document.body);
        press(document.body);
        expect(escape).toHaveBeenCalledTimes(1);
        window.dispatchEvent(new Event("pagehide"));
        press(document.body);
        expect(escape).toHaveBeenCalledTimes(2);
    });

    it("does not report the Esc keydown that closes an open ModalDialog (it closes on key-up)", async () => {
        document.body.innerHTML = '<div id="modals"></div>';
        vi.stubGlobal("ResizeObserver", class {observe() {} disconnect() {}});
        const wrapper = mount(ModalDialog, {
            attachTo: document.body,
            global: {
                provide: {
                    [appSettingsKey]: reactive({topOffset: 0, bottomOffset: 0}),
                    [configKey]: {}, [calculatedConfigKey]: {}, [androidKey]: {}, [stringsKey]: {},
                    [modalKey]: {register: vi.fn()},
                },
                stubs: {FontAwesomeIcon: true},
            },
        });
        await flushPromises();
        try {
            const down = press(document.body);
            expect(down.defaultPrevented).toBe(true);
            expect(escape).not.toHaveBeenCalled();
            document.dispatchEvent(new KeyboardEvent("keyup", {key: "Escape", bubbles: true}));
            expect(wrapper.emitted("close")).toHaveLength(1);
        } finally {
            wrapper.unmount();
            vi.unstubAllGlobals();
        }
        press(document.body);
        expect(escape).toHaveBeenCalledTimes(1);
    });

    it("installs nothing without the Android escape bridge", () => {
        delete (window as any).androidEscape;
        expect(installReadingEscape(window)).toBeNull();
    });
});
