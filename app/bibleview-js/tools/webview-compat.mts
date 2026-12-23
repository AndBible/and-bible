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

import {readFileSync} from "fs";
import {createRequire} from "module";
import {parse, type Node} from "acorn";
import postcss from "postcss";
import selectorParser from "postcss-selector-parser";

/**
 * Static check that a built BibleView bundle needs nothing newer than a given Android System WebView (#4342).
 *
 * Syntax is checked by parsing with that WebView's ECMAScript edition. APIs and CSS are looked up in MDN's
 * browser-compat-data, so a new browser feature is known as soon as that package is updated.
 *
 * Minified code has no types, so an instance method (`x.at()`) is recognised by its name alone, and only when no older
 * API has a method of the same name. A finding is therefore either real, a guarded use, or a name collision with our own
 * or a library's method; the last two go to the caller's allow list. JS findings are listed once per use, so that the
 * caller can notice one more use of an allowed name.
 *
 * Not seen: regular expressions built from strings, API options, instance properties that are only read, functions taken
 * without a call (`const {hasOwn} = Object`, `Array.prototype.at.call()`), methods of interfaces outside `commonDom`,
 * CSS written from JS, and the arguments of CSS functions, selectors and media queries.
 */
export type Finding = {feature: string, since: number, file: string, excerpt: string};

type Compat = {__compat?: {support: Record<string, any>}, [key: string]: any};
// Read directly: importing 21 MB of JSON through vitest takes half a minute.
const bcd: Record<string, Compat> = JSON.parse(readFileSync(createRequire(import.meta.url).resolve("@mdn/browser-compat-data"), "utf8"));

/** First WebView version with the feature, Infinity when it has none, null when the data does not say. */
function since(node: Compat | undefined): number | null {
    const support = node?.__compat?.support?.webview_android;
    if (!support) return null;
    const number = (v: unknown) => typeof v === "string" ? parseFloat(v.replace("≤", "")) : NaN;
    const ranges = [support].flat()
        .filter(s => !s.flags && !s.prefix && !s.alternative_name)
        .map(s => ({from: number(s.version_added), to: number(s.version_removed)}))
        .filter(r => !isNaN(r.from));
    let start = Math.min(...ranges.filter(r => isNaN(r.to)).map(r => r.from));
    // An older, partial implementation that lasted until the full one counts as support.
    for (const r of ranges.sort((a, b) => b.from - a.from)) if (r.to === start) start = r.from;
    return start;
}

/** The ECMAScript edition that a WebView supports in full. */
function ecmaVersion(webView: number) {
    if (webView >= 94) return 2022;
    if (webView >= 85) return 2021;
    if (webView >= 80) return 2020;
    throw new Error(`No ECMAScript edition known for WebView ${webView}`);
}

const singletons: Record<string, string> = {
    window: "Window", self: "Window", globalThis: "Window", document: "Document", navigator: "Navigator",
    crypto: "Crypto", performance: "Performance", screen: "Screen", history: "History", location: "Location",
};

/** Namespaces: their functions are always written `Atomics.wait()`, never on an instance. */
const namespaces = new Set(["Atomics", "Intl", "JSON", "Math", "Reflect"]);

/** The DOM interfaces whose instance methods are looked for. The rest are too exotic and only collide with our names. */
const commonDom = new RegExp("^((HTML|SVG)\\w*Element|Element|Node|NodeList|Document|DocumentFragment|ShadowRoot|Text|CharacterData" +
    "|\\w*Event|EventTarget|Range|Selection|DOMTokenList|DOMRect|DOMParser|CSSStyleDeclaration|URL|URLSearchParams|Response|Blob|File" +
    "|AbortSignal|Animation)$");

function newApis(minimum: number) {
    const globals = new Map<string, number>();
    const members = new Map<string, number>();
    const methods = new Map<string, number>();
    const oldNames = new Set<string>();
    const builtins = bcd.javascript.builtins as Compat;
    const isCommon = (name: string) => commonDom.test(name) || (name in builtins && !namespaces.has(name));
    for (const [name, node] of [...Object.entries(bcd.api), ...Object.entries(builtins), ...Object.entries(builtins.Intl)] as [string, Compat][]) {
        if (name === "__compat") continue;
        const own = since(node);
        if (own !== null && own > minimum) globals.set(name, own);
        for (const [key, child] of Object.entries(node)) {
            const version = since(child);
            if (version === null || key.endsWith("_event")) continue;
            const isStatic = key.endsWith("_static");
            const member = key.replace(/_static$/, "");
            if (version <= minimum) {
                oldNames.add(member);
                continue;
            }
            members.set(`${name}.${member}`, version);
            if (name === "Window") globals.set(member, version);
            // Engine-less APIs (Infinity) are left out: nothing can call them, so a match is always a collision.
            if (!isStatic && version !== Infinity && isCommon(name)) methods.set(member, Math.min(version, methods.get(member) ?? Infinity));
        }
    }
    for (const name of oldNames) methods.delete(name);
    return {globals, members, methods};
}

/** Visits every node with its parent. */
function walk(node: any, visit: (node: any, parent: any) => void, parent: any = null) {
    visit(node, parent);
    for (const key in node) {
        for (const child of [node[key]].flat()) if (typeof child?.type === "string") walk(child, visit, node);
    }
}

/** The text of a string; the minifier writes them all as `templates`. */
function stringValue(node: any): string | undefined {
    if (node?.type === "TemplateLiteral") return node.quasis.length === 1 ? node.quasis[0].value.cooked : undefined;
    return typeof node?.value === "string" ? node.value : undefined;
}

/** `crypto` for both `crypto` and `window.crypto`; empty when the object is not a plain name. */
function ownerName(object: any): string {
    if (object.type === "Identifier") return object.name;
    if (object.type === "MemberExpression" && !object.computed && singletons[object.object.name] === "Window") return object.property.name;
    return "";
}

function isReference(node: any, parent: any) {
    if (parent?.type === "MemberExpression") return parent.object === node || parent.computed;
    if (parent?.type === "Property") return parent.value === node || parent.computed;
    return !["MethodDefinition", "PropertyDefinition", "LabeledStatement", "ExportSpecifier", "ImportSpecifier"].includes(parent?.type);
}

/** Every name the file declares; minified ones (`ML`) can equal a browser global. */
function declaredNames(ast: Node) {
    const names = new Set<string>();
    const add = (pattern: any) => {
        if (!pattern) return;
        if (pattern.type === "Identifier") names.add(pattern.name);
        add(pattern.left ?? pattern.argument ?? (pattern.type === "Property" ? pattern.value : null));
        [...(pattern.elements ?? []), ...(pattern.properties ?? [])].forEach(add);
    };
    walk(ast, node => {
        if (["VariableDeclarator", "FunctionDeclaration", "FunctionExpression", "ClassDeclaration", "ClassExpression"].includes(node.type)) add(node.id);
        if (node.type === "CatchClause") add(node.param);
        if (/Function/.test(node.type)) node.params.forEach(add);
        if (/^Import.*Specifier$/.test(node.type)) add(node.local);
    });
    return names;
}

export function checkJs(file: string, code: string, minimum: number): Finding[] {
    const {globals, members, methods} = newApis(minimum);
    const findings: Finding[] = [];
    const report = (feature: string, version: number, pos: number) =>
        findings.push({feature, since: version, file, excerpt: code.slice(Math.max(0, pos - 40), pos + 60)});
    let ast: Node;
    try {
        ast = parse(code, {ecmaVersion: ecmaVersion(minimum), sourceType: "module"});
    } catch (e: any) {
        report(`syntax: ${e.message}`, NaN, e.pos);
        ast = parse(code, {ecmaVersion: "latest", sourceType: "module"});
    }
    const declared = declaredNames(ast);
    walk(ast, (node, parent) => {
        if (node.type === "Identifier" && globals.has(node.name) && !declared.has(node.name) && isReference(node, parent)) {
            report(node.name, globals.get(node.name)!, node.start);
        } else if (node.type === "MemberExpression") {
            const name = node.computed ? stringValue(node.property) : node.property.name;
            const owner = ownerName(node.object);
            const member = `${singletons[owner] ?? owner}.${name}`;
            if (singletons[owner] === "Window" && globals.has(name)) report(name, globals.get(name)!, node.property.start);
            else if (members.has(member)) report(member, members.get(member)!, node.property.start);
            else if (parent?.type === "CallExpression" && parent.callee === node && methods.has(name)) {
                report(`.${name}()`, methods.get(name)!, node.property.start);
            }
        } else if (["NewExpression", "CallExpression"].includes(node.type) && node.callee.name === "RegExp") {
            const flags = stringValue(node.arguments[1]) ?? "";
            if (minimum < 90 && flags.includes("d")) report("RegExp flag d", 90, node.start);
            if (minimum < 112 && flags.includes("v")) report("RegExp flag v", 112, node.start);
        }
    });
    return findings;
}

const newUnits: [RegExp, number][] = [[/\d[dsl]v(?:h|w|i|b|min|max)\b/, 108], [/\dcq(?:h|w|i|b|min|max)\b/, 105], [/\dr?lh\b/, 109]];

/** CSS functions and other named types with their version, e.g. `color-mix`. */
function cssFunctions(node: Compat, result = new Map<string, number>()) {
    for (const [name, child] of Object.entries(node)) {
        if (name === "__compat" || typeof child !== "object") continue;
        const version = since(child);
        if (version !== null) result.set(name, Math.min(version, result.get(name) ?? Infinity));
        cssFunctions(child, result);
    }
    return result;
}

export function checkCss(file: string, code: string, minimum: number): Finding[] {
    const css = bcd.css as Compat;
    const functions = cssFunctions(css.types);
    const findings = new Map<string, Finding>();
    const report = (feature: string, version: number | null, excerpt: string) => {
        if (version !== null && version > minimum && !findings.has(feature)) {
            findings.set(feature, {feature, since: version, file, excerpt: excerpt.slice(0, 160)});
        }
    };
    const root = postcss.parse(code);
    root.walkDecls(decl => {
        if (/^-/.test(decl.prop)) return;
        if (decl.parent?.type === "atrule" && (decl.parent as any).name === "font-face") {
            report(`@font-face ${decl.prop}`, since(css["at-rules"]["font-face"][decl.prop]), String(decl));
            return;
        }
        const property = css.properties[decl.prop];
        if (/^(row-|column-)?gap$/.test(decl.prop) && decl.parent?.some(d => d.type === "decl" && d.prop === "display" && /flex/.test(d.value))) {
            report("flex gap", since(css.properties.gap.flex_context), String(decl.parent));
        }
        report(decl.prop, since(property), `${decl.parent && "selector" in decl.parent ? decl.parent.selector : ""} {${decl}}`);
        for (const word of new Set(decl.value.match(/[a-z][a-z-]*/g) ?? [])) {
            if (property?.[word]) report(`${decl.prop}: ${word}`, since(property[word]), String(decl));
        }
    });
    root.walkDecls(decl => {
        for (const [, name] of decl.value.matchAll(/([a-z][a-z-]*)\(/g)) {
            if (functions.has(name)) report(`${name}()`, functions.get(name)!, String(decl));
        }
        for (const [unit, version] of newUnits) if (unit.test(decl.value)) report(`unit ${unit.exec(decl.value)![0]}`, version, String(decl));
    });
    root.walkRules(rule => {
        if (rule.parent?.type === "atrule" && /keyframes$/.test((rule.parent as any).name)) return;
        if (rule.parent?.type === "rule") report("nesting", 120, rule.selector);
        selectorParser(selectors => selectors.walkPseudos(pseudo => {
            const name = pseudo.value.replace(/^::?/, "");
            if (!name.startsWith("-")) report(pseudo.value, since(css.selectors[name]), rule.selector);
        })).processSync(rule.selector);
    });
    root.walkAtRules(rule => {
        if (rule.name.startsWith("-")) return;
        const known = css["at-rules"][rule.name];
        report(`@${rule.name}`, since(known), `@${rule.name} ${rule.params}`);
        if (rule.name !== "media") return;
        if (/[<>=]/.test(rule.params)) report("@media range syntax", 104, rule.params);
        for (const [, name] of rule.params.matchAll(/\(\s*([a-z-]+)/g)) report(`@media (${name})`, since(known[name]), rule.params);
    });
    return [...findings.values()];
}
