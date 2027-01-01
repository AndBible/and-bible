// A knowledge graph page is a structured document of its own type: the broker routes it, and the infinite scroll and
// chapter controls stay off for it.

import {describe, expect, it} from "vitest";
import {mount} from "@vue/test-utils";
import DocumentBroker from "@/components/documents/DocumentBroker.vue";
import KnowledgeGraphDocument from "@/components/documents/KnowledgeGraphDocument.vue";
import {supportsChapterNavigation} from "@/composables/infinite-scroll";

const examples = import.meta.glob("./data/knowledge-graph/*.json", {eager: true, import: "default"});

describe("a knowledge graph document", () => {
    const pages = [...Object.entries(examples), ["a page type of a later version", {type: "not-yet-invented"}]];

    it("has the example pages", () => expect(Object.keys(examples).length).toBeGreaterThan(10));

    it.each(pages)("%s is shown by KnowledgeGraphDocument", (_, page) => {
        const document = {id: "kg-1", type: "knowledge-graph", key: "start", page};
        const wrapper = mount(DocumentBroker, {props: {document}});
        expect(wrapper.findComponent(KnowledgeGraphDocument).exists()).toBe(true);
        expect(wrapper.text()).toBe(page.type);
        expect(supportsChapterNavigation([document])).toBe(false);
    });
});
