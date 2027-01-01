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
<!-- At an end of a timeline that is not all there: gets more of it. -->
<template>
  <!-- There before its text, or else screen readers do not read the text out. -->
  <div role="status"><div v-if="end.failed && !end.loading" class="kg-failed">{{ strings.kgLoadFailed }}</div></div>
  <!-- Not disabled while loading: that would take the focus away from it. -->
  <button type="button" class="kg-more" :aria-disabled="end.loading" @click.stop="$emit('more')">
    {{ end.loading ? strings.kgLoading : end.failed ? strings.retryLoad : text }}
  </button>
</template>

<script setup lang="ts">
import {KgTimelineEnd} from "@/composables/kg-timeline";
import {useKgLabels} from "@/composables/knowledge-graph";

defineProps<{ end: KgTimelineEnd, text: string }>();
defineEmits<{ more: [] }>();

const {strings} = useKgLabels();
</script>
