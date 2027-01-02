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
  <KgPageFrame :icon="faCompass" :kind="strings.kgExplore" :title="page.verses.name" :sources="page.sources">
    <KgViewLinks :views="page.views"/>
    <p v-if="sections.length === 0">{{ strings.kgNothingHere }}</p>
    <template v-for="section in sections" :key="section.id">
      <KgNamedSection v-if="section.id === 'named' || section.id === 'referred'" :section="section" :page-key="pageKey"/>
      <KgSection v-else :section="section" :page-key="pageKey" is-passage display="rows"/>
    </template>
  </KgPageFrame>
</template>

<script setup lang="ts">
import {computed} from "vue";
import {faCompass} from "@fortawesome/free-solid-svg-icons";
import KgNamedSection from "@/components/knowledge-graph/KgNamedSection.vue";
import KgPageFrame from "@/components/knowledge-graph/KgPageFrame.vue";
import KgSection from "@/components/knowledge-graph/KgSection.vue";
import KgViewLinks from "@/components/knowledge-graph/KgViewLinks.vue";
import {KgVersesPage} from "@/types/knowledge-graph";
import {useKgLabels} from "@/composables/knowledge-graph";

const props = defineProps<{ page: KgVersesPage, pageKey: string }>();

const {strings, sectionLabel} = useKgLabels();
const sections = computed(() => props.page.sections.filter(({id}) => sectionLabel(id) !== undefined));
</script>
