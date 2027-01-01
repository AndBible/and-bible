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
  A year that is uncertain: after it a question mark like that of a footnote, which opens a text that explains it. The text
  comes right after the year in the document. Where it is shown is up to the parent: in a block it is on a line of its
  own below the year, and in a wrapping flex box below all of its line.
  The mark can be touched some way around itself. Links near it need a position and a z-index, to be above that.
-->
<template>
  <span ref="line" class="kg-year kg-uncertain-year"><bdi dir="auto">{{ parts.start }}<span class="kg-year-end">{{ parts.end }}<button
      type="button" class="kg-doubt document-popup" :aria-label="strings.kgYearUncertain" :aria-expanded="open"
      :aria-controls="open ? id : undefined" @click="open = !open" @keydown.space.stop
  ><span aria-hidden="true">?</span></button></span></bdi></span>
  <span v-if="open" :id="id" ref="note" class="kg-doubt-text document-popup"><bdi dir="auto">{{ explanation }}</bdi></span>
</template>

<script setup lang="ts">
import {computed, inject, nextTick, onBeforeUnmount, ref, useId, watch} from "vue";
import {useKgLabels} from "@/composables/knowledge-graph";
import {modalKey} from "@/types/constants";

const props = defineProps<{
    /** As the reader sees it, for example "about 1996 BC". */
    year: string
    /** The system of dating, when the graph names one. */
    chronology?: string | null
}>();

// Space would turn the page (keyboard.ts), and not press the button: so the template keeps it here.
const {strings, sprintf, chronologyLabel} = useKgLabels();

const id = useId();
const open = ref(false);
const line = ref<HTMLElement | null>(null);
const note = ref<HTMLElement | null>(null);

/** The mark stays on the line of the last word. Of a long one, or a year without spaces, only the end is kept together. */
const parts = computed(() => {
    const [, start, end] = /^(.*?)(\S{1,8})$/su.exec(props.year) ?? ["", props.year, ""];
    return {start, end};
});

const explanation = computed(() => props.chronology
    ? sprintf(strings.kgYearUncertainIn, chronologyLabel(props.chronology)) : strings.kgYearUncertainText);

// Back closes it. Not every page in a test has the registry.
inject(modalKey, null)?.registerPopup(open);

/** Not at the press: the text below moves up when this closes, and the tap would miss what it was meant for. */
function onClick({target}: MouseEvent) {
    if (!line.value?.querySelector("button")?.contains(target as Node) && !note.value?.contains(target as Node)) open.value = false;
}
// As in ModalDialog.vue: closes when the key goes up, and its press is used, so that it is not Back too.
function onKeyDown(event: KeyboardEvent) {
    if (event.key === "Escape") event.preventDefault();
}
function onKeyUp(event: KeyboardEvent) {
    if (event.key === "Escape") open.value = false;
}

// A page can have hundreds of these, so only an open one listens. In the capture phase: some taps go no further.
function unlisten() {
    document.removeEventListener("click", onClick, true);
    document.removeEventListener("keydown", onKeyDown);
    document.removeEventListener("keyup", onKeyUp);
}
watch(open, async isOpen => {
    unlisten();
    if (!isOpen) return;
    document.addEventListener("click", onClick, true);
    document.addEventListener("keydown", onKeyDown);
    document.addEventListener("keyup", onKeyUp);
    await nextTick();
    // At the lower edge of the screen it would open out of sight.
    note.value?.scrollIntoView?.({block: "nearest"});
});
onBeforeUnmount(unlisten);
</script>

<style lang="scss">
.kg-page {
  .kg-year-end {
    white-space: nowrap;
  }
  // The touch area is about 44 px each way, mostly over the year itself. It takes no room: what is added is taken away.
  .kg-doubt {
    --kg-touch-start: 26px;
    --kg-touch-end: 10px;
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
  .kg-doubt-text {
    position: relative; // above the touch area of the mark
    z-index: 1;
    box-sizing: border-box;
    display: block;
    order: 1;
    flex: 0 0 100%;
    margin: 0.3em 0;
    padding-inline-start: 0.6em;
    border-inline-start: 2px solid currentColor;
    scroll-margin: calc(var(--top-offset, 0px) + 0.5em) 0 calc(var(--bottom-offset, 0px) + 0.5em);
  }
}
</style>
