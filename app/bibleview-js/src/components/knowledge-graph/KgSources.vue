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
  <footer class="kg-section kg-sources">
    <KgFold v-model="open" :title="strings.kgSources"/>
    <ul v-if="open" class="kg-list">
      <li v-for="source in sources" :key="source.key">
        <a v-if="source.url" :href="source.url"><bdi dir="auto">{{ source.title }}</bdi></a>
        <bdi v-else dir="auto">{{ source.title }}</bdi>
        {{ " " }}<bdi class="kg-muted" dir="auto">{{ source.licence }}</bdi>
        <span class="kg-summary" dir="auto">{{ source.attribution }}</span>
      </li>
    </ul>
  </footer>
</template>

<script setup lang="ts">
import {ref} from "vue";
import KgFold from "@/components/knowledge-graph/KgFold.vue";
import {KgSource} from "@/types/knowledge-graph";
import {useKgLabels} from "@/composables/knowledge-graph";

defineProps<{ sources: KgSource[] }>();

const open = ref(false);
const {strings} = useKgLabels();
</script>
