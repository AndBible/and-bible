/// <reference types="vite/client" />
// The page types of types/knowledge-graph.ts against the example pages that KgPageJsonTest makes from the Kotlin code:
// `npm run type-check` fails here when a page has a property that the types miss, or lacks one that they have.

import {describe, expect, it} from "vitest";
import type {
    KgChoicePage, KgEntityPage, KgNotFoundPage, KgNoVersesPage, KgStartPage, KgUnavailablePage, KgVersesPage, KgWordPage,
    KgMapPage, KgTimelinePage, KgTreePage,
} from "@/types/knowledge-graph";

import being from "./data/knowledge-graph/being.json";
import choice from "./data/knowledge-graph/choice.json";
import event from "./data/knowledge-graph/event.json";
import group from "./data/knowledge-graph/group.json";
import journey from "./data/knowledge-graph/journey.json";
import noVerses from "./data/knowledge-graph/no-verses.json";
import notFound from "./data/knowledge-graph/not-found.json";
import personWithLongList from "./data/knowledge-graph/person-with-long-list.json";
import personWithSectionNote from "./data/knowledge-graph/person-with-section-note.json";
import person from "./data/knowledge-graph/person.json";
import place from "./data/knowledge-graph/place.json";
import start from "./data/knowledge-graph/start.json";
import theme from "./data/knowledge-graph/theme.json";
import thing from "./data/knowledge-graph/thing.json";
import unavailable from "./data/knowledge-graph/unavailable.json";
import verses from "./data/knowledge-graph/verses.json";
import word from "./data/knowledge-graph/word.json";
// Views
import map from "./data/knowledge-graph/map.json";
import mapOfJourney from "./data/knowledge-graph/map-of-journey.json";
import mapOfVerses from "./data/knowledge-graph/map-of-verses.json";
import timeline from "./data/knowledge-graph/timeline.json";
import timelineOfPerson from "./data/knowledge-graph/timeline-of-person.json";
import tree from "./data/knowledge-graph/tree.json";

/** An imported JSON file has `string` where the types name the strings that occur. */
type Widened<T> =
    T extends string ? string :
        T extends (infer E)[] ? Widened<E>[] :
            T extends object ? {[K in keyof T]: Widened<T[K]>} : T;

/**
 * The names of all properties anywhere in [T]. Not those inside `extra`: its names are free (`Record<string, string>`),
 * and `string` among the names of a page would allow every name.
 */
type Names<T> =
    T extends (infer E)[] ? Names<E> :
        T extends object ? {[K in keyof T]-?: K extends "extra" ? K : K | Names<T[K]>}[keyof T] : never;

/** The property names of the JSON file that no type of the page has. */
type Unknown<Json, Page> = Exclude<Names<Json>, Names<Page>>;

function page<Page>() {
    return <Json extends Widened<Page>>(json: Json & ([Unknown<Json, Page>] extends [never] ? unknown : Unknown<Json, Page>)) => json;
}

const examples = import.meta.glob("./data/knowledge-graph/*.json", {eager: true, import: "default"});

describe("the example pages", () => {
    it("are typed as KgPage", () => {
        const pages = [
            ...[being, event, group, journey, personWithLongList, personWithSectionNote, person, place, theme, thing]
                .map(json => page<KgEntityPage>()(json)),
            page<KgChoicePage>()(choice),
            page<KgNotFoundPage>()(notFound),
            page<KgNoVersesPage>()(noVerses),
            page<KgStartPage>()(start),
            page<KgUnavailablePage>()(unavailable),
            page<KgVersesPage>()(verses),
            page<KgWordPage>()(word),
            ...[map, mapOfJourney, mapOfVerses].map(json => page<KgMapPage>()(json)),
            ...[timeline, timelineOfPerson].map(json => page<KgTimelinePage>()(json)),
            page<KgTreePage>()(tree),
        ];
        // A new example file must be added to the list above.
        expect(pages).toHaveLength(Object.keys(examples).length);
        expect(new Set(pages)).toEqual(new Set(Object.values(examples)));
    });

    it("are rejected with a property that the types do not have", () => {
        // `npm run type-check` fails here when the check above lets such a property through.
        const section = person.sections[0];
        const onPage = {...person, bogus: 1};
        const onItem = {...person, sections: [{...section, items: [{...section.items[0], bogus: 1}]}]};
        // @ts-expect-error an unknown property of a page
        page<KgEntityPage>()(onPage);
        // @ts-expect-error an unknown property of a row
        page<KgEntityPage>()(onItem);
    });
});
