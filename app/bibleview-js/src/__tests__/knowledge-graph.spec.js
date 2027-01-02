// The knowledge graph's link and the two ways it is clicked, and the bridge call that gets the rest of a long section.

import {afterEach, beforeEach, describe, expect, it, vi} from "vitest";
import {mount} from "@vue/test-utils";
import {ref} from "vue";
import DOMPurify from "dompurify";
import EditableText from "@/components/EditableText.vue";
import {useAndroid} from "@/composables/android";
import {useConfig} from "@/composables/config";
import {PURIFY_CONFIG} from "@/composables/slot-html-content";
import {appSettingsKey, stringsKey} from "@/types/constants";
import {kgLink} from "@/utils/knowledge-graph";

describe("kgLink", () => {
    // ReadingLinkHandlerTest reads the same text back on the Kotlin side.
    it("encodes the whole key", () => {
        expect(kgLink(`entity/person:a/b &c+d%e "q" '(x)!* ü Αβ #f`)).toBe(
            "ab-kg://open?key=entity%2Fperson%3Aa%2Fb%20%26c%2Bd%25e%20%22q%22%20'(x)!*%20%C3%BC%20%CE%91%CE%B2%20%23f");
    });

    it("stays whole in a sanitised double quoted href", () => {
        const link = kgLink(`entity/a'b"c<d>`);
        const element = document.createElement("div");
        element.innerHTML = DOMPurify.sanitize(`<a href="${link}">x</a>`, PURIFY_CONFIG);
        expect(element.querySelector("a").getAttribute("href")).toBe(link);
    });
});

describe("an ab-kg link in editable text", () => {
    let oldLocation, oldAndroid;

    beforeEach(() => {
        oldLocation = window.location;
        oldAndroid = window.android;
        delete window.location;
        window.location = {assign: vi.fn()};
        window.android = {openExternalLink: vi.fn()};
    });

    afterEach(() => {
        window.location = oldLocation;
        window.android = oldAndroid;
    });

    it("opens inside the app", async () => {
        const wrapper = mount(EditableText, {
            props: {text: `<a href="${kgLink("start")}">x</a>`, contentType: "HTML"},
            global: {provide: {[appSettingsKey]: {}, [stringsKey]: new Proxy({}, {get: (_, key) => String(key)})}},
        });
        await wrapper.find("a").trigger("click");
        expect(window.location.assign).toHaveBeenCalledWith("ab-kg://open?key=start");
        expect(window.android.openExternalLink).not.toHaveBeenCalled();
    });
});

describe("kgRows", () => {
    let oldAndroid, native, android;

    beforeEach(() => {
        oldAndroid = window.android;
        native = {kgRows: vi.fn()};
        window.android = native;
        window.bibleView = {};
        window.bibleViewDebug = {};
        const {config} = useConfig(ref("knowledge-graph"));
        android = useAndroid({bookmarks: ref([])}, config);
    });

    afterEach(() => window.android = oldAndroid);

    async function call(answer) {
        const rows = android.kgRows("entity/person:alef", "mentions", 10, 100);
        const [callId, ...args] = native.kgRows.mock.calls[0];
        expect(args).toEqual(["entity/person:alef", "mentions", 10, 100]);
        window.bibleView.response(callId, answer);
        return rows;
    }

    it("gives the rows of the answer", async () => {
        const items = [{ref: null, verses: null, label: "x", role: null, certainty: "stated", note: null, extra: {}}];
        expect(await call(items)).toEqual(items);
    });

    it("gives an empty list when native failed", async () => {
        expect(await call(null)).toEqual([]);
    });
});

describe.each([
    ["kgTree", ["person:alef", 2, 1, true], {type: "not-found", key: "tree/person:alef"}, null],
    ["kgTimelineRows", ["timeline/all", 100, 500], [{ref: {key: "event:e", type: "event", name: "E", summary: null}}], []],
])("%s", (method, args, answer, failed) => {
    let oldAndroid, native, android;

    beforeEach(() => {
        oldAndroid = window.android;
        native = {[method]: vi.fn()};
        window.android = native;
        window.bibleView = {};
        window.bibleViewDebug = {};
        const {config} = useConfig(ref("knowledge-graph"));
        android = useAndroid({bookmarks: ref([])}, config);
    });

    afterEach(() => window.android = oldAndroid);

    async function call(response) {
        const result = android[method](...args);
        const [callId, ...passed] = native[method].mock.calls[0];
        expect(passed).toEqual(args);
        window.bibleView.response(callId, response);
        return result;
    }

    it("gives the answer", async () => {
        expect(await call(answer)).toEqual(answer);
    });

    it("gives nothing when native failed", async () => {
        expect(await call(null)).toEqual(failed);
    });
});
