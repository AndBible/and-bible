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

// #4458: a turned phone lays the page out for another width; the text at the top of the view stays there. The layout is
// played here; the real one is in tests/reading-position.browser.mjs.

import {afterEach, beforeEach, describe, expect, it, vi} from "vitest";
import {mount} from "@vue/test-utils";
import {defineComponent, nextTick, reactive, ref} from "vue";
import {useScroll} from "@/composables/scroll";
import {emit} from "@/eventbus";

const LINE = 20;
/** Lines of text of each verse: about half as many in landscape. */
const VERSES = [10, 30, 10, 200, 10, 30, 10, 10, 30, 10].map((portrait, i) => ({id: i + 1, portrait, landscape: portrait / 2}));

let width, appSettings, scroll, wrapper, scrolls, laidOut;

const lines = verse => width < 500 ? verse.portrait : verse.landscape;
/** The space at the start of the page is as high as the top offset, once Vue has rendered that. */
let spacer;
const docTop = id => spacer + VERSES.filter(v => v.id < id).reduce((sum, v) => sum + lines(v) * LINE, 0);
const topOf = id => docTop(id) - window.scrollY;
const box = (top, height) => ({top, bottom: top + height, left: 0, right: width, width, height});

/** Ten words on a line in portrait, twenty in landscape; a "word" is one character of the text. */
const perLine = () => width < 500 ? 10 : 20;

beforeEach(() => {
    vi.useFakeTimers({toFake: ["setTimeout", "clearTimeout", "Date", "requestAnimationFrame", "cancelAnimationFrame", "performance"]});
    width = 400;
    spacer = 0;
    scrolls = [];
    vi.stubGlobal("innerHeight", 600);
    vi.stubGlobal("ResizeObserver", class {
        constructor(callback) { laidOut = callback; }
        observe() {}
        disconnect() {}
    });
    vi.stubGlobal("scrollY", 0);
    vi.spyOn(document.documentElement, "clientWidth", "get").mockImplementation(() => width);
    vi.spyOn(window, "innerWidth", "get").mockImplementation(() => width);
    vi.spyOn(window, "scrollTo").mockImplementation((x, y) => { scrolls.push(y); window.scrollY = Math.max(0, y); });
    document.body.innerHTML = `<div id="content" style="line-height: ${LINE}px">`
        + VERSES.map(v => `<span class="ordinal" id="o-${v.id}" data-ordinal="${v.id}">${"w".repeat(v.portrait * 10)}</span>`).join("") + "</div>";
    const content = document.getElementById("content");
    content.getBoundingClientRect = () => box(-window.scrollY, docTop(99));
    for (const verse of VERSES) {
        Object.assign(document.getElementById(`o-${verse.id}`),
            {innerText: "", getBoundingClientRect: () => box(topOf(verse.id), lines(verse) * LINE)});
    }
    const verseAt = y => VERSES.find(v => y >= topOf(v.id) && y < topOf(v.id) + lines(v) * LINE);
    document.elementsFromPoint = (x, y) => {
        const verse = verseAt(y);
        return [...(verse ? [document.getElementById(`o-${verse.id}`)] : []), content, document.body];
    };
    document.caretPositionFromPoint = (x, y) => {
        const verse = verseAt(y);
        return verse && {offsetNode: document.getElementById(`o-${verse.id}`).firstChild,
            offset: Math.floor((y - topOf(verse.id)) / LINE) * perLine()};
    };
    Range.prototype.getClientRects = function () {
        const id = +this.startContainer.parentElement.dataset.ordinal;
        return [box(topOf(id) + Math.floor(this.startOffset / perLine()) * LINE, LINE)];
    };
    appSettings = reactive({topOffset: 0, bottomOffset: 0, disableAnimations: false});
    wrapper = mount(defineComponent({
        setup() {
            scroll = useScroll({}, appSettings, ref({get topOffset() { return appSettings.topOffset; }}),
                {highlightOrdinal: () => {}, resetHighlights: () => {}}, ref(null));
            return () => null;
        },
    }), {attachTo: document.body.appendChild(document.createElement("div"))});
});

afterEach(() => {
    wrapper.unmount();
    delete document.elementsFromPoint;
    delete document.caretPositionFromPoint;
    delete Range.prototype.getClientRects;
    document.body.innerHTML = "";
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
    vi.useRealTimers();
});

function userScrollsTo(y) {
    window.scrollY = y;
    window.dispatchEvent(new Event("scroll"));
    vi.advanceTimersByTime(200);
}

/** Another width. [early]: the browser's own scroll event comes before the resize event. */
function turn(to, {early = false} = {}) {
    width = to;
    if (early) window.dispatchEvent(new Event("scroll"));
    window.dispatchEvent(new Event("resize"));
    window.dispatchEvent(new Event("scroll"));
}
const settle = () => vi.advanceTimersByTime(300);

describe("the text at the top of the view after a new width (#4458)", () => {
    it.each([false, true])("is the same verse, turning back and forth (scroll event first: %s)", early => {
        scroll.scrollToId("o-6", {now: true});
        settle();
        const start = topOf(6);
        for (const to of [800, 400, 800, 400, 800]) {
            turn(to, {early});
            // At once, not a frame later.
            expect(topOf(6)).toBe(start);
            settle();
        }
    });

    it("is the same verse at once when the page is laid out long before the resize event, as on iOS", () => {
        scroll.scrollToId("o-6", {now: true});
        settle();
        const start = topOf(6);
        width = 800;
        laidOut();
        expect(topOf(6)).toBe(start);
        turn(800);
        expect(topOf(6)).toBe(start);
    });

    it("is the same verse right after a jump to it, before the page has told of that scroll", () => {
        scroll.scrollToId("o-6", {now: true});
        const start = topOf(6);
        turn(800);
        expect(topOf(6)).toBe(start);
    });

    it("is the same line of a long verse, and the very same place when turned back", () => {
        userScrollsTo(docTop(4) + 101 * LINE);
        turn(800);
        settle();
        // Word 1010 of the verse: line 50 of the wider layout.
        expect(topOf(4) + 50 * LINE).toBe(0);
        turn(400);
        settle();
        expect(topOf(4)).toBe(-101 * LINE);
    });

    it("keeps the verse notifier out of it: the title does not move to the next verse", () => {
        scroll.scrollToId("o-6", {now: true});
        settle();
        turn(800);
        expect(scroll.isScrolling.value).toBe(true);
        settle();
        expect(scroll.isScrolling.value).toBe(false);
    });

    it("is where the reader scrolled to after the turn", () => {
        scroll.scrollToId("o-2", {now: true});
        turn(800);
        settle();
        userScrollsTo(docTop(9));
        turn(400);
        expect(topOf(9)).toBe(0);
    });

    it("is the verse that a running scroll goes to, as with speech", () => {
        scroll.scrollToId("o-2", {now: true});
        settle();
        const start = topOf(2);
        scroll.scrollToId("o-3", {duration: 500});
        vi.advanceTimersByTime(100);
        turn(800);
        expect(topOf(3)).toBe(start);
        vi.advanceTimersByTime(1000);
        expect(topOf(3)).toBe(start);
        turn(400);
        expect(topOf(3)).toBe(start);
    });

    it("is not scrolled when only the height changes, as when the keyboard opens", () => {
        userScrollsTo(docTop(6));
        window.scrollY += 50; // An editor shows its cursor; its scroll event is still to come.
        window.innerHeight = 300;
        window.dispatchEvent(new Event("resize"));
        expect(scrolls).toEqual([]);
    });

    it("is not looked for in a view without a size", () => {
        scroll.scrollToId("o-6", {now: true});
        settle();
        const start = topOf(6);
        turn(1);
        settle();
        turn(400);
        expect(topOf(6)).toBe(start);
    });

    it.each([
        ["cut shorter, as by a highlight", verse => verse.firstChild.splitText(500)],
        ["replaced, as by the editor of a note", verse => { verse.innerHTML = `<b>${verse.textContent}</b>`; }],
    ])("is about the same line when its text was %s", (_, change) => {
        userScrollsTo(docTop(4) + 101 * LINE);
        change(document.getElementById("o-4"));
        turn(800);
        settle();
        expect(Math.abs(topOf(4) + 50 * LINE)).toBeLessThanOrEqual(LINE);
        expect(() => userScrollsTo(docTop(6))).not.toThrow();
        turn(400);
        expect(topOf(6)).toBe(0);
    });

    it("stays the verse of a finished scroll, also when the next one begins on its line", () => {
        const hit = document.elementsFromPoint;
        // Verse 6 is found on the first line too.
        document.elementsFromPoint = (x, y) => y < 2 * LINE ? [document.getElementById("o-6"), ...hit(x, y)] : hit(x, y);
        userScrollsTo(docTop(5) - 100);
        scroll.scrollToId("o-5", {duration: 300});
        vi.advanceTimersByTime(1000);
        const start = topOf(5);
        turn(800);
        expect(topOf(5)).toBe(start);
    });

    it("keeps the verse notifier out of it until the last of several quick steps has settled", () => {
        scroll.scrollToId("o-6", {now: true});
        settle();
        turn(800);
        vi.advanceTimersByTime(95);
        turn(400);
        vi.advanceTimersByTime(20);
        expect(scroll.isScrolling.value).toBe(true);
        settle();
        expect(scroll.isScrolling.value).toBe(false);
    });

    it("goes with a fast scroll of the reader, also between two looks at the text", () => {
        userScrollsTo(docTop(4));
        for (let i = 1; i <= 3; i++) {
            window.scrollY += 200;
            window.dispatchEvent(new Event("scroll"));
            vi.advanceTimersByTime(12);
        }
        turn(800);
        // 600 px is 30 lines further, 15 in the wider layout; a few lines more or less do not matter.
        expect(-topOf(4) / LINE).toBeGreaterThan(15);
    });

    it("is not scrolled after the document was replaced", () => {
        userScrollsTo(docTop(6));
        document.getElementById("content").innerHTML = "";
        turn(800);
        expect(scrolls).toEqual([]);
    });
});

describe("the empty space below the text (#4458)", () => {
    it("is not looked through for a verse", () => {
        const probe = vi.spyOn(document, "elementsFromPoint");
        userScrollsTo(docTop(99) + 10);
        expect(probe).not.toHaveBeenCalled();
    });

    it("is not looked through below the end of a text that ends in the view", () => {
        const probe = vi.spyOn(document, "elementsFromPoint");
        // No verse on the rows that are left: a heading or the like.
        probe.mockImplementation(() => []);
        userScrollsTo(docTop(99) - 100);
        expect(probe.mock.calls.length).toBeGreaterThan(0);
        expect(Math.max(...probe.mock.calls.map(([, y]) => y))).toBeLessThan(100);
    });
});

describe("a new offset at the top, for the toolbar or a full screen", () => {
    it.each([[false, false], [true, false], [false, true]])(
        "moves the text with it once (turned before: %s, after: %s)", async (before, after) => {
            scroll.scrollToId("o-6", {now: true});
            settle();
            const start = topOf(6);
            if (before) turn(800);
            emit("set_offsets", 50, 0, {immediate: true});
            spacer = 50;
            await nextTick();
            await nextTick();
            if (after) turn(800);
            settle();
            expect(topOf(6)).toBe(start + 50);
        });

    it("shows the start of the text at the start of the page, below the offset", async () => {
        emit("set_offsets", 50, 0, {immediate: true});
        spacer = 50;
        await nextTick();
        await nextTick();
        settle();
        expect([window.scrollY, topOf(1)]).toEqual([0, 50]);
    });

    it("moves the text with it once right after a scroll of the reader", async () => {
        scroll.scrollToId("o-2", {now: true});
        settle();
        window.scrollY = docTop(6); // Its scroll event is still to come.
        emit("set_offsets", 50, 0, {immediate: true});
        spacer = 50;
        await nextTick();
        await nextTick();
        expect(topOf(6)).toBe(50);
    });
});
