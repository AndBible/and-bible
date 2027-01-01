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

import {computed, ref} from "vue";
import {IconDefinition} from "@fortawesome/fontawesome-svg-core";
import {
    faCalendarDay, faCube, faDove, faLocationDot, faTag, faUser, faUsers,
} from "@fortawesome/free-solid-svg-icons";
import {useCommon} from "@/composables";
import {KgEntityType, KgItem, KgSection, KgVerseRange} from "@/types/knowledge-graph";

/** How the rows of a section are shown. */
export type KgDisplay =
    /** One after the other, separated by commas. */
    "inline"
    /** As inline, but one line for each role, which labels it. */
    | "roles"
    /** As inline, in the order of travel. */
    | "route"
    /** One below the other. */
    | "rows"
    /** One below the other with numbers. */
    | "numbered"
    | "chips"
    /** Estimates of years, one line for each role. */
    | "years"
    /** The verses of `mentions`, by Bible book when there are many. */
    | "books"

/** What is where on an entity page. In a wide window [about] and [left] are beside [right], otherwise above it. */
export interface KgLayout {
    /** Labelled lines directly below the summary. */
    about: string[]
    left: string[]
    right: string[]
}

const FAMILY = ["family.father", "family.mother", "family.partners", "family.children", "family.siblings", "family.kin"];
const PASSAGES = ["passages.primary", "passages.secondary", "passages.reference"];

const LAYOUT_LIVING: KgLayout = {
    about: ["sameAs", "memberOf", "places", "partOf", "time"],
    left: [...FAMILY, "members", "parts"],
    right: ["events", "themes", ...PASSAGES, "mentions"],
};

/** What each type's page shows and where: the place to change the order of a page. */
export const LAYOUT: Record<KgEntityType, KgLayout> = {
    person: LAYOUT_LIVING,
    group: LAYOUT_LIVING,
    being: LAYOUT_LIVING,
    thing: LAYOUT_LIVING,
    place: {
        about: ["sameAs", "partOf", "time"],
        left: ["locations", "parts", "people"],
        right: ["events", "related", "themes", ...PASSAGES, "mentions"],
    },
    event: {
        about: ["passages.primary", "location", "time", "partOf", "before", "after"],
        left: ["participants", "parts"],
        right: ["themes", "passages.secondary", "passages.reference", "mentions"],
    },
    theme: {
        about: ["broader", "words"],
        left: ["narrower", "passages.primary", "passages.secondary"],
        right: ["related", "contrast", "tagged", "passages.reference", "mentions"],
    },
};

/** The order of the sections on the page of each type. Known sections that are not in it come last. */
export const SECTION_ORDER = Object.fromEntries(
    Object.entries(LAYOUT).map(([type, {about, left, right}]) => [type, [...about, ...left, ...right]])
) as Record<KgEntityType, string[]>;

/** Sections not listed here are shown as "inline". */
const DISPLAY: Record<string, KgDisplay> = {
    sameAs: "roles",
    places: "roles",
    people: "roles",
    location: "roles",
    time: "years",
    events: "numbered",
    parts: "numbered",
    participants: "rows",
    locations: "rows",
    narrower: "rows",
    tagged: "rows",
    candidates: "rows",
    entities: "rows",
    others: "rows",
    themes: "chips",
    related: "chips",
    contrast: "chips",
    mentions: "books",
};

export function displayOf(section: KgSection): KgDisplay {
    if (section.id === "location" && section.total > 1 && section.items.some(item => item.role)) return "route";
    return DISPLAY[section.id] ?? "inline";
}

/** Sections whose rows tell with one line who or what the entity is. */
const WITH_SUMMARY = new Set(["narrower", "candidates", "entities"]);

export const showsSummary = (section: KgSection) => WITH_SUMMARY.has(section.id);

export const isFamily = (section: KgSection) => section.id.startsWith("family.");

export const TYPE_ICONS: Record<KgEntityType, IconDefinition> = {
    person: faUser,
    group: faUsers,
    being: faDove,
    place: faLocationDot,
    event: faCalendarDay,
    theme: faTag,
    thing: faCube,
};

/** The order of entity types where things of many types are grouped by type. */
export const TYPE_ORDER: KgEntityType[] = ["person", "group", "being", "place", "thing", "event", "theme"];

/** The Bible passage [verses]. The link has the numbers of KJVA: the app converts them to those of the Bible it opens. */
export const kgVerseLink = ({osis}: KgVerseRange) => `osis://?osis=${encodeURIComponent(osis)}&v11n=KJVA`;

/** The dictionary entries of a Strong's number. */
export const kgStrongLink = (strong: string) => `ab-w://?strong=${encodeURIComponent(strong)}`;

/** After a verse that refers to somebody without the name. */
export const REFERRED_MARK = "°";

export const isRtlLanguage = (lang: string) => /^(he|arc|ar|fa|ur|yi|syr)(-|$)/.test(lang);

/** The app's words for the words of the data. */
export function useKgLabels() {
    const {strings, sprintf} = useCommon();
    const all = strings as unknown as Record<string, string | undefined>;
    const identifier = (word: string) => word.replace(/[^A-Za-z0-9]/g, "_");
    /** Undefined when there is no label. The word can be anything, also the name of a property that every object has. */
    const label = (kind: string, word: string) => {
        const key = `${kind}_${identifier(word)}`;
        return Object.prototype.hasOwnProperty.call(all, key) ? all[key] : undefined;
    };

    const sectionLabel = (id: string) => label("kgSection", id);
    const roleLabel = (role: string) => label("kgPredicateRole", role) ?? role;
    /** Nothing for the normal case, a passage that tells of its subject. */
    const passageLabel = (kind: string) => kind === "primary" ? null : label("kgPassage", kind) ?? kind;
    const factLabel = (key: string) => label("kgFact", key);
    const typeLabel = (type: KgEntityType) => label("kgType", type) ?? type;
    const typesLabel = (type: KgEntityType) => label("kgTypes", type) ?? type;

    /** Astronomical years as a reader knows them: 0 is 1 BC. */
    function years(from: number, to: number): string {
        const isBc = (year: number) => year <= 0;
        const number = (year: number) => String(isBc(year) ? 1 - year : year);
        const withEra = (text: string, bc: boolean) => sprintf(bc ? strings.kgYearBc : strings.kgYearAd, text);
        if (from === to) return withEra(number(from), isBc(from));
        if (isBc(from) === isBc(to)) return withEra(`${number(from)}–${number(to)}`, isBc(from));
        return `${withEra(number(from), true)} – ${withEra(number(to), false)}`;
    }

    /** Years are always estimates, and belong to the system [chronology]. */
    function estimate(from: number, to: number, chronology: string | null | undefined): string {
        const about = sprintf(strings.kgAbout, years(from, to));
        return chronology ? `${about} (${label("kgChronology", chronology) ?? chronology})` : about;
    }

    return {strings, sprintf, sectionLabel, roleLabel, passageLabel, factLabel, typeLabel, typesLabel, estimate};
}

/** The most rows that one call of `kgRows` gives. */
const ROWS_LIMIT = 500;

/** The rows [offset] until [end] of a section of the page [pageKey]; fewer when they cannot be read. */
export function useKgRows() {
    const {android} = useCommon();
    return async function read(pageKey: string, section: string, offset: number, end: number): Promise<KgItem[]> {
        const rows: KgItem[] = [];
        while (offset + rows.length < end) {
            const start = offset + rows.length;
            const more = await android.kgRows(pageKey, section, start, Math.min(ROWS_LIMIT, end - start));
            if (more.length === 0) break;
            rows.push(...more);
        }
        return rows;
    }
}

/** The rows of [section], of which the page has only the first. */
export function useKgSectionRows(pageKey: string, section: KgSection) {
    const read = useKgRows();
    const items = ref<KgItem[]>(section.items);
    const loading = ref(false);
    const isComplete = computed(() => items.value.length >= section.total);

    async function loadAll() {
        if (loading.value || isComplete.value) return;
        loading.value = true;
        try {
            items.value = [...items.value, ...await read(pageKey, section.id, items.value.length, section.total)];
        } finally {
            loading.value = false;
        }
    }

    return {items, loading, isComplete, loadAll};
}
