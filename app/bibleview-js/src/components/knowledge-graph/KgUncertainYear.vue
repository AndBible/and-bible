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
<!--
  A year that is uncertain: after it a question mark like that of a footnote, which opens a window like that of a footnote.
  The mark can be touched some way around itself, but links and buttons near it are above that: see the styles.
-->
<template>
  <span class="kg-year kg-uncertain-year"><bdi dir="auto">{{ parts.start }}<span class="kg-year-end">{{ parts.end }}<button
      ref="mark" type="button" class="kg-doubt document-popup" :aria-label="strings.kgYearUncertain" aria-haspopup="dialog"
      :aria-expanded="open" @click.stop="show" @keydown.space.stop
  ><span aria-hidden="true">?</span></button></span></bdi>
    <ModalDialog v-if="open" :locate-top="locateTop" @close="open = false">
      <template #title>{{ strings.kgYearUncertainTitle }}</template>
      <div ref="text" class="kg-doubt-text" tabindex="-1" dir="auto">{{ explanation }}</div>
    </ModalDialog>
  </span>
</template>

<script setup lang="ts">
import {computed, ref, watch} from "vue";
import ModalDialog from "@/components/modals/ModalDialog.vue";
import {useKgLabels} from "@/composables/knowledge-graph";
import {isBottomHalfClicked} from "@/utils";

const props = defineProps<{
    /** As the reader sees it, for example "about 1996 BC". */
    year: string
    /** The system of dating, when the graph names one. */
    chronology?: string | null
}>();

// Space would turn the page (keyboard.ts), and not press the button: so the template keeps it here. It keeps the click
// too: one that reaches the page closes the window (AmbiguousSelection.vue).
const {strings, sprintf, chronologyLabel} = useKgLabels();

const open = ref(false);
const locateTop = ref(false);
const mark = ref<HTMLElement | null>(null);
const text = ref<HTMLElement | null>(null);

/** The mark stays on the line of the last word. Of a long one, or a year without spaces, only the end is kept together. */
const parts = computed(() => {
    const [, start, end] = /^(.*?)(\S{1,8})$/su.exec(props.year) ?? ["", props.year, ""];
    return {start, end};
});

const explanation = computed(() => props.chronology
    ? sprintf(strings.kgYearUncertainIn, chronologyLabel(props.chronology)) : strings.kgYearUncertainText);

function show() {
    if (open.value) return;
    // Where the mark is, and not the click: one that a key or a screen reader makes is at 0, and the window could cover the mark.
    const {top, bottom} = mark.value!.getBoundingClientRect();
    locateTop.value = isBottomHalfClicked({clientY: (top + bottom) / 2});
    open.value = true;
}

// A screen reader goes to the text and, when the window has closed, back to the mark, unless the reader went elsewhere.
watch(text, element => element?.focus({preventScroll: true}));
watch(open, isOpen => {
    if (!isOpen && (document.activeElement ?? document.body) === document.body) mark.value?.focus({preventScroll: true});
}, {flush: "post"});
</script>

<style scoped lang="scss">
@use "@/common.scss" as *;

.kg-doubt-text {
  @extend .visible-scrollbar;
  overflow-y: auto;
  max-height: max(3em, var(--max-height) - 25pt); // as in Note.vue, but never nothing
  outline: none;
}
</style>

<style lang="scss">
.kg-page {
  .kg-year-end {
    white-space: nowrap;
  }
  // The touch area is about 44 px each way, mostly over the year itself. It takes no room: what is added is taken away.
  .kg-doubt {
    --kg-touch-start: 26px;
    --kg-touch-end: 8px;
    --kg-touch-block: 16px;
    position: relative;
    padding: var(--kg-touch-block) 0;
    padding-inline-start: var(--kg-touch-start);
    padding-inline-end: var(--kg-touch-end);
    margin: calc(-1 * var(--kg-touch-block)) 0;
    margin-inline-start: calc(-1 * var(--kg-touch-start));
    margin-inline-end: calc(-1 * var(--kg-touch-end));
    line-height: 1;
    // The colours of footnotes.
    color: #b63afd;
    .night & {
      color: #d68fff;
    }
    .monochrome & {
      color: inherit;
    }
    > span {
      position: relative;
      top: -0.4em;
      padding: 0 0.1em;
      font-size: 80%;
      font-weight: bold;
    }
    // Around the mark, and not around all that can be touched.
    &:focus-visible {
      outline: none;
      > span {
        outline: 2px solid currentColor;
      }
    }
    &[aria-expanded=true] > span {
      text-decoration: underline;
    }
  }
  // What else can be tapped near a year is above the touch area of its mark.
  .kg-views, .kg-grid, .kg-timeline {
    a, button:not(.kg-doubt) {
      position: relative;
      z-index: 1;
    }
  }
  .kg-fold {
    position: relative;
    z-index: 1;
  }
}
</style>
