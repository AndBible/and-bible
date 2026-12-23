/*
 * Copyright (c) 2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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
import {parseLemma} from "@/utils/strongs-lemma";

const certain = number => ({number, unsure: false, alternatives: []});

describe("parseLemma", () => {
    it("separates numbers from other lemma types, in display order", () => {
        expect(parseLemma("strong:G3588 lemma.TR:ο strong:G2316 lemma.TR:θεος και")).toEqual({
            numbers: [certain("G2316"), certain("G3588")],
            other: ["lemma.TR:θεος και", "lemma.TR:ο"],
        });
    });

    it.each(["", "junk"])("finds nothing in %j", lemma => {
        expect(parseLemma(lemma)).toEqual({numbers: [], other: []});
    });

    it("attaches base, unsure and alternatives to the number they follow", () => {
        expect(parseLemma(
            "strong:G2258 strong.base:G1510 strong.unsure:G2258 strong.alt:G1096 strong.alt:G5225 strong:G3588")
        ).toEqual({
            numbers: [
                certain("G3588"),
                {number: "G2258", base: "G1510", unsure: true, alternatives: ["G1096", "G5225"]},
            ],
            other: [],
        });
    });

    it("distinguishes two occurrences of one number", () => {
        expect(parseLemma("strong:H0853 strong:H0853 strong.unsure:H0853").numbers.map(n => n.unsure))
            .toEqual([true, false]);
    });

    it("accepts the Strong: spelling and a lemma type between a number and its details", () => {
        expect(parseLemma("Strong:H01961 lemma.TR:x Strong.Unsure:H01961 STRONG.alt:H0935")).toEqual({
            numbers: [{number: "H01961", unsure: true, alternatives: ["H0935"]}],
            other: ["lemma.TR:x"],
        });
    });

    it("never takes details without a number for a number", () => {
        expect(parseLemma("strong.unsure:H01961 strong.alt:H0935 strong.base:H01 strong:H0776")).toEqual({
            numbers: [certain("H0776")], other: [],
        });
    });
});
