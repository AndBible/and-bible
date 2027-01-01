// The mark after an uncertain year of the knowledge graph, and the window that it opens.

import {afterEach, beforeEach, describe, expect, it, vi} from "vitest";
import {flushPromises, mount} from "@vue/test-utils";
import {defineComponent, h, provide} from "vue";
import strings from "@/lang/default.yaml";
import KgUncertainYear from "@/components/knowledge-graph/KgUncertainYear.vue";
import {useModal} from "@/composables/modal";
import {emit} from "@/eventbus";
import {androidKey, appSettingsKey, calculatedConfigKey, configKey, modalKey, stringsKey} from "@/types/constants";

let wrapper, modal;
const android = {reportModalState: vi.fn(), reportPressInModal: vi.fn()};

beforeEach(() => {
    vi.clearAllMocks();
    vi.stubGlobal("ResizeObserver", class { observe() {} disconnect() {} });
    vi.stubGlobal("innerHeight", 600);
    document.body.innerHTML = '<div id="modals"></div><a href="#" id="elsewhere">link</a>';
});
afterEach(() => {
    wrapper?.unmount();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
    document.body.innerHTML = "";
});

/** Years with their marks, under the real registry of dialogs. */
function show(years = ["about 1996 BC", "about 1821 BC"], chronology = "ussher") {
    wrapper = mount(defineComponent({
        setup() {
            modal = useModal(android);
            provide(modalKey, modal);
            return () => h("div", years.map(year => h("p", h(KgUncertainYear, {year, chronology}))));
        },
    }), {attachTo: document.body, global: {provide: {
        [androidKey]: android, [appSettingsKey]: {}, [calculatedConfigKey]: {}, [configKey]: {}, [stringsKey]: strings,
    }}});
    return wrapper;
}

const marks = () => wrapper.findAll("button");
const dialogs = () => [...document.querySelectorAll("#modals .modal-content")];
const textOf = selector => dialogs().map(dialog => dialog.querySelector(selector).textContent.trim());
/** Opens one as a reader does, who has the focus at the mark then. */
async function open(index = 0) {
    marks()[index].element.focus();
    await marks()[index].trigger("click");
    await flushPromises();
}
const key = type => {
    const event = new KeyboardEvent(type, {key: "Escape", bubbles: true, cancelable: true});
    document.activeElement.dispatchEvent(event);
    return event;
};

describe("the mark of an uncertain year", () => {
    it("is a button after the year that says in words what it means, and makes no window before it is pressed", () => {
        show();
        expect(wrapper.get("p").text()).toBe("about 1996 BC?");
        const mark = marks()[0];
        expect(mark.attributes()).toMatchObject({
            "type": "button", "aria-label": "year uncertain", "aria-haspopup": "dialog", "aria-expanded": "false",
        });
        expect(mark.get("span").attributes("aria-hidden")).toBe("true");
        expect(document.getElementById("modals").childElementCount).toBe(0);
    });

    it.each([
        ["about 2001–1991 BC", "BC"], ["紀元前一九九六年から紀元前一八二一年", "紀元前一八二一年"], ["1996", "1996"],
    ])("stays on the line of the end of %s", (year, end) => {
        show([year]);
        expect(wrapper.get("bdi").text()).toBe(`${year}?`);
        expect(wrapper.get(".kg-year-end").text()).toMatch(new RegExp(`^${end}\\?$`));
    });

    it.each([
        ["ussher", "The year is uncertain. Years are estimates (Ussher's chronology)."],
        ["reed-count", "The year is uncertain. Years are estimates (reed-count)."], [null, "The year is uncertain."],
    ])("opens a window that explains it, with the chronology %s", async (chronology, expected) => {
        show(undefined, chronology);
        await open();
        expect(textOf(".title")).toEqual(["Uncertain year"]);
        expect(textOf(".modal-body")).toEqual([expected]);
        expect(marks().map(m => m.attributes("aria-expanded"))).toEqual(["true", "false"]);
        expect(wrapper.get("div").text()).not.toContain("estimates");
    });

    it.each([["lower", 290, true], ["upper", 280, false]])("has the window away from a mark in the %s half of the screen, also when a key opens it", async (_half, top, atTop) => {
        show();
        vi.spyOn(marks()[0].element, "getBoundingClientRect").mockReturnValue({top, bottom: top + 30});
        await open();
        expect(dialogs()[0].style.top.includes("--top-offset")).toBe(atTop);
    });

    it("has one window at a time, and keeps its own when pressed again, as a footnote", async () => {
        show();
        await open(0);
        await open(1);
        expect(dialogs()).toHaveLength(1);
        expect(marks().map(m => m.attributes("aria-expanded"))).toEqual(["false", "true"]);
        await open(1);
        expect(dialogs()).toHaveLength(1);
    });

    it("lets no tap on it through to the page, which would close the window again", async () => {
        show();
        const ofPage = vi.fn();
        wrapper.element.addEventListener("click", ofPage);
        await open();
        expect(ofPage).not.toHaveBeenCalled();
    });

    it("gives the focus to the text, for a screen reader to read", async () => {
        show();
        await open();
        expect(document.activeElement.textContent).toContain("The year is uncertain.");
        expect(document.activeElement.tabIndex).toBe(-1);
    });

    const WAYS = {
        "its button": () => dialogs()[0].querySelector("button").click(),
        "Escape": () => key("keyup"),
        "Back of the app": () => emit("close_modals"),
        "a tap outside": () => modal.closeModals(), // which AmbiguousSelection.vue does
    };
    it.each(Object.entries(WAYS))("closes by %s, and the focus is at the mark again", async (_name, close) => {
        show();
        await open(1);
        expect(android.reportModalState.mock.calls).toEqual([[true]]);
        close();
        await flushPromises();
        expect(dialogs()).toEqual([]);
        expect(document.activeElement).toBe(marks()[1].element);
        expect(android.reportModalState.mock.calls).toEqual([[true], [false]]);
    });

    it("does not take the focus from what the reader went to", async () => {
        show();
        await open();
        document.getElementById("elsewhere").focus();
        modal.closeModals();
        await flushPromises();
        expect(document.activeElement.id).toBe("elsewhere");
    });

    it("uses the press of Escape while open only, so that it is not Back too", async () => {
        show();
        marks()[0].element.focus();
        expect(key("keydown").defaultPrevented).toBe(false);
        await open();
        expect(key("keydown").defaultPrevented).toBe(true);
    });

    it("leaves nothing behind when the page goes away while the window is open", async () => {
        const warnings = vi.spyOn(console, "warn");
        show();
        await open();
        wrapper.unmount();
        wrapper = null;
        await flushPromises();
        expect(document.getElementById("modals").childElementCount).toBe(0);
        expect(modal.modalOpen.value).toBe(false);
        expect(key("keydown").defaultPrevented).toBe(false);
        key("keyup");
        emit("close_modals");
        await flushPromises();
        expect(warnings).not.toHaveBeenCalled();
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

    it("shows a text in the year and in the name of the chronology as text", async () => {
        show(["<b>1</b>"], "<i>c</i>");
        await open();
        expect(document.querySelector("b, i")).toBeNull();
    });
});
