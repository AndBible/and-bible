<!--
  - Copyright (c) 2021-2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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
  <div ref="scrollRoot" data-multi-root class="strongs-layout" :class="{ 'two-column': hasBothColumns }">
    <div class="strongs-column" v-if="hasLeftColumn">
      <TabNavigation
          v-if="strongsTabsConfig.length > 1"
          :tabs="strongsTabsConfig"
          :active-tab="frontKgTab?.id ?? selectedStrongsDict ?? ''"
          @tab-change="handleStrongsTabChange"
      />
      <!-- Keyed: the pages keep the rows that they have loaded. -->
      <div v-if="frontKgTab" :key="frontKgTab.id">
        <EntityPage v-if="frontKgTab.page.type === 'entity'" compact
                    :page="frontKgTab.page" :uncertain="frontKgTab.uncertain"/>
        <ChoicePage v-else-if="frontKgTab.page.type === 'choice'"
                    :page="frontKgTab.page" :page-key="frontKgTab.key" :uncertain="frontKgTab.uncertain"/>
        <WordPage v-else-if="frontKgTab.page.type === 'word'"
                  :page="frontKgTab.page" :page-key="frontKgTab.key" :uncertain="frontKgTab.uncertain"/>
        <p v-if="frontKgTab.choiceKey"><a :href="kgLink(frontKgTab.choiceKey)">{{
          frontKgTab.choiceReferring ? strings.kgNotThisOneReferred : strings.kgNotThisOne
        }}</a></p>
      </div>
      <div v-for="[strongsKey, fragments] in shownStrongsEntries" :key="strongsKey" class="strongs-group">
        <div class="strongs-header">
          <span class="strongs-number">{{ strongsKey }}</span>
        </div>
        <div v-if="uncertainties.get(strongsKey)" class="strongs-uncertain">
          {{ strings.strongsUncertain }}
          <template v-if="uncertainties.get(strongsKey)!.alternatives.length > 0">
            {{ strings.strongsAlternative }}
            <template v-for="(alternative, index) in uncertainties.get(strongsKey)!.alternatives" :key="alternative">
              <template v-if="index > 0">, </template><a :href="`ab-w://?strong=${alternative}`">{{ withoutPadding(alternative) }}</a>
            </template>
          </template>
        </div>
        <div v-for="frag in fragments" :key="frag.key" class="strongs-entry" data-multi-fragment>
          <div v-if="fragments.length > 1" class="dict-label">{{ frag.bookAbbreviation }}</div>
          <OsisFragment hide-titles :fragment="frag"/>
        </div>
        <div class="find-all" v-if="findAllLink(fragments[0])">
          <a :href="findAllLink(fragments[0])!">{{ strings.findAllOccurrences }}</a>
        </div>
        <div v-if="shownStrongsEntries.length > 1" class="separator"/>
      </div>
    </div>

    <div class="morph-column" v-if="morphFragments.length > 0">
      <TabNavigation
          v-if="morphDictionaries.size > 1"
          :tabs="morphTabsConfig"
          :active-tab="selectedMorphDict ?? ''"
          @tab-change="handleMorphDictChange"
      />
      <div v-for="frag in filteredMorphFragments" :key="frag.key" class="morph-entry" data-multi-fragment>
        <div class="morph-header">
          <span class="morph-code">{{ frag.keyName }}</span>
        </div>
        <OsisFragment hide-titles :fragment="frag"/>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import {useCommon} from "@/composables";
import OsisFragment from "@/components/documents/OsisFragment.vue";
import TabNavigation from "@/components/tabs/TabNavigation.vue";
import ChoicePage from "@/components/knowledge-graph/ChoicePage.vue";
import EntityPage from "@/components/knowledge-graph/EntityPage.vue";
import WordPage from "@/components/knowledge-graph/WordPage.vue";
import type {StrongsTabKind} from "@/composables/config";
import {kgLink} from "@/utils/knowledge-graph";
import type {Tab} from "@/components/tabs/TabContainer.vue";
import {computed, ref, watch} from "vue";
import {useMultiDocumentScroll} from "@/composables/multi-document-scroll";
import {OsisFragment as OsisFragmentType, StrongsUncertain} from "@/types/client-objects";
import {KgTab, MultiFragmentDocument} from "@/types/documents";
import {withoutPadding} from "@/utils/strongs-lemma";
import {uniqBy} from "lodash";

const scrollRoot = ref<HTMLElement | null>(null);
useMultiDocumentScroll(scrollRoot);

const props = defineProps<{ document: MultiFragmentDocument }>();

const {strings, android, appSettings} = useCommon();

const strongsEntries = computed(() => {
    const groups = new Map<string, OsisFragmentType[]>();
    for (const frag of props.document.osisFragments) {
        if (frag.features?.type) {
            const prefix = frag.features.type === "hebrew" ? "H" : "G";
            const key = `${prefix}${frag.features.keyName}`;
            if (!groups.has(key)) {
                groups.set(key, []);
            }
            groups.get(key)!.push(frag);
        }
    }
    return [...groups.entries()];
});

/**
 * Uncertainty by Strong's number, each alternative once. Read from all dictionaries, so that it does not depend on
 * the selected one.
 */
const uncertainties = computed(() => {
    const result = new Map<string, StrongsUncertain>();
    for (const [key, fragments] of strongsEntries.value) {
        const uncertain = fragments.find(frag => frag.strongsUncertain)?.strongsUncertain;
        if (uncertain) result.set(key, {...uncertain, alternatives: uniqBy(uncertain.alternatives, withoutPadding)});
    }
    return result;
});

const morphFragments = computed(() => {
    return props.document.osisFragments.filter(frag => !frag.features?.type);
});

const strongsDictionaries = computed(() => {
    const dicts = new Map<string, string>();
    for (const [, fragments] of strongsEntries.value) {
        for (const frag of fragments) {
            if (!dicts.has(frag.bookInitials)) {
                dicts.set(frag.bookInitials, frag.bookAbbreviation);
            }
        }
    }
    return dicts;
});

const morphDictionaries = computed(() => {
    const dicts = new Map<string, string>();
    for (const frag of morphFragments.value) {
        if (!dicts.has(frag.bookInitials)) {
            dicts.set(frag.bookInitials, frag.bookAbbreviation);
        }
    }
    return dicts;
});

function kgTabLabel({page}: KgTab): string {
    switch (page.type) {
        case "entity": return page.name;
        case "choice": return strings.kgTabSeveral;
        default: return strings.kgTabThemes;
    }
}

// A colon is not in the initials of a dictionary.
const kgTabs = computed(() =>
    (props.document.knowledgeGraph ?? []).map(tab => ({...tab, id: `kg:${tab.key}`})));

/** The tapped word names nothing: it is a verb or a pronoun, and the reader is more likely after the dictionary. */
const isNoName = computed(() => kgTabs.value.some(tab => tab.referring)
    && kgTabs.value.every(tab => tab.referring || tab.page.type === "word"));

const strongsTabsConfig = computed<Tab[]>(() => {
    const labels = kgTabs.value.map(kgTabLabel);
    const ofGraph = kgTabs.value.map(({id, strong}, index) => {
        const label = labels[index];
        return {id, label: labels.indexOf(label) === labels.lastIndexOf(label) ? label : `${label} ${strong}`};
    });
    const ofDictionaries = [...strongsDictionaries.value.entries()].map(([initials, abbreviation]) => ({
        id: initials,
        label: abbreviation,
    }));
    return isNoName.value ? [...ofDictionaries, ...ofGraph] : [...ofGraph, ...ofDictionaries];
});

const morphTabsConfig = computed<Tab[]>(() =>
    [...morphDictionaries.value.entries()].map(([initials, abbreviation]) => ({
        id: initials,
        label: abbreviation,
    }))
);

function initialStrongsDict(): string | undefined {
    return props.document.state?.selectedStrongsDict
        ?? strongsDictionaries.value.keys().next().value;
}

function initialMorphDict(): string | undefined {
    return props.document.state?.selectedMorphDict
        ?? morphDictionaries.value.keys().next().value;
}

const selectedStrongsDict = ref<string | undefined>(initialStrongsDict());
const selectedMorphDict = ref<string | undefined>(initialMorphDict());

// Reset selection when available dictionaries change (e.g. hebrew→greek)
watch(strongsDictionaries, (dicts) => {
    if (selectedStrongsDict.value && !dicts.has(selectedStrongsDict.value)) {
        selectedStrongsDict.value = dicts.keys().next().value;
    }
});

watch(morphDictionaries, (dicts) => {
    if (selectedMorphDict.value && !dicts.has(selectedMorphDict.value)) {
        selectedMorphDict.value = dicts.keys().next().value;
    }
});

/** The knowledge graph tab in front; none when a dictionary is. Read once: another window must not switch the tab. */
function initialKgTabId(): string | undefined {
    const first = kgTabs.value[0]?.id;
    // A window that is shown again has what was in front.
    const saved = props.document.state?.selectedKgTab;
    const savedTab = kgTabs.value.find(tab => tab.key === saved);
    if (savedTab) return savedTab.id;
    if (strongsDictionaries.value.size === 0) return first;
    const dictionaryFirst = saved === null || isNoName.value || appSettings.strongsLastTabKind === "dictionary";
    return dictionaryFirst ? undefined : first;
}

const selectedKgTabId = ref<string | undefined>(initialKgTabId());
const frontKgTab = computed(() => kgTabs.value.find(tab => tab.id === selectedKgTabId.value));

function handleStrongsTabChange(tabId: string) {
    const isKgTab = kgTabs.value.some(tab => tab.id === tabId);
    const kind: StrongsTabKind = isKgTab ? "entity" : "dictionary";
    // Against the setting, not the tab in front: another window may have changed it. With one kind there is no choice.
    const hasBothKinds = kgTabs.value.length > 0 && strongsDictionaries.value.size > 0;
    if (hasBothKinds && !isNoName.value && kind !== appSettings.strongsLastTabKind) {
        android.setStrongsLastTabKind(kind);
        appSettings.strongsLastTabKind = kind;
    }
    selectedKgTabId.value = isKgTab ? tabId : undefined;
    if (!isKgTab) selectedStrongsDict.value = tabId;
}

function handleMorphDictChange(tabId: string) {
    selectedMorphDict.value = tabId;
}

const filteredStrongsEntries = computed(() => {
    if (strongsDictionaries.value.size <= 1) return strongsEntries.value;
    const sel = selectedStrongsDict.value;
    return strongsEntries.value
        .map(([key, fragments]) => [key, fragments.filter(f => f.bookInitials === sel)] as [string, OsisFragmentType[]])
        .filter(([, fragments]) => fragments.length > 0);
});

const shownStrongsEntries = computed(() => frontKgTab.value ? [] : filteredStrongsEntries.value);

const hasLeftColumn = computed(() => strongsEntries.value.length > 0 || kgTabs.value.length > 0);

const filteredMorphFragments = computed(() => {
    if (morphDictionaries.value.size <= 1) return morphFragments.value;
    const sel = selectedMorphDict.value;
    return morphFragments.value.filter(f => f.bookInitials === sel);
});

const hasBothColumns = computed(() => {
    return hasLeftColumn.value && morphFragments.value.length > 0;
});

function saveState() {
    // Without the tabs, such as when the graph could not be read in time, what was saved stays.
    const selectedKgTab = kgTabs.value.length > 0 ? frontKgTab.value?.key ?? null : props.document.state?.selectedKgTab;
    android.saveState({
        selectedStrongsDict: selectedStrongsDict.value,
        selectedMorphDict: selectedMorphDict.value,
        ...(selectedKgTab === undefined ? {} : {selectedKgTab}),
    });
}

watch([selectedStrongsDict, selectedMorphDict, selectedKgTabId], saveState);

function findAllLink(frag: OsisFragmentType): string | null {
    const {type: featureType = null, keyName: featureKeyName = null} = frag.features;
    return featureType ? `ab-find-all://?type=${featureType}&name=${featureKeyName}` : null;
}
</script>

<style scoped lang="scss">
@use "@/common.scss" as *;

.strongs-layout {
  &.two-column {
    @media (min-width: 600px) {
      display: grid;
      grid-template-columns: minmax(0, 2fr) minmax(0, 1fr);
      gap: 2em;
    }
  }
}

.strongs-group {
  margin-bottom: 0.5em;
}

.strongs-header {
  font-weight: bold;
  font-size: 1.1em;
  margin-bottom: 0.15em;
}

.strongs-uncertain {
  font-size: 0.9em;
  margin-bottom: 0.15em;
}

.dict-label {
  font-size: 0.8em;
  opacity: 0.6;
  .monochrome & {
    opacity: 1;
  }
}

.strongs-entry {
  margin-bottom: 0.15em;
}

.find-all {
  text-align: right;
  font-size: 0.9em;
  padding-top: 0.15em;
}

.morph-header {
  font-weight: bold;
  margin-bottom: 0.15em;
}

.morph-entry {
  margin-bottom: 0.35em;
}
</style>
