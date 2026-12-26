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

// When the editor of the notes moves text (joining two lines is the usual way), Chromium writes the look that the text
// had around it onto the moved text: color, background, font, size, indent. The user did not choose any of it, and saved
// in the note it would stay there when the theme or the settings change (#4381). It can come from the page's own style
// sheets and inline styles alike, so it cannot be prevented in one place; it is taken out of the HTML that is saved
// instead. The editor itself is left as it is, so that the caret and the undo history are not disturbed.

/**
 * The properties of a look. The editor offers none of them: what it offers (bold, italic, underline, links, lists,
 * indent) is not here and is never touched.
 */
const LOOK_PROPERTIES = [
    "color", "background-color", "font-family", "font-size", "text-indent", "text-align", "text-transform",
    "letter-spacing", "word-spacing", "white-space", "orphans", "widows", "font-variant-ligatures", "font-variant-caps",
    "caret-color", "-webkit-text-fill-color", "-webkit-text-stroke-color", "-webkit-text-stroke-width",
];

/** What only WebKit writes. It has no effect that a note could want, so its value does not matter. */
const WEBKIT_PROPERTIES = ["-webkit-text-size-adjust", "-webkit-tap-highlight-color"];

/** Whether [value] of [property] is what the text of the editor looks like without it. */
export type RepeatsLook = (property: string, value: string) => boolean;

/** The attributes of `<font>`, which the editor writes too when it types with a look, and their properties. */
const FONT_ATTRIBUTES = {color: "color", face: "font-family"};

type Parsed = {template: HTMLTemplateElement, styled: HTMLElement[], fonts: HTMLElement[]};

function parse(html: string): Parsed {
    // The content of a template is inert: nothing in it is loaded or run.
    const template = document.createElement("template");
    template.innerHTML = html;
    const all = (selector: string) => Array.from(template.content.querySelectorAll<HTMLElement>(selector));
    return {template, styled: all("[style]").filter(element => element.style), fonts: all("font")};
}

/** The value of [property] that the attribute of a `<font>` stands for, in the form that a `style` attribute gives it. */
function fontValue(font: HTMLElement, attribute: string, property: string): string {
    const {style} = document.createElement("span");
    style.setProperty(property, font.getAttribute(attribute) ?? "");
    return style.getPropertyValue(property);
}

// MathML elements, which can be around the text, have no `style` in old browsers.
const colorOf = (element: HTMLElement) =>
    element.style?.getPropertyValue("color") || (element.tagName === "FONT" ? fontValue(element, "color", "color") : "");
const backgroundOf = (element: HTMLElement) => element.style?.getPropertyValue("background-color") ?? "";

const isTransparent = (color: string) => color === "transparent" || /^rgba\(.*, 0\)$/.test(color);

function hasBackground(element: HTMLElement) {
    const color = backgroundOf(element);
    const image = element.style?.getPropertyValue("background-image") ?? "";
    return (color !== "" && !isTransparent(color)) || (image !== "" && image !== "none" && image !== "initial");
}

/** [color] of the note, of text or background, as the browser writes it when it computes it: `#eee` as `rgb()`. */
function computedColor(color: string): string {
    const probe = document.body.appendChild(document.createElement("span"));
    probe.style.setProperty("background-color", color);
    const computed = getComputedStyle(probe).getPropertyValue("background-color");
    probe.remove();
    return computed;
}

/** [element] and its ancestors, the nearest first. */
function* lineage(element: HTMLElement | null) {
    for (; element; element = element.parentElement) yield element;
}

/** The one child of [element] that has its text, if all of it is in one element. */
function onlyTextHolder(element: Element): HTMLElement | null {
    let holder: Node | null = null;
    for (const child of element.childNodes) {
        if (!child.textContent) continue;
        if (holder) return null;
        holder = child;
    }
    return holder?.nodeType === Node.ELEMENT_NODE ? holder as HTMLElement : null;
}

/**
 * What may be behind the text of [element], the nearest first: itself, elements inside it that have all of its text
 * (the background of typed text can be inside its `<font>`), and its ancestors.
 */
function* behindText(element: HTMLElement) {
    yield element;
    for (let inner = onlyTextHolder(element); inner; inner = onlyTextHolder(inner)) yield inner;
    yield* lineage(element.parentElement);
}

/**
 * Each color of [elements] with the background of the note that it is seen on, as computed. A word that is deleted and
 * typed again gets them back in that form, whatever the note calls them.
 */
function* colorPairs(elements: HTMLElement[]) {
    const computed = new Map<string, string>();
    const compute = (color: string) => {
        if (!computed.has(color)) computed.set(color, computedColor(color));
        return computed.get(color)!;
    };
    for (const element of elements) {
        const color = colorOf(element);
        // `var()` cannot be computed away from where it is.
        if (!color || color.includes("var(")) continue;
        for (const other of behindText(element)) {
            const background = backgroundOf(other);
            if (!background) continue;
            if (!background.includes("var(")) {
                if (isTransparent(compute(background))) continue;
                yield {element, other, pair: `${compute(color)} on ${compute(background)}`};
            }
            break;
        }
    }
}

/** Removes an element that nothing is left of but its content. */
function unwrapIfBare(element: HTMLElement) {
    if ((element.tagName === "SPAN" || element.tagName === "FONT") && !element.attributes.length) {
        element.replaceWith(...element.childNodes);
    }
}

export interface EditorLook {
    /**
     * Takes note of the look in the [html] of the editor as it is now. To be called on every edit: the theme or the
     * settings can change before the next save, and the editor itself still has what was written under the earlier ones.
     * Cheap, as it asks only about what it has not seen before.
     */
    remember(html: string): void;
    /** The [html] of the editor without the look that only repeats the editor's own; the same string if there is none. */
    remove(html: string): string;
}

/**
 * Tells the look that the editor of a note wrote by itself from what the note had when it was opened ([openedHtml]),
 * which stays, also where it looks no different.
 */
export function editorLook(openedHtml: string, repeatsLook: RepeatsLook): EditorLook {
    const opened = new Set<string>();
    /** The backgrounds of the opened note, as computed. */
    const openedBackgrounds = new Set<string>();
    /** The [colorPairs] of the opened note. */
    const openedPairs = new Set<string>();
    /** The answers to [repeatsLook]. One that was yes stays so. */
    const repeated = new Set<string>();
    const seen = new Set<string>();

    /** Calls [visit] with each declaration of a look in [html]. */
    function declarations({styled, fonts}: Parsed, visit: (property: string, value: string) => void) {
        for (const {style} of styled) {
            for (const property of [...LOOK_PROPERTIES, ...WEBKIT_PROPERTIES]) {
                const value = style.getPropertyValue(property);
                if (value) visit(property, value);
            }
        }
        for (const font of fonts) {
            for (const [attribute, property] of Object.entries(FONT_ATTRIBUTES)) {
                const value = fontValue(font, attribute, property);
                if (value) visit(property, value);
            }
        }
    }

    let openedRead = false;

    /** Reads the opened note: at the first edit, as a big one takes a while, and nothing here depends on the time. */
    function readOpened() {
        if (openedRead) return;
        openedRead = true;
        const parsed = parse(openedHtml);
        declarations(parsed, (property, value) => {
            opened.add(`${property}:${value}`);
            if (property === "background-color") openedBackgrounds.add(computedColor(value));
        });
        for (const {pair} of colorPairs([...parsed.styled, ...parsed.fonts])) openedPairs.add(pair);
    }

    /** Whether [value] is the look of the editor, or was it earlier; [answers] has what was asked of the present one. */
    function matchesLook(property: string, value: string, answers: Map<string, boolean>) {
        const declaration = `${property}:${value}`;
        if (WEBKIT_PROPERTIES.includes(property) || repeated.has(declaration)) return true;
        if (!answers.has(declaration)) answers.set(declaration, repeatsLook(property, value));
        if (answers.get(declaration)) repeated.add(declaration);
        return answers.get(declaration)!;
    }

    function remember(html: string) {
        const added: string[] = [];
        // The HTML that the browser writes has all attributes in double quotes.
        for (const [tag] of html.matchAll(/ style="[^"]*"|<font [^>]*>/g)) {
            if (seen.has(tag)) continue;
            seen.add(tag);
            added.push(tag.startsWith("<") ? tag : `<span${tag}>`);
        }
        if (!added.length) return;
        readOpened();
        const answers = new Map<string, boolean>();
        declarations(parse(added.join("")), (property, value) => {
            const declaration = `${property}:${value}`;
            if (seen.has(declaration)) return;
            seen.add(declaration);
            if (!opened.has(declaration)) matchesLook(property, value, answers);
        });
    }

    function remove(html: string) {
        if (!html.includes("style=") && !html.includes("<font")) return html;
        readOpened();
        const {template, styled, fonts} = parse(html);
        const answers = new Map<string, boolean>();
        const isLook = (property: string, value: string) =>
            value !== "" && !opened.has(`${property}:${value}`) && matchesLook(property, value, answers);
        const keptColors = new Set<HTMLElement>();
        const keptBackgrounds = new Set<HTMLElement>();

        // A color of the theme on a background that is written in the note, or the reverse, cannot be read in the other
        // theme. So where one of the two has to stay, the other does too. The outer elements come first.
        const isLookColor = (element: HTMLElement) => isLook("color", colorOf(element));
        const isLookBackground = (element: HTMLElement) => isLook("background-color", backgroundOf(element));
        const staysColor = (element: HTMLElement) => colorOf(element) !== "" && (keptColors.has(element) || !isLookColor(element));
        // A color that the note had on this background stays. A background of the editor's own look does not count.
        for (const {element, other, pair} of openedPairs.size ? colorPairs([...styled, ...fonts]) : []) {
            if (openedPairs.has(pair) && !isLookBackground(other)) keptColors.add(element);
        }
        for (const element of styled) {
            if (!isLookBackground(element)) continue;
            // What would be behind the text instead: nothing but the theme's background, or that of a block.
            const block = [...lineage(element.parentElement)]
                .find(outer => hasBackground(outer) && (keptBackgrounds.has(outer) || !isLookBackground(outer)));
            if (!block) continue;
            let colored: HTMLElement | null = null;
            for (const inner of lineage(element)) {
                if (inner === block) break;
                if (colorOf(inner)) { colored = inner; break; }
            }
            // Text without a color of its own takes that of the block.
            if (!colored) continue;
            const blockHasColor = [...lineage(block)].some(staysColor);
            if (blockHasColor && !staysColor(colored)) continue;
            keptBackgrounds.add(element);
            if (isLookColor(colored)) keptColors.add(colored);
        }
        for (const element of styled) {
            if (!hasBackground(element) || !isLookColor(element) || isLookBackground(element)) continue;
            // The note's own background goes back to being without a color, as it was in the note.
            const background = backgroundOf(element);
            if (openedBackgrounds.has(computedColor(background)) && !matchesLook("background-color", background, answers)) continue;
            keptColors.add(element);
        }

        const goes = (element: HTMLElement, property: string, value: string) => isLook(property, value)
            && !(property === "color" && keptColors.has(element))
            && !(property === "background-color" && keptBackgrounds.has(element));
        // Decided for all before any is removed: the decisions look at the surroundings.
        const removals: [HTMLElement, () => void][] = [];
        for (const element of styled) {
            for (const property of [...LOOK_PROPERTIES, ...WEBKIT_PROPERTIES]) {
                if (goes(element, property, element.style.getPropertyValue(property))) {
                    removals.push([element, () => element.style.removeProperty(property)]);
                }
            }
        }
        for (const font of fonts) {
            for (const [attribute, property] of Object.entries(FONT_ATTRIBUTES)) {
                if (goes(font, property, fontValue(font, attribute, property))) {
                    removals.push([font, () => font.removeAttribute(attribute)]);
                }
            }
        }
        if (!removals.length) return html;
        for (const [, removal] of removals) removal();
        for (const element of new Set(removals.map(([element]) => element))) {
            if (element.hasAttribute("style") && !element.getAttribute("style")) element.removeAttribute("style");
            unwrapIfBare(element);
        }
        return template.innerHTML;
    }

    return {remember, remove};
}

/**
 * [RepeatsLook] of the editor whose text is in [content]: the value is tried on an element beside it, and repeats the
 * look when that comes out as the text does anyway. This covers `var()`, units and the theme.
 */
export function looksLike(content: HTMLElement, property: string, value: string): boolean {
    // Nothing is computed outside the page, and two empty values would look the same.
    if (!content.isConnected) return false;
    const computed = (element: HTMLElement) => getComputedStyle(element).getPropertyValue(property);
    const probe = content.parentElement!.appendChild(document.createElement("span"));
    probe.style.setProperty(property, value);
    const tried = computed(probe);
    probe.remove();
    if (tried === computed(content)) return true;
    if (property !== "background-color") return false;
    // A background is not inherited: what is seen behind the text is that of the nearest element that has one.
    const behind = [...lineage(content)].map(computed).find(color => !isTransparent(color));
    return tried === behind;
}
