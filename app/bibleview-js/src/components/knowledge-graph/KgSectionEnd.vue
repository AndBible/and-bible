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
  <button v-if="total !== null" type="button" class="kg-more" :disabled="loading" @click.stop="$emit('more')">
    {{ sprintf(strings.kgShowAll, total) }}
  </button>
  <KgNotes :notes="notes"/>
</template>

<script setup lang="ts">
import KgNotes from "@/components/knowledge-graph/KgNotes.vue";
import {useKgLabels} from "@/composables/knowledge-graph";

/** [total] is the number of rows, null when all are shown. */
defineProps<{ notes: string[], total: number | null, loading: boolean }>();
defineEmits<{ more: [] }>();

const {strings, sprintf} = useKgLabels();
</script>
