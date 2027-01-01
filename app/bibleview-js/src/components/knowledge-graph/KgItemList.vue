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
  <component :is="display === 'numbered' ? 'ol' : 'ul'" :class="listClass">
    <li v-for="(item, index) in items" :key="index" :class="{'kg-own-line': isInline && item.note}">
      <KgItemRow
          :item="item"
          :is-word="isWord"
          :summary="summary"
          :hide-role="hideRole || isPlain(item)"
          :is-passage="isPassage"
          :hide-verses="display === 'chips'"
      /><template v-if="isInline && index < items.length - 1 && !item.note && !items[index + 1].note">{{ separator }}</template>
    </li>
  </component>
  <div v-if="items.some(({ref, role}) => !ref && role === 'referred')" class="kg-role kg-muted">{{ REFERRED_MARK }} {{ strings.kgReferredMark }}</div>
</template>

<script setup lang="ts">
import {computed} from "vue";
import KgItemRow from "@/components/knowledge-graph/KgItemRow.vue";
import {KgItem} from "@/types/knowledge-graph";
import {KgDisplay, REFERRED_MARK, useKgLabels} from "@/composables/knowledge-graph";

const props = withDefaults(defineProps<{
    items: KgItem[]
    display: KgDisplay
    isWord?: boolean
    summary?: boolean
    hideRole?: boolean
    isPassage?: boolean
}>(), {isPassage: false, isWord: false, summary: false, hideRole: false});

const {strings} = useKgLabels();

/** The order of a route says what these are, and the heading of near places that they are near. */
const isPlain = ({role}: KgItem) => props.display === "route" ? ["origin", "waypoint", "destination"].includes(role ?? "")
    : props.display === "chips" && role === "near";

const isInline = computed(() => !["rows", "numbered", "chips"].includes(props.display));
// This arrow head turns with the direction of the text.
const separator = computed(() => props.display === "route" ? " › " : ", ");
const listClass = computed(() => isInline.value ? "kg-inline" : props.display === "chips" ? "kg-chips" : "kg-list");
</script>
