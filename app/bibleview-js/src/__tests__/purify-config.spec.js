/*
 * Copyright (c) 2021-2026 Martin Denham, Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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
import DOMPurify from "dompurify";
import {OSIS_PURIFY_CONFIG, PURIFY_CONFIG} from "@/composables/slot-html-content";

describe("PURIFY_CONFIG", () => {
    const href = address => {
        const element = document.createElement("div");
        element.innerHTML = DOMPurify.sanitize(`<a href="${address}">x</a>`, PURIFY_CONFIG);
        return element.querySelector("a").getAttribute("href");
    };

    it.each(["foo/bar.html", "page.html", "page2.html", "../a/b", "#top", "/a", "osis://?osis=John.3.16", "https://example.org"])(
        "keeps the address %s", address => expect(href(address)).toBe(address));

    it.each(["javascript:alert(1)", "java&#10;script:alert(1)", "data:text/html,x", "unknown://x"])(
        "removes the address %s", address => expect(href(address)).toBeNull());

    it("keeps the rend attribute of an OSIS text", () => {
        expect(DOMPurify.sanitize('<hi rend="bold">x</hi>', OSIS_PURIFY_CONFIG)).toBe('<hi rend="bold">x</hi>');
    });
});
