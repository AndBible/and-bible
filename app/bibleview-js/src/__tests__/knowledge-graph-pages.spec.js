// The pages of the knowledge graph, from the example pages that the Kotlin code makes and from invented ones.

import {afterEach, beforeEach, describe, expect, it, vi} from "vitest";
import {flushPromises, mount} from "@vue/test-utils";
import strings from "@/lang/default.yaml";
import EntityPage from "@/components/knowledge-graph/EntityPage.vue";
import KgUncertainYear from "@/components/knowledge-graph/KgUncertainYear.vue";
import KnowledgeGraphDocument from "@/components/documents/KnowledgeGraphDocument.vue";
import {androidKey, appSettingsKey, calculatedConfigKey, configKey, stringsKey} from "@/types/constants";
import {kgLink} from "@/utils/knowledge-graph";

const pages = Object.fromEntries(Object.entries(import.meta.glob("./data/knowledge-graph/*.json", {eager: true}))
    .map(([path, module]) => [/([^/]+)\.json$/.exec(path)[1], module.default]));

const item = values => ({ref: null, verses: null, label: null, role: null, certainty: "stated", note: null, extra: {}, ...values});
const person = (name, values) => item({ref: {key: `person:${name}`, type: "person", name, summary: null}, ...values});
const verse = number => item({verses: {first: number, last: number, osis: `Gen.1.${number}`, name: `Gen 1:${number}`}});
const section = (id, items, values) => ({id, items, total: items.length, notes: [], otherYears: [], ...values});
const entity = (entityType, sections, values) => ({
    ...pages.person, key: `${entityType}:x`, entityType, name: "X", mentionBooks: [], sources: [], views: [], sections, ...values,
});
// jsdom has no SVG geometry, and the map library would then try to draw on a canvas.
SVGElement.prototype.createSVGRect ??= () => ({});

const numbers = (from, count) => Array.from({length: count}, (_, i) => from + i);

const provide = android => ({
    [androidKey]: android, [appSettingsKey]: {}, [calculatedConfigKey]: {}, [configKey]: {}, [stringsKey]: strings,
});
const text = wrapper => wrapper.text().replace(/\s+/g, " ");

function show(page, {key = page.key ? `entity/${page.key}` : "the-key", kgRows = vi.fn(async () => [])} = {}) {
    const document = {id: "1", type: "knowledge-graph", key, page};
    const wrapper = mount(KnowledgeGraphDocument, {props: {document}, global: {provide: provide({kgRows, kgBaseMap: async () => null})}});
    return {wrapper, kgRows};
}

// A component that gets what it does not know writes an error.
beforeEach(() => { vi.spyOn(console, "error"); });
afterEach(() => {
    expect(console.error).not.toHaveBeenCalled();
    vi.restoreAllMocks();
});

const headings = wrapper => wrapper.findAll("h3").map(text);
const labels = wrapper => wrapper.findAll(".kg-label").map(text);
const sectionOf = (wrapper, heading) => wrapper.findAll(".kg-section").find(s => s.find("h3").exists() && text(s.get("h3")).startsWith(heading));
/** What is beside a label. */
const valueOf = (wrapper, label) =>
    wrapper.findAll(".kg-grid > div").find((_, i, all) => i > 0 && text(all[i - 1]) === label && all[i - 1].classes("kg-label"));

const PAGE_TYPES = {
    "person": ["Family", "Mentions"],
    "person-with-long-list": ["Family", "Events", "Themes", "Referred to in", "Mentions 13"],
    "person-with-section-note": ["Family", "Mentions"],
    "place": ["Possible locations", "People", "Events", "Main passages", "Mentions"],
    "event": ["Who and what", "Themes", "Referred to in"],
    "journey": ["Who and what"],
    "verses": ["Named here", "Events", "Themes"],
    "choice": ["Possible here"],
    "word": ["Linked to this word"],
    "start": ["Themes"],
    "no-verses": [],
    "not-found": [],
    "unavailable": [],
    // Views
    "tree": [],
    "map": ["Places"],
    "map-of-journey": ["The wandering", "Places", "Not located"],
    "map-of-verses": ["The wandering", "Places", "Not located"],
    "timeline": ["Genesis"],
    "timeline-of-person": ["Genesis"],
};

describe("knowledge graph pages", () => {
    it.each(Object.entries(PAGE_TYPES))("%s has the headings of what it has", (name, expected) => {
        expect(headings(show(pages[name]).wrapper)).toEqual(expected);
    });

    it.each(Object.entries(pages))("%s links every entity that it shows, with no word of the data without a label", (name, page) => {
        const {wrapper} = show(page);
        const hrefs = wrapper.findAll("a").map(a => a.attributes("href"));
        for (const {id, items} of page.sections ?? []) {
            for (const {ref} of items) {
                if (!ref) continue;
                const link = wrapper.findAll("a").find(a => a.attributes("href") === `ab-kg://open?key=${encodeURIComponent(`entity/${ref.key}`)}`);
                expect(link?.text(), `${id}: ${ref.key}`).toBe(ref.name);
            }
        }
        expect(hrefs.every(Boolean)).toBe(true);
        expect(wrapper.text()).not.toMatch(/undefined|null|NaN|kg[A-Z]|%s/);
    });

    it("links verses with their KJVA numbers and shows them with the names of the window's Bible", () => {
        const verses = {first: 19051001, last: 19051001, osis: "Ps.51.1", name: "Ps 51:3"};
        const {wrapper} = show(entity("person", [section("mentions", [item({verses})])]));
        const link = sectionOf(wrapper, "Mentions").get("a");
        expect([link.text(), link.attributes("href")]).toEqual(["Ps 51:3", "osis://?osis=Ps.51.1&v11n=KJVA"]);
    });

    it("has links with any characters in the key", () => {
        const {wrapper} = show(entity("person", [section("members", [item({ref: {key: "person:a/b &ü", type: "person", name: "A", summary: null}})])]));
        expect(wrapper.get("a").attributes("href")).toBe(kgLink("entity/person:a/b &ü"));
    });

    it("shows texts of the data as text", () => {
        const page = entity("person", [section("members", [person("<i>a</i>", {note: "<b>n</b>"})], {notes: ["<u>s</u>"]})], {name: "<b>X</b>", summary: "<script>1</script>"});
        const {wrapper} = show(page);
        expect(wrapper.find("b, i, u, script").exists()).toBe(false);
        expect(text(wrapper)).toContain("<b>X</b>");
    });
});

describe("the sections of an entity page", () => {
    it("shows the first rows of a long section, and all when asked", async () => {
        const all = numbers(1, 12).map(i => person(`P${i}`));
        const kgRows = vi.fn(async (_key, _section, offset) => all.slice(offset));
        const {wrapper} = show(entity("group", [section("members", all.slice(0, 10), {total: 12})]), {kgRows});
        expect(wrapper.findAll(".kg-item").length).toBe(10);
        expect(wrapper.get(".kg-more").text()).toBe("Show all (12)");
        await wrapper.get(".kg-more").trigger("click");
        await flushPromises();
        expect(kgRows).toHaveBeenCalledExactlyOnceWith("entity/group:x", "members", 10, 2);
        expect(wrapper.findAll(".kg-item").map(text)).toEqual(all.map(i => i.ref.name));
        expect(wrapper.find(".kg-more").exists()).toBe(false);
    });

    it("reads in parts what one call cannot give, and can go on after a failure", async () => {
        const all = numbers(0, 520).map(i => person(`P${i}`));
        let fails = false;
        const kgRows = vi.fn(async (_key, _section, offset, limit) => fails ? [] : all.slice(offset, offset + Math.min(limit, 500)));
        const {wrapper} = show(entity("group", [section("members", all.slice(0, 10), {total: 520})]), {kgRows});
        fails = true;
        await wrapper.get(".kg-more").trigger("click");
        await flushPromises();
        expect(wrapper.findAll(".kg-item").length).toBe(10);
        fails = false;
        await wrapper.get(".kg-more").trigger("click");
        await flushPromises();
        expect(kgRows.mock.calls.map(call => call[2])).toEqual([10, 10, 510]);
        expect(wrapper.findAll(".kg-item").length).toBe(520);
    });

    it("reads the mentions of one book when it is opened", async () => {
        const mentionBooks = [{book: "Gen", name: "Gen", count: 11, offset: 0}, {book: "Matt", name: "Mat", count: 2, offset: 11}];
        const kgRows = vi.fn(async (_key, _section, offset, limit) => numbers(offset + 1, limit).map(verse));
        const {wrapper} = show(entity("person", [section("mentions", numbers(1, 10).map(verse), {total: 13})], {mentionBooks}), {kgRows});
        const mentions = sectionOf(wrapper, "Mentions");
        expect(text(mentions)).toBe("Mentions 13");
        await mentions.get("h3 button").trigger("click");
        expect(mentions.findAll("li > button").map(text)).toEqual(["Gen 11", "Mat 2"]);
        expect(kgRows).not.toHaveBeenCalled();
        await mentions.findAll("li > button")[1].trigger("click");
        await flushPromises();
        expect(kgRows).toHaveBeenCalledExactlyOnceWith("entity/person:x", "mentions", 11, 2);
        expect(mentions.findAll("a").map(text)).toEqual(["Gen 1:12", "Gen 1:13"]); // whole, for the book is Mat
    });

    describe("with the mentions of several books", () => {
        const mentionBooks = [{book: "Gen", name: "Gen", count: 11, offset: 0}, {book: "Matt", name: "Mat", count: 2, offset: 11}];
        const page = entity("person", [section("mentions", numbers(1, 10).map(verse), {total: 13})], {mentionBooks});
        const named = name => item({verses: {...verse(1).verses, name}});

        /** The list of books, and a kgRows whose answers the test gives. */
        async function open() {
            const answers = [];
            const kgRows = vi.fn(() => new Promise((resolve, reject) => answers.push({resolve, reject})));
            const {wrapper} = show(page, {kgRows});
            const mentions = sectionOf(wrapper, "Mentions");
            const fold = mentions.get("h3 button");
            await fold.trigger("click");
            const genesis = mentions.findAll("li")[0];
            return {mentions, fold, genesis, book: genesis.get("button"), answers, kgRows};
        }

        it("keeps a book open that is pressed a third time while its rows are read", async () => {
            const {book, genesis, answers, kgRows} = await open();
            for (let i = 0; i < 3; i++) await book.trigger("click");
            expect(book.attributes("aria-expanded")).toBe("true");
            answers[0].resolve(numbers(1, 11).map(verse));
            await flushPromises();
            expect(kgRows).toHaveBeenCalledOnce();
            expect(book.attributes("aria-expanded")).toBe("true");
            expect(genesis.findAll(".kg-item").length).toBe(11);
        });

        it("tells that the rows of a book are being read", async () => {
            const {book, genesis, answers} = await open();
            await book.trigger("click");
            expect(genesis.get(".kg-more").text()).toBe("Loading…");
            answers[0].resolve(numbers(1, 11).map(verse));
            await flushPromises();
            expect(text(genesis)).not.toContain("Loading…");
        });

        it.each([["nothing", answer => answer.resolve([])], ["an error", answer => answer.reject(new Error("no"))]])(
            "tells that a book could not be read and tries again, after %s", async (_, fail) => {
                const {book, genesis, answers} = await open();
                await book.trigger("click");
                fail(answers[0]);
                await flushPromises();
                expect(genesis.get(".kg-failed").text()).toBe(strings.kgLoadFailed);
                expect(genesis.get(".kg-more").text()).toBe("Try again");
                await genesis.get(".kg-more").trigger("click");
                expect(genesis.find(".kg-failed").exists()).toBe(false);
                answers[1].resolve(numbers(1, 11).map(verse));
                await flushPromises();
                expect(genesis.findAll(".kg-item").length).toBe(11);
                expect(genesis.find(".kg-failed").exists()).toBe(false);
            });

        it("keeps the open books and their rows when the section is folded", async () => {
            const {mentions, fold, book, answers, kgRows} = await open();
            await book.trigger("click");
            answers[0].resolve(numbers(1, 11).map(verse));
            await flushPromises();
            await fold.trigger("click");
            expect(mentions.get("ul").element.closest("[style*='display: none']")).not.toBe(null);
            await fold.trigger("click");
            expect(mentions.get("ul").element.closest("[style*='display: none']")).toBe(null);
            expect(mentions.findAll(".kg-item").length).toBe(11);
            expect(kgRows).toHaveBeenCalledOnce();
        });

        it("does not repeat the name of the book, unless the verse has another one", async () => {
            const {book, genesis, answers} = await open();
            await book.trigger("click");
            // Another book in the window's Bible; a name that only begins like it; numbers of another script; one chapter.
            answers[0].resolve(["Gen 1:1", "Gen 1:2-3", "Exo 1:1", "Gene 1:1", "Gen 2 3:4", "Gen", "Gen ١:٢", "Gen 7", "Gen 8:1", "Gen 8:2", "Gen 8:3"].map(named));
            await flushPromises();
            expect(genesis.findAll("a").map(a => a.text())).toEqual(["1:1", "1:2-3", "Exo 1:1", "Gene 1:1", "Gen 2 3:4", "Gen", "١:٢", "7", "8:1", "8:2", "8:3"]);
            expect(genesis.findAll("a")[0].attributes("aria-label")).toBe("Gen 1:1");
            expect(genesis.findAll("a")[0].attributes("href")).toBe("osis://?osis=Gen.1.1&v11n=KJVA");
        });
    });

    it("explains once the mark of the verses that do not have the name", () => {
        const referred = number => ({...verse(number), role: "referred"});
        const {wrapper} = show(entity("person", [section("mentions", [verse(1), referred(2), referred(3)])]));
        expect(text(sectionOf(wrapper, "Mentions"))).toBe(`Mentions Gen 1:1, Gen 1:2°, Gen 1:3°° ${strings.kgReferredMark}`);
    });

    it("offers the rest of a book when only a part could be read", async () => {
        let limit = 4;
        const kgRows = vi.fn(async (_key, _section, offset, count) => numbers(offset + 1, Math.min(count, Math.max(0, limit - offset))).map(verse));
        const {wrapper} = show(entity("person", [section("mentions", numbers(1, 10).map(verse), {total: 12})],
            {mentionBooks: [{book: "Gen", name: "Gen", count: 12, offset: 0}]}), {kgRows});
        await sectionOf(wrapper, "Mentions").get("h3 button").trigger("click");
        await flushPromises();
        expect(wrapper.findAll(".kg-item").length).toBe(4);
        limit = 12;
        await wrapper.get(".kg-more").trigger("click");
        await flushPromises();
        expect(wrapper.findAll(".kg-item").length).toBe(12);
        expect(wrapper.find(".kg-more").exists()).toBe(false);
    });

    it("tells when the rest of a section is being read, and when it could not be", async () => {
        let answer;
        const kgRows = vi.fn(() => new Promise(resolve => { answer = resolve; }));
        const {wrapper} = show(entity("group", [section("members", numbers(1, 10).map(i => person(`P${i}`)), {total: 12})]), {kgRows});
        await wrapper.get(".kg-more").trigger("click");
        expect([wrapper.get(".kg-more").text(), wrapper.get(".kg-more").attributes("disabled")]).toEqual(["Loading…", ""]);
        answer([]);
        await flushPromises();
        expect([wrapper.get(".kg-failed").text(), wrapper.get(".kg-more").text()]).toEqual([strings.kgLoadFailed, "Try again"]);
        await wrapper.get(".kg-more").trigger("click");
        answer([person("P11"), person("P12")]);
        await flushPromises();
        expect(wrapper.findAll(".kg-item").length).toBe(12);
        expect(wrapper.find(".kg-failed, .kg-more").exists()).toBe(false);
    });

    it("marks what is uncertain with a word, and nothing else", () => {
        const {wrapper} = show(entity("person", [section("family.father", [person("A", {certainty: "uncertain"})]),
            section("family.mother", [person("B", {certainty: "inferred"})])]));
        expect(text(valueOf(wrapper, "Father"))).toBe("A uncertain");
        expect(text(valueOf(wrapper, "Mother"))).toBe("B");
        expect(wrapper.findAll(".kg-uncertain").map(text)).toEqual([strings.kgCertainty_uncertain]);
    });

    it("shows each note of a row beneath it, and those of the section at its end", () => {
        const {wrapper} = show(entity("person", [section("family.children", [person("A", {note: "One.\nTwo."}), person("B"), person("C")], {notes: ["Three."]})]));
        const children = valueOf(wrapper, "Children");
        expect(children.findAll("li")[0].findAll(".kg-note").map(text)).toEqual(["One.", "Two."]);
        expect(children.findAll(".kg-note").map(text)).toEqual(["One.", "Two.", "Three."]);
        expect(text(children)).toBe("AOne.Two.B, CThree.");
    });

    it("shows a section that has only a note", () => {
        const {wrapper} = show(entity("person", [section("family.children", [], {notes: ["Others say so."]}), section("themes", [], {notes: ["Nor this."]})]));
        expect(text(valueOf(wrapper, "Children"))).toBe("Others say so.");
        expect(text(sectionOf(wrapper, "Themes"))).toBe("ThemesNor this.");
    });

    it("leaves out unknown sections, and puts known ones that are unusual for the type last", () => {
        const {wrapper} = show(entity("person", [section("locations", [item({label: "Hill"})]), section("no.such", [person("A")]), section("events", [person("B")])]));
        expect(headings(wrapper)).toEqual(["Events", "Possible locations"]);
    });

    it("shows an unknown role as it is, also when it is the name of a property of every object", () => {
        const {wrapper} = show(entity("event", [section("participants", [person("A", {role: "bell-ringer"}), person("B", {role: "constructor"}), person("C", {role: "ancestor"})])]));
        expect(wrapper.findAll(".kg-item").map(text)).toEqual(["A bell-ringer", "B constructor", "C ancestor"]);
    });

    it("takes the words of other sections for any text", () => {
        const roles = ["primary", "near", "referred", "secondary"];
        const {wrapper} = show(entity("event", [section("participants", roles.map(role => person("A", {role})))]));
        expect(wrapper.findAll(".kg-item").map(text)).toEqual(roles.map(role => `A ${role}`));
        const route = [person("A", {role: "origin"}), person("B", {role: "shipwreck"})];
        expect(text(valueOf(show(entity("event", [section("location", route)])).wrapper, "Route"))).toBe("A › B shipwreck");
    });

    it("tells what a passage does with a subject, unless it is about it", () => {
        const items = ["primary", "secondary", "reference"].map((role, i) => person(`E${i}`, {role, verses: verse(1).verses}));
        const {wrapper} = show({...pages.verses, sections: [section("events", items)]});
        expect(wrapper.findAll(".kg-item").map(text)).toEqual(["E0 Gen 1:1", "E1 Gen 1:1 in passing", "E2 Gen 1:1 referred to"]);
    });

    it("shows another entity when it gets another page", async () => {
        const wrapper = mount(EntityPage, {props: {page: entity("person", [section("members", [person("A")])], {key: "a"})}, global: {provide: provide({})}});
        await wrapper.setProps({page: entity("person", [section("members", [person("B")])], {key: "b"})});
        expect(wrapper.findAll(".kg-item").map(text)).toEqual(["B"]);
    });

    it("puts places under what happened there", () => {
        const {wrapper} = show(entity("person", [section("places", [person("A", {role: "born-in"}), person("B", {role: "lived-in"}), person("C", {role: "lived-in"})])]));
        expect([text(valueOf(wrapper, "Born")), text(valueOf(wrapper, "Lived"))]).toEqual(["A", "B, C"]);
    });

    it("tells one place of an event from a route", () => {
        const places = [person("A", {role: "origin"}), person("B", {role: "waypoint"}), person("A", {role: "destination"})];
        expect(text(valueOf(show(entity("event", [section("location", places)])).wrapper, "Route"))).toBe("A › B › A");
        expect(text(valueOf(show(entity("event", [section("location", [person("A")])])).wrapper, "Place"))).toBe("A");
        expect(text(valueOf(show(entity("event", [section("location", places.slice(0, 1))])).wrapper, "From"))).toBe("A");
    });

    it("has every step of a route, also beside a note", () => {
        const places = [person("A", {role: "origin"}), person("B", {role: "waypoint", note: "Or D."}), person("C", {role: "destination"})];
        const route = valueOf(show(entity("event", [section("location", places)])).wrapper, "Route");
        expect(route.findAll("li").map(text)).toEqual(["A", "› BOr D.", "› C"]);
    });

    it("gives the position of a place and how sure it is", () => {
        const {wrapper} = show(pages.place);
        expect(sectionOf(wrapper, "Possible").findAll("li").map(text))
            .toEqual(["North mound 10.500, 20.250 confidence 80 %", "South mound 10.250, 20.750 confidence 30 % uncertain"]);
    });
});

describe("years", () => {
    const time = (rows, otherYears = []) => show(entity("person", [section("time",
        rows.map(([role, from, to, chronology, certainty = "stated"]) => item({role, certainty, extra: {yearFrom: String(from), yearTo: String(to), ...(chronology && {chronology})}})),
        {otherYears: otherYears.map(([role, yearFrom, yearTo, chronology]) => ({role, yearFrom, yearTo, chronology}))})])).wrapper;

    it.each([
        [-1999, -1999, "about 2000 BC"],
        [0, 0, "about 1 BC"],
        [1, 1, "about AD 1"],
        [-1896, -1895, "about 1897–1896 BC"],
        [46, 48, "about AD 46–48"],
        [-3, 2, "about 4 BC – AD 2"],
    ])("%i to %i is %s", (from, to, expected) => {
        expect(text(valueOf(time([["birth", from, to, null]]), "Birth"))).toBe(expected);
    });

    it("names the chronology, with a label when there is one", () => {
        const wrapper = time([["birth", -1, -1, "ussher"], ["death", 5, 5, "reed-count"]]);
        expect(text(valueOf(wrapper, "Birth"))).toBe("about 2 BC (Ussher's chronology)");
        expect(text(valueOf(wrapper, "Death"))).toBe("about AD 5 (reed-count)");
    });

    it("has the mark of an uncertain year, which also tells of the chronology, in the place of both after the year", () => {
        const wrapper = time([["birth", -1995, -1995, "ussher", "uncertain"], ["death", -1820, -1820, "ussher", "inferred"]]);
        expect(text(valueOf(wrapper, "Birth"))).toBe("about 1996 BC?");
        expect(valueOf(wrapper, "Birth").get("button").attributes("aria-label")).toBe("year uncertain");
        expect(valueOf(wrapper, "Birth").getComponent(KgUncertainYear).props("chronology")).toBe("ussher");
        expect(text(valueOf(wrapper, "Death"))).toBe("about 1821 BC (Ussher's chronology)");
        expect(valueOf(wrapper, "Death").find("button").exists()).toBe(false);
        expect(wrapper.find(".kg-uncertain").exists()).toBe(false);
    });

    it("keeps the chronologies after uncertain years that only they tell apart", () => {
        const wrapper = time([["birth", -1, -1, "a", "uncertain"], ["birth", -5, -5, "b", "uncertain"], ["death", 5, 5, "a", "uncertain"]]);
        expect(text(valueOf(wrapper, "Birth"))).toBe("about 2 BC (a)?about 6 BC (b)?");
        expect(text(valueOf(wrapper, "Death"))).toBe("about AD 5?");
    });

    it("takes the order of the words from the translation", () => {
        const translated = {...strings, kgAboutIn: "%2$s: %1$s", kgYearsBcToAd: "AD %2$s from BC %1$s"};
        const page = entity("person", [section("time", [item({role: "birth", extra: {yearFrom: "-3", yearTo: "2", chronology: "ussher"}})])]);
        const wrapper = mount(EntityPage, {props: {page}, global: {provide: {...provide({}), [stringsKey]: translated}}});
        expect(text(valueOf(wrapper, "Birth"))).toBe("Ussher's chronology: AD 2 from BC 4");
    });

    it("shows years of others as a remark beside those of the same kind", () => {
        const wrapper = time([["birth", -1, -1, "ussher"]], [["birth", -5, -5, "a"], ["birth", -6, -6, null], ["death", 9, 9, "b"]]);
        expect(valueOf(wrapper, "Birth").get(".kg-note").text()).toBe("Others: about 6 BC (a); about 7 BC");
        expect(text(valueOf(wrapper, "Death"))).toBe("Others: about AD 9 (b)");
    });
});

describe("the top of an entity page", () => {
    it("has the names in the original languages with their direction, and leads to the dictionary", () => {
        const {wrapper} = show(pages["person-with-long-list"]);
        expect(wrapper.findAll(".kg-names bdi").map(n => [n.text(), n.attributes("lang"), n.attributes("dir")]))
            .toEqual([["אלף", "he", "rtl"], ["אלפון", "he", "rtl"]]);
        expect(text(valueOf(wrapper, "Also called"))).toBe("Alfon");
        expect(valueOf(wrapper, "Dictionary").findAll("a").map(a => [a.text(), a.attributes("href")]))
            .toEqual([["H9001", "ab-w://?strong=H9001"], ["H9002", "ab-w://?strong=H9002"]]);
    });

    it("has the first of many names and numbers, and all when asked", async () => {
        const originalNames = numbers(1, 14).map(i => ({name: `ש${i}`, lang: "he", kind: "alias", strong: `H${i}`}));
        const aliases = numbers(1, 11).map(i => ({name: `Alias${i}`, lang: "en", kind: "alias", strong: null}));
        const {wrapper} = show(entity("place", [], {originalNames, aliases}));
        const all = {"Also called": aliases.map(a => a.name), "Dictionary": originalNames.map(n => n.strong)};
        for (const [label, words] of Object.entries(all)) {
            const value = valueOf(wrapper, label);
            expect(text(value)).toBe(`${words.slice(0, 5).join(", ")} Show all (${words.length})`);
            await value.get("button").trigger("click");
            expect(text(value)).toBe(words.join(", "));
        }
        expect(wrapper.findAll(".kg-names bdi").length).toBe(5);
        await wrapper.get(".kg-names button").trigger("click");
        expect(wrapper.findAll(".kg-names bdi").length).toBe(14);
    });

    it("does not hide one name behind a button", () => {
        const aliases = numbers(1, 6).map(i => ({name: `Alias${i}`, lang: "en", kind: "alias", strong: null}));
        expect(text(valueOf(show(entity("place", [], {aliases})).wrapper, "Also called"))).toBe(aliases.map(a => a.name).join(", "));
    });

    it("has the facts that the app has a label for, with the other values once", () => {
        const fact = (key, value, values) => ({key, value, certainty: "stated", alternatives: [], ...values});
        const {wrapper} = show(entity("person", [], {facts: [
            fact("tribe", "Levi", {alternatives: ["Dan", "Gad"]}), fact("tribe", "Judah", {certainty: "uncertain", alternatives: ["Dan", "Gad"]}),
            fact("shoe-size", "44"),
        ]}));
        expect(labels(wrapper)).toEqual(["Tribe"]);
        expect(text(valueOf(wrapper, "Tribe"))).toBe("Levi, Judah uncertainOthers: Dan, Gad");
    });

    it("leads up from a theme on every path, and does not repeat the wider theme", () => {
        const ref = name => ({key: `theme:${name}`, type: "theme", name, summary: null});
        const broader = section("broader", [item({ref: ref("B")}), item({ref: ref("C")})]);
        const themePaths = [[ref("A"), ref("B")], [ref("C")]];
        const {wrapper} = show(entity("theme", [broader], {themePaths}));
        expect(wrapper.findAll(".kg-path").map(text)).toEqual(["Themes › A › B", "Themes › C"]);
        expect(wrapper.get(".kg-path a").attributes("href")).toBe("ab-kg://open?key=start");
        expect(labels(wrapper)).toEqual([]);
        const uncertain = {...broader, items: [broader.items[0], {...broader.items[1], certainty: "uncertain"}]};
        expect(labels(show(entity("theme", [uncertain], {themePaths})).wrapper)).toEqual(["Wider themes"]);
    });
});

describe("the short form of an entity page", () => {
    const short = (page, kgRows = vi.fn()) => mount(EntityPage, {props: {page, compact: true}, global: {provide: provide({kgRows})}});

    it("has the family, the number of mentions and a link to the page, and no other section", () => {
        const wrapper = short(pages["person-with-long-list"]);
        expect(headings(wrapper)).toEqual(["Events"]);
        expect(labels(wrapper)).toEqual(["Father", "Mother", "Siblings"]);
        expect(text(wrapper)).toContain("Mentions: 13");
        expect(text(wrapper)).not.toContain("Gen 1:1");
        const link = wrapper.get(".kg-open-page");
        expect([link.text(), link.attributes("href")]).toEqual(["Open page", kgLink("entity/person:alef")]);
    });

    it("has the first three events and tells how many there are", () => {
        const wrapper = short(entity("person", [section("events", numbers(1, 5).map(i => person(`E${i}`)), {total: 21})]));
        expect(wrapper.findAll("li").map(text)).toEqual(["E1", "E2", "E3"]);
        expect(headings(wrapper)).toEqual(["Events 3 of 21"]);
        expect(wrapper.find(".kg-more").exists()).toBe(false);
    });

    it("has no number beside events that are all there", () => {
        expect(headings(short(entity("person", [section("events", [person("A"), person("B"), person("C")])])))).toEqual(["Events"]);
    });

    it("leaves the sources to the page that it links to", () => {
        const wrapper = short(pages.person);
        expect(pages.person.sources.length).toBeGreaterThan(0);
        expect(wrapper.find(".kg-sources").exists()).toBe(false);
        expect(wrapper.get(".kg-open-page").attributes("href")).toBe(kgLink(`entity/${pages.person.key}`));
    });
});

describe("the other pages", () => {
    it("groups what verses name by type, after reading the rest", async () => {
        const types = ["event", "group", "person", "person", "place"];
        const all = numbers(0, 12).map(i => item({ref: {key: `k${i}`, type: types[i % 5], name: `N${i}`, summary: null}}));
        const kgRows = vi.fn(async (_key, _section, offset) => all.slice(offset));
        const page = {...pages.verses, sections: [section("named", all.slice(0, 10), {total: 12})]};
        const {wrapper} = show(page, {key: "verse/1-2", kgRows});
        expect(labels(wrapper)).toEqual([]);
        await flushPromises();
        expect(kgRows).toHaveBeenCalledExactlyOnceWith("verse/1-2", "named", 10, 2);
        expect(labels(wrapper)).toEqual(["People", "Groups", "Places", "Events"]);
        expect(text(valueOf(wrapper, "Groups"))).toBe("N1, N6, N11");
    });

    it("shows the first of them when the rest cannot be read", async () => {
        const page = {...pages.verses, sections: [section("named", numbers(0, 10).map(i => person(`P${i}`)), {total: 12})]};
        const {wrapper} = show(page);
        await flushPromises();
        expect(labels(wrapper)).toEqual([]);
        expect(wrapper.findAll(".kg-item").length).toBe(10);
        expect([wrapper.get(".kg-failed").text(), wrapper.get(".kg-more").text()]).toEqual([strings.kgLoadFailed, "Try again"]);
    });

    it("groups them when a second try reads the rest", async () => {
        const all = numbers(0, 12).map(i => person(`P${i}`));
        const kgRows = vi.fn(async (_key, _section, offset) => all.slice(offset)).mockResolvedValueOnce([]);
        const {wrapper} = show({...pages.verses, sections: [section("named", all.slice(0, 10), {total: 12})]}, {kgRows});
        await flushPromises();
        await wrapper.get(".kg-more").trigger("click");
        await flushPromises();
        expect(labels(wrapper)).toEqual(["People"]);
        expect(wrapper.findAll(".kg-item").length).toBe(12);
        expect(wrapper.find(".kg-failed").exists()).toBe(false);
    });

    it("shows the passage of a theme and whether it is uncertain", () => {
        const theme = (name, number, values) => item({ref: {key: `theme:${name}`, type: "theme", name, summary: null}, verses: verse(number).verses, ...values});
        const {wrapper} = show({...pages.verses, sections: [section("themes", [theme("Hope", 3, {role: "primary"}), theme("Trust", 4, {role: "secondary", certainty: "uncertain"})])]});
        expect(wrapper.findAll(".kg-item").map(text)).toEqual(["Hope Gen 1:3", "Trust Gen 1:4 in passing uncertain"]);
    });

    it("says when there is nothing about the verses", () => {
        expect(text(show({...pages.verses, sections: []}).wrapper)).toContain(strings.kgNothingHere);
        expect(text(show(pages["no-verses"]).wrapper)).toContain(strings.kgNothingHere);
    });

    it("lists every candidate with its summary", () => {
        const {wrapper} = show(pages.choice);
        expect(text(wrapper)).toContain(strings.kgChoiceSeveral);
        const {items} = pages.choice.sections[0];
        expect(items.length).toBe(2);
        expect(wrapper.findAll("li .kg-summary").map(text)).toEqual(items.map(({ref}) => ref.summary));
        expect(text(wrapper.findAll("li")[1])).toContain("mentions: 5 uncertain");
    });

    it("leads to the start page from a page that the graph does not have, but not without a graph", () => {
        expect(show(pages["not-found"]).wrapper.findAll("a").map(a => a.attributes("href"))).toEqual([kgLink("start")]);
        expect(show(pages.unavailable).wrapper.findAll("a")).toEqual([]);
    });

    it("has the credit, licence and address of every source", async () => {
        const {wrapper} = show(pages.person);
        await wrapper.get(".kg-sources button").trigger("click");
        for (const {title, licence, attribution} of pages.person.sources) {
            for (const part of [title, licence, attribution]) expect(text(wrapper.get(".kg-sources"))).toContain(part);
        }
        expect(wrapper.findAll(".kg-sources a").map(a => a.attributes("href"))).toEqual(["https://example.org/almanac"]);
    });
});
