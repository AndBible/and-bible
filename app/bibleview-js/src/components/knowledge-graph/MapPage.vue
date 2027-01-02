<!--
  - Copyright (c) 2027 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
  -
  - This file is part of AndBible: Bible Study (http://github.com/AndBible/and-bible).
  -
  - AndBible is free software: you can redistribute it and/or modify it under the
  - terms of the GNU General Public License as published by the Free Software Foundation,
  - either version 3 of the License, or (at your option) any later version.
  -
  - AndBible is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
  - without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
  - See the GNU General Public License for more details.
  -
  - You should have received a copy of the GNU General Public License along with AndBible.
  - If not, see http://www.gnu.org/licenses/.
  -->
<!-- The places and journeys of an entity or of some verses: on a map, and all of it also as text. -->
<template>
  <KgPageFrame :icon="faMap" :kind="strings.kgMap" :title="page.title" :sources="page.sources">
    <p v-if="backKey"><a class="kg-open-page" :href="kgLink(backKey)">{{ strings.kgOpenPage }}</a></p>
    <div class="kg-map-page" @keydown.esc="onEscape">
      <p v-if="!hasMap">{{ strings.kgMapEmpty }}</p>
      <template v-else>
        <div ref="mapBox">
          <KgMapView
              ref="mapView" :markers="shownMarkers" :legs="shownLegs" :ends="ends" :numbers="numbers" :candidates="candidatesOnMap" :additions="additions"
              :selected="selected?.ref.key ?? null" :label="sprintf(strings.kgMapOf, page.title)"
              @select="select" @show-all="chosen = null" @failed="failed = true"
          />
        </div>
        <KgMapPanel
            v-if="!failed" :places="selectedPlaces" :additions="additions" :doubt="selected ? markerDoubt(selected) : null" :candidates="candidates"
            :open="showCandidates" @select="key => select([key])" @close="select([])"
            @toggle="showCandidates = !showCandidates"
        />
        <ul v-if="!failed && legend.length > 0" class="kg-map-legend">
          <li v-for="text in legend" :key="text">{{ text }}</li>
        </ul>
      </template>

      <KgMapJourneys :page="page" :additions="additions" :can-choose="canShow" :chosen="chosen" @choose="choose"/>

      <section v-if="page.markers.length > 0" class="kg-section kg-map-places">
        <h3>{{ strings.kgSection_places }}</h3>
        <ul class="kg-list">
          <li v-for="{marker, located, doubt} in rows" :key="marker.ref.key">
            <button
                v-if="canShow && located" type="button" class="kg-map-button kg-map-show"
                :aria-label="showLabel(marker.ref)" @click.stop="showPlace(marker.ref.key)"
            >
              <FontAwesomeIcon :icon="faLocationDot"/>
            </button>
            <a :href="kgLink('entity/' + marker.ref.key)"><bdi dir="auto">{{ marker.ref.name }}</bdi></a>
            <template v-if="doubt">{{ " " }}<span class="kg-uncertain">{{ doubt }}</span></template>
            <span v-if="additions.has(marker.ref.key)" class="kg-summary" dir="auto">{{ additions.get(marker.ref.key)?.about }}</span>
            <template v-if="!located">{{ " " }}<span class="kg-muted">{{ strings.kgMapNoPosition }}</span></template>
            <ul v-if="!(canShow && located) && marker.candidates.length > 0" class="kg-summary">
              <li v-for="(candidate, index) in marker.candidates" :key="index">
                <bdi dir="auto">{{ candidate.label ?? strings.kgMapOtherPosition }}</bdi>{{ " " }}{{ confidence(candidate.score) }}
              </li>
            </ul>
            <span v-else-if="marker.candidates.length > 0" class="kg-summary">
              {{ sprintf(strings.kgMapOtherPositions, marker.candidates.length) }}
            </span>
          </li>
        </ul>
        <button v-if="rows.length < page.markers.length" type="button" class="kg-more" @click.stop="allRows = true">
          {{ sprintf(strings.kgShowAll, page.markers.length) }}
        </button>
      </section>

      <section v-if="page.notLocated.length > 0" class="kg-section">
        <h3>{{ strings.kgNotLocated }}</h3>
        <ul class="kg-list">
          <li v-for="ref in page.notLocated" :key="ref.key">
            <a :href="kgLink('entity/' + ref.key)"><bdi dir="auto">{{ ref.name }}</bdi></a>
            <span v-if="additions.has(ref.key)" class="kg-summary" dir="auto">{{ additions.get(ref.key)?.about }}</span>
          </li>
        </ul>
      </section>
    </div>
  </KgPageFrame>
</template>

<script setup lang="ts">
import {computed, nextTick, ref, shallowRef} from "vue";
import {FontAwesomeIcon} from "@fortawesome/vue-fontawesome";
import {faLocationDot, faMap} from "@fortawesome/free-solid-svg-icons";
import KgMapJourneys from "@/components/knowledge-graph/KgMapJourneys.vue";
import KgMapPanel from "@/components/knowledge-graph/KgMapPanel.vue";
import KgMapView from "@/components/knowledge-graph/KgMapView.vue";
import KgPageFrame from "@/components/knowledge-graph/KgPageFrame.vue";
import {useCommon} from "@/composables";
import {useKgMapDoubt} from "@/composables/kg-map-doubt";
import {KgLeg, KgMapPage, KgMarker, KgRef} from "@/types/knowledge-graph";
import {brokenBecause, hasPosition, namesakeAdditions, numberStops, stopNumbers} from "@/utils/kg-map";
import {kgLink} from "@/utils/knowledge-graph";

const props = defineProps<{ page: KgMapPage, pageKey: string }>();

const {strings, sprintf, calculatedConfig} = useCommon();
const {markerDoubt, confidence} = useKgMapDoubt(props.page);

const FIRST_ROWS = 30;

/** The page of what the map is of. */
const backKey = computed(() => {
    const {scope, verses} = props.page;
    if (scope) return `entity/${scope.key}`;
    return verses ? `verse/${verses.first}-${verses.last}` : null;
});

const located = props.page.markers.filter(hasPosition);
const hasMap = located.length > 0;
const byKey = new Map(props.page.markers.map(marker => [marker.ref.key, marker]));
/** For the places that share their name with another one of this page. */
const additions = namesakeAdditions([
    ...props.page.markers.map(({ref, label}) => ({...ref, label})),
    ...props.page.notLocated.map(ref => ({...ref, label: null})),
]);
/** Whether the map library could not be loaded. */
const failed = ref(false);
/** Whether there is a map to show things on. */
const canShow = computed(() => hasMap && !failed.value);

// What is shown alone

const chosen = shallowRef<{route: number, leg: number | null} | null>(null);

/** The certainty of a leg has the doubt of its journey in it already, and can be surer. */
const legsOf = ({route, leg}: {route: number, leg: number | null}): KgLeg[] => {
    const {legs} = props.page.routes[route];
    return leg === null ? legs : [legs[leg]];
};
const stopKeys = (legs: KgLeg[]) => new Set(legs.flatMap(leg => leg.stops.map(stop => stop.place)));

/** The legs of each journey, or of the part of one, that is shown. */
const shownJourneys = computed(() =>
    chosen.value ? [legsOf(chosen.value)] : props.page.routes.map((_, route) => legsOf({route, leg: null})));
const shownLegs = computed(() => shownJourneys.value.flat());
const ends = computed(() => new Set(shownJourneys.value.flatMap(legs => {
    const stops = legs.flatMap(leg => leg.stops);
    return stops.length > 0 ? [stops[0].place, stops[stops.length - 1].place] : [];
})));

const shownMarkers = computed(() => {
    if (!chosen.value) return located;
    const keys = stopKeys(shownLegs.value);
    return located.filter(marker => keys.has(marker.ref.key));
});

/** Numbers only for one journey or one part of it: with more they would say nothing. */
const numbers = computed(() => {
    const {routes} = props.page;
    if (chosen.value && chosen.value.leg !== null) {
        const stops = numberStops(routes[chosen.value.route].legs)[chosen.value.leg];
        const result = new Map<string, number[]>();
        for (const {stop, number} of stops) result.set(stop.place, [...result.get(stop.place) ?? [], number]);
        return result;
    }
    const route = chosen.value ? routes[chosen.value.route] : routes.length === 1 ? routes[0] : null;
    return route ? stopNumbers(route.legs) : null;
});

const legend = computed(() => {
    const broken = shownLegs.value.map(leg => brokenBecause(leg, byKey));
    return [
        broken.some(b => b.doubt) && strings.kgMapLegendDoubt,
        broken.some(b => b.skipped) && strings.kgMapLegendSkipped,
        shownMarkers.value.some(marker => marker.hollow) && strings.kgMapLegendHollow,
    ].filter((text): text is string => !!text);
});

// What is selected

const selection = shallowRef<string[]>([]);
const showCandidates = ref(false);

const selectedPlaces = computed(() => selection.value.flatMap((key): KgMarker[] => {
    const marker = byKey.get(key);
    return marker ? [marker] : [];
}));
const selected = computed(() => selectedPlaces.value.length === 1 ? selectedPlaces.value[0] : null);
const candidates = computed(() => (selected.value?.candidates ?? [])
    .map(candidate => ({...candidate, label: candidate.label ?? strings.kgMapOtherPosition})));
const NONE: never[] = [];
const candidatesOnMap = computed(() => showCandidates.value ? candidates.value.filter(hasPosition) : NONE);

function select(keys: string[]) {
    // The chosen place lies above its other positions: a press that was meant for one of them must not hide them, also
    // when other places are as near.
    if (showCandidates.value && keys[0] === selected.value?.ref.key) return;
    selection.value = keys;
    showCandidates.value = false;
}

function onEscape(event: KeyboardEvent) {
    if (selection.value.length === 0) return;
    event.stopPropagation();
    select([]);
}

// From the lists to the map

const mapView = ref<InstanceType<typeof KgMapView>>();
const mapBox = ref<HTMLElement>();

/** Scrolls the map below the toolbar when less than half of it can be seen. */
function bringIntoSight() {
    const box = mapBox.value?.firstElementChild?.getBoundingClientRect();
    if (!box) return;
    const top = calculatedConfig?.value?.topOffset ?? 0;
    const visible = Math.min(box.bottom, window.innerHeight) - Math.max(box.top, top);
    if (visible < box.height / 2) window.scrollBy(0, box.top - top);
}

async function choose(route: number, leg: number | null) {
    if (chosen.value?.route === route && chosen.value.leg === leg) {
        chosen.value = null;
    } else {
        const keys = stopKeys(legsOf({route, leg}));
        // Nothing of it can be shown: the map stays as it was.
        if (!located.some(marker => keys.has(marker.ref.key))) return;
        chosen.value = {route, leg};
    }
    // The chosen place may not be on the map any more.
    select([]);
    await nextTick();
    mapView.value?.fit();
    // Showing all again is no reason to move the page.
    if (chosen.value) bringIntoSight();
}

async function showPlace(key: string) {
    if (!shownMarkers.value.some(marker => marker.ref.key === key)) chosen.value = null;
    select([key]);
    await nextTick();
    mapView.value?.reveal(key);
    bringIntoSight();
}

// The list of places

const showLabel = ({key, name}: KgRef) => {
    const addition = additions.get(key);
    return sprintf(strings.kgMapShowPlace, name) + (addition ? `: ${addition.about}` : "");
};

const allRows = ref(false);
const rows = computed(() => (allRows.value ? props.page.markers : props.page.markers.slice(0, FIRST_ROWS))
    .map(marker => ({marker, located: hasPosition(marker), doubt: markerDoubt(marker)})));
</script>

<style lang="scss">
.kg-map-page {
  .kg-map-panel {
    padding: 0.4em 0;
    > p:first-child {
      margin-top: 0;
    }
  }
  .kg-map-choices {
    display: flex;
    flex-wrap: wrap;
  }
  // A frame tells a button from text, without colour.
  button.kg-map-button {
    margin: 0.3em 0.5em 0 0;
    padding: 0.3em 0.6em;
    border: 1px solid var(--kg-line);
    border-radius: 0.4em;
    background: var(--kg-chip);
    [dir=rtl] & {
      margin: 0.3em 0 0 0.5em;
    }
    &[aria-pressed=true], &[aria-expanded=true] {
      border-width: 2px;
      border-color: currentColor;
      font-weight: bold;
    }
  }
  button.kg-map-show {
    min-width: 2.4em;
    margin-top: 0;
    text-align: center;
  }
  .kg-map-legend {
    font-size: var(--kg-small);
    opacity: var(--kg-muted);
  }
  .kg-map-heading > h3 {
    margin-bottom: 0.2em;
  }
  .kg-map-leg {
    margin-top: 0.8em;
  }
  .kg-map-arrow-text {
    display: inline-block;
    [dir=rtl] & {
      transform: scaleX(-1);
    }
  }
}
</style>
