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

// Some elements, such as the big map, handle touches themselves: they carry the attribute `data-own-gestures`. The app
// must not turn a swipe made there into a page turn. Native sees that swipe beside the page and sends scroll_down or
// scroll_up, so the page has to remember where the touch began.

import {setupDocumentEventListener} from "@/utils";

/** In pixels: native takes a movement of 40 sideways for a swipe, and not more than 40 up or down. */
const SWIPE = 30;
const SWIPE_HEIGHT = 50;
/**
 * The event from native can come before the page sees the end of the touch, or half a second after it on a slow device.
 * The limit is only for a swipe that native did not take for one, and then sends nothing for.
 */
const LATEST_MS = 2000;

export function useOwnGestures() {
    let touching = false;
    let start = {x: 0, y: 0};
    /** The event for the swipe that is going on has been there already. */
    let answered = false;
    /** When the swipes ended that native may still send an event for, the oldest first. */
    let swipes: number[] = [];

    const options = {capture: true, passive: true};
    setupDocumentEventListener("touchstart", (event: TouchEvent) => {
        // A first finger starts over, whatever became of the touch before it.
        const isFirst = event.touches.length === event.changedTouches.length;
        if (isFirst) touching = false;
        const target = event.target as Element | null;
        if (!target?.closest("[data-own-gestures]")) return;
        if (isFirst) {
            const {clientX, clientY} = event.changedTouches[0];
            start = {x: clientX, y: clientY};
            answered = false;
        }
        touching = true;
        // When the element under the finger is removed meanwhile, only that element gets the end of the touch.
        target.addEventListener("touchend", end as EventListener, {passive: true});
        target.addEventListener("touchcancel", end as EventListener, {passive: true});
    }, options);

    function end(event: TouchEvent) {
        if (!touching || event.touches.length > 0) return;
        touching = false;
        const {clientX, clientY} = event.changedTouches[0];
        const isSwipe = Math.abs(clientX - start.x) >= SWIPE && Math.abs(clientY - start.y) <= SWIPE_HEIGHT;
        if (isSwipe && !answered) swipes.push(Date.now());
    }

    setupDocumentEventListener("touchend", end, options);
    setupDocumentEventListener("touchcancel", end, options);

    /**
     * Whether a page turn from native comes of a swipe on such an element, and is to be ignored. Only one for each swipe:
     * volume keys send the same events.
     */
    function takeOwnSwipe(): boolean {
        swipes = swipes.filter(endedAt => Date.now() - endedAt < LATEST_MS);
        if (swipes.shift() !== undefined) return true;
        if (touching) answered = true;
        return touching;
    }

    return {takeOwnSwipe};
}
