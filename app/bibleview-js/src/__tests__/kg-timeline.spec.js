import {describe, expect, it} from "vitest";
import {groupByBook} from "@/utils/kg-timeline";

const item = (name, book) => ({ref: {key: name}, kind: "event", book, bookName: book && `${book}.`});
const grouped = items => groupByBook(items).map(({book, bookName, items}) => [book, bookName, items.map(({ref}) => ref.key).join("")]);

describe("groupByBook", () => {
    it("repeats a book when the order returns to it", () => {
        expect(grouped([item("a", "Gen"), item("b", "Gen"), item("c", "Exod"), item("d", "Gen")]))
            .toEqual([["Gen", "Gen.", "ab"], ["Exod", "Exod.", "c"], ["Gen", "Gen.", "d"]]);
    });

    it("leaves an item without a book in the group before it, and does not end that group", () => {
        expect(grouped([item("a", "Gen"), item("b", null), item("c", "Gen"), item("d", "Exod"), item("e", null)]))
            .toEqual([["Gen", "Gen.", "abc"], ["Exod", "Exod.", "de"]]);
    });

    it("has a group without a book only at the beginning", () => {
        expect(grouped([item("a", null), item("b", null), item("c", "Gen")])).toEqual([[null, null, "ab"], ["Gen", "Gen.", "c"]]);
        expect(grouped([])).toEqual([]);
    });
});
