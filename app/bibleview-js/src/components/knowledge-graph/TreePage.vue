<!--
  - Copyright (c) 2027 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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
<!-- The family tree around a person. The reader can ask for more of it; the answer replaces what is shown. -->
<template>
  <KgPageFrame :icon="faSitemap" :kind="strings.kgTree" :title="shown.focus.name" :sources="shown.sources">
    <p><a class="kg-open-page" :href="kgLink('entity/' + shown.focus.key)">{{ strings.kgOpenPage }}</a></p>
    <p v-if="!hasTree && !loading && !failed">{{ shown.hasSiblings ? strings.kgTreeOnlySiblings : strings.kgTreeEmpty }}</p>
    <!-- Somebody with only siblings has no tree without them, but a button that gives one. -->
    <FamilyTree v-if="hasTree || hasButtons" :page="shown" :busy="loading">
      <template #tools>
        <button v-if="offered.up" type="button" :aria-disabled="!shown.moreUp" @click.stop="shown.moreUp && more(1, 0)">
          <FontAwesomeIcon :icon="faArrowUp"/> {{ strings.kgTreeEarlier }}
        </button>
        <button v-if="offered.down" type="button" :aria-disabled="!shown.moreDown" @click.stop="shown.moreDown && more(0, 1)">
          <FontAwesomeIcon :icon="faArrowDown"/> {{ strings.kgTreeLater }}
        </button>
        <button v-if="shown.hasSiblings" type="button" :aria-pressed="siblings" @click.stop="toggleSiblings">
          <FontAwesomeIcon :icon="faUsers"/> {{ strings.kgTreeSiblings }}
        </button>
      </template>
    </FamilyTree>
    <div v-if="failed" class="kg-failed" role="alert">{{ strings.kgLoadFailed }}</div>

    <KgNotes :notes="shown.notes"/>
    <section v-if="hasTree" class="kg-section">
      <KgFold v-model="textOpen" :title="strings.kgTreeAsText"/>
      <ul v-if="textOpen" class="kg-list kg-tree-text">
        <li v-for="entry in entries" :key="entry.ref.key">
          <a :href="kgLink('entity/' + entry.ref.key)"><bdi dir="auto">{{ entry.ref.name }}</bdi></a>
          <div v-if="entry.groups.length > 0" class="kg-grid">
            <template v-for="group in entry.groups" :key="group.kind">
              <div class="kg-label">{{ groupLabels[group.kind] }}</div>
              <div><KgItemList :items="group.items" display="inline"/></div>
            </template>
          </div>
        </li>
      </ul>
    </section>

    <section v-if="shown.kin.length > 0" class="kg-section">
      <h3>{{ strings.kgSection_family_kin }}</h3>
      <KgItemList :items="shown.kin" display="rows"/>
    </section>
  </KgPageFrame>
</template>

<script setup lang="ts">
import {computed, reactive, ref, shallowRef, watch} from "vue";
import {FontAwesomeIcon} from "@fortawesome/vue-fontawesome";
import {faArrowDown, faArrowUp, faSitemap, faUsers} from "@fortawesome/free-solid-svg-icons";
import FamilyTree from "@/components/knowledge-graph/FamilyTree.vue";
import KgFold from "@/components/knowledge-graph/KgFold.vue";
import KgItemList from "@/components/knowledge-graph/KgItemList.vue";
import KgNotes from "@/components/knowledge-graph/KgNotes.vue";
import KgPageFrame from "@/components/knowledge-graph/KgPageFrame.vue";
import {KgPage, KgTreePage} from "@/types/knowledge-graph";
import {useCommon} from "@/composables";
import {useKgLabels} from "@/composables/knowledge-graph";
import {kgLink} from "@/utils/knowledge-graph";
import {treeText, TreeTextKind} from "@/utils/kg-tree-text";

const props = defineProps<{ page: KgTreePage, pageKey: string }>();

const {strings} = useKgLabels();
const {android} = useCommon();

const shown = shallowRef(props.page);
const siblings = ref(false);
/** The page for which an answer is awaited. A new page does not wait for the answers of the old one. */
const askedFor = shallowRef<KgTreePage | null>(null);
const loading = computed(() => askedFor.value === props.page);
const failed = ref(false);
/** A button that was offered once stays, so that it does not vanish from under the finger. */
const offered = reactive({up: false, down: false});

function showPage(page: KgTreePage, withSiblings: boolean) {
    shown.value = page;
    siblings.value = withSiblings;
    offered.up ||= page.moreUp;
    offered.down ||= page.moreDown;
}

const hasSiblingLinks = (page: KgTreePage) => page.links.some(link => link.kind === "sibling");

const hasTree = computed(() => shown.value.links.length > 0);
const hasButtons = computed(() => offered.up || offered.down || shown.value.hasSiblings);

async function request(up: number, down: number, withSiblings: boolean) {
    if (loading.value) return;
    const asked = props.page;
    askedFor.value = asked;
    failed.value = false;
    let answer: KgPage | null = null;
    try {
        answer = await android.kgTree(shown.value.focus.key, up, down, withSiblings);
    } catch (e) {
        console.warn("A family tree could not be read", e);
    }
    if (askedFor.value === asked) askedFor.value = null;
    // The document was changed while we waited.
    if (asked !== props.page) return;
    if (answer?.type === "tree") showPage(answer, withSiblings);
    else failed.value = true;
}

const more = (up: number, down: number) => request(shown.value.up + up, shown.value.down + down, siblings.value);
const toggleSiblings = () => request(shown.value.up, shown.value.down, !siblings.value);

watch(() => props.page, page => {
    offered.up = offered.down = failed.value = false;
    showPage(page, hasSiblingLinks(page));
    // Somebody with only siblings has nothing else to show.
    if (page.links.length === 0 && page.hasSiblings) request(page.up, page.down, true);
}, {immediate: true});

const textOpen = ref(false);
const entries = computed(() => textOpen.value ? treeText(shown.value) : []);
const groupLabels = computed<Record<TreeTextKind, string>>(() => ({
    parents: strings.kgTreeParents,
    partners: strings.kgSection_family_partners,
    children: strings.kgSection_family_children,
    siblings: strings.kgSection_family_siblings,
    ancestors: strings.kgTreeAncestors,
}));
</script>

<style scoped>
.kg-tree-text > li > .kg-grid {
    margin-inline-start: 1em;
}
</style>
