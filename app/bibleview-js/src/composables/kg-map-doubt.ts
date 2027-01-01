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

import {useKgLabels} from "@/composables/knowledge-graph";
import {KgLeg, KgMapPage, KgMarker, KgRoute} from "@/types/knowledge-graph";

/** Below this score out of 1000, a position is doubtful. */
export const LIKELY_SCORE = 500;

/**
 * What is doubtful about the things of a map, in words; null when nothing is. The doubt of places and journeys needs the
 * [page]; how sure a proposed position is does not.
 */
export function useKgMapDoubt(page?: KgMapPage) {
    const {strings, sprintf} = useKgLabels();

    function markerDoubt({ref, certainty, score}: KgMarker): string | null {
        const uncertain = certainty === "uncertain";
        // On the map of the place itself, there is nothing to doubt but where it is.
        if ((uncertain && page?.scope?.key === ref.key) || score < LIKELY_SCORE) return strings.kgMapDoubtPosition;
        return uncertain ? strings.kgMapDoubtPlace : null;
    }

    function routeDoubt({certainty}: KgRoute): string | null {
        if (certainty !== "uncertain") return null;
        return page!.scope
            ? sprintf(strings.kgMapDoubtJourneyOf, page!.title)
            : sprintf(strings.kgMapDoubtJourneyIn, page!.title);
    }

    function legDoubt(route: KgRoute, {certainty}: KgLeg): string | null {
        if (certainty !== "uncertain") return null;
        return routeDoubt(route) ?? strings.kgMapDoubtPart;
    }

    /** Of a proposed position, as on the pages of places. */
    const confidence = (score: number) =>
        sprintf(strings.kgConfidence, score > 0 && score < 10 ? "<1" : Math.round(score / 10));

    return {markerDoubt, routeDoubt, legDoubt, confidence};
}
