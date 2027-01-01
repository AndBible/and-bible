<!--
  - Copyright (c) 2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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
<!-- Instead of a page: the graph has nothing for the key, or there is no graph, or the selection has no verses of it. -->
<template>
  <KgPageFrame :icon="faShareNodes" :kind="strings.kgGraphName" :title="texts[0]">
    <p>{{ texts[1] }}</p>
    <p v-if="page.type !== 'unavailable'"><a :href="kgLink('start')">{{ strings.kgOpenStart }}</a></p>
  </KgPageFrame>
</template>

<script setup lang="ts">
import {computed} from "vue";
import {faShareNodes} from "@fortawesome/free-solid-svg-icons";
import KgPageFrame from "@/components/knowledge-graph/KgPageFrame.vue";
import {KgNotFoundPage, KgNoVersesPage, KgUnavailablePage} from "@/types/knowledge-graph";
import {useKgLabels} from "@/composables/knowledge-graph";
import {kgLink} from "@/utils/knowledge-graph";

const props = defineProps<{ page: KgNotFoundPage | KgUnavailablePage | KgNoVersesPage }>();

const {strings} = useKgLabels();

// A page type that a later version of the app knows is, for this one, a page that is not there.
const texts = computed(() => ({
    "no-verses": [strings.kgExplore, strings.kgNothingHere],
    "unavailable": [strings.kgUnavailableTitle, strings.kgUnavailable],
    "not-found": [strings.kgNotFoundTitle, strings.kgNotFound],
})[props.page.type] ?? [strings.kgNotFoundTitle, strings.kgNotFound]);
</script>
