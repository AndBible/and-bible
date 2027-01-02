/*
 * Copyright (c) 2020-2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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

import DOMPurify from "dompurify";
import {onMounted, ref, watch} from "vue";
import {emit} from "@/eventbus";

/**
 * DOMPurify config that allows AndBible's custom URI schemes (sword://, osis://, etc.)
 * in addition to the standard ones (http, https, mailto, etc.).
 */
export const PURIFY_CONFIG = {
    ALLOWED_URI_REGEXP: /^(?:(?:(?:f|ht)tps?|mailto|tel|callto|sms|cid|xmpp|sword|bible|strongs|morphology|osis|my-notes|journal|ab-w|ab-kg|ab-find-all|ab-error|epub-ref|multi|download):|[^a-z]|[a-z+.-]+(?:[^a-z+.\-:]|$))/i
};

const OSIS_ATTRIBUTES = ["osisref", "osisid", "sid", "eid", "subtype", "n", "lemma", "morph", "gloss", "marker", "who", "level", "rend"];

/** [PURIFY_CONFIG] that also keeps the elements of an OSIS text, which is edited in the HTML editor. */
export const OSIS_PURIFY_CONFIG = {
    ...PURIFY_CONFIG,
    FORCE_BODY: true, // or a title at the start goes away
    ADD_TAGS: [
        "verse", "w", "chapter", "reference", "note", "transchange", "divinename", "seg", "milestone", "title", "q", "hi",
        "catchword", "list", "item", "cell", "l", "lb", "lg", "row", "foreign", "figure",
    ],
    ADD_ATTR: OSIS_ATTRIBUTES,
    ADD_URI_SAFE_ATTR: OSIS_ATTRIBUTES,
};

/** The start of the XML of an HTML page of My Documents (`MyDocumentBackend.readRawContent`). */
const HTML_PAGE = /^\s*<div[^>]*>\s*<div class="mydoc-html"/;

export function isHtmlPage(xml: string): boolean {
    return HTML_PAGE.test(xml);
}

/** [PURIFY_CONFIG] that also keeps the scroll anchors (`BVA`), whose name is in lower case after the cleaning. */
const HTML_PAGE_PURIFY_CONFIG = {...PURIFY_CONFIG, ADD_TAGS: ["bva"], ADD_ATTR: ["ordinal"]};

const SELF_CLOSING = /<([\w-]+)((?:[^<>"']|"[^"]*"|'[^']*')*?)\s*\/>/g;
const VOID_ELEMENT = /^(?:area|br|col|embed|hr|img|input|param|source|track|wbr)$/i;

const SVG = /<svg[\s>][^]*?<\/svg>/gi;
const ANCHOR_TAG = /<\/?BVA\b[^>]*>/g;

/**
 * Cleans the XHTML of an HTML page for use as a template. DOMPurify reads HTML, in which `<p/>` is only a start tag, so
 * empty elements get an end tag first. An anchor in a drawing goes: DOMPurify would remove it with its text.
 */
export function cleanHtmlPage(xhtml: string): string {
    const html = xhtml.replace(SVG, svg => svg.replace(ANCHOR_TAG, "")).replace(SELF_CLOSING, (tag, name, attributes) =>
        VOID_ELEMENT.test(name) ? tag : `<${name}${attributes}></${name}>`);
    return DOMPurify.sanitize(html, HTML_PAGE_PURIFY_CONFIG);
}

export function unescapeXmlEntities(text: string): string {
    return text
        .replace(/&lt;/g, "<")
        .replace(/&gt;/g, ">")
        .replace(/&quot;/g, '"')
        .replace(/&apos;/g, "'")
        .replace(/&amp;/g, "&");
}

export function useSlotHtmlContent() {
    const slotContent = ref<HTMLElement | null>(null);
    const rawContent = ref("");

    onMounted(() => {
        if (slotContent.value) {
            rawContent.value = slotContent.value.innerText;
        }
    });

    watch(() => slotContent.value?.innerText, (newVal) => {
        if (newVal) {
            rawContent.value = newVal;
        }
    });

    function handleClick(event: MouseEvent) {
        const target = event.target as HTMLElement;
        const link = target.closest("a") as HTMLAnchorElement | null;
        if (link) {
            event.preventDefault();
            const href = link.getAttribute("href");
            if (href) {
                emit("set_scroll_anchor", link);
                window.location.assign(href);
            }
        }
    }

    return {slotContent, rawContent, handleClick};
}
