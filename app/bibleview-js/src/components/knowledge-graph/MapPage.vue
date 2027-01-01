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
<!-- The places of an entity or of some verses. Until there is a map, the places as a list. -->
<template>
  <KgPageFrame :icon="faMap" :kind="strings.kgMap" :title="page.title" :sources="page.sources">
    <p v-if="backKey"><a class="kg-open-page" :href="kgLink(backKey)">{{ strings.kgOpenPage }}</a></p>
    <p v-if="page.markers.length === 0">{{ strings.kgMapEmpty }}</p>
    <ul v-else class="kg-list kg-section">
      <li v-for="{ref} in page.markers" :key="ref.key">
        <a :href="kgLink('entity/' + ref.key)"><bdi dir="auto">{{ ref.name }}</bdi></a>
      </li>
    </ul>
    <section v-if="page.notLocated.length > 0" class="kg-section">
      <h3>{{ strings.kgNotLocated }}</h3>
      <ul class="kg-list">
        <li v-for="ref in page.notLocated" :key="ref.key">
          <a :href="kgLink('entity/' + ref.key)"><bdi dir="auto">{{ ref.name }}</bdi></a>
        </li>
      </ul>
    </section>
  </KgPageFrame>
</template>

<script setup lang="ts">
import {computed} from "vue";
import {faMap} from "@fortawesome/free-solid-svg-icons";
import KgPageFrame from "@/components/knowledge-graph/KgPageFrame.vue";
import {KgMapPage} from "@/types/knowledge-graph";
import {useKgLabels} from "@/composables/knowledge-graph";
import {kgLink} from "@/utils/knowledge-graph";

const props = defineProps<{ page: KgMapPage, pageKey: string }>();

const {strings} = useKgLabels();

/** The page of what the map is of. */
const backKey = computed(() => {
    const {scope, verses} = props.page;
    if (scope) return `entity/${scope.key}`;
    return verses ? `verse/${verses.first}-${verses.last}` : null;
});
</script>
