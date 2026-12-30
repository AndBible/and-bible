<!--
  - Copyright (c) 2021-2026 Martin Denham, Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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
  <div :id="`frag-${uniqueId}`" :lang="fragment.language" :dir="fragment.direction"
       :style="config.fontFamily === 'sans-serif' ? undefined
         : {fontFamily: cssFontFamily(config.fontFamily), '--bold-shadow': 'var(--font-bold-shadow)'}">
    <div :class="[`sword-${fragment.bookInitials}`, {'italic-non-strongs': fragment.hasStrongs && config.nonStrongsWordItalic}]">
      <OsisSegment :is-native-html="isNativeHtml || htmlPage" :osis-template="template"/>
    </div>
  </div>
</template>

<script setup lang="ts">
import {computed, inject, onMounted, provide, ref, toRefs, watch} from "vue";
import {cssFontFamily, highlightVerseRange, osisToTemplateString} from "@/utils";
import {cleanHtmlPage, isHtmlPage} from "@/composables/slot-html-content";
import OsisSegment from "@/components/documents/OsisSegment.vue";
import {useCommon} from "@/composables";
import {customCssKey, osisFragmentKey, hideTitlesKey} from "@/types/constants";
import {OffsetRange, OrdinalRange, OsisFragment} from "@/types/client-objects";

const props = withDefaults(defineProps<{
    fragment: OsisFragment
    highlightOrdinalRange?: OrdinalRange
    highlightOffsetRange?: OffsetRange
    hideTitles?: boolean
    doNotConvert?: boolean
    isNativeHtml?: boolean
}>(), {doNotConvert: false, hideTitles: false, isNativeHtml: false})

// The user font is inline on the lang-bearing outer div so it beats font-only add-on rules like [lang=grc];
// the module class sits on the inner div so a module's own .sword-X font still wins for its own text.
const {bookInitials, osisRef} = toRefs(props.fragment);
const uniqueId = ref(Date.now().toString());

if (props.hideTitles) {
    provide(hideTitlesKey, true);
}

provide(osisFragmentKey, props.fragment)
const {registerBook} = inject(customCssKey)!;
registerBook(bookInitials.value);

let undo: () => void = () => {};

function refreshHighlight() {
    undo();
    if (props.highlightOrdinalRange && props.highlightOffsetRange) {
        try {
            const undoFunc = highlightVerseRange(`#frag-${uniqueId.value}`, props.highlightOrdinalRange, props.highlightOffsetRange);
            if (undoFunc) {
                undo = undoFunc
            }
        } catch {
            console.error("Highlight failed for ", osisRef.value);
        }
    }
}

onMounted(() => {
    refreshHighlight();
});

const htmlPage = computed(() => isHtmlPage(props.fragment.xml));

const template = computed(() => {
    const xml = props.fragment.xml;
    if (htmlPage.value) return cleanHtmlPage(xml);
    return (!props.doNotConvert && !props.isNativeHtml) ? osisToTemplateString(xml) : xml;
});

watch(props, () => refreshHighlight());
const {config} = useCommon();
</script>

<style lang="scss" scoped>
.fade-enter-active, .fade-leave-active {
    transition: opacity 0.1s ease;
    .noAnimation & {
        transition: none;
    }
}

.fade-enter-from, .fade-leave-to {
    opacity: 0
}
</style>
<style lang="scss">
@use "@/lib/markdown-render" as md;

.highlight {
  font-weight: bold;
}

.mydoc-markdown, .mydoc-html {
    @include md.markdown-content;
}

.mydoc-markdown {
    ul > li.mydoc-task-item {
        list-style-type: none;
    }

    .mydoc-task-checkbox {
        width: 1.2em;
        height: 1.2em;
        min-width: 20px;
        min-height: 20px;
        margin-inline-end: 0.5em;
        vertical-align: middle;
        accent-color: var(--text-color);
        cursor: pointer;
    }
}

.night .mydoc-markdown, .night .mydoc-html {
    @include md.markdown-content-night;
}

.monochrome .mydoc-markdown, .monochrome .mydoc-html {
    @include md.markdown-content-monochrome;
}

.monochrome.night .mydoc-markdown, .monochrome.night .mydoc-html {
    @include md.markdown-content-monochrome-night;
}

.italic-non-strongs {
  font-style: italic;

  .has-strongs,
  .w-base,
  .verseNumber,
  .titleStyle {
    font-style: normal;
  }
}
</style>
