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
<!--
  What verses name or refer to, by type. The page can have only the first rows, in which a type can be missing or
  incomplete, so the others are read first. Until then, and if they cannot be read, it is a list like any other.
-->
<template>
  <KgSection v-if="!isComplete" :section="section" :page-key="pageKey" :rows="rows"/>
  <section v-else class="kg-section">
    <h3>{{ sectionLabel(section.id) }}</h3>
    <div class="kg-grid">
      <template v-for="{type, items: ofType} in types" :key="type">
        <div class="kg-label">{{ typesLabel(type) }}</div>
        <div><KgItemList :items="ofType" display="inline"/></div>
      </template>
    </div>
    <KgNotes :notes="section.notes"/>
  </section>
</template>

<script setup lang="ts">
import {computed} from "vue";
import KgItemList from "@/components/knowledge-graph/KgItemList.vue";
import KgNotes from "@/components/knowledge-graph/KgNotes.vue";
import KgSection from "@/components/knowledge-graph/KgSection.vue";
import {KgSection as Section} from "@/types/knowledge-graph";
import {TYPE_ORDER, useKgLabels, useKgSectionRows} from "@/composables/knowledge-graph";

const props = defineProps<{ section: Section, pageKey: string }>();

const {sectionLabel, typesLabel} = useKgLabels();
const rows = useKgSectionRows(props.pageKey, props.section);
const {items, isComplete} = rows;
rows.loadAll();

const types = computed(() => TYPE_ORDER
    .map(type => ({type, items: items.value.filter(({ref}) => ref?.type === type)}))
    .filter(({items}) => items.length > 0));
</script>
