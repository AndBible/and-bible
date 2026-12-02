/*
 * Copyright (c) 2026 Martin Denham, Tuomas Airaksinen and the AndBible contributors.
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
import Color from "color";
import {redLetterColor} from "@/code/red-letters";

const hex = (css) => Color(css).hex();
const blue = 0xFF1E40AF | 0;
const gold = 0xFFFFC107 | 0;

describe("redLetterColor", () => {
    it("uses the day color in day mode and the night color in night mode", () => {
        const colors = {dayRedLetterColor: blue, nightRedLetterColor: gold};
        expect(hex(redLetterColor(colors, false, false))).toBe("#1E40AF");
        expect(hex(redLetterColor(colors, true, false))).toBe("#FFC107");
    });

    it("falls back to the default reds when the app sends no red-letter colors", () => {
        expect(hex(redLetterColor({}, false, false))).toBe("#D70D0D");
        expect(hex(redLetterColor({}, true, false))).toBe("#FF6464");
        expect(hex(redLetterColor({dayRedLetterColor: null, nightRedLetterColor: null}, true, false))).toBe("#FF6464");
    });

    it("gives no color in monochrome mode, so the words keep the normal text color", () => {
        const colors = {dayRedLetterColor: blue, nightRedLetterColor: gold};
        expect(redLetterColor(colors, false, true)).toBeNull();
        expect(redLetterColor(colors, true, true)).toBeNull();
    });
});
