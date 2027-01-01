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
<!-- Short texts one after the other: the first few of many, and all when asked. -->
<template>
  <template v-for="(item, index) in shown" :key="index"><slot :item="item"/><template v-if="index < shown.length - 1">{{ separator }}</template></template>
  <template v-if="shown.length < items.length">{{ " " }}<button type="button" class="kg-more" @click.stop="all = true">{{ sprintf(strings.kgShowAll, items.length) }}</button></template>
</template>

<script setup lang="ts" generic="T">
import {computed, ref} from "vue";
import {useKgLabels} from "@/composables/knowledge-graph";

const props = withDefaults(defineProps<{ items: T[], separator?: string }>(), {separator: ", "});

const FIRST = 5;

const {strings, sprintf} = useKgLabels();
const all = ref(false);
/** One that is left over takes no more room than the button. */
const shown = computed(() => all.value || props.items.length <= FIRST + 1 ? props.items : props.items.slice(0, FIRST));
</script>
