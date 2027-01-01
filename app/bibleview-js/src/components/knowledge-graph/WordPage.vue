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
  <KgPageFrame :icon="faLanguage" :kind="strings.kgWord" :title="page.strong" :sources="page.sources"
               :title-mark="uncertain ? strings.kgCertainty_uncertain : undefined">
    <p><a :href="kgStrongLink(page.strong)">{{ strings.kgOpenDictionary }}</a></p>
    <KgSection v-for="section in sections" :key="section.id" :section="section" :page-key="pageKey"/>
  </KgPageFrame>
</template>

<script setup lang="ts">
import {computed} from "vue";
import {faLanguage} from "@fortawesome/free-solid-svg-icons";
import KgPageFrame from "@/components/knowledge-graph/KgPageFrame.vue";
import KgSection from "@/components/knowledge-graph/KgSection.vue";
import {KgWordPage} from "@/types/knowledge-graph";
import {kgStrongLink, useKgLabels} from "@/composables/knowledge-graph";

const props = defineProps<{
    page: KgWordPage
    pageKey: string
    /** Whether the word has the number of the page is open to doubt. */
    uncertain?: boolean
}>();

const {strings, sectionLabel} = useKgLabels();
const sections = computed(() => props.page.sections.filter(({id}) => sectionLabel(id) !== undefined));
</script>
