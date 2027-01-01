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
  <KgPageFrame
      :key="page.key"
      :icon="TYPE_ICONS[page.entityType]" :kind="typeLabel(page.entityType)" :title="page.name"
      :title-mark="uncertain ? strings.kgCertainty_uncertain : undefined"
      :sources="compact ? [] : page.sources" :compact="compact"
  >
    <template v-if="page.entityType === 'theme' && !compact" #above>
      <div v-for="(path, index) in paths" :key="index" class="kg-path">
        <a :href="kgLink('start')">{{ strings.kgTypes_theme }}</a>
        <template v-for="ref in path" :key="ref.key"> › <a :href="kgLink('entity/' + ref.key)"><bdi dir="auto">{{ ref.name }}</bdi></a></template>
      </div>
    </template>
    <template v-if="page.originalNames.length > 0" #names>
      <div class="kg-names kg-muted">
        <KgFirstOf v-slot="{item}" :items="originalNames" :separator="'\u00a0· '"><bdi
            :lang="item.lang" :dir="isRtlLanguage(item.lang) ? 'rtl' : 'ltr'">{{ item.name }}</bdi></KgFirstOf>
      </div>
    </template>

    <p v-if="page.summary" dir="auto">{{ page.summary }}</p>
    <p v-if="page.description && !compact" dir="auto">{{ page.description }}</p>

    <KgViewLinks v-if="!compact" :views="views"/>
    <PlaceThumb v-if="!compact" :page="page"/>

    <template v-if="compact">
      <div v-if="family.length > 0" class="kg-section kg-grid">
        <KgSection v-for="section in family" :key="section.id" grid :section="section" :page-key="pageKey"/>
      </div>
      <KgSection v-for="{section, count} in firstEvents" :key="section.id" :section="section" :count="count" :page-key="pageKey"/>
      <p v-if="mentionCount > 0">{{ sprintf(strings.kgMentionTotal, mentionCount) }}</p>
      <p><a class="kg-open-page" :href="kgLink('entity/' + page.key)">{{ strings.kgOpenPage }}</a></p>
    </template>
    <template v-else>
      <div v-if="hasAbout" class="kg-about kg-grid">
        <template v-if="aliases.length > 0">
          <div class="kg-label">{{ strings.kgOtherNames }}</div>
          <div><KgFirstOf v-slot="{item}" :items="aliases"><bdi dir="auto">{{ item }}</bdi></KgFirstOf></div>
        </template>
        <template v-for="fact in facts" :key="fact.key">
          <div class="kg-label">{{ fact.label }}</div>
          <div>
            <template v-for="(value, index) in fact.values" :key="index"><template v-if="index > 0">, </template><bdi
                dir="auto">{{ value.value }}</bdi><template v-if="value.certainty === 'uncertain'">{{ " " }}<span
                class="kg-uncertain">{{ strings.kgCertainty_uncertain }}</span></template></template>
            <KgNotes :notes="fact.notes"/>
          </div>
        </template>
        <KgSection
            v-for="section in about" :key="section.id" grid :section="section" :page-key="pageKey"
            :heading="section.id === 'passages.primary' ? strings.kgPassage : undefined"
        />
        <template v-if="strongs.length > 0">
          <div class="kg-label">{{ strings.kgDictionary }}</div>
          <div><KgFirstOf v-slot="{item}" :items="strongs"><a :href="kgStrongLink(item)">{{ item }}</a></KgFirstOf></div>
        </template>
      </div>
      <component :is="Blocks" :sections="left"/>
    </template>
    <template v-if="!compact && right.length > 0" #right>
      <component :is="Blocks" :sections="right"/>
    </template>
  </KgPageFrame>
</template>

<script setup lang="ts">
import {computed, FunctionalComponent, h} from "vue";
import {groupBy, uniq} from "lodash";
import KgFirstOf from "@/components/knowledge-graph/KgFirstOf.vue";
import KgNotes from "@/components/knowledge-graph/KgNotes.vue";
import KgPageFrame from "@/components/knowledge-graph/KgPageFrame.vue";
import KgSection from "@/components/knowledge-graph/KgSection.vue";
import KgViewLinks from "@/components/knowledge-graph/KgViewLinks.vue";
import PlaceThumb from "@/components/knowledge-graph/PlaceThumb.vue";
import {KgEntityPage, KgSection as Section, KgViewLink} from "@/types/knowledge-graph";
import {isFamily, isRtlLanguage, kgStrongLink, LAYOUT, SECTION_ORDER, TYPE_ICONS, useKgLabels} from "@/composables/knowledge-graph";
import {kgLink} from "@/utils/knowledge-graph";

const props = withDefaults(defineProps<{
    page: KgEntityPage
    /** The short form beside dictionary entries: who it is, the family, the first events, and a link to the page. */
    compact?: boolean
    /** Whether it is open to doubt that this entity is what was asked for. */
    uncertain?: boolean
}>(), {compact: false, uncertain: false});

const COMPACT_EVENTS = 3;

const {strings, sprintf, sectionLabel, factLabel, typeLabel} = useKgLabels();

const pageKey = computed(() => `entity/${props.page.key}`);

/** A path of themes above the page already says what `broader` does, unless there is a remark to it. */
const isInPaths = (section: Section) =>
    section.id === "broader" && section.notes.length === 0 && section.total === section.items.length &&
    section.items.every(({ref, certainty, note}) =>
        certainty !== "uncertain" && !note && props.page.themePaths.some(path => path[path.length - 1]?.key === ref?.key));

const sections = computed(() => {
    const order = SECTION_ORDER[props.page.entityType];
    const position = ({id}: Section) => order.includes(id) ? order.indexOf(id) : order.length;
    return props.page.sections
        .filter(section => sectionLabel(section.id) !== undefined && !isInPaths(section))
        .sort((a, b) => position(a) - position(b));
});

const layout = computed(() => LAYOUT[props.page.entityType]);
const about = computed(() => sections.value.filter(({id}) => layout.value.about.includes(id)));
const left = computed(() => sections.value.filter(({id}) => layout.value.left.includes(id)));
const right = computed(() => sections.value.filter(section => !about.value.includes(section) && !left.value.includes(section)));

const family = computed(() => sections.value.filter(isFamily));
const firstEvents = computed(() => sections.value.filter(({id}) => id === "events").map(section => {
    const items = section.items.slice(0, COMPACT_EVENTS);
    return {
        section: {...section, items, total: items.length},
        count: section.total > items.length ? sprintf(strings.kgPartOf, items.length, section.total) : undefined,
    };
}));
const mentionCount = computed(() => props.page.sections.find(({id}) => id === "mentions")?.total ?? 0);

/** The tree belongs to the family; without that section it is with the other views. */
const isInFamily = ({kind}: KgViewLink) => kind === "tree" && family.value.length > 0;
const views = computed(() => props.page.views.filter(view => !isInFamily(view)));

/** The family has one heading; the others have their own. */
const Blocks: FunctionalComponent<{ sections: Section[] }> = ({sections}) => {
    const relatives = sections.filter(isFamily);
    return [
        ...(relatives.length > 0 ? [h("section", {class: "kg-section", key: "family"}, [
            h("h3", strings.kgSection_family),
            h("div", {class: "kg-grid"}, relatives.map(section =>
                h(KgSection, {section, pageKey: pageKey.value, grid: true, key: section.id}))),
            h(KgViewLinks, {views: props.page.views.filter(isInFamily)}),
        ])] : []),
        ...sections.filter(section => !isFamily(section)).map(section => h(KgSection, {
            section, pageKey: pageKey.value, key: section.id, books: props.page.mentionBooks,
            heading: section.id === "related" && props.page.entityType === "place" ? strings.kgNearby : undefined,
            folded: section.id === "passages.secondary" && section.total > 0,
        })),
    ];
};
Blocks.props = ["sections"];

/** The same form can be there for several Strong's numbers. */
const originalNames = computed(() =>
    Object.values(groupBy(props.page.originalNames, ({name, lang}) => `${lang} ${name}`)).map(([name]) => name));
const strongs = computed(() => uniq(props.page.originalNames.flatMap(({strong}) => strong ? [strong] : [])));
const aliases = computed(() => uniq(props.page.aliases.map(({name}) => name)));

/** The ways to the theme; a theme at the top has one without steps. */
const paths = computed(() => props.page.themePaths.length > 0 ? props.page.themePaths : [[]]);

/** One line for each key that the app has a label for. */
const facts = computed(() => Object.entries(groupBy(props.page.facts, "key")).flatMap(([key, values]) => {
    const label = factLabel(key);
    if (label === undefined) return [];
    const {alternatives} = values[0];
    return [{key, label, values, notes: alternatives.length > 0 ? [sprintf(strings.kgOthers, alternatives.join(", "))] : []}];
}));

const hasAbout = computed(() =>
    aliases.value.length > 0 || facts.value.length > 0 || about.value.length > 0 || strongs.value.length > 0);
</script>
