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
<!-- Events in the order of time. Until there is a timeline, the first ones as a list. -->
<template>
  <KgPageFrame :icon="faTimeline" :kind="strings.kgTimeline" :title="page.scope?.name ?? strings.kgGraphName" :sources="page.sources">
    <p>
      <a v-if="page.scope" class="kg-open-page" :href="kgLink('entity/' + page.scope.key)">{{ strings.kgOpenPage }}</a>
      <a v-else class="kg-open-page" :href="kgLink('start')">{{ strings.kgOpenStart }}</a>
    </p>
    <p v-if="page.total === 0">{{ strings.kgTimelineEmpty }}</p>
    <ul v-else class="kg-list kg-section">
      <li v-for="({ref}, index) in page.items" :key="index">
        <a :href="kgLink('entity/' + ref.key)"><bdi dir="auto">{{ ref.name }}</bdi></a>
      </li>
    </ul>
  </KgPageFrame>
</template>

<script setup lang="ts">
import {faTimeline} from "@fortawesome/free-solid-svg-icons";
import KgPageFrame from "@/components/knowledge-graph/KgPageFrame.vue";
import {KgTimelinePage} from "@/types/knowledge-graph";
import {useKgLabels} from "@/composables/knowledge-graph";
import {kgLink} from "@/utils/knowledge-graph";

defineProps<{ page: KgTimelinePage, pageKey: string }>();

const {strings} = useKgLabels();
</script>
