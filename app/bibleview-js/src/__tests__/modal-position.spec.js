import {afterEach, beforeEach, describe, expect, it, vi} from "vitest";
import {flushPromises, mount} from "@vue/test-utils";
import {nextTick, reactive} from "vue";
import ModalDialog from "@/components/modals/ModalDialog.vue";
import {androidKey, appSettingsKey, calculatedConfigKey, configKey, modalKey, stringsKey} from "@/types/constants";

const HEIGHT = 140;
const MARGIN = 25;

/**
 * #4436: while iOS shrinks the web view for the keyboard, `innerHeight` is already the new height but `position: fixed`
 * is still laid out against an earlier, taller viewport, and no resize event follows when it catches up. The numbers
 * are the ones measured on an iPad (1092 -> 755, the fixed layout at 879).
 */
describe("popup position when the view is resized", () => {
    let wrapper, fixedViewport, appSettings;
    const content = () => document.querySelector(".modal-content");
    const bottom = () => parseFloat(content().style.top) + HEIGHT;

    function resize(inner, fixed) {
        window.innerHeight = inner;
        fixedViewport = fixed;
        window.dispatchEvent(new Event("resize"));
        return flushPromises();
    }

    beforeEach(() => {
        document.body.innerHTML = '<div id="modals"></div>';
        vi.stubGlobal("innerHeight", 1092);
        vi.stubGlobal("ResizeObserver", class { observe() {} disconnect() {} });
        const realStyle = window.getComputedStyle.bind(window);
        vi.stubGlobal("getComputedStyle", (el, pseudo) => {
            const style = realStyle(el, pseudo);
            return el === content() ? {getPropertyValue: n => n === "--modal-top" ? `${MARGIN}px` : style.getPropertyValue(n)} : style;
        });
        vi.spyOn(HTMLElement.prototype, "offsetHeight", "get").mockReturnValue(HEIGHT);
        // The browser's answer for a box pinned to the bottom: against the viewport the fixed layout uses.
        vi.spyOn(HTMLElement.prototype, "offsetTop", "get").mockImplementation(
            () => fixedViewport - appSettings.bottomOffset - MARGIN - HEIGHT);
        fixedViewport = 1092;
        appSettings = reactive({topOffset: 0, bottomOffset: 20});
        wrapper = mount(ModalDialog, {
            attachTo: document.body,
            props: {wide: true},
            global: {
                provide: {
                    [appSettingsKey]: appSettings, [configKey]: {}, [calculatedConfigKey]: {}, [androidKey]: {},
                    [stringsKey]: {}, [modalKey]: {register() {}},
                },
                stubs: {FontAwesomeIcon: true},
            },
        });
        return flushPromises();
    });

    afterEach(() => {
        wrapper.unmount();
        document.body.innerHTML = "";
        vi.restoreAllMocks();
        vi.unstubAllGlobals();
    });

    it("opens above the bottom offset", () => {
        expect(bottom()).toBe(1092 - 20 - MARGIN);
    });

    it("ends above the bottom of the shrunk view although the fixed layout lags behind", async () => {
        appSettings.bottomOffset = 0;
        await nextTick();
        await resize(757, 879);
        await resize(755, 879);
        expect(bottom()).toBe(755 - MARGIN);
    });

    it("stays above the bottom offset on a pinch-zoomed page", async () => {
        // iOS: innerHeight and the visual viewport shrink with the zoom, fixed boxes keep the layout viewport.
        vi.stubGlobal("visualViewport", {height: 546, scale: 2});
        await resize(546, 1092);
        expect(bottom()).toBe(1092 - 20 - MARGIN);
    });

    it("goes back down when the view gets its height back", async () => {
        await resize(755, 879);
        await resize(1092, 755);
        expect(bottom()).toBe(1092 - 20 - MARGIN);
    });

    // A phone on its side with the keyboard leaves about 100 px.
    it("keeps its header with the close button in a view that is too low for it", async () => {
        appSettings.topOffset = 12;
        await resize(HEIGHT, HEIGHT);
        expect(parseFloat(content().style.top)).toBe(12);
    });

    it("has the low layout only while the visible part of the view is low", async () => {
        const classes = () => ["low", "very-low"].filter(c => content().classList.contains(c));
        await resize(200, 200);
        expect(classes()).toEqual([]);
        appSettings.bottomOffset = 40;
        await flushPromises();
        expect(classes()).toEqual(["low"]);
        await resize(100, 100);
        expect(classes()).toEqual(["low", "very-low"]);
        await resize(1092, 1092);
        expect(classes()).toEqual([]);
        // The largest text needs more than a low view for a line of its own; the toolbar still stays in a view that is not low.
        appSettings.fontSizeMultiplier = 5;
        appSettings.bottomOffset = 0;
        await resize(190, 190);
        expect(classes()).toEqual([]);
    });
});
