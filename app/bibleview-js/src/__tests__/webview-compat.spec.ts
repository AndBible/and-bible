/*
 * Copyright (c) 2026 Martin Denham, Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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


// @vitest-environment node

import {execFileSync} from "child_process";
import {mkdtempSync, readdirSync, readFileSync, rmSync} from "fs";
import {stripTypeScriptTypes} from "module";
import {tmpdir} from "os";
import {dirname, join, resolve} from "path";
import {fileURLToPath} from "url";
import {createContext, runInContext} from "vm";
import {afterAll, beforeAll, describe, expect, it} from "vitest";
import {MINIMUM_WEBVIEW} from "../../vite.config.mts";
import {checkCss, checkJs, type Finding} from "../../tools/webview-compat.mts";

const jsRoot = resolve(dirname(fileURLToPath(import.meta.url)), "../..");

/** Defined by src/polyfills.ts, and tested below. */
const POLYFILLED = ["Object.hasOwn", ".at()"];

/**
 * JS names newer than the minimum WebView that may stay in the bundle: how many uses there are, and why the old WebView
 * copes. A changed number means a use was added or removed: look at it, then correct the number or the code.
 */
const ALLOWED_JS: Record<string, [uses: number, reason: string]> = {
    ".toReversed()": [1, "Vue's reactive array only forwards the call; nothing makes it"],
    ".toSorted()": [1, "as toReversed"],
    ".toSpliced()": [1, "as toReversed"],
    "MathMLElement": [4, "Vue asks typeof first"],
    ".move()": [2, "Vue's own method"],
    ".drop()": [1, "lodash's own method"],
    ".take()": [2, "lodash's own method"],
    ".use()": [2, "marked's own method"],
    ".toArray()": [1, "Sortable's own method"],
    ".isValid()": [4, "Leaflet's own method of its bounds"],
};

/** The same for CSS, without the count: an old WebView ignores what it does not know. */
const ALLOWED_CSS: Record<string, string> = {
    // Supported in 83 although the data says otherwise (CSS.supports on a real 83.0.4103.106)
    "margin-inline-start": "supported in 83",
    "margin-inline-end": "supported in 83",
    "padding-inline-start": "supported in 83",
    "padding-inline-end": "supported in 83",
    "align-self: end": "supported in 83",
    // Decoration
    "flex gap": "only 83 itself lacks it (84); items sit closer together",
    "accent-color": "checkbox keeps the default colour",
    "text-underline-offset": "underline sits at the default place",
    "text-decoration-thickness": "underline has the default thickness",
    "font-smooth": "no WebView has it",
    ":focus-visible": "the ring of an uncertain year's mark is the default one, around all of its touch area",
    // Leaflet's stylesheet, for things that the map does not have: tiles and controls of its own.
    "mix-blend-mode: plus-lighter": "only for tiles while they fade",
    "print-color-adjust": "only for printing Leaflet's controls",
    "print-color-adjust: exact": "only for printing Leaflet's controls",
};

// #4342: a build tool or dependency update raised the needed WebView to 93 unnoticed, and older ones showed blank text.
describe("the built bundle runs on the oldest supported WebView", () => {
    let dir: string;
    let findings: Finding[];
    let js: {file: string, code: string}[];
    let texts: {file: string, code: string}[];

    beforeAll(() => {
        dir = mkdtempSync(join(tmpdir(), "bibleview-compat-"));
        execFileSync(process.execPath, [join(jsRoot, "node_modules/vite/bin/vite.js"), "build", "--mode", "production", "--outDir", dir, "--logLevel", "error"],
            {cwd: jsRoot, env: {...process.env, NODE_ENV: "production"}, stdio: "pipe"});
        const assets = readdirSync(join(dir, "assets")).map(file => ({file, code: readFileSync(join(dir, "assets", file), "utf8")}));
        js = assets.filter(a => a.file.endsWith(".js"));
        texts = [...assets.filter(a => /\.(js|css)$/.test(a.file)),
            {file: "index.html", code: readFileSync(join(dir, "index.html"), "utf8")}];
        findings = [
            ...js.flatMap(a => checkJs(a.file, a.code, MINIMUM_WEBVIEW)),
            ...assets.filter(a => a.file.endsWith(".css")).flatMap(a => checkCss(a.file, a.code, MINIMUM_WEBVIEW)),
        ];
    }, 180_000);
    afterAll(() => rmSync(dir, {recursive: true, force: true}));

    it("uses the version the app accepts", () => {
        const kotlin = readFileSync(join(jsRoot, "../src/main/java/net/bible/android/view/activity/StartupActivity.kt"), "utf8");
        expect(Number(/MINIMUM_WEBVIEW_MAJOR_VERSION = (\d+)/.exec(kotlin)?.[1])).toBe(MINIMUM_WEBVIEW);
    });

    it("needs no newer syntax, API or CSS", () => {
        expect(js.length).toBeGreaterThan(1);
        const unexpected = findings.filter(f => !(f.feature in ALLOWED_JS) && !(f.feature in ALLOWED_CSS) && !POLYFILLED.includes(f.feature));
        expect(unexpected.map(f => `${f.feature} (WebView ${f.since}) in ${f.file}: …${f.excerpt}…`)).toEqual([]);
    });

    it("defines the polyfills before any other module code", () => {
        const main = js.find(a => a.file.startsWith("main-"))!.code;
        const definition = main.search(/\(Object,[`"']hasOwn[`"'],/);
        expect(definition).toBeGreaterThan(-1);
        expect(definition).toBeLessThan(main.indexOf("Object.hasOwn("));
        // A static import would run its chunk before the polyfills.
        expect(main).not.toMatch(/(^|[;}\n])import[\s{"'`*]/);
    });

    it("keeps the prefixes that iOS and macOS need", () => {
        // Lost when build.target names only Chromium.
        const css = readdirSync(join(dir, "assets")).filter(f => f.endsWith(".css")).map(f => readFileSync(join(dir, "assets", f), "utf8")).join("");
        expect(css).toContain("-webkit-user-select:none");
    });

    // Reading the Bible must not load the map library, and no map may ask the net for anything.
    it("keeps the map library apart from what is loaded at the start", () => {
        // A class name that only Leaflet's own code has.
        const withLeaflet = js.filter(a => a.code.includes("leaflet-zoom-animated"));
        expect(withLeaflet.map(a => a.file)).toEqual([expect.not.stringMatching(/^main-/)]);
        const main = js.find(a => a.file.startsWith("main-"))!.code;
        expect(main).toContain(withLeaflet[0].file);   // it is loaded from there, dynamically
        const index = texts.find(a => a.file === "index.html")!.code;
        expect(index).not.toContain(withLeaflet[0].file);
    });

    it("has no address of map tiles", () => {
        const tiles = /\{z\}\/\{[xy]\}|tile\.openstreetmap|\/tiles?\/\{/i;
        expect(texts.filter(a => tiles.test(a.code)).map(a => a.file)).toEqual([]);
    });

    it("has exactly the known exceptions", () => {
        const uses = (feature: string) => findings.filter(f => f.feature === feature);
        for (const [feature, [count]] of Object.entries(ALLOWED_JS)) {
            expect(uses(feature).length, `${feature}: ${uses(feature).map(f => f.excerpt).join("\n")}`).toBe(count);
        }
        expect([...Object.keys(ALLOWED_CSS), ...POLYFILLED].filter(feature => !uses(feature).length)).toEqual([]);
    });
});

describe("the check itself", () => {
    const js = (code: string) => checkJs("x.js", code, 83).map(f => f.feature);
    const css = (code: string) => checkCss("x.css", code, 83).map(f => f.feature);

    it("reports newer syntax", () => {
        expect(js("a ??= 1")).toEqual([expect.stringMatching(/^syntax/)]);
        expect(js("class A { #b = 1 }")).toEqual([expect.stringMatching(/^syntax/)]);
        expect(js("a = b?.c ?? 1; import(`x`)")).toEqual([]);
    });

    it("reports newer APIs but not our own names", () => {
        expect(js("structuredClone(a); x.replaceAll(`a`, `b`); Object.hasOwn(a, b); crypto.randomUUID(); new WeakRef(a); e.replaceChildren()"))
            .toEqual(["structuredClone", ".replaceAll()", "Object.hasOwn", "Crypto.randomUUID", "WeakRef", ".replaceChildren()"]);
        expect(js("var ML = 1; ML; a = {structuredClone: 1}; a.structuredClone; Object.entries(a)")).toEqual([]);
        expect(js("new RegExp(`a`, `v`)")).toEqual(["RegExp flag v"]);
    });

    it("sees through window and reports every use", () => {
        expect(js("window.crypto.randomUUID(); window.structuredClone(a); new self.WeakRef(b); globalThis.document.body"))
            .toEqual(["Crypto.randomUUID", "structuredClone", "WeakRef"]);
        expect(js("a.toSorted(); b.toSorted()")).toEqual([".toSorted()", ".toSorted()"]);
    });

    it("reports newer CSS", () => {
        expect(css("a{display:flex;gap:1px} b{display:grid;gap:1px} @font-face{font-family:x;size-adjust:90%}")).toEqual(["flex gap", "@font-face size-adjust"]);
        expect(css("@media (width<=400px){a{color:red}}")).toEqual(["@media range syntax"]);
        expect(css("a:is(b,c),d:has(e){inset:0;color:color-mix(in srgb,red,blue);height:1dvh}"))
            .toEqual(["inset", "color-mix()", "unit 1dvh", ":is", ":has"]);
        expect(css("@layer a{b{color:red}} @container (min-width:1px){a{color:red}}")).toEqual(["@layer", "@container"]);
        expect(css("@media (max-width:400px){a:not(.b)::before{display:flex;color:var(--c);width:calc(1px + 2%)}}")).toEqual([]);
    });
});

describe("polyfills", () => {
    const code = stripTypeScriptTypes(readFileSync(join(jsRoot, "src/polyfills.ts"), "utf8")).replace("export {};", "");
    const probe = `JSON.stringify([
        Object.hasOwn({a: undefined}, "a"), Object.hasOwn({}, "toString"), Object.hasOwn(Object.create(null), "a"),
        ...[0, -1, -3, 3, -4, 1.7, NaN].map(i => [1, 2, 3].at(i) ?? "none"), "abc".at(-1), "abc".at(3) ?? "none",
        (() => { const keys = []; for (const k in [1]) keys.push(k); return keys; })(),
    ])`;
    const natives = "[Object.hasOwn, Array.prototype.at, String.prototype.at]";

    // In a separate context: vitest itself needs the native functions.
    it("behave like the missing functions", () => {
        const old = createContext();
        runInContext("delete Object.hasOwn; delete Array.prototype.at; delete String.prototype.at", old);
        expect(() => runInContext(probe, old)).toThrow();
        runInContext(code, old);
        expect(runInContext(probe, old)).toBe(runInContext(probe, createContext()));
    });

    it("leave existing functions alone", () => {
        const current = createContext();
        const before = runInContext(natives, current);
        runInContext(code, current);
        runInContext(natives, current).forEach((f: unknown, i: number) => expect(f).toBe(before[i]));
    });
});
