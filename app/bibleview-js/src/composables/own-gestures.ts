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
// scroll_up with the point where it began; what was there, only the page knows.

import {setupDocumentEventListener} from "@/utils";

const OWN = "[data-own-gestures]";
/** In CSS pixels: native and the page do not round a position in the same way. */
const SAME_POINT = 3;
/** How many touches native can still send an event for: it came up to 630 ms late on a slow device. */
const REMEMBERED = 10;

interface Point {
    x: number
    y: number
}

export function useOwnGestures() {
    /** Where the last touches began, the latest first, and whether a finger of theirs was on such an element. */
    let touches: (Point & {isOwn: boolean})[] = [];

    setupDocumentEventListener("touchstart", (event: TouchEvent) => {
        const isOwn = !!(event.target as Element | null)?.closest(OWN);
        const isFirst = event.touches.length === event.changedTouches.length;
        if (isFirst) {
            const {clientX: x, clientY: y} = event.changedTouches[0];
            touches = [{x, y, isOwn}, ...touches.slice(0, REMEMBERED - 1)];
        } else if (isOwn && touches.length > 0) {
            touches[0].isOwn = true;
        }
    }, {capture: true, passive: true});

    /**
     * Whether a page turn from native comes of a swipe on such an element, and is to be ignored. [from] is where the swipe
     * began, in the web view; a volume key sends the same event without it.
     */
    function isOwnSwipe(from?: Point): boolean {
        if (!from) return false;
        // A touch is in the coordinates of the page, which the reader may have zoomed.
        const {scale = 1, offsetLeft = 0, offsetTop = 0} = window.visualViewport ?? {};
        const x = from.x / scale + offsetLeft;
        const y = from.y / scale + offsetTop;
        const touch = touches.find(t => Math.abs(t.x - x) <= SAME_POINT && Math.abs(t.y - y) <= SAME_POINT);
        // The page may have scrolled since the touch, so the point itself is only asked about a touch that was not seen.
        return touch ? touch.isOwn : !!document.elementFromPoint(x, y)?.closest(OWN);
    }

    return {isOwnSwipe};
}
