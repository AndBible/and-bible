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

/** Whether [value] of [property] is what the text of the editor looks like without it. */
export type RepeatsLook = (property: string, value: string) => boolean;

/** The attributes of `<font>`, which the editor writes too when it types with a look, and their properties. */
const FONT_ATTRIBUTES = {color: "color", face: "font-family"};

function parse(html: string): {template: HTMLTemplateElement, styled: HTMLElement[], fonts: HTMLElement[]} {
    // The content of a template is inert: nothing in it is loaded or run.
    const template = document.createElement("template");
    template.innerHTML = html;
    const all = (selector: string) => Array.from(template.content.querySelectorAll<HTMLElement>(selector));
    return {template, styled: all("[style]"), fonts: all("font")};
}

/** The declaration that the attribute of a `<font>` stands for, in the form that a `style` attribute gives it. */
function fontDeclaration(font: HTMLElement, attribute: string, property: string): [string, string] | null {
    const value = font.getAttribute(attribute);
    if (value === null) return null;
    const {style} = document.createElement("span");
    style.setProperty(property, value);
    return style.getPropertyValue(property) ? [property, style.getPropertyValue(property)] : null;
}

/** Removes an element that nothing is left of but its content. */
function unwrapIfBare(element: HTMLElement) {
    if ((element.tagName === "SPAN" || element.tagName === "FONT") && !element.attributes.length) {
        element.replaceWith(...element.childNodes);
    }
}

/**
 * A function that returns the HTML of the editor without the look that only repeats the editor's own. What the note
 * had when it was opened ([openedHtml]) stays, also where it looks no different.
 *
 * What has once repeated the look is remembered: the theme or the settings can change while the editor is open, and
 * the editor itself still has what was written under the earlier ones.
 */
export function editorLookRemover(openedHtml: string): (html: string, repeatsLook: RepeatsLook) => string {
    const opened = new Set<string>();
    const {styled, fonts} = parse(openedHtml);
    for (const {style} of styled) {
        for (const property of LOOK_PROPERTIES) opened.add(`${property}:${style.getPropertyValue(property)}`);
    }
    for (const font of fonts) {
        for (const [attribute, property] of Object.entries(FONT_ATTRIBUTES)) {
            const declaration = fontDeclaration(font, attribute, property);
            if (declaration) opened.add(declaration.join(":"));
        }
    }
    const repeated = new Set<string>();

    return (html, repeatsLook) => {
        if (!html.includes("style=") && !html.includes("<font")) return html;
        const {template, styled, fonts} = parse(html);
        // The same few declarations are on every piece of the moved text.
        const answers = new Map<string, boolean>();
        const repeats = (property: string, value: string) => {
            const declaration = `${property}:${value}`;
            if (opened.has(declaration)) return false;
            if (repeated.has(declaration)) return true;
            if (!answers.has(declaration)) answers.set(declaration, repeatsLook(property, value));
            if (answers.get(declaration)) repeated.add(declaration);
            return answers.get(declaration)!;
        };
        let changed = false;
        for (const element of styled) {
            let removed = false;
            for (const property of LOOK_PROPERTIES) {
                const value = element.style.getPropertyValue(property);
                if (value && repeats(property, value)) {
                    element.style.removeProperty(property);
                    removed = true;
                }
            }
            if (!removed) continue;
            changed = true;
            if (element.getAttribute("style")) continue;
            element.removeAttribute("style");
            unwrapIfBare(element);
        }
        for (const font of fonts) {
            for (const [attribute, property] of Object.entries(FONT_ATTRIBUTES)) {
                const declaration = fontDeclaration(font, attribute, property);
                if (declaration && repeats(...declaration)) {
                    font.removeAttribute(attribute);
                    changed = true;
                    unwrapIfBare(font);
                }
            }
        }
        return changed ? template.innerHTML : html;
    };
}

/**
 * [RepeatsLook] of the editor whose text is in [content]: the value is tried on an element beside it, and repeats the
 * look when that comes out as the text does anyway. This covers `var()`, units and the theme.
 */
export function looksLike(content: HTMLElement, property: string, value: string): boolean {
    const probe = content.parentElement!.appendChild(document.createElement("span"));
    probe.style.setProperty(property, value);
    const same = getComputedStyle(probe).getPropertyValue(property) === getComputedStyle(content).getPropertyValue(property);
    probe.remove();
    return same;
}
