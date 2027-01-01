/*
 * Copyright (c) 2020-2026 Martin Denham, Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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

import {computed, nextTick, ref, Ref, watch} from "vue";
import {setupEventBusListener} from "@/eventbus";
import {isInViewport, setupWindowEventListener, waitNextAnimationFrame} from "@/utils";
import {AppSettings, CalculatedConfig, Config} from "@/composables/config";
import {useOrdinalHighlight} from "@/composables/ordinal-highlight";
import {Nullable} from "@/types/common";
import {BaseDocument} from "@/types/documents";
import {documentEpoch} from "@/bridge/document-generation";

export type UseScroll = ReturnType<typeof useScroll>;

export function useScroll(
    config: Config,
    appSettings: AppSettings,
    calculatedConfig: CalculatedConfig,
    highlight: ReturnType<typeof useOrdinalHighlight>,
    documentPromise: Ref<Promise<void> | null>,
    /** What is shown. */
    documents: readonly BaseDocument[] = [],
) {
    const {highlightOrdinal, resetHighlights} = highlight;
    const currentScrollAnimation = ref<number | null>(null);
    const isScrolling = computed(() => currentScrollAnimation.value != null)
    // Window position right after our last programmatic scroll. A scroll event at any other
    // position was made by the user (see the scroll anchor below).
    let lastProgrammaticScrollY: number | null = null;

    function scrollWindowTo(y: number) {
        window.scrollTo(0, y);
        lastProgrammaticScrollY = window.scrollY;
    }

    const touchStartHandler = () => stopScrolling();

    watch(isScrolling, v => {
        if (v) {
            document.addEventListener("touchstart", touchStartHandler)
        } else {
            document.removeEventListener("touchstart", touchStartHandler)
        }
    }, {flush: 'sync'});

    function setToolbarOffset(
        topOffset: number,
        bottomOffset: number,
        {doNotScroll = false, immediate = false, imeOpen = false} = {}
    ) {
        console.log("setToolbarOffset", {topOffset, bottomOffset, doNotScroll, immediate, imeOpen});
        const diff = appSettings.topOffset - topOffset;
        appSettings.topOffset = topOffset;
        appSettings.bottomOffset = bottomOffset;
        appSettings.imeOpen = imeOpen;
        const delay = immediate ? 0 : 500;

        if (diff !== 0 && !doNotScroll) {
            doScrolling(window.scrollY + diff, delay)
        }
    }

    function stopScrolling(nullify = true) {
        console.log("stopScrolling!");
        if (currentScrollAnimation.value != null) {
            window.cancelAnimationFrame(currentScrollAnimation.value);
            if (nullify) {
                currentScrollAnimation.value = null;
            } else {
                currentScrollAnimation.value = -1;
            }
            console.log("Animation ends");
        }
    }

    // An instant scroll marks the state as scrolling (-1) so the verse notifier ignores the scroll
    // event it causes, and then clears that mark. Without the clear, an instant scroll that interrupts
    // an animation left isScrolling true until the next touch, freezing the title bar verse for
    // keyboard, volume key and wheel scrolling (#3697).
    function settleInstantScroll() {
        setTimeout(() => {
            if (currentScrollAnimation.value === -1) {
                currentScrollAnimation.value = null;
            }
        }, 100);
    }

    function doScrolling(elementY: number, duration = 1000) {
        console.log("doScrolling", elementY, duration);
        const noScrolling = duration === 0 || appSettings.disableAnimations;
        stopScrolling(!noScrolling);
        const startingY = window.scrollY;
        const diff = elementY - startingY;
        let start: number;

        if (noScrolling) {
            scrollWindowTo(elementY);
            if (currentScrollAnimation.value === -1) settleInstantScroll();
            return;
        }

        // Bootstrap our animation - it will get called right before next frame shall be rendered.
        console.log("Animation starts");
        currentScrollAnimation.value = window.requestAnimationFrame(function step(timestamp) {
            if (!start) start = timestamp;
            // Elapsed milliseconds since start of scrolling.
            const time = timestamp - start;
            // Get percent of completion in range [0, 1].
            const percent = Math.min(time / duration, 1);

            scrollWindowTo(startingY + diff * percent);

            // Proceed with animation as long as we wanted it to.
            if (time < duration) {
                currentScrollAnimation.value = window.requestAnimationFrame(step);
            } else {
                stopScrolling();
            }
        })
    }

    function attributesToString(elem: HTMLElement) {
        try {
            let result = "";
            for (const attr of elem.attributes) {
                result += `${attr.name}: ${attr.value}, `
            }
            return `[${elem.tagName} ${result} (${elem.innerText.slice(0, 50)}...)]`;
        } catch (e) {
            console.error("attributesToString fails", e);
            return `[${elem.tagName} (${elem.innerText.slice(0, 50)}...)]`;
        }
    }

    function scrollToId(
        toId: Nullable<string>,
        {
            onlyIfInvisible = false,
            now = false,
            highlight = false,
            ordinalStart = null,
            ordinalEnd = null,
            force = false,
            duration,
            bookInitials,
            osisRef,
        }: Partial<{
            onlyIfInvisible: boolean,
            now: boolean,
            highlight: boolean,
            ordinalStart: Nullable<number>,
            ordinalEnd: Nullable<number>,
            force: boolean,
            duration?: number,
            bookInitials?: string,
            osisRef?: string
        }> = {}) {
        console.log("scrollToId", {toId, now, highlight, force, duration, ordinalStart, ordinalEnd});
        if (appSettings.disableAnimations) {
            now = true;
        }
        stopScrolling();
        if (highlight && ordinalStart) {
            resetHighlights();
            if (!ordinalEnd) {
                ordinalEnd = ordinalStart;
            }
            for (let ordinal = ordinalStart; ordinal <= ordinalEnd; ordinal++) {
                highlightOrdinal(ordinal, bookInitials, osisRef);
            }
        }
        // Multi-reference source ordinals repeat across fragments; prefer their local anchor.
        const multiOrdinal = toId?.match(/^o-(\d+)$/)?.[1];
        let toElement = (multiOrdinal
            ? document.querySelector<HTMLElement>(`[data-multi-root] [data-scroll-ordinal="${multiOrdinal}"]`)
            : null) ?? (toId ? document.getElementById(toId) : null);
        if (onlyIfInvisible && toElement && isInViewport(toElement)) return;

        if (force && toElement == null) {
            toElement = document.getElementById("top")
        }

        if (toElement != null) {
            // Compare's heading anchor represents the page top, including the space above the heading.
            const isCompareTop = toElement.hasAttribute("data-multi-heading");
            const elementTop = isCompareTop ? 0 : toElement.getBoundingClientRect().top + window.scrollY;
            if (Math.abs(elementTop - window.scrollY) > 800 / window.devicePixelRatio) {
                now = true;
            }
            let targetY = elementTop;
            if (!isCompareTop) {
                const style = window.getComputedStyle(toElement);
                const lineHeight = parseFloat(style.getPropertyValue('line-height'));
                const fontSize = parseFloat(style.getPropertyValue('font-size'));
                const delta = calculatedConfig.value.topOffset + 0.5 * (lineHeight - fontSize);
                targetY -= delta;
            }
            console.log("Scrolling to", toElement, attributesToString(toElement), targetY);
            if (now) {
                currentScrollAnimation.value = -1;
                scrollWindowTo(targetY);
                settleInstantScroll();
            } else {
                doScrolling(targetY, duration);
            }
        }
    }

    /**
     * Resolves once the view has a real size. The desktop off-screen pane is a 1 x 1 view until it is laid out: a document set up before that lays out one word per line, and a scroll to a verse there
     * lands thousands of pixels down, past the verse (or in the bottom padding, a blank page) once the view gets its size
     * (#4026). The scroll waits for the first resize to a usable size instead.
     */
    function waitForUsableViewport(): Promise<void> {
        const usable = () => window.innerWidth > 1 && window.innerHeight > 1;
        if (usable()) return Promise.resolve();
        console.log("setupContent: waiting for the view to get its size", window.innerWidth, window.innerHeight);
        return new Promise(resolve => {
            const onResize = () => {
                if (!usable()) return;
                window.removeEventListener("resize", onResize);
                resolve();
            };
            window.addEventListener("resize", onResize);
        });
    }

    const scrollY = ref<number>(0);
    setupWindowEventListener('scroll', () => scrollY.value = window.scrollY);

    async function setupContent(
        {
            jumpToOrdinal = null,
            jumpToAnchor = null,
            jumpToId = null,
            topOffset,
            bottomOffset,
            ordinalStart = null,
            ordinalEnd = null,
            highlight = false,
            bookInitials = null,
            osisRef = null,
        }: {
            jumpToOrdinal: Nullable<number>,
            jumpToAnchor: Nullable<number>,
            jumpToId: Nullable<string>,
            topOffset: number,
            bottomOffset: number,
            ordinalStart?: Nullable<number>,
            ordinalEnd?: Nullable<number>,
            highlight?: boolean,
            bookInitials?: Nullable<string>,
            osisRef?: Nullable<string>,
        }) {
        // This setup belongs to the document added just before it; it stops if that one is replaced meanwhile (#3975).
        const epoch = documentEpoch();
        await documentPromise.value;
        if (epoch !== documentEpoch()) return;
        console.log(`setupContent`, jumpToOrdinal, jumpToAnchor, topOffset);

        setToolbarOffset(topOffset, bottomOffset, {immediate: true, doNotScroll: true});

        await nextTick(); // Do scrolling only after view has been settled (fonts etc)
        if (epoch !== documentEpoch()) return;
        // A scroll computed for a placeholder view is wrong for the real one (#4026).
        await waitForUsableViewport();
        if (epoch !== documentEpoch()) return;

        if (jumpToOrdinal != null) {
            scrollToId(`o-${jumpToOrdinal}`, {now: true, force: true});
        } else if (jumpToAnchor !== null) {
            scrollToId(`o-${jumpToAnchor}`, {now: true, force: true, highlight, ordinalStart, ordinalEnd, bookInitials: bookInitials ?? undefined, osisRef: osisRef ?? undefined});
        } else if (jumpToId !== null) {
            scrollToId(jumpToId, {now: true, force: true});
        } else {
            // The timeline of the knowledge graph says where it opens. Others cannot: the HTML of a module could do it too.
            const opensAt = documents[0]?.type === "knowledge-graph"
                ? document.querySelector("[data-opens-here]")?.id ?? null : null;
            console.log("scrolling to beginning of document, or where it opens (now)", opensAt);
            scrollToId(opensAt, {now: true, force: true});
        }

        console.log("Content is set ready!");
    }

    setupEventBusListener("set_offsets", setToolbarOffset)
    setupEventBusListener("scroll_to_verse", scrollToId)
    setupEventBusListener("setup_content", setupContent)

    // Scroll anchor: keeps a tapped link visible when the viewport shrinks right after the tap
    // (e.g. the links window opens below this window, #3043). The link itself is the anchor, not its
    // whole verse: a long verse can stay partly visible while the link at its end is hidden. The
    // anchor lives for a short time window and survives several resize events, as the split can
    // settle in more than one layout pass.
    let scrollAnchorElement: HTMLElement | null = null;
    let scrollAnchorFallback: HTMLElement | null = null;
    let scrollAnchorCleanupTimeout: ReturnType<typeof setTimeout> | null = null;

    function clearScrollAnchor() {
        scrollAnchorElement = null;
        scrollAnchorFallback = null;
        if (scrollAnchorCleanupTimeout) {
            clearTimeout(scrollAnchorCleanupTimeout);
            scrollAnchorCleanupTimeout = null;
        }
    }

    function setScrollAnchor(element: HTMLElement) {
        clearScrollAnchor();
        scrollAnchorElement = element;
        // Used if the tapped element is re-rendered away before the resize arrives.
        scrollAnchorFallback = element.closest('.ordinal') as HTMLElement | null;
        scrollAnchorCleanupTimeout = setTimeout(clearScrollAnchor, 3000);
    }

    function currentScrollAnchor(): HTMLElement | null {
        if (scrollAnchorElement?.isConnected) return scrollAnchorElement;
        if (scrollAnchorFallback?.isConnected) return scrollAnchorFallback;
        return null;
    }

    setupEventBusListener("set_scroll_anchor", setScrollAnchor);

    // The user taking over (touch, wheel, or a scroll we did not make) ends the anchor, so a later
    // resize does not yank the view back. The tap itself sets the anchor on click, after touchstart.
    setupWindowEventListener('touchstart', clearScrollAnchor, {passive: true});
    setupWindowEventListener('wheel', clearScrollAnchor, {passive: true});
    setupWindowEventListener('scroll', () => {
        if (scrollAnchorCleanupTimeout !== null && window.scrollY !== lastProgrammaticScrollY) {
            clearScrollAnchor();
        }
    });

    setupWindowEventListener('resize', async () => {
        if (!scrollAnchorElement) return;
        await waitNextAnimationFrame();
        const anchor = currentScrollAnchor();
        if (!anchor) return;
        const rect = anchor.getBoundingClientRect();
        const viewTop = calculatedConfig.value.topOffset;
        const viewBottom = window.innerHeight - appSettings.bottomOffset;
        const fitsInView = rect.top >= viewTop && rect.bottom <= viewBottom;
        // An anchor taller than the view cannot fit; once any part of it is in view it counts as
        // visible, instead of being re-scrolled on every resize.
        const tallAndOverlapping = rect.height > viewBottom - viewTop
            && rect.bottom > viewTop && rect.top < viewBottom;
        if (fitsInView || tallAndOverlapping) return;

        // Our own animation would fight the anchor scroll; the anchor wins.
        if (isScrolling.value) stopScrolling();
        const elementTop = rect.top + window.scrollY;
        const targetY = elementTop - viewTop - (viewBottom - viewTop) / 3;
        scrollWindowTo(Math.max(0, targetY));
    });

    return {scrollToId, isScrolling, doScrolling, scrollY}
}

