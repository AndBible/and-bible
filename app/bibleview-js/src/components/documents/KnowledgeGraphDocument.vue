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
  <EntityPage v-if="page.type === 'entity'" :page="page"/>
  <VersesPage v-else-if="page.type === 'verses'" :page="page" :page-key="document.key"/>
  <ChoicePage v-else-if="page.type === 'choice'" :page="page" :page-key="document.key"/>
  <WordPage v-else-if="page.type === 'word'" :page="page" :page-key="document.key"/>
  <StartPage v-else-if="page.type === 'start'" :page="page" :page-key="document.key"/>
  <TreePage v-else-if="page.type === 'tree'" :page="page" :page-key="document.key"/>
  <MapPage v-else-if="page.type === 'map'" :page="page" :page-key="document.key"/>
  <TimelinePage v-else-if="page.type === 'timeline'" :page="page" :page-key="document.key"/>
  <UnavailablePage v-else :page="page"/>
</template>

<script setup lang="ts">
import ChoicePage from "@/components/knowledge-graph/ChoicePage.vue";
import EntityPage from "@/components/knowledge-graph/EntityPage.vue";
import MapPage from "@/components/knowledge-graph/MapPage.vue";
import StartPage from "@/components/knowledge-graph/StartPage.vue";
import TimelinePage from "@/components/knowledge-graph/TimelinePage.vue";
import TreePage from "@/components/knowledge-graph/TreePage.vue";
import UnavailablePage from "@/components/knowledge-graph/UnavailablePage.vue";
import VersesPage from "@/components/knowledge-graph/VersesPage.vue";
import WordPage from "@/components/knowledge-graph/WordPage.vue";
import {KnowledgeGraphDocument} from "@/types/documents";

const props = defineProps<{ document: KnowledgeGraphDocument }>();
const {page} = props.document;
</script>
