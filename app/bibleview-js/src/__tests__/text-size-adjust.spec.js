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

// #4458: WebKit on iPhone enlarges the text of a page that is turned to landscape unless the page says otherwise. jsdom
// has no such thing, so this reads the built style sheet; the measured size is in FontSizeMultiplierUITests (iosApp).
import {describe, expect, it} from "vitest";
import {readFileSync} from "node:fs";
import {resolve} from "node:path";
import {compile} from "sass";

const src = resolve(import.meta.dirname, "..");

describe("the size of the text when the device is turned", () => {
    const css = compile(resolve(src, "common.scss")).css.replace(/\/\*[^]*?\*\//g, "");
    // On the root, so that every document inherits it.
    const rootRules = [...css.matchAll(/(?:^|[};])\s*html\s*{([^}]*)}/g)].map(match => match[1]).join();

    it.each(["-webkit-text-size-adjust", "text-size-adjust"])("keeps it with %s: 100%", property => {
        // 100%, not none: none also stops the reader's own zooming in some engines.
        expect(rootRules).toMatch(new RegExp(`(?:^|[;{,\\s])${property}:\\s*100%;`));
    });

    it("is in the style sheet of the page", () => {
        expect(readFileSync(resolve(src, "components/BibleView.vue"), "utf8")).toContain('@use "@/common.scss"');
    });
});
