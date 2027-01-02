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
<!-- One section: with its own heading, or as labelled lines of the grid that it is in. -->
<template>
  <template v-if="grid">
    <template v-for="(line, index) in lines" :key="index">
      <div class="kg-label">{{ line.label }}</div>
      <div><KgSectionLine v-bind="line.content"/><KgSectionEnd v-if="index === lines.length - 1" v-bind="end" @more="loadAll"/></div>
    </template>
  </template>
  <section v-else class="kg-section">
    <h3>
      <KgFold v-if="folds" v-model="open" :title="title" :count="String(section.total)"/>
      <template v-else>{{ title }}<template v-if="count">{{ " " }}<span class="kg-count">{{ count }}</span></template></template>
    </h3>
    <!-- Once shown, it stays when it is folded: it has rows that were read and books that were opened. -->
    <div v-if="!folds || wasOpen" v-show="!folds || open">
      <KgMentions v-if="display === 'books'" :section="section" :books="books" :page-key="pageKey"/>
      <div v-else-if="hasLabels" class="kg-grid">
        <template v-for="(line, index) in lines" :key="index">
          <div class="kg-label">{{ line.label }}</div>
          <div><KgSectionLine v-bind="line.content"/></div>
        </template>
      </div>
      <KgSectionLine v-else v-bind="lines[0].content"/>
      <KgSectionEnd v-bind="end" @more="loadAll"/>
    </div>
  </section>
</template>

<script setup lang="ts">
import {computed, ref, watch} from "vue";
import KgFold from "@/components/knowledge-graph/KgFold.vue";
import KgMentions from "@/components/knowledge-graph/KgMentions.vue";
import KgSectionEnd from "@/components/knowledge-graph/KgSectionEnd.vue";
import KgSectionLine from "@/components/knowledge-graph/KgSectionLine.vue";
import {KgBookCount, KgItem, KgSection} from "@/types/knowledge-graph";
import {displayOf, KgDisplay, KgYearText, showsSummary, KgRows, useKgLabels, useKgSectionRows} from "@/composables/knowledge-graph";

const props = withDefaults(defineProps<{
    section: KgSection
    pageKey: string
    /** Only labelled lines. The parent has the grid and the heading. */
    grid?: boolean
    heading?: string
    display?: KgDisplay
    summary?: boolean
    /** Starts with the heading and the number of rows alone. */
    folded?: boolean
    /** Beside the heading, for a section that is not all there. */
    count?: string
    /** The rows, when the parent reads them. */
    rows?: KgRows
    /** Those of the section `mentions`. */
    books?: KgBookCount[]
    /** The role of a row is the kind of its passage. */
    isPassage?: boolean
}>(), {isPassage: false, grid: false, heading: undefined, display: undefined, summary: undefined, folded: false, count: undefined, rows: undefined, books: () => []});

const {strings, sprintf, sectionLabel, roleLabel, estimate} = useKgLabels();
const {items, loading, failed, isComplete, loadAll} = props.rows ?? useKgSectionRows(props.pageKey, props.section);

const display = computed(() => props.display ?? displayOf(props.section));
const title = computed(() => props.heading ?? sectionLabel(props.section.id) ?? props.section.id);
const open = ref(false);
const wasOpen = ref(false);
watch(open, () => { wasOpen.value = true; });

const isMentions = computed(() => display.value === "books");
const folds = computed(() => props.folded || (isMentions.value && props.section.total > props.section.items.length));

interface Content {
    items: KgItem[]
    display: KgDisplay
    summary: boolean
    isWord: boolean
    hideRole: boolean
    isPassage: boolean
    /** Instead of rows. */
    years: KgYearText[]
    notes: string[]
}

interface Line {
    label: string
    content: Content
}

const line = (label: string, values: Partial<Content>): Line => ({label, content: {
    items: [], display: display.value, summary: props.summary ?? showsSummary(props.section),
    isWord: props.section.id === "words", hideRole: false, isPassage: props.isPassage, years: [], notes: [], ...values,
}});

const unique = (words: (string | null)[]) => [...new Set(words)];

const labelOfRole = (role: string | null) => {
    if (!role) return title.value;
    // The same words as in other sections, but of what the line is about.
    const ofSection = sectionLabel(`${props.section.id}.${role}`);
    return ofSection ?? roleLabel(role);
};

function yearLines(): Line[] {
    const {otherYears} = props.section;
    const roles = unique([...items.value.map(item => item.role), ...otherYears.map(other => other.role)]);
    return roles.map(role => {
        const others = otherYears.filter(other => other.role === role)
            .map(({yearFrom, yearTo, chronology}) => estimate(yearFrom, yearTo, chronology));
        const rows = items.value.filter(item => item.role === role);
        // The mark of an uncertain year tells of its chronology, unless that is what tells several years apart.
        const areOfSeveral = unique(rows.map(({extra}) => extra.chronology ?? null)).length > 1;
        return line(labelOfRole(role), {
            years: rows.map(({extra: {yearFrom, yearTo, chronology = null}, certainty}) => {
                const uncertain = certainty === "uncertain";
                const text = estimate(Number(yearFrom), Number(yearTo), uncertain && !areOfSeveral ? null : chronology);
                return {text, uncertain, chronology};
            }),
            notes: [
                ...rows.flatMap(item => item.note ? item.note.split("\n") : []),
                ...(others.length > 0 ? [sprintf(strings.kgOthers, others.join("; "))] : []),
            ],
        });
    });
}

const hasLabels = computed(() => display.value === "roles" || display.value === "years");

const lines = computed<Line[]>(() => {
    if (display.value === "years") return yearLines();
    if (display.value === "roles") {
        const roles = items.value.length > 0 ? unique(items.value.map(item => item.role)) : [null];
        return roles.map(role =>
            line(labelOfRole(role), {items: items.value.filter(item => item.role === role), hideRole: true}));
    }
    return [line(display.value === "route" ? strings.kgRoute : title.value, {items: items.value})];
});

const end = computed(() => ({
    notes: props.section.notes,
    total: isComplete.value || isMentions.value ? null : props.section.total,
    loading: loading.value,
    failed: failed.value,
}));
</script>
