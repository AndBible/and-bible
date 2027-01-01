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
<!-- The family tree around a person. Until it is drawn, the people of it as a list. -->
<template>
  <KgPageFrame :icon="faSitemap" :kind="strings.kgTree" :title="page.focus.name" :sources="page.sources">
    <p><a class="kg-open-page" :href="kgLink('entity/' + page.focus.key)">{{ strings.kgOpenPage }}</a></p>
    <p v-if="page.links.length === 0">{{ strings.kgTreeEmpty }}</p>
    <ul v-else class="kg-list kg-section">
      <li v-for="{ref} in page.people" :key="ref.key">
        <a :href="kgLink('entity/' + ref.key)"><bdi dir="auto">{{ ref.name }}</bdi></a>
      </li>
    </ul>
  </KgPageFrame>
</template>

<script setup lang="ts">
import {faSitemap} from "@fortawesome/free-solid-svg-icons";
import KgPageFrame from "@/components/knowledge-graph/KgPageFrame.vue";
import {KgTreePage} from "@/types/knowledge-graph";
import {useKgLabels} from "@/composables/knowledge-graph";
import {kgLink} from "@/utils/knowledge-graph";

defineProps<{ page: KgTreePage, pageKey: string }>();

const {strings} = useKgLabels();
</script>
