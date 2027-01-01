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

import {describe, expect, it} from "vitest";
import {treeText} from "@/utils/kg-tree-text";

const person = name => ({ref: {key: `person:${name}`, type: "person", name, summary: null}, gender: null});
const link = (from, to, kind, values = {}) =>
    ({from: `person:${from}`, to: `person:${to}`, kind, role: null, seq: null, certainty: "stated", ...values});
const page = (names, links) => ({type: "tree", focus: person(names[0]).ref, people: names.map(person), links});
const shown = entries => entries.map(({ref, groups}) => [ref.name, Object.fromEntries(groups.map(g =>
    [g.kind, g.items.map(i => [i.ref.name, i.role, i.certainty].filter(x => x && x !== "stated").join(" "))]))]);

describe("the tree as text", () => {
    it("tells both ends of a parent, partner or sibling relation, and only the descendant of an ancestor one", () => {
        const text = treeText(page(["x", "dad", "wife", "son", "bro", "old"], [
            link("x", "dad", "parent"),
            link("son", "x", "parent", {role: "legal", certainty: "uncertain"}),
            link("x", "wife", "partner", {role: "concubine"}),
            link("x", "bro", "sibling", {role: "half-sibling"}),
            link("x", "old", "ancestor"),
        ]));
        expect(shown(text)).toEqual([
            ["x", {parents: ["dad"], partners: ["wife concubine"], children: ["son legal uncertain"], siblings: ["bro half-sibling"], ancestors: ["old"]}],
            ["dad", {children: ["x"]}],
            ["wife", {partners: ["x concubine"]}],
            ["son", {parents: ["x legal uncertain"]}],
            ["bro", {}],
            ["old", {}],
        ]);
    });

    it("lists a relation once, doubtful when any link of it is", () => {
        const text = treeText(page(["x", "y"], [
            link("x", "y", "partner"), link("y", "x", "partner", {certainty: "uncertain"}),
        ]));
        expect(shown(text)[0]).toEqual(["x", {partners: ["y uncertain"]}]);
        expect(shown(text)[1]).toEqual(["y", {partners: ["x uncertain"]}]);
    });

    it("leaves out what does not count", () => {
        const text = treeText(page(["x", "y", "y"], [
            link("x", "x", "partner"), link("x", "nobody", "parent"), link("x", "y", "enemy"), null,
        ]));
        expect(shown(text)).toEqual([["x", {}], ["y", {}]]);
        expect(treeText({type: "tree", people: null, links: null})).toEqual([]);
    });
});
