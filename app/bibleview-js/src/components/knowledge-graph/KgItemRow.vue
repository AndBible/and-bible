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
  <span class="kg-item">
    <a v-if="item.ref" :href="kgLink('entity/' + item.ref.key)"><bdi dir="auto">{{ item.ref.name }}</bdi></a>
    <a v-else-if="isWord" :href="kgStrongLink(item.label!)">{{ item.label }}</a>
    <bdi v-else-if="item.label" dir="auto">{{ item.label }}</bdi>
    <template v-if="item.verses">{{ " " }}<a class="kg-verses" :href="kgVerseLink(item.verses)" :aria-label="numbers ? item.verses.name : undefined">{{ numbers ?? item.verses.name }}</a></template>
    <template v-if="position">{{ " " }}<bdi class="kg-numbers" :class="{'kg-muted': item.label}" dir="ltr">{{ position }}</bdi></template>
    <template v-if="confidence">{{ " " }}<span class="kg-role kg-numbers kg-muted">{{ confidence }}</span></template>
    <template v-if="isReferred">{{ REFERRED_MARK }}</template>
    <template v-else-if="role">{{ " " }}<bdi class="kg-role kg-muted" dir="auto">{{ role }}</bdi></template>
    <template v-if="mentions">{{ " " }}<span class="kg-role kg-muted">{{ mentions }}</span></template>
    <template v-if="item.certainty === 'uncertain'">{{ " " }}<span class="kg-uncertain">{{ strings.kgCertainty_uncertain }}</span></template>
    <span v-if="summary && item.ref?.summary" class="kg-summary" dir="auto">{{ item.ref.summary }}</span>
    <KgNotes v-if="item.note" :notes="item.note.split('\n')"/>
  </span>
</template>

<script setup lang="ts">
import {computed} from "vue";
import KgNotes from "@/components/knowledge-graph/KgNotes.vue";
import {KgItem} from "@/types/knowledge-graph";
import {kgNumbersIn, kgStrongLink, kgVerseLink, REFERRED_MARK, useKgLabels} from "@/composables/knowledge-graph";
import {kgLink} from "@/utils/knowledge-graph";

const props = withDefaults(defineProps<{
    item: KgItem
    /** The label is a Strong's number. */
    isWord?: boolean
    summary?: boolean
    hideRole?: boolean
    /** The role is the kind of a passage, and not any text. */
    isPassage?: boolean
    /** The name of the Bible book that is already above the row. */
    book?: string
}>(), {book: undefined, isPassage: false, isWord: false, summary: false, hideRole: false});

const {strings, sprintf, roleLabel, passageLabel} = useKgLabels();

/** Most mentions of some are such ones, so they have a mark that the list explains once. */
const isReferred = computed(() => !props.item.ref && props.item.role === "referred");

const role = computed(() => {
    const {role} = props.item;
    if (props.hideRole || !role) return null;
    return props.isPassage ? passageLabel(role) : roleLabel(role);
});

/** Chapter and verse alone, when the book is already named above the row. */
const numbers = computed(() => {
    const {book, item: {verses}} = props;
    return book !== undefined && verses ? kgNumbersIn(verses.name, book) : null;
});

const number = (name: string) => {
    const text = props.item.extra[name];
    return text === undefined || text === "" || !Number.isFinite(Number(text)) ? null : Number(text);
};

const position = computed(() => {
    const lat = number("lat"), lon = number("lon");
    return lat === null || lon === null ? null : `${lat.toFixed(3)}, ${lon.toFixed(3)}`;
});

const confidence = computed(() => {
    const score = number("score");
    return score === null ? null : sprintf(strings.kgConfidence, score > 0 && score < 10 ? "<1" : Math.round(score / 10));
});

const mentions = computed(() => {
    const count = number("mentions");
    return count === null ? null : sprintf(strings.kgMentionCount, count);
});
</script>
