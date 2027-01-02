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
<!-- What the map says about the place that was pressed, or the places that it can have meant. -->
<template>
  <div ref="panel" class="kg-map-panel" aria-live="polite" tabindex="-1">
    <p v-if="places.length === 0" class="kg-muted">{{ strings.kgMapHint }}</p>
    <template v-else-if="places.length > 1">
      <p>{{ strings.kgMapSeveral }}</p>
      <div class="kg-map-choices">
        <button v-for="{ref} in places" :key="ref.key" type="button" class="kg-map-button" @click.stop="leave(() => $emit('select', ref.key))">
          <bdi dir="auto">{{ ref.name }}</bdi>
          <span v-if="aboutOf(ref)" class="kg-summary" dir="auto">{{ aboutOf(ref) }}</span>
        </button>
      </div>
    </template>
    <template v-else>
      <p>
        <a :href="kgLink('entity/' + place.ref.key)"><bdi dir="auto">{{ place.ref.name }}</bdi></a>
        <template v-if="doubt">{{ " " }}<span class="kg-uncertain">{{ doubt }}</span></template>
      </p>
      <span v-if="place.ref.summary" class="kg-summary" dir="auto">{{ place.ref.summary }}</span>
      <span v-if="place.label && place.label !== place.ref.name" class="kg-summary" dir="auto">{{ place.label }}</span>
      <div class="kg-map-choices">
        <button
            v-if="candidates.length > 0" type="button" class="kg-map-button" :aria-expanded="open"
            @click.stop="$emit('toggle')"
        >
          {{ sprintf(strings.kgMapOtherPositions, candidates.length) }}
        </button>
        <button type="button" class="kg-map-button" @click.stop="leave(() => $emit('close'))">{{ strings.kgMapClose }}</button>
      </div>
      <ul v-if="open" class="kg-list">
        <li v-for="(candidate, index) in candidates" :key="index">
          <bdi dir="auto">{{ candidate.label }}</bdi>{{ " " }}<span class="kg-muted">{{ confidence(candidate.score) }}</span>
        </li>
      </ul>
    </template>
  </div>
</template>

<script setup lang="ts">
import {computed, ref} from "vue";
import {useKgMapDoubt} from "@/composables/kg-map-doubt";
import {useKgLabels} from "@/composables/knowledge-graph";
import {KgCandidate, KgMarker, KgRef} from "@/types/knowledge-graph";
import {NameAddition} from "@/utils/kg-map";
import {kgLink} from "@/utils/knowledge-graph";

const props = defineProps<{
    /** The place that is chosen, or the several among which to choose. */
    places: KgMarker[]
    /** What tells places with the same name apart, by key. */
    additions: ReadonlyMap<string, NameAddition>
    /** Of the one place. */
    doubt: string | null
    /** Its other positions, each with a name. */
    candidates: KgCandidate[]
    /** Whether they are shown. */
    open: boolean
}>();

defineEmits<{ select: [key: string], toggle: [], close: [] }>();

const {strings, sprintf} = useKgLabels();
const {confidence} = useKgMapDoubt();

const aboutOf = ({key, summary}: KgRef) => props.additions.get(key)?.about ?? summary;

const place = computed(() => props.places[0]);

const panel = ref<HTMLElement>();

/** For a press that takes its own button away: the focus would be lost with it. */
function leave(press: () => void) {
    if (panel.value!.contains(document.activeElement)) panel.value!.focus({preventScroll: true});
    press();
}
</script>
