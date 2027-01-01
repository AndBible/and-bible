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
<!-- A small still map of where a place is, on its page. Pressing it opens the big map. -->
<template>
  <a
      v-if="place" class="kg-thumb kg-map-colours"
      :href="kgLink(place.mapKey)" :aria-label="`${strings.kgShowOnMap}: ${page.name}`"
  >
    <svg :viewBox="`0 0 ${SIZE} ${SIZE}`" aria-hidden="true">
      <rect class="kg-thumb-sea" :width="SIZE" :height="SIZE"/>
      <path class="kg-thumb-land" fill-rule="evenodd" :d="paths.land"/>
      <path class="kg-thumb-lake" fill-rule="evenodd" :d="paths.lake"/>
      <path class="kg-thumb-river" :d="paths.river"/>
      <circle class="kg-thumb-halo" :cx="SIZE / 2" :cy="SIZE / 2" r="5"/>
      <circle class="kg-thumb-mark" :class="{'kg-hollow': place.hollow}" :cx="SIZE / 2" :cy="SIZE / 2" r="5"/>
    </svg>
  </a>
</template>

<script setup lang="ts">
import {computed, onUnmounted, shallowRef, watch} from "vue";
import {useCommon} from "@/composables";
import {KgEntityPage} from "@/types/knowledge-graph";
import {hasPosition, LatLng, thumbPath} from "@/utils/kg-map";
import {kgLink} from "@/utils/knowledge-graph";

const props = defineProps<{ page: KgEntityPage }>();

const {android, strings} = useCommon();

/** Of the picture, in the units of its own coordinates. */
const SIZE = 100;
const SPAN_DEGREES = 6;
/** Below this score out of 1000, a position is drawn as doubtful. */
const LIKELY = 500;

const place = computed(() => {
    const {entityType, views, sections} = props.page;
    const map = views.find(({kind}) => kind === "map");
    const best = sections.find(({id}) => id === "locations")?.items[0];
    if (entityType !== "place" || !map || !best) return null;
    // The numbers of this section are texts; an empty one must not count as zero.
    const number = (text: string | undefined) => text ? Number(text) : NaN;
    const lat = number(best.extra.lat);
    const lon = number(best.extra.lon);
    if (!hasPosition({lat, lon})) return null;
    const hollow = best.certainty === "uncertain" || !(number(best.extra.score) >= LIKELY);
    return {mapKey: map.key, lat, lon, hollow};
});

const NO_PATHS = {land: "", lake: "", river: ""};
// Only these texts are kept: the base map itself is large, and is read again for the next page.
const paths = shallowRef(NO_PATHS);
let request = 0;

async function draw(center: LatLng) {
    const mine = ++request;
    try {
        const baseMap = await android.kgBaseMap();
        if (mine !== request || !baseMap) return;
        const path = (layer: keyof typeof NO_PATHS) => thumbPath(baseMap, layer, center, SPAN_DEGREES, SIZE);
        paths.value = {land: path("land"), lake: path("lake"), river: path("river")};
    } catch (e) {
        if (mine === request) console.warn("The map of a place could not be drawn", e);
    }
}

watch(() => place.value && `${place.value.lat} ${place.value.lon}`, () => {
    paths.value = NO_PATHS;
    request++;
    if (place.value) draw([place.value.lat, place.value.lon]);
}, {immediate: true});
onUnmounted(() => request++);
</script>

<style lang="scss">
@use "@/components/knowledge-graph/kg-map.scss";

.kg-thumb {
  display: block;
  // Square from the start, by the viewBox: nothing moves when the map arrives.
  width: min(100%, 9em);
  margin-top: 0.6em;

  > svg {
    display: block;
    width: 100%;
    height: auto;
    border: 1px solid var(--kg-coast);
  }
  .kg-thumb-sea {
    fill: var(--kg-sea);
  }
  .kg-thumb-land {
    fill: var(--kg-land);
    stroke: var(--kg-coast);
    stroke-width: 0.7;
  }
  .kg-thumb-lake {
    fill: var(--kg-water);
  }
  .kg-thumb-river {
    fill: none;
    stroke: var(--kg-water);
    stroke-width: 0.8;
  }
  .kg-thumb-halo {
    fill: none;
    stroke: var(--kg-mark-halo);
    stroke-width: 5;
  }
  .kg-thumb-mark {
    fill: var(--kg-mark);
    stroke: var(--kg-mark);
    stroke-width: 2.5;
    &.kg-hollow {
      fill: var(--kg-mark-halo);
    }
  }
}
</style>
