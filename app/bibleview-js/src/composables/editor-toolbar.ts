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

import {onBeforeUnmount, onMounted} from "vue";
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

const MIRRORED_STYLES = [
    "boxSizing", "width", "font", "letterSpacing", "lineHeight", "textIndent", "wordBreak", "overflowWrap", "tabSize",
    "paddingTop", "paddingRight", "paddingBottom", "paddingLeft", "borderTopWidth", "borderRightWidth", "borderLeftWidth", "borderStyle",
] as const;

/** A textarea does not tell where its cursor is: lays its text out in a hidden copy and measures there. */
function textareaCursorTop(textarea: HTMLTextAreaElement): number | null {
    const copy = document.createElement("div");
    const style = getComputedStyle(textarea);
    for (const name of MIRRORED_STYLES) copy.style[name] = style[name];
    Object.assign(copy.style, {position: "absolute", visibility: "hidden", whiteSpace: "pre-wrap", top: "0", left: "0"});
    const end = textarea.selectionDirection === "backward" ? textarea.selectionStart : textarea.selectionEnd;
    copy.textContent = textarea.value.substring(0, end);
    const cursor = document.createElement("span");
    cursor.textContent = "\u200b";
    copy.append(cursor);
    document.body.append(copy);
    const top = cursor.offsetHeight ? cursor.offsetTop : null;
    copy.remove();
    return top === null ? null : textarea.getBoundingClientRect().top - textarea.scrollTop + top;
}

/** The top of the text cursor of the focused editor in the viewport, or null when it is not known. */
function cursorTop(): number | null {
    if (document.activeElement instanceof HTMLTextAreaElement) return textareaCursorTop(document.activeElement);
    const selection = window.getSelection();
    if (!selection?.rangeCount) return null;
    // The end of a selection that moves, which is not the start of its range.
    const {focusNode} = selection;
    let range = selection.getRangeAt(0);
    if (!selection.isCollapsed && focusNode) {
        range = document.createRange();
        range.setStart(focusNode, selection.focusOffset);
    }
    // A cursor on an empty line has no rectangle of its own; the line's element has.
    const line = focusNode instanceof Element ? focusNode.childNodes[selection.focusOffset] ?? focusNode : null;
    const rect = range.getClientRects?.()[0] ?? (line instanceof Element ? line.getBoundingClientRect() : null);
    return rect?.height ? rect.top : null;
}

/**
 * Keeps the line of the cursor in view in [getField], the text of a note, when the field shrinks, as a popup's does when
 * the on-screen keyboard opens (#4461): browsers do not scroll it for that. A field that grows is left where the reader
 * scrolled it, except in a low popup (`ModalDialog`, #4436), whose field is a line or two.
 */
export function useCursorInShrinkingField(getField: () => HTMLElement | null | undefined) {
    let observer: ResizeObserver | undefined;

    let height = 0;

    function reveal() {
        const field = getField();
        if (!field) return;
        const shrunk = field.clientHeight < height;
        height = field.clientHeight;
        if (document.activeElement !== field || !(shrunk || field.closest(".low"))) return;
        const top = cursorTop();
        if (top === null) return;
        const {fontSize, lineHeight} = getComputedStyle(field);
        const bottom = top + (parseFloat(lineHeight) || parseFloat(fontSize) * 1.4);
        const fieldTop = field.getBoundingClientRect().top;
        const fieldBottom = fieldTop + field.clientHeight;
        if (top < fieldTop) field.scrollTop -= fieldTop - top;
        else if (bottom > fieldBottom) field.scrollTop += Math.min(bottom - fieldBottom, top - fieldTop);
    }

    onMounted(() => {
        const field = getField();
        if (!field || typeof ResizeObserver === "undefined") return;
        observer = new ResizeObserver(reveal);
        observer.observe(field);
    });
    onBeforeUnmount(() => observer?.disconnect());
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
 * `activeWindow` true after every load. In a note longer than the view the cursor goes first: it is
 * not scrolled out at the top to show the toolbar (#4436).
 */
export function scrollEditorToolbarIntoView(
    bar: Element,
    topOffset: number,
    bottomOffset: number,
    disableAnimations: boolean,
    activeWindow: boolean,
) {
    if (!activeWindow) return;
    if (isInsideOwnScrollBox(bar)) return;
    const below = bar.closest(".editor-container")?.querySelector(".below-toolbar");
    const {bottom} = (below ?? bar).getBoundingClientRect();
    const visibleBottom = window.innerHeight - bottomOffset;
    if (bottom <= visibleBottom) return;
    const cursor = cursorTop();
    const top = Math.min(bottom - visibleBottom + 8, cursor === null ? Infinity : cursor - topOffset - 8);
    if (top > 0) {
        window.scrollBy({top, behavior: disableAnimations ? "instant" : "smooth"});
    }
}
