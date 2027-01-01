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
<template>
  <KgItemList
      v-if="items.length > 0"
      :items="items" :display="display" :summary="summary" :is-word="isWord" :hide-role="hideRole" :is-passage="isPassage"
  />
  <div v-for="({text, uncertain}, index) in texts" :key="index">
    <bdi dir="auto">{{ text }}</bdi>
    <template v-if="uncertain">{{ " " }}<span class="kg-uncertain">{{ strings.kgCertainty_uncertain }}</span></template>
  </div>
  <KgNotes :notes="notes"/>
</template>

<script setup lang="ts">
import KgItemList from "@/components/knowledge-graph/KgItemList.vue";
import KgNotes from "@/components/knowledge-graph/KgNotes.vue";
import {KgItem} from "@/types/knowledge-graph";
import {KgDisplay, useKgLabels} from "@/composables/knowledge-graph";

defineOptions({inheritAttrs: false});
withDefaults(defineProps<{
    items?: KgItem[]
    display?: KgDisplay
    summary?: boolean
    isWord?: boolean
    hideRole?: boolean
    isPassage?: boolean
    texts?: {text: string, uncertain: boolean}[]
    notes?: string[]
}>(), {items: () => [], display: "inline", summary: false, isWord: false, hideRole: false, isPassage: false, texts: () => [], notes: () => []});

const {strings} = useKgLabels();
</script>
