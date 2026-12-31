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

import {setupWindowEventListener} from "@/utils";

/** The longest time from the end of a touch to its click: a WebView can first wait for a second tap (about 300 ms). */
const CLICK_DELAY = 1000;
/** The longest way in px that a browser moves a tap. A click farther away is another one, for example of a mouse. */
const CLICK_DISTANCE = 48;

/**
 * Makes a tap that begins on the note editor's toolbar [getBar] act on the toolbar, on the button under the finger (#4416).
 *
 * A finger has an area, and Chromium moves a tap to the clickable element that this area covers best. For a tap on the
 * lower part of a button that can be the space below the toolbar or the page behind the note: the button did nothing, or
 * the editing ended. The target of `touchstart` can be moved as well, only its coordinates tell where the finger was.
 *
 * Listens in the capture phase of the window, so before the document's listeners that end the editing or close the note.
 */
export function useToolbarTouches(getBar: () => Element | null | undefined) {
    /** The toolbar's button under the latest touch, null when it began beside the buttons; undefined: not on the toolbar. */
    let pressed: HTMLButtonElement | null | undefined;
    let endedAt: number | null = null;
    let touchedAt = {x: 0, y: 0};

    function forget() {
        pressed = undefined;
        endedAt = null;
    }

    /** Whether [event] of a touch that began on the toolbar went somewhere else. */
    function isMovedAway(event: MouseEvent): boolean {
        // A tap's own click comes after its touchend: one before that is an earlier tap's.
        if (pressed === undefined || endedAt === null) return false;
        const distance = Math.hypot(event.clientX - touchedAt.x, event.clientY - touchedAt.y);
        if (distance > CLICK_DISTANCE || event.timeStamp - endedAt > CLICK_DELAY) {
            forget();
            return false;
        }
        const target = event.target as Element | null;
        // Beside the buttons the browser's choice is fine (the nearest button, or the text), within the editor.
        return pressed ? !pressed.contains(target) : !getBar()?.closest(".editor-container")?.contains(target);
    }

    setupWindowEventListener("touchstart", (event: TouchEvent) => {
        forget();
        const bar = getBar();
        if (!bar || event.touches.length !== 1) return;
        const {clientX, clientY} = event.touches[0];
        touchedAt = {x: clientX, y: clientY};
        const touched = document.elementFromPoint(clientX, clientY);
        if (touched && bar.contains(touched)) pressed = touched.closest("button");
    }, {capture: true, passive: true});
    setupWindowEventListener("touchend", (event: TouchEvent) => { endedAt = event.timeStamp; }, {capture: true, passive: true});
    setupWindowEventListener("touchcancel", forget, {capture: true, passive: true});
    setupWindowEventListener("mousedown", (event: MouseEvent) => {
        // The focus, and so the keyboard, stays in the text (#4367).
        if (isMovedAway(event)) event.preventDefault();
    }, true);
    setupWindowEventListener("click", (event: MouseEvent) => {
        // The touch is still down: its own click is yet to come.
        if (endedAt === null) return;
        const movedAway = isMovedAway(event);
        const button = pressed;
        // Before the click below, which comes back here.
        forget();
        if (!movedAway) return;
        event.preventDefault();
        event.stopImmediatePropagation();
        if (button?.isConnected) button.click();
    }, true);
}

/** The nearest ancestor of [el] that scrolls vertically itself, or null when only the document does. */
export function findScrollContainer(el: Element): HTMLElement | null {
    let node = el.parentElement;
    while (node && node !== document.body && node !== document.documentElement) {
        const overflowY = getComputedStyle(node).overflowY;
        if (overflowY === "auto" || overflowY === "scroll") return node;
        node = node.parentElement;
    }
    return null;
}

/**
 * True when [el] lives in its own scrolling or fixed box (such as the bookmark modal), so
 * scrolling the document cannot move it.
 */
export function isInsideOwnScrollBox(el: Element): boolean {
    let node = el.parentElement;
    while (node && node !== document.body && node !== document.documentElement) {
        const style = getComputedStyle(node);
        if (style.position === "fixed" || style.overflowY === "auto" || style.overflowY === "scroll") {
            return true;
        }
        node = node.parentElement;
    }
    return false;
}

/**
 * Scrolls the document so that an inline note editor's toolbar [bar], with the space below it
 * that takes near misses of its buttons (`.below-toolbar`, #4398), is above the bottom toolbar
 * / keyboard. Does nothing for an editor inside the bookmark modal: there the toolbar stays
 * visible below the scrolling field, and a document scroll would only move the Bible text
 * behind the modal (#3870). Does nothing either when this window is not the active one (another
 * window was tapped): the editor keeps its focus, but the IME hiding must not drag this window
 * to the toolbar at the end of the note (#4269). Native sends `hasActiveIndicator` false for an
 * inactive window, so only `activeWindow` is reliable here; a single-window layout gets
 * `activeWindow` true after every load.
 */
export function scrollEditorToolbarIntoView(
    bar: Element,
    bottomOffset: number,
    disableAnimations: boolean,
    activeWindow: boolean,
) {
    if (!activeWindow) return;
    if (isInsideOwnScrollBox(bar)) return;
    const below = bar.closest(".editor-container")?.querySelector(".below-toolbar");
    const {bottom} = (below ?? bar).getBoundingClientRect();
    const visibleBottom = window.innerHeight - bottomOffset;
    if (bottom > visibleBottom) {
        window.scrollBy({top: bottom - visibleBottom + 8, behavior: disableAnimations ? "instant" : "smooth"});
    }
}
