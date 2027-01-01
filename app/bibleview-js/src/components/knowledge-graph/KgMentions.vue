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
  <KgItemList v-if="section.total <= section.items.length" :items="section.items" display="inline"/>
  <ul v-else class="kg-list">
    <li v-for="(book, index) in books" :key="book.book">
      <KgFold :model-value="open.has(index)" :title="book.name" :count="String(book.count)" @update:model-value="toggle(index)"/>
      <template v-if="open.has(index) && rows.has(index)">
        <KgItemList :items="rows.get(index)!" display="inline"/>
        <KgSectionEnd
            :notes="[]" :loading="loading.has(index)"
            :total="rows.get(index)!.length < book.count ? book.count : null" @more="load(index)"
        />
      </template>
    </li>
  </ul>
</template>

<script setup lang="ts">
import {reactive} from "vue";
import KgFold from "@/components/knowledge-graph/KgFold.vue";
import KgItemList from "@/components/knowledge-graph/KgItemList.vue";
import KgSectionEnd from "@/components/knowledge-graph/KgSectionEnd.vue";
import {KgBookCount, KgItem, KgSection} from "@/types/knowledge-graph";
import {useKgRows} from "@/composables/knowledge-graph";

const props = defineProps<{ section: KgSection, books: KgBookCount[], pageKey: string }>();

const read = useKgRows();
const open = reactive(new Set<number>());
const loading = reactive(new Set<number>());
const rows = reactive(new Map<number, KgItem[]>());

async function toggle(index: number) {
    if (open.delete(index)) return;
    open.add(index);
    if (!rows.has(index)) await load(index);
    if (!rows.has(index)) open.delete(index); // can be tried again
}

/** Reads the rows of a book that are not here yet. */
async function load(index: number) {
    if (loading.has(index)) return;
    loading.add(index);
    try {
        const {offset, count} = props.books[index];
        const known = rows.get(index) ?? [];
        const found = await read(props.pageKey, props.section.id, offset + known.length, offset + count);
        if (found.length > 0) rows.set(index, [...known, ...found]);
    } finally {
        loading.delete(index);
    }
}

// With one book there is nothing to choose.
if (props.section.total > props.section.items.length && props.books.length === 1) toggle(0);
</script>
