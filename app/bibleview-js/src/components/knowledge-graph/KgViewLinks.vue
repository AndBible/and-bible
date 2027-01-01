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
<!-- The links from a page to the views of the same data. -->
<template>
  <div v-if="links.length > 0" class="kg-views">
    <a v-for="link in links" :key="link.key" :href="kgLink(link.key)"><FontAwesomeIcon :icon="link.icon"/>{{ link.text }}</a>
  </div>
</template>

<script setup lang="ts">
import {computed} from "vue";
import {FontAwesomeIcon} from "@fortawesome/vue-fontawesome";
import {IconDefinition} from "@fortawesome/fontawesome-svg-core";
import {faMap, faSitemap, faTimeline} from "@fortawesome/free-solid-svg-icons";
import {KgViewLink} from "@/types/knowledge-graph";
import {useKgLabels} from "@/composables/knowledge-graph";
import {kgLink} from "@/utils/knowledge-graph";

const props = defineProps<{ views: KgViewLink[] }>();

const {strings} = useKgLabels();

/** Nothing for a kind that a later version of the app knows. */
function look({kind, label}: KgViewLink): { icon: IconDefinition, text: string } | undefined {
    switch (kind) {
        case "tree":
            return {icon: faSitemap, text: strings.kgShowTree};
        case "map":
            return {icon: faMap, text: label === "chapter" ? strings.kgMapOfChapter : strings.kgShowOnMap};
        case "timeline":
            return {icon: faTimeline, text: strings.kgShowTimeline};
    }
}

const links = computed(() => props.views.flatMap(view => {
    const how = look(view);
    return how ? [{...how, key: view.key}] : [];
}));
</script>
