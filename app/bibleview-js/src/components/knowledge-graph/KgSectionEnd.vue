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
  <!-- There before its text, or else screen readers do not read the text out. -->
  <div v-if="total !== null" role="status"><div v-if="failed" class="kg-failed">{{ strings.kgLoadFailed }}</div></div>
  <button v-if="total !== null" type="button" class="kg-more" :disabled="loading" @click.stop="$emit('more')">
    {{ loading ? strings.kgLoading : failed ? strings.retryLoad : sprintf(strings.kgShowAll, total) }}
  </button>
  <KgNotes :notes="notes"/>
</template>

<script setup lang="ts">
import KgNotes from "@/components/knowledge-graph/KgNotes.vue";
import {useKgLabels} from "@/composables/knowledge-graph";

/** [total] is the number of rows, null when all are shown; [failed] tells that the last try did not give them. */
defineProps<{ notes: string[], total: number | null, loading: boolean, failed: boolean }>();
defineEmits<{ more: [] }>();

const {strings, sprintf} = useKgLabels();
</script>
