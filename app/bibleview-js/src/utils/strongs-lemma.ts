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

/** One `strong:` number of a `<w>` lemma with the `strong.base/unsure/alt:` details that follow it. */
export type StrongsNumber = {number: string, base?: string, unsure: boolean, alternatives: string[]}

/** A lemma part as written in the OSIS; `strongs` is set when the part is a `strong:` number. */
export type LemmaItem = {raw: string, strongs?: StrongsNumber}

/** Splits "type:value type:value" from the end, so that values may contain spaces. The last part comes first. */
function splitLemma(lemma: string): string[] {
    let remaining = lemma;
    const parts: string[] = [];
    do {
        const match = remaining.match(/([^ :]+:)([^:]+)$/);
        if (!match) return parts;
        parts.push(match[0]);
        remaining = remaining.slice(0, remaining.length - match[0].length);
    } while (remaining.trim().length > 0);
    return parts;
}

/**
 * The parts of a lemma (or morph) attribute in display order, which is the reverse of the document order.
 * `strong.base:`, `strong.unsure:` and `strong.alt:` are not parts of their own: they are details of the
 * `strong:` number they follow, and are dropped when there is none.
 */
export function parseLemmaItems(lemma: string): LemmaItem[] {
    const items: LemmaItem[] = [];
    let current: StrongsNumber | undefined;
    for (const raw of splitLemma(lemma).reverse()) {
        // Some OSIS modules (e.g. SpaRV1909) use Strong: instead of strong:.
        const [, detail, value] = raw.match(/^strong(?:\.(base|unsure|alt))?:(.*)$/is) ?? [];
        if (value === undefined) {
            items.push({raw});
        } else if (!detail) {
            current = {number: value.trim(), unsure: false, alternatives: []};
            items.push({raw, strongs: current});
        } else if (current) {
            switch (detail.toLowerCase()) {
                case "base": current.base = value.trim(); break;
                case "unsure": current.unsure = true; break;
                case "alt": current.alternatives.push(value.trim()); break;
            }
        }
    }
    return items.reverse();
}

/** The Strong's numbers and the other parts (`lemma.TR:` etc.) of a lemma, both in display order. */
export function parseLemma(lemma: string): {numbers: StrongsNumber[], other: string[]} {
    const numbers: StrongsNumber[] = [];
    const other: string[] = [];
    for (const {raw, strongs} of parseLemmaItems(lemma)) {
        if (strongs) numbers.push(strongs);
        else other.push(raw.trim());
    }
    return {numbers, other};
}
