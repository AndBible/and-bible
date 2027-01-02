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
  <KgPageFrame :icon="faShareNodes" :kind="strings.kgStart" :title="strings.kgGraphName" :sources="page.sources">
    <KgViewLinks :views="page.views"/>
    <div v-if="types.length > 0" class="kg-about kg-grid">
      <template v-for="{type, count} in types" :key="type">
        <div class="kg-label">{{ typesLabel(type) }}</div>
        <div>{{ count }}</div>
      </template>
    </div>
    <KgSection v-for="section in sections" :key="section.id" :section="section" :page-key="pageKey" display="rows" summary/>
  </KgPageFrame>
</template>

<script setup lang="ts">
import {computed} from "vue";
import {faShareNodes} from "@fortawesome/free-solid-svg-icons";
import {sortBy} from "lodash";
import KgPageFrame from "@/components/knowledge-graph/KgPageFrame.vue";
import KgSection from "@/components/knowledge-graph/KgSection.vue";
import KgViewLinks from "@/components/knowledge-graph/KgViewLinks.vue";
import {KgStartPage} from "@/types/knowledge-graph";
import {TYPE_ORDER, useKgLabels} from "@/composables/knowledge-graph";

const props = defineProps<{ page: KgStartPage, pageKey: string }>();

const {strings, sectionLabel, typesLabel} = useKgLabels();
const types = computed(() => sortBy(props.page.types, ({type}) => TYPE_ORDER.indexOf(type)));
const sections = computed(() => props.page.sections.filter(({id}) => sectionLabel(id) !== undefined));
</script>
