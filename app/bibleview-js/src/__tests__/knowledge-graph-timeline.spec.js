// The timeline of the knowledge graph: what its page shows, and how the parts of a long one are read.

import {afterEach, beforeEach, describe, expect, it, vi} from "vitest";
import {flushPromises, mount} from "@vue/test-utils";
import {defineComponent, h, ref} from "vue";
import strings from "@/lang/default.yaml";
import KnowledgeGraphDocument from "@/components/documents/KnowledgeGraphDocument.vue";
import {useScroll} from "@/composables/scroll";
import {emit} from "@/eventbus";
import {androidKey, appSettingsKey, calculatedConfigKey, configKey, stringsKey} from "@/types/constants";
import {kgLink} from "@/utils/knowledge-graph";

const PERSON = {key: "person:x", type: "person", name: "X", summary: null};
const event = (name, values = {}) => ({
    ref: {key: `event:${name}`, type: "event", name, summary: null}, kind: "event", sort: 1, yearFrom: null, yearTo: null,
    timeCertainty: "stated", partCertainty: "stated", book: null, bookName: null, passage: null, ...values,
});
const life = kind => event("x", {ref: PERSON, kind});
const year = (yearFrom, yearTo = yearFrom) => event("e", {yearFrom, yearTo});
const numbered = (from, count) => Array.from({length: count}, (_, i) => event(`e${from + i}`));
const timeline = values => ({
    type: "timeline", scope: null, chronology: null, total: values.items?.length ?? 0, offset: 0, items: [], anchor: null,
    sources: [], ...values,
});

/** The observers of the page. `see()` says that what they watch is near: each tells it only once after `observe()`. */
let observers;
const see = async () => {
    for (const o of observers.filter(o => o.target && !o.told)) {
        o.told = true;
        o.callback([{isIntersecting: true}]);
    }
    await flushPromises();
};

const wrappers = [];
function show(page, {key = "timeline/all", kgTimelineRows = vi.fn(async () => [])} = {}) {
    const wrapper = mount(KnowledgeGraphDocument, {
        props: {document: {id: "1", type: "knowledge-graph", key, page}}, attachTo: document.body,
        global: {provide: {
            [androidKey]: {kgTimelineRows}, [appSettingsKey]: {}, [calculatedConfigKey]: {}, [configKey]: {}, [stringsKey]: strings,
        }},
    });
    wrappers.push(wrapper);
    return wrapper;
}

const text = wrapper => wrapper.text().replace(/\s+/g, " ");
const names = wrapper => wrapper.findAll(".kg-event-text > a").map(a => a.text());
const rows = wrapper => wrapper.findAll(".kg-event").map(text);
/** Reads from [all] as the app does. */
const reader = all => vi.fn(async (_key, offset, limit) => all.slice(offset, offset + limit));

beforeEach(() => {
    observers = [];
    vi.stubGlobal("IntersectionObserver", class {
        constructor(callback, options) { Object.assign(this, {callback, options}); observers.push(this); }
        observe(target) { Object.assign(this, {target, told: false}); }
        disconnect() { this.target = null; }
    });
    vi.spyOn(window, "scrollBy").mockImplementation(() => {});
    vi.spyOn(console, "error");
});
afterEach(() => {
    wrappers.splice(0).forEach(w => w.unmount());
    expect(console.error).not.toHaveBeenCalled();
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
    document.body.innerHTML = "";
});

describe("what a timeline shows", () => {
    it.each([
        [0, 0, "about 1 BC"], [-1999, -1999, "about 2000 BC"], [1, 1, "about AD 1"], [30, 30, "about AD 30"],
        [-2000, -1990, "about 2001–1991 BC"], [30, 33, "about AD 30–33"], [-3, 2, "about 4 BC – AD 2"],
    ])("writes the astronomical years %i to %i as %s", (from, to, expected) => {
        expect(show(timeline({items: [year(from, to)]})).get(".kg-year").text()).toBe(expected);
    });

    it("has no year where the graph has none", () => {
        const wrapper = show(timeline({items: [event("e")]}));
        expect(wrapper.find(".kg-year").exists()).toBe(false);
        expect(rows(wrapper)).toEqual(["e"]);
    });

    it("names the chronology once, and only when there is one", () => {
        const wrapper = show(timeline({chronology: "ussher", items: [year(-10), year(5)].map((y, i) => ({...y, ref: {...y.ref, key: `event:${i}`}}))}));
        expect(text(wrapper).split("Ussher").length).toBe(2);
        expect(text(wrapper)).toContain("Years are estimates (Ussher's chronology)");
        expect(text(show(timeline({items: [event("e")]})))).not.toContain("estimates");
    });

    it("shows a chronology that the app does not know by its own name", () => {
        expect(text(show(timeline({chronology: "constructor", items: [year(1)]})))).toContain("Years are estimates (constructor)");
    });

    const DOUBTFUL_TIME = {timeCertainty: "uncertain"}, DOUBTFUL_PART = {partCertainty: "uncertain"};
    /** The texts beside the name of the only event, and those of the line below it, in the order a screen reader has them. */
    const beside = (item, scope = null) => {
        const wrapper = show(timeline({scope, items: [item]}));
        const below = wrapper.find(".kg-when");
        const all = rows(wrapper)[0];
        const second = below.exists() ? text(below).trim() : "";
        return [all.slice(0, all.length - second.length).trim(), second];
    };

    it("marks a doubtful year beside the year, and not the event", () => {
        const passage = {first: 1, last: 1, osis: "Gen.21.2", name: "Gen 21:2"};
        expect(beside(event("Birth of Isaac", {...DOUBTFUL_TIME, yearFrom: -1895, yearTo: -1895, passage})))
            .toEqual(["Birth of Isaac", "about 1896 BC? Gen 21:2"]);
        expect(beside(event("x", {ref: PERSON, kind: "birth", ...DOUBTFUL_TIME, yearFrom: 1, yearTo: 1}), PERSON))
            .toEqual(["X Birth", "about AD 1?"]);
    });

    it("tells with the mark of which chronology the years are, and has it at doubtful years only", async () => {
        const items = [year(1), event("b", {...DOUBTFUL_TIME, yearFrom: 2, yearTo: 2}), event("c", DOUBTFUL_TIME), event("d", DOUBTFUL_PART)];
        for (const [chronology, expected] of [
            ["ussher", "The year is uncertain. Years are estimates (Ussher's chronology)."], [null, "The year is uncertain."],
        ]) {
            const wrapper = show(timeline({scope: PERSON, chronology, items}));
            expect(wrapper.findAll(".kg-event").map(e => e.find(".kg-doubt").exists())).toEqual([false, true, false, false]);
            await wrapper.get(".kg-doubt").trigger("click");
            expect(wrapper.findAll(".kg-doubt-text").map(text)).toEqual([expected]);
        }
    });

    it("says of an event without a year that its time is doubtful, and not the event", () => {
        expect(beside(event("a", DOUBTFUL_TIME))).toEqual(["a", "time uncertain"]);
    });

    it("marks a doubtful part in an event beside the event, and says what is doubtful", () => {
        const item = event("a", {...DOUBTFUL_PART, yearFrom: 1, yearTo: 1});
        expect(beside(item, PERSON)).toEqual(["a involvement uncertain", "about AD 1"]);
        expect(beside(item, {...PERSON, key: "place:x", type: "place"})).toEqual(["a place uncertain", "about AD 1"]);
    });

    it("marks each of two doubts in its own place", () => {
        expect(beside(event("a", {...DOUBTFUL_PART, ...DOUBTFUL_TIME, yearFrom: 1, yearTo: 1}), PERSON))
            .toEqual(["a involvement uncertain", "about AD 1?"]);
    });

    it("has a hollow dot for either doubt only", () => {
        const items = [event("a", DOUBTFUL_TIME), event("b", DOUBTFUL_PART), event("c"), event("d", {timeCertainty: "inferred", partCertainty: "inferred"})];
        const wrapper = show(timeline({scope: PERSON, items}));
        expect(wrapper.findAll(".kg-event").map(e => e.classes("kg-open-to-doubt"))).toEqual([true, true, false, false]);
        expect(rows(wrapper).slice(2)).toEqual(["c", "d"]);
    });

    it("says which are a birth and a death", () => {
        const wrapper = show(timeline({scope: PERSON, items: [life("birth"), event("e"), life("death")]}));
        expect(rows(wrapper)).toEqual(["X Birth", "e", "X Death"]);
    });

    it("has a heading at each change of book, and the passage as a link with KJVA numbers", () => {
        const of = (name, book) => event(name, {book, bookName: `${book}.`, passage: {first: 1, last: 1, osis: `${book}.1.2`, name: `${book} 1:3`}});
        const wrapper = show(timeline({items: [of("a", "Gen"), event("b"), of("c", "Exod"), of("d", "Gen")]}));
        expect(wrapper.findAll(".kg-timeline h3").map(text)).toEqual(["Gen.", "Exod.", "Gen."]);
        const link = wrapper.get(".kg-passage");
        expect([link.text(), link.attributes("href")]).toEqual(["Gen 1:3", "osis://?osis=Gen.1.2&v11n=KJVA"]);
    });

    it("shows the texts of the graph as text", () => {
        const evil = "<img src=x onerror=alert(1)>";
        const item = event(evil, {book: "Gen", bookName: evil, passage: {first: 1, last: 1, osis: "Gen.1.1", name: evil}, yearFrom: 1, yearTo: 1});
        const wrapper = show(timeline({scope: {...PERSON, name: evil}, chronology: evil, items: [item]}));
        expect(wrapper.find("img").exists()).toBe(false);
        expect(text(wrapper)).toContain(`Events of ${evil}`);
    });

    it("says that there is nothing, and reads nothing", async () => {
        const kgTimelineRows = reader([]);
        const wrapper = show(timeline({scope: PERSON}), {kgTimelineRows});
        await see();
        expect(text(wrapper)).toContain(strings.kgTimelineEmpty);
        expect(wrapper.find(".kg-timeline").exists()).toBe(false);
        expect(kgTimelineRows).not.toHaveBeenCalled();
    });
});

describe("the links of a timeline", () => {
    it("leads back to what it is of, and to each event", () => {
        const back = wrapper => [wrapper.get(".kg-open-page").text(), wrapper.get(".kg-open-page").attributes("href")];
        const wrapper = show(timeline({scope: PERSON, items: [event("a")]}));
        expect(back(wrapper)).toEqual(["Open page", kgLink("entity/person:x")]);
        expect(wrapper.get(".kg-event a").attributes("href")).toBe(kgLink("entity/event:a"));
        const all = show(timeline({items: [event("a")]}));
        expect(back(all)).toEqual(["Open the start page", kgLink("start")]);
        expect([all.get(".kg-kind").text(), text(all.get("h2"))]).toEqual(["Timeline", "Bible Knowledge Graph"]);
    });

    const allEvents = values => {
        const link = show(timeline(values)).findAll("a").find(a => a.text() === "Show all events");
        return link?.attributes("href");
    };

    it("of one entity has its name and leads to all events, at the same event", () => {
        const items = [life("birth"), event("a"), event("b")];
        expect(text(show(timeline({scope: PERSON, items})).get("h2"))).toBe("Events of X");
        expect(allEvents({scope: PERSON, items, anchor: "event:b"})).toBe(kgLink("timeline/all@event:b"));
    });

    it("leads to the first event when it was not opened at one, as all events have no births", () => {
        const items = [life("birth"), event("a"), event("b")];
        expect(allEvents({scope: PERSON, items})).toBe(kgLink("timeline/all@event:a"));
        expect(allEvents({scope: PERSON, items, anchor: "person:x"})).toBe(kgLink("timeline/all@event:a"));
        expect(allEvents({scope: PERSON, items: [life("birth")]})).toBe(kgLink("timeline/all"));
    });

    it("of all events has no such link", () => {
        expect(allEvents({items: [event("a")]})).toBeUndefined();
    });
});

describe("a timeline opened at an event", () => {
    /** Where the page scrolls to when a document of [type] is set up with [jump]. */
    const setupContent = async (jump = {}, type = "knowledge-graph") => {
        wrappers.push(mount(defineComponent({
            setup() {
                useScroll({}, {disableAnimations: true}, ref({topOffset: 0}),
                    {highlightOrdinal: () => {}, resetHighlights: () => {}}, ref(Promise.resolve()), [{type}]);
                return () => h("div", {id: "top"});
            },
        }), {attachTo: document.body}));
        vi.spyOn(window, "scrollTo").mockImplementation(() => {});
        vi.spyOn(Element.prototype, "getBoundingClientRect").mockImplementation(function () {
            return {top: this.classList.contains("kg-anchor") ? 700 : this.classList.contains("target") ? 300 : 0, bottom: 0, left: 0, right: 0, width: 0, height: 0};
        });
        // jsdom has none, and the log of the scroll reads it.
        document.querySelectorAll("#top, .kg-anchor, .target").forEach(e => { e.innerText = ""; e.style.lineHeight = e.style.fontSize = "20px"; });
        emit("setup_content", {jumpToOrdinal: null, jumpToAnchor: null, jumpToId: null, topOffset: 0, bottomOffset: 0, ...jump});
        await flushPromises();
        return window.scrollTo.mock.calls.at(-1)[1];
    };

    it("marks it and scrolls to it when the document is set up", async () => {
        const wrapper = show(timeline({items: [event("a"), event("b"), event("c")], anchor: "event:b"}));
        expect(wrapper.findAll(".kg-anchor").map(text)).toEqual(["b"]);
        expect(wrapper.findAll("[aria-current=true]").map(a => a.text())).toEqual(["b"]);
        expect(await setupContent()).toBe(700);
    });

    it("begins at the top when it has no such event", async () => {
        const wrapper = show(timeline({items: [event("a")]}));
        expect(wrapper.find(".kg-anchor, [aria-current]").exists()).toBe(false);
        expect(await setupContent()).toBe(0);
    });

    it.each([
        ["verse", "o-5", {jumpToOrdinal: 5}], ["anchor", "o-5", {jumpToAnchor: 5}], ["id", "there", {jumpToId: "there"}],
    ])("goes to the %s that was asked for instead", async (_name, id, jump) => {
        show(timeline({items: [event("a"), event("b")], anchor: "event:b"}));
        const target = document.createElement("div");
        Object.assign(target, {id, className: "target"});
        document.body.appendChild(target);
        try {
            expect(await setupContent(jump)).toBe(300);
        } finally {
            target.remove();
        }
    });

    it("is the only document that can say where it opens: the HTML of a module cannot", async () => {
        show(timeline({items: [event("a"), event("b")], anchor: "event:b"}));
        for (const type of ["osis", "bible", "multi", "notes"]) expect(await setupContent({}, type), type).toBe(0);
    });
});

describe("the parts of a long timeline", () => {
    const all = numbered(0, 250);

    it("reads what follows when the end comes near, until it has all", async () => {
        const kgTimelineRows = reader(all);
        const wrapper = show(timeline({total: 250, items: all.slice(0, 100)}), {key: "timeline/all@event:e3", kgTimelineRows});
        expect(kgTimelineRows).not.toHaveBeenCalled();
        await see();
        await see();
        await see();
        expect(kgTimelineRows.mock.calls).toEqual([["timeline/all@event:e3", 100, 100], ["timeline/all@event:e3", 200, 100]]);
        expect(names(wrapper)).toEqual(all.map(i => i.ref.name));
        expect(wrapper.find(".kg-later").exists()).toBe(false);
    });

    it("also counts an end far above the screen as near, where the End key leaves it", () => {
        show(timeline({total: 250, items: all.slice(0, 100)}));
        const [top, , bottom] = observers[0].options.rootMargin.split(" ");
        expect(parseInt(top)).toBeGreaterThan(100000);
        expect(bottom).toBe("100%");
    });

    it("reads a part only once while it is coming", async () => {
        let answer;
        const kgTimelineRows = vi.fn(() => new Promise(resolve => { answer = resolve; }));
        const wrapper = show(timeline({total: 250, items: all.slice(0, 100)}), {kgTimelineRows});
        await see();
        await see();
        await wrapper.get(".kg-later button").trigger("click");
        expect(kgTimelineRows).toHaveBeenCalledOnce();
        expect(wrapper.get(".kg-later button").text()).toBe("Loading…");
        answer(all.slice(100, 200));
        await flushPromises();
        expect(names(wrapper).length).toBe(200);
    });

    it("leaves out what is there already, and goes on after it", async () => {
        const kgTimelineRows = vi.fn(async (_key, offset) => offset === 2 ? [event("e1"), event("e2")] : [event("e3")]);
        const wrapper = show(timeline({total: 5, items: numbered(0, 2)}), {kgTimelineRows});
        await see();
        await see();
        expect(names(wrapper)).toEqual(["e0", "e1", "e2", "e3"]);
        expect(kgTimelineRows.mock.calls.map(c => c[1])).toEqual([2, 4]);
    });

    it.each([
        ["an empty answer", async () => []], ["an error", async () => { throw new Error("no"); }],
    ])("stops after %s although there should be more, and tries again when asked", async (_name, failing) => {
        vi.spyOn(console, "warn").mockImplementation(() => {});
        const kgTimelineRows = vi.fn(failing);
        const wrapper = show(timeline({total: 250, items: all.slice(0, 100)}), {kgTimelineRows});
        await see();
        await see();
        await see();
        expect(kgTimelineRows).toHaveBeenCalledOnce();
        expect(wrapper.get(".kg-later [role=status]").text()).toBe(strings.kgLoadFailed);
        expect(wrapper.get(".kg-later button").text()).toBe("Try again");

        kgTimelineRows.mockImplementation(reader(all));
        await wrapper.get(".kg-later button").trigger("click");
        await flushPromises();
        expect(wrapper.get(".kg-later [role=status]").text()).toBe("");
        await see();
        expect(names(wrapper)).toEqual(all.map(i => i.ref.name));
    });

    it("reads what is earlier when asked, and keeps what was there in its place", async () => {
        const kgTimelineRows = reader(all);
        const wrapper = show(timeline({total: 250, offset: 130, items: all.slice(130, 230), anchor: "event:e180"}), {kgTimelineRows});
        const first = wrapper.get(".kg-event").element;
        // 10 for each event.
        vi.spyOn(wrapper.get(".kg-timeline").element, "getBoundingClientRect")
            .mockImplementation(() => ({bottom: 10 * names(wrapper).length}));
        const more = () => wrapper.get(".kg-earlier button").trigger("click").then(flushPromises);

        expect(wrapper.get(".kg-earlier button").text()).toBe("Show earlier events");
        await more();
        expect(window.scrollBy).toHaveBeenLastCalledWith(0, 1000);
        await more();
        expect(window.scrollBy).toHaveBeenLastCalledWith(0, 300);
        expect(kgTimelineRows.mock.calls.map(c => c.slice(1))).toEqual([[30, 100], [0, 30]]);
        expect(names(wrapper)).toEqual(all.slice(0, 230).map(i => i.ref.name));
        expect(wrapper.find(".kg-earlier").exists()).toBe(false);
        expect(first.isConnected).toBe(true);
        expect(wrapper.get(".kg-anchor").text()).toBe("e180");
    });

    it("reads the earlier events once when its button is tapped twice", async () => {
        const kgTimelineRows = reader(all);
        const wrapper = show(timeline({total: 250, offset: 130, items: all.slice(130, 230)}), {kgTimelineRows});
        const button = wrapper.get(".kg-earlier button");
        button.element.click();
        button.element.click();
        await flushPromises();
        expect(kgTimelineRows.mock.calls.map(c => c.slice(1))).toEqual([[30, 100]]);
        expect(names(wrapper)).toEqual(all.slice(30, 230).map(i => i.ref.name));
    });

    it("leaves the rows of every book in place when earlier ones come, also when they join the first group", async () => {
        const of = (name, book) => event(name, {book, bookName: book});
        const all = [of("z", "Lev"), of("a", "Gen"), of("b", "Exod"), event("c"), of("d", "Exod"), of("e", "Num")];
        const wrapper = show(timeline({total: 6, offset: 3, items: all.slice(3)}), {kgTimelineRows: reader(all)});
        const row = name => wrapper.findAll(".kg-event").find(e => e.text() === name).element;
        const before = [row("d"), row("e")];
        await wrapper.get(".kg-earlier button").trigger("click");
        await flushPromises();
        expect(wrapper.findAll(".kg-timeline h3").map(text)).toEqual(["Lev", "Gen", "Exod", "Num"]);
        expect(names(wrapper)).toEqual(["z", "a", "b", "c", "d", "e"]);
        expect([row("d"), row("e")]).toEqual(before);
        expect(before.every(e => e.isConnected)).toBe(true);
    });

    it("moves the focus from a button to the next event in its direction", async () => {
        const wrapper = show(timeline({total: 250, offset: 100, items: all.slice(100, 200)}), {kgTimelineRows: reader(all)});
        for (const [end, expected] of [[".kg-earlier", "e99"], [".kg-later", "e200"]]) {
            const button = wrapper.get(`${end} button`);
            button.element.focus();
            await button.trigger("click");
            await flushPromises();
            expect(document.activeElement.textContent).toBe(expected);
        }
    });

    it("leaves the focus alone when it is elsewhere", async () => {
        const wrapper = show(timeline({total: 250, items: all.slice(0, 100)}), {kgTimelineRows: reader(all)});
        const link = wrapper.get(".kg-event a").element;
        link.focus();
        await see();
        expect(document.activeElement).toBe(link);
    });

    it("has the buttons also without an observer", async () => {
        vi.stubGlobal("IntersectionObserver", undefined);
        const wrapper = show(timeline({total: 250, items: all.slice(0, 100)}), {kgTimelineRows: reader(all)});
        await wrapper.get(".kg-later button").trigger("click");
        await flushPromises();
        expect(names(wrapper).length).toBe(200);
    });

    it("stops watching when the page goes away", () => {
        show(timeline({total: 250, items: all.slice(0, 100)}));
        expect(observers[0].target).toBeTruthy();
        wrappers.pop().unmount();
        expect(observers[0].target).toBeNull();
    });
});
