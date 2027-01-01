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

/** The event from native can arrive after the touch has ended. Volume keys send the same ones, so no longer. */
const AFTER_MS = 300;

export function useOwnGestures() {
    let touching = false;
    let endedAt = -Infinity;

    const options = {capture: true, passive: true};
    setupDocumentEventListener("touchstart", (event: TouchEvent) => {
        // A first finger starts over, whatever became of the touch before it.
        if (event.touches.length === event.changedTouches.length) touching = false;
        const target = event.target as Element | null;
        if (!target?.closest("[data-own-gestures]")) return;
        touching = true;
        // When the element under the finger is removed meanwhile, only that element gets the end of the touch.
        target.addEventListener("touchend", end as EventListener, {passive: true});
        target.addEventListener("touchcancel", end as EventListener, {passive: true});
    }, options);

    function end(event: TouchEvent) {
        if (!touching || event.touches.length > 0) return;
        touching = false;
        endedAt = Date.now();
    }

    setupDocumentEventListener("touchend", end, options);
    setupDocumentEventListener("touchcancel", end, options);

    /** Whether the gesture that is going on, or has just ended, belongs to such an element. */
    const isOwnGesture = () => touching || Date.now() - endedAt < AFTER_MS;

    return {isOwnGesture};
}
