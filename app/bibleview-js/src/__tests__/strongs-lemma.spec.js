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
import {parseLemma, strongsLinkArgs, strongsText} from "@/utils/strongs-lemma";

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

describe("numbering of a Strong's number", () => {
    const inflected = {...certain("G2258"), base: "G1510"};
    const uncertain = {...inflected, unsure: true, alternatives: ["G1096", "G5225"]};

    it.each([
        ["AS_IN_BIBLE", "2258", ["strong=G2258"]],
        ["DICTIONARY_FORM", "1510", ["strong=G1510"]],
        ["BOTH", "2258/1510", ["strong=G2258", "strong=G1510"]],
        [undefined, "2258", ["strong=G2258"]],
        [null, "2258", ["strong=G2258"]],
    ])("%s selects from the number and its base", (numbering, text, args) => {
        expect(strongsText(inflected, numbering)).toBe(text);
        expect(strongsLinkArgs(inflected, numbering)).toEqual(args);
    });

    it.each([
        ["AS_IN_BIBLE", "2258?", ["strong=G2258"], ["G2258"]],
        ["DICTIONARY_FORM", "1510?", ["strong=G1510"], ["G1510"]],
        ["BOTH", "2258/1510?", ["strong=G2258", "strong=G1510"], ["G2258", "G1510"]],
    ])("%s names every linked number as uncertain", (numbering, text, args, named) => {
        expect(strongsText(uncertain, numbering)).toBe(text);
        expect(strongsLinkArgs(uncertain, numbering)).toEqual([
            ...args, ...named.flatMap(n => [`strong-unsure=${n}`, `strong-alt=${n}.G1096`, `strong-alt=${n}.G5225`]),
        ]);
    });

    it.each([undefined, "", "H01961", "H1961", "h1961"])("base %j is no other number, whatever the setting", base => {
        for (const numbering of ["AS_IN_BIBLE", "DICTIONARY_FORM", "BOTH"]) {
            expect(strongsText({...certain("H01961"), base}, numbering)).toBe("1961");
            expect(strongsLinkArgs({...certain("H01961"), base}, numbering)).toEqual(["strong=H01961"]);
        }
    });
});
