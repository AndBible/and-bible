// The mark after an uncertain year of the knowledge graph, and the text that it opens.

import {afterEach, describe, expect, it, vi} from "vitest";
import {mount} from "@vue/test-utils";
import {defineComponent, h, nextTick, provide} from "vue";
import strings from "@/lang/default.yaml";
import KgUncertainYear from "@/components/knowledge-graph/KgUncertainYear.vue";
import {useModal} from "@/composables/modal";
import {emit} from "@/eventbus";
import {androidKey, appSettingsKey, calculatedConfigKey, configKey, modalKey, stringsKey} from "@/types/constants";

let wrapper;
afterEach(() => {
    wrapper?.unmount();
    vi.restoreAllMocks();
});

const android = {reportModalState: vi.fn(), reportPressInModal: vi.fn()};

/** Two years with marks and a link between them, under the real registry of popups. */
function show(years = ["about 1996 BC", "about 1821 BC"]) {
    android.reportModalState.mockClear();
    android.reportPressInModal.mockClear();
    wrapper = mount(defineComponent({
        setup() {
            provide(modalKey, useModal(android));
            return () => h("div", years.flatMap(year => [
                h("p", h(KgUncertainYear, {year, chronology: "ussher"})),
                h("a", {href: "#", onClick: event => { event.preventDefault(); event.stopPropagation(); }}, "link"),
            ]));
        },
    }), {attachTo: document.body, global: {provide: {
        [androidKey]: android, [appSettingsKey]: {}, [calculatedConfigKey]: {}, [configKey]: {}, [stringsKey]: strings,
    }}});
    return wrapper;
}

const marks = () => wrapper.findAll("button");
/** Which of the years have their text open. */
const open = () => wrapper.findAll("p").map(p => p.find(".kg-doubt-text").exists());
const key = type => {
    const event = new KeyboardEvent(type, {key: "Escape", bubbles: true, cancelable: true});
    document.activeElement.dispatchEvent(event);
    return event;
};

describe("the mark of an uncertain year", () => {
    it("is a button after the year that says in words what it means, without being opened", () => {
        show();
        expect(wrapper.get("p").text()).toBe("about 1996 BC?");
        const mark = marks()[0];
        expect(mark.attributes()).toMatchObject({type: "button", "aria-label": "year uncertain", "aria-expanded": "false"});
        expect(mark.get("span").attributes("aria-hidden")).toBe("true");
        expect(open()).toEqual([false, false]);
    });

    it.each([
        ["about 2001–1991 BC", "BC"], ["紀元前一九九六年から紀元前一八二一年", "紀元前一八二一年"], ["1996", "1996"],
    ])("stays on the line of the end of %s", (year, end) => {
        show([year]);
        expect(wrapper.get("bdi").text()).toBe(`${year}?`);
        expect(wrapper.get(".kg-year-end").text()).toMatch(new RegExp(`^${end}\\?$`));
    });

    it("opens its text right after the mark, and closes it when tapped again", async () => {
        show();
        await marks()[0].trigger("click");
        expect(open()).toEqual([true, false]);
        const note = wrapper.get(".kg-doubt-text");
        expect(note.text()).toBe("The year is uncertain. Years are estimates (Ussher's chronology).");
        expect(marks()[0].attributes()).toMatchObject({"aria-expanded": "true", "aria-controls": note.attributes("id")});
        await marks()[0].trigger("click");
        expect(open()).toEqual([false, false]);
    });

    it("has one text open at a time", async () => {
        show();
        await marks()[0].trigger("click");
        await marks()[1].trigger("click");
        expect(open()).toEqual([false, true]);
    });

    it("closes by a tap elsewhere, also by one that goes no further, but not by one on the text", async () => {
        show();
        await marks()[0].trigger("click");
        await wrapper.get(".kg-doubt-text").trigger("click");
        expect(open()).toEqual([true, false]);
        await wrapper.get("a").trigger("click");
        expect(open()).toEqual([false, false]);
    });

    it("closes on Escape, which then is not Back too, and leaves the focus at the mark", async () => {
        show();
        marks()[0].element.focus();
        expect(key("keydown").defaultPrevented).toBe(false);
        key("keyup");
        await marks()[0].trigger("click");
        expect(key("keydown").defaultPrevented).toBe(true);
        await nextTick();
        expect(open()).toEqual([true, false]);
        key("keyup");
        await nextTick();
        expect(open()).toEqual([false, false]);
        expect(document.activeElement).toBe(marks()[0].element);
        expect(key("keydown").defaultPrevented).toBe(false);
    });

    it("closes when the app says Back, which it does only when told that something is open", async () => {
        show();
        await marks()[0].trigger("click");
        expect(android.reportModalState.mock.calls).toEqual([[true]]);
        emit("close_modals");
        await nextTick();
        expect(open()).toEqual([false, false]);
        expect(android.reportModalState).toHaveBeenLastCalledWith(false);
    });

    it("two quick taps on it are no double tap on the page", () => {
        show();
        marks()[0].get("span").element.dispatchEvent(new Event("pointerdown", {bubbles: true}));
        expect(android.reportPressInModal).toHaveBeenLastCalledWith(true);
    });

    it("keeps Space for itself, which otherwise turns the page", () => {
        show();
        const turnsPage = vi.fn();
        document.addEventListener("keydown", turnsPage);
        for (const code of ["Space", "ArrowDown"]) {
            marks()[0].element.dispatchEvent(new KeyboardEvent("keydown", {key: code === "Space" ? " " : code, code, bubbles: true, cancelable: true}));
        }
        document.removeEventListener("keydown", turnsPage);
        expect(turnsPage.mock.calls.map(([event]) => event.code)).toEqual(["ArrowDown"]);
    });

    it("shows a text in the year as text", () => {
        show(["<b>1</b>"]);
        expect(wrapper.find("b").exists()).toBe(false);
    });
});
