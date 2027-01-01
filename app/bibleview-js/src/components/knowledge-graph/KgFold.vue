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
  <button type="button" class="kg-fold" :aria-expanded="open" @click.stop="open = !open">
    <FontAwesomeIcon :icon="open ? faChevronDown : faChevronRight" :class="{'kg-closed': !open}"/>
    <bdi dir="auto">{{ title }}</bdi><template v-if="count">{{ " " }}<span class="kg-count">{{ count }}</span></template>
  </button>
</template>

<script setup lang="ts">
import {FontAwesomeIcon} from "@fortawesome/vue-fontawesome";
import {faChevronDown, faChevronRight} from "@fortawesome/free-solid-svg-icons";

defineProps<{ title: string, count?: string }>();

const open = defineModel<boolean>({default: false});
</script>
